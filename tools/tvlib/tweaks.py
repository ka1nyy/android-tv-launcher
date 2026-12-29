"""`tv.py pointer`, `disable`/`enable`, `tune`/`untune`, `lowres`, `bench` and `shot`."""

import datetime
import os
import re
import subprocess
import sys
import time

from .device import (
    REPORTS, ROOT, SHELL_HOME, SHELL_PKG, WANTED_APPS, adb_binary, ask, connect, data_free_mb,
    device_id, installed, is_protected, load_state, save_state, screen, set_remote_helper, sh,
    shell_flag, shell_in_front,
)


DISABLE_LIST = os.path.join(ROOT, "tools", "disable-list.txt")

ANIMATION_KEYS = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")


def cmd_pointer(args):
    serial = connect(args.target)
    dev = device_id(serial)
    state = load_state()
    mine = state.setdefault(dev, {})
    if SHELL_PKG not in sh(serial, "pm list packages " + SHELL_PKG):
        sys.exit("The launcher is not installed. First: python3 tools/tv.py install " + args.target)

    if args.app:
        if args.yes == args.no:
            sys.exit("Pass one of: --yes (enable the pointer) or --no (disable it).")
        if "package:" + args.app not in sh(serial, "pm list packages " + args.app).split():
            sys.exit("The TV has no app " + args.app)
        shell_flag(serial, "--es %s %s" % ("pointer_on" if args.yes else "pointer_off", args.app))
        print("Pointer in %s: %s." % (args.app, "on" if args.yes else "off"))
        return

    if args.off:
        shell_flag(serial, "--ez cursor_enabled false")
        mine["pointer_off"] = True
        save_state(state)
        print("Cursor turned off. The Home button works as before.")
        return

    sdk = sh(serial, "getprop ro.build.version.sdk").strip()
    if sdk.isdigit() and int(sdk) < 24:
        sys.exit("The pointer needs Android 7.0 or newer, the TV is older (API %s)." % sdk)
    ok = set_remote_helper(serial, True)
    if ok:
        shell_flag(serial, "--ez cursor_enabled true")
    mine["pointer_off"] = not ok
    save_state(state)
    if not ok:
        sys.exit("Could not enable the remote helper: the firmware did not allow changing the setting.")
    print("Pointer enabled. It appears automatically in phone apps")
    print("(Chrome, Apple Music): arrows move, OK clicks, the page scrolls at the screen edge.")
    print("For a single app: the Menu button on its tile, or --app PACKAGE --yes / --no.")


def read_list(path):
    try:
        with open(path, encoding="utf-8") as f:
            rows = [l.split("#")[0].strip() for l in f]
    except OSError:
        sys.exit("List file not found: " + path)
    return [r for r in rows if r]


def cmd_disable(args):
    wanted = read_list(args.list or DISABLE_LIST)
    if not wanted:
        print("The list is empty. Add package names to tools/disable-list.txt (one per line).")
        return
    serial = connect(args.target)
    dev = device_id(serial)
    state = load_state()
    done = state.setdefault(dev, {}).setdefault("disabled", [])
    for pkg in wanted:
        if is_protected(pkg):
            print("  skipped  %s: system package, the TV may not work without it" % pkg)
            continue
        if not installed(serial, pkg):
            print("  missing  %s" % pkg)
            continue
        out = sh(serial, "pm disable-user --user 0 " + pkg)
        if "disabled" in out:
            if pkg not in done:
                done.append(pkg)
            save_state(state)
            print("  disabled %s" % pkg)
        else:
            print("  error    %s: %s" % (pkg, out.splitlines()[-1] if out else "no response"))
    print("To undo everything: python3 tools/tv.py enable " + args.target)


def cmd_enable(args):
    serial = connect(args.target)
    dev = device_id(serial)
    state = load_state()
    done = state.get(dev, {}).get("disabled", [])
    if not done:
        print("According to the records, this script has not disabled anything here.")
        return
    for pkg in list(done):
        out = sh(serial, "pm enable " + pkg)
        if "enabled" in out:
            done.remove(pkg)
            save_state(state)
            print("  enabled  %s" % pkg)
        else:
            print("  error    %s: %s" % (pkg, out.splitlines()[-1] if out else "no response"))


def cmd_tune(args):
    serial = connect(args.target)
    dev = device_id(serial)
    state = load_state()
    mine = state.setdefault(dev, {})

    saved = mine.setdefault("animations", {})
    for key in ANIMATION_KEYS:
        old = sh(serial, "settings get global " + key).strip()
        saved.setdefault(key, old)
        sh(serial, "settings put global %s 0" % key)
    save_state(state)
    print("1. System animations are off: windows and menus open instantly.")

    free = data_free_mb(serial)
    if free is None or free < 800:
        print("2. Storage: %s. Skipping app precompilation so storage does not fill up."
              % ("could not measure" if free is None else "%d MB free" % free))
        return
    print("2. %d MB free. App caches kept." % free)

    # ART picks frequently used methods from the app profile.
    targets = [SHELL_PKG] + [v for _, variants in WANTED_APPS for v in variants]
    targets = [pkg for pkg in targets if installed(serial, pkg)]
    done = mine.setdefault("compiled", [])
    print("3. Preparing apps for fast startup (several minutes each on a slow TV):")
    for pkg in targets:
        remaining = data_free_mb(serial)
        if remaining is None or remaining < 800:
            print("   Skipping the remaining packages to keep spare storage.")
            break
        print("   %s…" % pkg, end=" ", flush=True)
        out = sh(serial, "cmd package compile -m speed-profile " + pkg, timeout=1800)
        if "Success" in out:
            if pkg not in done:
                done.append(pkg)
            save_state(state)
            print("done")
        else:
            print("failed (%s)" % (out.splitlines()[-1][:90] if out else "no response"))
    print("To undo: python3 tools/tv.py untune " + args.target)
    print("After installing new apps, run tune again to prepare them too.")


