package com.hometv.shell;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * AirPlay audio receiver: the TV shows up in the AirPlay speaker list as «Мой ТВ».
 *
 * Implements AirPlay 1 (RAOP): the iPhone streams Apple Lossless packets over Wi-Fi.
 * We don't have Apple's FairPlay key, so we advertise an unencrypted speaker (et=0).
 * Track metadata (title, artist, album, artwork, progress) arrives alongside the audio and is
 * rendered by NowPlayingActivity. Remote play/pause and track skip are sent back to the iPhone via DACP.
 *
 * Runs in the launcher process; started by the remote helper service and by the home screen.
 * Everything is logged under the HomeTV-AirPlay tag.
 */
final class AirPlayReceiver {

    static final String TAG = "HomeTV-AirPlay";

    interface Listener {
        void onAirPlay();
    }

    private static AirPlayReceiver instance;

    static synchronized AirPlayReceiver get(Context c) {
        if (instance == null) instance = new AirPlayReceiver(c.getApplicationContext());
        return instance;
    }

    /** Whether the receiver is already running (without creating it just to check). */
    static AirPlayReceiver peek() {
        return instance;
    }

    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final AudioManager audio;
    private final DacpRemote remote;

    // on-screen state
    volatile boolean connected, playing;
    volatile String title, artist, album, device;
    volatile Bitmap art, artHaze;
    volatile int artColor = 0xFF243042;
    private volatile long posMs, posAt, durMs;
    /** The bass of what is playing, for screens that move with it. */
    final Beat beat = new Beat();

    long position() {
        long p = posMs;
        if (playing && posAt > 0) p += SystemClock.uptimeMillis() - posAt;
        if (durMs > 0 && p > durMs) p = durMs;
        return Math.max(0, p);
    }

    long duration() {
        return durMs;
    }

    void listen(Listener l) {
        listeners.addIfAbsent(l);
    }

    void unlisten(Listener l) {
        listeners.remove(l);
    }

    private void changed() {
        ui.post(() -> {
            updateMedia();
            for (Listener l : listeners) l.onAirPlay();
        });
    }

    private AirPlayReceiver(Context app) {
        this.app = app;
        audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        remote = new DacpRemote(app, ui);
    }

    private boolean started;
    private ServerSocket server;
    private NsdManager nsd;
    private volatile Session session;

    /** Whether the user has turned the receiver on: it cannot work without the key. */
    boolean isOn() {
        return AirPlayKey.exists(app);
    }

    /** Gets the key if needed and starts. The answer comes on the main thread. */
    void turnOn(Consumer done) {
        new Thread(() -> {
            boolean ok = true;
            try {
                AirPlayKey.download(app);
                start();
            } catch (Exception e) {
                Log.w(TAG, "could not get the key", e);
                EventLog.add("AirPlay", "could not get the key: " + e);
                ok = false;
            }
            final boolean result = ok;
            ui.post(() -> done.accept(result));
        }, "airplay-key").start();
    }

    /** Stops the receiver and forgets the key, so that it stays off after a restart. */
    void turnOff() {
        AirPlayKey.delete(app);
        Session playingNow = session;
        if (playingNow != null) playingNow.close();
        synchronized (this) {
            key = null;
            try {
                if (server != null) server.close();
            } catch (IOException ignored) {
            }
        }
        withdraw();
        MdnsResponder.get(app).unpublish("_raop._tcp", serviceName());
    }

    interface Consumer {
        void accept(boolean ok);
    }

    /** Does nothing until the user turns the receiver on. */
    void start() {
        synchronized (this) {
            if (started || !isOn()) return;
            started = true;
        }
        try {
            privateKey();
        } catch (Exception e) {
            Log.w(TAG, "the saved key cannot be read", e);
            AirPlayKey.delete(app);
            synchronized (this) {
                started = false;
            }
            return;
        }
        Thread t = new Thread(this::serve, "airplay-rtsp");
        t.setDaemon(true);
        t.start();
    }

