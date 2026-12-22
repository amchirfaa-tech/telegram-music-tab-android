/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import static org.telegram.messenger.LocaleController.getString;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.TLMethod;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_update;
import org.telegram.ui.ActionBar.BaseFragment;

import java.io.File;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * Shared playlists on today's Telegram, with no new server API.
 * <p>
 * A shared playlist lives in a group chat. The playlist's name, picture and members are the group's, and its songs are
 * the group's music: every song posted to the group is in the playlist, so a member can add one from any Telegram app by
 * forwarding it there. A group has no field for the rest, so the Music tab keeps three kinds of small control
 * messages in it, sent once and then edited in place:
 * <ul>
 * <li>the card, pinned: it marks the group as a playlist and holds its colours, and its emoji for a group whose name has
 * none;</li>
 * <li>the order: each member who reorders keeps one message with the whole order, and the newest one wins;</li>
 * <li>Listening Together: the host keeps one message with the session clock (song, position, playing, time), and
 * listeners react to it with {@link #PRESENCE} to show they are in.</li>
 * </ul>
 * The data rides in each message's link ({@link #LINK}), so other apps show a line of text with a link, and the
 * {@link #HASHTAG} lets the Music tab find these messages with Telegram's search. When Telegram adds the proposed API
 * (docs/music-api.tl in the web prototype), this class is what it replaces.
 */
public class MusicCloud implements NotificationCenter.NotificationCenterDelegate {

    public static final String LINK = "tg://music?";
    /** If the server drops tg:// links from a message, the links point at the web prototype instead. */
    public static final String LINK_FALLBACK = "https://amchirfaa-tech.github.io/telegram-music-feature/#music?";
    public static final String HASHTAG = "#sharedplaylist";
    /** Listeners react to the session message with this to show they are in. */
    public static final String PRESENCE = "🔥";
    /** Reactions for the song playing: all among Telegram's standard reactions. */
    public static final String[] SONG_REACTIONS = {"🔥", "❤", "🎉", "😍", "👏", "🤩"};
    /**
     * This app's Listening Together behaviour, sent with each session message as {@code b}. Messages without it come from
     * builds before December 20, 2026. Phones on different builds can pick songs differently, so the app tells the user
     * who should update.
     */
    public static final int APP_BUILD = 5;

    /** A session message nobody edited for this long is over: its host left without ending it. */
    private static final int STALE_SECONDS = 12 * 60;
    /** How long the last clock someone set still says what a session plays, if the others are still in it. */
    static final int STATE_SECONDS = 6 * 60 * 60;
    private static final long HEARTBEAT_MS = 4 * 60 * 1000L;
    private static final long REFRESH_MS = 45 * 1000L;
    private static final long DISCOVER_MS = 2 * 60 * 1000L;
    private static final int MAX_SONGS = 1000;

    public interface Listener {
        default void onSharedSongAdded(MusicLibrary.Playlist p, long userId, MusicLibrary.Track track) {
        }

        default void onSharedMemberJoined(MusicLibrary.Playlist p, long userId) {
        }

        default void onSessionChanged(MusicLibrary.Playlist p) {
        }

        default void onSongReaction(MusicLibrary.Playlist p, long userId, int messageId, String emoji) {
        }

        /** Something the user did in a shared playlist could not be done, with a line to show them. */
        default void onCloudError(MusicLibrary.Playlist p, String text) {
        }
    }

    // ------------------------------------------------------------------ control messages

    /** One control message, parsed. */
    public static final class Control {
        public static final int CARD = 1;
        public static final int ORDER = 2;
        public static final int LIVE = 3;

        public int kind;
        public long chatId;
        public int messageId;
        public long fromId;
        public int date;
        public int editDate;
        /** The sender's clock when it was written, in ms. */
        public long t;
        public String emoji;
        public int hue1 = -1;
        public int hue2 = -1;
        public int[] order;
        public int song;
        public long positionMs;
        public boolean playing;
        public boolean ended;
        /** The sender's {@link #APP_BUILD}; 0 for builds before it was sent. */
        public int build;
        public TLRPC.Message message;

        int lastActive() {
            return Math.max(date, editDate);
        }
    }

    public static Control parse(TLRPC.Message message) {
        if (message == null || message.entities == null || message.entities.isEmpty()) {
            return null;
        }
        for (TLRPC.MessageEntity entity : message.entities) {
            if (!(entity instanceof TLRPC.TL_messageEntityTextUrl) || entity.url == null) {
                continue;
            }
            String query = null;
            if (entity.url.startsWith(LINK)) {
                query = entity.url.substring(LINK.length());
            } else if (entity.url.startsWith(LINK_FALLBACK)) {
                query = entity.url.substring(LINK_FALLBACK.length());
            }
            if (query == null) {
                continue;
            }
            final Control c = parseQuery(query);
            if (c == null) {
                continue;
            }
            c.messageId = message.id;
            c.fromId = MessageObject.getFromChatId(message);
            c.date = message.date;
            c.editDate = message.edit_date;
            c.message = message;
            if (message.peer_id != null) {
                c.chatId = message.peer_id.channel_id != 0 ? message.peer_id.channel_id : message.peer_id.chat_id;
            }
            return c;
        }
        return null;
    }

    static Control parseQuery(String query) {
        final HashMap<String, String> q = new HashMap<>();
        for (String part : query.split("&")) {
            final int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            try {
                q.put(part.substring(0, eq), URLDecoder.decode(part.substring(eq + 1), "UTF-8"));
            } catch (Exception ignore) {
            }
        }
        final String a = q.get("a");
        if (a == null || !"1".equals(q.get("v"))) {
            return null;
        }
        final Control c = new Control();
        c.t = parseLong(q.get("t"));
        c.build = (int) Math.max(0, Math.min(Integer.MAX_VALUE, parseLong(q.get("b"))));
        switch (a) {
            case "card":
                c.kind = Control.CARD;
                c.emoji = q.get("e");
                final String h = q.get("h");
                if (h != null) {
                    final String[] hues = h.split("\\.");
                    if (hues.length == 2) {
                        c.hue1 = (int) parseLong(hues[0]);
                        c.hue2 = (int) parseLong(hues[1]);
                    }
                }
                return c;
            case "order":
                c.kind = Control.ORDER;
                c.order = decodeIds(q.get("o"));
                return c;
            case "live":
                c.kind = Control.LIVE;
                c.song = (int) parseLong(q.get("m"));
                c.positionMs = parseLong(q.get("p"));
                c.playing = "1".equals(q.get("s"));
                c.ended = "1".equals(q.get("x"));
                return c;
        }
        return null;
    }

    private static long parseLong(String s) {
        if (s == null) {
            return 0;
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static String encodeIds(List<Integer> ids) {
        final StringBuilder sb = new StringBuilder();
        for (Integer id : ids) {
            if (sb.length() > 0) {
                sb.append('.');
            }
            sb.append(Integer.toString(id, 36));
        }
        return sb.toString();
    }

    static int[] decodeIds(String s) {
        if (s == null || s.isEmpty()) {
            return new int[0];
        }
        final String[] parts = s.split("\\.");
        final int[] out = new int[parts.length];
        int n = 0;
        for (String part : parts) {
            try {
                final int id = Integer.parseInt(part, 36);
                out[n++] = id;
            } catch (NumberFormatException ignore) {
            }
        }
        if (n == out.length) {
            return out;
        }
        final int[] trimmed = new int[n];
        System.arraycopy(out, 0, trimmed, 0, n);
        return trimmed;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ sessions

    /** Listening Together in one playlist, as its newest session message says. */
    public static final class Session {
        public long hostId;
        public int messageId;
        /** The item playing (key {@code m<message id>}), its position, and the host's clock then. */
        public MusicSync.Clock clock;
        /** The host first, then the members who reacted with {@link #PRESENCE}. */
        public final ArrayList<Long> listeners = new ArrayList<>();
    }

    private static final class Runtime {
        final HashMap<Long, Control> lives = new HashMap<>();
        Control card;
        boolean sendingCard;
        boolean sendingPhoto;
        /** The group's photo as the screens were last told, 0 for none. */
        long photoId;
        long lastRefresh;
        boolean refreshing;
        /** Something changed while the group was being read: it is read once more. */
        boolean refreshAgain;
        /** The group's songs were read, so it is known which of the playlist's songs it still needs. */
        boolean songsLoaded;
        /** Reactions already seen per song message, to animate only new ones. */
        final HashMap<Integer, HashSet<String>> seenReactions = new HashMap<>();
        /** Session messages this user reacted to with {@link #PRESENCE}. */
        final HashSet<Integer> reacted = new HashSet<>();
    }

    // ------------------------------------------------------------------ instance

    private static final MusicCloud[] instances = new MusicCloud[UserConfig.MAX_ACCOUNT_COUNT];

    public static MusicCloud getInstance(int account) {
        MusicCloud cloud = instances[account];
        if (cloud == null) {
            synchronized (MusicCloud.class) {
                cloud = instances[account];
                if (cloud == null) {
                    instances[account] = cloud = new MusicCloud(account);
                }
            }
        }
        return cloud;
    }

    /**
     * The user logs out: the others in a session see at once that they left. Called while the account can still tell them.
     */
    public static void beforeLogout(int account) {
        final MusicCloud cloud = instances[account];
        if (cloud != null) {
            cloud.leave(cloud.sessionPlaylist());
        }
    }

    /** Its account leaves this phone. See {@link MusicLibrary#cleanup}. */
    static void cleanup(int account) {
        final MusicCloud cloud = instances[account];
        instances[account] = null;
        if (cloud != null) {
            cloud.close();
        }
        final SharedPreferences prefs = MessagesController.getMainSettings(account);
        final SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.equals(KEY_FALLBACK_LINK) || key.startsWith(KEY_INVITES)) {
                editor.remove(key);
            }
        }
        editor.apply();
    }

    /** Set once the server dropped a tg:// link: {@link #LINK_FALLBACK} is used from then on. */
    private static final String KEY_FALLBACK_LINK = "music_link_fallback";
    /** Followed by a group's id: its members may add people, see {@link #maybeAllowInvites}. */
    private static final String KEY_INVITES = "music_invite_";
    /** What Telegram tells about the groups. */
    private static final int[] EVENTS = {
        NotificationCenter.didReceiveNewMessages,
        NotificationCenter.replaceMessagesObjects,
        NotificationCenter.messagesDeleted,
        NotificationCenter.didUpdateReactions,
        NotificationCenter.updateInterfaces,
        NotificationCenter.messageReceivedByServer,
        NotificationCenter.messageSendError
    };

    public final int currentAccount;
    private final MusicLibrary library;
    private final MusicPosting posting;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final HashMap<Long, Runtime> runtimes = new HashMap<>();
    private boolean observing;
    /** Its account logged out: see {@link #send}. */
    private volatile boolean closed;
    private boolean useFallbackLink;
    private long lastDiscover;
    private final HashSet<Long> checkingChats = new HashSet<>();

    /** The playlist this phone listens together in (its group), 0 for none. */
    private long sessionChatId;
    /** The state waiting to be sent, and the last one sent (for heartbeats and for leaving). */
    private MusicSync.Clock pendingClock;
    private MusicSync.Clock lastPublished;
    private long lastPublish;
    private int beats;
    /** Session messages Telegram did not take in a row, and until when it asked to wait before the next one. */
    private int publishFailures;
    private long waitUntil;
    private static final int MAX_PUBLISH_RETRIES = 5;
    /** How far ahead another phone's clock may be for a press here to still win over that phone's last one. */
    private static final long MAX_CLOCK_AHEAD_MS = 10 * 1000L;

    private MusicCloud(int account) {
        currentAccount = account;
        library = MusicLibrary.getInstance(account);
        posting = new MusicPosting(account, library, this);
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private static boolean logsChecked;

    /** A build with logs off (an everyday build) deletes the logs a test build of the app left on the phone. */
    private static void deleteLeftoverLogs() {
        if (logsChecked || BuildVars.LOGS_ENABLED) {
            return;
        }
        logsChecked = true;
        Utilities.globalQueue.postRunnable(() -> {
            final File dir = AndroidUtilities.getLogsDir();
            final File[] files = dir == null ? null : dir.listFiles();
            if (files == null) {
                return;
            }
            for (File file : files) {
                if (file.isFile()) {
                    file.delete();
                }
            }
        });
    }

    /** Starts listening for the groups' updates. Safe to call often. */
    public void start() {
        if (observing) {
            return;
        }
        observing = true;
        measureClock();
        deleteLeftoverLogs();
        useFallbackLink = MessagesController.getMainSettings(currentAccount).getBoolean(KEY_FALLBACK_LINK, false);
        for (int event : EVENTS) {
            NotificationCenter.getInstance(currentAccount).addObserver(this, event);
        }
        // A session this phone hosted before the app restarted cannot go on: close it for the others.
        for (MusicLibrary.Playlist p : library.getPlaylists()) {
            if (p.isShared()) {
                p.together = false;
                if (p.myLiveMsgId != 0) {
                    withPeer(-p.chatId, () -> {
                        if (sessionChatId != p.chatId) {
                            endLiveMessage(p);
                        }
                    });
                }
            }
        }
        loadPeople();
    }

    private void close() {
        closed = true;
        if (observing) {
            for (int event : EVENTS) {
                NotificationCenter.getInstance(currentAccount).removeObserver(this, event);
            }
        }
        // For good: nothing starts it again.
        observing = true;
        sessionChatId = 0;
        listeners.clear();
        AndroidUtilities.cancelRunOnUIThread(publishRunnable);
        AndroidUtilities.cancelRunOnUIThread(heartbeatRunnable);
        AndroidUtilities.cancelRunOnUIThread(saveOrderRunnable);
    }

    /**
     * Goes on with what was unfinished when the app closed: songs that wait to be posted, or a session to close for the
     * others. Without this it would wait until the user opens Music.
     */
    public static void resume(int account) {
        if (MusicLibrary.hasUnfinished(account)) {
            // Not while the app is busy starting.
            AndroidUtilities.runOnUIThread(() -> getInstance(account).refreshUnfinished(), 2500);
        }
    }

    private void refreshUnfinished() {
        for (MusicLibrary.Playlist p : library.getPlaylists()) {
            if (p.isUnfinished()) {
                refresh(p, false);
            }
        }
    }

    /**
     * The shared playlists' groups, whose photos are their pictures, and the names and photos of the people in them, from
     * the phone's storage: Telegram keeps only those of open chats in memory.
     */
    private void loadPeople() {
        final HashSet<Long> unknown = new HashSet<>();
        final ArrayList<Long> groups = new ArrayList<>();
        for (MusicLibrary.Playlist p : library.getPlaylists()) {
            if (p.isShared()) {
                if (getChat(p) == null) {
                    groups.add(p.chatId);
                }
                unknown.addAll(p.memberIds);
                for (MusicLibrary.Item item : p.items) {
                    unknown.add(item.addedBy);
                }
            }
        }
        final ArrayList<Long> ids = new ArrayList<>();
        for (Long id : unknown) {
            if (id != null && id > 0 && mc().getUser(id) == null) {
                ids.add(id);
            }
        }
        if (ids.isEmpty() && groups.isEmpty()) {
            return;
        }
        final MessagesStorage storage = MessagesStorage.getInstance(currentAccount);
        storage.getStorageQueue().postRunnable(() -> {
            final ArrayList<TLRPC.User> users = ids.isEmpty() ? new ArrayList<>() : storage.getUsers(ids);
            final ArrayList<TLRPC.Chat> chats = groups.isEmpty() ? new ArrayList<>() : storage.getChats(groups);
            AndroidUtilities.runOnUIThread(() -> {
                mc().putUsers(users, true);
                mc().putChats(chats, true);
                for (MusicLibrary.Playlist p : new ArrayList<>(library.getPlaylists())) {
                    if (p.isShared()) {
                        notifySession(p);
                    }
                }
            });
        });
    }

    /**
     * Goes on once a chat is in memory. Telegram keeps only the chats it showed lately there; a request about another one
     * goes out with a wrong address and fails, so it is read from the phone's storage first.
     */
    void withPeer(long dialogId, Runnable next) {
        final MessagesController mc = mc();
        if (dialogId == 0 || dialogId == me() || (dialogId > 0 ? mc.getUser(dialogId) != null : mc.getChat(-dialogId) != null)) {
            next.run();
            return;
        }
        Utilities.globalQueue.postRunnable(() -> {
            final MessagesStorage storage = MessagesStorage.getInstance(currentAccount);
            final TLRPC.User user = dialogId > 0 ? storage.getUserSync(dialogId) : null;
            final TLRPC.Chat chat = dialogId < 0 ? storage.getChatSync(-dialogId) : null;
            AndroidUtilities.runOnUIThread(() -> {
                if (user != null) {
                    mc.putUser(user, true);
                }
                if (chat != null) {
                    mc.putChat(chat, true);
                }
                next.run();
            });
        });
    }

    private MessagesController mc() {
        return MessagesController.getInstance(currentAccount);
    }

    private ConnectionsManager cm() {
        return ConnectionsManager.getInstance(currentAccount);
    }

    /**
     * Sends a request. After a logout nothing is sent: Telegram would keep it and send it once somebody else has logged in,
     * as if it were theirs. Nor do answers come through that were still on their way: the screens waiting for them are gone.
     */
    private void send(TLObject request, RequestDelegate done) {
        if (!closed) {
            cm().sendRequest(request, (res, err) -> {
                if (!closed) {
                    done.run(res, err);
                }
            });
        }
    }

    /** The same, with the answer on the UI thread. */
    private <T extends TLObject> void sendTyped(TLMethod<T> request, Utilities.Callback2<T, TLRPC.TL_error> done) {
        if (!closed) {
            cm().sendRequestTyped(request, AndroidUtilities::runOnUIThread, (res, err) -> {
                if (!closed) {
                    done.run(res, err);
                }
            });
        }
    }

    private long me() {
        return UserConfig.getInstance(currentAccount).getClientUserId();
    }

    private Runtime runtime(long chatId) {
        Runtime rt = runtimes.get(chatId);
        if (rt == null) {
            runtimes.put(chatId, rt = new Runtime());
        }
        return rt;
    }

    // ------------------------------------------------------------------ clock

    /** How many times Telegram's clock is asked for one measurement; the quickest answer counts. */
    private static final int CLOCK_SAMPLES = 5;
    /** An answer that took longer than this says too little about the time. */
    private static final long CLOCK_MAX_ROUND_TRIP_MS = 3000;
    /** A phone's own timer strays a few hundredths of a second in this time. */
    private static final long CLOCK_VALID_MS = 10 * 60 * 1000L;
    private static final long CLOCK_RETRY_MS = 30 * 1000L;

    /** Telegram's time minus this phone's uptime, in ms; null until it is measured. */
    private Long clockOffset;
    private long clockMeasuredAt;
    private long clockAskedAt;
    private boolean measuringClock;

    /**
     * The time members' phones agree on, in ms: Telegram's own, measured to about a tenth of a second. Until that is done,
     * the phone's clock has to do; it can be seconds off when the phone's time was set by hand or strayed.
     */
    public long now() {
        if (clockOffset != null) {
            return SystemClock.elapsedRealtime() + clockOffset;
        }
        final int diff = cm().getTimeDifference();
        return System.currentTimeMillis() + (Math.abs(diff) > 2 ? diff * 1000L : 0);
    }

    /** Measures Telegram's clock, unless that was done lately. */
    private void measureClock() {
        final long t = SystemClock.elapsedRealtime();
        if (measuringClock || clockOffset != null && t - clockMeasuredAt < CLOCK_VALID_MS || clockAskedAt != 0 && t - clockAskedAt < CLOCK_RETRY_MS) {
            return;
        }
        measuringClock = true;
        clockAskedAt = t;
        sampleClock(new ArrayList<>(), CLOCK_SAMPLES);
    }

    /** Every answer of Telegram's servers carries their time, to the millisecond. */
    private void sampleClock(ArrayList<MusicSync.Sample> samples, int left) {
        if (closed) {
            return;
        }
        final long sent = SystemClock.elapsedRealtime();
        cm().sendRequest(new TLRPC.TL_help_getNearestDc(), (response, error, serverTime) -> {
            final long received = SystemClock.elapsedRealtime();
            AndroidUtilities.runOnUIThread(() -> {
                if (serverTime > 0 && received - sent <= CLOCK_MAX_ROUND_TRIP_MS) {
                    samples.add(new MusicSync.Sample(sent, serverTime, received));
                }
                if (left > 1 && serverTime > 0) {
                    sampleClock(samples, left - 1);
                } else {
                    onClockMeasured(MusicSync.estimateClockOffset(samples));
                }
            });
        }, ConnectionsManager.RequestFlagFailOnServerErrors, ConnectionsManager.ConnectionTypeGeneric, ConnectionsManager.DEFAULT_DATACENTER_ID);
    }

    private void onClockMeasured(MusicSync.Offset measured) {
        measuringClock = false;
        if (measured.rtt == Double.POSITIVE_INFINITY) {
            return;
        }
        final long before = now();
        clockOffset = Math.round(measured.offset);
        clockMeasuredAt = SystemClock.elapsedRealtime();
        final long shift = now() - before;
        final MusicLibrary.Playlist p = sessionPlaylist();
        final Session s = activeSession(p);
        if (Math.abs(shift) > 200 && s != null && s.hostId == me()) {
            // What this phone told the others about its song was by the old clock.
            publish(p, new MusicSync.Clock(s.clock.key, s.clock.position, s.clock.playing, s.clock.at + shift));
        }
    }

    public TLRPC.Chat getChat(MusicLibrary.Playlist p) {
        return p == null || p.chatId == 0 ? null : mc().getChat(p.chatId);
    }

    private TLRPC.InputPeer peer(long chatId) {
        return mc().getInputPeer(-chatId);
    }

    private void notifySession(MusicLibrary.Playlist p) {
        for (Listener l : new ArrayList<>(listeners)) {
            l.onSessionChanged(p);
        }
    }

    // ------------------------------------------------------------------ sharing

    public static String groupTitle(MusicLibrary.Playlist p) {
        return (TextUtils.isEmpty(p.emoji) ? "🎵" : p.emoji) + " " + p.title;
    }

    /**
     * Shares a playlist from this phone: makes a group for it and pins the card there. The songs follow, in order, and
     * stay in the list while they are posted. Members are added next, with Telegram's own add-members screen.
     */
    public void share(MusicLibrary.Playlist p, Utilities.Callback<String> done) {
        final TLRPC.TL_channels_createChannel req = new TLRPC.TL_channels_createChannel();
        req.megagroup = true;
        req.title = groupTitle(p);
        req.about = getString(R.string.MusicTabGroupAbout);
        send(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            TLRPC.Chat chat = null;
            if (res instanceof TLRPC.Updates) {
                final TLRPC.Updates updates = (TLRPC.Updates) res;
                mc().putChats(updates.chats, false);
                mc().processUpdates(updates, false);
                for (TLRPC.Chat c : updates.chats) {
                    if (ChatObject.isMegagroup(c)) {
                        chat = c;
                        break;
                    }
                }
            }
            if (chat == null) {
                done.run(err != null ? err.text : "UNKNOWN");
                return;
            }
            library.makeShared(p, chat.id);
            allowMembersToInvite(chat);
            sendCard(p, sent -> {
                // Without a card (no connection just then) it is sent again when the group is read next.
                sendPhoto(p);
                postWaiting(p);
                done.run(null);
            });
        }));
    }

    /** Makes one of the user's groups the playlist's home: the songs are posted there and the group becomes the list. */
    public void shareToGroup(MusicLibrary.Playlist p, long chatId, Utilities.Callback<String> done) {
        final TLRPC.Chat chat = mc().getChat(chatId);
        if (chat != null && !(ChatObject.canSendMusic(chat) && ChatObject.canSendPlain(chat))) {
            done.run("CHAT_SEND_FORBIDDEN");
            return;
        }
        library.makeShared(p, chatId);
        sendCard(p, sent -> {
            if (sent) {
                sendPhoto(p);
                postWaiting(p);
                done.run(null);
            } else {
                library.unshare(p);
                done.run("UNKNOWN");
            }
        });
    }

    /** Posts the playlist's songs its group does not have yet, once it is known which those are. */
    void postWaiting(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return;
        }
        final Runtime rt = runtime(p.chatId);
        if (rt.sendingCard) {
            return;
        }
        if (rt.songsLoaded) {
            posting.start(p);
        } else {
            refresh(p, true);
        }
    }

    /** Tries again to post the songs the group did not take. */
    public void postAgain(MusicLibrary.Playlist p) {
        if (p != null && p.isShared()) {
            posting.retry(p);
        }
    }

    /** Adds the chosen people to the playlist's group, with the app's usual errors and invite-link fallback. */
    public void invite(MusicLibrary.Playlist p, List<TLRPC.User> users, BaseFragment fragment, Runnable onAdded) {
        if (p == null || !p.isShared() || users == null) {
            return;
        }
        for (TLRPC.User user : users) {
            if (user == null) {
                continue;
            }
            mc().addUserToChat(p.chatId, user, 0, null, fragment, () -> {
                library.addMemberIds(p, java.util.Collections.singletonList(user.id));
                if (onAdded != null) {
                    onAdded.run();
                }
                AndroidUtilities.runOnUIThread(() -> loadMembers(p, null), 1500);
            });
        }
    }

    /**
     * Groups made through the API do not let members add people; a playlist's group works like any group, where they can
     * unless the owner turns it off. Changes only that one right.
     */
    private void allowMembersToInvite(TLRPC.Chat chat) {
        if (chat == null || !chat.creator || chat.default_banned_rights == null || !chat.default_banned_rights.invite_users) {
            return;
        }
        final TLRPC.TL_chatBannedRights rights = copyRights(chat.default_banned_rights);
        if (rights != null) {
            rights.invite_users = false;
            mc().setDefaultBannedRole(chat.id, rights, ChatObject.isChannel(chat), null);
        }
    }

    /** For a group the Music tab made for this user before members could add people: once, not after the owner changes it. */
    private void maybeAllowInvites(MusicLibrary.Playlist p) {
        final TLRPC.Chat chat = getChat(p);
        final Runtime rt = runtime(p.chatId);
        if (chat == null || !chat.creator || rt.card == null || rt.card.fromId != me()) {
            return;
        }
        final SharedPreferences prefs = MessagesController.getMainSettings(currentAccount);
        final String key = KEY_INVITES + p.chatId;
        if (!prefs.getBoolean(key, false)) {
            prefs.edit().putBoolean(key, true).apply();
            allowMembersToInvite(chat);
        }
    }

    private static TLRPC.TL_chatBannedRights copyRights(TLRPC.TL_chatBannedRights rights) {
        try {
            final org.telegram.tgnet.SerializedData out = new org.telegram.tgnet.SerializedData(rights.getObjectSize());
            rights.serializeToStream(out);
            final org.telegram.tgnet.SerializedData in = new org.telegram.tgnet.SerializedData(out.toByteArray());
            final TLRPC.TL_chatBannedRights copy = TLRPC.TL_chatBannedRights.TLdeserialize(in, in.readInt32(false), false);
            out.cleanup();
            in.cleanup();
            return copy;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    void notifyError(MusicLibrary.Playlist p, String text) {
        for (Listener l : new ArrayList<>(listeners)) {
            l.onCloudError(p, text);
        }
    }

    private void sendCard(MusicLibrary.Playlist p, Utilities.Callback<Boolean> next) {
        final Runtime rt = runtime(p.chatId);
        rt.sendingCard = true;
        final String title = groupTitle(p);
        sendControl(p.chatId, cardText(title), 0, title.length(), cardQuery(p), bold(title.length()), true, message -> {
            rt.sendingCard = false;
            if (message != null) {
                p.cardPending = false;
                library.saveSoon();
                final TLRPC.Chat chat = mc().getChat(p.chatId);
                if (chat != null && ChatObject.canPinMessages(chat)) {
                    mc().pinMessage(chat, null, message.id, false, false, false);
                }
            }
            next.run(message != null);
        });
    }

    private static String cardText(String title) {
        return title + "\n" + getString(R.string.MusicTabCardText) + " " + HASHTAG;
    }

    private static String cardQuery(MusicLibrary.Playlist p) {
        return "v=1&a=card&c=" + p.chatId + "&e=" + enc(p.emoji) + "&h=" + p.hue1 + "." + p.hue2;
    }

    private static TLRPC.MessageEntity bold(int length) {
        final TLRPC.TL_messageEntityBold bold = new TLRPC.TL_messageEntityBold();
        bold.offset = 0;
        bold.length = length;
        return bold;
    }

    /**
     * Adds songs to a shared playlist: they are in its list at once and are posted to its group. Returns how many are
     * new to it.
     */
    public int addSongs(MusicLibrary.Playlist p, List<MusicLibrary.Track> tracks) {
        final TLRPC.Chat chat = getChat(p);
        if (chat != null && !ChatObject.canSendMusic(chat)) {
            notifyError(p, getString(R.string.MusicTabCantAddSongs));
            return 0;
        }
        final int added = library.append(p, tracks, me());
        if (added > 0) {
            postWaiting(p);
        }
        return added;
    }

    public boolean canRemove(MusicLibrary.Playlist p, MusicLibrary.Item item) {
        if (p == null || item == null) {
            return false;
        }
        if (!p.isShared()) {
            return true;
        }
        final TLRPC.Chat chat = getChat(p);
        return library.isMe(item.addedBy) || chat != null && (chat.creator || ChatObject.canUserDoAdminAction(chat, ChatObject.ACTION_DELETE_MESSAGES));
    }

    /** Removes a song from a shared playlist: its message is deleted from the group for everyone. */
    public void removeSong(MusicLibrary.Playlist p, MusicLibrary.Item item) {
        if (p == null || item == null) {
            return;
        }
        if (!item.isPosted()) {
            posting.onRemoved(p, item);
            return;
        }
        final ArrayList<Integer> ids = new ArrayList<>();
        ids.add(item.messageId);
        mc().deleteMessages(ids, null, null, -p.chatId, 0, true, 0);
    }

    // ------------------------------------------------------------------ name and picture

    /** Whether this user may change a playlist's name and picture. A shared one's are its group's, with the group's rules. */
    public boolean canEdit(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return p != null;
        }
        final TLRPC.Chat chat = getChat(p);
        return chat != null && ChatObject.canChangeChatInfo(chat);
    }

    /** Whether this user may change a playlist's colours. A shared one's are on its card, which only its author can edit. */
    public boolean canColor(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return p != null;
        }
        final Control card = runtime(p.chatId).card;
        return card != null && card.messageId != 0 && card.fromId == me();
    }

    /** Gives a playlist a new name, emoji and colours. For a shared one the group is renamed. */
    public void edit(MusicLibrary.Playlist p, String title, String emoji, int hue1, int hue2) {
        if (!canEdit(p) || TextUtils.isEmpty(title)) {
            return;
        }
        if (!p.isShared()) {
            library.editPlaylist(p, title, emoji, hue1, hue2);
            return;
        }
        final TLRPC.Chat chat = getChat(p);
        final boolean ownCard = canColor(p);
        final String name = groupName(chat.title, title.trim(), emoji, !ownCard && !emoji.equals(p.emoji));
        if (!name.equals(chat.title)) {
            mc().changeChatTitle(p.chatId, name);
        }
        if (ownCard) {
            library.applyCard(p, name, emoji, hue1, hue2);
            final String shown = emoji + " " + title.trim();
            editControl(p.chatId, runtime(p.chatId).card.messageId, cardText(shown), 0, shown.length(), cardQuery(p), bold(shown.length()), null);
        }
    }

    /**
     * The group's name for a playlist's name and emoji. The emoji is part of it in the groups the Music tab makes; a group
     * the user picked may have none in its name, and gets none unless there is no other place for it.
     */
    static String groupName(String before, String title, String emoji, boolean needsEmoji) {
        return needsEmoji || MusicLibrary.splitTitle(before)[0] != null ? emoji + " " + title : title;
    }

    /**
     * The picture a playlist had on this phone becomes its group's photo, which is its picture for everyone from then on.
     * A group that has a photo keeps it. Without a connection this is tried again when the group is read next.
     */
    private void sendPhoto(MusicLibrary.Playlist p) {
        final Runtime rt = runtime(p.chatId);
        final TLRPC.Chat chat = getChat(p);
        if (!p.photoPending || rt.sendingPhoto || chat == null) {
            return;
        }
        if (ChatObject.hasPhoto(chat) || !ChatObject.canChangeChatInfo(chat)) {
            library.dropPhoto(p);
            return;
        }
        rt.sendingPhoto = true;
        final File photo = library.photoFile(p);
        // Telegram uploads nothing from the app's own folder: it goes out from the cache.
        final File copy = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), photo.getName());
        Utilities.globalQueue.postRunnable(() -> {
            final boolean copied = AndroidUtilities.copyFileSafe(photo, copy);
            AndroidUtilities.runOnUIThread(() -> {
                if (!copied) {
                    rt.sendingPhoto = false;
                    return;
                }
                FileLoader.getInstance(currentAccount).uploadFile(copy.getPath(), uploaded -> {
                    // The picture can be taken away, or another one set, while it is on its way.
                    if (uploaded == null || !p.photoPending) {
                        rt.sendingPhoto = false;
                        copy.delete();
                    } else {
                        sendPhoto(p, chat, uploaded, copy);
                    }
                });
            });
        });
    }

    private void sendPhoto(MusicLibrary.Playlist p, TLRPC.Chat chat, TLRPC.InputFile uploaded, File copy) {
        final Runtime rt = runtime(chat.id);
        final TLRPC.TL_inputChatUploadedPhoto photo = new TLRPC.TL_inputChatUploadedPhoto();
        photo.flags |= 1;
        photo.file = uploaded;
        final TLObject request;
        if (ChatObject.isChannel(chat)) {
            final TLRPC.TL_channels_editPhoto req = new TLRPC.TL_channels_editPhoto();
            req.channel = mc().getInputChannel(chat.id);
            req.photo = photo;
            request = req;
        } else {
            final TLRPC.TL_messages_editChatPhoto req = new TLRPC.TL_messages_editChatPhoto();
            req.chat_id = chat.id;
            req.photo = photo;
            request = req;
        }
        send(request, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (res instanceof TLRPC.Updates) {
                final TLRPC.Updates updates = (TLRPC.Updates) res;
                mc().putChats(updates.chats, false);
                mc().processUpdates(updates, false);
                final TLRPC.ChatPhoto now = ChatObject.getPhoto(mc().getChat(chat.id));
                if (now != null && now.photo_big != null) {
                    // It is this very picture, so it need not be loaded.
                    copy.renameTo(FileLoader.getInstance(currentAccount).getPathToAttach(now.photo_big, true));
                }
            } else {
                copy.delete();
                if (err != null) {
                    FileLog.e("music: group photo failed " + err.text);
                }
            }
            rt.sendingPhoto = false;
            if (p.photoPending && (res instanceof TLRPC.Updates || err != null && isRefusal(err.code))) {
                library.dropPhoto(p);
            }
        }));
    }

    /** Takes a shared playlist's picture away. It is the group's photo, so it goes for everyone. */
    public void removePhoto(MusicLibrary.Playlist p) {
        if (!p.isShared() || !canEdit(p)) {
            return;
        }
        if (p.photoPending) {
            library.dropPhoto(p);
        }
        if (ChatObject.hasPhoto(getChat(p))) {
            mc().changeChatAvatar(p.chatId, null, null, null, null, 0, null, null, null, null);
        }
    }

    /** Whether asking again would bring the same answer; not so for a wait or trouble on Telegram's side. */
    static boolean isRefusal(int errorCode) {
        return errorCode >= 400 && errorCode < 420;
    }

    /** Tells the screens when a group got another photo, in the Music tab or in its chat: it is its playlist's picture. */
    private void checkPhotos() {
        for (MusicLibrary.Playlist p : library.getPlaylists()) {
            final TLRPC.Chat chat = getChat(p);
            if (chat == null) {
                continue;
            }
            final Runtime rt = runtime(chat.id);
            final long photoId = ChatObject.hasPhoto(chat) ? chat.photo.photo_id : 0;
            if (photoId != 0 && p.photoPending && !rt.sendingPhoto) {
                // The group got one before the playlist's own was sent.
                library.dropPhoto(p);
            }
            if (rt.photoId != photoId) {
                rt.photoId = photoId;
                notifySession(p);
            }
        }
    }

    // ------------------------------------------------------------------ order

    private final HashSet<String> pendingOrder = new HashSet<>();
    private final Runnable saveOrderRunnable = this::saveOrders;

    /** Saves the playlist's order for the others a moment after the last move, so a drag sends one edit. */
    public void saveOrderLater(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return;
        }
        pendingOrder.add(p.id);
        AndroidUtilities.cancelRunOnUIThread(saveOrderRunnable);
        AndroidUtilities.runOnUIThread(saveOrderRunnable, 1500);
    }

    private void saveOrders() {
        for (String id : pendingOrder) {
            final MusicLibrary.Playlist p = library.getPlaylist(id);
            if (p == null || !p.isShared()) {
                continue;
            }
            final ArrayList<Integer> ids = new ArrayList<>();
            for (MusicLibrary.Item item : p.sortedItems()) {
                if (item.messageId != 0) {
                    ids.add(item.messageId);
                }
            }
            final String text = "↕️ " + getString(R.string.MusicTabOrderText) + " " + HASHTAG;
            final String query = "v=1&a=order&c=" + p.chatId + "&t=" + p.orderT + "&o=" + encodeIds(ids) + "&b=" + APP_BUILD;
            upsertControl(p.chatId, p.myOrderMsgId, text, 0, 2, query, null, true, message -> {
                if (message != null && message.id != p.myOrderMsgId) {
                    p.myOrderMsgId = message.id;
                    library.saveSoon();
                }
            });
        }
        pendingOrder.clear();
    }

    // ------------------------------------------------------------------ Listening Together

    /** Listening together in this playlist right now. */
    public boolean inSession(MusicLibrary.Playlist p) {
        return p != null && p.isShared() && sessionChatId == p.chatId;
    }

    /** The playlist this phone listens together in, if any. */
    public MusicLibrary.Playlist sessionPlaylist() {
        return sessionChatId == 0 ? null : library.playlistForChat(sessionChatId);
    }

    /** In the session and the last one to control it: this phone's player is the session's clock. */
    public boolean isHosting(MusicLibrary.Playlist p) {
        if (!inSession(p)) {
            return false;
        }
        final Session s = activeSession(p);
        return s == null || s.hostId == me();
    }

    /** In the session, following what someone else last played. */
    public boolean isFollowing(MusicLibrary.Playlist p) {
        if (!inSession(p)) {
            return false;
        }
        final Session s = activeSession(p);
        return s != null && s.hostId != me();
    }

    /** Whether the playlist's group has not been read yet: its session, if any, is not known. */
    public boolean isLoading(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return false;
        }
        final Runtime rt = runtimes.get(p.chatId);
        return rt == null || rt.refreshing || rt.lastRefresh == 0;
    }

    private boolean isFresh(MusicLibrary.Playlist p, Control c, int nowSec) {
        return c.fromId == me() ? sessionChatId == p.chatId : nowSec - c.lastActive() <= STALE_SECONDS;
    }

    /**
     * What a session plays: the newest clock anyone set, even if its author's phone has gone quiet since (it projects
     * forward the same way on every phone). Staleness only decides who is still listening. Were stale clocks dropped
     * here, each phone would fall back to a different older one, its own always included, and two phones could both
     * play on as if in control, at different points of the same song.
     */
    static Control newestState(Collection<Control> lives, int nowSec, long me, boolean joined) {
        Control state = null;
        for (Control c : lives) {
            if (c.song == 0 || c.fromId == me && !joined || nowSec - c.lastActive() > STATE_SECONDS) {
                continue;
            }
            if (state == null || c.t > state.t) {
                state = c;
            }
        }
        return state;
    }

    /**
     * The playlist's session, or null when nobody listens together. Anyone in it can play, pause, seek or skip: the
     * newest control message (by the clock it carries) says what plays, so everyone follows whoever pressed last. The
     * listeners are the members whose control messages are still on, and those who reacted to one with
     * {@link #PRESENCE}.
     */
    public Session activeSession(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return null;
        }
        final Runtime rt = runtime(p.chatId);
        final int nowSec = cm().getCurrentTime();
        final boolean joined = sessionChatId == p.chatId;
        final long me = me();
        final Control state = newestState(rt.lives.values(), nowSec, me, joined);
        final ArrayList<Long> present = new ArrayList<>();
        for (Control c : rt.lives.values()) {
            if (!isFresh(p, c, nowSec)) {
                continue;
            }
            if (!c.ended && !present.contains(c.fromId)) {
                present.add(c.fromId);
            }
            if (c.message != null && c.message.reactions != null) {
                for (TLRPC.MessagePeerReaction r : c.message.reactions.recent_reactions) {
                    if (r.reaction instanceof TLRPC.TL_reactionEmoji && PRESENCE.equals(((TLRPC.TL_reactionEmoji) r.reaction).emoticon)) {
                        final long id = MessageObject.getPeerId(r.peer_id);
                        if (id > 0 && !present.contains(id)) {
                            present.add(id);
                        }
                    }
                }
            }
        }
        // This phone knows best whether its user is in.
        present.remove(Long.valueOf(me));
        if (joined) {
            present.add(me);
        }
        if (state == null || present.isEmpty()) {
            return null;
        }
        final Session s = new Session();
        s.hostId = state.fromId;
        s.messageId = state.messageId;
        s.clock = new MusicSync.Clock("m" + state.song, state.positionMs / 1000.0, state.playing, state.t);
        if (present.remove(Long.valueOf(state.fromId))) {
            s.listeners.add(state.fromId);
        }
        s.listeners.addAll(present);
        return s;
    }

    /** Members whose recent session message came from an older build of the app than this one. */
    public ArrayList<Long> olderAppMembers(MusicLibrary.Playlist p) {
        final ArrayList<Long> ids = new ArrayList<>();
        if (p == null || !p.isShared()) {
            return ids;
        }
        final int nowSec = cm().getCurrentTime();
        final long me = me();
        for (Control c : runtime(p.chatId).lives.values()) {
            if (c.fromId != me && c.build < APP_BUILD && isFresh(p, c, nowSec) && !ids.contains(c.fromId)) {
                ids.add(c.fromId);
            }
        }
        return ids;
    }

    /** Whether a recent session message came from a newer build of the app than this one. */
    public boolean newerAppSeen(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return false;
        }
        final int nowSec = cm().getCurrentTime();
        for (Control c : runtime(p.chatId).lives.values()) {
            if (c.build > APP_BUILD && isFresh(p, c, nowSec)) {
                return true;
            }
        }
        return false;
    }

    /** Whether somebody besides this user listens in the playlist's session. */
    public boolean hasOtherListeners(MusicLibrary.Playlist p) {
        final Session s = activeSession(p);
        if (s != null) {
            for (Long id : s.listeners) {
                if (id != me()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether anyone in the session still has a session message on (not only reactions). */
    public boolean hasLiveAuthor(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return false;
        }
        final int nowSec = cm().getCurrentTime();
        for (Control c : runtime(p.chatId).lives.values()) {
            if (!c.ended && c.song != 0 && isFresh(p, c, nowSec)) {
                return true;
            }
        }
        return false;
    }

    /** Joins the playlist's session, or starts one when nobody listens: the others see this user among the listeners. */
    public void join(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return;
        }
        if (sessionChatId != 0 && sessionChatId != p.chatId) {
            leave(library.playlistForChat(sessionChatId));
        }
        sessionChatId = p.chatId;
        p.together = true;
        lastPublished = null;
        publishFailures = 0;
        measureClock();
        keepPresence(p);
        scheduleHeartbeat();
        notifySession(p);
    }

    /**
     * Shows this user among the listeners: their own session message does that once they have controlled playback;
     * until then a {@link #PRESENCE} reaction on the message they follow does.
     */
    public void keepPresence(MusicLibrary.Playlist p) {
        if (!inSession(p)) {
            return;
        }
        final Runtime rt = runtime(p.chatId);
        final Control mine = rt.lives.get(me());
        if (mine != null && !mine.ended) {
            return;
        }
        final int nowSec = cm().getCurrentTime();
        for (Control c : rt.lives.values()) {
            if (rt.reacted.contains(c.messageId) && isFresh(p, c, nowSec)) {
                return;
            }
        }
        final Session s = activeSession(p);
        if (s != null && s.hostId != me() && s.messageId != 0 && rt.reacted.add(s.messageId)) {
            react(p.chatId, s.messageId, PRESENCE);
        }
    }

    /** This user played, paused, sought or skipped in the session: everyone follows, a moment later. */
    public void publish(MusicLibrary.Playlist p, MusicSync.Clock clock) {
        if (!inSession(p) || clock == null || clock.key == null || !clock.key.startsWith("m")) {
            return;
        }
        final Runtime rt = runtime(p.chatId);
        final Control newest = newestState(rt.lives.values(), cm().getCurrentTime(), me(), true);
        if (newest != null) {
            clock = MusicSync.newerThan(clock, newest.t, MAX_CLOCK_AHEAD_MS);
        }
        pendingClock = clock;
        // Seen here at once, so this phone's own view of the session does not wait for the server.
        final Control local = liveControl(p, clock, false);
        final Control previous = rt.lives.get(me());
        local.message = previous == null ? null : previous.message;
        rt.lives.put(me(), local);
        notifySession(p);
        AndroidUtilities.cancelRunOnUIThread(publishRunnable);
        final long wait = Math.max(Math.max(0, 1200 - (SystemClock.elapsedRealtime() - lastPublish)), waitUntil - SystemClock.elapsedRealtime());
        AndroidUtilities.runOnUIThread(publishRunnable, Math.max(250, wait));
    }

    private final Runnable publishRunnable = this::publishPending;

    private void publishPending() {
        final MusicLibrary.Playlist p = sessionPlaylist();
        if (p != null && pendingClock != null) {
            sendLive(p, pendingClock, false, 0);
        }
    }

    private final Runnable heartbeatRunnable = this::heartbeat;

    /** Keeps this user's session message from looking abandoned during a long song or a long pause. */
    private void heartbeat() {
        final MusicLibrary.Playlist p = sessionPlaylist();
        if (p == null) {
            return;
        }
        if (p.myLiveMsgId != 0 && lastPublished != null) {
            // The same state, so it does not take over from a newer control; only the message's edit time moves.
            sendLive(p, lastPublished, false, ++beats);
        }
        measureClock();
        scheduleHeartbeat();
    }

    private void scheduleHeartbeat() {
        AndroidUtilities.cancelRunOnUIThread(heartbeatRunnable);
        AndroidUtilities.runOnUIThread(heartbeatRunnable, HEARTBEAT_MS);
    }

    private Control liveControl(MusicLibrary.Playlist p, MusicSync.Clock clock, boolean ended) {
        final Control c = new Control();
        c.kind = Control.LIVE;
        c.build = APP_BUILD;
        c.chatId = p.chatId;
        c.fromId = me();
        c.messageId = p.myLiveMsgId;
        c.date = cm().getCurrentTime();
        c.t = clock.at;
        c.song = (int) parseLong(clock.key.substring(1));
        c.positionMs = (long) (clock.position * 1000);
        c.playing = clock.playing;
        c.ended = ended;
        return c;
    }

    /** Sends or edits this user's session message with a state; {@code ended} when they leave. */
    private void sendLive(MusicLibrary.Playlist p, MusicSync.Clock clock, boolean ended, int beat) {
        lastPublish = SystemClock.elapsedRealtime();
        if (!ended) {
            lastPublished = clock;
        }
        final int song = (int) parseLong(clock.key.substring(1));
        final MusicLibrary.Item item = p.findItem(clock.key);
        final MusicLibrary.Track track = item == null ? null : library.getTrack(item.trackKey);
        final String lead = "🎧 " + getString(ended ? R.string.MusicTabLiveEnded : R.string.MusicTabLiveLead);
        final String artist = track == null ? null : track.artistName();
        final String songName = track == null ? "" : (artist == null ? track.title : track.title + " — " + artist);
        final String text = ended ? lead + " " + HASHTAG : lead + ": " + songName + " " + HASHTAG;
        final String query = "v=1&a=live&c=" + p.chatId + "&t=" + clock.at + "&m=" + song + "&p=" + (long) (clock.position * 1000)
            + "&s=" + (clock.playing ? 1 : 0) + (ended ? "&x=1" : "") + (beat > 0 ? "&h=" + beat : "") + "&b=" + APP_BUILD;
        final int messageId = p.myLiveMsgId;
        // Starting a session tells the group; taking over or keeping it going stays quiet.
        final Session s = activeSession(p);
        final boolean silent = messageId != 0 || ended || s != null && s.listeners.size() > 1;
        upsertControl(p.chatId, messageId, text, 0, lead.length(), query, null, silent, message -> {
            if (ended) {
                return;
            }
            if (message == null) {
                // Telegram did not take it (too many edits at once, slow mode, no network). This phone already goes by
                // its new state, so the others must get it too: send the newest state again shortly.
                if (sessionChatId == p.chatId && publishFailures < MAX_PUBLISH_RETRIES) {
                    publishFailures++;
                    if (pendingClock == null) {
                        pendingClock = clock;
                    }
                    AndroidUtilities.cancelRunOnUIThread(publishRunnable);
                    AndroidUtilities.runOnUIThread(publishRunnable, Math.max(3000L * publishFailures, waitUntil - SystemClock.elapsedRealtime()));
                }
                return;
            }
            publishFailures = 0;
            if (message.id != p.myLiveMsgId && sessionChatId == p.chatId) {
                p.myLiveMsgId = message.id;
                library.saveSoon();
            }
        });
    }

    /** Leaves the session: the music goes on here on its own, and the others go on without this user. */
    public void leave(MusicLibrary.Playlist p) {
        if (p == null || sessionChatId != p.chatId) {
            return;
        }
        sessionChatId = 0;
        p.together = false;
        AndroidUtilities.cancelRunOnUIThread(publishRunnable);
        AndroidUtilities.cancelRunOnUIThread(heartbeatRunnable);
        final Runtime rt = runtime(p.chatId);
        for (Integer id : rt.reacted) {
            react(p.chatId, id, null);
        }
        rt.reacted.clear();
        endLiveMessage(p);
        rt.lives.remove(me());
        notifySession(p);
    }

    /**
     * Marks this user's session message as left. It keeps the last state, so if this user was the last to control
     * playback, the others go on from where it was.
     */
    private void endLiveMessage(MusicLibrary.Playlist p) {
        if (p.myLiveMsgId == 0) {
            return;
        }
        final MusicSync.Clock last = lastPublished;
        final int id = p.myLiveMsgId;
        if (last != null) {
            sendLive(p, last, true, 0);
        } else {
            final String lead = "🎧 " + getString(R.string.MusicTabLiveEnded);
            editControl(p.chatId, id, lead + " " + HASHTAG, 0, lead.length(), "v=1&a=live&c=" + p.chatId + "&t=0&x=1&b=" + APP_BUILD, null, null);
        }
        p.myLiveMsgId = 0;
        lastPublished = null;
        library.saveSoon();
    }

    // ------------------------------------------------------------------ reactions

    /** Sets this user's reaction on a message of the group (null removes it). */
    public void react(long chatId, int messageId, String emoji) {
        if (chatId == 0 || messageId == 0) {
            return;
        }
        final TLRPC.TL_messages_sendReaction req = new TLRPC.TL_messages_sendReaction();
        req.peer = peer(chatId);
        req.msg_id = messageId;
        req.flags |= 1;
        if (emoji != null) {
            final TLRPC.TL_reactionEmoji reaction = new TLRPC.TL_reactionEmoji();
            reaction.emoticon = emoji;
            req.reaction.add(reaction);
        }
        send(req, (res, err) -> {
            if (res instanceof TLRPC.Updates) {
                mc().processUpdates((TLRPC.Updates) res, false);
            } else if (err != null) {
                FileLog.e("music: reaction failed " + err.text);
            }
        });
    }

    /** Reacts to the song playing in a shared playlist: a real reaction on its message in the group. */
    public void reactToSong(MusicLibrary.Playlist p, MusicLibrary.Item item, String emoji) {
        if (p == null || !p.isShared() || item == null || item.messageId == 0) {
            return;
        }
        react(p.chatId, item.messageId, emoji);
    }

    // ------------------------------------------------------------------ control message I/O

    private String link(String query) {
        return (useFallbackLink ? LINK_FALLBACK : LINK) + query;
    }

    private TLRPC.TL_messageEntityTextUrl linkEntity(int offset, int length, String query) {
        final TLRPC.TL_messageEntityTextUrl entity = new TLRPC.TL_messageEntityTextUrl();
        entity.offset = offset;
        entity.length = length;
        entity.url = link(query);
        return entity;
    }

    private void sendControl(long chatId, String text, int linkOffset, int linkLength, String query, TLRPC.MessageEntity extra, boolean silent, Utilities.Callback<TLRPC.Message> done) {
        final TLRPC.TL_messages_sendMessage req = new TLRPC.TL_messages_sendMessage();
        req.peer = peer(chatId);
        req.message = text;
        req.random_id = Utilities.random.nextLong();
        req.no_webpage = true;
        req.silent = silent;
        req.entities.add(linkEntity(linkOffset, linkLength, query));
        if (extra != null) {
            req.entities.add(extra);
        }
        req.flags |= 8;
        final long randomId = req.random_id;
        send(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            TLRPC.Message message = null;
            if (res instanceof TLRPC.Updates) {
                final TLRPC.Updates updates = (TLRPC.Updates) res;
                message = findSent(updates, randomId);
                mc().processUpdates(updates, false);
                if (message != null && parse(message) == null && !useFallbackLink) {
                    // The server did not keep the tg:// link: use the web address from now on and send again.
                    useFallbackLink = true;
                    MessagesController.getMainSettings(currentAccount).edit().putBoolean(KEY_FALLBACK_LINK, true).apply();
                    final ArrayList<Integer> ids = new ArrayList<>();
                    ids.add(message.id);
                    mc().deleteMessages(ids, null, null, -chatId, 0, true, 0);
                    sendControl(chatId, text, linkOffset, linkLength, query, extra, silent, done);
                    return;
                }
            } else if (err != null) {
                FileLog.e("music: control message failed " + err.text);
                noteWait(err);
            }
            if (done != null) {
                done.run(message);
            }
        }));
    }

    /** Remembers how long Telegram asked to wait (a flood wait or slow mode), so the next session message waits too. */
    private void noteWait(TLRPC.TL_error err) {
        if (err == null || err.text == null) {
            return;
        }
        if (err.text.startsWith("FLOOD_WAIT") || err.text.startsWith("SLOWMODE_WAIT") || err.text.startsWith("FLOOD_PREMIUM_WAIT")) {
            waitUntil = Math.max(waitUntil, SystemClock.elapsedRealtime() + Math.min(300, waitSeconds(err.text)) * 1000L);
        }
    }

    /** The seconds in an error like {@code SLOWMODE_WAIT_30}; at least one. */
    static long waitSeconds(String error) {
        return Math.max(1, Math.min(24 * 60 * 60, parseLong(error.substring(error.lastIndexOf('_') + 1))));
    }

    private void editControl(long chatId, int messageId, String text, int linkOffset, int linkLength, String query, TLRPC.MessageEntity extra, Utilities.Callback<TLRPC.TL_error> done) {
        final TLRPC.TL_messages_editMessage req = new TLRPC.TL_messages_editMessage();
        req.peer = peer(chatId);
        req.id = messageId;
        req.message = text;
        req.no_webpage = true;
        req.entities.add(linkEntity(linkOffset, linkLength, query));
        if (extra != null) {
            req.entities.add(extra);
        }
        req.flags |= 2048 | 8;
        send(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (res instanceof TLRPC.Updates) {
                mc().processUpdates((TLRPC.Updates) res, false);
            } else if (err != null && !"MESSAGE_NOT_MODIFIED".equals(err.text)) {
                FileLog.e("music: edit failed " + err.text);
                noteWait(err);
            }
            if (done != null) {
                done.run(res instanceof TLRPC.Updates || err != null && "MESSAGE_NOT_MODIFIED".equals(err.text) ? null : err);
            }
        }));
    }

    /** Edits this user's control message, or sends a new one when there is none or it can no longer be edited. */
    private void upsertControl(long chatId, int messageId, String text, int linkOffset, int linkLength, String query, TLRPC.MessageEntity extra, boolean silent, Utilities.Callback<TLRPC.Message> done) {
        if (messageId == 0) {
            sendControl(chatId, text, linkOffset, linkLength, query, extra, silent, done);
            return;
        }
        editControl(chatId, messageId, text, linkOffset, linkLength, query, extra, err -> {
            if (err == null) {
                if (done != null) {
                    final TLRPC.Message message = new TLRPC.TL_message();
                    message.id = messageId;
                    done.run(message);
                }
            } else if (err.text != null && err.text.startsWith("FLOOD_WAIT")) {
                if (done != null) {
                    done.run(null);
                }
            } else {
                sendControl(chatId, text, linkOffset, linkLength, query, extra, silent, done);
            }
        });
    }

    private static TLRPC.Message findSent(TLRPC.Updates updates, long randomId) {
        int id = 0;
        for (TLRPC.Update update : updates.updates) {
            if (update instanceof TL_update.TL_updateMessageID && ((TL_update.TL_updateMessageID) update).random_id == randomId) {
                id = ((TL_update.TL_updateMessageID) update).id;
            }
        }
        for (TLRPC.Update update : updates.updates) {
            TLRPC.Message message = null;
            if (update instanceof TL_update.TL_updateNewChannelMessage) {
                message = ((TL_update.TL_updateNewChannelMessage) update).message;
            } else if (update instanceof TL_update.TL_updateNewMessage) {
                message = ((TL_update.TL_updateNewMessage) update).message;
            }
            if (message != null && (id == 0 || message.id == id)) {
                return message;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ loading

    /** Reloads a shared playlist's songs, order, session and members from its group, at most every so often. */
    public void refresh(MusicLibrary.Playlist p, boolean force) {
        if (p == null || !p.isShared()) {
            return;
        }
        start();
        final Runtime rt = runtime(p.chatId);
        final long t = SystemClock.elapsedRealtime();
        if (rt.refreshing) {
            rt.refreshAgain |= force;
            return;
        }
        if (!force && rt.lastRefresh != 0 && t - rt.lastRefresh < REFRESH_MS) {
            return;
        }
        rt.refreshing = true;
        rt.lastRefresh = t;
        withPeer(-p.chatId, () -> {
            final TLRPC.Chat chat = getChat(p);
            if (chat != null) {
                library.applyChatTitle(p, chat.title);
            }
            loadSongs(p, 0, new ArrayList<>(), () -> loadControls(p, () -> loadMembers(p, () -> {
                rt.refreshing = false;
                // Screens waiting for the group to be read (to join its session) go on now.
                notifySession(p);
                if (rt.refreshAgain) {
                    rt.refreshAgain = false;
                    refresh(p, true);
                }
            })));
        });
    }

    /** Refreshes every shared playlist and looks for ones shared with this user since. */
    public void refreshAll() {
        start();
        for (MusicLibrary.Playlist p : library.getPlaylists()) {
            if (p.isShared()) {
                refresh(p, false);
            }
        }
        discover(false);
    }

    private void loadSongs(MusicLibrary.Playlist p, int offsetId, ArrayList<MessageObject> acc, Runnable next) {
        // Without the chat the request has a wrong address, and its failure says nothing about the group.
        final boolean known = getChat(p) != null;
        final TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = peer(p.chatId);
        req.q = "";
        req.filter = new TLRPC.TL_inputMessagesFilterMusic();
        req.limit = 100;
        req.offset_id = offsetId;
        sendTyped(req, (res, err) -> {
            if (res == null) {
                if (known && err != null && ("CHANNEL_PRIVATE".equals(err.text) || "CHAT_ID_INVALID".equals(err.text) || "CHANNEL_INVALID".equals(err.text))) {
                    // The user left the group or was removed: the playlist is not theirs any more.
                    library.dismissShared(p);
                }
                next.run();
                return;
            }
            mc().putUsers(res.users, false);
            mc().putChats(res.chats, false);
            int last = 0;
            for (TLRPC.Message message : res.messages) {
                last = message.id;
                final MessageObject mo = new MessageObject(currentAccount, message, false, true);
                if (mo.isMusic()) {
                    acc.add(mo);
                }
            }
            if (!res.messages.isEmpty() && res.messages.size() >= req.limit && acc.size() < MAX_SONGS && last != 0) {
                loadSongs(p, last, acc, next);
                return;
            }
            library.setSharedSongs(p, acc);
            final Runtime rt = runtime(p.chatId);
            rt.songsLoaded = true;
            posting.checkUploads(p);
            if (!rt.sendingCard) {
                posting.start(p);
            }
            next.run();
        });
    }

    private void loadControls(MusicLibrary.Playlist p, Runnable next) {
        final TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = peer(p.chatId);
        req.q = HASHTAG;
        req.filter = new TLRPC.TL_inputMessagesFilterEmpty();
        req.limit = 100;
        sendTyped(req, (res, err) -> {
            if (res != null) {
                mc().putUsers(res.users, false);
                mc().putChats(res.chats, false);
                // Newest first: apply oldest first, so the newest wins where it matters.
                for (int i = res.messages.size() - 1; i >= 0; i--) {
                    final Control c = parse(res.messages.get(i));
                    if (c != null) {
                        apply(p, c, false);
                    }
                }
                maybeAllowInvites(p);
                sendPhoto(p);
                notifySession(p);
                final Runtime rt = runtime(p.chatId);
                if (p.cardPending && rt.card == null && !rt.sendingCard) {
                    // Sharing was cut short before the group got its card: without one the others do not see a playlist.
                    sendCard(p, sent -> postWaiting(p));
                }
            }
            next.run();
        });
    }

    private void loadMembers(MusicLibrary.Playlist p, Runnable next) {
        final TLRPC.Chat chat = getChat(p);
        if (chat == null) {
            if (next != null) {
                next.run();
            }
            return;
        }
        if (ChatObject.isChannel(chat)) {
            final TLRPC.TL_channels_getParticipants req = new TLRPC.TL_channels_getParticipants();
            req.channel = mc().getInputChannel(p.chatId);
            req.filter = new TLRPC.TL_channelParticipantsRecent();
            req.offset = 0;
            req.limit = 200;
            send(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
                if (res instanceof TLRPC.TL_channels_channelParticipants) {
                    final TLRPC.TL_channels_channelParticipants r = (TLRPC.TL_channels_channelParticipants) res;
                    mc().putUsers(r.users, false);
                    mc().putChats(r.chats, false);
                    final ArrayList<Long> ids = new ArrayList<>();
                    for (TLRPC.ChannelParticipant participant : r.participants) {
                        final long id = MessageObject.getPeerId(participant.peer);
                        if (id > 0) {
                            final TLRPC.User user = mc().getUser(id);
                            if (user == null || !user.bot) {
                                ids.add(id);
                            }
                        }
                    }
                    library.setMembers(p, ids);
                }
                if (next != null) {
                    next.run();
                }
            }));
        } else {
            final TLRPC.TL_messages_getFullChat req = new TLRPC.TL_messages_getFullChat();
            req.chat_id = p.chatId;
            send(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
                if (res instanceof TLRPC.TL_messages_chatFull) {
                    final TLRPC.TL_messages_chatFull r = (TLRPC.TL_messages_chatFull) res;
                    mc().putUsers(r.users, false);
                    mc().putChats(r.chats, false);
                    final ArrayList<Long> ids = new ArrayList<>();
                    if (r.full_chat != null && r.full_chat.participants != null) {
                        for (TLRPC.ChatParticipant participant : r.full_chat.participants.participants) {
                            final TLRPC.User user = mc().getUser(participant.user_id);
                            if (user == null || !user.bot) {
                                ids.add(participant.user_id);
                            }
                        }
                    }
                    library.setMembers(p, ids);
                }
                if (next != null) {
                    next.run();
                }
            }));
        }
    }

    /** Finds playlists shared with this user: the cards in their groups, through Telegram's search. */
    public void discover(boolean force) {
        final long t = SystemClock.elapsedRealtime();
        if (!force && lastDiscover != 0 && t - lastDiscover < DISCOVER_MS) {
            return;
        }
        lastDiscover = t;
        final TLRPC.TL_messages_searchGlobal req = new TLRPC.TL_messages_searchGlobal();
        req.q = HASHTAG;
        req.groups_only = true;
        req.filter = new TLRPC.TL_inputMessagesFilterEmpty();
        req.offset_peer = new TLRPC.TL_inputPeerEmpty();
        req.limit = 100;
        send(req, (response, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (!(response instanceof TLRPC.messages_Messages)) {
                return;
            }
            final TLRPC.messages_Messages res = (TLRPC.messages_Messages) response;
            mc().putUsers(res.users, false);
            mc().putChats(res.chats, false);
            for (TLRPC.Message message : res.messages) {
                final Control c = parse(message);
                if (c != null && c.kind == Control.CARD && c.chatId != 0) {
                    adopt(c.chatId, c);
                }
            }
        }));
    }

    /** Looks for a card in one group, after this user was added to it. */
    private void checkChat(long chatId) {
        if (!checkingChats.add(chatId)) {
            return;
        }
        final TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = peer(chatId);
        req.q = HASHTAG;
        req.filter = new TLRPC.TL_inputMessagesFilterEmpty();
        req.limit = 20;
        sendTyped(req, (res, err) -> {
            checkingChats.remove(chatId);
            if (res == null) {
                return;
            }
            mc().putUsers(res.users, false);
            mc().putChats(res.chats, false);
            for (TLRPC.Message message : res.messages) {
                final Control c = parse(message);
                if (c != null && c.kind == Control.CARD) {
                    adopt(chatId, c);
                    return;
                }
            }
        });
    }

    /** Adds a shared playlist found in a group, unless the user removed it from Music. */
    private void adopt(long chatId, Control card) {
        if (library.playlistForChat(chatId) != null || library.isDismissed(chatId)) {
            return;
        }
        final TLRPC.Chat chat = mc().getChat(chatId);
        if (chat == null || ChatObject.isNotInChat(chat)) {
            return;
        }
        final MusicLibrary.Playlist p = library.adoptShared(chatId, chat.title, card.emoji, card.hue1, card.hue2);
        if (p != null) {
            runtime(chatId).card = card;
            refresh(p, true);
        }
    }

    /** Opens what a tg://music link points at: its playlist, adopting it if needed. Null if it is not a playlist. */
    public MusicLibrary.Playlist playlistForLink(String url) {
        if (url == null) {
            return null;
        }
        final String query = url.startsWith(LINK) ? url.substring(LINK.length()) : url.startsWith(LINK_FALLBACK) ? url.substring(LINK_FALLBACK.length()) : null;
        if (query == null) {
            return null;
        }
        long chatId = 0;
        for (String part : query.split("&")) {
            if (part.startsWith("c=")) {
                chatId = parseLong(part.substring(2));
            }
        }
        if (chatId == 0) {
            return null;
        }
        MusicLibrary.Playlist p = library.playlistForChat(chatId);
        if (p == null) {
            final TLRPC.Chat chat = mc().getChat(chatId);
            if (chat == null) {
                return null;
            }
            library.undismiss(chatId);
            final Control c = parseQuery(query);
            p = library.adoptShared(chatId, chat.title, c != null ? c.emoji : null, c != null ? c.hue1 : -1, c != null ? c.hue2 : -1);
        }
        refresh(p, true);
        return p;
    }

    // ------------------------------------------------------------------ updates

    private void apply(MusicLibrary.Playlist p, Control c, boolean live) {
        final Runtime rt = runtime(p.chatId);
        switch (c.kind) {
            case Control.CARD:
                p.cardPending = false;
                if (rt.card == null || c.messageId >= rt.card.messageId) {
                    rt.card = c;
                    final TLRPC.Chat chat = getChat(p);
                    library.applyCard(p, chat == null ? groupTitle(p) : chat.title, c.emoji, c.hue1, c.hue2);
                }
                break;
            case Control.ORDER:
                if (c.fromId == me() && c.messageId > p.myOrderMsgId) {
                    p.myOrderMsgId = c.messageId;
                }
                if (c.order != null) {
                    library.applyOrder(p, c.order, c.t, c.fromId);
                }
                break;
            case Control.LIVE: {
                if (c.fromId == me() && sessionChatId != p.chatId) {
                    if (!c.ended && c.messageId != 0 && c.messageId == p.myLiveMsgId) {
                        // Left over from before a restart.
                        endLiveMessage(p);
                    }
                    rt.lives.remove(me());
                    break;
                }
                final Control old = rt.lives.get(c.fromId);
                if (old == null || c.t > old.t || c.messageId > old.messageId || c.t == old.t && c.messageId == old.messageId) {
                    if (old != null && old.message != null && c.messageId == old.messageId && c.message != null && c.message.reactions == null) {
                        // An edit can come without the reactions seen before.
                        c.message.reactions = old.message.reactions;
                    }
                    rt.lives.put(c.fromId, c);
                }
                if (live) {
                    notifySession(p);
                }
                break;
            }
        }
    }

    @SuppressWarnings("unchecked")
    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (account != currentAccount) {
            return;
        }
        if (id == NotificationCenter.didReceiveNewMessages) {
            final long dialogId = (Long) args[0];
            final boolean scheduled = args.length > 2 && args[2] instanceof Boolean && (Boolean) args[2];
            if (dialogId < 0 && !scheduled) {
                onNewMessages(-dialogId, (ArrayList<MessageObject>) args[1]);
            }
        } else if (id == NotificationCenter.replaceMessagesObjects) {
            final long dialogId = (Long) args[0];
            if (dialogId < 0) {
                onEdited(-dialogId, (ArrayList<MessageObject>) args[1]);
            }
        } else if (id == NotificationCenter.messagesDeleted) {
            final boolean scheduled = args.length > 2 && args[2] instanceof Boolean && (Boolean) args[2];
            if (!scheduled) {
                onDeleted((ArrayList<Integer>) args[0], (Long) args[1]);
            }
        } else if (id == NotificationCenter.didUpdateReactions) {
            final long dialogId = (Long) args[0];
            if (dialogId < 0) {
                onReactions(-dialogId, (Integer) args[1], (TLRPC.MessageReactions) args[2]);
            }
        } else if (id == NotificationCenter.messageReceivedByServer) {
            final boolean scheduled = args.length > 6 && args[6] instanceof Boolean && (Boolean) args[6];
            final long dialogId = args[3] instanceof Long ? (Long) args[3] : 0;
            if (dialogId < 0 && !scheduled) {
                onSent(-dialogId, (Integer) args[0], (TLRPC.Message) args[2]);
            }
        } else if (id == NotificationCenter.messageSendError) {
            posting.onSendError((Integer) args[0]);
        } else if (id == NotificationCenter.updateInterfaces) {
            final int mask = (Integer) args[0];
            final boolean name = (mask & MessagesController.UPDATE_MASK_CHAT_NAME) != 0;
            if (name) {
                for (MusicLibrary.Playlist p : library.getPlaylists()) {
                    final TLRPC.Chat chat = getChat(p);
                    if (chat != null) {
                        library.applyChatTitle(p, chat.title);
                    }
                }
            }
            // That a photo is gone comes as a new name does. When it was removed here, the notice about a photo comes too,
            // but before the group has none.
            if (name || (mask & (MessagesController.UPDATE_MASK_AVATAR | MessagesController.UPDATE_MASK_CHAT_AVATAR)) != 0) {
                checkPhotos();
            }
        }
    }

    private void onNewMessages(long chatId, ArrayList<MessageObject> messages) {
        final MusicLibrary.Playlist p = library.playlistForChat(chatId);
        if (p == null) {
            final long me = me();
            for (MessageObject mo : messages) {
                final Control c = parse(mo.messageOwner);
                if (c != null && c.kind == Control.CARD) {
                    adopt(chatId, c);
                    return;
                }
                final TLRPC.MessageAction action = mo.messageOwner.action;
                if (action instanceof TLRPC.TL_messageActionChatAddUser && action.users.contains(me)
                    || (action instanceof TLRPC.TL_messageActionChatJoinedByLink || action instanceof TLRPC.TL_messageActionChatJoinedByRequest) && mo.getFromChatId() == me) {
                    checkChat(chatId);
                    return;
                }
            }
            return;
        }
        boolean session = false;
        boolean members = false;
        for (MessageObject mo : messages) {
            final TLRPC.Message message = mo.messageOwner;
            final Control c = parse(message);
            if (c != null) {
                apply(p, c, false);
                session |= c.kind == Control.LIVE;
                continue;
            }
            if (mo.isMusic()) {
                if (mo.getId() < 0) {
                    // Not in the group yet: only its sender has it.
                    posting.onSending(p, mo);
                    continue;
                }
                final long from = mo.getFromChatId();
                final MusicLibrary.Track track = library.addSharedSong(p, mo);
                if (track != null && from != me()) {
                    for (Listener l : new ArrayList<>(listeners)) {
                        l.onSharedSongAdded(p, from, track);
                    }
                }
                continue;
            }
            final TLRPC.MessageAction action = message.action;
            if (action instanceof TLRPC.TL_messageActionChatAddUser) {
                members = true;
                library.addMemberIds(p, action.users);
                for (Long uid : action.users) {
                    if (uid != me()) {
                        for (Listener l : new ArrayList<>(listeners)) {
                            l.onSharedMemberJoined(p, uid);
                        }
                    }
                }
            } else if (action instanceof TLRPC.TL_messageActionChatJoinedByLink || action instanceof TLRPC.TL_messageActionChatJoinedByRequest) {
                members = true;
                final long uid = mo.getFromChatId();
                library.addMemberIds(p, java.util.Collections.singletonList(uid));
                for (Listener l : new ArrayList<>(listeners)) {
                    l.onSharedMemberJoined(p, uid);
                }
            } else if (action instanceof TLRPC.TL_messageActionChatDeleteUser) {
                members = true;
                if (action.user_id == me()) {
                    library.dismissShared(p);
                    return;
                }
            } else if (action instanceof TLRPC.TL_messageActionChatEditTitle) {
                library.applyChatTitle(p, action.title);
            }
        }
        if (session) {
            notifySession(p);
        }
        if (members) {
            AndroidUtilities.runOnUIThread(() -> loadMembers(p, null), 800);
        }
    }

    /** One of this user's own messages reached the group. */
    private void onSent(long chatId, int oldId, TLRPC.Message message) {
        final MusicLibrary.Playlist p = library.playlistForChat(chatId);
        if (p == null) {
            return;
        }
        if (message == null) {
            // Telegram told only its id.
            if (library.itemBySendingId(p, oldId) != null) {
                refresh(p, true);
            }
        } else if (message.id > 0 && MessageObject.isMusicMessage(message)) {
            posting.onSent(p, oldId, new MessageObject(currentAccount, message, false, true));
        }
    }

    private void onEdited(long chatId, ArrayList<MessageObject> messages) {
        final MusicLibrary.Playlist p = library.playlistForChat(chatId);
        if (p == null) {
            return;
        }
        boolean session = false;
        for (MessageObject mo : messages) {
            final Control c = parse(mo.messageOwner);
            if (c != null) {
                apply(p, c, false);
                session |= c.kind == Control.LIVE;
            }
        }
        if (session) {
            notifySession(p);
        }
    }

    private void onDeleted(ArrayList<Integer> ids, long channelId) {
        for (MusicLibrary.Playlist p : library.getPlaylists()) {
            if (!p.isShared()) {
                continue;
            }
            final TLRPC.Chat chat = getChat(p);
            final boolean isChannel = chat != null && ChatObject.isChannel(chat);
            if (isChannel ? channelId != p.chatId : channelId != 0) {
                continue;
            }
            library.removeSharedSongs(p, ids);
            posting.onDeleted(p, ids);
            final Runtime rt = runtimes.get(p.chatId);
            if (rt != null) {
                boolean changed = false;
                for (Long uid : new ArrayList<>(rt.lives.keySet())) {
                    final Control c = rt.lives.get(uid);
                    if (c != null && ids.contains(c.messageId)) {
                        rt.lives.remove(uid);
                        changed = true;
                    }
                }
                if (changed) {
                    notifySession(p);
                }
            }
            if (ids.contains(p.myOrderMsgId)) {
                p.myOrderMsgId = 0;
            }
        }
    }

    private void onReactions(long chatId, int messageId, TLRPC.MessageReactions reactions) {
        final MusicLibrary.Playlist p = library.playlistForChat(chatId);
        if (p == null) {
            return;
        }
        final Runtime rt = runtime(chatId);
        for (Control c : rt.lives.values()) {
            if (c.messageId == messageId) {
                if (c.message == null) {
                    c.message = new TLRPC.TL_message();
                    c.message.id = messageId;
                }
                c.message.reactions = reactions instanceof TLRPC.TL_messageReactions ? (TLRPC.TL_messageReactions) reactions : null;
                notifySession(p);
                return;
            }
        }
        if (reactions == null || reactions.recent_reactions == null) {
            return;
        }
        HashSet<String> seen = rt.seenReactions.get(messageId);
        final boolean first = seen == null;
        if (first) {
            rt.seenReactions.put(messageId, seen = new HashSet<>());
        }
        for (TLRPC.MessagePeerReaction r : reactions.recent_reactions) {
            if (!(r.reaction instanceof TLRPC.TL_reactionEmoji)) {
                continue;
            }
            final long uid = MessageObject.getPeerId(r.peer_id);
            final String emoji = ((TLRPC.TL_reactionEmoji) r.reaction).emoticon;
            if (seen.add(uid + ":" + emoji + ":" + r.date) && !first && uid != me()) {
                for (Listener l : new ArrayList<>(listeners)) {
                    l.onSongReaction(p, uid, messageId, emoji);
                }
            }
        }
    }

    /** A short status line for errors from sharing, for a bulletin. */
    public static String describeError(String error) {
        if (error == null) {
            return null;
        }
        if (error.startsWith("PARTLY:")) {
            return LocaleController.formatPluralString("MusicTabSomeNotShared", (int) parseLong(error.substring(7)));
        }
        if (error.startsWith("FLOOD_WAIT")) {
            return getString(R.string.FloodWait);
        }
        if ("CHAT_SEND_FORBIDDEN".equals(error)) {
            return getString(R.string.MusicTabCantAddSongs);
        }
        if ("CHANNELS_TOO_MUCH".equals(error)) {
            return getString(R.string.MusicTabTooManyGroups);
        }
        return getString(R.string.MusicTabShareFailed);
    }

    public static boolean contains(Collection<Long> ids, long id) {
        return ids != null && ids.contains(id);
    }
}
