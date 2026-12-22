/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import android.os.SystemClock;

import org.telegram.messenger.AndroidUtilities;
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

    /** Its account leaves this phone. See {@link MusicLibrary#cleanup}. */
    static void cleanup(int account) {
        final MusicPlayer player = instances[account];
        instances[account] = null;
        if (player != null) {
            player.close();
        }
    }

    /** What the app's player tells. */
    private static final int[] EVENTS = {
        NotificationCenter.messagePlayingDidStart,
        NotificationCenter.messagePlayingPlayStateChanged,
        NotificationCenter.messagePlayingDidReset,
        NotificationCenter.messagePlayingDidSeek,
        NotificationCenter.messagePlayingProgressDidChanged
    };
    /** How far a listener may drift from the session before playback is moved back, in seconds. */
    private static final double MAX_DRIFT = 1.2;
    /** When landing in a session, closer than this counts as there already: a seek would be heard, the gap would not. */
    private static final double MIN_DRIFT = 0.15;
    /**
     * Inside the same song a phone closes a gap up to this by its speed, unheard, and a bigger one by a seek. Right after
     * the music moved here anyway, a seek is hardly noticed, so the limit is lower then.
     */
    private static final double MAX_CATCH_UP = 0.75;
    private static final double MAX_CATCH_UP_LANDING = 0.4;
    /** How exactly the phone that leads tells the others where its music is, in seconds. */
    private static final double TOLD_PRECISION = 0.1;
    /** How far a listener's own playback must be from the session before it counts as their own control, in seconds. */
    private static final double DEVIATION = 5.0;
    private static final long DRIFT_CHECK_MS = 3000;
    private static final long CATCH_UP_CHECK_MS = 250;
    /** How long player events count as the result of a control the user just used. */
    private static final long EVENT_WINDOW_MS = 2500;
    /** How often the screens hear about the progress. */
    private static final long PROGRESS_MS = 95;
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
    private final MusicPace pace = new MusicPace();
    private boolean observing;
    /** This phone's player is being moved to follow the session: what it reports meanwhile is not the user's doing. */
    private boolean following;
    /** The song started to follow the session, until it does start: that takes a while when it has to be downloaded first. */
    private String followedKey;
    private long userActionUntil;
    private long lastDriftCheck;
    private long progressTold;
    /** How often in a row a seek did not bring this phone to the others: on a slow network each one costs more time. */
    private int misses;
    /** The song playing at the last progress update, and how far into it, to tell a song that ended by itself. */
    private String progressKey;
    private double progressPosition;
    private double progressDuration;
    /**
     * A call, headphones pulled out or another app's sound paused this phone while it was in a session. Until it plays
     * again it changes nothing for the others: see {@link MusicSync#onOwnPlayback}.
     */
    private boolean held;
    private final Runnable followLater = this::followLater;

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
        for (int event : EVENTS) {
            NotificationCenter.getInstance(currentAccount).addObserver(this, event);
        }
        library.addListener(this);
        cloud.addListener(this);
        cloud.start();
    }

    private void close() {
        if (observing) {
            for (int event : EVENTS) {
                NotificationCenter.getInstance(currentAccount).removeObserver(this, event);
            }
        }
        // For good: nothing starts it again.
        observing = true;
        AndroidUtilities.cancelRunOnUIThread(followLater);
        listeners.clear();
        queue.clear();
        queueMessages.clear();
        context = null;
    }

    /** Player events until then come from a control the user just used here. */
    private boolean userActing() {
        return SystemClock.elapsedRealtime() < userActionUntil;
    }

    private void markUserAction() {
        userActionUntil = SystemClock.elapsedRealtime() + EVENT_WINDOW_MS;
        followedKey = null;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.messagePlayingProgressDidChanged) {
            final MusicLibrary.Track track = currentTrack();
            if (track != null) {
                progressKey = track.key;
                progressPosition = position();
                progressDuration = duration();
                if (pace.onProgress(progressPosition, SystemClock.elapsedRealtime())) {
                    onSteady();
                }
            }
            checkDrift();
            // Telegram tells it 60 times a second. A bar and two clocks don't need more than 10, and it saves battery.
            final long now = SystemClock.elapsedRealtime();
            if (now - progressTold >= PROGRESS_MS) {
                progressTold = now;
                for (Listener listener : new ArrayList<>(listeners)) {
                    listener.onMusicPlayerProgress();
                }
            }
            return;
        }
        final MusicLibrary.Playlist p = sessionPlaylist();
        if (id == NotificationCenter.messagePlayingDidStart) {
            pace.onMove(MusicPace.START, SystemClock.elapsedRealtime());
            // The phone that leads tells about its new song in a moment; until then its clock is about the one before.
            lastDriftCheck = SystemClock.elapsedRealtime();
        } else if (id == NotificationCenter.messagePlayingDidSeek) {
            pace.onMove(MusicPace.SEEK, SystemClock.elapsedRealtime());
        } else if (MediaController.getInstance().isMessagePaused()) {
            pace.onPause();
        } else if (pace.isPaused()) {
            pace.onMove(MusicPace.RESUME, SystemClock.elapsedRealtime());
        }
        if (!isOurs()) {
            if (id == NotificationCenter.messagePlayingDidStart && context != null) {
                // Something else is playing now: a voice message, a video, another chat's music.
                context = null;
                if (p != null) {
                    leave(p);
                }
            } else if (id == NotificationCenter.messagePlayingDidReset && p != null && !following) {
                // The player was closed.
                leave(p);
            }
        } else if (p != null && (id == NotificationCenter.messagePlayingDidStart || id == NotificationCenter.messagePlayingPlayStateChanged || id == NotificationCenter.messagePlayingDidSeek)) {
            onOwnPlayback(p, id);
        }
        notifyListeners();
    }

    /** This phone's player paused, went on, moved or started a song while in a session. */
    private void onOwnPlayback(MusicLibrary.Playlist p, int id) {
        final MediaController mc = MediaController.getInstance();
        final MusicCloud.Session s = cloud.activeSession(p);
        boolean followed = following;
        if (id == NotificationCenter.messagePlayingDidStart) {
            final MusicLibrary.Track track = currentTrack();
            followed |= track != null && track.key.equals(followedKey);
            followedKey = null;
        }
        // Moving a song that an interruption paused before is no interruption itself.
        final boolean interrupted = id == NotificationCenter.messagePlayingPlayStateChanged && mc.isPlayStateByInterruption();
        final int action = MusicSync.onOwnPlayback(held, mc.isMessagePaused(), interrupted, cloud.hasOtherListeners(p),
            s != null && s.clock.playing, s == null || library.isMe(s.hostId));
        switch (action) {
            case MusicSync.OWN_NOTHING:
                break;
            case MusicSync.OWN_HOLD:
            case MusicSync.OWN_HOLD_ALONE:
                held = true;
                userActionUntil = 0;
                if (action == MusicSync.OWN_HOLD_ALONE) {
                    cloud.publish(p, sessionClock(p, null));
                }
                break;
            case MusicSync.OWN_RETURN:
            case MusicSync.OWN_GO_ON:
                returnToSession(p, action == MusicSync.OWN_GO_ON);
                break;
            default:
                final boolean user = userActing();
                if (user || !followed) {
                    maybePublish(p, user, !user && id == NotificationCenter.messagePlayingDidStart && songEndedByItself());
                }
                break;
        }
    }

    /** Whether something other than the user paused this phone while the others in the session go on. */
    public boolean isHeld(MusicLibrary.Playlist p) {
        if (!held || !inSession(p) || !cloud.hasOtherListeners(p)) {
            return false;
        }
        final MusicCloud.Session s = cloud.activeSession(p);
        return s != null && s.clock.playing;
    }

    /**
     * Plays again after an interruption: this phone goes to where the session is now.
     *
     * @param goOn  the session is paused: it goes on from there for everyone
     */
    private void returnToSession(MusicLibrary.Playlist p, boolean goOn) {
        held = false;
        userActionUntil = 0;
        MusicCloud.Session s = cloud.activeSession(p);
        if (goOn || s == null) {
            final MusicSync.Position at = s == null ? null : MusicSync.positionAt(s.clock, cloud.now(), library.syncOrder(p));
            final MusicSync.Clock mine = sessionClock(p, null);
            if (at != null) {
                cloud.publish(p, new MusicSync.Clock(at.key, at.position, true, cloud.now()));
            } else if (mine != null) {
                cloud.publish(p, new MusicSync.Clock(mine.key, mine.position, true, cloud.now()));
            }
            s = cloud.activeSession(p);
        }
        if (s != null) {
            syncTo(p, s, true);
        }
    }

    /** A control used while an interruption holds this phone brings it back to the others first. */
    private boolean returnIfHeld() {
        final MusicLibrary.Playlist p = held ? sessionPlaylist() : null;
        if (p == null) {
            return false;
        }
        final MusicCloud.Session s = cloud.activeSession(p);
        if (s != null && !s.clock.playing) {
            // By now the music is paused for everyone: this phone goes to that point, and the control does what it says.
            held = false;
            syncTo(p, s, true);
            return false;
        }
        returnToSession(p, s == null);
        notifyListeners();
        return true;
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
        held = false;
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
        final double duration = startMessage.getDuration();
        startMessage.forceSeekTo = positionSec > 0 && duration > 0 ? (float) Math.min(0.999, positionSec / duration) : -1;
        final MusicLibrary.Playlist session = sessionPlaylist();
        final boolean result = MediaController.getInstance().setPlaylistInOrder(new ArrayList<>(queueMessages), startMessage, session != null, (long) (positionSec * 1000));
        if (startMessage.forceSeekTo >= 0 && MediaController.getInstance().isPlayingMessage(startMessage)) {
            // The song was already playing, so the pending seek was not used: move to the session's point now.
            startMessage.forceSeekTo = -1;
            MediaController.getInstance().seekToProgressMs(startMessage, (long) (positionSec * 1000));
        }
        notifyListeners();
        return result;
    }

    public void togglePlayPause() {
        if (!isOurs() || returnIfHeld()) {
            return;
        }
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        if (playing == null) {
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
        if (!isOurs() || returnIfHeld()) {
            return;
        }
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        if (playing == null) {
            return;
        }
        markUserAction();
        final double duration = duration();
        double target = position() + seconds;
        target = Math.max(0, duration > 0 ? Math.min(duration - 0.5, target) : target);
        mc.seekToProgressMs(playing, (long) (target * 1000));
    }

    public void seekTo(float progress) {
        if (!isOurs() || returnIfHeld()) {
            return;
        }
        final MediaController mc = MediaController.getInstance();
        final MessageObject playing = mc.getPlayingMessageObject();
        if (playing != null) {
            markUserAction();
            mc.seekToProgress(playing, progress);
        }
    }

    public void next() {
        if (isOurs() && !returnIfHeld()) {
            markUserAction();
            MediaController.getInstance().playNextMessage();
        }
    }

    public void previous() {
        if (isOurs() && !returnIfHeld()) {
            markUserAction();
            MediaController.getInstance().playPreviousMessage();
        }
    }

    // ------------------------------------------------------------------ playlists

    @Override
    public void onMusicLibraryChanged() {
        refreshQueue();
    }

    /** The songs a playlist plays: all of them alone, and in a session those its group has, the same on every phone. */
    private List<MusicLibrary.Track> queueOf(MusicLibrary.Playlist p) {
        return cloud.inSession(p) ? library.sessionTracks(p) : library.playlistTracks(p);
    }

    /** Keeps the queue in step with the playlist that plays: songs added, moved, removed or posted to its group. */
    private void refreshQueue() {
        if (context == null || !context.startsWith("playlist:") || !isOurs()) {
            return;
        }
        final MusicLibrary.Playlist p = library.getPlaylist(context.substring("playlist:".length()));
        if (p == null) {
            return;
        }
        final List<MusicLibrary.Track> ordered = queueOf(p);
        final MusicLibrary.Track current = currentTrack();
        if (current != null && !ordered.contains(current)) {
            final int copy = ordered.indexOf(library.successor(current));
            if (copy >= 0) {
                // Uploaded to the group while it plays: it goes on from the phone's file, in the place of the group's copy.
                ordered.set(copy, current);
            } else {
                // A song removed while it plays finishes first; the next one comes from the new order.
                final int was = queue.indexOf(current);
                ordered.add(Math.max(0, Math.min(was, ordered.size())), current);
            }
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
        final List<MusicLibrary.Track> tracks = queueOf(p);
        if (start == null || tracks.contains(start)) {
            play(playlistContext(p.id), tracks, start, positionSec);
        }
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
        if (item == null || !item.isPosted() || !isPlayingContext(playlistContext(p.id))) {
            return fallback;
        }
        final boolean playing = isPlaying();
        // A song that has just been started or moved is heard here a moment later.
        final double ahead = playing ? pace.ahead(SystemClock.elapsedRealtime()) : 0;
        return new MusicSync.Clock(item.id, position(), playing, cloud.now() + Math.round(ahead * 1000));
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
        held = false;
        cloud.join(p);
        refreshQueue();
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
        final MusicLibrary.Item current = currentItem(p);
        if (!isPlayingContext(playlistContext(p.id)) || current == null || !current.isPosted()) {
            playInternal(playlistContext(p.id), queueOf(p), null, 0);
        } else if (!isPlaying()) {
            MediaController.getInstance().playMessage(MediaController.getInstance().getPlayingMessageObject());
        }
        MediaController.getInstance().setPlaylistTogether(true);
        MusicSync.Clock clock = sessionClock(p, null);
        if (clock == null) {
            final List<MusicSync.Entry> order = library.syncOrder(p);
            if (order.isEmpty()) {
                return null;
            }
            clock = new MusicSync.Clock(order.get(0).key, 0, true, cloud.now());
        }
        cloud.publish(p, clock);
        notifyListeners();
        return null;
    }

    /** Keeps playing on one's own: the others go on without this user. */
    public void leave(MusicLibrary.Playlist p) {
        held = false;
        if (p != null) {
            cloud.leave(p);
        }
        MediaController.getInstance().setPlaylistTogether(false);
        // Alone, the songs only this phone has play too.
        refreshQueue();
        notifyListeners();
    }

    public MusicLibrary.Item currentItem(MusicLibrary.Playlist p) {
        final MusicLibrary.Track track = currentTrack();
        if (p == null || track == null) {
            return null;
        }
        final String copy = library.successor(track).key;
        MusicLibrary.Item uploaded = null;
        for (MusicLibrary.Item item : p.items) {
            if (item.trackKey.equals(track.key)) {
                return item;
            }
            if (item.trackKey.equals(copy)) {
                uploaded = item;
            }
        }
        return uploaded;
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
        if (cloud.inSession(p) && held) {
            cloud.keepPresence(p);
            final MusicCloud.Session s = cloud.activeSession(p);
            if (s != null && s.clock.playing && !cloud.hasOtherListeners(p)) {
                // The last of the others left while this phone waits: the music waits here too.
                cloud.publish(p, sessionClock(p, null));
            }
        } else if (cloud.inSession(p)) {
            followOthers(p);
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

    /** When someone else played, paused, sought or skipped last, everyone follows them. */
    private void followOthers(MusicLibrary.Playlist p) {
        AndroidUtilities.cancelRunOnUIThread(followLater);
        final MusicCloud.Session s = cloud.activeSession(p);
        if (s == null || library.isMe(s.hostId)) {
            return;
        }
        final long wait = userActionUntil - SystemClock.elapsedRealtime();
        if (wait > 0) {
            // This may be from before the control the user just used here, which is told once the player reports it. If it
            // is still the newest after that, it came later and counts here too.
            AndroidUtilities.runOnUIThread(followLater, wait);
            return;
        }
        misses = 0;
        syncTo(p, s, false);
    }

    private void followLater() {
        final MusicLibrary.Playlist p = held ? null : cloud.sessionPlaylist();
        if (p != null) {
            followOthers(p);
        }
    }

    /** Moves playback to the session's song and point; small drift is left alone. */
    private void syncTo(MusicLibrary.Playlist p, MusicCloud.Session s, boolean force) {
        syncTo(p, s, force, force ? MIN_DRIFT : MAX_DRIFT);
    }

    private void syncTo(MusicLibrary.Playlist p, MusicCloud.Session s, boolean force, double limit) {
        final List<MusicSync.Entry> order = library.syncOrder(p);
        final MusicSync.Position target = MusicSync.positionAt(s.clock, cloud.now(), order);
        if (target == null) {
            return;
        }
        if (!force && isPlayingContext(playlistContext(p.id))) {
            final MusicLibrary.Item mineItem = currentItem(p);
            if (mineItem != null && MusicSync.isJustAhead(s.clock.playing, order, target, mineItem.id, SONG_CHANGE_SECONDS)) {
                // The song here ended a moment before the session's: it catches up in a second, no need to go back.
                return;
            }
        }
        final MusicLibrary.Item item = p.findItem(target.key);
        final MusicLibrary.Track track = item == null ? null : library.getTrack(item.trackKey);
        if (track == null) {
            return;
        }
        lastDriftCheck = SystemClock.elapsedRealtime();
        final boolean was = following;
        following = true;
        try {
            follow(p, s, track, target, limit);
        } finally {
            following = was;
        }
    }

    private void follow(MusicLibrary.Playlist p, MusicCloud.Session s, MusicLibrary.Track track, MusicSync.Position target, double limit) {
        final MediaController mc = MediaController.getInstance();
        if (!isPlayingContext(playlistContext(p.id)) || currentTrack() != track) {
            followedKey = track.key;
            playInternal(playlistContext(p.id), queueOf(p), track, target.position + (s.clock.playing ? pace.lag(MusicPace.START) : 0));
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
        mc.setPlaylistTogether(true);
        if (Math.abs(position() - target.position) > limit) {
            // It is heard a moment after the seek, so the seek goes that much further.
            final double lead = !s.clock.playing ? 0 : pace.lag(mc.isMessagePaused() ? MusicPace.RESUME : MusicPace.SEEK);
            mc.setTogetherRate(1f);
            mc.seekToProgressMs(playing, (long) ((target.position + lead) * 1000));
        }
        if (s.clock.playing && mc.isMessagePaused()) {
            mc.playMessage(playing);
        } else if (!s.clock.playing && !mc.isMessagePaused()) {
            mc.setTogetherRate(1f);
            mc.pauseMessage(playing);
        }
    }

    /** Keeps a phone that follows with the others, while the music moves here. */
    private void checkDrift() {
        final MusicLibrary.Playlist p = sessionPlaylist();
        if (p == null || held || userActing() || !pace.isSteady()) {
            return;
        }
        final MediaController mc = MediaController.getInstance();
        final long t = SystemClock.elapsedRealtime();
        if (t - lastDriftCheck < (mc.getTogetherRate() == 1f ? DRIFT_CHECK_MS << Math.min(misses, 5) : CATCH_UP_CHECK_MS)) {
            return;
        }
        lastDriftCheck = t;
        final MusicCloud.Session s = cloud.activeSession(p);
        if (s == null || library.isMe(s.hostId)) {
            mc.setTogetherRate(1f);
        } else if (isSameSong(p, s)) {
            catchUp(p, s, MAX_CATCH_UP);
        } else {
            syncTo(p, s, false);
        }
    }

    /** The music has got going here after a start, a seek or a pause: only now is its position exact. */
    private void onSteady() {
        final MusicLibrary.Playlist p = held ? null : sessionPlaylist();
        final MusicCloud.Session s = cloud.activeSession(p);
        if (s == null || !isSameSong(p, s)) {
            return;
        }
        if (!library.isMe(s.hostId)) {
            if (misses < 2) {
                lastDriftCheck = SystemClock.elapsedRealtime();
                catchUp(p, s, MAX_CATCH_UP_LANDING);
            }
        } else if (Math.abs(gap(p, s)) > TOLD_PRECISION) {
            // The others go by this phone's clock, so it has to say what is really heard here.
            cloud.publish(p, sessionClock(p, null));
        }
    }

    /** Whether the session's clock is about the song that plays here, not one before it. */
    private boolean isSameSong(MusicLibrary.Playlist p, MusicCloud.Session s) {
        final MusicLibrary.Item mine = currentItem(p);
        return s.clock.playing && mine != null && s.clock.key.equals(mine.id) && isPlaying();
    }

    /** How far ahead of this phone the session is in the song that plays here, in seconds. */
    private double gap(MusicLibrary.Playlist p, MusicCloud.Session s) {
        return MusicSync.gap(s.clock, cloud.now(), library.syncOrder(p), position());
    }

    private void catchUp(MusicLibrary.Playlist p, MusicCloud.Session s, double limit) {
        final double gap = gap(p, s);
        if (Math.abs(gap) > limit) {
            misses++;
            syncTo(p, s, false, limit);
        } else {
            misses = 0;
            final MediaController mc = MediaController.getInstance();
            mc.setTogetherRate(MusicSync.catchUpRate(mc.getTogetherRate(), gap));
        }
    }
}
