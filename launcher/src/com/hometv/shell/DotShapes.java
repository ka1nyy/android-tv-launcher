package com.hometv.shell;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import java.util.Arrays;

/**
 * Turns what the swarm should show (a pictogram, a letter, a line of text, an app icon) into dot
 * positions: the picture is drawn into a tiny bitmap grid and every lit cell becomes one dot.
 * Positions are in View pixels, so call layout() whenever the swarm's centre or cell size changes.
 */
final class DotShapes {
    static final int GW = 112, GH = 46;   // glyph grid, in cells
    static final int ROOM = DotSwarmView.DOTS - 140; // max dots a shape may use; the rest is dust
    private static final int ICON = 38;   // app icon: 38x38 dots
    private static final int LIT_ALPHA = 118;

    /** Shape: target dot positions and, if coloured, each dot's colour. */
    static final class Shape {
        float[] at;
        int[] ink;
        int tint;
    }

    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF box = new RectF();
    private final Shape[] signs = new Shape[10];
    private Typeface face = Typeface.DEFAULT_BOLD;
    private String letterOf;
    private Drawable pictureOf;
    private Shape pictureShape;
    private float cx, cy, cell;

    DotShapes() {
        ink.setColor(0xFFFFFFFF);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
        ink.setTextAlign(Paint.Align.CENTER);
    }

    void setTypeface(Typeface t) {
        face = t;
        signs[DotSwarmView.LETTER] = null;
    }

    /** New centre and cell size: cached shapes are dropped. */
    void layout(float cx, float cy, float cell) {
        this.cx = cx;
        this.cy = cy;
        this.cell = cell;
        Arrays.fill(signs, null);
        pictureOf = null;
    }

    /** A line of text (greeting, clock) centred on the grid row midY. */
    Shape text(String s, float midY, float textSize) {
        return raster(0, s, midY, textSize);
    }

    /** A pictogram (VIDEO, WEB, ...), cached until the next layout. */
    Shape glyph(int k) {
        if (signs[k] == null) signs[k] = raster(k, null, 0f, 0f);
        return signs[k];
    }

    /** The first letter of an app label, for apps without a pictogram. */
    Shape letter(String label) {
        String s = label == null ? "" : label.trim();
        String first = s.isEmpty() ? "?" : s.substring(0, s.offsetByCodePoints(0, 1)).toUpperCase();
        if (signs[DotSwarmView.LETTER] == null || !first.equals(letterOf)) {
            letterOf = first;
            signs[DotSwarmView.LETTER] = raster(0, first, GH * 0.50f, GH * 0.86f);
        }
        return signs[DotSwarmView.LETTER];
    }

    /**
     * Render a shape into a tiny grid and take the lit cells as dot positions.
     * k > 0: a glyph, otherwise a line of text. If there are more cells than dots, the shape is
     * drawn smaller: a holey glyph looks worse than a small one.
     */
    private Shape raster(int k, String s, float midY, float textSize) {
        Bitmap bmp = Bitmap.createBitmap(GW, GH, Bitmap.Config.ARGB_8888);
        Canvas m = new Canvas(bmp);
        int[] px = new int[GW * GH];
        ink.setTypeface(face);
        float scale = 1f;
        for (int pass = 0; pass < 4; pass++) {
            bmp.eraseColor(0);
            m.save();
            m.scale(scale, scale, GW / 2f, GH / 2f);
            ink.setStyle(Paint.Style.FILL);
            if (k > 0) draw(m, k);
            else drawText(m, s, GW / 2f, midY, textSize, GW - 6f);
            m.restore();
            bmp.getPixels(px, 0, GW, 0, 0, GW, GH);
            int n = 0;
            for (int p : px) if ((p >>> 24) > LIT_ALPHA) n++;
            if (n <= ROOM) break;
            scale *= (float) Math.sqrt(ROOM / (double) n) * 0.97f;
        }
        bmp.recycle();
        return collect(px, GW, GH, false);
    }

    /** App icon on a 38x38 grid: each cell is a dot of its own colour. */
    Shape icon(Drawable d) {
        if (d == pictureOf && pictureShape != null) return pictureShape;
        Bitmap bmp = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888);
        Canvas m = new Canvas(bmp);
        int iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
        float fw = ICON, fh = ICON;
        if (iw > 0 && ih > 0) {
            if (iw > ih) fh = ICON * ih / (float) iw;
            else fw = ICON * iw / (float) ih;
        }
        Rect old = d.copyBounds();
        int l = Math.round((ICON - fw) / 2f), t = Math.round((ICON - fh) / 2f);
        d.setBounds(l, t, l + Math.round(fw), t + Math.round(fh));
        d.draw(m);
        d.setBounds(old);
        int[] px = new int[ICON * ICON];
        bmp.getPixels(px, 0, ICON, 0, 0, ICON, ICON);
        bmp.recycle();

