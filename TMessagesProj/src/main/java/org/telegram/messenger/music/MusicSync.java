/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import java.util.List;

/**
 * Listening Together sync math, a direct port of the pure functions in {@code src/domain/collab.js}.
 * <p>
 * A session holds one authoritative clock {@code (key, position, playing, at)}: the playlist item {@code key} was at
 * {@code position} seconds at server time {@code at}. Every listener derives the expected position from it, so joining
 * late, or rejoining after listening alone, lands exactly where the others are. The server only relays the clock;
 * each listener streams the songs as usual.
 */
public final class MusicSync {

    private MusicSync() {
    }

    /** The session clock. {@code at} is in milliseconds of server time, {@code position} in seconds. */
    public static final class Clock {
        public final String key;
        public final double position;
        public final boolean playing;
        public final long at;

        public Clock(String key, double position, boolean playing, long at) {
            this.key = key;
            this.position = position;
            this.playing = playing;
            this.at = at;
        }
    }

    /** One playlist item in playlist order. */
    public static final class Entry {
        public final String key;
        public final double duration;

        public Entry(String key, double duration) {
            this.key = key;
            this.duration = duration;
        }
    }

    public static final class Position {
        public final String key;
        public final int index;
        public final double position;

        public Position(String key, int index, double position) {
            this.key = key;
            this.index = index;
            this.position = position;
        }
    }

    /**
     * Where a session is at {@code nowMs}. Playback loops over the playlist like a party queue. An item that is no
     * longer in the playlist falls back to the start of the queue. Returns null without a clock or without items.
     */
    public static Position positionAt(Clock clock, long nowMs, List<Entry> order) {
        if (clock == null || order == null || order.isEmpty()) {
            return null;
        }
        int index = -1;
        for (int i = 0; i < order.size(); i++) {
            if (order.get(i).key.equals(clock.key)) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            index = 0;
        }
        final double[] offsets = new double[order.size()];
        double total = 0;
        for (int i = 0; i < order.size(); i++) {
            offsets[i] = total;
            total += Math.max(0, order.get(i).duration);
        }
        if (total <= 0) {
            return new Position(order.get(index).key, index, 0);
        }
        final double elapsed = clock.playing ? Math.max(0, (nowMs - clock.at) / 1000.0) : 0;
        double absolute = offsets[index] + Math.max(0, clock.position) + elapsed;
        absolute = ((absolute % total) + total) % total;
        int i = order.size() - 1;
        while (i > 0 && offsets[i] > absolute) {
            i--;
        }
        return new Position(order.get(i).key, i, absolute - offsets[i]);
    }

    /**
     * How far the session is ahead of a phone that is at {@code position} of the clock's own song, in seconds. By its
     * length in the tags that song can be over while its last moment is still heard, so this does not look at the songs
     * after it as {@link #positionAt} does. But the playlist plays round and round: whole rounds do not count.
     */
    public static double gap(Clock clock, long nowMs, List<Entry> order, double position) {
        double total = 0;
        for (int i = 0; i < order.size(); i++) {
            total += Math.max(0, order.get(i).duration);
        }
        final double gap = clock.position + (clock.playing ? Math.max(0, (nowMs - clock.at) / 1000.0) : 0) - position;
        return total > 0 ? gap - total * Math.rint(gap / total) : gap;
    }

    /**
     * Whether a phone playing {@code currentKey} is only a moment ahead of the session: its song ended by itself and the
     * next one began, while the session's clock is still in the last {@code toleranceSec} of that song. Song lengths in
     * the tags are whole seconds and real files end a little earlier or later, so this happens at most song changes, on
     * some phone. Such a phone waits for the session to catch up instead of jumping back. A session that is paused does
     * not catch up: then the phone goes back.
     */
    public static boolean isJustAhead(boolean playing, List<Entry> order, Position target, String currentKey, double toleranceSec) {
        if (!playing || order == null || target == null || currentKey == null || order.size() < 2 || target.index < 0 || target.index >= order.size()) {
            return false;
        }
        final Entry song = order.get(target.index);
        final Entry next = order.get((target.index + 1) % order.size());
        return next.key.equals(currentKey) && !song.key.equals(currentKey) && song.duration - target.position <= toleranceSec;
    }

    /**
     * The state a press sends, {@code mine}, made newer than the state it changes: the newest one wins on every phone,
     * and the phone that set the last one can have a clock slightly ahead of this one. A state from much further in the
     * future comes from a clock that is plainly wrong, and is left to time.
     */
    public static Clock newerThan(Clock mine, long newestAt, long maxAheadMs) {
        if (mine == null || mine.at > newestAt || newestAt - mine.at > maxAheadMs) {
            return mine;
        }
        final long at = newestAt + 1;
        return new Clock(mine.key, mine.playing ? mine.position + (at - mine.at) / 1000.0 : mine.position, mine.playing, at);
    }

