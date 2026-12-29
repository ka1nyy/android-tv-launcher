#!/usr/bin/env python3
"""Build the launcher APK without Gradle.

Needs only the Android SDK (build-tools + one platform) and a JDK, both of which
ship with Android Studio. Works on macOS, Linux and Windows.

    python3 build.py            # dist/hometv.apk      (launcher)
    python3 build.py service    # dist/tv-service.apk  (standalone diagnostics app)
    python3 build.py all

The APK is signed with keys/hometv.jks. The key is created on the first build.
Keep it: Android installs an update only if it is signed with the same key.
"""

import argparse
import glob
import os
import re
import shutil
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
LAUNCHER = os.path.join(ROOT, "launcher")
DIST = os.path.join(ROOT, "dist")

MIN_SDK = 21  # Android 5.0, the first Android TV release
TARGET_SDK = 34

TARGETS = {
    "shell": {
        "manifest": os.path.join(LAUNCHER, "AndroidManifest.xml"),
        "sources": None,  # every file under launcher/src
        "version_code": 28,
        "version_name": "1.0.0",
        "output": "hometv.apk",
    },
    "service": {
        "manifest": os.path.join(LAUNCHER, "service", "AndroidManifest.xml"),
        "sources": [os.path.join(LAUNCHER, "src", "com", "hometv", "shell", name + ".java")
                    for name in ("DiagnosticsActivity", "DeviceInfo", "DeviceReport", "ReportServer")],
        "version_code": 4,
        "version_name": "1.3",
        "output": "tv-service.apk",
    },
}

KEYSTORE = os.environ.get("HOMETV_KEYSTORE", os.path.join(ROOT, "keys", "hometv.jks"))
KEY_ALIAS = os.environ.get("HOMETV_KEY_ALIAS", "hometv")
KEY_PASS = os.environ.get("HOMETV_KEY_PASS", "hometv-local")

WINDOWS = os.name == "nt"


def newest(sdk, folder):
    """The newest released build-tools or platform. Previews, such as android-38.0-beta1, do not count."""
    released = {}
    for name in os.listdir(os.path.join(sdk, folder)):
        version = re.fullmatch(r"(?:android-)?(\d+(?:\.\d+)*)", name)
        if version:
            released[tuple(int(n) for n in version.group(1).split("."))] = os.path.join(sdk, folder, name)
    if not released:
        sys.exit("No released %s in %s. Install them with Android Studio (SDK Manager)." % (folder, sdk))
    return released[max(released)]


def find_sdk():
    candidates = [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        os.path.expanduser("~/Library/Android/sdk"),
        os.path.expanduser("~/Android/Sdk"),
    ]
    if os.environ.get("LOCALAPPDATA"):
        candidates.append(os.path.join(os.environ["LOCALAPPDATA"], "Android", "Sdk"))
    for sdk in candidates:
        if sdk and os.path.isdir(os.path.join(sdk, "build-tools")) and os.path.isdir(os.path.join(sdk, "platforms")):
            return sdk
    sys.exit("Android SDK not found. Install it with Android Studio (SDK Manager) or set ANDROID_HOME.")


def find_java():
    """Return a JDK home: JAVA_HOME, the JDK bundled with Android Studio, or javac on PATH."""
    candidates = [os.environ.get("JAVA_HOME")]
    candidates += [
        "/Applications/Android Studio.app/Contents/jbr/Contents/Home",
        os.path.expanduser("~/android-studio/jbr"),
        "/opt/android-studio/jbr",
        r"C:\Program Files\Android\Android Studio\jbr",
    ]
    javac = shutil.which("javac")
    if javac:
        candidates.append(os.path.dirname(os.path.dirname(os.path.realpath(javac))))
    exe = "javac.exe" if WINDOWS else "javac"
    for home in candidates:
        if home and os.path.isfile(os.path.join(home, "bin", exe)):
            return home
    sys.exit("JDK not found. Install Android Studio or set JAVA_HOME.")


def tool(directory, name):
    """Build tools are binaries on Unix, and .exe or .bat files on Windows."""
    for suffix in ([".exe", ".bat"] if WINDOWS else [""]):
        path = os.path.join(directory, name + suffix)
        if os.path.isfile(path):
            return path
    sys.exit("%s not found in %s" % (name, directory))


def run(*args):
    subprocess.run([str(a) for a in args], check=True)


def ensure_keystore(keytool):
    if os.path.isfile(KEYSTORE):
        return
    os.makedirs(os.path.dirname(KEYSTORE), exist_ok=True)
    run(keytool, "-genkeypair", "-keystore", KEYSTORE, "-storepass", KEY_PASS, "-keypass", KEY_PASS,
        "-alias", KEY_ALIAS, "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
        "-dname", "CN=Home TV")
    print("Created signing key: " + os.path.relpath(KEYSTORE, ROOT))


