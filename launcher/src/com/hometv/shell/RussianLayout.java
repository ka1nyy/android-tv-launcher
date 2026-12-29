package com.hometv.shell;

import android.view.KeyEvent;

/**
 * Russian JCUKEN layout for a physical keyboard. The firmware has no layout settings for
 * hardware keyboards, so they type Latin only; in Russian mode the remote helper inserts
 * these characters into the focused field itself.
 */
final class RussianLayout {

    private static final String RU_LOWER = "фисвуапршолдьтщзйкыегмцчня"; // a…z
    private static final String RU_UPPER = "ФИСВУАПРШОЛДЬТЩЗЙКЫЕГМЦЧНЯ";

    private RussianLayout() {
    }

    /** The Russian character for a key, or null if the key has none (digits, function keys). */
    static String charFor(int keyCode, boolean upper, boolean shift) {
        if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) {
            return String.valueOf((upper ? RU_UPPER : RU_LOWER).charAt(keyCode - KeyEvent.KEYCODE_A));
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_LEFT_BRACKET: return upper ? "Х" : "х";
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return upper ? "Ъ" : "ъ";
            case KeyEvent.KEYCODE_SEMICOLON: return upper ? "Ж" : "ж";
            case KeyEvent.KEYCODE_APOSTROPHE: return upper ? "Э" : "э";
            case KeyEvent.KEYCODE_COMMA: return upper ? "Б" : "б";
            case KeyEvent.KEYCODE_PERIOD: return upper ? "Ю" : "ю";
            case KeyEvent.KEYCODE_GRAVE: return upper ? "Ё" : "ё";
            case KeyEvent.KEYCODE_SLASH: return shift ? "," : ".";
            default: return null;
        }
    }
}
