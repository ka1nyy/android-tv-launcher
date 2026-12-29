#!/usr/bin/env python3
"""
TV helper for adb over the network. The TV and this computer must be on the same network.

  python3 tools/tv.py find                      find the TV on the network
  python3 tools/tv.py probe   192.168.1.50      identify the system and take a full report
  python3 tools/tv.py install 192.168.1.50      install the launcher and make it the home screen
      --replace   if Home still opens the stock screen: disable it (if that fails, intercept Home)
      --guard     leave the stock screen alone and open ours on top of it right away
  python3 tools/tv.py restore 192.168.1.50      bring back the stock home screen
  python3 tools/tv.py apps    192.168.1.50      install apps from the apps/ folder (.apk, .apkm, .xapk, .apks)
      --check     only check whether the files suit this TV
      --force     install even if the same version is already installed
  python3 tools/tv.py pointer 192.168.1.50      pointer for Chrome and Apple Music (arrows move, OK clicks)
      --off       turn the pointer off completely
      --app PACKAGE --yes / --no   turn the pointer on or off for one app
  python3 tools/tv.py dark    192.168.1.50      enable the system dark theme; --restore brings back the previous one
  python3 tools/tv.py tune    192.168.1.50      speed up transitions and precompile apps
  python3 tools/tv.py untune  192.168.1.50      restore the animation settings
  python3 tools/tv.py lowres  192.168.1.50      try a 720p UI resolution
      --reset     restore the factory display size
  python3 tools/tv.py bench   192.168.1.50      measure home screen smoothness
      --effects on|off|auto   turn effects on or off, or let them be chosen automatically
  python3 tools/tv.py disable 192.168.1.50      disable the apps listed in tools/disable-list.txt
  python3 tools/tv.py enable  192.168.1.50      re-enable everything that was disabled
  python3 tools/tv.py shot    192.168.1.50      take a screenshot of the TV
  python3 tools/tv.py play    192.168.1.50 song.wav     play a song over AirPlay, without an iPhone
      --cover FILE --title TEXT --artist TEXT --album TEXT     what the TV shows

find and probe are read-only. Everything else is reversible: nothing is uninstalled from the TV,
apps are only disabled, and every change is recorded in reports/state.json.
"""

import argparse

from tvlib.apps import cmd_apps
from tvlib.find import cmd_find
from tvlib.install import cmd_dark, cmd_install, cmd_restore
from tvlib.play import cmd_play
from tvlib.probe import cmd_probe
from tvlib.tweaks import (
    cmd_bench, cmd_disable, cmd_enable, cmd_lowres, cmd_pointer, cmd_shot, cmd_tune, cmd_untune,
)


def main():
    ap = argparse.ArgumentParser(description="TV helper",
                                 epilog="Details at the top of tools/tv.py")
    sub = ap.add_subparsers(dest="cmd")
    sub.add_parser("find", help="find the TV on the network").set_defaults(fn=cmd_find)
    for name, fn, text in (
        ("probe", cmd_probe, "identify the system and take a report"),
        ("install", cmd_install, "install the launcher"),
        ("restore", cmd_restore, "bring back the stock home screen"),
        ("apps", cmd_apps, "install apps from the apps/ folder"),
        ("dark", cmd_dark, "system dark theme and its rollback"),
        ("pointer", cmd_pointer, "pointer for phone apps"),
        ("disable", cmd_disable, "disable the listed apps"),
        ("enable", cmd_enable, "re-enable disabled apps"),
        ("tune", cmd_tune, "speed up the TV"),
        ("untune", cmd_untune, "undo tune"),
        ("lowres", cmd_lowres, "render the UI at 720p"),
        ("bench", cmd_bench, "measure home screen smoothness"),
        ("shot", cmd_shot, "take a screenshot"),
        ("play", cmd_play, "play a song over AirPlay"),
    ):
        p = sub.add_parser(name, help=text)
        p.add_argument("target", help="TV network address, e.g. 192.168.1.50")
        p.set_defaults(fn=fn)
        if name == "install":
            p.add_argument("--replace", action="store_true",
                           help="disable the stock home screen if it intercepts Home")
            p.add_argument("--guard", action="store_true",
                           help="leave the stock screen alone and open ours on top of it")
        if name == "apps":
            p.add_argument("folder", nargs="?", help="folder with app files (default: apps/)")
            p.add_argument("--check", action="store_true",
                           help="only check whether the files suit the TV")
            p.add_argument("--force", action="store_true",
                           help="install even if the same version is already installed")
        if name == "dark":
            p.add_argument("--restore", action="store_true", help="restore the original system theme")
        if name == "pointer":
            p.add_argument("--off", action="store_true", help="turn the pointer off completely")
            p.add_argument("--app", metavar="PACKAGE", help="configure a single app")
            p.add_argument("--yes", action="store_true", help="with --app: enable the pointer for it")
            p.add_argument("--no", action="store_true", help="with --app: disable the pointer for it")
        if name == "bench":
            p.add_argument("--effects", choices=("on", "off", "auto"),
                           help="glow and shine: on, off, or left to the launcher")
        if name == "play":
            p.add_argument("song", help="16-bit stereo WAV file at 44.1 kHz")
            p.add_argument("--cover", help="cover picture, .jpg or .png")
            p.add_argument("--title", help="default: the file name")
            p.add_argument("--artist", default="")
            p.add_argument("--album", default="")
            p.add_argument("--volume", type=float, default=-10, help="from -30 (quiet) to 0 dB; default: -10")
            p.add_argument("--port", type=int, default=5000, help="default: 5000")
        if name == "lowres":
            p.add_argument("--reset", action="store_true", help="restore the factory size")
        if name == "disable":
            p.add_argument("--list", help="custom package list file")
    args = ap.parse_args()
    if not args.cmd:
        ap.print_help()
        return
    args.fn(args)


if __name__ == "__main__":
    main()
