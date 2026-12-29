package com.hometv.shell;

import java.util.Arrays;

/**
 * Apple Lossless (ALAC) decoder, the codec AirPlay uses for music. The TV firmware has none.
 *
 * Java port (16-bit only, modified) of Apple's ALAC decoder: ALACDecoder.cpp, ag_dec.c and
 * dp_dec.c from https://github.com/macosforge/alac. Copyright (c) 2011 Apple Inc.
 * Licensed under the Apache License 2.0; see THIRD_PARTY_NOTICES.md.
 *
 * One AirPlay packet is one ALAC frame (usually 352 samples per channel). Decoding allocates
 * nothing per packet: all buffers are created once.
 */
final class Alac {

    private static final int QBSHIFT = 9, QB = 1 << QBSHIFT;
    private static final int MMULSHIFT = 2, MDENSHIFT = QBSHIFT - MMULSHIFT - 1, MOFF = 1 << (MDENSHIFT - 2);
    private static final int BITOFF = 24, MAX_PREFIX = 9, N_MAX_MEAN_CLAMP = 0xffff, N_MEAN_CLAMP_VAL = 0xffff;

    private static final int ID_SCE = 0, ID_CPE = 1, ID_DSE = 4, ID_FIL = 6, ID_END = 7;

    final int frameLength;
    private final int bitDepth, pb, mb, kb;

    private final int[] predU, predV, mixU, mixV;
    private final int[] coefsU = new int[32], coefsV = new int[32];

    private byte[] buf = new byte[1024];
    private int pos, end; // in bits

    /** Parameters from the SDP line "a=fmtp:96 352 0 16 40 10 14 2 255 0 0 44100". */
    Alac(int frameLength, int bitDepth, int pb, int mb, int kb) {
        this.frameLength = frameLength;
        this.bitDepth = bitDepth;
        this.pb = pb;
        this.mb = mb;
        this.kb = kb;
        predU = new int[frameLength];
        predV = new int[frameLength];
        mixU = new int[frameLength];
        mixV = new int[frameLength];
    }

    /**
     * @param out interleaved 16-bit L/R samples; length at least frameLength*2
     * @return samples written per channel, or -1 if the packet is corrupt
     */
    int decode(byte[] in, int off, int len, short[] out) {
        if (buf.length < len + 8) buf = new byte[len + 64];
        System.arraycopy(in, off, buf, 0, len);
        Arrays.fill(buf, len, len + 8, (byte) 0);
        pos = 0;
        end = len * 8;
        int samples = 0;
        try {
            while (pos + 3 <= end) {
                int tag = bits(3);
                if (tag == ID_END) break;
                if (tag == ID_CPE) {
                    samples = pair(out);
                } else if (tag == ID_SCE) {
                    samples = single(out);
                } else if (tag == ID_DSE) {
                    bits(4);
                    boolean align = bits(1) != 0;
                    int count = bits(8);
                    if (count == 255) count += bits(8);
                    if (align) pos = (pos + 7) & ~7;
                    pos += count * 8;
                } else if (tag == ID_FIL) {
                    int count = bits(4);
                    if (count == 15) count += bits(8) - 1;
                    pos += count * 8;
                } else {
                    return -1;
                }
                if (samples < 0 || pos > end) return -1;
            }
        } catch (RuntimeException e) {
            return -1;
        }
        return samples;
    }

