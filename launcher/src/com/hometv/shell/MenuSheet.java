package com.hometv.shell;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Launcher menu: a dark glass-look panel with a soft glow in the accent colour.
 * The row focused by the remote is a white pill with black text, like the home screen buttons.
 *
 * Built from plain text rows without images or blur: the panel is drawn once, and moving focus
 * redraws only two rows, the old and the new.
 */
final class MenuSheet {

    interface Pick {
        void on(int index);
    }

    private static final int TEXT = 0xFFFFFFFF, DIM = 0x8CEBEBF5, LINE_DIM = 0x99EBEBF5;
    private static final int DANGER = 0xFFFF7A70, DANGER_FOCUSED = 0xFFD70015;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final Activity a;
    private final float unit;
    private final int accent;
    private final Sounds sounds;
    private final Typeface console;
    private final Dialog dialog;
    private final LinearLayout list;
    private final List<View> rows = new ArrayList<>();
    private String title, note;
    private int initial;
    private float width = 540;
    private Pick pick;
    private long opened;

    MenuSheet(Activity a, float unit, int accent, Sounds sounds, Typeface console) {
        this.a = a;
        this.unit = unit;
        this.accent = accent;
        this.sounds = sounds;
        this.console = console;
        this.dialog = new Dialog(a, R.style.MenuSheet);
        this.list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        // Padding around rows leaves room for the enlarged focused row so its edges aren't clipped.
        list.setClipChildren(false);
        list.setClipToPadding(false);
    }

    MenuSheet title(String t) {
        title = t;
        return this;
    }

    /** Small subtitle under the title. */
    MenuSheet note(String n) {
        note = n;
        return this;
    }

    MenuSheet wide() {
        width = 600;
        return this;
    }

    /** Row to focus initially. */
    MenuSheet at(int index) {
        initial = index;
        return this;
    }

    MenuSheet onPick(Pick p) {
        pick = p;
        return this;
    }

    /** "Name: value" row; the value is right-aligned and dimmer. */
    MenuSheet item(String text) {
        int cut = text.indexOf(": ");
        return cut < 0 ? item(text, null, 0, false, false)
                : item(text.substring(0, cut), text.substring(cut + 2), 0, false, false);
    }

    /**
     * Selectable row. swatch: colour dot on the left (0 for none); marked: check mark on the right
     * for the current option; danger: red label, e.g. for «Удалить» (Delete).
     */
    MenuSheet item(String label, String value, int swatch, boolean marked, boolean danger) {
        final int index = rows.size();
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(u(44));
        row.setPadding(u(16), u(6), u(16), u(6));
        row.setFocusable(true);
        row.setClickable(true);
        row.setSoundEffectsEnabled(false);
        if (android.os.Build.VERSION.SDK_INT >= 26) row.setDefaultFocusHighlightEnabled(false);
        View marker = new View(a);
        marker.setBackgroundColor(danger ? DANGER : accent);
        marker.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams markerSize = new LinearLayout.LayoutParams(u(3), u(26));
        markerSize.rightMargin = u(14);
        row.addView(marker, markerSize);

        if (swatch != 0) {
            View dot = new View(a);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(swatch | 0xFF000000);
            d.setStroke(Math.max(1, u(1.2f)), 0x33FFFFFF);
            dot.setBackground(d);
            dot.setDuplicateParentStateEnabled(true);
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(u(13), u(13));
            dp.rightMargin = u(12);
            row.addView(dot, dp);
        }

        TextView name = text(18, null);
        name.setText(label);
        name.setTextColor(states(danger ? DANGER : TEXT, danger ? DANGER : 0xFF99A5BD));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, value == null ? new LinearLayout.LayoutParams(0, WRAP, 1f)
                : new LinearLayout.LayoutParams(WRAP, WRAP));

        if (value != null) {
            TextView v = text(15, null);
            v.setText(value);
            v.setTextColor(states(0xFFD3DFF5, DIM));
            v.setSingleLine(true);
            v.setEllipsize(TextUtils.TruncateAt.END);
            v.setGravity(Gravity.END);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            vp.leftMargin = u(18);
            row.addView(v, vp);
        }

        if (marked) {
            TextView mark = text(16, null);
            mark.setText("✓");
            mark.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            mark.setTextColor(states(TEXT, accent));
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(WRAP, WRAP);
            mp.leftMargin = u(14);
            row.addView(mark, mp);
        }

