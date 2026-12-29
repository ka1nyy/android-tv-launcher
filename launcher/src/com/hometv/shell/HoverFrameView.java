package com.hometv.shell;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Highlight for the control under the pointer: a rounded frame visible on both light and dark pages. */
final class HoverFrameView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float unit;

    HoverFrameView(Context c, float unit) {
        super(c);
        this.unit = unit;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight(), s = Math.max(1.5f, 1.6f * unit);
        float radius = Math.min(Math.min(w, h) / 2f, 12 * unit);
        r.set(s, s, w - s, h - s);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x2E8E8E93);
        canvas.drawRoundRect(r, radius, radius, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(s * 2f);
        paint.setColor(0x59000000);
        canvas.drawRoundRect(r, radius, radius, paint);
        paint.setStrokeWidth(s);
        paint.setColor(0xE6FFFFFF);
        canvas.drawRoundRect(r, radius, radius, paint);
    }
}
