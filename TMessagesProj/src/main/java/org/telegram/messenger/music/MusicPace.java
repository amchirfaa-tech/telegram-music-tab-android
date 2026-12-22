/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

/**
 * How this phone's player gets going. A song that starts, goes on or is moved is heard a moment later, and how much later
 * differs from phone to phone. Listening together that matters: a phone that follows the others aims that much ahead, and
 * the one they follow tells them that its music starts that much later.
 * <p>
 * Times are in ms of the phone's timer, positions and lags in seconds.
 */
final class MusicPace {

    /** A song starts. */
    static final int START = 0;
    /** The song that plays is moved to another point. */
    static final int SEEK = 1;
    /** The song goes on after a pause. */
    static final int RESUME = 2;

    /** Once the music moves, the player needs about this long until its position is exact. */
    static final long STEADY_MS = 700;
    /** A position that does not change for this long: the song waits for the network. */
    static final long STALL_MS = 400;
    /** A start that takes longer than this waited for the network, which says nothing about the next one. */
    private static final double MAX_LAG = 1.5;

    /** The last lag of each kind, and the one to expect: the smaller of the last two, so that one slow start does not count. */
    private final double[] last = {0.3, 0.15, 0.1};
    private final double[] expected = last.clone();

    private int kind;
    private boolean measuring;
    private boolean paused;
    private boolean steady;
    private long movedAt;
    private long changedAt;
    /** When the music began to move after that; 0 while it does not. */
    private long movingSince;
    /** The first position the player reported after it was moved, and the latest; negative before there is one. */
    private double from = -1;
    private double position = -1;

    /** A song starts, is moved or goes on. */
    void onMove(int kind, long now) {
        if (kind == SEEK && paused) {
            return;
        }
        this.kind = kind;
        paused = false;
        measuring = true;
        movedAt = changedAt = now;
        restart();
    }

    void onPause() {
        paused = true;
        measuring = false;
        restart();
    }

    private void restart() {
        steady = false;
        movingSince = 0;
        from = position = -1;
    }

    /** Where the player is now. True once after each move, as soon as that is exact. */
    boolean onProgress(double at, long now) {
        if (paused) {
            return false;
        }
        if (position < 0) {
            from = position = at;
            changedAt = now;
            return false;
        }
        if (at != position) {
            if (movingSince == 0 && at > position) {
                movingSince = now;
            }
            position = at;
            changedAt = now;
        } else if (now - changedAt >= STALL_MS && movingSince != 0) {
            // It ran out of music on the way: what it takes to go on from there is the network's time.
            measuring = false;
            restart();
            return false;
        }
        if (steady || movingSince == 0 || now - movingSince < STEADY_MS) {
            return false;
        }
        steady = true;
        if (measuring) {
            measuring = false;
            final double lag = (now - movedAt) / 1000.0 - (at - from);
            if (lag >= 0 && lag <= MAX_LAG) {
                expected[kind] = Math.min(last[kind], lag);
                last[kind] = lag;
            }
        }
        return true;
    }

    boolean isPaused() {
        return paused;
    }

    /** Whether the music moves and the player's position can be trusted. */
    boolean isSteady() {
        return steady;
    }

    /** How long this phone takes from a move of that kind until the music goes on. */
    double lag(int kind) {
        return expected[kind];
    }

    /** How much longer it probably takes until the music goes on; 0 once it moves. */
    double ahead(long now) {
        return paused || !measuring || movingSince != 0 ? 0 : Math.max(0, expected[kind] - (now - movedAt) / 1000.0);
    }
}
