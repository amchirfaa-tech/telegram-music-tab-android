/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import static org.telegram.messenger.LocaleController.getString;

import android.os.SystemClock;
import android.text.TextUtils;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_update;
import org.telegram.ui.ActionBar.BaseFragment;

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
 * A shared playlist lives in a group chat. The playlist's members are the group's members, and its songs are the
 * group's music: every song posted to the group is in the playlist, so a member can add one from any Telegram app by
 * forwarding it there. A group has no field for the rest, so the Music tab keeps three kinds of small control
 * messages in it, sent once and then edited in place:
 * <ul>
 * <li>the card, pinned: it marks the group as a playlist and holds its emoji and colours;</li>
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

    /** A session message nobody edited for this long is over: its host left without ending it. */
    private static final int STALE_SECONDS = 12 * 60;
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
        long lastRefresh;
        boolean refreshing;
        /** Reactions already seen per song message, to animate only new ones. */
        final HashMap<Integer, HashSet<String>> seenReactions = new HashMap<>();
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

    public final int currentAccount;
    private final MusicLibrary library;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final HashMap<Long, Runtime> runtimes = new HashMap<>();
    private boolean observing;
    private boolean useFallbackLink;
    private long lastDiscover;
    private final HashSet<Long> checkingChats = new HashSet<>();

    /** The playlist this phone hosts Listening Together in, and the one it follows; 0 for none. */
    private long hostingChatId;
    private long followingChatId;
    private MusicSync.Clock pendingClock;
    private long lastPublish;

    private MusicCloud(int account) {
        currentAccount = account;
        library = MusicLibrary.getInstance(account);
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** Starts listening for the groups' updates. Safe to call often. */
    public void start() {
        if (observing) {
            return;
        }
        observing = true;
        useFallbackLink = MessagesController.getMainSettings(currentAccount).getBoolean("music_link_fallback", false);
        final NotificationCenter nc = NotificationCenter.getInstance(currentAccount);
        nc.addObserver(this, NotificationCenter.didReceiveNewMessages);
        nc.addObserver(this, NotificationCenter.replaceMessagesObjects);
        nc.addObserver(this, NotificationCenter.messagesDeleted);
        nc.addObserver(this, NotificationCenter.didUpdateReactions);
        nc.addObserver(this, NotificationCenter.updateInterfaces);
        // A session this phone hosted before the app restarted cannot go on: close it for the others.
        for (MusicLibrary.Playlist p : library.getPlaylists()) {
            if (p.isShared()) {
                p.together = false;
                if (p.myLiveMsgId != 0) {
                    endLiveMessage(p);
                }
            }
        }
    }

    private MessagesController mc() {
        return MessagesController.getInstance(currentAccount);
    }

    private ConnectionsManager cm() {
        return ConnectionsManager.getInstance(currentAccount);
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

    /**
     * Wall-clock time in ms that members' phones agree on. Phones keep network time, which is closer than the
     * second-grained offset the app keeps to Telegram's servers, so that offset is used only when a clock is clearly off.
     */
    public long now() {
        final int diff = cm().getTimeDifference();
        return System.currentTimeMillis() + (Math.abs(diff) > 2 ? diff * 1000L : 0);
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
     * Shares a playlist from this phone: makes a group for it, pins the card and posts the songs, in order. Members
     * are added next, with Telegram's own add-members screen.
     */
    public void share(MusicLibrary.Playlist p, Utilities.Callback<String> done) {
        final List<MusicLibrary.Track> tracks = library.playlistTracks(p);
        final TLRPC.TL_channels_createChannel req = new TLRPC.TL_channels_createChannel();
        req.megagroup = true;
        req.title = groupTitle(p);
        req.about = getString(R.string.MusicTabGroupAbout);
        cm().sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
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
            final long chatId = chat.id;
            sendCard(p, () -> postSongs(p, tracks, failed -> {
                refresh(p, true);
                done.run(failed > 0 ? "PARTLY:" + failed : null);
            }));
        }));
    }

    /** Makes one of the user's groups the playlist's home: the songs are posted there and the group becomes the list. */
    public void shareToGroup(MusicLibrary.Playlist p, long chatId, Utilities.Callback<String> done) {
        final List<MusicLibrary.Track> tracks = library.playlistTracks(p);
        library.makeShared(p, chatId);
        sendCard(p, () -> postSongs(p, tracks, failed -> {
            refresh(p, true);
            done.run(failed > 0 ? "PARTLY:" + failed : null);
        }));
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

    private void sendCard(MusicLibrary.Playlist p, Runnable next) {
        final String title = groupTitle(p);
        final String text = title + "\n" + getString(R.string.MusicTabCardText) + " " + HASHTAG;
        final String query = "v=1&a=card&c=" + p.chatId + "&e=" + enc(p.emoji) + "&h=" + p.hue1 + "." + p.hue2;
        final TLRPC.TL_messageEntityBold bold = new TLRPC.TL_messageEntityBold();
        bold.offset = 0;
        bold.length = title.length();
        sendControl(p.chatId, text, 0, title.length(), query, bold, true, message -> {
            if (message != null) {
                final TLRPC.Chat chat = mc().getChat(p.chatId);
                if (chat != null && ChatObject.canPinMessages(chat)) {
                    mc().pinMessage(chat, null, message.id, false, false, false);
                }
            }
            next.run();
        });
    }

    /**
     * Posts songs to a playlist's group in their order: songs from chats are forwarded, so nothing is uploaded again and
     * their source is credited; songs from the phone are uploaded. Returns through {@code done} how many could not go.
     */
    public void postSongs(MusicLibrary.Playlist p, List<MusicLibrary.Track> tracks, Utilities.Callback<Integer> done) {
        final ArrayList<ArrayList<MusicLibrary.Track>> runs = new ArrayList<>();
        final ArrayList<MessageObject> files = new ArrayList<>();
        ArrayList<MusicLibrary.Track> run = null;
        long runDialog = 0;
        for (MusicLibrary.Track track : tracks) {
            if (track.isFromPhone()) {
                final MessageObject local = library.getMessageObject(track);
                if (local != null) {
                    files.add(local);
                }
                continue;
            }
            if (track.dialogId == 0 || track.messageId == 0) {
                continue;
            }
            if (run == null || runDialog != track.dialogId || run.size() >= 100) {
                runs.add(run = new ArrayList<>());
                runDialog = track.dialogId;
            }
            run.add(track);
        }
        forwardRuns(p, runs, 0, 0, failed -> {
            if (!files.isEmpty()) {
                SendMessagesHelper.prepareSendingAudioDocuments(AccountInstance.getInstance(currentAccount), files, null, -p.chatId, null, null, null, false, 0, 0, null, null, 0, false, 0);
            }
            done.run(failed);
        });
    }

    private void forwardRuns(MusicLibrary.Playlist p, ArrayList<ArrayList<MusicLibrary.Track>> runs, int index, int failed, Utilities.Callback<Integer> done) {
        if (index >= runs.size()) {
            done.run(failed);
            return;
        }
        final ArrayList<MusicLibrary.Track> run = runs.get(index);
        final TLRPC.TL_messages_forwardMessages req = new TLRPC.TL_messages_forwardMessages();
        req.from_peer = mc().getInputPeer(run.get(0).dialogId);
        req.to_peer = peer(p.chatId);
        req.silent = true;
        for (MusicLibrary.Track track : run) {
            req.id.add(track.messageId);
            req.random_id.add(Utilities.random.nextLong());
        }
        cm().sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            int f = failed;
            if (res instanceof TLRPC.Updates) {
                mc().processUpdates((TLRPC.Updates) res, false);
            } else {
                f += run.size();
                if (err != null) {
                    FileLog.e("music: forward failed " + err.text);
                }
            }
            forwardRuns(p, runs, index + 1, f, done);
        }));
    }

    /** Adds songs to a shared playlist by posting them to its group. Returns how many will be posted. */
    public int addSongs(MusicLibrary.Playlist p, List<MusicLibrary.Track> tracks, Utilities.Callback<Integer> done) {
        final HashSet<String> present = new HashSet<>();
        for (MusicLibrary.Item item : p.items) {
            present.add(item.trackKey);
        }
        final ArrayList<MusicLibrary.Track> fresh = new ArrayList<>();
        for (MusicLibrary.Track track : tracks) {
            if (track != null && present.add(track.key)) {
                fresh.add(track);
            }
        }
        if (!fresh.isEmpty()) {
            postSongs(p, fresh, failed -> {
                if (done != null) {
                    done.run(failed);
                }
            });
        }
        return fresh.size();
    }

    public boolean canRemove(MusicLibrary.Playlist p, MusicLibrary.Item item) {
        if (p == null || item == null) {
            return false;
        }
        if (!p.isShared()) {
            return true;
        }
        final TLRPC.Chat chat = getChat(p);
        return item.addedBy == me() || chat != null && (chat.creator || ChatObject.canUserDoAdminAction(chat, ChatObject.ACTION_DELETE_MESSAGES));
    }

    /** Removes a song from a shared playlist: its message is deleted from the group for everyone. */
    public void removeSong(MusicLibrary.Playlist p, MusicLibrary.Item item) {
        if (p == null || item == null || item.messageId == 0) {
            return;
        }
        final ArrayList<Integer> ids = new ArrayList<>();
        ids.add(item.messageId);
        mc().deleteMessages(ids, null, null, -p.chatId, 0, true, 0);
    }

    public boolean canRename(MusicLibrary.Playlist p) {
        final TLRPC.Chat chat = getChat(p);
        return chat != null && ChatObject.canChangeChatInfo(chat);
    }

    public void rename(MusicLibrary.Playlist p, String title) {
        if (canRename(p)) {
            mc().changeChatTitle(p.chatId, (TextUtils.isEmpty(p.emoji) ? "🎵" : p.emoji) + " " + title.trim());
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
            final String query = "v=1&a=order&c=" + p.chatId + "&t=" + p.orderT + "&o=" + encodeIds(ids);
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

    public boolean isHosting(MusicLibrary.Playlist p) {
        return p != null && p.isShared() && hostingChatId == p.chatId;
    }

    public boolean isFollowing(MusicLibrary.Playlist p) {
        return p != null && p.isShared() && followingChatId == p.chatId;
    }

    /** Whether the playlist's group has not been read yet: its session, if any, is not known. */
    public boolean isLoading(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return false;
        }
        final Runtime rt = runtimes.get(p.chatId);
        return rt == null || rt.refreshing || rt.lastRefresh == 0;
    }

    /** The newest session in the playlist that is still going, or null. */
    public Session activeSession(MusicLibrary.Playlist p) {
        if (p == null || !p.isShared()) {
            return null;
        }
        final Runtime rt = runtime(p.chatId);
        final int nowSec = cm().getCurrentTime();
        Control best = null;
        for (Control c : rt.lives.values()) {
            if (c.ended || c.song == 0) {
                continue;
            }
            final boolean mine = c.fromId == me();
            if (mine ? hostingChatId != p.chatId : nowSec - c.lastActive() > STALE_SECONDS) {
                continue;
            }
            if (best == null || c.t > best.t) {
                best = c;
            }
        }
        if (best == null) {
            return null;
        }
        final Session s = new Session();
        s.hostId = best.fromId;
        s.messageId = best.messageId;
        s.clock = new MusicSync.Clock("m" + best.song, best.positionMs / 1000.0, best.playing, best.t);
        s.listeners.add(best.fromId);
        if (best.message != null && best.message.reactions != null) {
            for (TLRPC.MessagePeerReaction r : best.message.reactions.recent_reactions) {
                if (r.reaction instanceof TLRPC.TL_reactionEmoji && PRESENCE.equals(((TLRPC.TL_reactionEmoji) r.reaction).emoticon)) {
                    final long id = MessageObject.getPeerId(r.peer_id);
                    if (id > 0 && !s.listeners.contains(id)) {
                        s.listeners.add(id);
                    }
                }
            }
        }
        if (followingChatId == p.chatId && !s.listeners.contains(me())) {
            s.listeners.add(me());
        }
        return s;
    }

    /** Starts hosting: the others see the session and can join it. */
    public void startHosting(MusicLibrary.Playlist p, MusicSync.Clock clock) {
        if (p == null || !p.isShared()) {
            return;
        }
        if (followingChatId != 0) {
            stopFollowing(library.playlistForChat(followingChatId));
        }
        hostingChatId = p.chatId;
        p.together = true;
        pendingClock = clock;
        lastPublish = 0;
        publishNow(p);
        scheduleHeartbeat();
    }

    /** The host's play, pause, seek and skip, sent at most about once a second. */
    public void publish(MusicLibrary.Playlist p, MusicSync.Clock clock) {
        if (!isHosting(p) || clock == null) {
            return;
        }
        pendingClock = clock;
        AndroidUtilities.cancelRunOnUIThread(publishRunnable);
        final long wait = Math.max(0, 1200 - (SystemClock.elapsedRealtime() - lastPublish));
        AndroidUtilities.runOnUIThread(publishRunnable, Math.max(250, wait));
    }

    private final Runnable publishRunnable = this::publishPending;

    private void publishPending() {
        final MusicLibrary.Playlist p = library.playlistForChat(hostingChatId);
        if (p != null) {
            publishNow(p);
        }
    }

    private final Runnable heartbeatRunnable = this::heartbeat;

    /** Keeps a long pause or a long song from looking like a host who left. */
    private void heartbeat() {
        final MusicLibrary.Playlist p = library.playlistForChat(hostingChatId);
        if (p != null && pendingClock != null) {
            pendingClock = MusicPlayer.getInstance(currentAccount).sessionClock(p, pendingClock);
            publishNow(p);
            scheduleHeartbeat();
        }
    }

    private void scheduleHeartbeat() {
        AndroidUtilities.cancelRunOnUIThread(heartbeatRunnable);
        AndroidUtilities.runOnUIThread(heartbeatRunnable, HEARTBEAT_MS);
    }

    private void publishNow(MusicLibrary.Playlist p) {
        final MusicSync.Clock clock = pendingClock;
        if (clock == null || clock.key == null || !clock.key.startsWith("m")) {
            return;
        }
        lastPublish = SystemClock.elapsedRealtime();
        final int song = (int) parseLong(clock.key.substring(1));
        final MusicLibrary.Item item = p.findItem(clock.key);
        final MusicLibrary.Track track = item == null ? null : library.getTrack(item.trackKey);
        final String lead = "🎧 " + getString(R.string.MusicTabLiveLead);
        final String artist = track == null ? null : track.artistName();
        final String songName = track == null ? "" : (artist == null ? track.title : track.title + " — " + artist);
        final String text = lead + ": " + songName + " " + HASHTAG;
        final String query = "v=1&a=live&c=" + p.chatId + "&t=" + clock.at + "&m=" + song + "&p=" + (long) (clock.position * 1000) + "&s=" + (clock.playing ? 1 : 0);
        // Seen locally at once, so this phone's own view of the session does not wait for the server.
        final Control local = parseQuery(query);
        if (local != null) {
            final Control previous = runtime(p.chatId).lives.get(me());
            local.message = previous == null ? null : previous.message;
            local.fromId = me();
            local.messageId = p.myLiveMsgId;
            local.date = cm().getCurrentTime();
            runtime(p.chatId).lives.put(me(), local);
            notifySession(p);
        }
        final boolean fresh = p.myLiveMsgId == 0;
        upsertControl(p.chatId, p.myLiveMsgId, text, 0, lead.length(), query, null, !fresh, message -> {
            if (message != null && message.id != p.myLiveMsgId) {
                p.myLiveMsgId = message.id;
                library.saveSoon();
            }
        });
    }

    /** Ends the session this phone hosts: the others go on on their own. */
    public void stopHosting(MusicLibrary.Playlist p) {
        if (p == null || hostingChatId != p.chatId) {
            return;
        }
        hostingChatId = 0;
        AndroidUtilities.cancelRunOnUIThread(publishRunnable);
        AndroidUtilities.cancelRunOnUIThread(heartbeatRunnable);
        p.together = false;
        endLiveMessage(p);
        runtime(p.chatId).lives.remove(me());
        notifySession(p);
    }

    private void endLiveMessage(MusicLibrary.Playlist p) {
        if (p.myLiveMsgId == 0) {
            return;
        }
        final String lead = "🎧 " + getString(R.string.MusicTabLiveEnded);
        final String query = "v=1&a=live&c=" + p.chatId + "&t=" + now() + "&x=1";
        final int id = p.myLiveMsgId;
        p.myLiveMsgId = 0;
        library.saveSoon();
        editControl(p.chatId, id, lead + " " + HASHTAG, 0, lead.length(), query, null, null);
    }

    /** Joins someone's session: their message gets this user's {@link #PRESENCE} reaction. */
    public void startFollowing(MusicLibrary.Playlist p, Session s) {
        if (p == null || s == null) {
            return;
        }
        if (hostingChatId != 0) {
            stopHosting(library.playlistForChat(hostingChatId));
        }
        followingChatId = p.chatId;
        p.together = true;
        p.followMsgId = s.messageId;
        react(p.chatId, s.messageId, PRESENCE);
        notifySession(p);
    }

    public void stopFollowing(MusicLibrary.Playlist p) {
        if (p == null || followingChatId != p.chatId) {
            return;
        }
        followingChatId = 0;
        p.together = false;
        if (p.followMsgId != 0) {
            react(p.chatId, p.followMsgId, null);
            p.followMsgId = 0;
        }
        notifySession(p);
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
        cm().sendRequest(req, (res, err) -> {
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
        cm().sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            TLRPC.Message message = null;
            if (res instanceof TLRPC.Updates) {
                final TLRPC.Updates updates = (TLRPC.Updates) res;
                message = findSent(updates, randomId);
                mc().processUpdates(updates, false);
                if (message != null && parse(message) == null && !useFallbackLink) {
                    // The server did not keep the tg:// link: use the web address from now on and send again.
                    useFallbackLink = true;
                    MessagesController.getMainSettings(currentAccount).edit().putBoolean("music_link_fallback", true).apply();
                    final ArrayList<Integer> ids = new ArrayList<>();
                    ids.add(message.id);
                    mc().deleteMessages(ids, null, null, -chatId, 0, true, 0);
                    sendControl(chatId, text, linkOffset, linkLength, query, extra, silent, done);
                    return;
                }
            } else if (err != null) {
                FileLog.e("music: control message failed " + err.text);
            }
            if (done != null) {
                done.run(message);
            }
        }));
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
        cm().sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
            if (res instanceof TLRPC.Updates) {
                mc().processUpdates((TLRPC.Updates) res, false);
            } else if (err != null && !"MESSAGE_NOT_MODIFIED".equals(err.text)) {
                FileLog.e("music: edit failed " + err.text);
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
        if (rt.refreshing || !force && rt.lastRefresh != 0 && t - rt.lastRefresh < REFRESH_MS) {
            return;
        }
        rt.refreshing = true;
        rt.lastRefresh = t;
        final TLRPC.Chat chat = getChat(p);
        if (chat != null) {
            library.applyChatTitle(p, chat.title);
        }
        loadSongs(p, 0, new ArrayList<>(), () -> loadControls(p, () -> loadMembers(p, () -> {
            rt.refreshing = false;
            // Screens waiting for the group to be read (to join its session) go on now.
            notifySession(p);
        })));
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
        final TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = peer(p.chatId);
        req.q = "";
        req.filter = new TLRPC.TL_inputMessagesFilterMusic();
        req.limit = 100;
        req.offset_id = offsetId;
        cm().sendRequestTyped(req, AndroidUtilities::runOnUIThread, (res, err) -> {
            if (res == null) {
                if (err != null && ("CHANNEL_PRIVATE".equals(err.text) || "CHAT_ID_INVALID".equals(err.text) || "CHANNEL_INVALID".equals(err.text))) {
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
            next.run();
        });
    }

    private void loadControls(MusicLibrary.Playlist p, Runnable next) {
        final TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = peer(p.chatId);
        req.q = HASHTAG;
        req.filter = new TLRPC.TL_inputMessagesFilterEmpty();
        req.limit = 100;
        cm().sendRequestTyped(req, AndroidUtilities::runOnUIThread, (res, err) -> {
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
                notifySession(p);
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
            cm().sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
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
            cm().sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> {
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
        cm().sendRequest(req, (response, err) -> AndroidUtilities.runOnUIThread(() -> {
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
        cm().sendRequestTyped(req, AndroidUtilities::runOnUIThread, (res, err) -> {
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
                if (rt.card == null || c.messageId >= rt.card.messageId) {
                    rt.card = c;
                    library.applyCard(p, c.emoji, c.hue1, c.hue2);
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
                if (c.fromId == me()) {
                    if (hostingChatId != p.chatId && !c.ended && c.messageId != 0 && c.messageId == p.myLiveMsgId) {
                        // Left over from before a restart.
                        endLiveMessage(p);
                    }
                    if (hostingChatId != p.chatId) {
                        rt.lives.remove(me());
                        break;
                    }
                }
                final Control old = rt.lives.get(c.fromId);
                if (old == null || c.t >= old.t || c.messageId > old.messageId) {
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
        } else if (id == NotificationCenter.updateInterfaces) {
            final int mask = (Integer) args[0];
            if ((mask & MessagesController.UPDATE_MASK_CHAT_NAME) != 0) {
                for (MusicLibrary.Playlist p : library.getPlaylists()) {
                    final TLRPC.Chat chat = getChat(p);
                    if (chat != null) {
                        library.applyChatTitle(p, chat.title);
                    }
                }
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
        if ("CHANNELS_TOO_MUCH".equals(error)) {
            return getString(R.string.MusicTabTooManyGroups);
        }
        return getString(R.string.MusicTabShareFailed);
    }

    public static boolean contains(Collection<Long> ids, long id) {
        return ids != null && ids.contains(id);
    }
}
