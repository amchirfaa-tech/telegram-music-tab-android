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
        assertTrue(MusicSync.isJustAhead(true, ORDER, nearEnd, "b", 3));
        // Further from the end, or a different song, or the same song: the phone is out of step and syncs.
        assertFalse(MusicSync.isJustAhead(true, ORDER, new MusicSync.Position("a", 0, 60), "b", 3));
        assertFalse(MusicSync.isJustAhead(true, ORDER, nearEnd, "c", 3));
        assertFalse(MusicSync.isJustAhead(true, ORDER, nearEnd, "a", 3));
        // The last song wraps around to the first, as the party queue does.
        assertTrue(MusicSync.isJustAhead(true, ORDER, new MusicSync.Position("c", 2, 29), "a", 3));
        // A one-song playlist always plays the same song: nothing to wait for.
        assertFalse(MusicSync.isJustAhead(true, Collections.singletonList(new MusicSync.Entry("a", 100)), nearEnd, "a", 3));
        assertFalse(MusicSync.isJustAhead(true, ORDER, null, "b", 3));
        assertFalse(MusicSync.isJustAhead(true, ORDER, new MusicSync.Position("a", 7, 99), "b", 3));
        // Someone paused right before the end of "a": the session stays there, so the phone goes back to it.
        assertFalse(MusicSync.isJustAhead(false, ORDER, nearEnd, "b", 3));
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
    public void aPressWinsOverAStateFromAClockSlightlyAhead() {
        final MusicSync.Clock press = new MusicSync.Clock("b", 10, true, 100_000);
        // Newer already: sent as it is.
        assertEquals(press, MusicSync.newerThan(press, 99_000, 10_000));
        // The other phone's clock is 3 s ahead: the press moves just past it, and so does the song's position.
        final MusicSync.Clock newer = MusicSync.newerThan(press, 103_000, 10_000);
        assertEquals(103_001, newer.at);
        assertEquals(13.001, newer.position, EPS);
        assertEquals("b", newer.key);
        assertTrue(newer.playing);
        // Two presses in the same millisecond still have an order, and a paused song does not move.
        final MusicSync.Clock paused = MusicSync.newerThan(new MusicSync.Clock("b", 10, false, 100_000), 100_000, 10_000);
        assertEquals(100_001, paused.at);
        assertEquals(10, paused.position, EPS);
        // A clock that is plainly wrong does not drag everyone's time along.
        assertEquals(press, MusicSync.newerThan(press, 200_000, 10_000));
        assertNull(MusicSync.newerThan(null, 1, 1));
    }

    @Test
    public void aCallOnOnePhoneDoesNotPauseTheOthers() {
        // A call pauses the phone while others listen: they are not told.
        assertEquals(MusicSync.OWN_HOLD, MusicSync.onOwnPlayback(false, true, true, true, true, true));
        assertEquals(MusicSync.OWN_HOLD, MusicSync.onOwnPlayback(false, true, true, true, true, false));
        // While it waits, nothing it does while paused goes out.
        assertEquals(MusicSync.OWN_NOTHING, MusicSync.onOwnPlayback(true, true, true, true, true, true));
        assertEquals(MusicSync.OWN_NOTHING, MusicSync.onOwnPlayback(true, true, false, true, true, true));
        // After the call the phone goes to where the others are, whether by itself or because the user pressed play.
        assertEquals(MusicSync.OWN_RETURN, MusicSync.onOwnPlayback(true, false, true, true, true, true));
        assertEquals(MusicSync.OWN_RETURN, MusicSync.onOwnPlayback(true, false, false, true, true, false));
        // With nobody else there the session waits for this phone, and goes on with it.
        assertEquals(MusicSync.OWN_HOLD_ALONE, MusicSync.onOwnPlayback(false, true, true, false, true, true));
        assertEquals(MusicSync.OWN_GO_ON, MusicSync.onOwnPlayback(true, false, true, false, false, true));
        // Someone paused the music for everyone during the call: hanging up does not start it, pressing play does.
        assertEquals(MusicSync.OWN_RETURN, MusicSync.onOwnPlayback(true, false, true, true, false, false));
        assertEquals(MusicSync.OWN_GO_ON, MusicSync.onOwnPlayback(true, false, false, true, false, false));
        // A control used during the call ended the wait: when the call ends, the phone still does what the session does.
        assertEquals(MusicSync.OWN_RETURN, MusicSync.onOwnPlayback(false, false, true, true, false, false));
        assertEquals(MusicSync.OWN_RETURN, MusicSync.onOwnPlayback(false, false, true, true, false, true));
        // The user's own pause and play are for everyone, as before.
        assertEquals(MusicSync.OWN_TELL, MusicSync.onOwnPlayback(false, true, false, true, true, true));
        assertEquals(MusicSync.OWN_TELL, MusicSync.onOwnPlayback(false, false, false, true, false, false));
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
    public void theGapIsWithinTheSongAndWholeRoundsDoNotCount() {
        final MusicSync.Clock clock = new MusicSync.Clock("a", 90, true, 1_000_000);
        // 5 s later the session is at 95: a phone at 93 is behind, one at 96 ahead.
        assertEquals(2, MusicSync.gap(clock, 1_005_000, ORDER, 93), EPS);
        assertEquals(-1, MusicSync.gap(clock, 1_005_000, ORDER, 96), EPS);
        // By its length in the tags the song is over, but its last moment is still heard here.
        assertEquals(0.5, MusicSync.gap(clock, 1_010_500, ORDER, 100), EPS);
        // A song about to start on the phone that leads, and a session that is paused.
        assertEquals(0, MusicSync.gap(clock, 999_800, ORDER, 90), EPS);
        assertEquals(10, MusicSync.gap(new MusicSync.Clock("a", 90, false, 1_000_000), 1_060_000, ORDER, 80), EPS);
        // The whole playlist (180 s) has played once more: the same place again.
        assertEquals(2, MusicSync.gap(clock, 1_185_000, ORDER, 93), EPS);
        // One song over and over: a phone that has just begun it again is a moment ahead, not a whole song behind.
        final List<MusicSync.Entry> one = Collections.singletonList(new MusicSync.Entry("a", 100));
        assertEquals(-0.7, MusicSync.gap(clock, 1_009_500, one, 0.2), EPS);
        // Lengths that are not known.
        assertEquals(2, MusicSync.gap(clock, 1_005_000, Collections.singletonList(new MusicSync.Entry("a", 0)), 93), EPS);
    }

    @Test
    public void aPhoneCatchesUpAtOneSteadyRate() {
        // With the others, or nearly: as it is.
        assertEquals(1f, MusicSync.catchUpRate(1f, 0), 0);
        assertEquals(1f, MusicSync.catchUpRate(1f, 0.1), 0);
        assertEquals(1f, MusicSync.catchUpRate(1f, -0.1), 0);
        final float faster = MusicSync.catchUpRate(1f, 0.3);
        final float slower = MusicSync.catchUpRate(1f, -0.3);
        assertTrue(faster > 1f && faster < 1.05f);
        assertTrue(slower < 1f && slower > 0.95f);
        // The same rate until it is really there, so that nothing changes in between.
        assertEquals(faster, MusicSync.catchUpRate(faster, 0.05), 0);
        assertEquals(slower, MusicSync.catchUpRate(slower, -0.05), 0);
        assertEquals(1f, MusicSync.catchUpRate(faster, 0.02), 0);
        assertEquals(1f, MusicSync.catchUpRate(slower, -0.02), 0);
        // Past the others already: normal speed first, never straight from one to the other.
        assertEquals(1f, MusicSync.catchUpRate(faster, -0.3), 0);
        assertEquals(1f, MusicSync.catchUpRate(slower, 0.3), 0);
        // From 0.4 s behind it is there in about a quarter of a minute.
        double behind = 0.4;
        float rate = 1f;
        int quarters = 0;
        while ((rate = MusicSync.catchUpRate(rate, behind)) != 1f) {
            behind -= (rate - 1) * 0.25;
            quarters++;
        }
        assertTrue(Math.abs(behind) <= 0.03);
        assertTrue(quarters * 0.25 < 15);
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