def argfile(path, items, quote):
    """Long file lists go through an @argfile (Windows limits the command line to 32 KB).

    javac splits an argfile on whitespace and honours quotes; d8 reads one argument per line.
    """
    with open(path, "w", encoding="utf-8") as f:
        for item in items:
            item = item.replace("\\", "/")
            f.write(('"%s"' % item if quote else item) + "\n")
    return "@" + path


def link_resources(name, aapt2, android_jar, out, apk):
    """Package resources, assets and the manifest into apk; write R.java under out/gen."""
    spec = TARGETS[name]
    resources = os.path.join(out, "res.zip")
    run(aapt2, "compile", "--dir", os.path.join(LAUNCHER, "res"), "-o", resources)
    run(aapt2, "link", "-o", apk, "-I", android_jar, "--manifest", spec["manifest"],
        "-A", os.path.join(LAUNCHER, "assets"), "--java", os.path.join(out, "gen"),
        "--custom-package", "com.hometv.shell",
        "--min-sdk-version", MIN_SDK, "--target-sdk-version", TARGET_SDK,
        "--version-code", spec["version_code"], "--version-name", spec["version_name"], resources)


def build(name, sdk, java_home):
    spec = TARGETS[name]
    build_tools = newest(sdk, "build-tools")
    android_jar = os.path.join(newest(sdk, "platforms"), "android.jar")
    lambda_stubs = os.path.join(build_tools, "core-lambda-stubs.jar")
    javac = os.path.join(java_home, "bin", "javac.exe" if WINDOWS else "javac")
    keytool = os.path.join(java_home, "bin", "keytool.exe" if WINDOWS else "keytool")
    aapt2, d8 = tool(build_tools, "aapt2"), tool(build_tools, "d8")
    zipalign, apksigner = tool(build_tools, "zipalign"), tool(build_tools, "apksigner")

    ensure_keystore(keytool)
    out = os.path.join(ROOT, "build", name)
    shutil.rmtree(out, ignore_errors=True)
    for sub in ("gen", "classes", "dex"):
        os.makedirs(os.path.join(out, sub))
    os.makedirs(DIST, exist_ok=True)
    unaligned = os.path.join(out, "unaligned.apk")

    link_resources(name, aapt2, android_jar, out, unaligned)

    sources = spec["sources"]
    if sources is None:
        sources = glob.glob(os.path.join(LAUNCHER, "src", "**", "*.java"), recursive=True)
    sources = sources + glob.glob(os.path.join(out, "gen", "**", "*.java"), recursive=True)
    run(javac, "-nowarn", "-Xlint:-options", "-source", "8", "-target", "8", "-encoding", "UTF-8",
        "-bootclasspath", os.pathsep.join([android_jar, lambda_stubs]),
        "-d", os.path.join(out, "classes"), argfile(os.path.join(out, "sources.txt"), sources, quote=True))

    classes = glob.glob(os.path.join(out, "classes", "**", "*.class"), recursive=True)
    run(d8, "--release", "--min-api", MIN_SDK, "--lib", android_jar,
        "--output", os.path.join(out, "dex"), argfile(os.path.join(out, "classes.txt"), classes, quote=False))

    with zipfile.ZipFile(unaligned, "a", zipfile.ZIP_DEFLATED) as apk:
        apk.write(os.path.join(out, "dex", "classes.dex"), "classes.dex")
    aligned = os.path.join(out, "aligned.apk")
    run(zipalign, "-f", "4", unaligned, aligned)
    result = os.path.join(DIST, spec["output"])
    run(apksigner, "sign", "--ks", KEYSTORE, "--ks-key-alias", KEY_ALIAS, "--ks-pass", "pass:" + KEY_PASS,
        "--min-sdk-version", MIN_SDK, "--out", result, aligned)
    if os.path.exists(result + ".idsig"):
        os.remove(result + ".idsig")
    print("Built %s (%d bytes, version %s)" % (os.path.relpath(result, ROOT), os.path.getsize(result),
                                              spec["version_name"]))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("target", nargs="?", default="shell", choices=["shell", "service", "all"])
    args = parser.parse_args()
    sdk, java_home = find_sdk(), find_java()
    # d8 and apksigner are wrapper scripts that look for java on PATH.
    os.environ["JAVA_HOME"] = java_home
    os.environ["PATH"] = os.path.join(java_home, "bin") + os.pathsep + os.environ.get("PATH", "")
    for name in (["shell", "service"] if args.target == "all" else [args.target]):
        try:
            build(name, sdk, java_home)
        except subprocess.CalledProcessError as error:
            sys.exit("Build failed: %s exited with code %d" % (os.path.basename(error.cmd[0]), error.returncode))


if __name__ == "__main__":
    main()
