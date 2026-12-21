package dev.player.huddle;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.BaseAdapter;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.RoomVolume;
import dev.player.huddle.core.VolumeGroups;
import dev.player.huddle.core.VolumeGroups.Group;
import dev.player.library.Folder;
import dev.player.playlists.HuddleHistory;
import dev.player.playlists.PlaylistStore;
import dev.player.playlists.Playlist;
import dev.player.library.Library;
import dev.player.library.MusicFolders;
import dev.player.library.Text;
import dev.player.library.Song;
import dev.player.R;
import dev.player.ui.Icons;
import dev.player.ui.TabBar;
import dev.player.ui.SongWave;
import dev.player.audio.WaveformExtractor;
import dev.player.playback.Player;

import java.util.ArrayList;
import java.util.List;

/** The listen-together screen: start or join a session, choose music and control playback. */
public class HuddleActivity extends Activity implements Huddle.Listener {
    private int background;
    private static final int CARD = 0xFF151515, CARD2 = 0xFF222222, LINE = 0xFF2A2A2A;
    private static final int WHITE = 0xFFFFFFFF, GREY = 0xFFAAAAAA, DIM = 0xFF777777;
    private static final int GOOD = WHITE, WARN = 0xFFFBBF24, BAD = 0xFFF87171;
    private static final int REQ = 11;
    private static final int REQ_BLUETOOTH = 13;

