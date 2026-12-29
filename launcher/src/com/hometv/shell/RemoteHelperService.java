package com.hometv.shell;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.InputDevice;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Remote-control helper: an accessibility service that bridges the remote and apps.
 *
 * 1. Pointer. Phone apps (Chrome, Apple Music) are built for touch and can't be navigated
 *    with D-pad arrows. In them a pointer appears automatically: arrows move it, OK clicks
 *    (long OK = long press), and hitting a screen edge scrolls the page. The control under
 *    the pointer gets a soft highlight, iPad-style. In any other app the pointer is toggled
 *    by long-pressing Back. While the on-screen keyboard is open, arrows go to it. After 5 s
 *    without remote input the pointer hides; the next key press brings it back. A real mouse
 *    or keyboard works as usual and hides the pointer while in use. Requires Android 7.0+.
 *
 * 2. Home interception: a fallback for firmwares where the Home key is hard-wired to the stock
 *    launcher. As soon as its main activity opens, this launcher is started on top.
 *
 * What the service sees: the foreground package; remote key events (to tell a long Back from
 * a short one; everything else passes through untouched while the pointer is off); screen
 * content, only the node chain under the pointer (to pick what to highlight).
 * Nothing is recorded, and the launcher has no Internet permission.
 * The service is enabled/disabled by tools/tv.py.
 */
public class RemoteHelperService extends AccessibilityService {

    private static final int TV = 0, TOUCH = 1, OTHER = 2;

    private static RemoteHelperService running;

    /** The home screen is visible: hide the pointer. */
    static void hidePointer() {
        RemoteHelperService a = running;
        if (a == null) return;
        a.current = a.getPackageName();
        a.setPointer(false);
    }

    /** TV power-off menu and "screen off" (for the «Питание» (Power) button on the home screen). */
    static final int POWER_MENU = 6, SLEEP = 8;

    /** Asks the system to perform a global action; false if the service is off or the firmware refused. */
    static boolean global(int action) {
        RemoteHelperService a = running;
        try {
            return a != null && a.performGlobalAction(action);
        } catch (Throwable t) {
            return false;
        }
    }

    // shared with the home screen
    /** Whether the service is enabled in system settings. */
    static boolean enabled(Context c) {
        try {
            String on = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return on != null && on.contains(c.getPackageName() + "/");
        } catch (Exception e) {
            return false;
        }
    }

    /** Whether the pointer can be shown on this TV. */
    static boolean pointerAvailable(Context c) {
        return Build.VERSION.SDK_INT >= 24 && enabled(c) && new Prefs(c).cursorEnabled();
    }

    /** Whether an app needs the pointer: the user's explicit choice first, otherwise a guess from the app itself. */
    static boolean wantsPointer(Context c, Prefs prefs, String pkg) {
        if (ownCursor(pkg)) return false;
        if (prefs.pointerOn().contains(pkg)) return true;
        if (prefs.pointerOff().contains(pkg)) return false;
        return kindOf(c.getPackageManager(), pkg) == TOUCH;
    }

    /**
     * Apps with their own remote-friendly cursor (TV Bro). Our pointer on top would only steal
     * the arrows and OK, so it is never enabled in them.
     */
    static boolean ownCursor(String pkg) {
        return "com.phlox.tvwebbrowser".equals(pkg);
    }

    /**
     * Apps that don't understand this remote's OK: it sends NUMPAD_ENTER while they expect
     * DPAD_CENTER. In these apps we click the focused node ourselves.
     */
    static boolean deafToOk(String pkg) {
        return "ru.kinopoisk.yandex.tv".equals(pkg);
    }

    private long okPressedAt;

    /** Remote OK in an app that ignores it: click the focused node. */
    private boolean pressFocused(KeyEvent e, boolean down) {
        if (down) {
            if (e.getRepeatCount() == 0) okPressedAt = SystemClock.uptimeMillis();
            return true;
        }
        boolean longPress = SystemClock.uptimeMillis() - okPressedAt > 600;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        AccessibilityNodeInfo n = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        boolean ok = false;
        // Focus may sit on an inner child; walk up to the clickable ancestor.
        for (int i = 0; n != null && i < 6 && !ok; i++) {
            ok = longPress && n.isLongClickable() ? n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                    : n.isClickable() && n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            if (!ok) n = n.getParent();
        }
        android.util.Log.i("HomeTV-Remote", "OK on behalf of the app: " + (n == null ? "nothing focused" : NodeActions.label(n) + " " + ok));
        return true;
    }

