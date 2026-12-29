package com.hometv.shell;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/**
 * Dot swarm, the centrepiece of the home screen. The same dots form the selected app's glyph,
 * its icon, the greeting and the clock; spare dots drift around as faint dust. Every few
 * seconds a wave of light runs across the glyph to keep the screen alive.
 *
 * Cheap: one View, one 32x32 bitmap in memory, zero allocations per frame. On Android 10+ all
 * dots go to the GPU in a single drawVertices call; on older versions, in batches via
 * drawPoints. Nothing is drawn between waves and flights. In no-effects mode (Anim.lite) the
 * glyph switches instantly and there is no wave.
 */
final class DotSwarmView extends View {

    static final int LETTER = 0, VIDEO = 1, WEB = 2, MUSIC = 3, RADIO = 4, GRID = 5,
            GEAR = 6, POWER = 7, BOLT = 8, MOON = 9;
    /** Colour of the clock and greeting. */
    static final int WHITE = 0xFFE2E9FF;

    /** Glyph for an app. LETTER means "no dedicated glyph"; prefer showIcon then. */
    static int kindFor(String key) {
        if (key == null) return LETTER;
        switch (key) {
            case "com.google.android.youtube.tv": case "com.google.android.youtube":
            case "com.teamsmart.videomanager.tv": case "com.liskovsoft.smarttubetv.beta":
            case "org.smarttube.stable": case "org.smarttube.beta":
            case "com.yandex.tv.ytplayer":
                return VIDEO;
            case "com.android.chrome": case "com.phlox.tvwebbrowser":
                return WEB;
            case "com.apple.android.music": case "com.yandex.tv.music": case "airplay":
                return MUSIC;
            case "sys:bluetooth":
                return RADIO;
            case "sys:apps":
                return GRID;
            case "sys:settings":
                return GEAR;
            case "sys:power":
                return POWER;
            case "sys:boost":
                return BOLT;
            case "sys:sleep":
                return MOON;
            default:
                return LETTER;
        }
    }

    static final int DOTS = 1600;
    private static final float SPREAD_MS = 230f;  // dots start staggered, as a wave

    private final float[] x = new float[DOTS], y = new float[DOTS];
    private final float[] fromX = new float[DOTS], fromY = new float[DOTS];
    private final float[] toX = new float[DOTS], toY = new float[DOTS];
    private final float[] homeX = new float[DOTS], homeY = new float[DOTS];
    private final float[] wait = new float[DOTS], bend = new float[DOTS];
    private final float[] size = new float[DOTS], sizeFrom = new float[DOTS], sizeTo = new float[DOTS];
    private final int[] col = new int[DOTS], colFrom = new int[DOTS], colTo = new int[DOTS];
    private final boolean[] lit = new boolean[DOTS], wasLit = new boolean[DOTS];
    private final byte[] seedTone = new byte[DOTS], tone = new byte[DOTS];

    /** All dots in one call; null on old Android. */
    private final DotBatch batch = DotBatch.WORKS ? new DotBatch(DOTS) : null;
    /** Fallback for old Android: batches of same-shade dots, plus dust. */
    private float[][] pack;
    private final int[] packSize = new int[4];
    private float[] dust;
    private int dustSize;
    private float dotFrom, dotTo, dotNow;

    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint aura = new Paint(), auraOld = new Paint();
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint note = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final DotShapes shapes = new DotShapes();
    private Typeface face = Typeface.DEFAULT_BOLD;

    private float focusX = 0.5f, focusY = 0.5f; // glyph position within the View
    private float cx, cy, cell;
    private float moveMs = 700f, progress = 1f;
    private int color = WHITE, colorFrom = WHITE, colorNow = WHITE;
    private boolean pulse, gone, alive = true;
    private boolean auraSwap;                    // glow changes colour: old fades out, new fades in
    private boolean scatterFirst, lateAnimate, latePulse; // requests that arrived before the size was known
    private Shader moved;                        // glow at the previous position; fades out on move
    private float movedX, movedY, movedR, oldX, oldY, oldR;
    private Runnable onTint;

