package dev.player.playback;

/** Where the first decoded sample after a jump belongs in the song. */
final class JumpTime {
    private JumpTime() {}

    /**
     * Android removes the encoder's silent start again after every jump, not only at the start of a song.
     * The first sample is therefore later in the song than the time of its packet.
     *
     * @param packetUs time of the packet after the jump
     * @param openUs time of the very first packet. M4A files count their silent start as negative time.
     * @param preSkip Opus silent start in 48 kHz samples, or 0 for other formats
     */
    static long firstSampleUs(long packetUs, long openUs, int preSkip) {
        if (packetUs <= openUs) return 0;
        return packetUs - Math.min(0, openUs) + preSkip * 1_000_000L / 48000;
    }

    /** Reads the silent start from the Opus header. */
    static int preSkip(java.nio.ByteBuffer head) {
        if (head == null || head.limit() < 12) return 0;
        for (int i = 0; i < 8; i++) if (head.get(i) != "OpusHead".charAt(i)) return 0;
        return (head.get(10) & 0xff) | (head.get(11) & 0xff) << 8;
    }
}
