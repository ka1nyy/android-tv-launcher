package com.hometv.shell;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * «Сервис» (Service) screen: a back door for a TV you can't connect to from a computer.
 *
 * Shows what the TV is (board, firmware, network address) and opens Android screens the stock
 * menu hides: full Settings, "About", "Developer options". It changes nothing in the system
 * itself: it only reads and launches other apps' screens.
 *
 * Built both into the launcher and as a small standalone app (dist/tv-service.apk, built with
 * python3 build.py service), so it can be sideloaded from a USB stick first with no risk.
 */
public final class DiagnosticsActivity extends Activity {

    private static final int INK = 0xFFE2E9FF;
    private static final int DIM = 0x8CE2E9FF;
    private static final int NOTE = 0x6BE2E9FF;
    private static final int MINT = 0xFF50ECBA;
    private static final int WARN = 0xFFFF8A3C;
    private static final int ASK_HOME = 7;
    /** Port on which the Service screen serves its report to a computer on the LAN (standalone build only). */

    /** One list row. act == null: info only; text == null: section header. */
    private static final class Row {
        final String text, note;
        final Runnable act;

        Row(String text, String note, Runnable act) {
            this.text = text;
            this.note = note;
            this.act = act;
        }
    }

    private static final class Page {
        final String title;
        final List<Row> rows = new ArrayList<>();
        int at = -1;

        Page(String title) {
            this.title = title;
        }

        void head(String name) {
            rows.add(new Row(null, name, null));
        }

        void info(String name, String value) {
            if (value == null || value.trim().isEmpty()) return;
            rows.add(new Row(name + ":  " + value.trim(), null, null));
        }

        void go(String text, String note, Runnable act) {
            rows.add(new Row(text, note, act));
        }
    }

