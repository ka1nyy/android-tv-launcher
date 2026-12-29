# How it is made

## Engineering decisions

- **A launcher on top of the stock firmware, not a custom ROM.** There are no vendor sources for this board, and PB802 firmware images are tied to the panel. A launcher can be removed with one command and works on the stock image that cannot run adb.
- **No Gradle, no AndroidX, no Kotlin.** `build.py` calls `aapt2`, `javac`, `d8`, `zipalign` and `apksigner` directly. The APK is 218 KB, builds offline in about 3 seconds and targets Android 5.0+ (minSdk 21; `tools/apicheck.py` lists the newer calls that need version checks). The cost is Java 8 syntax and hand-written UI code instead of layouts and libraries.
- **Canvas instead of Leanback or OpenGL.** Leanback brings cards and rows, exactly the look the launcher replaces, and pulls in AndroidX. OpenGL would add a GL surface and its lifecycle for one screen of dots. Canvas is enough: the swarm is 1,600 textured quads in one `drawVertices` call.
- **An AirPlay receiver instead of Bluetooth audio.** The firmware has no A2DP sink, so a phone cannot use the TV as a Bluetooth speaker. Third-party receivers are large and ad-supported. RAOP audio needs RSA and AES, which are in the Java standard library, plus an ALAC decoder of about 340 lines. Video mirroring needs Apple's FairPlay and is not attempted.
- **The bass is measured in the sound, not in the microphone or the visualizer.** Android's `Visualizer` needs the microphone permission. The audio thread already has every decoded packet, so [`Beat.java`](../launcher/src/com/hometv/shell/Beat.java) runs two one-pole filters at 130 Hz over it and stores the level together with the time when the packet will be heard. The picture asks for the level of a moment in the past, further back for the outer rings, and that delay is the ripple.
- **A unicast mDNS responder.** On this board, outgoing mDNS multicast never reaches other devices, so iPhones do not see the TV. `MdnsResponder.java` answers queries directly, next to the system `mdnsd`.
- **Clicks through accessibility nodes.** The TV reports no touchscreen and cancels injected gestures, so the cursor clicks the deepest clickable node under it.
- **Installation through the stock Browser.** The stock image has no Developer options, but its Browser installs APKs. `share_apps.py` uses only the Python standard library, so it runs on any computer.
- **Tests where they can run without a device.** They cover parsing of `dumpsys`/`cmd` output across Android versions, the ALAC decoder against a lossless fixture, and DNS name parsing with malformed packets. The UI and the device flows were checked by hand on an emulator and the TV.

## Files

```
build.py                   aapt2 → javac → d8 → zipalign → apksigner
launcher/
  AndroidManifest.xml      launcher, remote helper, keyboard, Service screen
  service/                 manifest of the standalone Service APK
  src/com/hometv/shell/
    HomeActivity.java      home screen, menus, intro; AppCatalog, MemoryCleaner, StatusText
    DotSwarmView.java      the dot swarm: flight, glow, waves; DotShapes turns glyphs, text
                           and icons into dot positions, DotBatch draws them in one call
    RemoteHelperService    accessibility service: remote keys, sleep and wake; NodeActions
                           clicks and scrolls, PointerView, RussianLayout
    AirPlayReceiver.java   RAOP session; RtspRequest, AudioPlayer (jitter buffer), Alac
                           (decoder), AirPlayKey, DacpRemote (play/pause back to the iPhone),
                           MdnsResponder, NowPlayingActivity, Lyrics
    Beat.java              bass meter; DotCover is the album cover that moves with it
    RemoteKeyboard.java    on-screen keyboard
    DiagnosticsActivity    Service screen and standalone diagnostics app; DeviceInfo,
                           DeviceReport, ReportServer (the LAN report on port 8765)
    PowerGuard, ScreensaverView, MenuSheet, NoticeBanner, EventLog, Sounds, Synth, …
docs/index.html, demo/     the browser demo: the same swarm in JavaScript and WebGL
tests/                     Python tests, Java tests and the ALAC fixture
tools/
  tv.py                    adb CLI entry point; commands live in tvlib/ (device, find,
                           probe, install, release, apps, tweaks, play)
  share_apps.py, dns-watch.py, apicheck.py, remote.py
```
