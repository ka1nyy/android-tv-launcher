"""The launcher APK: the one built here, or else the latest one from GitHub Releases."""

import os
import shutil
import sys
import urllib.request

from .device import ROOT

BUILT = os.path.join(ROOT, "dist", "hometv.apk")
DOWNLOADED = os.path.join(ROOT, "dist", "latest", "hometv.apk")
LATEST = "https://github.com/ka1nyy/android-tv-launcher/releases/latest/download/hometv.apk"


def launcher_apk():
    if os.path.exists(BUILT):
        return BUILT
    print("Downloading the launcher from GitHub…")
    os.makedirs(os.path.dirname(DOWNLOADED), exist_ok=True)
    try:
        with urllib.request.urlopen(LATEST, timeout=30) as response, open(DOWNLOADED, "wb") as out:
            shutil.copyfileobj(response, out)
    except OSError as error:
        sys.exit("Could not download %s: %s\nYou can build it yourself: python3 build.py" % (LATEST, error))
    return DOWNLOADED
