package com.hometv.shell;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Short notification shown over the home screen or the current app. */
final class NoticeBanner extends LinearLayout {

    interface Gone {
        void run();
    }

    private final float unit;
    private final Typeface console;
    private final View marker;
    private final Glyph icon;
    private final TextView title, detail;
    private Gone gone;
    private boolean shown;

    private final Runnable hide = this::hide;

    private final Anim anim = new Anim(this) {
        private boolean in;

        @Override
        void step(float t) {
            float e = in ? out(t) : t * t;
            float k = in ? e : 1f - e;
            setAlpha(k);
            setTranslationX((1f - k) * u(36));
        }

        @Override
        void end() {
            if (!in) {
                setVisibility(GONE);
                if (gone != null) gone.run();
            }
        }

        @Override
        void start(float duration) {
            in = shown;
            super.start(duration);
        }
    };

    NoticeBanner(Context c, float unit) {
        super(c);
        this.unit = unit;
        console = Typeface.createFromAsset(c.getAssets(), "console.ttf");
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(u(14), u(12), u(20), u(12));
        setMinimumWidth(u(260));
        setBackgroundColor(0xF6090B10);
        setVisibility(GONE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        marker = new View(c);
        LayoutParams line = new LayoutParams(u(3), u(33));
        line.rightMargin = u(10);
        addView(marker, line);
        icon = new Glyph(Glyph.INFO, 0xFFFFFFFF);
        View glyph = new View(c);
        glyph.setBackground(icon);
        LayoutParams symbol = new LayoutParams(u(20), u(20));
        symbol.rightMargin = u(12);
        addView(glyph, symbol);

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(VERTICAL);
        title = text(15, 0xFFFFFFFF);
        detail = text(13, 0x99EBEBF5);
        detail.setPadding(0, u(4), 0, 0);
        texts.addView(title);
        texts.addView(detail);
        addView(texts, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    /** Fired once the card has fully slid away (the remote helper then removes its window). */
    void onGone(Gone g) {
        gone = g;
    }

    /** glyph: icon from {@link Glyph}; color: icon circle colour; detail may be null. */
    void show(int glyph, int color, String head, String more, long ms) {
        icon.setType(glyph);
        marker.setBackgroundColor(color);
        icon.setColor(color);
        title.setText(head);
        detail.setText(more == null ? "" : more);
        detail.setVisibility(TextUtils.isEmpty(more) ? GONE : VISIBLE);
        removeCallbacks(hide);
        postDelayed(hide, ms);
        if (shown) return; // already on screen: just swap the text
        shown = true;
        setVisibility(VISIBLE);
        setAlpha(0f);
        anim.start(280f);
    }

    void hide() {
        removeCallbacks(hide);
        if (!shown) return;
        shown = false;
        anim.start(220f);
    }

    private TextView text(float size, int color) {
        TextView t = new TextView(getContext());
        t.setTypeface(console);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * unit);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setMaxWidth(u(380));
        return t;
    }

    private int u(float v) {
        return Math.round(v * unit);
    }
}