    private final List<Page> stack = new ArrayList<>();
    private final Paint bar = new Paint();
    private Typeface console;
    private float u = 1f;
    private TextView title, status;
    private LinearLayout list;
    private ScrollView scroll;
    private boolean alive;
    private DeviceInfo device;
    private ReportServer server;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        alive = true;
        device = new DeviceInfo(this);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        u = Math.max(.6f, Math.min(dm.widthPixels / 960f, dm.heightPixels / 540f));
        try {
            console = Typeface.createFromAsset(getAssets(), "console.ttf");
        } catch (Exception e) {
            console = Typeface.MONOSPACE;
        }
        bar.setColor(MINT);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF06070B);
        int side = px(56), edge = px(30);

        title = label(13, DIM);
        title.setLetterSpacing(.08f);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tp.setMargins(side, edge, side, 0);
        root.addView(title, tp);

        status = label(13, DIM);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        sp.setMargins(side, 0, side, edge);
        root.addView(status, sp);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, px(6), 0, px(40));
        scroll.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.setMargins(side - px(18), edge + px(34), side, edge + px(30));
        root.addView(scroll, lp);

        setContentView(root);
        say(null, false);
        serve();
        push(home());
    }

    @Override
    protected void onDestroy() {
        alive = false;
        if (server != null) server.close();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (stack.size() > 1) {
            stack.remove(stack.size() - 1);
            say(null, false);
            render();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != ASK_HOME) return;
        if (result == RESULT_OK) say(getString(R.string.diag_home_set), false);
        else say(getString(R.string.diag_home_unchanged), true);
    }

    /** Whether any of these screens exists on this TV; empty buttons are hidden. */
    private boolean exists(Intent... tries) {
        for (Intent it : tries) {
            try {
                if (it != null && getPackageManager().resolveActivity(it, 0) != null) return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    private void maybe(Page p, String text, String note, final String what, final Intent... tries) {
        if (!exists(tries)) return;
        p.go(text, note, () -> open(what, tries));
    }

    private Page home() {
        Page p = new Page(getString(R.string.diag_title));
        if (server != null) {
            p.head(getString(R.string.diag_link_open));
            p.rows.add(new Row(getString(R.string.diag_address, DeviceInfo.addresses(this).replaceAll(" \\(.*?\\)", ""), ReportServer.PORT),
                    getString(R.string.diag_link_note), null));
        }
        fixes(p);
        p.head(getString(R.string.diag_factory));
        p.go(getString(R.string.diag_factory_open), getString(R.string.diag_factory_note),
                this::factoryMenu);
        p.head(getString(R.string.diag_manual));
        p.go(getString(R.string.diag_what_tv), getString(R.string.diag_what_tv_note),
                () -> load(getString(R.string.diag_reading), this::about));
        if (hasHome()) {
            p.go(getString(R.string.diag_make_home), getString(R.string.diag_make_home_note),
                    this::becomeHome);
        }
        // Only the real Android "About" screen with the "Build number" row; the stock CVTE one lacks it.
        maybe(p, getString(R.string.about_device), getString(R.string.diag_about_note), getString(R.string.about_device),
                        exact("com.android.tv.settings", ".about.AboutActivity"),
                        exact("com.android.settings", ".Settings$MyDeviceInfoActivity"),
                        exact("com.android.settings", ".Settings$DeviceInfoSettingsActivity"));
        maybe(p, getString(R.string.diag_developer), getString(R.string.diag_developer_note), getString(R.string.diag_developer),
                        new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                        exact("com.android.tv.settings", ".system.development.DevelopmentActivity"),
                        exact("com.android.settings", ".Settings$DevelopmentSettingsDashboardActivity"),
                        exact("com.android.settings", ".Settings$DevelopmentSettingsActivity"),
                        exact("com.android.settings", ".DevelopmentSettings"));
        maybe(p, getString(R.string.diag_android_settings), getString(R.string.diag_android_settings_note), getString(R.string.diag_android_settings_what),
                        exact("com.android.tv.settings", ".MainSettings"),
                        exact("com.android.settings", ".Settings"),
                        new Intent(Settings.ACTION_SETTINGS));
        maybe(p, getString(R.string.diag_apps), getString(R.string.diag_apps_note), getString(R.string.diag_apps_what),
                        new Intent(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS),
                        new Intent(Settings.ACTION_APPLICATION_SETTINGS),
                        exact("com.android.tv.settings", ".device.apps.AppsActivity"));
        maybe(p, getString(R.string.diag_accessibility), getString(R.string.diag_accessibility_note), getString(R.string.diag_accessibility_what),
                        new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                        exact("com.cvte.settings", ".Settings$AccessibilitySettings"),
                        exact("com.android.tv.settings", ".accessibility.AccessibilityActivity"));
        maybe(p, getString(R.string.diag_languages), getString(R.string.diag_languages_note), getString(R.string.diag_languages_what),
                        exact("com.cvte.settings", ".InputMethodLanguageActivity"),
                        new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
                        exact("com.android.inputmethod.latin", ".settings.SettingsActivity"));
        maybe(p, getString(R.string.diag_picture), getString(R.string.diag_picture_note), getString(R.string.diag_picture_what),
                        exact("com.cvte.tv.setting", ".TvSettingActivity"));
        maybe(p, getString(R.string.diag_unknown_sources), getString(R.string.diag_unknown_sources_note), getString(R.string.diag_unknown_sources_what),
                        Build.VERSION.SDK_INT >= 26
                                ? new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) : null,
                        new Intent(Settings.ACTION_SECURITY_SETTINGS));
        p.go(getString(R.string.diag_hidden), getString(R.string.diag_hidden_note),
                () -> load(getString(R.string.diag_reading_apps), this::packages));
        return p;
    }

    private static final String YOUTUBE = "com.google.android.youtube.tv";
    private static final String TV_BRO = "com.phlox.tvwebbrowser";
    private static final String LATIN = "com.android.inputmethod.latin";

    /** Buttons in order: remove fake YouTube, install the real one, browser, Russian keyboard. */
    private void fixes(Page p) {
        p.head(getString(R.string.diag_fix));
        if (fakeYouTube()) {
            p.go(getString(R.string.diag_fake_youtube), getString(R.string.diag_fake_youtube_note),
                    () -> open(getString(R.string.diag_fake_youtube_what),
                            new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + YOUTUBE))));
        } else if (installed(YOUTUBE)) {
            p.go(getString(R.string.diag_real_youtube), getString(R.string.diag_real_youtube_note),
                    () -> open("YouTube", getPackageManager().getLaunchIntentForPackage(YOUTUBE),
                            leanback(YOUTUBE)));
        } else {
            p.go(getString(R.string.diag_get_youtube), getString(R.string.diag_play_note),
                    () -> open(getString(R.string.diag_play), market(YOUTUBE), marketAny(YOUTUBE)));
        }
        if (installed(TV_BRO)) {
            p.go(getString(R.string.diag_open_bro), getString(R.string.diag_open_bro_note),
                    () -> open("TV Bro", getPackageManager().getLaunchIntentForPackage(TV_BRO), leanback(TV_BRO)));
        } else {
            p.go(getString(R.string.diag_get_bro), getString(R.string.diag_play_note),
                    () -> open(getString(R.string.diag_play), market(TV_BRO), marketAny(TV_BRO)));
        }
        maybe(p, getString(R.string.diag_add_russian), getString(R.string.diag_add_russian_note), getString(R.string.diag_languages_what),
                new Intent(Settings.ACTION_INPUT_METHOD_SUBTYPE_SETTINGS)
                        .putExtra(Settings.EXTRA_INPUT_METHOD_ID, LATIN + "/.LatinIME"),
                exact(LATIN, ".settings.SettingsActivity"));
        p.go(getString(R.string.diag_switch_keyboard), getString(R.string.diag_switch_keyboard_note),
                this::pickKeyboard);
    }

    /** Tries to open the CVTE factory menu through its service, using several different commands. */
    private void factoryMenu() {
        String pkg = "com.cvte.fac.menu";
        String svc = "com.cvte.fac.menu.app.TvMenuWindowManagerService";
        String[] cmds = {
                "com.cvte.fac.menu.commmand.factory_menu",
                "com.cvte.fac.menu.commmand.sw_info",
        };
        for (String cmd : cmds) {
            try {
                Intent it = new Intent();
                it.setComponent(new ComponentName(pkg, svc));
                it.putExtra("com.cvte.fac.menu.commmand", cmd);
                if (startService(it) != null) {
                    say(getString(R.string.diag_factory_sent, shortName(cmd)), false);
                    return;
                }
            } catch (SecurityException e) {
                say(getString(R.string.diag_factory_signature), true);
                return;
            } catch (Exception ignored) {
            }
        }
        // Fallback: maybe it is exported as an activity or a broadcast.
        try {
            sendBroadcast(new Intent("com.cvte.intent.action.TVFAC_OPEN"));
            say(getString(R.string.diag_factory_requested), false);
        } catch (Exception e) {
            say(getString(R.string.diag_factory_closed), true);
        }
    }

    private boolean installed(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** The fake: installed under the YouTube package name, not part of the firmware, labelled "WebTube". */
    private boolean fakeYouTube() {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(YOUTUBE, 0);
            String label = String.valueOf(pm.getApplicationLabel(ai)).trim();
            return label.toLowerCase(Locale.ROOT).contains("webtube");
        } catch (Exception e) {
            return false;
        }
    }

    private static Intent market(String pkg) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg))
                .setPackage("com.android.vending");
    }

    private static Intent marketAny(String pkg) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg));
    }

    private Intent leanback(String pkg) {
        try {
            return getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        } catch (Exception e) {
            return null;
        }
    }

    private void pickKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showInputMethodPicker();
                return;
            }
        } catch (Exception ignored) {
        }
        say(getString(R.string.diag_no_keyboards), true);
    }

    /** Everything that identifies the board and helps find matching firmware. Read-only. */
    private Page about() {
        Page p = new Page(getString(R.string.diag_about_title));
        Map<String, String> props = DeviceInfo.props();
        Set<String> shown = new HashSet<>();

        p.head(getString(R.string.diag_hardware));
        p.info(getString(R.string.diag_maker), DeviceInfo.join(Build.MANUFACTURER, Build.BRAND));
        p.info(getString(R.string.info_model), Build.MODEL);
        p.info(getString(R.string.diag_device), DeviceInfo.join(Build.DEVICE, Build.PRODUCT));
        p.info(getString(R.string.diag_board), Build.BOARD);
        p.info(getString(R.string.diag_platform), pick(props, shown, "ro.board.platform"));
        p.info(getString(R.string.diag_chip), DeviceInfo.join(pick(props, shown, "ro.soc.manufacturer"), pick(props, shown, "ro.soc.model")));
        p.info("Hardware", DeviceInfo.join(Build.HARDWARE, pick(props, shown, "ro.boot.hardware")));
        p.info(getString(R.string.info_cpu), DeviceInfo.cpu(this));
        p.info(getString(R.string.diag_abi), Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : null);
        p.info(getString(R.string.diag_memory), device.memory());
        p.info(getString(R.string.diag_storage), DeviceInfo.storage(this));
        p.info(getString(R.string.info_screen), device.screen());
        p.info(getString(R.string.diag_gpu), pick(props, shown, "ro.hardware.egl"));

        p.head(getString(R.string.diag_firmware));
        p.info("Android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        p.info(getString(R.string.info_build), Build.DISPLAY);
        p.info(getString(R.string.diag_fingerprint), Build.FINGERPRINT);
        p.info(getString(R.string.diag_fingerprint_vendor), pick(props, shown, "ro.vendor.build.fingerprint"));
        p.info(getString(R.string.diag_build_number), pick(props, shown, "ro.build.version.incremental"));
        p.info(getString(R.string.diag_build_date), pick(props, shown, "ro.build.date"));
        p.info(getString(R.string.diag_type), DeviceInfo.join(Build.TYPE, Build.TAGS));
        p.info(getString(R.string.diag_patch), Build.VERSION.SDK_INT >= 23 ? Build.VERSION.SECURITY_PATCH : null);
        p.info(getString(R.string.diag_bootloader), Build.BOOTLOADER);
        p.info(getString(R.string.diag_first_android), pick(props, shown, "ro.product.first_api_level"));
        p.info("Treble", pick(props, shown, "ro.treble.enabled"));
        p.info(getString(R.string.diag_ab_update), DeviceInfo.join(pick(props, shown, "ro.build.ab_update"),
                pick(props, shown, "ro.boot.slot_suffix")));
        p.info(getString(R.string.diag_verified_boot), DeviceInfo.join(pick(props, shown, "ro.boot.verifiedbootstate"),
                pick(props, shown, "ro.boot.veritymode")));
        p.info(getString(R.string.diag_locked), pick(props, shown, "ro.boot.flash.locked"));

        p.head(getString(R.string.diag_debugging));
        p.info(getString(R.string.diag_developer_mode), DeviceInfo.onOff(this, device.global("development_settings_enabled")));
        p.info(getString(R.string.diag_adb), DeviceInfo.onOff(this, device.global("adb_enabled")));
        p.info(getString(R.string.diag_adb_wifi), DeviceInfo.onOff(this, device.global("adb_wifi_enabled")));
        p.info(getString(R.string.diag_adbd), pick(props, shown, "init.svc.adbd"));
        p.info(getString(R.string.diag_adb_port), DeviceInfo.join(pick(props, shown, "service.adb.tcp.port"),
                pick(props, shown, "persist.adb.tcp.port")));
        p.info("USB", DeviceInfo.join(pick(props, shown, "sys.usb.config"), pick(props, shown, "persist.sys.usb.config")));
        p.info("ro.debuggable / ro.secure / ro.adb.secure", DeviceInfo.join(pick(props, shown, "ro.debuggable"),
                pick(props, shown, "ro.secure"), pick(props, shown, "ro.adb.secure")));

        p.head(getString(R.string.diag_network));
        p.info(getString(R.string.diag_tv_address), DeviceInfo.addresses(this));

        p.head(getString(R.string.diag_home));
        PackageManager pm = getPackageManager();
        Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        try {
            ResolveInfo now = pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
            if (now != null && now.activityInfo != null) {
                boolean chooser = "android".equals(now.activityInfo.packageName);
                p.info(getString(R.string.diag_now), chooser ? getString(R.string.diag_home_unset) : now.activityInfo.packageName);
            }
            StringBuilder all = new StringBuilder();
            for (ResolveInfo ri : pm.queryIntentActivities(homeIntent, 0)) {
                if (ri.activityInfo == null) continue;
                if (all.length() > 0) all.append(",  ");
                all.append(ri.activityInfo.packageName);
            }
            p.info(getString(R.string.diag_can_be_home), all.toString());
        } catch (Exception ignored) {
        }
        try {
            p.info(getString(R.string.diag_helpers), Settings.Secure.getString(
                    getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES));
        } catch (Exception ignored) {
        }

        // Other properties that usually name the board, panel and firmware customer.
        String[] marks = {"cvte", "customer", "panel", "chip", "platform", "mboot", "board", "model",
                "factory", "tvconfig", "ota", "mstar", "rtk", "realtek", "amlogic", "hisi", "mtk",
                "mediatek", "project", "oem", "sku", "hardware", "version.release", "build.id"};
        List<String> extra = new ArrayList<>();
        for (Map.Entry<String, String> e : props.entrySet()) {
            String key = e.getKey();
            if (shown.contains(key) || e.getValue().isEmpty()) continue;
            String low = key.toLowerCase(Locale.US);
            for (String mark : marks) {
                if (low.contains(mark)) {
                    extra.add(key);
                    break;
                }
            }
        }
        if (!extra.isEmpty()) {
            p.head(getString(R.string.diag_other));
            Collections.sort(extra);
            int left = 70;
            for (String key : extra) {
                if (left-- == 0) break;
                p.info(key, props.get(key));
            }
        }
        return p;
    }

    /** All installed packages: hidden ones (no launcher icon) first, system-looking ones on top. */
    private Page packages() {
        Page p = new Page(getString(R.string.diag_hidden_title));
        final PackageManager pm = getPackageManager();
        final Set<String> visible = new HashSet<>();
        for (String cat : new String[]{Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER}) {
            try {
                for (ResolveInfo ri : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(cat), 0)) {
                    if (ri.activityInfo != null) visible.add(ri.activityInfo.packageName);
                }
            } catch (Exception ignored) {
            }
        }
        List<ApplicationInfo> apps;
        try {
            apps = new ArrayList<>(pm.getInstalledApplications(0));
        } catch (Exception e) {
            apps = new ArrayList<>();
        }
        Collections.sort(apps, new Comparator<ApplicationInfo>() {
            @Override
            public int compare(ApplicationInfo a, ApplicationInfo b) {
                int ra = rank(a.packageName, visible), rb = rank(b.packageName, visible);
                return ra != rb ? ra - rb : a.packageName.compareTo(b.packageName);
            }
        });
        int group = -1;
        for (final ApplicationInfo app : apps) {
            int r = rank(app.packageName, visible);
            if (r != group) {
                group = r;
                p.head(r == 0 ? getString(R.string.diag_group_service) : r == 1 ? getString(R.string.diag_group_hidden) : getString(R.string.diag_group_icon));
            }
            String name;
            try {
                name = String.valueOf(app.loadLabel(pm));
            } catch (Exception e) {
                name = app.packageName;
            }
            final String shownName = name.equals(app.packageName) ? shortName(app.packageName) : name;
            p.go(shownName, app.enabled ? app.packageName : getString(R.string.diag_disabled, app.packageName),
                    () -> load(getString(R.string.diag_reading_app, shownName), () -> screens(app.packageName, shownName)));
        }
        return p;
    }

    /** Activities of one package that the system allows launching from outside. */
    private Page screens(final String pkg, String name) {
        Page p = new Page(name.toUpperCase(Locale.getDefault()));
        PackageManager pm = getPackageManager();
        Intent usual = pm.getLaunchIntentForPackage(pkg);
        if (usual == null && Build.VERSION.SDK_INT >= 21) usual = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (usual != null) {
            final Intent start = usual;
            p.go(getString(R.string.diag_open_usual), null, () -> open(pkg, start));
        }
        p.go(getString(R.string.app_info), getString(R.string.diag_app_note),
                () -> open(getString(R.string.app_info),
                        new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg))));
        try {
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES);
            p.info(getString(R.string.diag_version), pi.versionName);
            List<ActivityInfo> open = new ArrayList<>(), shut = new ArrayList<>();
            if (pi.activities != null) {
                for (ActivityInfo a : pi.activities) (a.exported && a.isEnabled() ? open : shut).add(a);
            }
            if (!open.isEmpty()) p.head(getString(R.string.diag_can_open));
            for (final ActivityInfo a : open) {
                p.go(shortName(a.name), a.permission != null ? getString(R.string.diag_may_refuse, shortName(a.permission)) : a.name,
                        () -> open(shortName(a.name), new Intent().setClassName(pkg, a.name)));
            }
            if (!shut.isEmpty()) p.head(getString(R.string.diag_closed, shut.size()));
            int left = 40;
            for (ActivityInfo a : shut) {
                if (left-- == 0) break;
                p.rows.add(new Row(shortName(a.name), null, null));
            }
        } catch (Exception e) {
            p.info(getString(R.string.diag_read_failed), e.getClass().getSimpleName());
        }
        return p;
    }

    /** Tries the screens in order and shows at the bottom which one opened. */
    private void open(String what, Intent... tries) {
        PackageManager pm = getPackageManager();
        String refused = null;
        for (Intent it : tries) {
            if (it == null) continue;
            try {
                ResolveInfo ri = pm.resolveActivity(it, 0);
                if (ri == null || ri.activityInfo == null) continue;
                startActivity(it);
                say(getString(R.string.diag_opened,
                        ri.activityInfo.packageName + " / " + shortName(ri.activityInfo.name)), false);
                return;
            } catch (SecurityException e) {
                refused = getString(R.string.diag_refused, what);
            } catch (Exception ignored) {
            }
        }
        say(refused != null ? refused : getString(R.string.diag_missing, what), true);
    }

    private void becomeHome() {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.app.role.RoleManager roles =
                        (android.app.role.RoleManager) getSystemService(Context.ROLE_SERVICE);
                String role = android.app.role.RoleManager.ROLE_HOME;
                if (roles != null && roles.isRoleAvailable(role)) {
                    if (roles.isRoleHeld(role)) {
                        say(getString(R.string.diag_home_already), false);
                        return;
                    }
                    startActivityForResult(roles.createRequestRoleIntent(role), ASK_HOME);
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        open(getString(R.string.diag_home_what),
                new Intent(Settings.ACTION_HOME_SETTINGS),
                new Intent("android.settings.MANAGE_DEFAULT_APPS_SETTINGS"));
    }

    /** Whether this app has a home screen (the standalone Service build doesn't). */
    private boolean hasHome() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setPackage(getPackageName());
            return !getPackageManager().queryIntentActivities(home, 0).isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    private interface Maker {
        Page make();
    }

    /** Slow reads go off the main thread so the remote doesn't lag. */
    private void load(String busy, final Maker maker) {
        say(busy, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                Page made;
                try {
                    made = maker.make();
                } catch (Throwable t) {
                    made = new Page(getString(R.string.diag_error));
                    made.info(getString(R.string.diag_failed), String.valueOf(t));
                }
                final Page page = made;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!alive) return;
                        say(null, false);
                        push(page);
                    }
                });
            }
        }).start();
    }

    private void push(Page p) {
        stack.add(p);
        render();
    }

    private void render() {
        final Page p = stack.get(stack.size() - 1);
        StringBuilder path = new StringBuilder();
        for (Page each : stack) {
            if (path.length() > 0) path.append("   ›   ");
            path.append(each.title);
        }
        title.setText(path);

        list.removeAllViews();
        View first = null, wanted = null;
        for (int i = 0; i < p.rows.size(); i++) {
            final Row row = p.rows.get(i);
            final int index = i;
            if (row.text == null) {
                TextView head = label(12, MINT);
                head.setLetterSpacing(.12f);
                head.setText(row.note);
                head.setPadding(px(18), px(i == 0 ? 6 : 22), 0, px(6));
                list.addView(head);
                continue;
            }
            final Line line = new Line();
            line.setTypeface(console);
            line.setTextSize(TypedValue.COMPLEX_UNIT_PX, (row.act != null ? 21 : 17) * u);
            line.setTextColor(DIM);
            line.setLineSpacing(px(3), 1f);
            line.setPadding(px(18), px(row.act != null ? 9 : 5), px(8), px(row.act != null ? 9 : 5));
            if (row.note != null) {
                SpannableString s = new SpannableString(row.text + "\n" + row.note);
                int from = row.text.length() + 1;
                s.setSpan(new RelativeSizeSpan(.62f), from, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                s.setSpan(new ForegroundColorSpan(NOTE), from, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                line.setText(s);
            } else {
                line.setText(row.text);
            }
            line.setFocusable(true);
            line.setClickable(true);
            if (Build.VERSION.SDK_INT >= 26) line.setDefaultFocusHighlightEnabled(false);
            line.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean has) {
                    line.setTextColor(has ? INK : DIM);
                    line.invalidate();
                    if (has) p.at = index;
                }
            });
            line.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    line.requestFocus();
                    if (row.act != null) row.act.run();
                }
            });
            list.addView(line, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (first == null) first = line;
            if (i == p.at) wanted = line;
        }
        final View focus = wanted != null ? wanted : first;
        scroll.scrollTo(0, 0);
        if (focus != null) {
            focus.post(new Runnable() {
                @Override
                public void run() {
                    focus.requestFocus();
                }
            });
        }
    }

    /** List row: the coloured bar on the left marks where OK will go. */
    private final class Line extends TextView {
        Line() {
            super(DiagnosticsActivity.this);
        }

        @Override
        protected void onDraw(Canvas c) {
            if (isFocused()) {
                bar.setColor(0x12FFFFFF);
                c.drawRect(0, 0, getWidth(), getHeight(), bar);
                bar.setColor(MINT);
                c.drawRect(0, 0, 4 * u, getHeight(), bar);
            }
            super.onDraw(c);
        }
    }

    private TextView label(float size, int color) {
        TextView t = new TextView(this);
        t.setTypeface(console);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * u);
        t.setTextColor(color);
        return t;
    }

    private void say(String text, boolean bad) {
        status.setText(text == null ? getString(R.string.diag_hint) : text);
        status.setTextColor(text == null ? DIM : bad ? WARN : MINT);
    }

    private int px(float units) {
        return Math.round(units * u);
    }

    /**
     * Lets a computer on the same LAN read the TV report (see ReportServer) while this screen is
     * open. Skipped when the app has no network permission.
     */
    private void serve() {
        if (checkCallingOrSelfPermission(android.Manifest.permission.INTERNET)
                != PackageManager.PERMISSION_GRANTED) return;
        server = new ReportServer(new DeviceReport(this, device), new Runnable() {
            @Override
            public void run() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (alive) say(getString(R.string.diag_computer_read), false);
                    }
                });
            }
        });
        if (!server.start()) {
            server = null;
            return;
        }
        // Keep the screensaver from closing the screen while the computer reads the report.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private static String pick(Map<String, String> props, Set<String> shown, String key) {
        shown.add(key);
        return props.get(key);
    }

    private static String shortName(String full) {
        int dot = full.lastIndexOf('.');
        return dot >= 0 && dot < full.length() - 1 ? full.substring(dot + 1) : full;
    }

    /** 0: hidden and system-looking, 1: just hidden, 2: has a launcher icon. */
    private static int rank(String pkg, Set<String> visible) {
        if (visible.contains(pkg)) return 2;
        String low = pkg.toLowerCase(Locale.US);
        String[] marks = {"setting", "factory", ".fac", "engineer", "debug", "develop", "service",
                "test", "ota", "update", "upgrade", "provision", "setup", "hotkey", "menu", "install",
                "file", "explorer", "usb", "cvte", "stark", "tv."};
        for (String mark : marks) if (low.contains(mark)) return 0;
        return 1;
    }

    private static Intent exact(String pkg, String cls) {
        return new Intent(Intent.ACTION_MAIN).setComponent(
                new ComponentName(pkg, cls.startsWith(".") ? pkg + cls : cls));
    }

}
