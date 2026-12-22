/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * A playlist's songs in their order, on this phone and while it is being shared to a group, its picture and name, and
 * what a logout deletes.
 */
public class MusicLibraryTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private static void make(File dir, String... names) throws IOException {
        for (String name : names) {
            final File file = new File(dir, name);
            file.getParentFile().mkdirs();
            assertTrue(file.createNewFile());
        }
    }

    /** Everything in a folder and the folders in it, sorted. */
    private static String inside(File dir) {
        final ArrayList<String> names = new ArrayList<>();
        for (File file : dir.listFiles()) {
            names.add(file.isDirectory() ? file.getName() + inside(file) : file.getName());
        }
        Collections.sort(names);
        return names.toString();
    }

    private static MusicLibrary.Item item(String name, String rank, int messageId) {
        final MusicLibrary.Item item = new MusicLibrary.Item();
        item.id = name;
        item.trackKey = name;
        item.rank = rank;
        item.messageId = messageId;
        return item;
    }

    /** Songs named by letter, ranked in this order; a number after a letter is the song's message in the group. */
    private static MusicLibrary.Playlist playlist(String... songs) {
        final MusicLibrary.Playlist p = new MusicLibrary.Playlist();
        for (String song : songs) {
            p.items.add(item(song.substring(0, 1), "", song.length() > 1 ? Integer.parseInt(song.substring(1)) : 0));
        }
        MusicLibrary.renewRanks(p.items);
        return p;
    }

    private static String names(List<MusicLibrary.Item> items) {
        final StringBuilder sb = new StringBuilder();
        for (MusicLibrary.Item item : items) {
            sb.append(item.id);
        }
        return sb.toString();
    }

    private static MusicLibrary.Item find(MusicLibrary.Playlist p, String name) {
        return p.findItem(name);
    }

    private static MusicLibrary.Track song(String performer, String title, String album, long picture) {
        final MusicLibrary.Track track = new MusicLibrary.Track();
        track.performer = performer;
        track.title = title;
        track.album = album;
        track.picture = picture;
        return track;
    }

    private static boolean isStamp(MusicLibrary.Track... songs) {
        return MusicLibrary.findStamps(Arrays.asList(songs)).contains(7L);
    }

    @Test
    public void aLogoutDeletesThatAccountsMusicAndNothingElse() throws IOException {
        final File root = folder.newFolder("files");
        final File cache = folder.newFolder("cache");
        make(root, "music_library_0.json", "music_photos_0/ph_a.jpg", "other.json",
            "music_library_1.json", "music_library_1.json.tmp", "music_photos_1/ph_b.jpg", "music_photos_1/ph_c.jpg");
        // One of the pictures was on its way to a group.
        make(cache, "ph_a.jpg", "ph_b.jpg", "song.mp3");
        final String othersFiles = "[music_library_0.json, music_photos_0[ph_a.jpg], other.json]";
        MusicLibrary.deleteFiles(root, cache, 1);
        assertEquals(othersFiles, inside(root));
        assertEquals("[ph_a.jpg, song.mp3]", inside(cache));
        // Again, before the next login, and where nobody ever logged in: there is nothing left to delete.
        MusicLibrary.deleteFiles(root, cache, 1);
        MusicLibrary.deleteFiles(root, null, 2);
        assertEquals(othersFiles, inside(root));
        assertEquals("[ph_a.jpg, song.mp3]", inside(cache));
    }

    @Test
    public void aLogoOnSongsBySeveralArtistsIsNoCover() {
        assertTrue(isStamp(song("Alicia", "One", null, 7), song("Kairo", "Two", null, 7), song("Nova Lane", "Three", null, 7)));
        // Too few to tell.
        assertFalse(isStamp(song("Alicia", "One", null, 7), song("Kairo", "Two", null, 7), song("Nova Lane", "Three", null, 8)));
        assertFalse(isStamp(song("Alicia", "One", null, 7), song("Alicia", "Two", null, 7), song("alicia ", "Three", null, 7)));
        // No picture at all is nobody's stamp.
        assertTrue(MusicLibrary.findStamps(Arrays.asList(song("A", "1", null, 0), song("B", "2", null, 0), song("C", "3", null, 0))).isEmpty());
        // An ad in the artist's place, on every song: the picture is the channel's too.
        assertTrue(isStamp(song("Join @channel", "One", null, 7), song("Join @channel", "Two", null, 7), song("Join @channel", "Three", null, 7)));
        // Songs without an artist can be one album.
        assertFalse(isStamp(song("<unknown>", "One", null, 7), song("", "Two", null, 7), song(null, "Three", null, 7)));
    }

    @Test
    public void anAlbumKeepsItsCover() {
        // Guests do not make other artists of the album's one.
        assertFalse(isStamp(song("Maya", "One", null, 7), song("Maya feat. Leo", "Two", null, 7), song("Maya & Nora", "Three", null, 7), song("Maya, Sam", "Four", null, 7), song("MAYA (ft. Max)", "Five", null, 7)));
        // A film's music is by many, on one album.
        assertFalse(isStamp(song("Maya", "One", "The Film", 7), song("Leo", "Two", "The film", 7), song("Nora", "Three", "The Film ", 7)));
        assertTrue(isStamp(song("Maya", "One", "Hers", 7), song("Leo", "Two", "His", 7), song("Nora", "Three", "Hers", 7)));
        // Artists whose names look like a guest's sign.
        assertTrue(isStamp(song("X", "One", null, 7), song("&me", "Two", null, 7), song("With You", "Three", null, 7)));
    }

    @Test
    public void movingAfterAnUndoneRemovalKeepsTheList() {
        // The steps that closed the app: remove the last song, move another to the end, undo, drop a song between them.
        final MusicLibrary.Playlist p = new MusicLibrary.Playlist();
        final List<String> ranks = MusicRanks.after(null, 4);
        final String[] songs = {"A", "B", "C", "D"};
        for (int i = 0; i < songs.length; i++) {
            p.items.add(item(songs[i], ranks.get(i), 0));
        }
        final MusicLibrary.Item removed = find(p, "D");
        p.items.remove(removed);
        MusicLibrary.moveRank(p.sortedItems(), 1, 2);
        assertEquals("ACB", names(p.sortedItems()));
        assertEquals("the moved song has the removed one's rank", removed.rank, find(p, "B").rank);
        p.items.add(removed);
        assertEquals("ACBD", names(p.sortedItems()));
        MusicLibrary.moveRank(p.sortedItems(), 0, 2);
        assertEquals("CBAD", names(p.sortedItems()));
        for (MusicLibrary.Item a : p.items) {
            for (MusicLibrary.Item b : p.items) {
                assertTrue(a == b || !a.rank.equals(b.rank));
            }
        }
    }

    @Test
    public void everyMoveLandsWhereItWasDropped() {
        // Lists saved with equal ranks by earlier versions included: whatever the move, the list is as dropped.
        final java.util.Random random = new java.util.Random(5);
        for (int round = 0; round < 300; round++) {
            final MusicLibrary.Playlist p = new MusicLibrary.Playlist();
            final int n = 2 + random.nextInt(8);
            for (int i = 0; i < n; i++) {
                p.items.add(item(String.valueOf((char) ('a' + i)), random.nextBoolean() ? "V" : "k", 0));
            }
            for (int move = 0; move < 30; move++) {
                final List<MusicLibrary.Item> expected = p.sortedItems();
                final int from = random.nextInt(n);
                final int to = random.nextInt(n);
                if (from == to) {
                    continue;
                }
                MusicLibrary.moveRank(p.sortedItems(), from, to);
                expected.add(to, expected.remove(from));
                assertEquals(names(expected), names(p.sortedItems()));
            }
        }
    }

    @Test
    public void theGroupsOrderIsTheOneInForceThenTheNewestLast() {
        final MusicLibrary.Playlist p = playlist("A10", "B11", "C12", "D13", "x", "y");
        assertEquals("ABCDxy", names(MusicLibrary.sharedOrder(p.items, Collections.emptyList())));
        // Ids of songs that are gone are skipped; a song named twice stays in its first place.
        assertEquals("CABDxy", names(MusicLibrary.sharedOrder(p.items, Arrays.asList(12, 99, 10, 12))));
        // Songs only this phone has come last, in their own order.
        find(p, "x").rank = "z";
        find(p, "y").rank = "1";
        assertEquals("ABCDyx", names(MusicLibrary.sharedOrder(p.items, Collections.emptyList())));
    }

    @Test
    public void songsKeepTheirPlacesWhileThePlaylistIsBeingShared() {
        // "b" is a file from the phone: it is uploaded, so the group gets it last.
        final MusicLibrary.Playlist p = playlist("a", "b", "c");
        find(p, "a").messageId = 20;
        find(p, "c").messageId = 21;
        assertEquals("abc", names(MusicLibrary.keptOrder(p.items)));
        // Songs the group had before go first, and one that a member adds meanwhile goes last.
        p.items.add(item("n", "", 25));
        p.items.add(item("o", "", 4));
        p.items.add(item("m", "", 3));
        final ArrayList<MusicLibrary.Item> kept = MusicLibrary.keptOrder(p.items);
        assertEquals("moabcn", names(kept));
        // Posted at last, "b" would be shown last by the others: that is why they get this phone's order then.
        MusicLibrary.renewRanks(kept);
        find(p, "b").messageId = 30;
        assertEquals("moabcn", names(p.sortedItems()));
        assertEquals("moacnb", names(MusicLibrary.sharedOrder(p.items, Collections.emptyList())));
    }

    @Test
    public void aPlaylistIsBeingPostedUntilEverySongIsInOrRefused() {
        final MusicLibrary.Playlist p = playlist("a", "b");
        assertFalse("a playlist on this phone posts nothing", p.isPosting());
        p.chatId = 7;
        assertTrue(p.isPosting());
        find(p, "a").messageId = 20;
        assertTrue(p.isPosting());
        find(p, "b").refused = true;
        assertFalse(p.isPosting());
        assertTrue(find(p, "a").isPosted());
        assertFalse(find(p, "b").isPosted());
    }

    @Test
    public void aPlaylistIsUnfinishedWhileItsGroupNeedsSomethingFromThisPhone() {
        final MusicLibrary.Playlist p = playlist("a20", "b21");
        assertFalse(p.isUnfinished());
        p.chatId = 7;
        assertFalse(p.isUnfinished());
        p.myLiveMsgId = 5;
        assertTrue("the app closed in a session", p.isUnfinished());
        p.myLiveMsgId = 0;
        p.cardPending = true;
        assertTrue("sharing was cut short", p.isUnfinished());
        p.cardPending = false;
        find(p, "b").messageId = 0;
        assertTrue("a song waits to be posted", p.isUnfinished());
        find(p, "b").refused = true;
        assertFalse("a refused song waits for the user", p.isUnfinished());
        p.photo = "ph_1.jpg";
        p.photoPending = true;
        assertTrue("the group is still to get the playlist's picture", p.isUnfinished());
    }

    @Test
    public void aSharedPlaylistShowsItsGroupsPhoto() {
        assertEquals(MusicLibrary.PICTURE_COVER, MusicLibrary.pictureKind(false, false, false, false));
        assertEquals(MusicLibrary.PICTURE_OWN, MusicLibrary.pictureKind(false, true, false, false));
        assertEquals(MusicLibrary.PICTURE_GROUP, MusicLibrary.pictureKind(true, false, false, true));
        assertEquals("the photo was taken away in the group", MusicLibrary.PICTURE_COVER, MusicLibrary.pictureKind(true, false, false, false));
        assertEquals("its own picture is on its way to the group", MusicLibrary.PICTURE_OWN, MusicLibrary.pictureKind(true, true, true, false));
        assertEquals("a picture left from before counts for nothing", MusicLibrary.PICTURE_GROUP, MusicLibrary.pictureKind(true, true, false, true));
    }

    @Test
    public void onlyPicturesNoPlaylistHasAreDeleted() {
        final MusicLibrary.Playlist sunset = playlist("a");
        sunset.photo = "ph_1.jpg";
        final MusicLibrary.Playlist lost = playlist("a");
        lost.photo = "ph_2.jpg";
        lost.photoPending = true;
        final MusicLibrary.Playlist plain = playlist("a");
        final List<MusicLibrary.Playlist> all = Arrays.asList(sunset, lost, plain);
        assertEquals(Collections.singletonList("ph_3.jpg"), MusicLibrary.matchPhotos(all, new String[]{"ph_1.jpg", "ph_3.jpg"}));
        assertEquals("ph_1.jpg", sunset.photo);
        assertNull("its file is gone", lost.photo);
        assertFalse(lost.photoPending);
        assertNull(plain.photo);
        // No folder: there never was a picture, or they are all gone.
        assertTrue(MusicLibrary.matchPhotos(all, null).isEmpty());
        assertNull(sunset.photo);
    }

    @Test
    public void theEmojiInTheGroupsNameCounts() {
        assertEquals("the name's, which every admin can change", "🚗", MusicLibrary.sharedEmoji("🚗 Road trip", "🎉", "🎵"));
        assertEquals("the card's, for a name without one", "🎉", MusicLibrary.sharedEmoji("Road trip", "🎉", "🎵"));
        assertEquals("no card was read yet", "🎵", MusicLibrary.sharedEmoji("Road trip", null, "🎵"));
        assertEquals("🎵", MusicLibrary.sharedEmoji("Road trip", "", "🎵"));
        assertEquals("🎵", MusicLibrary.sharedEmoji(null, null, "🎵"));
        assertEquals("a number is no emoji", "🎵", MusicLibrary.sharedEmoji("90s hits", null, "🎵"));
    }

    @Test
    public void tellsWhoRefusesASong() {
        assertTrue(MusicPosting.groupRefuses("CHAT_WRITE_FORBIDDEN"));
        assertTrue(MusicPosting.groupRefuses("CHAT_SEND_AUDIOS_FORBIDDEN"));
        assertTrue(MusicPosting.groupRefuses("ALLOW_PAYMENT_REQUIRED_5"));
        assertFalse("the source's rule, not the group's", MusicPosting.groupRefuses("CHAT_FORWARDS_RESTRICTED"));
        assertTrue(MusicPosting.sourceRefuses("CHAT_FORWARDS_RESTRICTED"));
        assertFalse(MusicPosting.sourceRefuses("MESSAGE_ID_INVALID"));
        assertEquals(30, MusicCloud.waitSeconds("SLOWMODE_WAIT_30"));
        assertEquals(1, MusicCloud.waitSeconds("FLOOD_WAIT_X"));
    }
}
