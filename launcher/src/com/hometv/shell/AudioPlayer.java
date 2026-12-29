package com.hometv.shell;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayDeque;

/**
 * Plays the decoded AirPlay stream through an AudioTrack. Packets are slotted by sequence number
 * (they may arrive out of order) and played in order; missing ones are asked for again and, if
 * they never come, replaced with silence. We buffer ~0.25 s before starting so small Wi-Fi
 * hiccups don't cause clicks.
 */
final class AudioPlayer implements Runnable {
    static final int RATE = 44100;

    /** Asks the sender to retransmit packets that never arrived. */
    interface Resend {
        void request(int firstSeq, int count);
    }

    private static final int RING = 1024, MASK = RING - 1;
    private static final int START = 32;   // ~0.25 s
    private static final int TOO_MUCH = 700; // ~5.6 s: something went wrong, catch up

    private final Beat beat;
    private final Resend resend;
    private final short[][] ring = new short[RING][];
    private final int[] ringSeq = new int[RING];
    private final int[] ringLen = new int[RING];
    private final ArrayDeque<short[]> pool = new ArrayDeque<>();
    private int next = -1, high = -1;
    private boolean buffering = true;
    private volatile boolean running, stopped;
    private volatile float gain = 1f;
    private AudioTrack track;
    private volatile long written; // frames given to the track since it was last emptied
    private Thread thread;

    AudioPlayer(Beat beat, Resend resend) {
        this.beat = beat;
        this.resend = resend;
    }

    synchronized short[] obtain() {
        short[] a = pool.poll();
        return a != null ? a : new short[4096 * 2];
    }

    synchronized void recycle(short[] a) {
        if (a != null && pool.size() < 64) pool.push(a);
    }

    synchronized void put(int seq, short[] pcm, int frames) {
        if (stopped) {
            recycle(pcm);
            return;
        }
        if (next < 0) {
            next = seq;
            high = seq;
        }
        int d = (short) (seq - next);
        if (d < 0) { // too late: silence was already played in its place
            recycle(pcm);
            return;
        }
        if (d >= RING) { // huge sequence jump: start over
            clear();
            next = seq;
            high = seq;
        }
        int ahead = (short) (seq - high);
        if (ahead > 1) resend.request((high + 1) & 0xFFFF, Math.min(ahead - 1, 64));
        if (ahead > 0) high = seq;
        int i = seq & MASK;
        if (ring[i] != null) recycle(ring[i]);
        ring[i] = pcm;
        ringSeq[i] = seq;
        ringLen[i] = frames;
        notifyAll();
    }

    private void clear() {
        for (int i = 0; i < RING; i++) {
            if (ring[i] != null) recycle(ring[i]);
            ring[i] = null;
        }
        next = -1;
        high = -1;
        buffering = true;
    }

    void begin() {
        synchronized (this) {
            if (running) return;
            running = true;
        }
        thread = new Thread(this, "airplay-player");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    void flush() {
        synchronized (this) {
            clear();
            notifyAll();
        }
        AudioTrack t = track;
        if (t != null) {
            try {
                t.pause();
                t.flush();
                written = 0;
            } catch (IllegalStateException ignored) {
            }
        }
    }

    void stop() {
        synchronized (this) {
            stopped = true;
            running = false;
            clear();
            notifyAll();
        }
    }

    /** Volume from the iPhone: -30 (quiet) to 0 dB; -144 means muted. */
    void volume(float db) {
        gain = db <= -100 ? 0f : (float) Math.pow(10, Math.max(-30f, Math.min(0f, db)) / 20f);
        AudioTrack t = track;
        if (t != null) t.setVolume(gain);
    }

    /** How long the sound already given to the track will keep playing. */
    private long queuedMs() {
        long heard = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
        return Math.max(0, written - heard) * 1000 / RATE;
    }

    @Override
    public void run() {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        int size = Math.max(min * 2, RATE * 4 / 5); // ~0.2 s
        try {
            track = new AudioTrack(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                    new AudioFormat.Builder().setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
                    size, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
            track.setVolume(gain);
        } catch (Exception e) {
            Log.w(AirPlayReceiver.TAG, "could not open audio output", e);
            return;
        }
        short[] silence = new short[4096 * 2];
        int silenceFrames = 352;
        int gaps = 0;
        try {
            while (running) {
                short[] pcm = null;
                int frames;
                synchronized (this) {
                    if (next < 0) {
                        wait(250);
                        continue;
                    }
                    int avail = (short) (high - next) + 1;
                    if (buffering) {
                        if (avail < START) {
                            wait(40);
                            continue;
                        }
                        buffering = false;
                    }
                    if (avail <= 0) { // buffer drained and nothing new: start buffering again
                        buffering = true;
                        continue;
                    }
                    if (avail > TOO_MUCH) {
                        int target = (high - START + 1) & 0xFFFF;
                        while ((short) (target - next) > 0) {
                            int i = next & MASK;
                            if (ring[i] != null) recycle(ring[i]);
                            ring[i] = null;
                            next = (next + 1) & 0xFFFF;
                        }
                        Log.i(AirPlayReceiver.TAG, "catching up: skipped " + (avail - START) + " packets");
                        continue;
                    }
                    int i = next & MASK;
                    if (ring[i] != null && ringSeq[i] == next) {
                        pcm = ring[i];
                        frames = ringLen[i];
                        silenceFrames = frames;
                        ring[i] = null;
                        next = (next + 1) & 0xFFFF;
                    } else if (avail > 10) {
                        // The packet never arrived (nor did its retransmit): play silence instead.
                        frames = silenceFrames;
                        next = (next + 1) & 0xFFFF;
                        gaps++;
                        if (gaps == 1 || gaps % 100 == 0) Log.i(AirPlayReceiver.TAG, "lost packets: " + gaps);
                    } else {
                        wait(15);
                        continue;
                    }
                }
                if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) track.play();
                if (pcm != null) beat.add(pcm, frames, SystemClock.uptimeMillis() + queuedMs());
                track.write(pcm != null ? pcm : silence, 0, frames * 2);
                written += frames;
                if (pcm != null) recycle(pcm);
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            Log.w(AirPlayReceiver.TAG, "playback", e);
        } finally {
            try {
                track.stop();
            } catch (Exception ignored) {
            }
            track.release();
            track = null;
        }
    }
}