    private Huddle huddle;
    private LocationPrompt locationPrompt;
    private boolean nearbyBlocked;
    private float dp;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout body, footer;
    /** The main buttons. They stay above the tabs, so nothing on the screen can move them. */
    private LinearLayout dock;
    private boolean shortScreen;
    // Parts that change every second. Update them in place: a full redraw can swallow a tap.
    private View statusDot;
    private TextView statusText, linkChip, joinDetail;
    private ProgressBar songBar;
    private final List<TextView> personStatus = new ArrayList<>();
    private long joinSince, searchSince;
    private ImageButton destination;
    private TextView banner, timing, failedSong;
    private LinearLayout transferError;
    private String shownSig = "";
    private SongPicker chooser;
    private InvitePrompt invitePrompt;
    private TextView elapsed;
    private SongWave timeline;
    private WaveformExtractor waves;
    private boolean scrubbing;
    private VolumeControls volumeControls;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!dev.player.PlayerProfile.configured(this)) {
            startActivity(new Intent(this, dev.player.MainActivity.class).setData(getIntent().getData()).putExtra("music_tab", TabBar.HUDDLE));
            finish();
            return;
        }
        background = dev.player.ui.Palette.get(this).background;
        dp = getResources().getDisplayMetrics().density;
        huddle = Huddle.get(this);
        huddle.restoreRoom(false);
        locationPrompt = new LocationPrompt(this, huddle);
        waves = new WaveformExtractor(this);
        dev.player.Compat.edgeToEdge(getWindow());
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(background);
        TabBar tabs = new TabBar(this, TabBar.HUDDLE, this::openTab);
        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(background);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(background);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(20), px(28), px(20), px(32));
        scroll.addView(root);
        // Android 15+ draws apps under the status and button bars: keep the content clear of them.
        screen.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Rect bars = dev.player.Compat.insets(insets, dev.player.Compat.BARS | dev.player.Compat.CUTOUT);
            screen.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            root.setPadding(px(20), px(6), px(20), px(8));
            return insets;
        });

        LinearLayout head = row();
        ImageButton back = new ImageButton(this);
        back.setImageResource(R.drawable.muse_back);
        back.setContentDescription("Back to Muse");
        back.setBackground(round(background, 24));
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
        destination = new ImageButton(this);
        destination.setImageResource(R.drawable.muse_folder);
        destination.setBackground(round(background, 24));
        tap(destination, this::choosePlaylist);
        head.addView(destination, new LinearLayout.LayoutParams(px(48), px(48)));
        ImageButton settings = new ImageButton(this);
        settings.setContentDescription("Huddle settings");
        settings.setImageResource(R.drawable.muse_settings);
        settings.setBackground(round(background, 24));
        tap(settings, this::settings);
        head.addView(settings, new LinearLayout.LayoutParams(px(48), px(48)));
        root.addView(head, matchWrap(0, 0, 0, 18));

        banner = text("", 14, WHITE, false);
        banner.setPadding(px(14), px(12), px(14), px(12));
        banner.setBackground(round(0xFF3A2A12, 14));
        banner.setVisibility(View.GONE);
        root.addView(banner, matchWrap(0, 0, 0, 14));

        transferError = card(CARD);
        transferError.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        transferError.addView(text("Transfer stopped", 14, WARN, true));
        failedSong = text("", 17, WHITE, true);
        failedSong.setMaxLines(2);
        failedSong.setEllipsize(android.text.TextUtils.TruncateAt.END);
        transferError.addView(failedSong, matchWrap(0, 6, 0, 4));
        transferError.addView(text("No partial copy was saved. Retry to start again.", 14, GREY, false));
        TextView retry = button("Retry transfer", false, huddle::retryTransfer);
        retry.setBackground(round(WHITE, 14));
        retry.setTextColor(background);
        transferError.addView(retry, matchWrap(0, 14, 0, 0));
        transferError.setVisibility(View.GONE);
        root.addView(transferError, matchWrap(0, 0, 0, 14));

        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        root.addView(body);

        footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        root.addView(footer);
        screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        dock = new LinearLayout(this);
        // A phone on its side has little height: keep the buttons on one line there.
        shortScreen = getResources().getConfiguration().screenHeightDp < 480;
        dock.setOrientation(shortScreen ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        dock.setBaselineAligned(false);
        dock.setPadding(px(20), px(8), px(20), px(4));
        LinearLayout.LayoutParams micSize = new LinearLayout.LayoutParams(-2, px(48));
        micSize.gravity = Gravity.CENTER;
        micSize.setMargins(shortScreen ? 0 : px(20), px(6), px(20), px(6));
        if (shortScreen) {
            LinearLayout line = row();
            line.addView(dock, new LinearLayout.LayoutParams(0, -2, 1));
            line.addView(new TalkButton(this), micSize);
            screen.addView(line);
        } else {
            screen.addView(dock);
            screen.addView(new TalkButton(this), micSize);
        }
        screen.addView(tabs);
        setContentView(screen);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::backToPlayer);
        }

        if (dev.player.TestMode.allowed(this)) huddle.handleDebugIntent(getIntent());
        if (getIntent().getData() != null) openInvite(getIntent());
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused || locationPrompt == null) return;
        if (nearbyBlocked && Huddle.findPermissions(this).length == 0) {
            nearbyBlocked = false;
            refreshNearby();
        }
        if (walking) walkLater(300);
        else maybeAskBattery();
    }

    private boolean atVolumeLimit(int key) {
        return key == KeyEvent.KEYCODE_VOLUME_UP && huddle != null && huddle.volume != null
                && huddle.volume.atGroupLimit();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return atVolumeLimit(event.getKeyCode()) || super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() { backToPlayer(); }

    @Override protected void onDestroy() {
        if (volumeControls != null) volumeControls.close();
        if (locationPrompt != null) locationPrompt.close();
        if (invitePrompt != null) invitePrompt.dialog.dismiss();
        if (waves != null) waves.shutdown();
        super.onDestroy();
    }

    private void backToPlayer() { openTab(TabBar.PLAYING); }

    private void openTab(int tab) {
        if (tab == TabBar.HUDDLE) return;
        startActivity(new Intent(this, dev.player.MainActivity.class)
                .putExtra("music_tab", tab)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getData() != null) openInvite(i);
        if (dev.player.TestMode.allowed(this)) huddle.handleDebugIntent(i);
    }

    @Override protected void onStart() {
        super.onStart();
        huddle.addListener(this);
        if (huddle.role() == Huddle.IDLE) {
            huddle.discovery.startScan();
            huddle.loadIndex();
        }
        searchSince = android.os.SystemClock.uptimeMillis();
        handler.post(tick);
        walkLater(400);
        render(true);
    }

    @Override protected void onStop() {
        handler.removeCallbacks(tick);
        handler.removeCallbacks(walkNext);
        huddle.removeListener(this);
        if (!huddle.reconnecting()) huddle.discovery.stopScan();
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

    /** The last join the user started, so a failed one can be tried again with one tap. */
    private String retryRid, retryName, retryKey;
    private boolean joinFailed;
    private int lastRole = Huddle.IDLE;

    @Override public void onHuddleChanged() {
        int role = huddle.role();
        if (lastRole == Huddle.JOINING && role == Huddle.IDLE && !huddle.message().isEmpty()) joinFailed = true;
        if (role != Huddle.IDLE) joinFailed = false;
        if (role != lastRole) {
            if (role == Huddle.IDLE) searchSince = android.os.SystemClock.uptimeMillis();
            if (role == Huddle.JOINING) joinSince = android.os.SystemClock.uptimeMillis();
        }
        lastRole = role;
        if (role == Huddle.HOSTING || role == Huddle.JOINED) maybeAskBattery();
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
        if (invitePrompt != null) invitePrompt.refresh();
        HuddleHistory history = huddle.history();
        destination.setVisibility(history == null ? View.GONE : View.VISIBLE);
        if (history != null) {
            String selected = history.selection();
            String label = "Save Huddle to " + (selected == null ? "All songs" : selected);
            if (!label.equals(destination.getContentDescription())) {
                destination.setContentDescription(label);
                destination.setImageResource(selected == null ? R.drawable.muse_folder : R.drawable.muse_playlist);
            }
        }
        String failure = huddle.failedTitle();
        transferError.setVisibility(failure == null ? View.GONE : View.VISIBLE);
        if (failure != null && !failure.contentEquals(failedSong.getText())) failedSong.setText(failure);
        String msg = huddle.message();
        // The join screen and the retry card show this message themselves.
        updateBanner(huddle.role() == Huddle.JOINING || showRetry() ? "" : msg);
        if (chooser != null) chooser.refresh();
        if (volumeControls != null && volumeControls.volume != huddle.volume) {
            volumeControls.close();
            volumeControls = null;
        }
        if (volumeControls != null) {
            volumeControls.refresh();
        }
        String sig = signature();
        if (scrubbing && timeline != null && huddle.sessionSong() == timeline.getTag()) return;
        if (force || !sig.equals(shownSig)) {
            scrubbing = false;
            timeline = null;
            if (chooser != null && !huddle.canControl()) chooser.dismiss();
            shownSig = sig;
            body.removeAllViews();
            footer.removeAllViews();
            dock.removeAllViews();
            statusDot = null;
            statusText = linkChip = joinDetail = null;
            songBar = null;
            personStatus.clear();
            switch (huddle.role()) {
                case Huddle.IDLE: buildIdle(); break;
                case Huddle.JOINING: buildJoining(); break;
                case Huddle.HOSTING: buildHosting(); break;
                case Huddle.JOINED: buildJoined(); break;
            }
        }
        updateLive();
        if (timing != null) updateTiming();
        if (timeline != null && !scrubbing) {
            int pos = Player.get().getPosition();
            timeline.setProgress(pos);
            String label = time(pos);
            if (!label.contentEquals(elapsed.getText())) elapsed.setText(label);
        }
    }

    private void updateBanner(String msg) {
        if (msg.contentEquals(banner.getText())) return;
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
            b.append(huddle.myName()).append(needs()).append(nearbyBlocked)
                    .append(huddle.discovery.bluetoothOn()).append(huddle.discovery.bluetoothStuck())
                    .append(joinFailed).append(pendingJoin).append(longSearch());
        } else {
            for (Huddle.Person p : huddle.people()) b.append('|').append(p.name).append(p.me);
            for (dev.player.huddle.core.HostCore.Member m : huddle.requests()) b.append("|?").append(m.name);
            b.append(huddle.hidden()).append(huddle.waitCode()).append(huddle.failedTitle()).append(huddle.reconnecting())
                    .append(huddle.connectedCount()).append(huddle.discovery.bluetoothOn())
                    .append(huddle.discovery.bluetoothStuck());
            b.append(huddle.slowLink()).append(huddle.findingWifi()).append(huddle.detailsVersion());
            if (huddle.slowLink() || huddle.role() == Huddle.HOSTING)
                b.append(huddle.discovery.wifiOn()).append(huddle.discovery.locationOff())
                    .append(huddle.discovery.nearbyAllowed());
            if (huddle.pendingTrack() != null) b.append(huddle.pendingTrack().key);
            Song s = huddle.sessionSong();
            b.append(s == null ? "" : s.path).append(Player.get().isPlaying());
        }
        return b.toString();
    }

    private void openInvite(Intent i) {
        String link = i.getDataString();
        i.setData(null);
        if (huddle.role() != Huddle.IDLE) {
            android.widget.Toast.makeText(this, "Leave your current Huddle first.", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        String key = RemoteInvite.parse(link);
        if (key == null) {
            android.widget.Toast.makeText(this, "Invalid invite link.", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        joinInvite(key);
    }

    private void joinInvite(String key) {
        retryRid = null;
        retryName = null;
        retryKey = key;
        huddle.joinInvite(key);
    }

    private void joinDialog(String link) {
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setHint("Paste a Muse invite");
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Join a remote Huddle?").setPositiveButton("Join", null).setNegativeButton("Cancel", null);
        if (link == null) {
            LinearLayout box = card(CARD);
            box.addView(field);
            dialog.setView(box);
        } else dialog.setMessage("The host will see your name. Songs and voice can use mobile data.");
        AlertDialog prompt = dialog.create();
        prompt.setOnShowListener(d -> prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String key = RemoteInvite.parse(link == null ? field.getText().toString().trim() : link);
            if (key == null) {
                if (link == null) field.setError("Paste the complete invite link.");
                else {
                    prompt.dismiss();
                    android.widget.Toast.makeText(this, "Invalid invite link.", android.widget.Toast.LENGTH_SHORT).show();
                }
                return;
            }
            prompt.dismiss();
            joinInvite(key);
        }));
        prompt.show();
    }

    private void shareInvite() {
        if (invitePrompt != null || huddle.role() != Huddle.HOSTING || huddle.hidden()) return;
        invitePrompt = new InvitePrompt();
        invitePrompt.show();
    }

    /** Keep the link available even if the Android share sheet closes without a target. */
    private final class InvitePrompt {
        final AlertDialog dialog = new AlertDialog.Builder(HuddleActivity.this,
                android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Invite by link").setMessage("Creating link…")
                .setNegativeButton("Close", null).setNeutralButton("Copy link", null)
                .setPositiveButton("Share", null).create();
        private final List<dev.player.huddle.core.HostCore.Member> waiting = huddle.requests();
        private RemoteInvite invite;
        private String link;

        void refresh() {
            if (huddle.role() != Huddle.HOSTING || huddle.hidden()
                    || (link != null && !waiting.containsAll(huddle.requests()))) {
                dialog.dismiss(); // Show the approval code and Allow button.
            } else if (link != null && invite.expired()) {
                link = null;
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.GONE);
                retry("This link expired. Create a new one to invite someone.");
            }
        }

        void show() {
            dialog.setOnDismissListener(d -> {
                if (invitePrompt == this) invitePrompt = null;
                // A guest can use a displayed link even when the host never tapped Copy or Share.
                if (link == null && invite != null) huddle.discardInvite(invite);
            });
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> copy());
            create();
        }

        void create() {
            dialog.setMessage("Creating link…");
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.GONE);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setVisibility(View.GONE);
            invite = huddle.invite(url -> {
                if (!dialog.isShowing() || isFinishing() || isDestroyed()) return;
                if (url == null) {
                    retry("Could not create a link. Check your internet connection and try again.");
                    return;
                }
                link = url;
                dialog.setMessage("For one person. Valid for 15 minutes.\n\n" + url);
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setText("Copy link");
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.VISIBLE);
                android.widget.Button share = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                share.setText("Share");
                share.setOnClickListener(v -> share());
                share.setVisibility(View.VISIBLE);
            });
            if (invite == null) retry("All invite links are in use. Wait for a link to expire.");
        }

        void retry(String message) {
            dialog.setMessage(message);
            android.widget.Button retry = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            retry.setText("Retry");
            retry.setOnClickListener(v -> create());
            retry.setVisibility(View.VISIBLE);
        }

        void copy() {
            android.content.ClipData clip = android.content.ClipData.newPlainText("Muse invite", link);
            android.os.PersistableBundle extras = new android.os.PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
            try {
                getSystemService(android.content.ClipboardManager.class).setPrimaryClip(clip);
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setText("Copied");
            } catch (RuntimeException e) {
                dialog.setMessage("Could not copy. Use Share instead.\n\n" + link);
            }
        }

        void share() {
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link);
            try {
                startActivity(Intent.createChooser(send, null));
            } catch (android.content.ActivityNotFoundException | SecurityException e) {
                dialog.setMessage("Sharing is unavailable. Use Copy link instead.\n\n" + link);
            }
        }
    }

    /** True after a search with no result, when the user needs another way to connect. */
    private boolean longSearch() {
        return huddle.discovery.rooms().isEmpty() && android.os.SystemClock.uptimeMillis() - searchSince > 20_000;
    }

    private void buildIdle() {
        List<Discovery.Room> rooms = huddle.discovery.rooms();
        List<Need> missing = needs();
        boolean wifi = !missing.contains(Need.WIFI);
        boolean stuck = huddle.discovery.bluetoothStuck();
        if (!shortScreen) body.addView(new PulseView(this, R.drawable.muse_nearby, null, wifi || missing.isEmpty()),
                matchWrap(0, 0, 0, 0, px(168)));
        body.addView(centered("Listen together", 24, WHITE, true), matchWrap(0, 4, 0, 6));
        String state = !rooms.isEmpty() ? rooms.size() == 1 ? "1 Huddle nearby" : rooms.size() + " Huddles nearby"
                : missing.isEmpty() && !stuck ? "Looking for Huddles nearby…"
                : wifi ? "Only Huddles on your Wi-Fi can appear for now."
                : "Finish the setup below to find Huddles nearby.";
        TextView line = centered(state, 15, GREY, false);
        line.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(line, matchWrap(0, 0, 0, 20));

        for (Discovery.Room r : rooms) {
            LinearLayout c = card(CARD);
            c.setOrientation(LinearLayout.HORIZONTAL);
            c.setGravity(Gravity.CENTER_VERTICAL);
            c.setPadding(px(14), px(14), px(14), px(14));
            String name = r.name == null ? "Phone nearby" : r.name;
            c.addView(avatar(name, false), new LinearLayout.LayoutParams(px(42), px(42)));
            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(px(12), 0, px(10), 0);
            words.addView(oneLine(text(name, 17, WHITE, true)));
            TextView how = oneLine(text(r.sameWifi() ? "Same Wi-Fi" : "Nearby", 13, GREY, false));
            icon(how, r.sameWifi() ? R.drawable.muse_wifi : R.drawable.muse_nearby, GREY);
            words.addView(how, matchWrap(0, 3, 0, 0));
            c.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            c.addView(pill("Join", WHITE, 0xFF000000));
            c.setContentDescription("Join " + name + ", " + how.getText());
            tap(c, () -> joinRoom(r));
            body.addView(c, matchWrap(0, 0, 0, 10));
        }
        if (showRetry()) retryCard();
        if (!missing.isEmpty()) setUpCard();
        if (stuck) {
            hint("Bluetooth is not responding on this phone. Turn Bluetooth off and on again to find nearby phones.",
                    "Bluetooth settings", this::openBluetoothSettings);
        }
        if (rooms.isEmpty() && missing.isEmpty() && !showRetry()) {
            body.addView(centered(longSearch()
                    ? "Nothing yet. Keep both phones close with Huddle open, or ask your friend for a link."
                    : "On your friend’s phone, tap “Start a Huddle”.", 14, GREY, false), matchWrap(24, 0, 24, 0));
        }

        TextView start = primary("Start a Huddle", R.drawable.muse_add);
        tap(start, () -> { switchOn(); huddle.host(); });
        dock(start);
        dock(button("Join with link", false, () -> joinDialog(null)));
    }

    private void joinRoom(Discovery.Room r) {
        retryRid = r.rid;
        retryName = r.name == null ? "the phone nearby" : r.name;
        retryKey = null;
        joinFailed = false;
        // Not on the same Wi-Fi and Bluetooth is off: the private join details need Bluetooth.
        if (r.host == null && r.dev == null && huddle.discovery.bluetoothOff()) {
            pendingJoin = r.rid;
            switchOn();
        } else { switchOn(); huddle.join(r); }
    }

    /** Offer a retry only when it can help. An expired invite cannot work again. */
    private boolean showRetry() {
        return huddle.role() == Huddle.IDLE && joinFailed && (retryRid != null || retryKey != null)
                && !(retryKey != null && huddle.message().contains("expired"));
    }

    private void retryCard() {
        LinearLayout c = card(CARD2);
        c.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        boolean looking = pendingJoin != null && pendingJoin.equals(retryRid);
        String who = retryKey != null ? "the Huddle from your invite" : retryName;
        String why = huddle.message(), unreachable = "Could not reach " + who + ". ";
        if (why.startsWith(unreachable)) why = why.substring(unreachable.length()); // The title already says it.
        c.addView(text(looking ? "Looking for " + who + "…" : "Could not join " + who, 16, WHITE, true));
        c.addView(text(looking ? "Muse joins as soon as it finds the phone." : why, 14, GREY, false),
                matchWrap(0, 4, 0, 0));
        if (!looking) {
            TextView again = pill("Try again", WHITE, 0xFF000000);
            tap(again, this::retryJoin);
            c.addView(again, wrap(0, 12, 0, 0));
        }
        body.addView(c, matchWrap(0, 0, 0, 14));
    }

    private void retryJoin() {
        joinFailed = false;
        if (retryKey != null) { huddle.joinInvite(retryKey); render(true); return; }
        for (Discovery.Room r : huddle.discovery.rooms()) {
            if (r.rid.equals(retryRid)) { joinRoom(r); render(true); return; }
        }
        // Not in the list yet: join it the moment it shows up.
        joinFailed = true;
        pendingJoin = retryRid;
        switchOn();
        render(true);
    }

    // ---- Getting the phone ready: one card, one tap ----

    private enum Need { PERMISSION, LOCATION, BLUETOOTH, WIFI }

    /** What this phone still needs to find and reach phones that are not on its Wi-Fi. */
    private List<Need> needs() {
        List<Need> out = new ArrayList<>();
        if (Huddle.findPermissions(this).length > 0) out.add(Need.PERMISSION);
        if (huddle.discovery.locationOff()) out.add(Need.LOCATION);
        if (huddle.discovery.bluetoothOff()) out.add(Need.BLUETOOTH);
        if (!huddle.discovery.wifiOn()) out.add(Need.WIFI);
        return out;
    }

    private void setUpCard() {
        List<Need> missing = needs();
        LinearLayout c = card(CARD);
        c.addView(text("Get ready to Huddle", 17, WHITE, true));
        c.addView(text("Muse uses these to find your friend's phone and send songs fast. It never reads where you are.",
                13, GREY, false), matchWrap(0, 4, 0, 8));
        String permission = Build.VERSION.SDK_INT >= 33 ? "Nearby devices"
                : Build.VERSION.SDK_INT >= 31 ? "Nearby devices and location" : "Location permission";
        checkRow(c, permission, !missing.contains(Need.PERMISSION));
        if (Build.VERSION.SDK_INT < 33) checkRow(c, "Location turned on", !missing.contains(Need.LOCATION));
        android.bluetooth.BluetoothManager bt = getSystemService(android.bluetooth.BluetoothManager.class);
        if (bt != null && bt.getAdapter() != null)
            checkRow(c, "Bluetooth on", !missing.contains(Need.BLUETOOTH));
        checkRow(c, "Wi-Fi on (no network needed)", !missing.contains(Need.WIFI));
        boolean settings = nearbyBlocked && missing.contains(Need.PERMISSION);
        TextView go = pill(settings ? "Open app settings" : "Set up", WHITE, 0xFF000000);
        tap(go, () -> startSetUp(true));
        c.addView(go, wrap(0, 12, 0, 0));
        body.addView(c, matchWrap(0, 0, 0, 20));
    }

    private void checkRow(LinearLayout c, String label, boolean done) {
        TextView t = text((done ? "\u2713  " : "\u25CB  ") + label, 14, done ? GREY : WHITE, !done);
        t.setContentDescription(label + (done ? ", done" : ", not done"));
        c.addView(t, matchWrap(0, 4, 0, 0));
    }

    /** Walks through each missing item, one system box at a time. */
    private boolean walking;
    private long walkWaitUntil;
    private final java.util.EnumSet<Need> tried = java.util.EnumSet.noneOf(Need.class);
    private final Runnable walkNext = this::walkStep;

    private void startSetUp(boolean fromCard) {
        if (fromCard && nearbyBlocked && Huddle.findPermissions(this).length > 0) { openAppSettings(); return; }
        if (needs().isEmpty()) return;
        walking = true;
        tried.clear();
        if (nearbyBlocked) tried.add(Need.PERMISSION);
        walkWaitUntil = 0;
        walkStep();
    }

    private void walkLater(long ms) {
        handler.removeCallbacks(walkNext);
        if (walking) handler.postDelayed(walkNext, ms);
    }

    private void walkStep() {
        if (!walking || isFinishing() || isDestroyed()) return;
        // A system box is open, or one is about to open: wait until this screen is in front again.
        if (!hasWindowFocus() || locationPrompt.busy() || android.os.SystemClock.uptimeMillis() < walkWaitUntil) {
            walkLater(400);
            return;
        }
        for (Need n : needs()) {
            if (n == Need.LOCATION && !huddle.discovery.nearbyAllowed()) continue;
            if (!tried.add(n)) continue;
            walkWaitUntil = android.os.SystemClock.uptimeMillis() + 1200;
            switch (n) {
                case PERMISSION -> requestPermissions(Huddle.missingPermissions(this), REQ);
                case LOCATION -> locationPrompt.check(true);
                case BLUETOOTH -> {
                    if (!huddle.discovery.turnOnBluetooth()) {
                        try { startActivityForResult(new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BLUETOOTH); }
                        catch (Exception ignored) { }
                    }
                }
                case WIFI -> askWifi();
            }
            walkLater(400);
            return;
        }
        walking = false;
        render(true);
        maybeAskBattery();
    }

    /** Once, when a Huddle is running and no other box is open. */
    private void maybeAskBattery() {
        int role = huddle.role();
        if (walking || !hasWindowFocus() || (role != Huddle.HOSTING && role != Huddle.JOINED)) return;
        if (Huddle.askBatteryOnce(this))
            android.widget.Toast.makeText(this, "Allow this so the music keeps playing when the screen is off.",
                    android.widget.Toast.LENGTH_LONG).show();
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName())));
        } catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
    }

    private void buildJoining() {
        boolean restoring = huddle.reconnecting();
        int code = huddle.waitCode();
        String host = huddle.roomName();
        if (!shortScreen) body.addView(new PulseView(this, host.isEmpty() ? R.drawable.muse_nearby : 0, initial(host), true),
                matchWrap(0, 24, 0, 0, px(200)));
        String who = host.isEmpty() ? "the host" : host;
        body.addView(centered(restoring ? huddle.syncText() : code >= 0 ? "Waiting for " + who
                : host.isEmpty() ? "Joining…" : "Joining " + host + "…", 22, WHITE, true), matchWrap(0, 8, 0, 8));
        if (code >= 0) {
            body.addView(centered("Ask " + who + " to tap Allow if the codes match.", 15, GREY, false),
                    matchWrap(16, 0, 16, 0));
            TextView k = centered(String.format("%04d", code), 40, WHITE, true);
            k.setLetterSpacing(0.25f);
            int gap = px(shortScreen ? 6 : 18);
            k.setPadding(px(10), gap, 0, gap); // Spacing adds a gap after the last digit: balance it.
            k.setBackground(round(CARD, 20));
            k.setContentDescription("Code " + String.format("%04d", code).replace("", " ").trim());
            body.addView(k, matchWrap(0, shortScreen ? 10 : 22, 0, 0));
        } else {
            joinDetail = centered("", 15, GREY, false);
            body.addView(joinDetail, matchWrap(16, 0, 16, 0));
        }
        dock(button(restoring ? "Leave" : "Cancel", false, huddle::leave));
    }

    private String joinText() {
        if (huddle.reconnecting()) return "Music syncs again when Muse finds the host.";
        if (android.os.SystemClock.uptimeMillis() - joinSince > 12_000)
            return "Still trying. Keep both phones close together.";
        return huddle.message().isEmpty() ? "Connecting the phones…" : huddle.message();
    }

    /** Updates the texts and bars that move while the rest of the screen stays the same. */
    private void updateLive() {
        if (joinDetail != null) set(joinDetail, joinText());
        if (statusText != null) {
            String status = roomStatus();
            if (!status.contentEquals(statusText.getText())) {
                statusText.setText(status);
                statusDot.setBackground(round(statusColor(status), 5));
            }
            String link = huddle.role() == Huddle.JOINED ? huddle.connectionName() : "";
            if (!link.contentEquals(linkChip.getText())) {
                linkChip.setText(link);
                linkChip.setContentDescription("Connected over " + link);
                icon(linkChip, "Bluetooth".equals(link) ? R.drawable.muse_bluetooth
                        : "Internet".equals(link) ? R.drawable.muse_globe : R.drawable.muse_wifi, WHITE);
            }
            linkChip.setVisibility(link.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (songBar != null) {
            int done = huddle.songProgress();
            songBar.setIndeterminate(done <= 0);
            if (done > 0) songBar.setProgress(done);
        }
        if (personStatus.isEmpty()) return;
        List<Huddle.Person> people = huddle.people();
        if (people.size() != personStatus.size()) return; // The next redraw adds or removes the row.
        for (int i = 0; i < people.size(); i++) {
            Huddle.Person p = people.get(i);
            TextView t = personStatus.get(i);
            String status = p.status.isEmpty() ? "Guest" : p.status;
            String label = p.link.isEmpty() ? status : status + " · " + p.link;
            if (label.contentEquals(t.getText())) continue;
            t.setText(label);
            t.setTextColor(statusColor(status) == WHITE && !playingTogether(status) ? GREY : statusColor(status));
        }
    }

    private static void set(TextView t, String value) {
        if (!value.contentEquals(t.getText())) t.setText(value);
    }

    private String roomStatus() {
        if (huddle.role() == Huddle.JOINED) return huddle.syncText();
        if (huddle.hidden()) return "Private Huddle";
        List<Huddle.Person> people = huddle.people();
        if (people.size() < 2 || !people.stream().allMatch(p -> p.me || playingTogether(p.status))) return "Hosting";
        return people.stream().anyMatch(p -> "Playing together".equals(p.status)) ? "Playing together" : "In sync";
    }

    /** White is fine, amber is busy, red needs attention. */
    private static int statusColor(String status) {
        if (status.startsWith("No response") || status.startsWith("Transfer stopped")) return BAD;
        for (String busy : new String[] {"Getting", "Preparing", "Catching", "Checking", "Connecting", "Reconnecting", "Starting"})
            if (status.startsWith(busy)) return WARN;
        return WHITE;
    }

    private static boolean playingTogether(String status) {
        return "In sync".equals(status) || "Playing together".equals(status);
    }

    private void buildHosting() {
        for (HostCore.Member m : huddle.requests()) requestCard(m);
        roomPlayer();
        if (!huddle.hidden() && huddle.discovery.bluetoothStuck()) {
            hint("Bluetooth is not responding on this phone. Turn Bluetooth off and on again so nearby phones can find you.",
                    "Bluetooth settings", this::openBluetoothSettings);
        } else if (!huddle.hidden() && !huddle.discovery.bluetoothOn()) {
            hint("Turn on Bluetooth so phones that are not on your Wi‑Fi can find you.", "Turn on", this::askBluetooth);
        }
        List<Huddle.Person> people = huddle.people();
        if (people.size() > 1) listeners(people);
        else if (huddle.requests().isEmpty()) waitingCard();
        if (!huddle.hidden())
            body.addView(button("Invite by link", false, this::shareInvite), matchWrap(0, 0, 0, 12));
        footer.addView(button("End " + Huddle.NAME, true, this::endHuddle), matchWrap(0, 0, 0, 0));
    }

    private void requestCard(HostCore.Member m) {
        LinearLayout r = card(WHITE);
        r.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        r.addView(text(m.name + " wants to join", 18, 0xFF000000, true));
        r.addView(text("Allow if their phone shows this code.", 14, 0xFF555555, false), matchWrap(0, 2, 0, 0));
        TextView code = text(String.format("%04d", m.code()), 32, 0xFF000000, true);
        code.setLetterSpacing(0.2f);
        r.addView(code, matchWrap(0, 8, 0, 12));
        LinearLayout buttons = row();
        TextView no = centered("Not now", 15, 0xFF000000, true);
        no.setBackground(round(0xFFE4E4E4, 14));
        tap(no, () -> huddle.deny(m));
        buttons.addView(no, new LinearLayout.LayoutParams(0, px(48), 1));
        TextView allow = centered("Allow", 15, WHITE, true);
        allow.setBackground(round(0xFF000000, 14));
        tap(allow, () -> huddle.allow(m));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(0, px(48), 1);
        gap.leftMargin = px(8);
        buttons.addView(allow, gap);
        r.addView(buttons);
        body.addView(r, matchWrap(0, 0, 0, 14));
    }

    /** Shown while the host is alone: tells them what the other person must do. */
    private void waitingCard() {
        LinearLayout c = card(CARD);
        boolean hidden = huddle.hidden();
        c.addView(new PulseView(this, R.drawable.muse_nearby, null, !hidden), matchWrap(0, 0, 0, 0, px(120)));
        c.addView(centered(hidden ? "This Huddle is hidden" : "Waiting for friends", 18, WHITE, true), matchWrap(0, 6, 0, 4));
        c.addView(centered(hidden ? "Turn off “Hide this Huddle” in Huddle settings to let people in."
                : "On their phone, open Huddle and tap “" + huddle.myName() + "”.", 14, GREY, false));
        body.addView(c, matchWrap(0, 0, 0, 12));
    }

    /** The host ends it for everyone, so ask first when someone else is listening. */
    private void endHuddle() {
        if (huddle.people().size() < 2) { huddle.leave(); return; }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("End this Huddle?").setMessage("Everyone will disconnect.")
                .setPositiveButton("End", (d, w) -> { if (huddle.role() == Huddle.HOSTING) huddle.leave(); })
                .setNegativeButton("Cancel", null).show();
    }

    private void buildJoined() {
        roomPlayer();
        listeners(huddle.people());
        footer.addView(button("Leave", true, huddle::leave), matchWrap(0, 4, 0, 0));
    }

    private void roomPlayer() {
        LinearLayout state = row();
        statusDot = new View(this);
        state.addView(statusDot, new LinearLayout.LayoutParams(px(8), px(8)));
        statusText = oneLine(text("", 15, WHITE, true));
        statusText.setPadding(px(10), 0, px(10), 0);
        state.addView(statusText, new LinearLayout.LayoutParams(0, -2, 1));
        linkChip = text("", 13, WHITE, false);
        linkChip.setPadding(px(12), px(6), px(12), px(6));
        linkChip.setBackground(round(CARD2, 16));
        state.addView(linkChip);
        state.setMinimumHeight(px(32));
        if (huddle.failedTitle() == null) body.addView(state, matchWrap(0, 0, 0, 14));

        LinearLayout c = card(CARD);
        Song s = huddle.sessionSong();
        if (s != null) nowPlaying(c, s);
        else if (huddle.pendingTrack() != null) incomingSong(c, huddle.pendingTrack());
        else {
            c.addView(text("No song yet", 17, WHITE, true));
            c.addView(text("Anyone here can play a song for everyone.", 14, GREY, false), matchWrap(0, 4, 0, 0));
        }
        body.addView(c, matchWrap(0, 0, 0, 14));

        if (huddle.slowLink() || huddle.role() == Huddle.HOSTING && huddle.people().size() == 1 && !huddle.hidden()) {
            if (!huddle.discovery.wifiOn()) {
                hint("Turn on Wi-Fi to send songs faster. No network needed.", "Turn on Wi-Fi", this::askWifi);
            } else if (!huddle.discovery.nearbyAllowed()) {
                askNearby();
            } else if (huddle.discovery.locationOff()) {
                hint("Android needs Location on to connect the phones over Wi-Fi Direct.", "Turn on Location",
                        () -> locationPrompt.check(true));
            } else if (huddle.slowLink() && !huddle.findingWifi()) {
                hint("Using Bluetooth, so songs take longer to arrive. Keep Wi-Fi on for a faster link. No internet needed.",
                        "Retry Wi-Fi", huddle::retryWifi);
            }
        }
        TextView pick = primary("Choose a song", R.drawable.muse_music);
        tap(pick, this::pickSong);
        dock(pick);
    }

    /** The song that is still on its way to this phone, with a bar for how much has arrived. */
    private void incomingSong(LinearLayout c, dev.player.huddle.core.TrackInfo t) {
        LinearLayout r = row();
        android.widget.ImageView art = new android.widget.ImageView(this);
        art.setBackground(round(CARD2, 10));
        art.setImageResource(R.drawable.ic_note);
        art.setPadding(px(14), px(14), px(14), px(14));
        art.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        r.addView(art, new LinearLayout.LayoutParams(px(76), px(76)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(px(12), 0, 0, 0);
        TextView title = text(t.title, 17, WHITE, true);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(title);
        words.addView(oneLine(text(t.artist, 13, GREY, false)));
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(r);
        songBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        songBar.setMax(100);
        songBar.setProgressTintList(ColorStateList.valueOf(WHITE));
        songBar.setIndeterminateTintList(ColorStateList.valueOf(WHITE));
        songBar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF666666));
        songBar.setContentDescription("Song transfer");
        // A stopped transfer has its own card with Retry.
        if (huddle.failedTitle() == null) c.addView(songBar, matchWrap(0, 12, 0, 0, px(16)));
        else songBar = null;
    }

    /** Only opened from Huddle settings. */
    private final class VolumeControls {
        final HuddleVolume volume;
        final LinearLayout list = new LinearLayout(HuddleActivity.this);
        AlertDialog sheet, prompt;
        boolean dragging;
        List<Group> drawn;
        int drawnSelection = -1;
        String drawnNote;

        VolumeControls(HuddleVolume volume) {
            this.volume = volume;
            list.setOrientation(LinearLayout.VERTICAL);
        }

        int selection() { return volume.selected() == null ? 0 : volume.selected().id(); }

        String label(String name, RoomVolume level) {
            if (level.step() == 0) return name + " · Muted";
            String db = level.hasDb() ? String.format(java.util.Locale.getDefault(), "  (%.1f dB)", level.db()) : "";
            return name + " · " + level.onScale(100) + "%" + db;
        }

        SeekBar slider(Group group, TextView caption) {
            SeekBar bar = new SeekBar(HuddleActivity.this);
            bar.setProgressTintList(ColorStateList.valueOf(WHITE));
            bar.setThumbTintList(ColorStateList.valueOf(WHITE));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF444444));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar, int step, boolean user) {
                    if (!user || volume != huddle.volume) return;
                    RoomVolume proposed = volume.level(step);
                    caption.setText(label(group.name(), proposed));
                    volume.slide(group.id(), proposed);
                    if (!dragging) refresh();
                }
                public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
                public void onStopTrackingTouch(SeekBar bar) { dragging = false; refresh(); }
            });
            return bar;
        }

        void position(SeekBar bar, Group g) {
            bar.setContentDescription(g.name() + " volume");
            bar.setMax(volume.steps());
            bar.setProgress(volume.sliderStep(g));
        }

        void refresh() {
            if (sheet == null || dragging) return;
            if (drawn == volume.groups() && drawnSelection == selection() && volume.note().equals(drawnNote)) return;
            drawn = volume.groups();
            drawnSelection = selection();
            drawnNote = volume.note();
            drawGroups();
        }

        void open() {
            if (volume != huddle.volume || sheet != null) return;
            LinearLayout pane = card(CARD);
            pane.addView(text("Volume groups", 21, WHITE, true));
            pane.addView(text(volume.hosting()
                    ? "Only a group’s slider changes its volume. Your buttons can lower or mute this phone."
                    : "Join to follow the host or their chosen listener. Your buttons can lower or mute this phone.",
                    14, GREY, false), matchWrap(0, 6, 0, 12));
            ScrollView scroll = new ScrollView(HuddleActivity.this);
            scroll.addView(list);
            pane.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));

            sheet = dialog().setView(pane).setPositiveButton("Done", null).create();
            sheet.setOnDismissListener(d -> {
                scroll.removeView(list);
                sheet = null;
                if (volumeControls == this) volumeControls = null;
                dragging = false;
            });
            refresh();
            sheet.show();
            android.view.Window w = sheet.getWindow();
            w.setGravity(Gravity.BOTTOM);
            w.setBackgroundDrawable(round(CARD, 20));
            w.setLayout(-1, -2);
            sheet.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(WHITE);
        }

        AlertDialog.Builder dialog() {
            return new AlertDialog.Builder(HuddleActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setOnKeyListener((d, key, e) -> atVolumeLimit(key));
        }

        void close() {
            if (prompt != null) prompt.dismiss();
            if (sheet != null) sheet.dismiss();
        }

        void drawGroups() {
            list.removeAllViews();
            if (volume.groups().isEmpty()) {
                if (volume.hosting()) {
                    list.addView(button("Share my current volume", false, () -> {
                        if (volume == huddle.volume) volume.create("Main");
                        refresh();
                    }));
                } else list.addView(text("The host hasn’t shared a volume yet.", 14, GREY, false));
                return;
            }
            if (!volume.note().isEmpty()) list.addView(text(volume.note(), 14, WARN, false), matchWrap(0, 0, 0, 10));
            for (Group g : volume.groups()) {
                boolean joined = g.id() == selection();
                LinearLayout box = card(CARD2);
                box.setPadding(px(14), px(10), px(14), px(12));
                LinearLayout head = row();
                TextView name = text(label(g.name(), g.level()), 16, WHITE, true);
                head.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                TextView join = pill(joined ? "Leave" : selection() == 0 ? "Join" : "Switch",
                        joined ? CARD : WHITE, joined ? WHITE : background);
                join.setGravity(Gravity.CENTER);
                join.setMinHeight(px(44));
                join.setContentDescription(join.getText() + " " + g.name() + " volume group");
                tap(join, () -> {
                    if (volume != huddle.volume) return;
                    if (joined) volume.leave(""); else volume.join(g.id());
                    refresh();
                });
                head.addView(join, wrap(8, 0, 0, 0));
                box.addView(head);
                boolean control = g.control() && (volume.hosting() || joined);
                box.addView(text(control ? "You control this group" : "Controlled by " + g.controller(),
                        14, WHITE, false), matchWrap(0, 4, 0, 2));
                String names = g.listeners();
                if (!names.isEmpty() || volume.hosting())
                    box.addView(text(names.isEmpty() ? "No listeners yet" : names, 13, GREY, false));
                if (joined && volume.limited()) {
                    box.addView(button("Match group again", false, () -> {
                        if (volume == huddle.volume && selection() == g.id()) volume.join(g.id());
                        refresh();
                    }), matchWrap(0, 8, 0, 4));
                }
                if (control) {
                    SeekBar bar = slider(g, name);
                    position(bar, g);
                    box.addView(bar, matchWrap(0, 2, 0, 0, px(48)));
                }
                if (volume.hosting()) {
                    LinearLayout tools = row();
                    TextView handoff = text(g.control() ? "Give control" : "Take back control", 14, WHITE, true);
                    handoff.setGravity(Gravity.CENTER_VERTICAL);
                    tap(handoff, () -> {
                        if (g.control()) chooseController(g);
                        else { volume.delegate(g.id(), null); refresh(); }
                    });
                    tools.addView(handoff, new LinearLayout.LayoutParams(0, px(44), 1));
                    TextView end = text("End group", 14, GREY, true);
                    end.setGravity(Gravity.CENTER);
                    tap(end, () -> endGroup(g));
                    tools.addView(end, new LinearLayout.LayoutParams(-2, px(44)));
                    box.addView(tools);
                }
                list.addView(box, matchWrap(0, 0, 0, 10));
            }
            if (volume.hosting()) list.addView(button("New group", false, this::createGroup));
            if (volume.hosting() && volume.groups().size() > 1)
                list.addView(button("Stop all volume sharing", true, () -> endGroup(null)));
        }

        void chooseController(Group g) {
            List<HostCore.Member> candidates = volume.candidates(g.id());
            if (candidates.isEmpty()) {
                prompt = dialog().setTitle("Give control").setMessage("Ask a guest to join " + g.name()
                        + " in Volume groups first.").setPositiveButton("OK", null).show();
                return;
            }
            String[] names = new String[candidates.size()];
            for (int i = 0; i < names.length; i++) {
                HostCore.Member m = candidates.get(i);
                names[i] = m.name;
                for (HostCore.Member other : candidates) if (other != m && other.name.equals(m.name))
                    names[i] = m.name + " · " + String.format("%04d", m.code());
            }
            prompt = dialog().setTitle("Give control of " + g.name() + " to")
                    .setItems(names, (d, which) -> {
                        if (volume == huddle.volume) volume.delegate(g.id(), candidates.get(which));
                        refresh();
                    }).setNegativeButton("Cancel", null).show();
        }

        void createGroup() {
            if (volume.groups().size() >= VolumeGroups.LIMIT) {
                prompt = dialog().setMessage("End a group before adding another.").setPositiveButton("OK", null).show();
                return;
            }
            EditText input = new EditText(HuddleActivity.this);
            input.setHint("Group name");
            input.setSingleLine();
            input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
            input.setTextColor(WHITE);
            input.setHintTextColor(GREY);
            LinearLayout box = card(CARD);
            box.addView(input);
            prompt = dialog().setTitle("New volume group").setView(box)
                    .setPositiveButton("Create", null).setNegativeButton("Cancel", null).show();
            prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (volume != huddle.volume) return;
                if (!volume.create(input.getText().toString())) { input.setError("Choose a different name."); return; }
                prompt.dismiss();
                refresh();
                list.post(() -> {
                    if (list.getParent() instanceof ScrollView scroll) scroll.fullScroll(View.FOCUS_DOWN);
                });
            });
        }

        void endGroup(Group g) {
            prompt = dialog().setTitle(g == null ? "Stop all volume sharing?" : "End " + g.name() + "?")
                    .setMessage("Everyone keeps their current volume and stays in the Huddle.")
                    .setPositiveButton("Stop", (d, which) -> {
                        if (volume == huddle.volume) volume.end(g == null ? 0 : g.id());
                        refresh();
                    }).setNegativeButton("Cancel", null).show();
        }
    }

    private void nowPlaying(LinearLayout c, Song s) {
        LinearLayout r = row();
        android.widget.ImageView art = new android.widget.ImageView(this);
        art.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        art.setBackground(round(CARD2, 10));
        art.setClipToOutline(true);
        art.setImageResource(dev.player.R.drawable.ic_note);
        art.setPadding(px(14), px(14), px(14), px(14));
        r.addView(art, new LinearLayout.LayoutParams(px(76), px(76)));
        dev.player.library.ArtLoader.get(this).load(s, 168, bmp -> {
            if (bmp == null) return;
            art.setPadding(0, 0, 0, 0);
            art.setImageBitmap(bmp);
        });
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(px(14), 0, 0, 0);
        TextView t = text(s.title, 17, WHITE, true);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(t);
        TextView artist = text(s.artist, 13, GREY, false);
        artist.setSingleLine();
        artist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(artist);
        words.setPadding(px(12), 0, px(8), 0);
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        Player player = Player.get();
        boolean playing = player.isPlaying();
        r.addView(control(playing ? "Pause" : "Play", playing ? R.drawable.muse_pause : R.drawable.muse_play,
                true, player::toggle));
        r.setOnClickListener(v -> backToPlayer());
        c.addView(r);
        int duration = Math.max(1, s.duration > 0 ? s.duration : player.getDuration());
        timeline = new SongWave(this);
        waves.request(s.uri(), 100, (source, values) -> {
            if (timeline != null && timeline.getTag() == s) timeline.setWave(values);
        });
        timeline.setTag(s);
        timeline.setContentDescription("Song position");
        timeline.setMax(duration);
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
        // Keep transport controls beside the track times.
        times.addView(control("Previous song", R.drawable.ic_prev, false, player::prev), 1);
        times.addView(control("Next song", R.drawable.muse_next, false, player::next), 2);
        TextView end = (TextView) times.getChildAt(3);
        end.setGravity(Gravity.END);
        end.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
    }

    private ImageButton control(String label, int icon, boolean primary, Runnable action) {
        ImageButton b = new ImageButton(this);
        int size = primary ? 44 : 38;
        b.setImageResource(icon);
        b.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        b.setColorFilter(primary ? background : WHITE);
        b.setBackground(round(primary ? WHITE : CARD, size / 2f));
        b.setPadding(px(8), px(8), px(8), px(8));
        b.setContentDescription(label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(size), px(size));
        if (!primary) lp.setMargins(px(6), 0, px(6), 0);
        b.setLayoutParams(lp);
        tap(b, () -> { if (huddle.canControl()) { action.run(); render(false); } });
        return b;
    }

    private static String time(int ms) {
        int sec = Math.max(0, ms / 1000);
        return (sec / 60) + ":" + (sec % 60 < 10 ? "0" : "") + sec % 60;
    }

    private TextView primary(String label, int resource) {
        TextView button = text(label, 16, background, true);
        button.setGravity(Gravity.CENTER);
        button.setBackground(round(WHITE, 14));
        android.graphics.drawable.Drawable icon = getDrawable(resource).mutate();
        icon.setTint(background);
        icon.setBounds(0, 0, px(20), px(20));
        android.text.SpannableString value = new android.text.SpannableString("   " + label);
        value.setSpan(new android.text.style.ImageSpan(icon, Build.VERSION.SDK_INT >= 29
                ? android.text.style.ImageSpan.ALIGN_CENTER : android.text.style.ImageSpan.ALIGN_BASELINE), 0, 1, 0);
        button.setText(value);
        return button;
    }

    private void pickSong() {
        if (!Library.hasPermission(this)) {
            if (!huddle.sharedSongs().isEmpty()) showSongs();
            else requestPermissions(new String[] { Library.permission() }, REQ);
            return;
        }
        Library.get().load(this, () -> {
            if (isFinishing() || isDestroyed() || !huddle.canControl() || chooser != null) return;
            showSongs();
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQ_BLUETOOTH) { walkLater(300); return; }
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
        // Songs ticked in select mode, in the order they were picked.
        private final java.util.LinkedHashSet<Song> picked = new java.util.LinkedHashSet<>();
        private final LinearLayout pickBar = row();
        private final TextView pickCount = text("", 15, WHITE, true);
        private String folder;
        private String parentFolder;
        private void upFolder() {
            String parent = parentFolder;
            parentFolder = null;
            openFolder(parent);
        }
        private boolean folderList() { return inSaved && folder == null; }

        private void openFolder(String path) {
            if (path == null) parentFolder = null;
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
            t.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            return t;
        }

        void open() {
            LinearLayout pane = card(background);
            pane.setPadding(px(18), px(12), px(18), 0);
            LinearLayout header = row();

            ImageButton close = new ImageButton(HuddleActivity.this);
            close.setImageResource(R.drawable.muse_back);
            close.setContentDescription("Close song picker");
            close.setBackground(round(background, 22));
            tap(close, () -> {
                if (!picked.isEmpty()) clearPicks();
                else if (inSaved && folder != null) upFolder();
                else dismiss();
            });
            header.addView(close, new LinearLayout.LayoutParams(px(44), px(44)));
            pane.addView(header);
            pane.addView(text("Play for everyone", 25, WHITE, true), matchWrap(0, 8, 0, 16));

            search.setHint("Find a song or artist");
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


            LinearLayout tabs = row();
            tabs.setBackground(round(CARD2, 22));
            tabs.setPadding(px(3), px(3), px(3), px(3));
            tabs.addView(mine, new LinearLayout.LayoutParams(0, -1, 1));
            tabs.addView(saved, new LinearLayout.LayoutParams(0, -1, 1));
            tabs.addView(shared, new LinearLayout.LayoutParams(0, -1, 1));
            pane.addView(tabs, matchWrap(0, 0, 0, 12, px(44)));
            pane.addView(search, matchWrap(0, 0, 0, 14, px(48)));
            up.setCompoundDrawablesWithIntrinsicBounds(Icons.make(HuddleActivity.this, Icons.BACK, WHITE, 20), null, null, null);
            up.setCompoundDrawablePadding(px(10));
            up.setGravity(Gravity.CENTER_VERTICAL);
            up.setOnClickListener(v -> upFolder());
            pane.addView(up, matchWrap(0, 0, 0, 6, px(44)));
            dialog.setOnKeyListener((d, key, event) -> {
                if (key != android.view.KeyEvent.KEYCODE_BACK) return false;
                if (!picked.isEmpty()) {
                    if (event.getAction() == android.view.KeyEvent.ACTION_UP) clearPicks();
                    return true;
                }
                if (!inSaved || folder == null) return false;
                if (event.getAction() == android.view.KeyEvent.ACTION_UP) upFolder();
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
                if (index < people.size()) {
                    parentFolder = folder;
                    openFolder(people.get(index).path);
                    return;
                }
                index -= people.size();
                if (!huddle.canControl() || index >= shown.size()) return;
                if (!picked.isEmpty()) { togglePick(shown.get(index)); return; }
                Player.get().play(new ArrayList<>(shown), index);
                dismiss();
                render(true);
            });
            // Long-press a song to select several and play them one after another.
            list.setOnItemLongClickListener((parent, view, index, id) -> {
                index -= people.size();
                if (index < 0 || index >= shown.size() || !huddle.canControl()) return false;
                togglePick(shown.get(index));
                return true;
            });
            pane.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

            pickBar.setPadding(0, px(10), 0, px(14));
            pickCount.setPadding(px(4), 0, px(10), 0);
            pickBar.addView(pickCount, new LinearLayout.LayoutParams(0, -2, 1));
            TextView later = button("Add to queue", false, () -> sendPicks(false));
            later.setPadding(px(14), px(12), px(14), px(12));
            pickBar.addView(later);
            TextView now = text("Play now", 16, background, true);
            now.setGravity(Gravity.CENTER);
            now.setPadding(px(16), px(12), px(16), px(12));
            now.setBackground(round(WHITE, 16));
            tap(now, () -> sendPicks(true));
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
            gap.leftMargin = px(8);
            pickBar.addView(now, gap);
            pickBar.setVisibility(View.GONE);
            pane.addView(pickBar, matchWrap(0, 0, 0, 0));
            search.addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int count, int after) {}
                public void afterTextChanged(android.text.Editable e) { filter(); }
                public void onTextChanged(CharSequence s, int a, int before, int count) {}
            });
            refresh();
            android.view.Window w = dialog.getWindow();
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(background));
            w.setNavigationBarColor(background);
            w.setStatusBarColor(background);
            w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            pane.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Rect bars = dev.player.Compat.insets(insets, dev.player.Compat.BARS | dev.player.Compat.CUTOUT | dev.player.Compat.IME);
                v.setPadding(px(18) + bars.left, px(12) + bars.top, px(18) + bars.right, bars.bottom);
                return insets;
            });
            dialog.setContentView(pane);
            dialog.setOnDismissListener(d -> { if (chooser == this) chooser = null; });
            dialog.show();
            w.setLayout(-1, -1);
        }

        void dismiss() { dialog.dismiss(); }

        private void togglePick(Song song) {
            if (!picked.remove(song)) picked.add(song);
            showPicks();
        }

        private void clearPicks() {
            picked.clear();
            showPicks();
        }

        private void showPicks() {
            int n = picked.size();
            pickBar.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
            pickCount.setText(n == 1 ? "1 song" : n + " songs");
            notifyDataSetChanged();
        }

        private void sendPicks(boolean now) {
            if (picked.isEmpty() || !huddle.canControl()) return;
            int n = picked.size();
            huddle.playMany(new ArrayList<>(picked), now);
            if (!now) android.widget.Toast.makeText(HuddleActivity.this,
                    n == 1 ? "Added 1 song to the queue." : "Added " + n + " songs to the queue.",
                    android.widget.Toast.LENGTH_SHORT).show();
            dismiss();
            render(true);
        }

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
                t.setTextColor(selected ? background : GREY);
                t.setSelected(selected);
            }
            String q = Text.fold(search.getText().toString().trim());
            people.clear();
            shown.clear();
            Folder selected = null;
            if (inSaved && !local.isEmpty()) {
                PlaylistStore store = PlaylistStore.get(HuddleActivity.this);
                for (Folder f : store.sharedFolders()) {
                    if (folder == null) {
                        if (matches(f, q)) people.add(f);
                    } else if (f.path.equals(folder) || f.path.equals(parentFolder)) {
                        if (f.path.equals(folder)) selected = f;
                        for (Playlist session : store.sessions(f.playlistId)) {
                            Folder child = new Folder(session.id, session.name(), Library.get().songs(session.songIds()));
                            if (child.path.equals(folder)) selected = child;
                            else if (f.path.equals(folder) && matches(child, q)) people.add(child);
                        }
                    }
                }
            }
            if (selected == null) folder = null;
            up.setVisibility(selected == null ? View.GONE : View.VISIBLE);
            if (selected != null) up.setText(selected.label);
            search.setHint(folderList() ? "Search groups or songs" : "Find a song or artist");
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

        private boolean matches(Folder f, String q) {
            return q.isEmpty() || Text.fold(f.label).contains(q) || Text.fold(f.name).contains(q)
                    || f.songs.stream().anyMatch(song -> matches(song, q));
        }

        private boolean matches(Song s, String q) {
            return s.titleKey.contains(q) || s.artistKey.contains(q) || s.albumKey.contains(q) || s.fileKey.contains(q);
        }

        @Override public int getCount() { return people.size() + shown.size(); }
        @Override public Object getItem(int i) { return i < people.size() ? people.get(i) : shown.get(i - people.size()); }
        @Override public long getItemId(int i) { return i < people.size() ? i : shown.get(i - people.size()).id; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return i < people.size() ? 1 : 0; }

        private View folderRow(Folder f, View recycled) {
            LinearLayout item = (LinearLayout) recycled;
            if (item == null) {
                item = row();
                item.setPadding(0, px(9), px(8), px(9));
                android.widget.ImageView icon = new android.widget.ImageView(HuddleActivity.this);
                icon.setBackground(round(CARD2, 12));
                icon.setImageResource(R.drawable.muse_folder);
                icon.setScaleType(android.widget.ImageView.ScaleType.CENTER);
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
            if (i < people.size()) return folderRow(people.get(i), recycled);
            Song song = shown.get(i - people.size());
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
            title.setTextColor(WHITE);
            boolean ticked = picked.contains(song);
            item.setBackground(round(ticked ? CARD2 : active ? CARD : background, 12));
            TextView sender = (TextView) words.getChildAt(1);
            sender.setVisibility(inRoom ? View.VISIBLE : View.GONE);
            sender.setText(inRoom ? huddle.sharedBy(song) : "");
            TextView length = (TextView) item.getChildAt(2);
            length.setText(ticked ? "" : time(song.duration));
            length.setCompoundDrawablesWithIntrinsicBounds(null, null,
                    ticked ? Icons.make(HuddleActivity.this, Icons.CHECK, WHITE, 22) : null, null);
            return item;
        }
    }

    private void personRow(Huddle.Person p) {
        LinearLayout r = row();
        r.setMinimumHeight(px(56));
        r.addView(avatar(p.name, p.me), new LinearLayout.LayoutParams(px(42), px(42)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(px(12), 0, 0, 0);
        words.addView(oneLine(text(p.name + (p.me ? " (you)" : ""), 16, WHITE, true)));
        TextView status = oneLine(text("", 13, GREY, false));
        personStatus.add(status);
        words.addView(status, matchWrap(0, 2, 0, 0));
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (huddle.role() == Huddle.HOSTING && !p.me) {
            ImageButton remove = new ImageButton(this);
            remove.setImageResource(R.drawable.muse_close);
            remove.setColorFilter(GREY);
            remove.setBackground(round(background, 24));
            remove.setContentDescription("Remove " + p.name);
            tap(remove, () -> new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Remove " + p.name + " from the " + Huddle.NAME + "?")
                    .setPositiveButton("Remove", (d, w) -> huddle.remove(p))
                    .setNegativeButton("Cancel", null).show());
            r.addView(remove, new LinearLayout.LayoutParams(px(48), px(48)));
        }
        body.addView(r, matchWrap(0, 0, 0, 4));
    }

    private void choosePlaylist() {
        HuddleHistory history = huddle.history();
        if (history == null) return;
        String key = history.key();
        List<Playlist> lists = history.playlists();
        String current = history.selection();
        List<String> rows = new ArrayList<>();
        rows.add("All songs");
        rows.add("New playlist…");
        for (Playlist list : lists) rows.add(list.name());
        int checked = 0;
        if (current != null) {
            checked = -1;
            for (int i = 0; i < lists.size(); i++) if (current.equals(lists.get(i).name())) checked = i + 2;
        }
        if (checked < 0) { checked = rows.size(); rows.add(current); }

        LinearLayout heading = card(CARD);
        heading.addView(text(history.name(), 20, WHITE, true));
        String hint = "A playlist includes earlier songs and new songs from this Huddle.";
        if (!huddle.autoSave()) hint += " Choosing one also saves received music on this phone.";
        heading.addView(text(hint, 14, GREY, false), matchWrap(0, 6, 0, 0));
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setCustomTitle(heading)
                .setSingleChoiceItems(rows.toArray(new String[0]), checked, (dialog, index) -> {
                    dialog.dismiss();
                    if (!sameGroup(history, key)) return;
                    if (index == 1) { namePlaylist(history, key); return; }
                    if (index >= lists.size() + 2) return;
                    history.choose(index == 0 ? null : lists.get(index - 2));
                    huddle.savePlaylist();
                    render(false);
                }).setNegativeButton("Cancel", null).show();
    }

    private boolean sameGroup(HuddleHistory history, String key) {
        if (history == huddle.history() && key.equals(history.key())) return true;
        android.widget.Toast.makeText(this, "This Huddle changed. Choose the folder again.",
                android.widget.Toast.LENGTH_SHORT).show();
        return false;
    }

    private void namePlaylist(HuddleHistory history, String key) {
        EditText name = new EditText(this);
        name.setHint("Playlist name");
        name.setSingleLine();
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});
        LinearLayout pane = card(CARD);
        pane.addView(name);
        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("New playlist").setView(pane)
                .setPositiveButton("Save", null).setNegativeButton("Cancel", null).create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String title = name.getText().toString().trim();
                if (title.isEmpty()) { name.setError("Enter a name"); return; }
                dialog.dismiss();
                if (!sameGroup(history, key)) return;
                history.create(title);
                huddle.savePlaylist();
                render(false);
                android.widget.Toast.makeText(this, "Saving to " + history.selection(),
                        android.widget.Toast.LENGTH_SHORT).show();
            });
            name.requestFocus();
        });
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
    }

    private Switch settingSwitch() {
        Switch view = new Switch(this);
        view.setThumbTintList(ColorStateList.valueOf(WHITE));
        view.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{0xFF999999, 0xFF383838}));
        return view;
    }

    private void settings() {
        LinearLayout pane = card(CARD);
        pane.addView(text("Huddle settings", 21, WHITE, true));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(pane);
        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setView(scroll).setPositiveButton("Done", null).create();
        if (huddle.role() == Huddle.IDLE || huddle.role() == Huddle.HOSTING) {
            Switch ask = settingSwitch();
            ask.setText("Ask before people join");
            ask.setTextColor(WHITE);
            ask.setTextSize(16);
            ask.setChecked(huddle.askFirst());
            ask.setOnCheckedChangeListener((v, on) -> huddle.setAskFirst(on));
            pane.addView(ask, matchWrap(0, 10, 0, 0, px(52)));
        }
        if (huddle.role() == Huddle.HOSTING) {
            Switch hide = settingSwitch();
            hide.setText("Hide this Huddle");
            hide.setTextColor(WHITE);
            hide.setTextSize(16);
            hide.setChecked(huddle.hidden());
            hide.setOnCheckedChangeListener((v, on) -> huddle.setHidden(on));
            pane.addView(hide, matchWrap(0, 4, 0, 0, px(44)));
            pane.addView(text("Current listeners stay. No one new can find or join this Huddle.", 14, GREY, false));
        }
        Switch keep = settingSwitch();
        keep.setText("Save received songs");
        keep.setTextColor(WHITE);
        keep.setTextSize(16);
        keep.setChecked(huddle.autoSave());
        keep.setOnCheckedChangeListener((v, on) -> huddle.setAutoSave(on));
        pane.addView(keep, matchWrap(0, 8, 0, 0, px(44)));
        pane.addView(text("Automatic sync", 16, WHITE, true), matchWrap(0, 16, 0, 4));
        timing = text("", 14, GREY, false);
        updateTiming();
        pane.addView(timing);
        if (huddle.volume != null) pane.addView(button("Volume groups", false, () -> {
            dialog.dismiss();
            if (huddle.volume == null) return;
            volumeControls = new VolumeControls(huddle.volume);
            volumeControls.open();
        }), matchWrap(0, 16, 0, 0));
        pane.addView(button("Send logs", false, () -> {
            dialog.dismiss();
            LogReports.send(this);
        }), matchWrap(0, 16, 0, 0));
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
        android.view.Window window = dialog.getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setBackgroundDrawable(round(CARD, 20));
        window.setLayout(-1, -2);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(WHITE);
    }

    private void updateTiming() {
        String label = huddle.outputName();
        String status = huddle.syncText();
        if ("In sync".equals(status))
            label += "  ·  Estimated gap " + Math.abs(huddle.syncErrorMs()) + " ms";
        else if ("Checking timing…".equals(status) || "Playing together".equals(status))
            label += "  ·  Clock " + huddle.clockText();
        String link = huddle.connectionName();
        if (!link.isEmpty()) label += "\n" + link;
        if (!label.contentEquals(timing.getText())) timing.setText(label);
    }

    // ---- Small actions ----

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (code != REQ) return;
        // Denied with "Don't ask again": Android will not show the box, so the card sends the user to settings.
        boolean blocked = false;
        for (String p : Huddle.findPermissions(this)) if (!shouldShowRequestPermissionRationale(p)) blocked = true;
        if (java.util.Arrays.asList(perms).contains(Discovery.directPermission())) nearbyBlocked = blocked;
        if (Huddle.findPermissions(this).length == 0) refreshNearby();
        render(true);
        walkLater(300);
    }

    private void refreshNearby() {
        if (huddle.role() == Huddle.IDLE) {
            huddle.discovery.stopScan();
            huddle.discovery.startScan();
        } else if (huddle.slowLink() || huddle.role() == Huddle.HOSTING) huddle.retryWifi();
    }

    // ---- View helpers ----

    private void listeners(List<Huddle.Person> people) {
        LinearLayout line = row();
        line.addView(text("Listening together", 17, WHITE, true), new LinearLayout.LayoutParams(0, -2, 1));
        int n = huddle.connectedCount();
        line.addView(text(n + (n == 1 ? " phone" : " phones"), 13, GREY, false));
        body.addView(line, matchWrap(0, 8, 0, 6));
        for (Huddle.Person p : people) personRow(p);
        body.addView(new View(this), matchWrap(0, 0, 0, 0, px(10)));
    }

    private static String initial(String name) {
        return name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase();
    }

    private TextView avatar(String name, boolean me) {
        TextView t = centered(initial(name), 16, me ? background : WHITE, true);
        t.setBackground(round(me ? WHITE : CARD2, 22));
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return t;
    }

    private TextView centered(String s, float sp, int color, boolean bold) {
        TextView t = text(s, sp, color, bold);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private static TextView oneLine(TextView t) {
        t.setSingleLine();
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    /** A small icon before the text, in the same color. */
    private void icon(TextView t, int resource, int color) {
        android.graphics.drawable.Drawable d = getDrawable(resource).mutate();
        d.setTint(color);
        d.setBounds(0, 0, px(16), px(16));
        t.setCompoundDrawablesRelative(d, null, null, null);
        t.setCompoundDrawablePadding(px(6));
        t.setGravity(Gravity.CENTER_VERTICAL);
    }

    private void askNearby() {
        hint(Build.VERSION.SDK_INT >= 33 ? "Allow nearby devices to use Wi-Fi Direct."
                : "Allow precise location access to use Wi-Fi Direct.", nearbyBlocked ? "App settings" : "Allow", () -> {
            if (nearbyBlocked) {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:" + getPackageName())));
                    return;
                } catch (android.content.ActivityNotFoundException | SecurityException ignored) { }
            }
            requestPermissions(Huddle.missingPermissions(this), REQ);
        });
    }

    /** Before starting or joining: ask for whatever is still missing, one box at a time. */
    private void switchOn() { startSetUp(false); }

    /** Android's small Wi-Fi panel. Apps cannot switch Wi-Fi on by themselves on Android 10 and later. */
    private void askWifi() {
        if (huddle.discovery.wifiOn()) return;
        try { startActivity(new Intent(Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_WIFI : Settings.ACTION_WIFI_SETTINGS)); }
        catch (Exception ignored) { }
    }

    /** Switches Bluetooth on at once where Android allows it, else shows Android's "Turn on Bluetooth?" box. */
    private void askBluetooth() {
        if (huddle.discovery.turnOnBluetooth()) return;
        try { startActivity(new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)); }
        catch (Exception e) { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
    }

    private void openBluetoothSettings() {
        try { startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); }
        catch (Exception e) { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
    }

    private void hint(String s, String action, Runnable r) {
        LinearLayout c = card(CARD2);
        c.addView(text(s, 14, GREY, false));
        TextView a = text(action, 14, WHITE, true);
        a.setPadding(0, px(8), 0, 0);
        c.addView(a);
        tap(c, r);
        body.addView(c, matchWrap(0, 0, 0, 14));
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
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
        TextView t = text(s, 16, danger ? GREY : WHITE, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(16), px(15), px(16), px(15));
        GradientDrawable g = round(0, 16);
        g.setStroke(px(1), danger ? LINE : 0xFF444444);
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

    private void dock(View button) {
        boolean first = dock.getChildCount() == 0;
        button.setMinimumHeight(px(52));
        LinearLayout.LayoutParams lp = shortScreen ? new LinearLayout.LayoutParams(0, -1, 1)
                : new LinearLayout.LayoutParams(-1, -2);
        if (!first && shortScreen) lp.leftMargin = px(8);
        if (!first && !shortScreen) lp.topMargin = px(8);
        dock.addView(button, lp);
    }

    private LinearLayout.LayoutParams matchWrap(int l, int t, int r, int b) { return matchWrap(l, t, r, b, -2); }

    private LinearLayout.LayoutParams matchWrap(int l, int t, int r, int b, int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
        lp.setMargins(px(l), px(t), px(r), px(b));
        return lp;
    }

    private LinearLayout.LayoutParams wrap(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(px(l), px(t), px(r), px(b));
        return lp;
    }

    private int px(float v) { return Math.round(v * dp); }
}
