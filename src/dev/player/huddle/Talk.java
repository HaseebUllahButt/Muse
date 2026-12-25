package dev.player.huddle;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.widget.Toast;

import dev.player.huddle.core.Diag;
import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.MicStart;
import dev.player.huddle.core.Voice;
import dev.player.huddle.core.VoiceGain;
import dev.player.huddle.core.VoiceMix;
import dev.player.playback.Player;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** The main thread owns the press and room lifetime. Audio work never blocks playback controls. */
final class Talk {
    private final Context app;
    private final Player player;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService input = Executors.newSingleThreadExecutor(r -> new Thread(r, "huddle-mic"));
    private final ExecutorService output = Executors.newSingleThreadExecutor(r -> new Thread(r, "huddle-voice"));
    private volatile Object press;
    private volatile boolean live;
    private final SharedPreferences prefs;
    private final MicStart start;
    private boolean silent;          // this press uses the plain microphone, so the own music must not reach it
    // The microphone hands over sound late. Record a moment after the finger lifts, or the last word is cut.
    private static final int TAIL_MS = 160;
    private volatile Object ending;
    private volatile long endsAt;
    private Object room;
    private volatile VoiceMix mix;
    private String remote = "";
    private boolean remoteAudible;
    // What each speaker's link looks like (longest gap between frames), kept from one talk to the next.
    private final Map<Integer, Integer> gaps = new ConcurrentHashMap<>();

    Talk(Context app, Player player, Runnable changed) {
        this.app = app;
        prefs = app.getSharedPreferences("huddle_mic", Context.MODE_PRIVATE);
        start = new MicStart(prefs.getInt("start", 0));
        this.player = player;
        this.changed = changed;
    }

    boolean held() { return press != null; }
    /** True once the microphone really records, so the button can tell the person to speak. */
    boolean live() { return live && press != null; }
    String speaker() { return remote; }

    private void update() {
        boolean recording = held() || ending != null && SystemClock.elapsedRealtime() < endsAt;
        player.dimForVoice(silent && recording ? 0f : live() || remoteAudible ? .3f : 1f);
        changed.run();
    }

    /** A room change calls reset, which ends the press, so send never outlives its link. */
    void hold(Consumer<String> send, Runnable end) {
        if (held()) return;
        Object token = new Object();
        press = token;
        live = false;
        // Headphones and other outputs do not feed the music back, and do not slow the microphone.
        AudioDeviceInfo out = player.speakerOutput();
        boolean speaker = out == null || out.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
        boolean plain = silent = speaker && start.plain();
        Diag.log("talk", "press" + (plain ? ", plain microphone" : "") + ", output " + (out == null ? "unknown" : out.getType()));
        update();
        long pressed = SystemClock.elapsedRealtime();
        input.execute(() -> record(token, send, end, pressed, speaker, plain));
    }

    void release() {
        if (!held()) return;
        endsAt = SystemClock.elapsedRealtime() + TAIL_MS;
        if (live) {
            ending = press;
            if (silent) main.postDelayed(this::update, TAIL_MS);
        }
        press = null;
        live = false;
        update();
    }

    synchronized void reset(Object source) {
        if (press != null) Diag.log("talk", "press ended by a room change");
        room = source;
        press = ending = null;
        live = false;
        mix = null;
        remote = "";
        remoteAudible = false;
        gaps.clear();
        player.dimForVoice(1f);
    }

    private boolean recording(Object token) {
        return press == token || ending == token && SystemClock.elapsedRealtime() < endsAt;
    }

