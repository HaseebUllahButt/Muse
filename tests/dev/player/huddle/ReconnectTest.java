package dev.player.huddle;

import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.LogExchange;
import dev.player.huddle.core.ClockSync;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.TrackInfo;
import dev.player.huddle.core.RoomGroup;
import dev.player.huddle.core.RoomVolume;
import dev.player.huddle.core.VolumeGroups.Group;
import dev.player.huddle.core.Voice;
import dev.player.huddle.core.VoiceMix;
import java.io.File;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Real encrypted links on loopback. No Android device, discovery or fixed port required. */
public final class ReconnectTest implements HostCore.Events, GuestCore.Events {
    private final LinkedBlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private HostCore accepting;

    private final LinkedBlockingQueue<HostCore.Member> requests = new LinkedBlockingQueue<>();
    private volatile boolean ask;
    public void onJoinRequest(HostCore.Member m) {
        if (ask) requests.add(m);
        else accepting.allow(m);
    }
    public void onMembersChanged() {}
    public void onCommand(HostCore.Member m, String cmd, int arg) {}
    public void onOffer(HostCore.Member m, TrackInfo t) {}
    public void onWaiting(int code) {}
    public void onJoined(String room) { messages.add("joined"); }
    public void onLeft(String why) { messages.add(why); }
    public void onDirect(String ssid, String pass, int freq) { messages.add("direct " + freq); }
    public void onState(String key, boolean play, long pos, long at) { messages.add(key + " " + play + " " + pos); }
    public void onTrack(TrackInfo t) {}
    public void onNext(TrackInfo t) {}
    private volatile RoomGroup received;
    private final LinkedBlockingQueue<Integer> positions = new LinkedBlockingQueue<>();
    public void onGroup(RoomGroup group) { received = group; }
    public void onMembers(List<String> names, int self) { positions.add(self); }
    private final LinkedBlockingQueue<List<Group>> volumes = new LinkedBlockingQueue<>();
    public void onVolumeGroups(List<Group> groups) { volumes.add(groups); }

    private List<Group> groups() throws Exception {
        List<Group> update = volumes.poll(3, TimeUnit.SECONDS);
        if (update == null) throw new AssertionError("No volume update");
        return update;
    }

    private void checkVolume() throws Exception {
        HostCore host = new HostCore("Host", "volume", (k, w) -> null, this);
        try {
            RoomVolume quiet = new RoomVolume(4, 15, -25.5f), mute = new RoomVolume(0, 15), full = new RoomVolume(15, 15, 0f);
            // On a phone with different steps, match -25.5 dB by trimming its -24 dB step.
            RoomVolume.Match match = quiet.match(10, i -> (i - 10) * 4);
            double effective = (match.step() - 10) * 4 + 20 * Math.log10(match.trim());
            if (!match.calibrated() || match.step() != 4 || Math.abs(effective - quiet.db()) > 0.001
                    || full.match(10, i -> (i - 10) * 4).step() != 10 || mute.match(10, null).step() != 0)
                throw new AssertionError("Volume curve");
            if (quiet.match(25, null).step() != 7 || quiet.match(25, i -> Double.NaN).calibrated()
                    || new RoomVolume(4, 15).match(25, i -> 0).calibrated()
                    || full.match(10, i -> i - 15).trim() > 1f)
                throw new AssertionError("Unsupported output must not amplify");
            int main = host.volumes.add("Main", quiet);
            GuestCore a = connect(host, null);
            expect("joined");
            Group initial = groups().get(0);
            if (!initial.level().equals(quiet) || quiet.onScale(25) != 7 || !initial.listeners().isEmpty()
                    || initial.control()) throw new AssertionError("Volume on join");
            int other = host.volumes.add("Patio", mute);
            if (groups().size() != 2 || host.volumes.add("patio", quiet) != 0) throw new AssertionError("Group names");
            ReconnectTest second = new ReconnectTest();
            GuestCore b = new GuestCore("127.0.0.1", host.port(), second);
            b.connect("Guest", "second", 0);
            second.expect("joined");
            second.groups();
            a.joinVolume(main);
            groups();
            b.joinVolume(other);
            groups();
            HostCore.Member leader = host.volumes.candidates(main).get(0);
            host.volumes.delegate(main, host.volumes.candidates(other).get(0));
            if (!host.volumes.view().get(0).control()) throw new AssertionError("Unrelated delegate");
            host.volumes.delegate(main, leader);
            if (!groups().get(0).control()) throw new AssertionError("No delegation");
            // The next accepted update from each connection also verifies its earlier command was refused.
            a.setVolume(other, full);
            a.setVolume(main, full);
            List<Group> changed = groups();
            if (!changed.get(0).level().equals(full) || !changed.get(1).level().equals(mute))
                throw new AssertionError("Crossed volume groups");
            b.setVolume(main, mute);
            b.joinVolume(main);
            if (!groups().get(0).level().equals(full)) throw new AssertionError("Duplicate name granted control");
            host.volumes.delegate(main, null);
            if (groups().get(0).control()) throw new AssertionError("Did not take back control");
            a.setVolume(main, mute);
            a.joinVolume(other);
            if (!groups().get(0).level().equals(full)) throw new AssertionError("Former leader changed volume");
            host.volumes.delegate(other, leader);
            groups();
            // Wait for the other phone to see the delegation before disconnecting the leader.
            while (second.groups().get(1).controller().equals("Host")) { }
            a.leave();
            if (!second.groups().get(1).controller().equals("Host")) throw new AssertionError("Lost controller");
            host.volumes.end(main);
            if (second.groups().size() != 1) throw new AssertionError("Wrong group ended");
            host.volumes.end(0);
            if (!second.groups().isEmpty()) throw new AssertionError("Sharing stayed on");
            System.out.println("Volume groups, consent, control handoff, isolation and disconnect passed");
        } finally { host.close(); }
    }

