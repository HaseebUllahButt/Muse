package dev.player.huddle.core;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A small jitter buffer per person. A speaker starts after a few frames have arrived,
 * so normal Wi-Fi jitter does not cut speech into pieces. A late burst is trimmed
 * slowly, so delay stays bounded. Lost speakers expire even without a release message.
 *
 * Some phones share one radio between two channels and deliver speech in bursts every
 * few hundred ms. The buffer learns the longest recent gap per speaker and waits that
 * long before it plays, so the speech comes out smooth instead of in pieces.
 */
public final class VoiceMix {
    /** Never hold back more than 0.8 s of speech, even on a very bursty link. */
    public static final int MAX_WAIT = 40;
    /** A speaker that sends voiceEnd is kept this long through a silent link. */
    static final int HOLD = 2500;
    /** Speech ran out once: wait for a gap of this many ms from now on. */
    private static final int SHORT_GAP = 100;
    private static final int FRAME_MS = 1000 * Voice.SAMPLES / Voice.RATE;
    private static final int FADE = Voice.RATE / 200;   // 5 ms
    private static final int START_FRAMES = 60 / FRAME_MS;
    // Quiet input can still be amplified by 1.5 on the sending phone.
    private static final double MIN_LEVEL = VoiceGain.QUIET * 1.5;
    private final int prebuffer, trim, capacity, timeout, drain;
    private final Map<Integer, Integer> gaps;
    public VoiceMix() { this(false); }
    public VoiceMix(boolean remote) { this(remote, new ConcurrentHashMap<>()); }
    /** gaps keeps what was learned about each speaker's link from one talk to the next. */
    public VoiceMix(boolean remote, Map<Integer, Integer> gaps) {
        // Long-distance paths deliver frames in bursts. Do not ramp up the song between bursts.
        prebuffer = remote ? 5 : 3;
        trim = remote ? 15 : 6;
        capacity = remote ? 25 : 10;
        timeout = remote ? 700 : 350;
        // No new frame for a few frame times: the speaker probably stopped. Play the rest now.
        drain = remote ? 200 : 60;
        this.gaps = gaps;
    }

    private static final class Talker {
        final ArrayDeque<short[]> frames = new ArrayDeque<>();
        String name;
        long last;
        int gap;                 // longest recent wait between two frames, in ms
        int run;                 // frames that came in at once, the size of the current burst
        boolean flowing, ended, ends;
        int audible;
        int count;
        short[] played;          // the last frame heard, null after silence

        // Count frames actually played, never queued or discarded frames. Once speech
        // starts, keep one level through gaps until this speaker finishes or expires.
        void listen(short[] frame) {
            if (audible == START_FRAMES) return;
            long energy = 0;
            if (frame != null) for (short sample : frame) energy += sample * sample;
            audible = energy >= Voice.SAMPLES * MIN_LEVEL * MIN_LEVEL ? audible + 1 : 0;
        }
    }
    private final LinkedHashMap<Integer, Talker> active = new LinkedHashMap<>();
    private final int[] sum = new int[Voice.SAMPLES];
    private int underruns, dropped, frames, longest, slow;

    public synchronized void offer(int id, String name, short[] pcm, long nowMs) { offer(id, name, pcm, nowMs, false); }

    /** ends: the speaker sends end() on release, so a silent link does not end the speech early. */
    public synchronized void offer(int id, String name, short[] pcm, long nowMs, boolean ends) {
        Talker t = active.get(id);
        if (t == null) {
            if (active.size() >= HostCore.MAX_MEMBERS) return;
            active.put(id, t = new Talker());
            t.gap = gaps.getOrDefault(id, 0);
        } else {
            long since = nowMs - t.last;
            if (since > 100) slow++;
            t.run = since < FRAME_MS / 2 ? t.run + 1 : 1;
            // Forget an old long gap slowly: 1 ms per frame, so about 8 s of steady speech for 400 ms.
            // Keep a short gap longer, or the same small jitter would cut the next sentence too.
            // A burst of n frames at once means the link was quiet for about n frames before it,
            // so the first burst already teaches the gap.
            t.gap = (int) Math.min(2000, Math.max(Math.max(since, (long) t.run * FRAME_MS),
                    t.gap - (t.gap > SHORT_GAP || (++t.count & 7) == 0 ? 1 : 0)));
        }
        if (t.ended) { t.ended = false; t.flowing = false; }   // a new press before the last one finished
        t.ends = ends;
        if (t.frames.size() >= capacity + 2 * extra(t)) { t.frames.removeFirst(); dropped++; }
        t.frames.addLast(pcm);
        t.name = name;
        t.last = nowMs;
        gaps.put(id, t.gap);
        longest = Math.max(longest, t.gap);
    }

