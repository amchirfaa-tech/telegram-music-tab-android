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
     * Whether a phone playing {@code currentKey} is only a moment ahead of the session: its song ended by itself and the
     * next one began, while the session's clock is still in the last {@code toleranceSec} of that song. Song lengths in
     * the tags are whole seconds and real files end a little earlier or later, so this happens at most song changes, on
     * some phone. Such a phone waits for the session to catch up instead of jumping back.
     */
    public static boolean isJustAhead(List<Entry> order, Position target, String currentKey, double toleranceSec) {
        if (order == null || target == null || currentKey == null || order.size() < 2 || target.index < 0 || target.index >= order.size()) {
            return false;
        }
        final Entry playing = order.get(target.index);
        final Entry next = order.get((target.index + 1) % order.size());
        return next.key.equals(currentKey) && !playing.key.equals(currentKey) && playing.duration - target.position <= toleranceSec;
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
