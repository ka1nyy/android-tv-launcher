package com.hometv.shell;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Minimal Bonjour (mDNS) responder so iPhones and Macs can find the TV.
 *
 * Why: this TV's Wi-Fi chip (AIC8800) never transmits packets to the mDNS multicast group
 * 224.0.0.251 (other groups work, this one doesn't). The system mdnsd replies exactly there,
 * so the reply is lost: «Мой ТВ» stays in the list (the iPhone caches it) but connecting fails.
 * We listen to the same queries and answer the sender directly via unicast, which gets through.
 * iPhones accept unicast answers to queries with the QU bit set, which they use for the first
 * queries when the AirPlay list is opened and when a device is tapped.
 *
 * The system NsdManager registration stays; it doesn't interfere.
 * Cost: one thread blocked on receive; we only answer queries about our own names.
 */
final class MdnsResponder {

    private static final String TAG = "HomeTV-Bonjour";
    private static final int PORT = 5353;
    private static final int PTR = 12, TXT = 16, SRV = 33, A = 1, ANY = 255;
    private static final int TTL_HOST = 120, TTL_SERVICE = 4500;

    static final class Service {
        final String type;      // "_raop._tcp"
        final String instance;  // e.g. "XXXXXXXXXXXX@My TV"
        final int port;
        final byte[] txt;

        Service(String type, String instance, int port, Map<String, String> attrs) {
            this.type = type;
            this.instance = instance;
            this.port = port;
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            for (Map.Entry<String, String> e : attrs.entrySet()) {
                byte[] kv = (e.getKey() + "=" + e.getValue()).getBytes(StandardCharsets.UTF_8);
                b.write(Math.min(255, kv.length));
                b.write(kv, 0, Math.min(255, kv.length));
            }
            txt = b.toByteArray();
        }

        String typeName() {
            return type + ".local";
        }

        String fullName() {
            return instance + "." + type + ".local";
        }
    }

    private static MdnsResponder instance;

    static synchronized MdnsResponder get(Context c) {
        if (instance == null) instance = new MdnsResponder(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final List<Service> services = new CopyOnWriteArrayList<>();
    /** The TV's own host name; the system "Android.local" is answered too. */
    private final String host;
    private boolean started;
    private volatile int answered;

    private MdnsResponder(Context app) {
        this.app = app;
        String id = Integer.toHexString(app.getPackageName().hashCode() ^ android.os.Build.SERIAL.hashCode());
        host = "HomeTV-" + id.toUpperCase(Locale.ROOT) + ".local";
    }

    void publish(Service s) {
        for (Service old : services) {
            if (old.fullName().equalsIgnoreCase(s.fullName())) services.remove(old);
        }
        services.add(s);
        start();
    }

    void unpublish(String type, String instanceName) {
        for (Service old : services) {
            if (old.type.equals(type) && old.instance.equals(instanceName)) services.remove(old);
        }
    }

    private synchronized void start() {
        if (started) return;
        started = true;
        Thread t = new Thread(this::run, "bonjour");
        t.setDaemon(true);
        t.start();
    }

    private void run() {
        WifiManager.MulticastLock lock = null;
        try {
            WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            lock = wm.createMulticastLock("hometv-bonjour");
            lock.setReferenceCounted(false);
            lock.acquire();
        } catch (Exception e) {
            Log.w(TAG, "no MulticastLock", e);
        }
        while (true) {
            MulticastSocket s = null;
            try {
                s = new MulticastSocket(null);
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(PORT));
                NetworkInterface ni = wifi();
                InetSocketAddress group = new InetSocketAddress(InetAddress.getByName("224.0.0.251"), PORT);
                s.joinGroup(group, ni);
                try {
                    s.joinGroup(new InetSocketAddress(InetAddress.getByName("ff02::fb"), PORT), ni);
                } catch (Exception ignored) {
                }
                s.setSoTimeout(60_000);
                EventLog.add("Bonjour", "answering iPhones directly as " + host);
                byte[] buf = new byte[9000];
                long checkAt = System.currentTimeMillis() + 60_000;
                while (true) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try {
                        s.receive(p);
                        handle(s, p);
                    } catch (java.net.SocketTimeoutException quiet) {
                        // timeout: just check the network hasn't changed
                    }
                    if (System.currentTimeMillis() > checkAt) {
                        checkAt = System.currentTimeMillis() + 60_000;
                        NetworkInterface now = wifi();
                        if (now == null || ni == null || !now.getName().equals(ni.getName()) || ipv4() == null) break;
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "receiver stopped: " + e);
            } finally {
                if (s != null) s.close();
            }
            try {
                Thread.sleep(5000); // Wi-Fi dropped (TV went to sleep): retry
            } catch (InterruptedException e) {
                break;
            }
        }
        if (lock != null && lock.isHeld()) lock.release();
    }

    // query parsing
    private void handle(MulticastSocket s, DatagramPacket p) {
        byte[] d = p.getData();
        int len = p.getLength();
        if (len < 12 || services.isEmpty()) return;
        int flags = u16(d, 2);
        if ((flags & 0x8000) != 0) return; // someone's response, not a query
        if (u16(d, 8) > 0) return;          // name probe before announcement: don't interfere
        if (isOwn(p.getAddress())) return;  // this TV's own system mdnsd
        int qd = u16(d, 4);
        int[] at = {12};
        List<String[]> qs = new ArrayList<>();
        int qEnd = 12;
        try {
            for (int i = 0; i < qd; i++) {
                String name = readName(d, len, at);
                int type = u16(d, at[0]);
                at[0] += 4;
                qs.add(new String[]{name, String.valueOf(type)});
            }
            qEnd = at[0];
        } catch (Exception bad) {
            return;
        }

        Answer ans = new Answer();
        for (String[] q : qs) answer(q[0], Integer.parseInt(q[1]), ans);
        if (ans.answers.isEmpty()) return;

        boolean legacy = p.getPort() != PORT;
        try {
            byte[] out = ans.build(legacy ? u16(d, 0) : 0, legacy ? java.util.Arrays.copyOfRange(d, 12, qEnd) : null,
                    legacy ? qd : 0, legacy);
            s.send(new DatagramPacket(out, out.length, p.getAddress(), p.getPort()));
            if (answered++ < 20 || answered % 100 == 0) {
                Log.i(TAG, "answered " + p.getAddress().getHostAddress() + " about " + qs.get(0)[0]);
            }
        } catch (Exception e) {
            Log.w(TAG, "answer not sent: " + e);
        }
    }

    private void answer(String name, int type, Answer a) {
        InetAddress ip = ipv4();
        if ("_services._dns-sd._udp.local".equalsIgnoreCase(name) && (type == PTR || type == ANY)) {
            for (Service s : services) a.ptr(name, s.typeName());
            return;
        }
        for (Service s : services) {
            if (s.typeName().equalsIgnoreCase(name) && (type == PTR || type == ANY)) {
                a.ptr(name, s.fullName());
                a.extra(s, ip, host);
            } else if (s.fullName().equalsIgnoreCase(name)) {
                if (type == SRV || type == ANY) a.srv(s, host);
                if (type == TXT || type == ANY) a.txt(s);
                if (ip != null) a.addr(host, ip, true);
            }
        }
        if (ip != null && (type == A || type == ANY)
                && (host.equalsIgnoreCase(name) || "Android.local".equalsIgnoreCase(name))) {
            a.addr(name, ip, false);
        }
    }

    /** Response: answer records plus additional records (so the iPhone doesn't need to ask again). */
    private static final class Answer {
        final List<byte[]> answers = new ArrayList<>(), additional = new ArrayList<>();
        private final List<String> keys = new ArrayList<>();
        private boolean legacyTtl;

        void ptr(String name, String target) {
            add(answers, "ptr " + name + target, rr(name, PTR, false, TTL_SERVICE, name(target)));
        }

        void srv(Service s, String host) {
            byte[] h = name(host);
            byte[] r = new byte[6 + h.length];
            r[4] = (byte) (s.port >> 8);
            r[5] = (byte) s.port;
            System.arraycopy(h, 0, r, 6, h.length);
            add(answers, "srv " + s.fullName(), rr(s.fullName(), SRV, true, TTL_HOST, r));
        }

        void txt(Service s) {
            add(answers, "txt " + s.fullName(), rr(s.fullName(), TXT, true, TTL_SERVICE, s.txt.length == 0 ? new byte[1] : s.txt));
        }

        void addr(String name, InetAddress ip, boolean asExtra) {
            add(asExtra ? additional : answers, "a " + name, rr(name, A, true, TTL_HOST, ip.getAddress()));
        }

        void extra(Service s, InetAddress ip, String host) {
            byte[] h = name(host);
            byte[] r = new byte[6 + h.length];
            r[4] = (byte) (s.port >> 8);
            r[5] = (byte) s.port;
            System.arraycopy(h, 0, r, 6, h.length);
            add(additional, "srv " + s.fullName(), rr(s.fullName(), SRV, true, TTL_HOST, r));
            add(additional, "txt " + s.fullName(), rr(s.fullName(), TXT, true, TTL_SERVICE, s.txt.length == 0 ? new byte[1] : s.txt));
            if (ip != null) add(additional, "a " + host, rr(host, A, true, TTL_HOST, ip.getAddress()));
        }

        private void add(List<byte[]> to, String key, byte[] rec) {
            if (keys.contains(key)) return;
            keys.add(key);
            to.add(rec);
        }

        byte[] build(int id, byte[] questions, int qd, boolean legacy) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            put16(b, id);
            put16(b, 0x8400); // response, authoritative
            put16(b, qd);
            put16(b, answers.size());
            put16(b, 0);
            put16(b, additional.size());
            if (questions != null) b.write(questions, 0, questions.length);
            for (byte[] r : answers) write(b, r, legacy);
            for (byte[] r : additional) write(b, r, legacy);
            return b.toByteArray();
        }

        /** For legacy unicast queries (source port != 5353): TTL at most 10 s, no cache-flush bit. */
        private static void write(ByteArrayOutputStream b, byte[] r, boolean legacy) {
            if (legacy) {
                r = r.clone();
                int at = nameEnd(r);
                r[at + 2] &= 0x7F;
                r[at + 4] = 0;
                r[at + 5] = 0;
                r[at + 6] = 0;
                r[at + 7] = 10;
            }
            b.write(r, 0, r.length);
        }

        private static int nameEnd(byte[] r) {
            int i = 0;
            while (r[i] != 0) i += (r[i] & 0xFF) + 1;
            return i + 1;
        }

        private static byte[] rr(String name, int type, boolean unique, int ttl, byte[] data) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] n = name(name);
            b.write(n, 0, n.length);
            put16(b, type);
            put16(b, unique ? 0x8001 : 0x0001); // 0x8000 is cache-flush: makes the iPhone drop a stale address
            put16(b, ttl >>> 16);
            put16(b, ttl & 0xFFFF);
            put16(b, data.length);
            b.write(data, 0, data.length);
            return b.toByteArray();
        }
    }

    // helpers
    static byte[] name(String dotted) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        // Instance names may contain dots only in the first label; ours have none.
        for (String label : dotted.split("\\.")) {
            if (label.isEmpty()) continue;
            byte[] l = label.getBytes(StandardCharsets.UTF_8);
            b.write(Math.min(63, l.length));
            b.write(l, 0, Math.min(63, l.length));
        }
        b.write(0);
        return b.toByteArray();
    }

    static String readName(byte[] d, int len, int[] at) {
        StringBuilder sb = new StringBuilder();
        int i = at[0], jumps = 0;
        boolean jumped = false;
        while (true) {
            if (i >= len) throw new IllegalArgumentException();
            int l = d[i] & 0xFF;
            if (l == 0) {
                i++;
                break;
            }
            if ((l & 0xC0) == 0xC0) {
                if (i + 1 >= len || ++jumps > 20) throw new IllegalArgumentException();
                int ptr = ((l & 0x3F) << 8) | (d[i + 1] & 0xFF);
                if (!jumped) at[0] = i + 2;
                jumped = true;
                i = ptr;
                continue;
            }
            if (i + 1 + l > len) throw new IllegalArgumentException();
            if (sb.length() > 0) sb.append('.');
            sb.append(new String(d, i + 1, l, StandardCharsets.UTF_8));
            i += l + 1;
        }
        if (!jumped) at[0] = i;
        return sb.toString();
    }

    private static int u16(byte[] d, int i) {
        return ((d[i] & 0xFF) << 8) | (d[i + 1] & 0xFF);
    }

    private static void put16(ByteArrayOutputStream b, int v) {
        b.write((v >> 8) & 0xFF);
        b.write(v & 0xFF);
    }

    private static boolean isOwn(InetAddress a) {
        try {
            return a.isLoopbackAddress() || NetworkInterface.getByInetAddress(a) != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static NetworkInterface wifi() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return ni;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static InetAddress ipv4() {
        NetworkInterface ni = wifi();
        if (ni == null) return null;
        for (InetAddress a : Collections.list(ni.getInetAddresses())) {
            if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a;
        }
        return null;
    }
}
