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
 * Listening Together: everyone in a session controls it. Whatever a listener plays, pauses, seeks or skips goes to the
 * group through {@link MusicCloud}, and every other listener's playback follows, landing where the music is and
 * staying there.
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

    /** How far a listener may drift from the session before playback is moved back, in seconds. */
    private static final double MAX_DRIFT = 1.2;
    /** How far a listener's own playback must be from the session before it counts as their own control, in seconds. */
    private static final double DEVIATION = 5.0;
    private static final long DRIFT_CHECK_MS = 3000;
    /** How long player events count as the result of a control the user just used, or of following the session. */
    private static final long EVENT_WINDOW_MS = 2500;
    /** A song that was this close to its end when the next one began ended by itself, in seconds. */
    private static final double SONG_END_SECONDS = 3.0;
    /**
     * How far before the end of a song the session's clock may still be while a phone already plays the next one, in
     * seconds: song lengths in tags are often off by a few seconds from the real files.
     */
    private static final double SONG_CHANGE_SECONDS = 8.0;

    public final int currentAccount;
    private final MusicLibrary library;
    private final MusicCloud cloud;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private String context;
    private final ArrayList<MusicLibrary.Track> queue = new ArrayList<>();
    private final ArrayList<MessageObject> queueMessages = new ArrayList<>();
    private boolean observing;
    private long syncingUntil;
    private long userActionUntil;
    private long lastDriftCheck;
    /** The song playing at the last progress update, and how far into it, to tell a song that ended by itself. */
    private String progressKey;
    private double progressPosition;
    private double progressDuration;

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

    /** Player events until then come from following the session, not from the user. */
    private boolean syncing() {
        return SystemClock.elapsedRealtime() < syncingUntil;
    }

    /** Player events until then come from a control the user just used here. */
    private boolean userActing() {
        return SystemClock.elapsedRealtime() < userActionUntil;
    }

    private void markUserAction() {
        userActionUntil = SystemClock.elapsedRealtime() + EVENT_WINDOW_MS;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.messagePlayingProgressDidChanged) {
            final MusicLibrary.Track track = currentTrack();
            if (track != null) {
                progressKey = track.key;
                progressPosition = position();
                progressDuration = duration();
            }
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
                // The player was closed.
                leave(p);
            }
        } else if (p != null && (id == NotificationCenter.messagePlayingDidStart || id == NotificationCenter.messagePlayingPlayStateChanged || id == NotificationCenter.messagePlayingDidSeek)) {
            final boolean user = userActing();
            if (user || !syncing()) {
                maybePublish(p, user, !user && id == NotificationCenter.messagePlayingDidStart && songEndedByItself());
            }
        }
        notifyListeners();
    }

    /** The song before the one playing now reached its end: playback moved on by itself, not by a control. */
    private boolean songEndedByItself() {
        final MusicLibrary.Track now = currentTrack();
        return now != null && progressKey != null && !progressKey.equals(now.key) && progressDuration > 0
            && progressPosition >= progressDuration - SONG_END_SECONDS;
    }

    private void notifyListeners() {
        for (Listener listener : new ArrayList<>(listeners)) {
            listener.onMusicPlayerChanged();
        }
    }

    /** The shared playlist this phone listens together in, while its queue is the one playing. */
    private MusicLibrary.Playlist sessionPlaylist() {
        final MusicLibrary.Playlist p = cloud.sessionPlaylist();
        return p != null && playlistContext(p.id).equals(context) ? p : null;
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
     * without a restart if it is already the one playing. In a session, this is the user's choice for everyone.
     */
    public boolean play(String ctx, List<MusicLibrary.Track> tracks, MusicLibrary.Track start, double positionSec) {
        final MusicLibrary.Playlist session = cloud.sessionPlaylist();
        if (session != null && !playlistContext(session.id).equals(ctx)) {
            // Something else from Music: the user listens on their own now.
            leave(session);
        }
        markUserAction();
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

    public void togglePlayPause() {
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        if (!isOurs() || playing == null) {
            return;
        }
        markUserAction();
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
        markUserAction();
        final double duration = duration();
        double target = position() + seconds;
        target = Math.max(0, duration > 0 ? Math.min(duration - 0.5, target) : target);
        mc.seekToProgressMs(playing, (long) (target * 1000));
    }

    public void seekTo(float progress) {
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        if (isOurs() && playing != null) {
            markUserAction();
            mc.seekToProgress(playing, progress);
        }
    }

    public void next() {
        if (isOurs()) {
            markUserAction();
            MediaController.getInstance().playNextMessage();
        }
    }

    public void previous() {
        if (isOurs()) {
            markUserAction();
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
        return cloud.inSession(p);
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

    /** This phone's state right now, as a session clock. */
    MusicSync.Clock sessionClock(MusicLibrary.Playlist p, MusicSync.Clock fallback) {
        final MusicLibrary.Item item = currentItem(p);
        if (item == null || !isPlayingContext(playlistContext(p.id))) {
            return fallback;
        }
        return new MusicSync.Clock(item.id, position(), isPlaying(), cloud.now());
    }

    /**
     * Listens together: joins the session if there is one, landing exactly where the music is, or starts one the others
     * can join. Returns the session joined, or null when the user started it.
     */
    public MusicCloud.Session join(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return null;
        }
        final MusicCloud.Session s = cloud.activeSession(p);
        cloud.join(p);
        if (s != null) {
            syncTo(p, s, true);
            if (library.isMe(s.hostId)) {
                // The user's own last state, from before they left: they carry the session on.
                final MusicSync.Position at = MusicSync.positionAt(s.clock, cloud.now(), library.syncOrder(p));
                if (at != null) {
                    cloud.publish(p, new MusicSync.Clock(at.key, at.position, s.clock.playing, cloud.now()));
                }
                notifyListeners();
                return null;
            }
            notifyListeners();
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
        cloud.publish(p, clock);
        notifyListeners();
        return null;
    }

    /** Keeps playing on one's own: the others go on without this user. */
    public void leave(MusicLibrary.Playlist p) {
        if (p != null) {
            cloud.leave(p);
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

    /**
     * Sends this phone's state to the session when the user changed it here: with a control just used, or by playing
     * something that differs from the session. The one who controlled last keeps the session up to date as songs end.
     * A song that ends by itself on a phone that follows changes nothing: the session moves on by itself, and following
     * it keeps that phone from taking over (it would, at about every song change, since song ends differ by a moment).
     */
    private void maybePublish(MusicLibrary.Playlist p, boolean force, boolean endedByItself) {
        final MusicSync.Clock mine = sessionClock(p, null);
        if (mine == null) {
            return;
        }
        final MusicCloud.Session s = cloud.activeSession(p);
        if (force || s == null || library.isMe(s.hostId)) {
            cloud.publish(p, mine);
            return;
        }
        if (endedByItself) {
            return;
        }
        final MusicSync.Position target = MusicSync.positionAt(s.clock, cloud.now(), library.syncOrder(p));
        final boolean same = target != null && target.key.equals(mine.key) && s.clock.playing == mine.playing
            && (!mine.playing || Math.abs(target.position - mine.position) < DEVIATION);
        if (!same) {
            cloud.publish(p, mine);
        }
    }

    @Override
    public void onSessionChanged(MusicLibrary.Playlist p) {
        if (cloud.inSession(p)) {
            final MusicCloud.Session s = cloud.activeSession(p);
            if (s != null && !library.isMe(s.hostId) && !userActing()) {
                // Someone else played, paused, sought or skipped last: everyone follows them.
                syncTo(p, s, false);
            }
            cloud.keepPresence(p);
            if (!cloud.hasLiveAuthor(p)) {
                // Everyone with a session message left: the rest keep the session going from here.
                final MusicSync.Clock mine = sessionClock(p, null);
                if (mine != null) {
                    cloud.publish(p, mine);
                }
            }
        }
        notifyListeners();
    }

    /** Moves playback to the session's song and point; small drift is left alone. */
    private void syncTo(MusicLibrary.Playlist p, MusicCloud.Session s, boolean force) {
        final List<MusicSync.Entry> order = library.syncOrder(p);
        final MusicSync.Position target = MusicSync.positionAt(s.clock, cloud.now(), order);
        if (target == null) {
            return;
        }
        if (!force && isPlayingContext(playlistContext(p.id))) {
            final MusicLibrary.Item mineItem = currentItem(p);
            if (mineItem != null && MusicSync.isJustAhead(order, target, mineItem.id, SONG_CHANGE_SECONDS)) {
                // The song here ended a moment before the session's: it catches up in a second, no need to go back.
                return;
            }
        }
        final MusicLibrary.Item item = p.findItem(target.key);
        final MusicLibrary.Track track = item == null ? null : library.getTrack(item.trackKey);
        if (track == null) {
            return;
        }
        final MediaController mc = MediaController.getInstance();
        syncingUntil = SystemClock.elapsedRealtime() + EVENT_WINDOW_MS;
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
        if (p == null || syncing() || userActing()) {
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
