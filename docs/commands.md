# Commands and rollback

## Tools

| Command | What it does |
|---|---|
| `tools/tv.py find` / `probe` | Find TVs on the network; write a read-only report (`summary.md`, `firmware.md`) |
| `tools/tv.py install` / `restore` | Install and set as home; undo everything `install` changed |
| `tools/tv.py apps` | Install APK, APKM, XAPK and APKS bundles from `apps/` after compatibility checks |
| `tools/tv.py pointer` | Turn the remote cursor on or off, globally or for one app |
| `tools/tv.py tune` / `untune` | Shorter animations and compiled app profiles, and undoing them |
| `tools/tv.py lowres [--reset]` | Try a 720p UI on a slow GPU; reverts unless you confirm within 40 seconds |
| `tools/tv.py bench` / `shot` | Count janky frames while walking the home screen; take a screenshot |
| `tools/dns-watch.py` | A DNS server that logs which hosts the TV contacts, with an optional blocklist |
| `tools/share_apps.py` | Serve the APKs to the TV's Browser |
| `tools/remote.py` | Send real key events (uinput) to an emulator, to test the accessibility service |
| `tools/apicheck.py` | List API calls newer than minSdk 21 in the built classes |

To type on the TV from a computer, scrcpy works without video, which this SoC cannot encode in hardware:

```bash
scrcpy -s 192.168.1.50:5555 --no-video --no-audio --keyboard=uhid --mouse=disabled
```

## Roll back

| What | How |
|---|---|
| Launcher, Home key, remote helper, theme | `python3 tools/tv.py restore <ip>`, then `adb uninstall com.hometv.shell`. Without adb: Settings → Apps → Home app |
| Apps disabled with `tools/tv.py disable` | `python3 tools/tv.py enable <ip>`. Apps are disabled with `pm disable-user`, never uninstalled |
| Animation and resolution tweaks | `python3 tools/tv.py untune <ip>`, `python3 tools/tv.py lowres <ip> --reset` |
| Everything the launcher changed | Factory reset from the TV menu |
| Firmware | Only from a full dump of your own firmware. The stock `super` (system) partition of this board is not publicly available |

## Risky commands

These can leave the TV unusable. None of them runs by default.

| Command | Risk | Undo |
|---|---|---|
| `tools/tv.py disable <ip>` with your own `tools/disable-list.txt` | Disabling a package the firmware needs can cause a boot loop. The list ships empty on purpose | `tools/tv.py enable <ip>`; if the TV no longer boots, a factory reset |
| `tools/tv.py install <ip> --replace` | Disables the stock launcher so Home cannot return to it | `tools/tv.py restore <ip>` re-enables it |
| `adb shell pm disable-user --user 0 <package>` on Yandex or CVTE packages | Some packages carry YouTube, HDMI input switching or settings | `adb shell pm enable <package>` |
| CVTE factory menu | **SHIPPING INIT** probably wipes the set. Panel, PQ and sound settings can break the picture | Write down every value before you change it |
| Flashing firmware ([docs/hardware.md](hardware.md#cross-flashing-a-harper-43f750ts-image)) | A package for another panel can give a black, mirrored or flickering picture, or overdrive the backlight. An interrupted flash bricks the board | Only a backup made before flashing, restored with an eMMC programmer |
