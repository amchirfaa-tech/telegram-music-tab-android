/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Library search across songs, playlists, artists and albums: token based and accent-insensitive, with word-start
 * matches ranked above substrings. A direct port of {@code src/domain/search.js} in the web prototype.
 */
public final class MusicSearch {

    private static final String WORD_BREAKS = "-–—(&.,'\"!?/";

    private MusicSearch() {
    }

    /** Lowercase, without accents and without surrounding spaces. */
    public static String normalize(CharSequence text) {
        if (text == null) {
            return "";
        }
        final String decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
        final StringBuilder sb = new StringBuilder(decomposed.length());
        for (int i = 0; i < decomposed.length(); i++) {
            final char c = decomposed.charAt(i);
            if (c < '̀' || c > 'ͯ') {
                sb.append(c);
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT).trim();
    }

    public static List<String> tokenize(CharSequence query) {
        final ArrayList<String> tokens = new ArrayList<>();
        for (String token : normalize(query).split("\\s+")) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static boolean isWordBreak(char c) {
        return Character.isWhitespace(c) || WORD_BREAKS.indexOf(c) >= 0;
    }

    /** 0 means no match: every token has to appear somewhere in {@code text}. */
    public static int matchScore(CharSequence text, List<String> tokens) {
        final String hay = normalize(text);
        if (hay.isEmpty() || tokens.isEmpty()) {
            return 0;
        }
        int score = 0;
        for (String token : tokens) {
            final int idx = hay.indexOf(token);
            if (idx < 0) {
                return 0;
            }
            score += idx == 0 || isWordBreak(hay.charAt(idx - 1)) ? 2 : 1;
        }
        final String phrase = String.join(" ", tokens);
        if (hay.equals(phrase)) {
            score += 4;
        } else if (hay.startsWith(phrase)) {
            score += 2;
        }
        return score;
    }

    /**
     * Score for a title with context, as the prototype does for songs and albums: a match in the title alone weighs
     * 1.5 times a match in the title with its artist (and album).
     */
    public static double titleScore(CharSequence title, CharSequence context, List<String> tokens) {
        final double own = matchScore(title, tokens) * 1.5;
        final double all = context == null ? 0 : matchScore(title + " " + context, tokens);
        return Math.max(own, all);
    }

    /** Sorted, merged {@code [start, end)} ranges of {@code text} that match any token, for highlighting. */
    public static List<int[]> matchRanges(CharSequence text, List<String> tokens) {
        final String hay = normalize(text);
        final ArrayList<int[]> ranges = new ArrayList<>();
        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            int from = 0;
            while ((from = hay.indexOf(token, from)) >= 0) {
                ranges.add(new int[]{from, from + token.length()});
                from += token.length();
            }
        }
        Collections.sort(ranges, (a, b) -> Integer.compare(a[0], b[0]));
        final ArrayList<int[]> merged = new ArrayList<>();
        for (int[] r : ranges) {
            final int[] last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && r[0] <= last[1]) {
                last[1] = Math.max(last[1], r[1]);
            } else {
                merged.add(new int[]{r[0], r[1]});
            }
        }
        return merged;
    }

    /** Something a search can score. */
    public interface Scorer<T> {
        double score(T item, List<String> tokens);
    }

    /** The items that match, best first; equal scores keep their original order. */
    public static <T> List<T> rank(List<T> items, List<String> tokens, Scorer<T> scorer, int limit) {
        final ArrayList<T> out = new ArrayList<>();
        if (tokens.isEmpty()) {
            return out;
        }
        final ArrayList<Object[]> scored = new ArrayList<>();
        for (T item : items) {
            final double score = scorer.score(item, tokens);
            if (score > 0) {
                scored.add(new Object[]{item, score});
            }
        }
        Collections.sort(scored, (a, b) -> Double.compare((Double) b[1], (Double) a[1]));
        for (int i = 0; i < scored.size() && i < limit; i++) {
            @SuppressWarnings("unchecked") final T item = (T) scored.get(i)[0];
            out.add(item);
        }
        return out;
    }
}