    // Ripples from the bass of the music, from the centre outwards.
    private static final int LAG_MS = 11;        // a ripple needs this long to pass one cell
    private final float[] bass = new float[DotShapes.GW / 2];
    private Beat beat;
    private boolean dancing;

    private final Runnable dancer = new Runnable() {
        @Override public void run() {
            boolean moving = beat.fill(bass, SystemClock.uptimeMillis(), LAG_MS);
            if (moving || dancing) {
                dancing = moving;
                pour();
                invalidate();
            }
            postDelayed(this, moving ? 25 : 200);
        }
    };

    // Light wave across a finished glyph.
    private boolean waving;
    private float waveAt, waveFrom, waveTo;

    // What is shown now, so it can be rebuilt after a size change.
    private int what, kind, wish = WHITE; // what: 0 nothing, 1 glyph, 2 text, 3 clock, 4 icon
    private String textA, textB;
    private Drawable picture;
    private float noteX;

    private final Anim motion = new Anim(this) {
        @Override void step(float t) {
            progress = t;
            advance();
            invalidate();
        }

        @Override void end() {
            rest(1900);
        }
    };

    private final Anim ripple = new Anim(this) {
        @Override void step(float t) {
            waving = t < 1f;
            waveAt = waveFrom + (waveTo - waveFrom) * t;
            pour();
            invalidate();
        }

        @Override void end() {
            waving = false;
            rest(4600);
        }
    };

    private final Runnable breathe = new Runnable() {
        @Override public void run() {
            if (canWave()) ripple.start(1500f);
        }
    };

    DotSwarmView(Context c) {
        super(c);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        ring.setStyle(Paint.Style.STROKE);
        note.setColor(0xD0E2E9FF);
        if (batch == null) {
            pack = new float[4][DOTS * 2];
            dust = new float[DOTS * 2];
            dot.setStrokeCap(Paint.Cap.ROUND);
        }
    }

    /** Typeface for the clock, greeting and letters (default: system bold). */
    void setTypeface(Typeface t) {
        if (t == null || t == face) return;
        face = t;
        shapes.setTypeface(t);
    }

    /** Glyph centre as fractions of View width and height. */
    void place(float fx, float fy) {
        if (fx == focusX && fy == focusY) return;
        focusX = fx;
        focusY = fy;
        if (cell == 0) return;
        // Dots stay where they are and fly to the new place on their own.
        moved = gone ? null : aura.getShader();
        movedX = cx;
        movedY = cy;
        movedR = cell * DotShapes.GW * 0.62f;
        frame(getWidth(), getHeight(), false);
        aura.setShader(null);
        if (what > 0) apply(true, false);
        else pour();
    }

    /** Called when the swarm changes colour; used to tint the bar next to the selected row. */
    void setOnTint(Runnable r) {
        onTint = r;
    }

    /** Screen went to background or got covered: no waves needed. Back in view: needed again. */
    void setAlive(boolean on) {
        alive = on;
        if (on) rest(1500);
        else {
            removeCallbacks(breathe);
            if (waving) {
                ripple.cancel();
                waving = false;
                pour();
                invalidate();
            }
        }
    }

    /** Move with the music until called with null. */
    void dance(Beat beat) {
        removeCallbacks(dancer);
        this.beat = beat;
        dancing = false;
        if (beat != null && batch != null && !Anim.lite) post(dancer);
    }

    /** Current swarm glow colour (useful for a nearby label or cursor). */
    int tint() {
        return cell == 0 && wish != 0 ? wish : color;
    }

    // what to show
    /** App glyph. label is only used for LETTER (its first letter is taken). */
    void show(int kind, String label, int color, boolean animate) {
        what = 1;
        this.kind = kind;
        textA = label;
        wish = color;
        apply(animate, true);
    }

