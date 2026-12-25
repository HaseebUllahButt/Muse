package dev.player.huddle.core;

/**
 * Chooses how to open the microphone over the phone's own speaker. Some phones rebuild their
 * speaker sound to cancel echo. That delays the first word by 0.3 s and stops the music.
 * After two slow starts, use the plain microphone. If it is slow too, return to echo cancelling.
 */
public final class MicStart {
    /** Phones that open normally need 26 to 127 ms. Slow phones need 263 to 408 ms. */
    static final int SLOW_MS = 200;
    private static final int ECHO = 0, ECHO_SLOW = 1, PLAIN = 2, PLAIN_SLOW = 3, ECHO_ALWAYS = 4;
    private int state;

    public MicStart(int saved) { state = saved >= ECHO && saved <= ECHO_ALWAYS ? saved : ECHO; }

    /** True: open without echo cancelling, and mute this phone's own music while it records. */
    public synchronized boolean plain() { return state == PLAIN || state == PLAIN_SLOW; }

    /** Two slow starts in a row change the choice, so one busy moment does not. */
    public synchronized int opened(boolean plain, long ms) {
        if (plain != plain() || state == ECHO_ALWAYS) return state;
        if (plain) state = ms <= SLOW_MS ? PLAIN : state == PLAIN ? PLAIN_SLOW : ECHO_ALWAYS;
        else state = ms <= SLOW_MS ? ECHO : state == ECHO ? ECHO_SLOW : PLAIN;
        return state;
    }
}
