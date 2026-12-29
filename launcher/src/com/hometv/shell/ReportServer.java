package com.hometv.shell;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Serves the TV report to a computer on the same LAN over plain HTTP: GET / for the report,
 * /file?path and /ls?path for firmware files, /get?path for a whole file. Read-only, and it
 * runs only while the Service screen is open.
 */
final class ReportServer {
    static final int PORT = 8765;

    private final DeviceReport report;
    private final Runnable onRead;
    private ServerSocket server;

    /** onRead runs on the server thread after each successful text answer. */
    ReportServer(DeviceReport report, Runnable onRead) {
        this.report = report;
        this.onRead = onRead;
    }

    /** Opens the port; false if it is taken. */
    boolean start() {
        try {
            server = new ServerSocket(PORT);
        } catch (Exception e) {
            return false;
        }
        final ServerSocket listening = server;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!listening.isClosed()) {
                    try {
                        answer(listening.accept());
                    } catch (Exception ignored) {
                    }
                }
            }
        }, "report-server");
        t.setDaemon(true);
        t.start();
        return true;
    }

    void close() {
        try {
            if (server != null) server.close();
        } catch (Exception ignored) {
        }
    }

    private void answer(Socket peer) {
        try {
            peer.setSoTimeout(4000);
            BufferedReader in = new BufferedReader(new InputStreamReader(peer.getInputStream(), "UTF-8"));
            String first = in.readLine();
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                // request headers are not needed
            }
            boolean wanted = first != null && first.startsWith("GET / ");
            String text;
            if (first != null && first.startsWith("GET /get?")) {
                // Read-only: a whole file as-is (e.g. the factory app), no size limit.
                String path = java.net.URLDecoder.decode(first.substring(9, first.lastIndexOf(' ')), "UTF-8");
                if (firmwarePath(path)) {
                    sendFile(peer, path);
                    return;
                }
                wanted = true;
                text = FIRMWARE_ONLY;
            } else if (wanted) {
                text = report.text();
            } else if (first != null && first.startsWith("GET /file?")) {
                // Read-only, a single config file: /file?/vendor/cusdata/...
                wanted = true;
                String path = java.net.URLDecoder.decode(first.substring(10, first.lastIndexOf(' ')), "UTF-8");
                text = firmwarePath(path) ? readSmall(path) : FIRMWARE_ONLY;
            } else if (first != null && first.startsWith("GET /ls?")) {
                wanted = true;
                String path = java.net.URLDecoder.decode(first.substring(8, first.lastIndexOf(' ')), "UTF-8");
                text = firmwarePath(path) ? DeviceInfo.run("ls", "-l", path) : FIRMWARE_ONLY;
            } else {
                text = "Only GET /, /file?path, /ls?path\n";
            }
            byte[] body = text.getBytes("UTF-8");
            OutputStream out = peer.getOutputStream();
            out.write(("HTTP/1.1 " + (wanted ? "200 OK" : "404 Not Found")
                    + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: " + body.length
                    + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            out.write(body);
            out.flush();
            if (wanted) onRead.run();
        } catch (Exception ignored) {
        } finally {
            try {
                peer.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void sendFile(Socket peer, String path) throws java.io.IOException {
        peer.setSoTimeout(0);
        OutputStream out = peer.getOutputStream();
        java.io.File f = new java.io.File(path);
        if (!f.isFile() || !f.canRead()) {
            byte[] body = ("cannot read: " + path + "\n").getBytes("UTF-8");
            out.write(("HTTP/1.1 404 Not Found\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                    + body.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            out.write(body);
            out.flush();
            return;
        }
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: " + f.length()
                + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        out.flush();
    }

    private static final String FIRMWARE_ONLY = "System partitions only: /vendor, /system, /odm, /product, /proc, /sys\n";

    /**
     * The report port is open to the whole home network and has no password, so it serves only
     * firmware partitions and kernel state, never user data under /data, /sdcard or /storage.
     */
    static boolean firmwarePath(String path) {
        if (path.contains("..")) return false;
        for (String root : new String[] {"/vendor", "/system", "/odm", "/product", "/proc", "/sys"}) {
            if (path.equals(root) || path.startsWith(root + "/")) return true;
        }
        return false;
    }

    private static String readSmall(String path) {
        StringBuilder o = new StringBuilder();
        try {
            java.io.File f = new java.io.File(path);
            if (f.length() > 512 * 1024) return "too large: " + f.length() + "\n";
            BufferedReader in = new BufferedReader(new FileReader(f));
            String line;
            while ((line = in.readLine()) != null) o.append(line).append('\n');
            in.close();
        } catch (Exception e) {
            o.append("? ").append(e.getMessage()).append('\n');
        }
        return o.toString();
    }
}
