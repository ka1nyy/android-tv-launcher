package com.hometv.shell;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.FileReader;

/**
 * TV watchdog. Lives in the remote helper service (RemoteHelperService), so it works in any app.
 *
 *  - Overheating. Checks CPU temperature once a minute. At 95 °C it turns off heavy launcher
 *    effects and warns; at 110 °C it puts the TV to sleep (with a 30-second warning).
 *    The chip's own protection kicks in at 135 and 150 °C, so we act well before that.
 *  - Auto-off. If no key has been pressed for 4 hours (and no AirPlay music is playing),
 *    the TV was probably left on, so turn it off. Warns a minute ahead; any key cancels.
 *  - Sleep timer: "turn off in 30 minutes" and so on.
 */
final class PowerGuard {

    private static final String TAG = "HomeTV-Guard";
    private static final String TEMP = "/sys/class/thermal/thermal_zone0/temp";
    private static final int HOT = 95, CRITICAL = 110;
    private static final long CHECK_MS = 60_000;
    static final long IDLE_MS = 4 * 60 * 60_000L;
    private static final long WARN_MS = 60_000, HOT_WARN_MS = 30_000;

    private static PowerGuard instance;

    static synchronized PowerGuard get(Context c) {
        if (instance == null) instance = new PowerGuard(c.getApplicationContext());
        return instance;
    }

    /** The running watchdog, or null if not started yet. */
    static PowerGuard peek() {
        return instance;
    }

    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean started;
    private long lastInput = SystemClock.elapsedRealtime();
    /** When the sleep timer fires (elapsedRealtime); 0: no timer set. */
    private long timerAt;
    /** When to turn off after a warning was shown; 0: not scheduled. */
    private long offAt;
    private String offWhy;
    private boolean hotNoted;
    private int lastTemp = -1;

    private PowerGuard(Context app) {
        this.app = app;
    }

    void start() {
        if (started) return;
        started = true;
        ui.postDelayed(tick, 5_000);
    }

    /** A key was pressed, so someone is around: cancels the idle auto-off. */
    void touch() {
        lastInput = SystemClock.elapsedRealtime();
        if (offAt != 0 && !"timer".equals(offWhy) && !"hot".equals(offWhy)) {
            offAt = 0;
            offWhy = null;
            toast(app.getString(R.string.guard_stay));
        }
    }

    /** Sleep timer. minutes <= 0 clears it. */
    void setTimer(int minutes) {
        if (minutes <= 0) {
            timerAt = 0;
            if ("timer".equals(offWhy)) {
                offAt = 0;
                offWhy = null;
            }
            toast(app.getString(R.string.timer_cleared));
        } else {
            timerAt = SystemClock.elapsedRealtime() + minutes * 60_000L;
            toast(app.getString(R.string.timer_set, minutes));
        }
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    /** Minutes left on the sleep timer; -1 if none is set. */
    int timerLeft() {
        if (timerAt == 0) return -1;
        return (int) Math.max(0, (timerAt - SystemClock.elapsedRealtime() + 59_999) / 60_000);
    }

    /** Last measured CPU temperature in °C; -1 if unknown. */
    int temperature() {
        return lastTemp;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            ui.removeCallbacks(this);
            long now = SystemClock.elapsedRealtime();
            if (!interactive()) {
                // Screen went off: whatever was pending is no longer needed.
                offAt = 0;
                offWhy = null;
                timerAt = 0;
                lastInput = now;
                ui.postDelayed(this, CHECK_MS);
                return;
            }
            heat();
            if (offAt != 0) {
                if (now >= offAt) {
                    Log.i(TAG, "turning off: " + offWhy);
                    offAt = 0;
                    offWhy = null;
                    timerAt = 0;
                    if (!RemoteHelperService.global(RemoteHelperService.SLEEP)) toast(app.getString(R.string.guard_failed));
                } else {
                    long left = (offAt - now + 999) / 1000;
                    if (left % 15 == 0 || left == 5) warn(left);
                    ui.postDelayed(this, 1000);
                    return;
                }
            } else if (timerAt != 0 && now >= timerAt - WARN_MS) {
                schedule("timer", Math.max(now, timerAt));
            } else if (now - lastInput >= IDLE_MS && !musicPlaying()) {
                schedule("idle", now + WARN_MS);
            }
            long next = CHECK_MS;
            if (timerAt != 0) next = Math.min(next, Math.max(1000, timerAt - WARN_MS - now));
            ui.postDelayed(this, next);
        }
    };

    private void schedule(String why, long at) {
        offWhy = why;
        offAt = at;
        warn((at - SystemClock.elapsedRealtime() + 999) / 1000);
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 1000);
    }

    private void warn(long seconds) {
        if ("timer".equals(offWhy)) toast(app.getString(R.string.warn_timer, seconds));
        else if ("hot".equals(offWhy)) toast(app.getString(R.string.warn_hot, lastTemp, seconds));
        else toast(app.getString(R.string.warn_idle, seconds));
    }

    private void heat() {
        int t = readTemp();
        if (t < 0) return;
        lastTemp = t;
        if (t >= CRITICAL && !"hot".equals(offWhy)) {
            Log.w(TAG, "overheating: " + t + " °C");
            schedule("hot", SystemClock.elapsedRealtime() + HOT_WARN_MS);
        } else if (t >= HOT && !hotNoted) {
            hotNoted = true;
            Anim.lite = true; // effects are the heaviest thing the launcher does
            Log.w(TAG, "hot: " + t + " °C, effects off");
            toast(app.getString(R.string.warn_warm, t));
        } else if (t < HOT - 10 && hotNoted) {
            hotNoted = false;
        }
    }

    static int readTemp() {
        try (BufferedReader r = new BufferedReader(new FileReader(TEMP))) {
            int v = Integer.parseInt(r.readLine().trim());
            return v > 1000 ? v / 1000 : v; // some kernels report millidegrees
        } catch (Exception e) {
            return -1;
        }
    }

    private boolean interactive() {
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    private static boolean musicPlaying() {
        AirPlayReceiver a = AirPlayReceiver.peek();
        return a != null && a.connected && a.playing;
    }

    private void toast(String s) {
        ui.post(() -> {
            try {
                Toast.makeText(app, s, Toast.LENGTH_LONG).show();
            } catch (Exception ignored) {
            }
        });
    }
}
