package com.hometv.shell;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.util.Log;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Sends the remote's play, pause and skip keys back to the iPhone over DACP. The iPhone names
 * its control port in the RTSP headers; we find that port with DNS-SD and send plain HTTP GETs.
 */
final class DacpRemote {
    private static final String SERVICE = "iTunes_Ctrl_";

    private final Handler ui;
    private final NsdManager nsd;
    private volatile String remoteHost, activeRemote;
    private volatile int remotePort;
    private String remoteFor;
    private NsdManager.DiscoveryListener discovery;

    DacpRemote(Context app, Handler ui) {
        this.ui = ui;
        nsd = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
    }

    /** The iPhone listens for commands as «iTunes_Ctrl_<id>»; resolve it on the network. */
    void find(String id, String active) {
        activeRemote = active;
        ui.post(() -> {
            if (id.equals(remoteFor) && remotePort > 0) return;
            remoteFor = id;
            remotePort = 0;
            stopDiscovery();
            discovery = new NsdManager.DiscoveryListener() {
                @Override
                public void onStartDiscoveryFailed(String t, int err) {
                    Log.w(AirPlayReceiver.TAG, "looking for the iPhone remote: " + err);
                }

                @Override
                public void onStopDiscoveryFailed(String t, int err) {
                }

                @Override
                public void onDiscoveryStarted(String t) {
                }

                @Override
                public void onDiscoveryStopped(String t) {
                }

                @Override
                public void onServiceFound(NsdServiceInfo si) {
                    if (!isRemoteOf(id, si.getServiceName())) return;
                    nsd.resolveService(si, new NsdManager.ResolveListener() {
                        @Override
                        public void onResolveFailed(NsdServiceInfo s, int err) {
                            Log.w(AirPlayReceiver.TAG, "iPhone remote address: " + err);
                        }

                        @Override
                        public void onServiceResolved(NsdServiceInfo s) {
                            remoteHost = s.getHost().getHostAddress();
                            remotePort = s.getPort();
                            Log.i(AirPlayReceiver.TAG, "iPhone remote: " + remoteHost + ":" + remotePort);
                            ui.post(DacpRemote.this::stopDiscovery);
                        }
                    });
                }

                @Override
                public void onServiceLost(NsdServiceInfo si) {
                }
            };
            try {
                nsd.discoverServices("_dacp._tcp", NsdManager.PROTOCOL_DNS_SD, discovery);
            } catch (Exception e) {
                discovery = null;
            }
        });
    }

    /** The two spellings of an id may differ in leading zeros. */
    static boolean isRemoteOf(String id, String service) {
        String zeros = "^0+(?=.)";
        return service.startsWith(SERVICE)
                && service.substring(SERVICE.length()).replaceFirst(zeros, "").equalsIgnoreCase(id.replaceFirst(zeros, ""));
    }

    private void stopDiscovery() {
        if (discovery == null) return;
        try {
            nsd.stopServiceDiscovery(discovery);
        } catch (Exception ignored) {
        }
        discovery = null;
    }

    /** Send a DACP command: play, pause, playpause, nextitem, previtem, volumeup, volumedown. */
    void send(String cmd) {
        final String host = remoteHost, active = activeRemote;
        final int port = remotePort;
        if (host == null || port <= 0 || active == null) {
            Log.w(AirPlayReceiver.TAG, "command " + cmd + ": the iPhone is not found on the network yet");
            return;
        }
        Thread t = new Thread(() -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, port), 2000);
                s.setSoTimeout(3000);
                String req = "GET /ctrl-int/1/" + cmd + " HTTP/1.1\r\nHost: " + host + "\r\nActive-Remote: " + active + "\r\n\r\n";
                s.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
                byte[] b = new byte[64];
                int n = s.getInputStream().read(b);
                Log.i(AirPlayReceiver.TAG, "command " + cmd + ": " + (n > 0 ? new String(b, 0, Math.min(n, 20), StandardCharsets.US_ASCII).trim() : "no answer"));
            } catch (IOException e) {
                Log.w(AirPlayReceiver.TAG, "command " + cmd + ": " + e.getMessage());
            }
        }, "airplay-dacp");
        t.setDaemon(true);
        t.start();
    }
}
