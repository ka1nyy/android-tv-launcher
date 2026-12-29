package com.hometv.shell;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** One RTSP request from the iPhone: request line, headers (keys lower-cased) and body. */
final class RtspRequest {
    String method, uri;
    final Map<String, String> headers = new HashMap<>();
    byte[] body = new byte[0];

    String h(String name) {
        return headers.get(name);
    }

    /** Reads the next request, skipping blank lines; null at end of stream. */
    static RtspRequest read(InputStream in) throws IOException {
        String line;
        do {
            line = readLine(in);
            if (line == null) return null;
        } while (line.isEmpty());
        RtspRequest r = new RtspRequest();
        String[] parts = line.split(" ");
        r.method = parts[0];
        r.uri = parts.length > 1 ? parts[1] : "";
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            int c = line.indexOf(':');
            if (c > 0) r.headers.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT), line.substring(c + 1).trim());
        }
        String len = r.h("content-length");
        if (len != null) {
            int n = Integer.parseInt(len.trim());
            if (n < 0 || n > 8 << 20) throw new IOException("request body " + n);
            r.body = new byte[n];
            int got = 0;
            while (got < n) {
                int k = in.read(r.body, got, n - got);
                if (k < 0) throw new IOException("unexpected end");
                got += k;
            }
        }
        return r;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("line too long");
        }
        if (c < 0 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}
