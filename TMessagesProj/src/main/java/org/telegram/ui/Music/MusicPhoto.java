/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.music.MusicCloud;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.BackupImageView;

import java.io.File;

/**
 * A playlist's profile picture: its own, or its group's photo when it is shared. The songs in it that have no cover of
 * their own show it too.
 */
final class MusicPhoto {

    /** Up to this size Telegram's small photo of a chat, 160 pixels wide, is sharp enough. */
    private static final int SMALL_DP = 56;

    /** Tells pictures apart: another picture has another key. */
    final String key;
    /** The playlist's own picture, or null for a group's photo. */
    final File file;
    /** A group's photo in full. */
    final ImageLocation big;
    private final ImageLocation small;
    /** The tiny blurred preview that comes with a group, or null. */
    final Bitmap preview;
    final TLRPC.Chat chat;
    final MusicLibrary.Playlist playlist;

    private MusicPhoto(MusicLibrary.Playlist playlist, File file) {
        this.playlist = playlist;
        this.file = file;
        key = "photo:" + file.getName();
        big = small = ImageLocation.getForPath(file.getPath());
        preview = null;
        chat = null;
    }

    private MusicPhoto(MusicLibrary.Playlist playlist, int account, TLRPC.Chat chat) {
        this.playlist = playlist;
        this.chat = chat;
        key = "photo:" + chat.id + ":" + chat.photo.photo_id;
        big = ImageLocation.getForChat(account, chat, ImageLocation.TYPE_BIG);
        small = ImageLocation.getForChat(account, chat, ImageLocation.TYPE_SMALL);
        preview = chat.photo.strippedBitmap == null ? null : chat.photo.strippedBitmap.getBitmap();
        file = null;
    }

    /** The playlist's picture, or null when it has none and shows its emoji instead. */
    static MusicPhoto of(int account, MusicLibrary.Playlist playlist) {
        if (playlist != null) {
            final MusicLibrary library = MusicLibrary.getInstance(account);
            switch (library.pictureKind(playlist)) {
                case MusicLibrary.PICTURE_OWN:
                    return new MusicPhoto(playlist, library.photoFile(playlist));
                case MusicLibrary.PICTURE_GROUP:
                    final MusicPhoto photo = new MusicPhoto(playlist, account, MusicCloud.getInstance(account).getChat(playlist));
                    return photo.big == null && photo.preview == null ? null : photo;
            }
        }
        return null;
    }

    static boolean same(MusicPhoto a, MusicPhoto b) {
        return a == b || a != null && b != null && a.key.equals(b.key);
    }

    /** Shows the picture; until it is loaded, its preview or the playlist's colours. */
    void show(BackupImageView view, int sizeDp, int radiusDp) {
        final Drawable until = preview != null
            ? new BitmapDrawable(ApplicationLoader.applicationContext.getResources(), preview)
            : new MusicArt.CoverDrawable(playlist.hue1, playlist.hue2, null, dp(radiusDp));
        final String filter = sizeDp + "_" + sizeDp;
        if (sizeDp <= SMALL_DP || big == small) {
            view.setImage(small, filter, until, chat);
        } else {
            view.setImage(big, filter, small, "50_50", until, null, 0, 0, chat);
        }
    }
}
