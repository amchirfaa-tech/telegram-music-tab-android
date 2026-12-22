/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.text.TextUtils;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * The Music tab's library and playlists for one account.
 * <p>
 * Songs are references to documents the user can already reach in Telegram: a song from a chat keeps its original
 * message (peer and id, plus a cached copy), so nothing is uploaded again and the file reference can be refreshed
 * through that message. A song from the phone keeps its path.
 * <p>
 * A playlist is either on this phone only, or shared: then it lives in a group chat, its songs are the group's music
 * and its members are the group's members, kept in step by {@link MusicCloud}. The library is stored on the device.
 */
public class MusicLibrary {

    /** The account owner in playlists on this phone. In shared playlists people are their real user ids. */
    public static final long ME = 0;

    public static final String[] PLAYLIST_EMOJI = {"🎵", "🎉", "⚡", "❤️", "🌙", "🚗", "🔥", "🎧", "☀️", "🌊"};
    public static final int[] PLAYLIST_HUES = {268, 350, 28, 200, 150, 225};

    // ------------------------------------------------------------------ model

    public static final class Track {
        /** {@code doc<id>} for a document from a chat, {@code file:<path>} for a file from the phone. */
        public String key;
        public String title;
        public String performer;
        /** From the file's own tags once it is on the device: Telegram's audio attribute has no album. */
        public String album;
        public boolean albumChecked;
        public double duration;
        public long dialogId;
        public int messageId;
        public String path;
        public long addedBy;
        public long addedAt;
        public boolean inLibrary;
        byte[] message;
        MessageObject messageObject;
        /** Marks the picture that came with the song: equal for equal pictures, 0 for none. See {@link #hasStamp}. */
        long picture;
        /** Its file's name and size, once somebody asked. See {@link #fileOf}. */
        String file;

        public boolean isFromPhone() {
            return path != null;
        }

        public String artistName() {
            return cleanArtist(performer);
        }
    }

    /**
     * The artist in a song's performer tag. Music channels often stamp it with an ad ("Join @channel Telegram channel")
     * or a handle ("Artist @uploader"): an ad is no artist, and a handle is dropped.
     */
    private static final java.util.regex.Pattern CAPTION_ARTIST = java.util.regex.Pattern.compile("(?im)^[^\\p{L}\\n]*(?:artist|singer|performer)\\s*[:\uFF1A]\\s*(.+)$");
    private static final java.util.regex.Pattern CAPTION_TITLE = java.util.regex.Pattern.compile("(?im)^[^\\p{L}\\n]*(?:title|song)\\s*[:\uFF1A]\\s*(.+)$");

    /**
     * Music channels often put the real artist and title in the caption ("Artist: ...", "Title: ...") and an ad in the
     * tags. When the tags hold no artist, the caption's are used. Returns whether the song changed.
     */
    static boolean applyCaptionTags(Track track, String caption) {
        if (caption == null || caption.isEmpty() || cleanArtist(track.performer) != null) {
            return false;
        }
        final String artist = captionField(CAPTION_ARTIST, caption);
        if (artist == null) {
            return false;
        }
        track.performer = artist;
        final String title = captionField(CAPTION_TITLE, caption);
        if (title != null) {
            track.title = title;
        }
        return true;
    }

    private static String captionField(java.util.regex.Pattern pattern, String caption) {
        final java.util.regex.Matcher m = pattern.matcher(caption);
        if (!m.find()) {
            return null;
        }
        final String value = cleanArtist(m.group(1));
        return value == null || value.length() > 80 ? null : value;
    }

    public static String cleanArtist(String performer) {
        if (performer == null || performer.trim().isEmpty()) {
            return null;
        }
        String s = performer.trim();
        final String lower = s.toLowerCase(Locale.ROOT);
        if (lower.contains("t.me/") || lower.contains("telegram.me/") || s.contains("@") && (lower.contains("join") || lower.contains("subscribe") || lower.contains("follow") || lower.contains("channel"))) {
            return null;
        }
        // Android's music library writes "<unknown>" for a file without an artist; some apps send it on as the artist.
        if ("<unknown>".equals(lower) || "unknown".equals(lower) || "unknown artist".equals(lower)) {
            return null;
        }
        s = s.replaceAll("\\s*@[A-Za-z0-9_]{4,}", "").trim();
        return s.isEmpty() ? null : s;
    }

    public static final class Item implements MusicRanks.Ranked {
        /** {@code it_...} on this phone; {@code m<message id>} in a shared playlist. */
        public String id;
        public String trackKey;
        public String rank;
        public long addedBy;
        public long addedAt;
        /** In a shared playlist, the song's message in the group; 0 while the group does not have the song. */
        public int messageId;
        /** The group's unsent message for a song on its way there from the phone (a negative id), or 0. */
        int sendingId;
        /** How often this song from the phone was handed over for sending and nothing came of it yet. */
        int tries;
        /** The group did not take the song: it stays in the list on this phone only. */
        public boolean refused;

        /** In the group, so every member has it. A session plays only these. */
        public boolean isPosted() {
            return messageId > 0;
        }

        @Override
        public String getRank() {
            return rank;
        }

        @Override
        public String getRankId() {
            return id;
        }
    }

    public static final class Playlist {
        public String id;
        public String title;
        public String emoji;
        public int hue1;
        public int hue2;
        /** The group the playlist lives in (a positive chat id), or 0 for a playlist on this phone only. */
        public long chatId;
        /** Real user ids in a shared playlist, the user included; {@link #ME} alone otherwise. */
        public final ArrayList<Long> memberIds = new ArrayList<>();
        public final ArrayList<Item> items = new ArrayList<>();
        /** Listening together right now (hosting or following). Not kept across restarts. */
        public boolean together;
        public long createdAt;
        public long updatedAt;
        /** The shared order in force: song message ids, and when and by whom it was set. */
        public final ArrayList<Integer> orderIds = new ArrayList<>();
        public long orderT;
        public long orderBy;
        /** This user's own control messages in the group, edited in place. */
        public int myOrderMsgId;
        public int myLiveMsgId;
        /**
         * While this phone posts the playlist's songs to its group, the songs keep the places they have here; when all
         * are in, the others get this order if they would show another one.
         */
        boolean keepOrder;
        /** The group has no card yet: sharing was cut short. */
        boolean cardPending;
        /**
         * The playlist's own picture: a file in {@link #photosDir}, or null. A shared playlist has none of its own, its
         * group's photo is its picture.
         */
        String photo;
        /** The playlist was shared a moment ago and its group is still to get {@link #photo}. */
        boolean photoPending;

        public boolean isShared() {
            return chatId != 0;
        }

        /** Whether this phone still has songs to post to the playlist's group. */
        public boolean isPosting() {
            if (isShared()) {
                for (Item item : items) {
                    if (!item.isPosted() && !item.refused) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** Whether something is left to do in the group: songs, a card or a picture to post, or this user's session to close. */
        boolean isUnfinished() {
            return isShared() && (cardPending || photoPending || myLiveMsgId != 0 || isPosting());
        }

        public List<Item> sortedItems() {
            final ArrayList<Item> sorted = new ArrayList<>(items);
            Collections.sort(sorted, MusicRanks.COMPARATOR);
            return sorted;
        }

        public Item findItem(String itemId) {
            for (Item item : items) {
                if (item.id.equals(itemId)) {
                    return item;
                }
            }
            return null;
        }
    }

    public static final class Artist {
        public final String name;
        public final ArrayList<Track> tracks = new ArrayList<>();

        Artist(String name) {
            this.name = name;
        }
    }

    public static final class Album {
        public final String title;
        public final String artist;
        public final ArrayList<Track> tracks = new ArrayList<>();

        Album(String title, String artist) {
            this.title = title;
            this.artist = artist;
        }

        public String key() {
            return MusicSearch.normalize(title) + "\u0000" + MusicSearch.normalize(artist);
        }
    }

    public static final class SearchResult {
        public List<String> tokens = new ArrayList<>();
        public List<Playlist> playlists = new ArrayList<>();
        public List<Artist> artists = new ArrayList<>();
        public List<Album> albums = new ArrayList<>();
        public List<Track> tracks = new ArrayList<>();

        public int total() {
            return playlists.size() + artists.size() + albums.size() + tracks.size();
        }
    }

    public interface Listener {
        void onMusicLibraryChanged();
    }

    // ------------------------------------------------------------------ instance

    private static final MusicLibrary[] instances = new MusicLibrary[UserConfig.MAX_ACCOUNT_COUNT];

    public static MusicLibrary getInstance(int account) {
        MusicLibrary library = instances[account];
        if (library == null) {
            synchronized (MusicLibrary.class) {
                library = instances[account];
                if (library == null) {
                    instances[account] = library = new MusicLibrary(account);
                }
            }
        }
        return library;
    }

    /**
     * Takes an account's music off this phone: when it logs out, and once more before somebody logs in in its place. Its
     * shared playlists stay in their groups, where it finds them when it is back. For the UI thread.
     */
    public static void cleanup(int account) {
        final MusicLibrary before = instances[account];
        final MusicLibrary empty = new MusicLibrary(account);
        // There is nothing to read for it: the files go in the background, after what is still being written to them.
        empty.loaded = true;
        instances[account] = empty;
        MusicPlayer.cleanup(account);
        MusicCloud.cleanup(account);
        if (before != null) {
            before.close();
        }
        MessagesController.getMainSettings(account).edit().remove(KEY_UNFINISHED).apply();
        final File root = ApplicationLoader.getFilesDirFixed();
        final File cache = FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE);
        Utilities.globalQueue.postRunnable(() -> deleteFiles(root, cache, account));
    }

    /**
     * Deletes the music of accounts that are not on this phone any more: the app was closed in the middle of a logout, or
     * they logged out in an earlier version, which kept it.
     */
    public static void deleteLeftovers() {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            final UserConfig config = UserConfig.getInstance(a);
            // An account that only could not be read this time is still written down.
            if (!config.isClientActivated() && !config.getPreferences().contains("user")) {
                cleanup(a);
            }
        }
    }