    private void serve() {
        ServerSocket s = null;
        try {
            try {
                s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(5000));
            } catch (IOException busy) {
                if (s != null) s.close();
                s = new ServerSocket(0);
            }
            synchronized (this) {
                server = s;
            }
            final int port = s.getLocalPort();
            ui.post(() -> advertise(port));
            Log.i(TAG, "waiting for an iPhone on port " + port);
            while (true) {
                Socket c = s.accept();
                Thread t = new Thread(() -> new Session(c).run(), "airplay-session");
                t.setDaemon(true);
                t.start();
            }
        } catch (IOException e) {
            Log.i(TAG, "receiver stopped: " + e.getMessage());
            synchronized (this) {
                started = false;
            }
        }
    }

    private final NsdManager.RegistrationListener registration = new NsdManager.RegistrationListener() {
        @Override
        public void onRegistrationFailed(NsdServiceInfo si, int err) {
            EventLog.add("AirPlay", "could not announce on the network: " + err);
        }

        @Override
        public void onUnregistrationFailed(NsdServiceInfo si, int err) {
        }

        @Override
        public void onServiceRegistered(NsdServiceInfo si) {
            EventLog.add("AirPlay", "announced as " + si.getServiceName());
        }

        @Override
        public void onServiceUnregistered(NsdServiceInfo si) {
        }
    };

    private int port;
    private boolean advertised;

    /** Wi-Fi came back after sleep: re-advertise, otherwise the iPhone may not see the TV. */
    void readvertise() {
        if (!advertised || port == 0) return;
        withdraw();
        ui.postDelayed(() -> advertise(port), 500);
    }

    private void withdraw() {
        if (!advertised) return;
        try {
            nsd.unregisterService(registration);
        } catch (Exception ignored) {
        }
        advertised = false;
    }

    private void advertise(int port) {
        if (advertised || !isOn()) return;
        this.port = port;
        try {
            nsd = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
            NsdServiceInfo si = new NsdServiceInfo();
            si.setServiceName(serviceName());
            si.setServiceType("_raop._tcp");
            si.setPort(port);
            String[][] txt = {
                    {"txtvers", "1"}, {"ch", "2"}, {"cn", "0,1"}, {"et", "0,1"}, {"ek", "1"}, {"sv", "false"},
                    {"da", "true"}, {"sr", "44100"}, {"ss", "16"}, {"pw", "false"}, {"vn", "65537"},
                    {"tp", "UDP"}, {"md", "0,1,2"}, {"vs", "130.14"}, {"sm", "false"}, {"sf", "0x4"},
                    {"am", "HomeTV1,1"},
            };
            java.util.Map<String, String> attrs = new java.util.LinkedHashMap<>();
            for (String[] kv : txt) {
                si.setAttribute(kv[0], kv[1]);
                attrs.put(kv[0], kv[1]);
            }
            nsd.registerService(si, NsdManager.PROTOCOL_DNS_SD, registration);
            advertised = true;
            // The system mDNS reply gets lost on the TV's Wi-Fi, so we also answer directly ourselves.
            MdnsResponder.get(app).publish(new MdnsResponder.Service("_raop._tcp", serviceName(), port, attrs));
        } catch (Exception e) {
            Log.w(TAG, "announcing on the network", e);
        }
    }

    private String serviceName() {
        return deviceId() + "@" + app.getString(R.string.app_name);
    }

    /** Stable 12-hex-digit speaker ID; the iPhone uses it to recognise the speaker again. */
    private String deviceId() {
        String aid = null;
        try {
            aid = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Exception ignored) {
        }
        if (aid == null) aid = "hometv";
        long h = 1125899906842597L;
        for (int i = 0; i < aid.length(); i++) h = 31 * h + aid.charAt(i);
        h ^= h >>> 29;
        return String.format(Locale.ROOT, "%012X", (h & 0xFFFFFFFFFFFFL) | 0x020000000000L);
    }

    private java.security.PrivateKey key;

    private synchronized java.security.PrivateKey privateKey() throws Exception {
        if (key == null) key = AirPlayKey.load(app);
        return key;
    }

    /** Apple-Challenge response: the challenge + our IP + our "MAC", signed with the key. */
    private String appleResponse(String challenge, InetAddress local) {
        try {
            byte[] ch = android.util.Base64.decode(challenge, android.util.Base64.DEFAULT);
            if (ch.length > 16) return null;
            byte[] ip = local.getAddress();
            String id = deviceId();
            byte[] buf = new byte[Math.max(32, ch.length + ip.length + 6)];
            System.arraycopy(ch, 0, buf, 0, ch.length);
            System.arraycopy(ip, 0, buf, ch.length, ip.length);
            for (int i = 0; i < 6; i++) {
                buf[ch.length + ip.length + i] = (byte) Integer.parseInt(id.substring(i * 2, i * 2 + 2), 16);
            }
            java.security.Signature sig = java.security.Signature.getInstance("NONEwithRSA");
            sig.initSign(privateKey());
            sig.update(buf);
            String out = android.util.Base64.encodeToString(sig.sign(), android.util.Base64.NO_WRAP);
            int eq = out.indexOf('=');
            return eq >= 0 ? out.substring(0, eq) : out;
        } catch (Exception e) {
            Log.w(TAG, "Apple-Challenge", e);
            return null;
        }
    }

    /** One iPhone connection. Only one is active at a time: a new one closes the old one. */
    private final class Session {
        private final Socket sock;
        private OutputStream out;
        private InetAddress client;
        private int clientControlPort;
        private DatagramSocket audioSock, controlSock, timingSock;
        private AudioPlayer player;
        private Alac alac;
        private boolean pcm;
        private javax.crypto.spec.SecretKeySpec aesKey;
        private byte[] aesIv;
        private javax.crypto.Cipher aes;
        private final byte[] plain = new byte[2048];
        private volatile boolean alive = true;
        private boolean shown;
        private String activeRemote;
        private int resendSeq;

        Session(Socket sock) {
            this.sock = sock;
        }

        void run() {
            try {
                sock.setTcpNoDelay(true);
                InputStream in = new BufferedInputStream(sock.getInputStream());
                out = sock.getOutputStream();
                client = sock.getInetAddress();
                boolean local = client != null && client.isLoopbackAddress();
                if (!local) EventLog.add("AirPlay", "incoming connection from " + client);
                int requests = 0;
                while (alive) {
                    RtspRequest r = RtspRequest.read(in);
                    if (r == null) {
                        if (requests == 0 && !local) EventLog.add("AirPlay", "closed without sending anything");
                        else Log.i(TAG, "the iPhone closed the connection");
                        break;
                    }
                    if (requests++ == 0 && !local) EventLog.add("AirPlay", "first request: " + r.method + " " + r.uri
                            + " " + r.headers.get("user-agent"));
                    handle(r);
                }
            } catch (IOException e) {
                EventLog.add("AirPlay", "connection broke: " + e.getMessage());
            } finally {
                close();
            }
        }

        private void handle(RtspRequest r) throws IOException {
            Log.i(TAG, "← " + r.method + " " + r.uri + (r.body.length > 0 ? " (" + r.body.length + " bytes, "
                    + r.h("content-type") + ")" : "") + (r.h("apple-challenge") != null ? " [Apple-Challenge]" : ""));
            Log.i(TAG, "   headers " + r.headers + " from " + client);
            if (r.h("active-remote") != null) activeRemote = r.h("active-remote");
            String dacpId = r.h("dacp-id");
            String name = r.h("x-apple-client-name");
            if (name != null && !name.isEmpty()) device = name;

            StringBuilder extra = new StringBuilder();
            String challenge = r.h("apple-challenge");
            if (challenge != null) {
                String resp = appleResponse(challenge, sock.getLocalAddress());
                if (resp != null) extra.append("Apple-Response: ").append(resp).append("\r\n");
            }
            byte[] body = null;
            String type = null;
            int status = 200;
            switch (r.method) {
                case "OPTIONS":
                    extra.append("Public: ANNOUNCE, SETUP, RECORD, PAUSE, FLUSH, TEARDOWN, OPTIONS, GET_PARAMETER, SET_PARAMETER, POST, GET\r\n");
                    break;
                case "ANNOUNCE":
                    EventLog.add("AirPlay", "iPhone connecting: " + client);
                    take();
                    if (!announce(new String(r.body, StandardCharsets.UTF_8))) status = 415;
                    if (dacpId != null) remote.find(dacpId, activeRemote);
                    break;
                case "SETUP":
                    extra.append(setup(r.h("transport"))).append("Session: 1\r\n");
                    break;
                case "RECORD":
                    take();
                    if (dacpId != null) remote.find(dacpId, activeRemote);
                    record();
                    extra.append("Audio-Latency: 2205\r\n");
                    break;
                case "FLUSH":
                    if (player != null) player.flush();
                    playing = false;
                    changed();
                    break;
                case "TEARDOWN":
                    alive = false;
                    break;
                case "SET_PARAMETER":
                    parameter(r.h("content-type"), r.body);
                    break;
                case "GET_PARAMETER":
                    type = "text/parameters";
                    body = "volume: 0.000000\r\n".getBytes(StandardCharsets.US_ASCII);
                    break;
                case "GET":
                    status = 404;
                    break;
                default:
                    break; // POST /feedback and anything else: just 200 OK
            }
            StringBuilder h = new StringBuilder();
            h.append("RTSP/1.0 ").append(status).append(status == 200 ? " OK" : status == 404 ? " Not Found" : " Unsupported Media Type").append("\r\n");
            if (r.h("cseq") != null) h.append("CSeq: ").append(r.h("cseq")).append("\r\n");
            h.append("Server: AirTunes/105.1\r\n");
            h.append("Audio-Jack-Status: connected; type=analog\r\n");
            h.append(extra);
            if (body != null) {
                h.append("Content-Type: ").append(type).append("\r\n");
                h.append("Content-Length: ").append(body.length).append("\r\n");
            }
            h.append("\r\n");
            Log.i(TAG, "→ " + h.toString().replace("\r\n", " | "));
            synchronized (this) {
                out.write(h.toString().getBytes(StandardCharsets.UTF_8));
                if (body != null) out.write(body);
                out.flush();
            }
        }

        /** Make this connection the active one and close the previous one. */
        private void take() {
            Session old = session;
            if (old != null && old != this) old.close();
            session = this;
        }

        private boolean announce(String sdp) {
            int[] f = null;
            boolean encrypted = false;
            String rsaKey = null, iv = null;
            for (String line : sdp.split("\r?\n")) {
                if (line.startsWith("a=rtpmap:")) {
                    pcm = line.contains("L16");
                } else if (line.startsWith("a=fmtp:")) {
                    String[] p = line.substring(line.indexOf(' ') + 1).trim().split("\\s+");
                    f = new int[p.length];
                    for (int i = 0; i < p.length; i++) {
                        try {
                            f[i] = Integer.parseInt(p[i]);
                        } catch (NumberFormatException e) {
                            f[i] = 0;
                        }
                    }
                } else if (line.startsWith("a=rsaaeskey:")) {
                    rsaKey = line.substring(12).trim();
                } else if (line.startsWith("a=aesiv:")) {
                    iv = line.substring(8).trim();
                } else if (line.startsWith("a=fpaeskey")) {
                    encrypted = true;
                }
            }
            if (encrypted) {
                EventLog.add("AirPlay", "the iPhone wants FairPlay, which is not supported");
                return false;
            }
            aesKey = null;
            if (rsaKey != null && iv != null) {
                try {
                    javax.crypto.Cipher rsa = javax.crypto.Cipher.getInstance("RSA/ECB/OAEPPadding");
                    rsa.init(javax.crypto.Cipher.DECRYPT_MODE, privateKey());
                    byte[] k = rsa.doFinal(android.util.Base64.decode(rsaKey, android.util.Base64.DEFAULT));
                    aesIv = android.util.Base64.decode(iv, android.util.Base64.DEFAULT);
                    aesKey = new javax.crypto.spec.SecretKeySpec(k, "AES");
                    aes = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding");
                    Log.i(TAG, "audio is encrypted, key received");
                } catch (Exception e) {
                    EventLog.add("AirPlay", "could not decrypt the AES key: " + e);
                    return false;
                }
            }
            if (!pcm) {
                if (f == null || f.length < 6 || f[2] != 16) {
                    EventLog.add("AirPlay", "unknown audio format: " + sdp);
                    return false;
                }
                alac = new Alac(f[0], f[2], f[3], f[4], f[5]);
            }
            Log.i(TAG, "format: " + (pcm ? "PCM" : "Apple Lossless, " + alac.frameLength + " samples"));
            return true;
        }

        private String setup(String transport) throws IOException {
            if (transport != null) {
                for (String part : transport.split(";")) {
                    if (part.startsWith("control_port=")) clientControlPort = Integer.parseInt(part.substring(13).trim());
                }
            }
            closeSockets();
            audioSock = new DatagramSocket();
            controlSock = new DatagramSocket();
            timingSock = new DatagramSocket();
            audioSock.setReceiveBufferSize(256 * 1024);
            player = new AudioPlayer(beat, this::resend);
            receive(audioSock, false, "airplay-audio");
            receive(controlSock, true, "airplay-control");
            timing();
            return "Transport: RTP/AVP/UDP;unicast;mode=record;server_port=" + audioSock.getLocalPort()
                    + ";control_port=" + controlSock.getLocalPort() + ";timing_port=" + timingSock.getLocalPort() + "\r\n";
        }

        private void record() {
            connected = true;
            if (player != null) player.begin();
            focus(true);
            changed();
            if (!shown) {
                shown = true;
                showScreen();
            }
        }

        private void parameter(String type, byte[] body) {
            if (type == null) return;
            if (type.startsWith("text/parameters")) {
                for (String line : new String(body, StandardCharsets.UTF_8).split("\r?\n")) {
                    int c = line.indexOf(':');
                    if (c < 0) continue;
                    String k = line.substring(0, c).trim(), v = line.substring(c + 1).trim();
                    if (k.equals("volume") && player != null) {
                        try {
                            player.volume(Float.parseFloat(v));
                        } catch (NumberFormatException ignored) {
                        }
                    } else if (k.equals("progress")) {
                        String[] p = v.split("/");
                        if (p.length == 3) {
                            try {
                                long s = Long.parseLong(p[0]), cur = Long.parseLong(p[1]), e = Long.parseLong(p[2]);
                                posMs = ((cur - s) & 0xFFFFFFFFL) * 1000 / AudioPlayer.RATE;
                                durMs = ((e - s) & 0xFFFFFFFFL) * 1000 / AudioPlayer.RATE;
                                posAt = SystemClock.uptimeMillis();
                                changed();
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }
            } else if (type.startsWith("application/x-dmap-tagged")) {
                String[] tags = new String[3];
                dmap(body, 0, body.length, tags);
                if (tags[0] != null || tags[1] != null) {
                    title = tags[0];
                    artist = tags[1];
                    album = tags[2];
                    Log.i(TAG, "track: " + artist + " — " + title);
                    changed();
                }
            } else if (type.startsWith("image/")) {
                cover(type.contains("none") ? null : body);
            }
        }

        // ---- UDP: audio, retransmits, timing

        private void receive(DatagramSocket s, boolean control, String name) {
            Thread t = new Thread(() -> {
                byte[] b = new byte[2048];
                DatagramPacket p = new DatagramPacket(b, b.length);
                while (alive && !s.isClosed()) {
                    try {
                        p.setLength(b.length);
                        s.receive(p);
                    } catch (IOException e) {
                        break;
                    }
                    int len = p.getLength();
                    if (len < 4) continue;
                    if (!control && udpSeen++ == 0) EventLog.add("AirPlay", "audio packets arriving from " + p.getAddress());
                    int type = b[1] & 0x7F;
                    if (control) {
                        if (type == 0x56 && len > 16) packet(b, 4, len - 4); // retransmitted packet
                    } else if (type == 0x60) {
                        packet(b, 0, len);
                    }
                }
            }, name);
            t.setDaemon(true);
            t.setPriority(Thread.MAX_PRIORITY);
            t.start();
        }

        private void packet(byte[] b, int off, int len) {
            if (len <= 12 || player == null) return;
            int seq = ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
            short[] pcmOut = player.obtain();
            int frames;
            synchronized (plain) {
                byte[] src = b;
                int so = off + 12, n = Math.min(len - 12, plain.length);
                if (aesKey != null) {
                    // Only whole 16-byte blocks are encrypted; the tail is sent in the clear.
                    int al = n & ~0xF;
                    try {
                        aes.init(javax.crypto.Cipher.DECRYPT_MODE, aesKey, new javax.crypto.spec.IvParameterSpec(aesIv));
                        if (al > 0) aes.doFinal(b, so, al, plain, 0);
                    } catch (Exception e) {
                        player.recycle(pcmOut);
                        if (bad++ == 0) Log.w(TAG, "could not decrypt a packet", e);
                        return;
                    }
                    System.arraycopy(b, so + al, plain, al, n - al);
                    src = plain;
                    so = 0;
                }
                if (pcm) {
                    frames = Math.min(n / 4, pcmOut.length / 2);
                    for (int i = 0, j = so; i < frames * 2; i++, j += 2) {
                        pcmOut[i] = (short) (((src[j] & 0xFF) << 8) | (src[j + 1] & 0xFF));
                    }
                } else {
                    frames = alac.decode(src, so, n, pcmOut);
                }
            }
            if (frames <= 0) {
                player.recycle(pcmOut);
                bad++;
                if (bad == 1 || bad % 500 == 0) Log.w(TAG, "could not decode packet " + seq + " (total " + bad + ")");
                return;
            }
            player.put(seq, pcmOut, frames);
            if (!playing) {
                EventLog.add("AirPlay", "audio playing (" + (title == null || title.isEmpty() ? "untitled" : title) + ")");
                playing = true;
                posAt = SystemClock.uptimeMillis();
                changed();
            }
        }

        private int bad;
        private volatile int udpSeen;

        /** Ask the iPhone to resend lost packets. */
        void resend(int first, int count) {
            DatagramSocket s = controlSock;
            if (s == null || clientControlPort <= 0) return;
            resendSeq = (resendSeq + 1) & 0xFFFF;
            byte[] m = {(byte) 0x80, (byte) 0xD5, (byte) (resendSeq >> 8), (byte) resendSeq,
                    (byte) (first >> 8), (byte) first, (byte) (count >> 8), (byte) count};
            try {
                s.send(new DatagramPacket(m, m.length, client, clientControlPort));
            } catch (IOException ignored) {
            }
        }

        /** Timing sync: reply with our clock (NTP format). */
        private void timing() {
            DatagramSocket s = timingSock;
            Thread t = new Thread(() -> {
                byte[] b = new byte[128];
                DatagramPacket p = new DatagramPacket(b, b.length);
                while (alive && !s.isClosed()) {
                    try {
                        p.setLength(b.length);
                        s.receive(p);
                        if (p.getLength() < 32 || (b[1] & 0x7F) != 0x52) continue;
                        byte[] r = new byte[32];
                        r[0] = (byte) 0x80;
                        r[1] = (byte) 0xD3;
                        r[3] = 0x07;
                        System.arraycopy(b, 24, r, 8, 8);
                        ntp(r, 16);
                        ntp(r, 24);
                        s.send(new DatagramPacket(r, r.length, p.getAddress(), p.getPort()));
                    } catch (IOException e) {
                        break;
                    }
                }
            }, "airplay-timing");
            t.setDaemon(true);
            t.start();
        }

        void close() {
            alive = false;
            if (player != null) player.stop();
            closeSockets();
            try {
                sock.close();
            } catch (IOException ignored) {
            }
            if (session == this) {
                session = null;
                connected = false;
                playing = false;
                focus(false);
                changed();
                EventLog.add("AirPlay", "iPhone disconnected");
            }
        }

        private void closeSockets() {
            if (audioSock != null) audioSock.close();
            if (controlSock != null) controlSock.close();
            if (timingSock != null) timingSock.close();
        }
    }

    private static void ntp(byte[] b, int off) {
        long ms = System.currentTimeMillis();
        long sec = ms / 1000 + 2208988800L;
        long frac = ((ms % 1000) << 32) / 1000;
        for (int i = 0; i < 4; i++) b[off + i] = (byte) (sec >>> (24 - 8 * i));
        for (int i = 0; i < 4; i++) b[off + 4 + i] = (byte) (frac >>> (24 - 8 * i));
    }

    /** Title, artist and album from a DMAP message (as in iTunes). */
    private static void dmap(byte[] b, int off, int end, String[] tags) {
        while (off + 8 <= end) {
            String tag = new String(b, off, 4, StandardCharsets.US_ASCII);
            int len = ((b[off + 4] & 0xFF) << 24) | ((b[off + 5] & 0xFF) << 16) | ((b[off + 6] & 0xFF) << 8) | (b[off + 7] & 0xFF);
            int data = off + 8;
            if (len < 0 || data + len > end) return;
            switch (tag) {
                case "mlit":
                case "cmst":
                case "mdcl":
                    dmap(b, data, data + len, tags);
                    break;
                case "minm":
                    tags[0] = new String(b, data, len, StandardCharsets.UTF_8);
                    break;
                case "asar":
                    tags[1] = new String(b, data, len, StandardCharsets.UTF_8);
                    break;
                case "asal":
                    tags[2] = new String(b, data, len, StandardCharsets.UTF_8);
                    break;
                default:
                    break;
            }
            off = data + len;
        }
    }

    /** Artwork: scale down to a sensible size and pick a background colour from it. */
    private void cover(byte[] data) {
        if (data == null || data.length == 0) {
            art = null;
            artHaze = null;
            changed();
            return;
        }
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= 600) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (b == null) return;
            Bitmap one = Covers.shrink(b, 1);
            float[] hsv = new float[3];
            Color.colorToHSV(one.getPixel(0, 0), hsv);
            hsv[1] = Math.min(1f, hsv[1] * 1.15f);
            hsv[2] = Math.max(0.32f, Math.min(0.62f, hsv[2]));
            artColor = Color.HSVToColor(hsv);
            art = b;
            artHaze = Covers.haze(b);
            changed();
        } catch (OutOfMemoryError | RuntimeException e) {
            Log.w(TAG, "could not read the cover", e);
        }
    }

    private void showScreen() {
        ui.post(() -> {
            try {
                app.startActivity(new Intent(app, NowPlayingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                Log.w(TAG, "now-playing screen", e);
            }
        });
    }

    void openScreen() {
        showScreen();
    }

    /** Send a DACP command to the iPhone: play, pause, nextitem, previtem, volumeup, volumedown. */
    void command(String cmd) {
        remote.send(cmd);
    }

    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {
        // Another app on the TV started playing: ask the iPhone to pause.
        if (change == AudioManager.AUDIOFOCUS_LOSS && connected && playing) command("pause");
    };

    @SuppressWarnings("deprecation")
    private void focus(boolean on) {
        try {
            if (on) audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            else audio.abandonAudioFocus(focusListener);
        } catch (Exception ignored) {
        }
    }

    private MediaSession media;

    private void updateMedia() {
        try {
            if (media == null) {
                if (!connected) return;
                media = new MediaSession(app, "AirPlay");
                media.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
                media.setCallback(new MediaSession.Callback() {
                    @Override
                    public void onPlay() {
                        command("play");
                    }

                    @Override
                    public void onPause() {
                        command("pause");
                    }

                    @Override
                    public void onStop() {
                        command("pause");
                    }

                    @Override
                    public void onSkipToNext() {
                        command("nextitem");
                    }

                    @Override
                    public void onSkipToPrevious() {
                        command("previtem");
                    }

                    @Override
                    public void onFastForward() {
                        command("nextitem");
                    }

                    @Override
                    public void onRewind() {
                        command("previtem");
                    }
                });
            }
            media.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                            | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_STOP)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, position(), playing ? 1f : 0f)
                    .build());
            MediaMetadata.Builder m = new MediaMetadata.Builder();
            if (title != null) m.putString(MediaMetadata.METADATA_KEY_TITLE, title);
            if (artist != null) m.putString(MediaMetadata.METADATA_KEY_ARTIST, artist);
            if (album != null) m.putString(MediaMetadata.METADATA_KEY_ALBUM, album);
            if (durMs > 0) m.putLong(MediaMetadata.METADATA_KEY_DURATION, durMs);
            media.setMetadata(m.build());
            media.setActive(connected);
        } catch (Exception e) {
            Log.w(TAG, "media buttons", e);
        }
    }
}
