/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.messenger.music;

import android.text.TextUtils;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_update;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Posts songs to shared playlists' groups. Songs from chats are forwarded, so nothing is uploaded again and their source
 * is credited; songs from the phone go through the app's own sending queue, which picks up where it was after a restart.
 * <p>
 * No song is lost on the way: each stays in the playlist, in its place, until the group has it, and one the group does
 * not take stays on this phone, marked as such.
 */
final class MusicPosting {

    /** The most songs Telegram forwards at once. */
    private static final int MAX_RUN = 100;
    /** Stands for an unsent message whose id is not known yet. */
    private static final int HANDED_OVER = -1;
    /** How often a song from the phone is handed over by itself. Then the user decides. */
    private static final int MAX_TRIES = 2;

    private static final class Job {
        final MusicLibrary.Playlist p;
        /** The group the songs go to: the playlist can leave it while they are on their way. */
        final long chatId;
        /** How many songs to forward at once: fewer after an error, to find the song that caused it. */
        int run = MAX_RUN;
        /** The group is in slow mode: one song at a time. */
        boolean slow;

        Job(MusicLibrary.Playlist p) {
            this.p = p;
            chatId = p.chatId;
        }
    }

    private final int currentAccount;
    private final MusicLibrary library;
    private final MusicCloud cloud;
    private final HashMap<String, Job> jobs = new HashMap<>();
    /** Items given to the app's sending queue since the app started. */
    private final HashSet<String> handed = new HashSet<>();
    /** Unsent messages of songs being uploaded, by id. */
    private final HashMap<Integer, MessageObject> uploads = new HashMap<>();
    /** Uploads whose song was removed from the playlist: by unsent message, or by group and file before there is one. */
    private final HashSet<Integer> dropped = new HashSet<>();
    private final HashSet<String> droppedFiles = new HashSet<>();
    /**
     * Songs from the phone that the user posts again. They go one after another: several files at once make an album,
     * and one bad file fails a whole album.
     */
    private final HashSet<String> again = new HashSet<>();
    /** Playlists whose group is read again once nothing is on its way to it. */
    private final HashSet<String> rereading = new HashSet<>();
    /** Songs refused since the last report, by playlist. */
    private final HashMap<String, Integer> refusals = new HashMap<>();
    private final Runnable reportRunnable = this::report;

    MusicPosting(int account, MusicLibrary library, MusicCloud cloud) {
        currentAccount = account;
        this.library = library;
        this.cloud = cloud;
    }

    private MessagesController mc() {
        return MessagesController.getInstance(currentAccount);
    }

    /** Posts the songs that wait to be posted. While that goes on it picks up new ones by itself. */
    void start(MusicLibrary.Playlist p) {
        final Job running = p == null ? null : jobs.get(p.id);
        if (p == null || !p.isShared() || running != null && running.p == p && running.chatId == p.chatId) {
            return;
        }
        final Job job = new Job(p);
        jobs.put(p.id, job);
        next(job);
    }

    /** Whether the playlist still lives in the group this posts to; otherwise it ends. */
    private boolean goesOn(Job job) {
        if (jobs.get(job.p.id) != job) {
            return false;
        }
        if (library.getPlaylist(job.p.id) == job.p && job.p.chatId == job.chatId) {
            return true;
        }
        jobs.remove(job.p.id);
        return false;
    }

    private void next(Job job) {
        final MusicLibrary.Playlist p = job.p;
        if (!goesOn(job)) {
            return;
        }
        final ArrayList<MusicLibrary.Item> run = new ArrayList<>();
        final ArrayList<MusicLibrary.Item> files = new ArrayList<>();
        final ArrayList<MusicLibrary.Item> lost = new ArrayList<>();
        final TLRPC.Chat chat = cloud.getChat(p);
        final boolean allowed = chat == null || ChatObject.canSendMusic(chat);
        long source = 0;
        for (MusicLibrary.Item item : library.waitingItems(p)) {
            if (item.sendingId != 0) {
                continue;
            }
            final MusicLibrary.Track track = library.getTrack(item.trackKey);
            if (!allowed || track == null) {
                lost.add(item);
            } else if (track.isFromPhone()) {
                files.add(item);
            } else if (track.dialogId == 0 || track.messageId == 0 || DialogObject.isEncryptedDialog(track.dialogId)) {
                lost.add(item);
            } else if (run.isEmpty()) {
                source = track.dialogId;
                run.add(item);
            } else if (track.dialogId != source || run.size() >= (job.slow ? 1 : job.run)) {
                // The rest comes after this run, so the group gets the songs in the playlist's order.
                break;
            } else {
                run.add(item);
            }
        }
        if (!lost.isEmpty()) {
            refuse(p, lost);
        }
        if (!run.isEmpty()) {
            final long from = source;
            cloud.withPeer(from, () -> forward(job, from, run));
            return;
        }
        jobs.remove(p.id);
        if (!files.isEmpty()) {
            upload(p, files);
        }
    }

