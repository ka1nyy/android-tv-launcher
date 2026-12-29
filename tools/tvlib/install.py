"""`tv.py install`, `restore` and `dark`: put the launcher on the TV and take it off again."""

import os
import re
import sys
import time

from .apps import install_app_files, launcher_install_failure
from .device import (
    APPS_DIR, SHELL_HOME, SHELL_PKG, adb, adb_binary, connect, current_home, device_id,
    foreground, home_candidates, installed, is_fallback_home, is_protected, load_state,
    remote_helper_on, save_state, screen, set_remote_helper, sh, shell_flag, shell_in_front,
)
from .release import launcher_apk


def press_home(serial):
    sh(serial, "input keyevent KEYCODE_HOME")


def set_dark(serial, restore=False):
    dev = device_id(serial)
    state = load_state()
    mine = state.setdefault(dev, {})
    if restore and "night_before" not in mine:
        return
    def read_mode():
        result = sh(serial, "cmd uimode night")
        match = re.search(r"Night mode:\s*(yes|no|auto|custom_schedule|custom_bedtime)\b", result, re.I)
        return match.group(1).lower() if match else None

    before = read_mode()
    if before is None:
        print("The firmware does not report the system theme. The \"My TV\" home menu stays dark.")
        return
    desired = mine["night_before"] if restore else "yes"
    if before != desired:
        if not restore and "night_before" not in mine:
            mine["night_before"] = before
            save_state(state)
        sh(serial, "cmd uimode night " + desired)
        if read_mode() != desired:
            print("The firmware did not accept the system theme change.")
            return
    if restore:
        mine.pop("night_before")
        save_state(state)
    print("System theme: " + ("previous mode restored." if restore else "dark."))


def cmd_dark(args):
    set_dark(connect(args.target), args.restore)


MUSIC_PKG = "com.apple.android.music"
MUSIC_ORIENTATION_CHANGE = "310816437"


def music_window_state(serial):
    if sh(serial, "getprop ro.build.version.sdk").strip() == "30":
        value = sh(serial, "settings get global enable_freeform_support").strip()
        return {"freeform": value} if value in ("null", "0", "1") else None
    display = sh(serial, "wm get-ignore-orientation-request")
    rotation = re.search(r"ignoreOrientationRequest (true|false) for displayId=0", display)
    if not rotation:
        return None
    change = sh(serial, "dumpsys platform_compat | grep 'ChangeId(" + MUSIC_ORIENTATION_CHANGE + ";'")
    if "name=OVERRIDE_ANY_ORIENTATION_TO_USER;" not in change:
        return None
    raw = re.search(r"rawOverrides=\{([^}]*)\}", change)
    override = re.search(r"(?:^|,\s*)com\.apple\.android\.music=(true|false)(?:,|$)",
                         raw.group(1)) if raw else None
    return {"display": rotation.group(1), "app": override.group(1) if override else "default"}


def set_music_window(serial, restore=False):
    state = load_state()
    mine = state.setdefault(device_id(serial), {})
    key = "music_window_before"
    if restore and key not in mine:
        return
    current = music_window_state(serial)
    if current is None:
        if not restore:
            print("This firmware does not provide a verified landscape window mode for Apple Music.")
        return
    desired = mine[key] if restore else (
        {"freeform": "1"} if "freeform" in current else {"display": "true", "app": "true"})
    if current.keys() != desired.keys():
        print("The system has changed since install. The previous window settings are kept.")
        return
    if desired != current:
        if key not in mine:
            mine[key] = current
            save_state(state)
        if "freeform" in desired:
            value = desired["freeform"]
            sh(serial, "settings delete global enable_freeform_support" if value == "null" else
               "settings put global enable_freeform_support " + value)
        if "app" in desired and desired["app"] != current["app"]:
            action = {"true": "enable", "false": "disable", "default": "reset"}[desired["app"]]
            sh(serial, "am compat %s %s %s" % (action, MUSIC_ORIENTATION_CHANGE, MUSIC_PKG))
        if "display" in desired and desired["display"] != current["display"]:
            sh(serial, "wm set-ignore-orientation-request " + desired["display"])
        if music_window_state(serial) != desired:
            if restore:
                print("Could not restore the window mode. The original values are kept for another restore.")
            else:
                print("The system did not accept all window settings. Restoring the original values.")
                set_music_window(serial, restore=True)
            return
    if restore:
        mine.pop(key)
        save_state(state)
    print("Apple Music: " + ("original window mode restored." if restore else "landscape window enabled."))


