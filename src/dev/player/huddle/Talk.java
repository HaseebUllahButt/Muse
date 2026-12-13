package dev.player.huddle;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.Voice;
import dev.player.huddle.core.VoiceMix;
import dev.player.playback.Player;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** The main thread owns the press and room lifetime. Audio work never blocks playback controls. */
final class Talk {
    private final Context app;
    private final Player player;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService input = Executors.newSingleThreadExecutor();
    private final ExecutorService output = Executors.newSingleThreadExecutor();
    private volatile Object press;
    private Object room;
    private volatile VoiceMix mix;
    private String remote = "";

    Talk(Context app, Player player, Runnable changed) {
        this.app = app;
        this.player = player;
        this.changed = changed;
    }

    boolean held() { return press != null; }
    String speaker() { return remote; }

    private void update() {
        player.dimForVoice(held() || !remote.isEmpty());
        changed.run();
    }

    void hold(Consumer<String> send) {
        if (held()) return;
        Object token = new Object();
        press = token;
        update();
        input.execute(() -> record(token, send));
    }

    void release() {
        if (!held()) return;
        press = null;
        update();
    }

    synchronized void reset(Object source) {
        room = source;
        press = null;
        mix = null;
        remote = "";
        player.dimForVoice(false);
    }

    private void record(Object token, Consumer<String> send) {
        if (press != token) return;
        AudioRecord mic = null;
        AcousticEchoCanceler echo = null;
        NoiseSuppressor noise = null;
        try {
            int channel = AudioFormat.CHANNEL_IN_MONO, format = AudioFormat.ENCODING_PCM_16BIT;
            int min = AudioRecord.getMinBufferSize(Voice.RATE, channel, format);
            mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    Voice.RATE, channel, format, Math.max(min, 4 * Voice.SAMPLES));
            try {
                int id = mic.getAudioSessionId();
                if (AcousticEchoCanceler.isAvailable()) echo = AcousticEchoCanceler.create(id);
                if (echo != null) echo.setEnabled(true);
                if (NoiseSuppressor.isAvailable()) noise = NoiseSuppressor.create(id);
                if (noise != null) noise.setEnabled(true);
            } catch (RuntimeException unsupported) { /* Optional on some phones. */ }
            if (press != token) return;
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                throw new IllegalStateException("Microphone unavailable");
            short[] frame = new short[Voice.SAMPLES];
            while (press == token) {
                int n = mic.read(frame, 0, frame.length, AudioRecord.READ_BLOCKING);
                if (n != frame.length) throw new IllegalStateException("Microphone stopped");
                String packet = Voice.encode(frame);
                if (press == token) send.accept(packet);
            }
        } catch (RuntimeException failure) {
            main.post(() -> {
                if (press != token) return;
                release();
                Toast.makeText(app, "Cannot use the microphone.", Toast.LENGTH_SHORT).show();
            });
        } finally {
            if (mic != null) mic.release();
            if (echo != null) echo.release();
            if (noise != null) noise.release();
        }
    }

    // Accept frames directly from the connection, so a busy UI cannot build up a speech backlog.
    synchronized void receive(Object source, int id, String name, short[] pcm) {
        if (source != room || name.isEmpty()) return;
        if (mix == null) {
            boolean internet = source instanceof GuestCore guest ? guest.internet()
                    : ((HostCore) source).members.stream().anyMatch(m -> m.conn.link.internet());
            VoiceMix session = new VoiceMix(internet);
            mix = session;
            output.execute(() -> play(session, internet));
        }
        mix.offer(id, name, pcm, SystemClock.elapsedRealtime());
    }

    private synchronized String next(VoiceMix session, short[] frame) {
        if (mix != session) return null;
        String name = session.read(frame, SystemClock.elapsedRealtime());
        if (name == null) mix = null;
        return name;
    }

    private void play(VoiceMix session, boolean internet) {
        AudioTrack track = null;
        try {
            if (mix != session) return;
            int channel = AudioFormat.CHANNEL_OUT_MONO, format = AudioFormat.ENCODING_PCM_16BIT;
            int min = AudioTrack.getMinBufferSize(Voice.RATE, channel, format);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(Voice.RATE)
                            .setEncoding(format).setChannelMask(channel).build())
                    .setBufferSizeInBytes(Math.max(min, Voice.SAMPLES * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            if (player.isDebugMute()) track.setVolume(0f);
            if (android.os.Build.VERSION.SDK_INT >= 31) track.setStartThresholdInFrames(Voice.SAMPLES);
            track.play();
            String previous = "";
            short[] frame = new short[Voice.SAMPLES];
            // One frame of lead absorbs jitter. Do not fill a large hardware buffer
            // with silence between the first two packets while the mic starts.
            track.write(frame, 0, frame.length);
            if (internet) SystemClock.sleep(80);
            long due = SystemClock.elapsedRealtime();
            while (mix == session) {
                String name = next(session, frame);
                if (name == null) break;
                if (!name.equals(previous)) {
                    previous = name;
                    main.post(() -> {
                        if (mix != session) return;
                        remote = name;
                        update();
                    });
                }
                if (track.write(frame, 0, frame.length) != frame.length) break;
                due += Voice.SAMPLES * 1000L / Voice.RATE;
                long now = SystemClock.elapsedRealtime();
                if (due > now) SystemClock.sleep(due - now);
                else due = now;
            }
        } catch (RuntimeException failure) {
            android.util.Log.w("Huddle", "Voice output unavailable", failure);
        } finally {
            synchronized (this) {
                if (mix == session) mix = null;
            }
            if (track != null) track.release();
            main.post(() -> {
                if (mix != null || remote.isEmpty()) return;
                remote = "";
                update();
            });
        }
    }
}
