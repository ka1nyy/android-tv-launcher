package com.hometv.shell;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Screensaver shown when the remote is idle for a while. The clock is formed by the same dot swarm
 * as the home screen (HomeActivity handles that); this view draws everything on top of it:
 *  - at the top, hotel-style: «Добро пожаловать домой, <name>» (Welcome home) and today's date;
 *  - bottom centre: a card for the song playing over AirPlay: artwork, title, artist, progress bar.
 * Everything drifts slowly to avoid burn-in.
 *
 * Transparent background; only text, a couple of rectangles and a downscaled artwork are drawn.
 */
final class ScreensaverView extends View {

    private static final int FRAME_MS = 50;
    private static final int MINT = 0x7CFFCB, TEXT = 0xC9D3F5;

    private final Paint hello = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint date = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint sub = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint art = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF box = new RectF();
    private final long born = SystemClock.uptimeMillis();

    private Bitmap artFrom, artScaled;
    private float cardAlpha;
    private long lastFrame;

    ScreensaverView(Context c, Typeface mono) {
        super(c);
        hello.setTypeface(mono);
        hello.setTextAlign(Paint.Align.LEFT);
        date.setTypeface(mono);
        date.setLetterSpacing(0.28f);
        date.setTextAlign(Paint.Align.CENTER);
        date.setColor(0x8CC9D3F5);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        sub.setTypeface(mono);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        hello.setTextSize(h * 0.036f);
        date.setTextSize(h * 0.019f);
        title.setTextSize(h * 0.027f);
        sub.setTextSize(h * 0.019f);
        artScaled = null; // rebuild the artwork for the new size
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w == 0) return;
        long now = SystemClock.uptimeMillis(), t = now - born;
        float dt = lastFrame == 0 ? 0 : Math.min(200, now - lastFrame);
        lastFrame = now;

        // Everything slowly drifts a couple of percent of the screen, a full loop every ~7 minutes.
        double drift = t / 420_000.0 * Math.PI * 2;
        float dx = (float) Math.sin(drift) * w * 0.012f, dy = (float) Math.sin(drift * 2) * h * 0.012f;
        float appear = Anim.clamp(t / 900f);
        c.save();
        c.translate(dx, dy);

        drawHello(c, w, h, t, appear);
        AirPlayReceiver air = AirPlayReceiver.peek();
        boolean show = air != null && air.connected && air.title != null;
        cardAlpha += (show ? 1 : -1) * dt / 600f;
        cardAlpha = Anim.clamp(cardAlpha);
        if (cardAlpha > 0 && air != null) drawCard(c, w, h, air, cardAlpha * appear);