def cmd_install(args):
    install_shell(args)
    # A slow TV may drop the remote helper enabling after a delay,
    # so check again at the very end.
    serial = connect(args.target)
    if not remote_helper_on(serial):
        set_remote_helper(serial, True)
    set_dark(serial)
    failed = []
    for label, filename, pkg in (("Apple Music", "AppleMusic.apk", "com.apple.android.music"),
                                 ("TV Bro", "TVBro.apk", "com.phlox.tvwebbrowser")):
        path = os.path.join(APPS_DIR, filename)
        if installed(serial, pkg):
            print(label + " is already installed.")
        elif os.path.isfile(path):
            install_app_files(serial, [path], expected_package=pkg)
            if not installed(serial, pkg):
                failed.append(label)
        else:
            print("For %s put the file in apps/%s and run install again." % (label, filename))
    if installed(serial, MUSIC_PKG):
        size = screen(serial)
        features = sh(serial, "pm list features").splitlines()
        tv = ("feature:android.software.leanback" in features
              or "tv" in sh(serial, "getprop ro.build.characteristics").strip().split(","))
        if tv or (size and size[0] > size[1] and sh(serial, "getprop ro.build.version.sdk").strip() == "30"):
            set_music_window(serial)
    video = os.path.join(APPS_DIR, "SmartTube.apk")
    if os.path.isfile(video) and not any(installed(serial, pkg) for pkg in
            ("com.google.android.youtube.tv", "org.smarttube.stable", "org.smarttube.beta",
             "com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta")):
        install_app_files(serial, [video], expected_package="org.smarttube.stable")
        if not installed(serial, "org.smarttube.stable"):
            print("The TV player for YouTube is not installed yet. Check the architecture or free space in the report.")
    if failed:
        sys.exit("The launcher is installed. Failed to install: " + ", ".join(failed))


