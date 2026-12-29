package com.hometv.shell;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * Screen mirroring from Mac and iPhone via AirScreen.
 *
 * AirScreen advertises itself on the network, but on this firmware its announcements never reach
 * Macs or iPhones: the TV is missing from the Screen Mirroring list even though the receiver works
 * and answers direct queries. The TV's system NSD service does work (our «Мой ТВ» speaker uses it).
 * So we discover AirScreen on the TV itself and re-advertise it through the system as
 * «Мой ТВ — экран», with the same port and TXT records. When AirScreen closes, we withdraw the
 * advertisement so a dead TV doesn't linger in the list.
 */
final class AirScreenAnnouncer {

    private static final String TAG = "HomeTV-Mirror";
    private static final String TYPE = "_airplay._tcp";
    private static final long CHECK_MS = 30_000;

    private static AirScreenAnnouncer instance;

    static synchronized AirScreenAnnouncer get(Context c) {
        if (instance == null) instance = new AirScreenAnnouncer(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final String name;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private NsdManager nsd;
    private boolean started, resolving;
    private NsdServiceInfo pending;
    private String publishedSig;
    private int publishedPort;
    private NsdManager.RegistrationListener reg;

    private AirScreenAnnouncer(Context app) {
        this.app = app;
        name = app.getString(R.string.mirror_name);
    }

    void start() {
        if (started) return;
        started = true;
        try {
            nsd = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (Exception e) {
            Log.w(TAG, "AirScreen discovery did not start", e);
            started = false;
            return;
        }
        ui.postDelayed(check, CHECK_MS);
    }

    private final NsdManager.DiscoveryListener discovery = new NsdManager.DiscoveryListener() {
        @Override public void onStartDiscoveryFailed(String t, int err) {
            Log.w(TAG, "discovery failed: " + err);
            ui.post(() -> started = false);
        }
        @Override public void onStopDiscoveryFailed(String t, int err) { }
        @Override public void onDiscoveryStarted(String t) { }
        @Override public void onDiscoveryStopped(String t) { }

        @Override
        public void onServiceFound(NsdServiceInfo si) {
            String n = si.getServiceName();
            if (n == null || n.startsWith(name)) return; // that's our own record
            ui.post(() -> resolve(si));
        }

        @Override
        public void onServiceLost(NsdServiceInfo si) {
            // AirScreen drops off and reappears every couple of minutes on its own; ignore that:
            // the port check decides whether it's alive.
        }
    };

    /** NSD allows only one resolve at a time; others wait in a single-slot queue. */
    private void resolve(NsdServiceInfo si) {
        if (resolving) {
            pending = si;
            return;
        }
        resolving = true;
        try {
            nsd.resolveService(si, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo s, int err) {
                    ui.post(AirScreenAnnouncer.this::nextResolve);
                }

                @Override
                public void onServiceResolved(NsdServiceInfo s) {
                    ui.post(() -> {
                        consider(s);
                        nextResolve();
                    });
                }
            });
        } catch (Exception e) {
            resolving = false;
        }
    }

    private void nextResolve() {
        resolving = false;
        NsdServiceInfo next = pending;
        pending = null;
        if (next != null) resolve(next);
    }

    private void consider(NsdServiceInfo s) {
        if (!local(s.getHost())) return; // someone else's receiver on the network, not ours
        Map<String, byte[]> attrs = s.getAttributes();
        if (attrs == null || !attrs.containsKey("deviceid") || !attrs.containsKey("features")) return;
        TreeMap<String, String> txt = new TreeMap<>();
        for (Map.Entry<String, byte[]> e : attrs.entrySet()) {
            txt.put(e.getKey(), e.getValue() == null ? "" : new String(e.getValue(), StandardCharsets.UTF_8));
        }
        String sig = s.getPort() + "|" + txt;
        if (sig.equals(publishedSig)) return;
        Log.i(TAG, "found AirScreen " + s.getServiceName() + " on port " + s.getPort());
        publish(s.getPort(), txt, sig);
    }

    private void publish(int port, Map<String, String> txt, String sig) {
        unpublish();
        NsdServiceInfo si = new NsdServiceInfo();
        si.setServiceName(name);
        si.setServiceType(TYPE);
        si.setPort(port);
        for (Map.Entry<String, String> e : txt.entrySet()) si.setAttribute(e.getKey(), e.getValue());
        reg = new NsdManager.RegistrationListener() {
            @Override public void onRegistrationFailed(NsdServiceInfo i, int err) {
                Log.w(TAG, "could not announce the screen: " + err);
                ui.post(() -> { if (reg == this) { reg = null; publishedSig = null; } });
            }
            @Override public void onUnregistrationFailed(NsdServiceInfo i, int err) { }
            @Override public void onServiceRegistered(NsdServiceInfo i) {
                Log.i(TAG, "announced as " + i.getServiceName());
            }
            @Override public void onServiceUnregistered(NsdServiceInfo i) { }
        };
        publishedSig = sig;
        publishedPort = port;
        MdnsResponder.get(app).publish(new MdnsResponder.Service(TYPE, name, port, txt));
        try {
            nsd.registerService(si, NsdManager.PROTOCOL_DNS_SD, reg);
        } catch (Exception e) {
            Log.w(TAG, "announcing the screen", e);
            reg = null;
            publishedSig = null;
        }
    }

    private void unpublish() {
        MdnsResponder.get(app).unpublish(TYPE, name);
        if (reg != null) {
            try {
                nsd.unregisterService(reg);
            } catch (Exception ignored) {
            }
            reg = null;
        }
        publishedSig = null;
    }

    /** Every 30 s: check the AirScreen receiver is alive; if it closed, withdraw the advertisement. */
    private final Runnable check = new Runnable() {
        @Override
        public void run() {
            final int port = publishedPort;
            if (publishedSig != null && port > 0) {
                new Thread(() -> {
                    boolean alive = listening(port);
                    ui.post(() -> {
                        if (!alive && publishedPort == port && publishedSig != null) {
                            Log.i(TAG, "AirScreen closed, withdrawing " + name);
                            unpublish();
                        }
                    });
                }, "mirror-check").start();
            }
            ui.postDelayed(this, CHECK_MS);
        }
    };

    private static boolean listening(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 800);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean local(InetAddress host) {
        if (host == null) return false;
        if (host.isLoopbackAddress()) return true;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a.equals(host)) return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }
}