    public void onVoice(HostCore host, int id, String name, short[] pcm) { onVoice(id, name, pcm); }
    public void onVoice(int id, String name, short[] pcm) { messages.add(name + " " + pcm[0]); }
    public void onVoiceEnd(HostCore host, int id) { messages.add("end " + id); }
    public void onVoiceEnd(int id) { messages.add("end " + id); }

    private void checkTalk() throws Exception {
        short[] a = new short[Voice.SAMPLES], b = new short[Voice.SAMPLES];
        for (int i = 0; i < a.length; i++) a[i] = (short) (14000 * Math.cos(i * 2 * Math.PI * 440 / Voice.RATE));
        java.util.Arrays.fill(b, (short) 20000);
        String packet = Voice.encode(a);
        short[] decoded = Voice.decode(packet);
        double error = 0;
        for (int i = 0; i < a.length; i++) error += Math.pow(a[i] - decoded[i], 2);
        if (Math.sqrt(error / a.length) > 600 || Voice.decode("bad") != null
                || Voice.decode("/".repeat(packet.length())) != null) throw new AssertionError("Voice codec");
        VoiceMix mix = new VoiceMix();
        short[] out = new short[Voice.SAMPLES];
        mix.offer(1, "A", a, 0);
        // One frame is not enough to start. Waiting for a second absorbs normal Wi-Fi jitter.
        if (!"A".equals(mix.read(out, 5)) || out[0] != 0) throw new AssertionError("Voice started without a buffer");
        mix.offer(1, "A", a, 20);
        mix.offer(1, "A", a, 25);
        for (int i = 0; i < 3; i++) mix.offer(2, "B", b, 20 + i);
        // Sample 109 is a peak of the tone, after the short fade in.
        if (!"A +1".equals(mix.read(out, 30)) || out[109] != 32767 || out[0] > 1000) throw new AssertionError("Voice overlap");
        for (int i = 50; i <= 70; i += 20)
            if (mix.read(out, i) == null || out[0] != 32767) throw new AssertionError("Buffered voice lost");
        // Speech that runs out dies away without a step, then stays silent.
        if (!"A +1".equals(mix.read(out, 90)) || out[0] < 20000 || Math.abs(out[319]) > 200) throw new AssertionError("Click in a gap");
        if (!"A +1".equals(mix.read(out, 110)) || out[0] != 0) throw new AssertionError("Gap not silent");
        if (mix.read(out, 400) != null) throw new AssertionError("Lost speaker kept music quiet");
        // The last word of a speech: one frame left after a gap plays soon, not after the long timeout.
        mix.offer(4, "D", a, 420);
        if (!"D".equals(mix.read(out, 440)) || out[0] != 0) throw new AssertionError("Started on one frame");
        if (!"D".equals(mix.read(out, 490)) || out[0] == 0) throw new AssertionError("Last frame held back");
        if (mix.read(out, 900) != null) throw new AssertionError("Finished speaker kept music quiet");
        for (int i = 0; i < 9; i++) mix.offer(3, "C", a, 1000);
        int queued = 0;
        while (mix.read(out, 1010) != null && out[0] != 0) queued++;
        if (queued > 7) throw new AssertionError("A late burst kept a long delay: " + queued);
        checkBurstyTalk(a);
        checkVoiceVolume(decoded);
        dev.player.huddle.core.VoiceGain level = new dev.player.huddle.core.VoiceGain();
        short[] quiet = new short[Voice.SAMPLES], loud = new short[Voice.SAMPLES], hiss = new short[Voice.SAMPLES];
        for (int round = 0; round < 60; round++) {
            for (int i = 0; i < quiet.length; i++) quiet[i] = (short) (a[i] / 10);
            level.apply(quiet);
        }
        if (Math.abs(quiet[0]) < 2 * Math.abs(a[0] / 10)) throw new AssertionError("Quiet voice not raised");
        for (int i = 0; i < loud.length; i++) loud[i] = (short) (a[i] * 2.3);
        level.apply(loud);
        for (int i = 32; i < loud.length; i++) if (Math.abs(loud[i]) > 30001) throw new AssertionError("Voice clipped");
        for (int round = 0; round < 100; round++) {
            java.util.Arrays.fill(hiss, (short) 60);
            level.apply(hiss);
        }
        if (level.gain() > 1.51f) throw new AssertionError("Noise boosted");

        HostCore host = new HostCore("Host", "talk", (k, w) -> null, this);
        ReconnectTest other = new ReconnectTest();
        try {
            ask = true;
            GuestCore guest = connect(host, null);
            HostCore.Member waiting = requests.poll(3, TimeUnit.SECONDS);
            if (waiting == null || guest.canTalk() || host.canTalk()) throw new AssertionError("Talk before approval");
            host.onMsg(waiting.conn, new dev.player.huddle.core.Msg("voice").put("audio", packet));
            if (!messages.isEmpty()) throw new AssertionError("Heard a waiting guest");
            ask = false;
            host.allow(waiting);
            expect("joined");
            GuestCore second = new GuestCore("127.0.0.1", host.port(), other);
            second.connect("Second", "second", 0);
            other.expect("joined");
            if (!host.canTalk() || !guest.canTalk() || !second.canTalk()) throw new AssertionError("Voice unavailable");
            LogExchange.source = () -> new byte[] {1,2,3};
            try {
                LogExchange.Report report = guest.collectLogs().get(3, TimeUnit.SECONDS);
                if (report.expected != 2 || report.phones.size() != 2) throw new AssertionError("Missing phone logs");
                System.out.println("Guest collected logs over two encrypted links");
            } finally { LogExchange.source = null; }
            guest.talk(packet);
            expect("Guest 14000");
            other.expect("Guest 14000");
            // Letting go reaches the host and the other guest right after the last frame.
            guest.talkEnd();
            expect("end 1");
            other.expect("end 1");
            host.talkEnd();
            expect("end 0");
            other.expect("end 0");
            host.talk(Voice.encode(b));
            expect("Host 20000");
            other.expect("Host 20000");
            second.talk(packet);
            expect("Second 14000");
            expect("Second 14000");
            host.sendState("seek", true, 1234, System.nanoTime());
            other.expect("seek true 1234");
            expect("seek true 1234");
            System.out.println("Voice codec, overlap, timeout, encrypted relay, no self-echo and seek passed");
        } finally { host.close(); }
    }

