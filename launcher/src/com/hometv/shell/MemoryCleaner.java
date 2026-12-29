package com.hometv.shell;

import android.app.ActivityManager;
import android.content.Context;

import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Frees RAM on 1 GB TVs by killing background apps through ActivityManager. Only processes the
 * system already treats as background are affected, so music that is playing keeps playing.
 * Android 14 and later ignore these calls.
 */
final class MemoryCleaner {

    /** Below this much RAM the TV is considered low-end and pre-launch memory cleanup is enabled. */
    private static final long LOW_RAM_BYTES = 1600L * 1024 * 1024;

    private final Context ctx;
    private final ExecutorService io;

    MemoryCleaner(Context ctx, ExecutorService io) {
        this.ctx = ctx;
        this.io = io;
    }

    static boolean isLowRam(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return am.isLowRamDevice() || mi.totalMem < LOW_RAM_BYTES;
        } catch (Exception e) {
            return false;
        }
    }

    long freeBytes() {
        try {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            ((ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mi);
            return mi.availMem;
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * Kills background apps except the one about to launch. Only touches what the system
     * already considers background, so music that is playing keeps playing.
     */
    void freeBeforeLaunch(final List<String> all, final String keep) {
        io.execute(() -> {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            if (info.lowMemory) killBackground(all, keep);
        });
    }

    void killBackground(List<String> all, String keep) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            for (String pkg : all) {
                if (!pkg.equals(keep)) am.killBackgroundProcesses(pkg);
            }
        } catch (Exception ignored) {
        }
    }
}
