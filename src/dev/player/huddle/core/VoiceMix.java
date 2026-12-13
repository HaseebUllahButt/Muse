package dev.player.huddle.core;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.LinkedHashMap;

/** Keep a bounded speech queue per person. Expire lost speakers even without a release message. */
public final class VoiceMix {
    private final int capacity, timeout;
    public VoiceMix() { this(false); }
    public VoiceMix(boolean remote) {
        // Long-distance paths deliver frames in bursts. Do not ramp up the song between bursts.
        capacity = remote ? 16 : 4;
        timeout = remote ? 560 : 160;
    }

    private static final class Talker {
        final ArrayDeque<short[]> frames = new ArrayDeque<>();
        String name;
        long last;
    }
    private final LinkedHashMap<Integer, Talker> active = new LinkedHashMap<>();
    private final int[] sum = new int[Voice.SAMPLES];

    public synchronized void offer(int id, String name, short[] pcm, long nowMs) {
        Talker t = active.get(id);
        if (t == null) {
            if (active.size() >= HostCore.MAX_MEMBERS) return;
            active.put(id, t = new Talker());
        }
        if (nowMs - t.last > timeout) t.frames.clear();
        if (t.frames.size() == capacity) t.frames.removeFirst();
        t.frames.addLast(pcm);
        t.name = name;
        t.last = nowMs;
    }

    /** Null ends playback. Short gaps produce silence without switching the music volume. */
    public synchronized String read(short[] out, long nowMs) {
        active.values().removeIf(t -> nowMs - t.last > timeout);
        if (active.isEmpty()) return null;
        Arrays.fill(sum, 0);
        int count = 0;
        for (Talker t : active.values()) {
            short[] frame = t.frames.pollFirst();
            if (frame == null) continue;
            for (int i = 0; i < sum.length; i++) sum[i] += frame[i];
            count++;
        }
        for (int i = 0; i < sum.length; i++) out[i] = (short) (sum[i] / Math.max(1, count));
        String first = active.values().iterator().next().name;
        return active.size() == 1 ? first : first + " +" + (active.size() - 1);
    }
}
