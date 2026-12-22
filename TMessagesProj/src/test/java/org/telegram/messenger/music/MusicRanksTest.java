package org.telegram.messenger.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Ported from the ordering tests in the web prototype's tests/unit.test.js. */
public class MusicRanksTest {

    private static final class Item implements MusicRanks.Ranked {
        final String id;
        String rank;

        Item(String id, String rank) {
            this.id = id;
            this.rank = rank;
        }

        @Override
        public String getRank() {
            return rank;
        }

        @Override
        public String getRankId() {
            return id;
        }
    }

    @Test
    public void betweenReturnsARankStrictlyBetweenItsNeighbours() {
        final String a = MusicRanks.between(null, null);
        final String b = MusicRanks.between(a, null);
        final String mid = MusicRanks.between(a, b);
        assertTrue(a + " < " + mid, a.compareTo(mid) < 0);
        assertTrue(mid + " < " + b, mid.compareTo(b) < 0);
        final String first = MusicRanks.between(null, a);
        assertTrue(first + " < " + a, first.compareTo(a) < 0);
    }

    @Test
    public void twoThousandRandomInsertsKeepAStrictTotalOrder() {
        final Random rnd = new Random(42);
        final ArrayList<String> ranks = new ArrayList<>();
        ranks.add(MusicRanks.between(null, null));
        for (int i = 0; i < 2000; i++) {
            final int at = rnd.nextInt(ranks.size() + 1);
            final String before = at - 1 >= 0 ? ranks.get(at - 1) : null;
            final String after = at < ranks.size() ? ranks.get(at) : null;
            ranks.add(at, MusicRanks.between(before, after));
        }
        for (int i = 1; i < ranks.size(); i++) {
            assertTrue("rank " + (i - 1) + " < rank " + i, ranks.get(i - 1).compareTo(ranks.get(i)) < 0);
        }
        for (String rank : ranks) {
            assertFalse("no rank ends with 0: " + rank, rank.endsWith("0"));
        }
    }

    @Test
    public void afterAppendsIncreasingRanks() {
        final List<String> ranks = MusicRanks.after(null, 50);
        for (int i = 1; i < ranks.size(); i++) {
            assertTrue(ranks.get(i - 1).compareTo(ranks.get(i)) < 0);
        }
        final List<String> more = MusicRanks.after(ranks.get(ranks.size() - 1), 3);
        assertTrue(more.get(0).compareTo(ranks.get(ranks.size() - 1)) > 0);
    }

    @Test
    public void equalRanksFallBackToTheItemId() {
        final ArrayList<Item> items = new ArrayList<>(Arrays.asList(new Item("b", "V"), new Item("a", "V")));
        Collections.sort(items, MusicRanks.COMPARATOR);
        assertEquals("a", items.get(0).id);
        assertEquals("b", items.get(1).id);
    }

    @Test
    public void concurrentMovesByTwoMembersBothSurviveTheMerge() {
        final List<String> ranks = MusicRanks.after(null, 5);
        final ArrayList<Item> items = new ArrayList<>();
        final String[] ids = {"A", "B", "C", "D", "E"};
        for (int i = 0; i < ids.length; i++) {
            items.add(new Item(ids[i], ranks.get(i)));
        }
        // Both members start from the same snapshot.
        final String aRank = MusicRanks.forMove(items, 0, 2); // member 1: A goes right after C
        final String eRank = MusicRanks.forMove(items, 4, 1); // member 2: E goes right before B
        items.get(0).rank = aRank;
        items.get(4).rank = eRank;
        Collections.sort(items, MusicRanks.COMPARATOR);
        final StringBuilder order = new StringBuilder();
        for (Item item : items) {
            order.append(item.id);
        }
        assertEquals("EBCAD", order.toString());
    }

    @Test
    public void aMoveBetweenNeighboursWithoutRoomSaysSo() {
        final ArrayList<Item> items = new ArrayList<>(Arrays.asList(new Item("a", "F"), new Item("b", "V"), new Item("c", "V"), new Item("d", "k")));
        // Between two items with the same rank there is no rank to give.
        assertEquals(null, MusicRanks.forMove(items, 0, 1));
        assertEquals(null, MusicRanks.forMove(items, 3, 2));
        // Elsewhere in the same list there is.
        assertTrue(MusicRanks.forMove(items, 0, 3).compareTo("k") > 0);
        // A damaged rank gives none either, instead of an error.
        for (String broken : new String[]{"", "V0", "~", "é"}) {
            assertFalse(MusicRanks.isValid(broken));
            assertEquals(null, MusicRanks.forMove(new ArrayList<>(Arrays.asList(new Item("a", broken), new Item("b", "V"), new Item("c", "k"))), 2, 1));
        }
        assertFalse(MusicRanks.isValid(null));
        assertTrue(MusicRanks.isValid("V"));
    }

    @Test
    public void afreshRankedListIsInOrderWithRoomEverywhere() {
        for (int n : new int[]{0, 1, 2, 5, 61, 62, 63, 500, 3843, 3844, 5000}) {
            final List<String> ranks = MusicRanks.even(n);
            assertEquals(n, ranks.size());
            for (int i = 0; i < n; i++) {
                final String rank = ranks.get(i);
                assertTrue(rank, MusicRanks.isValid(rank));
                assertTrue("short: " + rank, rank.length() <= 4);
                final String before = i == 0 ? null : ranks.get(i - 1);
                if (before != null) {
                    assertTrue(before + " < " + rank, before.compareTo(rank) < 0);
                }
                final String mid = MusicRanks.between(before, rank);
                assertTrue(mid.compareTo(rank) < 0 && (before == null || before.compareTo(mid) < 0));
            }
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void reversedNeighboursAreRejected() {
        final List<String> ranks = MusicRanks.after(null, 2);
        MusicRanks.between(ranks.get(1), ranks.get(0));
    }
}
