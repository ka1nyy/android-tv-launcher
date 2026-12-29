package com.hometv.shell;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/**
 * Background easter egg on the home screen: the command OK would run for the selected item
 * ("$ open youtube▌"), made of faint dots like a dot-matrix board, matching the swarm style.
 * Sits bottom right, under the swarm glyph, without overlapping any text. On selection change the
 * command is retyped letter by letter with a dot cursor running ahead. Only noticeable if you look.
 *
 * Cheap: the command is rasterised into a tiny bitmap once, all dots are drawn with one
 * drawPoints call; frames run only while typing.
 */
final class CommandHintView extends View {

    /** Line height in dots. */
    private static final int ROWS = 11;
    private static final long CHAR_MS = 45, POP_MS = 140;
    /** Opacity 0-255. Dots are sparse, so slightly brighter than text would be. */
    private static final int SEEN = 34;

    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String command = "";
    private int tint = 0xFFFFFFFF;

    // Dots of the current command: grid position (column, row) and the index of the letter it belongs to.
    private int count, cols, caretW, gap, capTop, capBottom;
    private float[] gx = new float[0], gy = new float[0];
    private int[] charOf = new int[0];
    /** Left column of each letter; the last element is the end of the line. */
    private int[] charX = new int[1];
    private float[] pts = new float[0], caretPts = new float[0];
    private long startedAt;
    private boolean animate;

    CommandHintView(Context c, Typeface mono) {
        super(c);
        ink.setTypeface(mono);
        ink.setColor(0xFFFFFFFF);
        dot.setStrokeCap(Paint.Cap.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setFocusable(false);
    }

    void setCommand(String cmd, boolean animate) {
        if (cmd == null) cmd = "";
        cmd = "$ " + cmd;
        if (cmd.equals(command)) return;
        command = cmd;
        build();
        this.animate = animate;
        startedAt = SystemClock.uptimeMillis();
        invalidate();
    }

    /** The cursor takes the selected app's colour. */
    void setTint(int color) {
        tint = color;
        invalidate();
    }

    /** Render the command into a tiny grid and take the lit cells as dots. */
    private void build() {
        ink.setTextSize(ROWS * 0.92f);
        Paint.FontMetrics fm = ink.getFontMetrics();
        int len = command.length();
        charX = new int[len + 1];
        for (int c = 0; c <= len; c++) charX[c] = Math.round(ink.measureText(command, 0, c));
        int textW = charX[len];
        caretW = Math.round(ROWS * 0.5f);
        gap = 1;
        cols = textW + gap + caretW + 1;
        Bitmap b = Bitmap.createBitmap(cols, ROWS, Bitmap.Config.ARGB_8888);
        Canvas m = new Canvas(b);
        float base = (ROWS - (fm.ascent + fm.descent)) / 2f - 0.5f;
        m.drawText(command, 0, base, ink);
        int[] px = new int[cols * ROWS];
        b.getPixels(px, 0, cols, 0, 0, cols, ROWS);
        b.recycle();
        capTop = Math.round(base + fm.ascent * 0.72f);
        capBottom = Math.round(base + 1);

        int n = 0;
        for (int p : px) if ((p >>> 24) > 100) n++;
        if (gx.length < n) {
            gx = new float[n];
            gy = new float[n];
            charOf = new int[n];
            pts = new float[n * 2];
        }
        int need = caretW * Math.max(1, capBottom - capTop) * 2;
        if (caretPts.length < need) caretPts = new float[need];
        int k = 0, ch = 0;
        for (int x = 0; x < cols; x++) {
            while (ch < len - 1 && x >= charX[ch + 1]) ch++;
            for (int y = 0; y < ROWS; y++) {
                if ((px[y * cols + x] >>> 24) > 100) {
                    gx[k] = x;
                    gy[k] = y;
                    charOf[k++] = ch;
                }
            }
        }
        count = k;
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || command.isEmpty()) return;
        // Empty area bottom right, under the swarm glyph: no list or labels there.
        // The whole line is right-aligned so it doesn't shift while typing.
        float right = w * 0.94f, room = w * 0.46f, bottom = h * 0.875f;
        float cell = Math.min(h * 0.0072f, room / cols);
        float left = right - cols * cell, top = bottom - ROWS * cell;
        dot.setStrokeWidth(cell * 0.62f);

        // Typed letter by letter; "$ " appears immediately.
        long t = SystemClock.uptimeMillis() - startedAt;
        int len = command.length();
        float typedF = animate ? Math.min(len, 2 + t / (float) CHAR_MS) : len;
        int typed = (int) typedF;
        boolean typing = typed < len;

        int nText = 0;
        for (int i = 0; i < count; i++) {
            int ch = charOf[i];
            if (ch >= typed) continue;
            float y = gy[i];
            if (typing || animate && t < (len - 2) * CHAR_MS + POP_MS) {
                // A freshly typed letter pops up into place from below.
                float age = (2 + t / (float) CHAR_MS - ch - 1) * CHAR_MS;
                float k = Anim.clamp(age / POP_MS);
                y += (1f - k) * (1f - k) * 1.4f;
            }
            pts[nText++] = left + (gx[i] + 0.5f) * cell;
            pts[nText++] = top + (y + 0.5f) * cell;
        }
        // The dot cursor sits right after the last typed letter.
        int nCaret = 0, cx0 = charX[Math.min(typed, len)] + gap;
        for (int x = cx0; x < cx0 + caretW; x++) {
            for (int y = capTop; y < capBottom; y++) {
                caretPts[nCaret++] = left + (x + 0.5f) * cell;
                caretPts[nCaret++] = top + (y + 0.5f) * cell;
            }
        }
        dot.setColor(SEEN << 24 | 0xFFFFFF);
        if (nText > 0) c.drawPoints(pts, 0, nText, dot);
        dot.setColor((SEEN + 14) << 24 | (tint & 0xFFFFFF));
        if (nCaret > 0) c.drawPoints(caretPts, 0, nCaret, dot);
        if (animate && t < (len - 2) * CHAR_MS + POP_MS && isShown()) postInvalidateOnAnimation();
    }

    @Override
    protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility == VISIBLE) invalidate();
    }
}