        row.setOnFocusChangeListener((v, has) -> {
            marker.setVisibility(has ? View.VISIBLE : View.INVISIBLE);
            // The first row gets focus automatically on open; that's not a remote key press.
            if (has && SystemClock.uptimeMillis() - opened > 250) sounds.play(Synth.MOVE);
        });
        row.setOnClickListener(v -> {
            dialog.dismiss();
            if (pick != null) pick.on(index);
        });
        rows.add(row);
        list.addView(row, new LinearLayout.LayoutParams(MATCH, WRAP));
        return this;
    }

    /** Non-selectable info row: "Model: value". */
    MenuSheet line(String text) {
        int cut = text.indexOf(": ");
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(u(16), u(5), u(16), u(5));
        TextView name = text(14.5f, LINE_DIM);
        name.setText(cut < 0 ? text : text.substring(0, cut));
        row.addView(name, new LinearLayout.LayoutParams(WRAP, WRAP));
        if (cut >= 0) {
            TextView v = text(14.5f, TEXT);
            v.setText(text.substring(cut + 2));
            v.setGravity(Gravity.END);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            vp.leftMargin = u(24);
            row.addView(v, vp);
        }
        list.addView(row, new LinearLayout.LayoutParams(MATCH, WRAP));
        return this;
    }

    MenuSheet button(String label) {
        return item(label, null, 0, false, false);
    }

    /** Spacing before the button at the bottom of an info sheet. */
    MenuSheet gap() {
        list.addView(new View(a), new LinearLayout.LayoutParams(MATCH, u(10)));
        return this;
    }

    void show() {
        Point screen = new Point();
        a.getWindowManager().getDefaultDisplay().getRealSize(screen);
        final int panelW = Math.min(u(width), screen.x - u(80));

        // Top and bottom padding gives the panel room to "float up" on appearance without clipping.
        FrameLayout root = new FrameLayout(a);
        root.setPadding(0, u(18), 0, u(18));
        root.setClipChildren(false);

        final LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(u(4), u(20), u(4), u(8));

        root.addView(panel, new FrameLayout.LayoutParams(MATCH, WRAP));

        if (title != null) {
            TextView t = text(30, TEXT);
            t.setTypeface(console);
            t.setText(title);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setPadding(u(30), 0, u(30), u(note == null ? 14 : 6));
            panel.addView(t, new LinearLayout.LayoutParams(MATCH, WRAP));
        }
        if (note != null) {
            TextView n = text(13.5f, DIM);
            n.setText(note);
            n.setLineSpacing(u(3), 1f);
            n.setPadding(u(30), 0, u(30), u(14));
            panel.addView(n, new LinearLayout.LayoutParams(MATCH, WRAP));
        }

        panel.measure(View.MeasureSpec.makeMeasureSpec(panelW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int maxListH = Math.max(u(44), screen.y - u(64) - panel.getMeasuredHeight());
        ScrollView scroll = new ScrollView(a) {
            @Override
            protected void onMeasure(int w, int h) {
                int limit = MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED
                        ? maxListH : Math.min(maxListH, MeasureSpec.getSize(h));
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        // The ScrollView itself must not be focusable, or focus lands on it instead of a row.
        scroll.setFocusable(false);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setPadding(u(14), u(4), u(14), u(4));
        scroll.addView(list, new FrameLayout.LayoutParams(MATCH, WRAP));
        panel.addView(scroll, new LinearLayout.LayoutParams(MATCH, WRAP));

        // Up from the first row or down from the last: a soft "thud" instead of silence.
        for (int i = 0; i < rows.size(); i++) {
            final boolean first = i == 0, last = i == rows.size() - 1;
            rows.get(i).setOnKeyListener((v, code, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                if ((first && code == KeyEvent.KEYCODE_DPAD_UP) || (last && code == KeyEvent.KEYCODE_DPAD_DOWN)) {
                    sounds.play(Synth.EDGE);
                    return true;
                }
                return code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
            });
        }

        dialog.setContentView(root);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnCancelListener(d -> sounds.play(Synth.BACK));
        Window w = dialog.getWindow();
        if (w != null) {
            w.setLayout(panelW, WRAP);
            w.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            WindowManager.LayoutParams placement = w.getAttributes();
            placement.x = u(54);
            w.setAttributes(placement);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(1f);
            // The panel must not bring back the system bars.
            w.getDecorView().setSystemUiVisibility(a.getWindow().getDecorView().getSystemUiVisibility());
        }

        opened = SystemClock.uptimeMillis();
        try {
            dialog.show();
        } catch (Throwable ignored) {
            return; // home screen is already finishing
        }
        // Set focus once the window is on screen; before that the system gives it to whatever comes first.
        if (!rows.isEmpty()) rows.get(Math.max(0, Math.min(rows.size() - 1, initial))).requestFocus();

        final float rise = u(14);
        panel.setAlpha(0f);
        new Anim(panel) {
            @Override
            void step(float t) {
                float e = out(t);
                panel.setAlpha(e);
                panel.setTranslationY(rise * (1f - e));
                float s = 0.965f + 0.035f * e;
                panel.setScaleX(s);
                panel.setScaleY(s);
            }
        }.start(240f);
    }

    private static ColorStateList states(int focused, int normal) {
        return new ColorStateList(new int[][]{{android.R.attr.state_focused},
                {android.R.attr.state_pressed}, {}}, new int[]{focused, focused, normal});
    }

    private TextView text(float size, Integer color) {
        TextView t = new TextView(a);
        t.setTypeface(console);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * unit);
        if (color != null) t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setDuplicateParentStateEnabled(true);
        return t;
    }

    private int u(float v) {
        return Math.round(v * unit);
    }

}