    private void record(Object token, Consumer<String> send, Runnable end, long pressed, boolean speaker, boolean plain) {
        if (press != token) return;
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioRecord mic = null;
        AcousticEchoCanceler echo = null;
        NoiseSuppressor noise = null;
        int sent = 0;
        long began = SystemClock.elapsedRealtime();     // the last talk may still have been closing the microphone
        try {
            int channel = AudioFormat.CHANNEL_IN_MONO, format = AudioFormat.ENCODING_PCM_16BIT;
            int min = AudioRecord.getMinBufferSize(Voice.RATE, channel, format);
            mic = new AudioRecord(plain ? MediaRecorder.AudioSource.MIC : MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    Voice.RATE, channel, format, Math.max(min, 4 * Voice.SAMPLES * 2));
            if (mic.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("Microphone not ready");
            if (!plain) try {
                int id = mic.getAudioSessionId();
                if (AcousticEchoCanceler.isAvailable()) echo = AcousticEchoCanceler.create(id);
                if (echo != null) echo.setEnabled(true);
                if (NoiseSuppressor.isAvailable()) noise = NoiseSuppressor.create(id);
                if (noise != null) noise.setEnabled(true);
            } catch (RuntimeException unsupported) { /* Optional on some phones. */ }
            if (press != token) return;
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                throw new IllegalStateException("Microphone in use by another app");
            long open = SystemClock.elapsedRealtime() - pressed;
            if (speaker) prefs.edit().putInt("start", start.opened(plain, SystemClock.elapsedRealtime() - began)).apply();
            VoiceGain level = new VoiceGain();
            short[] frame = new short[Voice.SAMPLES];
            while (recording(token)) {
                int n = mic.read(frame, 0, frame.length, AudioRecord.READ_BLOCKING);
                if (n != frame.length) throw new IllegalStateException("Microphone stopped (" + n + ")");
                if (sent == 0) {
                    // Some phones open the mic at once but deliver sound much later. Tell the
                    // person to speak only when real sound arrives, so no first word is lost.
                    Diag.log("talk", "mic open after " + open + " ms, sound after "
                            + (SystemClock.elapsedRealtime() - pressed) + " ms"
                            + (echo != null ? ", echo cancel" : "") + (noise != null ? ", noise cut" : ""));
                    main.post(() -> {
                        if (press != token) return;
                        live = true;
                        update();
                    });
                }
                level.apply(frame);
                String packet = Voice.encode(frame);
                if (recording(token)) { send.accept(packet); sent++; }
            }
        } catch (RuntimeException failure) {
            Diag.log("talk", "mic failed", failure);
            main.post(() -> {
                if (press != token) return;
                release();
                Toast.makeText(app, "Cannot use the microphone.", Toast.LENGTH_SHORT).show();
            });
        } finally {
            // Tell the others right after the last frame, on the same link, so they stop showing
            // this person as speaking at once and do not wait through a radio gap.
            // Closing the microphone comes after: it takes up to half a second on some phones.
            if (sent > 0) end.run();
            if (mic != null) mic.release();
            if (echo != null) echo.release();
            if (noise != null) noise.release();
            Diag.log("talk", "mic off after " + (SystemClock.elapsedRealtime() - pressed) + " ms, sent " + sent + " frames");
        }
    }

    // Accept frames directly from the connection, so a busy UI cannot build up a speech backlog.
    synchronized void receive(Object source, int id, String name, short[] pcm, boolean ends) {
        if (source != room || name.isEmpty()) return;
        if (mix == null) {
            boolean internet = source instanceof GuestCore guest ? guest.internet()
                    : ((HostCore) source).members.stream().anyMatch(m -> m.conn.link.internet());
            VoiceMix session = new VoiceMix(internet, gaps);
            mix = session;
            output.execute(() -> play(session, internet));
        }
        mix.offer(id, name, pcm, SystemClock.elapsedRealtime(), ends);
    }

    /** A speaker let go. Their last frames still play, then the label clears. */
    synchronized void end(Object source, int id) {
        VoiceMix session = mix;
        if (source == room && session != null) session.end(id);
    }

    private synchronized String next(VoiceMix session, short[] frame) {
        if (mix != session) return null;
        String name = session.read(frame, SystemClock.elapsedRealtime());
        if (name == null) mix = null;
        return name;
    }

    private void play(VoiceMix session, boolean internet) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioTrack track = null;
        long started = SystemClock.elapsedRealtime();
        String previous = "";
        boolean dimmed = false;
        try {
            if (mix != session) return;
            int channel = AudioFormat.CHANNEL_OUT_MONO, format = AudioFormat.ENCODING_PCM_16BIT;
            int min = AudioTrack.getMinBufferSize(Voice.RATE, channel, format);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(Voice.RATE)
                            .setEncoding(format).setChannelMask(channel).build())
                    .setBufferSizeInBytes(Math.max(min, Voice.SAMPLES * 2 * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            if (player.isDebugMute()) track.setVolume(0f);
            // Keep about three frames queued. The speaker's own clock then paces this loop,
            // and a short stall of this thread no longer becomes a click.
            track.setBufferSizeInFrames(Voice.SAMPLES * 3);
            int lead = Math.max(1, track.getBufferSizeInFrames() / Voice.SAMPLES - 1);
            if (android.os.Build.VERSION.SDK_INT >= 31) track.setStartThresholdInFrames(Voice.SAMPLES);
            short[] frame = new short[Voice.SAMPLES];
            for (int i = 0; i < lead; i++) track.write(frame, 0, frame.length);
            track.play();
            Diag.log("talk", "voice out ready, lead " + lead + " frames" + (internet ? ", internet" : ""));
            while (mix == session) {
                String name = next(session, frame);
                if (name == null) break;
                boolean audible = session.shouldDim();
                if (!name.equals(previous) || audible != dimmed) {
                    previous = name;
                    dimmed = audible;
                    main.post(() -> {
                        if (mix != session) return;
                        remote = name;
                        remoteAudible = audible;
                        update();
                    });
                }
                if (track.write(frame, 0, frame.length, AudioTrack.WRITE_BLOCKING) != frame.length) break;
            }
            // Release throws away what is still queued. Push the last word out with silence first.
            java.util.Arrays.fill(frame, (short) 0);
            for (int i = 0; i <= lead + 1 && mix == null; i++) track.write(frame, 0, frame.length);
        } catch (RuntimeException failure) {
            Diag.log("talk", "voice output failed", failure);
            android.util.Log.w("Huddle", "Voice output unavailable", failure);
        } finally {
            synchronized (this) {
                if (mix == session) mix = null;
            }
            if (track != null) track.release();
            Diag.log("talk", "heard " + previous + " for " + (SystemClock.elapsedRealtime() - started)
                    + " ms, " + session.stats());
            main.post(() -> {
                if (mix != null || remote.isEmpty()) return;
                remote = "";
                remoteAudible = false;
                update();
            });
        }
    }
}
