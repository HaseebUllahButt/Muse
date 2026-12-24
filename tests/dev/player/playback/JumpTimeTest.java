package dev.player.playback;

import java.nio.ByteBuffer;

/** Expected values were measured on Android 11 through 16 by comparing decoded audio after a jump. */
public final class JumpTimeTest {
    private static void check(long actual, long expected) {
        if (actual != expected) throw new AssertionError(actual + " instead of " + expected);
    }

    public static void main(String[] args) {
        // M4A with 2048 silent samples at 44.1 kHz: always 46.4 ms later than its packet time.
        check(JumpTime.firstSampleUs(-46439, -46439, 0), 0);
        check(JumpTime.firstSampleUs(0, -46439, 0), 46439);
        check(JumpTime.firstSampleUs(41_000_000, -46439, 0), 41_046_439);
        // Opus: 312 samples, or 6.5 ms. A jump back to the first packet has no offset.
        check(JumpTime.firstSampleUs(0, 0, 312), 0);
        check(JumpTime.firstSampleUs(20_000_000, 0, 312), 20_006_500);
        // The first packet can report the end time of its page.
        check(JumpTime.firstSampleUs(168_291, 168_291, 312), 0);
        // FLAC has no silent start. -1 means the jump passed the end.
        check(JumpTime.firstSampleUs(20_000_000, 0, 0), 20_000_000);
        check(JumpTime.firstSampleUs(-1, 0, 0), 0);
        ByteBuffer head = ByteBuffer.wrap(new byte[19]);
        head.put("OpusHead".getBytes()).put((byte) 1).put((byte) 2).put((byte) 0x38).put((byte) 1).rewind();
        check(JumpTime.preSkip(head), 312);
        check(JumpTime.preSkip(null), 0);
        check(JumpTime.preSkip(ByteBuffer.allocate(19)), 0);
        System.out.println("Song position after a jump in M4A, Opus and FLAC passed");
    }
}
