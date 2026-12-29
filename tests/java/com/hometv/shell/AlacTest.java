package com.hometv.shell;

import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Decodes tests/fixtures/tone.caf (encoded by ffmpeg's ALAC encoder) and compares every sample
 * with the PCM it was made from. ALAC is lossless, so any difference is a decoder bug.
 *
 * The source PCM is regenerated here with integer maths, the same formula that produced it.
 * Each third exercises a different decoder path: a triangle wave in both channels (prediction),
 * digital silence (zero runs in the Golomb decoder), and full-scale noise in the right channel.
 * The last packet is a partial frame.
 */
public final class AlacTest {

    static final int FRAMES = 352 * 12;

    static short[] sourcePcm() {
        short[] pcm = new short[FRAMES * 2];
        long state = 1;
        for (int i = 0; i < FRAMES; i++) {
            int left = 0, right = 0;
            if (i < FRAMES / 3) {
                left = ((i * 37) % 2000 - 1000) * 20;
                right = left >> 1;
            } else if (i >= 2 * FRAMES / 3) {
                left = ((i * 37) % 2000 - 1000) * 20;
                state = (state * 1103515245L + 12345) & 0x7FFFFFFFL;
                right = (int) (state >> 15) - 32768;
            }
            pcm[2 * i] = (short) left;
            pcm[2 * i + 1] = (short) right;
        }
        return pcm;
    }

    /** The parts of a CAF file the test needs: ALAC config, packet sizes and audio data. */
    static final class Caf {
        int frameLength, bitDepth, pb, mb, kb, channels;
        final List<Integer> packets = new ArrayList<>();
        byte[] audio;
    }

    static Caf readCaf(String path) throws IOException {
        Caf caf = new Caf();
        try (DataInputStream in = new DataInputStream(new FileInputStream(path))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            check(new String(magic, "US-ASCII").equals("caff"), "not a CAF file");
            in.readInt(); // version and flags
            byte[] type = new byte[4];
            while (true) {
                try {
                    in.readFully(type);
                } catch (java.io.EOFException end) {
                    break;
                }
                long size = in.readLong();
                byte[] body = new byte[(int) size];
                in.readFully(body);
                switch (new String(type, "US-ASCII")) {
                    case "kuki": {
                        // ALACSpecificConfig is the last 24 bytes, after optional 'frma' and 'alac' atoms.
                        int at = body.length - 24;
                        caf.frameLength = u32(body, at);
                        caf.bitDepth = body[at + 5] & 0xFF;
                        caf.pb = body[at + 6] & 0xFF;
                        caf.mb = body[at + 7] & 0xFF;
                        caf.kb = body[at + 8] & 0xFF;
                        caf.channels = body[at + 9] & 0xFF;
                        break;
                    }
                    case "pakt": {
                        int at = 24; // packet and frame counts, priming and remainder frames
                        while (at < body.length) {
                            int value = 0, b;
                            do {
                                b = body[at++] & 0xFF;
                                value = (value << 7) | (b & 0x7F);
                            } while ((b & 0x80) != 0);
                            caf.packets.add(value);
                        }
                        break;
                    }
                    case "data":
                        caf.audio = java.util.Arrays.copyOfRange(body, 4, body.length); // skip edit count
                        break;
                    default:
                        break;
                }
            }
        }
        return caf;
    }

    public static void main(String[] args) throws IOException {
        Caf caf = readCaf(args[0]);
        check(caf.channels == 2 && caf.bitDepth == 16, "fixture must be 16-bit stereo");
        check(caf.packets.size() >= 2, "fixture must have a partial last packet");

        Alac alac = new Alac(caf.frameLength, caf.bitDepth, caf.pb, caf.mb, caf.kb);
        short[] frame = new short[caf.frameLength * 2];
        List<Short> samples = new ArrayList<>();
        int offset = 0;
        for (int size : caf.packets) {
            int n = alac.decode(caf.audio, offset, size, frame);
            check(n > 0, "packet at byte " + offset + " was rejected");
            for (int i = 0; i < n * 2; i++) samples.add(frame[i]);
            offset += size;
        }

        short[] expected = sourcePcm();
        check(samples.size() == expected.length,
                "decoded " + samples.size() / 2 + " frames, expected " + FRAMES);
        for (int i = 0; i < expected.length; i++) {
            if (samples.get(i) != expected[i]) {
                throw new AssertionError("sample " + i + " (" + (i % 2 == 0 ? "L" : "R") + " of frame "
                        + i / 2 + "): got " + samples.get(i) + ", expected " + expected[i]);
            }
        }

        // A truncated packet must be reported, not decoded into garbage or an exception.
        check(alac.decode(caf.audio, 0, 6, frame) == -1, "a truncated packet was accepted");
        System.out.println("ALAC: " + caf.packets.size() + " packets, " + FRAMES + " frames, bit-exact");
    }

    static int u32(byte[] b, int at) {
        return ((b[at] & 0xFF) << 24) | ((b[at + 1] & 0xFF) << 16) | ((b[at + 2] & 0xFF) << 8) | (b[at + 3] & 0xFF);
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