    /**
     * App icon built from dots in its own colours. color == 0 takes the glow colour from the
     * icon. Without an icon, the first letter of label is shown.
     */
    void showIcon(Drawable icon, String label, int color, boolean animate) {
        if (icon == null) {
            show(LETTER, label, color == 0 ? WHITE : color, animate);
            return;
        }
        what = 4;
        picture = icon;
        textA = label;
        wish = color;
        apply(animate, true);
    }

    /** Greeting: line small in a regular font, with the word big in dots below it. */
    void showText(String small, String big, int color, boolean animate) {
        what = 2;
        textA = small;
        textB = big;
        wish = color;
        apply(animate, false);
    }

    /** Clock like "18:42". Call again when the minute changes. */
    void showClock(String time, boolean animate) {
        what = 3;
        textA = time;
        wish = WHITE;
        apply(animate, false);
    }

    /** App is launching: dots collapse into the centre. The app can be started right after. */
    void burst() {
        if (cell == 0 || Anim.lite) return;
        hold();
        for (int i = 0; i < DOTS; i++) {
            toX[i] = cx;
            toY[i] = cy;
            sizeTo[i] = 0f;
            colTo[i] = colFrom[i];
            wasLit[i] = lit[i];
        }
        dotTo = 0f;
        pulse = false;
        auraSwap = false;
        gone = true;
        moveMs = 260f;
        motion.start(moveMs + SPREAD_MS);
    }

    /** Scatter dots across the whole field, before the greeting at power-on. */
    void scatter() {
        if (cell == 0) {
            scatterFirst = true;
            return;
        }
        hold();
        Random r = new Random(11);
        float w = Math.max(1, getWidth()), h = Math.max(1, getHeight());
        float small = Math.max(2f, cell * 0.30f);
        for (int i = 0; i < DOTS; i++) {
            x[i] = toX[i] = (r.nextFloat() * 1.5f - 0.25f) * w;
            y[i] = toY[i] = (r.nextFloat() * 1.5f - 0.25f) * h;
            size[i] = sizeTo[i] = small;
            col[i] = colTo[i] = 0x48000000 | (WHITE & 0xFFFFFF);
            lit[i] = wasLit[i] = false;
        }
        dotNow = dotTo = 0f;
        colorNow = color = WHITE;
        aura.setShader(null);
        auraOld.setShader(null);
        progress = 1f;
        if (what == 0) what = -1; // dust is visible even before the first glyph
        pour();
        invalidate();
    }

    /** Finish the motion immediately (screen going to background). */
    void stop() {
        motion.cancel();
        ripple.cancel();
        removeCallbacks(breathe);
        boolean redraw = waving || progress < 1f;
        waving = false;
        if (progress < 1f) {
            progress = 1f;
            advance();
        } else if (redraw) pour();
        if (redraw) invalidate();
    }

