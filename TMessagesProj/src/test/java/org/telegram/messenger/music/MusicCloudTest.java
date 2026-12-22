/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/** The control messages' data: what one phone writes, every other phone must read back the same. */
public class MusicCloudTest {

    @Test
    public void readsTheCard() {
        final MusicCloud.Control c = MusicCloud.parseQuery("v=1&a=card&c=123&e=%F0%9F%8E%89&h=268.350");
        assertNotNull(c);
        assertEquals(MusicCloud.Control.CARD, c.kind);
        assertEquals("🎉", c.emoji);
        assertEquals(268, c.hue1);
        assertEquals(350, c.hue2);
    }

    @Test
    public void orderRoundTrips() {
        final String encoded = MusicCloud.encodeIds(Arrays.asList(5, 70, 1300, 2_000_000_000));
        assertEquals("5.1y.104." + Integer.toString(2_000_000_000, 36), encoded);
        assertArrayEquals(new int[]{5, 70, 1300, 2_000_000_000}, MusicCloud.decodeIds(encoded));
        final MusicCloud.Control c = MusicCloud.parseQuery("v=1&a=order&c=9&t=1700000000123&o=" + encoded);
        assertNotNull(c);
        assertEquals(MusicCloud.Control.ORDER, c.kind);
        assertEquals(1700000000123L, c.t);
        assertArrayEquals(new int[]{5, 70, 1300, 2_000_000_000}, c.order);
    }

    @Test
    public void readsASession() {
        final MusicCloud.Control c = MusicCloud.parseQuery("v=1&a=live&c=9&t=1700000000123&m=42&p=61500&s=1");
        assertNotNull(c);
        assertEquals(MusicCloud.Control.LIVE, c.kind);
        assertEquals(42, c.song);
        assertEquals(61500, c.positionMs);
        assertTrue(c.playing);
        assertFalse(c.ended);
        assertEquals(1700000000123L, c.t);

        final MusicCloud.Control ended = MusicCloud.parseQuery("v=1&a=live&c=9&t=1700000000999&x=1");
        assertNotNull(ended);
        assertTrue(ended.ended);
        assertFalse(ended.playing);

        // Leaving keeps the last state, so the others can go on from it; a heartbeat counter changes nothing else.
        final MusicCloud.Control left = MusicCloud.parseQuery("v=1&a=live&c=9&t=1700000000500&m=42&p=61500&s=1&x=1&h=3");
        assertNotNull(left);
        assertTrue(left.ended);
        assertEquals(42, left.song);
        assertEquals(61500, left.positionMs);
        assertTrue(left.playing);
        assertEquals(1700000000500L, left.t);
    }

    @Test
    public void ignoresWhatItDoesNotKnow() {
        assertNull(MusicCloud.parseQuery("v=2&a=card"));
        assertNull(MusicCloud.parseQuery("v=1"));
        assertNull(MusicCloud.parseQuery("v=1&a=poll"));
        assertNull(MusicCloud.parseQuery(""));
        // A damaged id is skipped, the rest still read.
        assertArrayEquals(new int[]{5, 7}, MusicCloud.decodeIds("5.!!.7"));
        assertArrayEquals(new int[0], MusicCloud.decodeIds(null));
    }

    private static MusicCloud.Control live(long from, long t, int song, int lastActive) {
        final MusicCloud.Control c = new MusicCloud.Control();
        c.kind = MusicCloud.Control.LIVE;
        c.fromId = from;
        c.t = t;
        c.song = song;
        c.date = lastActive;
        return c;
    }

    @Test
    public void everyPhoneFollowsTheNewestClockEvenWhenItsAuthorWentQuiet() {
        final int now = 1_000_000;
        // 7 pressed play 20 minutes ago (their phone has not edited since); 8's clock is older but was edited recently.
        final MusicCloud.Control quiet = live(7, 5_000, 42, now - 20 * 60);
        final MusicCloud.Control older = live(8, 4_000, 41, now - 60);
        final MusicCloud.Control mine = live(9, 3_000, 40, now - 30);
        // The newest clock says what plays on every phone, 9's own included: nobody falls back to an older one.
        assertEquals(quiet, MusicCloud.newestState(Arrays.asList(older, quiet, mine), now, 9, true));
        assertEquals(quiet, MusicCloud.newestState(Arrays.asList(mine, quiet, older), now, 8, true));
        // This phone's own clock counts only while it is in the session.
        final MusicCloud.Control mineNewest = live(9, 9_000, 40, now - 30);
        assertEquals(mineNewest, MusicCloud.newestState(Arrays.asList(older, mineNewest), now, 9, true));
        assertEquals(older, MusicCloud.newestState(Arrays.asList(older, mineNewest), now, 9, false));
        // Hours-old clocks and messages without a song (an ended session) say nothing.
        assertNull(MusicCloud.newestState(Arrays.asList(live(7, 5_000, 42, now - MusicCloud.STATE_SECONDS - 1)), now, 9, true));
        assertNull(MusicCloud.newestState(Arrays.asList(live(7, 5_000, 0, now)), now, 9, true));
    }

    @Test
    public void readsWhichBuildSentAMessage() {
        // Builds before the marker send none: they count as build 0, so the app can ask those people to update.
        assertEquals(0, MusicCloud.parseQuery("v=1&a=live&c=9&t=5&m=42&p=0&s=1").build);
        assertEquals(MusicCloud.APP_BUILD, MusicCloud.parseQuery("v=1&a=live&c=9&t=5&m=42&p=0&s=1&b=" + MusicCloud.APP_BUILD).build);
        assertEquals(7, MusicCloud.parseQuery("v=1&a=order&c=9&t=5&o=1.2&b=7").build);
        assertEquals(0, MusicCloud.parseQuery("v=1&a=live&c=9&b=-4").build);
        assertEquals(Integer.MAX_VALUE, MusicCloud.parseQuery("v=1&a=live&c=9&b=99999999999").build);
    }

