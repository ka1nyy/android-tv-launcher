package com.hometv.shell;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.util.DisplayMetrics;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Reads what a regular app may learn about the TV: system properties, CPU, memory, storage, screen, network. */
final class DeviceInfo {
    private final Activity activity;

    DeviceInfo(Activity activity) {
        this.activity = activity;
    }

    /** Runs a harmless read-only command and returns its output (or why it failed). */
    static String run(String... cmd) {
        StringBuilder out = new StringBuilder();
        try {
            Process proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            BufferedReader in = new BufferedReader(new InputStreamReader(proc.getInputStream()));
            String line;
            int left = 1500;
            while ((line = in.readLine()) != null && left-- > 0) out.append(line).append('\n');
            in.close();
            proc.destroy();
        } catch (Exception e) {
            out.append("? ").append(e.getMessage()).append('\n');
        }
        return out.toString();
    }

    /** System properties that Android exposes to regular apps. */
    static Map<String, String> props() {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            Process proc = Runtime.getRuntime().exec("getprop");
            BufferedReader in = new BufferedReader(new InputStreamReader(proc.getInputStream()));
            String line;
            while ((line = in.readLine()) != null) {
                int mid = line.indexOf("]: [");
                if (!line.startsWith("[") || mid < 0 || !line.endsWith("]")) continue;
                out.put(line.substring(1, mid), line.substring(mid + 4, line.length() - 1));
            }
            in.close();
            proc.destroy();
        } catch (Exception ignored) {
        }
        return out;
    }

    String global(String key) {
        try {
            return Settings.Global.getString(activity.getContentResolver(), key);
        } catch (Exception e) {
            return null;
        }
    }

    static String onOff(Context ctx, String value) {
        if (value == null) return ctx.getString(R.string.no_data);
        return ctx.getString("1".equals(value) ? R.string.enabled_caps : R.string.state_off);
    }

    static String join(String... parts) {
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.trim().isEmpty() || "unknown".equalsIgnoreCase(part.trim())) continue;
            if (out.indexOf(part.trim()) >= 0) continue;
            if (out.length() > 0) out.append("  /  ");
            out.append(part.trim());
        }
        return out.toString();
    }

    static String cpu(Context ctx) {
        String hardware = null, model = null, part = null;
        int cores = 0;
        try {
            BufferedReader in = new BufferedReader(new FileReader("/proc/cpuinfo"));
            String line;
            while ((line = in.readLine()) != null) {
                int colon = line.indexOf(':');
                if (colon < 0) continue;
                String key = line.substring(0, colon).trim(), value = line.substring(colon + 1).trim();
                if (key.equals("processor")) cores++;
                else if (key.equals("Hardware")) hardware = value;
                else if (key.equals("model name") && model == null) model = value;
                else if (key.equals("CPU part") && part == null) part = value;
            }
            in.close();
        } catch (Exception ignored) {
        }
        String core = null;
        if (part != null) {
            String[][] known = {{"0xd03", "Cortex-A53"}, {"0xd04", "Cortex-A35"}, {"0xd05", "Cortex-A55"},
                    {"0xd07", "Cortex-A57"}, {"0xd08", "Cortex-A72"}, {"0xd09", "Cortex-A73"},
                    {"0xd0a", "Cortex-A75"}, {"0xc07", "Cortex-A7"}, {"0xc09", "Cortex-A9"}};
            if (!part.matches("0x0+")) core = ctx.getString(R.string.cpu_core, part);
            for (String[] k : known) if (k[0].equalsIgnoreCase(part)) core = k[1];
        }
        String speed = null;
        try {
            BufferedReader in = new BufferedReader(
                    new FileReader("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq"));
            long khz = Long.parseLong(in.readLine().trim());
            in.close();
            if (khz > 100000) speed = ctx.getString(R.string.cpu_speed, khz / 1e6);
        } catch (Exception ignored) {
        }
        if (cores == 0) cores = Runtime.getRuntime().availableProcessors();
        return join(hardware, model, cores + " × " + (core != null ? core : ctx.getString(R.string.cpu_cores)), speed);
    }

    String memory() {
        try {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return activity.getString(R.string.memory_line,
                    mi.totalMem >> 20, mi.availMem >> 20,
                    am.isLowRamDevice() ? activity.getString(R.string.memory_low) : "", am.getMemoryClass());
        } catch (Exception e) {
            return null;
        }
    }

    static String storage(Context ctx) {
        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            return ctx.getString(R.string.storage_line,
                    fs.getTotalBytes() / 1e9, fs.getAvailableBytes() / 1e9);
        } catch (Exception e) {
            return null;
        }
    }

    String screen() {
        try {
            DisplayMetrics dm = new DisplayMetrics();
            activity.getWindowManager().getDefaultDisplay().getRealMetrics(dm);
            return activity.getString(R.string.screen_line, dm.widthPixels, dm.heightPixels,
                    dm.densityDpi, activity.getWindowManager().getDefaultDisplay().getRefreshRate());
        } catch (Exception e) {
            return null;
        }
    }

    static String addresses(Context ctx) {
        StringBuilder out = new StringBuilder();
        try {
            Enumeration<NetworkInterface> nets = NetworkInterface.getNetworkInterfaces();
            while (nets != null && nets.hasMoreElements()) {
                NetworkInterface net = nets.nextElement();
                if (net.isLoopback() || !net.isUp()) continue;
                Enumeration<InetAddress> addrs = net.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address)) continue;
                    if (out.length() > 0) out.append(",  ");
                    out.append(a.getHostAddress()).append(" (").append(net.getName()).append(")");
                }
            }
        } catch (Exception ignored) {
        }
        return out.length() > 0 ? out.toString() : ctx.getString(R.string.unknown);
    }
}
