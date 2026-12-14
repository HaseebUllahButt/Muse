package dev.player.huddle.core;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.LinkedHashMap;

/**
 * A small jitter buffer per person. A speaker starts after a few frames have arrived,
 * so normal Wi-Fi jitter does not cut speech into pieces. A late burst is trimmed
 * slowly, so delay stays bounded. Lost speakers expire even without a release message.
 */
public final class VoiceMix {
    private final int prebuffer, trim, capacity, timeout, drain;
    public VoiceMix() { this(false); }
    public VoiceMix(boolean remote) {
        // Long-distance paths deliver frames in bursts. Do not ramp up the song between bursts.
        prebuffer = remote ? 5 : 2;
        trim = remote ? 15 : 6;
        capacity = remote ? 25 : 10;
        timeout = remote ? 700 : 350;
        // No new frame for a few frame times: the speaker probably stopped. Play the rest now.
        drain = remote ? 200 : 60;
    }

    private static final class Talker {
        final ArrayDeque<short[]> frames = new ArrayDeque<>();
        String name;
        long last;
        boolean flowing;
    }
    private final LinkedHashMap<Integer, Talker> active = new LinkedHashMap<>();
    private final int[] sum = new int[Voice.SAMPLES];
    private int underruns, dropped, frames;

    public synchronized void offer(int id, String name, short[] pcm, long nowMs) {
        Talker t = active.get(id);
        if (t == null) {
            if (active.size() >= HostCore.MAX_MEMBERS) return;
            active.put(id, t = new Talker());
        }
        if (t.frames.size() >= capacity) { t.frames.removeFirst(); dropped++; }
        t.frames.addLast(pcm);
        t.name = name;
        t.last = nowMs;
    }

    /** Null ends playback. Waiting and short gaps produce silence without switching the music volume. */
    public synchronized String read(short[] out, long nowMs) {
        active.values().removeIf(t -> {
            if (nowMs - t.last <= timeout) return false;
            t.flowing = true;                  // the speaker stopped: play what is left
            return t.frames.isEmpty();
        });
        if (active.isEmpty()) return null;
        Arrays.fill(sum, 0);
        for (Talker t : active.values()) {
            if (!t.flowing && (t.frames.size() >= prebuffer
                    || !t.frames.isEmpty() && nowMs - t.last > drain)) t.flowing = true;
            if (!t.flowing) continue;
            if (t.frames.size() > trim) { t.frames.removeFirst(); dropped++; }
            short[] frame = t.frames.pollFirst();
            if (frame == null) { t.flowing = false; underruns++; continue; }
            frames++;
            for (int i = 0; i < sum.length; i++) sum[i] += frame[i];
        }
        for (int i = 0; i < sum.length; i++) out[i] = (short) Math.max(-32768, Math.min(32767, sum[i]));
        String first = active.values().iterator().next().name;
        return active.size() == 1 ? first : first + " +" + (active.size() - 1);
    }

    /** Counts for the log: frames played, gaps waited for and frames dropped to cut delay. */
    public synchronized String stats() {
        return "played=" + frames + " gaps=" + underruns + " dropped=" + dropped;
    }
}
