package com.hometv.shell;

import java.util.Arrays;

/**
 * DNS name encoding and decoding in MdnsResponder.java. Queries arrive from any device on the network,
 * so malformed names must fail with an exception the caller drops, never loop or read past the packet.
 */
public final class MdnsNameTest {

    public static void main(String[] args) {
        byte[] encoded = MdnsResponder.name("_raop._tcp.local");
        check(Arrays.equals(encoded, bytes(5, "_raop", 4, "_tcp", 5, "local", 0)), "encoding");

        int[] at = {0};
        check(MdnsResponder.readName(encoded, encoded.length, at).equals("_raop._tcp.local"), "round trip");
        check(at[0] == encoded.length, "cursor after a plain name");

        // "tv" followed by a compression pointer to "local" at offset 0.
        byte[] packet = concat(bytes(5, "local", 0), bytes(2, "tv"), new byte[] {(byte) 0xC0, 0x00});
        at[0] = 7;
        check(MdnsResponder.readName(packet, packet.length, at).equals("tv.local"), "compression pointer");
        check(at[0] == packet.length, "cursor stops after the pointer, not at its target");

        rejects(new byte[] {(byte) 0xC0, 0x00}, "pointer to itself");
        rejects(new byte[] {(byte) 0xC0, 0x02, (byte) 0xC0, 0x00}, "two pointers in a loop");
        rejects(bytes(10, "abc"), "label longer than the packet");
        rejects(new byte[] {3, 'a', 'b', 'c'}, "missing terminator");
        rejects(new byte[] {(byte) 0xC0}, "pointer cut in half");

        System.out.println("Bonjour names: ok");
    }

    static void rejects(byte[] packet, String what) {
        try {
            MdnsResponder.readName(packet, packet.length, new int[] {0});
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("accepted: " + what);
    }

    /** Mixes length bytes (Integer) and labels (String) into one array. */
    static byte[] bytes(Object... parts) {
        StringBuilder s = new StringBuilder();
        for (Object p : parts) s.append(p instanceof Integer ? (char) (int) (Integer) p : (String) p);
        byte[] out = new byte[s.length()];
        for (int i = 0; i < out.length; i++) out[i] = (byte) s.charAt(i);
        return out;
    }

    static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
