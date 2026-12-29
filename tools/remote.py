#!/usr/bin/env python3
"""
Virtual remote for the emulator (emulator-5554): key presses arrive as from a real device
(via uinput). Used to test the pointer: "adb shell input keyevent" does not reach the
accessibility service, but these presses do.
  python3 tools/remote.py LEFT UP:1200 wait:300 OK     the number is how many ms to hold the key
Keys: UP DOWN LEFT RIGHT OK ENTER BACK HOME PLAYPAUSE.
"""
import argparse, json, os, shutil, subprocess, sys
ADB = shutil.which("adb") or os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")
KEYS = {"UP": 103, "LEFT": 105, "RIGHT": 106, "DOWN": 108, "OK": 353, "ENTER": 28, "BACK": 158, "HOME": 172, "PLAYPAUSE": 164}
cmds = [{"id": 1, "command": "register", "name": "Test Remote", "vid": 0x1234, "pid": 0x5678, "bus": "bluetooth",
         "configuration": [{"type": 100, "data": [1]}, {"type": 101, "data": sorted(KEYS.values())}]},
        {"id": 1, "command": "delay", "duration": 1500}]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--serial", default="emulator-5554")
parser.add_argument("keys", nargs="+")
args = parser.parse_args()
for a in args.keys:
    name, _, ms = a.partition(":")
    if name == "wait":
        cmds.append({"id": 1, "command": "delay", "duration": int(ms)})
        continue
    code = KEYS[name]
    cmds.append({"id": 1, "command": "inject", "events": [1, code, 1, 0, 0, 0]})
    cmds.append({"id": 1, "command": "delay", "duration": int(ms or 60)})
    cmds.append({"id": 1, "command": "inject", "events": [1, code, 0, 0, 0, 0]})
    cmds.append({"id": 1, "command": "delay", "duration": 120})
cmds.append({"id": 1, "command": "delay", "duration": 300})
r = subprocess.run([ADB, "-s", args.serial, "shell", "uinput", "-"], input="\n".join(json.dumps(c) for c in cmds).encode(),
                   capture_output=True, timeout=60)
out = (r.stdout + r.stderr).decode().strip()
if out: print(out[:400])
