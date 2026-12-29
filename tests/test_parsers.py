"""
Parser tests for output from different Android versions. No TV or emulator needed:
  python3 -m unittest discover -s tests -v
Samples of old formats were written from Android 5-8 sources, not captured from real devices.
"""
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "tools"))
from tvlib import apps, device, probe, tweaks  # noqa: E402

OLD_RESOLVER = """Activity Resolver Table:
  Non-Data Actions:
      android.intent.action.MAIN:
        2a5b3c4d com.android.launcher3/.Launcher filter 1f2e3d4c
          Action: "android.intent.action.MAIN"
          Category: "android.intent.category.HOME"
          Category: "android.intent.category.DEFAULT"
          Category: "android.intent.category.MONKEY"
        3b6c7d8e com.vendor.tv.launcher/com.vendor.tv.launcher.MainActivity$Alias filter 4c5d6e7f
          Action: "android.intent.action.MAIN"
          Category: "android.intent.category.HOME"
          Category: "android.intent.category.DEFAULT"
          mPriority=2, mHasPartialTypes=false
        5a5a5a5a com.android.settings/.FallbackHome filter 6b6b6b6b
          Action: "android.intent.action.MAIN"
          Category: "android.intent.category.HOME"
          Category: "android.intent.category.DEFAULT"
          mPriority=-1000, mHasPartialTypes=false
        7c7c7c7c com.android.provision/.DefaultActivity filter 8d8d8d8d
          Action: "android.intent.action.MAIN"
          Category: "android.intent.category.HOME"
        9e9e9e9e com.foo.player/.Main filter 1a1a1a1a
          Action: "android.intent.action.MAIN"
          Category: "android.intent.category.LAUNCHER"
      android.intent.action.VIEW:
        1b1b1b1b com.foo.player/.Open filter 2c2c2c2c
          Action: "android.intent.action.VIEW"
          Category: "android.intent.category.DEFAULT"

Receiver Resolver Table:
  Non-Data Actions:
      android.intent.action.BOOT_COMPLETED:
        3d3d3d3d com.foo.player/.Boot filter 4e4e4e4e
          Action: "android.intent.action.BOOT_COMPLETED"
"""

OLD_MEM = "Applications Memory Usage (kB):\nUptime: 1 Realtime: 1\n\nTotal PSS by process:\n   145678 kB: system (pid 567)\n    98000 kB: com.android.systemui (pid 700 / activities)\n     2048 kB: logd (pid 201)\n\nTotal PSS by OOM adjustment:\n"
NEW_MEM = "Total RSS by process:\n    245,678K: system (pid 567)\n    198,000K: com.vendor.ads (pid 700 / activities)\n\nTotal RSS by OOM adjustment:\n"
B = """package: name='com.apple.android.music' versionCode='1234' versionName='4.9.0' platformBuildVersionName='14' platformBuildVersionCode='34' compileSdkVersion='34' compileSdkVersionCodename='14'
sdkVersion:'24'
targetSdkVersion:'34'
application-label:'Apple Music'
application-label-ru:'Apple Music'
native-code: 'arm64-v8a' 'armeabi-v7a'
"""

GFX = """Applications Graphics Acceleration Info:
Uptime: 1234567 Realtime: 1234567

** Graphics info for pid 4321 [com.hometv.shell] **

Stats since: 1200000000000ns
Total frames rendered: 182
Janky frames: 23 (12.64%)
50th percentile: 9ms
90th percentile: 22ms
95th percentile: 34ms
99th percentile: 61ms
Number Missed Vsync: 4
"""


