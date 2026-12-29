package com.hometv.shell;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The AirPort Express key that open-source AirPlay receivers use. The iPhone checks the speaker
 * with it and encrypts the session's AES key for it.
 *
 * It is not part of this app: when AirPlay is turned on for the first time, the TV takes it from
 * the source code of shairport-sync and keeps it in the app's private folder.
 */
final class AirPlayKey {

    private static final String SOURCE = "https://raw.githubusercontent.com/mikebrady/shairport-sync/5.9/common.c";
    private static final String SHA256 = "563dd7235ae2eee5d77711d66491667bc60bc301fdf02e722e384e747620b165";
    private static final int MAX_BYTES = 1024 * 1024;
    private static final Pattern PEM = Pattern.compile(
            "-----BEGIN RSA PRIVATE KEY-----(.+?)-----END RSA PRIVATE KEY-----", Pattern.DOTALL);
    /** Version 0 and the rsaEncryption algorithm: what PKCS#8 puts in front of a PKCS#1 key. */
    private static final byte[] PKCS8_HEADER = {
            0x02, 0x01, 0x00, 0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7,
            0x0d, 0x01, 0x01, 0x01, 0x05, 0x00};

    private AirPlayKey() {
    }

    static boolean exists(Context c) {
        return file(c).isFile();
    }

    static void delete(Context c) {
        file(c).delete();
    }

    static PrivateKey load(Context c) throws IOException, GeneralSecurityException {
        try (InputStream in = new FileInputStream(file(c))) {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(readAll(in)));
        }
    }

    /** Blocks on the network. */
    static void download(Context c) throws IOException, GeneralSecurityException {
        byte[] key = pkcs8(Base64.decode(base64In(get(SOURCE)), Base64.DEFAULT));
        if (!SHA256.equals(hex(MessageDigest.getInstance("SHA-256").digest(key)))) {
            throw new IOException("the downloaded key is not the expected one");
        }
        File part = new File(c.getFilesDir(), "airport.part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(key);
        }
        if (!part.renameTo(file(c))) throw new IOException("could not save the key");
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), "airport.der");
    }

    /** The body of the key, which common.c spells as C string literals, one per line. */
    static String base64In(String source) throws IOException {
        Matcher m = PEM.matcher(source);
        if (!m.find()) throw new IOException("no key in the downloaded file");
        return m.group(1).replaceAll("\\\\n|[\"\\s]", "");
    }

    /** Wraps a PKCS#1 key the way KeyFactory reads it. */
    static byte[] pkcs8(byte[] pkcs1) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(PKCS8_HEADER, 0, PKCS8_HEADER.length);
        writeDer(body, 0x04, pkcs1);
        ByteArrayOutputStream key = new ByteArrayOutputStream();
        writeDer(key, 0x30, body.toByteArray());
        return key.toByteArray();
    }

    /** Tag, length in two bytes, value: an RSA key is always longer than 255 and shorter than 65,536 bytes. */
    private static void writeDer(ByteArrayOutputStream out, int tag, byte[] value) {
        out.write(tag);
        out.write(0x82);
        out.write(value.length >> 8);
        out.write(value.length);
        out.write(value, 0, value.length);
    }

    private static String get(String url) throws IOException {
        HttpURLConnection http = (HttpURLConnection) new URL(url).openConnection();
        http.setConnectTimeout(10_000);
        http.setReadTimeout(10_000);
        try {
            if (http.getResponseCode() != 200) throw new IOException("HTTP " + http.getResponseCode());
            try (InputStream in = http.getInputStream()) {
                return new String(readAll(in), "UTF-8");
            }
        } finally {
            http.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("the file is too large");
        }
        return out.toByteArray();
    }

    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder();
        for (byte b : bytes) s.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
        return s.toString();
    }
}
