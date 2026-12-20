package org.telegram.messenger.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Ported from the Listening Together sync tests in the web prototype's tests/unit.test.js. */
public class MusicSyncTest {

    private static final double EPS = 1e-6;

    private static final List<MusicSync.Entry> ORDER = Arrays.asList(
        new MusicSync.Entry("a", 100),
        new MusicSync.Entry("b", 50),
        new MusicSync.Entry("c", 30)
    );

    @Test
    public void aLateJoinerLandsWhereTheOthersAre() {
        final MusicSync.Position pos = MusicSync.positionAt(new MusicSync.Clock("a", 90, true, 0), 20_000, ORDER);
        assertEquals("b", pos.key);
        assertEquals(1, pos.index);
        assertEquals(10, pos.position, EPS);
    }

    @Test
    public void aPausedSessionDoesNotMove() {
        final MusicSync.Position pos = MusicSync.positionAt(new MusicSync.Clock("b", 12, false, 0), 600_000, ORDER);
        assertEquals("b", pos.key);
        assertEquals(1, pos.index);
        assertEquals(12, pos.position, EPS);
    }

    @Test
    public void thePartyQueueLoopsBackToTheFirstSong() {
        // 150 + 25 + 10 = 185, which is 5 s into the next loop
        final MusicSync.Position pos = MusicSync.positionAt(new MusicSync.Clock("c", 25, true, 0), 10_000, ORDER);
        assertEquals("a", pos.key);
        assertEquals(5, pos.position, EPS);
    }

    @Test
    public void anUnknownSongFallsBackToTheStartOfTheQueue() {
        final MusicSync.Position pos = MusicSync.positionAt(new MusicSync.Clock("gone", 3, false, 0), 0, ORDER);
        assertEquals("a", pos.key);
        assertEquals(0, pos.index);
        assertEquals(3, pos.position, EPS);
        assertNull(MusicSync.positionAt(null, 0, ORDER));
        assertNull(MusicSync.positionAt(new MusicSync.Clock("a", 0, true, 0), 0, Collections.emptyList()));
    }

    @Test
    public void aPhoneAMomentAheadWaitsForTheSession() {
        // "a" is 100 s long. The session is 1.5 s from its end; a phone whose copy of "a" already ended plays "b".
        final MusicSync.Position nearEnd = new MusicSync.Position("a", 0, 98.5);
        assertTrue(MusicSync.isJustAhead(ORDER, nearEnd, "b", 3));
        // Further from the end, or a different song, or the same song: the phone is out of step and syncs.
        assertFalse(MusicSync.isJustAhead(ORDER, new MusicSync.Position("a", 0, 60), "b", 3));
        assertFalse(MusicSync.isJustAhead(ORDER, nearEnd, "c", 3));
        assertFalse(MusicSync.isJustAhead(ORDER, nearEnd, "a", 3));
        // The last song wraps around to the first, as the party queue does.
        assertTrue(MusicSync.isJustAhead(ORDER, new MusicSync.Position("c", 2, 29), "a", 3));
        // A one-song playlist always plays the same song: nothing to wait for.
        assertFalse(MusicSync.isJustAhead(Collections.singletonList(new MusicSync.Entry("a", 100)), nearEnd, "a", 3));
        assertFalse(MusicSync.isJustAhead(ORDER, null, "b", 3));
        assertFalse(MusicSync.isJustAhead(ORDER, new MusicSync.Position("a", 7, 99), "b", 3));
    }

    @Test
    public void oddClocksStillLandOnASong() {
        // Songs of unknown length, a negative position, a clock from the future or far away: always a place in range.
        final List<MusicSync.Entry> unknown = Arrays.asList(new MusicSync.Entry("a", 0), new MusicSync.Entry("b", -10));
        final MusicSync.Position silent = MusicSync.positionAt(new MusicSync.Clock("b", 30, true, 0), 1_000_000, unknown);
        assertEquals("b", silent.key);
        assertEquals(0, silent.position, EPS);

        final MusicSync.Position future = MusicSync.positionAt(new MusicSync.Clock("a", -50, true, 5_000_000), 0, ORDER);
        assertEquals("a", future.key);
        assertEquals(0, future.position, EPS);

        final MusicSync.Position far = MusicSync.positionAt(new MusicSync.Clock("c", 1e12, true, 0), Long.MAX_VALUE, ORDER);
        assertTrue(far.index >= 0 && far.index < ORDER.size());
        assertEquals(ORDER.get(far.index).key, far.key);
        assertTrue(far.position >= 0 && far.position <= ORDER.get(far.index).duration);
    }

    @Test
    public void driftIsIgnoredNudgedOrCorrectedWithASeek() {
        assertEquals(MusicSync.ACTION_NONE, MusicSync.driftCorrection(10, 10.05).action);
        final MusicSync.Correction ahead = MusicSync.driftCorrection(10, 10.3);
        assertEquals(MusicSync.ACTION_NUDGE, ahead.action);
        assertEquals(1.05, ahead.rate, EPS);
        assertEquals(0.95, MusicSync.driftCorrection(10.3, 10).rate, EPS);
        final MusicSync.Correction far = MusicSync.driftCorrection(10, 12);
        assertEquals(MusicSync.ACTION_SEEK, far.action);
        assertEquals(12, far.to, EPS);
    }

    @Test
    public void theClockOffsetComesFromTheFastestRoundTrip() {
        final MusicSync.Offset offset = MusicSync.estimateClockOffset(Arrays.asList(
            new MusicSync.Sample(0, 1050, 100),
            new MusicSync.Sample(200, 1230, 240),
            new MusicSync.Sample(500, 900, 400) // impossible sample, ignored
        ));
        assertEquals(40, offset.rtt, EPS);
        assertEquals(1010, offset.offset, EPS);
        final MusicSync.Offset none = MusicSync.estimateClockOffset(Collections.emptyList());
        assertEquals(0, none.offset, EPS);
        assertEquals(Double.POSITIVE_INFINITY, none.rtt, 0);
    }
}