    // ------------------------------------------------------------------ songs from chats

    private void forward(Job job, long from, ArrayList<MusicLibrary.Item> run) {
        final MusicLibrary.Playlist p = job.p;
        if (!goesOn(job)) {
            return;
        }
        final boolean closed = mc().isPeerNoForwards(from);
        final ArrayList<MusicLibrary.Item> lost = new ArrayList<>();
        final HashMap<Long, MusicLibrary.Item> asked = new HashMap<>();
        final TLRPC.TL_messages_forwardMessages req = new TLRPC.TL_messages_forwardMessages();
        for (MusicLibrary.Item item : run) {
            final MusicLibrary.Track track = library.getTrack(item.trackKey);
            final MessageObject mo = track == null ? null : library.getMessageObject(track);
            if (closed || track == null || mo != null && mo.messageOwner.noforwards) {
                // Its chat does not let songs out: that is respected, not worked around.
                lost.add(item);
                continue;
            }
            final long randomId = Utilities.random.nextLong();
            req.id.add(track.messageId);
            req.random_id.add(randomId);
            asked.put(randomId, item);
        }
        if (!lost.isEmpty()) {
            refuse(p, lost);
        }
        if (asked.isEmpty()) {
            next(job);
            return;
        }
        req.from_peer = mc().getInputPeer(from);
        req.to_peer = mc().getInputPeer(-p.chatId);
        req.silent = true;
        // A song a friend sent in a private chat goes to the group without their name on it: that chat stays private.
        req.drop_author = from > 0 && from != library.me();
        ConnectionsManager.getInstance(currentAccount).sendRequest(req, (res, err) -> AndroidUtilities.runOnUIThread(() -> onForwarded(job, asked, res, err)));
    }

    private void onForwarded(Job job, HashMap<Long, MusicLibrary.Item> asked, TLObject res, TLRPC.TL_error err) {
        final MusicLibrary.Playlist p = job.p;
        if (!goesOn(job)) {
            if (res instanceof TLRPC.Updates) {
                mc().processUpdates((TLRPC.Updates) res, false);
            }
            return;
        }
        if (res instanceof TLRPC.Updates) {
            onPosted(p, asked, (TLRPC.Updates) res);
            job.run = Math.min(MAX_RUN, job.run * 2);
            next(job);
            return;
        }
        final String error = err == null || err.text == null ? "" : err.text;
        FileLog.e("music: forward failed " + error);
        final boolean slow = error.startsWith("SLOWMODE");
        job.slow |= slow;
        if (error.startsWith("FLOOD_") || error.startsWith("SLOWMODE_WAIT_")) {
            AndroidUtilities.runOnUIThread(() -> next(job), (MusicCloud.waitSeconds(error) + 1) * 1000L);
        } else if (slow && asked.size() > 1) {
            next(job);
        } else if ("RANDOM_ID_DUPLICATE".equals(error)) {
            // The group has them already, from a request whose answer got lost: reading it again shows them.
            jobs.remove(p.id);
            cloud.refresh(p, true);
        } else if (groupRefuses(error)) {
            final ArrayList<MusicLibrary.Item> all = new ArrayList<>();
            for (MusicLibrary.Item item : library.waitingItems(p)) {
                if (item.sendingId == 0) {
                    all.add(item);
                }
            }
            refuse(p, all);
            next(job);
        } else if (asked.size() == 1 || sourceRefuses(error)) {
            refuse(p, asked.values());
            next(job);
        } else {
            // One song can hold up the others, for instance one deleted from its chat: go on with fewer at a time.
            job.run = Math.max(1, asked.size() / 2);
            next(job);
        }
    }

    /** The group does not take songs from this user, whichever they are. */
    static boolean groupRefuses(String error) {
        return error.startsWith("CHAT_SEND_") || error.startsWith("CHAT_WRITE_") || error.startsWith("TOPIC_") || error.startsWith("ALLOW_PAYMENT_REQUIRED")
            || "CHAT_GUEST_SEND_FORBIDDEN".equals(error) || "USER_BANNED_IN_CHANNEL".equals(error) || "CHAT_RESTRICTED".equals(error)
            || "CHAT_ADMIN_REQUIRED".equals(error) || "PEER_FLOOD".equals(error);
    }

