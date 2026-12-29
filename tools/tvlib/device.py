"""adb plumbing shared by every command: running adb, the saved state, home-screen and screen queries."""

import json
import os
import re
import select
import shutil
import subprocess
import sys
import time


ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
REPORTS = os.path.join(ROOT, "reports")
STATE = os.path.join(REPORTS, "state.json")

APPS_DIR = os.path.join(ROOT, "apps")

SHELL_PKG = "com.hometv.shell"
SHELL_HOME = SHELL_PKG + "/.HomeActivity"
# Remote helper: pointer for phone apps and the fallback Home button intercept.
REMOTE_HELPER = SHELL_PKG + "/" + SHELL_PKG + ".RemoteHelperService"

# Without these packages the TV may fail to boot or lose its settings, so they are never touched.
PROTECTED = {
    "android",
    "com.android.systemui",
    "com.android.settings",
    "com.android.tv.settings",
    "com.android.shell",
    "com.android.bluetooth",
    "com.android.packageinstaller",
    "com.google.android.packageinstaller",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.android.inputmethod.latin",
    "com.android.webview",
    "com.google.android.webview",
    "com.android.phone",
    "com.android.keychain",
    "com.android.location.fused",
    "com.android.externalstorage",
    SHELL_PKG,
}
PROTECTED_PREFIXES = ("com.android.providers.", "com.android.networkstack")

# Apps wanted on the home screen; the report lists which are already installed.
WANTED_APPS = [
    ("YouTube", ["com.google.android.youtube.tv", "com.google.android.youtube",
                 "org.smarttube.stable", "org.smarttube.beta", "com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta"]),
    ("Browser", ["com.phlox.tvwebbrowser", "com.android.chrome"]),
    ("Apple Music", ["com.apple.android.music"]),
]


def run(args, timeout=60):
    try:
        # stdin is closed: otherwise "adb shell" swallows what is typed in reply to the script's prompts.
        r = subprocess.run(args, capture_output=True, timeout=timeout, stdin=subprocess.DEVNULL)
        return (r.stdout + r.stderr).decode("utf-8", "replace").strip()
    except subprocess.TimeoutExpired:
        return "(no response within %d s)" % timeout


def sdk_dirs():
    """Where Android Studio puts the SDK on macOS, Linux and Windows."""
    dirs = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"),
            os.path.expanduser("~/Library/Android/sdk"), os.path.expanduser("~/Android/Sdk")]
    if os.environ.get("LOCALAPPDATA"):
        dirs.append(os.path.join(os.environ["LOCALAPPDATA"], "Android", "Sdk"))
    return [d for d in dirs if d and os.path.isdir(d)]


EXE = ".exe" if os.name == "nt" else ""


def adb_path():
    found = shutil.which("adb")
    if found:
        return found
    for sdk in [ROOT] + sdk_dirs():
        path = os.path.join(sdk, "platform-tools", "adb" + EXE)
        if os.path.exists(path):
            return path
    sys.exit("adb not found. Download SDK Platform-Tools and unpack them into %s:\n"
             "https://developer.android.com/tools/releases/platform-tools" % ROOT)


ADB = None


def adb_binary():
    """Path to adb, looked up once."""
    global ADB
    if ADB is None:
        ADB = adb_path()
    return ADB


def adb(serial, *args, timeout=60):
    cmd = [adb_binary()] + (["-s", serial] if serial else []) + list(args)
    return run(cmd, timeout)


def sh(serial, command, timeout=60):
    return adb(serial, "shell", command, timeout=timeout)


def serial_of(target):
    """192.168.1.50 → 192.168.1.50:5555; a ready serial (emulator-5554) is left as is."""
    if re.match(r"^\d+\.\d+\.\d+\.\d+$", target):
        return target + ":5555"
    return target


