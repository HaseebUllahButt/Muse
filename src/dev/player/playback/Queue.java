package dev.player.playback;

import dev.player.library.Song;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Play order plus the original order (to undo shuffle). Not thread safe; main thread only. */
final class Queue {
    final ArrayList<Song> original = new ArrayList<>();
    final ArrayList<Song> order = new ArrayList<>();
    int index = -1;
    boolean shuffle;
    int repeat = Player.REPEAT_OFF;
    private final Random random = new Random();

    void set(List<Song> list, int start) {
        original.clear();
        original.addAll(list);
        order.clear();
        order.addAll(list);
        index = list.isEmpty() ? -1 : Math.max(0, Math.min(start, list.size() - 1));
        if (shuffle) reshuffle();
    }

    Song current() { return index >= 0 && index < order.size() ? order.get(index) : null; }

    void setShuffle(boolean on) {
        if (on == shuffle) return;
        shuffle = on;
        if (on) { reshuffle(); return; }
        Song cur = current();
        order.clear();
        order.addAll(original);
        index = Math.max(indexOf(original, cur), order.isEmpty() ? -1 : 0);
    }

    /** Shuffles everything; the current song moves to the front. */
    private void reshuffle() {
        Song cur = current();
        order.clear();
        order.addAll(original);
        if (cur != null) order.remove(indexOf(order, cur));
        Collections.shuffle(order, random);
        if (cur != null) order.add(0, cur);
        index = order.isEmpty() ? -1 : 0;
    }

    /** Next index; byUser wraps at the end, auto-advance wraps only with repeat all. -1 = stop. */
    int nextIndex(boolean byUser) {
        if (order.isEmpty()) return -1;
        int i = index + 1;
        if (i < order.size()) return i;
        return byUser || repeat == Player.REPEAT_ALL ? 0 : -1;
    }

    int prevIndex() {
        if (order.isEmpty()) return -1;
        return index > 0 ? index - 1 : order.size() - 1;
    }

    void move(int from, int to) {
        Song s = order.remove(from);
        order.add(to, s);
        if (!shuffle) { original.remove(from); original.add(to, s); }
        if (from == index) index = to;
        else if (from < index && to >= index) index--;
        else if (from > index && to <= index) index++;
    }

    /** Removes one item; returns true if it was the current song. */
    boolean remove(int i) {
        Song s = order.remove(i);
        if (shuffle) original.remove(indexOf(original, s)); else original.remove(i);
        if (i < index) { index--; return false; }
        if (i > index) return false;
        if (index >= order.size()) index = order.isEmpty() ? -1 : 0;
        return true;
    }

    void insertNext(Song s) {
        if (order.isEmpty()) { original.add(s); order.add(s); index = 0; return; }
        int oi = shuffle ? indexOf(original, current()) : index;
        original.add(oi + 1, s);
        order.add(index + 1, s);
    }

    /** Index by identity, so duplicates of the same song stay distinct. */
    private static int indexOf(List<Song> list, Song s) {
        for (int i = 0; i < list.size(); i++) if (list.get(i) == s) return i;
        return -1;
    }
}
