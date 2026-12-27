package dev.player.updates;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Process;

import dev.player.huddle.Huddle;
import dev.player.huddle.core.Diag;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URL;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;

/**
 * The native WebRTC library for invite links. It is ten times larger than the rest of Muse, so the app
 * leaves it out and downloads it once, after the first invite. That first invite uses the relay.
 */
public final class CallLibrary extends JobService {
    private static final int ID = 35422;
    private static final String VERSION = "144.7559.14";
    // tools/call-library.sh prints these.
    private static final Map<String, String> SHA256 = Map.of(
            "arm64-v8a", "1db8a33b4442559917ee8f82451a6f0f51f88695b3626398ff0d2dc43b794ebd",
            "armeabi-v7a", "afb51d88c1b4f657c4aefac108b3f00b936e7daf9f3a3d2a014e5b77d3b7bd30",
            "x86_64", "3b52a857ed222d1aef8ac23618f716963d60085d503efa62a58bc93e0d8164f2",
            "x86", "02c5fe389a544714dc840546ef13b472bcf77fa449e90750b24737294e0a91b0");

    private static String abi() {
        for (String abi : Process.is64Bit() ? Build.SUPPORTED_64_BIT_ABIS : Build.SUPPORTED_32_BIT_ABIS)
            if (SHA256.containsKey(abi)) return abi;
        return null;
    }

    private static File file(Context c) {
        return new File(c.getNoBackupFilesDir(), "webrtc-" + VERSION + "-" + abi() + ".so");
    }

    public static boolean ready(Context c) { return file(c).isFile(); }

    public static void load(Context c) throws IOException {
        File library = file(c);
        if (!library.isFile()) throw new IOException("Library not downloaded yet");
        try { System.load(library.getPath()); }
        catch (UnsatisfiedLinkError e) {
            library.delete();                       // damaged: get a new copy for the next invite
            throw e;
        }
    }

    /** Gets the library for later invites. Wi-Fi only, and not while a Huddle needs the connection. */
    public static void want(Context c) {
        if (abi() == null || ready(c)) return;
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (jobs.getPendingJob(ID) != null) return;
        jobs.schedule(new JobInfo.Builder(ID, new ComponentName(c, CallLibrary.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_LINEAR)
                .setRequiresStorageNotLow(true).setPersisted(true).build());
        Diag.log("update", "call library wanted");
    }

    private volatile JobParameters current;

    @Override public boolean onStartJob(JobParameters params) {
        if (ready(this)) return false;
        current = params;
        BooleanSupplier active = () -> current == params && !Huddle.active();
        new Thread(() -> {
            boolean done = false;
            try {
                if (active.getAsBoolean()) {
                    download(params, active);
                    done = true;
                    Diag.log("update", "call library ready");
                }
            } catch (Exception e) {
                Diag.log("update", "call library failed " + e.getClass().getSimpleName());
            }
            if (current == params) jobFinished(params, !done);
        }, "call-library").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        current = null;
        return true;
    }

    private void download(JobParameters params, BooleanSupplier active) throws Exception {
        String abi = abi();
        File ready = file(this), dir = ready.getParentFile();
        File packed = new File(dir, "webrtc.gz"), part = new File(dir, "webrtc.part");
        try {
            UpdateFile.download(new URL(Release.SITE + "/download/webrtc-" + VERSION + "/webrtc-" + abi + ".so.gz"),
                    Build.VERSION.SDK_INT >= 28 ? params.getNetwork() : null, active, packed);
            if (!SHA256.get(abi).equals(UpdateFile.sha256(packed))) throw new IOException("Checksum mismatch");
            try (var in = new GZIPInputStream(new FileInputStream(packed)); var out = new FileOutputStream(part)) {
                byte[] block = new byte[65536];
                for (int n; (n = in.read(block)) != -1;) out.write(block, 0, n);
            }
            // Android wants downloaded code to be read-only.
            if (!part.setReadOnly()) throw new IOException("Cannot protect library");
            File[] old = dir.listFiles((d, name) -> name.startsWith("webrtc-"));
            if (old != null) for (File f : old) f.delete();
            if (!part.renameTo(ready)) throw new IOException("Cannot save library");
        } finally {
            packed.delete();
            part.delete();
        }
    }
}
