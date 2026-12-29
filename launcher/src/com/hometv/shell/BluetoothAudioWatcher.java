package com.hometv.shell;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

/**
 * Detects which Bluetooth audio device is connected: a phone playing music to the TV, or
 * headphones/speakers. The remote doesn't count, as it doesn't connect as an audio device.
 * Only active while the home screen is visible.
 *
 * Android 12+ requires the "nearby devices" permission; tools/tv.py install grants it.
 * Without it the tile simply keeps its «Bluetooth» label.
 */
final class BluetoothAudioWatcher implements BluetoothProfile.ServiceListener {

    interface Listener {
        /** name == null: nothing connected. */
        void onBluetooth(String name);
    }

    /**
     * 11 is the A2DP sink profile (the TV receives audio from a phone like a speaker; older
     * Android has no public constant for it); the other two are headphones/speakers connected to the TV.
     */
    private static final int[] PROFILES = {11, BluetoothProfile.A2DP, BluetoothProfile.HEADSET};

    private final Context ctx;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final BluetoothProfile[] proxies = new BluetoothProfile[PROFILES.length];
    private BluetoothAdapter adapter;
    private boolean started, listening;
    private String last;

    private final Runnable refresh = this::refresh;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            // The connect broadcast arrives slightly before the device appears in the connected list.
            ui.removeCallbacks(refresh);
            ui.postDelayed(refresh, 800);
        }
    };

    BluetoothAudioWatcher(Context ctx, Listener listener) {
        this.ctx = ctx;
        this.listener = listener;
    }

    void start() {
        if (started) return;
        started = true;
        try {
            adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) return;
            IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                // Connection broadcasts come from the privileged Bluetooth process.
                ctx.registerReceiver(receiver, f, android.Manifest.permission.BLUETOOTH_CONNECT,
                        null, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, f);
            }
            listening = true;
            for (int profile : PROFILES) {
                try {
                    adapter.getProfileProxy(ctx, this, profile);
                } catch (RuntimeException e) {
                    // Some firmwares lack a profile (no A2DP sink on CVTE); the others still report.
                    android.util.Log.w("HomeTV-Bluetooth", "profile " + profile + " unavailable: " + e);
                }
            }
        } catch (RuntimeException e) {
            // No BLUETOOTH_CONNECT grant (Android 12+) or a broken stack: the Bluetooth row stays empty.
            android.util.Log.w("HomeTV-Bluetooth", "Bluetooth unavailable", e);
        }
        // If no Bluetooth profile proxy answered (Bluetooth is off), clear the stale name.
        ui.postDelayed(refresh, 1500);
    }

    void stop() {
        if (!started) return;
        started = false;
        ui.removeCallbacks(refresh);
        if (listening) {
            listening = false;
            try {
                ctx.unregisterReceiver(receiver);
            } catch (Throwable ignored) {
            }
        }
        for (int i = 0; i < proxies.length; i++) {
            if (proxies[i] != null && adapter != null) {
                try {
                    adapter.closeProfileProxy(PROFILES[i], proxies[i]);
                } catch (Throwable ignored) {
                }
            }
            proxies[i] = null;
        }
    }

    @Override
    public void onServiceConnected(int profile, BluetoothProfile proxy) {
        for (int i = 0; i < PROFILES.length; i++) {
            if (PROFILES[i] != profile) continue;
            if (started) {
                proxies[i] = proxy;
            } else if (adapter != null) { // result arrived after we left the screen
                try {
                    adapter.closeProfileProxy(profile, proxy);
                } catch (Throwable ignored) {
                }
            }
        }
        refresh();
    }

    @Override
    public void onServiceDisconnected(int profile) {
        for (int i = 0; i < PROFILES.length; i++) {
            if (PROFILES[i] == profile) proxies[i] = null;
        }
        refresh();
    }

    private void refresh() {
        if (!started) return;
        String name = null;
        try {
            for (BluetoothProfile p : proxies) {
                if (p == null) continue;
                for (BluetoothDevice d : p.getConnectedDevices()) {
                    if (!TextUtils.isEmpty(d.getName())) {
                        name = d.getName();
                        break;
                    }
                }
                if (name != null) break;
            }
        } catch (Throwable ignored) {
            // no permission or Bluetooth service unavailable
        }
        if (!TextUtils.equals(name, last)) {
            last = name;
            listener.onBluetooth(name);
        }
    }
}