        // Icon on a plate (circle or square with its own background)? Dim the background so the artwork reads.
        int n = 0, left = ICON, top = ICON, right = -1, bottom = -1;
        for (int i = 0; i < px.length; i++) {
            if ((px[i] >>> 24) <= LIT_ALPHA) continue;
            n++;
            int col = i % ICON, row = i / ICON;
            if (col < left) left = col;
            if (col > right) right = col;
            if (row < top) top = row;
            if (row > bottom) bottom = row;
        }
        int back = 0;
        boolean plate = false;
        int bw = right - left + 1, bh = bottom - top + 1;
        if (bw > 12 && Math.abs(bw - bh) <= 3 && n > bw * bh * 0.74f) {
            int mx = (left + right) / 2, my = (top + bottom) / 2, e = 2;
            int a = px[(top + e) * ICON + mx], b = px[(bottom - e) * ICON + mx];
            int c2 = px[my * ICON + left + e], c3 = px[my * ICON + right - e];
            plate = near(a, b) && near(a, c2) && near(a, c3);
            back = a;
        }
        long sr = 0, sg = 0, sb = 0, sw = 0;
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            if ((p >>> 24) <= LIT_ALPHA) {
                px[i] = 0;
                continue;
            }
            int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
            int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
            if (max < 34) { // black doesn't glow on a dark screen, so skip that dot
                px[i] = 0;
                continue;
            }
            int w = max - min;
            sr += r * w; sg += g * w; sb += b * w; sw += w;
            px[i] = ((plate && near(p, back)) ? 0x60000000 : 0xFF000000) | (p & 0xFFFFFF);
        }
        Shape shape = collect(px, ICON, ICON, true);
        if (sw > 0 && sw / (float) Math.max(1, shape.at.length / 2) > 26f) {
            int r = (int) (sr / sw), g = (int) (sg / sw), b = (int) (sb / sw);
            int max = Math.max(1, Math.max(r, Math.max(g, b)));
            shape.tint = 0xFF000000 | (r * 255 / max << 16) | (g * 255 / max << 8) | (b * 255 / max);
        } else {
            shape.tint = DotSwarmView.WHITE;
        }
        pictureOf = d;
        pictureShape = shape;
        return shape;
    }

    private static boolean near(int a, int b) {
        int dr = ((a >> 16) & 0xFF) - ((b >> 16) & 0xFF), dg = ((a >> 8) & 0xFF) - ((b >> 8) & 0xFF),
                db = (a & 0xFF) - (b & 0xFF);
        return dr * dr + dg * dg + db * db < 52 * 52;
    }

    /**
     * Lit grid cells -> on-screen dot positions. Sorted by angle around the centre so dots with
     * neighbouring indices fly together and the swarm swirls rather than scrambles.
     */
    private Shape collect(int[] px, int gw, int gh, boolean colored) {
        float x0 = cx - gw * cell / 2f, y0 = cy - gh * cell / 2f;
        int n = 0;
        for (int p : px) if ((p >>> 24) > (colored ? 0 : LIT_ALPHA)) n++;
        long[] order = new long[n];
        int j = 0;
        for (int i = 0; i < px.length; i++) {
            if ((px[i] >>> 24) <= (colored ? 0 : LIT_ALPHA)) continue;
            float dx = i % gw + 0.5f - gw / 2f, dy = i / gw + 0.5f - gh / 2f;
            long angle = (long) ((Math.atan2(dy, dx) + Math.PI) * 100000);
            order[j++] = (angle << 24) | i;
        }
        Arrays.sort(order);
        int take = Math.min(n, ROOM);
        Shape shape = new Shape();
        shape.at = new float[take * 2];
        if (colored) shape.ink = new int[take];
        for (int i = 0; i < take; i++) {
            int at = (int) (order[(int) ((long) i * n / take)] & 0xFFFFFF);
            shape.at[i * 2] = x0 + (at % gw + 0.5f) * cell;
            shape.at[i * 2 + 1] = y0 + (at / gw + 0.5f) * cell;
            if (colored) shape.ink[i] = px[at];
        }
        return shape;
    }

    private void drawText(Canvas m, String s, float x, float midY, float size, float maxWidth) {
        if (s == null || s.isEmpty()) return;
        ink.setTextSize(size);
        float w = ink.measureText(s);
        if (w > maxWidth) ink.setTextSize(size * maxWidth / w);
        Paint.FontMetrics fm = ink.getFontMetrics();
        m.drawText(s, x, midY - (fm.ascent + fm.descent) / 2f, ink);
    }

    /** Glyphs on a 112x46 grid centred at (56, 23). */
    private void draw(Canvas m, int k) {
        switch (k) {
            case DotSwarmView.VIDEO: // screen frame and a "play" triangle
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(3f);
                box.set(35, 5, 77, 41);
                m.drawRoundRect(box, 10, 10, ink);
                ink.setStyle(Paint.Style.FILL);
                path.rewind();
                path.moveTo(50, 14); path.lineTo(50, 32); path.lineTo(66, 23); path.close();
                m.drawPath(path, ink);
                break;
            case DotSwarmView.WEB: // globe
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(2.6f);
                m.drawCircle(56, 23, 18.5f, ink);
                ink.setStrokeWidth(2.2f);
                box.set(48, 4.5f, 64, 41.5f);
                m.drawOval(box, ink);
                m.drawLine(38, 23, 74, 23, ink);
                break;
            case DotSwarmView.MUSIC: // two notes joined by a beam
                m.save(); m.rotate(-17, 45, 34);
                box.set(39.2f, 29.6f, 50.8f, 38.4f); m.drawOval(box, ink);
                m.restore();
                m.save(); m.rotate(-17, 65, 30);
                box.set(59.2f, 25.6f, 70.8f, 34.4f); m.drawOval(box, ink);
                m.restore();
                m.drawRect(48.2f, 10, 51, 34, ink);
                m.drawRect(68.2f, 6, 71, 30, ink);
                path.rewind();
                path.moveTo(48.2f, 9); path.lineTo(71, 5); path.lineTo(71, 12); path.lineTo(48.2f, 16);
                path.close();
                m.drawPath(path, ink);
                break;
            case DotSwarmView.RADIO: // Bluetooth rune
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(3.2f);
                path.rewind();
                path.moveTo(47, 13); path.lineTo(64, 31); path.lineTo(56, 40);
                path.lineTo(56, 6); path.lineTo(64, 15); path.lineTo(47, 33);
                m.drawPath(path, ink);
                break;
            case DotSwarmView.GEAR: // gear: ring and eight teeth
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(5.4f);
                m.drawCircle(56, 23, 10.4f, ink);
                ink.setStrokeWidth(5.6f);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    float cs = (float) Math.cos(a), sn = (float) Math.sin(a);
                    m.drawLine(56 + cs * 14.6f, 23 + sn * 14.6f, 56 + cs * 16.8f, 23 + sn * 16.8f, ink);
                }
                break;
            case DotSwarmView.POWER: // open ring and a bar
                ink.setStyle(Paint.Style.STROKE);
                ink.setStrokeWidth(3.6f);
                box.set(40, 8.5f, 72, 40.5f);
                m.drawArc(box, -57, 294, false, ink);
                m.drawLine(56, 5.5f, 56, 22, ink);
                break;
            case DotSwarmView.MOON: { // crescent moon and two stars: sleep timer
                Path outer = new Path(), bite = new Path();
                outer.addCircle(54, 24, 17.5f, Path.Direction.CW);
                bite.addCircle(62.5f, 17, 14.5f, Path.Direction.CW);
                outer.op(bite, Path.Op.DIFFERENCE);
                m.drawPath(outer, ink);
                star(m, 70, 27, 3.6f);
                star(m, 75, 13, 2.4f);
                break;
            }
            case DotSwarmView.BOLT: // lightning bolt
                path.rewind();
                path.moveTo(61, 3.5f); path.lineTo(44, 25.5f); path.lineTo(54.5f, 25.5f);
                path.lineTo(50.5f, 42.5f); path.lineTo(68, 20); path.lineTo(57.5f, 20);
                path.close();
                m.drawPath(path, ink);
                break;
            default: // nine squares: «Все приложения» (All apps)
                for (int r = 0; r < 3; r++) {
                    for (int col = 0; col < 3; col++) {
                        box.set(40 + col * 11.5f, 6.5f + r * 11.5f, 49 + col * 11.5f, 15.5f + r * 11.5f);
                        m.drawRoundRect(box, 2.5f, 2.5f, ink);
                    }
                }
        }
    }

    /** Four-pointed star. */
    private void star(Canvas m, float x, float y, float r) {
        path.rewind();
        path.moveTo(x, y - r); path.lineTo(x + r * 0.3f, y - r * 0.3f); path.lineTo(x + r, y);
        path.lineTo(x + r * 0.3f, y + r * 0.3f); path.lineTo(x, y + r); path.lineTo(x - r * 0.3f, y + r * 0.3f);
        path.lineTo(x - r, y); path.lineTo(x - r * 0.3f, y - r * 0.3f); path.close();
        m.drawPath(path, ink);
    }
}
