"""`tv.py apps`: install APK files and split bundles (.apkm, .xapk, .apks) after compatibility checks."""

import glob
import os
import re
import shutil
import tempfile
import zipfile

from .device import (
    APPS_DIR, EXE, ROOT, adb, connect, data_free_mb, run, screen, sdk_dirs, serial_of, sh,
)


ABIS = ("arm64_v8a", "armeabi_v7a", "armeabi", "x86_64", "x86", "mips64", "mips")
DENSITIES = {"ldpi": 120, "mdpi": 160, "tvdpi": 213, "hdpi": 240, "xhdpi": 320,
             "xxhdpi": 480, "xxxhdpi": 640}
BUNDLES = (".apkm", ".xapk", ".apks", ".zip")
INSTALL_ERRORS = {
    "INSTALL_FAILED_OLDER_SDK": "the app needs a newer Android than the TV has; look for an older version",
    "INSTALL_FAILED_NO_MATCHING_ABIS": "the file is built for another CPU; get the variant for the TV's architecture",
    "INSTALL_FAILED_INSUFFICIENT_STORAGE": "not enough storage on the TV",
    "INSTALL_FAILED_UPDATE_INCOMPATIBLE": "this app is built into the firmware with a different signature; cannot install over it",
    "INSTALL_FAILED_VERSION_DOWNGRADE": "a newer version is already installed on the TV",
    "INSTALL_FAILED_MISSING_SPLIT": "this is only part of the app; get the full bundle (.apkm / .xapk) or a regular .apk",
    "INSTALL_FAILED_DEPRECATED_SDK_VERSION": "the app is too old for this Android",
    "INSTALL_PARSE_FAILED_NO_CERTIFICATES": "the file is corrupt or unsigned; download it again",
    "INSTALL_FAILED_INVALID_APK": "the file is corrupt; download it again",
    "INSTALL_FAILED_VERIFICATION_FAILURE": "the TV rejected the install (app verification); confirm on screen and retry",
    "INSTALL_FAILED_USER_RESTRICTED": "the firmware blocks network installs; enable \"Install via USB\" in Developer options",
}


def aapt_path():
    """aapt2 from the Android SDK, used to read what app a file contains."""
    for sdk in sdk_dirs():
        found = glob.glob(os.path.join(sdk, "build-tools", "*", "aapt2" + EXE))
        if found:
            return max(found, key=lambda p: [int(x) if x.isdigit() else 0
                                             for x in re.split(r"[.-]", p.split(os.sep)[-2])])
    return None


def parse_badging(out):
    """Parses "aapt2 dump badging" output."""
    info = {"pkg": "", "code": 0, "version": "", "split": "", "min_sdk": 1, "abis": [], "label": "",
            "tv": False}
    m = re.search(r"^package: (.*)$", out, re.M)
    if m:
        head = dict(re.findall(r"(\w+)='([^']*)'", m.group(1)))
        info["pkg"] = head.get("name", "")
        info["code"] = int(head.get("versionCode") or 0)
        info["version"] = head.get("versionName", "")
        info["split"] = head.get("split", "")
    m = re.search(r"^(?:sdkVersion|minSdkVersion):'(\d+)'", out, re.M)
    if m:
        info["min_sdk"] = int(m.group(1))
    for key in ("native-code", "alt-native-code"):
        m = re.search(r"^%s: (.*)$" % key, out, re.M)
        if m:
            info["abis"] += re.findall(r"'([^']+)'", m.group(1))
    m = re.search(r"^application-label-ru:'([^']*)'", out, re.M) \
        or re.search(r"^application-label:'([^']*)'", out, re.M)
    if m:
        info["label"] = m.group(1)
    info["tv"] = "leanback-launchable-activity" in out
    return info


def apk_info(aapt, path):
    if not aapt:
        return None
    out = run([aapt, "dump", "badging", path], timeout=120)
    info = parse_badging(out)
    return info if info["pkg"] else None


def split_kind(name):
    """What kind of split: ("abi", "arm64_v8a"), ("dpi", "xhdpi"), ("lang", "ru") or ("main", "")."""
    m = re.search(r"(?:^|[._])config\.([A-Za-z0-9_]+)$", name)
    if not m:
        return "main", ""
    tag = m.group(1)
    if tag in ABIS:
        return "abi", tag
    if tag in DENSITIES or tag == "nodpi":
        return "dpi", tag
    return "lang", tag


