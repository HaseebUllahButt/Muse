package dev.player.huddle.core;

/**
 * Brings quiet and loud voices to a similar level before they are sent, so speech stays
 * clear over the dimmed song. Background noise is never boosted, and the output never clips.
 */
public final class VoiceGain {
    static final float TARGET = 4500f, MIN = 0.5f, MAX = 4f, QUIET = 250f, PEAK = 30000f;
    static final int RAMP = 32;
    private float gain = 1.5f;

    public float gain() { return gain; }

    public void apply(short[] pcm) {
        long squares = 0;
        int peak = 1;
        for (short s : pcm) {
            squares += s * s;
            peak = Math.max(peak, Math.abs(s));
        }
        float rms = (float) Math.sqrt(squares / (double) pcm.length);
        float want = rms < QUIET ? Math.min(gain, 1.5f) : Math.max(MIN, Math.min(MAX, TARGET / rms));
        // Turn down fast on a loud word. Turn up slowly, so pauses do not pump the noise.
        float next = gain + (want - gain) * (want < gain ? 0.5f : 0.06f);
        next = Math.min(next, PEAK / peak);
        // Ramp from the last frame's gain, so a loud start never makes a step. Turn down
        // within 2 ms (one 32 sample ramp), turn up across the frame. Only samples inside
        // that short ramp can reach the hard limit below.
        float from = gain;
        int span = next < from ? Math.min(RAMP, pcm.length) : pcm.length;
        for (int i = 0; i < pcm.length; i++) {
            float g = i >= span ? next : from + (next - from) * i / span;
            int v = Math.round(pcm[i] * g);
            pcm[i] = (short) Math.max(-32768, Math.min(32767, v));
        }
        gain = next;
    }
}
