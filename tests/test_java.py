"""Runs the plain-Java tests in tests/java on the host JVM (no device or emulator needed).

They cover launcher code that needs no running Android: the ALAC decoder, DNS name parsing,
RTSP request parsing, the AirPlay key, the beat meter, the Russian keyboard table and the report
server's path guard.
android.jar is on the classpath only so that these classes compile and link.
"""

import glob
import os
import subprocess
import sys
import tempfile
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)
import build  # noqa: E402

SHELL_SRC = os.path.join(ROOT, "launcher", "src", "com", "hometv", "shell")
TESTS = os.path.join(ROOT, "tests", "java")


def toolchain():
    try:
        return build.find_java(), build.find_sdk()
    except SystemExit:
        return None, None


class JavaTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        java_home, sdk = toolchain()
        if not java_home:
            raise unittest.SkipTest("no JDK or Android SDK")
        cls.android_jar = os.path.join(build.newest(sdk, "platforms"), "android.jar")
        cls.java = os.path.join(java_home, "bin", "java")
        cls.out = tempfile.mkdtemp(prefix="hometv-tests-")
        shell = ("Alac", "MdnsResponder", "EventLog", "RussianLayout", "ReportServer", "DeviceReport", "DeviceInfo",
                 "RtspRequest", "AirPlayKey", "Beat")
        sources = [os.path.join(SHELL_SRC, name + ".java") for name in shell]
        sources += glob.glob(os.path.join(TESTS, "**", "*.java"), recursive=True)
        aapt2 = build.tool(build.newest(sdk, "build-tools"), "aapt2")
        build.link_resources("shell", aapt2, cls.android_jar, cls.out,
                             os.path.join(cls.out, "res.apk"))
        sources += glob.glob(os.path.join(cls.out, "gen", "**", "*.java"), recursive=True)
        subprocess.run([os.path.join(java_home, "bin", "javac"), "-nowarn", "-encoding", "UTF-8",
                        "-cp", cls.android_jar, "-d", cls.out] + sources, check=True)

    def run_main(self, cls_name, *args):
        classpath = os.pathsep.join([self.out, self.android_jar])
        result = subprocess.run([self.java, "-cp", classpath, cls_name] + list(args),
                                capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_alac_decodes_bit_exact(self):
        self.run_main("com.hometv.shell.AlacTest", os.path.join(ROOT, "tests", "fixtures", "tone.caf"))

    def test_airplay_key(self):
        self.run_main("com.hometv.shell.AirPlayKeyTest")

    def test_beat(self):
        self.run_main("com.hometv.shell.BeatTest")

    def test_dns_names(self):
        self.run_main("com.hometv.shell.MdnsNameTest")

    def test_russian_layout(self):
        self.run_main("com.hometv.shell.RussianLayoutTest")

    def test_report_paths(self):
        self.run_main("com.hometv.shell.ReportPathTest")

    def test_rtsp_requests(self):
        self.run_main("com.hometv.shell.RtspRequestTest")


if __name__ == "__main__":
    unittest.main()
