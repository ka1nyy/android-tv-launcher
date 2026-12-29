package com.hometv.shell;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.os.Build;
import android.text.TextUtils;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Which apps and TV inputs the home screen offers: launchable apps minus firmware junk, apps
 * pinned automatically the first time they appear, and HDMI/tuner inputs. Runs off the main thread.
 */
final class AppCatalog {

    private static final int ICON_COLOR = 0xFFFFFFFF;

    /** Added to the home screen automatically once they are installed. */
    private static final String[] WANTED = {
            "com.google.android.youtube.tv",   // YouTube for Android TV
            "com.google.android.youtube",      // regular YouTube
            "com.yandex.tv.ytplayer",          // YouTube bundled with the Yandex TV firmware
            "com.teamsmart.videomanager.tv",   // SmartTube: YouTube without Google services
            "com.liskovsoft.smarttubetv.beta",
            "org.smarttube.stable",
            "org.smarttube.beta",
            "com.phlox.tvwebbrowser",
            "com.android.chrome",
            "com.apple.android.music",
            "ru.kinopoisk.tv",                 // Kinopoisk for Android TV (the 2022 build in Yandex TV firmware no longer loads its feed)
            // AirPlay receivers for mirroring from iPhone and Mac, if one is installed.
            "com.ionitech.airscreen",
            "com.waxrain.airplaydmr",
            "com.softmedia.receiver",
            "com.hpplay.happyplay.aw",
            "com.xiaomi.mitv.smartshare",
    };

    /**
     * Never shown (based on a report from a CVTE MT5867 TV): Chinese games, factory services,
     * the stock launcher and browser, test utilities. They remain visible under
     * «Сервис» (Service) -> «Скрытые программы» (Hidden apps).
     */
    private static final String[] JUNK = {
            "com.lezai.", "com.qiang.",                 // Chinese games: 飞机大战, 恐龙快打, 魂斗罗2
            "com.mediatek.androidbox", "com.mediatek.bootvideo",
            "com.android.traceur",                      // System Tracing: a developer tool
            "com.cvte.tv.launcher.", "com.cvte.tv.pictorial", "com.cvte.tv.weather",
            "com.cvte.tv.steward", "com.cvte.tv.setting", "com.cvte.settings",
            "com.seraphic.openinet",                    // OPEN BROWSER: old built-in browser
            "com.stark.store", "com.stark.bytelloremoteserver",
            "com.hometv.door",                          // a separate Service entry already exists inside Settings
            // Harper / Yandex TV firmware: phone apps and internal screens.
            "com.android.calendar", "com.android.contacts", "com.android.deskclock",
            "ru.yandex.androidkeyboard.tv",             // keyboard settings, not an app
    };

    private static boolean junk(String pkg, CharSequence label) {
        for (String j : JUNK) if (pkg.equals(j) || (j.endsWith(".") && pkg.startsWith(j))) return true;
        // Fake YouTube: reuses its package name but just opens youtube.com in a browser.
        return "com.google.android.youtube.tv".equals(pkg) && label != null
                && "WebTube".equalsIgnoreCase(label.toString().trim());
    }

    /** YouTube clients, in order of preference for the «Плеер YouTube» (YouTube player) setting. */
    static final String[] VIDEO_APPS = {"com.google.android.youtube.tv", "org.smarttube.stable",
            "org.smarttube.beta", "com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta",
            "com.google.android.youtube", "com.yandex.tv.ytplayer"};

    /** All launchable apps: candidates for closing during memory cleanup. */
    private volatile List<String> launchable = new ArrayList<>();

    private final Context ctx;
    private final Prefs prefs;

    AppCatalog(Context ctx, Prefs prefs) {
        this.ctx = ctx;
        this.prefs = prefs;
    }

    /** Packages found by the last {@link #apps} call. */
    List<String> launchable() {
        return launchable;
    }

