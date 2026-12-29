package com.hometv.shell;

import java.io.IOException;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;

/** Reads a key out of C source the way shairport-sync writes it. The key here is made on the spot. */
public final class AirPlayKeyTest {

    /** PKCS#8 puts 26 bytes in front of a 2048-bit PKCS#1 key. */
    private static final int HEADER = 26;

    public static void main(String[] args) throws Exception {
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        byte[] pkcs8 = rsa.generateKeyPair().getPrivate().getEncoded();
        byte[] pkcs1 = Arrays.copyOfRange(pkcs8, HEADER, pkcs8.length);

        StringBuilder source = new StringBuilder("static char super_secret_key[] =\n    \"-----BEGIN RSA PRIVATE KEY-----\\n\"\n");
        for (String line : Base64.getMimeEncoder().encodeToString(pkcs1).split("\r\n")) {
            source.append("    \"").append(line).append("\\n\"\n");
        }
        source.append("    \"-----END RSA PRIVATE KEY-----\\0\";\n");

        byte[] read = Base64.getDecoder().decode(AirPlayKey.base64In(source.toString()));
        if (!Arrays.equals(read, pkcs1)) throw new AssertionError("the key in the source");
        if (!Arrays.equals(AirPlayKey.pkcs8(read), pkcs8)) throw new AssertionError("PKCS#8");
        try {
            AirPlayKey.base64In("404: Not Found");
            throw new AssertionError("a file without a key");
        } catch (IOException expected) {
            System.out.println("AirPlay key: ok");
        }
    }
}
