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
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;

/**
 * Covers for songs, playlists and artists. A song's own artwork is used whenever it has one, and in a playlist the
 * playlist's profile picture for the rest: see {@link MusicCovers} for where artwork is found, {@link MusicPhoto} for
 * playlists' pictures and {@link MusicCoverPainter} for what is drawn where there is neither.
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

    /** Two hues that go together and stay the same for a name. */
    public static int[] huesFor(String seed) {
        return MusicCoverPainter.hues(seed);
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

    /** Whether an emoji is the plain note every playlist starts with: see {@link MusicCoverPainter#drawNote}. */
    static boolean isNote(String emoji) {
        return MusicLibrary.PLAYLIST_EMOJI[0].equals(emoji);
    }

    /** A playlist's name with its emoji in front, when somebody picked one for it. */
    static String titleOf(MusicLibrary.Playlist playlist) {
        return TextUtils.isEmpty(playlist.emoji) || isNote(playlist.emoji) ? playlist.title : playlist.emoji + " " + playlist.title;
    }

    /**
     * Draws a small endless animation on, 30 times a second: it goes on for as long as a song plays, and more would only
     * cost battery. All of them get their turn in the same frame.
     */
    static void drawOn(View view) {
        view.postInvalidateDelayed(33 - SystemClock.uptimeMillis() % 33);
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
            if (isNote(label)) {
                MusicCoverPainter.drawNote(canvas, rect.centerX(), rect.centerY(), Math.min(w, h) * 0.52f, textPaint);
            } else if (!TextUtils.isEmpty(label)) {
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

    public static CoverDrawable playlistCover(MusicLibrary.Playlist playlist, float radius) {
        return new CoverDrawable(playlist.hue1, playlist.hue2, playlist.emoji, radius);
    }

    public static CoverDrawable artistCover(String name) {
        final int[] hues = huesFor(name);
        return new CoverDrawable(hues[0], hues[1], initials(name), 0, true);
    }

    /** Shows a playlist: its profile picture, or else the cover made of its emoji and colours. */
    static void setPlaylistCover(BackupImageView view, int account, MusicLibrary.Playlist playlist, int sizeDp, int radiusDp) {
        view.setRoundRadius(dp(radiusDp));
        final MusicPhoto photo = MusicPhoto.of(account, playlist);
        if (photo != null) {
            photo.show(view, sizeDp, radiusDp);
        } else {
            view.setImageDrawable(playlistCover(playlist, dp(radiusDp)));
        }
    }

    /**
     * Shows a song's artwork when it has one. Otherwise the picture of the playlist it is shown in, or a drawn cover of
     * its own.
     *
     * @param playlist  null outside of a playlist
     */
    static void setTrackCover(BackupImageView view, MusicLibrary.Track track, MessageObject messageObject, MusicLibrary.Playlist playlist, int sizeDp, int radiusDp) {
        view.setRoundRadius(dp(radiusDp));
        MusicCovers.show(view, track, messageObject, playlist, sizeDp, radiusDp);
    }

    /**
     * A member's avatar as a drawable: their Telegram photo, or the app's coloured initials until it loads. The view
     * that shows it calls {@link #attach()} and {@link #detach()} with its own attach and detach.
     */
    public static final class UserAvatar extends Drawable {
        public final long userId;
        private final ImageReceiver image;
        private final AvatarDrawable placeholder = new AvatarDrawable();
        private final int account;
        private final int intrinsic;
        private boolean attached;
        private boolean known;

        public UserAvatar(View parent, int account, long userId, int sizeDp) {
            this.userId = userId;
            this.account = account;
            intrinsic = dp(sizeDp);
            image = new ImageReceiver(parent);
            // Their colour, until Telegram says who they are.
            placeholder.setInfo(userId);
            image.setImageBitmap(placeholder);
            findUser();
        }

        private void findUser() {
            final TLRPC.User user = known ? null : MessagesController.getInstance(account).getUser(userId);
            if (user != null) {
                known = true;
                placeholder.setInfo(account, user);
                image.setForUserOrChat(user, placeholder);
            }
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
            findUser();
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

}