    /** The chat the songs come from does not give them, whichever they are. */
    static boolean sourceRefuses(String error) {
        return "CHAT_FORWARDS_RESTRICTED".equals(error) || "CHANNEL_PRIVATE".equals(error) || "CHANNEL_INVALID".equals(error)
            || "PEER_ID_INVALID".equals(error) || "CHAT_ID_INVALID".equals(error) || "USER_ID_INVALID".equals(error);
    }

    private void onPosted(MusicLibrary.Playlist p, HashMap<Long, MusicLibrary.Item> asked, TLRPC.Updates updates) {
        mc().putUsers(updates.users, false);
        mc().putChats(updates.chats, false);
        final HashMap<Long, Integer> ids = new HashMap<>();
        final HashMap<Integer, TLRPC.Message> messages = new HashMap<>();
        for (TLRPC.Update update : updates.updates) {
            if (update instanceof TL_update.TL_updateMessageID) {
                ids.put(((TL_update.TL_updateMessageID) update).random_id, ((TL_update.TL_updateMessageID) update).id);
            } else if (update instanceof TL_update.TL_updateNewChannelMessage) {
                final TLRPC.Message message = ((TL_update.TL_updateNewChannelMessage) update).message;
                messages.put(message.id, message);
            } else if (update instanceof TL_update.TL_updateNewMessage) {
                final TLRPC.Message message = ((TL_update.TL_updateNewMessage) update).message;
                messages.put(message.id, message);
            }
        }
        final ArrayList<Integer> unwanted = new ArrayList<>();
        final ArrayList<MusicLibrary.Item> lost = new ArrayList<>();
        boolean unseen = false;
        for (Map.Entry<Long, MusicLibrary.Item> entry : asked.entrySet()) {
            final MusicLibrary.Item item = entry.getValue();
            final Integer id = ids.get(entry.getKey());
            final TLRPC.Message message = id == null ? null : messages.get(id);
            if (id == null) {
                // Telegram leaves out songs that are gone from their chat.
                lost.add(item);
            } else if (item.isPosted()) {
                continue;
            } else if (!p.items.contains(item)) {
                // Removed from the playlist while it was on its way.
                unwanted.add(id);
            } else if (message != null) {
                library.markPosted(p, item, new MessageObject(currentAccount, message, false, true));
            } else {
                // Posted, but its message did not come along: reading the group shows it.
                item.sendingId = HANDED_OVER;
                handed.add(item.id);
                unseen = true;
            }
        }
        library.settleShared(p);
        if (!lost.isEmpty()) {
            refuse(p, lost);
        }
        mc().processUpdates(updates, false);
        if (!unwanted.isEmpty()) {
            mc().deleteMessages(unwanted, null, null, -p.chatId, 0, true, 0);
        }
        if (unseen) {
            cloud.refresh(p, true);
        }
    }

    // ------------------------------------------------------------------ songs from the phone

    private void upload(MusicLibrary.Playlist p, ArrayList<MusicLibrary.Item> files) {
        final ArrayList<MusicLibrary.Item> lost = new ArrayList<>();
        final ArrayList<MusicLibrary.Item> going = new ArrayList<>();
        final boolean sending = isSending(p);
        for (MusicLibrary.Item item : files) {
            final MusicLibrary.Track track = library.getTrack(item.trackKey);
            if (!new File(track.path).exists()) {
                lost.add(item);
                continue;
            }
            if (again.contains(item.id) && (sending || !going.isEmpty())) {
                break;
            }
            item.sendingId = HANDED_OVER;
            item.tries++;
            handed.add(item.id);
            droppedFiles.remove(fileKey(p, track.path));
            going.add(item);
            if (again.remove(item.id)) {
                // The next ones follow when this one is through.
                break;
            }
        }
        if (!lost.isEmpty()) {
            refuse(p, lost);
        }
        if (!going.isEmpty()) {
            // Written down before it happens: a file that makes the app close must not do so at every start.
            final long chatId = p.chatId;
            library.saveNow(() -> handOver(p, chatId, going));
        }
    }

    /** Whether a song from the phone is on its way to the playlist's group. */
    private boolean isSending(MusicLibrary.Playlist p) {
        for (MusicLibrary.Item item : library.waitingItems(p)) {
            if (item.sendingId != 0) {
                return true;
            }
        }
        return false;
    }

