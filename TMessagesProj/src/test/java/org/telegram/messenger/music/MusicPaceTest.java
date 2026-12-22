/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MusicPaceTest {

    private static final long TICK = 17;

    private final MusicPace pace = new MusicPace();
    private long now = 5000;
    private double position;
    private int steadyTimes;

    /** The player reports its position for a while; the music moves or stands still. */
    private void run(long ms, boolean moves) {
        for (long end = now + ms; now < end; ) {
            now += TICK;
            if (moves) {
                position += TICK / 1000.0;
            }
            if (pace.onProgress(position, now)) {
                steadyTimes++;
            }
        }
    }

    private void move(int kind, double to, long lagMs) {
        position = to;
        pace.onMove(kind, now);
        run(lagMs, false);
    }

    @Test
    public void learnsHowLongASongTakesToStart() {
        assertEquals(0.3, pace.lag(MusicPace.START), 0.001);
        move(MusicPace.START, 0, 900);
        run(2000, true);
        // One slow start says little: it may have waited for the network.
        assertEquals(0.3, pace.lag(MusicPace.START), 0.001);
        move(MusicPace.START, 40, 1000);
        run(2000, true);
        assertEquals(0.9, pace.lag(MusicPace.START), 0.05);
        move(MusicPace.START, 40, 100);
        run(2000, true);
        assertEquals(0.1, pace.lag(MusicPace.START), 0.05);
        // The other kinds are measured on their own.
        assertEquals(0.15, pace.lag(MusicPace.SEEK), 0.001);
        assertEquals(3, steadyTimes);
    }

    @Test
    public void saysOnceWhenThePositionIsExact() {
        move(MusicPace.SEEK, 12, 200);
        assertFalse(pace.isSteady());
        run(600, true);
        assertFalse(pace.isSteady());
        run(200, true);
        assertTrue(pace.isSteady());
        run(5000, true);
        assertEquals(1, steadyTimes);
        // Moved again: not exact until it goes on from there.
        pace.onMove(MusicPace.SEEK, now);
        assertFalse(pace.isSteady());
    }

    @Test
    public void tellsHowMuchLaterTheMusicStarts() {
        pace.onMove(MusicPace.START, now);
        assertEquals(0.3, pace.ahead(now), 0.001);
        assertEquals(0.2, pace.ahead(now + 100), 0.001);
        assertEquals(0, pace.ahead(now + 2000), 0.001);
        run(100, false);
        run(50, true);
        assertEquals(0, pace.ahead(now), 0.001);
    }

    @Test
    public void aSongThatWaitsForTheNetworkIsNotMeasured() {
        move(MusicPace.START, 0, 100);
        run(300, true);
        run(3000, false);
        run(2000, true);
        assertEquals(1, steadyTimes);
        assertTrue(pace.isSteady());
        move(MusicPace.START, 0, 5000);
        run(2000, true);
        assertEquals(2, steadyTimes);
        assertEquals(0.3, pace.lag(MusicPace.START), 0.001);
        // It stops in the middle: its position has to be checked again once it goes on.
        run(1000, false);
        assertFalse(pace.isSteady());
        run(1000, true);
        assertEquals(3, steadyTimes);
    }

    @Test
    public void aPauseIsNoLag() {
        move(MusicPace.START, 0, 100);
        run(2000, true);
        pace.onPause();
        assertTrue(pace.isPaused());
        assertFalse(pace.isSteady());
        run(10000, false);
        // Moved while it is paused: nothing goes on yet.
        pace.onMove(MusicPace.SEEK, now);
        assertTrue(pace.isPaused());
        assertEquals(0, pace.ahead(now), 0.001);
        run(1000, false);
        move(MusicPace.RESUME, 70, 50);
        run(2000, true);
        assertFalse(pace.isPaused());
        assertEquals(2, steadyTimes);
        assertEquals(0.15, pace.lag(MusicPace.SEEK), 0.001);
        assertEquals(0.05, pace.lag(MusicPace.RESUME), 0.03);
    }
}
