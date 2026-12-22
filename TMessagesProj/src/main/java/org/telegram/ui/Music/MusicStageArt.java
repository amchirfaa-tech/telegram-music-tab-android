/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.View;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.CubicBezierInterpolator;

import java.util.HashMap;

/**
 * The player's wallpaper: the playing song's cover across the whole width, from the top edge of the screen down to the
 * song's name, where it melts into a dark shade of its own colours that the controls stand on. For a song without a
 * cover, and while nothing plays, it is the playlist's profile picture. It follows Telegram's profile photo opened wide:
 * a picture first, words on top of it.
 * <p>
 * White text stays readable on any cover: how dark the picture gets behind the header is worked out from the picture
 * itself, so a dark cover keeps its colours and a white one is toned down just enough.
 */
@SuppressLint("ViewConstructor")
final class MusicStageArt extends View implements NotificationCenter.NotificationCenterDelegate {

    /** Where a picture comes from, worst first: a better one replaces it when it arrives. */
    static final int DRAWN = 0;
    static final int PREVIEW = 1;
    static final int THUMB = 2;
    static final int FILE = 3;

    /** The most a picture's short side needs, in pixels. */
    private static final int MAX_SIDE = 1080;
    /** Pictures smaller than this would be a blur across the screen: they are shown sharp in the middle, on a soft copy. */
    private static final int MIN_SIDE = 200;
    private static final int FADE_MS = 380;
    /** How long to wait for a thumbnail before something else takes its place. */
    private static final int WAIT_MS = 600;
    /** How long the picture before stays while the playlist's one is loaded, before its blurred preview comes up. */
    private static final int PREVIEW_WAIT_MS = 250;
    /** How far under the words the picture is gone, and how far under the buttons the header's shade is, in dp. */
    private static final int MELT = 36;
    private static final int TOP_FADE = 84;
    /** Without buttons under the header, its shade and the soft picture behind it still need this much to end in, in dp. */
    private static final int HEADER_FADE = 20;
    /** How far under the buttons the picture gets sharp, in dp. Behind the header it is soft. */
    private static final int SOFT = 28;

    private static final LruCache<String, Picture> pictures = new LruCache<>(4);

    /** A cover made ready for the stage. */
    static final class Picture {
        final String key;
        final int quality;
        final Bitmap bitmap;
        /** The cover itself when it is too small to fill the stage: {@link #bitmap} is a soft copy of it then. */
        final Bitmap tile;
        /** A soft copy for behind the header, where writing on the cover would mix with the header's; or null. */
        final Bitmap soft;
        /** The dark shade of its colours under the song's name and the controls. */
        final int base;
        /** How dark the picture must get behind the header, 0 to 1. */
        final float scrim;
        /** Shown on the picture: a playlist's emoji. */
        final String emoji;

        private Picture(String key, int quality, Bitmap bitmap, Bitmap tile, Bitmap soft, int base, float scrim, String emoji) {
            this.key = key;
            this.quality = quality;
            this.bitmap = bitmap;
            this.tile = tile;
            this.soft = soft;
            this.base = base;
            this.scrim = scrim;
            this.emoji = emoji;
        }

        static Picture of(String key, int quality, Bitmap source, String emoji) {
            Bitmap bitmap = source;
            final int side = Math.min(source.getWidth(), source.getHeight());
            if (side > MAX_SIDE * 1.25f) {
                final float scale = MAX_SIDE / (float) side;
                bitmap = Bitmap.createScaledBitmap(source, Math.round(source.getWidth() * scale), Math.round(source.getHeight() * scale), true);
            }
            final int n = 24;
            final int[] pixels = new int[n * n];
            shrink(bitmap, n).getPixels(pixels, 0, n, 0, 0, n, n);
            Bitmap tile = null;
            Bitmap soft = null;
            if (quality >= THUMB && side < MIN_SIDE) {
                tile = bitmap;
                bitmap = soften(source, 8);
            } else if (emoji == null) {
                soft = soften(bitmap, 4);
            }
            // The header lies over the first two fifths.
            return new Picture(key, quality, bitmap, tile, soft, baseOf(pixels), MusicPictures.shadeFor(MusicPictures.brightness(pixels, n * n * 2 / 5)), emoji);
        }