def connect(target):
    serial = serial_of(target)
    over_network = ":" in serial
    if over_network:
        adb(None, "connect", serial, timeout=15)
    asked = False
    deadline = time.time() + 90
    while time.time() < deadline:
        state = adb(serial, "get-state", timeout=10)
        if state.strip() == "device":
            return serial
        if "unauthorized" in state:
            if not asked:
                print("The TV is showing an \"Allow USB debugging?\" prompt.")
                print("Tick \"Always allow from this computer\" and press OK. Waiting…")
                asked = True
            if over_network:
                adb(None, "disconnect", serial, timeout=10)
                adb(None, "connect", serial, timeout=15)
        elif not asked:
            break
        time.sleep(3)
    sys.exit(
        "Could not connect to %s.\n"
        "On the TV: Settings → About → press \"Build number\" 7 times,\n"
        "then in the new \"Developer options\" section enable \"USB debugging\" / \"Network debugging\".\n"
        "The TV's address is under Settings → Network." % target
    )


def load_state():
    try:
        with open(STATE, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def save_state(state):
    os.makedirs(REPORTS, exist_ok=True)
    with open(STATE, "w", encoding="utf-8") as f:
        json.dump(state, f, ensure_ascii=False, indent=2)


def device_id(serial):
    """Stable TV name for state.json: the network address may change."""
    sn = sh(serial, "getprop ro.serialno").strip()
    return sn if re.match(r"^[\w.-]{4,}$", sn) else serial


def is_protected(pkg):
    return pkg in PROTECTED or pkg.startswith(PROTECTED_PREFIXES)


def installed(serial, pkg):
    return sh(serial, "pm path " + pkg).startswith("package:")


def brief_components(out):
    """Lines of the form "package/class" from "cmd package … --brief" output."""
    return [l.strip() for l in out.splitlines()
            if re.match(r"^\s*[\w.]+/[\w.$]+\s*$", l)]


def homes_from_resolver(text):
    """Home screens from "dumpsys package -f r", for Android 6 and older, which lack the cmd command."""
    found, comp, acts, cats = [], None, set(), set()

    def flush():
        if comp and "android.intent.action.MAIN" in acts \
                and {"android.intent.category.HOME", "android.intent.category.DEFAULT"} <= cats:
            found.append(comp)

    for line in text.splitlines():
        m = re.match(r"^\s+[0-9a-f]+ ([\w.]+/[\w.$]+) filter [0-9a-f]+", line)
        if m:
            flush()
            comp, acts, cats = m.group(1), set(), set()
            continue
        m = re.match(r'^\s+(Action|Category): "([^"]+)"', line)
        if m and comp:
            (acts if m.group(1) == "Action" else cats).add(m.group(2))
        elif comp and line.strip() and not line.startswith(" " * 10):
            flush()
            comp = None
    flush()
    return sorted(set(found))


def home_process(text):
    """The package the system currently treats as the home screen, from "dumpsys activity"."""
    m = re.search(r"mHomeProcess[=:]\s*ProcessRecord\{\S+ \d+:([\w.]+)", text)
    return m.group(1) if m else ""


def is_fallback_home(component):
    return component.split("/")[0] in ("com.android.settings", "com.android.tv.settings", "android")


def home_candidates(serial):
    out = brief_components(sh(serial, "cmd package query-activities --brief "
                                      "-a android.intent.action.MAIN -c android.intent.category.HOME"))
    if not out:
        out = homes_from_resolver(sh(serial, "dumpsys package -f r", timeout=120))
    return sorted(set(out))


def current_home(serial):
    lines = brief_components(sh(serial, "cmd package resolve-activity --brief "
                                        "-c android.intent.category.HOME -a android.intent.action.MAIN"))
    if lines:
        return lines[-1]
    # Android 6 and older: cannot ask directly, so work it out.
    real = [c for c in home_candidates(serial) if not is_fallback_home(c)]
    stock = [c for c in real if not c.startswith(SHELL_PKG + "/")]
    if len(real) == 1:
        return real[0]
    proc = home_process(sh(serial, "dumpsys activity processes | grep mHomeProcess"))
    for c in real:
        if c.split("/")[0] == proc:
            return c
    return stock[0] if len(stock) == 1 else ""


def screen(serial):
    """Size and density the system currently renders at: (width, height, density)."""
    sizes = re.findall(r"(\d+)x(\d+)", sh(serial, "wm size"))
    dens = re.findall(r"density: (\d+)", sh(serial, "wm density"))
    if not sizes or not dens:
        return None
    return int(sizes[-1][0]), int(sizes[-1][1]), int(dens[-1])


def data_free_mb(serial):
    """Free space on the TV in MB, or None if it could not be determined."""
    row = sh(serial, "df -k /data 2>/dev/null | tail -1").split()
    if len(row) >= 4 and row[3].isdigit():
        return int(row[3]) // 1024
    row = sh(serial, "df /data | tail -1").split()
    if len(row) >= 4:
        m = re.match(r"^([\d.]+)([KMG])$", row[3])
        if m:
            return int(float(m.group(1)) * {"K": 1.0 / 1024, "M": 1, "G": 1024}[m.group(2)])
    return None


def remote_helper_on(serial):
    cur = sh(serial, "settings get secure enabled_accessibility_services")
    return any(x.startswith(SHELL_PKG + "/") for x in cur.strip().split(":"))


def set_remote_helper(serial, on):
    """Turns the remote helper on or off without touching other services."""
    # Right after install the system does not know the new service yet and silently drops
    # its enabling (verified on the emulator). So enable it and check whether it stuck.
    for attempt in range(6 if on else 1):
        cur = sh(serial, "settings get secure enabled_accessibility_services").strip()
        items = [x for x in cur.split(":")
                 if x and x != "null" and not x.startswith(SHELL_PKG + "/")]
        if on:
            items.append(REMOTE_HELPER)
        if items:
            sh(serial, "settings put secure enabled_accessibility_services '%s'" % ":".join(items))
        else:
            sh(serial, "settings delete secure enabled_accessibility_services")
        if not on:
            break
        sh(serial, "settings put secure accessibility_enabled 1")
        time.sleep(2)
        if remote_helper_on(serial):
            break
    return remote_helper_on(serial) == on


def shell_flag(serial, *extras):
    """Passes a setting to the launcher. The launcher comes to the foreground."""
    return sh(serial, "am start -n %s %s" % (SHELL_HOME, " ".join(extras)))


def ask(prompt, seconds):
    """Prompt with a timeout: no answer counts as "no"."""
    print(prompt, end=" ", flush=True)
    if os.name == "nt":
        # select() cannot wait on a console in Windows: ask without a time limit.
        return input().strip().lower() in ("да", "д", "ага", "lf", "l", "y", "yes")
    try:
        ready, _, _ = select.select([sys.stdin], [], [], seconds)
    except (OSError, ValueError):
        ready = []
    if not ready:
        print("\nNo answer.")
        return False
    answer = sys.stdin.buffer.readline().decode("utf-8", "replace").strip().lower()
    # "lf" is "да" typed with the English keyboard layout.
    return answer in ("да", "д", "ага", "lf", "l", "y", "yes")


def foreground(serial):
    a = sh(serial, "dumpsys activity activities | grep -E 'ResumedActivity|mFocusedActivity'")
    b = sh(serial, "dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
    return a + "\n" + b


def shell_in_front(serial, wait=6):
    deadline = time.monotonic() + wait
    last_home = False
    while True:
        status = foreground(serial)
        focus = re.search(r"mCurrentFocus=Window[^\n]*", status)
        is_home = SHELL_PKG + "/" in (focus.group(0) if focus else status)
        if is_home and last_home:
            return True
        if time.monotonic() >= deadline:
            return False
        last_home = is_home
        time.sleep(0.4)