    /**
     * TV: the app handles a remote; TOUCH: built for touch; OTHER: not a launchable app
     * (keyboard, system windows).
     * Apps preinstalled in the firmware are treated as TV apps: they were built for this TV.
     */
    private static int kindOf(PackageManager pm, String pkg) {
        // Chrome is a phone app even when the vendor bundles it in the firmware.
        if (pkg.equals("com.android.chrome")) return TOUCH;
        boolean leanback = has(pm, pkg, Intent.CATEGORY_LEANBACK_LAUNCHER);
        // Apple Music too, but a build with a TV launcher banner doesn't need the pointer.
        if (pkg.equals("com.apple.android.music") && !leanback) return TOUCH;
        if (leanback || has(pm, pkg, Intent.CATEGORY_HOME)) return TV;
        if (!has(pm, pkg, Intent.CATEGORY_LAUNCHER)) return OTHER;
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) return TV;
        } catch (Exception ignored) {
        }
        return TOUCH;
    }

    private static boolean has(PackageManager pm, String pkg, String category) {
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(pkg);
            return !pm.queryIntentActivities(intent, 0).isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    // service
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** Main activities of third-party launchers, as "package/class". */
    private final Set<String> stockHomes = new HashSet<>();
    private final Map<String, Integer> kinds = new HashMap<>();

    private Prefs prefs;
    private WindowManager wm;
    private int screenW, screenH;
    private float unit;
    /** The app currently on screen (ignoring keyboards and system windows). */
    private String current;

    @Override
    protected void onServiceConnected() {
        running = this;
        prefs = new Prefs(this);
        EventLog.init(this);
        EventLog.add("Power", "launcher started, TV uptime " + SystemClock.elapsedRealtime() / 60_000 + " min");
        AirPlayReceiver.get(this).start();
        AirScreenAnnouncer.get(this).start(); // screen mirroring via AirScreen: we advertise it on the network ourselves
        PowerGuard.get(this).start();  // overheating, auto power-off, sleep timer
        try {
            android.content.IntentFilter f = new android.content.IntentFilter(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED);
            registerReceiver(wake, f);
        } catch (Exception ignored) {
        }
        watchNetwork();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        Point p = new Point();
        wm.getDefaultDisplay().getRealSize(p);
        screenW = Math.max(p.x, p.y);
        screenH = Math.min(p.x, p.y);
        unit = Math.min(screenW / 960f, screenH / 540f);

        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        try {
            for (ResolveInfo ri : getPackageManager().queryIntentActivities(home, 0)) {
                ActivityInfo ai = ri.activityInfo;
                if (ai == null || ai.packageName.equals(getPackageName())) continue;
                // Settings hosts the system boot screen; it must not be intercepted.
                if (ai.packageName.contains("settings")) continue;
                stockHomes.add(ai.packageName + "/" + ai.name);
                if (ai.targetActivity != null) stockHomes.add(ai.packageName + "/" + ai.targetActivity);
            }
        } catch (Exception ignored) {
        }

        // Interception was just enabled or the TV just booted. If the stock launcher is
        // already showing, no window-opened event will arrive, so show ours right away.
        if (prefs.guard()) showHome();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (cursor != null) {
                if (Build.VERSION.SDK_INT >= 28 && (event.getWindowChanges()
                        & (AccessibilityEvent.WINDOWS_CHANGE_ADDED | AccessibilityEvent.WINDOWS_CHANGE_REMOVED)) == 0) return;
                if (Build.VERSION.SDK_INT >= 28) imeCheckedAt = 0;
                if (keyboardUp()) hideForKeyboard();
            }
            return;
        }
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        if (event.getPackageName() == null) return;
        String pkg = event.getPackageName().toString();

        if (prefs.guard() && event.getClassName() != null
                && stockHomes.contains(pkg + "/" + event.getClassName())) {
            showHome();
            return;
        }

        // Ignore our own windows: the pointer and banner overlays also send this event (otherwise
        // the pointer would turn itself off). When our home screen comes to the front it
        // reports that directly via hidePointer().
        if (pkg.equals(getPackageName())) return;
        Integer kind = kinds.get(pkg);
        if (kind == null) {
            if (kinds.size() > 64) kinds.clear();
            kind = kindOf(getPackageManager(), pkg);
            kinds.put(pkg, kind);
        }
        if (ownCursor(pkg)) {
            current = pkg;
            setPointer(false);
            return;
        }
        boolean forced = prefs.pointerOn().contains(pkg);
        // Keyboards and system windows open over the app; don't switch modes because of them.
        if (kind == OTHER && !forced) return;
        current = pkg;
        setPointer(prefs.cursorEnabled() && (forced || (kind == TOUCH && !prefs.pointerOff().contains(pkg))));
    }

    @Override
    public void onInterrupt() {
    }

    /** TV was turned on from the remote: greet on the home screen. */
    private final android.content.BroadcastReceiver wake = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED.equals(i.getAction())) {
                int bt = i.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1);
                EventLog.add("Remote", "Bluetooth: " + btName(bt) + (standby != null && standby.isHeld() ? " (screen off)" : ""));
                // Firmware shut Bluetooth down before deep sleep: turn it back on immediately without
                // waiting for the periodic check; only seconds remain before deep sleep.
                if (standby != null && standby.isHeld() && bt == android.bluetooth.BluetoothAdapter.STATE_OFF) {
                    ui.removeCallbacks(btOn);
                    ui.post(btOn);
                }
                return;
            }
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                EventLog.add("Power", "screen off");
                keepAwake(true);
                return;
            }
            EventLog.add("Power", "screen on");
            keepAwake(false);
            AirPlayReceiver air = AirPlayReceiver.peek();
            if (air != null && air.connected) return; // music is playing from an iPhone; don't interfere
            try {
                startActivity(new Intent(RemoteHelperService.this, HomeActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("intro", true));
            } catch (RuntimeException e) {
                android.util.Log.w("HomeTV-Remote", "home screen did not open after wake-up", e);
            }
        }
    };

    /**
     * The remote's power key arrives over Bluetooth. On power-off the firmware (CVTE
     * BluetoothSuspendThread) fully disables Bluetooth and about 20 s later puts the TV into
     * deep sleep (STR), ignoring our wake locks. If Bluetooth is off by then, the remote can no
     * longer wake the TV; only the button on the chassis can. So we listen for the
     * "Bluetooth off" broadcast and immediately re-enable it; a timer check covers the case
     * where the broadcast doesn't arrive.
     */
    private android.os.PowerManager.WakeLock standby;

    private static final long BT_CHECK_MS = 15_000;
    private int btChecks;

    @SuppressWarnings({"deprecation", "MissingPermission"})
    private final Runnable btOn = new Runnable() {
        @Override
        public void run() {
            ui.removeCallbacks(this);
            if (standby == null || !standby.isHeld()) return; // screen is already on
            try {
                android.bluetooth.BluetoothAdapter a = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
                if (a != null) {
                    int state = a.getState();
                    boolean off = state == android.bluetooth.BluetoothAdapter.STATE_OFF;
                    boolean asked = off && a.enable();
                    // Always log the first checks; after that only when we had to re-enable.
                    if (off || btChecks < 4) {
                        EventLog.add("Remote", "sleep: Bluetooth " + (off ? "off"
                                + (asked ? ", turning on" : ", turning on was refused") : btName(state)));
                    }
                }
            } catch (Exception e) {
                android.util.Log.w("HomeTV-Remote", "sleep: Bluetooth", e);
            }
            btChecks++;
            // The firmware kills Bluetooth right after power-off, so poll more often for the first seconds.
            ui.postDelayed(this, btChecks < 6 ? 3000 : BT_CHECK_MS);
        }
    };

    private static String btName(int state) {
        switch (state) {
            case android.bluetooth.BluetoothAdapter.STATE_OFF: return "off";
            case android.bluetooth.BluetoothAdapter.STATE_TURNING_ON: return "turning on";
            case android.bluetooth.BluetoothAdapter.STATE_ON: return "on";
            case android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF: return "turning off";
            case 15: return "remote only (BLE)"; // BluetoothAdapter.STATE_BLE_ON, hidden constant
            default: return "state " + state;
        }
    }

    /** Wi-Fi dropped or came back: log it and re-advertise AirPlay on the network. */
    private void watchNetwork() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            cm.registerDefaultNetworkCallback(new android.net.ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(android.net.Network n) {
                    EventLog.add("Net", "network is up");
                    ui.postDelayed(() -> AirPlayReceiver.get(RemoteHelperService.this).readvertise(), 2000);
                }

                @Override
                public void onLost(android.net.Network n) {
                    boolean screen = ((android.os.PowerManager) getSystemService(POWER_SERVICE)).isInteractive();
                    EventLog.add("Net", "network lost" + (screen ? " WITH THE SCREEN ON" : " (the TV is going to sleep)"));
                }
            });
        } catch (Exception e) {
            android.util.Log.w("HomeTV-Net", "cannot watch the network", e);
        }
    }

    private void keepAwake(boolean on) {
        try {
            if (on) {
                if (standby == null) {
                    android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                    standby = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "hometv:remote-wake");
                    standby.setReferenceCounted(false);
                }
                standby.acquire();
                EventLog.add("Remote", "keeping the remote's Bluetooth connected");
                // The firmware disables Bluetooth on power-off; turn it back on,
                // otherwise the remote's power key can't reach the TV.
                btChecks = 0;
                ui.removeCallbacks(btOn);
                ui.postDelayed(btOn, 1500);
            } else {
                ui.removeCallbacks(btOn);
                if (standby != null && standby.isHeld()) standby.release();
            }
        } catch (Exception e) {
            android.util.Log.w("HomeTV-Remote", "sleep", e);
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        try {
            unregisterReceiver(wake);
        } catch (Exception ignored) {
        }
        running = null;
        backDown = false;
        ui.removeCallbacks(backHold);
        setPointer(false);
        dropNotice();
        return super.onUnbind(intent);
    }

    private void showHome() {
        try {
            startActivity(new Intent(this, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            android.util.Log.w("HomeTV-Remote", "home screen did not open", e);
        }
    }

    // overlay banners
    private NoticeBanner notice;

    private void notice(int glyph, int color, String title, String detail) {
        try {
            if (notice == null) {
                notice = new NoticeBanner(this, unit);
                notice.onGone(this::dropNotice);
                WindowManager.LayoutParams p = overlay(WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT);
                p.gravity = Gravity.TOP | Gravity.RIGHT;
                p.x = Math.round(screenW * 0.05f);
                p.y = Math.round(screenH * 0.06f);
                wm.addView(notice, p);
            }
            notice.show(glyph, color, title, detail, 3200);
        } catch (Exception e) {
            notice = null;
        }
    }

    private void dropNotice() {
        if (notice == null) return;
        try {
            wm.removeView(notice);
        } catch (Exception ignored) {
        }
        notice = null;
    }

    /** Topmost overlay window that intercepts neither touches nor keys. */
    private static WindowManager.LayoutParams overlay(int w, int h) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        return p;
    }

    // remote keys
    private boolean backDown, backLong;

    /** Back held longer than 0.65 s: toggle the pointer for this app. */
    private final Runnable backHold = () -> {
        if (!backDown) return;
        backLong = true;
        String pkg = current;
        if (pkg == null || pkg.equals(getPackageName())) return;
        toggleCursor();
    };

    /** Toggle the pointer for the app currently on screen. */
    private void toggleCursor() {
        String pkg = current;
        if (pkg == null || pkg.equals(getPackageName())) {
            notice(Glyph.CURSOR, 0xFF0A84FF, getString(R.string.cursor_for_apps),
                    getString(R.string.cursor_for_apps_detail));
            return;
        }
        if (ownCursor(pkg)) {
            setPointer(false);
            notice(Glyph.CURSOR, 0xFF0A84FF, getString(R.string.cursor_browser),
                    getString(R.string.cursor_browser_detail));
            return;
        }
        boolean on = this.cursor == null;
        prefs.setPointer(pkg, on);
        setPointer(on);
        notice(Glyph.CURSOR, 0xFF0A84FF, getString(on ? R.string.cursor_on : R.string.cursor_off),
                getString(on ? R.string.cursor_on_detail
                        : R.string.cursor_off_detail));
    }

    // KY-BL01 remote
    //
    // The bundled Bluetooth remote pretends to be a PC keyboard: Back sends Esc,
    // Home sends KEYCODE_MOVE_HOME, the color keys send ", . ` /", and rewind/fast-forward
    // and pause send PageUp, PageDown, Insert, Stop. Apps don't understand these,
    // so we map them here by Linux scan code and perform the intended action.
    // Codes captured from the remote with getevent. Remote only: a real keyboard
    // with the same keys works as usual.

    private static final int SC_BACK = 1;          // Esc
    private static final int SC_EXIT = 14;         // Backspace
    private static final int SC_HOME = 102;        // Home
    private static final int SC_CH_DOWN = 12;      // «-»
    private static final int SC_CH_UP = 13;        // «=»
    private static final int SC_PLAY = 135;         // Paste
    private static final int SC_REWIND = 104;       // PageUp
    private static final int SC_FORWARD = 109;      // PageDown
    private static final int SC_STOP = 128;         // Stop
    private static final int SC_MIC = 63;          // F5
    private static final int SC_PRIME = 90;        // Katakana
    private static final int SC_STORE = 91;        // Hiragana
    private static final int SC_RED = 51;          // «,»
    private static final int SC_GREEN = 52;        // «.»
    private static final int SC_YOUTUBE = 123;     // Hanja
    private static final int SC_BLUE = 53;         // «/»
    private static final int SC_INPUT = 129;       // Again
    private static final int SC_MENU = 130;        // Props («≡»)
    private static final int SC_MIRACAST = 134;    // Open
    private static final int SC_YELLOW = 41;       // «`»
    private static final int SC_INFO = 191;        // F21
    private static final int SC_USB = 193;         // F23

    private static boolean fromRemote(KeyEvent e) {
        InputDevice d = e.getDevice();
        if (d == null) return false;
        String name = d.getName();
        return (name != null && name.startsWith("KY-BL")) || d.getVendorId() == 0x005d;
    }

    /** Remote key that needs translating; null lets it through unchanged. */
    private Boolean remoteKey(KeyEvent e) {
        int sc = e.getScanCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && e.getRepeatCount() == 0;
        if (first) android.util.Log.i("HomeTV-Remote", "sc=" + sc + " key=" + KeyEvent.keyCodeToString(e.getKeyCode())
                + " app=" + current);
        switch (sc) {
            case SC_BACK:
                return remoteBack(e, down);
            case SC_EXIT:
                if (keyboardUp()) return null; // keyboard is open: delete a character
                // fall through
            case SC_HOME:
                if (first) {
                    hideForKeyboard();
                    performGlobalAction(GLOBAL_ACTION_HOME);
                }
                return true;
            case SC_RED:
                if (first) toggleCursor();
                return true;
            case SC_GREEN:
                if (first) open(getString(R.string.open_browser), app("com.phlox.tvwebbrowser"));
                return true;
            case SC_YELLOW:
                if (first) open("Bluetooth", new Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                        new Intent("com.google.android.intent.action.CONNECT_INPUT"));
                return true;
            case SC_BLUE:
                if (first) open(getString(R.string.settings), new Intent(Settings.ACTION_SETTINGS));
                return true;
            case SC_MENU:
            case SC_STORE:
                if (first) open(getString(R.string.all_apps),
                        new Intent(this, HomeActivity.class).putExtra("all_apps", true));
                return true;
            case SC_YOUTUBE:
                if (first) open("YouTube", app("com.google.android.youtube.tv"),
                        app("com.yandex.tv.ytplayer"), app("org.smarttube.stable"));
                return true;
            case SC_PRIME:
                if (first) open(getString(R.string.app_kinopoisk), app("ru.kinopoisk.tv"), app("ru.kinopoisk.yandex.tv"));
                return true;
            case SC_MIRACAST:
                if (first) open(getString(R.string.app_music), app("com.yandex.tv.music"));
                return true;
            case SC_MIC:
                if (first) open(getString(R.string.open_alice), new Intent(Intent.ACTION_ASSIST),
                        new Intent(Intent.ACTION_VOICE_COMMAND));
                return true;
            case SC_INPUT:
                if (first) open(getString(R.string.open_sources),
                        screen("com.yandex.tv.live", "com.yandex.tv.live.input.SourceActivity"),
                        screen("com.cvte.tv.globalui", "com.cvte.tv.globalui.InputSourceActivity"));
                return true;
            case SC_INFO:
                if (first) open(getString(R.string.service), new Intent(this, DiagnosticsActivity.class));
                return true;
            case SC_USB:
                if (first) open(getString(R.string.open_usb), app("com.cvte.tv.media"));
                return true;
            case SC_PLAY:
                if (first) media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                return true;
            case SC_STOP:
                if (first) media(KeyEvent.KEYCODE_MEDIA_STOP);
                return true;
            case SC_REWIND:
                if (down) media(KeyEvent.KEYCODE_MEDIA_REWIND);
                return true;
            case SC_FORWARD:
                if (down) media(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD);
                return true;
            case SC_CH_UP:
                if (down) scrollPage(-1);
                return true;
            case SC_CH_DOWN:
                if (down) scrollPage(1);
                return true;
            default:
                return null;
        }
    }

    /**
     * Back from the remote fires on key down, with no long-press mode (the pointer uses the red key).
     * The Bluetooth remote sometimes delivers key up late, which would otherwise be
     * mistaken for a long press and swallow Back.
     */
    private boolean remoteBack(KeyEvent e, boolean down) {
        if (down && e.getRepeatCount() == 0) {
            ui.removeCallbacks(backHold);
            backDown = false;
            if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
                android.util.Log.w("HomeTV-Remote", "Back did not work in " + current);
            }
        }
        return true;
    }

    private Intent app(String pkg) {
        PackageManager pm = getPackageManager();
        try {
            Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
            return i != null ? i : pm.getLaunchIntentForPackage(pkg);
        } catch (Exception e) {
            return null;
        }
    }

    private static Intent screen(String pkg, String cls) {
        return new Intent().setClassName(pkg, cls);
    }

    /** Opens the first intent that resolves. */
    private void open(String label, Intent... intents) {
        for (Intent i : intents) {
            if (i == null) continue;
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (Exception ex) {
                android.util.Log.w("HomeTV-Remote", label + ": " + ex);
            }
        }
        notice(Glyph.INFO, 0xFFFF453A, getString(R.string.does_not_open, label), getString(R.string.not_on_this_tv));
    }

    /** Rewind/fast-forward and pause: a real media key sent to the active player. */
    private void media(int code) {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        } catch (Exception ignored) {
        }
    }

    /** CH+ and CH-: scroll the page like a finger swipe. 1 = down, -1 = up. */
    private void scrollPage(int dir) {
        long now = SystemClock.uptimeMillis();
        if (now - lastScroll < 250) return;
        lastScroll = now;
        float cx = cursor != null ? x : screenW / 2f, cy = cursor != null ? y : screenH / 2f;
        if (!touchWorks()) {
            nodes.scrollAt(Math.round(cx), Math.round(cy), 0, dir, screenW / 2, screenH / 2);
            return;
        }
        float len = screenH * 0.3f;
        stroke.rewind();
        stroke.moveTo(cx, screenH / 2f + dir * len);
        stroke.lineTo(cx, screenH / 2f - dir * len);
        final int px = Math.round(cx), py = Math.round(cy);
        gesture(stroke, 220, () -> nodes.scrollAt(px, py, 0, dir, screenW / 2, screenH / 2));
    }

    /**
     * Devices that have typed letters are real keyboards. The device descriptor can't be
     * trusted: many Bluetooth remotes report themselves as full keyboards.
     * A remote never sends letters, so its arrows always move the pointer.
     */
    private final Set<Integer> keyboards = new HashSet<>();

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) PowerGuard.get(this).touch();
        // Real mouse: the system draws its own pointer, so ours hides meanwhile.
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            hideForKeyboard();
            return false;
        }
        boolean remote = fromRemote(event);
        // Our own IME (RemoteKeyboard) handles the remote's OK and the Russian layout itself; the fallback
        // hacks for third-party keyboards apply only when it isn't selected.
        boolean ownIme = ownKeyboard();
        if (!ownIme && event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER && keyboardUp()) {
            Boolean pressed = imeOk(event);
            if (pressed != null) return pressed;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            InputDevice d = event.getDevice();
            android.util.Log.i("HomeTV-Remote", "key " + KeyEvent.keyCodeToString(event.getKeyCode())
                    + " sc=" + event.getScanCode() + " dev=" + (d == null ? "?" : d.getName()
                    + " v=" + Integer.toHexString(d.getVendorId())) + " remote=" + remote);
        }
        if (remote) {
            Boolean handled = remoteKey(event);
            if (handled != null) return handled;
        }

        if (!remote && !ownIme) {
            Boolean typed = russian(event);
            if (typed != null) return typed;
        }

        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;

        // Back is handled before everything else, from any device.
        if (code == KeyEvent.KEYCODE_BACK && Build.VERSION.SDK_INT >= 24) return back(event, down);

        if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) {
            if (down && event.getDeviceId() > 0) {
                if (keyboards.size() > 8) keyboards.clear();
                keyboards.add(event.getDeviceId());
            }
            hideForKeyboard(); // user is typing: the pointer must not cover the text
            return false;
        }

        if (remote && code == KeyEvent.KEYCODE_NUMPAD_ENTER && cursor == null && current != null
                && deafToOk(current) && !keyboardUp()) {
            return pressFocused(event, down);
        }

        if (cursor == null) return false;
        boolean arrow = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        if (!arrow && !ok) return false; // volume, pause and the rest go to the app as usual

        // A real keyboard's arrows and Enter belong to text editing, not the pointer.
        if (keyboards.contains(event.getDeviceId())) {
            hideForKeyboard();
            return false;
        }

        // On-screen keyboard is open: arrows and OK go to it, and the pointer hides meanwhile.
        if (!okDown && dx == 0 && dy == 0 && keyboardUp()) {
            hideForKeyboard();
            return false;
        }

        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return move(down, -1, 0);
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return move(down, 1, 0);
            case KeyEvent.KEYCODE_DPAD_UP:
                return move(down, 0, -1);
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return move(down, 0, 1);
            default:
                if (down) {
                    if (!okDown) {
                        okDown = true;
                        // The pointer hid recently, so the user remembers where it is: show it and click
                        // at once. If it was hidden for long, the first OK only
                        // reveals its position; we don't click blind.
                        boolean longHidden = hidden && SystemClock.uptimeMillis() - hiddenAt > BLIND_MS;
                        wake();
                        longDone = longHidden;
                        if (!longDone) ui.postDelayed(longTap, 600);
                    }
                } else if (okDown) {
                    okDown = false;
                    ui.removeCallbacks(longTap);
                    if (!longDone) tap(false);
                }
                return true;
        }
    }

    /**
     * Back: short press is a normal Back, long press toggles the pointer.
     * Ownership of the press is decided once on key down and kept until key up.
     * Otherwise, if the window changes mid-press, one half would go to us and the other to
     * the system, and Back would be lost.
     */
    private boolean back(KeyEvent event, boolean down) {
        if (down) {
            if (event.getRepeatCount() > 0) return backDown; // repeats while held go the same way
            ui.removeCallbacks(backHold);
            backLong = false;
            // Only in other apps: our home screen handles Back itself.
            backDown = prefs.cursorEnabled() && current != null && !current.equals(getPackageName());
            if (backDown) ui.postDelayed(backHold, 650);
            return backDown;
        }
        if (!backDown) return false; // key down went to the system, so key up does too
        backDown = false;
        ui.removeCallbacks(backHold);
        // Short press goes to the app as a regular Back.
        if (!backLong && !event.isCanceled()) performGlobalAction(GLOBAL_ACTION_BACK);
        return true;
    }

    private void hideForKeyboard() {
        if (hidden || cursor == null) return;
        hidden = true;
        hideHover();
        cursor.motion.cancel();
        cursor.setAlpha(0f);
        dx = dy = 0;
        okDown = false;
        ui.removeCallbacks(mover);
        ui.removeCallbacks(longTap);
        ui.removeCallbacks(hoverCheck);
        ui.removeCallbacks(hider);
    }

    private boolean imeUp;
    private long imeCheckedAt;

    // Russian keyboard layout
    /**
     * This firmware has no layout settings screen for physical keyboards, so they type Latin
     * only. We switch layouts ourselves: Ctrl+Space, Alt+Shift or Win+Space.
     * In Russian mode a key (JCUKEN layout) is inserted directly into the focused input field.
     */
    private boolean ru;
    private final java.util.Set<Integer> swallowed = new java.util.HashSet<>();

    private Boolean russian(KeyEvent e) {
        InputDevice d = e.getDevice();
        if (d == null || d.isVirtual() || d.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC) return null;
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (!down) return swallowed.remove(code) ? Boolean.TRUE : null;

        boolean ctrl = e.isCtrlPressed(), alt = e.isAltPressed(), meta = e.isMetaPressed(), shift = e.isShiftPressed();
        boolean toggle = (code == KeyEvent.KEYCODE_SPACE && (ctrl || meta))
                || ((code == KeyEvent.KEYCODE_SHIFT_LEFT || code == KeyEvent.KEYCODE_SHIFT_RIGHT) && alt)
                || ((code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_ALT_RIGHT) && shift)
                || code == KeyEvent.KEYCODE_LANGUAGE_SWITCH;
        if (toggle) {
            if (e.getRepeatCount() == 0) {
                ru = !ru;
                notice(Glyph.CHECK, ru ? 0xFF0A84FF : 0xFF8E8E93, ru ? "Русский" : "English",
                        getString(R.string.switch_language));
            }
            if (code == KeyEvent.KEYCODE_SPACE) swallowed.add(code);
            return code == KeyEvent.KEYCODE_SPACE ? Boolean.TRUE : null;
        }
        if (!ru || ctrl || alt || meta) return null;

        String ch = RussianLayout.charFor(code, shift ^ e.isCapsLockOn(), shift);
        if (ch == null) return null;
        if (!nodes.insertText(ch)) return null; // no input field: let the key through as usual
        hideForKeyboard();
        swallowed.add(code);
        return true;
    }

    private boolean ownKeyboard() {
        try {
            String ime = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            return ime != null && ime.startsWith(getPackageName() + "/");
        } catch (Exception e) {
            return false;
        }
    }

    private boolean keyboardUp() {
        long now = SystemClock.uptimeMillis();
        if (now - imeCheckedAt < 400) return imeUp;
        imeCheckedAt = now;
        imeUp = false;
        try {
            List<AccessibilityWindowInfo> list = getWindows();
            for (AccessibilityWindowInfo w : list) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    imeUp = true;
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        return imeUp;
    }

    // pointer
    private final NodeActions nodes = new NodeActions(this);
    private PointerView cursor; // null while there is no pointer
    private HoverFrameView hover;
    private WindowManager.LayoutParams lp, hoverLp;
    private int size;
    private float x, y;
    private int dx, dy; // direction of travel while an arrow is held
    private long heldSince, lastTick, lastScroll, lastRelease;
    private int streak; // number of consecutive short arrow presses in the same direction
    private boolean okDown, longDone;
    private boolean hidden; // hidden because the remote has been idle
    private boolean hovering;

    private void setPointer(boolean on) {
        if (Build.VERSION.SDK_INT < 24) on = false; // dispatching gestures requires Android 7.0+
        if (on == (cursor != null)) return;

        if (on) {
            size = Math.max(28, Math.round(30 * unit));
            x = screenW / 2f;
            y = screenH / 2f;
            // Windows sized to the pointer and the highlighted control, not full-screen: an extra
            // full-screen layer would force the weak GPU to recomposite everything, video included.
            try {
                hover = new HoverFrameView(this, unit);
                hover.setVisibility(View.INVISIBLE);
                hoverLp = overlay(1, 1);
                wm.addView(hover, hoverLp);
            } catch (Exception e) {
                hover = null;
            }
            cursor = new PointerView(this);
            cursor.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            lp = overlay(size, size);
            try {
                wm.addView(cursor, lp);
                place();
            } catch (Exception e) {
                cursor = null;
                removeHover();
                return;
            }
            wake();
            ui.postDelayed(hoverCheck, 140);
        } else {
            dx = dy = 0;
            okDown = false;
            hidden = false;
            hovering = false;
            ui.removeCallbacks(mover);
            ui.removeCallbacks(longTap);
            ui.removeCallbacks(hider);
            ui.removeCallbacks(hoverCheck);
            try {
                wm.removeView(cursor);
            } catch (Exception ignored) {
            }
            cursor = null;
            removeHover();
        }
    }

    private void removeHover() {
        if (hover == null) return;
        try {
            wm.removeView(hover);
        } catch (Exception ignored) {
        }
        hover = null;
    }

    private void place() {
        lp.x = Math.round(x - size / 2f);
        lp.y = Math.round(y - size / 2f);
        try {
            wm.updateViewLayout(cursor, lp);
        } catch (Exception ignored) {
        }
    }

    private static final int IDLE_MS = 8000;
    /** How long the pointer may stay hidden for OK to still click immediately rather than just reveal it. */
    private static final long BLIND_MS = 60_000;
    private long hiddenAt;

    private final Runnable hider = new Runnable() {
        @Override
        public void run() {
            if (cursor == null) return;
            if (dx != 0 || dy != 0 || okDown) { // key is still held
                ui.postDelayed(this, IDLE_MS);
                return;
            }
            hidden = true;
            hiddenAt = SystemClock.uptimeMillis();
            hideHover();
            cursor.look(1f, 0f, 180);
        }
    };

    /** Remote input: show the pointer and restart the auto-hide timer. */
    private boolean wake() {
        ui.removeCallbacks(hider);
        ui.postDelayed(hider, IDLE_MS);
        if (!hidden || cursor == null) return false;
        hidden = false;
        cursor.motion.cancel();
        cursor.setAlpha(1f);
        ui.postDelayed(hoverCheck, 140);
        return true;
    }

    /** OK held longer than 0.6 s counts as a long press. */
    private final Runnable longTap = new Runnable() {
        @Override
        public void run() {
            if (cursor == null || !okDown) return;
            longDone = true;
            tap(true);
        }
    };

    private boolean move(boolean down, int mx, int my) {
        long now = SystemClock.uptimeMillis();
        if (down) wake();
        if (!down) {
            if (dx != 0 || dy != 0) lastRelease = now;
            dx = dy = 0;
            ui.removeCallbacks(mover);
            ui.removeCallbacks(hoverCheck);
            ui.postDelayed(hoverCheck, 140); // pointer stopped: check what is under it
        } else if (dx != mx || dy != my) {
            // Some remotes send key repeats while held, others send rapid separate presses.
            // For the latter we accelerate by the count of consecutive presses in one direction.
            boolean same = mx == lastDx && my == lastDy && now - lastRelease < 300;
            streak = same ? Math.min(10, streak + 1) : 0;
            lastDx = dx = mx;
            lastDy = dy = my;
            ui.removeCallbacks(mover);
            ui.removeCallbacks(hoverCheck);
            // A short press nudges the pointer slightly, for hitting small links.
            // Smooth accelerated movement starts only while the arrow is held.
            step(screenW / 160f * (1f + streak));
            heldSince = lastTick = now + HOLD_MS;
            ui.postDelayed(mover, HOLD_MS);
        }
        return true;
    }

    private static final int HOLD_MS = 150;
    private int lastDx, lastDy;

    /** While an arrow is held the pointer accelerates; speed is time-based, not frame-based. */
    private final Runnable mover = new Runnable() {
        @Override
        public void run() {
            if (cursor == null || (dx == 0 && dy == 0)) return;
            long now = SystemClock.uptimeMillis();
            float dt = Math.max(0, Math.min(50, now - lastTick)) / 1000f;
            lastTick = now;
            float speed = screenW * 0.22f * Math.min(4f, 1f + Math.max(0, now - heldSince) / 350f);
            step(speed * dt);
            ui.postDelayed(this, 16);
        }
    };

    private void step(float distance) {
        float nx = x + dx * distance, ny = y + dy * distance;
        if (nx < 0 || nx > screenW - 1 || ny < 0 || ny > screenH - 1) {
            // Hit the edge: scroll the page in that direction.
            long now = SystemClock.uptimeMillis();
            if (now - lastScroll > 350) {
                lastScroll = now;
                final int px = Math.round(x), py = Math.round(y), sx = dx, sy = dy;
                if (!touchWorks()) {
                    nodes.scrollAt(px, py, sx, sy, screenW / 2, screenH / 2);
                } else {
                    float cx = screenW / 2f, cy = screenH / 2f;
                    float lenX = screenW * 0.25f, lenY = screenH * 0.25f;
                    stroke.rewind();
                    stroke.moveTo(cx + dx * lenX, cy + dy * lenY);
                    stroke.lineTo(cx - dx * lenX, cy - dy * lenY);
                    gesture(stroke, 180, () -> nodes.scrollAt(px, py, sx, sy, screenW / 2, screenH / 2));
                }
            }
        }
        x = Math.max(0, Math.min(screenW - 1, nx));
        y = Math.max(0, Math.min(screenH - 1, ny));
        if (hovering) hideHover();
        place();
    }

    /** One Path for all gestures: the system copies it, so it can be reused. */
    private final Path stroke = new Path();

    private void tap(boolean longPress) {
        final int px = Math.round(x), py = Math.round(y);
        if (!touchWorks()) {
            nodes.clickAt(px, py, longPress);
        } else {
            stroke.rewind();
            stroke.moveTo(x, y);
            // Hold a long press longer than the system's configured long-press timeout.
            gesture(stroke, longPress ? ViewConfiguration.getLongPressTimeout() + 250 : 40,
                    () -> nodes.clickAt(px, py, longPress));
        }

        // The screen may have changed after the click; look up the highlight again.
        hideHover();
        if (!Anim.lite) {
            cursor.setScaleX(0.65f);
            cursor.setScaleY(0.65f);
            cursor.look(1f, 1f, 150);
        }
        ui.removeCallbacks(hoverCheck);
        ui.postDelayed(hoverCheck, 450);
    }

    /**
     * The remote's OK sends NUMPAD_ENTER, while the Yandex on-screen keyboard only understands
     * DPAD_CENTER. So while it is open we click its focused key ourselves.
     */
    private boolean imeOkDown;

    private Boolean imeOk(KeyEvent e) {
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (!down) {
            if (!imeOkDown) return null;
            imeOkDown = false;
            return true;
        }
        if (e.getRepeatCount() > 0) return imeOkDown ? Boolean.TRUE : null;
        android.view.accessibility.AccessibilityNodeInfo key = null;
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                android.view.accessibility.AccessibilityNodeInfo root = w.getRoot();
                if (root == null) continue;
                key = NodeActions.selectedKey(root, 0);
                if (key == null) {
                    android.util.Log.i("HomeTV-Remote", "keyboard: focused key not found");
                }
                break;
            }
            if (key == null) return null;
            Rect r = new Rect();
            key.getBoundsInScreen(r);
            android.util.Log.i("HomeTV-Remote", "keyboard: pressing " + key.getText() + "/" + key.getContentDescription() + " " + r);
            boolean ok = key.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
            if (!ok && !r.isEmpty()) {
                Path p = new Path();
                p.moveTo(r.exactCenterX(), r.exactCenterY());
                ok = touchWorks() && gesture(p, 40, null);
            }
            imeOkDown = ok;
            return ok ? Boolean.TRUE : null;
        } catch (Exception ex) {
            android.util.Log.w("HomeTV-Remote", "keyboard", ex);
            return null;
        }
    }

    /**
     * Touch gesture. If the system rejects it, run the fallback (failed).
     * A TV without a touchscreen cancels all accessibility gestures immediately: in that case
     * remember it and from then on click nodes directly instead of injecting touches.
     */
    private boolean gesture(Path path, int durationMs, Runnable failed) {
        if (Build.VERSION.SDK_INT < 24) return false;
        final long sent = SystemClock.uptimeMillis();
        try {
            boolean ok = dispatchGesture(new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(path, 0, durationMs))
                    .build(), new GestureResultCallback() {
                @Override
                public void onCancelled(GestureDescription g) {
                    if (SystemClock.uptimeMillis() - sent < durationMs) {
                        touchRejected = true;
                        android.util.Log.i("HomeTV-Remote", "the system rejects gestures, clicking the node directly");
                    }
                    if (failed != null) failed.run();
                }
            }, null);
            if (!ok && failed != null) failed.run();
            return ok;
        } catch (Exception e) {
            if (failed != null) failed.run();
            return false;
        }
    }

    private boolean touchRejected;

    /**
     * Whether the system accepts accessibility gestures. Android rejects them when the device
     * has no touchscreen (as on this TV: "-touch" in its features).
     */
    private boolean touchWorks() {
        if (touchRejected) return false;
        if (getResources().getConfiguration().touchscreen == android.content.res.Configuration.TOUCHSCREEN_NOTOUCH
                && !getPackageManager().hasSystemFeature(PackageManager.FEATURE_FAKETOUCH)) {
            touchRejected = true;
            return false;
        }
        return true;
    }

    // hover highlight
    private final Runnable hoverCheck = this::findHover;
    private final Rect hit = new Rect(), probe = new Rect();

    /** Pointer stopped: find the control it covers. Only the node chain under the point is inspected. */
    private void findHover() {
        if (cursor == null || hover == null || hidden || !prefs.hover()) return;
        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable t) {
            root = null;
        }
        if (root == null) {
            hideHover();
            return;
        }
        int px = Math.round(x), py = Math.round(y);
        Rect b = probe;
        boolean found = false;
        AccessibilityNodeInfo n = root;
        for (int depth = 0; n != null && depth < 48; depth++) {
            AccessibilityNodeInfo next = null;
            try {
                if (n.isClickable() || n.isLongClickable()) {
                    n.getBoundsInScreen(b);
                    // Don't highlight huge half-screen "buttons" or tiny dots.
                    if (b.contains(px, py) && b.width() >= 8 && b.height() >= 8
                            && (long) b.width() * b.height() < (long) screenW * screenH * 0.35f) {
                        hit.set(b);
                        found = true;
                    }
                }
                for (int i = n.getChildCount() - 1; i >= 0 && next == null; i--) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c == null) continue;
                    boolean under = false;
                    if (c.isVisibleToUser()) {
                        c.getBoundsInScreen(b);
                        under = b.contains(px, py);
                    }
                    if (under) next = c;
                    else NodeActions.free(c);
                }
            } catch (Throwable ignored) {
            }
            NodeActions.free(n);
            n = next;
        }
        NodeActions.free(n); // chain exceeded the depth limit
        if (found) showHover(hit);
        else hideHover();
    }

    private void showHover(Rect r) {
        int pad = Math.round(4 * unit);
        hoverLp.x = r.left - pad;
        hoverLp.y = r.top - pad;
        hoverLp.width = r.width() + 2 * pad;
        hoverLp.height = r.height() + 2 * pad;
        try {
            wm.updateViewLayout(hover, hoverLp);
        } catch (Exception ignored) {
            return;
        }
        hover.setVisibility(View.VISIBLE);
        hovering = true;
        // The pointer "dissolves" into the highlight, iPad-style, leaving a small dot.
        cursor.look(0.55f, 0.85f, 150);
    }

    private void hideHover() {
        if (!hovering) return;
        hovering = false;
        if (hover != null) {
            hover.setVisibility(View.INVISIBLE);
        }
        if (cursor != null && !hidden) {
            cursor.motion.cancel();
            cursor.setScaleX(1f);
            cursor.setScaleY(1f);
            cursor.setAlpha(1f);
        }
    }

}
