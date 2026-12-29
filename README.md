# Android TV Launcher

A home screen for cheap Android TVs, drawn with 1,600 dots. It turns the TV into an AirPlay speaker, and the album cover dances to the bass. No ads, no accounts, one 218 KB APK.

[![The dots fly from one app icon to the next, then become an album cover that moves with the bass](docs/demo.gif)](https://ka1nyy.github.io/android-tv-launcher/)

**[Try it in your browser](https://ka1nyy.github.io/android-tv-launcher/)** with the arrow keys and Enter. The film above is that page; the TV runs the same dots in Java.

[![CI](https://github.com/ka1nyy/android-tv-launcher/actions/workflows/ci.yml/badge.svg)](https://github.com/ka1nyy/android-tv-launcher/actions/workflows/ci.yml)
![Android 5.0+](https://img.shields.io/badge/android-5.0%2B-3ddc84)
![License: MIT](https://img.shields.io/badge/license-MIT-green)

[По-русски](README.ru.md)

I have a 43" TV with no brand name, 1 GB of RAM and a cluttered home screen. Its "YouTube" was a web page in disguise, its settings had no developer mode, and an iPhone could see it but never connect. This launcher is what came out of fixing it.

- **Dots instead of tiles.** They fly together into the icon of the app you select, the clock and the greeting.
- **AirPlay speaker with synced lyrics.** Play music from an iPhone and the words follow the song.
- **A cover that dances.** The album art is 40×40 dots. The TV measures the bass in the sound it is about to play, and every hit runs across the picture like a ripple. The screensaver clock moves the same way.
- **A cursor for phone apps.** Hold Back, and the arrows move a pointer.
- **Works without adb.** Install it with the TV's browser or the Downloader app.
- **Light.** Plain Java and Canvas: no Gradle, no AndroidX, no libraries.
- **One command to undo.** `tv.py restore` brings the old home screen back.

| AirPlay with lyrics | Screensaver | Menu |
|---|---|---|
| ![AirPlay](docs/screenshots/airplay.png) | ![Clock](docs/screenshots/screensaver-clock.png) | ![Menu](docs/screenshots/settings.png) |

English and Russian, following the TV's language.

## Install

**From the TV alone.** In the TV's browser, or in the free Downloader app if the TV has no browser (most Google TVs do not), open this address:

```
github.com/ka1nyy/android-tv-launcher/releases/latest/download/hometv.apk
```

Open the downloaded file. Android asks once to allow installs from this source: say yes and go back. Then press Home and choose "My TV" → Always.

**From a computer**, if your TV has network adb. This also turns on the cursor and remembers the old home screen. You need Python 3.9+ and [adb](https://developer.android.com/tools/releases/platform-tools):

```bash
git clone https://github.com/ka1nyy/android-tv-launcher && cd android-tv-launcher
python3 tools/tv.py install 192.168.1.50      # your TV's address
python3 tools/tv.py restore 192.168.1.50      # back to the old home screen
```

**AirPlay.** On the TV: Settings → AirPlay speaker. Then choose "My TV" as the speaker on your iPhone.

If the TV cannot open GitHub, does not offer a choice after Home, or you want other apps too: [docs/install.md](docs/install.md).

## Will it run on my TV?

| TV | Status |
|---|---|
| Unbranded 43" set on the CVTE **TP.SK516S.PB802** board (MediaTek MT5867, Android 11) | In daily use |
| Other sets on that board: some Harper, Hartens, Soundmax, LEFF, SETUP and ARG models | Likely, not tested |
| Any Android TV or Google TV with Android 5.0+ | Home screen, menus and AirPlay use plain Android. Checked on emulators only |

How to find out which board you have: [docs/compatibility.md](docs/compatibility.md).

## Things I had to work around

- **The Wi-Fi chip drops AirPlay discovery.** It never sends packets to the multicast group iPhones listen to. [`MdnsResponder.java`](launcher/src/com/hometv/shell/MdnsResponder.java) hears the question and answers that iPhone directly.
- **The TV cancels simulated touches.** The cursor finds the button under it through accessibility and clicks the button itself.
- **The remote goes quiet when the screen is off.** The firmware switches Bluetooth off. A helper turns it back on until the TV falls into deep sleep; after that only infrared works, so you have to point the remote at the screen.
- **No developer mode, no brand, no firmware page.** [docs/hardware.md](docs/hardware.md) has what I learned about the board: key codes, the factory menu, sleep, and how I flashed it with another model's firmware.

More on the decisions and the code: [docs/design.md](docs/design.md).

## Compared with other launchers

| | This one | [Aerial](https://github.com/pengchujin/aerial-tv) | [LTvLauncher](https://github.com/leanbitlab-org/LtvLauncher) | [GenTV](https://github.com/Elaine-Lynn/GenTV) |
|---|---|---|---|---|
| Look | Dots and a plain list | tvOS-style rows | Minimal rows | Ad-free home with a phone app |
| APK | 0.2 MB | 0.9 MB (lite) to 3.1 MB | 9.5 to 17.8 MB | 7.7 MB |
| Built with | Java, Canvas | Kotlin | Flutter | Java |
| AirPlay audio | Yes, with lyrics | No | No | No |

APK sizes are those of the releases available in December 2026. The others have more themes, more users and easier setup, and Aerial has a light version for weak TVs too. Take this one for the dots, or for AirPlay sound and lyrics.

## Good to know

- AirPlay is audio only, tested with an iPhone. The dots need Android 10 or newer to dance; older TVs show the cover as a picture. It needs a key that is not part of this project: the TV downloads it from [shairport-sync](https://github.com/mikebrady/shairport-sync) when you turn AirPlay on.
- For AirPlay lyrics, the track's title, artist, album and length go to [lrclib.net](https://lrclib.net).
- The Service screen answers to anyone on your network while it is open, without a password. It shows firmware files only.
- Some commands in `tools/` can break a TV. None of them runs by default; [docs/commands.md](docs/commands.md) lists them with the way back.

## Development

You need a JDK and the Android SDK; Android Studio has both.

```bash
python3 -m unittest discover -s tests
python3 build.py all && python3 tools/apicheck.py
python3 tools/tv.py play <ip> song.wav --cover cover.jpg   # AirPlay without an iPhone, also to an emulator
python3 -m http.server -d docs                              # the browser demo
```

To add a language, copy `launcher/res/values/strings.xml` to `values-xx/` and translate it.

If you try it on another TV, please open an issue with the board name and what worked.

## License

[MIT](LICENSE). The ALAC decoder is a port of Apple's (Apache 2.0) and the font is JetBrains Mono (OFL), see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). App names and icons belong to their owners.
