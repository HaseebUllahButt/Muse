package dev.player.huddle;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import dev.player.huddle.core.Msg;
import dev.player.huddle.core.TransferHealth;
import dev.player.huddle.core.RouteRace;
import dev.player.huddle.core.RoomGroup;
import dev.player.huddle.core.VolumeGroups;
import dev.player.playlists.HuddleHistory;
import dev.player.playlists.PlaylistStore;
import dev.player.huddle.core.Link;
import dev.player.huddle.core.Udp;
import dev.player.huddle.core.ClockSync;
import dev.player.huddle.core.Files;
import dev.player.huddle.core.GuestCore;
import dev.player.huddle.core.HostCore;
import dev.player.huddle.core.HostTime;
import dev.player.huddle.core.TrackInfo;
import dev.player.huddle.core.OpusFile;
import dev.player.huddle.core.Diag;
import dev.player.huddle.core.LogExchange;
import dev.player.huddle.opus.Transcode;
import dev.player.library.Library;
import dev.player.library.Song;
import dev.player.library.SharedSender;
import dev.player.lyrics.Lyrics;
import dev.player.playback.Player;

import java.io.File;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Listen together. One phone hosts; the others follow its song, position and play state.
 * Song files go to the guests over Wi-Fi; each guest keeps its sound in time with the host.
 * Call everything on the main thread; listeners are called on the main thread.
 */
public final class Huddle implements Player.Listener, Player.Remote {
    /** Shown name of the feature. Change it here only. */
    public static final String NAME = "Huddle";

    public static final int IDLE = 0, HOSTING = 1, JOINING = 2, JOINED = 3;

    public interface Listener { void onHuddleChanged(); }

    /** One shown member: name plus status text. */
    public static final class Person {
        public final String name, status;
        public final boolean me;
        /** How the host reaches this phone, for example "Wi-Fi". Empty on guests and for this phone. */
        final String link;
        final HostCore.Member member;
        Person(String name, String status, boolean me, HostCore.Member m, String link) {
            this.name = name; this.status = status; this.me = me; this.member = m; this.link = link;
        }
    }

    private static final String TAG = "Huddle";
    private static final int TICK_MS = 100, HOST_STATE_MS = 1000, STATUS_MS = 1000;
    private static Huddle instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final Player player;
    final Talk talk;
    final Latency latency;
    HuddleVolume volume;
    final Discovery discovery;
    private final Hotspot hotspot;
    private boolean testNoWifi, directUpgrade;
    /** One search for a better link at a time: ask the host, then switch, or try the internet. */
    private enum Step { NONE, ASKING, SWITCHING, INTERNET }
    private volatile Step step = Step.NONE;
    private volatile int upgradeAttempt;
    private TransferHealth.Routes routes = new TransferHealth.Routes();
    private TransferHealth.Timing timing = new TransferHealth.Timing();
    private final HashMap<GuestCore.Download, TransferHealth> speeds = new HashMap<>();
    private boolean internetUpgrade;
    private GuestCore.Download recoveringSong;
    private static long nowMs() { return System.nanoTime() / 1_000_000L; }
    private boolean wifiWasOn, triedFastLink, lanUpgrade, reverseActive, guestHotspotTried;
    private boolean hostRetry;
    private String failedGroup;
    private HostCore.Member reversePeer;
    private boolean reverseConnected;
    private final ExecutorService transfers = Executors.newFixedThreadPool(2);
    private final ExecutorService connections = Executors.newFixedThreadPool(2);
    /** Address checks get their own threads, so the winning link never waits behind them. */
    private final ExecutorService probes = Executors.newFixedThreadPool(3);
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final ExecutorService work = Executors.newFixedThreadPool(2);
    private final File cache;
    private final SongExtras extras;
    private final ExecutorService details = Executors.newSingleThreadExecutor();
    private TrackInfo requestedDetails;
    private int detailsVersion;
    int detailsVersion() { return detailsVersion; }

    private int role = IDLE;
    private String room = "", lastMessage = "";
    // host
    private volatile HostCore host;
    private final List<RemoteInvite> invites = new ArrayList<>();
    private RemoteInvite remoteInvite;
    private HuddleHistory history;
    private final java.util.concurrent.ConcurrentHashMap<String, Song> served = new java.util.concurrent.ConcurrentHashMap<>();     // key -> song we can send
    private volatile String hostKey;
    private volatile String hostNextKey;
    private String chainKey = "";

    // guest
    private GuestCore guest;
    private TrackInfo want, wantNext;
    private String stKey;
    private boolean stPlay;
    private long stPos, stAt;
    private boolean haveState;
    private long lastStateNs;
    private final java.util.concurrent.ConcurrentHashMap<String, Song> ready = new java.util.concurrent.ConcurrentHashMap<>();      // key -> playable song here
    private final HashMap<String, GuestCore.Download> loading = new HashMap<>();
    private volatile SongIndex libraryByKey;
    private final SharedPreferences savedSongIds;
    private List<Song> indexing;
    private static final class Sharer {
        final String name, tag, key;
        Sharer(String name, String tag, String key) { this.name = name; this.tag = tag; this.key = key; }
    }
    private final HashMap<Song, Sharer> sharers = new HashMap<>();
    private int selfIndex;
    private List<String> names = new ArrayList<>();
    private int progress = -1, errMs;
    private boolean inSync;
    private long settleUntil, lastStatus;
    private float speed = 1f;
    private Song lastFollowed;
    private int waitCode = -1;
    private volatile int connectTimeoutMs = 6000;
    /** Next option to try if the link drops before the host answers (null = none). */
    private Runnable pendingFail;
    /** Test switch: join over the Bluetooth channel only. */
    private boolean onlyBluetooth, onlyDirect;
    // rejoin after a short link loss
    private String lastIp;
    private dev.player.huddle.core.Link.Dialer lastDialer;
    private int lastPort;
    private GuestCore.Session session;
    private Recovery recovery;
    private Discovery.Room joinedRoom;
    private int lookup;

    private final SessionStore store;
    private final dev.player.updates.NearbyUpdates updates;

    private Huddle(Context c) {
        app = c.getApplicationContext();
        store = new SessionStore(app);
        updates = new dev.player.updates.NearbyUpdates(app);
        prefs = app.getSharedPreferences("huddle", Context.MODE_PRIVATE);
        savedSongIds = app.getSharedPreferences("huddle_song_ids", Context.MODE_PRIVATE);
        player = Player.init(app);
        talk = new Talk(app, player, this::fire);
        latency = new Latency(app);
        hotspot = new Hotspot(app);
        discovery = new Discovery(app, this::discoveryChanged, hotspot::busy);
        wifiWasOn = discovery.wifiOn() && !discovery.locationOff();
        cache = new File(app.getCacheDir(), "huddle");
        cache.mkdirs();
        extras = new SongExtras(app, cache);
        // A process stop can prevent the transfer worker from reaching its finally block.
        File[] abandoned = cache.listFiles((dir, name) -> name.endsWith(".part"));
        if (abandoned != null) for (File f : abandoned) f.delete();
    }

    private void discoveryChanged() {
        boolean on = discovery.wifiOn() && !discovery.locationOff();
        boolean enabled = on && !wifiWasOn;
        wifiWasOn = on;
        if (enabled && role == HOSTING && !hotspot.active() && !hotspot.joining() && !hotspot.usingGuest())
            retryWifi();
        if (enabled && guest != null && role == JOINED && (guest.slow() || guest.internet())) {
            triedFastLink = false;
            failedGroup = null;
            if (guest.canRequestRoutes() || needsTransfer() || joinedRoom != null && joinedRoom.pass != null) fasterWifi();
        }
        if (recovery != null && joinedRoom != null
                && (joinedRoom.host != null && !joinedRoom.host.equals(recovery.triedHost)
                || joinedRoom.dev != null && recovery.nextBluetooth == 0 && joinedRoom.pass == null)) recovery.wake();
        fire();
    }

    public static Huddle get(Context c) {
        if (instance == null) instance = new Huddle(c);
        return instance;
    }

    static java.util.concurrent.CompletableFuture<LogExchange.Report> collectLogs() {
        Huddle h = instance;
        if (h != null && h.role == HOSTING && h.host != null) return h.host.collectLogs();
        if (h != null && h.role == JOINED && h.guest != null) return h.guest.collectLogs();
        return java.util.concurrent.CompletableFuture.completedFuture(new LogExchange.Report());
    }

