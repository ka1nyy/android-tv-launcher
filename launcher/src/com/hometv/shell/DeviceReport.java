package com.hometv.shell;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.provider.Settings;
import android.view.InputDevice;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The plain-text report the Service screen serves to a computer: build, settings, properties,
 * firmware listings, board config files and every installed package with its exported screens.
 */
final class DeviceReport {
    private final Context context;
    private final DeviceInfo device;

    DeviceReport(Context context, DeviceInfo device) {
        this.context = context;
        this.device = device;
    }

    /** Full plain-text report: everything a regular app can learn about the TV. */
    String text() {
        StringBuilder o = new StringBuilder(64 * 1024);
        PackageManager pm = context.getPackageManager();
        o.append("== report ==\nservice ").append(context.getPackageName()).append('\n');
        o.append("time ").append(new java.util.Date()).append('\n');

        o.append("\n== build ==\n");
        String[][] build = {{"MANUFACTURER", Build.MANUFACTURER}, {"BRAND", Build.BRAND}, {"MODEL", Build.MODEL},
                {"DEVICE", Build.DEVICE}, {"PRODUCT", Build.PRODUCT}, {"BOARD", Build.BOARD},
                {"HARDWARE", Build.HARDWARE}, {"DISPLAY", Build.DISPLAY}, {"ID", Build.ID},
                {"FINGERPRINT", Build.FINGERPRINT}, {"TYPE", Build.TYPE}, {"TAGS", Build.TAGS},
                {"BOOTLOADER", Build.BOOTLOADER}, {"RELEASE", Build.VERSION.RELEASE},
                {"SDK", String.valueOf(Build.VERSION.SDK_INT)}, {"INCREMENTAL", Build.VERSION.INCREMENTAL},
                {"ABIS", java.util.Arrays.toString(Build.SUPPORTED_ABIS)}};
        for (String[] b : build) o.append(b[0]).append('=').append(b[1]).append('\n');
        o.append("cpu=").append(DeviceInfo.cpu(context)).append('\n');
        o.append("memory=").append(device.memory()).append('\n');
        o.append("storage=").append(DeviceInfo.storage(context)).append('\n');
        o.append("screen=").append(device.screen()).append('\n');
        o.append("addresses=").append(DeviceInfo.addresses(context)).append('\n');

        o.append("\n== settings ==\n");
        for (String key : new String[]{"adb_enabled", "development_settings_enabled", "adb_wifi_enabled",
                "device_provisioned", "package_verifier_enable", "boot_count", "device_name"}) {
            o.append("global ").append(key).append('=').append(device.global(key)).append('\n');
        }
        for (String key : new String[]{"enabled_accessibility_services", "default_input_method",
                "enabled_input_methods", "install_non_market_apps", "user_setup_complete"}) {
            String v;
            try {
                v = Settings.Secure.getString(context.getContentResolver(), key);
            } catch (Exception e) {
                v = "? " + e.getClass().getSimpleName();
            }
            o.append("secure ").append(key).append('=').append(v).append('\n');
        }

        o.append("\n== home ==\n");
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        try {
            ResolveInfo now = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            o.append("default=").append(now == null || now.activityInfo == null ? "none"
                    : now.activityInfo.packageName + "/" + now.activityInfo.name).append('\n');
            for (ResolveInfo ri : pm.queryIntentActivities(home, 0)) {
                if (ri.activityInfo == null) continue;
                o.append("candidate=").append(ri.activityInfo.packageName).append('/')
                        .append(ri.activityInfo.name).append(" priority ").append(ri.priority).append('\n');
            }
        } catch (Exception e) {
            o.append("? ").append(e).append('\n');
        }

        o.append("\n== who opens settings screens ==\n");
        String[] actions = {Settings.ACTION_SETTINGS, Settings.ACTION_DEVICE_INFO_SETTINGS,
                Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, Settings.ACTION_HOME_SETTINGS,
                Settings.ACTION_ACCESSIBILITY_SETTINGS, Settings.ACTION_SECURITY_SETTINGS,
                "android.settings.MANAGE_UNKNOWN_APP_SOURCES", Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS,
                Settings.ACTION_BLUETOOTH_SETTINGS, Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_INPUT_METHOD_SETTINGS, Settings.ACTION_DATE_SETTINGS,
                "android.settings.MANAGE_DEFAULT_APPS_SETTINGS", "android.settings.SYSTEM_UPDATE_SETTINGS",
                "com.google.android.intent.action.CONNECT_INPUT", "android.intent.action.INSTALL_PACKAGE"};
        for (String action : actions) {
            o.append(action).append(" ->");
            try {
                List<ResolveInfo> found = pm.queryIntentActivities(new Intent(action), 0);
                if (found.isEmpty()) o.append(" nobody");
                for (ResolveInfo ri : found) {
                    if (ri.activityInfo != null) {
                        o.append(' ').append(ri.activityInfo.packageName).append('/').append(ri.activityInfo.name);
                    }
                }
            } catch (Exception e) {
                o.append(" ? ").append(e.getClass().getSimpleName());
            }
            o.append('\n');
        }

        o.append("\n== getprop ==\n");
        for (Map.Entry<String, String> e : DeviceInfo.props().entrySet()) {
            o.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }

        for (String[] cmd : new String[][]{{"cat", "/proc/cpuinfo"}, {"cat", "/proc/meminfo"},
                {"cat", "/proc/mounts"}, {"cat", "/proc/version"}, {"cat", "/proc/cmdline"},
                {"df"}, {"ls", "-l", "/dev/block/by-name"}, {"ls", "-l", "/dev/block/platform"},
                {"ls", "/system/app"}, {"ls", "/system/priv-app"}, {"ls", "/system_ext/priv-app"},
                {"ls", "/vendor/app"}, {"ls", "/product/app"}, {"ls", "/product/priv-app"},
                {"ls", "/storage"}, {"ls", "/mnt/media_rw"}, {"id"}}) {
            o.append("\n== ").append(android.text.TextUtils.join(" ", cmd)).append(" ==\n").append(DeviceInfo.run(cmd));
        }

        // CVTE board config: shows the panel model, which is needed to pick the right firmware.
        o.append("\n== cusdata tree ==\n").append(DeviceInfo.run("ls", "-lR", "/vendor/cusdata"));
        o.append("\n== tvconfig tree ==\n").append(DeviceInfo.run("ls", "-lR", "/vendor/tvconfig"));
        o.append(tvconfigText());

        o.append("\n== features ==\n");
        try {
            for (FeatureInfo f : pm.getSystemAvailableFeatures()) {
                if (f.name != null) o.append(f.name).append('\n');
            }
        } catch (Exception ignored) {
        }

        o.append("\n== input devices ==\n");
        try {
            for (int id : InputDevice.getDeviceIds()) {
                InputDevice d = InputDevice.getDevice(id);
                if (d == null) continue;
                o.append(d.getName()).append(" | vendor ").append(d.getVendorId()).append(" product ")
                        .append(d.getProductId()).append(" | sources 0x").append(Integer.toHexString(d.getSources()))
                        .append(d.isVirtual() ? " | virtual" : "").append('\n');
            }
        } catch (Exception ignored) {
        }

        o.append("\n== packages ==\n");
        Set<String> visible = new HashSet<>();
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
                return a.packageName.compareTo(b.packageName);
            }
        });
        for (ApplicationInfo app : apps) {
            String label;
            try {
                label = String.valueOf(app.loadLabel(pm));
            } catch (Exception e) {
                label = "?";
            }
            o.append("P ").append(app.packageName).append(" | ").append(label)
                    .append((app.flags & ApplicationInfo.FLAG_SYSTEM) != 0 ? " | system" : " | user")
                    .append(visible.contains(app.packageName) ? " | icon" : " | hidden")
                    .append(app.enabled ? "" : " | disabled")
                    .append(" | ").append(app.sourceDir).append('\n');
            try {
                PackageInfo pi = pm.getPackageInfo(app.packageName, PackageManager.GET_ACTIVITIES);
                o.append("  version ").append(pi.versionName).append('\n');
                if (pi.activities == null) continue;
                for (ActivityInfo a : pi.activities) {
                    if (!a.exported) continue;
                    o.append("  A ").append(a.name).append(a.isEnabled() ? "" : " [off]")
                            .append(a.permission != null ? " [needs " + a.permission + "]" : "").append('\n');
                }
            } catch (Exception e) {
                o.append("  ? ").append(e.getClass().getSimpleName()).append('\n');
            }
        }
        o.append("\n== end ==\n");
        return o.toString();
    }

    /** Small text config files of the board that mention the panel or model. */
    private static String tvconfigText() {
        StringBuilder o = new StringBuilder();
        List<java.io.File> queue = new ArrayList<>();
        // Board folder first: it holds the model file with the panel name (m_pPanelName).
        queue.add(new java.io.File("/vendor/cusdata/bsp"));
        queue.add(new java.io.File("/vendor/cusdata"));
        queue.add(new java.io.File("/vendor/tvconfig"));
        int files = 0;
        long budget = 400 * 1024;
        while (!queue.isEmpty() && files < 120 && budget > 0) {
            java.io.File f = queue.remove(0);
            java.io.File[] kids = f.isDirectory() ? f.listFiles() : null;
            if (kids != null) {
                for (java.io.File k : kids) queue.add(k);
                continue;
            }
            String name = f.getName().toLowerCase(Locale.US);
            if (!(name.endsWith(".ini") || name.endsWith(".xml") || name.endsWith(".txt")
                    || name.endsWith(".cfg") || name.endsWith(".json"))) continue;
            if (f.length() <= 0 || f.length() > 64 * 1024 || !f.canRead()) continue;
            String path = f.getPath().toLowerCase(Locale.US);
            if (!(path.contains("panel") || path.contains("model") || path.contains("customer")
                    || path.contains("board") || path.contains("project") || path.contains("sys.ini")
                    || path.contains("config.ini") || path.contains("pq"))) continue;
            files++;
            o.append("\n== file ").append(f.getPath()).append(" ==\n");
            try {
                BufferedReader in = new BufferedReader(new FileReader(f));
                String line;
                while ((line = in.readLine()) != null && budget > 0) {
                    o.append(line).append('\n');
                    budget -= line.length() + 1;
                }
                in.close();
            } catch (Exception e) {
                o.append("? ").append(e.getMessage()).append('\n');
            }
        }
        return o.toString();
    }
}