def install_shell(args):
    apk = launcher_apk()
    serial = connect(args.target)
    dev = device_id(serial)
    state = load_state()
    mine = state.setdefault(dev, {})

    stock = current_home(serial)
    if not mine.get("stock_home"):
        if not stock or is_fallback_home(stock) or stock.startswith(SHELL_PKG + "/"):
            alternatives = [c for c in home_candidates(serial)
                            if not is_fallback_home(c) and not c.startswith(SHELL_PKG + "/")]
            stock = alternatives[0] if len(alternatives) == 1 else None
        if stock:
            mine["stock_home"] = stock
            save_state(state)
            print("Stock home screen: %s (remembered so it can be restored)" % stock)

    print("Installing the launcher…")
    out = adb(serial, "install", "--no-streaming", "-r", apk, timeout=180)
    if "Success" not in out:
        sys.exit(launcher_install_failure(out, args.target))

    # So the Bluetooth tile can show the connected phone's name. Android before 12
    # does not know this permission and returns an error; that is fine.
    sh(serial, "pm grant %s android.permission.BLUETOOTH_CONNECT" % SHELL_PKG)

    # The remote helper is needed for the pointer in Chrome and Apple Music. Its Home intercept
    # stays off; it is enabled below only if there is no other way.
    if set_remote_helper(serial, True):
        shell_flag(serial, "--ez cursor_enabled " + ("false" if mine.get("pointer_off") else "true"))
        print("Remote helper enabled.")
    else:
        print("Could not enable the remote helper. Check the TV's accessibility settings.")

    # Ask the system to treat us as the home screen. Different Android versions need different things.
    sh(serial, "cmd package set-home-activity " + SHELL_HOME)
    sh(serial, "cmd role add-role-holder --user 0 android.app.role.HOME " + SHELL_PKG)
    # Check the actual Home button, leaving the launcher that was just opened.
    sh(serial, "am start -W -a android.settings.SETTINGS")
    press_home(serial)

    if shell_in_front(serial):
        print("Done: the Home button opens our launcher.")
        return

    front = foreground(serial)
    if "ResolverActivity" in front:
        print("The TV is asking which home screen to use.")
        print("Choose \"My TV\" and \"Always\".")
        return

    stock_pkg = mine.get("stock_home", "").split("/")[0]
    if not args.replace and not args.guard:
        sh(serial, "am start -n " + SHELL_HOME)
        print("The launcher is installed and open, but Home still goes to the stock screen"
              + (" (%s)." % stock_pkg if stock_pkg else "."))
        print("There are two ways to fix this, both reversible with restore:")
        print("  --replace  disable the stock screen; also frees memory, the best option")
        print("  --guard    keep the stock screen, but open ours on top of it right away")
        return

    if args.replace:
        if not stock_pkg:
            print("Could not determine the stock home screen; not disabling blindly.")
        elif is_protected(stock_pkg):
            print("The stock home screen lives in system package %s; it must not be disabled." % stock_pkg)
        else:
            print("Disabling the stock home screen %s…" % stock_pkg)
            sh(serial, "pm disable-user --user 0 " + stock_pkg)
            press_home(serial)
            if shell_in_front(serial, wait=10):
                mine.setdefault("home_disabled", [])
                if stock_pkg not in mine["home_disabled"]:
                    mine["home_disabled"].append(stock_pkg)
                save_state(state)
                print("Done: the stock screen is disabled, Home opens our launcher.")
                print("To undo: python3 tools/tv.py restore " + args.target)
                return
            sh(serial, "pm enable " + stock_pkg)
            press_home(serial)
            print("Without the stock screen Home still did not open our launcher. Stock screen re-enabled.")
        print("Trying the fallback: intercepting the Home button…")

    was_on = remote_helper_on(serial)
    set_remote_helper(serial, True)
    shell_flag(serial, "--ez guard true")
    mine["guard"] = True
    save_state(state)
    time.sleep(2)
    # Check for real: go to Settings and press Home from there.
    sh(serial, "am start -a android.settings.SETTINGS")
    time.sleep(2)
    press_home(serial)
    if shell_in_front(serial, wait=10):
        print("Done: the stock screen stays, but Home opens ours on top of it right away.")
        print("To undo: python3 tools/tv.py restore " + args.target)
    else:
        shell_flag(serial, "--ez guard false")
        if not was_on:
            set_remote_helper(serial, False)
        mine["guard"] = False
        save_state(state)
        print("The intercept did not work and was turned off. The TV is as before;")
        print("the launcher is installed as a regular app \"My TV\" and opens from the stock menu.")


def cmd_restore(args):
    serial = connect(args.target)
    dev = device_id(serial)
    state = load_state()
    mine = state.get(dev, {})
    for pkg in mine.get("home_disabled", []):
        print("Re-enabling %s: %s" % (pkg, sh(serial, "pm enable " + pkg)))
    mine["home_disabled"] = []
    if mine.get("guard"):
        shell_flag(serial, "--ez guard false")
        mine["guard"] = False
        print("Home button intercept turned off.")
    if remote_helper_on(serial):
        set_remote_helper(serial, False)
        print("Remote helper (pointer) turned off. Turn it on again: tv.py pointer " + args.target)
    stock = mine.get("stock_home")
    if stock:
        sh(serial, "cmd package set-home-activity " + stock)
        sh(serial, "cmd role add-role-holder --user 0 android.app.role.HOME " + stock.split("/")[0])
    save_state(state)
    set_dark(serial, restore=True)
    set_music_window(serial, restore=True)
    press_home(serial)
    print("Current home screen: %s" % (current_home(serial) or "unknown"))
    print("The launcher stays installed as a regular app. To remove it completely:")
    print("  %s -s %s uninstall %s" % (adb_binary(), serial, SHELL_PKG))