    /** The speaker let go. Play what is left, then finish without waiting for a timeout. */
    public synchronized void end(int id) {
        Talker t = active.get(id);
        if (t == null) return;
        t.ended = true;
        t.flowing = true;
    }

    // Frames to wait for beyond the normal prebuffer, so one usual gap does not empty the buffer.
    // Normal Wi-Fi (frames every 20 ms, small jitter) needs none.
    private static int extra(Talker t) {
        return t.gap <= 3 * FRAME_MS ? 0 : Math.min(MAX_WAIT, t.gap / FRAME_MS + 1);
    }

    /** Null ends playback. Waiting and short gaps produce silence without switching the music volume. */
    public synchronized String read(short[] out, long nowMs) {
        active.values().removeIf(t -> {
            if (t.ended) return t.frames.isEmpty();
            long limit = t.ends ? HOLD : Math.min(1500, Math.max(timeout, t.gap + 100));
            if (nowMs - t.last <= limit) return false;
            t.flowing = true;                  // the speaker stopped: play what is left
            return t.frames.isEmpty();
        });
        if (active.isEmpty()) return null;
        Arrays.fill(sum, 0);
        for (Map.Entry<Integer, Talker> e : active.entrySet()) {
            int id = e.getKey();
            Talker t = e.getValue();
            int extra = extra(t);
            if (!t.flowing && (t.frames.size() >= prebuffer + extra
                    || !t.frames.isEmpty() && nowMs - t.last > Math.max(drain, t.gap + 20))) t.flowing = true;
            if (!t.flowing) { t.listen(null); continue; }
            // On a bursty link the queue swings by one burst; trim only above that.
            short[] skipped = null;
            if (t.frames.size() > trim + 2 * extra) { skipped = t.frames.removeFirst(); dropped++; }
            short[] frame = t.frames.pollFirst();
            t.listen(frame);
            if (frame == null) {
                t.flowing = false;
                underruns++;
                t.gap = Math.max(t.gap, SHORT_GAP);
                gaps.merge(id, t.gap, Math::max);
                // Let the sound die away backwards from where it stopped. A hard stop is a click.
                if (t.played != null) for (int i = 0, n = sum.length; i < n; i++)
                    sum[i] += t.played[n - 1 - i] * (n - i) / n;
                t.played = null;
                continue;
            }
            frames++;
            for (int i = 0, n = sum.length; i < n; i++) {
                int s = frame[i];
                if (skipped != null) s = (skipped[i] * (n - i) + s * i) / n;   // no step where a frame is left out
                else if (t.played == null && i < FADE) s = s * (i + 1) / FADE;
                sum[i] += s;
            }
            t.played = frame;
        }
        for (int i = 0; i < sum.length; i++) out[i] = (short) Math.max(-32768, Math.min(32767, sum[i]));
        String first = active.values().iterator().next().name;
        return active.size() == 1 ? first : first + " +" + (active.size() - 1);
    }

    public synchronized boolean shouldDim() {
        for (Talker t : active.values()) if (t.audible == START_FRAMES) return true;
        return false;
    }

    /** Counts for the log: frames played, gaps waited for, frames dropped to cut delay, longest link gap
     * and how many waits between frames were over 100 ms. */
    public synchronized String stats() {
        return "played=" + frames + " gaps=" + underruns + " dropped=" + dropped + " longestGap=" + longest + " ms slowGaps=" + slow;
    }
}