        private static Bitmap soften(Bitmap source, int radius) {
            final Bitmap bitmap = shrink(source, 48).copy(Bitmap.Config.ARGB_8888, true);
            Utilities.stackBlurBitmap(bitmap, radius);
            return bitmap;
        }
    }

    private final int currentAccount;
    private final ImageReceiver thumbImage = new ImageReceiver(this);
    private final ImageReceiver photoImage = new ImageReceiver(this);
    private final Runnable showInstead = this::showInstead;
    private final Runnable showPreview = this::showPreview;
    private String wanted;
    private MusicLibrary.Track song;
    private MessageObject message;
    /** The song's picture is only its channel's logo: that is no cover. */
    private boolean stamped;
    /** The playlist's profile picture, if it has one; and the one {@link #photoImage} loads. */
    private MusicPhoto photo;
    private MusicPhoto loading;
    /** The song has no cover, or none yet: something else is shown in its place. */
    private boolean instead;
    private Picture previous;
    private Picture current;
    private float fade = 1f;
    private ValueAnimator animator;
    private Runnable onArtworkFound;

    private float artRight;
    private float artBottom;
    private float headerBottom;
    private float clearTop;
    private float fadeEnd;
    private float textTop;
    private float textBottom;
    private boolean fadesAtRight;
    private float dim;

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint tilePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    /** The soft copies as they lie behind the header now: of the current picture and, while it gives way, the one before. */
    private final HashMap<Picture, Bitmap> veils = new HashMap<>();
    private final Paint basePaint = new Paint();
    private final Paint topPaint = new Paint();
    private final Paint bottomPaint = new Paint();
    private final Paint sidePaint = new Paint();
    private final Paint lightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint emojiPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final RectF tileRect = new RectF();
    private int shadedBase;
    private float shadedScrim = -1;
    private boolean shadesValid;

    MusicStageArt(Context context, int account) {
        super(context);
        currentAccount = account;
        emojiPaint.setColor(0xFFFFFFFF);
        emojiPaint.setTextAlign(Paint.Align.CENTER);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        thumbImage.setDelegate((receiver, set, thumb, memCache) -> onThumb(receiver, set && !thumb));
        photoImage.setDelegate((receiver, set, thumb, memCache) -> onPhoto(receiver, set && !thumb));
    }

    /** Told when a file turned out to have artwork, which rows can show too. */
    void setOnArtworkFound(Runnable runnable) {
        onArtworkFound = runnable;
    }

    // ------------------------------------------------------------------ which picture

    /** Shows a song's cover: the best at hand now, and better ones as they arrive. One without gets the playlist's picture. */
    void showSong(MusicLibrary.Track track, MessageObject messageObject, MusicPhoto playlistPhoto) {
        final boolean newPhoto = !MusicPhoto.same(photo, playlistPhoto);
        message = messageObject;
        song = track;
        photo = playlistPhoto;
        if (track.key.equals(wanted)) {
            if (newPhoto && instead) {
                showInstead();
            }
            return;
        }
        want(track.key);
        stamped = MusicLibrary.getInstance(currentAccount).hasStamp(messageObject);
        final Picture ready = pictures.get(track.key);
        if (ready != null && (ready.quality == DRAWN ? photo == null : !stamped)) {
            instead = ready.quality == DRAWN;
            show(ready);
        } else if (stamped) {
            showInstead();
        }
        if (!stamped && (ready == null || ready.quality < FILE)) {
            lookIntoFile();
        }
    }

    /** Nothing plays: the playlist's profile picture, or else its colours with its emoji on them. */
    void showPlaylist(MusicLibrary.Playlist playlist, MusicPhoto playlistPhoto) {
        song = null;
        message = null;
        photo = playlistPhoto;
        final String key = photo != null ? photo.key : coverKey(playlist);
        if (key.equals(wanted)) {
            return;
        }
        want(key);
        if (photo != null) {
            showPhoto();
        } else {
            show(cover(playlist));
        }
    }