def choose_splits(parts, abis, density, langs):
    """
    Picks the splits this TV needs from an app bundle.
    parts: list of (split name, path); abis: TV architectures in order of preference.
    Returns (paths, rejection reason or None).
    """
    keep, by_group = [], {}
    for name, path in parts:
        kind, tag = split_kind(name)
        if kind == "main":
            keep.append(path)
        else:
            # Splits of separate modules ("module.config.arm64_v8a") are picked within their own group.
            group = re.sub(r"(?:^|[._])config\.[A-Za-z0-9_]+$", "", name)
            by_group.setdefault((group, kind), []).append((tag, path))
    want_abis = [a.replace("-", "_") for a in abis]
    for (group, kind), items in sorted(by_group.items()):
        tags = dict(items)
        if kind == "abi":
            pick = next((a for a in want_abis if a in tags), None)
            if pick is None:
                return [], "the bundle has no split for the TV's CPU (%s), only: %s" % (
                    ", ".join(abis), ", ".join(sorted(tags)))
            keep.append(tags[pick])
        elif kind == "dpi":
            known = sorted((DENSITIES[t], t) for t in tags if t in DENSITIES)
            if known:
                # Nearest density not below the screen's; if none, the largest available.
                pick = next((t for d, t in known if d >= density), known[-1][1])
                keep.append(tags[pick])
            if "nodpi" in tags:
                keep.append(tags["nodpi"])
        else:
            keep += [p for t, p in items if t.split("_")[0].lower() in langs]
    return keep, None


def unpack_bundle(path, where):
    """Unpacks a bundle (.apkm/.xapk/.apks) and returns the paths of the .apk files inside."""
    out = []
    with zipfile.ZipFile(path) as z:
        for n in z.namelist():
            if n.lower().endswith(".apk") and not n.startswith("__MACOSX"):
                target = os.path.join(where, os.path.basename(n))
                with z.open(n) as src, open(target, "wb") as dst:
                    shutil.copyfileobj(src, dst)
                out.append(target)
    return sorted(out)


def launcher_install_failure(out, target):
    """What to tell the user when the launcher APK itself does not install."""
    if "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in out:
        return ("The TV already has HomeTV signed with a different key (INSTALL_FAILED_UPDATE_INCOMPATIBLE).\n"
                "Either put the original keys/hometv.jks back and rebuild, or remove the old copy first:\n"
                "  python3 tools/tv.py restore %s\n"
                "  adb -s %s uninstall com.hometv.shell" % (target, serial_of(target)))
    return "Install failed: " + explain_install(out)


def explain_install(out):
    for code, text in INSTALL_ERRORS.items():
        if code in out:
            return "%s (%s)" % (text, code)
    tail = [l for l in out.splitlines() if l.strip()]
    return tail[-1] if tail else "no response from the TV"


def cmd_apps(args):
    folder = os.path.abspath(args.folder or APPS_DIR)
    os.makedirs(folder, exist_ok=True)
    files = sorted(f for f in glob.glob(os.path.join(folder, "*"))
                   if f.lower().endswith((".apk",) + BUNDLES))
    if not files:
        print("No app files in %s." % os.path.relpath(folder, ROOT))
        print("Put .apk files (or .apkm / .xapk / .apks bundles) there and run the command again.")
        return

    install_app_files(connect(args.target), files, check=args.check, force=args.force)