    private static void checkVoiceVolume(short[] speech) {
        VoiceMix mix = new VoiceMix();
        short[] out = new short[Voice.SAMPLES], quiet = new short[Voice.SAMPLES];
        java.util.Arrays.fill(quiet, (short) 100);
        // A single packet can keep a speaker listed for 2.5 seconds without a release.
        for (int burst = 0; burst < 21; burst++) {
            long now = burst * 3200L;
            mix.offer(1, "A", speech, now, true);
            for (int ms = 0; ms <= 2600; ms += 20) {
                mix.read(out, now + ms);
                if (mix.shouldDim()) throw new AssertionError("Isolated packet lowered music");
            }
        }
        // A quiet open mic must neither start dimming nor keep another person's fade active.
        for (int i = 0; i < 35; i++) {
            long now = 70000 + i * 20L;
            mix.offer(2, "B", quiet, now, true);
            if (i >= 10 && i < 15) mix.offer(3, "C", speech, now, true);
            if (i == 30) mix.end(3);
            mix.read(out, now);
            if (mix.shouldDim() != (i >= 14 && i < 30))
                throw new AssertionError("Wrong music level at frame " + i);
        }
        for (int i = 0; i < 5; i++) {
            mix.offer(2, "B", speech, 71000 + i * 20L, true);
            mix.read(out, 71000 + i * 20L);
        }
        mix.read(out, 71200);
        if (!mix.shouldDim()) throw new AssertionError("Speech did not lower music");
        for (int ms = 71220; ms <= 74000; ms += 20) mix.read(out, ms);
        if (mix.shouldDim()) throw new AssertionError("Lost speaker kept music quiet");
    }

