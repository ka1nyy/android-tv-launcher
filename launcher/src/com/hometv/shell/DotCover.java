package com.hometv.shell;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

import java.util.Arrays;

/**
 * An album cover made of 40x40 dots that moves with the music. Every bass hit starts in the
 * middle and runs to the edges like a ripple: the dots it passes swell, brighten and step
 * outwards. A new cover spreads from the middle in the same way.
 */
final class DotCover {
    private static final int SIDE = 40, DOTS = SIDE * SIDE;
    private static final int RINGS = 28;       // cells from the middle to a corner
    private static final int LAG_MS = 13;      // a ripple needs this long to pass one ring
    private static final int PLATE = 0x8C;     // how dark the plate under the dots is
    private static final int CHANGE_MS = 260;  // a dot takes on the colour of a new cover

    private final DotBatch batch = new DotBatch(DOTS);
    private final int[] ring = new int[DOTS];
    private final float[] outX = new float[DOTS], outY = new float[DOTS];
    private final float[] ripple = new float[RINGS];
    private int[] color = new int[DOTS], before = new int[DOTS];
    private final Paint plate = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long changedAt;

    DotCover() {
        for (int i = 0; i < DOTS; i++) {
            float dx = i % SIDE - (SIDE - 1) / 2f, dy = i / SIDE - (SIDE - 1) / 2f;
            float far = (float) Math.sqrt(dx * dx + dy * dy);
            ring[i] = (int) far;
            float push = Math.min(1f, far / 4f) / far; // the middle stays closed
            outX[i] = dx * push;
            outY[i] = dy * push;
        }
    }

    /** Show another cover; null means none. */
    void show(Bitmap cover, long now) {
        int[] old = before;
        before = color;
        color = old;
        changedAt = now;
        if (cover == null) Arrays.fill(color, 0);
        else Covers.shrink(cover, SIDE).getPixels(color, 0, SIDE, 0, 0, SIDE, SIDE);
    }

    /** The same colour much brighter; dark dots light up in their own colour, not in grey. */
    private static int lit(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        return (c & 0xFF000000) | Math.min(255, r * 7 / 4 + 24) << 16 | Math.min(255, g * 7 / 4 + 16) << 8
                | Math.min(255, b * 7 / 4 + 24);
    }

    /** visible: from 0 (no dots) to 1. The dots glow on a dark plate, like a wall of lamps. */
    void draw(Canvas c, float left, float top, float size, float visible, Beat beat, long now) {
        beat.fill(ripple, now, LAG_MS);
        float cell = size / SIDE, age = now - changedAt;
        plate.setAlpha((int) (PLATE * visible));
        c.drawRoundRect(left - cell, top - cell, left + size + cell, top + size + cell, cell * 2, cell * 2, plate);
        for (int i = 0; i < DOTS; i++) {
            float hit = ripple[ring[i]] * visible;
            int ink = color[i];
            float t = Anim.clamp((age - ring[i] * LAG_MS) / CHANGE_MS);
            if (t < 1f) ink = DotBatch.blend(before[i], ink, t);
            ink = DotBatch.blend(ink, lit(ink), hit);
            batch.set(i, left + (i % SIDE + 0.5f + outX[i] * hit * 1.1f) * cell,
                    top + (i / SIDE + 0.5f + outY[i] * hit * 1.1f) * cell,
                    cell * (0.78f + hit * 0.45f) * visible, ink);
        }
        batch.draw(c);
    }
}