    @Test
    public void survivesWhateverAGroupMemberSends() {
        // Anyone in a playlist's group can post a Music link: a damaged or hostile one must never crash a reader.
        final String[] samples = {
            "v=1&a=live&m=99999999999999999999&p=-5&s=2",
            "v=1&a=live&p=9223372036854775807&t=-9223372036854775808",
            "v=1&a=card&h=1.2.3&e=%",
            "v=1&a=card&h=abc.def&e=%E0%A4%A",
            "v=1&a=order&o=" + repeat("zzzzzzz.", 5000),
            "v=1&a=card&e=" + repeat("%F0%9F%8E%89", 1000),
            "&&&===&v=1=1&a",
            "=1&=2&a=live&v=1",
            "v=1&a=",
        };
        for (String sample : samples) {
            MusicCloud.parseQuery(sample);
        }
        final java.util.Random random = new java.util.Random(7);
        final String alphabet = "v=1&a=livecardorder%.-mpstxheo0123456789zZ!";
        for (int i = 0; i < 20000; i++) {
            final StringBuilder sb = new StringBuilder();
            final int n = random.nextInt(60);
            for (int k = 0; k < n; k++) {
                sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            MusicCloud.parseQuery(sb.toString());
            MusicCloud.decodeIds(sb.toString());
        }
        // A number too big for an int is a skipped id, not a crash.
        assertArrayEquals(new int[0], MusicCloud.decodeIds("zzzzzzz"));
    }

    private static String repeat(String s, int times) {
        final StringBuilder sb = new StringBuilder(s.length() * times);
        for (int i = 0; i < times; i++) {
            sb.append(s);
        }
        return sb.toString();
    }

    @Test
    public void aNewNameKeepsTheGroupsWayOfNaming() {
        assertEquals("🚗 Long drive", MusicCloud.groupName("🎵 Road trip", "Long drive", "🚗", false));
        assertEquals("a group the user picked, without an emoji in its name", "Long drive", MusicCloud.groupName("Road trip", "Long drive", "🚗", false));
        assertEquals("the emoji changed and has no other place", "🚗 Road trip", MusicCloud.groupName("Road trip", "Road trip", "🚗", true));
        assertEquals("nothing changed", "🎵 Road trip", MusicCloud.groupName("🎵 Road trip", "Road trip", "🎵", false));
        // What a phone writes, every phone reads back the same.
        final String[] parts = MusicLibrary.splitTitle(MusicCloud.groupName("🎵 Road trip", "Long drive", "🚗", false));
        assertArrayEquals(new String[]{"🚗", "Long drive"}, parts);
    }

    @Test
    public void triesAPhotoAgainUnlessItWasRefused() {
        assertTrue("PHOTO_INVALID_DIMENSIONS", MusicCloud.isRefusal(400));
        assertTrue("CHAT_ADMIN_REQUIRED", MusicCloud.isRefusal(403));
        assertFalse("FLOOD_WAIT", MusicCloud.isRefusal(420));
        assertFalse("trouble on Telegram's side", MusicCloud.isRefusal(500));
        assertFalse("no connection", MusicCloud.isRefusal(-1000));
    }

    @Test
    public void readsArtistAndTitleFromChannelCaptions() {
        final MusicLibrary.Track track = new MusicLibrary.Track();
        track.title = "MIDNIGHT ATLAS";
        track.performer = "Join @Example_music_channel Telegram channel for more musics";
        final String caption = "👤 Artist: MIDNIGHT ATLAS\n🎧 Title: LOW TIDE\n💾 Size: 4.8MB\n@Example_music_channel ⬅️ JOIN & SHARE";
        assertTrue(MusicLibrary.applyCaptionTags(track, caption));
        assertEquals("MIDNIGHT ATLAS", track.performer);
        assertEquals("LOW TIDE", track.title);
        assertEquals("MIDNIGHT ATLAS", track.artistName());

        // Real tags win over the caption, and a caption without an artist changes nothing.
        final MusicLibrary.Track tagged = new MusicLibrary.Track();
        tagged.title = "Lighthouse";
        tagged.performer = "Midnight Atlas";
        assertFalse(MusicLibrary.applyCaptionTags(tagged, "Artist: Someone else\nTitle: Other"));
        assertEquals("Lighthouse", tagged.title);
        final MusicLibrary.Track plain = new MusicLibrary.Track();
        plain.title = "Song";
        assertFalse(MusicLibrary.applyCaptionTags(plain, "Listen to this one!"));
        assertEquals("Song", plain.title);
    }

    @Test
    public void cleansChannelAdsFromArtists() {
        assertNull(MusicLibrary.cleanArtist("Join @Example_music_channel Telegram channel"));
        assertNull(MusicLibrary.cleanArtist("t.me/somechannel"));
        assertNull(MusicLibrary.cleanArtist("  "));
        assertNull(MusicLibrary.cleanArtist(null));
        // Android's placeholder for a file without an artist is no artist.
        assertNull(MusicLibrary.cleanArtist("<unknown>"));
        assertNull(MusicLibrary.cleanArtist("Unknown"));
        assertEquals("Glass Harbor", MusicLibrary.cleanArtist("Glass Harbor @abc123"));
        assertEquals("Nova Lane", MusicLibrary.cleanArtist("Nova Lane"));
        assertEquals("Velvet Static", MusicLibrary.cleanArtist(" Velvet Static "));
    }
}
