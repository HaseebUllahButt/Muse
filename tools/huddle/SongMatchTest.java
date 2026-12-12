package dev.player.huddle;

import dev.player.huddle.core.Msg;
import dev.player.huddle.core.TrackInfo;

/** Name matching must tolerate tag formatting but preserve different recordings. */
public final class SongMatchTest {
    public static void main(String[] args) {
        String original = SongMatch.key("Café Nights", "Singer; Friend");
        if (!original.equals(SongMatch.key("CAFE  NIGHTS", "Singer, Friend"))
                || original.equals(SongMatch.key("Cafe Nights (Live)", "Singer, Friend"))
                || original.equals(SongMatch.key("Cafe Nights", "Another artist"))
                || SongMatch.key("Song", "Unknown artist") != null
                || !SongMatch.sameLength(203010, 203055)
                || SongMatch.sameLength(203010, 205000)
                || SongMatch.sameLength(0, 0)) throw new AssertionError("match");
        TrackInfo sent = new TrackInfo("key", "Song", "Artist", "", "flac", 200000, 4096, false)
                .fromPerson("Haseeb");
        TrackInfo received = TrackInfo.from(sent.into(new Msg("track")));
        if (!received.sharedBy.equals("Haseeb")) throw new AssertionError("sender");
        System.out.println("Song matching and sender name passed");
    }
}
