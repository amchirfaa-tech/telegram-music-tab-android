/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import java.util.Arrays;

/** Arithmetic about pictures: which size of one suits a place, and how dark it must be for white text on it. */
final class MusicPictures {

    /** The luminance under white text that leaves it a contrast of about 4.8 to 1; the web's rules ask for 4.5. */
    private static final double DARK_ENOUGH = 0.17;

    private MusicPictures() {
    }

    /** Whether a picture {@code side} pixels wide suits a place {@code wanted} wide better than one of {@code than}. */
    static boolean isBetter(int side, int than, int wanted) {
        return than < wanted ? side > than : side >= wanted && side < than;
    }

    /** A colour's relative luminance, from 0 to 1, as in the web's contrast rules (WCAG). */
    static float luminance(int color) {
        return 0.2126f * linear(color >> 16 & 0xFF) + 0.7152f * linear(color >> 8 & 0xFF) + 0.0722f * linear(color & 0xFF);
    }

    private static float linear(int channel) {
        final float c = channel / 255f;
        return c <= 0.03928f ? c / 12.92f : (float) Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** How bright the first {@code count} pixels get, from 0 to 1, leaving out the lightest tenth: a few bright spots. */
    static float brightness(int[] pixels, int count) {
        final float[] light = new float[count];
        for (int i = 0; i < count; i++) {
            light[i] = luminance(pixels[i]);
        }
        Arrays.sort(light);
        return light[(int) ((count - 1) * 0.9f)];
    }

    /**
     * How much black a picture this bright needs over it for white text to stand out. A dark picture needs none, but
     * gets a little, so that the header reads as one.
     */
    static float shadeFor(float brightness) {
        final double needed = brightness <= DARK_ENOUGH ? 0 : 1 - Math.pow(DARK_ENOUGH / brightness, 1 / 2.05);
        return (float) Math.max(0.16, needed);
    }
}
