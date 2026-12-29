package com.hometv.shell;

import android.content.Intent;
import android.graphics.drawable.Drawable;

/** One row of the home screen: an app, a TV input (HDMI or tuner) or a launcher action. */
final class HomeItem {
    static final int APP = 0, INPUT = 1, SYSTEM = 2;

    int kind;
    String key;
    String label;
    Drawable icon;
    Intent intent;
    Runnable action;
}
