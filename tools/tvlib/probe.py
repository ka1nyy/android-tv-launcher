"""`tv.py probe`: read-only report on what the TV is and what runs on it."""

import concurrent.futures
import datetime
import os
import re
import socket

from .device import (
    REPORTS, ROOT, WANTED_APPS, connect, current_home, data_free_mb, home_candidates, is_protected,
    screen, sh,
)
from .find import airplay_devices, describe, ssdp


# Screen mirroring apps and services (AirPlay, Miracast and the like). Do not disable them
# if you need screen mirroring from an iPhone or Mac.
CAST = r"airplay|miracast|(^|\.)cast|tvcast|mirror|screenshare|smartshare|dlna|hpplay|lebo|wfd|multiscreen"

# Open ports hint at the system even when debugging is off.
PORTS = {
    5555: "Android network debugging (ADB)",
    6466: "Android TV / Google TV remote",
    6467: "Android TV / Google TV remote",
    8008: "Google Cast",
    8009: "Google Cast",
    8443: "Google Cast",
    7000: "AirPlay",
    6095: "Xiaomi TV control",
    3000: "LG webOS",
    3001: "LG webOS",
    8001: "Samsung Tizen",
    8002: "Samsung Tizen",
    36669: "Hisense VIDAA",
    1925: "Philips",
    8060: "Roku",
    80: "web server",
    443: "web server (HTTPS)",
    8080: "web server",
    22: "SSH",
    23: "Telnet",
}

# Guess what a package does from its name. This is a hint of what to look at, not a verdict.
HINTS = [
    (CAST, "screen mirroring from a phone; do NOT disable if you need AirPlay"),
    (r"(^|\.)(ad|ads|adsdk|adservice\w*|advert\w*)(\.|$)|systemadsolution", "ads"),
    (r"analytic|statist|(^|\.)stats?(\.|$)|track|telemetry|datacollect|bigdata|logservice|"
     r"(^|\.)log(\.|$)|report|feedback", "analytics / telemetry"),
    (r"(^|\.)acr(\.|$)|recogni", "on-screen content recognition"),
    (r"voice|speech|assistant|xiaoai|(^|\.)mic(\.|$)", "voice and microphone"),
    (r"push|(^|\.)msg(\.|$)|message", "push notifications from the vendor"),
    (r"market|appstore|(^|\.)store(\.|$)|shop|mall|(^|\.)pay|vip|member|account",
     "store, payments, account"),
    (r"(^|\.)ota(\.|$)|upgrade|update", "firmware updates (disable with care)"),
    (r"tvhome|launcher|(^|\.)home(\.|$)|desktop", "home screen"),
]


def scan_ports(ip):
    def check(port):
        s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        s.settimeout(1.5)
        try:
            return port if s.connect_ex((ip, port)) == 0 else None
        except OSError:
            return None
        finally:
            s.close()

    with concurrent.futures.ThreadPoolExecutor(max_workers=len(PORTS)) as pool:
        return sorted(p for p in pool.map(check, PORTS) if p)


def guess_system(open_ports):
    if 5555 in open_ports:
        return "Android, network debugging already enabled"
    if 6466 in open_ports or 6467 in open_ports:
        return "Android TV / Google TV (debugging not enabled yet)"
    if 6095 in open_ports:
        return "Xiaomi TV, Android inside (debugging not enabled yet)"
    if 3000 in open_ports or 3001 in open_ports:
        return "LG webOS: not Android, the launcher cannot be installed"
    if 8001 in open_ports or 8002 in open_ports:
        return "Samsung Tizen: not Android, the launcher cannot be installed"
    if 36669 in open_ports:
        return "Hisense VIDAA: not Android, the launcher cannot be installed"
    if 8060 in open_ports:
        return "Roku: not Android, the launcher cannot be installed"
    if 8008 in open_ports or 8009 in open_ports:
        return "most likely Android (has Google Cast)"
    return "cannot tell from the ports: need debugging or a photo of the \"About\" screen"


def parse_props(text):
    return dict(re.findall(r"^\[([^\]]+)\]: \[(.*)\]$", text, re.M))


def packages(serial, flag=""):
    out = sh(serial, "pm list packages " + flag)
    return sorted(l[8:].strip() for l in out.splitlines() if l.startswith("package:"))