    // A host that shares its radio between two channels delivers 20 frames at once every 400 ms.
    // Measured on an Infinix X695: the listener ended the talk at every gap and showed it again.
    private static void checkBurstyTalk(short[] a) {
        java.util.Map<Integer, Integer> gaps = new java.util.HashMap<>();
        short[] out = new short[Voice.SAMPLES];
        VoiceMix first = new VoiceMix(false, gaps);
        int changes = 0, silent = 0, fades = 0;
        boolean dimmed = false;
        String shown = "";
        long now = 0;
        for (int burst = 0; burst < 8; burst++) {
            for (int i = 0; i < 20; i++) first.offer(5, "S", a, now, true);
            for (int i = 0; i < 20; i++, now += 20) {
                String name = first.read(out, now);
                if (first.shouldDim() != dimmed) { fades++; dimmed = first.shouldDim(); }
                if (name == null) name = "";
                if (!name.equals(shown)) { changes++; shown = name; }
                if (burst >= 3 && out[0] == 0) silent++;
            }
        }
        if (changes != 1) throw new AssertionError("Talk label flickered on a bursty link: " + changes);
        if (fades != 1) throw new AssertionError("Music changed level " + fades + " times during speech");
        if (silent > 0) throw new AssertionError("Speech still cut after learning the link: " + silent + " frames");
        // Letting go: the rest plays, then the talk ends at once, not after a timeout.
        first.end(5);
        int left = 0;
        while (first.read(out, now += 20) != null) left++;
        if (left == 0 || left > VoiceMix.MAX_WAIT + 1) throw new AssertionError("End did not finish the talk: " + left);
        if (first.shouldDim()) throw new AssertionError("Music stayed quiet after release");
        // The next talk already knows the link and plays smoothly from its second burst.
        VoiceMix next = new VoiceMix(false, gaps);
        silent = 0;
        for (int burst = 0; burst < 4; burst++) {
            for (int i = 0; i < 20; i++) next.offer(5, "S", a, now, true);
            for (int i = 0; i < 20; i++, now += 20) {
                next.read(out, now);
                if (burst >= 1 && out[0] == 0) silent++;
            }
        }
        if (silent > 0) throw new AssertionError("Learned gap lost between talks: " + silent + " frames");
        // A speaker that never says it stopped still expires.
        VoiceMix old = new VoiceMix(false, new java.util.HashMap<>());
        old.offer(6, "O", a, 0);
        old.offer(6, "O", a, 20);
        int reads = 0;
        while (old.read(out, 20 + 20 * ++reads) != null && reads < 100) { }
        if (reads >= 100) throw new AssertionError("Speaker without an end never expired");
        // Small jitter that once emptied the buffer must not keep cutting the speech.
        VoiceMix jitter = new VoiceMix(false, new java.util.HashMap<>());
        int[] late = {0, 0, 0, 90, 70, 50, 30, 10};
        java.util.TreeMap<Integer, Integer> arrive = new java.util.TreeMap<>();
        for (int i = 0; i < 400; i++) arrive.merge(i * 20 + late[i % 8], 1, Integer::sum);
        int cuts = 0;
        for (int ms = 0; ms < 7800; ms += 10) {
            for (int k = arrive.getOrDefault(ms, 0); k > 0; k--) jitter.offer(7, "J", a, ms, true);
            if (ms % 20 == 0 && jitter.read(out, ms) != null && ms > 1000 && out[0] == 0) cuts++;
        }
        if (cuts > 0) throw new AssertionError("Small jitter still cuts speech: " + cuts);
        System.out.println("Bursty talk link: no flicker, smooth after learning, end finishes at once");
    }

