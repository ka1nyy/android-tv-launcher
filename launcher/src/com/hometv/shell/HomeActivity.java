package com.hometv.shell;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.PowerManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Home screen with remote navigation and a shared Canvas for the greeting, icons and clock.
 * Sizes are relative to the screen so they don't depend on the density reported by the firmware. */
public class HomeActivity extends Activity {

    private List<HomeItem> videoPlayers() {
        List<HomeItem> players = new ArrayList<>();
        List<String> favs = prefs.favs();
        for (String pkg : AppCatalog.VIDEO_APPS) {
            if (!favs.contains(pkg)) continue;
            for (HomeItem item : apps) if (item.key.equals(pkg)) players.add(item);
        }
        return players;
    }

    private HomeItem selectedPlayer(List<HomeItem> players) {
        String chosen = prefs.videoApp();
        for (HomeItem item : players) if (item.key.equals(chosen)) return item;
        return players.isEmpty() ? null : players.get(0);
    }

    /** If the TV was turned on less than this many ms ago, the home screen appears with an intro animation. */
    private static final long JUST_BOOTED_MS = 150_000;

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    // Colors follow Apple's dark appearance: neutral graphite, white text.
    private static final int TEXT = 0xFFFFFFFF;
    private static final int BLUE = 0xFF0A84FF;

    private static final String KEY_ALL_APPS = "sys:apps", KEY_BOOST = "sys:boost",
            KEY_BLUETOOTH = "sys:bluetooth";

    private interface Pick {
        void on(int index);
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private Prefs prefs;
    private Typeface console;
    private Sounds sounds;
    private BluetoothAudioWatcher blue;
    private FrameLayout root, chrome, list;
    private DotSwarmView swarm;
    private View caret;
    private TextView help;
    private Anim slide, reveal;
    private final List<HomeItem> entries = new ArrayList<>();
    private int index;
    private float position, slideFrom;
    private NoticeBanner banner;
    private boolean resting, welcoming;
    private String swarmClock;
    private TextView timeView, dateView, netView, sysView, boostLabel, blueLabel;
    private CommandHintView prompt;
    private View firstTile;

    private float unit = 1f;
    private static final int ACCENT = 0xFF91B7FF;

    /** Loaded apps: only home-screen tiles, or all of them while the full list is open. */
    private List<HomeItem> apps = new ArrayList<>();
    private List<HomeItem> inputs = new ArrayList<>();
    private AppCatalog catalog;
    private MemoryCleaner memory;
    private boolean cleaner, smallMemory;
    private boolean appsComplete;
    private boolean loaded;
    private boolean expanded;
    private boolean visible, resumed, windowFocus;
    private boolean netWatched;
    private HomeItem focusedItem;
    private String focusedKey;
    private String lastSig;

