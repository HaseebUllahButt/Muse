package dev.player.ui;

import java.text.Normalizer;

/** Pure letter-bar maths: section of a title ("0", A-Z, "#"), first row per section and touch slot mapping. */
final class LibSections {
    private LibSections() {}

    /** Number of letter sections: "0", A to Z, "#". */
    static final int COUNT = 28;
    /** Section labels in bar order. */
    static final String[] LABELS = new String[COUNT];
    static {
        LABELS[0] = "0";
        for (int i = 0; i < 26; i++) LABELS[i + 1] = String.valueOf((char) ('A' + i));
        LABELS[27] = "#";
    }

    /** Section of a title: 0 for digits, 1..26 for A..Z (accents folded), 27 for anything else or empty. */
    static int sectionOf(CharSequence title) {
        if (title == null || title.length() == 0) return 27;
        char c = title.charAt(0);
        if (c >= '0' && c <= '9') return 0;
        if (c > 127 && Character.isLetter(c)) {
            String n = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD);
            if (n.length() > 0) c = n.charAt(0);
        }
        c = Character.toUpperCase(c);
        if (c >= 'A' && c <= 'Z') return 1 + (c - 'A');
        return 27;
    }

    /** First row index for each section, or -1 when the section is empty. Rows with section < 0 are skipped. */
    static int[] firstRows(int[] sectionOfRow) {
        int[] first = new int[COUNT];
        java.util.Arrays.fill(first, -1);
        for (int i = 0; i < sectionOfRow.length; i++) {
            int s = sectionOfRow[i];
            if (s >= 0 && s < COUNT && first[s] < 0) first[s] = i;
        }
        return first;
    }

    /** Row to jump to for a section: its first row, else the next filled section, else the previous one, else -1. */
    static int resolve(int[] first, int section) {
        if (section < 0) section = 0;
        if (section >= COUNT) section = COUNT - 1;
        for (int s = section; s < COUNT; s++) if (first[s] >= 0) return first[s];
        for (int s = section - 1; s >= 0; s--) if (first[s] >= 0) return first[s];
        return -1;
    }

    /** True when sections never go backwards (the list is sorted by title). Rows with section < 0 are skipped. */
    static boolean sorted(int[] sectionOfRow) {
        int last = -1;
        for (int s : sectionOfRow) {
            if (s < 0) continue;
            if (s < last) return false;
            last = s;
        }
        return true;
    }

    /** Slot index (0..slots-1) for a touch at y on a bar spanning top..bottom; clamped. */
    static int slotAt(float y, float top, float bottom, int slots) {
        float h = bottom - top;
        if (h <= 0 || slots <= 0) return 0;
        int i = (int) Math.floor((y - top) / (h / slots));
        return i < 0 ? 0 : i >= slots ? slots - 1 : i;
    }
}
