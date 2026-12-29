# CVTE TP.SK516S.PB802 (REF65, OCS 796299): hardware and firmware notes

Which sets the launcher is known or likely to work on: see [Will it run on my TV?](../README.md#will-it-run-on-my-tv) in the README.

These notes are about one unbranded 43" Android 11 TV with a CVTE PB802 main board. Similar sets are sold under many brand names, often with no model label on the back. Everything below was read from the running firmware or found while working on it. **It is a record of what worked on one set, not a tested procedure.** If you flash firmware, you can damage your TV.

## How to identify the board

Without opening the case, read these properties over adb (`python3 tools/tv.py probe <ip>` collects all of them), or install the Service app (`dist/tv-service.apk`) through the stock Browser and look at its first page:

| Property | Value on this set |
|---|---|
| Main board | `TP.SK516S.PB802`, `REF65` |
| OCS (configuration number) | `796299` |
| Build model | `MD_CVTE_OVERSEA_MT9256_11_0_1GB_STARKOS` |
| Project / customer | `MT9256` / `SZKY` |
| Platform | `mt5867_eu` (MediaTek / MStar MT5867) |
| Board name in firmware | `BD_MT5867-H1V1-B2-S` |
| Expected USB upgrade file | `ro.CVT_DEF_UPGRADEBIN_NAME=allupgrade516_8GB_1GB_ref65.bin` |
| Firmware date | build `20221102_144457`, bootloader `01.01.221102` |
| Panel file | `/vendor/cusdata/bsp/common/panel/FullHD_CMO216_H1L01.ini` (generic Full HD LVDS) |

The panel model is not stored in the firmware. On the PB802, firmware packages are built for a specific panel, so read the label on the panel itself (inside the back cover) before choosing a firmware package.

## Hardware

- SoC: MT5867, 4 × Cortex-A55 up to 1.5 GHz, Mali-G31 MP2 GPU. The SoC has no hardware H.264 encoder: screen recording and scrcpy video fall back to a slow software encoder.
- Memory: 1 GB RAM, about 900 MB visible to Android and usually 280–330 MB free. 8 GB eMMC.
- Android 11 (API 30), 32-bit userspace. Apps need `armeabi-v7a` libraries; arm64-only APKs do not install.
- Display: 1920 × 1080 at 60 Hz, LVDS 8-bit.
- Wi-Fi and Bluetooth: AIC8800D on USB (`aic8800_fdrv`). The set was used on a 2.4 GHz network.
- Tuner: Rafael Micro R842.
- SoC temperature: `/sys/class/thermal/thermal_zone0/temp`, readable by apps. It sits at 69–81 °C in normal use, and the chip's trip points are 135 and 150 °C.
- No touchscreen (`-touch`, no `faketouch`). `AccessibilityService.dispatchGesture` is cancelled immediately, so the launcher clicks through `AccessibilityNodeInfo.performAction(ACTION_CLICK)`.
- The Harper image (below) ships WebView 83. Updating it needs Google Play or root. Expect slow, buggy web content in browsers that use the system WebView.

## Stock firmware (STARKOS)

- Launcher `com.cvte.tv.launcher.saturn`; settings `com.cvte.tv.setting` and `com.cvte.settings`; media player `com.cvte.tv.media`; app store `com.stark.store`.
- The settings menu has no Build number item and no Developer options, and ADB is off.
- **Installing APKs from the stock Browser works** (`install_non_market_apps=1`). This is how the Service app and the launcher get onto a stock set: serve the APKs from a computer (`tools/share_apps.py`) and open the address in the Browser.
- The system home-app picker (RoleManager) is present, so the launcher can become the default home without adb.
- Open ports on the stock image: 9909 (a web page with app icons), 8125 (phone remote control), plus Spotify Connect. 5555 (adb) is closed.
- **CVTE factory menu.** The package is `com.cvte.fac.menu`. Its activities are not exported, but the Service app can open it through the factory menu service (`TvMenuWindowManagerService`) and the `com.cvte.intent.action.TVFAC_OPEN` broadcast. The factory menu has **DEBUG → ADB**, which enables adb over the network on port 5555. On this stock (userdebug) image, `adb root` worked.
- A USB flash drive formatted as exFAT was not recognised. Use FAT32 with an MBR partition table.

## The KY-BL01 remote

The remote is a Bluetooth HID device (vendor `0x005d`) that presents itself as a keyboard. Its power button also sends IR. Android sees ordinary keyboard keys:

| Remote button | Key Android receives |
|---|---|
| OK | `KEYCODE_NUMPAD_ENTER` (not `DPAD_CENTER`) |
| Back | Esc |
| Home | Home |
| Exit | roughly Backspace |
| Menu (≡) | Props |
| Input | Again |
| Info | F21 |
| Red / green / yellow / blue | scan codes 51 / 52 / 41 / 53 |
| ⏪ ⏩ ⏯ ⏹ | scan codes 104 / 109 / 135 / 128 |

Many apps ignore `NUMPAD_ENTER`. The launcher's accessibility service translates the keys, and its on-screen keyboard accepts OK.

The bootloader's upgrade keys (VOL+ force upgrade, MENU USB OTA, VOL− bootloader, EXIT recovery) are read only from the MStar reference IR remote (NEC header `0x807F`). The KY-BL01 sends header `0x0707`, so it cannot trigger a USB upgrade at boot. A phone with an IR blaster sending `0x807F` codes might, but this was not tried.

## Sleep, Wi-Fi and the remote

- Turning the TV off enters suspend-to-RAM. Before suspend, the firmware's `BluetoothSuspendThread` switches Bluetooth off, releases its wakelock, and the board sleeps about 20 seconds later whatever wakelocks apps hold. The kernel log shows `[cvte] disable wifi&bt power`.
- In deep sleep Bluetooth has no power, so only IR wakes the TV. Point the remote at the screen.
- The firmware also stops the Wi-Fi HAL while the screen is off. Losing the network in standby is normal; losing it with the screen on is not.
- `screen_off_timeout` was 15 minutes. When the TV sleeps it drops off Wi-Fi, which looks like random disconnects. Raise it over adb (`settings put system screen_off_timeout 2147483647`); the launcher's Guard turns the TV off after 4 idle hours instead.
- **mDNS:** multicast from the TV to `224.0.0.251` / `ff02::fb` does not reach other devices on some networks, while other multicast groups and unicast do. iPhones and Macs then do not see AirPlay services on the TV. The launcher works around it by answering mDNS queries by unicast (`MdnsResponder.java`).
- Bluetooth A2DP sink is not available, so the TV cannot act as a Bluetooth speaker. That is why the launcher has an AirPlay receiver.

## Cross-flashing a Harper 43F750TS image

The stock image had broken apps and could not be updated, so this set was flashed with the USB package of another TV built on the same board: the **Harper 43F750TS** (Yandex TV, Russian market). It was the only package that was freely available for this board, but it was made for a different configuration:

| | This set | Harper package |
|---|---|---|
| Board | PB802 REF65 | PB802 REF75 |
| OCS | 796299 | 766891 |
| Panel | unknown 43" Full HD LVDS | BOE `HV430FHB-F90` |
| Build model | `MD_CVTE_OVERSEA_MT9256_11_0_1GB_STARKOS` | same |
| Remote profile | KY-BL01 | `IR_CH_EU_YANDEX_UNI_BT_R16` |

The package's descriptor is named `CS766891_CW_YDEX_SK516S_PB802_RUSSIA_HV430FHB_F90_43F750TS_HARPER_…_REF75`. It contains `allupgrade516_8GB_1GB_sos.bin` (2.2 GB), `mboot.bin` and `rom_emmc_boot.bin`. The firmware is copyrighted and is not part of this repository.

### Why the usual USB upgrade did nothing

- Copying the file to a FAT32 drive under the expected name and powering on with the drive inserted did not start an upgrade. Holding the power button or MENU, and trying both USB ports, made no difference.
- The in-system updater only checks for online OTA updates.
- At boot, the bootloader rejects an image older than the installed one (by build time) and an image for another REF. The exception is a `sos` (forced) image.
- Recovery (`adb reboot recovery`) accepts only `.zip` OTA packages, not the `.bin`.
- The bootloader's upgrade key combinations need the MStar reference IR remote (see above).

### What worked

On the stock userdebug image, with `adb root` enabled from the factory menu:

1. **Back up first.** The partitions saved before flashing were `MBOOT`, `MBOOTBAK`, `MPOOL`, `boot0`, `misc`, `tvcertificate`, `eeprom_a`, `project_id`, `factorydata`, `factory_a`, `ciplus`, `tvconfig` and `cusdata`. The `super` (system) partition was **not** saved, so this set cannot go back to its stock system. Save it too if you have the space.
2. **Risky step:** a wrong offset or CRC here can leave the board unable to boot, and only a programmer can recover it. The bootloader environment lives in the `MPOOL` partition as two identical 64 KB copies, at offsets 46 × 64 KB and 47 × 64 KB. The format is the u-boot one: a little-endian CRC32 followed by `name=value\0` pairs. In both copies, `upgrade_mode=null` was changed to `upgrade_mode=usb`, and the CRC was recalculated.
3. The image was copied to a FAT32 drive as `allupgrade516.bin`, followed by `adb reboot`.
4. The bootloader flashed the image and stopped at "Software Upgrade Complete 100%" (`usb_upgrade_auto_reset=0`). **The drive was removed before power-cycling the TV.**

### After the flash

- Android 11 `user` build: no root. The HDCP keys survived, Widevine is L3.
- The picture is correct on this panel. There is no mirroring and no backlight problem, but a different panel could behave differently.
- `ro.boot.factorymode=1`: a red «Factory Mode» label is drawn by `com.cvte.factory.service`. It can be hidden without disabling the service: `appops set com.cvte.factory.service SYSTEM_ALERT_WINDOW ignore`. Network adb stays enabled (`persist.adb.tcp.port=5555`).
- Do not press **SHIPPING INIT** in the factory menu. It probably resets everything.
- The KY-BL01 remote works over Bluetooth, and its IR power key still wakes the TV.
- Yandex services can be disabled with `pm disable-user --user 0` without breaking YouTube (`com.yandex.tv.ytplayer`) or the input switcher (`com.yandex.tv.live`). Keep `com.yandex.tv.services` and `com.yandex.tv.services.platform`: other apps depend on them. Disabling Alice and the smart-home SDK (`com.yandex.io.sdk`) freed about 50 MB of RAM.
- The time zone defaults to Moscow. You can change it over adb with `service call alarm 3 s16 <Region/City>`.
- The logcat buffer is 64 KB and is lost on reboot. `logcat -G 8M` and `setprop persist.logd.size 8M` make it useful.
- `adb exec-out screencap -p` returns a corrupted PNG on this image. Use `screencap -p /data/local/tmp/s.png` and `adb pull` instead.

### Packages that did not fit

Two other images for this board were found: a generic `PB802 1920x1080-1G-8G-REF75` image and a Hartens image, both from TV-repair forums. Their users reported a dead remote, a «factory mode» label and a mirrored picture after flashing. Per-model images for other 43" PB802 sets (Soundmax, LEFF, SETUP, ARG, Hartens) also exist, each with its own panel. A matching panel matters more than a matching brand.