    private static void checkTiming() {
        ClockSync clock = new ClockSync();
        long ms = 1_000_000L, offset = 12345 * ms;
        // The radio sometimes delays only the reply, sometimes only the request.
        // The fastest full round trips all have the same misleading bias.
        for (int i = 0; i < 12; i++) {
            long sent = i * 100 * ms;
            long arrive = sent + offset + (i == 7 ? 94 : 2) * ms;
            long reply = arrive + 55 * ms;
            clock.add(sent, arrive, reply, reply - offset + (i == 7 ? 2 : 90) * ms);
        }
        if (!clock.ready() || Math.abs(clock.offsetNs() - offset) > ms || clock.uncertaintyNs() > 3 * ms)
            throw new AssertionError("Asymmetric radio delay");
        clock.reset(2000 * ms);
        clock.add(1999 * ms, 2000 * ms, 2001 * ms, 2002 * ms);
        if (clock.samples() != 0 || clock.ready()) throw new AssertionError("Old reply after network switch");
        for (int i = 0; i < 3; i++) {
            long sent = (2100 + i * 100) * ms;
            clock.add(sent, sent - 199 * ms, sent - 198 * ms, sent + 3 * ms);
        }
        if (!clock.ready() || clock.offsetNs() != -200 * ms) throw new AssertionError("New clock");
        if (!"sync".equals(clock.playbackStatus(false, 3, true))) throw new AssertionError("Local clock");
        clock.reset(3000 * ms);
        for (int i = 0; i < 12; i++) {
            long sent = (3200 + i * 500) * ms;
            clock.add(sent, sent + offset + 165 * ms, sent + offset + 166 * ms, sent + 331 * ms);
        }
        if (!"checking".equals(clock.playbackStatus(false, 8, true))
                || !"checking".equals(clock.playbackStatus(true, 2, true))
                || !"together".equals(clock.playbackStatus(true, 3, true))
                || !"catch".equals(clock.playbackStatus(true, 8, false)))
            throw new AssertionError("Internet playback with a wide clock bound");
        clock.reset(10000 * ms);
        if (!"checking".equals(clock.playbackStatus(true, 3, true))) throw new AssertionError("Clock reset");
        System.out.println("Radio delay, internet timing, network changes and late replies passed");
    }

