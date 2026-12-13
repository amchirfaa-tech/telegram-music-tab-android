/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;

/**
 * Generated covers for songs without artwork, playlists and artists, and the stage palette taken from a cover's hues.
 * Telegram's own artwork is used whenever a song carries it.
 */
public final class MusicArt {

    /** Telegram's avatar gradients (top, bottom), indexed by peer colour id; as in the web prototype. */
    private static final int[][] AVATAR_COLORS = {
        {0xFFFF845E, 0xFFD45246},
        {0xFFFEBB5B, 0xFFF68136},
        {0xFFB694F9, 0xFF6C61DF},
        {0xFF9AD164, 0xFF46BA43},
        {0xFF53EDD6, 0xFF28C9B7},
        {0xFF5CAFFA, 0xFF408ACF},
        {0xFFFF8AAC, 0xFFD95574},
    };

    private MusicArt() {
    }

    public static int hsl(float h, float s, float l) {
        return ColorUtils.HSLToColor(new float[]{((h % 360) + 360) % 360, s, l});
    }

    public static int hsla(float h, float s, float l, float a) {
        return ColorUtils.setAlphaComponent(hsl(h, s, l), (int) (255 * a));
    }

    /** Two hues that stay the same for a song, from its title and artist. */
    public static int[] huesFor(String seed) {
        final int hash = seed == null ? 0 : seed.hashCode();
        final int h1 = Math.abs(hash % 360);
        final int h2 = (h1 + 40 + Math.abs((hash >> 9) % 60)) % 360;
        return new int[]{h1, h2};
    }

    public static int[] huesFor(MusicLibrary.Track track) {
        return huesFor(track == null ? "" : (track.title + "\u0000" + track.performer));
    }