    /** Tile currently being reordered with the arrows; null in normal mode. */
    private String movingKey;
    /** Text shown on the Bluetooth tile and the «Ускорить» (Boost) button instead of the label; null = label. */
    private String blueName, boostText;
    private boolean boosting;
    /** Selection is restored after a redraw: no sound, shine or glow fly-over. */
    private boolean restoring;
    /** Key that woke the screensaver: it does nothing else until released. */
    private int wakeKey;
    private boolean wakePointerPress;
    private long lastMouseMove;
    private boolean wantIntro;
    private int bootCount;
    private static boolean introShown;
    private final Runnable liftWelcome = this::finishIntro;
    private final Runnable raiseName = () -> {
        if (welcoming) swarm.place(.50f, .40f);
    };
    private final Runnable expireWake = () -> {
        if (!resumed && wantIntro) cancelIntro();
    };
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            ui.removeCallbacks(expireWake);
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                if (visible || resumed) {
                    wantIntro = true;
                    finishIntro();
                    if (chrome != null) chrome.setAlpha(0f);
                    if (swarm != null) swarm.setAlpha(0f); // on power-on: greeting right away, without flashing the home screen
                }
            } else if (wantIntro) {
                playIntro();
                ui.postDelayed(expireWake, 12000);
            }
        }
    };

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            reload(true);
        }
    };

    private final BroadcastReceiver tickReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            updateClock();
            updateNet();
        }
    };

    private final ConnectivityManager.NetworkCallback netCallback =
            new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    ui.postDelayed(HomeActivity.this::updateNet, 500);
                }

                @Override
                public void onLost(Network network) {
                    ui.postDelayed(HomeActivity.this::updateNet, 500);
                }
            };

    private final Runnable restStart = this::startRest;

    // lifecycle
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = new Prefs(this);
        AirPlayReceiver.get(this).start();
        AirScreenAnnouncer.get(this).start(); // screen mirroring via AirScreen: we advertise it on the network ourselves
        PowerGuard.get(this).start();  // overheating, auto power-off, sleep timer
        smallMemory = MemoryCleaner.isLowRam(this);
        catalog = new AppCatalog(this, prefs);
        memory = new MemoryCleaner(this, io);
        console = Typeface.createFromAsset(getAssets(), "console.ttf");
        sounds = new Sounds(this, io);
        blue = new BluetoothAudioWatcher(this, name -> {
            blueName = name;
            updateBluetoothLabel();
        });
        // Frames that take too long during transitions switch the launcher into lightweight mode.
        Anim.slowListener = () -> ui.post(this::onSlow);

        Point size = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(size);
        measure(size.x, size.y);

        bootCount = bootId();
        wantIntro = bootCount >= 0 ? prefs.lastWelcomeBoot() != bootCount
                : !introShown && SystemClock.elapsedRealtime() < JUST_BOOTED_MS;

        readFlags(getIntent());

        applySettings();

        root = new FrameLayout(this);
        setContentView(root);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) ui.post(this::buildChrome);
        });

        // Reload the app list only when something was installed or removed,
        // not on every return to the home screen.
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pf.addDataScheme("package");
        listen(packageReceiver, pf);
        IntentFilter power = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        power.addAction(Intent.ACTION_SCREEN_ON);
        listen(screenReceiver, power);

        reload(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (wantIntro && chrome != null) chrome.setAlpha(0f);
        RemoteHelperService.hidePointer();
        IntentFilter tf = new IntentFilter();
        tf.addAction(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        listen(tickReceiver, tf);
        try {
            ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE))
                    .registerNetworkCallback(new NetworkRequest.Builder().build(), netCallback);
            netWatched = true;
        } catch (RuntimeException e) {
            // Without the callback the network label is refreshed only by the clock tick.
            android.util.Log.w("HomeTV-Net", "cannot watch the network", e);
        }
        sounds.load();
        blue.start();
        updateClock();
        updateNet();
        ui.post(sysTick);
        // The remote helper may have been toggled while we were away; the «Питание» (Power) button depends on it.
        render();
        playIntro();
        present(true);
        armRest();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        if (!interactive()) wantIntro = true;
        finishIntro();
        stopSwarm();
        ui.removeCallbacks(restStart);
        ui.removeCallbacks(sysTick);
        endRest();
        blue.stop();
        unregisterReceiver(tickReceiver);
        if (netWatched) {
            netWatched = false;
            try {
                ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE))
                        .unregisterNetworkCallback(netCallback);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        AirPlayReceiver.get(this).listen(airListener);
        airListener.onAirPlay();
    }

    /** The «Сейчас играет» (Now Playing) tile appears while an iPhone is connected over AirPlay. */
    private boolean airShown;
    private final AirPlayReceiver.Listener airListener = () -> {
        boolean now = AirPlayReceiver.get(this).connected;
        if (now != airShown) {
            airShown = now;
            render();
        }
    };

    @Override
    protected void onStop() {
        super.onStop();
        visible = false;
        AirPlayReceiver.get(this).unlisten(airListener);
        sounds.release();
        if (smallMemory && expanded) collapse();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        Anim.slowListener = null;
        unregisterReceiver(packageReceiver);
        unregisterReceiver(screenReceiver);
        ui.removeCallbacks(expireWake);
        io.shutdown();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        endRest();
        if (readFlags(intent)) applySettings();
        // Remote key "≡" / "APP Store" (RemoteHelperService): open the full app list right away.
        if (intent != null && intent.getBooleanExtra("all_apps", false)) {
            if (!expanded) toggleApps();
            return;
        }
        // Home while already on the home screen collapses the list and scrolls back to the start.
        // Check "visible", not "resumed": the system pauses us before this call.
        if (visible) goTop();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL
                || level >= TRIM_MEMORY_UI_HIDDEN) stopSwarm();
        // Left the home screen: release the full app list's icons.
        if (level >= TRIM_MEMORY_UI_HIDDEN && expanded) {
            focusedKey = null;
            collapse();
        }
    }

    /**
     * Settings changed by tools/tv.py (also handy for testing):
     * adb shell am start -n com.hometv.shell/.HomeActivity --ez cleaner true
     *   cleaner (bool)        memory cleanup before launch; enabled automatically on low-end TVs
     *   guard (bool)          intercept the stock home screen
     *   pointer_on (package)  enable the pointer for an app
     *   pointer_off (package) disable the pointer for an app
     *   effects (on/off/auto) glow, shine and smooth motion; auto = decide from a speed benchmark
     *   sounds (0-2)          sounds: off, quiet, normal
     *   rest (minutes)        screensaver delay; 0 = never
     *   hover (bool)          highlight the control under the pointer
     * Testing only, until the launcher restarts:
     *   hour (0-23)           show the background for this hour; -1 = use the clock
     *   intro (true)          play the intro as after TV power-on
     *   rest_now (true)       show the screensaver immediately
     *
     * @return true if something changed and settings must be reapplied
     */
    private boolean readFlags(Intent intent) {
        if (intent == null) return false;
        boolean changed = false;
        if (intent.hasExtra("cleaner")) {
            prefs.setCleaner(intent.getBooleanExtra("cleaner", false));
            changed = true;
        }
        if (intent.hasExtra("cursor_enabled")) prefs.setCursorEnabled(intent.getBooleanExtra("cursor_enabled", true));
        if (intent.hasExtra("guard")) prefs.setGuard(intent.getBooleanExtra("guard", false));
        String on = intent.getStringExtra("pointer_on"), off = intent.getStringExtra("pointer_off");
        if (on != null) prefs.setPointer(on, true);
        if (off != null) prefs.setPointer(off, false);
        if (intent.hasExtra("effects")) {
            String v = intent.getStringExtra("effects");
            prefs.setEffects("on".equals(v) ? Boolean.TRUE : "off".equals(v) ? Boolean.FALSE : null);
            changed = true;
        }
        if (intent.hasExtra("sounds")) {
            prefs.setSounds(intent.getIntExtra("sounds", 1));
            changed = true;
        }
        if (intent.hasExtra("rest")) {
            prefs.setRest(intent.getIntExtra("rest", 3));
            changed = true;
        }
        if (intent.getBooleanExtra("intro", false)) {
            wantIntro = true;
            lastSig = null;
            // Hide the home screen immediately, otherwise it flashes while the greeting is prepared.
            if (chrome != null) chrome.setAlpha(0f);
            if (swarm != null) swarm.setAlpha(0f);
            changed = true;
        }
        if (intent.hasExtra("hover")) prefs.setHover(intent.getBooleanExtra("hover", true));
        // Separate call rather than restStart: that one is reset on every return to the screen.
        if (intent.getBooleanExtra("rest_now", false)) ui.postDelayed(this::startRest, 700);
        return changed;
    }

    /** Applies saved settings: effects, color, sound, memory cleanup. */
    private void applySettings() {
        Boolean fx = prefs.effects();
        Anim.lite = fx != null ? !fx : prefs.tooSlow();

        sounds.setLevel(prefs.sounds());
        Boolean forced = prefs.cleaner();
        cleaner = Build.VERSION.SDK_INT < 34 && (forced != null ? forced : smallMemory);

        render();
        armRest();
    }

    /** If transitions don't fit in the frame time, selection changes become instant. */
    private void onSlow() {
        if (Anim.lite || prefs.effects() != null) return; // already off, or the user chose explicitly
        prefs.setTooSlow(true);
        applySettings();
        notice(Glyph.BOLT, 0xFFFF9F0A, getString(R.string.effects_off_title),
                getString(R.string.effects_off_detail));
    }

    /**
     * Current boot identifier. On this firmware boot_count is stuck at 1, so we use the
     * random boot_id that the kernel regenerates on every boot.
     */
    private int bootId() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.FileReader("/proc/sys/kernel/random/boot_id"))) {
            String id = r.readLine();
            if (id != null && !id.isEmpty()) return id.trim().hashCode() & 0x7FFFFFFF;
        } catch (Exception ignored) {
        }
        return Settings.Global.getInt(getContentResolver(), "boot_count", -1);
    }

    /** «Ускорить» (Boost) button: kill all background apps and show how much memory was freed. */
    private void boost() {
        if (boosting) return;
        if (Build.VERSION.SDK_INT >= 34) {
            // Since Android 14 the system doesn't allow killing other apps; say so honestly.
            boostNote(getString(R.string.boost_not_needed));
            return;
        }
        boosting = true;
        boostNote(getString(R.string.boost_running));
        final List<String> all = catalog.launchable();
        io.execute(() -> {
            long before = memory.freeBytes();
            memory.killBackground(all, "");
            try {
                Thread.sleep(900); // the system doesn't kill apps instantly
            } catch (InterruptedException ignored) {
            }
            final long freed = (memory.freeBytes() - before) / 1048576;
            ui.post(() -> {
                boosting = false;
                boostNote(freed >= 5 ? getString(R.string.boost_freed, freed) : getString(R.string.boost_nothing));
                sounds.play(Synth.DONE);
            });
        });
    }

    private final Runnable boostReset = () -> {
        if (boosting) return;
        boostText = null;
        if (boostLabel != null) boostLabel.setText(getString(R.string.boost));
    };

    private void boostNote(String note) {
        boostText = note;
        if (boostLabel != null) boostLabel.setText(note);
        ui.removeCallbacks(boostReset);
        ui.postDelayed(boostReset, 4000);
    }

    @Override
    public void onBackPressed() {
        // There is nowhere to go back to from the home screen: Back returns to the start.
        if (expanded || (firstTile != null && getCurrentFocus() != firstTile)) sounds.play(Synth.BACK);
        goTop();
    }

    /** Phones and tablets have system bars; a TV usually has none. */
    static final int FULL_SCREEN = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        windowFocus = hasFocus;
        if (hasFocus) playIntro();
        else finishIntro();
        if (hasFocus) present(true); else stopSwarm();
        if (hasFocus) getWindow().getDecorView().setSystemUiVisibility(FULL_SCREEN);
        armRest(); // the screensaver doesn't start while a menu is open
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU && focusedItem != null) {
            showMenu(focusedItem);
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private void listen(BroadcastReceiver receiver, IntentFilter filter) {
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
    }

    // remote
    private static boolean isOk(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            armRest();
            wakePointerPress = wantIntro || welcoming || resting;
            if (wantIntro || welcoming) cancelIntro();
            if (resting) endRest();
        }
        if (wakePointerPress) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) wakePointerPress = false;
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE) && event.getActionMasked() == MotionEvent.ACTION_SCROLL
                && !welcoming && !wantIntro && !resting && !entries.isEmpty()) {
            float wheel = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            if (wheel != 0) {
                armRest();
                navigate(wheel > 0 ? View.FOCUS_UP : View.FOCUS_DOWN, false);
                return true;
            }
        }
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)
                && (event.getActionMasked() == MotionEvent.ACTION_HOVER_MOVE
                || event.getActionMasked() == MotionEvent.ACTION_SCROLL)) {
            if (resting) endRest();
            long now = SystemClock.uptimeMillis();
            if (now - lastMouseMove >= 1000) {
                lastMouseMove = now;
                armRest();
            }
        }
        return super.dispatchGenericMotionEvent(event);
    }

    /**
     * Arrows are handled here instead of by the system: tile navigation plays our quiet sound
     * instead of the system click, and edge bounce and tile reordering live in one place.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        final int code = e.getKeyCode();
        final boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        final int dir = code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                : code == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                : code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                : code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN : 0;
        final boolean ok = isOk(code);
        // Volume, pause and other keys pass through as usual and don't wake the screensaver.
        if (dir == 0 && !ok && code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_MENU) {
            return super.dispatchKeyEvent(e);
        }

        armRest();
        if (down && (welcoming || wantIntro)) {
            cancelIntro();
            wakeKey = code;
            return true;
        }
        if (resting) {
            if (down && e.getRepeatCount() == 0) {
                wakeKey = code;
                endRest();
            }
            return true;
        }
        if (wakeKey == code) {
            if (!down) wakeKey = 0;
            return true;
        }
        wakeKey = 0;

        if (movingKey != null) {
            // Arrows move the tile; releasing any other key ends reordering.
            if (dir != 0) {
                if (down) moveTile(dir == View.FOCUS_RIGHT || dir == View.FOCUS_DOWN ? 1 : -1);
            } else if (!down) {
                endMove();
            }
            return true;
        }
        if (dir != 0) {
            if (down) navigate(dir, e.getRepeatCount() > 0);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private void navigate(int dir, boolean repeat) {
        if (entries.isEmpty()) return;
        int step = dir == View.FOCUS_DOWN || dir == View.FOCUS_RIGHT ? 1 : -1;
        int next = Math.max(0, Math.min(entries.size() - 1, index + step));
        if (next != index) select(next, true);
        else if (!repeat) sounds.play(Synth.EDGE);
    }

    // screensaver
    /** Restarts the screensaver timer. It only kicks in while the home screen is visible. */
    private void armRest() {
        ui.removeCallbacks(restStart);
        int minutes = prefs.rest();
        if (minutes > 0 && resumed && windowFocus && !resting) {
            ui.postDelayed(restStart, minutes * 60_000L);
        }
    }

    private void stopSwarm() {
        if (swarm != null) {
            swarm.setAlive(false);
            swarm.stop();
        }
        if (slide != null) {
            slide.cancel();
            position = index;
            if (list != null) arrange();
        }
    }

    private void startRest() {
        if (resting || welcoming || !resumed || !windowFocus || swarm == null) return;
        stopSwarm();
        resting = true;
        chrome.animate().alpha(0f).setDuration(Anim.lite ? 0 : 500).start();
        // The app icon disintegrates and reassembles into the clock, with the same swarm as on the home screen.
        swarmClock = null;
        restClock(true);
        AirPlayReceiver air = AirPlayReceiver.peek();
        if (air != null) swarm.dance(air.beat);
        rest = new ScreensaverView(this, console);
        rest.setAlpha(0f);
        root.addView(rest, new FrameLayout.LayoutParams(MATCH, MATCH));
        rest.animate().alpha(1f).setDuration(1200).start();
    }

    /** Dot-matrix screensaver clock. Shifts slightly every minute to avoid burn-in. */
    private void restClock(boolean animate) {
        if (!resting || swarm == null) return;
        String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        if (time.equals(swarmClock)) return;
        swarmClock = time;
        double k = System.currentTimeMillis() / 600_000.0 * Math.PI * 2;
        swarm.place(.50f + .025f * (float) Math.sin(k), .47f + .02f * (float) Math.sin(k * 2));
        swarm.setAlive(true);
        swarm.showClock(time, animate);
    }

    private ScreensaverView rest;

    private void endRest() {
        if (!resting) return;
        resting = false;
        if (rest != null) {
            root.removeView(rest);
            rest = null;
        }
        swarmClock = null;
        swarm.dance(null);
        swarm.setAlpha(1f);
        chrome.animate().cancel();
        chrome.setAlpha(0f);
        chrome.animate().alpha(1f).setDuration(Anim.lite ? 0 : 400).start();
        swarm.place(.70f, .5f);
        present(true);
        armRest();
    }

    private int u(float size) { return Math.round(unit * size); }

    private void measure(int w, int h) { unit = Math.min(w / 960f, h / 540f); }

    private TextView text(float size, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * unit);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    private void buildChrome() {
        int w = root.getWidth(), h = root.getHeight();
        if (w == 0 || h == 0) return;
        measure(w, h);

        finishIntro();
        stopSwarm();
        root.removeAllViews();
        rest = null;
        resting = false;
        getWindow().setBackgroundDrawableResource(R.color.bg);
        swarm = new DotSwarmView(this);
        swarm.setTypeface(console);
        swarm.place(.70f, .50f);
        if (wantIntro) swarm.setAlpha(0f);
        root.addView(swarm, new FrameLayout.LayoutParams(MATCH, MATCH));
        swarm.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (wantIntro) ui.post(this::playIntro);
        });
        chrome = new FrameLayout(this);
        root.addView(chrome, new FrameLayout.LayoutParams(MATCH, MATCH));
        list = new FrameLayout(this);
        list.setClipChildren(false);
        chrome.addView(list, new FrameLayout.LayoutParams(MATCH, MATCH));
        caret = new View(this);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(u(5), u(42));
        cp.leftMargin = u(56);
        cp.topMargin = (h - cp.height) / 2;
        chrome.addView(caret, cp);
        swarm.setOnTint(() -> {
            caret.setBackgroundColor(swarm.tint());
            if (prompt != null) prompt.setTint(swarm.tint());
        });
        dateView = corner(15, 0xA6E2E9FF, Gravity.TOP | Gravity.LEFT, 84, 30);
        dateView.setLineSpacing(u(7), 1f);
        timeView = corner(30, TEXT, Gravity.TOP | Gravity.RIGHT, 56, 28);
        // Technical details (address, memory, temperature): barely visible, in the background.
        netView = corner(11, 0x33E2E9FF, Gravity.TOP | Gravity.RIGHT, 56, 68);
        help = corner(12, 0x8CE2E9FF, Gravity.BOTTOM | Gravity.LEFT, 84, 30);
        sysView = corner(11, 0x33E2E9FF, Gravity.BOTTOM | Gravity.RIGHT, 56, 30);
        // Easter egg: a huge, nearly invisible command for the selected item behind the list.
        prompt = new CommandHintView(this, console);
        chrome.addView(prompt, 0, new FrameLayout.LayoutParams(MATCH, MATCH));
        slide = new Anim(root) {
            @Override void step(float t) {
                position = slideFrom + (index - slideFrom) * out(t);
                arrange();
            }
        };
        reveal = new Anim(root) {
            @Override void step(float t) { chrome.setAlpha(out(t)); }
        };
        banner = new NoticeBanner(this, unit);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.RIGHT);
        bp.topMargin = u(25);
        bp.rightMargin = u(50);
        root.addView(banner, bp);
        if (wantIntro) chrome.setAlpha(0f);
        updateClock();
        updateNet();
        ui.post(sysTick);
        lastSig = null;
        render();
    }

    private TextView corner(float size, int color, int gravity, int side, int edge) {
        TextView label = text(size, color);
        label.setTypeface(console);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(WRAP, WRAP, gravity);
        lp.leftMargin = lp.rightMargin = u(side);
        lp.topMargin = lp.bottomMargin = u(edge);
        chrome.addView(label, lp);
        return label;
    }

    private void updateClock() {
        if (timeView == null) return;
        Date now = new Date();
        timeView.setText(StatusText.clock(now));
        dateView.setText(StatusText.greetingWithDate(this, now));
        restClock(true);
    }

    private void updateNet() {
        if (netView == null) return;
        netView.setText(StatusText.network(this));
    }

    /** Bottom right: free memory, temperature and the sleep timer, if set. */
    private final Runnable sysTick = new Runnable() {
        @Override public void run() {
            ui.removeCallbacks(this);
            if (sysView == null || !resumed) return;
            sysView.setText(StatusText.system(HomeActivity.this, memory.freeBytes() / (1024 * 1024), PowerGuard.readTemp(),
                    PowerGuard.get(HomeActivity.this).timerLeft()));
            // Burn-in protection: everything on screen shifts by a couple of pixels every few minutes.
            long phase = System.currentTimeMillis() / 180_000;
            if (chrome != null) {
                chrome.setTranslationX(u(2) * (float) Math.sin(phase * 1.7));
                chrome.setTranslationY(u(2) * (float) Math.cos(phase * 1.3));
            }
            ui.postDelayed(this, 3000);
        }
    };

    /** Command that the bottom line faintly "types" for the selected item. */
    private static String commandFor(HomeItem it) {
        if (it == null) return "";
        switch (it.key) {
            case "airplay": return "airplay --now-playing";
            case KEY_ALL_APPS: return "ls ~/apps";
            case KEY_BOOST: return "free --drop-caches";
            case KEY_BLUETOOTH: return "bluetoothctl";
            case "sys:settings": return "settings --open";
            case "sys:power": return "power --menu";
            default: break;
        }
        String name = it.label == null ? "" : it.label.trim().toLowerCase(Locale.getDefault()).replaceAll("\\s+", "-");
        return it.kind == HomeItem.INPUT ? "input --source " + name : "open " + name;
    }

    private void goTop() {
        boolean wasMoving = movingKey != null;
        movingKey = null;
        focusedKey = null;
        focusedItem = null;
        if (expanded) {
            collapse();
        } else if (wasMoving) {
            render(); // remove the reordering hint
        } else if (!entries.isEmpty()) {
            select(0, false);
        }
    }

    // data
    /** force: redraw even if the tile labels and set haven't changed. */
    private void reload(final boolean force) {
        final boolean all = expanded;
        io.execute(() -> {
            final List<HomeItem> a = catalog.apps(all);
            final List<HomeItem> in = all ? catalog.inputs() : new ArrayList<HomeItem>();
            ui.post(() -> {
                // The list was collapsed or expanded while loading; this result is stale.
                if (all != expanded) return;
                apps = a;
                inputs = in;
                appsComplete = all;
                loaded = true;
                if (force) lastSig = null;
                render();
            });
        });
    }

    private HomeItem system(String key, String label, int glyph, Runnable action) {
        HomeItem it = new HomeItem();
        it.kind = HomeItem.SYSTEM;
        it.key = key;
        it.label = label;
        it.icon = new Glyph(glyph, TEXT);
        it.action = action;
        return it;
    }

    private void toggleApps() {
        if (expanded) {
            collapse();
        } else {
            expanded = true;
            render();
            reload(false);
        }
    }

    /** Closes the full list and releases icons of all apps except home-screen tiles. */
    private void collapse() {
        expanded = false;
        List<String> favs = prefs.favs();
        List<HomeItem> keep = new ArrayList<>();
        for (HomeItem a : apps) {
            if (favs.contains(a.key)) keep.add(a);
        }
        apps = keep;
        inputs = new ArrayList<>();
        appsComplete = false;
        render();
    }

    // drawing
    private void render() {
        if (list == null || !loaded) return;

        List<String> favKeys = prefs.favs();
        Map<String, HomeItem> byKey = new HashMap<>();
        for (HomeItem a : apps) byKey.put(a.key, a);

        List<HomeItem> main = new ArrayList<>();
        for (String k : favKeys) {
            HomeItem a = byKey.get(k);
            if (a != null) main.add(a);
        }
        List<HomeItem> players = videoPlayers();
        HomeItem chosen = selectedPlayer(players);
        if (players.size() > 1) {
            int slot = main.size();
            for (HomeItem player : players) slot = Math.min(slot, main.indexOf(player));
            main.removeAll(players);
            main.add(slot, chosen);
        }
        HomeItem tvBrowser = byKey.get("com.phlox.tvwebbrowser");
        HomeItem chrome = byKey.get("com.android.chrome");
        if (main.contains(tvBrowser) && main.contains(chrome)) {
            int slot = Math.min(main.indexOf(tvBrowser), main.indexOf(chrome));
            main.remove(tvBrowser);
            main.remove(chrome);
            main.add(slot, tvBrowser);
        }
        if (movingKey != null && !byKey.containsKey(movingKey)) movingKey = null;
        // Device discovery and pairing are handled by this firmware's system screen.
        HomeItem bluetooth = system(KEY_BLUETOOTH, "Bluetooth", Glyph.BLUETOOTH, () -> startFirst(
                "Bluetooth", new Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                new Intent("com.google.android.intent.action.CONNECT_INPUT"),
                new Intent(Settings.ACTION_SETTINGS)));
        if (airShown) {
            main.add(0, system("airplay", getString(R.string.now_playing), Glyph.MUSIC,
                    () -> AirPlayReceiver.get(this).openScreen()));
        }
        main.add(bluetooth);

        List<HomeItem> system = new ArrayList<>();
        system.add(system(KEY_ALL_APPS, getString(expanded ? R.string.collapse : R.string.all_apps), Glyph.GRID,
                this::toggleApps));
        if (Build.VERSION.SDK_INT < 34) system.add(system(KEY_BOOST, getString(R.string.boost), Glyph.BOLT, this::boost));
        system.add(system("sys:settings", getString(R.string.settings), Glyph.GEAR, this::showSettings));
        // The launcher can only power off the TV through the remote helper.
        if (RemoteHelperService.enabled(this)) {
            system.add(system("sys:power", getString(R.string.power), Glyph.POWER, this::showPower));
        }

        List<HomeItem> others = new ArrayList<>();
        if (expanded) others.addAll(apps);

        // Redraw only if the screen contents actually changed, otherwise focus would jump.
        StringBuilder sig = new StringBuilder();
        for (List<HomeItem> list : listOf(main, system, inputs, others)) {
            for (HomeItem i : list) sig.append(i.key).append('=').append(i.label).append(';');
            sig.append('|');
        }
        sig.append(movingKey).append('|').append(ACCENT).append('|').append(Anim.lite);
        if (sig.toString().equals(lastSig)) return;
        lastSig = sig.toString();

        final String keep = movingKey != null ? movingKey : focusedKey;
        slide.cancel();
        restoring = true;
        list.removeAllViews();
        entries.clear();
        if (expanded) {
            entries.add(system.get(0));
            entries.addAll(others);
            entries.addAll(inputs);
        } else {
            entries.addAll(main);
            entries.addAll(system);
        }
        boostLabel = blueLabel = null;
        int selected = 0;
        for (int i = 0; i < entries.size(); i++) {
            final int at = i;
            final HomeItem it = entries.get(i);
            if (it.key.equals(keep)) selected = i;
            TextView row = text(30, 0xFFF2F5FF);
            row.setTypeface(console);
            row.setText(it.label);
            row.setTag(it.key);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPivotX(0);
            row.setPivotY(u(28));
            row.setFocusable(true);
            row.setSoundEffectsEnabled(false);
            if (Build.VERSION.SDK_INT >= 26) row.setDefaultFocusHighlightEnabled(false);
            row.setOnFocusChangeListener((v, focused) -> {
                if (focused && !restoring && at != index) select(at, true);
            });
            row.setOnClickListener(v -> { select(at, false); open(it); });
            if (it.kind == HomeItem.APP) row.setOnLongClickListener(v -> {
                select(at, false);
                showMenu(it);
                return true;
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(u(340), u(56));
            lp.leftMargin = u(84);
            list.addView(row, lp);
            if (KEY_BLUETOOTH.equals(it.key)) {
                blueLabel = row;
                updateBluetoothLabel();
            }
            if (KEY_BOOST.equals(it.key)) {
                boostLabel = row;
                if (boostText != null) row.setText(boostText);
            }
        }
        firstTile = list.getChildAt(0);
        select(selected, false);
        restoring = false;
        playIntro();
    }

    @SafeVarargs
    private static <T> List<T> listOf(T... items) {
        List<T> out = new ArrayList<>();
        Collections.addAll(out, items);
        return out;
    }

    private void updateBluetoothLabel() {
        if (blueLabel == null) return;
        String title = "Bluetooth";
        if (TextUtils.isEmpty(blueName)) {
            blueLabel.setSingleLine(true);
            blueLabel.setText(title);
            return;
        }
        SpannableString lines = new SpannableString(title + "\n" + blueName);
        int start = title.length() + 1;
        lines.setSpan(new RelativeSizeSpan(.47f), start, lines.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        lines.setSpan(new ForegroundColorSpan(0xFFA9A8BC), start, lines.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        blueLabel.setSingleLine(false);
        blueLabel.setMaxLines(2);
        blueLabel.setText(lines);
    }

    private void select(int at, boolean animate) {
        index = at;
        focusedItem = entries.get(at);
        focusedKey = focusedItem.key;
        View target = list.getChildAt(at);
        target.setVisibility(View.VISIBLE);
        slideFrom = position;
        if (animate && !Anim.lite) slide.start(230);
        else {
            slide.cancel();
            position = at;
            arrange();
        }
        if (!target.isFocused()) target.requestFocus();
        help.setText(getString(movingKey != null ? R.string.hint_move :
                focusedItem.kind == HomeItem.APP ? R.string.hint_app : R.string.hint_plain));
        if (prompt != null) prompt.setCommand(commandFor(focusedItem), animate && !Anim.lite);
        if (animate) sounds.play(Synth.MOVE, at % 6);
        present(animate);
    }

    private void arrange() {
        float mid = root.getHeight() * .5f - u(28);
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            float d = i - position, a = Math.abs(d);
            if (a >= 3f && i != index) {
                row.setVisibility(View.INVISIBLE);
                continue;
            }
            row.setVisibility(View.VISIBLE);
            row.setTranslationY(mid + d * u(56) + Math.signum(d) * Math.min(1f, a) * u(14));
            float scale = 1 + .5f * Math.max(0f, 1f - a);
            row.setScaleX(scale);
            row.setScaleY(scale);
            row.setAlpha(a < 1 ? 1 - .6f * a : a < 2 ? .4f - .17f * (a - 1) : Math.max(0f, .23f * (3 - a)));
        }
    }

    private static final int[] INK = {DotSwarmView.WHITE, 0xFFFF4236, 0xFF3492FF, 0xFFFF3C84,
            0xFFA068FF, 0xFF50ECBA, 0xFF9DB4FF, 0xFFFF8A3C, 0xFFFFD23C, 0xFFB9AEFF};

    private void present(boolean animate) {
        if (swarm == null || focusedItem == null || wantIntro || welcoming || resting || !resumed || !windowFocus) return;
        int kind = DotSwarmView.kindFor(focusedKey);
        swarm.setAlive(true);
        if (kind == DotSwarmView.LETTER) swarm.showIcon(focusedItem.icon, focusedItem.label, 0, animate);
        else swarm.show(kind, focusedItem.label, INK[kind], animate);
        caret.setBackgroundColor(swarm.tint());
    }

    private boolean interactive() {
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        return power != null && power.isInteractive();
    }

    private void rememberIntro() {
        introShown = true;
        if (bootCount >= 0 && prefs.lastWelcomeBoot() != bootCount) prefs.rememberWelcomeBoot(bootCount);
    }

    private void playIntro() {
        if (!wantIntro || welcoming || !resumed || !windowFocus || !loaded || !interactive()
                || swarm == null || swarm.getWidth() == 0) return;
        wantIntro = false;
        rememberIntro();
        if (Boolean.FALSE.equals(prefs.effects())) {
            chrome.setAlpha(1f);
            swarm.setAlpha(1f);
            present(false);
            return;
        }
        welcoming = true;
        chrome.setAlpha(0f);
        stopSwarm();
        // The swarm starts as dust across the screen, then gathers into the greeting.
        swarm.place(.50f, .52f);
        swarm.scatter();
        swarm.setAlpha(0f);
        swarm.animate().alpha(1f).setDuration(700).start();
        ui.postDelayed(greet, 650);
        ui.postDelayed(liftWelcome, 650 + GREET_MS);
    }

    /** How long the greeting stays before the swarm moves to the icon. */
    private static final long GREET_MS = 2900;

    private final Runnable greet = () -> {
        if (!welcoming || swarm == null) return;
        swarm.setAlive(true);
        String[] greeting = Prefs.greeting(this);
        swarm.showText(greeting[0], greeting[1], 0xFF7CFFCB, true);
    };

    private void finishIntro() {
        if (!welcoming) return;
        welcoming = false;
        ui.removeCallbacks(liftWelcome);
        ui.removeCallbacks(greet);
        ui.removeCallbacks(raiseName);
        swarm.animate().cancel();
        swarm.setAlpha(1f);
        // The name disintegrates and flies into the selected app's icon.
        swarm.place(.70f, .50f);
        if (resumed && windowFocus) reveal.start(500);
        else chrome.setAlpha(1f);
        present(true);
    }

    private void cancelIntro() {
        ui.removeCallbacks(greet);
        wantIntro = false;
        rememberIntro();
        finishIntro();
        if (reveal != null) reveal.cancel();
        if (chrome != null) chrome.setAlpha(1f);
        if (swarm != null) swarm.setAlpha(1f);
        present(false);
    }

    // actions
    private void open(HomeItem it) {
        if (swarm != null) swarm.burst();
        sounds.play(Synth.SELECT);
        if (it.action != null) {
            it.action.run();
            return;
        }
        if (cleaner && it.kind == HomeItem.APP) memory.freeBeforeLaunch(catalog.launchable(), it.key);
        startFirst(it.label, it.intent);
    }

    /** Opens the first of the activities that exists in this firmware. */
    private void startFirst(String what, Intent... intents) {
        for (Intent intent : intents) {
            try {
                if (startWideMusic(intent)) return;
                startActivity(intent);
                return;
            } catch (Exception ignored) {
            }
        }
        notice(Glyph.INFO, 0xFFFF453A, getString(R.string.open_failed), what);
    }

    private boolean startWideMusic(Intent intent) {
        if (Build.VERSION.SDK_INT != 30 || intent.getComponent() == null
                || !"com.apple.android.music".equals(intent.getComponent().getPackageName())
                || root.getWidth() <= root.getHeight()) return false;
        try {
            if (Settings.Global.getInt(getContentResolver(), "enable_freeform_support", 0) != 1) return false;
            android.view.WindowMetrics screen = getWindowManager().getMaximumWindowMetrics();
            Rect bounds = screen.getBounds();
            android.graphics.Insets bars = screen.getWindowInsets().getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            Rect area = new Rect(bounds.left + bars.left, bounds.top + bars.top,
                    bounds.right - bars.right, bounds.bottom - bars.bottom);
            android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
            options.setLaunchBounds(area);
            Bundle window = options.toBundle();
            // Android 11 applies the size to a freeform window. Some sizes keep Music in portrait.
            window.putInt("android.activity.windowingMode", 5);
            startActivity(intent, window);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void changeFavs(String key, boolean add) {
        synchronized (prefs) {
            List<String> favs = prefs.favs();
            favs.remove(key);
            if (add) favs.add(key);
            prefs.setFavs(favs);
        }
        render();
        // Home-screen tiles are larger than in the list: reload the icon at the new size.
        reload(true);
    }

    /** Moves the tile being reordered by one slot: step = -1 left, +1 right. */
    private void moveTile(int step) {
        boolean moved = false;
        synchronized (prefs) {
            List<String> favs = prefs.favs();
            // Count only visible tiles: the list may still contain uninstalled apps.
            List<String> shown = new ArrayList<>();
            for (String k : favs) {
                for (HomeItem a : apps) {
                    if (a.key.equals(k)) shown.add(k);
                }
            }
            int i = shown.indexOf(movingKey), j = i + step;
            if (i >= 0 && j >= 0 && j < shown.size()) {
                Collections.swap(favs, favs.indexOf(movingKey), favs.indexOf(shown.get(j)));
                prefs.setFavs(favs);
                moved = true;
            }
        }
        sounds.play(moved ? Synth.MOVE : Synth.EDGE);
        if (moved) render();
    }

    private void endMove() {
        movingKey = null;
        sounds.play(Synth.SELECT);
        render();
    }

    /** Tile menu: long-press OK or the remote's Menu key. */
    private void showMenu(final HomeItem it) {
        if (it.kind != HomeItem.APP) return;
        List<String> favs = prefs.favs();
        boolean onMain = favs.contains(it.key);

        final List<String> names = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();

        names.add(getString(R.string.menu_open));
        acts.add(() -> open(it));

        if (onMain) {
            int shown = 0;
            for (HomeItem a : apps) {
                if (favs.contains(a.key)) shown++;
            }
            if (shown > 1) {
                names.add(getString(R.string.menu_move));
                acts.add(() -> {
                    movingKey = it.key;
                    render();
                });
            }
            names.add(getString(R.string.menu_unpin));
            acts.add(() -> changeFavs(it.key, false));
        } else {
            names.add(getString(R.string.menu_pin));
            acts.add(() -> changeFavs(it.key, true));
            names.add(getString(R.string.menu_hide));
            acts.add(() -> {
                prefs.setHidden(it.key, true);
                apps.remove(it);
                render();
                notice(Glyph.CHECK, 0xFF8E8E93, getString(R.string.hidden_title, it.label),
                        getString(R.string.hidden_hint));
            });
        }

        if (RemoteHelperService.pointerAvailable(this)) {
            final boolean pointer = RemoteHelperService.wantsPointer(this, prefs, it.key);
            names.add(getString(pointer ? R.string.cursor_turn_off : R.string.cursor_turn_on));
            acts.add(() -> {
                prefs.setPointer(it.key, !pointer);
                notice(Glyph.CURSOR, BLUE, getString(pointer ? R.string.cursor_off : R.string.cursor_on),
                        getString(pointer ? R.string.cursor_off_in
                                : R.string.cursor_on_in, it.label));
            });
        }

        final Uri pkg = Uri.parse("package:" + it.key);
        names.add(getString(R.string.app_info));
        acts.add(() -> startFirst(it.label,
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)));
        names.add(getString(R.string.menu_uninstall));
        acts.add(() -> startFirst(it.label, new Intent(Intent.ACTION_DELETE, pkg)));

        menu(it.label, names, acts);
    }

    /** «Настройки» (Settings) button: TV settings and launcher appearance. */
    private void showSettings() {
        final List<String> names = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();

        names.add(getString(R.string.tv_settings));
        acts.add(() -> startFirst(getString(R.string.settings), new Intent(Settings.ACTION_SETTINGS)));
        // Service screen (DiagnosticsActivity): board info and hidden Android screens.
        names.add(getString(R.string.service));
        acts.add(() -> startFirst(getString(R.string.service), new Intent(this, DiagnosticsActivity.class)));

        List<HomeItem> players = videoPlayers();
        if (players.size() > 1) {
            HomeItem current = selectedPlayer(players);
            String[] options = new String[players.size()];
            for (int i = 0; i < players.size(); i++) options[i] = players.get(i).label;
            names.add(getString(R.string.player, current.label));
            acts.add(() -> choose(getString(R.string.player_choice), options, players.indexOf(current), i -> {
                prefs.setVideoApp(players.get(i).key);
                lastSig = null;
                render();
            }));
        }

        final boolean airPlay = AirPlayReceiver.get(this).isOn();
        names.add(getString(airPlay ? R.string.airplay_is_on : R.string.airplay_is_off));
        acts.add(() -> setAirPlay(!airPlay));

        final boolean cursorAvailable = RemoteHelperService.pointerAvailable(this);
        if (cursorAvailable) {
            final boolean hover = prefs.hover();
            names.add(getString(hover ? R.string.cursor_with_hover : R.string.cursor_no_hover));
            acts.add(() -> choose(getString(R.string.hover_choice), new String[]{getString(R.string.hover_yes), getString(R.string.hover_no)},
                    hover ? 0 : 1, i -> prefs.setHover(i == 0)));
        }

        final Set<String> hidden = prefs.hidden();
        if (!hidden.isEmpty()) {
            names.add(getString(R.string.hidden_apps, hidden.size()));
            acts.add(this::showHidden);
        }

        names.add(getString(R.string.about_device));
        acts.add(this::showDeviceInfo);

        MenuSheet settings = sheet().title(getString(R.string.settings)).wide().onPick(i -> {
            sounds.play(Synth.SELECT);
            acts.get(i).run();
        });
        if (cursorAvailable) settings.note(getString(R.string.cursor_tip));
        for (String name : names) settings.item(name);
        settings.show();
    }

    private void setAirPlay(boolean on) {
        AirPlayReceiver air = AirPlayReceiver.get(this);
        if (!on) {
            air.turnOff();
            notice(Glyph.MUSIC, 0xFF8E8E93, getString(R.string.airplay_off), getString(R.string.airplay_off_detail));
            return;
        }
        notice(Glyph.MUSIC, BLUE, getString(R.string.airplay_starting), getString(R.string.airplay_starting_detail));
        air.turnOn(ok -> {
            if (isDestroyed()) return;
            if (ok) {
                notice(Glyph.MUSIC, 0xFF30D158, getString(R.string.airplay_on),
                        getString(R.string.airplay_on_detail, getString(R.string.app_name)));
            } else {
                notice(Glyph.MUSIC, 0xFFFF453A, getString(R.string.airplay_failed),
                        getString(R.string.airplay_failed_detail));
            }
        });
    }

    /** Hidden apps list: selecting one returns it to «Все приложения» (All apps). */
    private void showHidden() {
        final List<String> pkgs = new ArrayList<>(prefs.hidden());
        final List<String> names = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        PackageManager pm = getPackageManager();
        for (final String pkg : pkgs) {
            String label = pkg;
            try {
                label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
            } catch (Exception e) {
                label = getString(R.string.uninstalled, pkg);
            }
            names.add(label);
            acts.add(() -> {
                prefs.setHidden(pkg, false);
                reload(true);
                notice(Glyph.CHECK, 0xFF30D158, getString(R.string.restored_title), getString(R.string.restored_detail));
            });
        }
        menu(getString(R.string.restore_menu), names, acts);
    }

    /** «Питание» (Power) button. Which of these work depends on the TV firmware. */
    private void showPower() {
        final List<String> names = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 28) {
            names.add(getString(R.string.screen_off));
            acts.add(() -> power(RemoteHelperService.SLEEP));
        }
        int left = PowerGuard.get(this).timerLeft();
        names.add(left >= 0 ? getString(R.string.sleep_timer_left, left) : getString(R.string.sleep_timer));
        acts.add(this::showSleepTimer);
        names.add(getString(R.string.power_menu));
        acts.add(() -> power(RemoteHelperService.POWER_MENU));
        menu(getString(R.string.power), names, acts);
    }

    private static final int[] SLEEP_MINUTES = {0, 15, 30, 45, 60, 90, 120, 180};

    private void showSleepTimer() {
        String[] names = new String[SLEEP_MINUTES.length];
        for (int i = 0; i < names.length; i++) {
            int m = SLEEP_MINUTES[i];
            names[i] = m == 0 ? getString(R.string.timer_never) : m < 60 ? getString(R.string.timer_minutes, m)
                    : m % 60 == 0 ? getResources().getQuantityString(R.plurals.timer_hours, m / 60, m / 60)
                    : getString(R.string.timer_mixed, m / 60, m % 60);
        }
        choose(getString(R.string.sleep_timer), names, PowerGuard.get(this).timerLeft() >= 0 ? -1 : 0, at -> {
            PowerGuard.get(this).setTimer(SLEEP_MINUTES[at]);
            if (sysTick != null) ui.post(sysTick);
        });
    }

    private void power(int action) {
        if (!RemoteHelperService.global(action)) {
            notice(Glyph.POWER, 0xFFFF453A, getString(R.string.power_refused),
                    getString(R.string.power_use_remote));
        }
    }

    private void showDeviceInfo() {
        StringBuilder s = new StringBuilder();
        s.append(getString(R.string.info_model)).append(": ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        s.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        s.append(getString(R.string.info_build)).append(": ").append(Build.DISPLAY).append('\n');
        s.append(getString(R.string.info_cpu)).append(": ").append(Build.HARDWARE);
        if (Build.SUPPORTED_ABIS.length > 0) s.append(", ").append(Build.SUPPORTED_ABIS[0]);
        s.append('\n');

        Point size = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(size);
        s.append(getString(R.string.info_screen)).append(": ").append(size.x).append(" × ").append(size.y).append('\n');

        try {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mi);
            s.append(getString(R.string.info_memory, mi.availMem / 1048576, mi.totalMem / 1048576)).append('\n');
        } catch (Exception ignored) {
        }

        s.append(getString(R.string.info_address)).append(": ").append(StatusText.localAddress(this)).append('\n');
        s.append(getString(R.string.info_cleaner)).append(": ").append(getString(cleaner ? R.string.state_on : R.string.state_off)).append('\n');
        s.append(getString(R.string.info_effects)).append(": ").append(getString(!Anim.lite ? R.string.state_on
                : prefs.effects() == null ? R.string.effects_auto_off : R.string.state_off)).append('\n');
        s.append(getString(R.string.info_cursor)).append(": ")
                .append(getString(RemoteHelperService.pointerAvailable(this)
                        ? (prefs.hover() ? R.string.cursor_ready_hover : R.string.cursor_ready)
                        : Build.VERSION.SDK_INT < 24 ? R.string.cursor_needs_android : R.string.state_off))
                .append('\n');

        try {
            s.append(getString(R.string.info_version)).append(": ")
                    .append(getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
        } catch (Exception ignored) {
        }

        MenuSheet info = sheet().title(getString(R.string.about_device)).wide();
        for (String line : s.toString().split("\n")) info.line(line);
        info.gap().button(getString(R.string.close)).onPick(i -> sounds.play(Synth.BACK)).show();
    }

    /** Top-right notification (see {@link NoticeBanner}) instead of the gray system toast. */
    private void notice(int glyph, int color, String title, String detail) {
        if (banner != null) banner.show(glyph, color, title, detail, 3600);
    }

    /** Launcher-styled menu: a panel tinted with the selected accent color, see {@link MenuSheet}. */
    private MenuSheet sheet() {
        return new MenuSheet(this, unit, swarm == null ? ACCENT : swarm.tint(), sounds, console);
    }

    /** List menu: each row has its own action. */
    private void menu(String title, final List<String> names, final List<Runnable> acts) {
        MenuSheet s = sheet().title(title).onPick(i -> {
            sounds.play(Synth.SELECT);
            acts.get(i).run();
        });
        for (String n : names) {
            if (n.equals(getString(R.string.menu_uninstall))) s.item(n, null, 0, false, true);
            else s.item(n);
        }
        s.show();
    }

    /** Single choice from several options; the current one is checkmarked. */
    private void choose(String title, String[] names, int current, final Pick pick) {
        MenuSheet s = sheet().title(title).at(current).onPick(i -> {
            pick.on(i);
            sounds.play(Synth.SELECT); // after applying: in case this was the sound setting
        });
        for (int i = 0; i < names.length; i++) {
            s.item(names[i], null, 0, i == current, false);
        }
        s.show();
    }

}
