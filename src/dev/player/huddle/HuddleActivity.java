package dev.player.huddle;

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
import android.widget.LinearLayout;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.BaseAdapter;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import dev.player.library.Folder;
import dev.player.library.Library;
import dev.player.library.MusicFolders;
import dev.player.library.Text;
import dev.player.library.Song;
import dev.player.R;
import dev.player.ui.Icons;
import dev.player.playback.Player;

import java.util.ArrayList;
import java.util.List;

/** The listen-together screen: start or join a session, choose music and control playback. */
public class HuddleActivity extends Activity implements Huddle.Listener {
    private static final int BG = 0xFF000000, CARD = 0xFF181818, CARD2 = 0xFF222222, LINE = 0xFF2A2A2A;
    private static final int WHITE = 0xFFFFFFFF, GREY = 0xFFAAAAAA, DIM = 0xFF777777;
    private static final int GOOD = 0xFF4ADE80, WARN = 0xFFFBBF24, BAD = 0xFFF87171;
    private static final int REQ = 11;

    private Huddle huddle;
    private float dp;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout body, footer;
    private TextView banner, timing;
    private String shownSig = "";
    private SongPicker chooser;
    private TextView elapsed;
    private SeekBar timeline;
    private boolean scrubbing;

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
        ImageButton back = new ImageButton(this);
        back.setImageDrawable(Icons.make(this, Icons.BACK, WHITE, 24));
        back.setContentDescription("Back to Crate");
        back.setBackground(round(BG, 24));
        tap(back, this::backToPlayer);
        LinearLayout.LayoutParams backSize = new LinearLayout.LayoutParams(px(48), px(48));
        backSize.leftMargin = -px(10);
        backSize.rightMargin = px(4);
        head.addView(back, backSize);
        android.widget.ImageView mark = new android.widget.ImageView(this);
        mark.setImageResource(dev.player.R.drawable.ic_huddle);
        head.addView(mark, new LinearLayout.LayoutParams(px(32), px(32)));
        TextView title = text(" " + Huddle.NAME, 26, WHITE, true);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton settings = new ImageButton(this);
        settings.setContentDescription("Huddle settings");
        settings.setImageDrawable(Icons.make(this, Icons.SETTINGS, WHITE, 24));
        settings.setBackground(round(CARD, 24));
        tap(settings, this::settings);
        head.addView(settings, new LinearLayout.LayoutParams(px(48), px(48)));
        root.addView(head, matchWrap(0, 0, 0, 18));

        banner = text("", 14, WHITE, false);
        banner.setPadding(px(14), px(12), px(14), px(12));
        banner.setBackground(round(0xFF3A2A12, 14));
        banner.setVisibility(View.GONE);
        root.addView(banner, matchWrap(0, 0, 0, 14));

        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        root.addView(body);

        footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        root.addView(footer);
        setContentView(scroll);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::backToPlayer);
        }

        if (dev.player.TestMode.allowed(this)) huddle.handleDebugIntent(getIntent());
        Huddle.setUp(this, REQ);
    }

    @Override public void onBackPressed() { backToPlayer(); }

    private void backToPlayer() {
        // A notification can open Huddle without a player screen beneath it.
        if (isTaskRoot()) {
            startActivity(new Intent(this, dev.player.MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
        finish();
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
            handler.postDelayed(this, 500);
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
        if (!msg.contentEquals(banner.getText())) {
            updateBanner(msg);
        }
        if (chooser != null) chooser.refresh();
        String sig = signature();
        if (scrubbing && timeline != null && huddle.sessionSong() == timeline.getTag()) return;
        if (force || !sig.equals(shownSig)) {
            scrubbing = false;
            timeline = null;
            if (chooser != null && !huddle.canControl()) chooser.dismiss();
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
        if (timing != null) updateTiming();
        if (timeline != null && !scrubbing) {
            int pos = Player.get().getPosition();
            timeline.setProgress(pos);
            String label = time(pos);
            if (!label.contentEquals(elapsed.getText())) elapsed.setText(label);
        }
    }

    private void updateBanner(String msg) {
        banner.setText(msg);
        boolean good = msg.startsWith("Saved") || msg.startsWith("Sent");
        boolean bad = msg.startsWith("Could not") || msg.startsWith("Lost") || msg.contains("removed")
                || msg.contains("did not") || msg.contains("blocks") || msg.startsWith("Update");
        banner.setBackground(round(good ? 0xFF143322 : bad ? 0xFF3A2A12 : CARD2, 14));
        banner.setVisibility(msg.isEmpty() ? View.GONE : View.VISIBLE);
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
            b.append(huddle.waitCode()).append(huddle.syncText()).append(huddle.discovery.bluetoothOn());
            Song s = huddle.sessionSong();
            b.append(s == null ? "" : s.path).append(Player.get().isPlaying());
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
        int count = huddle.people().size();
        c.addView(text(count == 1 ? "Hosting" : "Hosting  ·  " + count + " connected", 16, WHITE, true));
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

        section("People");
        List<Huddle.Person> people = huddle.people();
        for (Huddle.Person p : people) personRow(p);
        if (people.size() <= 1) {
            TextView w = text("Ask others to open Huddle and tap your name.", 14, GREY, false);
            w.setPadding(px(2), px(6), px(2), px(6));
            body.addView(w);
        }

        footer.addView(button("End " + Huddle.NAME, true, () -> huddle.leave()), matchWrap(0, 22, 0, 0));
    }

    private void buildJoined() {
        LinearLayout c = card(CARD);
        String sync = huddle.syncText();
        int col = sync.startsWith("In sync") ? GOOD : sync.startsWith("Catching") || sync.startsWith("Getting") ? WARN : WHITE;
        c.addView(text(sync, 16, col, true));
        nowPlaying(c);
        body.addView(c, matchWrap(0, 0, 0, 22));

        section("People");
        for (Huddle.Person p : huddle.people()) personRow(p);

        footer.addView(button("Leave", true, () -> huddle.leave()), matchWrap(0, 22, 0, 0));
    }

    private void nowPlaying(LinearLayout c) {
        Song s = huddle.sessionSong();
        View line = new View(this);
        line.setBackgroundColor(LINE);
        c.addView(line, matchWrap(0, 16, 0, 12, 1));
        if (s == null) {
            c.addView(text("Anyone can choose a song.", 15, WHITE, true));
            addPicker(c);
            return;
        }
        LinearLayout r = row();
        android.widget.ImageView art = new android.widget.ImageView(this);
        art.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        art.setBackground(round(CARD2, 10));
        art.setClipToOutline(true);
        art.setImageResource(dev.player.R.drawable.ic_note);
        art.setPadding(px(14), px(14), px(14), px(14));
        r.addView(art, new LinearLayout.LayoutParams(px(56), px(56)));
        dev.player.library.ArtLoader.get(this).load(s, 168, bmp -> {
            if (bmp == null) return;
            art.setPadding(0, 0, 0, 0);
            art.setImageBitmap(bmp);
        });
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(px(14), 0, 0, 0);
        TextView t = text(s.label(), 17, WHITE, true);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(t);
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(r);

        Player player = Player.get();
        int duration = Math.max(1, s.duration > 0 ? s.duration : player.getDuration());
        timeline = new SeekBar(this);
        timeline.setTag(s);
        timeline.setContentDescription("Song position");
        timeline.setMax(duration);
        timeline.setProgressTintList(ColorStateList.valueOf(WHITE));
        timeline.setThumbTintList(ColorStateList.valueOf(WHITE));
        timeline.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF555555));
        timeline.setPadding(px(9), 0, px(9), 0);
        c.addView(timeline, matchWrap(0, 6, 0, 0, px(40)));
        LinearLayout times = row();
        elapsed = text(time(player.getPosition()), 12, GREY, false);
        times.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1));
        times.addView(text(time(duration), 12, GREY, false));
        c.addView(times);
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int ms, boolean user) {
                if (user) elapsed.setText(time(ms));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { scrubbing = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                scrubbing = false;
                if (s == huddle.sessionSong()) player.seekTo(bar.getProgress());
            }
        });
        LinearLayout controls = row();
        controls.setGravity(Gravity.CENTER);
        controls.addView(control("Previous song", R.drawable.ic_prev, false, player::prev));
        boolean playing = player.isPlaying();
        controls.addView(control(playing ? "Pause" : "Play", playing ? R.drawable.ic_pause : R.drawable.ic_play,
                true, player::toggle));
        controls.addView(control("Next song", R.drawable.ic_next, false, player::next));
        c.addView(controls, matchWrap(0, 0, 0, 0));
        addPicker(c);
    }

    private ImageButton control(String label, int icon, boolean primary, Runnable action) {
        ImageButton b = new ImageButton(this);
        int size = primary ? 60 : 52;
        b.setImageResource(icon);
        b.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        b.setColorFilter(primary ? BG : WHITE);
        b.setBackground(round(primary ? WHITE : CARD, size / 2f));
        b.setPadding(px(8), px(8), px(8), px(8));
        b.setContentDescription(label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(size), px(size));
        if (primary) lp.setMargins(px(22), 0, px(22), 0);
        b.setLayoutParams(lp);
        tap(b, () -> { if (huddle.canControl()) { action.run(); render(false); } });
        return b;
    }

    private static String time(int ms) {
        int sec = Math.max(0, ms / 1000);
        return (sec / 60) + ":" + (sec % 60 < 10 ? "0" : "") + sec % 60;
    }

    private void addPicker(LinearLayout c) {
        TextView pick = button("Choose a song", false, this::pickSong);
        if (huddle.sessionSong() == null) {
            pick.setBackground(round(WHITE, 16));
            pick.setTextColor(BG);
        }
        c.addView(pick, matchWrap(0, 14, 0, 0));
    }

    private void pickSong() {
        if (!Library.hasPermission(this)) {
            if (!huddle.sharedSongs().isEmpty()) showSongs();
            else Huddle.setUp(this, REQ);
            return;
        }
        Library.get().load(this, () -> {
            if (isFinishing() || isDestroyed() || !huddle.canControl() || chooser != null) return;
            showSongs();
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == MusicFolders.REQ_PICK && result == RESULT_OK && data != null
                && MusicFolders.handleResult(this, data)) {
            Library.get().load(this, () -> {
                if (!isDestroyed() && !isFinishing() && huddle.canControl() && chooser == null)
                    showSongs();
            });
        }
    }

    private void showSongs() {
        chooser = new SongPicker();
        chooser.open();
    }

    private final class SongPicker extends BaseAdapter {
        private final android.app.Dialog dialog = new android.app.Dialog(HuddleActivity.this,
                android.R.style.Theme_Material_NoActionBar);
        private final ListView list = new ListView(HuddleActivity.this);
        private final EditText search = new EditText(HuddleActivity.this);
        private final TextView mine = tab(), saved = tab(), shared = tab();
        private final TextView empty = text("", 16, GREY, false);
        private final TextView add = button("Add a music folder", false, () -> {
            dismiss();
            startActivityForResult(MusicFolders.pickIntent(), MusicFolders.REQ_PICK);
        });
        private final ArrayList<Song> shown = new ArrayList<>();
        private List<Song> history = huddle.sharedSongs();
        private boolean inSaved;
        private boolean inRoom = library().isEmpty() && !history.isEmpty();
        private int version = -1;
        private Song current;
        private final ArrayList<Folder> people = new ArrayList<>();
        private final TextView up = text("", 16, WHITE, true);
        private String folder;
        private boolean folderList() { return inSaved && folder == null; }

        private void openFolder(String path) {
            folder = path;
            if (search.length() > 0) search.setText("");
            else filter();
        }

        private List<Song> library() {
            return Library.hasPermission(HuddleActivity.this) ? Library.get().songs() : java.util.Collections.emptyList();
        }

        private TextView tab() {
            TextView t = text("", 14, WHITE, true);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine();
            return t;
        }

        void open() {
            LinearLayout pane = card(0xFF101010);
            pane.setPadding(px(18), px(12), px(18), 0);
            LinearLayout header = row();
            header.addView(text("Play for everyone", 23, WHITE, true), new LinearLayout.LayoutParams(0, -2, 1));
            ImageButton close = new ImageButton(HuddleActivity.this);
            close.setImageDrawable(Icons.make(HuddleActivity.this, Icons.CLOSE, WHITE, 21));
            close.setContentDescription("Close song picker");
            close.setBackground(round(CARD2, 22));
            tap(close, this::dismiss);
            header.addView(close, new LinearLayout.LayoutParams(px(44), px(44)));
            pane.addView(header);

            search.setHint("Search songs, artists or albums");
            search.setSingleLine();
            search.setTextSize(15);
            search.setTextColor(WHITE);
            search.setHintTextColor(GREY);
            search.setBackground(round(CARD2, 14));
            search.setPadding(px(14), 0, px(12), 0);
            search.setCompoundDrawablesWithIntrinsicBounds(Icons.make(HuddleActivity.this, Icons.SEARCH, GREY, 20), null, null, null);
            search.setCompoundDrawablePadding(px(10));
            search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
            search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            pane.addView(search, matchWrap(0, 14, 0, 14, px(48)));

            LinearLayout tabs = row();
            tabs.setBackground(round(CARD2, 22));
            tabs.setPadding(px(3), px(3), px(3), px(3));
            tabs.addView(mine, new LinearLayout.LayoutParams(0, -1, 1));
            tabs.addView(saved, new LinearLayout.LayoutParams(0, -1, 1));
            tabs.addView(shared, new LinearLayout.LayoutParams(0, -1, 1));
            pane.addView(tabs, matchWrap(0, 0, 0, 12, px(44)));
            up.setCompoundDrawablesWithIntrinsicBounds(Icons.make(HuddleActivity.this, Icons.BACK, WHITE, 20), null, null, null);
            up.setCompoundDrawablePadding(px(10));
            up.setGravity(Gravity.CENTER_VERTICAL);
            up.setOnClickListener(v -> openFolder(null));
            pane.addView(up, matchWrap(0, 0, 0, 6, px(44)));
            dialog.setOnKeyListener((d, key, event) -> {
                if (key != android.view.KeyEvent.KEYCODE_BACK || !inSaved || folder == null) return false;
                if (event.getAction() == android.view.KeyEvent.ACTION_UP) openFolder(null);
                return true;
            });
            mine.setOnClickListener(v -> { inSaved = inRoom = false; filter(); });
            saved.setOnClickListener(v -> { inRoom = false; inSaved = true; openFolder(null); });
            shared.setOnClickListener(v -> { inSaved = false; inRoom = true; filter(); });

            LinearLayout blank = new LinearLayout(HuddleActivity.this);
            blank.setOrientation(LinearLayout.VERTICAL);
            blank.setGravity(Gravity.CENTER);
            empty.setGravity(Gravity.CENTER);
            blank.addView(empty, matchWrap(10, 0, 10, 18));
            blank.addView(add);
            pane.addView(blank, new LinearLayout.LayoutParams(-1, 0, 1));
            list.setEmptyView(blank);
            list.setDivider(null);
            list.setFastScrollEnabled(true);
            list.setAdapter(this);
            list.setOnItemClickListener((parent, view, index, id) -> {
                if (folderList()) {
                    if (index < people.size()) openFolder(people.get(index).path);
                    return;
                }
                if (!huddle.canControl() || index >= shown.size()) return;
                Player.get().play(new ArrayList<>(shown), index);
                dismiss();
                render(true);
            });
            pane.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
            search.addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int count, int after) {}
                public void afterTextChanged(android.text.Editable e) { filter(); }
                public void onTextChanged(CharSequence s, int a, int before, int count) {}
            });
            refresh();
            android.view.Window w = dialog.getWindow();
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            w.setNavigationBarColor(BG);
            w.setStatusBarColor(BG);
            w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            pane.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
                v.setPadding(px(18) + bars.left, px(12) + bars.top, px(18) + bars.right, bars.bottom);
                return insets;
            });
            dialog.setContentView(pane);
            dialog.setOnDismissListener(d -> { if (chooser == this) chooser = null; });
            dialog.show();
        }

        void dismiss() { dialog.dismiss(); }

        void refresh() {
            List<Song> updated = huddle.sharedSongs();
            if (version == Library.get().version() && history.equals(updated) && current == huddle.sessionSong()) return;
            current = huddle.sessionSong();
            history = updated;
            version = Library.get().version();
            filter();
        }

        private void filter() {
            List<Song> local = library();
            mine.setText("My music");
            saved.setText("Shared songs");
            shared.setText("This Huddle");
            for (TextView t : new TextView[]{ mine, saved, shared }) {
                boolean selected = t == (inRoom ? shared : inSaved ? saved : mine);
                t.setBackground(round(selected ? WHITE : CARD2, 19));
                t.setTextColor(selected ? BG : GREY);
                t.setSelected(selected);
            }
            String q = Text.fold(search.getText().toString().trim());
            people.clear();
            shown.clear();
            Folder selected = null;
            if (inSaved && !local.isEmpty()) {
                for (Folder f : Library.get().sharedFolders()) {
                    if (f.path.equals(folder)) selected = f;
                    if (q.isEmpty() || Text.fold(f.label).contains(q) || Text.fold(f.name).contains(q)
                            || f.songs.stream().anyMatch(song -> matches(song, q))) people.add(f);
                }
            }
            if (selected == null) folder = null;
            up.setVisibility(selected == null ? View.GONE : View.VISIBLE);
            if (selected != null) up.setText(selected.label);
            search.setHint(folderList() ? "Search senders or songs" : "Search songs, artists or albums");
            List<Song> source = inRoom ? history : selected != null ? selected.songs : local;
            if (!folderList()) for (Song song : source) {
                if (matches(song, q) || (inRoom && Text.fold(huddle.sharedBy(song)).contains(q))) shown.add(song);
            }
            empty.setText(!q.isEmpty() ? "No matching results" : inRoom
                    ? "Songs played in this Huddle will appear here." : inSaved
                    ? "Songs you save from a Huddle appear here." : "Your music library is empty.");
            add.setVisibility(!inRoom && !inSaved && local.isEmpty() ? View.VISIBLE : View.GONE);
            notifyDataSetChanged();
            list.setSelection(0);
        }

        private boolean matches(Song s, String q) {
            return s.titleKey.contains(q) || s.artistKey.contains(q) || s.albumKey.contains(q) || s.fileKey.contains(q);
        }

        @Override public int getCount() { return folderList() ? people.size() : shown.size(); }
        @Override public Object getItem(int i) { return folderList() ? people.get(i) : shown.get(i); }
        @Override public long getItemId(int i) { return folderList() ? i : shown.get(i).id; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return folderList() ? 1 : 0; }

        private View folderRow(Folder f, View recycled) {
            LinearLayout item = (LinearLayout) recycled;
            if (item == null) {
                item = row();
                item.setPadding(0, px(9), px(8), px(9));
                android.widget.ImageView icon = new android.widget.ImageView(HuddleActivity.this);
                icon.setBackground(round(CARD2, 12));
                icon.setImageDrawable(Icons.make(HuddleActivity.this, Icons.FOLDER, WHITE, 24));
                item.addView(icon, new LinearLayout.LayoutParams(px(48), px(48)));
                TextView name = text("", 17, WHITE, true);
                name.setPadding(px(14), 0, px(10), 0);
                name.setMaxLines(2);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                item.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                item.addView(text("", 14, GREY, false));
            }
            ((TextView) item.getChildAt(1)).setText(f.label);
            int n = f.songs.size();
            ((TextView) item.getChildAt(2)).setText(n + (n == 1 ? " song" : " songs"));
            return item;
        }

        @Override public View getView(int i, View recycled, ViewGroup parent) {
            if (folderList()) return folderRow(people.get(i), recycled);
            Song song = shown.get(i);
            LinearLayout item = (LinearLayout) recycled;
            if (item == null) {
                item = row();
                item.setPadding(0, px(8), px(4), px(8));
                android.widget.ImageView art = new android.widget.ImageView(HuddleActivity.this);
                art.setBackground(round(CARD2, 10));
                art.setClipToOutline(true);
                art.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                item.addView(art, new LinearLayout.LayoutParams(px(52), px(52)));
                LinearLayout words = new LinearLayout(HuddleActivity.this);
                words.setOrientation(LinearLayout.VERTICAL);
                words.setPadding(px(13), 0, px(10), 0);
                for (int line = 0; line < 2; line++) {
                    TextView t = text("", line == 0 ? 16 : 14, line == 0 ? WHITE : GREY, line == 0);
                    t.setMaxLines(line == 0 ? 2 : 1);
                    t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    words.addView(t, matchWrap(0, line == 0 ? 0 : 3, 0, 0));
                }
                item.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
                item.addView(text("", 13, GREY, false));
                ImageButton lyrics = new ImageButton(HuddleActivity.this);
                lyrics.setBackgroundColor(android.graphics.Color.TRANSPARENT);
                lyrics.setImageDrawable(Icons.make(HuddleActivity.this, Icons.LYRICS, GREY, 22));
                lyrics.setFocusable(false);
                item.addView(lyrics, new LinearLayout.LayoutParams(px(48), px(48)));
            }
            android.widget.ImageView art = (android.widget.ImageView) item.getChildAt(0);
            if (art.getTag() != song) {
                art.setTag(song);
                art.setPadding(px(14), px(14), px(14), px(14));
                art.setImageResource(R.drawable.ic_note);
                dev.player.library.ArtLoader.get(HuddleActivity.this).load(song, px(52), bmp -> {
                    if (bmp == null || art.getTag() != song) return;
                    art.setPadding(0, 0, 0, 0);
                    art.setImageBitmap(bmp);
                });
            }
            LinearLayout words = (LinearLayout) item.getChildAt(1);
            boolean active = current != null && song.path.equals(current.path);
            TextView title = (TextView) words.getChildAt(0);
            title.setText(song.label());
            title.setTextColor(active ? GOOD : WHITE);
            TextView sender = (TextView) words.getChildAt(1);
            sender.setVisibility(inRoom ? View.VISIBLE : View.GONE);
            sender.setText(inRoom ? huddle.sharedBy(song) : "");
            ((TextView) item.getChildAt(2)).setText(time(song.duration));
            View lyrics = item.getChildAt(3);
            lyrics.setVisibility(inSaved || inRoom ? View.VISIBLE : View.GONE);
            lyrics.setContentDescription("Lyrics for " + song.label());
            lyrics.setOnClickListener(v -> {
                android.app.Dialog preview = new android.app.Dialog(HuddleActivity.this,
                        android.R.style.Theme_Material_NoActionBar);
                preview.setContentView(new dev.player.lyrics.LyricsScreen(HuddleActivity.this, preview::dismiss, song));
                preview.show();
            });
            return item;
        }
    }

    /** A soft colour from a name, so each person keeps the same colour. */
    private static int avatarColor(String name) {
        int[] colors = { 0xFFF9A8D4, 0xFF93C5FD, 0xFF86EFAC, 0xFFFCD34D, 0xFFC4B5FD, 0xFFFDBA74, 0xFF67E8F9 };
        return colors[(name.hashCode() & 0x7fffffff) % colors.length];
    }

    private void personRow(Huddle.Person p) {
        LinearLayout r = row();
        r.setPadding(px(2), px(6), px(2), px(6));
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

    private void settings() {
        LinearLayout pane = card(CARD);
        pane.addView(text("Huddle settings", 21, WHITE, true));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(pane);
        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setView(scroll).setPositiveButton("Done", null).create();
        if (huddle.role() == Huddle.IDLE || huddle.role() == Huddle.HOSTING) {
            Switch ask = new Switch(this);
            ask.setText("Ask before people join");
            ask.setTextColor(WHITE);
            ask.setTextSize(16);
            ask.setChecked(huddle.askFirst());
            ask.setOnCheckedChangeListener((v, on) -> huddle.setAskFirst(on));
            pane.addView(ask, matchWrap(0, 10, 0, 0, px(52)));
        }
        Switch keep = new Switch(this);
        keep.setText("Save received songs");
        keep.setTextColor(WHITE);
        keep.setTextSize(16);
        keep.setChecked(huddle.autoSave());
        keep.setOnCheckedChangeListener((v, on) -> huddle.setAutoSave(on));
        pane.addView(keep, matchWrap(0, 8, 0, 0, px(44)));
        pane.addView(text("Music / sender’s name", 14, GREY, false));
        pane.addView(text("Automatic sync", 16, WHITE, true), matchWrap(0, 16, 0, 4));
        timing = text("", 14, GREY, false);
        updateTiming();
        pane.addView(timing);
        Song song = huddle.sessionSong();
        if (song != null && huddle.canSaveCurrent()) {
            pane.addView(button("Save this song", false, () -> {
                dialog.dismiss();
                if (song == huddle.sessionSong()) huddle.saveCurrent();
            }), matchWrap(0, 16, 0, 0));
        }
        pane.addView(button("Add a music folder", false, () -> {
            dialog.dismiss();
            startActivityForResult(MusicFolders.pickIntent(), MusicFolders.REQ_PICK);
        }), matchWrap(0, 16, 0, 0));
        dialog.setOnDismissListener(d -> timing = null);
        dialog.show();
    }

    private void updateTiming() {
        String label = huddle.outputName();
        if (huddle.role() == Huddle.JOINED && huddle.syncText().equals("In sync"))
            label += "  ·  Estimated gap " + Math.abs(huddle.syncErrorMs()) + " ms";
        String link = huddle.connectionName();
        if (!link.isEmpty()) label += "\n" + link;
        if (!label.contentEquals(timing.getText())) timing.setText(label);
    }

    // ---- Small actions ----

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
