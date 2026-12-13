package org.telegram.messenger.music;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Ported from the search tests in the web prototype's tests/unit.test.js. */
public class MusicSearchTest {

    @Test
    public void tokensAreLowercasedAndAccentFree() {
        assertEquals(Arrays.asList("cafe", "party"), MusicSearch.tokenize("  Café   PARTY "));
        assertEquals("cafe unicode", MusicSearch.normalize("  Café Ünïcode "));
        assertTrue(MusicSearch.tokenize("   ").isEmpty());
    }

    @Test
    public void wordStartsRankAboveSubstringsAndEveryTokenMustMatch() {
        assertTrue(MusicSearch.matchScore("Party Crew", Collections.singletonList("par"))
            > MusicSearch.matchScore("Departure", Collections.singletonList("par")));
        assertEquals(0, MusicSearch.matchScore("Today's Party", Arrays.asList("party", "xyz")));
        assertTrue(MusicSearch.matchScore("Golden Hour", Arrays.asList("golden", "hour"))
            > MusicSearch.matchScore("Golden Hour Remix", Arrays.asList("golden", "hour")));
    }

    @Test
    public void highlightRangesMergeAndSort() {
        final List<int[]> ranges = MusicSearch.matchRanges("Golden Hour", Arrays.asList("go", "hour"));
        assertEquals(2, ranges.size());
        assertArrayEquals(new int[]{0, 2}, ranges.get(0));
        assertArrayEquals(new int[]{7, 11}, ranges.get(1));
        final List<int[]> overlapping = MusicSearch.matchRanges("aaaa", Arrays.asList("aa", "a"));
        assertEquals(1, overlapping.size());
        assertArrayEquals(new int[]{0, 4}, overlapping.get(0));
    }

    @Test
    public void titleMatchesWeighMoreThanContextMatches() {
        final List<String> tokens = MusicSearch.tokenize("alicia");
        final double bySinger = MusicSearch.titleScore("Golden Hour", "Alicia", tokens);
        final double byTitle = MusicSearch.titleScore("Alicia", "Someone Else", tokens);
        assertTrue(bySinger > 0);
        assertTrue(byTitle > bySinger);
    }

    @Test
    public void rankKeepsOnlyMatchesBestFirst() {
        final List<String> titles = Arrays.asList("Departure", "Party Crew", "Golden Hour", "Party");
        final List<String> found = MusicSearch.rank(titles, MusicSearch.tokenize("par"), (title, tokens) -> MusicSearch.matchScore(title, tokens), 10);
        // "Party Crew" and "Party" tie (word start + prefix) and keep their order; "Departure" only has a substring.
        assertEquals(Arrays.asList("Party Crew", "Party", "Departure"), found);
        assertEquals(Collections.singletonList("Party"), MusicSearch.rank(titles, MusicSearch.tokenize("party"), (title, tokens) -> MusicSearch.matchScore(title, tokens), 1));
        assertTrue(MusicSearch.rank(titles, MusicSearch.tokenize(" "), (title, tokens) -> 1, 10).isEmpty());
    }
}