    // motion
    private void apply(boolean animate, boolean withPulse) {
        if (cell == 0) { // no size yet; will be built in onSizeChanged
            lateAnimate = animate;
            latePulse = withPulse;
            return;
        }
        DotShapes.Shape shape;
        if (what == 1) shape = kind == LETTER ? shapes.letter(textA) : shapes.glyph(kind);
        else if (what == 2) shape = shapes.text(textB, DotShapes.GH * 0.60f, DotShapes.GH * 0.70f);
        else if (what == 3) shape = shapes.text(textA, DotShapes.GH * 0.50f, DotShapes.GH * 0.64f);
        else shape = shapes.icon(picture);

        int want = wish != 0 ? wish : shape.tint != 0 ? shape.tint : WHITE;
        hold();
        int rgb = want & 0xFFFFFF;
        int m = shape.at.length / 2;
        float big = cell * 0.74f, small = Math.max(2f, cell * 0.30f);
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
        for (int i = 0; i < DOTS; i++) {
            wasLit[i] = lit[i];
            if (i < m) {
                toX[i] = shape.at[i * 2];
                toY[i] = shape.at[i * 2 + 1];
                lit[i] = true;
                sizeTo[i] = big;
                if (shape.ink != null) {
                    colTo[i] = shape.ink[i];
                    tone[i] = toneOf(shape.ink[i]);
                } else {
                    colTo[i] = 0xFF000000 | shade(rgb, seedTone[i]);
                    tone[i] = seedTone[i];
                }
                float p = (toX[i] - cx) * 0.94f + (toY[i] - cy) * 0.34f;
                if (p < lo) lo = p;
                if (p > hi) hi = p;
            } else {
                toX[i] = homeX[i];
                toY[i] = homeY[i];
                lit[i] = false;
                sizeTo[i] = small;
                colTo[i] = 0x48000000 | rgb;
            }
        }
        waveFrom = lo - cell * 7f;
        waveTo = hi + cell * 7f;
        dotTo = big;
        colorFrom = colorNow;
        auraSwap = color != want || aura.getShader() == null || gone;
        boolean recolored = color != want;
        if (auraSwap) {
            boolean here = aura.getShader() != null;
            auraOld.setShader(gone ? null : here ? aura.getShader() : moved);
            oldX = here ? cx : movedX;
            oldY = here ? cy : movedY;
            oldR = here ? cell * DotShapes.GW * 0.62f : movedR;
            color = want;
            aura.setShader(glow(color));
        }
        moved = null;
        if (what == 2 && textA != null) {
            note.setTypeface(face);
            note.setTextSize(cell * 5f);
            noteX = cx - note.measureText(textA) / 2f;
        }
        pulse = withPulse && animate;
        gone = false;
        moveMs = 700f;
        if (recolored && onTint != null) onTint.run();
        if (animate) {
            motion.start(moveMs + SPREAD_MS, true);
        } else {
            progress = 1f;
            advance();
            invalidate();
            rest(1900);
        }
    }

    /** Remember where the dots are now: the next flight starts from here. */
    private void hold() {
        motion.cancel();
        ripple.cancel();
        removeCallbacks(breathe);
        waving = false;
        System.arraycopy(x, 0, fromX, 0, DOTS);
        System.arraycopy(y, 0, fromY, 0, DOTS);
        System.arraycopy(size, 0, sizeFrom, 0, DOTS);
        System.arraycopy(col, 0, colFrom, 0, DOTS);
        dotFrom = dotNow;
        progress = 0f;
    }

    private void advance() {
        float elapsed = progress * (moveMs + SPREAD_MS);
        boolean done = progress >= 1f;
        for (int i = 0; i < DOTS; i++) {
            float t = done ? 1f : Anim.clamp((elapsed - wait[i]) / moveMs);
            float u = t - 1f;
            float e = 1f + 2.3f * u * u * u + 1.3f * u * u; // with slight overshoot
            float s = 4f * t * (1f - t) * bend[i];           // arc instead of a straight line
            float dx = toX[i] - fromX[i], dy = toY[i] - fromY[i];
            x[i] = fromX[i] + dx * e - dy * s;
            y[i] = fromY[i] + dy * e + dx * s;
            size[i] = sizeFrom[i] + (sizeTo[i] - sizeFrom[i]) * t;
            col[i] = t >= 1f ? colTo[i] : t <= 0f ? colFrom[i] : DotBatch.blend(colFrom[i], colTo[i], t);
        }
        float k = Anim.clamp(elapsed / moveMs);
        dotNow = dotFrom + (dotTo - dotFrom) * k;
        colorNow = Anim.mix(colorFrom, color, Anim.clamp(elapsed / 420f));
        pour();
    }