    public final int currentAccount;
    private final LinkedHashMap<String, Track> tracks = new LinkedHashMap<>();
    /** Newest first. */
    private final ArrayList<String> libraryKeys = new ArrayList<>();
    private final LinkedHashMap<String, Playlist> playlists = new LinkedHashMap<>();
    /** Newest first. */
    private final ArrayList<String> playlistOrder = new ArrayList<>();
    private final ArrayList<Listener> listeners = new ArrayList<>();
    /** Keys of songs added a moment ago, for a short highlight in lists. */
    public final HashSet<String> recentlyAdded = new HashSet<>();
    /** Groups whose playlist the user removed from Music: they are not picked up again. */
    private final HashSet<Long> dismissedChats = new HashSet<>();
    private static int localMessageId = -1_500_000_000;
    private boolean loaded;
    /** Its account logged out: whatever still holds this library finds nothing in it, and nothing of it is stored again. */
    private boolean closed;

    private MusicLibrary(int account) {
        currentAccount = account;
    }

    private void close() {
        closed = true;
        loaded = true;
        AndroidUtilities.cancelRunOnUIThread(saveRunnable);
        listeners.clear();
        tracks.clear();
        libraryKeys.clear();
        playlists.clear();
        playlistOrder.clear();
        recentlyAdded.clear();
        dismissedChats.clear();
        stamps = null;
    }

    public long me() {
        return UserConfig.getInstance(currentAccount).getClientUserId();
    }

    /** The user, as {@link #ME} on this phone or by their id in a shared playlist. */
    public boolean isMe(long id) {
        return id == ME || id == me();
    }

    private static File file(File root, int account) {
        return new File(root, "music_library_" + account + ".json");
    }