class ParserTests(unittest.TestCase):
    def fake_sh(self, fn):
        real_sh = device.sh
        self.addCleanup(setattr, device, "sh", real_sh)
        device.sh = fn

    def test_home_screens(self):
        """Home screen detection: Android 5/6 "dumpsys package -f r" and newer formats."""
        self.assertEqual(device.homes_from_resolver(OLD_RESOLVER),
                         ["com.android.launcher3/.Launcher", "com.android.settings/.FallbackHome",
                          "com.vendor.tv.launcher/com.vendor.tv.launcher.MainActivity$Alias"])
        self.assertEqual(device.home_process(
            "  mHomeProcess=ProcessRecord{2e5c5b8 1479:com.android.launcher3/u0a8}"), "com.android.launcher3")
        self.assertEqual(device.home_process(
            "  mHomeProcess: ProcessRecord{794f88 9881:com.hometv.shell/u0a234}"), "com.hometv.shell")
        self.assertEqual(device.brief_components(
            "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\ncom.x.y/.Home\n"),
            ["com.x.y/.Home"])
        self.assertEqual(device.brief_components("/system/bin/sh: cmd: not found"), [])

    def test_current_home_old_android(self):
        """current_home end to end on an old Android without the cmd command."""
        answers = {"cmd package": "/system/bin/sh: cmd: not found", "dumpsys package -f r": OLD_RESOLVER,
                   "mHomeProcess": "  mHomeProcess=ProcessRecord{2e5c5b8 1479:com.vendor.tv.launcher/u0a8}"}
        self.fake_sh(lambda serial, cmd, timeout=60: next((v for k, v in answers.items() if k in cmd), ""))
        # two candidates, picked by the home process
        self.assertEqual(device.current_home("x"), "com.vendor.tv.launcher/com.vendor.tv.launcher.MainActivity$Alias")
        answers["dumpsys package -f r"] = OLD_RESOLVER.replace("Category: \"android.intent.category.HOME\"\n          Category: \"android.intent.category.DEFAULT\"\n          Category: \"android.intent.category.MONKEY\"", "Category: \"android.intent.category.MONKEY\"")
        answers["mHomeProcess"] = ""
        # only one real candidate
        self.assertEqual(device.current_home("x"), "com.vendor.tv.launcher/com.vendor.tv.launcher.MainActivity$Alias")

    def test_memory(self):
        """"dumpsys meminfo", old and new formats."""
        self.assertEqual(probe.top_memory(OLD_MEM), [(142, "system"), (95, "com.android.systemui"), (2, "logd")])
        self.assertEqual(probe.top_memory(NEW_MEM), [(239, "system"), (193, "com.vendor.ads")])

    def test_free_space(self):
        """Free space: old toolbox and new toybox df."""
        def df(text_k, text_plain):
            self.fake_sh(lambda serial, cmd, timeout=60: text_k if "df -k" in cmd else text_plain)
            return device.data_free_mb("x")
        self.assertEqual(df("/dev/block/dm-5  5242880 3145728 2097152  60% /data", ""), 2048)
        self.assertEqual(df("/data                    5.5G     1.2G     4.3G   4096",
                            "/data                    5.5G     1.2G     4.3G   4096"), 4403)
        self.assertEqual(df("/data   4.0G   3.7G   310.5M   4096", "/data   4.0G   3.7G   310.5M   4096"), 310)

    def test_screen(self):
        """Screen size with an override."""
        self.fake_sh(lambda serial, cmd, timeout=60: "Physical size: 1920x1080\nOverride size: 1280x720" if "size" in cmd else "Physical density: 320\nOverride density: 213")
        self.assertEqual(device.screen("x"), (1280, 720, 213))

    def test_webview(self):
        self.assertEqual(probe.parse_webview("  Current WebView package (name, version): (com.google.android.webview, 74.0.3729.136)\n"),
                         ("com.google.android.webview", "74.0.3729.136"))
        self.assertEqual(probe.parse_webview("Can't find service: webviewupdate",
                         "Packages:\n  Package [com.android.webview] (1a2b3c):\n    userId=10020\n    versionCode=250301 targetSdk=22\n    versionName=44.0.2403.119\n"),
                         ("com.android.webview", "44.0.2403.119"))
        self.assertEqual(probe.parse_webview("", "Unable to find package: com.android.webview"), None)

    def test_props(self):
        self.assertEqual(probe.parse_props("[ro.build.version.sdk]: [25]\n[ro.product.model]: [Smart TV 4K]\n[empty]: []"),
                         {"ro.build.version.sdk": "25", "ro.product.model": "Smart TV 4K", "empty": ""})

    def test_splits(self):
        """Split APK classification and selection."""
        self.assertEqual(apps.split_kind("config.arm64_v8a"), ("abi", "arm64_v8a"))
        self.assertEqual(apps.split_kind("phonesky_webrtc_native_lib.config.armeabi_v7a"), ("abi", "armeabi_v7a"))
        self.assertEqual(apps.split_kind("config.xhdpi"), ("dpi", "xhdpi"))
        self.assertEqual(apps.split_kind("config.nodpi"), ("dpi", "nodpi"))
        self.assertEqual(apps.split_kind("config.ru"), ("lang", "ru"))
        self.assertEqual(apps.split_kind("phonesky_data_loader"), ("main", ""))
        parts = [("config.arm64_v8a", "a64"), ("config.armeabi_v7a", "a32"), ("config.mdpi", "m"), ("config.xhdpi", "xh"),
                 ("config.xxhdpi", "xxh"), ("config.ru", "ru"), ("config.de", "de"), ("config.en", "en"), ("feature_x", "fx"),
                 ("feature_x.config.arm64_v8a", "fx64"), ("feature_x.config.armeabi_v7a", "fx32")]
        # 32-bit TV, 320 dpi
        self.assertEqual(sorted(apps.choose_splits(parts, ["armeabi-v7a", "armeabi"], 320, {"ru", "en"})[0]),
                         sorted(["a32", "xh", "ru", "en", "fx", "fx32"]))
        # 64-bit TV, 213 dpi
        self.assertEqual(sorted(apps.choose_splits(parts, ["arm64-v8a", "armeabi-v7a"], 213, {"ru"})[0]),
                         sorted(["a64", "xh", "ru", "fx", "fx64"]))
        # density above all available
        self.assertEqual(sorted(apps.choose_splits(parts, ["arm64-v8a"], 640, {"ru"})[0]),
                         sorted(["a64", "xxh", "ru", "fx", "fx64"]))
        # no split for the CPU
        self.assertEqual(apps.choose_splits(parts, ["x86"], 320, {"ru"})[0], [])

    def test_badging(self):
        """aapt2 badging and install error explanation."""
        i = apps.parse_badging(B)
        self.assertEqual((i["pkg"], i["code"], i["version"], i["min_sdk"], i["abis"], i["label"], i["split"], i["tv"]),
                         ("com.apple.android.music", 1234, "4.9.0", 24, ["arm64-v8a", "armeabi-v7a"], "Apple Music", "", False))
        i = apps.parse_badging("package: name='com.x' versionCode='7' versionName='' split='config.arm64_v8a'\nnative-code: 'arm64-v8a'\n")
        self.assertEqual((i["pkg"], i["split"], i["abis"]), ("com.x", "config.arm64_v8a", ["arm64-v8a"]))
        self.assertEqual(apps.explain_install("Performing Streamed Install\nadb: failed to install x.apk: Failure [INSTALL_FAILED_NO_MATCHING_ABIS: Failed to extract native libraries, res=-113]").endswith("(INSTALL_FAILED_NO_MATCHING_ABIS)"), True)
        incompatible = "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package com.hometv.shell signatures do not match newer version]"
        message = apps.launcher_install_failure(incompatible, "192.168.1.50")
        self.assertIn("adb -s 192.168.1.50:5555 uninstall com.hometv.shell", message)
        self.assertIn("keys/hometv.jks", message)
        self.assertTrue(apps.launcher_install_failure("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]", "x").endswith(
            "(INSTALL_FAILED_INSUFFICIENT_STORAGE)"))

    def test_gfxinfo(self):
        """Smoothness: "dumpsys gfxinfo" (same format since Android 6)."""
        self.assertEqual(tweaks.parse_gfx(GFX), {"frames": 182, "janky": 23, "p50": 9, "p90": 22})
        self.assertEqual(tweaks.parse_gfx("Total frames rendered: 0\nJanky frames: 0 (0.00%)"), None)
        # Android 5 has no such lines
        self.assertEqual(tweaks.parse_gfx("Profile data in ms:\n\n\tcom.hometv.shell/.HomeActivity"), None)


if __name__ == "__main__":
    unittest.main()
