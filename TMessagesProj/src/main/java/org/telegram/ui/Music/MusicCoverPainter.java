/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.Random;

/**
 * Draws covers for songs that have none: suns, neon horizons, waves, rings, tides, tiles, bars and soft lights, in colour
 * pairs that go together. A song's title and artist pick its picture, so every song has one of its own to be found by,
 * and it is the same one on every phone. They are the web prototype's covers.
 */
final class MusicCoverPainter {

    /** Pictures are drawn on a square this wide, then scaled. */
    private static final float SIDE = 300f;

    static final int SUN = 0;
    static final int HORIZON = 1;
    static final int WAVES = 2;
    static final int RINGS = 3;
    static final int TIDE = 4;
    static final int TILES = 5;
    static final int BARS = 6;
    static final int LIGHTS = 7;
    static final int STYLES = 8;

    /** Two hues each: picked by eye, as hues left to chance often clash or turn muddy. */
    private static final int[][] HUES = {
        {18, 330}, {262, 322}, {205, 242}, {172, 208}, {150, 190}, {40, 12}, {340, 285}, {232, 284},
        {300, 250}, {8, 345}, {188, 158}, {280, 216}, {28, 350}, {215, 178}, {322, 18}, {252, 196},
    };

    /** Two joined notes, one wide and one high; made when first drawn. */
    private static Path note;

    private MusicCoverPainter() {
    }

    private static Path makeNote() {
        final Path head = new Path();
        head.addOval(-0.155f, -0.112f, 0.155f, 0.112f, Path.Direction.CW);
        final Path note = new Path();
        final Matrix place = new Matrix();
        place.setRotate(-20);
        place.postTranslate(0.25f, 0.82f);
        note.addPath(head, place);
        place.setRotate(-20);
        place.postTranslate(0.75f, 0.71f);
        note.addPath(head, place);
        // Both stems and the beam between them are one shape with soft upper corners.
        final Path stems = new Path();
        stems.moveTo(0.33f, 0.82f);
        stems.lineTo(0.33f, 0.275f);
        stems.quadTo(0.33f, 0.225f, 0.38f, 0.213f);
        stems.lineTo(0.85f, 0.1f);
        stems.quadTo(0.9f, 0.088f, 0.9f, 0.14f);
        stems.lineTo(0.9f, 0.71f);
        stems.lineTo(0.83f, 0.71f);
        stems.lineTo(0.83f, 0.3f);
        stems.lineTo(0.4f, 0.403f);
        stems.lineTo(0.4f, 0.82f);
        stems.close();
        note.addPath(stems);
        return note;
    }

    /**
     * Draws two joined notes in the paint's colour, in a square {@code size} wide around a point. They stand for the emoji
     * every new playlist starts with: phones draw that one as a dark grey note, which is lost on these colours.
     */
    static void drawNote(Canvas canvas, float cx, float cy, float size, Paint paint) {
        if (note == null) {
            note = makeNote();
        }
        canvas.save();
        canvas.translate(cx - size * 0.5f, cy - size * 0.51f);
        canvas.scale(size, size);
        canvas.drawPath(note, paint);
        canvas.restore();
    }

    /** Spreads a text's hash, so that similar titles still get pictures of their own. */
    static int hash(String seed) {
        int h = seed == null ? 0 : seed.hashCode();
        h = (h ^ h >>> 16) * 0x45d9f3b;
        h = (h ^ h >>> 16) * 0x45d9f3b;
        return h ^ h >>> 16;
    }

    static int[] hues(String seed) {
        return HUES[(hash(seed) & 0x7fffffff) % HUES.length].clone();
    }

    static int style(String seed) {
        return (hash(seed) >>> 8) % STYLES;
    }

