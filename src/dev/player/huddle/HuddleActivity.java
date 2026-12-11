package dev.player.huddle;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import dev.player.library.Song;
import dev.player.playback.Player;

import java.util.List;

/** The listen-together screen: start or join a session, see who is in it, fix sound delay. */
public class HuddleActivity extends Activity implements Huddle.Listener {
    private static final int BG = 0xFF000000, CARD = 0xFF181818, CARD2 = 0xFF222222, LINE = 0xFF2A2A2A;
    private static final int WHITE = 0xFFFFFFFF, GREY = 0xFFAAAAAA, DIM = 0xFF777777;
    private static final int GOOD = 0xFF4ADE80, WARN = 0xFFFBBF24, BAD = 0xFFF87171;
    private static final int REQ = 11, DELAY_RANGE = 400;

    private Huddle huddle;
    private float dp;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout body, delayBox, footer;
    private TextView banner, delayTitle, delayValue;
    private SeekBar delayBar;
    private String shownSig = "";
    private boolean draggingDelay;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        huddle = Huddle.get(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(20), px(28), px(20), px(32));
        scroll.addView(root);
        // Android 15+ draws apps under the status and button bars: keep the content clear of them.
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout());
            root.setPadding(px(20) + bars.left, px(28) + bars.top, px(20) + bars.right, px(32) + bars.bottom);
            return insets;
        });

        LinearLayout head = row();
        android.widget.ImageView mark = new android.widget.ImageView(this);
        mark.setImageResource(dev.player.R.drawable.ic_huddle);
        head.addView(mark, new LinearLayout.LayoutParams(px(40), px(40)));
        TextView title = text(" " + Huddle.NAME, 34, WHITE, true);
        head.addView(title);
        root.addView(head);
        TextView sub = text("Listen together, in perfect time.", 15, GREY, false);
        sub.setPadding(0, px(2), 0, px(18));
        root.addView(sub);

        banner = text("", 14, WHITE, false);
        banner.setPadding(px(14), px(12), px(14), px(12));
        banner.setBackground(round(0xFF3A2A12, 14));
        banner.setVisibility(View.GONE);
        root.addView(banner, matchWrap(0, 0, 0, 14));

        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        root.addView(body);

        root.addView(buildDelayBox());
        footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        root.addView(footer);
        setContentView(scroll);

        if (dev.player.TestMode.allowed(this)) huddle.handleDebugIntent(getIntent());
        Huddle.setUp(this, REQ);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (dev.player.TestMode.allowed(this)) huddle.handleDebugIntent(i);
    }

    @Override protected void onStart() {
        super.onStart();
        huddle.addListener(this);
        if (huddle.role() == Huddle.IDLE) huddle.discovery.startScan();
        handler.post(tick);
        render(true);
    }

    @Override protected void onStop() {
        handler.removeCallbacks(tick);
        huddle.removeListener(this);
        huddle.discovery.stopScan();
        super.onStop();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            render(false);
            handler.postDelayed(this, 1000);
        }
    };

    /** A room the user tapped before Bluetooth was on: join it once Bluetooth finds it. */
    private String pendingJoin;

    @Override public void onHuddleChanged() {
        if (huddle.role() == Huddle.IDLE && !huddle.discovery.isScanning()) huddle.discovery.startScan();
        if (pendingJoin != null && huddle.role() == Huddle.IDLE) {
            for (Discovery.Room r : huddle.discovery.rooms()) {
                if (r.rid.equals(pendingJoin) && (r.dev != null || r.host != null)) { pendingJoin = null; huddle.join(r); break; }
            }
        }
        render(false);
    }

    // ---- Drawing the screen ----

    /** Rebuilds the main part only when something the user sees changed. */
    private void render(boolean force) {
        String msg = huddle.message();
        banner.setText(msg);
        boolean good = msg.startsWith("Saved") || msg.startsWith("Sent") || msg.contains(" played ");
        boolean bad = msg.startsWith("Could not") || msg.startsWith("Lost") || msg.contains("removed")
                || msg.contains("did not") || msg.contains("blocks") || msg.startsWith("Update");
        banner.setBackground(round(good ? 0xFF143322 : bad ? 0xFF3A2A12 : CARD2, 14));
        banner.setVisibility(msg.isEmpty() ? View.GONE : View.VISIBLE);
        String sig = signature();
        if (force || !sig.equals(shownSig)) {
            shownSig = sig;
            body.removeAllViews();
            footer.removeAllViews();
            switch (huddle.role()) {
                case Huddle.IDLE: buildIdle(); break;
                case Huddle.JOINING: buildJoining(); break;
                case Huddle.HOSTING: buildHosting(); break;
                case Huddle.JOINED: buildJoined(); break;
            }
        }
        boolean on = huddle.role() == Huddle.HOSTING || huddle.role() == Huddle.JOINED;
        delayBox.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) updateDelay();
    }

    private String signature() {
        StringBuilder b = new StringBuilder().append(huddle.role()).append('|').append(huddle.roomName());
        if (huddle.role() == Huddle.IDLE) {
            for (Discovery.Room r : huddle.discovery.rooms()) b.append('|').append(r.rid).append(r.name).append(r.how());
            b.append(huddle.myName()).append(huddle.discovery.directAllowed()).append(locationOn())
                    .append(huddle.discovery.bluetoothOn());
        } else {
            for (Huddle.Person p : huddle.people()) b.append('|').append(p.name).append(p.status);
            for (dev.player.huddle.core.HostCore.Member m : huddle.requests()) b.append("|?").append(m.name);
            b.append(huddle.askFirst()).append(huddle.waitCode());
            b.append(huddle.syncText()).append(huddle.guestsCanControl()).append(huddle.clockText())
                    .append(huddle.discovery.bluetoothOn());
            b.append(huddle.syncErrorMs() / 5);
            Song s = Player.get().getCurrent();
            b.append(s == null ? "" : s.title).append(huddle.canSaveCurrent());
        }
        return b.toString();
    }

    private void buildIdle() {
        LinearLayout start = card(WHITE);
        LinearLayout sr = row();
        android.widget.ImageView m = new android.widget.ImageView(this);
        m.setImageResource(dev.player.R.drawable.ic_huddle);
        m.setColorFilter(0xFF000000);
        sr.addView(m, new LinearLayout.LayoutParams(px(30), px(30)));
        sr.addView(text("  Start a " + Huddle.NAME, 22, 0xFF000000, true));
        start.addView(sr);
        TextView t = text("Phones nearby can join and hear your music in sync.", 14, 0xFF444444, false);
        t.setPadding(0, px(4), 0, 0);
        start.addView(t);
        tap(start, () -> {
            huddle.host();
            if (huddle.discovery.bluetoothOff()) askBluetooth();    // phones off this Wi-Fi find the host over Bluetooth
        });
        body.addView(start, matchWrap(0, 0, 0, 26));

        LinearLayout head = row();
        View dot = new View(this);
        dot.setBackground(round(GOOD, 5));
        head.addView(dot, new LinearLayout.LayoutParams(px(10), px(10)));
        pulse(dot);
        TextView nearby = text("  Nearby", 17, WHITE, true);
        head.addView(nearby);
        body.addView(head, matchWrap(0, 0, 0, 10));

        List<Discovery.Room> rooms = huddle.discovery.rooms();
        if (rooms.isEmpty()) {
            TextView empty = text("Looking for " + Huddle.NAME + "s… The other phone must have this app open "
                    + "and tap “Start a " + Huddle.NAME + "”.", 14, GREY, false);
            empty.setPadding(px(2), px(4), px(2), px(8));
            body.addView(empty);
        }
        for (Discovery.Room r : rooms) {
            LinearLayout c = card(CARD);
            c.setOrientation(LinearLayout.HORIZONTAL);
            c.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            words.addView(text(r.name == null ? "Phone nearby" : r.name, 17, WHITE, true));
            words.addView(text(r.how(), 13, GREY, false));
            c.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            c.addView(pill("Join", WHITE, 0xFF000000));
            tap(c, () -> {
                // Not on the same Wi-Fi and Bluetooth is off: the private join details need Bluetooth.
                if (r.host == null && r.dev == null && huddle.discovery.bluetoothOff()) {
                    pendingJoin = r.rid;
                    askBluetooth();
                } else huddle.join(r);
            });
            body.addView(c, matchWrap(0, 0, 0, 10));
        }

        if (!huddle.discovery.bluetoothOn() && rooms.isEmpty()) {
            hint("Turn on Bluetooth to find phones that are not on your Wi‑Fi.", "Turn on", this::askBluetooth);
        }
        if (!huddle.discovery.directAllowed()) {
            hint("Allow “Nearby devices” to find phones that are not on your Wi‑Fi.", "Allow",
                    () -> requestPermissions(new String[] { Discovery.directPermission() }, REQ));
        } else if (Build.VERSION.SDK_INT < 33 && !locationOn()) {
            hint("Turn on Location to find phones that are not on your Wi‑Fi. Android needs it for this.",
                    "Settings", () -> startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
        }

        LinearLayout me = row();
        me.setPadding(px(2), px(22), px(2), 0);
        me.addView(text("You appear as ", 14, DIM, false));
        me.addView(text(huddle.myName(), 14, WHITE, true));
        TextView change = text("   Change", 14, GREY, false);
        me.addView(change);
        tap(me, this::editName);
        body.addView(me);
    }

    private void buildJoining() {
        LinearLayout c = card(CARD);
        c.addView(text("Joining " + huddle.roomName() + "…", 20, WHITE, true));
        int code = huddle.waitCode();
        String msg = code >= 0 ? "Waiting for the host to let you in." : "Connecting the phones. This takes a few seconds.";
        TextView t = text(msg, 14, GREY, false);
        t.setPadding(0, px(4), 0, 0);
        c.addView(t);
        if (code >= 0) {
            TextView k = text(String.format("%04d", code), 30, WHITE, true);
            k.setLetterSpacing(0.3f);
            k.setPadding(0, px(12), 0, 0);
            c.addView(k);
            c.addView(text("The host sees the same code.", 12, DIM, false));
        }
        body.addView(c, matchWrap(0, 0, 0, 16));
        footer.addView(button("Cancel", false, () -> huddle.leave()));
    }

    private void buildHosting() {
        LinearLayout c = card(CARD);
        c.addView(text("You are hosting", 22, WHITE, true));
        TextView t = text("Play any song. Everyone here hears it at the same moment.", 14, GREY, false);
        t.setPadding(0, px(4), 0, 0);
        c.addView(t);
        nowPlaying(c);
        body.addView(c, matchWrap(0, 0, 0, 22));
        if (!huddle.discovery.bluetoothOn()) {
            hint("Turn on Bluetooth so phones that are not on your Wi‑Fi can find you.", "Turn on", this::askBluetooth);
        }

        for (dev.player.huddle.core.HostCore.Member m : huddle.requests()) {
            LinearLayout r = card(WHITE);
            r.addView(text(m.name + " wants to join", 17, 0xFF000000, true));
            r.addView(text("Code " + String.format("%04d", m.code()) + " · check it on their phone", 13, 0xFF555555, false));
            LinearLayout btns = row();
            btns.setPadding(0, px(12), 0, 0);
            TextView allow = pill("Allow", 0xFF000000, WHITE);
            allow.setOnClickListener(v -> huddle.allow(m));
            btns.addView(allow);
            TextView no = text("   Not now", 14, 0xFF555555, true);
            no.setOnClickListener(v -> huddle.deny(m));
            btns.addView(no);
            r.addView(btns);
            body.addView(r, matchWrap(0, 0, 0, 12));
        }

        section("In this " + Huddle.NAME);
        List<Huddle.Person> people = huddle.people();
        for (Huddle.Person p : people) personRow(p);
        if (people.size() <= 1) {
            TextView w = text("Waiting for others… Ask them to open " + Huddle.NAME + " and tap your name.", 14, GREY, false);
            w.setPadding(px(2), px(6), px(2), px(6));
            body.addView(w);
        }

        LinearLayout sw = row();
        sw.setPadding(px(2), px(18), px(2), px(6));
        TextView l = text("Others can play, pause and skip", 15, WHITE, false);
        sw.addView(l, new LinearLayout.LayoutParams(0, -2, 1));
        Switch s = new Switch(this);
        s.setChecked(huddle.guestsCanControl());
        s.setThumbTintList(ColorStateList.valueOf(WHITE));
        s.setOnCheckedChangeListener((v, on) -> huddle.setGuestsCanControl(on));
        sw.addView(s);
        body.addView(sw);

        LinearLayout sw2 = row();
        sw2.setPadding(px(2), px(6), px(2), px(6));
        LinearLayout w2 = new LinearLayout(this);
        w2.setOrientation(LinearLayout.VERTICAL);
        w2.addView(text("Ask before people join", 15, WHITE, false));
        w2.addView(text("Good on public Wi‑Fi", 12, DIM, false));
        sw2.addView(w2, new LinearLayout.LayoutParams(0, -2, 1));
        Switch s2 = new Switch(this);
        s2.setChecked(huddle.askFirst());
        s2.setThumbTintList(ColorStateList.valueOf(WHITE));
        s2.setOnCheckedChangeListener((v, on) -> huddle.setAskFirst(on));
        sw2.addView(s2);
        body.addView(sw2);

        footer.addView(button("End " + Huddle.NAME, true, () -> huddle.leave()), matchWrap(0, 22, 0, 0));
    }

    private void buildJoined() {
        LinearLayout c = card(CARD);
        c.addView(text("Listening with " + huddle.roomName(), 22, WHITE, true));
        String sync = huddle.syncText();
        LinearLayout st = row();
        st.setPadding(0, px(10), 0, 0);
        View dot = new View(this);
        int col = sync.startsWith("In sync") ? GOOD : sync.startsWith("Catching") || sync.startsWith("Getting") ? WARN : GREY;
        dot.setBackground(round(col, 5));
        st.addView(dot, new LinearLayout.LayoutParams(px(10), px(10)));
        st.addView(text("  " + sync, 16, WHITE, true));
        c.addView(st);
        String clock = huddle.clockText();
        if (!clock.isEmpty()) {
            TextView d = text("Clock match " + clock + " · off by " + Math.abs(huddle.syncErrorMs()) + " ms", 12, DIM, false);
            d.setPadding(px(20), px(2), 0, 0);
            c.addView(d);
        }
        nowPlaying(c);
        body.addView(c, matchWrap(0, 0, 0, 22));

        section("In this " + Huddle.NAME);
        for (Huddle.Person p : huddle.people()) personRow(p);

        Song cur = Player.get().getCurrent();
        if (cur != null && !cur.isExternal()) {
            body.addView(button("Play “" + cur.title + "” for everyone", false, () -> huddle.shareCurrent()),
                    matchWrap(0, 18, 0, 0));
        }
        if (huddle.canSaveCurrent()) {
            body.addView(button("Save this song to my music", false, () -> huddle.saveCurrent()), matchWrap(0, 18, 0, 0));
        }
        TextView tip = text("Tip: any song you pick in your library now plays for everyone.", 13, DIM, false);
        tip.setPadding(px(2), px(10), px(2), 0);
        body.addView(tip);
        footer.addView(button("Leave", true, () -> huddle.leave()), matchWrap(0, 22, 0, 0));
    }

    private void nowPlaying(LinearLayout c) {
        Song s = Player.get().getCurrent();
        View line = new View(this);
        line.setBackgroundColor(LINE);
        c.addView(line, matchWrap(0, 16, 0, 12, 1));
        c.addView(text("NOW PLAYING", 11, DIM, true));
        LinearLayout r = row();
        r.setPadding(0, px(8), 0, 0);
        android.widget.ImageView art = new android.widget.ImageView(this);
        art.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        art.setBackground(round(CARD2, 10));
        art.setClipToOutline(true);
        art.setImageResource(dev.player.R.drawable.ic_note);
        art.setPadding(px(14), px(14), px(14), px(14));
        r.addView(art, new LinearLayout.LayoutParams(px(56), px(56)));
        if (s != null) {
            dev.player.library.ArtLoader.get(this).load(s, 168, bmp -> {
                if (bmp == null) return;
                art.setPadding(0, 0, 0, 0);
                art.setImageBitmap(bmp);
            });
        }
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(px(14), 0, 0, 0);
        TextView t = text(s == null ? "Nothing yet" : s.title, 17, WHITE, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(t);
        if (s != null) {
            TextView a = text(s.artist, 14, GREY, false);
            a.setSingleLine(true);
            a.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(a);
        }
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(r);
    }

    /** A soft colour from a name, so each person keeps the same colour. */
    private static int avatarColor(String name) {
        int[] colors = { 0xFFF9A8D4, 0xFF93C5FD, 0xFF86EFAC, 0xFFFCD34D, 0xFFC4B5FD, 0xFFFDBA74, 0xFF67E8F9 };
        return colors[(name.hashCode() & 0x7fffffff) % colors.length];
    }

    private void personRow(Huddle.Person p) {
        LinearLayout r = row();
        r.setPadding(px(14), px(12), px(14), px(12));
        r.setBackground(round(CARD, 14));
        TextView avatar = text(p.name.isEmpty() ? "?" : p.name.substring(0, 1).toUpperCase(), 16, 0xFF000000, true);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(round(p.me ? WHITE : avatarColor(p.name), 18));
        r.addView(avatar, new LinearLayout.LayoutParams(px(36), px(36)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(px(12), 0, 0, 0);
        words.addView(text(p.name + (p.me ? " (you)" : ""), 15, WHITE, true));
        if (!p.status.isEmpty()) {
            int col = p.status.startsWith("In sync") ? GOOD : p.status.startsWith("Getting") || p.status.startsWith("Catching") ? WARN : GREY;
            words.addView(text(p.status, 13, col, false));
        }
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (huddle.role() == Huddle.HOSTING && !p.me) {
            TextView x = text("Remove", 13, GREY, false);
            x.setPadding(px(10), px(6), px(4), px(6));
            x.setOnClickListener(v -> new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Remove " + p.name + " from the " + Huddle.NAME + "?")
                    .setPositiveButton("Remove", (d, w) -> huddle.remove(p))
                    .setNegativeButton("Cancel", null).show());
            r.addView(x);
        }
        body.addView(r, matchWrap(0, 0, 0, 8));
    }

    private View buildDelayBox() {
        delayBox = card(CARD);
        delayTitle = text("", 15, WHITE, true);
        delayBox.addView(delayTitle);
        TextView why = text("Bluetooth adds a short delay. If this phone sounds ahead or behind the others, "
                + "move the slider. It is saved for these headphones.", 13, GREY, false);
        why.setPadding(0, px(4), 0, px(10));
        delayBox.addView(why);
        delayBar = new SeekBar(this);
        delayBar.setMax(DELAY_RANGE * 2 / 10);
        delayBar.setProgressTintList(ColorStateList.valueOf(WHITE));
        delayBar.setThumbTintList(ColorStateList.valueOf(WHITE));
        delayBar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF555555));
        delayBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                if (!user) return;
                huddle.setDelayMs(v * 10 - DELAY_RANGE);
                updateDelay();
            }
            @Override public void onStartTrackingTouch(SeekBar s) { draggingDelay = true; }
            @Override public void onStopTrackingTouch(SeekBar s) { draggingDelay = false; }
        });
        delayBox.addView(delayBar);
        LinearLayout ends = row();
        TextView early = text("Plays earlier", 12, DIM, false);
        ends.addView(early, new LinearLayout.LayoutParams(0, -2, 1));
        delayValue = text("", 13, WHITE, true);
        delayValue.setOnClickListener(v -> { huddle.setDelayMs(0); updateDelay(); });
        ends.addView(delayValue);
        TextView late = text("Plays later", 12, DIM, false);
        late.setGravity(Gravity.END);
        ends.addView(late, new LinearLayout.LayoutParams(0, -2, 1));
        delayBox.addView(ends);
        LinearLayout.LayoutParams lp = matchWrap(0, 22, 0, 0);
        delayBox.setLayoutParams(lp);
        return delayBox;
    }

    private void updateDelay() {
        int ms = huddle.delayMs();
        delayTitle.setText("Sound delay · " + huddle.outputName());
        delayValue.setText(ms == 0 ? "0 ms" : (ms > 0 ? "+" : "") + ms + " ms");
        if (!draggingDelay) delayBar.setProgress((ms + DELAY_RANGE) / 10);
    }

    // ---- Small actions ----

    private void editName() {
        EditText e = new EditText(this);
        e.setText(huddle.myName());
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        e.setSelectAllOnFocus(true);
        FrameLayout f = new FrameLayout(this);
        f.setPadding(px(20), px(8), px(20), 0);
        f.addView(e);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Your name").setView(f)
                .setPositiveButton("Save", (d, w) -> { if (!e.getText().toString().trim().isEmpty()) huddle.setMyName(e.getText().toString()); })
                .setNegativeButton("Cancel", null).show();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code != REQ) return;
        Huddle.afterPermissions(this);
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED && huddle.role() == Huddle.IDLE) {
            huddle.discovery.stopScan();
            huddle.discovery.startScan();
        }
        render(true);
    }

    private boolean locationOn() {
        LocationManager lm = getSystemService(LocationManager.class);
        return lm == null || lm.isLocationEnabled();
    }

    // ---- View helpers ----

    private void section(String s) {
        TextView t = text(s, 17, WHITE, true);
        t.setPadding(px(2), 0, 0, px(10));
        body.addView(t);
    }

    /** Android's own "Turn on Bluetooth?" box: one tap, no trip to Settings. */
    private void askBluetooth() {
        try { startActivity(new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)); }
        catch (Exception e) { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
    }

    private void hint(String s, String action, Runnable r) {
        LinearLayout c = card(CARD2);
        c.addView(text(s, 14, GREY, false));
        TextView a = text(action, 14, WHITE, true);
        a.setPadding(0, px(8), 0, 0);
        c.addView(a);
        tap(c, r);
        body.addView(c, matchWrap(0, 12, 0, 0));
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private LinearLayout card(int color) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(px(18), px(18), px(18), px(18));
        c.setBackground(round(color, 20));
        return c;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private TextView pill(String s, int bg, int fg) {
        TextView t = text(s, 14, fg, true);
        t.setPadding(px(18), px(8), px(18), px(8));
        t.setBackground(round(bg, 18));
        return t;
    }

    private TextView button(String s, boolean danger, Runnable r) {
        TextView t = text(s, 16, danger ? BAD : WHITE, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(16), px(15), px(16), px(15));
        GradientDrawable g = round(0, 16);
        g.setStroke(px(1), danger ? 0xFF5A2A2A : 0xFF444444);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), g, null));
        t.setOnClickListener(v -> r.run());
        return t;
    }

    private void tap(View v, Runnable r) {
        android.graphics.drawable.Drawable bg = v.getBackground();
        GradientDrawable mask = round(WHITE, 20);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33888888), bg, mask));
        v.setOnClickListener(x -> r.run());
    }

    private void pulse(View v) {
        ObjectAnimator a = ObjectAnimator.ofFloat(v, View.ALPHA, 1f, 0.25f);
        a.setDuration(900);
        a.setRepeatMode(ValueAnimator.REVERSE);
        a.setRepeatCount(ValueAnimator.INFINITE);
        a.start();
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusDp * dp);
        return g;
    }

    private LinearLayout.LayoutParams matchWrap(int l, int t, int r, int b) { return matchWrap(l, t, r, b, -2); }

    private LinearLayout.LayoutParams matchWrap(int l, int t, int r, int b, int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
        lp.setMargins(px(l), px(t), px(r), px(b));
        return lp;
    }

    private int px(float v) { return Math.round(v * dp); }
}