    private static String coverKey(MusicLibrary.Playlist playlist) {
        return "playlist:" + playlist.hue1 + ":" + playlist.hue2 + ":" + playlist.emoji;
    }

    private static Picture cover(MusicLibrary.Playlist playlist) {
        final String key = coverKey(playlist);
        Picture picture = pictures.get(key);
        if (picture == null) {
            // Soft colours need few pixels, so it is there at once.
            picture = Picture.of(key, FILE, MusicCoverPainter.paintPlaylist(playlist.hue1, playlist.hue2, 256), playlist.emoji);
            pictures.put(key, picture);
        }
        return picture;
    }

    private void want(String key) {
        wanted = key;
        instead = false;
        thumbImage.clearImage();
        photoImage.clearImage();
        AndroidUtilities.cancelRunOnUIThread(showInstead);
        AndroidUtilities.cancelRunOnUIThread(showPreview);
    }

    private boolean shows(String key) {
        return current != null && current.key.equals(key);
    }

    private void lookIntoFile() {
        final String key = wanted;
        final String path = song.path;
        final TLRPC.Message stored = message == null ? null : message.messageOwner;
        Utilities.globalQueue.postRunnable(() -> {
            Picture found = null;
            try {
                final Bitmap artwork = MusicCovers.readFile(currentAccount, path, stored, MAX_SIDE * 2 / 3, Bitmap.Config.ARGB_8888);
                if (artwork != null) {
                    found = Picture.of(key, FILE, artwork, null);
                }
            } catch (Throwable e) {
                FileLog.e(e);
            }
            final Picture picture = found;
            AndroidUtilities.runOnUIThread(() -> {
                if (picture != null) {
                    if (path == null && !MusicCovers.hasOwn(key)) {
                        MusicCovers.keep(key, picture.tile != null ? picture.tile : picture.bitmap);
                        if (onArtworkFound != null) {
                            onArtworkFound.run();
                        }
                    }
                    onPicture(picture);
                } else if (key.equals(wanted) && (!shows(key) || current.quality < THUMB)) {
                    loadThumb();
                }
            });
        });
    }

    private void loadThumb() {
        final TLRPC.Document document = message == null ? null : message.getDocument();
        final TLRPC.PhotoSize thumb = MusicCovers.thumb(document, MAX_SIDE);
        if (thumb == null) {
            showInstead();
            return;
        }
        final Bitmap preview = shows(wanted) ? null : MusicCovers.preview(document);
        if (preview != null) {
            onPicture(Picture.of(wanted, PREVIEW, preview, null));
        } else {
            AndroidUtilities.runOnUIThread(showInstead, WAIT_MS);
        }
        thumbImage.setImage(ImageLocation.getForDocument(thumb, document), null, null, null, message, 0);
    }

    private void onThumb(ImageReceiver receiver, boolean loaded) {
        final Bitmap bitmap = loaded ? receiver.getBitmap() : null;
        final String key = wanted;
        if (bitmap == null || bitmap.isRecycled() || song == null || !song.key.equals(key)) {
            return;
        }
        // The app may recycle its own copy.
        final Bitmap copy = bitmap.copy(Bitmap.Config.ARGB_8888, false);
        if (copy != null) {
            Utilities.globalQueue.postRunnable(() -> {
                final Picture picture = Picture.of(key, THUMB, copy, null);
                AndroidUtilities.runOnUIThread(() -> onPicture(picture));
            });
        }
    }

    /** What stands in for a song's cover: the playlist's profile picture, or a cover drawn for the song. */
    private void showInstead() {
        AndroidUtilities.cancelRunOnUIThread(showInstead);
        if (song == null || shows(song.key) && current.quality > DRAWN) {
            return;
        }
        instead = true;
        if (photo != null) {
            showPhoto();
        } else {
            drawCover();
        }
    }

