package dev.player.fx;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Headphone corrections from the AutoEq project (github.com/jaakkopasanen/AutoEq, MIT license).
 * Downloads the results index and a model's GraphicEQ.txt (or ParametricEQ.txt) from
 * raw.githubusercontent.com on demand, on a background thread, with a generic User-Agent and no
 * personal data. Every download is kept in the app's files, so it works offline after the first time.
 */
final class AutoEq {
    private AutoEq() {}

    private static final String TAG = "AutoEq";
    private static final String BASE = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/";
    private static final String USER_AGENT = "Player/1.0";
    private static final long INDEX_MAX_AGE_MS = 14L * 24 * 3600 * 1000;
    private static final int MAX_BYTES = 4 << 20;
    private static final Pattern ROW = Pattern.compile("^\\s*[-*]\\s*\\[(.+?)\\]\\((\\S+?)\\)(?:\\s+(.*))?$");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService NET = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "autoeq");
        t.setDaemon(true);
        return t;
    });
    private static List<Model> index;

    /** One measured headphone model. */
    static final class Model {
        final String name, path, source;
        final String lower;
        Model(String name, String path, String source) {
            this.name = name; this.path = path; this.source = source;
            lower = name.toLowerCase(Locale.ROOT);
        }
    }

    /** A correction curve: frequencies (Hz, rising) and gains (dB). */
    static final class Curve {
        final float[] hz, db;
        Curve(float[] hz, float[] db) { this.hz = hz; this.db = db; }

        /** Gain at a frequency, straight lines on a log-frequency axis. */
        float at(float f) {
            int n = hz.length;
            if (n == 0) return 0;
            if (f <= hz[0]) return db[0];
            if (f >= hz[n - 1]) return db[n - 1];
            int lo = 0, hi = n - 1;
            while (hi - lo > 1) { int m = (lo + hi) >>> 1; if (hz[m] <= f) lo = m; else hi = m; }
            double t = Math.log(f / hz[lo]) / Math.log(hz[hi] / hz[lo]);
            return (float) (db[lo] + (db[hi] - db[lo]) * t);
        }
    }

    /** The index, sorted as AutoEq lists it. ok/err are called on the main thread. */
    static void index(Context c, Consumer<List<Model>> ok, Consumer<String> err) {
        if (index != null) { ok.accept(index); return; }
        File f = file(c, "INDEX.md");
        NET.execute(() -> {
            String text = null;
            boolean fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < INDEX_MAX_AGE_MS;
            if (!fresh) {
                try { text = get(BASE + "INDEX.md"); save(f, text); }
                catch (IOException e) { Log.w(TAG, "index download failed: " + e); }
            }
            if (text == null && f.exists()) text = read(f);
            List<Model> list = text == null ? null : parseIndex(text);
            MAIN.post(() -> {
                if (list == null || list.isEmpty()) { err.accept("Can't reach the headphone list. Check the internet and try again."); return; }
                index = list;
                ok.accept(list);
            });
        });
    }

    /** A model's correction (cached after the first download). Callbacks on the main thread. */
    static void curve(Context c, Model m, Consumer<Curve> ok, Consumer<String> err) {
        NET.execute(() -> {
            Curve cv = null;
            for (String kind : new String[] {"GraphicEQ", "ParametricEQ"}) {
                String name = lastSegment(m.path) + " " + kind + ".txt";
                File f = file(c, safe(m.path) + " " + kind + ".txt");
                String text = f.exists() ? read(f) : null;
                if (text == null) {
                    try { text = get(BASE + m.path + "/" + enc(name)); save(f, text); }
                    catch (IOException e) { Log.w(TAG, kind + " download failed for " + m.path + ": " + e); }
                }
                if (text != null) cv = kind.equals("GraphicEQ") ? parseGraphic(text) : parseParametric(text);
                if (cv != null) { Log.i(TAG, "loaded " + kind + " for " + m.name + " (" + cv.hz.length + " points)"); break; }
            }
            Curve res = cv;
            MAIN.post(() -> {
                if (res != null) ok.accept(res);
                else err.accept("Can't download this headphone's correction. Check the internet and try again.");
            });
        });
    }

    // ---- parsing ----

    /** Lines like "- [Sennheiser HD 600](./oratory1990/over-ear/Sennheiser%20HD%20600) by oratory1990". */
    static List<Model> parseIndex(String text) {
        ArrayList<Model> l = new ArrayList<>();
        for (String line : text.split("\n")) {
            Matcher mt = ROW.matcher(line);
            if (!mt.matches()) continue;
            String name = mt.group(1).trim(), href = mt.group(2).trim();
            if (href.startsWith("http")) continue;
            if (href.startsWith("./")) href = href.substring(2);
            if (href.startsWith("results/")) href = href.substring(8);
            while (href.endsWith("/")) href = href.substring(0, href.length() - 1);
            String src = mt.group(3) == null ? "" : mt.group(3).trim();
            if (src.startsWith("by ")) src = src.substring(3);
            l.add(new Model(name, href, src));
        }
        return l;
    }

    /** "GraphicEQ: 20 -1.2; 21 -1.3; ..." */
    static Curve parseGraphic(String text) {
        int i = text.indexOf("GraphicEQ:");
        if (i < 0) return null;
        String body = text.substring(i + 10).trim();
        ArrayList<float[]> pts = new ArrayList<>();
        for (String p : body.split(";")) {
            String[] a = p.trim().split("\\s+");
            if (a.length < 2) continue;
            try {
                float hz = Float.parseFloat(a[0]), db = Float.parseFloat(a[1]);
                if (hz > 0 && !Float.isNaN(db) && (pts.isEmpty() || hz > pts.get(pts.size() - 1)[0])) pts.add(new float[] {hz, db});
            } catch (NumberFormatException ignored) { }
        }
        return pts.size() < 8 ? null : toCurve(pts);
    }

    private static final Pattern FILTER = Pattern.compile(
            "Filter\\s*\\d*:\\s*ON\\s+(\\w+)\\s+Fc\\s+([\\d.]+)\\s*Hz(?:\\s+Gain\\s+([-\\d.]+)\\s*dB)?(?:\\s+Q\\s+([\\d.]+))?",
            Pattern.CASE_INSENSITIVE);

    /** "Preamp: -6.2 dB" and "Filter 1: ON PK Fc 105 Hz Gain 6.5 dB Q 0.70", sampled on a log grid. */
    static Curve parseParametric(String text) {
        float pre = 0;
        Matcher pm = Pattern.compile("Preamp:\\s*([-\\d.]+)").matcher(text);
        if (pm.find()) pre = Float.parseFloat(pm.group(1));
        ArrayList<double[]> filters = new ArrayList<>();
        Matcher m = FILTER.matcher(text);
        while (m.find()) {
            String type = m.group(1).toUpperCase(Locale.ROOT);
            double fc = Double.parseDouble(m.group(2));
            double gain = m.group(3) == null ? 0 : Double.parseDouble(m.group(3));
            double q = m.group(4) == null ? 0.7071 : Double.parseDouble(m.group(4));
            int t = type.startsWith("LS") ? 1 : type.startsWith("HS") ? 2 : type.equals("PK") || type.equals("PEQ") ? 0 : -1;
            if (t >= 0) filters.add(biquad(t, fc, gain, q, 48000));
        }
        if (filters.isEmpty()) return null;
        ArrayList<float[]> pts = new ArrayList<>();
        for (int k = 0; k <= 160; k++) {
            double f = 20 * Math.pow(1000, k / 160.0);
            double w = 2 * Math.PI * f / 48000;
            double db = pre;
            for (double[] c : filters) db += magDb(c, w);
            pts.add(new float[] {(float) f, (float) db});
        }
        return toCurve(pts);
    }

    private static Curve toCurve(List<float[]> pts) {
        float[] hz = new float[pts.size()], db = new float[pts.size()];
        for (int i = 0; i < hz.length; i++) { hz[i] = pts.get(i)[0]; db[i] = pts.get(i)[1]; }
        return new Curve(hz, db);
    }

    /** RBJ cookbook: 0 peaking, 1 low shelf, 2 high shelf. Returns b0 b1 b2 a0 a1 a2. */
    private static double[] biquad(int type, double fc, double gain, double q, double fs) {
        double A = Math.pow(10, gain / 40), w0 = 2 * Math.PI * fc / fs, cs = Math.cos(w0), al = Math.sin(w0) / (2 * q);
        if (type == 0) return new double[] {1 + al * A, -2 * cs, 1 - al * A, 1 + al / A, -2 * cs, 1 - al / A};
        double sq = 2 * Math.sqrt(A) * al;
        if (type == 1) return new double[] {
                A * ((A + 1) - (A - 1) * cs + sq), 2 * A * ((A - 1) - (A + 1) * cs), A * ((A + 1) - (A - 1) * cs - sq),
                (A + 1) + (A - 1) * cs + sq, -2 * ((A - 1) + (A + 1) * cs), (A + 1) + (A - 1) * cs - sq};
        return new double[] {
                A * ((A + 1) + (A - 1) * cs + sq), -2 * A * ((A - 1) + (A + 1) * cs), A * ((A + 1) + (A - 1) * cs - sq),
                (A + 1) - (A - 1) * cs + sq, 2 * ((A - 1) - (A + 1) * cs), (A + 1) - (A - 1) * cs - sq};
    }

    private static double magDb(double[] c, double w) {
        double c1 = Math.cos(w), s1 = Math.sin(w), c2 = Math.cos(2 * w), s2 = Math.sin(2 * w);
        double nr = c[0] + c[1] * c1 + c[2] * c2, ni = -(c[1] * s1 + c[2] * s2);
        double dr = c[3] + c[4] * c1 + c[5] * c2, di = -(c[4] * s1 + c[5] * s2);
        return 10 * Math.log10((nr * nr + ni * ni) / (dr * dr + di * di));
    }

    // ---- files and network ----

    private static File file(Context c, String name) {
        File dir = new File(c.getApplicationContext().getFilesDir(), "autoeq");
        if (!dir.isDirectory()) dir.mkdirs();
        return new File(dir, name);
    }

    private static String safe(String path) {
        try { path = URLDecoder.decode(path, "UTF-8"); } catch (Exception ignored) { }
        return path.replaceAll("[^A-Za-z0-9 ._()+-]", "_");
    }

    private static String lastSegment(String path) {
        String s = path.substring(path.lastIndexOf('/') + 1);
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); } catch (Exception e) { return s; }
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", USER_AGENT);
            c.setUseCaches(false);
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    o.write(buf, 0, n);
                    if (o.size() > MAX_BYTES) throw new IOException("too large");
                }
                return o.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    private static void save(File f, String text) {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) { Log.w(TAG, "save " + f, e); return; }
        if (!tmp.renameTo(f)) tmp.delete();
    }

    private static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
        catch (IOException e) { return null; }
    }
}
