/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import android.os.SystemClock;

import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;

import java.util.ArrayList;
import java.util.List;

/**
 * The Music tab's player: a thin layer over the app's {@link MediaController}, which keeps doing the streaming, the
 * notification and the media session. It knows what is playing (the library, a playlist, an artist or an album) and
 * keeps a playing playlist in step with its order.
 * <p>
 * Listening Together: when the user hosts, their play, pause, seek and skip go to the group through
 * {@link MusicCloud}; when they follow someone's session, playback lands where the host is and stays there. Using the
 * controls while following means listening on one's own again.
 */
public class MusicPlayer implements NotificationCenter.NotificationCenterDelegate, MusicLibrary.Listener, MusicCloud.Listener {

    public interface Listener {
        /** Song, play state or queue changed. */
        void onMusicPlayerChanged();

        /** Called often while playing, for progress bars. */
        default void onMusicPlayerProgress() {
        }
    }

    public static final String CONTEXT_LIBRARY = "library";

    public static String playlistContext(String playlistId) {
        return "playlist:" + playlistId;
    }

    public static String artistContext(String name) {
        return "artist:" + MusicSearch.normalize(name);
    }

    public static String albumContext(String albumKey) {
        return "album:" + albumKey;
    }

    private static final MusicPlayer[] instances = new MusicPlayer[UserConfig.MAX_ACCOUNT_COUNT];

    public static MusicPlayer getInstance(int account) {
        MusicPlayer player = instances[account];
        if (player == null) {
            synchronized (MusicPlayer.class) {
                player = instances[account];
                if (player == null) {
                    instances[account] = player = new MusicPlayer(account);
                }
            }
        }
        return player;
    }

    /** How far a listener may drift from the host before playback is moved back, in seconds. */
    private static final double MAX_DRIFT = 1.2;
    private static final long DRIFT_CHECK_MS = 3000;

    public final int currentAccount;
    private final MusicLibrary library;
    private final MusicCloud cloud;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private String context;
    private final ArrayList<MusicLibrary.Track> queue = new ArrayList<>();
    private final ArrayList<MessageObject> queueMessages = new ArrayList<>();
    private boolean observing;
    /** Player events until then come from following the host, not from the user. */
    private long syncingUntil;
    private long lastDriftCheck;

    private MusicPlayer(int account) {
        currentAccount = account;
        library = MusicLibrary.getInstance(account);
        cloud = MusicCloud.getInstance(account);
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
        observe();
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void observe() {
        if (observing) {
            return;
        }
        observing = true;
        final NotificationCenter nc = NotificationCenter.getInstance(currentAccount);
        nc.addObserver(this, NotificationCenter.messagePlayingDidStart);
        nc.addObserver(this, NotificationCenter.messagePlayingPlayStateChanged);
        nc.addObserver(this, NotificationCenter.messagePlayingDidReset);
        nc.addObserver(this, NotificationCenter.messagePlayingDidSeek);
        nc.addObserver(this, NotificationCenter.messagePlayingProgressDidChanged);
        library.addListener(this);
        cloud.addListener(this);
        cloud.start();
    }

    private boolean syncing() {
        return SystemClock.elapsedRealtime() < syncingUntil;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.messagePlayingProgressDidChanged) {
            checkDrift();
            for (Listener listener : new ArrayList<>(listeners)) {
                listener.onMusicPlayerProgress();
            }
            return;
        }
        final MusicLibrary.Playlist p = sessionPlaylist();
        if (!isOurs()) {
            if (id == NotificationCenter.messagePlayingDidStart && context != null) {
                // Something else is playing now: a voice message, a video, another chat's music.
                context = null;
                if (p != null) {
                    leave(p);
                }
            } else if (id == NotificationCenter.messagePlayingDidReset && p != null && !syncing()) {
                leave(p);
            }
        } else if (p != null && (id == NotificationCenter.messagePlayingDidStart || id == NotificationCenter.messagePlayingPlayStateChanged || id == NotificationCenter.messagePlayingDidSeek)) {
            if (cloud.isHosting(p)) {
                cloud.publish(p, sessionClock(p, null));
            } else if (cloud.isFollowing(p) && !syncing() && id == NotificationCenter.messagePlayingPlayStateChanged && MediaController.getInstance().isMessagePaused()) {
                // Paused from the notification or a headset while following: the user is on their own now.
                cloud.stopFollowing(p);
            }
        }
        notifyListeners();
    }

