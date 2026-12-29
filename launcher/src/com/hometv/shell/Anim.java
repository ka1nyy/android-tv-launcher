package com.hometv.shell;

import android.os.SystemClock;
import android.view.View;

/**
 * A single on-screen motion: tile zoom, focus glow travel, shine.
 *
 * Driven by our own frame clock rather than system animators, because tools/tv.py turns system
 * animations off for speed. Progress is time-based, not frame-based, so on a slow TV the motion
 * doesn't stretch out, it just shows fewer frames. When nothing is moving, nothing runs.
 */
abstract class Anim implements Runnable {

    interface SlowListener {
        void onSlow();
    }

    /** Effects off: every motion jumps straight to its end state. */
    static boolean lite;
    /** Called when the TV can't keep up with rendering. */
    static SlowListener slowListener;

    /** Frames slower than 42 ms (under 24 fps) make motion look janky. */
    private static final float SLOW_FRAME_MS = 42f;
    private static final int SLOW_IN_A_ROW = 6;
    private static int slowStreak;

    private final View host;
    private float ms = 1f;
    private long start;
    private long lastFrame;
    private int delay;
    private boolean measured;

    Anim(View host) {
        this.host = host;
    }

    void start(float duration) {
        start(duration, false);
    }

    /** measure: include this motion in the TV performance measurement. */
    void start(float duration, boolean measure) {
        host.removeCallbacks(this);
        if (lite) {
            step(1f);
            end();
            return;
        }
        begin(duration, measure, 0);
    }

    void startEssential(float duration, int delayMs) {
        host.removeCallbacks(this);
        begin(duration, false, delayMs);
    }

    private void begin(float duration, boolean measure, int delayMs) {
        delay = delayMs;
        ms = duration;
        measured = measure;
        start = SystemClock.uptimeMillis();
        lastFrame = 0;
        host.postOnAnimation(this);
    }

    void cancel() {
        host.removeCallbacks(this);
    }

    @Override
    public final void run() {
        long now = SystemClock.uptimeMillis();
        float t = Math.min(1f, (now - start) / ms);
        if (measured && lastFrame != 0) report(now - lastFrame);
        lastFrame = now;
        step(t);
        if (t < 1f) {
            host.postOnAnimationDelayed(this, delay);
            return;
        }
        end();
    }

    private static void report(float frameMs) {
        slowStreak = frameMs > SLOW_FRAME_MS ? slowStreak + 1 : 0;
        if (slowStreak >= SLOW_IN_A_ROW && slowListener != null) {
            slowStreak = 0;
            slowListener.onSlow();
        }
    }

    /** Ease-out. */
    static float out(float t) {
        float k = 1f - t;
        return 1f - k * k * k;
    }

    /** Ease-in-out. */
    static float inOut(float t) {
        return t * t * (3f - 2f * t);
    }

    static float clamp(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    /** Colour between a and b; alpha is blended too. */
    static int mix(int a, int b, float t) {
        int out = 0;
        for (int shift = 0; shift <= 24; shift += 8) {
            int x = (a >>> shift) & 0xFF, y = (b >>> shift) & 0xFF;
            out |= Math.round(x + (y - x) * t) << shift;
        }
        return out;
    }

    /** t goes from 0 to 1. */
    abstract void step(float t);

    void end() {
    }
}