    private void checkGroups() throws Exception {
        HostCore first = new HostCore("Host", "one", (k, w) -> null, this, "host-id");
        HostCore second = new HostCore("New name", "two", (k, w) -> null, this, "guest-id");
        try {
            connect(first, null);
            expect("joined");
            if (!Integer.valueOf(1).equals(positions.poll(3, TimeUnit.SECONDS))
                    || !"Host · Guest".equals(received.title) || !first.group().key.equals(received.key)
                    || !first.group().event.equals(received.event)) throw new AssertionError("Guest folder");
            HostCore.Member listener = first.members.get(0);
            for (String status : List.of("sync", "together", "catch")) {
                first.onMsg(listener.conn, new dev.player.huddle.core.Msg("status").put("s", status));
                long now = System.nanoTime();
                if (!status.equals(listener.displayStatus(now))
                        || !"checking".equals(listener.displayStatus(now + 3_000_000_000L)))
                    throw new AssertionError("Stale playback report: " + status);
                first.resync();
                if (!"checking".equals(listener.displayStatus(now)))
                    throw new AssertionError("Lost the clock but kept " + status);
            }
            long now = System.nanoTime();
            long silent = now + 5_000_000_000L;
            for (String status : List.of("loading", "paused", "sync", "wait")) {
                listener.status = status;
                if (!"silent".equals(listener.displayStatus(silent)) || first.connectedCount(silent) != 1
                        || first.connectedCount(now) != 2 || !first.hasListeners())
                    throw new AssertionError("Counted an unresponsive guest or lost its place");
            }
            TrackInfo song = new TrackInfo("new", "Next", "Artist", "", "opus", 120000, 12000, false);
            first.setNext(song);
            if (first.canChain()) throw new AssertionError("Started an unbuffered next song");
            listener.bufferedKey = song.key;
            if (!first.canChain()) throw new AssertionError("Buffered transition blocked");
            first.onMsg(listener.conn, new dev.player.huddle.core.Msg("status").put("s", "interrupted"));
            first.setTrack(song);
            if (!first.allReady(song.key)) throw new AssertionError("Local audio interruption blocked the group");
            first.onMsg(listener.conn, new dev.player.huddle.core.Msg("status").put("s", "checking"));
            if (first.allReady(song.key)) throw new AssertionError("Started before download");
            listener.readyKey = song.key;
            listener.status = "failed";
            if (first.allReady(song.key)) throw new AssertionError("Started after transfer failure");
            listener.status = "wait";
            if (!first.allReady(song.key)) throw new AssertionError("Listener ready");
            first.onMsg(listener.conn, new dev.player.huddle.core.Msg("ready").put("key", "skipped"));
            first.onMsg(listener.conn, new dev.player.huddle.core.Msg("buffered").put("key", "skipped"));
            if (!first.allReady(song.key) || !first.canChain())
                throw new AssertionError("Late confirmation changed the selected song");
            RoomGroup pair = first.group();
            accepting = second;
            new GuestCore("127.0.0.1", second.port(), this).connect("Renamed", "host-id", 0, 1500, null);
            expect("joined");
            if (!Integer.valueOf(1).equals(positions.poll(3, TimeUnit.SECONDS))
                    || !pair.key.equals(received.key) || pair.event.equals(received.event))
                throw new AssertionError("Different host or names split the group");
            accepting = first;
            new GuestCore("127.0.0.1", first.port(), this).connect("Guest", "third-id", 0, 1500, null);
            expect("joined");
            Integer a = positions.poll(3, TimeUnit.SECONDS), b = positions.poll(3, TimeUnit.SECONDS);
            if (a == null || b == null || a.equals(b) || a + b != 3 || !"Host · Guest · Guest".equals(received.title)
                    || pair.key.equals(received.key) || !pair.event.equals(received.event))
                throw new AssertionError("Two listeners with one name");
            HostCore.Member late = first.members.get(1);
            if (first.allReady(song.key) || first.canChain())
                throw new AssertionError("A second listener is still loading");
            late.bufferedKey = song.key;
            if (!first.canChain() || first.allReady(song.key))
                throw new AssertionError("Prefetch must not start playback");
            late.readyKey = song.key;
            if (!first.allReady(song.key)) throw new AssertionError("Both listeners are ready");
            first.setTrack(song);
            if (first.allReady(song.key)) throw new AssertionError("Replay used old acknowledgements");
            listener.readyKey = song.key;
            late.conn.close();
            first.expireMissing(System.nanoTime() + 5_000_000_000L);
            if (first.allReady(song.key)) throw new AssertionError("No time to reconnect");
            first.expireMissing(System.nanoTime() + 16_000_000_000L);
            if (!first.allReady(song.key) || !first.reconnecting().isEmpty())
                throw new AssertionError("A disappeared listener blocked the next song");
            System.out.println("Group identity, host changes and duplicate names passed");
        } finally {
            first.close();
            second.close();
        }
    }

