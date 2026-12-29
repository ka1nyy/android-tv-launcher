package com.hometv.shell;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Short log of important events (sleep, remote, Bluetooth, Wi-Fi, AirPlay) in a file that survives
 * reboots: the TV's logcat buffer is small and empty after a restart, and power-on failures
 * typically end in a restart.
 *
 * File: /sdcard/Android/data/com.hometv.shell/files/events.log, at most 2 x 64 KB.
 */
final class EventLog {

    private static final long MAX = 64 * 1024;
    private static File file;
    private static final SimpleDateFormat TIME = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT);

    static void init(Context c) {
        if (file != null) return;
        File dir = c.getExternalFilesDir(null);
        if (dir == null) dir = c.getFilesDir();
        file = new File(dir, "events.log");
    }

    static synchronized void add(String tag, String text) {
        Log.i("HomeTV-" + tag, text);
        File f = file;
        if (f == null) return;
        try {
            if (f.length() > MAX) {
                File old = new File(f.getParentFile(), "events.old.log");
                old.delete();
                f.renameTo(old);
            }
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write((TIME.format(new Date()) + "  " + tag + ": " + text + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            Log.w("HomeTV-Journal", "events.log not written: " + e);
        }
    }
}
