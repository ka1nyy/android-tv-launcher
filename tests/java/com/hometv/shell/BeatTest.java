package com.hometv.shell;

/** Feeds invented music to Beat, packet by packet, and checks what a picture would do. */
public final class BeatTest {
    private static final int RATE = 44100, PACKET = 352, LAG_MS = 10;
    private static final int KICK_EVERY_MS = 500;

    /** A 55 Hz drum hit every half a second. */
    private static double kick(int frame) {
        double t = frame % (RATE * KICK_EVERY_MS / 1000) / (double) RATE;
        return Math.sin(2 * Math.PI * 55 * t) * Math.exp(-t / 0.06);
    }

    private static double hiss(int frame) {
        return Math.sin(2 * Math.PI * 5000 * frame / RATE);
    }

    private interface Sound {
        double at(int frame);
    }

    private static Beat listen(Sound sound, double volume, int seconds) {
        Beat beat = new Beat();
        short[] pcm = new short[PACKET * 2];
        for (int from = 0; from < seconds * RATE; from += PACKET) {
            for (int i = 0; i < PACKET; i++) {
                pcm[2 * i] = pcm[2 * i + 1] = (short) (sound.at(from + i) * volume * 32000);
            }
            beat.add(pcm, PACKET, from * 1000L / RATE);
        }
        return beat;
    }

    private static float[] lastSecond(Beat beat, int seconds) {
        float[] levels = new float[1000 / LAG_MS];
        beat.fill(levels, seconds * 1000L - LAG_MS, LAG_MS);
        return levels;
    }

    private static float max(float[] levels) {
        float max = 0;
        for (float level : levels) max = Math.max(max, level);
        return max;
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        float[] loud = lastSecond(listen(BeatTest::kick, 0.9, 6), 6);
        check(max(loud) > 0.6f, "a drum moves the picture: " + max(loud));
        // Levels run back in time from 5.99 s; the last hit was at 5.5 s, so 0.1 s before it is quiet.
        check(loud[(490 + 100) / LAG_MS] < 0.15f, "it settles between hits: " + loud[59]);
        check(loud[(490 - 20) / LAG_MS] > 0.5f, "the hit is where the drum was: " + loud[47]);

        float[] quiet = lastSecond(listen(BeatTest::kick, 0.05, 6), 6);
        check(Math.abs(max(loud) - max(quiet)) < 0.05f, "a quiet song moves it as much");

        check(max(lastSecond(listen(BeatTest::hiss, 0.9, 6), 6)) < 0.2f, "cymbals alone do not");
        check(!listen(frame -> 0, 1, 3).fill(new float[50], 2900, LAG_MS), "silence leaves it still");
        check(!listen(BeatTest::kick, 0.9, 3).fill(new float[50], 9000, LAG_MS), "a stopped song leaves it still");
    }
}