    /** Copy dot positions into the buffers used for drawing. */
    private void pour() {
        if (batch == null) {
            pourPacks();
            return;
        }
        float band = cell * 6f, lift = cell * 0.55f;
        for (int i = 0; i < DOTS; i++) {
            float px = x[i], py = y[i], d = size[i];
            int c = col[i];
            if (waving && lit[i]) {
                float k = 1f - Math.abs((px - cx) * 0.94f + (py - cy) * 0.34f - waveAt) / band;
                if (k > 0f) {
                    k = k * k * (3f - 2f * k);
                    py -= k * lift;
                    d *= 1f + k * 0.22f;
                    c = DotBatch.blend(c, 0xFFFFFFFF, k * 0.62f);
                }
            }
            if (dancing && lit[i]) {
                float far = (float) Math.hypot(px - cx, py - cy);
                float hit = bass[Math.min(bass.length - 1, (int) (far / cell))];
                py -= hit * cell * 1.5f;
                d *= 1f + hit * 0.35f;
                c = DotBatch.blend(c, 0xFFFFFFFF, hit * 0.4f);
            }
            batch.set(i, px, py, d, c);
        }
    }

    private void pourPacks() {
        float elapsed = progress * (moveMs + SPREAD_MS);
        boolean done = progress >= 1f;
        float band = cell * 6f;
        packSize[0] = packSize[1] = packSize[2] = packSize[3] = dustSize = 0;
        for (int i = 0; i < DOTS; i++) {
            boolean on = done || elapsed - wait[i] > moveMs * 0.5f ? lit[i] : wasLit[i];
            if (!on) {
                dust[dustSize] = x[i];
                dust[dustSize + 1] = y[i];
                dustSize += 2;
                continue;
            }
            int b = tone[i];
            if (waving && Math.abs((x[i] - cx) * 0.94f + (y[i] - cy) * 0.34f - waveAt) < band * 0.5f) b = 1;
            int n = packSize[b];
            pack[b][n] = x[i];
            pack[b][n + 1] = y[i];
            packSize[b] = n + 2;
        }
    }

    private void rest(int ms) {
        removeCallbacks(breathe);
        if (alive && !Anim.lite) postDelayed(breathe, ms);
    }

    private boolean canWave() {
        return alive && !Anim.lite && what > 0 && !gone && progress >= 1f && cell > 0
                && isShown() && hasWindowFocus();
    }

    // drawing
    @Override
    protected void onDraw(Canvas c) {
        if (cell == 0 || what == 0) return;
        float elapsed = progress * (moveMs + SPREAD_MS);
        float reach = cell * DotShapes.GW * 0.62f;

        // Coloured glow behind the glyph; on colour change the old fades out, the new fades in.
        float fade = gone ? 1f - Anim.clamp(elapsed / 260f) : auraSwap ? Anim.clamp(elapsed / 420f) : 1f;
        if (auraSwap && fade < 1f && auraOld.getShader() != null) {
            auraOld.setAlpha(Math.round(255 * (1f - fade)));
            c.drawCircle(oldX, oldY, oldR, auraOld);
        }
        if (fade > 0f && aura.getShader() != null) {
            aura.setAlpha(Math.round(255 * fade));
            c.drawCircle(cx, cy, reach, aura);
        }

        // Ripple circle from a key press.
        if (pulse && elapsed < 560f) {
            float k = elapsed / 560f;
            ring.setColor((Math.round(102 * (1f - k)) << 24) | (colorNow & 0xFFFFFF));
            ring.setStrokeWidth(Math.max(1.5f, cell * 0.22f));
            c.drawCircle(cx, cy, cell * (10f + Anim.inOut(k) * 46f), ring);
        }

        // The greeting line is typed letter by letter.
        if (what == 2 && textA != null && !gone) {
            int shown = Math.round(textA.length() * Anim.clamp(elapsed / 520f));
            if (shown > 0) c.drawText(textA, 0, shown, noteX, cy - cell * (DotShapes.GH * 0.5f - 9f), note);
        }

        if (batch != null) {
            batch.draw(c);
            return;
        }
        int rgb = colorNow & 0xFFFFFF;
        if (dustSize > 0) {
            dot.setColor(0x48000000 | rgb);
            dot.setStrokeWidth(Math.max(2f, cell * 0.30f));
            c.drawPoints(dust, 0, dustSize, dot);
        }
        if (dotNow > 0.3f) {
            dot.setStrokeWidth(dotNow);
            for (int b = 0; b < 4; b++) {
                if (packSize[b] == 0) continue;
                dot.setColor((b == 3 ? 0x66000000 : 0xFF000000) | shade(rgb, b));
                c.drawPoints(pack[b], 0, packSize[b], dot);
            }
        }
    }

