package com.hometv.shell;

/**
 * UI sounds synthesised from formulas: the launcher ships no audio files.
 * All sounds are low and short with a soft attack: you hear the remote worked, but it doesn't distract.
 *
 * Nothing here depends on Android, so the same sounds can be previewed on a Mac:
 *   bash tools/dev/sounds.sh
 */
final class Synth {

    static final int RATE = 24000;

    /** Move to adjacent tile, press, back, hit the edge, "done". */
    static final int MOVE = 0, SELECT = 1, BACK = 2, EDGE = 3, DONE = 4, COUNT = 5;

    static short[] make(int which) {
        float[] b;
        switch (which) {
            case MOVE: // short muffled tick
                b = new float[samples(0.075f)];
                pluck(b, 0f, 610f, 420f, 0.012f, 0.015f, 0.50f, 0.08f);
                break;
            case SELECT: // soft rising tone
                b = new float[samples(0.22f)];
                pluck(b, 0f, 500f, 760f, 0.030f, 0.046f, 0.40f, 0.12f);
                break;
            case BACK: // the same, falling
                b = new float[samples(0.20f)];
                pluck(b, 0f, 700f, 470f, 0.035f, 0.042f, 0.38f, 0.10f);
                break;
            case EDGE: // very low: nowhere further to go
                b = new float[samples(0.10f)];
                pluck(b, 0f, 270f, 165f, 0.016f, 0.020f, 0.60f, 0.30f);
                break;
            default: // three quiet rising notes: memory freed
                b = new float[samples(0.66f)];
                pluck(b, 0.00f, 659.3f, 659.3f, 1f, 0.13f, 0.22f, 0.14f);
                pluck(b, 0.09f, 880.0f, 880.0f, 1f, 0.13f, 0.22f, 0.14f);
                pluck(b, 0.18f, 1108.7f, 1108.7f, 1f, 0.15f, 0.22f, 0.14f);
                break;
        }
        return pack(b);
    }

    private static int samples(float seconds) {
        return Math.round(seconds * RATE);
    }

    /**
     * One note: a pure tone plus an overtone an octave up; pitch glides from `from` to `to`;
     * volume rises in 2 ms and fades out smoothly (decay sets how fast).
     */
    private static void pluck(float[] out, float at, float from, float to, float glide,
                              float decay, float gain, float overtone) {
        double phase = 0;
        for (int i = samples(at); i < out.length; i++) {
            float t = (i - samples(at)) / (float) RATE;
            double freq = to + (from - to) * Math.exp(-t / glide);
            phase += 2 * Math.PI * freq / RATE;
            double env = (1 - Math.exp(-t / 0.002)) * Math.exp(-t / decay);
            out[i] += (float) (gain * env * (Math.sin(phase) + overtone * Math.sin(2 * phase)));
        }
    }

    private static short[] pack(float[] b) {
        short[] out = new short[b.length];
        int tail = samples(0.004f);
        for (int i = 0; i < b.length; i++) {
            float fade = Math.min(1f, (b.length - 1 - i) / (float) tail); // click-free ending
            out[i] = (short) Math.round(Math.tanh(b[i] * fade) * 32000);
        }
        return out;
    }
}
