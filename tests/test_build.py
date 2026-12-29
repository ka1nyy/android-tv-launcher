import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import build  # noqa: E402


class NewestTests(unittest.TestCase):
    def newest(self, folder, *names):
        with tempfile.TemporaryDirectory() as sdk:
            for name in names:
                os.makedirs(os.path.join(sdk, folder, name))
            return os.path.basename(build.newest(sdk, folder))

    def test_versions_are_compared_as_numbers(self):
        self.assertEqual(self.newest("build-tools", "9.0.0", "36.0.0", "36.1.0"), "36.1.0")

    def test_previews_are_skipped(self):
        self.assertEqual(self.newest("platforms", "android-37.0", "android-38.0-beta1", "android-Baklava"), "android-37.0")


if __name__ == "__main__":
    unittest.main()
