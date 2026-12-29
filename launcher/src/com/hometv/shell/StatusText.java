package com.hometv.shell;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Texts for the corners of the home screen: clock, greeting with date, network, memory and temperature. */
final class StatusText {


    private StatusText() {
    }

    static String clock(Date now) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(now);
    }

    /** Top left, hotel-style: the greeting, with the date in a smaller, dimmer line below. */
    static CharSequence greetingWithDate(Context ctx, Date now) {
        String date = new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(now);
        String[] greeting = Prefs.greeting(ctx);
        String hello = greeting[0] + " ", name = greeting[1];
        SpannableString top = new SpannableString(hello + name + "\n" + date);
        int nameEnd = hello.length() + name.length();
        top.setSpan(new ForegroundColorSpan(0xFFFFFFFF), hello.length(), nameEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        top.setSpan(new ForegroundColorSpan(0x8CC9D3F5), nameEnd + 1, top.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        top.setSpan(new RelativeSizeSpan(.8f), nameEnd + 1, top.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return top;
    }

    /** "Wi-Fi · 192.168.1.20", "Кабель · …" (cable), ctx.getString(R.string.net_online) (online) or ctx.getString(R.string.net_offline) (offline). */
    static String network(Context ctx) {
        // All networks are checked, not only the default one, so a TV on both cable and Wi-Fi shows cable.
        boolean cable = false, wifi = false, other = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities c = cm.getNetworkCapabilities(n);
                if (c == null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
                if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) cable = true;
                else if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = true;
                else other = true;
            }
        } catch (RuntimeException e) {
            return ctx.getString(R.string.net_offline);
        }
        String ip = localAddress(ctx);
        if (ip.contains(",")) ip = ip.substring(0, ip.indexOf(','));
        return cable ? ctx.getString(R.string.net_cable, ip) : wifi ? "Wi-Fi · " + ip : other ? ctx.getString(R.string.net_online) : ctx.getString(R.string.net_offline);
    }

    /** Bottom right: free memory, SoC temperature (yellow from 88 °C, red from 95 °C) and the sleep timer. */
    static CharSequence system(Context ctx, long freeMb, int temperature, int sleepMinutesLeft) {
        StringBuilder s = new StringBuilder(ctx.getString(R.string.free_memory, freeMb));
        int tempAt = -1;
        if (temperature > 0) {
            s.append("   ·   ");
            tempAt = s.length();
            s.append(temperature).append(" °C");
        }
        if (sleepMinutesLeft >= 0) s.append("   ·   ").append(ctx.getString(R.string.sleep_in, sleepMinutesLeft));
        SpannableString out = new SpannableString(s);
        if (tempAt > 0 && temperature >= 88) {
            out.setSpan(new ForegroundColorSpan(temperature >= 95 ? 0xFFFF5F56 : 0xFFFFD866), tempAt,
                    tempAt + String.valueOf(temperature).length() + 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }

    /** IPv4 addresses of all networks, read from ConnectivityManager rather than by opening a socket. */
    static String localAddress(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            for (Network n : cm.getAllNetworks()) {
                LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                for (LinkAddress la : lp.getLinkAddresses()) {
                    InetAddress a = la.getAddress();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()
                            && !out.contains(a.getHostAddress())) {
                        out.add(a.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out.isEmpty() ? ctx.getString(R.string.no_connection) : TextUtils.join(", ", out);
    }
}