    /**
     * Apps launchable from the remote: TV versions first, then regular ones.
     * Icons are loaded only for home-screen tiles, or for all apps if all = true.
     */
    List<HomeItem> apps(boolean all) {
        PackageManager pm = ctx.getPackageManager();
        Map<String, ResolveInfo> found = new LinkedHashMap<>();
        Map<String, String> category = new HashMap<>();
        String[] cats = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
        for (String cat : cats) {
            try {
                for (ResolveInfo ri : pm.queryIntentActivities(
                        new Intent(Intent.ACTION_MAIN).addCategory(cat), 0)) {
                    ActivityInfo ai = ri.activityInfo;
                    if (ai == null || ai.packageName.equals(ctx.getPackageName())) continue;
                    if (found.containsKey(ai.packageName)) continue;
                    CharSequence label = null;
                    try {
                        label = ri.loadLabel(pm);
                    } catch (RuntimeException ignored) {
                    }
                    if (junk(ai.packageName, label)) continue;
                    found.put(ai.packageName, ri);
                    category.put(ai.packageName, cat);
                }
            } catch (Exception ignored) {
            }
        }

        launchable = new ArrayList<>(found.keySet());

        // Pin wanted apps to the home screen once, the first time we see them installed.
        // If the user later removes the tile, it won't come back by itself.
        List<String> favs;
        synchronized (prefs) {
            favs = prefs.favs();
            Set<String> seeded = prefs.seeded();
            boolean changed = false;
            boolean tvYouTube = found.containsKey("com.google.android.youtube.tv");
            for (String pkg : WANTED) {
                if (found.containsKey(pkg) && seeded.add(pkg)) {
                    if (!(tvYouTube && pkg.equals("com.google.android.youtube")) && !favs.contains(pkg)) favs.add(pkg);
                    changed = true;
                }
            }
            if (changed) {
                prefs.setFavs(favs);
                prefs.setSeeded(seeded);
            }
        }
        Set<String> hidden = prefs.hidden();

        List<HomeItem> out = new ArrayList<>();
        for (Map.Entry<String, ResolveInfo> e : found.entrySet()) {
            String pkg = e.getKey();
            boolean fav = favs.contains(pkg);
            if (!fav && (!all || hidden.contains(pkg))) continue;
            ResolveInfo ri = e.getValue();
            HomeItem it = new HomeItem();
            it.kind = HomeItem.APP;
            it.key = pkg;
            try {
                it.label = String.valueOf(ri.loadLabel(pm)).trim();
                // Yandex TV apps sometimes have internal labels like "tv-music-app".
                if (pkg.equals("com.yandex.tv.music")) it.label = ctx.getString(R.string.app_music);
                else if (pkg.equals("com.yandex.tv.ytplayer")) it.label = "YouTube";
                else if (pkg.startsWith("ru.kinopoisk.")) it.label = ctx.getString(R.string.app_kinopoisk);
                if (DotSwarmView.kindFor(pkg) == DotSwarmView.LETTER) it.icon = shrink(ri.loadIcon(pm));
            } catch (RuntimeException ignored) {}
            if (TextUtils.isEmpty(it.label)) it.label = pkg;
            it.intent = new Intent(Intent.ACTION_MAIN)
                    .addCategory(category.get(pkg))
                    .setClassName(pkg, ri.activityInfo.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            out.add(it);
        }
        final Collator collator = Collator.getInstance(Locale.getDefault());
        Collections.sort(out, (x, y) -> collator.compare(x.label, y.label));
        return out;
    }

    private Drawable shrink(Drawable icon) {
        if (icon == null) return null;
        Bitmap bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Rect original = new Rect(icon.getBounds());
        icon.setBounds(0, 0, 48, 48);
        icon.draw(new Canvas(bitmap));
        icon.setBounds(original);
        return new BitmapDrawable(ctx.getResources(), bitmap);
    }

    /** HDMI inputs and broadcast TV, if the firmware exposes them the standard Android TV way. */
    List<HomeItem> inputs() {
        List<HomeItem> out = new ArrayList<>();
        try {
            TvInputManager tim = (TvInputManager) ctx.getSystemService(Context.TV_INPUT_SERVICE);
            if (tim == null) return out;
            boolean tuner = false;
            for (TvInputInfo info : tim.getTvInputList()) {
                if (!info.isPassthroughInput()) {
                    tuner = true;
                    continue;
                }
                if (Build.VERSION.SDK_INT >= 24 && info.isHidden(ctx)) continue;
                CharSequence label = Build.VERSION.SDK_INT >= 24 ? info.loadCustomLabel(ctx) : null;
                if (TextUtils.isEmpty(label)) label = info.loadLabel(ctx);
                HomeItem it = new HomeItem();
                it.kind = HomeItem.INPUT;
                it.key = "input:" + info.getId();
                it.label = String.valueOf(label);
                it.icon = new Glyph(Glyph.SCREEN, ICON_COLOR);
                it.intent = new Intent(Intent.ACTION_VIEW,
                        TvContract.buildChannelUriForPassthroughInput(info.getId()))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                out.add(it);
            }
            if (tuner) {
                HomeItem it = new HomeItem();
                it.kind = HomeItem.INPUT;
                it.key = "input:tuner";
                it.label = ctx.getString(R.string.tv_channels);
                it.icon = new Glyph(Glyph.SCREEN, ICON_COLOR);
                it.intent = new Intent(Intent.ACTION_VIEW, TvContract.Channels.CONTENT_URI)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                out.add(0, it);
            }
        } catch (Throwable ignored) {
            // On firmwares without the standard TV input service the «Источники» (Sources) section is simply absent.
        }
        return out;
    }
}
