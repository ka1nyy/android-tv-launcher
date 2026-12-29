package com.hometv.shell;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Simple icons drawn in code, independent of firmware fonts and images. */
final class Glyph extends Drawable {

    static final int GEAR = 0, BLUETOOTH = 1, GRID = 2, INFO = 3, SCREEN = 4, BOLT = 5, POWER = 6,
            CURSOR = 7, MUSIC = 8, CHECK = 9;

    private int type;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();

    Glyph(int type, int color) {
        this.type = type;
        p.setColor(color);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
    }

    void setType(int t) {
        if (t == type) return;
        type = t;
        invalidateSelf();
    }

    void setColor(int color) {
        p.setColor(color);
        invalidateSelf();
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float s = Math.min(b.width(), b.height());
        c.save();
        c.translate(b.exactCenterX(), b.exactCenterY());
        p.setStrokeWidth(s * 0.075f);
        switch (type) {
            case GEAR:
                stroke();
                c.drawCircle(0, 0, s * 0.27f, p);
                c.drawCircle(0, 0, s * 0.09f, p);
                fill();
                for (int i = 0; i < 8; i++) {
                    c.save();
                    c.rotate(45 * i);
                    r.set(-s * 0.065f, -s * 0.44f, s * 0.065f, -s * 0.30f);
                    c.drawRoundRect(r, s * 0.03f, s * 0.03f, p);
                    c.restore();
                }
                break;
            case BLUETOOTH:
                stroke();
                path.reset();
                path.moveTo(-s * 0.20f, -s * 0.21f);
                path.lineTo(s * 0.20f, s * 0.21f);
                path.lineTo(0, s * 0.42f);
                path.lineTo(0, -s * 0.42f);
                path.lineTo(s * 0.20f, -s * 0.21f);
                path.lineTo(-s * 0.20f, s * 0.21f);
                c.drawPath(path, p);
                break;
            case GRID:
                stroke();
                for (int i = 0; i < 4; i++) {
                    float x = (i % 2 == 0 ? -0.36f : 0.07f) * s;
                    float y = (i < 2 ? -0.36f : 0.07f) * s;
                    r.set(x, y, x + s * 0.29f, y + s * 0.29f);
                    c.drawRoundRect(r, s * 0.06f, s * 0.06f, p);
                }
                break;
            case INFO:
                stroke();
                c.drawCircle(0, 0, s * 0.40f, p);
                c.drawLine(0, -s * 0.03f, 0, s * 0.20f, p);
                fill();
                c.drawCircle(0, -s * 0.18f, s * 0.05f, p);
                break;
            case BOLT:
                stroke();
                path.reset();
                path.moveTo(s * 0.10f, -s * 0.44f);
                path.lineTo(-s * 0.24f, s * 0.07f);
                path.lineTo(-s * 0.01f, s * 0.07f);
                path.lineTo(-s * 0.10f, s * 0.44f);
                path.lineTo(s * 0.24f, -s * 0.07f);
                path.lineTo(s * 0.01f, -s * 0.07f);
                path.close();
                c.drawPath(path, p);
                break;
            case POWER:
                stroke();
                r.set(-s * 0.36f, -s * 0.32f, s * 0.36f, s * 0.40f);
                c.drawArc(r, -55, 290, false, p);
                c.drawLine(0, -s * 0.44f, 0, -s * 0.02f, p);
                break;
            case CURSOR:
                fill();
                path.reset();
                path.moveTo(-s * 0.22f, -s * 0.40f);
                path.lineTo(s * 0.28f, s * 0.10f);
                path.lineTo(s * 0.04f, s * 0.12f);
                path.lineTo(s * 0.16f, s * 0.38f);
                path.lineTo(s * 0.04f, s * 0.43f);
                path.lineTo(-s * 0.08f, s * 0.18f);
                path.lineTo(-s * 0.22f, s * 0.32f);
                path.close();
                c.drawPath(path, p);
                break;
            case MUSIC:
                stroke();
                c.drawLine(-s * 0.12f, s * 0.26f, -s * 0.12f, -s * 0.30f, p);
                c.drawLine(s * 0.30f, s * 0.16f, s * 0.30f, -s * 0.40f, p);
                c.drawLine(-s * 0.12f, -s * 0.30f, s * 0.30f, -s * 0.40f, p);
                fill();
                c.drawCircle(-s * 0.23f, s * 0.27f, s * 0.12f, p);
                c.drawCircle(s * 0.19f, s * 0.17f, s * 0.12f, p);
                break;
            case CHECK:
                stroke();
                path.reset();
                path.moveTo(-s * 0.30f, s * 0.02f);
                path.lineTo(-s * 0.08f, s * 0.24f);
                path.lineTo(s * 0.32f, -s * 0.22f);
                c.drawPath(path, p);
                break;
            default:
                stroke();
                r.set(-s * 0.42f, -s * 0.32f, s * 0.42f, s * 0.16f);
                c.drawRoundRect(r, s * 0.05f, s * 0.05f, p);
                c.drawLine(-s * 0.18f, s * 0.34f, s * 0.18f, s * 0.34f, p);
                break;
        }
        c.restore();
    }

    private void stroke() {
        p.setStyle(Paint.Style.STROKE);
    }

    private void fill() {
        p.setStyle(Paint.Style.FILL);
    }

    @Override
    public void setAlpha(int alpha) {
        p.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        p.setColorFilter(cf);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
