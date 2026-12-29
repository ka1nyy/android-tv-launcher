package com.hometv.shell;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** iPad-style pointer: a light translucent circle with a soft shadow, visible on any background. */
final class PointerView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float fromScale, fromAlpha, toScale, toAlpha;
    final Anim motion = new Anim(this) {
        @Override void step(float t) {
            float k = out(t);
            float scale = fromScale + (toScale - fromScale) * k;
            setScaleX(scale);
            setScaleY(scale);
            setAlpha(fromAlpha + (toAlpha - fromAlpha) * k);
        }
    };

    void look(float scale, float alpha, int ms) {
        fromScale = getScaleX();
        fromAlpha = getAlpha();
        toScale = scale;
        toAlpha = alpha;
        motion.start(ms);
    }

    PointerView(Context c) {
        super(c);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float r = Math.min(getWidth(), getHeight()) / 2f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x26000000);
        canvas.drawCircle(r, r, r * 0.98f, paint);
        paint.setColor(0x40000000);
        canvas.drawCircle(r, r, r * 0.80f, paint);
        paint.setColor(0xE6F2F2F7);
        canvas.drawCircle(r, r, r * 0.70f, paint);
    }
}