    private static boolean visible(HostCore host, String id) throws Exception {
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", host.port())) {
            socket.setSoTimeout(1500);
            return dev.player.huddle.core.Server.probe(socket, id);
        }
    }

    private void expect(String result) throws Exception {
        String actual = messages.poll(3, TimeUnit.SECONDS);
        if (!result.equals(actual)) throw new AssertionError("Expected " + result + ", got " + actual);
    }

    private GuestCore connect(HostCore host, GuestCore.Session session) throws Exception {
        accepting = host;
        GuestCore g = new GuestCore("127.0.0.1", host.port(), this);
        g.connect("Guest", "guest-id", 0, 1500, session);
        return g;
    }

    private void run() throws Exception {
        CountDownLatch reading = new CountDownLatch(1), release = new CountDownLatch(1);
        HostCore host = new HostCore("Host", "original", (k, w) -> {
            reading.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return null;
        }, this);
        HostCore other = new HostCore("Host", "other", (k, w) -> null, this);
        HostCore restarted = new HostCore("Host", "original", (k, w) -> null, this);
        try {
            if (!visible(host, "original") || visible(host, "other") || !host.waiting.isEmpty())
                throw new AssertionError("Stale Wi-Fi room");
            host.setBluetoothPort(131);
            GuestCore guest = connect(host, null);
            expect("joined");
            host.setDirect("DIRECT-hd-test", "test-only", 2412);
            expect("direct 2412");
            GuestCore.Session session = guest.session();
            if (session.bluetoothPort != 131) throw new AssertionError("Wrong backup channel");
            GuestCore first = guest;
            File target = File.createTempFile("huddle-recovery", ".part");
            try {
                CompletableFuture<Boolean> download = CompletableFuture.supplyAsync(
                        () -> first.fetch("song", "file", target, null));
                if (!reading.await(3, TimeUnit.SECONDS)) throw new AssertionError("No transfer");
                host.members.get(0).conn.close();
                expect("lost");
                if (download.get(2, TimeUnit.SECONDS)) throw new AssertionError("Accepted an incomplete song");
            } finally {
                release.countDown();
                target.delete();
            }
            connect(other, session);
            expect("lost");
            if (!other.members.isEmpty()) throw new AssertionError("Joined a different room");
            connect(restarted, session);
            expect("lost");
            for (int i = 0; i < 4; i++) {
                host.sendState("song", i % 2 == 0, i, 1);
                guest = connect(host, session);
                expect("joined");
                expect("direct 2412");
                expect("song " + (i % 2 == 0) + " " + i);
                if (host.members.size() != 1) throw new AssertionError("Duplicate guest");
                if (i < 3) {
                    host.members.get(0).conn.close();
                    expect("lost");
                }
            }
            String event = host.group().event;
            String group = host.group().key;
            host.setHidden(true);
            if (visible(host, "original")) throw new AssertionError("Hidden room visible on Wi-Fi");
            connect(host, null);
            expect("hidden");
            if (host.members.size() != 1 || !host.waiting.isEmpty()) throw new AssertionError("Hidden join");
            session = guest.session();
            host.members.get(0).conn.close();
            expect("lost");
            guest = connect(host, session);
            expect("joined");
            expect("direct 2412");
            expect("song false 3");
            if (!event.equals(host.group().event) || !group.equals(host.group().key))
                throw new AssertionError("Reconnect changed the folder");
            session = guest.session();
            host.kick(host.members.get(0));
            expect("removed");
            connect(host, session);
            expect("hidden");
            host.setHidden(false);
            connect(host, null);
            expect("joined");
            expect("direct 2412");
            expect("song false 3");
            System.out.println("Hidden joins, private recovery and reopening passed");
            System.out.println("Huddle session identity, repeated drops, play state and removal passed");
        } finally {
            host.close();
            other.close();
            restarted.close();
        }
    }

    private void restart() throws Exception {
        var hostState = new java.util.Properties();
        var guestState = new java.util.Properties();
        HostCore host = new HostCore("Host", "same", (k, w) -> null, this);
        String event;
        try {
            GuestCore guest = connect(host, null);
            expect("joined");
            event = host.group().event;
            host.setHidden(true);
            host.save(hostState);
            guest.session().save(guestState);
            host.members.get(0).conn.close();
            expect("lost");
        } finally { host.close(); }
        HostCore restored = new HostCore("Host", "same", (k, w) -> null, this, "same", hostState);
        try {
            if (visible(restored, "same")) throw new AssertionError("Private room visible after restart");
            connect(restored, null);
            expect("hidden");
            connect(restored, GuestCore.Session.restore(guestState));
            expect("joined");
            if (!event.equals(restored.group().event)) throw new AssertionError("Restart changed history");
            System.out.println("Private host and listener restart passed");
        } finally { restored.close(); }
    }

    public static void main(String[] args) throws Exception {
        checkTiming();
        new ReconnectTest().checkVolume();
        new ReconnectTest().checkTalk();
        new ReconnectTest().checkGroups();
        new ReconnectTest().run();
        new ReconnectTest().restart();
    }
}