    private void handOver(MusicLibrary.Playlist p, long chatId, ArrayList<MusicLibrary.Item> going) {
        if (library.getPlaylist(p.id) != p || p.chatId != chatId) {
            return;
        }
        final ArrayList<MessageObject> messages = new ArrayList<>();
        for (MusicLibrary.Item item : going) {
            final MusicLibrary.Track track = library.getTrack(item.trackKey);
            // Not the ones removed from the playlist just now.
            if (item.sendingId == HANDED_OVER && p.items.contains(item) && track != null && track.isFromPhone()) {
                // A message of its own: the sending queue writes to it.
                messages.add(library.localMessage(track.path, track.title, track.performer, (long) track.duration));
            }
        }
        if (!messages.isEmpty()) {
            // No caption is "", never null: Telegram's code closes the app on that.
            SendMessagesHelper.prepareSendingAudioDocuments(AccountInstance.getInstance(currentAccount), messages, "", -chatId, null, null, null, false, 0, 0, null, null, 0, false, 0);
        }
    }

    private static String fileKey(MusicLibrary.Playlist p, String path) {
        return p.chatId + ":" + path;
    }

    /** The app's sending queue made a message for a song from the phone: it is in the group's chat, not sent yet. */
    void onSending(MusicLibrary.Playlist p, MessageObject mo) {
        final String path = mo.messageOwner.attachPath;
        if (TextUtils.isEmpty(path)) {
            return;
        }
        for (MusicLibrary.Item item : library.waitingItems(p)) {
            final MusicLibrary.Track track = library.getTrack(item.trackKey);
            if (item.sendingId == HANDED_OVER && track != null && path.equals(track.path)) {
                item.sendingId = mo.getId();
                item.tries = 0;
                uploads.put(mo.getId(), mo);
                library.saveSoon();
                return;
            }
        }
        if (droppedFiles.remove(fileKey(p, path))) {
            dropped.add(mo.getId());
            // Not from inside the event that brought it.
            AndroidUtilities.runOnUIThread(() -> SendMessagesHelper.getInstance(currentAccount).cancelSendingMessage(mo));
        }
    }

    /** One of this user's own songs reached the group: an upload from here, or a song sent in the chat itself. */
    void onSent(MusicLibrary.Playlist p, int oldId, MessageObject mo) {
        uploads.remove(oldId);
        if (dropped.contains(oldId)) {
            final ArrayList<Integer> ids = new ArrayList<>();
            ids.add(mo.getId());
            mc().deleteMessages(ids, null, null, -p.chatId, 0, true, 0);
            return;
        }
        final MusicLibrary.Item item = library.itemBySendingId(p, oldId);
        if (item != null) {
            library.markPosted(p, item, mo);
            library.settleShared(p);
            cloud.postWaiting(p);
        } else {
            library.addSharedSong(p, mo);
        }
    }

    /** An upload failed. Its message stays in the chat, where it can be sent again too. */
    void onSendError(int sendingId) {
        for (MusicLibrary.Playlist p : library.getPlaylists()) {
            final MusicLibrary.Item item = library.itemBySendingId(p, sendingId);
            if (item != null) {
                uploads.remove(sendingId);
                if (!item.refused) {
                    refuse(p, Collections.singletonList(item));
                }
                cloud.postWaiting(p);
                return;
            }
        }
    }

    /** Unsent messages were deleted in the chat: their songs stay on this phone. */
    void onDeleted(MusicLibrary.Playlist p, List<Integer> ids) {
        boolean changed = false;
        for (MusicLibrary.Item item : p.items) {
            if (item.sendingId != 0 && ids.contains(item.sendingId)) {
                uploads.remove(item.sendingId);
                item.sendingId = 0;
                item.refused = true;
                changed = true;
            }
        }
        if (changed) {
            library.settleShared(p);
            cloud.postWaiting(p);
        }
    }