    /** The first letters of up to two words. */
    public static String initials(String name) {
        if (TextUtils.isEmpty(name)) {
            return "?";
        }
        final String[] words = name.trim().split("\\s+");
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length && sb.length() < 2; i++) {
            if (!words[i].isEmpty()) {
                sb.appendCodePoint(words[i].codePointAt(0));
            }
        }
        return sb.length() == 0 ? "?" : sb.toString().toUpperCase();
    }

    /** A gradient cover with soft light and an emoji or initials. */
    public static class CoverDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final int hue1;
        private final int hue2;
        private final String label;
        private final boolean round;
        private float radius;
        private int lastW;
        private int lastH;

        public CoverDrawable(int hue1, int hue2, String label, float radius) {
            this(hue1, hue2, label, radius, false);
        }

        public CoverDrawable(int hue1, int hue2, String label, float radius, boolean round) {
            this.hue1 = hue1;
            this.hue2 = hue2;
            this.label = label;
            this.radius = radius;
            this.round = round;
            textPaint.setColor(0xFFFFFFFF);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(AndroidUtilities.bold());
        }

        public void setRadius(float radius) {
            this.radius = radius;
            invalidateSelf();
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            final Rect b = getBounds();
            final int w = b.width();
            final int h = b.height();
            if (w <= 0 || h <= 0) {
                return;
            }
            if (w != lastW || h != lastH) {
                lastW = w;
                lastH = h;
                paint.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                    hsl(hue1, 0.62f, 0.56f), hsl(hue2, 0.66f, 0.40f), Shader.TileMode.CLAMP));
                glow.setShader(new RadialGradient(b.left + w * 0.28f, b.top + h * 0.22f, Math.max(w, h) * 0.75f,
                    0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            }
            rect.set(b);
            final float r = round ? Math.min(w, h) / 2f : radius;
            canvas.drawRoundRect(rect, r, r, paint);
            canvas.drawRoundRect(rect, r, r, glow);
            if (!TextUtils.isEmpty(label)) {
                textPaint.setTextSize(Math.min(w, h) * (label.length() <= 2 && Character.isLetter(label.codePointAt(0)) ? 0.38f : 0.46f));
                final Paint.FontMetrics fm = textPaint.getFontMetrics();
                canvas.drawText(label, rect.centerX(), rect.centerY() - (fm.ascent + fm.descent) / 2f, textPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            textPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    public static CoverDrawable trackCover(MusicLibrary.Track track, float radius) {
        final int[] hues = huesFor(track);
        return new CoverDrawable(hues[0], hues[1], "♪", radius);
    }

    public static CoverDrawable playlistCover(MusicLibrary.Playlist playlist, float radius) {
        return new CoverDrawable(playlist.hue1, playlist.hue2, playlist.emoji, radius);
    }

    public static CoverDrawable artistCover(String name) {
        final int[] hues = huesFor(name);
        return new CoverDrawable(hues[0], hues[1], initials(name), 0, true);
    }

    /** Shows a song's artwork when it has one, otherwise a generated cover. */
    public static void setTrackCover(BackupImageView view, MusicLibrary.Track track, MessageObject messageObject, int sizeDp, int radiusDp) {
        view.setRoundRadius(dp(radiusDp));
        final CoverDrawable fallback = trackCover(track, dp(radiusDp));
        if (messageObject != null && messageObject.audioCover != null) {
            view.setImageBitmap(messageObject.audioCover);
            return;
        }
        final TLRPC.Document document = messageObject == null ? null : messageObject.getDocument();
        if (document != null && document.thumbs != null && !document.thumbs.isEmpty()) {
            final TLRPC.PhotoSize thumb = FileLoader.getClosestPhotoSizeWithSize(document.thumbs, dp(sizeDp));
            if (thumb != null && !(thumb instanceof TLRPC.TL_photoStrippedSize) && !(thumb instanceof TLRPC.TL_photoPathSize)) {
                view.setImage(ImageLocation.getForDocument(thumb, document), sizeDp + "_" + sizeDp, fallback, messageObject);
                return;
            }
        }
        view.setImageDrawable(fallback);
    }

    /**
     * A member's avatar as a drawable: their Telegram photo, or the app's coloured initials until it loads. The view
     * that shows it calls {@link #attach()} and {@link #detach()} with its own attach and detach.
     */
    public static final class UserAvatar extends Drawable {
        public final long userId;
        private final ImageReceiver image;
        private final AvatarDrawable placeholder = new AvatarDrawable();
        private final int intrinsic;
        private boolean attached;

        public UserAvatar(View parent, int account, long userId, int sizeDp) {
            this.userId = userId;
            intrinsic = dp(sizeDp);
            image = new ImageReceiver(parent);
            final TLRPC.User user = MessagesController.getInstance(account).getUser(userId);
            placeholder.setInfo(account, user);
            image.setForUserOrChat(user, placeholder);
        }

        public void setTextSize(int size) {
            placeholder.setTextSize(size);
        }

        public void attach() {
            if (!attached) {
                attached = true;
                image.onAttachedToWindow();
            }
        }

        public void detach() {
            if (attached) {
                attached = false;
                image.onDetachedFromWindow();
            }
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            final Rect b = getBounds();
            image.setRoundRadius(b.width() / 2);
            image.setImageCoords(b.left, b.top, b.width(), b.height());
            image.draw(canvas);
        }

        @Override
        public int getIntrinsicWidth() {
            return intrinsic;
        }

        @Override
        public int getIntrinsicHeight() {
            return intrinsic;
        }

        @Override
        public void setAlpha(int alpha) {
            image.setAlpha(alpha / 255f);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Stage colours from a cover's hues: a dark base, three glows and a light accent. */
    public static final class Palette {
        public final int base;
        public final int glow1;
        public final int glow2;
        public final int glow3;
        public final int highlight;

        Palette(int base, int glow1, int glow2, int glow3, int highlight) {
            this.base = base;
            this.glow1 = glow1;
            this.glow2 = glow2;
            this.glow3 = glow3;
            this.highlight = highlight;
        }

        public static Palette mix(Palette a, Palette b, float t) {
            if (a == null || t >= 1) {
                return b;
            }
            if (b == null || t <= 0) {
                return a;
            }
            return new Palette(
                ColorUtils.blendARGB(a.base, b.base, t),
                ColorUtils.blendARGB(a.glow1, b.glow1, t),
                ColorUtils.blendARGB(a.glow2, b.glow2, t),
                ColorUtils.blendARGB(a.glow3, b.glow3, t),
                ColorUtils.blendARGB(a.highlight, b.highlight, t)
            );
        }
    }

    public static Palette palette(int hue1, int hue2) {
        return new Palette(
            hsl(hue1, 0.46f, 0.14f),
            hsl(hue1, 0.70f, 0.46f),
            hsl(hue2, 0.72f, 0.52f),
            hsl((hue1 + hue2) / 2f + 30, 0.60f, 0.40f),
            hsl(hue2, 0.90f, 0.66f)
        );
    }
}