    private File file() {
        return file(ApplicationLoader.getFilesDirFixed(), currentAccount);
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    void changed() {
        save();
        AndroidUtilities.runOnUIThread(() -> {
            for (Listener listener : new ArrayList<>(listeners)) {
                listener.onMusicLibraryChanged();
            }
        });
    }

    /** Stores the library soon, without telling the screens: for ids and clocks they do not show. */
    void saveSoon() {
        save();
    }

    // ------------------------------------------------------------------ queries

    public void ensureLoaded() {
        if (!loaded) {
            loaded = true;
            load();
        }
    }

    public Track getTrack(String key) {
        ensureLoaded();
        return tracks.get(key);
    }

    public List<Track> getLibraryTracks() {
        ensureLoaded();
        final ArrayList<Track> out = new ArrayList<>(libraryKeys.size());
        for (String key : libraryKeys) {
            final Track track = tracks.get(key);
            if (track != null) {
                out.add(track);
            }
        }
        return out;
    }

    public boolean isEmpty() {
        ensureLoaded();
        return libraryKeys.isEmpty() && playlistOrder.isEmpty();
    }

    /** Whether something here is only on this phone, so that a logout deletes it for good. A shared playlist is in its group. */
    public boolean hasOnlyHere() {
        ensureLoaded();
        for (Playlist p : playlists.values()) {
            if (!p.isShared()) {
                return true;
            }
        }
        return !libraryKeys.isEmpty();
    }

    public List<Playlist> getPlaylists() {
        ensureLoaded();
        final ArrayList<Playlist> out = new ArrayList<>(playlistOrder.size());
        for (String id : playlistOrder) {
            final Playlist p = playlists.get(id);
            if (p != null) {
                out.add(p);
            }
        }
        return out;
    }

    public Playlist getPlaylist(String id) {
        ensureLoaded();
        return id == null ? null : playlists.get(id);
    }

    /** The playlist's songs in playlist order. */
    public List<Track> playlistTracks(Playlist playlist) {
        final ArrayList<Track> out = new ArrayList<>();
        if (playlist == null) {
            return out;
        }
        for (Item item : playlist.sortedItems()) {
            final Track track = tracks.get(item.trackKey);
            if (track != null) {
                out.add(track);
            }
        }
        return out;
    }

    public double totalDuration(List<Track> list) {
        double total = 0;
        for (Track t : list) {
            total += Math.max(0, t.duration);
        }
        return total;
    }

    /** Artists of the library, most songs first. */
    public List<Artist> getArtists() {
        final LinkedHashMap<String, Artist> byName = new LinkedHashMap<>();
        for (Track track : getLibraryTracks()) {
            final String name = track.artistName();
            if (name == null) {
                continue;
            }
            final String key = MusicSearch.normalize(name);
            Artist artist = byName.get(key);
            if (artist == null) {
                byName.put(key, artist = new Artist(name));
            }
            artist.tracks.add(track);
        }
        final ArrayList<Artist> out = new ArrayList<>(byName.values());
        Collections.sort(out, (a, b) -> {
            final int bySize = Integer.compare(b.tracks.size(), a.tracks.size());
            return bySize != 0 ? bySize : a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    public Artist getArtist(String name) {
        final String key = MusicSearch.normalize(name);
        for (Artist artist : getArtists()) {
            if (MusicSearch.normalize(artist.name).equals(key)) {
                return artist;
            }
        }
        return null;
    }

    /** Albums of the library, from the songs' own tags. */
    public List<Album> getAlbums() {
        final LinkedHashMap<String, Album> byKey = new LinkedHashMap<>();
        for (Track track : getLibraryTracks()) {
            if (TextUtils.isEmpty(track.album)) {
                continue;
            }
            final Album probe = new Album(track.album.trim(), track.artistName() == null ? "" : track.artistName());
            Album album = byKey.get(probe.key());
            if (album == null) {
                byKey.put(probe.key(), album = probe);
            }
            album.tracks.add(track);
        }
        return new ArrayList<>(byKey.values());
    }

    public Album getAlbum(String key) {
        for (Album album : getAlbums()) {
            if (album.key().equals(key)) {
                return album;
            }
        }
        return null;
    }

    public SearchResult search(String query, int limit) {
        final SearchResult result = new SearchResult();
        result.tokens = MusicSearch.tokenize(query);
        if (result.tokens.isEmpty()) {
            return result;
        }
        result.playlists = MusicSearch.rank(getPlaylists(), result.tokens, (p, t) -> MusicSearch.matchScore(p.title, t), limit);
        result.artists = MusicSearch.rank(getArtists(), result.tokens, (a, t) -> MusicSearch.matchScore(a.name, t), limit);
        result.albums = MusicSearch.rank(getAlbums(), result.tokens, (al, t) -> MusicSearch.titleScore(al.title, al.artist, t), limit);
        result.tracks = MusicSearch.rank(getLibraryTracks(), result.tokens, (tr, t) -> MusicSearch.titleScore(tr.title, join(tr.performer, tr.album), t), limit);
        return result;
    }

    private static String join(String a, String b) {
        if (TextUtils.isEmpty(a)) {
            return b == null ? "" : b;
        }
        return TextUtils.isEmpty(b) ? a : a + " " + b;
    }

    // ------------------------------------------------------------------ songs

    public static String keyFor(MessageObject messageObject) {
        final TLRPC.Document document = messageObject == null ? null : messageObject.getDocument();
        if (document == null) {
            return null;
        }
        if (document.id != 0) {
            return "doc" + document.id;
        }
        final String path = messageObject.messageOwner.attachPath;
        return TextUtils.isEmpty(path) ? null : "file:" + path;
    }

    /** The library's song for a message, if it is in Music. */
    public Track trackFor(MessageObject messageObject) {
        final String key = keyFor(messageObject);
        final Track track = key == null ? null : getTrack(key);
        return track != null && track.inLibrary ? track : null;
    }

    /**
     * The song for a message, creating it outside the library if needed: playing a song from a chat does not import
     * it, and importing it later reuses the same song.
     */
    public Track trackForMessage(MessageObject messageObject, long by) {
        ensureLoaded();
        final String key = keyFor(messageObject);
        if (key == null) {
            return null;
        }
        Track track = tracks.get(key);
        if (track == null) {
            track = new Track();
            track.key = key;
            track.title = messageObject.getMusicTitle();
            track.performer = messageObject.getMusicAuthor();
            applyCaptionTags(track, messageObject.messageOwner == null ? null : messageObject.messageOwner.message);
            track.duration = messageObject.getDuration();
            track.addedBy = by;
            track.addedAt = System.currentTimeMillis();
            if (key.startsWith("file:")) {
                track.path = messageObject.messageOwner.attachPath;
            } else {
                track.dialogId = messageObject.getDialogId();
                track.messageId = messageObject.getId();
                track.message = serialize(messageObject.messageOwner);
                track.picture = pictureOf(messageObject.messageOwner);
            }
            track.messageObject = messageObject;
            tracks.put(key, track);
            stamps = null;
        } else {
            if (track.messageObject == null) {
                track.messageObject = messageObject;
            }
            if (applyCaptionTags(track, messageObject.messageOwner == null ? null : messageObject.messageOwner.message)) {
                save();
            }
        }
        return track;
    }

    public static final class ImportResult {
        public final ArrayList<Track> tracks = new ArrayList<>();
        public final ArrayList<Track> added = new ArrayList<>();
    }

    /** Adds songs to Music. Songs already there are skipped, so importing twice changes nothing. */
    public ImportResult importMessages(List<MessageObject> messages, long by) {
        final ImportResult result = new ImportResult();
        final long now = System.currentTimeMillis();
        for (MessageObject messageObject : messages) {
            if (messageObject == null || !messageObject.isMusic()) {
                continue;
            }
            final Track track = trackForMessage(messageObject, by);
            if (track == null || result.tracks.contains(track)) {
                continue;
            }
            result.tracks.add(track);
            if (!track.inLibrary) {
                track.inLibrary = true;
                track.addedBy = by;
                track.addedAt = now;
                libraryKeys.add(0, track.key);
                result.added.add(track);
                recentlyAdded.add(track.key);
            }
        }
        if (!result.added.isEmpty()) {
            checkAlbums(result.added);
            final ArrayList<String> keys = new ArrayList<>();
            for (Track t : result.added) {
                keys.add(t.key);
            }
            AndroidUtilities.runOnUIThread(() -> {
                recentlyAdded.removeAll(keys);
                changedSilently();
            }, 2400);
        }
        changed();
        return result;
    }

    private void changedSilently() {
        for (Listener listener : new ArrayList<>(listeners)) {
            listener.onMusicLibraryChanged();
        }
    }

    public void removeFromLibrary(Track track) {
        if (track == null || !track.inLibrary) {
            return;
        }
        track.inLibrary = false;
        libraryKeys.remove(track.key);
        changed();
    }

    public void restoreToLibrary(Track track, int index) {
        if (track == null || track.inLibrary) {
            return;
        }
        track.inLibrary = true;
        libraryKeys.add(Math.max(0, Math.min(index, libraryKeys.size())), track.key);
        changed();
    }

    public int libraryIndexOf(Track track) {
        return libraryKeys.indexOf(track.key);
    }

    /** A message the player can play for this song, rebuilt from the cached message or the file. */
    public MessageObject getMessageObject(Track track) {
        if (track == null) {
            return null;
        }
        if (track.messageObject != null) {
            if (track.path != null && track.messageObject.audioCover == null) {
                applyCover(track);
            }
            return track.messageObject;
        }
        try {
            if (track.path != null) {
                track.messageObject = localMessage(track.path, track.title, track.performer, (long) track.duration);
                applyCover(track);
            } else if (track.message != null) {
                final TLRPC.Message message = deserialize(track.message);
                if (message != null) {
                    track.messageObject = new MessageObject(currentAccount, message, false, true);
                }
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
        return track.messageObject;
    }

    private TLRPC.Message deserialize(byte[] bytes) {
        try {
            final SerializedData data = new SerializedData(bytes);
            final TLRPC.Message message = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
            if (message != null) {
                // Where the file is on this phone, for songs uploaded from it.
                message.readAttachPath(data, me());
            }
            data.cleanup();
            return message;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    // ------------------------------------------------------------------ channels' stamps

    /** A picture that songs by this many artists have is not their cover. */
    private static final int STAMP_ARTISTS = 3;
    /** Where the guests start in "A feat. B", "A & C" or "A (remix)". */
    private static final java.util.regex.Pattern GUESTS = java.util.regex.Pattern.compile("(?i)\\s*(?:[,;&/+(\\[]|\\b(?:feat|ft|featuring|with|and|x|vs)\\b).*");

    /** The pictures that are stamps; null when songs came in since they were looked for. */
    private HashSet<Long> stamps;

    /**
     * Whether the picture that came with a song is its channel's stamp. Music channels often put their logo on every
     * song they post, as they put ads in the artist's place: it says nothing about the song and makes all look alike.
     */
    public boolean hasStamp(MessageObject messageObject) {
        final long picture = messageObject == null ? 0 : pictureOf(messageObject.messageOwner);
        if (picture == 0) {
            return false;
        }
        if (stamps == null) {
            stamps = findStamps(tracks.values());
        }
        return stamps.contains(picture);
    }

    /** The pictures on songs by several artists, except where the songs are one album, such as a film's music. */
    static HashSet<Long> findStamps(Collection<Track> tracks) {
        final HashMap<Long, HashSet<String>> artists = new HashMap<>();
        final HashMap<Long, HashSet<String>> albums = new HashMap<>();
        for (Track track : tracks) {
            if (track.picture == 0) {
                continue;
            }
            HashSet<String> by = artists.get(track.picture);
            HashSet<String> on = albums.get(track.picture);
            if (by == null) {
                artists.put(track.picture, by = new HashSet<>());
                albums.put(track.picture, on = new HashSet<>());
            }
            by.add(mainArtist(track));
            final String album = cleanArtist(track.album);
            on.add(album == null ? "" : MusicSearch.normalize(album));
        }
        final HashSet<Long> out = new HashSet<>();
        for (java.util.Map.Entry<Long, HashSet<String>> entry : artists.entrySet()) {
            final HashSet<String> on = albums.get(entry.getKey());
            if (entry.getValue().size() >= STAMP_ARTISTS && (on.size() > 1 || on.contains(""))) {
                out.add(entry.getKey());
            }
        }
        return out;
    }

    /** Whose song it is, without guests. Songs with an ad in the artist's place count as someone's each. */
    private static String mainArtist(Track track) {
        final String artist = track.artistName();
        if (artist == null) {
            return track.performer != null && track.performer.indexOf('@') >= 0 ? "@" + track.title : "";
        }
        final String main = MusicSearch.normalize(GUESTS.matcher(artist).replaceFirst(""));
        return main.isEmpty() ? MusicSearch.normalize(artist) : main;
    }

    /** A mark of the picture that came with a song, from the tiny preview Telegram makes of it. */
    private static long pictureOf(TLRPC.Message message) {
        final TLRPC.Document document = message == null ? null : MessageObject.getDocument(message);
        if (document != null && document.thumbs != null) {
            for (TLRPC.PhotoSize size : document.thumbs) {
                if (size instanceof TLRPC.TL_photoStrippedSize && size.bytes != null) {
                    long mark = size.bytes.length;
                    for (byte b : size.bytes) {
                        mark = mark * 1000003 + b;
                    }
                    return mark;
                }
            }
        }
        return 0;
    }

    private final HashMap<String, Bitmap> covers = new HashMap<>();
    private final HashSet<String> coversRequested = new HashSet<>();

    /** Cover art embedded in a song file on the phone, read once in the background. */
    private void applyCover(Track track) {
        if (track.path == null || track.messageObject == null) {
            return;
        }
        final Bitmap cached = covers.get(track.key);
        if (cached != null) {
            track.messageObject.audioCover = cached;
            return;
        }
        // The song picker shows small covers; a song added from it gets a stage-sized one, read once.
        final Bitmap shown = track.messageObject.audioCover;
        if (shown != null && shown.getWidth() >= 300 || !coversRequested.add(track.key)) {
            return;
        }
        final String key = track.key;
        final String path = track.path;
        Utilities.globalQueue.postRunnable(() -> {
            // Enough for the stage's cover (about 600 px at most) and small enough to keep one per song.
            final Bitmap bitmap = readEmbeddedCover(path, 320);
            if (bitmap == null) {
                return;
            }
            AndroidUtilities.runOnUIThread(() -> {
                covers.put(key, bitmap);
                final Track t = tracks.get(key);
                if (t != null && t.messageObject != null) {
                    t.messageObject.audioCover = bitmap;
                }
                changedSilently();
            });
        });
    }

    /** The picture embedded in an audio file (ID3, MP4, FLAC or Ogg), scaled down to about {@code maxSize}. */
    public static Bitmap readEmbeddedCover(String path, int maxSize) {
        // Covers are opaque: half the memory of full colour, which matters with a few hundred songs on a phone.
        return readEmbeddedCover(path, maxSize, Bitmap.Config.RGB_565);
    }

    public static Bitmap readEmbeddedCover(String path, int maxSize, Bitmap.Config config) {
        final MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(path);
            final byte[] art = retriever.getEmbeddedPicture();
            if (art == null) {
                return null;
            }
            final BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(art, 0, art.length, bounds);
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxSize && bounds.outHeight / (sample * 2) >= maxSize) {
                sample *= 2;
            }
            final BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            options.inPreferredConfig = config;
            return BitmapFactory.decodeByteArray(art, 0, art.length, options);
        } catch (Throwable e) {
            FileLog.e(e, false);
            return null;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignore) {
            }
        }
    }

    /** Messages for songs, in order, skipping any that cannot be played. */
    public ArrayList<MessageObject> getMessageObjects(List<Track> list) {
        final ArrayList<MessageObject> out = new ArrayList<>(list.size());
        for (Track track : list) {
            final MessageObject messageObject = getMessageObject(track);
            if (messageObject != null && messageObject.isMusic()) {
                out.add(messageObject);
            }
        }
        return out;
    }

    /** A playable message for a file on the phone, built like the attach menu's music list does. */
    public MessageObject localMessage(String path, String title, String performer, long durationSec) {
        final File file = new File(path);
        final TLRPC.TL_message message = new TLRPC.TL_message();
        message.out = true;
        message.id = localMessageId--;
        message.peer_id = new TLRPC.TL_peerUser();
        message.from_id = new TLRPC.TL_peerUser();
        message.peer_id.user_id = message.from_id.user_id = UserConfig.getInstance(currentAccount).getClientUserId();
        message.date = (int) (System.currentTimeMillis() / 1000);
        message.message = "";
        message.attachPath = path;
        message.media = new TLRPC.TL_messageMediaDocument();
        message.media.flags |= 3;
        message.media.document = new TLRPC.TL_document();
        message.flags |= TLRPC.MESSAGE_FLAG_HAS_MEDIA | TLRPC.MESSAGE_FLAG_HAS_FROM_ID;

        final String ext = FileLoader.getFileExtension(file);
        message.media.document.id = 0;
        message.media.document.access_hash = 0;
        message.media.document.file_reference = new byte[0];
        message.media.document.date = message.date;
        message.media.document.mime_type = "audio/" + (ext.length() > 0 ? ext : "mp3");
        message.media.document.size = (int) file.length();
        message.media.document.dc_id = 0;

        final TLRPC.TL_documentAttributeAudio audio = new TLRPC.TL_documentAttributeAudio();
        audio.duration = durationSec;
        audio.title = title;
        audio.performer = performer;
        audio.flags |= 3;
        message.media.document.attributes.add(audio);

        final TLRPC.TL_documentAttributeFilename fileName = new TLRPC.TL_documentAttributeFilename();
        fileName.file_name = file.getName();
        message.media.document.attributes.add(fileName);
        return new MessageObject(currentAccount, message, false, true);
    }

    /** Reads album names from the files already on the phone, in the background. */
    public void checkAlbums(List<Track> list) {
        final ArrayList<Track> pending = new ArrayList<>();
        for (Track track : list) {
            if (!track.albumChecked) {
                pending.add(track);
            }
        }
        if (pending.isEmpty()) {
            return;
        }
        final ArrayList<File> files = new ArrayList<>();
        for (Track track : pending) {
            File f = null;
            if (track.path != null) {
                f = new File(track.path);
            } else {
                final MessageObject messageObject = getMessageObject(track);
                if (messageObject != null) {
                    if (!TextUtils.isEmpty(messageObject.messageOwner.attachPath)) {
                        f = new File(messageObject.messageOwner.attachPath);
                    }
                    if (f == null || !f.exists()) {
                        f = FileLoader.getInstance(currentAccount).getPathToMessage(messageObject.messageOwner);
                    }
                }
            }
            files.add(f);
        }
        Utilities.globalQueue.postRunnable(() -> {
            final String[] albums = new String[pending.size()];
            final boolean[] checked = new boolean[pending.size()];
            for (int i = 0; i < pending.size(); i++) {
                final File f = files.get(i);
                if (f == null || !f.exists()) {
                    continue;
                }
                checked[i] = true;
                final MediaMetadataRetriever retriever = new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(f.getAbsolutePath());
                    albums[i] = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
                } catch (Exception e) {
                    FileLog.e(e, false);
                } finally {
                    try {
                        retriever.release();
                    } catch (Exception ignore) {
                    }
                }
            }
            AndroidUtilities.runOnUIThread(() -> {
                boolean any = false;
                for (int i = 0; i < pending.size(); i++) {
                    if (!checked[i]) {
                        continue;
                    }
                    final Track track = pending.get(i);
                    track.albumChecked = true;
                    if (!TextUtils.isEmpty(albums[i])) {
                        track.album = albums[i].trim();
                        stamps = null;
                        any = true;
                    }
                }
                if (any) {
                    changed();
                }
            });
        });
    }

    // ------------------------------------------------------------------ playlists

    private static String newId(String prefix) {
        return prefix + Long.toString(Utilities.fastRandom.nextLong() & Long.MAX_VALUE, 36);
    }

    public Playlist createPlaylist(String title, String emoji, int hue1, int hue2) {
        ensureLoaded();
        final Playlist p = new Playlist();
        p.id = newId("pl_");
        p.title = TextUtils.isEmpty(title) ? "Playlist" : title.trim();
        p.emoji = TextUtils.isEmpty(emoji) ? PLAYLIST_EMOJI[0] : emoji;
        p.hue1 = hue1;
        p.hue2 = hue2;
        p.memberIds.add(ME);
        p.createdAt = p.updatedAt = System.currentTimeMillis();
        playlists.put(p.id, p);
        playlistOrder.add(0, p.id);
        changed();
        return p;
    }

    /** A new name and look for a playlist on this phone. */
    public void editPlaylist(Playlist p, String title, String emoji, int hue1, int hue2) {
        if (p == null || TextUtils.isEmpty(title)) {
            return;
        }
        p.title = title.trim();
        if (!TextUtils.isEmpty(emoji)) {
            p.emoji = emoji;
        }
        p.hue1 = hue1;
        p.hue2 = hue2;
        touch(p);
    }

    private void touch(Playlist p) {
        p.updatedAt = System.currentTimeMillis();
        changed();
    }

    // ------------------------------------------------------------------ playlist pictures

    /** What a playlist shows as its picture. */
    public static final int PICTURE_COVER = 0;
    public static final int PICTURE_OWN = 1;
    public static final int PICTURE_GROUP = 2;

    /**
     * A shared playlist and its group are one, so they have one picture: the group's photo. Until the group has the one
     * the playlist came with, the playlist's own shows. Without a picture it is the emoji cover.
     */
    static int pictureKind(boolean shared, boolean hasOwn, boolean ownPending, boolean groupHasPhoto) {
        if (shared) {
            return hasOwn && ownPending ? PICTURE_OWN : groupHasPhoto ? PICTURE_GROUP : PICTURE_COVER;
        }
        return hasOwn ? PICTURE_OWN : PICTURE_COVER;
    }

    public int pictureKind(Playlist p) {
        return pictureKind(p.isShared(), p.photo != null, p.photoPending, ChatObject.hasPhoto(MusicCloud.getInstance(currentAccount).getChat(p)));
    }

    private static File photosDir(File root, int account) {
        return new File(root, "music_photos_" + account);
    }

    private File photosDir() {
        return photosDir(ApplicationLoader.getFilesDirFixed(), currentAccount);
    }

    /** The file of the playlist's own picture, or null. */
    public File photoFile(Playlist p) {
        return p == null || p.photo == null ? null : new File(photosDir(), p.photo);
    }

    /**
     * Gives a playlist on this phone a picture, or takes it away (null). The picture is copied: the one that was chosen
     * lies in the cache, which can be cleared at any time.
     */
    public void setPhoto(Playlist p, File source, Runnable done) {
        if (closed) {
            return;
        }
        if (source == null) {
            setPhoto(p, null);
            if (done != null) {
                done.run();
            }
            return;
        }
        final File dir = photosDir();
        // A new name every time, so that nothing shows the old picture from memory.
        final String name = newId("ph_") + ".jpg";
        Utilities.globalQueue.postRunnable(() -> {
            dir.mkdirs();
            final boolean copied = AndroidUtilities.copyFileSafe(source, new File(dir, name));
            AndroidUtilities.runOnUIThread(() -> {
                if (copied) {
                    setPhoto(p, name);
                }
                if (done != null) {
                    done.run();
                }
            });
        });
    }

    private void setPhoto(Playlist p, String name) {
        // Shared meanwhile: the group's photo is its picture now.
        if (p.isShared() || TextUtils.equals(p.photo, name)) {
            return;
        }
        p.photo = name;
        touch(p);
    }

    /** The group has the playlist's picture now, or did not take it: from here on the group's photo is its picture. */
    void dropPhoto(Playlist p) {
        p.photo = null;
        p.photoPending = false;
        touch(p);
    }

    /**
     * Deletes the pictures no playlist has any more. Done when Music starts, not when a picture is replaced: a deleted
     * playlist can come back with Undo.
     */
    private void deleteUnusedPhotos() {
        final File dir = photosDir();
        final List<String> unused = matchPhotos(playlists.values(), dir.list());
        if (!unused.isEmpty()) {
            Utilities.globalQueue.postRunnable(() -> {
                for (String name : unused) {
                    new File(dir, name).delete();
                }
            });
        }
    }

    /** Takes pictures whose file is gone from their playlists, and returns the files that are no playlist's picture. */
    static List<String> matchPhotos(Collection<Playlist> playlists, String[] files) {
        final ArrayList<String> unused = new ArrayList<>();
        if (files != null) {
            Collections.addAll(unused, files);
        }
        for (Playlist p : playlists) {
            if (p.photo != null && !unused.remove(p.photo)) {
                p.photo = null;
                p.photoPending = false;
            }
        }
        return unused;
    }

    public static final class DeletedPlaylist {
        final Playlist playlist;
        final int index;

        DeletedPlaylist(Playlist playlist, int index) {
            this.playlist = playlist;
            this.index = index;
        }
    }

    /** Removes a playlist from Music. A shared one stays in its group, and is not picked up from there again. */
    public DeletedPlaylist deletePlaylist(Playlist p) {
        if (p == null || !playlists.containsKey(p.id)) {
            return null;
        }
        final int index = playlistOrder.indexOf(p.id);
        playlists.remove(p.id);
        playlistOrder.remove(p.id);
        if (p.isShared()) {
            dismissedChats.add(p.chatId);
        }
        changed();
        return new DeletedPlaylist(p, index);
    }

    public void restorePlaylist(DeletedPlaylist deleted) {
        if (deleted == null || playlists.containsKey(deleted.playlist.id)) {
            return;
        }
        dismissedChats.remove(deleted.playlist.chatId);
        playlists.put(deleted.playlist.id, deleted.playlist);
        playlistOrder.add(Math.max(0, Math.min(deleted.index, playlistOrder.size())), deleted.playlist.id);
        changed();
    }

    /**
     * Appends songs, skipping ones already in the playlist. Returns how many were added. In a shared playlist the songs
     * are posted to its group and appear as they arrive there.
     */
    public int addToPlaylist(Playlist p, List<Track> list, long by) {
        if (p == null) {
            return 0;
        }
        if (p.isShared()) {
            return MusicCloud.getInstance(currentAccount).addSongs(p, list);
        }
        return append(p, list, by);
    }

    /** A song's file by name and size: the same for a file on this phone and its copy in a group. Empty if unknown. */
    private String fileOf(Track track) {
        if (track == null) {
            return "";
        }
        if (track.file == null) {
            if (track.path != null) {
                final File f = new File(track.path);
                track.file = f.length() + ":" + FileLoader.fixFileName(f.getName());
            } else {
                final MessageObject mo = getMessageObject(track);
                track.file = fileOf(mo == null ? null : mo.getDocument());
            }
        }
        return track.file;
    }

    private static String fileOf(TLRPC.Document document) {
        return document == null ? "" : document.size + ":" + FileLoader.getDocumentFileName(document);
    }

    /** Whether a playlist has a song. A file on this phone counts as there when the playlist has its copy from a group. */
    public boolean hasSong(Playlist p, Track track) {
        return p != null && track != null && hasSong(p, track.key, track.isFromPhone() ? fileOf(track) : null);
    }

    /** The same for a song that may not be in Music. */
    public boolean hasSong(Playlist p, MessageObject messageObject) {
        final String key = keyFor(messageObject);
        return p != null && key != null && hasSong(p, key, key.startsWith("file:") ? fileOf(messageObject.getDocument()) : null);
    }

    private boolean hasSong(Playlist p, String key, String file) {
        for (Item item : p.items) {
            if (item.trackKey.equals(key) || file != null && file.equals(fileOf(tracks.get(item.trackKey)))) {
                return true;
            }
        }
        return false;
    }

    /** Puts songs at the end of a playlist, skipping ones it has. In a shared one they still have to be posted. */
    int append(Playlist p, List<Track> list, long by) {
        final HashSet<String> seen = new HashSet<>();
        final ArrayList<Track> fresh = new ArrayList<>();
        for (Track track : list) {
            if (track != null && seen.add(track.key) && !hasSong(p, track)) {
                fresh.add(track);
            }
        }
        if (fresh.isEmpty()) {
            return 0;
        }
        final List<Item> sorted = p.sortedItems();
        final String last = sorted.isEmpty() ? null : sorted.get(sorted.size() - 1).rank;
        final List<String> ranks = MusicRanks.after(last, fresh.size());
        final long now = System.currentTimeMillis();
        for (int i = 0; i < fresh.size(); i++) {
            final Track track = fresh.get(i);
            if (!tracks.containsKey(track.key)) {
                tracks.put(track.key, track);
                stamps = null;
            }
            final Item item = new Item();
            item.id = newId("it_");
            item.trackKey = track.key;
            item.rank = ranks.get(i);
            item.addedBy = by;
            item.addedAt = now;
            p.items.add(item);
            recentlyAdded.add(item.id);
            final String itemId = item.id;
            AndroidUtilities.runOnUIThread(() -> {
                recentlyAdded.remove(itemId);
                changedSilently();
            }, 2400);
        }
        touch(p);
        return fresh.size();
    }

    public Item removeFromPlaylist(Playlist p, String itemId) {
        final Item item = p == null ? null : p.findItem(itemId);
        if (item == null) {
            return null;
        }
        p.items.remove(item);
        touch(p);
        return item;
    }

    /** Undo puts the item back in its place: it still has its rank. */
    public void restoreItem(Playlist p, Item item) {
        if (p == null || item == null) {
            return;
        }
        boolean rankTaken = false;
        for (Item other : p.items) {
            if (other.id.equals(item.id) || other.trackKey.equals(item.trackKey)) {
                return;
            }
            rankTaken |= other.rank.equals(item.rank);
        }
        p.items.add(item);
        if (p.isShared()) {
            rankShared(p);
        } else if (rankTaken) {
            // Another song was moved to its place since.
            renewRanks(p.sortedItems());
        }
        touch(p);
        if (p.isPosting()) {
            MusicCloud.getInstance(currentAccount).postWaiting(p);
        }
    }

    /** Ranks a list afresh, in the order it has. */
    static void renewRanks(List<Item> ordered) {
        final List<String> ranks = MusicRanks.even(ordered.size());
        for (int i = 0; i < ordered.size(); i++) {
            ordered.get(i).rank = ranks.get(i);
        }
    }

    /** Moves an item of a sorted list: only its rank changes, or everyone's when its new neighbours leave no room. */
    static void moveRank(List<Item> sorted, int from, int to) {
        final String rank = MusicRanks.forMove(sorted, from, to);
        if (rank != null) {
            sorted.get(from).rank = rank;
        } else {
            sorted.add(to, sorted.remove(from));
            renewRanks(sorted);
        }
    }

    /** Moves an item: only its rank changes, so concurrent moves by other members cannot conflict. */
    public void moveItem(Playlist p, String itemId, int toIndex) {
        if (p == null) {
            return;
        }
        final List<Item> sorted = p.sortedItems();
        int from = -1;
        for (int i = 0; i < sorted.size(); i++) {
            if (sorted.get(i).id.equals(itemId)) {
                from = i;
                break;
            }
        }
        final int to = Math.max(0, Math.min(toIndex, sorted.size() - 1));
        if (from < 0 || from == to) {
            return;
        }
        if (p.isShared()) {
            // The whole order goes to the others; the newest order any member set wins.
            sorted.add(to, sorted.remove(from));
            renewRanks(sorted);
            // Songs still on their way keep the places they have now; the others learn them when all are posted.
            p.keepOrder = p.isPosting();
            setOrder(p, postedIds(sorted));
            if (!p.keepOrder) {
                rankShared(p);
            }
            touch(p);
            return;
        }
        moveRank(sorted, from, to);
        touch(p);
    }

    /** This user's order for everyone. It is newer than the one it replaces even if that came from a clock ahead. */
    private void setOrder(Playlist p, List<Integer> ids) {
        final MusicCloud cloud = MusicCloud.getInstance(currentAccount);
        p.orderIds.clear();
        p.orderIds.addAll(ids);
        p.orderT = Math.max(cloud.now(), p.orderT + 1);
        p.orderBy = me();
        cloud.saveOrderLater(p);
    }

    /** Members other than the user who are listening together now. */
    public List<Long> liveListeners(Playlist p) {
        final ArrayList<Long> out = new ArrayList<>();
        final MusicCloud.Session session = MusicCloud.getInstance(currentAccount).activeSession(p);
        if (session == null) {
            return out;
        }
        for (Long id : session.listeners) {
            if (!isMe(id)) {
                out.add(id);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ shared playlists

    public Playlist playlistForChat(long chatId) {
        ensureLoaded();
        if (chatId == 0) {
            return null;
        }
        for (Playlist p : playlists.values()) {
            if (p.chatId == chatId) {
                return p;
            }
        }
        return null;
    }

    public boolean isDismissed(long chatId) {
        ensureLoaded();
        return dismissedChats.contains(chatId);
    }

    public void undismiss(long chatId) {
        if (dismissedChats.remove(chatId)) {
            save();
        }
    }

    /** Splits a group title like "🎉 Party" into its emoji and name. */
    static String[] splitTitle(String title) {
        if (title == null || title.isEmpty()) {
            return new String[]{null, ""};
        }
        final String t = title.trim();
        final int space = t.indexOf(' ');
        if (space > 0 && space <= 8 && !Character.isLetterOrDigit(t.codePointAt(0))) {
            return new String[]{t.substring(0, space), t.substring(space + 1).trim()};
        }
        return new String[]{null, t};
    }

    /**
     * Turns a playlist on this phone into a shared one living in a group. Its songs stay in the list while they are
     * posted there, and each becomes the group's when the group has it.
     */
    void makeShared(Playlist p, long chatId) {
        dismissedChats.remove(chatId);
        setHome(p, chatId);
        p.keepOrder = true;
        p.cardPending = true;
        p.photoPending = p.photo != null;
        touch(p);
    }

    /** Sharing failed before anything reached the group: the playlist is on this phone only again. */
    void unshare(Playlist p) {
        setHome(p, 0);
        touch(p);
    }

    private void setHome(Playlist p, long chatId) {
        p.chatId = chatId;
        p.together = false;
        p.keepOrder = false;
        p.cardPending = false;
        p.photoPending = false;
        p.orderIds.clear();
        p.orderT = 0;
        p.orderBy = 0;
        p.myOrderMsgId = 0;
        p.myLiveMsgId = 0;
        p.memberIds.clear();
        p.memberIds.add(chatId == 0 ? ME : me());
        for (Item item : p.items) {
            item.sendingId = 0;
            item.tries = 0;
            item.refused = false;
        }
    }

    /** A playlist shared with the user, found in one of their groups. */
    Playlist adoptShared(long chatId, String groupTitle, String emoji, int hue1, int hue2) {
        ensureLoaded();
        Playlist p = playlistForChat(chatId);
        if (p != null) {
            return p;
        }
        p = new Playlist();
        p.id = newId("pl_");
        p.chatId = chatId;
        final String[] parts = splitTitle(groupTitle);
        p.emoji = sharedEmoji(groupTitle, emoji, PLAYLIST_EMOJI[0]);
        p.title = TextUtils.isEmpty(parts[1]) ? "Playlist" : parts[1];
        final int seed = (int) (Math.abs(chatId) % PLAYLIST_HUES.length);
        p.hue1 = hue1 >= 0 ? hue1 : PLAYLIST_HUES[seed];
        p.hue2 = hue2 >= 0 ? hue2 : PLAYLIST_HUES[(seed + 1) % PLAYLIST_HUES.length];
        p.memberIds.add(me());
        p.createdAt = p.updatedAt = System.currentTimeMillis();
        playlists.put(p.id, p);
        playlistOrder.add(0, p.id);
        changed();
        return p;
    }

    /** The user left the group or removed the playlist there: it leaves Music too. */
    void dismissShared(Playlist p) {
        if (p == null || !playlists.containsKey(p.id)) {
            return;
        }
        dismissedChats.add(p.chatId);
        for (int i = p.items.size() - 1; i >= 0; i--) {
            if (p.items.get(i).isPosted()) {
                p.items.remove(i);
            }
        }
        if (p.items.isEmpty()) {
            playlists.remove(p.id);
            playlistOrder.remove(p.id);
        } else {
            // Songs the group never got are the user's own: they stay, in a playlist on this phone.
            setHome(p, 0);
        }
        changed();
    }

    void applyChatTitle(Playlist p, String groupTitle) {
        if (p == null || TextUtils.isEmpty(groupTitle)) {
            return;
        }
        final String[] parts = splitTitle(groupTitle);
        final String title = TextUtils.isEmpty(parts[1]) ? p.title : parts[1];
        final String emoji = sharedEmoji(groupTitle, null, p.emoji);
        if (!TextUtils.equals(title, p.title) || !TextUtils.equals(emoji, p.emoji)) {
            p.title = title;
            p.emoji = emoji;
            touch(p);
        }
    }

    /**
     * A shared playlist's emoji. The one in the group's name counts: every admin can change the name, but only its author
     * the card. The card's is for a group whose name has none.
     */
    static String sharedEmoji(String groupTitle, String cardEmoji, String otherwise) {
        final String inTitle = splitTitle(groupTitle)[0];
        return inTitle != null ? inTitle : cardEmoji != null && !cardEmoji.isEmpty() ? cardEmoji : otherwise;
    }

    void applyCard(Playlist p, String groupTitle, String cardEmoji, int hue1, int hue2) {
        boolean changed = false;
        final String emoji = sharedEmoji(groupTitle, cardEmoji, p.emoji);
        if (!TextUtils.equals(emoji, p.emoji)) {
            p.emoji = emoji;
            changed = true;
        }
        if (hue1 >= 0 && hue2 >= 0 && (hue1 != p.hue1 || hue2 != p.hue2)) {
            p.hue1 = hue1;
            p.hue2 = hue2;
            changed = true;
        }
        if (changed) {
            touch(p);
        }
    }

    /** A member's order, if it is newer than the one in force. */
    void applyOrder(Playlist p, int[] ids, long t, long by) {
        if (t < p.orderT || t == p.orderT && by <= p.orderBy) {
            return;
        }
        p.orderIds.clear();
        for (int id : ids) {
            p.orderIds.add(id);
        }
        p.orderT = t;
        p.orderBy = by;
        // A member arranged the songs the group has so far: that goes for this phone too.
        p.keepOrder = false;
        rankShared(p);
        touch(p);
    }

    private void rankShared(Playlist p) {
        renewRanks(p.keepOrder ? keptOrder(p.items) : sharedOrder(p.items, p.orderIds));
    }

    /**
     * The order every member's phone shows: the order in force, then the songs added since, oldest first. Songs the
     * group does not have come last.
     */
    static ArrayList<Item> sharedOrder(Collection<Item> items, List<Integer> orderIds) {
        final HashMap<Integer, Item> posted = new HashMap<>();
        final ArrayList<Item> own = new ArrayList<>();
        for (Item item : items) {
            if (item.isPosted()) {
                posted.put(item.messageId, item);
            } else {
                own.add(item);
            }
        }
        final ArrayList<Item> ordered = new ArrayList<>(items.size());
        for (Integer id : orderIds) {
            final Item item = posted.remove(id);
            if (item != null) {
                ordered.add(item);
            }
        }
        final ArrayList<Item> rest = new ArrayList<>(posted.values());
        Collections.sort(rest, (a, b) -> Integer.compare(a.messageId, b.messageId));
        ordered.addAll(rest);
        Collections.sort(own, MusicRanks.COMPARATOR);
        ordered.addAll(own);
        return ordered;
    }

    /**
     * The order while this phone posts its songs: as they are in the list, after the songs the group had before them and
     * before those that came in meanwhile. Songs that just arrived from the group have no rank yet.
     */
    static ArrayList<Item> keptOrder(Collection<Item> items) {
        final ArrayList<Item> known = new ArrayList<>();
        final ArrayList<Item> arrived = new ArrayList<>();
        int firstPosted = Integer.MAX_VALUE;
        for (Item item : items) {
            if (item.rank.isEmpty()) {
                arrived.add(item);
                continue;
            }
            known.add(item);
            if (item.isPosted()) {
                firstPosted = Math.min(firstPosted, item.messageId);
            }
        }
        Collections.sort(known, MusicRanks.COMPARATOR);
        Collections.sort(arrived, (a, b) -> Integer.compare(a.messageId, b.messageId));
        final ArrayList<Item> ordered = new ArrayList<>(items.size());
        final ArrayList<Item> later = new ArrayList<>();
        for (Item item : arrived) {
            (item.messageId < firstPosted ? ordered : later).add(item);
        }
        ordered.addAll(known);
        ordered.addAll(later);
        return ordered;
    }

    private static ArrayList<Integer> postedIds(List<Item> ordered) {
        final ArrayList<Integer> ids = new ArrayList<>(ordered.size());
        for (Item item : ordered) {
            if (item.isPosted()) {
                ids.add(item.messageId);
            }
        }
        return ids;
    }

    /** After songs were posted, refused or removed: ranks them, and once none is on its way, settles the order. */
    void settleShared(Playlist p) {
        rankShared(p);
        if (p.keepOrder && !p.isPosting()) {
            p.keepOrder = false;
            final ArrayList<Integer> mine = postedIds(p.sortedItems());
            if (!mine.equals(postedIds(sharedOrder(p.items, p.orderIds)))) {
                setOrder(p, mine);
            }
            rankShared(p);
        }
        touch(p);
    }

    /** The songs this phone still has to post to the playlist's group, in playlist order. */
    List<Item> waitingItems(Playlist p) {
        final ArrayList<Item> out = new ArrayList<>();
        if (p != null && p.isShared()) {
            for (Item item : p.sortedItems()) {
                if (!item.isPosted() && !item.refused) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    /** The song waiting to be posted that a group's message holds, if any. */
    private Item waitingFor(Playlist p, MessageObject messageObject, String key) {
        for (Item item : p.items) {
            if (!item.isPosted() && item.trackKey.equals(key)) {
                return item;
            }
        }
        // An upload that ended while the app was closed: the group's file has its name and size.
        final TLRPC.Document document = messageObject.getDocument();
        if (document == null || !isMe(messageObject.getFromChatId())) {
            return null;
        }
        for (Item item : p.items) {
            final Track track = item.isPosted() || item.sendingId == 0 ? null : tracks.get(item.trackKey);
            if (track == null || track.path == null) {
                continue;
            }
            if (fileOf(track).equals(fileOf(document))) {
                return item;
            }
        }
        return null;
    }

    /** Songs that became the group's copy of themselves, by the key they had before. */
    private final HashMap<String, String> successors = new HashMap<>();

    /** The song a playlist has in place of one uploaded to its group a moment ago, or the same song. */
    Track successor(Track track) {
        final String key = track == null ? null : successors.get(track.key);
        final Track next = key == null ? null : tracks.get(key);
        return next == null ? track : next;
    }

    /** The group has this song now: the waiting one becomes the group's copy, in the same place. */
    void markPosted(Playlist p, Item item, MessageObject messageObject) {
        final Track before = tracks.get(item.trackKey);
        final Track track = trackForMessage(messageObject, messageObject.getFromChatId());
        if (track == null) {
            return;
        }
        for (Item other : p.items) {
            if (other != item && (other.messageId == messageObject.getId() || other.trackKey.equals(track.key))) {
                // The list has the group's copy already.
                p.items.remove(item);
                return;
            }
        }
        if (before != null && before != track) {
            successors.put(before.key, track.key);
            if (track.messageObject != null && track.messageObject.audioCover == null && before.messageObject != null) {
                track.messageObject.audioCover = before.messageObject.audioCover;
            }
            if (TextUtils.isEmpty(track.album)) {
                track.album = before.album;
                track.albumChecked = before.albumChecked;
            }
        }
        item.id = "m" + messageObject.getId();
        item.messageId = messageObject.getId();
        item.trackKey = track.key;
        item.addedBy = messageObject.getFromChatId();
        item.addedAt = messageObject.messageOwner.date * 1000L;
        item.sendingId = 0;
        item.tries = 0;
        item.refused = false;
    }

    /** The shared playlist's song that is being uploaded as this unsent message. */
    Item itemBySendingId(Playlist p, int sendingId) {
        if (p != null && sendingId < 0) {
            for (Item item : p.items) {
                if (item.sendingId == sendingId) {
                    return item;
                }
            }
        }
        return null;
    }

    private Item sharedItem(Playlist p, MessageObject messageObject) {
        final long from = messageObject.getFromChatId();
        final Track track = trackForMessage(messageObject, from);
        if (track == null) {
            return null;
        }
        // The group's own copy is the one every member can play.
        if (track.dialogId == 0 || track.messageObject == null) {
            track.messageObject = messageObject;
        }
        final Item item = new Item();
        item.id = "m" + messageObject.getId();
        item.messageId = messageObject.getId();
        item.trackKey = track.key;
        item.addedBy = from;
        item.addedAt = messageObject.messageOwner.date * 1000L;
        item.rank = "";
        return item;
    }

    /** All the songs in the group, after a full load. */
    void setSharedSongs(Playlist p, List<MessageObject> messages) {
        final HashMap<Integer, Item> existing = new HashMap<>();
        for (Item item : p.items) {
            if (item.isPosted()) {
                existing.put(item.messageId, item);
            }
        }
        final ArrayList<Item> fresh = new ArrayList<>();
        final HashSet<String> keys = new HashSet<>();
        // Oldest first, so a song posted twice keeps its first place.
        final ArrayList<MessageObject> sorted = new ArrayList<>(messages);
        Collections.sort(sorted, (a, b) -> Integer.compare(a.getId(), b.getId()));
        int newest = 0;
        for (MessageObject mo : sorted) {
            newest = Math.max(newest, mo.getId());
            Item item = existing.get(mo.getId());
            if (item == null) {
                item = waitingFor(p, mo, keyFor(mo));
                if (item != null) {
                    markPosted(p, item, mo);
                } else {
                    item = sharedItem(p, mo);
                }
            } else {
                trackForMessage(mo, item.addedBy);
            }
            if (item != null && item.isPosted() && keys.add(item.trackKey)) {
                fresh.add(item);
            }
        }
        // Telegram's search can lag a moment behind new messages: songs newer than its results stay, and so do those
        // the group does not have.
        for (Item item : p.items) {
            if ((!item.isPosted() || item.messageId > newest) && keys.add(item.trackKey)) {
                fresh.add(item);
            }
        }
        p.items.clear();
        p.items.addAll(fresh);
        settleShared(p);
    }

    /** One song that arrived in the group. Returns its track, or null if it was there already. */
    Track addSharedSong(Playlist p, MessageObject messageObject) {
        for (Item item : p.items) {
            if (item.messageId == messageObject.getId()) {
                return null;
            }
        }
        final Item waiting = waitingFor(p, messageObject, keyFor(messageObject));
        if (waiting != null) {
            markPosted(p, waiting, messageObject);
            settleShared(p);
            return null;
        }
        final Item item = sharedItem(p, messageObject);
        if (item == null) {
            return null;
        }
        for (Item other : p.items) {
            if (other.trackKey.equals(item.trackKey)) {
                return null;
            }
        }
        p.items.add(item);
        settleShared(p);
        recentlyAdded.add(item.id);
        final String itemId = item.id;
        AndroidUtilities.runOnUIThread(() -> {
            recentlyAdded.remove(itemId);
            changedSilently();
        }, 2400);
        return tracks.get(item.trackKey);
    }

    void removeSharedSongs(Playlist p, Collection<Integer> messageIds) {
        boolean removed = false;
        for (int i = p.items.size() - 1; i >= 0; i--) {
            if (messageIds.contains(p.items.get(i).messageId)) {
                p.items.remove(i);
                removed = true;
            }
        }
        if (removed) {
            settleShared(p);
        }
    }

    void setMembers(Playlist p, List<Long> ids) {
        final ArrayList<Long> next = new ArrayList<>();
        next.add(me());
        for (Long id : ids) {
            if (id != null && !next.contains(id)) {
                next.add(id);
            }
        }
        if (!next.equals(p.memberIds)) {
            p.memberIds.clear();
            p.memberIds.addAll(next);
            touch(p);
        }
    }

    void addMemberIds(Playlist p, List<Long> ids) {
        boolean added = false;
        for (Long id : ids) {
            if (id != null && !p.memberIds.contains(id)) {
                p.memberIds.add(id);
                added = true;
            }
        }
        if (added) {
            touch(p);
        }
    }

    /** Members other than the user. */
    public List<Long> otherMembers(Playlist p) {
        final ArrayList<Long> out = new ArrayList<>();
        if (p != null) {
            for (Long id : p.memberIds) {
                if (!isMe(id)) {
                    out.add(id);
                }
            }
        }
        return out;
    }

    /** The songs every member has, in playlist order: a session plays these, so all phones go through the same list. */
    public List<Track> sessionTracks(Playlist p) {
        final ArrayList<Track> out = new ArrayList<>();
        for (Item item : p.sortedItems()) {
            final Track track = item.isPosted() ? tracks.get(item.trackKey) : null;
            if (track != null) {
                out.add(track);
            }
        }
        return out;
    }

    /** Playlist order for the sync math: item ids and song lengths. */
    public List<MusicSync.Entry> syncOrder(Playlist p) {
        final ArrayList<MusicSync.Entry> order = new ArrayList<>();
        for (Item item : p.sortedItems()) {
            if (!item.isPosted()) {
                continue;
            }
            final Track track = tracks.get(item.trackKey);
            order.add(new MusicSync.Entry(item.id, track == null ? 0 : track.duration));
        }
        return order;
    }

    public void reset() {
        ensureLoaded();
        tracks.clear();
        libraryKeys.clear();
        playlists.clear();
        playlistOrder.clear();
        recentlyAdded.clear();
        stamps = null;
        changed();
    }

    // ------------------------------------------------------------------ storage

    private static byte[] serialize(TLRPC.Message message) {
        try {
            final SerializedData data = new SerializedData(message.getObjectSize());
            message.serializeToStream(data);
            final byte[] bytes = data.toByteArray();
            data.cleanup();
            return bytes;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    private final Runnable saveRunnable = () -> saveNow(null);

    private void save() {
        AndroidUtilities.cancelRunOnUIThread(saveRunnable);
        if (!closed) {
            AndroidUtilities.runOnUIThread(saveRunnable, 300);
        }
    }

    /** Stores the library right away, and then runs {@code after}, also when that failed. */
    void saveNow(Runnable after) {
        if (closed) {
            return;
        }
        String made = null;
        try {
            made = toJson().toString();
        } catch (Exception e) {
            FileLog.e(e);
        }
        final String json = made;
        final File target = file();
        noteUnfinished();
        Utilities.globalQueue.postRunnable(() -> {
            if (json != null) {
                write(target, json);
            }
            if (after != null) {
                AndroidUtilities.runOnUIThread(after);
            }
        });
    }

    /** Set while a shared playlist is unfinished, so that the app can tell without loading the library. */
    private static final String KEY_UNFINISHED = "music_unfinished";

    static boolean hasUnfinished(int account) {
        return MessagesController.getMainSettings(account).getBoolean(KEY_UNFINISHED, false);
    }

    private void noteUnfinished() {
        boolean unfinished = false;
        for (Playlist p : playlists.values()) {
            unfinished |= p.isUnfinished();
        }
        if (unfinished != hasUnfinished(currentAccount)) {
            MessagesController.getMainSettings(currentAccount).edit().putBoolean(KEY_UNFINISHED, unfinished).apply();
        }
    }

    /** Deletes one account's files: its library, the playlists' pictures, and copies of them that were on their way to a group. */
    static void deleteFiles(File root, File cache, int account) {
        final File library = file(root, account);
        library.delete();
        unfinished(library).delete();
        final File photos = photosDir(root, account);
        final String[] names = photos.list();
        if (names != null) {
            for (String name : names) {
                new File(cache, name).delete();
                new File(photos, name).delete();
            }
        }
        photos.delete();
    }

    /** What is written to while the library is being stored. */
    private static File unfinished(File library) {
        return new File(library.getPath() + ".tmp");
    }

    private static void write(File target, String json) {
        final File tmp = unfinished(target);
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            FileLog.e(e);
            return;
        }
        if (!tmp.renameTo(target)) {
            target.delete();
            tmp.renameTo(target);
        }
    }

    private JSONObject toJson() throws Exception {
        final JSONObject root = new JSONObject();
        root.put("v", 1);
        final JSONArray tracksJson = new JSONArray();
        final HashSet<String> referenced = new HashSet<>(libraryKeys);
        for (Playlist p : playlists.values()) {
            for (Item item : p.items) {
                referenced.add(item.trackKey);
            }
        }
        for (Track t : tracks.values()) {
            if (!referenced.contains(t.key)) {
                continue;
            }
            final JSONObject o = new JSONObject();
            o.put("key", t.key);
            o.put("title", t.title);
            o.put("performer", t.performer);
            o.put("album", t.album);
            o.put("albumChecked", t.albumChecked);
            o.put("duration", t.duration);
            o.put("dialogId", t.dialogId);
            o.put("messageId", t.messageId);
            o.put("path", t.path);
            o.put("addedBy", t.addedBy);
            o.put("addedAt", t.addedAt);
            o.put("inLibrary", t.inLibrary);
            if (t.message != null) {
                o.put("message", Base64.encodeToString(t.message, Base64.NO_WRAP));
                o.put("picture", t.picture);
            }
            tracksJson.put(o);
        }
        root.put("tracks", tracksJson);
        root.put("library", new JSONArray(libraryKeys));
        final JSONArray playlistsJson = new JSONArray();
        for (String id : playlistOrder) {
            final Playlist p = playlists.get(id);
            if (p == null) {
                continue;
            }
            final JSONObject o = new JSONObject();
            o.put("id", p.id);
            o.put("title", p.title);
            o.put("emoji", p.emoji);
            o.put("hue1", p.hue1);
            o.put("hue2", p.hue2);
            o.put("chatId", p.chatId);
            o.put("members", new JSONArray(p.memberIds));
            o.put("createdAt", p.createdAt);
            o.put("updatedAt", p.updatedAt);
            o.put("orderIds", new JSONArray(p.orderIds));
            o.put("orderT", p.orderT);
            o.put("orderBy", p.orderBy);
            o.put("myOrderMsgId", p.myOrderMsgId);
            o.put("myLiveMsgId", p.myLiveMsgId);
            o.put("keepOrder", p.keepOrder);
            o.put("cardPending", p.cardPending);
            if (p.photo != null) {
                o.put("photo", p.photo);
                o.put("photoPending", p.photoPending);
            }
            final JSONArray items = new JSONArray();
            for (Item item : p.items) {
                final JSONObject io = new JSONObject();
                io.put("id", item.id);
                io.put("track", item.trackKey);
                io.put("rank", item.rank);
                io.put("addedBy", item.addedBy);
                io.put("addedAt", item.addedAt);
                io.put("messageId", item.messageId);
                if (item.sendingId != 0) {
                    io.put("sendingId", item.sendingId);
                }
                if (item.tries != 0) {
                    io.put("tries", item.tries);
                }
                if (item.refused) {
                    io.put("refused", true);
                }
                items.put(io);
            }
            o.put("items", items);
            playlistsJson.put(o);
        }
        root.put("playlists", playlistsJson);
        root.put("dismissed", new JSONArray(dismissedChats));
        return root;
    }

    private void load() {
        final File f = file();
        if (!f.exists()) {
            return;
        }
        try {
            final byte[] bytes = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int read = 0;
                while (read < bytes.length) {
                    final int n = in.read(bytes, read, bytes.length - read);
                    if (n < 0) {
                        break;
                    }
                    read += n;
                }
            }
            final JSONObject root = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            final JSONArray tracksJson = root.optJSONArray("tracks");
            for (int i = 0; tracksJson != null && i < tracksJson.length(); i++) {
                final JSONObject o = tracksJson.getJSONObject(i);
                final Track t = new Track();
                t.key = o.getString("key");
                t.title = optString(o, "title");
                t.performer = optString(o, "performer");
                t.album = optString(o, "album");
                t.albumChecked = o.optBoolean("albumChecked");
                t.duration = o.optDouble("duration", 0);
                t.dialogId = o.optLong("dialogId");
                t.messageId = o.optInt("messageId");
                t.path = optString(o, "path");
                t.addedBy = o.optLong("addedBy");
                t.addedAt = o.optLong("addedAt");
                t.inLibrary = o.optBoolean("inLibrary");
                final String message = optString(o, "message");
                if (message != null) {
                    t.message = Base64.decode(message, Base64.NO_WRAP);
                    // Lists saved by earlier builds do not have the mark yet.
                    t.picture = o.has("picture") ? o.optLong("picture") : pictureOf(deserialize(t.message));
                }
                tracks.put(t.key, t);
            }
            final JSONArray library = root.optJSONArray("library");
            for (int i = 0; library != null && i < library.length(); i++) {
                final String key = library.getString(i);
                if (tracks.containsKey(key) && !libraryKeys.contains(key)) {
                    libraryKeys.add(key);
                }
            }
            final JSONArray playlistsJson = root.optJSONArray("playlists");
            for (int i = 0; playlistsJson != null && i < playlistsJson.length(); i++) {
                final JSONObject o = playlistsJson.getJSONObject(i);
                final Playlist p = new Playlist();
                p.id = o.getString("id");
                p.title = optString(o, "title");
                p.emoji = optString(o, "emoji");
                p.hue1 = o.optInt("hue1", PLAYLIST_HUES[0]);
                p.hue2 = o.optInt("hue2", PLAYLIST_HUES[1]);
                p.chatId = o.optLong("chatId");
                if (p.chatId != 0) {
                    final JSONArray members = o.optJSONArray("members");
                    for (int k = 0; members != null && k < members.length(); k++) {
                        final long id = members.getLong(k);
                        if (id > 0 && !p.memberIds.contains(id)) {
                            p.memberIds.add(id);
                        }
                    }
                } else {
                    p.memberIds.add(ME);
                }
                p.createdAt = o.optLong("createdAt");
                p.updatedAt = o.optLong("updatedAt");
                final JSONArray orderIds = o.optJSONArray("orderIds");
                for (int k = 0; orderIds != null && k < orderIds.length(); k++) {
                    p.orderIds.add(orderIds.getInt(k));
                }
                p.orderT = o.optLong("orderT");
                p.orderBy = o.optLong("orderBy");
                p.myOrderMsgId = o.optInt("myOrderMsgId");
                p.myLiveMsgId = o.optInt("myLiveMsgId");
                p.keepOrder = p.chatId != 0 && o.optBoolean("keepOrder");
                p.cardPending = p.chatId != 0 && o.optBoolean("cardPending");
                p.photo = optString(o, "photo");
                p.photoPending = p.photo != null && p.chatId != 0 && o.optBoolean("photoPending");
                boolean ranksValid = true;
                final JSONArray items = o.optJSONArray("items");
                for (int k = 0; items != null && k < items.length(); k++) {
                    final JSONObject io = items.getJSONObject(k);
                    final Item item = new Item();
                    item.id = io.getString("id");
                    item.trackKey = io.getString("track");
                    item.rank = io.getString("rank");
                    item.addedBy = io.optLong("addedBy");
                    item.addedAt = io.optLong("addedAt");
                    item.messageId = io.optInt("messageId");
                    item.sendingId = io.optInt("sendingId");
                    item.tries = io.optInt("tries");
                    item.refused = io.optBoolean("refused");
                    if (p.chatId == 0 && item.addedBy < 0) {
                        // Songs a demo member added in an earlier version: they are the user's now.
                        item.addedBy = ME;
                    }
                    // A negative message id was a song being uploaded in an earlier version: the group has it by now.
                    if (tracks.containsKey(item.trackKey) && item.messageId >= 0) {
                        p.items.add(item);
                        ranksValid &= MusicRanks.isValid(item.rank);
                    }
                }
                if (!ranksValid) {
                    renewRanks(p.sortedItems());
                }
                playlists.put(p.id, p);
                playlistOrder.add(p.id);
            }
            final JSONArray dismissed = root.optJSONArray("dismissed");
            for (int i = 0; dismissed != null && i < dismissed.length(); i++) {
                dismissedChats.add(dismissed.getLong(i));
            }
            deleteUnusedPhotos();
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    private static String optString(JSONObject o, String name) {
        return o.isNull(name) ? null : o.optString(name, null);
    }

    public static String formatTotal(double seconds) {
        final long m = Math.max(1, Math.round(seconds / 60));
        if (m < 60) {
            return String.format(Locale.US, "%d min", m);
        }
        final long h = m / 60;
        final long r = m % 60;
        return r == 0 ? String.format(Locale.US, "%d h", h) : String.format(Locale.US, "%d h %d min", h, r);
    }

    public static HashMap<String, Integer> indexByKey(List<Track> list) {
        final HashMap<String, Integer> map = new HashMap<>();
        for (int i = 0; i < list.size(); i++) {
            map.put(list.get(i).key, i);
        }
        return map;
    }
}