    /** The playlist's profile picture: from memory, from its file, or from Telegram. */
    private void showPhoto() {
        final MusicPhoto p = photo;
        final Picture ready = pictures.get(p.key);
        if (ready != null) {
            show(ready);
            if (ready.quality == FILE) {
                return;
            }
        }
        if (p.file != null) {
            Utilities.globalQueue.postRunnable(() -> {
                Picture made = null;
                try {
                    final Bitmap bitmap = BitmapFactory.decodeFile(p.file.getPath());
                    made = bitmap == null ? null : Picture.of(p.key, FILE, bitmap, null);
                } catch (Throwable e) {
                    FileLog.e(e);
                }
                final Picture picture = made;
                AndroidUtilities.runOnUIThread(() -> {
                    if (picture != null) {
                        onPicture(picture);
                    } else if (MusicPhoto.same(photo, p) && !shows(p.key)) {
                        show(cover(p.playlist));
                    }
                });
            });
            return;
        }
        if (ready == null) {
            if (current == null) {
                showPreview();
            } else {
                AndroidUtilities.runOnUIThread(showPreview, PREVIEW_WAIT_MS);
            }
        }
        loading = p;
        photoImage.setImage(p.big, null, null, null, p.chat, 0);
    }

    private void showPreview() {
        if (photo != null && photo.preview != null) {
            onPicture(Picture.of(photo.key, PREVIEW, photo.preview, null));
        }
    }

    private void onPhoto(ImageReceiver receiver, boolean loaded) {
        final Bitmap bitmap = loaded ? receiver.getBitmap() : null;
        if (bitmap == null || bitmap.isRecycled()) {
            return;
        }
        final String key = loading.key;
        // The app may recycle its own copy.
        final Bitmap copy = bitmap.copy(Bitmap.Config.ARGB_8888, false);
        if (copy != null) {
            Utilities.globalQueue.postRunnable(() -> {
                final Picture picture = Picture.of(key, FILE, copy, null);
                AndroidUtilities.runOnUIThread(() -> onPicture(picture));
            });
        }
    }

    private void drawCover() {
        if (song == null || shows(song.key)) {
            return;
        }
        final String key = song.key;
        final String seed = MusicCovers.seed(song);
        Utilities.globalQueue.postRunnable(() -> {
            final Picture picture = Picture.of(key, DRAWN, MusicCoverPainter.paint(seed, MAX_SIDE * 3 / 4), null);
            AndroidUtilities.runOnUIThread(() -> onPicture(picture));
        });
    }

    private void onPicture(Picture picture) {
        final Picture before = pictures.get(picture.key);
        if (before == null || before.quality < picture.quality) {
            pictures.put(picture.key, picture);
        }
        if (picture.key.equals(wanted)) {
            if (picture.quality == DRAWN ? photo == null && !shows(wanted) : !shows(wanted) || current.quality < picture.quality) {
                AndroidUtilities.cancelRunOnUIThread(showInstead);
                show(picture);
            }
        } else if (instead && photo != null && picture.key.equals(photo.key)) {
            // The playlist's picture, unless the song's own cover came first.
            if (shows(wanted) ? current.quality == DRAWN : !shows(photo.key) || current.quality < picture.quality) {
                show(picture);
            }
        }
    }

