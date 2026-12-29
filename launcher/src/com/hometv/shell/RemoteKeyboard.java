package com.hometv.shell;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.inputmethodservice.InputMethodService;
import android.os.SystemClock;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/**
 * Custom on-screen keyboard (IME) for the remote.
 *
 * Yandex Keyboard doesn't understand this remote's OK key (it sends KEYCODE_NUMPAD_ENTER) and
 * doesn't expose which key is focused, so typing with the remote is impossible. This one is built
 * for the remote: arrows move between keys, OK types, BACK hides the keyboard. Russian, English,
 * digits. With a hardware keyboard, Ctrl+Space or Alt+Shift switches language; Russian uses JCUKEN.
 */
public class RemoteKeyboard extends InputMethodService {

    // Special keys.
    private static final String DEL = "⌫", SHIFT = "⇧", LANG = "lang", NUM = "?123", ABC = "abc",
            SPACE = "space", LEFT = "◀", RIGHT = "▶", ENTER = "enter";

    private static final String[][] RU = {
            {"й", "ц", "у", "к", "е", "н", "г", "ш", "щ", "з", "х", "ъ"},
            {"ф", "ы", "в", "а", "п", "р", "о", "л", "д", "ж", "э", DEL},
            {SHIFT, "я", "ч", "с", "м", "и", "т", "ь", "б", "ю", ".", ","},
            {NUM, LANG, SPACE, LEFT, RIGHT, ENTER},
    };
    private static final String[][] EN = {
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "-", "/"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l", "@", ":", DEL},
            {SHIFT, "z", "x", "c", "v", "b", "n", "m", ".com", "_", ".", ","},
            {NUM, LANG, SPACE, LEFT, RIGHT, ENTER},
    };
    private static final String[][] SYM = {
            {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "/"},
            {"@", "#", "₸", "%", "&", "+", "=", "(", ")", "*", "\"", DEL},
            {"!", "?", "'", ":", ";", "_", "~", "«", "»", "№", ".", ","},
            {ABC, LANG, SPACE, LEFT, RIGHT, ENTER},
    };
    /** Width of special keys, in regular-key units. */
    private static float span(String k) {
        switch (k) {
            case SPACE: return 4.6f;
            case ENTER: return 2.4f;
            case NUM: case ABC: case LANG: return 1.5f;
            default: return 1f;
        }
    }

    private static final String RU_LOWER = "фисвуапршолдьтщзйкыегмцчня"; // a..z mapped to JCUKEN

