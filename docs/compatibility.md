# Is it for your TV?

Many cheap 32–43" sets are built on the same CVTE board and sold under different names, often with no model label on the back. Identify the board before you install anything.

**Without adb:** download `tv-service.apk` from [the latest release](https://github.com/ka1nyy/android-tv-launcher/releases/latest) in the TV's browser, install it and open the Service app. Its first page lists the board, chip, firmware and the vendor properties.

**With adb:**

```bash
adb shell getprop ro.board.platform                       # mt5867_eu on this board
adb shell getprop ro.CVT_DEF_UPGRADEBIN_NAME              # allupgrade516_8GB_1GB_ref65.bin: board 516, 8 GB, 1 GB RAM, REF65
adb shell getprop | grep -iE 'cvt|sk516|pb802|ocs'        # board, OCS and project numbers
python3 tools/tv.py probe <ip>                            # read-only report in reports/
```

| Compatibility | What | Confidence |
|---|---|---|
| Tested | Unbranded 43" set, CVTE **TP.SK516S.PB802 REF65**, **OCS 796299**, stock STARKOS firmware | Browser install, the Service app, ADB from the factory menu |
| Tested | The same set after flashing the **Harper 43F750TS** (Yandex TV, REF75) firmware | All features, in daily use |
| Likely | Other sets on the PB802 / MT5867 board with Android 11. Repair forums post PB802 firmware for Harper 43F750TS, Hartens HTY-43FHD06B, Soundmax SM-LED43M02S, LEFF 43F550T, SETUP 43FSF21 and ARG LD43B6500 | Not tested. RAM, Android version and remote can differ between them |
| Generic | Any Android TV, Google TV or Android phone with Android 5.0+ | Home screen, menus and AirPlay are plain Android. Tested on emulators only |

## The tested set

| | |
|---|---|
| Main board | CVTE **TP.SK516S.PB802**, **REF65** (firmware board name `BD_MT5867-H1V1-B2-S`) |
| Configuration | **OCS 796299**, build model `MD_CVTE_OVERSEA_MT9256_11_0_1GB_STARKOS`, project MT9256 |
| SoC | MediaTek (MStar) **MT5867** (`mt5867_eu`), 4 × Cortex-A55 up to 1.5 GHz, Mali-G31 MP2 |
| RAM / storage | 1 GB (about 900 MB visible to Android) / 8 GB eMMC |
| OS | **Android 11 (API 30)**, 32-bit userspace: apps must ship **armeabi-v7a** code |
| Panel | 43" Full HD 1920 × 1080, 60 Hz, LVDS. The firmware uses the generic `FullHD_CMO216_H1L01.ini` panel table and does not record the panel model |
| Wi-Fi / Bluetooth | AIC8800D (Wi-Fi and Bluetooth on USB) |
| Remote | Bluetooth HID remote **KY-BL01** (the power button also sends IR) |
| Tuner | Rafael Micro R842 |
| Stock firmware | STARKOS, launcher `com.cvte.tv.launcher.saturn`, build `20221102_144457`, bootloader `01.01.221102` |

[docs/hardware.md](hardware.md) has the rest: the remote's key codes, sleep and Wi-Fi behaviour, the factory menu, and how this set was cross-flashed.
