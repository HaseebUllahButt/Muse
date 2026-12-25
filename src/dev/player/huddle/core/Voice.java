package dev.player.huddle.core;

import java.util.Base64;

/**
 * One 20 ms mono block. Each block carries its own IMA ADPCM predictor and step
 * index so the next block plays immediately after a dropped packet or route change.
 */
public final class Voice {
    private Voice() {}
    public static final int RATE = 16000, SAMPLES = RATE / 50;
    private static final int BYTES = 3 + SAMPLES / 2;
    private static final int[] CHANGE = {-1,-1,-1,-1,2,4,6,8};
    private static final int[] STEP = {
        7,8,9,10,11,12,13,14,16,17,19,21,23,25,28,31,34,37,41,45,50,55,60,66,73,
        80,88,97,107,118,130,143,157,173,190,209,230,253,279,307,337,371,408,449,
        494,544,598,658,724,796,876,963,1060,1166,1282,1411,1552,1707,1878,2066,
        2272,2499,2749,3024,3327,3660,4026,4428,4871,5358,5894,6484,7132,7845,
        8630,9493,10442,11487,12635,13899,15289,16818,18500,20350,22385,24623,
        27086,29794,32767
    };

    private static final class State {
        int sample, index;

        void advance(int code) {
            int step = STEP[index], change = step >> 3;
            if ((code & 1) != 0) change += step >> 2;
            if ((code & 2) != 0) change += step >> 1;
            if ((code & 4) != 0) change += step;
            sample = Math.max(-32768, Math.min(32767, sample + ((code & 8) == 0 ? change : -change)));
            index = Math.max(0, Math.min(STEP.length - 1, index + CHANGE[code & 7]));
        }
    }

    public static String encode(short[] pcm) {
        byte[] data = new byte[BYTES];
        State s = new State();
        s.sample = pcm[0];
        int delta = Math.abs(pcm[1] - pcm[0]);
        while (s.index < STEP.length - 1 && STEP[s.index] < delta) s.index++;
        data[0] = (byte) s.sample;
        data[1] = (byte) (s.sample >> 8);
        data[2] = (byte) s.index;
        for (int i = 1; i < SAMPLES; i++) {
            int diff = pcm[i] - s.sample;
            int code = Math.min(7, Math.abs(diff) * 4 / STEP[s.index]) | (diff < 0 ? 8 : 0);
            data[3 + (i - 1) / 2] |= (byte) (code << (((i - 1) & 1) * 4));
            s.advance(code);
        }
        return Base64.getEncoder().encodeToString(data);
    }

    public static short[] decode(String packet) {
        if (packet.length() != (BYTES + 2) / 3 * 4) return null;
        byte[] data;
        try { data = Base64.getDecoder().decode(packet); }
        catch (IllegalArgumentException bad) { return null; }
        if (data.length != BYTES || (data[2] & 255) >= STEP.length) return null;
        State s = new State();
        s.index = data[2];
        s.sample = (data[0] & 255) | (data[1] << 8);
        short[] pcm = new short[SAMPLES];
        pcm[0] = (short) s.sample;
        for (int i = 1; i < SAMPLES; i++) {
            s.advance((data[3 + (i - 1) / 2] >> (((i - 1) & 1) * 4)) & 15);
            pcm[i] = (short) s.sample;
        }
        return pcm;
    }

    private static final long ORIGIN = System.nanoTime();
    /** When a frame was spoken, in ms on the speaker's own clock. */
    static long clock() { return (System.nanoTime() - ORIGIN) / 1_000_000L; }

    /**
     * Drops speech that arrives long after it was said. A nearly stopped Bluetooth link once
     * delivered a 3 second talk as single frames over two minutes.
     */
    static final class Fresh {
        static final int LATE = 1500, FORGET = 10_000;
        private long base, last;
        private boolean known;
        synchronized boolean accept(long spoken, long now) {
            long delay = now - spoken;
            if (!known || now - last > FORGET || delay < base) base = delay;
            known = true;
            last = now;
            return delay - base <= LATE;
        }
    }

    /** Bound bursts from a peer before the host fans them out to the room. */
    static final class Limit {
        private long next;
        synchronized boolean accept(long now) {
            // A radio gap delivers a few hundred ms of speech at once. Allow that, but not more
            // than one frame per 18 ms over time.
            if (next > now + 1_500_000_000L) return false;
            next = Math.max(now, next) + 18_000_000L;
            return true;
        }
    }
}