    private SharedPreferences prefs;
    private boolean ru, symbols, shift;
    private boolean hardRu; // hardware keyboard language
    private Board board;

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("keys", MODE_PRIVATE);
        ru = prefs.getBoolean("ru", "ru".equals(java.util.Locale.getDefault().getLanguage()));
        hardRu = prefs.getBoolean("hard_ru", false);
    }

    @Override
    public View onCreateInputView() {
        board = new Board(this);
        return board;
    }

    /** Always show: the system treats the remote as a hardware keyboard and would otherwise hide us. */
    @Override
    public boolean onEvaluateInputViewShown() {
        super.onEvaluateInputViewShown();
        return true;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        int cls = info.inputType & InputType.TYPE_MASK_CLASS;
        symbols = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE;
        int var = info.inputType & InputType.TYPE_MASK_VARIATION;
        boolean web = cls == InputType.TYPE_CLASS_TEXT && (var == InputType.TYPE_TEXT_VARIATION_URI
                || var == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || var == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS);
        if (web && !restarting) ru = false; // URL field: start in Latin
        shift = false;
        if (board != null) {
            board.reset(restarting);
            board.invalidate();
        }
    }

    private String[][] rows() {
        return symbols ? SYM : ru ? RU : EN;
    }

    // remote and keyboard keys
    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (!isInputViewShown() || board == null) return hardKey(code, e) || super.onKeyDown(code, e);
        if (fromKeyboard(e)) {
            // A hardware keyboard types by itself; we only remap letters to Russian.
            // The on-screen keyboard is then useless and covers half the screen, so hide it.
            if (!KeyEvent.isModifierKey(code)) requestHideSelf(0);
            if (hardKey(code, e)) return true;
            return super.onKeyDown(code, e);
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: board.move(0, -1); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: board.move(0, 1); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: board.move(-1, 0); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: board.move(1, 0); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                String k = board.current();
                if (e.getRepeatCount() == 0 || DEL.equals(k) || LEFT.equals(k) || RIGHT.equals(k)) press(k);
                board.pressed();
                return true;
            case KeyEvent.KEYCODE_DEL:
                key(KeyEvent.KEYCODE_DEL);
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                if (e.getRepeatCount() == 0) requestHideSelf(0);
                return true;
            default:
                return super.onKeyDown(code, e);
        }
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (isInputViewShown() && board != null && !fromKeyboard(e)) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER: case KeyEvent.KEYCODE_DEL:
                case KeyEvent.KEYCODE_BACK: case KeyEvent.KEYCODE_ESCAPE:
                    return true;
            }
        }
        return super.onKeyUp(code, e);
    }

    /** Key event from a hardware keyboard (letters), not from the remote. */
    private static boolean fromKeyboard(KeyEvent e) {
        android.view.InputDevice d = e.getDevice();
        if (d == null || d.isVirtual()) return false;
        String n = d.getName();
        if (n != null && n.startsWith("KY-BL")) return false;
        if (d.getVendorId() == 0x005d) return false;
        return d.getKeyboardType() == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC;
    }

    /** Russian layout for hardware keyboards. */
    private boolean hardKey(int code, KeyEvent e) {
        if (!fromKeyboard(e)) return false;
        // On "Mac" keyboards and some Acer ones, the key next to Space arrives as
        // Win/Cmd (META) rather than Alt, so any Shift combo with Alt, Cmd/Win or Ctrl switches language.
        boolean shiftKey = code == KeyEvent.KEYCODE_SHIFT_LEFT || code == KeyEvent.KEYCODE_SHIFT_RIGHT;
        boolean modKey = code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_ALT_RIGHT
                || code == KeyEvent.KEYCODE_META_LEFT || code == KeyEvent.KEYCODE_META_RIGHT
                || code == KeyEvent.KEYCODE_CTRL_LEFT || code == KeyEvent.KEYCODE_CTRL_RIGHT;
        boolean toggle = (code == KeyEvent.KEYCODE_SPACE && (e.isCtrlPressed() || e.isMetaPressed()))
                || (shiftKey && (e.isAltPressed() || e.isMetaPressed() || e.isCtrlPressed()))
                || (modKey && e.isShiftPressed())
                || code == KeyEvent.KEYCODE_LANGUAGE_SWITCH;
        if (toggle) {
            if (e.getRepeatCount() == 0) {
                hardRu = !hardRu;
                ru = hardRu;
                symbols = false;
                prefs.edit().putBoolean("hard_ru", hardRu).putBoolean("ru", ru).apply();
                if (board != null && isInputViewShown()) {
                    board.reset(false);
                    board.flash(hardRu ? "Русский" : "English");
                } else {
                    if (board != null) board.reset(false);
                    android.widget.Toast.makeText(this, hardRu ? "Русский" : "English",
                            android.widget.Toast.LENGTH_SHORT).show();
                }
            }
            return true;
        }
        if (!hardRu || e.isCtrlPressed() || e.isAltPressed() || e.isMetaPressed()) return false;
        boolean upper = e.isShiftPressed() ^ e.isCapsLockOn();
        String ch = null;
        if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) {
            ch = String.valueOf(RU_LOWER.charAt(code - KeyEvent.KEYCODE_A));
        } else {
            switch (code) {
                case KeyEvent.KEYCODE_LEFT_BRACKET: ch = "х"; break;
                case KeyEvent.KEYCODE_RIGHT_BRACKET: ch = "ъ"; break;
                case KeyEvent.KEYCODE_SEMICOLON: ch = "ж"; break;
                case KeyEvent.KEYCODE_APOSTROPHE: ch = "э"; break;
                case KeyEvent.KEYCODE_COMMA: ch = "б"; break;
                case KeyEvent.KEYCODE_PERIOD: ch = "ю"; break;
                case KeyEvent.KEYCODE_GRAVE: ch = "ё"; break;
                case KeyEvent.KEYCODE_SLASH: ch = e.isShiftPressed() ? "," : "."; break;
                default: return false;
            }
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return false;
        ic.commitText(upper ? ch.toUpperCase(new java.util.Locale("ru")) : ch, 1);
        return true;
    }

    private void press(String k) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        switch (k) {
            case DEL: key(KeyEvent.KEYCODE_DEL); break;
            case LEFT: key(KeyEvent.KEYCODE_DPAD_LEFT); break;
            case RIGHT: key(KeyEvent.KEYCODE_DPAD_RIGHT); break;
            case SPACE: ic.commitText(" ", 1); break;
            case SHIFT:
                shift = !shift;
                board.invalidate();
                break;
            case NUM:
                symbols = true;
                board.reset(false);
                break;
            case ABC:
                symbols = false;
                board.reset(false);
                break;
            case LANG:
                ru = !ru;
                symbols = false;
                prefs.edit().putBoolean("ru", ru).apply();
                board.reset(false);
                break;
            case ENTER:
                enter(ic);
                break;
            default:
                String text = shift ? k.toUpperCase(new java.util.Locale(ru ? "ru" : "en")) : k;
                ic.commitText(text, 1);
                if (shift) {
                    shift = false;
                    board.invalidate();
                }
                break;
        }
    }

    private void enter(InputConnection ic) {
        EditorInfo info = getCurrentInputEditorInfo();
        int action = info == null ? EditorInfo.IME_ACTION_NONE : info.imeOptions & EditorInfo.IME_MASK_ACTION;
        boolean multi = info != null && (info.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        if (!multi && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
                && (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0) {
            ic.performEditorAction(action);
        } else {
            key(KeyEvent.KEYCODE_ENTER);
        }
    }

    private String enterLabel() {
        EditorInfo info = getCurrentInputEditorInfo();
        int action = info == null ? 0 : info.imeOptions & EditorInfo.IME_MASK_ACTION;
        switch (action) {
            case EditorInfo.IME_ACTION_SEARCH: return getString(R.string.key_search);
            case EditorInfo.IME_ACTION_GO: return getString(R.string.key_go);
            case EditorInfo.IME_ACTION_SEND: return getString(R.string.key_send);
            case EditorInfo.IME_ACTION_NEXT: return getString(R.string.key_next);
            case EditorInfo.IME_ACTION_DONE: return getString(R.string.key_done);
            default: return getString(R.string.key_enter);
        }
    }

    private void key(int code) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        long t = SystemClock.uptimeMillis();
        ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
        ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
    }

    // appearance
    private final class Board extends View {
        private final Paint panel = new Paint();
        private final Paint keyBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint line = new Paint();
        private final RectF r = new RectF();
        private int row = 1, col = 4;
        private float wantX = -1;
        private long pressAt, flashAt;
        private String flashText;
        private final int screenH;

        Board(Context c) {
            super(c);
            screenH = c.getResources().getDisplayMetrics().heightPixels;
            panel.setColor(0xF20E1016);
            line.setColor(0x1FFFFFFF);
            label.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            label.setTextAlign(Paint.Align.CENTER);
            hint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            hint.setColor(0x8CE2E9FF);
        }

        @Override
        protected void onMeasure(int ws, int hs) {
            setMeasuredDimension(MeasureSpec.getSize(ws), Math.round(screenH * 0.40f));
        }

        void reset(boolean keep) {
            String[][] l = rows();
            if (!keep) {
                row = Math.min(row, l.length - 1);
                col = Math.min(col, l[row].length - 1);
            } else if (row >= l.length || col >= l[row].length) {
                row = 1;
                col = 4;
            }
            wantX = -1;
            invalidate();
        }

        String current() {
            String[][] l = rows();
            row = Math.min(row, l.length - 1);
            col = Math.min(col, l[row].length - 1);
            return l[row][col];
        }

        void pressed() {
            pressAt = SystemClock.uptimeMillis();
            invalidate();
        }

        void flash(String text) {
            flashText = text;
            flashAt = SystemClock.uptimeMillis();
            invalidate();
        }

        /** Arrows: left/right wrap within the row; up/down go to the horizontally nearest key. */
        void move(int dx, int dy) {
            String[][] l = rows();
            if (dx != 0) {
                col = (col + dx + l[row].length) % l[row].length;
                wantX = -1;
            } else {
                float x = wantX >= 0 ? wantX : centerX(l, row, col);
                wantX = x;
                int next = row + dy; // up/down don't wrap: no jumping from the top row to the bottom
                if (next < 0 || next >= l.length) return;
                row = next;
                col = nearest(l, row, x);
            }
            invalidate();
        }

        private float unitW(String[][] l, int ri, float avail) {
            float units = 0;
            for (String k : l[ri]) units += span(k);
            return avail / units;
        }

        private float centerX(String[][] l, int ri, int ci) {
            float pad = getWidth() * 0.06f, avail = getWidth() - 2 * pad, u = unitW(l, ri, avail), x = pad;
            for (int i = 0; i < ci; i++) x += span(l[ri][i]) * u;
            return x + span(l[ri][ci]) * u / 2f;
        }

        private int nearest(String[][] l, int ri, float x) {
            int best = 0;
            float bd = Float.MAX_VALUE;
            for (int i = 0; i < l[ri].length; i++) {
                float d = Math.abs(centerX(l, ri, i) - x);
                if (d < bd) {
                    bd = d;
                    best = i;
                }
            }
            return best;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            c.drawRect(0, 0, w, h, panel);
            c.drawRect(0, 0, w, Math.max(1, h * 0.004f), line);

            String[][] l = rows();
            float pad = w * 0.06f, avail = w - 2 * pad;
            float top = h * 0.13f, gap = h * 0.025f;
            float rowH = (h * 0.95f - top - gap * (l.length - 1)) / l.length;
            float radius = rowH * 0.18f;
            long now = SystemClock.uptimeMillis();

            // Top line: language and hint.
            hint.setTextSize(h * 0.045f);
            hint.setTextAlign(Paint.Align.LEFT);
            String lang = symbols ? getString(R.string.key_symbols) : ru ? "Русский" : "English";
            hint.setColor(0xFFE2E9FF);
            c.drawText(lang, pad, h * 0.085f, hint);
            hint.setColor(0x8CE2E9FF);
            hint.setTextAlign(Paint.Align.RIGHT);
            c.drawText(getString(R.string.keyboard_hint), w - pad, h * 0.085f, hint);

            for (int ri = 0; ri < l.length; ri++) {
                float u = unitW(l, ri, avail), x = pad, y = top + ri * (rowH + gap);
                for (int ci = 0; ci < l[ri].length; ci++) {
                    String k = l[ri][ci];
                    float kw = span(k) * u;
                    boolean sel = ri == row && ci == col;
                    float inset = kw * 0.06f;
                    r.set(x + inset, y, x + kw - inset, y + rowH);
                    if (sel) {
                        float press = Math.max(0f, 1f - (now - pressAt) / 160f);
                        float grow = rowH * (0.06f - 0.08f * press);
                        r.inset(-grow, -grow);
                        keyBg.setColor(0xFFF2F4FA);
                        if (press > 0) postInvalidateOnAnimation();
                    } else {
                        boolean special = k.length() > 1 || DEL.equals(k) || SHIFT.equals(k) || LEFT.equals(k) || RIGHT.equals(k);
                        keyBg.setColor(special ? 0xFF1B1E27 : 0xFF242833);
                        if (SHIFT.equals(k) && shift) keyBg.setColor(0xFF3A4A78);
                    }
                    c.drawRoundRect(r, radius, radius, keyBg);
                    String text = caption(k);
                    label.setColor(sel ? 0xFF0C0E14 : 0xF2FFFFFF);
                    label.setTextSize(text.length() > 2 ? rowH * 0.32f : rowH * 0.46f);
                    c.drawText(text, r.centerX(), r.centerY() + label.getTextSize() * 0.36f, label);
                    x += kw;
                }
            }

            if (flashText != null) {
                long age = now - flashAt;
                if (age > 1200) {
                    flashText = null;
                } else {
                    hint.setTextAlign(Paint.Align.CENTER);
                    hint.setColor(0xFF91B7FF);
                    c.drawText(flashText, w / 2f, h * 0.085f, hint);
                    postInvalidateDelayed(100);
                }
            }
        }

        private String caption(String k) {
            switch (k) {
                case SPACE: return getString(R.string.key_space);
                case LANG: return ru ? "EN" : "RU";
                case ENTER: return enterLabel();
                case NUM: return "?123";
                case ABC: return ru ? "АБВ" : "ABC";
                default:
                    return shift && k.length() == 1 ? k.toUpperCase(new java.util.Locale(ru ? "ru" : "en")) : k;
            }
        }
    }
}
