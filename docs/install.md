# Install and build

## With adb

`python3 tools/tv.py install <ip>` (or an emulator serial such as `emulator-5554`) does the following:

1. Downloads the latest release, or takes `dist/hometv.apk` if you built one.
2. Remembers the current home app, installs the APK and makes it the home app.
3. Enables the remote helper and the dark system theme.
4. Writes every changed setting to `reports/state.json`.

Running it again is safe. To check the result:

```bash
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME   # com.hometv.shell/.HomeActivity
adb shell settings get secure enabled_accessibility_services                                                  # com.hometv.shell/com.hometv.shell.RemoteHelperService
```

The stock STARKOS firmware hides Developer options. On this board, ADB is in the CVTE factory menu: open the Service app → factory menu → **DEBUG** → **ADB**, then run `adb connect <ip>:5555`. Change nothing else in the factory menu (see [Risky commands](commands.md#risky-commands)).

**Before the first command.** Turn on network debugging on the TV: Settings → About → press "Build" seven times, then Developer options → "Network debugging" or "Wireless debugging". On the first connection the TV shows "Allow debugging?": tick "Always" and accept. If the TV shows a pairing code instead, run `adb pair <ip>:<port>` with the port and the code from that screen first.

**On Windows** use `py` instead of `python3`. No git? Press Code → Download ZIP on GitHub and unpack it.

**Google TV keeps its own home screen?** Some versions ignore the choice of a launcher. `tv.py install <ip> --replace` switches the stock one off. `--guard` leaves it alone and opens this one on top of it. `tv.py restore <ip>` undoes both.

## Without adb

Open `github.com/ka1nyy/android-tv-launcher/releases/latest/download/hometv.apk` in the TV's browser and then the downloaded file. Google TV has no browser: install Downloader (by AFTVnews) from its store and type the same address there. Android asks to allow installs from that app once.

If the TV cannot open GitHub, let a computer in the same network pass the file on:

```bash
python3 tools/share_apps.py
```

The script prints an address such as `http://192.168.1.20:8058` (if port 8058 is busy, it picks a free one). Open the address in the TV's Browser and choose "My TV". Then press Home and choose "My TV" → Always. After a manual install, turn on "My TV: remote helper" and "My TV: keyboard" in the Android accessibility and keyboard settings, if your firmware shows them.

## Other apps

The launcher ships no other apps. Download the ones you want from their official sources into `apps/`. `python3 tools/tv.py apps <ip> --check` checks the package, CPU architecture (this TV needs armeabi-v7a) and free space before installing. `share_apps.py` offers them too.

| File in `apps/` | App |
|---|---|
| `TVBro.apk` | [TV Bro](https://github.com/truefedex/tv-bro), a browser with a remote-friendly cursor |
| `SmartTube.apk` | [SmartTube](https://github.com/yuliskov/SmartTube), YouTube for TVs without Google services |
| `AppleMusic.apk` | Apple Music for Android |

## AirPlay

Settings → AirPlay speaker turns the receiver on and off. It needs the AirPort Express RSA key that every open-source AirPlay receiver uses. The key is not in this repository or in the APK: when you turn AirPlay on, the TV downloads one file of [shairport-sync](https://github.com/mikebrady/shairport-sync), takes the key out of it, checks it and keeps it in the app's private folder. Turning AirPlay off deletes it.

To try it without an iPhone, send any WAV file from a computer. This also works with an emulator:

```bash
python3 tools/tv.py play 192.168.1.50 song.wav --cover cover.jpg --title "Song" --artist "Band"
```

If the TV says that the key did not download, check its date: with a wrong one no secure connection works.

## Build

```bash
python3 build.py            # dist/hometv.apk
python3 build.py service    # dist/tv-service.apk, the standalone Service app
python3 build.py all
```

`build.py` finds the SDK through `ANDROID_HOME` / `ANDROID_SDK_ROOT` or the default Android Studio location on macOS, Linux and Windows. It finds the JDK through `JAVA_HOME`, Android Studio's bundled JBR or `javac` on `PATH`, and uses the newest `build-tools` and `platforms` it finds. It needs no internet connection.

The first build creates a signing key in `keys/hometv.jks`. **Keep that file:** Android installs an update only over an APK signed with the same key. To use your own keystore, set `HOMETV_KEYSTORE`, `HOMETV_KEY_ALIAS` and `HOMETV_KEY_PASS`.

**Greeting.** The screen says "Welcome home". To add a name, set `owner_name` in [`launcher/res/values/strings.xml`](../launcher/res/values/strings.xml).
