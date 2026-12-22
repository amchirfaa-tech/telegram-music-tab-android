/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.LocaleController.getString;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.tgnet.TLRPC;

import java.util.List;
import java.util.Locale;

/** Copy helpers: names joined with commas, "added by", listening lines and times. */
final class MusicFormat {

    private MusicFormat() {
    }

    private static boolean isMe(long id) {
        return MusicLibrary.getInstance(UserConfig.selectedAccount).isMe(id);
    }

    private static TLRPC.User user(long id) {
        return MessagesController.getInstance(UserConfig.selectedAccount).getUser(id);
    }

    static String name(long id) {
        if (isMe(id)) {
            return getString(R.string.MusicTabYou);
        }
        final TLRPC.User user = user(id);
        return user == null ? getString(R.string.MusicTabSomeone) : UserObject.getFirstName(user);
    }

    static String fullName(long id) {
        if (isMe(id)) {
            return getString(R.string.MusicTabYou);
        }
        final TLRPC.User user = user(id);
        return user == null ? getString(R.string.MusicTabSomeone) : UserObject.getUserName(user);
    }

    /** "", "Maya", "Maya and Leo", "Maya, Leo and Nora", "Maya, Leo and 3 others". */
    static String joinNames(List<Long> ids) {
        final int n = ids.size();
        if (n == 0) {
            return "";
        }
        if (n == 1) {
            return name(ids.get(0));
        }
        if (n == 2) {
            return LocaleController.formatString(R.string.MusicTabNamesTwo, name(ids.get(0)), name(ids.get(1)));
        }
        if (n == 3) {
            return LocaleController.formatString(R.string.MusicTabNamesThree, name(ids.get(0)), name(ids.get(1)), name(ids.get(2)));
        }
        return LocaleController.formatPluralString("MusicTabNamesOthers", n - 2, name(ids.get(0)), name(ids.get(1)));
    }

    static String listening(List<Long> ids) {
        return ids.size() == 1
            ? LocaleController.formatString(R.string.MusicTabIsListening, joinNames(ids))
            : LocaleController.formatString(R.string.MusicTabAreListening, joinNames(ids));
    }

    /** "Nova Lane, added by Maya"; songs the user added show only the artist. */
    static String artistAddedBy(MusicLibrary.Track track, long addedBy, boolean shared) {
        final String artist = track.artistName() == null ? getString(R.string.AudioUnknownArtist) : track.artistName();
        if (!shared || addedBy == 0 || isMe(addedBy)) {
            return artist;
        }
        return LocaleController.formatString(R.string.MusicTabAddedBy, artist, name(addedBy));
    }

    /** "12 songs, 41 min, 4 members". */
    static CharSequence playlistLine(MusicLibrary library, MusicLibrary.Playlist p) {
        final List<MusicLibrary.Track> tracks = library.playlistTracks(p);
        final StringBuilder sb = new StringBuilder(LocaleController.formatPluralString("MusicTabSongsCount", tracks.size()));
        if (!tracks.isEmpty()) {
            sb.append(", ").append(MusicLibrary.formatTotal(library.totalDuration(tracks)));
        }
        if (p.isShared()) {
            sb.append(", ").append(LocaleController.formatPluralString("MusicTabMembersCount", p.memberIds.size()));
        }
        return sb;
    }

    static String time(double seconds) {
        if (Double.isNaN(seconds) || seconds < 0) {
            seconds = 0;
        }
        final long s = (long) Math.floor(seconds);
        final long h = s / 3600;
        final long m = (s % 3600) / 60;
        final long sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(Locale.US, "%d:%02d", m, sec);
    }
}