    private void notifyListeners() {
        for (Listener listener : new ArrayList<>(listeners)) {
            listener.onMusicPlayerChanged();
        }
    }

    /** The shared playlist this phone hosts or follows right now, if any. */
    private MusicLibrary.Playlist sessionPlaylist() {
        if (context == null || !context.startsWith("playlist:")) {
            return null;
        }
        final MusicLibrary.Playlist p = library.getPlaylist(context.substring("playlist:".length()));
        return p != null && (cloud.isHosting(p) || cloud.isFollowing(p)) ? p : null;
    }

    // ------------------------------------------------------------------ state

    /** Whether the app's player is playing one of our queues right now (playing or paused). */
    private boolean isOurs() {
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        if (context == null || playing == null || !mc.isPlaylistInOrder()) {
            return false;
        }
        for (MessageObject messageObject : queueMessages) {
            if (messageObject == playing || sameMessage(messageObject, playing)) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameMessage(MessageObject a, MessageObject b) {
        return a.getId() == b.getId() && a.getDialogId() == b.getDialogId();
    }

    public String getContext() {
        return isOurs() ? context : null;
    }

    public boolean isPlayingContext(String ctx) {
        return ctx != null && ctx.equals(getContext());
    }

    public boolean isPlaying() {
        final MediaController mc = MediaController.getInstance();
        return isOurs() && !mc.isMessagePaused();
    }

    /** The song playing, from any of our queues. */
    public MusicLibrary.Track currentTrack() {
        if (!isOurs()) {
            return null;
        }
        final MessageObject playing = MediaController.getInstance().getPlayingMessageObject();
        for (int i = 0; i < queueMessages.size(); i++) {
            final MessageObject messageObject = queueMessages.get(i);
            if (messageObject == playing || sameMessage(messageObject, playing)) {
                return queue.get(i);
            }
        }
        return null;
    }

    /** Seconds into the current song. */
    public double position() {
        if (!isOurs()) {
            return 0;
        }
        final long ms = MediaController.getInstance().getCurrentPosition();
        return ms < 0 ? 0 : ms / 1000.0;
    }

    public double duration() {
        final MusicLibrary.Track track = currentTrack();
        if (track == null) {
            return 0;
        }
        final long ms = MediaController.getInstance().getDuration();
        return ms > 0 ? ms / 1000.0 : track.duration;
    }

    // ------------------------------------------------------------------ control

    /**
     * Plays {@code tracks} in order from {@code start} (null: the first), {@code positionSec} into it. The song goes on
     * without a restart if it is already the one playing.
     */
    public boolean play(String ctx, List<MusicLibrary.Track> tracks, MusicLibrary.Track start, double positionSec) {
        userTookControl();
        return playInternal(ctx, tracks, start, positionSec);
    }

    private boolean playInternal(String ctx, List<MusicLibrary.Track> tracks, MusicLibrary.Track start, double positionSec) {
        queue.clear();
        queueMessages.clear();
        MessageObject startMessage = null;
        for (MusicLibrary.Track track : tracks) {
            final MessageObject messageObject = library.getMessageObject(track);
            if (messageObject == null || !messageObject.isMusic()) {
                continue;
            }
            queue.add(track);
            queueMessages.add(messageObject);
            if (track == start || startMessage == null && start == null) {
                startMessage = messageObject;
            }
        }
        if (startMessage == null) {
            if (queueMessages.isEmpty()) {
                return false;
            }
            startMessage = queueMessages.get(0);
        }
        context = ctx;
        if (positionSec > 0) {
            final double duration = startMessage.getDuration();
            if (duration > 0) {
                startMessage.forceSeekTo = (float) Math.min(0.999, positionSec / duration);
            }
        }
        final boolean result = MediaController.getInstance().setPlaylistInOrder(new ArrayList<>(queueMessages), startMessage);
        if (startMessage.forceSeekTo >= 0 && MediaController.getInstance().isPlayingMessage(startMessage)) {
            // The song was already playing, so the pending seek was not used: move to the session's point now.
            startMessage.forceSeekTo = -1;
            MediaController.getInstance().seekToProgressMs(startMessage, (long) (positionSec * 1000));
        }
        notifyListeners();
        return result;
    }

    /** The user used a control: if they were following a session, they listen on their own from here. */
    private void userTookControl() {
        if (context == null || !context.startsWith("playlist:")) {
            return;
        }
        final MusicLibrary.Playlist p = library.getPlaylist(context.substring("playlist:".length()));
        if (cloud.isFollowing(p)) {
            cloud.stopFollowing(p);
        }
    }

    public void togglePlayPause() {
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        if (!isOurs() || playing == null) {
            return;
        }
        userTookControl();
        if (mc.isMessagePaused()) {
            mc.playMessage(playing);
        } else {
            mc.pauseMessage(playing);
        }
    }

    public void seekBy(double seconds) {
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        if (!isOurs() || playing == null) {
            return;
        }
        userTookControl();
        final double duration = duration();
        double target = position() + seconds;
        target = Math.max(0, duration > 0 ? Math.min(duration - 0.5, target) : target);
        mc.seekToProgressMs(playing, (long) (target * 1000));
    }

    public void seekTo(float progress) {
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        if (isOurs() && playing != null) {
            userTookControl();
            mc.seekToProgress(playing, progress);
        }
    }

    public void next() {
        if (isOurs()) {
            userTookControl();
            MediaController.getInstance().playNextMessage();
        }
    }

    public void previous() {
        if (isOurs()) {
            userTookControl();
            MediaController.getInstance().playPreviousMessage();
        }
    }

    // ------------------------------------------------------------------ playlists

    @Override
    public void onMusicLibraryChanged() {
        if (context == null || !context.startsWith("playlist:") || !isOurs()) {
            return;
        }
        final MusicLibrary.Playlist p = library.getPlaylist(context.substring("playlist:".length()));
        if (p == null) {
            return;
        }
        final List<MusicLibrary.Track> ordered = library.playlistTracks(p);
        // A song removed while it plays finishes first; the next one comes from the new order.
        final MusicLibrary.Track current = currentTrack();
        if (current != null && !ordered.contains(current)) {
            final int was = queue.indexOf(current);
            ordered.add(Math.max(0, Math.min(was, ordered.size())), current);
        }
        if (ordered.equals(queue)) {
            return;
        }
        queue.clear();
        queueMessages.clear();
        for (MusicLibrary.Track track : ordered) {
            final MessageObject messageObject = library.getMessageObject(track);
            if (messageObject != null && messageObject.isMusic()) {
                queue.add(track);
                queueMessages.add(messageObject);
            }
        }
        MediaController.getInstance().updatePlaylistInOrder(new ArrayList<>(queueMessages));
        notifyListeners();
    }

    public void playPlaylist(MusicLibrary.Playlist p, MusicLibrary.Track start, double positionSec) {
        play(playlistContext(p.id), library.playlistTracks(p), start, positionSec);
    }

    // ------------------------------------------------------------------ Listening Together

    public boolean isTogether(MusicLibrary.Playlist p) {
        return cloud.isHosting(p) || cloud.isFollowing(p);
    }

    /** Listening in sync with the session right now. */
    public boolean inSession(MusicLibrary.Playlist p) {
        return isTogether(p) && isPlayingContext(playlistContext(p.id));
    }

    /** Where the session is now: the item and the position in it. */
    public MusicSync.Position sessionPosition(MusicLibrary.Playlist p) {
        final MusicCloud.Session s = cloud.activeSession(p);
        return s == null ? null : MusicSync.positionAt(s.clock, cloud.now(), library.syncOrder(p));
    }

    /** The host's state right now, for the session message. */
    MusicSync.Clock sessionClock(MusicLibrary.Playlist p, MusicSync.Clock fallback) {
        final MusicLibrary.Item item = currentItem(p);
        if (item == null || !isPlayingContext(playlistContext(p.id))) {
            return fallback;
        }
        return new MusicSync.Clock(item.id, position(), isPlaying(), cloud.now());
    }

    /**
     * Listens together: follows the session someone else is hosting, landing exactly where they are, or starts one the
     * others can join. Returns the session followed, or null when the user is the host.
     */
    public MusicCloud.Session join(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return null;
        }
        final MusicCloud.Session s = cloud.activeSession(p);
        if (s != null && !library.isMe(s.hostId)) {
            cloud.startFollowing(p, s);
            syncTo(p, s, true);
            return s;
        }
        if (!isPlayingContext(playlistContext(p.id))) {
            playInternal(playlistContext(p.id), library.playlistTracks(p), null, 0);
        } else if (!isPlaying()) {
            MediaController.getInstance().playMessage(MediaController.getInstance().getPlayingMessageObject());
        }
        MusicSync.Clock clock = sessionClock(p, null);
        if (clock == null) {
            final List<MusicLibrary.Item> items = p.sortedItems();
            if (items.isEmpty()) {
                return null;
            }
            clock = new MusicSync.Clock(items.get(0).id, 0, true, cloud.now());
        }
        cloud.startHosting(p, clock);
        notifyListeners();
        return null;
    }

    /** Keeps playing on one's own: hosting ends for the others, or following stops. */
    public void leave(MusicLibrary.Playlist p) {
        if (p == null) {
            return;
        }
        if (cloud.isHosting(p)) {
            cloud.stopHosting(p);
        }
        if (cloud.isFollowing(p)) {
            cloud.stopFollowing(p);
        }
        notifyListeners();
    }

    public MusicLibrary.Item currentItem(MusicLibrary.Playlist p) {
        final MusicLibrary.Track track = currentTrack();
        if (p == null || track == null) {
            return null;
        }
        for (MusicLibrary.Item item : p.items) {
            if (item.trackKey.equals(track.key)) {
                return item;
            }
        }
        return null;
    }

    @Override
    public void onSessionChanged(MusicLibrary.Playlist p) {
        if (cloud.isFollowing(p)) {
            final MusicCloud.Session s = cloud.activeSession(p);
            if (s == null) {
                // The host ended the session: the music goes on, on the user's own.
                cloud.stopFollowing(p);
            } else if (library.isMe(s.hostId)) {
                cloud.stopFollowing(p);
            } else {
                if (s.messageId != p.followMsgId) {
                    // Another member took over hosting: follow them instead.
                    cloud.startFollowing(p, s);
                }
                syncTo(p, s, false);
            }
        }
        notifyListeners();
    }

    /** Moves playback to the session's song and point; small drift is left alone. */
    private void syncTo(MusicLibrary.Playlist p, MusicCloud.Session s, boolean force) {
        final MusicSync.Position target = MusicSync.positionAt(s.clock, cloud.now(), library.syncOrder(p));
        if (target == null) {
            return;
        }
        final MusicLibrary.Item item = p.findItem(target.key);
        final MusicLibrary.Track track = item == null ? null : library.getTrack(item.trackKey);
        if (track == null) {
            return;
        }
        final MediaController mc = MediaController.getInstance();
        syncingUntil = SystemClock.elapsedRealtime() + 2500;
        lastDriftCheck = SystemClock.elapsedRealtime();
        if (!isPlayingContext(playlistContext(p.id)) || currentTrack() != track) {
            playInternal(playlistContext(p.id), library.playlistTracks(p), track, target.position);
            if (!s.clock.playing) {
                final MessageObject playing = mc.getPlayingMessageObject();
                if (playing != null) {
                    mc.pauseMessage(playing);
                }
            }
            return;
        }
        final MessageObject playing = mc.getPlayingMessageObject();
        if (playing == null) {
            return;
        }
        if (force || Math.abs(position() - target.position) > MAX_DRIFT) {
            mc.seekToProgressMs(playing, (long) (target.position * 1000));
        }
        if (s.clock.playing && mc.isMessagePaused()) {
            mc.playMessage(playing);
        } else if (!s.clock.playing && !mc.isMessagePaused()) {
            mc.pauseMessage(playing);
        }
    }

    private void checkDrift() {
        final MusicLibrary.Playlist p = sessionPlaylist();
        if (p == null || !cloud.isFollowing(p) || syncing()) {
            return;
        }
        final long t = SystemClock.elapsedRealtime();
        if (t - lastDriftCheck < DRIFT_CHECK_MS) {
            return;
        }
        lastDriftCheck = t;
        final MusicCloud.Session s = cloud.activeSession(p);
        if (s != null && !library.isMe(s.hostId)) {
            syncTo(p, s, false);
        }
    }
}
