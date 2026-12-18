package dev.player.huddle;

import android.content.Context;
import android.media.AudioManager;
import android.os.Build;
import android.os.SystemClock;

import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.RoomVolume;
import dev.player.huddle.core.VolumeGroups.Group;
import dev.player.playback.Player;

import java.util.Collections;
import java.util.List;

/** Only a tap on this phone can select a group. A new connection starts with no selection. */
final class HuddleVolume {
    private static final int MUSIC = AudioManager.STREAM_MUSIC;
    private final AudioManager audio;
    private final Latency latency;
    private final HostCore host;
    private final GuestCore guest;
    private List<Group> groups = Collections.emptyList();
    private RoomVolume local = RoomVolume.OFF;
    private int selected, outputType, limit = -1;
    private RoomVolume.Match target;
    private final int scale;
    private String output, note = "";
    private long nextCheck;

    HuddleVolume(Context context, Latency latency, HostCore host, GuestCore guest) {
        audio = context.getSystemService(AudioManager.class);
        int max = audio.getStreamMaxVolume(MUSIC);
        scale = max > 0 ? max : 100;
        this.latency = latency;
        this.host = host;
        this.guest = guest;
    }

    boolean hosting() { return host != null; }
    List<Group> groups() { return groups; }
    Group selected() { return find(selected); }
    boolean limited() { return limit >= 0; }

    String note() {
        if (limited()) return limit == 0 ? "Muted on this phone." : "Your volume buttons set a limit on this phone.";
        if (target != null && !target.calibrated()) return "This phone uses the closest available volume step.";
        return note;
    }

    private Group find(int id) {
        for (Group g : groups) if (g.id() == id) return g;
        return null;
    }

    private RoomVolume read() {
        int max = audio.getStreamMaxVolume(MUSIC);
        if (max <= 0 || audio.isVolumeFixed()) return RoomVolume.OFF;
        return new RoomVolume(audio.getStreamVolume(MUSIC), max);
    }

    private float decibels(int step, int type) {
        if (Build.VERSION.SDK_INT >= 28 && step > 0) {
            try { return audio.getStreamVolumeDb(MUSIC, step, type); }
            catch (IllegalArgumentException | SecurityException ignored) { }
        }
        return Float.NaN;
    }

    RoomVolume level(int step) {
        return new RoomVolume(step, scale, decibels(step, latency.outputType()));
    }

    boolean create(String name) {
        RoomVolume initial = level(read().step());
        int id = host.volumes.add(name, initial);
        if (id == 0) return false;
        boolean first = groups.isEmpty();
        receive(host.volumes.view());
        if (first) join(id);
        return true;
    }

    void end(int id) {
        host.volumes.end(id);
        receive(host.volumes.view());
    }

    List<HostCore.Member> candidates(int id) { return host.volumes.candidates(id); }

    void delegate(int id, HostCore.Member member) {
        host.volumes.delegate(id, member);
        receive(host.volumes.view());
    }

    void join(int id) {
        Group g = find(id);
        if (g == null || id == selected && !limited()) return;
        output = latency.outputId();
        outputType = latency.outputType();
        limit = -1;
        local = read();
        if (!local.shared()) { leave("This phone has a fixed media volume."); return; }
        note = "";
        if (apply(g.level())) select(id);
    }

    void leave(String reason) {
        Player.get().setHuddleTrim(1f);
        limit = -1;
        target = null;
        note = reason;
        local = RoomVolume.OFF;
        if (selected != 0) select(0);
    }

    private void select(int id) {
        selected = id;
        if (hosting()) {
            host.volumes.join(null, id);
            groups = host.volumes.view();
        } else guest.joinVolume(id);
    }

    int steps() { return scale; }

    boolean atGroupLimit() {
        return target != null && audio.getMode() == AudioManager.MODE_NORMAL
                && audio.getStreamVolume(MUSIC) >= target.step();
    }

    int sliderStep(Group g) {
        if (g.id() == selected && target != null) return target.step();
        int type = latency.outputType();
        return g.level().match(scale, step -> decibels(step, type)).step();
    }

    void slide(int id, RoomVolume level) {
        Group g = find(id);
        if (g == null || !g.control() || level.step() < 0 || level.step() > scale) return;
        if (hosting()) {
            host.volumes.adjust(null, id, level);
            receive(host.volumes.view());
        } else if (selected == id) guest.setVolume(id, level);
    }

    private boolean apply(RoomVolume level) {
        target = level.match(local.max(), index -> decibels(index, outputType));
        return applyTarget();
    }

    private boolean applyTarget() {
        int step = limited() ? Math.min(limit, target.step()) : target.step();
        float trim = step == target.step() ? target.trim() : 1f;
        if (step != local.step()) {
            try {
                // Apply attenuation before raising the system step, and release it only after lowering.
                if (step > local.step()) Player.get().setHuddleTrim(trim);
                audio.setStreamVolume(MUSIC, step, 0);
                local = read();
            } catch (SecurityException ignored) { }
            if (!local.shared() || local.step() != step) {
                leave("Android blocked this volume change.");
                return false;
            }
        }
        Player.get().setHuddleTrim(trim);
        return true;
    }

    void receive(List<Group> update) {
        if (groups == update) return;
        Group previous = selected();
        groups = update;
        if (selected == 0) return;
        Group g = selected();
        if (g == null) { leave(""); return; }
        if (previous != null && previous.level().equals(g.level())) return;
        // Capture a local volume-down press even if a slider update beats the next tick.
        if (sameOutput() && readButtons()) apply(g.level());
    }

    private boolean sameOutput() {
        if (output.equals(latency.outputId()) && outputType == latency.outputType()) return true;
        leave("Your audio output changed. Matching stopped.");
        return false;
    }

    /** Physical controls never publish a level or give up control of a group. */
    private boolean readButtons() {
        RoomVolume current = read();
        if (!current.shared() || current.max() != local.max()) {
            leave("Your audio output changed. Matching stopped.");
            return false;
        }
        if (current.step() != local.step()) {
            limit = current.step() < target.step() ? current.step() : -1;
            local = current;
        }
        return true;
    }

    void check() {
        if (selected == 0 || SystemClock.elapsedRealtime() < nextCheck) return;
        nextCheck = SystemClock.elapsedRealtime() + 500;
        if (sameOutput() && readButtons()) applyTarget();
    }
}