    /** After the group was read: uploads from before the app was closed that are not going on any more did not make it. */
    void checkUploads(MusicLibrary.Playlist p) {
        final SendMessagesHelper helper = SendMessagesHelper.getInstance(currentAccount);
        final boolean busy = isBusy(p.chatId);
        final ArrayList<MusicLibrary.Item> lost = new ArrayList<>();
        boolean unsure = false;
        for (MusicLibrary.Item item : library.waitingItems(p)) {
            if (item.sendingId == HANDED_OVER) {
                if (handed.contains(item.id)) {
                    continue;
                }
                if (busy) {
                    // The app may have closed just after its message was made: then the app sends that by itself.
                    unsure = true;
                    continue;
                }
                // The app closed before its message was made: it goes again, unless that happened before.
                item.sendingId = 0;
                if (item.tries >= MAX_TRIES) {
                    lost.add(item);
                }
            } else if (item.sendingId != 0 && !uploads.containsKey(item.sendingId) && !helper.isSendingMessage(item.sendingId) && !busy) {
                lost.add(item);
            }
        }
        if (!lost.isEmpty()) {
            refuse(p, lost);
        }
        if (unsure) {
            readWhenQuiet(p);
        }
    }

    /** Whether the app's sending queue has something for a group. */
    private boolean isBusy(long chatId) {
        final SendMessagesHelper helper = SendMessagesHelper.getInstance(currentAccount);
        return helper.isSendingMessageIdDialog(-chatId) || helper.isUploadingMessageIdDialog(-chatId);
    }

    /** Reads the group again once nothing is on its way to it: then it shows which songs made it. */
    private void readWhenQuiet(MusicLibrary.Playlist p) {
        if (!rereading.add(p.id)) {
            return;
        }
        AndroidUtilities.runOnUIThread(() -> {
            rereading.remove(p.id);
            if (library.getPlaylist(p.id) != p || !p.isShared()) {
                return;
            }
            if (isBusy(p.chatId)) {
                readWhenQuiet(p);
            } else {
                cloud.refresh(p, true);
            }
        }, 3000);
    }

    // ------------------------------------------------------------------ songs that stay on this phone

    private void refuse(MusicLibrary.Playlist p, Iterable<MusicLibrary.Item> items) {
        int n = 0;
        for (MusicLibrary.Item item : items) {
            if (!item.isPosted() && !item.refused && p.items.contains(item)) {
                item.refused = true;
                n++;
            }
        }
        library.settleShared(p);
        if (n > 0) {
            final Integer before = refusals.get(p.id);
            refusals.put(p.id, n + (before == null ? 0 : before));
            // One message for songs refused one after another.
            AndroidUtilities.cancelRunOnUIThread(reportRunnable);
            AndroidUtilities.runOnUIThread(reportRunnable, 1200);
        }
    }

    private void report() {
        final HashMap<String, Integer> counts = new HashMap<>(refusals);
        refusals.clear();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            final MusicLibrary.Playlist p = library.getPlaylist(entry.getKey());
            if (p != null) {
                cloud.notifyError(p, MusicCloud.describeError("PARTLY:" + entry.getValue()));
            }
        }
    }

    /** Tries again with the songs the group did not take. */
    void retry(MusicLibrary.Playlist p) {
        final ArrayList<Integer> failed = new ArrayList<>();
        for (MusicLibrary.Item item : p.items) {
            if (!item.isPosted() && item.refused) {
                if (item.sendingId < HANDED_OVER) {
                    // Its failed message in the chat makes way for a new one.
                    failed.add(item.sendingId);
                }
                item.sendingId = 0;
                item.tries = 0;
                item.refused = false;
                again.add(item.id);
            }
        }
        library.settleShared(p);
        deleteUnsent(p, failed);
        start(p);
    }

    /** A song that is not in the group was removed from the playlist: its upload, if any, is called off. */
    void onRemoved(MusicLibrary.Playlist p, MusicLibrary.Item item) {
        if (item.sendingId == HANDED_OVER) {
            final MusicLibrary.Track track = library.getTrack(item.trackKey);
            if (track != null && track.path != null) {
                droppedFiles.add(fileKey(p, track.path));
            }
        } else if (item.sendingId != 0) {
            dropped.add(item.sendingId);
            final MessageObject mo = uploads.remove(item.sendingId);
            if (mo != null) {
                SendMessagesHelper.getInstance(currentAccount).cancelSendingMessage(mo);
            } else {
                final ArrayList<Integer> ids = new ArrayList<>();
                ids.add(item.sendingId);
                deleteUnsent(p, ids);
            }
        }
        // Put back, it starts over.
        item.sendingId = 0;
        item.tries = 0;
        item.refused = false;
        // Others may have waited for it.
        cloud.postWaiting(p);
    }

    private void deleteUnsent(MusicLibrary.Playlist p, ArrayList<Integer> ids) {
        if (!ids.isEmpty()) {
            mc().deleteMessages(ids, null, null, -p.chatId, 0, false, 0);
        }
    }
}