        c.restore();
        postInvalidateDelayed(FRAME_MS);
    }

    // greeting at the top
    private void drawHello(Canvas c, int w, int h, long t, float appear) {
        String[] greeting = Prefs.greeting(getContext());
        String a = greeting[0] + " ", b = greeting[1];
        float wa = hello.measureText(a), wb = hello.measureText(b);
        float x = (w - wa - wb) / 2f, y = h * 0.105f;
        hello.setColor((int) (215 * appear) << 24 | TEXT);
        c.drawText(a, x, y, hello);
        hello.setColor((int) (255 * appear) << 24 | 0xFFFFFF);
        c.drawText(b, x + wa, y, hello);

        // A thin mint line under the greeting, with an occasional shine running along it.
        float half = (wa + wb) * 0.16f, ly = y + h * 0.026f, lh = Math.max(2f, h * 0.0022f);
        fill.setShader(null);
        fill.setColor((int) (120 * appear) << 24 | MINT);
        c.drawRect(w / 2f - half, ly, w / 2f + half, ly + lh, fill);
        float k = (t % 6000) / 1400f;
        if (k < 1f) {
            float px = w / 2f - half + (half * 2) * k, glint = half * 0.25f;
            fill.setColor((int) (230 * appear * (1f - Math.abs(k * 2 - 1))) << 24 | 0xFFFFFF);
            c.drawRect(Math.max(w / 2f - half, px - glint), ly, Math.min(w / 2f + half, px + glint), ly + lh, fill);
        }

        String day = new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(new Date()).toUpperCase(Locale.getDefault());
        date.setAlpha((int) (140 * appear));
        c.drawText(day, w / 2f, ly + h * 0.052f, date);
    }

    // song card
    private void drawCard(Canvas c, int w, int h, AirPlayReceiver air, float alpha) {
        float side = h * 0.118f, pad = h * 0.022f;
        float cw = w * 0.32f, ch = side + pad * 2;
        float left = (w - cw) / 2f, right = left + cw, bottom = h * 0.9f;
        float top = bottom - ch;
        float lift = (1f - alpha) * h * 0.02f;
        top += lift;
        bottom += lift;
        int tint = air.artColor & 0xFFFFFF;
        float r = h * 0.018f;

        // Backing: dark glass tinted with the artwork colour.
        box.set(left, top, right, bottom);
        fill.setShader(null);
        fill.setColor((int) (205 * alpha) << 24 | mix(0x0A0D14, tint, 0.18f));
        c.drawRoundRect(box, r, r, fill);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(Math.max(1f, h * 0.0012f));
        fill.setColor((int) (70 * alpha) << 24 | mix(0xFFFFFF, tint, 0.5f));
        c.drawRoundRect(box, r, r, fill);
        fill.setStyle(Paint.Style.FILL);

        // Artwork.
        float ax = left + pad, ay = top + pad;
        Bitmap src = air.art;
        if (src != null && !src.isRecycled()) {
            if (src != artFrom || artScaled == null) {
                artFrom = src;
                int s = Math.max(8, Math.round(side));
                try {
                    artScaled = Bitmap.createScaledBitmap(src, s, s, true);
                } catch (Throwable e) {
                    artScaled = null;
                }
            }
        } else {
            artScaled = null;
        }
        box.set(ax, ay, ax + side, ay + side);
        float ar = h * 0.012f;
        if (artScaled != null) {
            BitmapShader sh = new BitmapShader(artScaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            m.setTranslate(ax, ay);
            sh.setLocalMatrix(m);
            art.setShader(sh);
            art.setAlpha((int) (255 * alpha));
            c.drawRoundRect(box, ar, ar, art);
        } else {
            fill.setColor((int) (255 * alpha) << 24 | mix(0x1A2130, tint, 0.6f));
            c.drawRoundRect(box, ar, ar, fill);
            sub.setTextAlign(Paint.Align.CENTER);
            sub.setTextSize(side * 0.42f);
            sub.setColor((int) (200 * alpha) << 24 | 0xFFFFFF);
            c.drawText("♪", ax + side / 2f, ay + side * 0.64f, sub);
            sub.setTextSize(h * 0.019f);
            sub.setTextAlign(Paint.Align.LEFT);
        }

        // Text to the right of the artwork.
        float tx = ax + side + pad, tw = right - pad - tx;
        sub.setColor((int) (230 * alpha) << 24 | MINT);
        c.drawText(getContext().getString(air.playing ? R.string.saver_playing : R.string.saver_paused), tx, ay + sub.getTextSize(), sub);
        title.setColor((int) (255 * alpha) << 24 | 0xFFFFFF);
        c.drawText(fit(air.title, title, tw), tx, ay + side * 0.52f, title);
        String who = air.artist != null ? air.artist : air.album;
        if (who != null) {
            sub.setColor((int) (190 * alpha) << 24 | TEXT);
            c.drawText(fit(who, sub, tw), tx, ay + side * 0.74f, sub);
        }

        // Progress bar.
        long pos = air.position(), dur = air.duration();
        float by = ay + side - Math.max(2f, h * 0.003f), bh = Math.max(2f, h * 0.003f);
        fill.setColor((int) (50 * alpha) << 24 | 0xFFFFFF);
        c.drawRect(tx, by, tx + tw, by + bh, fill);
        if (dur > 0) {
            float k = Anim.clamp(pos / (float) dur);
            fill.setColor((int) (235 * alpha) << 24 | MINT);
            c.drawRect(tx, by, tx + tw * k, by + bh, fill);
        }
    }

    private static String fit(String s, Paint p, float max) {
        if (p.measureText(s) <= max) return s;
        int n = p.breakText(s, true, max - p.measureText("…"), null);
        return s.substring(0, Math.max(0, n)) + "…";
    }

    private static int mix(int a, int b, float k) {
        int r = (int) (((a >> 16) & 255) * (1 - k) + ((b >> 16) & 255) * k);
        int g = (int) (((a >> 8) & 255) * (1 - k) + ((b >> 8) & 255) * k);
        int bl = (int) ((a & 255) * (1 - k) + (b & 255) * k);
        return r << 16 | g << 8 | bl;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        artScaled = null;
        artFrom = null;
    }
}