    // frame elements
    /** Channel pair element (ID_CPE). */
    private int pair(short[] out) {
        bits(4); // element instance tag
        if (bits(12) != 0) return -1;
        int header = bits(4);
        int partial = header >> 3, bytesShifted = (header >> 1) & 3, escape = header & 1;
        if (bytesShifted != 0) return -1; // only present for 24- and 32-bit audio
        int chanBits = bitDepth + 1;
        int n = frameLength;
        if (partial != 0) n = (bits(16) << 16) | bits(16);
        if (n <= 0 || n > frameLength) return -1;

        int mixBits = 0, mixRes = 0;
        if (escape == 0) {
            mixBits = bits(8);
            mixRes = (byte) bits(8);
            int h = bits(8);
            int modeU = h >> 4, denShiftU = h & 15;
            h = bits(8);
            int pbFactorU = h >> 5, numU = h & 31;
            for (int i = 0; i < numU; i++) coefsU[i] = (short) bits(16);
            h = bits(8);
            int modeV = h >> 4, denShiftV = h & 15;
            h = bits(8);
            int pbFactorV = h >> 5, numV = h & 31;
            for (int i = 0; i < numV; i++) coefsV[i] = (short) bits(16);

            if (!adaptiveGolomb(predU, n, chanBits, (pb * pbFactorU) / 4)) return -1;
            predict(predU, mixU, n, coefsU, numU, modeU, chanBits, denShiftU);
            if (!adaptiveGolomb(predV, n, chanBits, (pb * pbFactorV) / 4)) return -1;
            predict(predV, mixV, n, coefsV, numV, modeV, chanBits, denShiftV);
        } else {
            // Uncompressed frame: raw interleaved L/R samples.
            int shift = 32 - bitDepth;
            for (int i = 0; i < n; i++) {
                mixU[i] = (bits(bitDepth) << shift) >> shift;
                mixV[i] = (bits(bitDepth) << shift) >> shift;
            }
        }

        // Unmix mid/side back to left/right.
        for (int j = 0, o = 0; j < n; j++) {
            int l, r;
            if (mixRes != 0) {
                l = mixU[j] + mixV[j] - ((mixRes * mixV[j]) >> mixBits);
                r = l - mixV[j];
            } else {
                l = mixU[j];
                r = mixV[j];
            }
            out[o++] = (short) l;
            out[o++] = (short) r;
        }
        return n;
    }

    /** Single channel element (ID_SCE): duplicated to both speakers. */
    private int single(short[] out) {
        bits(4);
        if (bits(12) != 0) return -1;
        int header = bits(4);
        int partial = header >> 3, bytesShifted = (header >> 1) & 3, escape = header & 1;
        if (bytesShifted != 0) return -1;
        int chanBits = bitDepth;
        int n = frameLength;
        if (partial != 0) n = (bits(16) << 16) | bits(16);
        if (n <= 0 || n > frameLength) return -1;

        if (escape == 0) {
            int h = bits(8);
            int mode = h >> 4, denShift = h & 15;
            h = bits(8);
            int pbFactor = h >> 5, num = h & 31;
            for (int i = 0; i < num; i++) coefsU[i] = (short) bits(16);
            if (!adaptiveGolomb(predU, n, chanBits, (pb * pbFactor) / 4)) return -1;
            predict(predU, mixU, n, coefsU, num, mode, chanBits, denShift);
        } else {
            int shift = 32 - bitDepth;
            for (int i = 0; i < n; i++) mixU[i] = (bits(bitDepth) << shift) >> shift;
        }
        for (int j = 0, o = 0; j < n; j++) {
            short s = (short) mixU[j];
            out[o++] = s;
            out[o++] = s;
        }
        return n;
    }

    private static void predict(int[] pred, int[] out, int n, int[] coefs, int num, int mode,
                                int chanBits, int denShift) {
        if (mode == 0) {
            unpc(pred, out, n, coefs, num, chanBits, denShift);
        } else {
            // "num == 31" mode: first-order difference first, then the regular predictor.
            unpc(pred, pred, n, null, 31, chanBits, 0);
            unpc(pred, out, n, coefs, num, chanBits, denShift);
        }
    }

    // adaptive Golomb decoding (ag_dec.c)
    private boolean adaptiveGolomb(int[] out, int numSamples, int maxSize, int pbv) {
        long mbv = mb;
        long pbl = pbv;
        int wb = (1 << kb) - 1;
        int zmode = 0, c = 0;
        while (c < numSamples) {
            if (pos >= end) return false;
            int m = (int) (mbv >>> QBSHIFT);
            int k = 31 - Integer.numberOfLeadingZeros(m + 3);
            if (k > kb) k = kb;
            m = (1 << k) - 1;
            int n = get32(m, k, maxSize);

            // LSB is the sign
            int nd = n + zmode;
            int mult = -(nd & 1) | 1;
            out[c++] = ((nd + 1) >>> 1) * mult;

            mbv = (pbl * (n + zmode) + mbv - ((pbl * mbv) >>> QBSHIFT)) & 0xFFFFFFFFL;
            if ((n & 0xFFFFFFFFL) > N_MAX_MEAN_CLAMP) mbv = N_MEAN_CLAMP_VAL;

            zmode = 0;
            if (((mbv << MMULSHIFT) & 0xFFFFFFFFL) < QB && c < numSamples) {
                // Run of zeros.
                zmode = 1;
                int k2 = Integer.numberOfLeadingZeros((int) mbv) - BITOFF + (int) ((mbv + MOFF) >>> MDENSHIFT);
                int mz = ((1 << k2) - 1) & wb;
                int run = get16(mz, k2);
                if (run < 0 || c + run > numSamples) return false;
                for (int j = 0; j < run; j++) out[c++] = 0;
                if (run >= 65535) zmode = 0;
                mbv = 0;
            }
        }
        return true;
    }

