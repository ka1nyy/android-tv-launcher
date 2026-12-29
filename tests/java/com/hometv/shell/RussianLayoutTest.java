package com.hometv.shell;

import android.view.KeyEvent;

/** The JCUKEN table the remote helper types with on a physical keyboard. */
public final class RussianLayoutTest {

    public static void main(String[] args) {
        String row = "";
        for (int code : new int[] {KeyEvent.KEYCODE_Q, KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_R,
                KeyEvent.KEYCODE_T, KeyEvent.KEYCODE_Y, KeyEvent.KEYCODE_LEFT_BRACKET, KeyEvent.KEYCODE_RIGHT_BRACKET}) {
            row += RussianLayout.charFor(code, false, false);
        }
        check(row.equals("йцукенхъ"), "top row: " + row);
        check("Ф".equals(RussianLayout.charFor(KeyEvent.KEYCODE_A, true, true)), "upper case");
        check("ё".equals(RussianLayout.charFor(KeyEvent.KEYCODE_GRAVE, false, false)), "ё on the grave key");
        check(".".equals(RussianLayout.charFor(KeyEvent.KEYCODE_SLASH, false, false)), "slash is a full stop");
        check(",".equals(RussianLayout.charFor(KeyEvent.KEYCODE_SLASH, true, true)), "shift+slash is a comma");
        // Caps Lock makes letters upper case but does not shift punctuation.
        check(".".equals(RussianLayout.charFor(KeyEvent.KEYCODE_SLASH, true, false)), "caps lock on slash");
        check(RussianLayout.charFor(KeyEvent.KEYCODE_1, false, false) == null, "digits pass through");
        System.out.println("Russian layout: ok");
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
