"""Where the installer takes the launcher from."""

import io
import os
import pathlib
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "tools"))
from tvlib import release  # noqa: E402


class LauncherApk(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        self.published = self.folder / "published.apk"
        self.built = self.folder / "hometv.apk"
        for name, value in (("BUILT", str(self.built)), ("LATEST", self.published.as_uri()),
                            ("DOWNLOADED", str(self.folder / "latest" / "hometv.apk"))):
            patch = mock.patch.object(release, name, value)
            patch.start()
            self.addCleanup(patch.stop)

    def get(self):
        with redirect_stdout(io.StringIO()):
            return pathlib.Path(release.launcher_apk())

    def test_the_apk_built_here_comes_first(self):
        self.built.write_bytes(b"mine")
        self.assertEqual(self.get(), self.built)

    def test_the_latest_release_is_downloaded_every_time(self):
        for version in (b"1", b"2"):
            self.published.write_bytes(version)
            self.assertEqual(self.get().read_bytes(), version)

    def test_a_failed_download_says_what_to_do(self):
        with self.assertRaises(SystemExit) as stopped:
            self.get()
        self.assertIn("build.py", str(stopped.exception))


if __name__ == "__main__":
    unittest.main()
