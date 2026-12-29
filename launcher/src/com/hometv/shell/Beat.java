package com.hometv.shell;

import java.util.Arrays;

/**
 * How hard the bass is hitting, for pictures that move with the music. The audio thread measures
 * every packet and says when it will be heard. The screen may ask about any moment of the last
 * two seconds, so a hit can run across the picture like a ripple.
 *
 * Levels go from 0 to 1 and are relative to the loudest recent bass: a quiet song moves the
 * picture as much as a loud one.
 */
final class Beat {
    private static final int STEP_MS = 8;            // about one AirPlay packet
    private static final int STEPS = 256, MASK = STEPS - 1;
    private static final float LOW_PASS = 0.0184f;   // one pole at 130 Hz, 44.1 kHz
    private static final float RELEASE = 0.93f;      // per packet: a hit fades by half in 75 ms
    private static final float FORGET = 0.9995f;     // per packet: the reference halves in 11 s
    private static final float FOLLOW = 0.01f;       // per packet: average over the last second
    private static final float NOISE = 60f;          // softer than this is not music

    private final float[] level = new float[STEPS];
    private long last = Long.MIN_VALUE;
    private float low, lower, loudest, hit, average;

    /** Measure one packet of interleaved stereo that will be heard at the given time. */
    synchronized void add(short[] pcm, int frames, long heardAtMs) {
        float energy = 0;
        for (int i = 0; i < frames; i++) {
            low += LOW_PASS * ((pcm[2 * i] + pcm[2 * i + 1]) * 0.5f - low);
            lower += LOW_PASS * (low - lower);
            energy += lower * lower;
        }
        float bass = (float) Math.sqrt(energy / Math.max(1, frames));
        loudest = Math.max(Math.max(bass, NOISE), loudest * FORGET);
        hit = Math.max(bass / loudest, hit * RELEASE);
        average += FOLLOW * (hit - average);
        // A steady bass line should not freeze the picture in its pushed-out state.
        float now = Math.max(0f, hit - 0.6f * average);

        long step = heardAtMs / STEP_MS;
        if (step - last >= STEPS || last == Long.MIN_VALUE) {
            Arrays.fill(level, 0f);
            last = step - 1;
        }
        while (last < step) level[(int) (++last & MASK)] = now;
    }

    private float at(long timeMs) {
        long step = timeMs / STEP_MS;
        return step > last || step <= last - STEPS ? 0f : level[(int) (step & MASK)];
    }

    /**
     * Fill ripple with the level now, lagMs ago, 2 * lagMs ago and so on.
     *
     * @return whether anything in it is worth drawing
     */
    synchronized boolean fill(float[] ripple, long nowMs, int lagMs) {
        boolean moving = false;
        for (int i = 0; i < ripple.length; i++) {
            ripple[i] = at(nowMs - (long) i * lagMs);
            moving |= ripple[i] > 0.02f;
        }
        return moving;
    }
}