    /** Nothing to do. */
    public static final int OWN_NOTHING = 0;
    /** The user's own control: everyone follows. */
    public static final int OWN_TELL = 1;
    /** Paused by an interruption: only this phone waits, the others go on. */
    public static final int OWN_HOLD = 2;
    /** Paused by an interruption with nobody else listening: the session waits too. */
    public static final int OWN_HOLD_ALONE = 3;
    /** Playing again after an interruption: go to where the others are. */
    public static final int OWN_RETURN = 4;
    /** Playing again after an interruption, and the session is paused: it goes on for everyone from there. */
    public static final int OWN_GO_ON = 5;

    /**
     * What a phone in a session does when its own player pauses, goes on or starts a song. A call, headphones pulled out
     * or another app's sound pauses that phone and not the session: it changes nothing for the others until it plays
     * again, and then goes to where they are.
     *
     * @param held            this phone waits after such an interruption
     * @param paused          its player is paused now
     * @param byInterruption  the player just stopped or went on by itself, not because the user pressed something
     * @param othersListening somebody else is in the session
     * @param sessionPlaying  the session plays
     * @param sessionMine     this user controlled the session last (or there is no session state yet)
     */
    public static int onOwnPlayback(boolean held, boolean paused, boolean byInterruption, boolean othersListening, boolean sessionPlaying, boolean sessionMine) {
        if (held) {
            if (paused) {
                return OWN_NOTHING;
            }
            // Someone else paused the music for everyone in the meantime: it stays paused unless the user presses play.
            return sessionPlaying || byInterruption && !sessionMine ? OWN_RETURN : OWN_GO_ON;
        }
        if (byInterruption) {
            // Going on by itself without waiting: the user used a control here during the call, or joined during it.
            return !paused ? OWN_RETURN : othersListening ? OWN_HOLD : OWN_HOLD_ALONE;
        }
        return OWN_TELL;
    }

    /** How far a phone that follows may be from the session before it catches up, and how close it gets then, in seconds. */
    private static final double CATCH_UP_FROM = 0.12;
    private static final double CATCH_UP_TO = 0.03;
    private static final float CATCH_UP_RATE = 0.03f;

    /**
     * How fast a phone that follows plays, to get back to the others without a jump: a little faster when it is behind, a
     * little slower when it is ahead. It keeps that one rate until it is with them, since each change might be heard.
     *
     * @param rate   its rate now
     * @param drift  the session's position minus this phone's, in seconds
     */
    public static float catchUpRate(float rate, double drift) {
        final double from = rate == 1f ? CATCH_UP_FROM : CATCH_UP_TO;
        if (drift > from && rate >= 1f) {
            return 1f + CATCH_UP_RATE;
        }
        if (drift < -from && rate <= 1f) {
            return 1f - CATCH_UP_RATE;
        }
        return 1f;
    }

    public static final int ACTION_NONE = 0;
    public static final int ACTION_NUDGE = 1;
    public static final int ACTION_SEEK = 2;

    /** How a listener corrects its local position toward the session's. */
    public static final class Correction {
        public final int action;
        public final double drift;
        /** Playback rate to use until caught up; 1 unless {@link #ACTION_NUDGE}. */
        public final double rate;
        /** Where to seek, for {@link #ACTION_SEEK}. */
        public final double to;

        Correction(int action, double drift, double rate, double to) {
            this.action = action;
            this.drift = drift;
            this.rate = rate;
            this.to = to;
        }
    }

    /** Up to 80 ms: nothing. Up to 750 ms: change the rate by up to 5 %. Beyond: seek. */
    public static Correction driftCorrection(double local, double target) {
        return driftCorrection(local, target, 0.08, 0.75, 0.05);
    }

    public static Correction driftCorrection(double local, double target, double tolerance, double hardLimit, double maxRate) {
        final double drift = target - local;
        final double size = Math.abs(drift);
        if (size <= tolerance) {
            return new Correction(ACTION_NONE, drift, 1, local);
        }
        if (size >= hardLimit) {
            return new Correction(ACTION_SEEK, drift, 1, target);
        }
        final double rate = 1 + Math.max(-maxRate, Math.min(maxRate, drift / 4));
        return new Correction(ACTION_NUDGE, drift, rate, local);
    }

    /** One ping: when it was sent and received (local ms) and the server's time in between. */
    public static final class Sample {
        public final long sent;
        public final long server;
        public final long received;

        public Sample(long sent, long server, long received) {
            this.sent = sent;
            this.server = server;
            this.received = received;
        }
    }

    public static final class Offset {
        /** Server time minus local time, in ms. */
        public final double offset;
        /** Round trip of the sample used; {@link Double#POSITIVE_INFINITY} without a usable sample. */
        public final double rtt;

        Offset(double offset, double rtt) {
            this.offset = offset;
            this.rtt = rtt;
        }
    }

    /** NTP-style offset from ping samples, using the sample with the shortest round trip. */
    public static Offset estimateClockOffset(List<Sample> samples) {
        Offset best = null;
        if (samples != null) {
            for (Sample s : samples) {
                final double rtt = s.received - s.sent;
                if (rtt < 0) {
                    continue;
                }
                if (best == null || rtt < best.rtt) {
                    best = new Offset(s.server - (s.sent + s.received) / 2.0, rtt);
                }
            }
        }
        return best != null ? best : new Offset(0, Double.POSITIVE_INFINITY);
    }
}
