/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Fractional indexing for playlist order.
 * <p>
 * Every playlist item carries a {@code rank} string. Moving or inserting an item only assigns it a new rank between
 * its neighbours, so concurrent edits from different members never rewrite each other's positions: the server stores
 * ranks, and equal ranks are ordered by item id. A direct port of {@code src/domain/ordering.js} in the web prototype.
 */
public final class MusicRanks {

    public static final String DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";

    /** Anything with a rank and a stable id, such as a playlist item. */
    public interface Ranked {
        String getRank();

        String getRankId();
    }

    public static final Comparator<Ranked> COMPARATOR = MusicRanks::compare;

    private MusicRanks() {
    }

    private static String tail(String s, int from) {
        return from >= s.length() ? "" : s.substring(from);
    }

    private static String midpoint(String a, String b) {
        if (b != null && a.compareTo(b) >= 0) {
            throw new IllegalArgumentException("rank order violated: \"" + a + "\" >= \"" + b + "\"");
        }
        if (a.endsWith("0") || (b != null && b.endsWith("0"))) {
            throw new IllegalArgumentException("rank must not end with \"0\"");
        }
        if (b != null) {
            int n = 0;
            while (n < b.length() && (n < a.length() ? a.charAt(n) : '0') == b.charAt(n)) {
                n++;
            }
            if (n > 0) {
                return b.substring(0, n) + midpoint(tail(a, n), tail(b, n));
            }
        }
        final int da = a.isEmpty() ? 0 : DIGITS.indexOf(a.charAt(0));
        final int db = b != null ? DIGITS.indexOf(b.charAt(0)) : DIGITS.length();
        if (db - da > 1) {
            return String.valueOf(DIGITS.charAt((int) Math.round((da + db) / 2.0)));
        }
        if (b != null && b.length() > 1) {
            return b.substring(0, 1);
        }
        return DIGITS.charAt(da) + midpoint(tail(a, 1), null);
    }

    /** A rank strictly between {@code before} and {@code after}; either may be null for an open end. */
    public static String between(String before, String after) {
        return midpoint(before == null ? "" : before, after);
    }

    /** {@code n} increasing ranks after {@code prev} (null: the start of an empty list). */
    public static List<String> after(String prev, int n) {
        final ArrayList<String> out = new ArrayList<>(n);
        String cur = prev;
        for (int i = 0; i < n; i++) {
            cur = between(cur, null);
            out.add(cur);
        }
        return out;
    }

    public static int compare(Ranked x, Ranked y) {
        final int byRank = x.getRank().compareTo(y.getRank());
        if (byRank != 0) {
            return byRank < 0 ? -1 : 1;
        }
        final int byId = x.getRankId().compareTo(y.getRankId());
        return Integer.compare(byId, 0);
    }

    /** The new rank for the item at {@code fromIndex} of {@code sorted} when it is dropped at {@code toIndex}. */
    public static String forMove(List<? extends Ranked> sorted, int fromIndex, int toIndex) {
        final ArrayList<Ranked> rest = new ArrayList<>(sorted);
        rest.remove(fromIndex);
        final String before = toIndex - 1 >= 0 && toIndex - 1 < rest.size() ? rest.get(toIndex - 1).getRank() : null;
        final String after = toIndex >= 0 && toIndex < rest.size() ? rest.get(toIndex).getRank() : null;
        return between(before, after);
    }
}