    public void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }

    public void removeListener(Listener l) { listeners.remove(l); }

    // ---- What the screen shows ----

    public int role() { return role; }

    public static boolean active() { return instance != null && instance.role != IDLE; }

    public String roomName() { return room; }

    /** Last short message for the user (for example why a session ended). */
    public String message() { return lastMessage; }

    // Keep transfer errors separate from connection messages. A status update must not erase Retry.
    private String failedTitle;
    private Runnable retryTransfer;
    private volatile Song offeredSong;
    // Guest songs sent as queued offers. The host may ask for them later.
    private final java.util.Set<Song> queuedOffers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    // Host: songs added with "Add to queue". They wait right after the current song, in order.
    private final java.util.Set<Song> upNext = new HashSet<>();
    private final ExecutorService queueFetch = Executors.newSingleThreadExecutor();

    String failedTitle() { return failedTitle; }

    private boolean reportFailure;

    private void transferFailed(String title, Runnable retry) {
        reportFailure = true;
        lastMessage = "";
        failedTitle = title;
        retryTransfer = retry;
        fire();
    }

    private void clearFailure() {
        failedTitle = null;
        retryTransfer = null;
    }

    void retryTransfer() {
        Runnable retry = retryTransfer;
        clearFailure();
        if (retry != null && canControl()) retry.run();
        fire();
    }

    public String myName() { return dev.player.PlayerProfile.name(app); }

    public String sharedBy(Song song) {
        Sharer sender = sharers.get(song);
        return sender != null ? sender.name : role == HOSTING ? myName() : room;
    }

    private String senderTag(Song song) {
        Sharer sender = sharers.get(song);
        return sender != null ? sender.tag : role == HOSTING ? SharedSender.tag(deviceId()) : "";
    }


    public boolean canControl() { return role == HOSTING || role == JOINED; }

    public TrackInfo pendingTrack() {
        if (role != JOINED || want == null) return null;
        Song target = ready.get(want.key);
        return target == null || target != player.getCurrent() ? want : null;
    }

    public Song sessionSong() {
        if (role == HOSTING) return player.getCurrent();
        return role == JOINED && want != null ? ready.get(want.key) : null;
    }

    // A selection or prefetch alone is not a completed share.
    private final java.util.LinkedHashMap<String, Song> recent = new java.util.LinkedHashMap<>();

    private void remember(String key, Song song) {
        if (key == null || song == null) return;
        // Updating a replay keeps its original place in the room.
        recent.put(key, song);
    }

    public List<Song> sharedSongs() {
        return new ArrayList<>(recent.values());
    }

    int connectedCount() {
        return role == HOSTING ? host.connectedCount(System.nanoTime()) : people().size();
    }

    /** The people in the session. */
    public List<Person> people() {
        ArrayList<Person> out = new ArrayList<>();
        if (role == HOSTING) {
            out.add(new Person(myName(), waitingSong != null ? "Waiting for the others" : warming != 0 ? "Getting ready" : "Host", true, null, ""));
            for (HostCore.Member m : host.members) out.add(new Person(m.name, memberStatus(m), false, m, memberLink(m)));
            for (HostCore.Member m : host.reconnecting()) out.add(new Person(m.name, "Reconnecting…", false, m, ""));
        } else if (role == JOINED) {
            boolean meShown = false;
            for (int i = 0; i < names.size(); i++) {
                String n = names.get(i);
                boolean me = selfIndex > 0 ? i == selfIndex : !meShown && i > 0 && n.equals(myName());
                meShown |= me;
                out.add(new Person(n, i == 0 ? "Host" : "", me, null, ""));
            }
        }
        return out;
    }

    private static String memberLink(HostCore.Member m) {
        if (m.slow) return "Bluetooth";
        if (m.conn.link.internet()) return "Internet";
        return m.hotspot && !m.lan ? "Wi-Fi Direct" : "Wi-Fi";
    }

    /** Percent of the incoming song. 0 while the sender prepares it, -1 if unknown. */
    int songProgress() { return progress; }

    /** One line about this phone's sync, for guests. */
    public String syncText() {
        if (reconnecting()) return "Reconnecting to " + room + "…";
        if (role != JOINED) return "";
        if (player.syncBlocked()) return "Audio paused on this phone";
        if (want == null) return "Connected";
        if (failedTitle != null && !ready.containsKey(want.key)) return "Transfer stopped";
        if (progress == 0 && !ready.containsKey(want.key)) return "Preparing song…";
        if (progress >= 0 && !ready.containsKey(want.key)) return "Getting the song… " + progress + "%";
        if (!ready.containsKey(want.key)) return findingWifi() ? "Connecting to Wi-Fi…" : "Preparing song…";
        if (!haveState || (stPlay && System.nanoTime() - lastStateNs >= 3_000_000_000L)
                || (stPlay && guest != null && !guest.clock.ready())) return "Checking timing…";
        if (guestWarming != 0 || (stPlay && guest != null && guest.toLocal(stAt) > System.nanoTime())) return "Starting together…";
        if (!stPlay) return "Paused";
        return switch (playbackStatus()) {
            case "sync" -> "In sync";
            case "together" -> "Playing together";
            case "catch" -> "Catching up…";
            default -> "Checking timing…";
        };
    }

    private String playbackStatus() {
        if (verifyPosition || guest == null || System.nanoTime() - lastStateNs >= 3_000_000_000L)
            return "checking";
        return guest.clock.playbackStatus(guest.internet(), errN, inSync);
    }

    /** Sync error in ms (guests), for the small detail text. */
    public int syncErrorMs() { return errMs; }

    /** Clock accuracy text for guests, for example "±3 ms". */
    public String clockText() {
        if (guest == null) return "";
        ClockSync c = guest.clock;
        return c.samples() == 0 ? "" : "±" + Math.max(1, (c.uncertaintyNs() + 999_999) / 1_000_000) + " ms";
    }

    public String outputName() { return latency.outputName(); }

    private static String memberStatus(HostCore.Member m) {
        switch (m.displayStatus(System.nanoTime())) {
            case "silent": return "No response";
            case "interrupted": return "Audio paused";
            case "checking": return "Checking timing";
            case "failed": return "Transfer stopped";
            case "loading": return m.progress == 0 ? "Preparing song" : m.progress > 0 ? "Getting song " + m.progress + "%" : "Getting song";
            case "sync": return "In sync";
            case "together": return "Playing together";
            case "catch": return "Catching up";
            case "paused": return "Ready";
            case "wait": return "Waiting";
            default: return "Joined";
        }
    }

    // ---- Start, join, leave ----

    void saveRoom(boolean refresh) {
        Properties data = new Properties();
        if (role == HOSTING && host != null) {
            host.save(data);
            data.setProperty("hosting", "true");
            Song song = player.getCurrent();
            if (song != null) {
                if (song.isExternal()) {
                    data.setProperty("file", song.path);
                    data.setProperty("title", song.title);
                    data.setProperty("artist", song.artist);
                    data.setProperty("album", song.album);
                    data.setProperty("duration", Integer.toString(song.duration));
                    Sharer by = sharers.get(song);
                    if (by != null) {
                        data.setProperty("by", by.name);
                        data.setProperty("tag", by.tag);
                        data.setProperty("key", by.key);
                    }
                }
                data.setProperty("song", Long.toString(song.id));
                data.setProperty("play", Boolean.toString(player.isPlaying()));
            }
        } else if (session != null && remoteInvite == null && (role == JOINED || reconnecting())) {
            session.save(data);
            data.setProperty("name", room);
            data.setProperty("port", Integer.toString(joinedRoom == null ? lastPort : joinedRoom.port));
            String ip = lastDialer == null ? lastIp : joinedRoom == null ? null : joinedRoom.host;
            if (ip != null) data.setProperty("ip", ip);
            if (joinedRoom != null && joinedRoom.pass != null && joinedRoom.ssid != null) {
                data.setProperty("ssid", joinedRoom.ssid);
                data.setProperty("pass", joinedRoom.pass);
                data.setProperty("freq", Integer.toString(joinedRoom.freq));
            }
        } else return;
        store.save(data, refresh, role == HOSTING ? player.getPosition() : 0);
    }

    public void restoreRoom(boolean serviceRestart) {
        if (role != IDLE || myName().isEmpty()) return;
        Properties data = store.read(app, serviceRestart);
        if (data == null) return;
        try {
            if (Boolean.parseBoolean(data.getProperty("hosting"))) {
                host(data);
                HostCore restored = host;
                if (restored == null || !data.containsKey("song")) return;
                boolean play = Boolean.parseBoolean(data.getProperty("play"));
                long age = android.os.SystemClock.elapsedRealtime() - Long.parseLong(data.getProperty("time"));
                int position = Integer.parseInt(data.getProperty("position")) + (play ? (int) age : 0);
                if (data.containsKey("file")) {
                    File f = new File(data.getProperty("file"));
                    if (!f.isFile()) return;
                    Song song = Song.external(Long.parseLong(data.getProperty("song")), f, data.getProperty("title"),
                            data.getProperty("artist"), data.getProperty("album"), Integer.parseInt(data.getProperty("duration")));
                    if (data.containsKey("key")) sharers.put(song, new Sharer(data.getProperty("by"),
                            data.getProperty("tag"), data.getProperty("key")));
                    player.syncOpen(java.util.Collections.singletonList(song), 0, position, play);
                } else Library.get().load(app, () -> {
                    Song song = player.getCurrent();
                    if (host != restored || song == null || !Long.toString(song.id).equals(data.getProperty("song"))) return;
                    player.seekTo(position);
                    if (play) player.resume();
                });
                return;
            }
            GuestCore.Session saved = GuestCore.Session.restore(data);
            Discovery.Room target = new Discovery.Room(saved.roomId);
            target.name = data.getProperty("name", "");
            target.port = Integer.parseInt(data.getProperty("port"));
            if (target.port <= 0 || target.port > 65535) throw new IllegalArgumentException();
            target.host = data.getProperty("ip");
            target.ssid = data.getProperty("ssid");
            target.pass = data.getProperty("pass");
            target.freq = Integer.parseInt(data.getProperty("freq", "0"));
            target.psm = saved.bluetoothPort;
            session = saved;
            joinedRoom = target;
            room = target.name;
            lastIp = target.host;
            lastPort = target.port;
            lastDialer = null;
            role = JOINING;
            loadIndex();
            discovery.restoreTarget(target);
            recovery = new Recovery();
            recovery.start();
            HuddleService.start(app);
            fire();
        } catch (RuntimeException e) {
            Diag.log("restart", "could not restore room");
            leave();
        }
    }

    /** Starts a session on this phone. */
    public void host() { host(null); }

    private void host(Properties saved) {
        if (role != IDLE || myName().isEmpty()) return;
        player.endPreview();
        try {
            String rid = saved == null ? UUID.randomUUID().toString().substring(0, 8) : saved.getProperty("room");
            host = new HostCore(myName(), rid, (Files.StreamingSource) this::findFile, hostEvents, deviceId(), saved);
            room = myName();
            loadIndex();
            role = HOSTING;
            player.savePosition();
            volume = new HuddleVolume(app, latency, host, null);
            talk.reset(host);
            lastMessage = "";
            discovery.stopScan();
            discovery.onBluetoothPort(port -> { HostCore h = host; if (h != null) h.setBluetoothPort(port); });
            discovery.advertise(room, rid, host.port(), host.hidden(), host::setDirect, link -> {
                HostCore h = host;
                if (h != null) h.acceptLink(link); else link.close();
            });
            host.setBluetoothPort(discovery.bluetoothPort());
            player.setExact(true);                    // exact timing: everyone follows what this phone really plays
            startHostUdp();
            player.setRemote(this);
            player.addListener(this);
            announceTrack();
            main.post(hostTick);
            HuddleService.start(app);
            fire();
        } catch (Exception e) {
            Diag.log("role", "cannot host " + e.getClass().getSimpleName());
            lastMessage = "Could not start. Check that Wi-Fi is on.";
            fire();
        }
    }

    /** Use Wi-Fi Direct first. An approved Bluetooth link can also arrange a local hotspot. */
    public void join(Discovery.Room r) {
        if (role != IDLE || myName().isEmpty()) return;
        player.endPreview();
        joinStarted = android.os.SystemClock.elapsedRealtime();
        role = JOINING;
        joinedRoom = r;
        failedGroup = null;
        loadIndex();
        room = r.name;
        lastMessage = "";
        // Start now, while the screen is in front. Android 12+ may refuse it later from the background.
        HuddleService.start(app);
        fire();
        // Do not spin forever if Bluetooth or Direct never answers. Waiting for the host's yes is fine.
        int attempt = ++joinAttempt;
        main.postDelayed(() -> {
            if (attempt != joinAttempt || role != JOINING || waitCode >= 0 || recovery != null) return;
            GuestCore g = guest;
            guest = null;
            if (g != null) g.leave();
            failJoin("Could not reach " + r.name + ". Move closer and try again.");
        }, 35000);
        discovery.stopScan();
        String fail = "Could not reach " + r.name + ". Move closer and try again.";
        // Last link: Bluetooth only. Slow, so songs come as small copies.
        Runnable bluetooth = () -> {
            if (role != JOINING) return;
            if (r.dev == null || r.psm <= 0 || !discovery.bluetoothOn()) {
                failJoin(discovery.bluetoothOff() && r.pass == null && r.dev == null ? "Turn on Bluetooth on both phones to join without shared Wi-Fi." : fail);
                return;
            }
            lastMessage = discovery.wifiOn() ? "Connecting the phones…" : "Connecting over Bluetooth…";
            fire();
            connect("Bluetooth", r.psm, BtLink.to(app, r.dev, r.psm), () -> failJoin(fail));
        };
        Udp gu = startGuestUdp();
        boolean shared = !testNoWifi && !onlyBluetooth && !onlyDirect && r.host != null;
        // Either the shared link or Bluetooth may finish first. Keep one race for this tap.
        class Join {
            boolean fetched;
            RouteRace routes;
            void start() {
                if (attempt != joinAttempt || role != JOINING || guestUdp != gu) return;
                if (onlyBluetooth || testNoWifi) { bluetooth.run(); return; }
                wifiAttempt++;
                dialingLocal = false;
                boolean early = !fetched && !BleLink.localAddresses().contains(r.host);
                routes = race = new RouteRace(early ? 2 : 1, () -> {
                    dialingLocal = false;
                    endRace();
                    bluetooth.run();
                });
                if (fetched) raceWifi(r, gu, routes, null);
                else if (early) probeLan(r, routes, r.host);
            }
            void ready() {
                fetched = true;
                if (!shared) start();
                else if (routes != null && race == routes) raceWifi(r, gu, routes, r.host);
            }
        }
        Join join = new Join();
        discovery.prepare(r, () -> attempt == joinAttempt && gu != null ? guestCands : null, join::ready);
        if (shared) {
            // A retained address needs the race's room ID probe before we send a join.
            if (r.retryAddress()) join.start();
            else {
                connectTimeoutMs = 1100;
                connect(r.host, r.port, join::start);
            }
        }
    }

    // ---- Direct internet link ----

    private Udp hostUdp, guestUdp;
    private String internetSecret;
    private volatile List<String> hostCands = new ArrayList<>(), guestCands = new ArrayList<>();

    /** Host: opens the port other phones punch through to, and learns our internet address. */
    private void startHostUdp() {
        try {
            Udp u = new Udp();
            byte[] secret = new byte[16];
            new java.security.SecureRandom().nextBytes(secret);
            u.setSecret(secret);
            internetSecret = java.util.Base64.getEncoder().encodeToString(secret);
            u.setAccept(link -> { HostCore h = host; if (h != null) h.acceptLink(link); else link.close(); });
            hostUdp = u;
            publishAddresses(u, true);
            discovery.setUdp(() -> hostCands, secret, theirs -> new Thread(() -> {
                try {
                    InetSocketAddress ok = u.punch(addresses(theirs), 3000);
                    Diag.log("route", ok == null ? "no direct internet path to a guest" : "direct internet path open");
                } catch (InterruptedException ignored) { }
            }, "huddle-punch").start());
        } catch (Exception e) { Diag.log("route", "no internet link " + e.getClass().getSimpleName()); }
    }

    /** Guest: a port of our own, and our internet address, ready before the Bluetooth exchange ends. */
    private Udp startGuestUdp() {
        if (guestUdp != null) { guestUdp.close(); guestUdp = null; }
        try {
            Udp u = new Udp();
            guestUdp = u;
            publishAddresses(u, false);
            return u;
        } catch (Exception e) { Diag.log("route", "no internet link " + e.getClass().getSimpleName()); return null; }
    }

    private static List<String> localCands(int port) {
        List<String> out = new ArrayList<>();
        for (String ip : BleLink.localAddresses()) out.add(ip + ":" + port);
        return out;
    }

    private int addressCheck;
    private void publishAddresses(Udp u, boolean hosting) {
        int check = ++addressCheck;
        List<String> local = localCands(u.port());
        if (hosting) hostCands = local; else guestCands = local;
        // Publish each result as it arrives. A missing IPv6 route must not delay IPv4.
        new Thread(() -> u.publicAddresses(1200, address -> main.post(() -> {
            if (check != addressCheck || u != (hosting ? hostUdp : guestUdp)) return;
            List<String> out = new ArrayList<>(hosting ? hostCands : guestCands);
            String candidate = address.getAddress().getHostAddress() + ":" + address.getPort();
            if (!out.contains(candidate)) out.add(0, candidate);
            if (hosting) hostCands = out; else guestCands = out;
        })), "huddle-stun").start();
    }

    private static List<InetSocketAddress> addresses(List<String> text) {
        List<InetSocketAddress> out = new ArrayList<>();
        for (String t : text) {
            int c = t.lastIndexOf(':');
            if (c <= 0) continue;
            String ip = t.substring(0, c);
            if (ip.length() > 45 || !(ip.contains(":") ? ip.matches("[0-9a-fA-F:.]+")
                    : ip.matches("[0-9.]+"))) continue;
            try {
                InetSocketAddress address = new InetSocketAddress(ip, Integer.parseInt(t.substring(c + 1)));
                if (address.getPort() != 0 && !address.isUnresolved() && !address.getAddress().isLoopbackAddress()
                        && !address.getAddress().isMulticastAddress() && !address.getAddress().isAnyLocalAddress()) out.add(address);
                if (out.size() >= 8) break;
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static final int DIRECT_WAIT_MS = 6000;
    private int wifiAttempt;
    /** Each join and each end bumps this, so an old join time limit does nothing. */
    private int joinAttempt;
    private long joinStarted;

    private RouteRace race;
    private boolean dialingLocal;

    private void endRace() {
        if (race == null) return;
        race.close();
        race = null;
        wifiAttempt++;
        if (dialingLocal && !discovery.directOwner(lastIp)) discovery.disconnectDirect();
    }

    private void probeLan(Discovery.Room r, RouteRace routes, String ip) {
        probes.execute(() -> {
            boolean confirmed = false;
            try (java.net.Socket socket = new java.net.Socket()) {
                socket.connect(new InetSocketAddress(ip, r.port), Discovery.LAN_CONNECT_MS);
                socket.setSoTimeout(900);
                confirmed = dev.player.huddle.core.Server.probe(socket, r.rid);
                if (!confirmed) Diag.log("route", "shared Wi-Fi host did not confirm this room");
            } catch (java.io.IOException e) {
                Diag.log("route", "shared Wi-Fi connect failed " + e.getClass().getSimpleName());
            }
            boolean ok = confirmed;
            main.post(() -> routes.result(RouteRace.Path.LAN, !ok ? null : failed -> {
                dialingLocal = true;
                connectTimeoutMs = 1800;
                connect(ip, r.port, failed);
            }));
        });
    }

    // Let a likely shared network answer before Android starts changing Wi-Fi channels.
    private void raceWifi(Discovery.Room r, Udp udp, RouteRace routes, String alreadyProbed) {
        int attempt = wifiAttempt;
        List<String> ips = onlyDirect || r.lan == null ? new ArrayList<>() : new ArrayList<>(r.lan);
        if (!onlyDirect && r.host != null && !ips.contains(r.host)) ips.add(r.host);
        ips.removeAll(BleLink.localAddresses());
        ips.remove(alreadyProbed);
        boolean direct = r.pass != null && discovery.directAllowed() && discovery.wifiOn();
        boolean internet = !onlyDirect && udp != null && r.udp != null && !r.udp.isEmpty() && r.udpSecret != null;
        int count = ips.size() + (direct ? 1 : 0) + (internet ? 1 : 0);
        boolean local = Discovery.onLocalLink(alreadyProbed) || ips.stream().anyMatch(Discovery::onLocalLink);
        Diag.log("route", "probe shared Wi-Fi=" + ips.size() + " local subnet=" + local
                + " Direct=" + direct + " internet=" + internet);
        // Replace the pending Bluetooth result with the probes it unlocked.
        routes.detailsReady(count, direct);
        if (race != routes) return;
        for (String ip : ips) probeLan(r, routes, ip);
        if (internet) {
            udp.setSecret(r.udpSecret);
            new Thread(() -> {
                InetSocketAddress found = null;
                try { found = udp.punch(addresses(r.udp), 1100); } catch (InterruptedException ignored) { }
                InetSocketAddress peer = found;
                main.post(() -> routes.result(RouteRace.Path.INTERNET, peer == null ? null : failed -> {
                    dialingLocal = false;
                    connect("Internet", r.port, udp.dialer(peer), failed);
                }));
            }, "huddle-punch").start();
        }
        if (direct) main.postDelayed(() -> {
            if (attempt != wifiAttempt || role != JOINING) return;
            String ssid = r.ssid;
            lastMessage = "Connecting with Wi-Fi Direct…";
            fire();
            discovery.connectDirect(r, (ip, ok) -> {
                if (attempt != wifiAttempt) return;
                if (!ok) failedGroup = ssid;
                routes.result(RouteRace.Path.DIRECT, !ok ? null : failed -> {
                    dialingLocal = false;
                    connectTimeoutMs = 1800;
                    connect(ip, r.port, failed);
                });
            });
        }, local ? Discovery.LAN_CONNECT_MS : 0);
        // This phone is close to the host. Give Direct time before a ready internet link may join.
        if (direct) main.postDelayed(routes::endDirectWait, (local ? Discovery.LAN_CONNECT_MS : 0) + DIRECT_WAIT_MS);
        main.postDelayed(routes::endGrace, local ? Discovery.LAN_CONNECT_MS : direct ? 450 : 180);
        main.postDelayed(routes::expire, local ? Discovery.LAN_CONNECT_MS + 1000 : 1850);
    }

    RemoteInvite invite(java.util.function.Consumer<String> ready) {
        if (role != HOSTING || hidden()) return null;
        invites.removeIf(RemoteInvite::expired);
        if (invites.size() >= HostCore.MAX_MEMBERS) return null;
        RemoteInvite invite = new RemoteInvite(app, host, null);
        invites.add(invite);
        invite.publish(link -> main.post(() -> {
            if (!invites.contains(invite)) return;
            if (link == null) invites.remove(invite);
            ready.accept(link);
        }));
        return invite;
    }

    void discardInvite(RemoteInvite invite) {
        if (invites.remove(invite)) invite.close();
    }

    void joinInvite(String key) {
        if (role != IDLE || myName().isEmpty()) return;
        player.endPreview();
        joinStarted = android.os.SystemClock.elapsedRealtime();
        discovery.stopScan();
        loadIndex();
        role = JOINING;
        room = "remote Huddle";
        lastMessage = "";
        remoteInvite = new RemoteInvite(app, null, key);
        HuddleService.start(app);
        fire();
        connect("Internet", 0, remoteInvite, () -> failJoin(remoteInvite.expired()
                ? "This invite expired or another phone used it."
                : "Could not reach this Huddle. Check the internet connection on both phones."));
    }

    /** Joins by address, for tests: "192.168.1.5:47820". */
    public void joinAddress(String hostPort) {
        if (role != IDLE) return;
        player.endPreview();
        joinStarted = android.os.SystemClock.elapsedRealtime();
        String[] p = hostPort.split(":");
        role = JOINING;
        room = p[0];
        fire();
        connect(p[0], p.length > 1 ? Integer.parseInt(p[1]) : dev.player.huddle.core.Server.PORT, null);
    }

    /** Connects to the host. onFail runs if it cannot (null = give up with a message). */
    private void connect(String ip, int port, Runnable onFail) { connect(ip, port, null, onFail); }

    /** Connects through dialer (null = Wi-Fi to ip:port). */
    private void connect(String ip, int port, dev.player.huddle.core.Link.Dialer dialer, Runnable onFail) {
        GuestEvents events = new GuestEvents();
        GuestCore g = new GuestCore(ip, port, dialer, events);
        events.source = g;
        GuestCore.Session previous = session;
        String route = dialer == null ? ("192.168.49.1".equals(ip) ? "Wi-Fi Direct" : "shared Wi-Fi")
                : "Bluetooth".equals(ip) ? "Bluetooth" : "internet";
        Diag.log("route", "trying " + route + " reconnect=" + (previous != null));
        guest = g;
        pendingFail = onFail;
        lastDialer = dialer;
        lastIp = ip;
        lastPort = port;
        int timeout = connectTimeoutMs;
        connectTimeoutMs = 6000;
        connections.execute(() -> {
            try {
                g.connect(myName(), deviceId(), 0, timeout, previous);
            } catch (Exception e) {
                Diag.log("route", route + " connect failed " + e.getClass().getSimpleName());
                main.post(() -> {
                    if (guest != g) return;
                    guest = null;
                    pendingFail = null;
                    if (onFail != null) onFail.run();
                    else failJoin("Could not reach the host.");
                });
            }
        });
    }

    private void failJoin(String why) {
        guest = null;
        waitCode = -1;
        boolean wasIn = reconnecting();
        if (wasIn) reportFailure = true;
        Diag.log("join", wasIn ? "recovery failed" : "could not join");
        endGuest();
        role = IDLE;
        lastMessage = why;
        HuddleService.stop(app);
        fire();
    }

    boolean reconnecting() { return recovery != null; }

    /** The service calls this after Android finishes changing the default network. */
    void networkChanged() {
        if (role == HOSTING) {
            discovery.advertiseWifi();
            host.resync();
            sendHostState();
            Udp u = hostUdp;
            if (u != null) publishAddresses(u, true);
        } else if (recovery != null) {
            if (guestUdp != null) publishAddresses(guestUdp, false);
            discovery.scanWifi();
            recovery.wake();
        } else if (role == JOINED) {
            if (guest != null && (guest.slow() || guest.internet()) && guest.canRequestRoutes()
                    && discovery.wifiOn() && !findingWifi()) {
                failedGroup = null;
                fasterWifi();
            } else if (guest != null && guest.slow() && !findingWifi()) tryInternet(guest);
            else if (guestUdp != null) publishAddresses(guestUdp, false);
            refreshTiming();
        }
    }

    /** Keep playing during a route change. Correct against a fresh clock and host position. */
    private void refreshTiming() {
        if (role != JOINED || guest == null) return;
        selfWarm = guestWarming = 0;
        verifyPosition = true;
        guest.resync();
        inSync = haveState = false;
        errN = errMs = 0;
        lastStateNs = lastStatus = 0;
        if (speed != 1f) { player.syncSpeed(1f); speed = 1f; }
        sendStatus("checking");
        Diag.log("clock", "refresh timing on " + connectionName());
        fire();
    }

    private void finishRecovery() {
        if (recovery == null) return;
        main.removeCallbacks(recovery);
        recovery = null;
        discovery.stopScan();
    }

    /** One search per interruption. A late callback cannot reopen a session after Leave. */
    private final class Recovery implements Runnable {
        final Discovery.Room target = joinedRoom;
        final long started = android.os.SystemClock.elapsedRealtime();
        final String originalIp = lastIp;
        final int originalPort = lastPort;
        final Link.Dialer originalDialer = lastDialer;
        String directIp, triedHost;
        long nextDirect, nextBluetooth, nextScan, nextFallback;
        int attempts;
        boolean fetching, joiningDirect;

        void start() {
            if (target != null) {
                target.lan = null; // refresh the addresses, keep the private Direct details
                discovery.startScan(true);
            }
            wake();
        }

        void wake() {
            if (recovery != this || guest != null) return;
            main.removeCallbacks(this);
            main.post(this);
        }

        void failed() {
            if (recovery != this) return;
            waitCode = -1;
            long elapsed = android.os.SystemClock.elapsedRealtime() - started;
            main.removeCallbacks(this);
            main.postDelayed(this, directIp != null ? 0 : elapsed < 15000 ? 600 : elapsed < 60000 ? 1800 : 5000);
        }

        @Override public void run() {
            if (recovery != this || guest != null || role != JOINING) return;
            long now = android.os.SystemClock.elapsedRealtime();
            // Stop searching after about 4 minutes. Endless scans and Bluetooth calls drain the battery.
            if (now - started > 240000) {
                failJoin("Lost " + room + ". Ask them to start the " + NAME + " again.");
                return;
            }
            attempts++;
            Diag.log("reconnect", "attempt=" + attempts + " elapsed ms=" + (now - started));
            if (remoteInvite != null && remoteInvite.expired()) {
                failJoin("The remote Huddle ended. Ask for a new invite.");
                return;
            }
            if (target == null || onlyBluetooth || testNoWifi) {
                dial(originalIp, originalPort, originalDialer);
                return;
            }
            if (nextScan == 0) nextScan = now + 15000;
            else if (now >= nextScan) {
                discovery.scanWifi();
                nextScan = now + 20000;
            }
            // Retry a lost Wi-Fi address once first. Start Direct alongside a long internet retry.
            boolean wasBluetooth = "Bluetooth".equals(originalIp);
            boolean retryInternet = "Internet".equals(originalIp) && originalDialer != null;
            boolean canDirect = discovery.wifiOn() && discovery.directAllowed();
            if ((attempts > 1 || originalIp == null || wasBluetooth || retryInternet) && !joiningDirect && directIp == null
                    && target.pass != null && canDirect && now >= nextDirect) {
                joiningDirect = true;
                nextDirect = now + 14000;
                String group = target.ssid;
                discovery.connectDirect(target, (ip, ok) -> {
                    if (recovery != this) return;
                    joiningDirect = false;
                    if (ok) directIp = ip;
                    else failedGroup = group;
                    wake();
                });
            }
            if (!fetching && target.dev != null && discovery.bluetoothOn() && now >= nextBluetooth
                    && (target.psm == 0 || nextFallback > 0 || canDirect && target.pass == null)) {
                fetching = true;
                nextBluetooth = now + 20000;
                discovery.refreshBluetooth(target, () -> guestCands, () -> {
                    if (recovery != this) return;
                    fetching = false;
                    wake();
                });
            }
            // The address that won the last Wi-Fi race can differ from the discovery listing.
            // Keep it while discovery refreshes target.lan, even if that list stays empty.
            boolean retryLocal = originalDialer == null && originalIp != null && !onlyDirect;
            boolean fresh = !onlyDirect && target.host != null && !target.host.equals(triedHost);
            if (directIp != null && !fresh) {
                String ip = directIp;
                directIp = null;
                dial(ip, target.port, null);
                return;
            }
            if (!fresh && retryInternet && attempts == 1) {
                dial(originalIp, originalPort, originalDialer);
                return;
            }
            boolean waitingWifi = joiningDirect || (fetching && canDirect && target.pass == null);
            if (!onlyDirect && !waitingWifi && !fresh && !(retryLocal && attempts == 1)
                    && target.dev != null && target.psm > 0 && discovery.bluetoothOn() && now >= nextFallback) {
                nextFallback = now + (wasBluetooth ? 3000 : 15000);
                dial("Bluetooth", target.psm, BtLink.to(app, target.dev, target.psm));
                return;
            }
            List<String> ips = new ArrayList<>();
            if (target.host != null) ips.add(target.host);
            if (retryLocal && !ips.contains(originalIp)) ips.add(originalIp);
            if (target.lan != null) for (String ip : target.lan)
                if (!ips.contains(ip) && !discovery.directOwner(ip)) ips.add(ip);
            ips.removeAll(BleLink.localAddresses());
            if (!ips.isEmpty() && !onlyDirect) {
                String ip = attempts == 1 && ips.contains(originalIp) ? originalIp
                        : ips.get(fresh ? 0 : (attempts - 1) % ips.size());
                if (ip.equals(target.host)) triedHost = ip;
                dial(ip, ip.equals(originalIp) ? originalPort : target.port, null);
            } else if (waitingWifi) {
                // The radio callback or a fresh Wi-Fi listing wakes this search.
                return;
            } else if (retryInternet || discovery.directOwner(originalIp)) {
                dial(originalIp, originalPort, originalDialer);
            } else failed();
        }

        private void dial(String ip, int port, Link.Dialer dialer) {
            connectTimeoutMs = dialer == null ? 1400 : 5000;
            connect(ip, port, dialer, this::failed);
        }
    }

    boolean canTalk() {
        return role == HOSTING && host != null && host.canTalk()
                || role == JOINED && guest != null && guest.canTalk();
    }

    void holdToTalk() {
        if (!canTalk()) return;
        if (role == HOSTING) talk.hold(host::talk, host::talkEnd);
        else talk.hold(guest::talk, guest::talkEnd);
    }

    /** Ends hosting or leaves the session. */
    public void leave() {
        player.setHuddleTrim(1f);
        volume = null;
        if (role == IDLE) store.clear();
        talk.reset(null);
        if (reconnecting()) reportFailure = true;
        if (role == HOSTING) {
            main.removeCallbacks(hostTick);
            player.removeListener(this);
            player.setRemote(null);
            waitingSong = null;
            warming = startAt = 0;
            clearRoomTime();
            hostKey = hostNextKey = null;
            player.setExact(false);
            discovery.setUdp(null, null, null);
            if (hostUdp != null) { hostUdp.close(); hostUdp = null; }
            internetSecret = null;
            if (host.hadFailure()) reportFailure = true;
            host.close();
            hostRetry = false;
            for (RemoteInvite invite : invites) invite.close();
            invites.clear();
            host = null;
            hotspot.close();
            reversePeer = null;
            discovery.stopAdvertise();
            recent.clear();
            history = null;
            saved.clear();
            unsaved.clear();
            sharers.clear();
            upNext.clear();
            lookup++;
            offers.incrementAndGet();
            served.clear();
        } else {
            GuestCore g = guest;
            guest = null;
            if (g != null) g.leave();
            endGuest();
        }
        clearFailure();
        role = IDLE;
        player.savePosition();
        lastMessage = "";
        HuddleService.stop(app);
        fire();
    }

    private void endGuest() {
        if (role == JOINING && joinedRoom != null && session == null) discovery.keepNearby();
        if (remoteInvite != null) remoteInvite.close();
        remoteInvite = null;
        verifyPosition = reverseActive = lanUpgrade = false;
        clearFailure();
        offeredSong = null;
        queuedOffers.clear();
        pendingOffers.clear();
        hotspot.close();
        step = Step.NONE;
        directUpgrade = false;
        upgradeAttempt++;
        finishRecovery();
        pendingFail = null;
        session = null;
        waitCode = -1;
        if (joinedRoom != null) {
            joinedRoom.ssid = joinedRoom.pass = null;
            joinedRoom.lan = null;
            joinedRoom.udpSecret = null;
        }
        joinedRoom = null;
        lookup++;
        recent.clear();
        history = null;
        saved.clear();
        unsaved.clear();
        sharers.clear();
        ready.clear();
        loading.clear();
        speeds.clear();
        routes = new TransferHealth.Routes();
        timing = new TransferHealth.Timing();
        internetUpgrade = false;
        recoveringSong = null;
        selfWarm = 0;
        needStart = false;
        chainKey = "";
        endRace();
        wifiAttempt++;
        joinAttempt++;
        BtLink.unboost();
        if (guestUdp != null) { guestUdp.close(); guestUdp = null; }
        main.removeCallbacks(guestTick);
        player.setRemote(null);
        player.syncSpeed(1f);
        player.setExact(false);
        speed = 1f;
        discovery.disconnectDirect();
        requestedDetails = null;
        want = wantNext = laterNext = null;
        readySent = null;
        guestWarming = scheduledAt = 0;
        haveState = false;
        names = new ArrayList<>();
        selfIndex = 0;
        progress = -1;
    }

    /** Phones waiting for the host to let them in. */
    public List<HostCore.Member> requests() {
        return role == HOSTING ? new ArrayList<>(host.waiting) : new ArrayList<>();
    }

    /** Lets a phone in; it is remembered and joins without asking next time. */
    public void allow(HostCore.Member m) {
        HostCore active = host;
        if (role != HOSTING || active.hidden() || !active.waiting.contains(m)) return;
        if (m.conn.link.invited()) { work.execute(() -> active.allow(m)); return; }
        java.util.Set<String> t = new HashSet<>(trusted());
        t.add(m.id);
        prefs.edit().putStringSet("trusted", t).apply();
        work.execute(() -> active.allow(m));
    }

    public void deny(HostCore.Member m) {
        HostCore active = host;
        if (active != null) work.execute(() -> active.deny(m));
    }

    public boolean hidden() { return host != null && host.hidden(); }

    public void setHidden(boolean hide) {
        if (role != HOSTING || host.hidden() == hide) return;
        host.setHidden(hide);
        discovery.setHidden(hide);
        if (hide) HuddleService.clearAsk(app);
        fire();
    }

    public boolean askFirst() { return prefs.getBoolean("ask_first", false); }

    public void setAskFirst(boolean on) { prefs.edit().putBoolean("ask_first", on).apply(); fire(); }

    /** Every permission the app needs, missing ones only. Ask them all on first open. */
    /** Permissions Huddle needs to find phones that are not on this Wi-Fi. Empty when all are granted. */
    static String[] findPermissions(android.app.Activity a) {
        ArrayList<String> out = new ArrayList<>();
        for (String p : BleLink.permissions())
            if (a.checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) out.add(p);
        if (a.checkSelfPermission(Discovery.directPermission()) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            out.addAll(Arrays.asList(Discovery.directPermissions()));
        return out.toArray(new String[0]);
    }

    /**
     * Everything Huddle asks for in one go: the find permissions and, on Android 13+, notifications
     * (join requests and the Huddle notification). Music access and the microphone are asked where
     * they are used.
     */
    static String[] missingPermissions(android.app.Activity a) {
        ArrayList<String> out = new ArrayList<>(Arrays.asList(findPermissions(a)));
        String note = "android.permission.POST_NOTIFICATIONS";
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(note) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            out.add(note);
        return out.toArray(new String[0]);
    }

    /** Asks once, when a Huddle starts, not to limit the app's battery use, so a session is not cut when the screen is off. */
    static boolean askBatteryOnce(android.app.Activity a) {
        android.os.PowerManager pm = a.getSystemService(android.os.PowerManager.class);
        if (pm == null || pm.isIgnoringBatteryOptimizations(a.getPackageName())) return false;
        SharedPreferences p = a.getSharedPreferences("huddle", Context.MODE_PRIVATE);
        if (p.getBoolean("asked_battery", false)) return false;
        p.edit().putBoolean("asked_battery", true).apply();
        try {
            a.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + a.getPackageName())));
            return true;
        } catch (Exception ignored) { return false; }
    }

    private java.util.Set<String> trusted() { return prefs.getStringSet("trusted", new HashSet<>()); }

    /** While joining: the 4-digit code the host also sees, or -1. */
    public int waitCode() { return waitCode; }

    /** Removes a guest (host only). */
    public void remove(Person p) {
        HostCore active = host;
        if (active != null && p.member != null) work.execute(() -> active.kick(p.member));
    }

    /** True if the current song came from another phone and is not saved here yet. */
    public boolean canSaveCurrent() {
        Song s = player.getCurrent();
        return s != null && s.isExternal() && !saved.contains(s.path);
    }

    private final HashSet<String> saved = new HashSet<>();
    private final HashMap<String, Song> unsaved = new HashMap<>();
    private final ExecutorService saves = Executors.newSingleThreadExecutor();

    HuddleHistory history() { return canControl() ? history : null; }

    // A playlist choice also saves music that was only in the listening cache.
    void savePlaylist() {
        if (history == null || history.selection() == null) return;
        for (Song song : new ArrayList<>(unsaved.values())) keep(song, true);
        fire();
    }

    private void groupChanged(RoomGroup group) {
        if (group == null) return;
        if (history == null) history = new HuddleHistory(PlaylistStore.get(app), group);
        else history.update(group);
    }

    public boolean autoSave() { return prefs.getBoolean("save_music", true); }

    public void setAutoSave(boolean enabled) {
        prefs.edit().putBoolean("save_music", enabled).apply();
        if (enabled) keep(sessionSong(), true);
    }

    public void saveCurrent() { keep(sessionSong(), false); }

    /** Only keep songs selected for playback. A prefetched next song can still change. */
    private void keep(Song song, boolean automatic) {
        if (song == null) return;
        // Changing the save setting must not mark an unfinished host transfer as sent.
        if (role == HOSTING && !recent.containsValue(song)) return;
        HuddleHistory book = history;
        if (book != null) {
            book.reserve(song.path);
            if (!song.isExternal()) { book.saved(song.path, song.id); return; }
        }
        if (!song.isExternal() || saved.contains(song.path)) return;
        if (automatic && !autoSave() && (book == null || book.selection() == null)) {
            if (book != null) unsaved.put(song.path, song);
            return;
        }
        unsaved.remove(song.path);
        File src = new File(song.path);
        if (!cache.equals(src.getParentFile()) || !saved.add(song.path)) return;
        long size = src.length();
        Sharer sender = sharers.get(song);
        for (Song local : Library.get().songs()) {
            if (local.size == size && local.title.equals(song.title) && local.artist.equals(song.artist)
                    && new File(local.path).isFile()) {
                rememberOriginal(local.id, size, sender);
                if (book != null) book.saved(song.path, local.id);
                return;
            }
        }
        String name = book == null ? sharedBy(song) : book.name();
        String tag = book == null ? senderTag(song) : book.key();
        saves.execute(() -> {
            String directory = book == null ? SaveSong.directory(app, name, tag)
                    : SaveSong.groupDirectory(app, name, tag);
            long id = SaveSong.save(app, src, song.title, song.artist, directory);
            boolean ok = id >= 0;
            if (ok) {
                rememberOriginal(id, size, sender);
                Lyrics.keepReceived(app, song);
            }
            main.post(() -> {
                if (ok) {
                    String path = SaveSong.folder(directory);
                    if (book == null) dev.player.library.MusicFolders.includeReceived(app, path);
                    else {
                        dev.player.library.MusicFolders.includePath(app, SaveSong.folder("Music/Huddles"));
                        book.saved(song.path, id);
                    }
                    Library.get().reload(app, () -> {
                        if (canControl()) loadIndex();
                    });
                    Log.i(TAG, "received song available in Music");
                    if (!automatic) lastMessage = "Saved to " + directory;
                } else {
                    if (book == history) saved.remove(song.path);
                    lastMessage = "Could not save " + song.title + " to " + directory;
                }
                fire();
            });
        });
    }

    /** Plays the current song for everyone (guest) — the host gets the file and plays it next. */
    public void shareCurrent() {
        Song s = player.getCurrent();
        if (s != null && role == JOINED && !s.isExternal()) offer(s);
    }

    // ---- Host ----

    // Capture the receipt on the connection thread. The next selection can clear
    // readyKey before the main thread processes this event. A disconnect alone
    // never counts as delivery, even when there are no remaining listeners.
    private Song deliveredSong(HostCore session, String key) {
        if (session == null || key == null || !session.allReady(key)) return null;
        for (HostCore.Member member : session.members)
            if (key.equals(member.readyKey)) return served.get(key);
        return null;
    }

    private final java.util.concurrent.atomic.AtomicInteger offers = new java.util.concurrent.atomic.AtomicInteger();
    private final HostCore.Events hostEvents = new HostCore.Events() {
        @Override public void onVoice(HostCore source, int speaker, String name, short[] pcm, boolean ends) {
            talk.receive(source, speaker, name, pcm, ends);
        }

        @Override public void onVoiceEnd(HostCore source, int speaker) { talk.end(source, speaker); }

        @Override public void onVolumesChanged(HostCore source) {
            main.post(() -> {
                if (host == source && role == HOSTING) volume.receive(source.volumes.view());
            });
        }

        @Override public void onMembersChanged() {
            HostCore session = host;
            String key = hostKey;
            Song delivered = deliveredSong(session, key);
            main.post(() -> {
                if (session == null || session != host) return;
                if (!canTalk()) talk.reset(session);
                hotspot.membersChanged(session);
                discovery.membersChanged(session);
                if (reversePeer != null) {
                    if (!session.members.contains(reversePeer) || reverseConnected && reversePeer.canImprove()) endReverse();
                    else if (reversePeer.hotspot && !reversePeer.conn.link.internet()) reverseConnected = true;
                }
                player.refreshNext();
                groupChanged(session.group());
                if (delivered != null && !recent.containsKey(key)) {
                    remember(key, delivered);
                    keep(delivered, true);
                }
                checkStart();
                fire();
            });
        }

        @Override public void onInternetRequest(HostCore.Member member, Msg request) {
            main.post(() -> {
                Udp u = hostUdp;
                if (u == null || host == null || !host.members.contains(member) || !member.slow) return;
                member.offerInternet(String.join(",", hostCands), internetSecret, request.integer("attempt"));
                connections.execute(() -> {
                    try { u.punch(addresses(Arrays.asList(request.str("addresses").split(",", 9))), 1800); }
                    catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                });
            });
        }

        @Override public void onRoutes(HostCore.Member m, int attempt) {
            main.post(() -> {
                if (host == null || !host.members.contains(m) || !m.canImprove()) return;
                discovery.needDirect("route request");
                HostCore session = host;
                discovery.whenDirectReady(m, () -> {
                    if (host == session && session.members.contains(m) && m.canImprove())
                        session.offerRoutes(m, String.join(",", BleLink.localAddresses()), attempt);
                });
            });
        }

        @Override public void onReverseDirect(HostCore.Member m, Msg offer) {
            main.post(() -> {
                HostCore session = host;
                if (session == null || !session.members.contains(m) || !m.canImprove()) return;
                int attempt = offer.integer("attempt");
                if (session.members.size() != 1 || reversePeer != null || hotspot.active() || hotspot.joining()
                        || !validGroup(offer) || onlyBluetooth || testNoWifi) {
                    m.reverseAddress(null, 0, attempt);
                    return;
                }
                reversePeer = m;
                reverseConnected = false;
                Discovery.Room r = new Discovery.Room(session.roomId);
                r.ssid = offer.str("ssid");
                r.pass = offer.str("password");
                r.freq = offer.integer("freq");
                discovery.joinReverse(r, (ip, ok) -> {
                    if (host != session || reversePeer != m) return;
                    if (!ok || session.members.size() != 1 || !m.canImprove()) {
                        endReverse();
                        m.reverseAddress(null, 0, attempt);
                    } else m.reverseAddress(ip, session.port(), attempt);
                });
                main.postDelayed(() -> {
                    if (host == session && reversePeer == m && !reverseConnected) endReverse();
                }, Discovery.DIRECT_MS + 6500);
            });
        }

        @Override public void onGuestHotspot(HostCore.Member m, Msg offer) {
            main.post(() -> {
                HostCore session = host;
                if (session == null || !session.members.contains(m)) return;
                if (!m.slow || session.members.size() != 1 || hotspot.active() || hotspot.joining()
                        || discovery.locationOff() || !discovery.nearbyAllowed()) {
                    m.offerHotspot(null, null, 0, false);
                    return;
                }
                discovery.prepareHotspot(() -> {
                    if (host == session) hotspot.joinGuest(session, m, offer);
                });
            });
        }

        @Override public void onHotspotRequest(HostCore.Member m, boolean preferDirect) {
            main.post(() -> {
                if (host == null || !host.members.contains(m)) return;
                HostCore session = host;
                if (discovery.locationOff() || !discovery.nearbyAllowed()) {
                    m.offerHotspot(null, null, 0, false);
                    return;
                }
                if (preferDirect && discovery.wifiOn()) {
                    discovery.needDirect("Direct request");
                    if (session.offerDirect(m)) return;
                }
                // A Direct retry must never replace a working internet route with a hotspot.
                if (!m.slow) { m.offerHotspot(null, null, 0, false); return; }
                Runnable offer = () -> {
                    if (host == session) hotspot.offer(session, m);
                };
                // Starting a hotspot can disconnect listeners who already use the host's Wi-Fi.
                if (!hotspot.active() && session.members.stream().anyMatch(other -> other != m && !other.slow)) {
                    m.offerHotspot(null, null, 0, false);
                    return;
                }
                if (!discovery.wifiOn() || hotspot.active()) offer.run();
                else discovery.prepareHotspot(offer);
            });
        }

        @Override public void onJoinRequest(HostCore.Member m) {
            main.post(() -> {
                HostCore active = host;
                if (role != HOSTING || active.hidden() || !active.waiting.contains(m)) return;
                if (!m.conn.link.invited() && (!askFirst() || trusted().contains(m.id))) { work.execute(() -> active.allow(m)); return; }
                HuddleService.ask(app, m.name);
                fire();
            });
        }

        @Override public void onCommand(HostCore.Member m, String cmd, int arg) {
            main.post(() -> {
                if (role != HOSTING) return;
                player.forListener(() -> {
                    switch (cmd) {
                        case "play": player.resume(); break;
                        case "pause": player.pause(); break;
                        case "next": player.next(); break;
                        case "prev": player.prev(); break;
                        case "seek": player.seekTo(arg); break;
                    }
                });
            });
        }

        @Override public void onOffer(HostCore.Member m, TrackInfo t) {
            HostCore session = host;
            if (session == null) return;
            int selection = offers.incrementAndGet();
            java.util.function.BooleanSupplier skipped = () -> offers.get() != selection || host != session;
            session.cancelSuperseded();
            main.post(() -> {
                if (host == session && offers.get() == selection) {
                    upNext.clear();
                    clearFailure();
                    if (!served.containsKey(t.key)) {
                        lastMessage = "Getting " + t.title + " from " + m.name + "…";
                        fire();
                    }
                }
            });
            transfers.execute(() -> {
                if (skipped.getAsBoolean()) return;
                SongIndex index = libraryByKey;
                Song local = index == null ? null : index.find(t);
                Song known = local != null ? local : served.get(t.key);
                if (known != null) Log.i(TAG, "host reused song without transfer");
                File f = cacheFile(t, "opus");
                boolean cached = known != null || OpusFile.hasHeader(f);
                boolean ok = cached || session.fetchFrom(m, t.key, m.slow ? OpusFile.COMPACT : OpusFile.NORMAL, f, null, skipped);
                if (!cached && ok) {
                    Log.i(TAG, "guest upload received as Opus, " + f.length() + " bytes");
                    if (!t.extras && t.hasLrc) session.fetchFrom(m, t.key, "lrc", cacheFile(t, "lrc"), null, skipped);
                }
                Song received = !ok ? null : known != null ? known : external(t, f);
                if (ok && !skipped.getAsBoolean())
                    extras.fill(t, received, (what, dest) -> session.fetchFrom(m, t.key, what, dest, null, skipped));
                main.post(() -> {
                    if (role != HOSTING || session != host || selection != offers.get()) return;
                    if (!session.members.contains(m)) {
                        lastMessage = "Could not get " + t.title + ". " + m.name + " disconnected.";
                        fire();
                        return;
                    }
                    if (!ok) {
                        m.conn.send(new dev.player.huddle.core.Msg("offerFailed").put("key", t.key));
                        transferFailed(t.title, () -> {
                            if (session == host && session.members.contains(m)) onOffer(m, t);
                            else lastMessage = m.name + " left the Huddle.";
                        });
                        return;
                    }
                    clearFailure();
                    Song s = received;
                    served.put(t.key, s);
                    sharers.put(s, new Sharer(m.name, SharedSender.tag(m.id), t.key));
                    if (player.getCurrent() == null)
                        player.forListener(() -> player.play(java.util.Collections.singletonList(s), 0));
                    else {
                        player.playNext(s);
                        player.playAt(player.getIndex() + 1);
                    }
                    lastMessage = "";
                    fire();
                });
            });
        }

        // Queued songs never replace the current song. Fetch them one by one, in the order they came.
        @Override public void onQueueOffer(HostCore.Member m, TrackInfo t) {
            HostCore session = host;
            if (session == null) return;
            java.util.function.BooleanSupplier gone = () -> host != session || !session.members.contains(m);
            queueFetch.execute(() -> {
                if (gone.getAsBoolean()) return;
                SongIndex index = libraryByKey;
                Song local = index == null ? null : index.find(t);
                Song known = local != null ? local : served.get(t.key);
                File f = cacheFile(t, "opus");
                boolean cached = known != null || OpusFile.hasHeader(f);
                boolean ok = cached || session.fetchFrom(m, t.key, m.slow ? OpusFile.COMPACT : OpusFile.NORMAL, f, null, gone);
                if (!cached && ok && !t.extras && t.hasLrc) session.fetchFrom(m, t.key, "lrc", cacheFile(t, "lrc"), null, gone);
                Song received = !ok ? null : known != null ? known : external(t, f);
                if (ok && !gone.getAsBoolean())
                    extras.fill(t, received, (what, dest) -> session.fetchFrom(m, t.key, what, dest, null, gone));
                main.post(() -> {
                    if (role != HOSTING || session != host) return;
                    if (!ok) {
                        if (!gone.getAsBoolean()) {
                            lastMessage = "Could not get " + t.title + " from " + m.name + ".";
                            fire();
                        }
                        return;
                    }
                    Song s = received;
                    served.put(t.key, s);
                    sharers.put(s, new Sharer(m.name, SharedSender.tag(m.id), t.key));
                    player.forListener(() -> addUpNext(s));
                    fire();
                });
            });
        }
    };

    /** Host: puts a song after the current one and after songs added the same way. */
    private void addUpNext(Song s) {
        if (player.getCurrent() == null) {
            player.play(new ArrayList<>(java.util.Collections.singletonList(s)), 0);
            return;
        }
        List<Song> q = player.getQueue();
        int spot = player.getIndex() + 1;
        while (spot < q.size() && upNext.contains(q.get(spot))) spot++;
        player.playNext(s);
        player.moveQueueItem(player.getIndex() + 1, spot);
        upNext.add(s);
    }

    /**
     * Plays several songs for everyone, one after another. With now, the first song
     * starts at once. Otherwise all of them wait after the current song.
     */
    public void playMany(List<Song> songs, boolean now) {
        if (songs.isEmpty() || !canControl()) return;
        if (role == HOSTING) {
            if (now || player.getCurrent() == null) player.play(new ArrayList<>(songs), 0);
            else for (Song s : songs) addUpNext(s);
        } else {
            boolean first = now;
            for (Song s : songs) {
                if (s.isExternal() && !recent.containsValue(s)) continue;
                if (first) offer(s);
                else queueOffer(s);
                first = false;
            }
        }
    }

    // Delay the offer itself so the host's upload timeout starts only when we can send.
    private final ArrayList<Runnable> pendingOffers = new ArrayList<>();

    private void sendOffer(GuestCore g, TrackInfo t, Song s, boolean queued) {
        Runnable send = () -> {
            if (g != guest || !(queued ? queuedOffers.contains(s) : offeredSong == s)) return;
            g.offer(t, (Files.StreamingSource) (key, what, stream) ->
                    shareFile(s, what, stream, () -> offeredSong != s && !queuedOffers.contains(s)), queued);
        };
        if (g.slow() && !triedFastLink && !findingWifi()) fasterWifi();
        if (g.slow() && findingWifi()) pendingOffers.add(send);
        else send.run();
    }

    private void queueOffer(Song s) {
        TrackInfo t = info(s);
        GuestCore g = guest;
        if (t == null || g == null) return;
        queuedOffers.add(s);
        ready.put(t.key, s);
        sendOffer(g, t, s, true);
    }

    private final Runnable hostTick = new Runnable() {
        private int lastCount;
        @Override public void run() {
            if (role != HOSTING) return;
            volume.check();
            host.expireMissing(System.nanoTime());
            updates.tick(host, null);
            int count = connectedCount();
            if (count != lastCount) { lastCount = count; fire(); }
            checkStart();
            sendHostState();
            main.postDelayed(this, HOST_STATE_MS);
        }
    };

    private Song waitingSong;
    private long retryPrimeAt, startAt;
    private int startPosition;
    private static final long LEAD_NS = 500_000_000L;

    // A gapless transition is safe only when every listener has the next file.
    @Override public boolean waitForHost() { return role == JOINED || reconnecting(); }

    @Override public boolean canChain() {
        if (role == JOINED) return wantNext != null && chainKey.equals(wantNext.key);
        return role != HOSTING || host == null || host.canChain();
    }

    // A slow or failed download never authorizes a solo start.
    @Override public boolean deferStart() {
        if (role != HOSTING || hostKey == null || !host.hasListeners()) return false;
        waitingSong = player.getCurrent();
        nextWaitLog = nowMs() + 4000;          // a normal start is faster than this
        main.post(this::checkStart);
        return true;
    }

    private long warming, guestWarming;
    private boolean acknowledged;

    private boolean schedule(int position) {
        startPosition = position;
        startAt = 0;
        clearRoomTime();
        long request = warming = System.nanoTime();
        // Keep the guest playing if this phone cannot reopen the song for a jump.
        if (!player.syncStartAt(position, Long.MAX_VALUE)) {
            warming = 0;
            sendHostState();
            return false;
        }
        host.prime(hostKey, position, request);
        // A network change can reset a listener's clock just before the first request.
        retryPrimeAt = request + 400_000_000L;
        releaseWhenReady(request);
        return true;
    }

    // The first frame is already decoded. Cover the measured audio queue,
    // one network round trip and a small margin for the Android scheduler.
    private int startLeadMs(long roundTripNs) {
        int queued = player.speakerLeadMs();
        int travel = (int) Math.min(500, roundTripNs / 1_000_000L);
        int lead = queued > 0 ? Math.max(120, queued + 80) : 400;
        return Math.min(2000, lead + travel + Math.abs(latency.extraMs()));
    }

    private void releaseWhenReady(long request) {
        if (warming != request || host == null) return;
        boolean ready = player.speakerReady() && host.allReady(hostKey);
        int lead = 0;
        for (HostCore.Member m : host.members) {
            if (m.interrupted()) continue;
            if (!hostKey.equals(m.readyKey) || m.primed != request) ready = false;
            else lead = Math.max(lead, m.leadMs);
        }
        if (!ready) {
            long now = System.nanoTime();
            if (now >= retryPrimeAt) {
                retryPrimeAt = now + 1_500_000_000L;
                host.prime(hostKey, startPosition, request);
            }
            main.postDelayed(() -> releaseWhenReady(request), now - request < 1_000_000_000L ? 16 : 50);
            return;
        }
        lead = Math.max(lead, startLeadMs(0));
        warming = 0;
        skipped = 0;
        startAt = System.nanoTime() + lead * 1_000_000L;
        player.startPrepared(startAt - latency.extraMs() * 1_000_000L);
        sendHostState();
        main.postDelayed(this::sendHostState, lead + 400);
        main.postDelayed(this::sendHostState, lead + 750);
        Diag.log("sync", "group ready " + ready + ", lead " + lead + " ms after " + (System.nanoTime() - request) / 1_000_000 + " ms");
    }

    private long nextWaitLog;
    private void logWait(String what) {
        long now = nowMs();
        if (now < nextWaitLog) return;
        nextWaitLog = now + 5000;
        Diag.log("sync", "start waits for " + what + host.members.stream().map(m -> " [" + m.status
                + (hostKey != null && hostKey.equals(m.readyKey) ? ", has song" : ", no song") + "]")
                .collect(java.util.stream.Collectors.joining()));
    }

    private void checkStart() {
        if (waitingSong == null || role != HOSTING || !player.isPlaying()
                || waitingSong != player.getCurrent()) return;
        if (!host.allReady(hostKey)) { logWait("listeners"); return; }
        if (schedule(player.getPosition())) waitingSong = null;
        else logWait("this phone's speaker");
        fire();
    }

    private void announceTrack() {
        clearFailure();
        waitingSong = null;
        warming = startAt = 0;
        clearRoomTime();
        if (host == null) return;
        Song cur = player.getCurrent();
        TrackInfo t = toSend(cur);
        hostKey = t == null ? null : t.key;
        host.setTrack(t == null ? null : t.fromPerson(sharedBy(cur), senderTag(cur)));
        announceNext();
        main.post(this::sendHostState);
    }

    private void announceNext() {
        List<Song> q = player.getQueue();
        int i = player.getIndex() + 1;
        Song n = i > 0 && i < q.size() ? q.get(i) : null;
        TrackInfo t = toSend(n);
        String k = t == null ? null : t.key;
        if (k != null && k.equals(hostNextKey)) return;
        hostNextKey = k;
        host.setNext(t);
        player.refreshNext();
    }

    // Requests for the same output share one conversion. A prefetch of a
    // different song must never hold up the listener's current selection.
    private final java.util.concurrent.ConcurrentHashMap<File, java.util.concurrent.FutureTask<Boolean>> conversions =
            new java.util.concurrent.ConcurrentHashMap<>();
    private TrackInfo laterNext;

    /** Announce the original identity for matching, without opening a transfer. */
    private TrackInfo toSend(Song s) {
        TrackInfo t = info(s);
        if (t != null) served.put(t.key, s);
        return t;
    }

    /** Called on the file link's worker, never on the playback or control thread. */
    private File shareFile(Song s, String what, Files.Stream stream, java.util.function.BooleanSupplier cancelled) {
        if ("lrc".equals(what)) return Lyrics.forSharing(app, s);
        if (!OpusFile.audio(what)) return extras.serve(s, what);
        File src = new File(s.path);
        if (OpusFile.hasHeader(src)) return src;
        int rate = OpusFile.COMPACT.equals(what) ? 96_000 : 128_000;
        // The cache name comes only from local metadata, never a peer's path.
        String id = TrackInfo.keyFor(src.length(), s.duration, s.title, s.artist);
        File dest = new File(cache, id + "-tags2-" + rate + ".opus");
        if (cancelled.getAsBoolean()) return null;
        if (OpusFile.hasHeader(dest)) return dest;
        var task = new java.util.concurrent.FutureTask<Boolean>(() -> {
            if (OpusFile.hasHeader(dest)) return true;
            long estimate = s.duration * (long) rate / 8000;
            long start = System.nanoTime();
            boolean ok = Transcode.toOpus(src, dest, rate, cancelled, stream == null ? null :
                    part -> stream.start(part, estimate, cancelled), s, extras) && OpusFile.hasHeader(dest);
            Diag.log("opus", (ok ? "ready" : cancelled.getAsBoolean() ? "cancelled" : "failed")
                    + " prepare ms=" + (System.nanoTime() - start) / 1_000_000 + " rate=" + rate
                    + " bytes=" + dest.length());
            if (!ok) return false;
            trimCache();
            return true;
        });
        var active = conversions.putIfAbsent(dest, task);
        if (active == null) {
            try { task.run(); } finally { conversions.remove(dest, task); }
            active = task;
        }
        try {
            if (active.get()) return cancelled.getAsBoolean() ? null : dest;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.util.concurrent.ExecutionException failure) {
            Log.w(TAG, "Opus conversion failed", failure.getCause());
        }
        main.post(() -> {
            if (role == IDLE || cancelled.getAsBoolean()) return;
            lastMessage = "Could not share " + s.title + ".";
            if (role == HOSTING && waitingSong == s) skipUnshared(s);
            fire();
        });
        return null;
    }

    private int skipped;             // songs in a row that this phone could not share

    /** Nobody can start this song, so the room must not wait for it. */
    private void skipUnshared(Song s) {
        int next = player.getIndex() + 1;
        List<Song> q = player.getQueue();
        if (skipped >= 5 || next >= q.size()) { player.pause(); return; }
        skipped++;
        lastMessage = "Could not share " + s.title + ". Playing the next song.";
        Diag.log("sync", "skip a song that cannot be shared");
        player.playAt(next);
    }

    private void sendHostState() {
        if (host == null || warming != 0) return;
        long now = System.nanoTime();
        if (startAt != 0 && startAt + 300_000_000L > now && player.isPlaying()) {
            host.sendState(hostKey, true, startPosition * 1000L, startAt);
            roomTime.set(hostKey, startPosition * 1000L, startAt);
            return;
        }
        long pos = mediaPosUs(now) - latency.extraMs() * 1000L;
        String key = hostKey == null ? "" : hostKey;
        boolean on = waitingSong == null && player.isPlaying();
        if (!on || !host.hasListeners()) roomTime.clear();
        else if (catching != 0 || now < caughtUpAt) pos = roomTime.positionUs(now);
        else {
            pos = roomTime.share(key, pos, now);
            if (roomTime.mustCatchUp(now)) catchUp(now);
            else if (roomTime.slipped()) main.postDelayed(this::sendHostState, 250);
        }
        host.sendState(key, on, pos, now);
    }

    // The room's time, kept while only this phone's speaker slips.
    private final HostTime roomTime = new HostTime();
    private long catching, caughtUpAt;

    private void clearRoomTime() {
        roomTime.clear();
        catching = caughtUpAt = 0;
    }

    /** Moves only the host's own music back to the room's time. Listeners play on. */
    private void catchUp(long now) {
        int pos = (int) (roomTime.positionUs(now) / 1000) + latency.extraMs() + WARM_MS;
        if (pos < 0 || pos > player.getDuration() - 1000) return;
        long slip = mediaPosUs(now) / 1000 - latency.extraMs() - roomTime.positionUs(now) / 1000;
        roomTime.catchingUp(now);
        if (!player.syncStartAt(pos, Long.MAX_VALUE)) return;
        catching = now;
        Diag.log("sync", "host slipped " + slip + " ms, catching up alone");
        main.post(new Runnable() {
            @Override public void run() {
                if (catching != now || role != HOSTING) return;
                long t = System.nanoTime();
                if (!player.speakerReady() && t - now < 800_000_000L) { main.postDelayed(this, 16); return; }
                catching = 0;
                long when = roomTime.timeAt((pos - latency.extraMs()) * 1000L);
                if (when - t < 40_000_000L) {          // too slow: start now, and let the room follow
                    when = t + 100_000_000L;
                    roomTime.clear();
                }
                player.startPrepared(when);
                caughtUpAt = roomTime.known(hostKey) ? when + 500_000_000L : 0;
            }
        });
    }

    @Override public void onTrackChanged(Song song, int direction) { if (role == HOSTING) announceTrack(); }

    @Override public void onPlayStateChanged(boolean playing) {
        if (!playing) {
            // A paused catch-up still waits for its start time. Open the song again without one.
            if (catching != 0) player.syncSeek((int) (roomTime.positionUs(System.nanoTime()) / 1000) + latency.extraMs());
            waitingSong = null;
            warming = startAt = 0;
            clearRoomTime();
        }
        if (role == HOSTING) main.postDelayed(this::sendHostState, playing ? 150 : 0);
    }

    @Override public void onSeeked(int ms) {
        if (role != HOSTING) return;
        startAt = 0;
        clearRoomTime();
        sendHostState();
    }

    @Override public void onQueueChanged() { if (role == HOSTING) announceNext(); }

    /** Serve only the advertised update or shared songs and their details. */
    private File findFile(String key, String what, Files.Stream stream) {
        if (Files.UPDATE.equals(what)) return updates.find(key, what);
        Song s = served.get(key);
        return s == null ? null : shareFile(s, what, stream,
                () -> !key.equals(hostKey) && !key.equals(hostNextKey));
    }

    public String connectionName() {
        if (role == HOSTING) {
            if (hotspot.active() && host.members.stream().anyMatch(m -> m.hotspot && !m.lan && !m.conn.link.internet())
                    || hotspot.usingGuest()) return "Local hotspot";
            if (slowLink()) return "Bluetooth";
            if (host.members.stream().anyMatch(m -> m.conn.link.internet())) return "Internet";
            if (host.members.stream().anyMatch(m -> m.lan)) return "Wi-Fi";
            return host.members.stream().anyMatch(m -> m.hotspot) ? "Wi-Fi Direct" : "";
        }
        if (role != JOINED || guest == null) return "";
        if (guest.internet()) return "Internet";
        if (guest.usingHotspot()) return lanUpgrade ? "Wi-Fi" : directUpgrade ? "Wi-Fi Direct" : "Local hotspot";
        if (guest.slow()) return "Bluetooth";
        return lastDialer != null ? "Internet" : discovery.directOwner(lastIp) ? "Wi-Fi Direct" : "Wi-Fi";
    }

    boolean slowLink() {
        if (role == HOSTING) return host.members.stream().anyMatch(m -> m.slow);
        return role == JOINED && guest != null && guest.slow();
    }

    boolean findingWifi() { return hostRetry || step != Step.NONE || hotspot.joining(); }

    private boolean needHotspot() {
        // No router or mobile data is required. Set up a local link even before the first song.
        return needsTransfer() || offeredSong != null || !pendingOffers.isEmpty() || !discovery.online();
    }

    private boolean needsTransfer() {
        return want != null && libraryByKey != null && !ready.containsKey(want.key);
    }

    // After a network switch the old internet address can no longer reach the host.
    // Exchange fresh addresses on the approved fallback link, including in a hidden room.
    private void recoverInternet(GuestCore source) {
        if (onlyBluetooth || testNoWifi || !source.slow() || findingWifi() || joinedRoom == null) return;
        if (!discovery.online() || !routes.allowInternet(nowMs())) return;
        Udp u = startGuestUdp();
        if (u == null) return;
        step = Step.INTERNET;
        lastMessage = "Checking the internet connection…";
        fire();
        int attempt = ++upgradeAttempt;
        main.postDelayed(() -> {
            if (guest != source || step != Step.INTERNET || attempt != upgradeAttempt) return;
            // A freshly rejoined host can announce a local group during address lookup.
            if (!source.canRequestRoutes() && !triedFastLink && joinedRoom.pass != null
                    && discovery.wifiOn() && discovery.directAllowed()) {
                step = Step.NONE;
                requestWifi(true);
            } else source.requestInternet(String.join(",", guestCands), attempt);
        }, 300);
        main.postDelayed(() -> {
            if (guest == source && step == Step.INTERNET && attempt == upgradeAttempt) finishInternet(source, false);
        }, 3200);
    }

    private void finishInternet(GuestCore source, boolean connected) {
        step = Step.NONE;
        if (connected) {
            internetUpgrade = true;
            directUpgrade = false;
            finishHotspot(source, true);
            if (!triedFastLink && source.canRequestRoutes() && discovery.wifiOn()) fasterWifi();
        } else if (!triedFastLink && source.canRequestRoutes() && discovery.wifiOn()) {
            fasterWifi();
        } else if (needHotspot()) {
            requestWifi(!triedFastLink);
            if (step != Step.ASKING) finishHotspot(source, false);
        } else {
            triedFastLink = false;
            lastMessage = "";
            fire();
        }
    }

    void retryWifi() {
        if (findingWifi()) return;
        if (role == HOSTING) {
            HostCore session = host;
            hostRetry = true;
            if (!hotspot.active() && !hotspot.usingGuest()) discovery.retryDirect();
            fire();
            // Let Android publish the group before listeners request fresh addresses.
            main.postDelayed(() -> {
                if (host != session) return;
                hostRetry = false;
                session.retrySlowMembers();
                fire();
            }, 1500);
        } else if (role == JOINED && guest != null && guest.slow()) {
            failedGroup = null;
            fasterWifi();
        }
    }

    private void fasterWifi() {
        if (guest != null && guest.slow() && (!discovery.wifiOn()
                || (!discovery.directAllowed() && !guest.canRequestRoutes()))) {
            triedFastLink = true;
            recoverInternet(guest);
        } else requestWifi(true);
    }

    private void endReverse() {
        reversePeer = null;
        reverseConnected = false;
        discovery.endReverse();
    }

    private static boolean validGroup(Msg offer) {
        int frequency = offer.integer("freq");
        return offer.str("ssid").matches("DIRECT-hd-[a-z0-9]{4}")
                && offer.str("password").matches("[a-z0-9]{12}")
                && (frequency == 0 || frequency >= 2400 && frequency <= 7125);
    }

    private void requestWifi(boolean preferDirect) { requestWifi(preferDirect, false); }

    private void requestWifi(boolean preferDirect, boolean useGuestHotspot) {
        if (role != JOINED || guest == null || onlyBluetooth || testNoWifi
                || (!guest.slow() && !(preferDirect && guest.internet()))
                || (guest.usingHotspot() && !(preferDirect && guest.internet() && guest.canRequestRoutes()))
                || findingWifi() || joinedRoom == null || !discovery.wifiOn()) return;
        if (!preferDirect && (discovery.locationOff() || !discovery.nearbyAllowed())) return;
        GuestCore source = guest;
        triedFastLink = true;
        int attempt = ++upgradeAttempt;
        step = Step.ASKING;
        lastMessage = preferDirect ? "Checking nearby Wi-Fi…" : "Setting up a local hotspot. No internet needed.";
        boolean reverse = !preferDirect && source.slow() && source.canOfferHotspot()
                && (useGuestHotspot || "vivo".equalsIgnoreCase(Build.MANUFACTURER));
        if (!preferDirect && hotspot.dropsWifi(reverse)) lastMessage = "Setting up a local hotspot. Your Wi-Fi may disconnect.";
        guestHotspotTried = reverse;
        Diag.log("route", "upgrade requested " + (preferDirect ? "Wi-Fi" : reverse ? "guest hotspot" : "host hotspot"));
        if (preferDirect && source.canRequestRoutes()) source.requestRoutes(attempt);
        else if (reverse) hotspot.offerAsGuest(source, () -> {
            if (guest != source || attempt != upgradeAttempt || step != Step.ASKING) return;
            if (useGuestHotspot) finishHotspot(source, false);
            else source.requestHotspot();
        });
        else source.requestHotspot(preferDirect && discovery.directAllowed());
        main.postDelayed(() -> {
            if (attempt != upgradeAttempt || step != Step.ASKING || guest != source) return;
            if (preferDirect) tryInternet(source);
            else finishHotspot(source, false);
        }, reverse ? 75000 : preferDirect ? 3500 : 13000);
        fire();
    }

    private void tryInternet(GuestCore source) {
        step = Step.NONE;
        if (source.slow()) recoverInternet(source);
        if (step != Step.INTERNET) {
            if (source.slow() && needHotspot()) requestWifi(false);
            if (step != Step.ASKING) finishHotspot(source, false);
        }
    }

    // A fresh host address can be reachable after either phone moves to a new router.
    private void upgradeRoutes(GuestCore source, Msg offer) {
        int attempt = upgradeAttempt, port = offer.integer("port");
        if (port < 1 || port > 65535 || offer.str("ticket").isEmpty()) { tryInternet(source); return; }
        step = Step.SWITCHING;
        Runnable direct = () -> {
            if (routes.allowDirect(nowMs()) && offer.bool("direct") && !offer.str("ssid").equals(failedGroup) && discovery.directAllowed())
                upgradeDirect(source, offer);
            else tryReverse(source);
        };
        String rid = joinedRoom.rid;
        List<String> ips = new ArrayList<>(Arrays.asList(offer.str("lan").split(",", 9)));
        ips.removeAll(BleLink.localAddresses());
        ips.removeIf(ip -> ip.isEmpty() || ip.startsWith("192.168.49.") || discovery.directOwner(ip));
        boolean proven = routes.preferDirect(nowMs()) && offer.bool("direct") && discovery.directAllowed();
        if (ips.isEmpty() || onlyDirect || proven || !routes.allowLan(nowMs())) { direct.run(); return; }
        int[] left = {ips.size()};
        Runnable next = () -> {
            if (guest == source && step == Step.SWITCHING && attempt == upgradeAttempt && left[0] > 0) {
                left[0] = 0;
                direct.run();
            }
        };
        main.postDelayed(next, Discovery.LAN_CONNECT_MS + 1200);
        for (String ip : ips) probes.execute(() -> {
            boolean ok = discovery.verifiedLocal(ip, port, rid);
            main.post(() -> {
                if (guest != source || step != Step.SWITCHING || attempt != upgradeAttempt || left[0] == 0) return;
                if (!ok) { if (left[0] == 1) next.run(); else left[0]--; return; }
                left[0] = 0;
                switchLocal(source, Link.Tcp.to(ip, port, 1800), offer, true, direct);
            });
        });
    }

    private void switchLocal(GuestCore source, Link.Dialer dialer, Msg offer, boolean lan, Runnable fail) {
        if (recoveringSong != null) {
            TransferHealth health = speeds.get(recoveringSong);
            if (want == null || loading.get(want.key) != recoveringSong || recoveringSong.cancelled()
                    || health == null || health.finishing(nowMs())) {
                if (!lan) discovery.disconnectDirect();
                reverseActive = false;
                finishHotspot(source, false);
                return;
            }
        }
        GuestCore.Download song = recoveringSong;
        int attempt = upgradeAttempt, route = source.route();
        connections.execute(() -> {
            Diag.log("route", lan ? "trying shared Wi-Fi" : "trying Wi-Fi Direct");
            boolean success = source.upgrade(dialer, offer.str("ticket"), lan, route,
                    () -> attempt == upgradeAttempt && step == Step.SWITCHING
                            && (song == null || !song.cancelled() && !song.audioReceived()));
            main.post(() -> {
                if (attempt != upgradeAttempt || guest != source || step != Step.SWITCHING) {
                    if (success) source.restoreStandby(route + 1);
                    return;
                }
                if (source.route() != route + (success ? 1 : 0)) return;
                if (!success) { fail.run(); return; }
                if (lan) discovery.disconnectDirect();
                lanUpgrade = lan;
                directUpgrade = !lan;
                finishHotspot(source, true);
            });
        });
    }

    private void tryReverse(GuestCore source) {
        if (!routes.allowDirect(nowMs()) || !source.canRequestRoutes() || !source.canOfferHotspot() || !discovery.directAllowed()
                || !discovery.wifiOn() || reverseActive || sharedLink(source)) { tryInternet(source); return; }
        int attempt = ++upgradeAttempt;
        reverseActive = true;
        step = Step.SWITCHING;
        lastMessage = "Trying Wi-Fi Direct from this phone…";
        fire();
        discovery.createReverse(r -> {
            if (guest != source || attempt != upgradeAttempt || step != Step.SWITCHING) return;
            if (r == null) { reverseFailed(source); return; }
            source.offerDirect(r.ssid, r.pass, r.freq, attempt);
            main.postDelayed(() -> {
                if (guest == source && attempt == upgradeAttempt && step == Step.SWITCHING) reverseFailed(source);
            }, Discovery.DIRECT_MS + 6000);
        });
    }

    private void reverseFailed(GuestCore source) {
        reverseActive = false;
        discovery.disconnectDirect();
        tryInternet(source);
    }

    private void upgradeDirect(GuestCore source, Msg offer) {
        String ssid = offer.str("ssid"), pass = offer.str("password");
        int port = offer.integer("port");
        if (joinedRoom == null || !validGroup(offer)
                || port < 1 || port > 65535 || offer.str("ticket").isEmpty()) {
            finishHotspot(source, false);
            return;
        }
        joinedRoom.ssid = ssid;
        joinedRoom.pass = pass;
        joinedRoom.freq = offer.integer("freq");
        step = Step.SWITCHING;
        lastMessage = "Connecting to Wi-Fi Direct…";
        int attempt = ++upgradeAttempt;
        Runnable fallback = () -> {
            if (attempt != upgradeAttempt || guest != source || step != Step.SWITCHING) return;
            discovery.disconnectDirect();
            // Give Android time to leave the failed group before asking this phone to own one.
            main.postDelayed(() -> {
                if (attempt == upgradeAttempt && guest == source && step == Step.SWITCHING) tryReverse(source);
            }, 350);
        };
        discovery.connectDirect(joinedRoom, (ip, ok) -> {
            if (attempt != upgradeAttempt || guest != source || step != Step.SWITCHING) return;
            if (!ok) { fallback.run(); return; }
            switchLocal(source, Link.Tcp.to(ip, port, 2500), offer, false, fallback);
        });
        fire();
    }

    private void finishHotspot(GuestCore source, boolean connected) {
        if (source != guest || role != JOINED) return;
        recoveringSong = null;
        if (step != Step.INTERNET) step = Step.NONE;
        if (!connected) {
            directUpgrade = lanUpgrade = false;
            hotspot.close();
        }
        if (connected) {
            if (want != null && !ready.containsKey(want.key)) clearFailure();
            refreshTiming();
        }
        Diag.log("route", connected ? "connected via " + connectionName() : "keeping original link");
        lastMessage = connected || step == Step.INTERNET || sharedLink(source) ? "" : "Using " + connectionName() + ".";
        if (!findingWifi()) {
            pendingOffers.forEach(Runnable::run);
            pendingOffers.clear();
        }
        ensure(want, true);
        if (want != null) {
            if (connected) requestedDetails = null;
            fetchDetails(want, ready.get(want.key));
        }
        ensure(wantNext, false);
        fire();
    }

    // ---- Guest ----

    private final class GuestEvents implements GuestCore.Events {
        GuestCore source;

        private void post(Runnable action) {
            int route = source.route();
            main.post(() -> { if (guest == source && route == source.route()) action.run(); });
        }

        @Override public void onDirect(String ssid, String pass, int freq) {
            post(() -> {
                if (joinedRoom == null || role != JOINED) return;
                if (ssid.isEmpty()) { joinedRoom.ssid = joinedRoom.pass = null; return; }
                if (!ssid.matches("DIRECT-hd-[a-z0-9]{4}") || !pass.matches("[a-z0-9]{12}")) return;
                boolean changed = !ssid.equals(joinedRoom.ssid) || !pass.equals(joinedRoom.pass) || freq != joinedRoom.freq;
                joinedRoom.ssid = ssid;
                joinedRoom.pass = pass;
                joinedRoom.freq = freq;
                if (changed && guest.slow() && !findingWifi()) {
                    failedGroup = null;
                    triedFastLink = false;
                }
                if ((guest.slow() || guest.internet() && discovery.directAllowed())
                        && !triedFastLink && !findingWifi()) fasterWifi();
            });
        }

        @Override public void onWaiting(int code) {
            post(() -> { if (role == JOINING) { endRace(); pendingFail = null; waitCode = code; lastMessage = ""; fire(); } });
        }

        @Override public void onVolumeGroups(List<VolumeGroups.Group> groups) {
            post(() -> {
                if (role == JOINED) volume.receive(groups);
            });
        }

        @Override public void onJoined(String r) {
            post(() -> {
                if (role != JOINING) return;
                endRace();
                role = JOINED;
                volume = new HuddleVolume(app, latency, null, guest);
                joinAttempt++;
                talk.reset(source);
                pendingFail = null;
                boolean restored = reconnecting();
                Diag.log("join", restored ? "reconnected " + connectionName()
                        : "joined " + connectionName() + " total ms=" + (android.os.SystemClock.elapsedRealtime() - joinStarted));
                finishRecovery();
                session = guest.session();
                if (Build.VERSION.SDK_INT >= 29 && joinedRoom != null && session.bluetoothPort > 0) joinedRoom.psm = session.bluetoothPort;
                if (restored && !discovery.directOwner(lastIp) && !(source.internet() && source.canRequestRoutes()))
                    discovery.disconnectDirect();
                waitCode = -1;
                lastMessage = "";
                room = r;
                player.setRemote(Huddle.this);
                player.setExact(true);
                if (restored) refreshTiming();
                main.post(guestTick);
                if (!restored) HuddleService.start(app);
                if (joinedRoom == null) loadIndex();
                // Check both Wi-Fi directions before allowing music over Bluetooth.
                triedFastLink = false;
                if (source.canRequestRoutes() && (source.slow() || source.internet())) {
                    fasterWifi();
                } else if (restored && guest.slow()) {
                    if (joinedRoom != null) joinedRoom.ssid = joinedRoom.pass = null;
                    recoverInternet(guest);
                }
                fire();
            });
        }

        @Override public void onInternet(Msg offer) {
            post(() -> {
                int attempt = offer.integer("attempt");
                if (role != JOINED || step != Step.INTERNET || attempt != upgradeAttempt || guestUdp == null) return;
                Diag.log("route", "trying direct internet upgrade");
                Udp u = guestUdp;
                int route = source.route();
                connections.execute(() -> {
                    boolean ok = false;
                    try {
                        byte[] secret = java.util.Base64.getDecoder().decode(offer.str("secret"));
                        if (secret.length == 16 && !offer.str("ticket").isEmpty()) {
                            u.setSecret(secret);
                            InetSocketAddress peer = u.punch(addresses(Arrays.asList(offer.str("addresses").split(",", 9))), 1100);
                            if (peer != null) ok = source.upgrade(u.dialer(peer), offer.str("ticket"), false, route,
                                    () -> attempt == upgradeAttempt && step == Step.INTERNET);
                        }
                    } catch (IllegalArgumentException | InterruptedException ignored) { }
                    boolean connected = ok;
                    Diag.log("route", connected ? "internet upgraded" : "internet probe or upgrade failed");
                    main.post(() -> {
                        if (source.route() != route + (connected ? 1 : 0)) return;
                        if (guest == source && step == Step.INTERNET && attempt == upgradeAttempt)
                            finishInternet(source, connected);
                        else if (connected) source.restoreStandby(route + 1);
                    });
                });
            });
        }

        @Override public void onHotspot(GuestCore source, Msg offer) {
            post(() -> {
                if (role != JOINED || guest != source) return;
                if (offer.bool("reverse")) {
                    if (!reverseActive || step != Step.SWITCHING || offer.integer("attempt") != upgradeAttempt) return;
                    int port = offer.integer("port");
                    if (offer.str("ticket").isEmpty() || port < 1 || port > 65535 || discovery.reverseGateway() == null) {
                        reverseFailed(source);
                        return;
                    }
                    offer.put("gateway", discovery.reverseGateway());
                    switchLocal(source, () -> Hotspot.dialFromHotspot(offer, port), offer, false, () -> reverseFailed(source));
                    return;
                }
                if (step != Step.ASKING || offer.has("attempt") && offer.integer("attempt") != upgradeAttempt) return;
                step = Step.NONE;
                if (offer.bool("routes")) { upgradeRoutes(source, offer); return; }
                if (offer.bool("direct")) { upgradeDirect(source, offer); return; }
                if (source.slow() && offer.str("ticket").isEmpty() && !guestHotspotTried
                        && source.canOfferHotspot() && names.size() == 2 && needHotspot()) {
                    // If the host cannot open a hotspot, let the other phone provide it once.
                    requestWifi(false, true);
                    if (step == Step.ASKING) return;
                }
                if (!source.slow() || offer.str("ticket").isEmpty()) { finishHotspot(source, false); return; }
                lastMessage = hotspot.active() ? "Connecting…" : "Join the local hotspot when Android asks."
                        + (hotspot.dropsWifi(false) ? " Your Wi-Fi may disconnect." : "");
                step = Step.SWITCHING;
                int attempt = upgradeAttempt;
                fire();
                hotspot.join(source, offer, work, ok -> {
                    if (attempt == upgradeAttempt && step == Step.SWITCHING) finishHotspot(source, ok);
                });
            });
        }

        @Override public void onResync() {
            post(() -> {
                refreshTiming();
                // The host changed networks. This phone may still be on the same one.
                if (source.canRequestRoutes() && (source.slow() || source.internet()) && !findingWifi()) {
                    failedGroup = null;
                    fasterWifi();
                }
            });
        }

        @Override public void onFallback(GuestCore source) {
            post(() -> {
                if (guest != source) return;
                if (lanUpgrade || directUpgrade || internetUpgrade && !source.internet())
                    routes.failed(nowMs(), lanUpgrade, directUpgrade);
                recoveringSong = null;
                internetUpgrade = source.internet() && source.usingHotspot();
                refreshTiming();
                if (directUpgrade || reverseActive) discovery.disconnectDirect();
                reverseActive = false;
                failedGroup = null;
                upgradeAttempt++;
                step = Step.NONE;
                directUpgrade = lanUpgrade = false;
                hotspot.close();
                if (source.canRequestRoutes() && (source.slow() || source.internet())) fasterWifi();
                else if (source.slow()) { tryInternet(source); return; }
                if (!findingWifi()) finishHotspot(source, false);
            });
        }

        @Override public void onVoice(int speaker, String name, short[] pcm, boolean ends) {
            talk.receive(source, speaker, name, pcm, ends);
        }

        @Override public void onVoiceEnd(int speaker) { talk.end(source, speaker); }

        @Override public void onLeft(String why) {
            post(() -> {
                if (role != JOINED && role != JOINING) return;
                player.setHuddleTrim(1f);
                volume = null;
                talk.reset(null);
                guest = null;
                pendingOffers.clear();
                if (reverseActive) discovery.disconnectDirect();
                recoveringSong = null;
                reverseActive = lanUpgrade = internetUpgrade = false;
                selfWarm = 0;
                hotspot.close();
                step = Step.NONE;
                directUpgrade = false;
                upgradeAttempt++;
                if (role == JOINING && "lost".equals(why) && pendingFail != null) {   // not a host there: next option
                    Runnable next = pendingFail;
                    pendingFail = null;
                    next.run();
                    return;
                }
                if ("lost".equals(why) && session != null) {
                    if (recovery == null) {
                        role = JOINING;
                        waitCode = -1;
                        lastMessage = "";
                        main.removeCallbacks(guestTick);
                        haveState = inSync = false;
                        scheduledAt = guestWarming = settleUntil = 0;
                        errN = 0;
                        player.syncSpeed(1f);
                        speed = 1f;
                        failedGroup = null;
                        recovery = new Recovery();
                        recovery.start();
                    } else recovery.failed();
                    fire();
                    return;
                }
                if (reconnecting() || "lost".equals(why) && session != null) reportFailure = true;
                endGuest();
                role = IDLE;
                lastMessage = "ended".equals(why) ? "The host ended the " + NAME + "."
                        : "removed".equals(why) ? "The host removed you."
                        : "hidden".equals(why) ? "This Huddle is closed to new listeners."
                        : "denied".equals(why) ? "The host did not let you in."
                        : "version".equals(why) ? "Update the app on both phones."
                        : "full".equals(why) ? "This " + NAME + " is full."
                        : "left".equals(why) ? "" : "Lost the link to the host.";
                HuddleService.stop(app);
                fire();
            });
        }

        @Override public void onUploadNeeded() {
            post(() -> { if (source.slow() && !triedFastLink && offeredSong != null) fasterWifi(); });
        }

        @Override public void onOfferFailed(String key) {
            post(() -> {
                Song song = offeredSong;
                TrackInfo pending = info(song);
                if (role != JOINED || pending == null || !pending.key.equals(key)) return;
                transferFailed(song.title, () -> offer(song));
            });
        }

        @Override public void onTrack(TrackInfo t) {
            post(() -> {
                // Switching links can repeat the old track before a queued offer goes out.
                if (pendingOffers.isEmpty()) {
                    if (lastMessage.startsWith("Sharing ")) lastMessage = "";
                    offeredSong = null;
                }
                guestWarming = 0;
                if (t == null || !t.key.equals(warmKey)) selfWarm = 0;
                clearFailure();
                want = t;
                laterNext = null;
                guest.prioritize(t == null ? "" : t.key);
                loading.values().removeIf(GuestCore.Download::cancelled);
                speeds.keySet().retainAll(loading.values());
                progress = -1;
                readySent = null;
                ensure(t, true);
                if (t != null && ready.containsKey(t.key)) received(t, ready.get(t.key));
                follow();
                fire();
            });
        }

        @Override public void onChain(String key) {
            post(() -> { chainKey = key; player.refreshNext(); });
        }

        @Override public void onNext(TrackInfo t) {
            post(() -> {
                wantNext = t;
                if (t == null || !chainKey.equals(t.key)) { chainKey = ""; player.refreshNext(); }
                if (t != null && ready.containsKey(t.key)) guest.buffered(t.key);
                else ensure(t, false);
            });
        }

        @Override public void onPrime(String key, int position, long request) {
            post(() -> {
                if (role != JOINED || player.syncBlocked() || !guest.clock.ready() || want == null || !want.key.equals(key)
                        || player.getCurrent() == null || ready.get(key) != player.getCurrent() || request == 0) return;
                if (guestWarming == request) { acknowledged = false; follow(); return; }
                selfWarm = 0;
                if (player.syncStartAt(position, Long.MAX_VALUE)) {
                    needStart = true;
                    guestWarming = request;
                    acknowledged = false;
                    inSync = false;
                    scheduledAt = 0;
                    speed = 1f;
                    checkSpeaker(request, 60);
                }
            });
        }

        @Override public void onState(String key, boolean playing, long posUs, long hostNs) {
            post(() -> {
                boolean changed = !haveState || !key.equals(stKey) || playing != stPlay
                        || (!playing && Math.abs(posUs - stPos) > 40_000L);
                lastStateNs = System.nanoTime();
                stKey = key; stPlay = playing; stPos = posUs; stAt = hostNs; haveState = true;
                if (guestWarming != 0) {
                    guestWarming = 0;
                    long when = guest == null ? 0 : guest.toLocal(hostNs) - latency.extraMs() * 1_000_000L;
                    if (playing && guest.clock.ready() && player.startPrepared(when)) {
                        needStart = false;
                        Log.d(TAG, "Group start in " + (when - System.nanoTime()) / 1_000_000L + " ms");
                        verifyPosition = false;
                        scheduledAt = hostNs;
                        settleUntil = when + 500_000_000L;
                        errN = 0;
                        return;
                    }
                    player.syncPlay(false);
                    changed = true;
                }
                if (changed || (playing && guest != null && guest.toLocal(hostNs) > System.nanoTime() + 100_000_000L
                        && scheduledAt != hostNs)) { settleUntil = 0; follow(); fire(); }
            });
        }

        @Override public void onGroup(RoomGroup group) { post(() -> groupChanged(group)); }

        @Override public void onMembers(List<String> n, int self) {
            post(() -> { names = new ArrayList<>(n); selfIndex = self; fire(); });
        }
    }

    /** Makes sure the song file is here: from this phone's library, the cache, or the host. */
    private void ensure(TrackInfo t, boolean current) {
        if (role != JOINED || t == null || ready.containsKey(t.key)) return;
        GuestCore.Download pending = loading.get(t.key);
        if (pending != null && !pending.cancelled()) return;
        Song local = libraryByKey == null ? null : libraryByKey.find(t);
        if (local != null) {
            Log.i(TAG, "guest reused song without transfer");
            markReady(t, local);
            return;
        }
        if (libraryByKey == null) return;
        GuestCore g = guest;
        if (g == null) return;
        File f = cacheFile(t, "opus");
        if (OpusFile.hasHeader(f)) { markReady(t, external(t, f)); return; }
        // Never switch the phone to a hotspot just to preload a possible next song.
        if (g.slow() && !current) return;
        if (g.slow() && !triedFastLink && !findingWifi()) fasterWifi();
        // Bluetooth can carry the approval and Wi-Fi details. Hold the song until
        // both directions of Direct and the local hotspot have had a chance.
        if (findingWifi() && (g.slow() || !current)) return;
        if (current && retryTransfer != null) return;
        boolean small = !findingWifi() && (g.slow() || g.clock.bestRttNs() > 80_000_000L);
        if (!current && (needsTransfer() || !loading.isEmpty())) { laterNext = t; return; }   // Give the current song all available bandwidth.
        GuestCore.Download request = g.download(t.key);
        TransferHealth health = new TransferHealth(nowMs());
        speeds.put(request, health);
        loading.put(t.key, request);
        if (current) { progress = 0; sendStatus("loading"); }
        long t0 = System.currentTimeMillis();
        transfers.execute(() -> {
            boolean got;
            try (request) {
                got = request.fetch(small ? OpusFile.COMPACT : OpusFile.NORMAL, f, (done, total) -> {
                    int p = (int) (done * 100 / Math.max(1, total));
                    main.post(() -> {
                        if (loading.get(t.key) != request || request.cancelled() || guest != g) return;
                        health.progress(nowMs(), done, total);
                        if (want != null && want.key.equals(t.key) && progress != p) {
                            progress = p;
                            sendStatus("loading");
                            fire();
                        }
                    });
                });
                if (got && !t.extras && t.hasLrc) request.fetch("lrc", cacheFile(t, "lrc"), null);
            }
            Log.i(TAG, (got ? "got " : request.cancelled() ? "skipped " : "FAILED ") + t.title + " (opus, "
                    + f.length() / 1024 + " KB) in " + (System.currentTimeMillis() - t0) + " ms");
            main.post(() -> {
                // A rapid A, B, A switch may already have started another request for A.
                speeds.remove(request);
                if (!loading.remove(t.key, request) || guest != g) return;
                TrackInfo n = laterNext;
                if (n != null && loading.isEmpty()) {
                    laterNext = null;
                    main.post(() -> { if (n == wantNext) ensure(n, false); });
                }
                if (request.cancelled()) {
                    if (want != null && want.key.equals(t.key)) ensure(want, true);
                    else if (wantNext != null && wantNext.key.equals(t.key)) ensure(wantNext, false);
                    return;
                }
                if (request == recoveringSong && !got && request.failedLink()) {
                    recoveringSong = null;
                    if (findingWifi()) return;
                }
                if (got) {
                    if (directUpgrade || (!g.usingHotspot() && lastDialer == null && discovery.directOwner(lastIp)))
                        routes.directWorked();
                    markReady(t, external(t, f));
                } else if (want != null && want.key.equals(t.key)) {
                    if (request.failedLink() && recoverTransfer(g, request, g.route(), true)) return;
                    progress = -1;
                    sendStatus("failed");
                    transferFailed(t.title, () -> ensure(want, true));
                }
            });
        });
        trimCache();
    }

    // The audio may be a local match, an old copy, or already in Opus format.
    // Ask for missing details after playback starts, never on the synchronization thread.
    private void fetchDetails(TrackInfo t, Song song) {
        GuestCore source = guest;
        if (source == null || song == null || requestedDetails == t || (source.slow() && findingWifi())) return;
        requestedDetails = t;
        GuestCore.Download request = source.download(t.key);
        details.execute(() -> {
            boolean updated;
            try (request) {
                updated = !request.cancelled() && extras.fill(t, song, (what, dest) -> request.fetch(what, dest, null));
            }
            if (updated) main.post(() -> {
                if (guest != source || request.cancelled() || requestedDetails != t) return;
                detailsVersion++;
                player.detailsChanged(song);
                fire();
            });
        });
    }

    private void received(TrackInfo t, Song song) {
        fetchDetails(t, song);
        sharers.put(song, new Sharer(t.sharedBy.isEmpty() ? room : t.sharedBy, t.senderTag, t.key));
        keep(song, true);
    }

    private void markReady(TrackInfo t, Song s) {
        ready.put(t.key, s);
        if (wantNext != null && wantNext.key.equals(t.key) && guest != null) guest.buffered(t.key);
        if (want != null && want.key.equals(t.key)) {
            progress = -1;
            received(want, s);
        }
        follow();
        fire();
    }

    /** True if this phone joined through the router and has no upgraded link. */
    private boolean sharedLink(GuestCore g) {
        return !g.slow() && !g.internet() && !g.usingHotspot() && lastDialer == null && !discovery.directOwner(lastIp);
    }

    // Shared Wi-Fi is the first choice while it keeps up. Ask for Direct over the
    // working link, and keep that link as the backup after the switch.
    private boolean leaveWifi(GuestCore source, GuestCore.Download song, String why) {
        long now = nowMs();
        if (findingWifi() || onlyBluetooth || testNoWifi || joinedRoom == null || !source.canRequestRoutes()
                || !sharedLink(source) || !discovery.wifiOn() || !discovery.directAllowed()
                || !routes.canLeaveLan(now)) return false;
        routes.leavingLan(now);
        failedGroup = null;
        recoveringSong = song;
        int attempt = ++upgradeAttempt;
        step = Step.ASKING;
        Diag.log("route", why + " on shared Wi-Fi, try Direct");
        source.requestRoutes(attempt, true);
        main.postDelayed(() -> {
            if (guest == source && attempt == upgradeAttempt && step == Step.ASKING) finishHotspot(source, false);
        }, 3500);
        return true;
    }

    /** A busy router can deliver songs and still delay the clock that keeps the phones together. */
    private void checkTiming() {
        GuestCore g = guest;
        if (g == null) return;
        boolean playing = haveState && stPlay && !needsTransfer() && sharedLink(g) && !findingWifi();
        if (timing.poor(nowMs(), playing, g.clock.canCorrect(System.nanoTime()))) leaveWifi(g, null, "unsteady clock");
    }

    // Use the existing playback tick. Never disturb the control link for a preload.
    private void checkTransfer() {
        GuestCore g = guest;
        if (g == null || g.slow() || findingWifi() || onlyBluetooth || testNoWifi
                || joinedRoom == null || !g.canRequestRoutes() || !needsTransfer()) return;
        int route = g.route();
        GuestCore.Download request = loading.get(want.key);
        TransferHealth health = speeds.get(request);
        long now = nowMs();
        if (health == null || request.cancelled() || !routes.canRecover(now)
                || !health.poor(now, g.clock.degraded(System.nanoTime()))) return;
        recoverTransfer(g, request, route, false);
    }

    private boolean recoverTransfer(GuestCore g, GuestCore.Download request, int route, boolean failed) {
        long now = nowMs();
        if (request.cancelled() || g.route() != route || findingWifi() || onlyBluetooth || testNoWifi
                || joinedRoom == null || !g.canRequestRoutes() || !routes.canRecover(now)) return false;
        if (g.internet()) {
            if (!discovery.wifiOn() || !routes.allowInternet(now)) return false;
            // Keep receiving until a nearby peer confirms the replacement.
            routes.failed(now, false, false);
            if (routes.allowDirect(now)) failedGroup = null;
            recoveringSong = failed ? null : request;
            Diag.log("route", "slow internet transfer, retry nearby Wi-Fi");
            requestWifi(true);
            return findingWifi();
        }
        if (sharedLink(g)) return leaveWifi(g, failed ? null : request, "slow song");
        if (!(lanUpgrade || directUpgrade) || !g.restoreStandby(route)) return false;
        routes.failed(now, lanUpgrade, directUpgrade);
        Diag.log("route", "poor transfer on " + connectionName() + ", restoring backup");
        return true;
    }

    private final Runnable guestTick = new Runnable() {
        @Override public void run() {
            if (role != JOINED) return;
            volume.check();
            updates.tick(null, guest);
            checkTransfer();
            checkTiming();
            if (haveState && System.nanoTime() - lastStateNs > 3_500_000_000L && guestWarming == 0) refreshTiming();
            follow();
            boolean checkLess = inSync || (haveState && guest != null && !guest.clock.canCorrect(System.nanoTime()));
            main.postDelayed(this, steady() ? 500 : checkLess ? 250 : TICK_MS);
        }
    };

    /** Paused, or within 1 ms of the host at normal speed, with nothing to download or start. */
    private boolean steady() {
        if (guest == null || !haveState || !inSync || guestWarming != 0 || selfWarm != 0 || needsTransfer()
                || !stKey.equals(readySent)) return false;
        return !stPlay || (!needStart && !verifyPosition && speed == 1f && Math.abs(errMs) <= 1
                && guest.clock.canCorrect(System.nanoTime()));
    }

    /** Brings this phone in line with the host: right song, play state and position. */
    private final int[] errs = new int[3];
    private int errN;

    private static int median(int[] v, int n) {
        int[] c = java.util.Arrays.copyOf(v, n);
        java.util.Arrays.sort(c);
        return c[n / 2];
    }

    private String readySent;
    private long scheduledAt;
    private boolean verifyPosition;

    // The normal sync check can be a quarter second away. Only poll at
    // frame speed during a new start, then let guestTick handle slow paths.
    private void checkSpeaker(long request, int remaining) {
        if (guestWarming != request || acknowledged || role != JOINED) return;
        follow();
        if (!acknowledged && remaining > 0)
            main.postDelayed(() -> checkSpeaker(request, remaining - 1), 16);
    }

    private long nextSyncLog;

    // A new speaker track reports where the speaker really is only after it has played a
    // moment. Starting a song on a timer before then landed 0.1 to 0.4 s late on some phones,
    // and the next check restarted it again. Play silence until the speaker reports its
    // time, then release the first sample at the exact moment the host plays it.
    private static final int WARM_MS = 1000;
    private long selfWarm;
    // The speaker reports playing while it waits in silence. Keep the start
    // pending across reconnects and repeated song notices until it is scheduled.
    private boolean needStart;
    private String warmKey = "";
    private int warmPos;

    private void warmStart(String key, int targetMs, int leadMs) {
        long now = System.nanoTime();
        speed = 1f;
        player.syncSpeed(1f);
        int pos = Math.max(0, targetMs + leadMs);
        errN = 0;
        inSync = false;
        verifyPosition = false;
        scheduledAt = stAt;
        if (!player.syncStartAt(pos, Long.MAX_VALUE)) { selfWarm = 0; return; }
        needStart = true;
        selfWarm = now;
        warmKey = key;
        warmPos = pos;
        long started = now;
        main.post(new Runnable() {
            @Override public void run() {
                if (selfWarm != started) return;
                if (role != JOINED || guest == null) { selfWarm = 0; return; }
                long t = System.nanoTime();
                // A network change resets the clock. Never schedule with an empty clock.
                boolean clock = guest.clock.ready();
                if ((!player.speakerReady() || !clock) && t - started < 1_500_000_000L) { main.postDelayed(this, 16); return; }
                if (!clock) {
                    Diag.log("sync", "clock not ready after warm-up, start again when it is");
                    selfWarm = 0;
                    return;
                }
                // Host time when the content at warmPos plays there, then the same moment here.
                long hostNs = stAt + ((warmPos - latency.extraMs()) * 1000L - stPos) * 1000L;
                long when = guest.toLocal(hostNs);
                if (when - t < 40_000_000L) {
                    Diag.log("sync", "warm-up took " + (t - started) / 1_000_000 + " ms, start again with more lead");
                    selfWarm = 0;
                    long hostNow = t + guest.clock.offsetNs();
                    int target = (int) ((stPos + (hostNow - stAt) / 1000) / 1000) + latency.extraMs();
                    if (leadMs < 3000) warmStart(warmKey, target, leadMs * 2);
                    return;
                }
                selfWarm = 0;
                if (!player.startPrepared(when)) return;
                needStart = false;
                settleUntil = when + 250_000_000L;
                Diag.log("sync", "start at " + warmPos + " ms after " + (t - started) / 1_000_000
                        + " ms warm-up, speaker " + (player.speakerReady() ? "ready" : "not ready"));
            }
        });
    }

    @Override public boolean onInterruption(boolean held) {
        if (!waitForHost()) return false;
        // Discard starts timed for the old speaker route. Keep receiving tracks and host state.
        selfWarm = guestWarming = scheduledAt = settleUntil = 0;
        needStart = true;
        inSync = false;
        if (held) {
            sendStatus("interrupted");
            fire();
        } else {
            refreshTiming();
        }
        return true;
    }

    private void follow() {
        if (role != JOINED || guest == null || player.syncBlocked()) return;
        long now = System.nanoTime();
        boolean precise = guest.clock.canCorrect(now);
        if (!precise) {
            inSync = false;
            if (speed != 1f) { player.syncSpeed(1f); speed = 1f; }
        }
        if (guestWarming != 0) {
            if (!acknowledged && guest.clock.ready() && player.speakerReady()) {
                acknowledged = true;
                guest.primed(guestWarming, startLeadMs(guest.clock.bestRttNs()));
            }
            return;
        }
        if (!haveState) return;
        if (selfWarm != 0) {
            if (now - selfWarm < 4_000_000_000L && stPlay && stKey.equals(warmKey)
                    && want != null && want.key.equals(stKey)) return;
            selfWarm = 0;                                 // the host paused or changed song while we warmed up
        }
        if (stKey.isEmpty() || want == null || !want.key.equals(stKey)) { if (player.isPlaying()) player.syncPlay(false); return; }
        Song s = ready.get(stKey);
        if (s == null) {                                   // still getting the file
            if (player.isPlaying()) player.syncPlay(false);
            return;
        }
        int extra = latency.extraMs();
        long hostNow = now + guest.clock.offsetNs();
        long targetUs = stPos + (stPlay ? (hostNow - stAt) / 1000 : 0);
        int targetMs = (int) (targetUs / 1000) + extra;     // media position this phone should be at

        boolean changed = player.getCurrent() != s;
        if (changed) {
            ArrayList<Song> list = new ArrayList<>(Arrays.asList(s));
            Song n = wantNext == null ? null : ready.get(wantNext.key);
            if (n != null && n != s) list.add(n);
            player.syncOpen(list, 0, 0, false);
            if (player.getCurrent() != s) return;
            inSync = false;
        }
        if (!stKey.equals(readySent) && guest.clock.ready()) {
            remember(stKey, s);
            readySent = stKey;
            guest.ready(stKey);
        }
        if (!stPlay) { scheduledAt = 0; verifyPosition = false; }
        if (stPlay && !guest.clock.ready()) return;
        if (stPlay && (changed || needStart || !player.isPlaying() || (stAt > hostNow + 100_000_000L && scheduledAt != stAt))) {
            boolean planned = stAt > hostNow + 300_000_000L;
            if (!planned) { warmStart(stKey, targetMs, WARM_MS); return; }
            long when = guest.toLocal(stAt) - extra * 1_000_000L;
            int pos = (int) (stPos / 1000);
            speed = 1f;
            if (player.syncStartAt(pos, when)) {
                needStart = false;
                verifyPosition = false;
                scheduledAt = stAt;
                settleUntil = when + 500_000_000L;
                errN = 0;
                inSync = false;
            }
            return;
        }
        attachNext(s);
        if (s != lastFollowed) {            // a gapless change starts the new song at normal speed
            lastFollowed = s;
            speed = 1f;
            player.syncSpeed(1f);
        }

        if (!stPlay) {
            if (player.isPlaying()) player.syncPlay(false);
            if (Math.abs(player.getPosition() - targetMs) > 40) player.syncSeek(Math.max(0, targetMs));
            inSync = true;
            errMs = 0;
            report("paused");
            return;
        }
        if (now < settleUntil) return;

        errs[errN++ % errs.length] = (int) ((mediaPosUs(now) / 1000) - targetMs);   // positive = this phone is ahead
        int err = median(errs, Math.min(errN, errs.length));      // one odd reading must not start a correction
        errMs = err;
        int a = Math.abs(err);
        // After a handover, compare three fresh positions. Correct a confirmed
        // gap promptly, but let an aligned speaker keep playing without a skip.
        boolean restart = false;
        if (verifyPosition) {
            if (errN < 3) { report("checking"); return; }
            verifyPosition = false;
            restart = a > Math.max(8, guest.clock.uncertaintyNs() / 1_000_000L);
        }
        if ((restart || (a > 60 && errN >= 3)) && guest.clock.canRestart(a, now)) {
            Diag.log("sync", "restart at err " + err + " ms");
            player.syncSpeed(1f);
            speed = 1f;
            warmStart(stKey, targetMs, WARM_MS);
        } else if (precise) {
            // Tiny stretches: 0.2 % moves the sound 2 ms per second and nobody hears it as a pitch change.
            float step = a <= 1 ? 0f : Math.min(0.02f, a * 0.0009f);
            float sp = err > 0 ? 1f - step : 1f + step;
            if (Math.abs(sp - speed) > 0.0001f) { player.syncSpeed(sp); speed = sp; }
            if (a > 20) inSync = false;
            else if (a <= 8) inSync = true;
        }
        report(playbackStatus());
    }

    /** Puts the prefetched next song after the current one so the change is gapless. */
    private void attachNext(Song cur) {
        if (wantNext == null) return;
        Song n = ready.get(wantNext.key);
        if (n == null || n == cur) return;
        List<Song> q = player.getQueue();
        int i = player.getIndex() + 1;
        if (i < q.size() && q.get(i) == n) return;
        player.syncSetNext(n);
    }

    private void report(String status) {
        long now = System.currentTimeMillis();
        if (now - lastStatus < STATUS_MS) return;
        lastStatus = now;
        logSync();
        sendStatus(status);
        fire();
    }

    private void sendStatus(String status) {
        GuestCore g = guest;
        if (g != null) g.sendStatus(player.syncBlocked() ? "interrupted" : status, progress, errMs); // Conn.send queues in order without blocking.
    }

    // Guest controls go to the host.
    @Override public boolean onCommand(String cmd, int arg) {
        if (role == HOSTING && ("next".equals(cmd) || "prev".equals(cmd))) {
            offers.incrementAndGet();
            host.cancelSuperseded();
            lastMessage = "";
        }
        if (role == HOSTING && "seek".equals(cmd) && waitingSong != null) { player.syncSeek(arg); return true; }
        if (role == HOSTING && "seek".equals(cmd) && player.isPlaying() && waitingSong == null
                && hostKey != null && host.hasListeners()) {
            schedule(Math.max(0, Math.min(arg, player.getDuration() - 500)));
            return true;
        }
        if (role != JOINED || guest == null) return false;
        guest.sendCmd(cmd, arg);
        return true;
    }

    // A song picked on a guest plays for everyone.
    @Override public boolean onPlay(Song s) {
        if (role == HOSTING) {
            offers.incrementAndGet();
            host.cancelSuperseded();
            upNext.clear();
            if (!s.isExternal()) sharers.remove(s);
            lastMessage = "";
            return false;
        }
        if (role != JOINED) return false;
        if (s.isExternal() && !recent.containsValue(s)) return false;
        offer(s);
        return true;
    }

    private void offer(Song s) {
        TrackInfo t = info(s);
        if (t == null || guest == null) {
            lastMessage = "Could not share this song. Choose another song.";
            fire();
            return;
        }
        clearFailure();
        offeredSong = s;
        ready.put(t.key, s);
        GuestCore g = guest;
        sendOffer(g, t, s, false);
        if (!findingWifi()) lastMessage = "Sharing " + s.title + "…";
        fire();
    }

    // Keep the original ID even when Android renames or retags a received Opus copy.
    private void rememberOriginal(long id, long size, Sharer sender) {
        if (sender == null || !SongMatch.validId(sender.key)) return;
        savedSongIds.edit().putString(SongMatch.localId(id, size), sender.key).apply();
    }

    /** Build during discovery. Library publishes a new immutable list on each scan. */
    void loadIndex() {
        int request = ++lookup;
        Library library = Library.get();
        if (!Library.hasPermission(app)) {
            indexing = null;
            useIndex(new SongIndex(java.util.Collections.emptyList(), java.util.Collections.emptyMap()));
            return;
        }
        if (library.isLoaded() && !library.songs().isEmpty()) {
            indexSongs(library.songs());
            return;
        }
        main.postDelayed(() -> {
            if (lookup == request && libraryByKey == null) useIndex(new SongIndex(java.util.Collections.emptyList(), java.util.Collections.emptyMap()));
        }, 1800);
        library.load(app, () -> {
            if (lookup == request) indexSongs(library.songs());
        });
    }

    private void indexSongs(List<Song> songs) {
        if (indexing == songs || (libraryByKey != null && libraryByKey.source == songs)) return;
        if (role == IDLE || role == JOINING) libraryByKey = null;
        indexing = songs;
        work.execute(() -> {
            SongIndex index = new SongIndex(songs, savedSongIds.getAll());
            main.post(() -> {
                if (indexing != songs) return;
                indexing = null;
                useIndex(index);
            });
        });
    }

    private void useIndex(SongIndex index) {
        libraryByKey = index;
        if (role != JOINED) return;
        ensure(want, true);
        ensure(wantNext, false);
    }

    // ---- Shared helpers ----

    /** Playback position at time now (System.nanoTime) in µs, from the exact playback clock. */
    private long mediaPosUs(long now) {
        long time = player.isPlaying() ? player.mediaTimeUs(now) : -1;
        return time >= 0 ? time : player.getPosition() * 1000L;
    }

    private TrackInfo info(Song s) {
        if (s == null) return null;
        File f = new File(s.path);
        long size = f.length();
        if (size <= 0) return null;
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot + 1).toLowerCase() : "bin";
        // A host forwarding a guest song must retain the key the sender already has.
        Sharer sender = sharers.get(s);
        String key = sender == null ? savedSongIds.getString(SongMatch.localId(s.id, size), null) : sender.key;
        if (key == null) key = TrackInfo.keyFor(size, s.duration, s.title, s.artist);
        return new TrackInfo(key, s.title, s.artist, s.album,
                ext, s.duration, size, Lyrics.forSharing(app, s) != null);
    }

    private Song external(TrackInfo t, File f) {
        return Song.external(-1 - (t.key.hashCode() & 0x7fffffffL), f, t.title, t.artist, t.album, t.durationMs);
    }

    private File cacheFile(TrackInfo t, String ext) {
        return new File(cache, t.key.replaceAll("[^A-Za-z0-9-]", "_") + "." + ext.replaceAll("[^A-Za-z0-9]", ""));
    }

    /** Keeps the song cache under about 1.5 GB, oldest files go first. */
    private void trimCache() {
        work.execute(() -> {
            File[] all = cache.listFiles();
            if (all == null) return;
            Arrays.sort(all, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            long total = 0;
            for (File f : all) total += f.length();
            for (File f : all) {
                if (total < 1_500_000_000L) break;
                if (f.getName().endsWith(".part")) continue;
                total -= f.length();
                f.delete();
            }
        });
    }

    private String deviceId() {
        String id = prefs.getString("id", null);
        if (id == null) { id = UUID.randomUUID().toString(); prefs.edit().putString("id", id).apply(); }
        return id;
    }

    private int loggedRole = -1;
    private String loggedMsg = "";

    void fire() {
        if (role != loggedRole) {
            if (loggedRole <= IDLE && role != IDLE) ((MuseApp) app).beginSession();
            if (role == IDLE) {
                LogExchange.source = null;
                if (loggedRole > IDLE) store.clear();
            }
            Diag.log("role", new String[]{"idle", "hosting", "joining", "joined"}[role]);
            if (role == IDLE && reportFailure) {
                reportFailure = false;
                LogJob.failed((MuseApp) app, "Huddle failure");
            }
        }
        if (role != loggedRole || !lastMessage.equals(loggedMsg)) {      // one log line per state change (tests)
            loggedRole = role;
            loggedMsg = lastMessage;
            Log.i(TAG, "state " + new String[] { "IDLE", "HOSTING", "JOINING", "JOINED" }[role]
                    + (lastMessage.isEmpty() ? "" : " | " + lastMessage));
        }
        for (Listener l : new ArrayList<>(listeners)) l.onHuddleChanged();
    }

    /** For tests over adb: am start -n dev.player/.huddle.HuddleActivity --es huddle_join IP:PORT */
    public void handleDebugIntent(Intent i) {
        if (i == null) return;
        String j = i.getStringExtra("huddle_join");
        if (j != null) joinAddress(j);
        if (i.getBooleanExtra("huddle_host", false)) host();
        if (i.getBooleanExtra("huddle_leave", false)) leave();
        if (i.hasExtra("huddle_ask_first")) setAskFirst(i.getBooleanExtra("huddle_ask_first", false));
        if (i.getBooleanExtra("huddle_kick_all", false)) for (Person p : people()) if (!p.me) remove(p);
        if (i.getBooleanExtra("huddle_deny_all", false)) for (HostCore.Member m : requests()) deny(m);
        if (i.getBooleanExtra("huddle_allow_all", false)) for (HostCore.Member m : requests()) allow(m);
        if (i.getBooleanExtra("huddle_net", false)) new Thread(() -> {     // test: what the internet link would use
            try {
                Udp u = new Udp();
                Log.i(TAG, "net: local " + BleLink.localAddresses() + ", public " + u.publicAddresses(2000) + " " + u.lastStunError);
                StringBuilder b = new StringBuilder("net: interfaces");
                try {
                    for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces()))
                        b.append(' ').append(ni.getName()).append(ni.isUp() ? "+" : "-").append(java.util.Collections.list(ni.getInetAddresses()).size());
                } catch (Exception e) { b.append(" error ").append(e); }
                Log.i(TAG, b.toString());
                long t0 = System.currentTimeMillis();
                try (java.net.Socket so = new java.net.Socket()) { so.connect(new InetSocketAddress("1.1.1.1", 80), 4000); Log.i(TAG, "net: tcp ok " + (System.currentTimeMillis() - t0) + " ms"); }
                catch (Exception e) { Log.i(TAG, "net: tcp failed " + e); }
                // Plain UDP checks: a DNS question to 8.8.8.8 (port 53), and a STUN question over IPv6.
                try (java.net.DatagramSocket d = new java.net.DatagramSocket()) {
                    d.setSoTimeout(3000);
                    byte[] q = { 0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 6, 'g', 'o', 'o', 'g', 'l', 'e', 3, 'c', 'o', 'm', 0, 0, 1, 0, 1 };
                    d.send(new java.net.DatagramPacket(q, q.length, new InetSocketAddress("8.8.8.8", 53)));
                    java.net.DatagramPacket r = new java.net.DatagramPacket(new byte[512], 512);
                    d.receive(r);
                    Log.i(TAG, "net: udp 53 ok, " + r.getLength() + " bytes");
                } catch (Exception e) { Log.i(TAG, "net: udp 53 failed " + e); }
                for (String host : new String[] { "stun.l.google.com", "stun.cloudflare.com" }) {
                    try (java.net.DatagramSocket d = new java.net.DatagramSocket()) {
                        d.setSoTimeout(3000);
                        for (java.net.InetAddress ad : java.net.InetAddress.getAllByName(host)) {
                            byte[] q = new byte[20];
                            q[1] = 1; q[4] = 0x21; q[5] = 0x12; q[6] = (byte) 0xA4; q[7] = 0x42;
                            int port = host.contains("google") ? 19302 : 3478;
                            try {
                                d.send(new java.net.DatagramPacket(q, 20, new InetSocketAddress(ad, port)));
                                java.net.DatagramPacket r = new java.net.DatagramPacket(new byte[512], 512);
                                d.receive(r);
                                Log.i(TAG, "net: stun " + host + " " + (ad instanceof java.net.Inet6Address ? "v6" : "v4") + " ok");
                            } catch (Exception e) { Log.i(TAG, "net: stun " + host + " " + (ad instanceof java.net.Inet6Address ? "v6" : "v4") + " failed " + e.getClass().getSimpleName()); }
                        }
                    } catch (Exception e) { Log.i(TAG, "net: stun " + host + " " + e); }
                }
                u.close();
            } catch (Exception e) { Log.w(TAG, "net", e); }
        }).start();
        if (i.getBooleanExtra("huddle_drop_hotspot", false)) hotspot.close();
        if (i.hasExtra("huddle_test_no_wifi")) testNoWifi = i.getBooleanExtra("huddle_test_no_wifi", false);
        if (i.hasExtra("huddle_only_direct")) onlyDirect = i.getBooleanExtra("huddle_only_direct", false);
        if (i.hasExtra("huddle_only_bt")) onlyBluetooth = i.getBooleanExtra("huddle_only_bt", false);
        if (i.getBooleanExtra("huddle_join_any", false)) joinFirstFound(30);
        if (i.getBooleanExtra("huddle_save", false)) saveCurrent();
        if (i.hasExtra("huddle_seek")) player.seekTo(i.getIntExtra("huddle_seek", 0));
        if (i.getBooleanExtra("huddle_pause", false)) player.pause();
        if (i.getBooleanExtra("huddle_resume", false)) player.resume();
        if (i.getBooleanExtra("huddle_next", false)) player.next();
        String paths = i.getStringExtra("huddle_play_paths");      // test: play these files in this order
        if (paths != null) {
            ArrayList<Song> list = new ArrayList<>();
            for (String p : paths.split(",")) {
                Song hit = null;
                for (Song s : Library.get().songs()) if (s.path.endsWith(p.trim())) { hit = s; break; }
                if (hit == null) hit = fileSong(new File(p.trim()));     // not in the library (folder filter): play the file
                if (hit != null) list.add(hit);
            }
            if (!list.isEmpty()) player.play(list, 0);
        }
        String opus = i.getStringExtra("huddle_opus");
        if (opus != null) work.execute(() -> dev.player.huddle.opus.Transcode.toOpus(new File(opus),
                new File(app.getExternalCacheDir(), "test.opus")));
        if (i.getBooleanExtra("huddle_play_all", false) && !Library.get().songs().isEmpty())
            player.play(Library.get().songs(), 0);
    }

    /** Test: joins the first room found nearby, waiting up to secs seconds. */
    private void joinFirstFound(int secs) {
        if (role != IDLE) return;
        if (!discovery.isScanning()) discovery.startScan();
        List<Discovery.Room> r = discovery.rooms();
        if (!r.isEmpty()) { Log.i(TAG, "joining " + r.get(0).name + " (" + r.get(0).how() + ")"); join(r.get(0)); return; }
        if (secs > 0) main.postDelayed(() -> joinFirstFound(secs - 1), 1000);
        else Log.i(TAG, "no room found");
    }

    /** A song straight from a file path, with tags read from the file (tests). */
    private Song fileSong(File f) {
        if (!f.isFile()) return null;
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(f.getPath());
            String d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            return Song.external(-1 - (f.getPath().hashCode() & 0x7fffffffL), f,
                    r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE),
                    r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    d == null ? 0 : Integer.parseInt(d));
        } catch (Exception e) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    /** Logcat gets sync numbers once a second for the two-phone test scripts. The log file gets one line per 10 s. */
    void logSync() {
        if (role != JOINED || guest == null) return;
        String summary = "err " + errMs + " ms, speed " + speed + ", clock " + clockText() + ", inSync " + inSync;
        Log.i(TAG, summary);
        long now = System.nanoTime();
        if (now < nextSyncLog) return;
        nextSyncLog = now + 10_000_000_000L;
        Diag.log("sync", summary + " route=" + connectionName());
    }
}
