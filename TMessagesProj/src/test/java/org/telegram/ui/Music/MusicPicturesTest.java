/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;

/** Covers: the right size for each place, text readable on any of them, and a drawn one for every song without. */
public class MusicPicturesTest {

    private static int best(int wanted, int... sides) {
        int best = sides[0];
        for (int side : sides) {
            if (MusicPictures.isBetter(side, best, wanted)) {
                best = side;
            }
        }
        return best;
    }

    @Test
    public void takesTheSmallestPictureThatFillsThePlace() {
        // A row is about 130 pixels wide: Telegram's 320 pixel thumbnail is the one to use, not a smaller one.
        assertEquals(320, best(130, 90, 320, 800));
        assertEquals(320, best(130, 800, 320, 90));
        assertEquals(130, best(130, 320, 130));
        // When none fills it, the largest.
        assertEquals(320, best(1080, 90, 320));
        assertEquals(320, best(1080, 320, 90));
    }

    private static double contrastWithWhite(int color, float shade) {
        final int r = Math.round((color >> 16 & 0xFF) * (1 - shade));
        final int g = Math.round((color >> 8 & 0xFF) * (1 - shade));
        final int b = Math.round((color & 0xFF) * (1 - shade));
        return 1.05 / (MusicPictures.luminance(r << 16 | g << 8 | b) + 0.05);
    }

    @Test
    public void whiteTextIsReadableOnAnyCover() {
        for (int r = 0; r <= 255; r += 15) {
            for (int g = 0; g <= 255; g += 15) {
                for (int b = 0; b <= 255; b += 15) {
                    final int color = r << 16 | g << 8 | b;
                    final float shade = MusicPictures.shadeFor(MusicPictures.luminance(color));
                    assertTrue(Integer.toHexString(color) + " with " + shade, contrastWithWhite(color, shade) >= 4.5);
                    assertTrue(shade >= 0.16f && shade < 0.6f);
                }
            }
        }
    }

    @Test
    public void darkCoversKeepTheirColours() {
        assertEquals(0.16f, MusicPictures.shadeFor(MusicPictures.luminance(0x101010)), 0);
        assertEquals(0.16f, MusicPictures.shadeFor(MusicPictures.luminance(0x3B1F8F)), 0);
        assertTrue(MusicPictures.shadeFor(1f) > 0.5f);
    }

    @Test
    public void aFewBrightSpotsDoNotDarkenACover() {
        final int[] pixels = new int[100];
        Arrays.fill(pixels, 0x202020);
        Arrays.fill(pixels, 0, 5, 0xFFFFFF);
        assertEquals(MusicPictures.luminance(0x202020), MusicPictures.brightness(pixels, 100), 0);
        Arrays.fill(pixels, 0, 30, 0xFFFFFF);
        assertEquals(1f, MusicPictures.brightness(pixels, 100), 0.001f);
        // Only the part behind the header counts.
        assertEquals(MusicPictures.luminance(0x202020), MusicPictures.brightness(new int[]{0x202020, 0x202020, 0xFFFFFF, 0xFFFFFF}, 2), 0);
    }

    @Test
    public void everySongGetsAPictureOfItsOwn() {
        final HashSet<Integer> styles = new HashSet<>();
        final HashSet<String> looks = new HashSet<>();
        for (int i = 0; i < 400; i++) {
            final String seed = "Track " + i + "\u0000Unknown artist";
            final int style = MusicCoverPainter.style(seed);
            assertTrue(style >= 0 && style < MusicCoverPainter.STYLES);
            styles.add(style);
            looks.add(style + ":" + Arrays.toString(MusicCoverPainter.hues(seed)));
        }
        assertEquals(MusicCoverPainter.STYLES, styles.size());
        assertTrue("different looks: " + looks.size(), looks.size() > 100);
        // The same on every phone.
        assertEquals(MusicCoverPainter.style("a\u0000b"), MusicCoverPainter.style("a\u0000b"));
        assertArrayEquals(MusicCoverPainter.hues("a\u0000b"), MusicCoverPainter.hues("a\u0000b"));
        assertFalse(MusicCoverPainter.hash("Song 1") == MusicCoverPainter.hash("Song 2"));
        assertEquals(MusicCoverPainter.hash(""), MusicCoverPainter.hash(null));
    }
}