def cmd_untune(args):
    serial = connect(args.target)
    dev = device_id(serial)
    state = load_state()
    mine = state.get(dev, {})
    saved = mine.get("animations", {})
    compiled = mine.get("compiled", [])
    if not saved and not compiled:
        print("According to the records, this script has not tuned anything here.")
        return
    for key, old in saved.items():
        if re.match(r"^[\d.]+$", old):
            sh(serial, "settings put global %s %s" % (key, old))
        else:
            sh(serial, "settings delete global " + key)
    for pkg in compiled:
        sh(serial, "cmd package compile --reset " + pkg, timeout=600)
    mine["animations"] = {}
    mine["compiled"] = []
    save_state(state)
    print("Animations and app startup mode restored.")


def cmd_lowres(args):
    serial = connect(args.target)
    dev = device_id(serial)
    state = load_state()
    mine = state.setdefault(dev, {})

    if args.reset:
        sh(serial, "wm size reset")
        sh(serial, "wm density reset")
        mine["lowres"] = False
        save_state(state)
        print("Display size restored to factory default.")
        return

    cur = screen(serial)
    if not cur:
        sys.exit("Could not determine the screen size.")
    w, h, d = cur
    if max(w, h) <= 1280:
        print("The system already renders the UI at %dx%d; nothing to reduce." % (w, h))
        return
    k = 1280.0 / max(w, h)
    nw, nh, nd = int(round(w * k)), int(round(h * k)), max(120, int(round(d * k)))
    print("The UI currently renders at %dx%d. Switching to %dx%d: %.1fx less work for the CPU."
          % (w, h, nw, nh, float(w * h) / (nw * nh)))
    print("Video in most apps stays at full quality, but this depends on the TV.")
    sh(serial, "wm size %dx%d" % (nw, nh))
    sh(serial, "wm density %d" % nd)
    if ask("Look at the TV: does the picture fill the screen and is everything readable? [y/n]", 40):
        mine["lowres"] = True
        save_state(state)
        print("Kept. To undo: python3 tools/tv.py lowres %s --reset" % args.target)
    else:
        sh(serial, "wm size %dx%d" % (w, h))
        sh(serial, "wm density %d" % d)
        print("Previous display size restored.")


def parse_gfx(text):
    """From "dumpsys gfxinfo": frame count, janky frames, frame time (ms) at the 50th and 90th percentile."""
    def num(pattern):
        m = re.search(pattern, text)
        return int(m.group(1)) if m else None
    frames = num(r"Total frames rendered:\s*(\d+)")
    if not frames:
        return None
    return {"frames": frames, "janky": num(r"Janky frames:\s*(\d+)") or 0,
            "p50": num(r"50th percentile:\s*(\d+)ms"), "p90": num(r"90th percentile:\s*(\d+)ms")}


def cmd_bench(args):
    serial = connect(args.target)
    if args.effects:
        shell_flag(serial, "--es effects " + args.effects)
        print("Effects: " + {"on": "on", "off": "off",
                             "auto": "the launcher decides from its own measurement"}[args.effects])
    else:
        sh(serial, "am start -n " + SHELL_HOME)
    if not shell_in_front(serial):
        sys.exit("The launcher did not come to the foreground; nothing to measure.")
    time.sleep(2)
    sh(serial, "dumpsys gfxinfo %s reset" % SHELL_PKG)
    print("Walking the home screen: 24 arrow presses…")
    for key in (["DPAD_DOWN"] * 3 + ["DPAD_UP"] * 3) * 4:
        sh(serial, "input keyevent " + key)
        time.sleep(0.35)
    got = parse_gfx(sh(serial, "dumpsys gfxinfo " + SHELL_PKG))
    if not got or got["p90"] is None:
        print("The TV does not report frame times (happens on Android 5). The launcher still measures")
        print("its speed itself and turns off the glow and shine if it cannot keep up.")
        return
    print("Android flagged %d of %d frames as janky (%d %%)."
          % (got["janky"], got["frames"], round(100.0 * got["janky"] / got["frames"])))
    print("90 %% of frames render within %d ms." % got["p90"])
    if got["frames"] < 60:
        print("Small sample. With the focus still, the launcher rarely redraws the screen.")


def cmd_shot(args):
    serial = connect(args.target)
    os.makedirs(REPORTS, exist_ok=True)
    path = os.path.join(REPORTS, "screen-%s.png" % datetime.datetime.now().strftime("%Y-%m-%d_%H%M%S"))
    with open(path, "wb") as f:
        subprocess.run([adb_binary(), "-s", serial, "exec-out", "screencap", "-p"], stdout=f, timeout=60)
    print("Screenshot: " + os.path.relpath(path, ROOT))
