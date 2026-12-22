/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.LruCache;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.BackupImageView;

import java.io.File;
import java.util.HashSet;

/**
 * Finds songs' pictures for rows and cards: the artwork that came with the song, the one inside its file, the picture of
 * the playlist it is shown in, or a drawn cover of its own. A channel's logo stamped on all its songs is no artwork: see
 * {@link MusicLibrary#hasStamp}.
 */
final class MusicCovers {

    /** Artwork from files is kept about this wide for rows. */
    private static final int ROW_SIDE = 160;

    private static final LruCache<String, Bitmap> drawn = new BitmapCache(4 * 1024 * 1024);
    private static final LruCache<String, Bitmap> embedded = new BitmapCache(6 * 1024 * 1024) {
        @Override
        protected void entryRemoved(boolean evicted, String key, Bitmap old, Bitmap next) {
            if (evicted) {
                AndroidUtilities.runOnUIThread(() -> asked.remove(key));
            }
        }
    };
    /** Songs whose files were looked into for artwork. */
    private static final HashSet<String> asked = new HashSet<>();

    private static class BitmapCache extends LruCache<String, Bitmap> {
        BitmapCache(int bytes) {
            super(bytes);
        }

        @Override
        protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getByteCount();
        }
    }

    private MusicCovers() {
    }

    static void show(BackupImageView view, MusicLibrary.Track track, MessageObject messageObject, MusicLibrary.Playlist playlist, int sizeDp, int radiusDp) {
        final String key = track == null ? null : track.key;
        // Rows are reused: a picture that arrives late must find the song it belongs to still there.
        view.setTag(key);
        final int account = messageObject == null ? UserConfig.selectedAccount : messageObject.currentAccount;
        if (messageObject != null && MusicLibrary.getInstance(account).hasStamp(messageObject)) {
            showInstead(view, account, track, playlist, sizeDp, radiusDp);
            return;
        }
        final Bitmap own = messageObject != null && messageObject.audioCover != null ? messageObject.audioCover : key == null ? null : embedded.get(key);
        if (own != null) {
            view.setImageBitmap(own);
            return;
        }
        final TLRPC.Document document = messageObject == null ? null : messageObject.getDocument();
        final TLRPC.PhotoSize thumb = thumb(document, dp(sizeDp));
        if (thumb != null) {
            final Bitmap preview = preview(document);
            final Drawable until = drawable(preview != null ? preview : drawn(track, dp(sizeDp)));
            view.setImage(ImageLocation.getForDocument(thumb, document), sizeDp + "_" + sizeDp, until, messageObject);
            return;
        }
        showInstead(view, account, track, playlist, sizeDp, radiusDp);
        if (key != null && track.path == null && messageObject != null) {
            lookIntoFile(view, key, messageObject);
        }
    }

    /** What a song without artwork shows: its playlist's profile picture, or a cover drawn for the song. */
    private static void showInstead(BackupImageView view, int account, MusicLibrary.Track track, MusicLibrary.Playlist playlist, int sizeDp, int radiusDp) {
        final MusicPhoto photo = MusicPhoto.of(account, playlist);
        if (photo != null) {
            photo.show(view, sizeDp, radiusDp);
        } else {
            view.setImageBitmap(drawn(track, dp(sizeDp)));
        }
    }

    /** A song without a thumbnail may still have artwork inside its file, once the file is on this phone. */
    private static void lookIntoFile(BackupImageView view, String key, MessageObject messageObject) {
        if (!asked.add(key)) {
            return;
        }
        final int account = messageObject.currentAccount;
        final TLRPC.Message message = messageObject.messageOwner;
        Utilities.globalQueue.postRunnable(() -> {
            final Bitmap bitmap = readFile(account, null, message, ROW_SIDE, Bitmap.Config.RGB_565);
            if (bitmap != null) {
                AndroidUtilities.runOnUIThread(() -> {
                    embedded.put(key, bitmap);
                    if (key.equals(view.getTag())) {
                        view.setImageBitmap(bitmap);
                    }
                });
            }
        });
    }

    /** The artwork inside a song's file, or null when it has none or is not on this phone. Not for the UI thread. */
    static Bitmap readFile(int account, String path, TLRPC.Message message, int side, Bitmap.Config config) {
        final File file = path != null ? new File(path) : message == null ? null : FileLoader.getInstance(account).getPathToMessage(message);
        return file == null || !file.exists() || file.length() == 0 ? null : MusicLibrary.readEmbeddedCover(file.getAbsolutePath(), side, config);
    }

    /** The stage found artwork in a song's file: its row shows it too. */
    static void keep(String key, Bitmap artwork) {
        asked.add(key);
        final float scale = ROW_SIDE / (float) Math.min(artwork.getWidth(), artwork.getHeight());
        embedded.put(key, scale >= 1 ? artwork : Bitmap.createScaledBitmap(artwork, Math.round(artwork.getWidth() * scale), Math.round(artwork.getHeight() * scale), true));
    }

    static boolean hasOwn(String key) {
        return embedded.get(key) != null;
    }

    private static Bitmap drawn(MusicLibrary.Track track, int size) {
        final String seed = seed(track);
        final String key = size + "\u0000" + seed;
        Bitmap bitmap = drawn.get(key);
        if (bitmap == null) {
            drawn.put(key, bitmap = MusicCoverPainter.paint(seed, size));
        }
        return bitmap;
    }

    /** What a song's drawn cover is made from: the same on every phone. */
    static String seed(MusicLibrary.Track track) {
        return track == null ? "" : track.title + "\u0000" + track.performer;
    }

    private static Drawable drawable(Bitmap bitmap) {
        return new BitmapDrawable(ApplicationLoader.applicationContext.getResources(), bitmap);
    }

    /**
     * The document's smallest thumbnail that fills {@code side} pixels, or its largest one. (Asking the app for the
     * closest one not above that size gives the tiny blurred preview for a row, and the row looks as if it had none.)
     */
    static TLRPC.PhotoSize thumb(TLRPC.Document document, int side) {
        TLRPC.PhotoSize best = null;
        if (document != null && document.thumbs != null) {
            for (TLRPC.PhotoSize size : document.thumbs) {
                if (!(size instanceof TLRPC.TL_photoSize || size instanceof TLRPC.TL_photoSizeProgressive || size instanceof TLRPC.TL_photoCachedSize)) {
                    continue;
                }
                if (best == null || MusicPictures.isBetter(Math.min(size.w, size.h), Math.min(best.w, best.h), side)) {
                    best = size;
                }
            }
        }
        return best;
    }

    /** Telegram's tiny blurred preview of a document's picture, which comes with the message itself. */
    static Bitmap preview(TLRPC.Document document) {
        if (document != null && document.thumbs != null) {
            for (TLRPC.PhotoSize size : document.thumbs) {
                if (size instanceof TLRPC.TL_photoStrippedSize) {
                    return ImageLoader.getStrippedPhotoBitmap(size.bytes, "b");
                }
            }
        }
        return null;
    }
}
