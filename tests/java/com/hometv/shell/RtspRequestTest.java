package com.hometv.shell;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** RTSP framing as an iPhone sends it: CRLF lines, mixed-case headers, a body sized by Content-Length. */
public final class RtspRequestTest {

    public static void main(String[] args) throws IOException {
        InputStream in = stream("\r\nANNOUNCE rtsp://10.0.0.5/1234 RTSP/1.0\r\nCSeq: 3\r\n"
                + "Content-Length: 5\r\nActive-Remote:  42 \r\n\r\nv=0\r\n"
                + "OPTIONS * RTSP/1.0\nCSeq: 4\n\n");
        RtspRequest r = RtspRequest.read(in);
        check("ANNOUNCE".equals(r.method) && "rtsp://10.0.0.5/1234".equals(r.uri), "request line");
        check("3".equals(r.h("cseq")) && "42".equals(r.h("active-remote")), "headers are trimmed and lower-cased");
        check("v=0\r\n".equals(new String(r.body, StandardCharsets.UTF_8)), "body");
        RtspRequest next = RtspRequest.read(in);
        check("OPTIONS".equals(next.method) && "4".equals(next.h("cseq")) && next.body.length == 0,
                "second request on the same connection, bare LF");
        check(RtspRequest.read(in) == null, "end of stream");

        fails("SET_PARAMETER * RTSP/1.0\r\nContent-Length: 10\r\n\r\nshort", "body cut short");
        fails("SET_PARAMETER * RTSP/1.0\r\nContent-Length: 99999999\r\n\r\n", "oversized body");
        fails("SET_PARAMETER * RTSP/1.0\r\nContent-Length: -1\r\n\r\n", "negative length");
        System.out.println("RTSP requests: ok");
    }

    static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    static void fails(String text, String what) {
        try {
            RtspRequest.read(stream(text));
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("should reject: " + what);
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
