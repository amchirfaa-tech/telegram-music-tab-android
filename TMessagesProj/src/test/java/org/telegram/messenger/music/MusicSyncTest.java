package org.telegram.messenger.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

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
