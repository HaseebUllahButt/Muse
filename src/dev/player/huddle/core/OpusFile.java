package dev.player.huddle.core;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/** Huddle audio requests. A song's lookup key stays the same across encodings. */
public final class OpusFile {
    private OpusFile() {}

    // High-rate FLAC can take several minutes on older phones.
    public static final int PREPARE_MS = 360_000;
    public static final String NORMAL = "opus", COMPACT = "small";

    public static boolean audio(String what) {
        return NORMAL.equals(what) || COMPACT.equals(what);
    }

    // Check the first Ogg packet. Earlier versions sometimes put FLAC data in .opus files.
    public static boolean hasHeader(File f) {
        if (f == null || f.length() < 47) return false;
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            if (in.readInt() != 0x4f676753 || in.readUnsignedByte() != 0) return false; // OggS
            if (in.skipBytes(21) != 21) return false;
            int segments = in.readUnsignedByte();
            return segments > 0 && in.skipBytes(segments) == segments
                    && in.readLong() == 0x4f70757348656164L; // OpusHead
        } catch (IOException e) {
            return false;
        }
    }
}