    /** One cover gives way to the next: the same place, so the eye stays where it is. */
    private void show(Picture picture) {
        if (picture == current) {
            return;
        }
        if (animator != null) {
            animator.cancel();
        }
        previous = current;
        current = picture;
        veils.clear();
        if (previous == null || !isShown()) {
            previous = null;
            fade = 1f;
            invalidate();
            return;
        }
        fade = 0f;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(FADE_MS);
        animator.setInterpolator(CubicBezierInterpolator.EASE_OUT);
        animator.addUpdateListener(a -> {
            fade = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (animator == animation) {
                    animator = null;
                    previous = null;
                    fade = 1f;
                    invalidate();
                }
            }
        });
        animator.start();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        thumbImage.onAttachedToWindow();
        photoImage.onAttachedToWindow();
        NotificationCenter.getInstance(currentAccount).addObserver(this, NotificationCenter.fileLoaded);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        thumbImage.onDetachedFromWindow();
        photoImage.onDetachedFromWindow();
        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.fileLoaded);
        AndroidUtilities.cancelRunOnUIThread(showInstead);
        AndroidUtilities.cancelRunOnUIThread(showPreview);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        // The song has arrived while it plays: the artwork inside its file is sharper than Telegram's thumbnail.
        if (id == NotificationCenter.fileLoaded && song != null && song.path == null && !stamped && message != null && message.getDocument() != null
            && (!shows(song.key) || current.quality < FILE) && FileLoader.getAttachFileName(message.getDocument()).equals(args[0])) {
            lookIntoFile();
        }
    }

    /** Pictures of the size of a screen are kept while the screen is open. */
    static void release() {
        pictures.evictAll();
    }

    // ------------------------------------------------------------------ where it goes

    /**
     * @param right       where the picture ends: the window's edge, or the tracklist's beside it
     * @param header      the header's lower edge
     * @param top         where the open part of the picture starts, under the buttons
     * @param text        the song's name, or whatever stands in its place
     * @param textEnd     the lower edge of that text
     * @param besideList  the tracklist is beside the stage, so the picture fades out towards it
     */
    void setPlaces(float right, float header, float top, float text, float textEnd, boolean besideList) {
        artRight = right;
        headerBottom = header;
        clearTop = top;
        fadeEnd = Math.max(top, header + dp(HEADER_FADE));
        textTop = text;
        // The shade deepens over some height, also where no words stand: an edge would show otherwise.
        textBottom = Math.max(textEnd, text + dp(MELT));
        fadesAtRight = besideList;
        shadesValid = false;
        veils.clear();
        invalidate();
    }

    /** The tracklist rises over the stage: the picture steps back behind it. */
    void setDim(float value) {
        if (dim != value) {
            dim = value;
            invalidate();
        }
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth();
        final int h = getHeight();
        if (current == null || w == 0 || h == 0) {
            canvas.drawColor(0xFF14101E);
            return;
        }
        final int base = previous == null ? current.base : ColorUtils.blendARGB(previous.base, current.base, fade);
        final float scrim = previous == null ? current.scrim : AndroidUtilities.lerp(previous.scrim, current.scrim, fade);
        basePaint.setColor(base);
        canvas.drawRect(0, 0, w, h, basePaint);
        // A cover is square: it takes the full width, and as much height as it needs to melt into its shade.
        artBottom = Math.min(h, Math.max(artRight, textBottom + dp(MELT)));
        if (previous != null) {
            drawPicture(canvas, previous, 1f);
        }
        drawPicture(canvas, current, previous == null ? 1f : fade);
        shade(w, h, base, scrim);
        canvas.drawRect(0, 0, w, fadeEnd + dp(TOP_FADE), topPaint);
        canvas.drawRect(0, fadeTop(), w, h, bottomPaint);
        if (fadesAtRight) {
            canvas.drawRect(artRight - dp(96), 0, w, h, sidePaint);
        }
        if (previous != null) {
            drawOnTop(canvas, previous, 1f - fade);
        }
        drawOnTop(canvas, current, previous == null ? 1f : fade);
        if (dim > 0) {
            canvas.drawColor(Color.argb((int) (0x70 * dim), 0, 0, 0));
        }
    }

    private void drawPicture(Canvas canvas, Picture picture, float alpha) {
        final int bw = picture.bitmap.getWidth();
        final int bh = picture.bitmap.getHeight();
        dst.set(0, 0, artRight, artBottom);
        final float scale = Math.max(dst.width() / bw, dst.height() / bh);
        final int cw = Math.min(bw, Math.round(dst.width() / scale));
        final int ch = Math.min(bh, Math.round(dst.height() / scale));
        src.set((bw - cw) / 2, (bh - ch) / 2, (bw - cw) / 2 + cw, (bh - ch) / 2 + ch);
        paint.setAlpha((int) (255 * alpha));
        canvas.drawBitmap(picture.bitmap, src, dst, paint);
        if (picture.soft != null) {
            // It lies where the whole picture would, over the edges too.
            final float w = bw * scale;
            final float h = bh * scale;
            dst.set((artRight - w) / 2f, (artBottom - h) / 2f, (artRight + w) / 2f, (artBottom + h) / 2f);
            Bitmap veil = veils.get(picture);
            if (veil == null) {
                veils.put(picture, veil = veil(picture.soft, dst.top, h));
            }
            canvas.save();
            // One more row, in which it fades out to nothing.
            canvas.clipRect(0, 0, artRight, Math.min(artBottom, fadeEnd + dp(SOFT) + h / veil.getHeight()));
            canvas.drawBitmap(veil, null, dst, paint);
            canvas.restore();
        }
    }

    /**
     * A soft copy that is gone where the picture is to be seen: whole behind the header, thinner behind the buttons. It
     * is small and drawn large, so its steps are smoothed out.
     */
    private Bitmap veil(Bitmap soft, float top, float height) {
        final int n = soft.getWidth();
        final int rows = soft.getHeight();
        final int[] pixels = new int[n * rows];
        soft.getPixels(pixels, 0, n, 0, 0, n, rows);
        for (int row = 0; row < rows; row++) {
            final float y = top + (row + 0.5f) * height / rows;
            final float left;
            if (y <= fadeEnd) {
                left = 1f - 0.4f * Math.max(0, (y - headerBottom) / (fadeEnd - headerBottom));
            } else {
                left = Math.max(0, 0.6f * (1f - (y - fadeEnd) / dp(SOFT)));
            }
            final int alpha = (int) (255 * left) << 24;
            for (int i = row * n; i < (row + 1) * n; i++) {
                pixels[i] = alpha | pixels[i] & 0xFFFFFF;
            }
        }
        return Bitmap.createBitmap(pixels, n, rows, Bitmap.Config.ARGB_8888);
    }

    /** What stands sharp in the open part of the picture: a small cover, or a playlist's emoji. */
    private void drawOnTop(Canvas canvas, Picture picture, float alpha) {
        final float room = textTop - dp(12) - clearTop;
        final float cx = artRight / 2f;
        final float cy = clearTop + room / 2f;
        if (picture.tile != null) {
            final float side = Math.max(dp(56), Math.min(room, dp(176)));
            tileRect.set(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2);
            final BitmapShader shader = new BitmapShader(picture.tile, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            final float scale = side / Math.min(picture.tile.getWidth(), picture.tile.getHeight());
            final Matrix matrix = new Matrix();
            matrix.setScale(scale, scale);
            matrix.postTranslate(cx - picture.tile.getWidth() * scale / 2, cy - picture.tile.getHeight() * scale / 2);
            shader.setLocalMatrix(matrix);
            tilePaint.setShader(shader);
            tilePaint.setAlpha((int) (255 * alpha));
            canvas.drawRoundRect(tileRect, dp(22), dp(22), tilePaint);
        }
        if (!TextUtils.isEmpty(picture.emoji)) {
            final float size = Math.max(dp(44), Math.min(room * 0.66f, dp(116)));
            emojiPaint.setAlpha((int) (255 * alpha));
            if (MusicArt.isNote(picture.emoji)) {
                MusicCoverPainter.drawNote(canvas, cx, cy, size, emojiPaint);
                return;
            }
            lightPaint.setShader(new RadialGradient(cx, cy, size * 1.25f, (int) (0x55 * alpha) << 24 | 0xFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, size * 1.25f, lightPaint);
            emojiPaint.setTextSize(size);
            final Paint.FontMetrics fm = emojiPaint.getFontMetrics();
            canvas.drawText(picture.emoji, cx, cy - (fm.ascent + fm.descent) / 2f, emojiPaint);
        }
    }

    private float fadeTop() {
        // In a low window the words stand right under the header: the shade starts behind it then, or an edge would show.
        return Math.max(Math.min(headerBottom, textTop - dp(MELT)), textTop - dp(104));
    }

    /** The shades over the picture: behind the header, and from above the song's name down to the controls. */
    private void shade(int w, int h, int base, float scrim) {
        if (shadesValid && shadedBase == base && shadedScrim == scrim) {
            return;
        }
        shadesValid = true;
        shadedBase = base;
        shadedScrim = scrim;
        // Several steps, so that no edge shows where a shade ends.
        final float topEnd = fadeEnd + dp(TOP_FADE);
        topPaint.setShader(new LinearGradient(0, 0, 0, topEnd,
            new int[]{black(scrim), black(scrim), black(scrim * 0.66f), black(scrim * 0.3f), black(scrim * 0.09f), 0},
            new float[]{0, headerBottom / topEnd, fadeEnd / topEnd, (fadeEnd + dp(TOP_FADE * 0.35f)) / topEnd, (fadeEnd + dp(TOP_FADE * 0.68f)) / topEnd, 1}, Shader.TileMode.CLAMP));
        final float from = fadeTop();
        final float length = Math.max(1, h - from);
        final float text = Math.max(0.01f, (textTop - from) / length);
        final float textEnd = Math.min(0.97f, Math.max(text + 0.01f, (textBottom - from) / length));
        final int clear = base & 0x00FFFFFF;
        bottomPaint.setShader(new LinearGradient(0, from, 0, h,
            new int[]{clear, clear | 0x4D000000, clear | 0xBF000000, clear | 0xEB000000, clear | 0xFF000000, clear | 0xFF000000},
            new float[]{0, text * 0.55f, text, textEnd, Math.min(0.99f, textEnd + dp(MELT) / length), 1}, Shader.TileMode.CLAMP));
        if (fadesAtRight) {
            sidePaint.setShader(new LinearGradient(artRight - dp(96), 0, artRight, 0, clear, clear | 0xFF000000, Shader.TileMode.CLAMP));
        }
    }

    private static int black(float alpha) {
        return (int) (255 * Math.max(0, Math.min(1, alpha))) << 24;
    }

    // ------------------------------------------------------------------ colours

    /** A small copy of a picture in which every pixel stands for its whole patch, not for one dot in it. */
    private static Bitmap shrink(Bitmap source, int side) {
        Bitmap bitmap = source;
        while (bitmap.getWidth() > side * 2 && bitmap.getHeight() > side * 2) {
            bitmap = Bitmap.createScaledBitmap(bitmap, bitmap.getWidth() / 2, bitmap.getHeight() / 2, true);
        }
        return Bitmap.createScaledBitmap(bitmap, side, side, true);
    }

    /** A dark shade of a picture's main colour; grey pictures give a neutral one. */
    static int baseOf(int[] pixels) {
        double x = 0;
        double y = 0;
        double chroma = 0;
        double light = 0;
        for (int pixel : pixels) {
            final int r = pixel >> 16 & 0xFF;
            final int g = pixel >> 8 & 0xFF;
            final int b = pixel & 0xFF;
            final int max = Math.max(r, Math.max(g, b));
            final int min = Math.min(r, Math.min(g, b));
            final double c = (max - min) / 255.0;
            light += (max + min) / 510.0;
            chroma += c;
            if (c > 0) {
                final double hue = Math.toRadians(max == r ? 60.0 * (g - b) / (max - min) : max == g ? 60.0 * (b - r) / (max - min) + 120 : 60.0 * (r - g) / (max - min) + 240);
                x += Math.cos(hue) * c;
                y += Math.sin(hue) * c;
            }
        }
        chroma /= pixels.length;
        light /= pixels.length;
        final double hue = Math.toDegrees(Math.atan2(y, x));
        final double saturation = Math.min(0.5, chroma * 1.5);
        return MusicArt.hsl((float) hue, (float) saturation, (float) (0.085 + 0.05 * Math.min(1, light * 1.6)));
    }
}