def top_memory(text, limit=15):
    """The most memory-hungry processes from "dumpsys meminfo": list of (MB, name)."""
    block = None
    for kind in ("PSS", "RSS"):
        m = re.search(r"Total %s by process:\n(.*?)\n\s*\n" % kind, text, re.S)
        if m:
            block = m.group(1)
            break
    if not block:
        return []
    out = []
    for line in block.splitlines():
        m = re.match(r"\s*([\d,]+)\s*(?:K|kB):\s+(\S+)", line)
        if m:
            out.append((int(m.group(1).replace(",", "")) // 1024, m.group(2)))
    return out[:limit]


def parse_webview(update_dump, package_dumps=""):
    """The built-in WebView: (package, version) or None."""
    m = re.search(r"Current WebView package \(name, version\): \(([\w.]+), ([^)]+)\)", update_dump)
    if m:
        return m.group(1), m.group(2)
    # Android 6 and older: no webviewupdate service, so look at the packages themselves.
    m = re.search(r"Package \[(com\.(?:google\.)?android\.webview)\].*?versionName=(\S+)",
                  package_dumps, re.S)
    return (m.group(1), m.group(2)) if m else None


def hint_for(pkg):
    low = pkg.lower()
    return [why for pattern, why in HINTS if re.search(pattern, low)]


def cmd_probe(args):
    target = args.target
    is_ip = re.match(r"^\d+\.\d+\.\d+\.\d+$", target)
    adb_open = True
    airplay = None  # None: not checked (e.g. emulator)

    if is_ip:
        print("Checking %s…" % target)
        open_ports = scan_ports(target)
        if open_ports:
            print("Open ports:")
            for p in open_ports:
                print("  %-6d %s" % (p, PORTS[p]))
        else:
            print("No known port answers. Is the TV on and on this network?")
        print("Looks like: " + guess_system(open_ports))
        for url in sorted(ssdp(target).get(target, [])):
            info = describe(url)
            if info:
                print("Identifies as: " + ", ".join("%s" % v for v in info.values()))
                break
        adb_open = 5555 in open_ports
        airplay = 7000 in open_ports or target in airplay_devices()
        print("Screen mirroring from iPhone and Mac (AirPlay): "
              + ("TV already supports it" if airplay else "not seen yet"))

    if not adb_open:
        print("\nNetwork debugging is off, so a detailed report cannot be taken.")
        print("Enable it on the TV: Settings → About → press \"Build number\" 7 times,")
        print("then \"Developer options\" → \"USB debugging\" / \"Network debugging\". Then run probe again.")
        return

    serial = connect(target)
    props_text = sh(serial, "getprop")
    props = parse_props(props_text)

    def prop(*names):
        for n in names:
            if props.get(n):
                return props[n]
        return "?"

    brand = prop("ro.product.brand", "ro.product.manufacturer")
    model = prop("ro.product.model")
    stamp = datetime.datetime.now().strftime("%Y-%m-%d_%H%M")
    safe = re.sub(r"[^\w.-]+", "-", "%s-%s" % (brand, model)).strip("-")
    out_dir = os.path.join(REPORTS, "%s_%s" % (stamp, safe))
    os.makedirs(out_dir, exist_ok=True)

    def save(name, text):
        with open(os.path.join(out_dir, name), "w", encoding="utf-8") as f:
            f.write(text + "\n")

    board_fields = (
        ("Manufacturer", "ro.product.manufacturer"), ("Model", "ro.product.model"),
        ("Device", "ro.product.device"), ("Android board", "ro.product.board"),
        ("Platform", "ro.board.platform"), ("SoC", "ro.soc.model"),
        ("Hardware revision", "ro.boot.hardware.revision"), ("SKU", "ro.boot.hardware.sku"),
        ("Build fingerprint", "ro.build.fingerprint"), ("Software version", "ro.build.display.id"),
        ("Bootloader", "ro.bootloader"), ("Verified Boot", "ro.boot.verifiedbootstate"),
        ("Slot", "ro.boot.slot_suffix"))
    board = ["# Data for finding the factory image", ""]
    board.extend(f"- {label} — {prop(key)}" for label, key in board_fields)
    board.extend(["", "A ? means the firmware did not report the value.",
                  "The Android board name may differ from the marking on the board.",
                  "The seller should confirm the board revision, panel model, image and recovery method."])
    save("firmware.md", "\n".join(board))

    print("\nTaking the report (nothing is changed on the TV)…")
    all_pkgs = packages(serial)
    sys_pkgs = set(packages(serial, "-s"))
    user_pkgs = packages(serial, "-3")
    off_pkgs = packages(serial, "-d")
    home = current_home(serial)
    homes = home_candidates(serial)
    has_su = sh(serial, "which su").strip().startswith("/")

    print("Checking what uses memory (up to a minute on a slow TV)…")
    meminfo = sh(serial, "dumpsys meminfo", timeout=300)
    hogs = top_memory(meminfo)
    mem = dict(re.findall(r"^(\w+):\s+(\d+) kB", sh(serial, "cat /proc/meminfo"), re.M))
    mem_total = int(mem.get("MemTotal", 0)) // 1024
    mem_free = int(mem.get("MemAvailable", mem.get("MemFree", 0))) // 1024
    bluetooth = sh(serial, "dumpsys bluetooth_manager", timeout=120)
    bt_props = "\n".join(l for l in props_text.splitlines() if re.search(r"a2dp|bluetooth", l, re.I))
    # "TV as a speaker" mode exists only if the firmware enables Bluetooth audio sink.
    bt_sink = ("A2dpSink" in bluetooth
               or props.get("bluetooth.profile.a2dp.sink.enabled") == "true")
    have = set(all_pkgs)
    cores = sh(serial, "ls -d /sys/devices/system/cpu/cpu[0-9]* 2>/dev/null | wc -l").strip()
    freq = sh(serial, "cat /sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq 2>/dev/null").strip()
    gpu = sh(serial, "dumpsys SurfaceFlinger 2>/dev/null | grep 'GLES: ' | head -1")
    gpu = gpu.replace("GLES:", "").strip()
    scr = screen(serial)
    free_mb = data_free_mb(serial)
    cast_pkgs = [p for p in all_pkgs if re.search(CAST, p.lower())]
    abis = prop("ro.product.cpu.abilist", "ro.product.cpu.abi")
    webview = parse_webview(
        sh(serial, "dumpsys webviewupdate 2>/dev/null | head -40"),
        sh(serial, "dumpsys package com.google.android.webview | head -60; "
                   "dumpsys package com.android.webview | head -60"))
    webview_major = int(re.match(r"\d+", webview[1]).group(0)) if webview and re.match(r"\d+", webview[1]) else 0

    save("meminfo.txt", meminfo)
    save("bluetooth.txt", bt_props + "\n\n" + bluetooth)
    save("props.txt", props_text)
    save("packages-all.txt", sh(serial, "pm list packages -f"))
    save("packages-system.txt", "\n".join(sorted(sys_pkgs)))
    save("packages-user.txt", "\n".join(user_pkgs))
    save("packages-disabled.txt", "\n".join(off_pkgs))
    save("home.txt", "Current: %s\nAll home screens:\n%s" % (home, "\n".join(homes)))
    save("features.txt", sh(serial, "pm list features"))
    # Old ps does not understand -A and prints just a header; then use plain ps.
    save("processes.txt", sh(serial, 'if [ "$(ps -A 2>/dev/null | wc -l)" -gt 5 ]; then ps -A; else ps; fi'))
    save("services.txt", sh(serial, "dumpsys activity services", timeout=120))
    save("network.txt", sh(serial, "ip addr; echo; ip route; echo; getprop | grep -i dns; echo; "
                                   "settings get global private_dns_mode"))
    save("connections.txt", sh(serial, "ss -tunp 2>/dev/null || netstat -tunp 2>/dev/null || "
                                       "cat /proc/net/tcp"))
    save("storage.txt", sh(serial, "df -h 2>/dev/null || df"))
    save("tv-inputs.txt", sh(serial, "dumpsys tv_input 2>/dev/null | head -200"))
    save("screen.txt", sh(serial, "wm size; wm density"))

    suspects = []
    for p in all_pkgs:
        why = hint_for(p)
        if why and not is_protected(p):
            suspects.append((p, why, p in sys_pkgs, p in off_pkgs))

    api = prop("ro.build.version.sdk")
    locked = prop("ro.boot.flash.locked", "ro.boot.verifiedbootstate")
    lines = [
        "# TV report, %s" % stamp.replace("_", " "),
        "",
        "- Brand and model: %s %s (%s)" % (brand, model, prop("ro.product.device")),
        "- Android: %s (API %s), build %s" % (prop("ro.build.version.release"), api,
                                              prop("ro.build.display.id")),
        "- CPU: %s / %s, %s" % (prop("ro.board.platform"), prop("ro.hardware"),
                                     prop("ro.product.cpu.abi")),
        "- Firmware type: %s, keys %s" % (prop("ro.build.type"), prop("ro.build.tags")),
        "- Bootloader: %s" % locked,
        "- Root: %s" % ("probably yes (su found)" if has_su else "no"),
        "- Current home screen: %s" % (home or "unknown"),
        "- All home screens in the system: %s" % (", ".join(homes) or "—"),
        "- Apps: %d total, %d system, %d user-installed, %d disabled"
        % (len(all_pkgs), len(sys_pkgs), len(user_pkgs), len(off_pkgs)),
        "- Our launcher: %s" % ("compatible" if api.isdigit() and int(api) >= 21
                                 else "NOT compatible, needs Android 5.0 or newer"),
        "- Memory: %d MB total, %d MB free" % (mem_total, mem_free),
        "- CPU cores: %s%s; GPU: %s"
        % (cores or "?",
           ", up to %d MHz" % (int(freq) // 1000) if freq.isdigit() and int(freq) > 1000 else "",
           gpu or "?"),
        "- UI renders at: %s" % (
            "?" if not scr else "%dx%d, density %d%s" % (
                scr[0], scr[1], scr[2],
                " (can be lightened with the lowres command)" if max(scr[0], scr[1]) > 1280 else "")),
        "- Storage: %s free" % (
            "?" if free_mb is None else "%d MB%s" % (
                free_mb, " (low, this also causes lag)" if free_mb < 800 else "")),
        "- Screen mirroring from iPhone and Mac (AirPlay): %s" % (
            "not checked" if airplay is None
            else "TV already supports it" if airplay
            else "not seen yet, a receiver app will be needed"),
        "- Screen mirroring apps in the firmware: %s" % (
            ", ".join(cast_pkgs) + " (do not disable)" if cast_pkgs else "none found"),
        "- App files needed for: %s%s" % (
            abis, "" if "arm64-v8a" in abis or "x86_64" in abis
            else " (32-bit system, arm64 variants will not install)"),
        "- WebView: %s" % (
            "not found" if not webview else "%s %s%s" % (
                webview[0], webview[1],
                " (old: some apps and in-app web pages may not open)"
                if 0 < webview_major < 90 else "")),
        "- Google Play Store: %s; Google services: %s"
        % ("yes" if "com.android.vending" in have else "no",
           "yes" if "com.google.android.gms" in have else "no"),
        "- Music from a phone over Bluetooth (TV as a speaker): %s"
        % ("firmware supports it" if bt_sink else "not found in firmware"),
    ]
    for name, variants in WANTED_APPS:
        got = [v for v in variants if v in have]
        lines.append("- %s: %s" % (name, "installed (%s)" % ", ".join(got) if got else "not installed"))
    head_len = len(lines)
    lines += [
        "",
        "## What uses memory",
        "",
        "The main cause of lag with 1 GB RAM. The higher in the list and the less needed, the more worth disabling.",
        "",
    ]
    for mb, name in hogs:
        base = name.split(":")[0]
        note = "system, leave alone" if is_protected(base) or base in ("system", "surfaceflinger") \
            else ("; ".join(hint_for(base)) or "")
        lines.append("- %4d MB: `%s`%s" % (mb, name, " (" + note + ")" if note else ""))
    if not hogs:
        lines.append("- could not parse, see meminfo.txt")
    lines += [
        "",
        "## Worth a look (%d)" % len(suspects),
        "",
        "A hint based on the package name. Decide what to disable by reviewing this list.",
        "",
    ]
    for p, why, is_sys, is_off in suspects:
        tags = ["system" if is_sys else "user-installed"]
        if is_off:
            tags.append("already disabled")
        lines.append("- `%s` — %s (%s)" % (p, "; ".join(why), ", ".join(tags)))
    save("summary.md", "\n".join(lines))

    print("\n".join(lines[2:head_len]))
    if hogs:
        print("\nTop memory users:")
        for mb, name in hogs[:6]:
            print("  %4d MB  %s" % (mb, name))
    print("\nPackages suspicious by name: %d (listed in summary.md)" % len(suspects))
    print("Report: %s" % os.path.relpath(out_dir, ROOT))