    /** dyn_get_32bit */
    private int get32(int m, int k, int maxBits) {
        int stream = peek32();
        int result = Integer.numberOfLeadingZeros(~stream);
        if (result >= MAX_PREFIX) {
            pos += MAX_PREFIX;
            return bits(maxBits);
        }
        pos += result + 1;
        if (k != 1) {
            int v = (stream << (result + 1)) >>> (32 - k);
            pos += k - 1;
            result = result * m;
            if (v >= 2) {
                result += v - 1;
                pos += 1;
            }
        }
        return result;
    }

    /** dyn_get: length of a zero run. */
    private int get16(int m, int k) {
        int stream = peek32();
        int pre = Integer.numberOfLeadingZeros(~stream);
        if (pre >= MAX_PREFIX) {
            pos += MAX_PREFIX;
            return bits(16);
        }
        pos += pre + 1;
        int v = k == 0 ? 0 : (stream << (pre + 1)) >>> (32 - k);
        pos += k;
        int result = pre * m + v - 1;
        if (v < 2) {
            result -= v - 1;
            pos -= 1;
        }
        return result;
    }

    // predictor (dp_dec.c)
    private static void unpc(int[] pc1, int[] out, int num, int[] coefs, int numActive,
                             int chanBits, int denShift) {
        int chanShift = 32 - chanBits;
        int denHalf = denShift > 0 ? 1 << (denShift - 1) : 0;
        out[0] = pc1[0];
        if (numActive == 0) {
            if (num > 1 && pc1 != out) System.arraycopy(pc1, 1, out, 1, num - 1);
            return;
        }
        if (numActive == 31) {
            int prev = out[0];
            for (int j = 1; j < num; j++) {
                int del = pc1[j] + prev;
                prev = (del << chanShift) >> chanShift;
                out[j] = prev;
            }
            return;
        }
        for (int j = 1; j <= numActive && j < num; j++) {
            int del = pc1[j] + out[j - 1];
            out[j] = (del << chanShift) >> chanShift;
        }
        int lim = numActive + 1;
        for (int j = lim; j < num; j++) {
            int sum = 0;
            int p = j - 1;
            int top = out[j - lim];
            for (int k = 0; k < numActive; k++) sum += coefs[k] * (out[p - k] - top);

            int del = pc1[j];
            int del0 = del;
            int sg = sign(del);
            del += top + ((sum + denHalf) >> denShift);
            out[j] = (del << chanShift) >> chanShift;

            if (sg > 0) {
                for (int k = numActive - 1; k >= 0; k--) {
                    int dd = top - out[p - k];
                    int sgn = sign(dd);
                    coefs[k] = (short) (coefs[k] - sgn);
                    del0 -= (numActive - k) * ((sgn * dd) >> denShift);
                    if (del0 <= 0) break;
                }
            } else if (sg < 0) {
                for (int k = numActive - 1; k >= 0; k--) {
                    int dd = top - out[p - k];
                    int sgn = sign(dd);
                    coefs[k] = (short) (coefs[k] + sgn);
                    del0 -= (numActive - k) * ((-sgn * dd) >> denShift);
                    if (del0 >= 0) break;
                }
            }
        }
    }

    private static int sign(int i) {
        return (i >> 31) | (-i >>> 31);
    }

    // bit reader
    private int bits(int n) {
        if (n == 0) return 0;
        int b = pos >>> 3, sh = pos & 7;
        long v = ((buf[b] & 0xFFL) << 32) | ((buf[b + 1] & 0xFFL) << 24) | ((buf[b + 2] & 0xFFL) << 16)
                | ((buf[b + 3] & 0xFFL) << 8) | (buf[b + 4] & 0xFFL);
        pos += n;
        return (int) ((v >>> (40 - sh - n)) & ((1L << n) - 1));
    }

    private int peek32() {
        int b = pos >>> 3, sh = pos & 7;
        long v = ((buf[b] & 0xFFL) << 32) | ((buf[b + 1] & 0xFFL) << 24) | ((buf[b + 2] & 0xFFL) << 16)
                | ((buf[b + 3] & 0xFFL) << 8) | (buf[b + 4] & 0xFFL);
        return (int) (v >>> (8 - sh));
    }
}
