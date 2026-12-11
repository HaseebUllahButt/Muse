package dev.player.art;

import java.util.Arrays;
import java.util.List;

/**
 * Laptop test for cover matching. Run:
 * javac -d /tmp/am src/dev/player/art/ArtMatch.java tests/dev/player/art/ArtMatchTest.java && java -cp /tmp/am dev.player.art.ArtMatchTest
 */
public final class ArtMatchTest {
    static int failures, checks;

    static ArtMatch.Candidate c(String t, String a, String al, int s) {
        return new ArtMatch.Candidate(t, a, al, s * 1000, "https://img/" + a + "/" + t);
    }

    static void expect(String name, ArtMatch.Candidate got, ArtMatch.Candidate want) {
        checks++;
        if (got != want) { failures++; System.out.println("FAIL " + name + ": got " + got + ", want " + want); }
    }

    public static void main(String[] args) {
        // Plain tagged song: exact match, feature list on the result.
        ArtMatch.Candidate chuppi = c("Chuppi", "Arpit Bala, sufr, Adil, A.O.D. & Angad Virk", "Keychain Laalu", 253);
        ArtMatch.Candidate chuppiInst = c("Chuppi (Instrumental Version)", "Arpit Bala, Adil", "Keychain Laalu", 253);
        expect("features", ArtMatch.pick("Chuppi", "Arpit Bala", null, 254_000, "Arpit Bala - Chuppi",
                Arrays.asList(chuppiInst, chuppi)), chuppi);
        // Instrumental only: no match.
        expect("instrumental", ArtMatch.pick("Chuppi", "Arpit Bala", null, 254_000, null,
                List.of(chuppiInst)), null);
        // Wrong artist: no match.
        expect("wrong artist", ArtMatch.pick("Alison", "Slowdive", null, 230_000, null,
                List.of(c("Alison", "Elvis Costello", "My Aim Is True", 203))), null);
        // Covers of the song: no match.
        expect("cover", ArtMatch.pick("Alison", "Slowdive", null, 230_000, null,
                List.of(c("Alison (Slowdive cover)", "Caleb Luther", "Haphazard", 177))), null);
        ArtMatch.Candidate alison = c("Alison", "Slowdive", "Souvlaki", 230);
        expect("slowdive", ArtMatch.pick("Alison", "Slowdive", "Souvlaki", 231_000, null,
                Arrays.asList(c("Allison (not slowdive)", "Bradley James", "x", 167), alison)), alison);
        // Length far off: no match.
        expect("length", ArtMatch.pick("Alison", "Slowdive", null, 400_000, null, List.of(alison)), null);
        // Remaster tails and "(From ...)" are ignored.
        ArtMatch.Candidate hc = c("Hotel California (2013 Remaster)", "Eagles", "Hotel California", 391);
        expect("remaster", ArtMatch.pick("Hotel California - 2013 Remaster", "Eagles", null, 390_000, null, List.of(hc)), hc);
        ArtMatch.Candidate woh = c("Woh Lamhe Woh Baatein (From \"Zeher\")", "Atif Aslam", "Zeher", 300);
        expect("from", ArtMatch.pick("Woh Lamhe Woh Baatein (From _Zeher_)",
                "Atif Aslam, Roop Kumar Rathod, Mithoon & Naresh Sharma", null, 301_000, null, List.of(woh)), woh);
        // Title and artist the wrong way round (untagged "Title - Artist" file).
        ArtMatch.Candidate smiths = c("There Is a Light That Never Goes Out", "The Smiths", "The Queen Is Dead", 244);
        expect("swapped", ArtMatch.pick("The Smiths", "There Is a Light That Never Goes Out (2008 Remaster)", null,
                245_000, null, List.of(smiths)), smiths);
        // No artist, one-word title: no match even if the length fits.
        expect("bare short title", ArtMatch.pick("Afsos", null, null, 200_000, "Afsos",
                List.of(c("Afsos", "Somebody", "x", 200))), null);
        // No artist, but the file name names the artist.
        ArtMatch.Candidate chan = c("Chan Kithan", "Ali Sethi", "Chan Kithan - Single", 290);
        expect("artist in name", ArtMatch.pick("Chan Kithan ｜ Ali Sethi (Official Music Video)", null, null, 300_000,
                "Chan Kithan ｜ Ali Sethi (Official Music Video)", List.of(chan)), chan);
        // No artist, two different artists fit: no match.
        expect("ambiguous", ArtMatch.pick("Fade Away Tonight", null, null, 200_000, "Fade Away Tonight",
                Arrays.asList(c("Fade Away Tonight", "A", "x", 200), c("Fade Away Tonight", "B", "y", 201))), null);
        // Accents and case.
        ArtMatch.Candidate bey = c("Déjà Vu", "Beyoncé", "B'Day", 240);
        expect("accents", ArtMatch.pick("deja vu", "BEYONCE", null, 240_000, null, List.of(bey)), bey);
        // YouTube channel names.
        expect("topic", ArtMatch.pick("Alison", "Slowdive - Topic", null, 231_000, null, List.of(alison)), alison);
        expect("vevo", ArtMatch.pick("Alison", "SlowdiveVEVO", null, 231_000, null, List.of(alison)), alison);
        System.out.println(checks - failures + "/" + checks + " passed");
        if (failures > 0) System.exit(1);
    }
}
