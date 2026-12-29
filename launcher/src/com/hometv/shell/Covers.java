package com.hometv.shell;

import android.graphics.Bitmap;

/** Small versions of an album cover. */
final class Covers {
    private static final int HAZE = 32, SPREAD = 3;

    private Covers() {
    }

    /**
     * The middle square of a cover, side pixels wide. Halving first averages every pixel; one big
     * step would pick a few and skip the rest.
     */
    static Bitmap shrink(Bitmap cover, int side) {
        int now = Math.min(cover.getWidth(), cover.getHeight());
        Bitmap b = Bitmap.createBitmap(cover, (cover.getWidth() - now) / 2, (cover.getHeight() - now) / 2, now, now);
        for (; now >= side * 2; now /= 2) b = Bitmap.createScaledBitmap(b, now / 2, now / 2, true);
        return Bitmap.createScaledBitmap(b, side, side, true);
    }

    /** A blurred cover for the background. It is tiny: stretched to the whole screen it stays smooth. */
    static Bitmap haze(Bitmap cover) {
        int[] px = new int[HAZE * HAZE], other = new int[px.length];
        shrink(cover, HAZE).getPixels(px, 0, HAZE, 0, 0, HAZE, HAZE);
        // Averaging neighbours three times is close to a real Gaussian blur.
        for (int pass = 0; pass < 3; pass++) {
            average(px, other);
            average(other, px);
        }
        return Bitmap.createBitmap(px, HAZE, HAZE, Bitmap.Config.ARGB_8888);
    }

    /** Average each row over 2 * SPREAD + 1 neighbours and write it as a column. */
    static void average(int[] from, int[] to) {
        int side = (int) Math.sqrt(from.length);
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                int r = 0, g = 0, b = 0;
                for (int d = -SPREAD; d <= SPREAD; d++) {
                    int c = from[y * side + Math.max(0, Math.min(side - 1, x + d))];
                    r += (c >> 16) & 0xFF;
                    g += (c >> 8) & 0xFF;
                    b += c & 0xFF;
                }
                int n = 2 * SPREAD + 1;
                to[x * side + y] = 0xFF000000 | (r / n) << 16 | (g / n) << 8 | (b / n);
            }
        }
    }
}