    static Bitmap paint(String seed, int size) {
        final int[] hues = hues(seed);
        final Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bitmap);
        canvas.scale(size / SIDE, size / SIDE);
        paint(canvas, style(seed), hues[0], hues[1], new Random(hash(seed)));
        return bitmap;
    }

    /** A playlist's own cover without its emoji, for the whole stage: its two colours with light in them. */
    static Bitmap paintPlaylist(int hue1, int hue2, int size) {
        final Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bitmap);
        canvas.scale(size / SIDE, size / SIDE);
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        paint.setShader(new LinearGradient(0, 0, SIDE, SIDE, hsl(hue1, 0.74f, 0.56f), hsl(hue2, 0.72f, 0.46f), Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, SIDE, SIDE, paint);
        light(canvas, paint, 40, 60, 190, hsl(hue1 - 14, 0.90f, 0.64f), 0.9f);
        light(canvas, paint, 270, 130, 180, hsl(hue2, 0.92f, 0.60f), 0.9f);
        light(canvas, paint, 120, 290, 200, hsl((hue1 + hue2) / 2f, 0.84f, 0.42f), 0.8f);
        light(canvas, paint, 150, 150, 120, 0xFFFFFFFF, 0.22f);
        return bitmap;
    }

    private static int hsl(float h, float s, float l) {
        return MusicArt.hsl(h, s, l);
    }

    private static void paint(Canvas c, int style, int h1, int h2, Random r) {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        switch (style) {
            case SUN:
                sun(c, p, h1, h2, r);
                break;
            case HORIZON:
                horizon(c, p, h1, h2, r);
                break;
            case WAVES:
                waves(c, p, h1, h2, r);
                break;
            case RINGS:
                rings(c, p, h1, h2, r);
                break;
            case TIDE:
                tide(c, p, h1, h2, r);
                break;
            case TILES:
                tiles(c, p, h1, h2, r);
                break;
            case BARS:
                bars(c, p, h1, h2, r);
                break;
            default:
                lights(c, p, h1, h2, r);
                break;
        }
    }

    private static void fill(Canvas c, Paint p, int color) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawRect(0, 0, SIDE, SIDE, p);
    }

    /** Colours from {@code top} to {@code bottom} between two heights, for whatever is drawn next. */
    private static void gradient(Paint p, float y0, float y1, int top, int bottom) {
        p.setColor(0xFF000000);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(0, y0, 0, y1, top, bottom, Shader.TileMode.CLAMP));
    }

    private static void plain(Paint p, int color) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
    }

    private static void light(Canvas c, Paint p, float x, float y, float radius, int color, float alpha) {
        p.setColor(0xFF000000);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(x, y, radius, (color & 0x00FFFFFF) | (int) (255 * alpha) << 24, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, radius, p);
        p.setShader(null);
    }

    private static Path wave(float y, float amplitude, float frequency, float phase) {
        final Path path = new Path();
        for (int x = -10; x <= 310; x += 10) {
            final float yy = y + (float) Math.sin(x / SIDE * Math.PI * 2 * frequency + phase) * amplitude;
            if (x == -10) {
                path.moveTo(x, yy);
            } else {
                path.lineTo(x, yy);
            }
        }
        return path;
    }

    private static void sun(Canvas c, Paint p, int h1, int h2, Random r) {
        gradient(p, 0, SIDE, hsl(h1, 0.92f, 0.70f), hsl(h2, 0.78f, 0.58f));
        c.drawRect(0, 0, SIDE, SIDE, p);
        gradient(p, 84, 256, hsl(48, 1f, 0.88f), hsl(h1 + 8, 1f, 0.66f));
        slicedSun(c, p, 150 + (r.nextFloat() - 0.5f) * 30, 170, 86, SIDE, 3, 2.2f, 180, 197, 214, 231);
        final Path hill = new Path();
        hill.moveTo(0, 238);
        hill.cubicTo(60, 214, 110, 232, 160, 244);
        hill.cubicTo(210, 256, 260, 236, 300, 224);
        hill.lineTo(300, 300);
        hill.lineTo(0, 300);
        hill.close();
        plain(p, hsl(h2, 0.52f, 0.38f));
        c.drawPath(hill, p);
        hill.rewind();
        hill.moveTo(0, 264);
        hill.cubicTo(70, 248, 140, 262, 200, 270);
        hill.cubicTo(260, 278, 270, 262, 300, 256);
        hill.lineTo(300, 300);
        hill.lineTo(0, 300);
        hill.close();
        plain(p, hsl(h2 - 12, 0.48f, 0.24f));
        c.drawPath(hill, p);
    }

    /**
     * A sun cut into slices towards its lower edge, with the sky between them.
     *
     * @param ground  the height at which it goes down
     * @param thin    the first gap; each next one is thicker by {@code thicker}
     * @param gaps    where the gaps start
     */
    private static void slicedSun(Canvas c, Paint p, float cx, float cy, float radius, float ground, float thin, float thicker, float... gaps) {
        float from = 0;
        for (int i = 0; i <= gaps.length; i++) {
            c.save();
            c.clipRect(0, from, SIDE, i < gaps.length ? gaps[i] : ground);
            c.drawCircle(cx, cy, radius, p);
            c.restore();
            if (i < gaps.length) {
                from = gaps[i] + thin + i * thicker;
            }
        }
    }

    private static void horizon(Canvas c, Paint p, int h1, int h2, Random r) {
        gradient(p, 0, SIDE, hsl(h1, 0.62f, 0.10f), hsl(h1, 0.62f, 0.24f));
        c.drawRect(0, 0, SIDE, SIDE, p);
        for (int i = 0; i < 22; i++) {
            plain(p, 0xFFFFFF | (int) (255 * (0.4f + r.nextFloat() * 0.5f)) << 24);
            c.drawCircle(r.nextFloat() * 300, r.nextFloat() * 110, 0.6f + r.nextFloat() * 1.3f, p);
        }
        gradient(p, 72, 228, hsl(48, 1f, 0.66f), hsl(h2, 0.92f, 0.60f));
        slicedSun(c, p, 150, 150, 78, 168, 2.5f, 1.4f, 116, 130, 142, 152, 160);
        plain(p, hsl(h1, 0.70f, 0.09f));
        c.drawRect(0, 168, SIDE, SIDE, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.6f);
        p.setColor((hsl(h2, 0.95f, 0.62f) & 0x00FFFFFF) | 0xD9000000);
        for (int k = -6; k <= 6; k++) {
            c.drawLine(150 + k * 14, 168, 150 + k * 70, 300, p);
        }
        for (int i = 1; i <= 7; i++) {
            final float y = 168 + 132 * (float) Math.pow(i / 7f, 1.8);
            c.drawLine(0, y, SIDE, y, p);
        }
        p.setStrokeWidth(2.4f);
        p.setColor(hsl(h2, 1f, 0.72f));
        c.drawLine(0, 168, SIDE, 168, p);
    }

    private static void waves(Canvas c, Paint p, int h1, int h2, Random r) {
        fill(c, p, hsl(h1, 0.55f, 0.15f));
        plain(p, (hsl(h2, 0.90f, 0.75f) & 0x00FFFFFF) | 0xE6000000);
        c.drawCircle(232, 64, 22, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < 7; i++) {
            p.setColor(hsl(h1 + (h2 - h1) * (i / 6f), 0.78f, 0.48f + i * 0.04f));
            p.setStrokeWidth(8 + r.nextFloat() * 6);
            c.drawPath(wave(52 + i * 34, 10 + r.nextFloat() * 16, 1.2f + r.nextFloat() * 1.6f, r.nextFloat() * 6), p);
        }
    }

    private static void rings(Canvas c, Paint p, int h1, int h2, Random r) {
        fill(c, p, hsl(h1, 0.70f, 0.52f));
        final float cx = 110 + r.nextFloat() * 80;
        final float cy = 120 + r.nextFloat() * 70;
        final int[] colors = {hsl(h2, 0.90f, 0.62f), hsl(h1, 0.72f, 0.36f), hsl(42, 0.95f, 0.84f), hsl(h1 + 12, 0.82f, 0.50f)};
        for (int i = 0; i < 8; i++) {
            plain(p, colors[i % colors.length]);
            c.drawCircle(cx, cy, 180 - i * 22, p);
        }
        plain(p, 0xBFFFFFFF);
        for (int i = 0; i < 16; i++) {
            c.drawCircle(226 + i % 4 * 16, 226 + i / 4 * 16, 3.2f, p);
        }
    }

    private static void tide(Canvas c, Paint p, int h1, int h2, Random r) {
        gradient(p, 0, SIDE, hsl(h1, 0.58f, 0.16f), hsl(h2, 0.52f, 0.34f));
        c.drawRect(0, 0, SIDE, SIDE, p);
        plain(p, (hsl(48, 0.80f, 0.92f) & 0x00FFFFFF) | 0xEB000000);
        c.drawCircle(212, 88, 34, p);
        for (int i = 0; i < 3; i++) {
            final Path sea = wave(178 + i * 34, 12 + i * 3, 1.4f + i * 0.4f, r.nextFloat() * 6);
            sea.lineTo(310, 300);
            sea.lineTo(-10, 300);
            sea.close();
            plain(p, hsl(h2 + i * 8, 0.52f, 0.46f - i * 0.10f));
            c.drawPath(sea, p);
        }
    }

    private static void tiles(Canvas c, Paint p, int h1, int h2, Random r) {
        fill(c, p, hsl(h1, 0.70f, 0.93f));
        final int[] colors = {hsl(h1, 0.78f, 0.62f), hsl(h2, 0.58f, 0.44f), hsl(44, 0.92f, 0.66f), hsl(h1, 0.70f, 0.84f)};
        final RectF arc = new RectF();
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                final float px = x * 75;
                final float py = y * 75;
                plain(p, colors[r.nextInt(colors.length)]);
                final int corner = r.nextInt(4);
                if (r.nextFloat() < 0.18f) {
                    c.drawCircle(px + 37.5f, py + 37.5f, 26, p);
                } else {
                    // A quarter circle anchored in one corner of its tile.
                    final float cx = corner == 1 || corner == 2 ? px + 75 : px;
                    final float cy = corner >= 2 ? py + 75 : py;
                    arc.set(cx - 75, cy - 75, cx + 75, cy + 75);
                    c.drawArc(arc, corner * 90, 90, true, p);
                }
            }
        }
    }

    private static void bars(Canvas c, Paint p, int h1, int h2, Random r) {
        fill(c, p, hsl(h1, 0.45f, 0.08f));
        for (int i = 0; i < 13; i++) {
            final float height = 50 + r.nextFloat() * 170;
            gradient(p, 262 - height, 262, hsl(h2, 0.95f, 0.68f), hsl(h1, 0.85f, 0.52f));
            c.drawRoundRect(18 + i * 21, 262 - height, 32 + i * 21, 262, 7, 7, p);
        }
        plain(p, hsl(h2, 1f, 0.74f));
        c.drawRoundRect(14, 270, 286, 273, 1.5f, 1.5f, p);
    }

    private static void lights(Canvas c, Paint p, int h1, int h2, Random r) {
        fill(c, p, hsl(h1, 0.62f, 0.40f));
        final int[] hues = {h2, h1 + 40, h2 + 30};
        for (int hue : hues) {
            light(c, p, 40 + r.nextFloat() * 220, 40 + r.nextFloat() * 220, 110 + r.nextFloat() * 80, hsl(hue, 0.92f, 0.66f), 1f);
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5);
        p.setColor(0x99FFFFFF);
        // In the part that stays open between the header and the song's name.
        c.drawCircle(90 + r.nextFloat() * 120, 154 + r.nextFloat() * 26, 26 + r.nextFloat() * 18, p);
    }
}