    /** 0: base colour, 1: lighter, 2: deeper; keeps the glyph from looking flat. */
    private static int shade(int rgb, int b) {
        if (b == 0 || b == 3) return rgb;
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, bl = rgb & 0xFF;
        if (b == 1) {
            r += (255 - r) * 55 / 100;
            g += (255 - g) * 55 / 100;
            bl += (255 - bl) * 55 / 100;
        } else {
            r = r * 62 / 100;
            g = g * 62 / 100;
            bl = bl * 62 / 100;
        }
        return (r << 16) | (g << 8) | bl;
    }

    /** Shade for the fallback path, where all dots share one colour: by icon dot brightness. */
    private static byte toneOf(int c) {
        if ((c >>> 24) < 0xC0) return 3;
        int lum = (((c >> 16) & 0xFF) * 3 + ((c >> 8) & 0xFF) * 6 + (c & 0xFF)) / 10;
        return (byte) (lum > 170 ? 1 : lum < 80 ? 2 : 0);
    }

    private Shader glow(int c) {
        int rgb = c & 0xFFFFFF;
        return new RadialGradient(cx, cy, Math.max(1f, cell * DotShapes.GW * 0.62f),
                new int[]{0x4D000000 | rgb, 0x12000000 | rgb, rgb},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    // sizes and shapes
    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        layoutSwarm(w, h);
    }

    private void layoutSwarm(int w, int h) {
        if (w <= 0 || h <= 0) return;
        motion.cancel();
        ripple.cancel();
        waving = false;
        frame(w, h, true);
        aura.setShader(null);
        auraOld.setShader(null);
        moved = null;
        colorNow = color;
        dotNow = 0f;
        progress = 1f;
        gone = false;
        boolean animate = lateAnimate, withPulse = latePulse;
        lateAnimate = latePulse = false;
        if (scatterFirst) {
            scatterFirst = false;
            scatter();
        }
        if (what > 0) apply(animate, withPulse);
        else pour();
    }

    /** Centre, cell size and dust positions. reset: also move all dots to their dust positions. */
    private void frame(int w, int h, boolean reset) {
        cx = w * focusX;
        cy = h * focusY;
        // The glyph must fit entirely around its centre.
        float halfW = Math.min(cx, w - cx), halfH = Math.min(cy, h - cy);
        cell = Math.max(1f, Math.min(halfW * 2f / DotShapes.GW, halfH * 2f / (DotShapes.GH + 6f)));
        shapes.layout(cx, cy, cell);

        Random r = new Random(7);
        float span = cell * DotShapes.GW * 0.5f, small = Math.max(2f, cell * 0.30f);
        for (int i = 0; i < DOTS; i++) {
            double a = r.nextFloat() * Math.PI * 2;
            float rad = span * (0.84f + r.nextFloat() * 0.66f);
            homeX[i] = cx + (float) Math.cos(a) * rad;
            homeY[i] = cy + (float) Math.sin(a) * rad * 0.62f;
            wait[i] = r.nextFloat() * SPREAD_MS;
            bend[i] = (r.nextFloat() - 0.5f) * 0.42f;
            float s = r.nextFloat();
            seedTone[i] = (byte) (s < 0.16f ? 1 : s < 0.30f ? 2 : 0);
            if (!reset) continue;
            x[i] = homeX[i];
            y[i] = homeY[i];
            size[i] = small;
            col[i] = 0x48000000 | (color & 0xFFFFFF);
            lit[i] = false;
        }
    }

    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) rest(1500);
    }

    @Override
    protected void onDetachedFromWindow() {
        motion.cancel();
        ripple.cancel();
        removeCallbacks(breathe);
        removeCallbacks(dancer);
        waving = false;
        super.onDetachedFromWindow();
    }
}