def install_app_files(serial, files, check=False, force=False, expected_package=None):
    sdk = int(sh(serial, "getprop ro.build.version.sdk").strip() or 0)
    abis = [a for a in sh(serial, "getprop ro.product.cpu.abilist").strip().split(",") if a] \
        or [a for a in (sh(serial, "getprop ro.product.cpu.abi").strip(),
                        sh(serial, "getprop ro.product.cpu.abi2").strip()) if a]
    scr = screen(serial)
    density = scr[2] if scr else 320
    locale = (sh(serial, "getprop persist.sys.locale").strip()
              or sh(serial, "getprop ro.product.locale").strip() or "ru")
    langs = {"ru", "en", "kk", locale.split("-")[0].split("_")[0].lower()}
    aapt = aapt_path()
    print("TV: Android API %d, CPU %s, screen density %d" % (sdk, "/".join(abis), density))
    if not aapt:
        print("aapt2 not found; cannot check the files in advance, just trying to install.")

    done = failed = skipped = 0
    with tempfile.TemporaryDirectory() as tmp:
        for path in files:
            name = os.path.basename(path)
            print("\n" + name)
            if path.lower().endswith(BUNDLES):
                where = os.path.join(tmp, re.sub(r"\W+", "_", name))
                os.makedirs(where, exist_ok=True)
                try:
                    apks = unpack_bundle(path, where)
                except (zipfile.BadZipFile, OSError) as e:
                    print("  cannot be opened as an archive: %s" % e)
                    failed += 1
                    continue
                if not apks:
                    print("  no .apk files inside")
                    failed += 1
                    continue
            else:
                apks = [path]

            infos = {p: apk_info(aapt, p) for p in apks}
            base = next((p for p in apks if infos[p] and not infos[p]["split"]), None)
            if len(apks) > 1:
                parts = [((infos[p]["split"] if infos[p] else
                           re.sub(r"^split_|\.apk$", "", os.path.basename(p))), p)
                         for p in apks if p != base]
                if base is None:
                    named = [p for p in apks if os.path.basename(p).lower() == "base.apk"]
                    base = named[0] if named else None
                    parts = [x for x in parts if x[1] != base]
                if base is None:
                    print("  could not find the base split in the bundle")
                    failed += 1
                    continue
                chosen, why = choose_splits(parts, abis, density, langs)
                if why:
                    print("  not compatible: " + why)
                    skipped += 1
                    continue
                to_install = [base] + chosen
            else:
                to_install = apks

            info = infos.get(to_install[0])
            size_mb = sum(os.path.getsize(p) for p in to_install) / 1048576.0
            if aapt and not info:
                print("  not readable as an app; the file is corrupt or incompletely downloaded")
                failed += 1
                continue
            if expected_package and (not info or info["pkg"] != expected_package):
                print("  could not confirm package " + expected_package + " in this file")
                failed += 1
                continue
            if info:
                print("  %s: %s, version %s%s" % (info["label"] or info["pkg"], info["pkg"],
                                                 info["version"] or "?",
                                                 ", made for TV" if info["tv"] else ""))
                if info["min_sdk"] > sdk:
                    print("  not compatible: needs Android API %d or newer, the TV has API %d"
                          % (info["min_sdk"], sdk))
                    skipped += 1
                    continue
                native = set(info["abis"])
                for p in to_install[1:]:
                    native |= set(infos[p]["abis"]) if infos.get(p) else set()
                if native and not native & set(abis):
                    print("  not compatible: the file is built for %s, the TV's CPU is %s"
                          % (", ".join(sorted(native)), ", ".join(abis)))
                    skipped += 1
                    continue
                have = re.search(r"versionCode=(\d+)", sh(serial, "dumpsys package %s | grep versionCode"
                                                                  % info["pkg"]))
                if have and int(have.group(1)) >= info["code"] > 0 and not force:
                    print("  this or a newer version is already installed; skipping")
                    skipped += 1
                    continue
            free = data_free_mb(serial)
            need = int(size_mb * 2.5) + 150
            if free is not None and free < need:
                print("  not enough space: needs about %d MB, %d MB free" % (need, free))
                skipped += 1
                continue
            if len(to_install) > 1:
                print("  splits in the bundle: %d, installing %d (%.0f MB)" % (len(apks), len(to_install), size_mb))
            if check:
                print("  compatible (%.0f MB)" % size_mb)
                done += 1
                continue

            print("  installing, %.0f MB… this takes a few minutes on a slow TV" % size_mb)
            if len(to_install) > 1:
                out = adb(serial, "install-multiple", "-r", *to_install, timeout=3600)
            else:
                out = adb(serial, "install", "--no-streaming", "-r", to_install[0], timeout=3600)
            if "Success" in out:
                print("  done")
                done += 1
            else:
                print("  failed: " + explain_install(out))
                failed += 1

    print("\n%s: %d, skipped: %d, errors: %d" % ("Compatible" if check else "Installed",
                                                  done, skipped, failed))
    if done and not check:
        print("YouTube, the browser and Apple Music appear on the home screen automatically; the rest is under \"All apps\".")
        print("To make new apps start faster: python3 tools/tv.py tune " + serial)
