/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.messenger.music.MusicPlayer;
import org.telegram.messenger.music.MusicSearch;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BackDrawable;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.SimpleActionBarMenu;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.BasePermissionsActivity;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;
import org.telegram.utils.glass.BaseFragmentSimpleGlass;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * Picks songs to add, from a chat's Music section (the existing {@code messages.search} with
 * {@code inputMessagesFilterMusic}), from Saved Messages, from what friends sent in private chats (the same filter in
 * {@code messages.searchGlobal}, people's chats only), from files on the phone, or, for a playlist, from Music itself.
 * Songs already in Music are marked; adding them again changes nothing.
 */
public class MusicPickSongsActivity extends BaseFragment implements MusicLibrary.Listener {

    private static final int SOURCE_CHAT = 0;
    private static final int SOURCE_PHONE = 1;
    private static final int SOURCE_LIBRARY = 2;
    private static final int SOURCE_FRIENDS = 3;

    /** Pages of friends' songs read without scrolling, so search covers more than the first screen. */
    private static final int FRIENDS_AUTO_PAGES = 5;

    private static final int MENU_SEARCH = 1;
    private static final int MENU_SELECT_ALL = 2;

    public static MusicPickSongsActivity forChat(long dialogId, String playlistId) {
        final Bundle args = new Bundle();
        args.putInt("source", SOURCE_CHAT);
        args.putLong("dialog_id", dialogId);
        args.putString("playlist_id", playlistId);
        return new MusicPickSongsActivity(args);
    }

    public static MusicPickSongsActivity forPhone(String playlistId) {
        final Bundle args = new Bundle();
        args.putInt("source", SOURCE_PHONE);
        args.putString("playlist_id", playlistId);
        return new MusicPickSongsActivity(args);
    }

    public static MusicPickSongsActivity forLibrary(String playlistId) {
        final Bundle args = new Bundle();
        args.putInt("source", SOURCE_LIBRARY);
        args.putString("playlist_id", playlistId);
        return new MusicPickSongsActivity(args);
    }

    /** Songs contacts and other people sent this user in private chats, newest first, each with who sent it. */
    public static MusicPickSongsActivity forFriends(String playlistId) {
        final Bundle args = new Bundle();
        args.putInt("source", SOURCE_FRIENDS);
        args.putString("playlist_id", playlistId);
        return new MusicPickSongsActivity(args);
    }

    /** One song in the list: a message from a chat or a file, wrapped as a playable message. */
    private static final class Entry {
        MessageObject messageObject;
        MusicLibrary.Track track;
        String title;
        String performer;
        /** For songs from friends: who sent it, and their first name (shown, and found by search). */
        long fromId;
        String fromName;
    }

    private int source;
    private long dialogId;
    private String playlistId;
    private MusicLibrary library;

    private RecyclerListView listView;
    private ListAdapter adapter;
    private FlickerLoadingView loadingView;
    private TextInfoPrivacyCell emptyView;
    private ButtonWithCounterView addButton;
    private FrameLayout buttonContainer;

    private final ArrayList<Entry> all = new ArrayList<>();
    private final ArrayList<Entry> shown = new ArrayList<>();
    private final HashSet<Entry> selected = new HashSet<>();
    private String query;
    private boolean loading;
    private boolean endReached;
    private int requestId = -1;
    private int totalCount = -1;
    /** Where the next page of friends' songs starts, as {@code messages.searchGlobal} pages. */
    private int friendsRate;
    private TLRPC.InputPeer friendsOffsetPeer;
    private int friendsOffsetId;
    private int friendsPages;
    private int friendsSeen;
    private final HashSet<Long> friendsDocuments = new HashSet<>();

    public MusicPickSongsActivity(Bundle args) {
        super(args);
    }

    @Override
    public boolean onFragmentCreate() {
        source = arguments.getInt("source");
        dialogId = arguments.getLong("dialog_id");
        playlistId = arguments.getString("playlist_id");
        library = MusicLibrary.getInstance(currentAccount);
        library.addListener(this);
        // Messages show above the button.
        Bulletin.addDelegate(this, new Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                if (buttonContainer == null) {
                    return 0;
                }
                // The system's bar takes its part below the button.
                final int inset = ((FrameLayout.LayoutParams) buttonContainer.getLayoutParams()).bottomMargin;
                return inset + (buttonContainer.getVisibility() == View.VISIBLE ? dp(64) : 0);
            }
        });
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        library.removeListener(this);
        Bulletin.removeDelegate(this);
        if (requestId >= 0) {
            getConnectionsManager().cancelRequest(requestId, true);
        }
        super.onFragmentDestroy();
    }

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    private String sourceTitle() {
        if (source == SOURCE_PHONE) {
            return getString(R.string.MusicTabFromPhone);
        }
        if (source == SOURCE_LIBRARY) {
            return getString(R.string.MusicTabFromMusic);
        }
        if (source == SOURCE_FRIENDS) {
            return getString(R.string.MusicTabFromFriends);
        }
        if (dialogId == UserConfig.getInstance(currentAccount).getClientUserId()) {
            return getString(R.string.SavedMessages);
        }
        return DialogObject.getShortName(currentAccount, dialogId);
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        simpleActionBar.setBackButtonDrawable(new BackDrawable(false));
        simpleActionBar.setTitle(sourceTitle());
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_SELECT_ALL) {
                    final boolean all = selected.size() < selectableCount();
                    selected.clear();
                    if (all) {
                        for (Entry entry : shown) {
                            if (!isAlready(entry)) {
                                selected.add(entry);
                            }
                        }
                    }
                    updateButton(true);
                    adapter.notifyItemRangeChanged(0, adapter.getItemCount());
                }
            }
        });
        final SimpleActionBarMenu menu = simpleActionBar.createMenu();
        final ActionBarMenuItem searchItem = menu.addItem(MENU_SEARCH, R.drawable.outline_header_search).setIsSearchField(true).setActionBarMenuItemSearchListener(new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
            @Override
            public void onSearchCollapse() {
                setQuery(null);
            }

            @Override
            public void onTextChanged(EditText editText) {
                setQuery(editText.getText().toString());
            }
        });
        searchItem.setSearchFieldHint(getString(R.string.Search));
        searchItem.setContentDescription(getString(R.string.Search));
        menu.addItem(MENU_SELECT_ALL, R.drawable.msg_select).setContentDescription(getString(R.string.MusicTabSelectAll));

        final FrameLayout contentView = new FrameLayout(context);
        fragmentView = contentView;

        listView = new RecyclerListView(context, resourceProvider);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setLayoutManager(new LinearLayoutManager(context));
        listView.setVerticalScrollBarEnabled(false);
        listView.setAdapter(adapter = new ListAdapter(context));
        listView.setOnItemClickListener((view, position) -> {
            if (position < 0 || position >= shown.size()) {
                return;
            }
            final Entry entry = shown.get(position);
            if (isAlready(entry)) {
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(playlistId != null ? R.string.MusicTabAlreadyInPlaylist : R.string.MusicTabAlreadyInMusic)).show();
                return;
            }
            if (!selected.remove(entry)) {
                selected.add(entry);
            }
            if (view instanceof MusicTrackCell) {
                ((MusicTrackCell) view).setChecked(selected.contains(entry), true);
            }
            updateButton(true);
        });
        listView.setOnItemLongClickListener((view, position) -> {
            if (position < 0 || position >= shown.size()) {
                return false;
            }
            // Preview the song without adding it.
            final Entry entry = shown.get(position);
            final ArrayList<MusicLibrary.Track> one = new ArrayList<>();
            one.add(entry.track != null ? entry.track : library.trackForMessage(entry.messageObject, MusicLibrary.ME));
            MusicPlayer.getInstance(currentAccount).play("preview", one, null, 0);
            return true;
        });
        listView.setOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
                final LinearLayoutManager lm = (LinearLayoutManager) listView.getLayoutManager();
                if (!loading && !endReached && lm.findLastVisibleItemPosition() > shown.size() - 10) {
                    if (source == SOURCE_CHAT) {
                        loadChat();
                    } else if (source == SOURCE_FRIENDS) {
                        loadFriends();
                    }
                }
            }
        });
        contentView.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        loadingView = new FlickerLoadingView(context, resourceProvider);
        loadingView.setViewType(FlickerLoadingView.AUDIO_TYPE);
        loadingView.setIsSingleCell(false);
        loadingView.setVisibility(View.GONE);
        contentView.addView(loadingView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP, 0, 100, 0, 0));

        emptyView = new TextInfoPrivacyCell(context, resourceProvider);
        emptyView.setVisibility(View.GONE);
        emptyView.getTextView().setGravity(Gravity.CENTER);
        contentView.addView(emptyView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER, 24, 0, 24, 0));

        buttonContainer = new FrameLayout(context);
        addButton = new ButtonWithCounterView(context, resourceProvider).setRound();
        addButton.setOnClickListener(v -> addSelected());
        buttonContainer.addView(addButton, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 48, Gravity.BOTTOM, 16, 0, 16, 16));
        buttonContainer.setVisibility(View.GONE);
        contentView.addView(buttonContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM));

        load();
        return fragmentView;
    }

    /** Covers read from the phone's files arrive while the list is open. */
    @Override
    public void onMusicLibraryChanged() {
        if (listView == null || adapter == null) {
            return;
        }
        for (int i = 0; i < listView.getChildCount(); i++) {
            final RecyclerView.ViewHolder holder = listView.getChildViewHolder(listView.getChildAt(i));
            final int position = holder.getAdapterPosition();
            if (position >= 0 && position < shown.size()) {
                adapter.onBindViewHolder(holder, position);
            }
        }
    }

    /** Day and night: rows take their colours when they are made, so they are made again. */
    @Override
    public void onThemeColorsChanged() {
        super.onThemeColorsChanged();
        if (listView != null) {
            listView.getRecycledViewPool().clear();
            listView.setAdapter(null);
            listView.setAdapter(adapter);
        }
    }

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        BaseFragmentSimpleGlass.setListViewParams(listView, mSystemInsets.top, mSystemInsets.bottom, ActionBar.getCurrentActionBarHeight(), dp(80));
        final FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) buttonContainer.getLayoutParams();
        lp.bottomMargin = bottom;
        buttonContainer.setLayoutParams(lp);
    }

    // ------------------------------------------------------------------ loading

    private void load() {
        if (source == SOURCE_CHAT) {
            loadChat();
        } else if (source == SOURCE_FRIENDS) {
            loadFriends();
        } else if (source == SOURCE_PHONE) {
            loadPhone();
        } else {
            loadLibrary();
        }
    }

    /**
     * Songs friends sent this user in private chats: Telegram's global search for music in people's chats. Songs the
     * user sent, Saved Messages, bots and Telegram's service notifications are left out, and a song sent several times
     * shows once, newest first.
     */
    private void loadFriends() {
        if (loading || endReached) {
            return;
        }
        loading = true;
        showLoading(true);
        final TLRPC.TL_messages_searchGlobal req = new TLRPC.TL_messages_searchGlobal();
        req.q = "";
        req.filter = new TLRPC.TL_inputMessagesFilterMusic();
        req.users_only = true;
        req.limit = 100;
        req.offset_rate = friendsRate;
        req.offset_id = friendsOffsetId;
        req.offset_peer = friendsOffsetPeer != null ? friendsOffsetPeer : new TLRPC.TL_inputPeerEmpty();
        requestId = getConnectionsManager().sendRequestTyped(req, AndroidUtilities::runOnUIThread, (res, err) -> {
            requestId = -1;
            loading = false;
            if (res == null) {
                endReached = true;
                showLoading(false);
                applyQuery();
                return;
            }
            getMessagesController().putUsers(res.users, false);
            getMessagesController().putChats(res.chats, false);
            final long me = getUserConfig().getClientUserId();
            TLRPC.Message last = null;
            for (TLRPC.Message message : res.messages) {
                last = message;
                final long friend = message.peer_id == null ? 0 : message.peer_id.user_id;
                if (message.out || friend == 0 || friend == me) {
                    continue;
                }
                final TLRPC.User user = getMessagesController().getUser(friend);
                if (user == null || user.bot || UserObject.isService(friend)) {
                    continue;
                }
                final MessageObject messageObject = new MessageObject(currentAccount, message, false, true);
                if (!messageObject.isMusic() || messageObject.getDocument() != null && !friendsDocuments.add(messageObject.getDocument().id)) {
                    continue;
                }
                final Entry entry = new Entry();
                entry.messageObject = messageObject;
                entry.title = messageObject.getMusicTitle();
                entry.performer = messageObject.getMusicAuthor();
                entry.fromId = friend;
                entry.fromName = UserObject.getFirstName(user);
                all.add(entry);
            }
            friendsPages++;
            friendsSeen += res.messages.size();
            if (last != null) {
                friendsOffsetId = last.id;
                friendsOffsetPeer = getMessagesController().getInputPeer(MessageObject.getPeerId(last.peer_id));
            }
            // Paged like Telegram's own media search: the next page starts after the last message, at its rate.
            friendsRate = res.next_rate;
            final int total = res instanceof TLRPC.TL_messages_messagesSlice ? Math.max(res.count, friendsSeen) : friendsSeen;
            endReached = res.messages.isEmpty() || last == null || friendsSeen >= total;
            showLoading(false);
            applyQuery();
            if (!endReached && friendsPages < FRIENDS_AUTO_PAGES) {
                loadFriends();
            }
        });
    }

    private void showLoading(boolean show) {
        if (loadingView != null) {
            loadingView.setVisibility(show && all.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    private void loadChat() {
        if (loading || endReached) {
            return;
        }
        loading = true;
        showLoading(true);
        final TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = getMessagesController().getInputPeer(dialogId);
        req.filter = new TLRPC.TL_inputMessagesFilterMusic();
        req.q = "";
        req.limit = 50;
        req.offset_id = all.isEmpty() ? 0 : all.get(all.size() - 1).messageObject.getId();
        requestId = getConnectionsManager().sendRequestTyped(req, AndroidUtilities::runOnUIThread, (res, err) -> {
            requestId = -1;
            loading = false;
            if (res != null) {
                getMessagesController().putUsers(res.users, false);
                getMessagesController().putChats(res.chats, false);
                int added = 0;
                for (TLRPC.Message message : res.messages) {
                    final MessageObject messageObject = new MessageObject(currentAccount, message, false, true);
                    if (!messageObject.isMusic()) {
                        continue;
                    }
                    final Entry entry = new Entry();
                    entry.messageObject = messageObject;
                    entry.title = messageObject.getMusicTitle();
                    entry.performer = messageObject.getMusicAuthor();
                    all.add(entry);
                    added++;
                }
                if (res instanceof TLRPC.TL_messages_messagesSlice || res instanceof TLRPC.TL_messages_channelMessages) {
                    totalCount = res.count;
                } else {
                    totalCount = all.size();
                }
                endReached = res.messages.isEmpty() || all.size() >= totalCount || added == 0 && res.messages.size() < req.limit;
            } else {
                endReached = true;
            }
            showLoading(false);
            applyQuery();
        });
    }

    private void loadPhone() {
        final Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }
        final String permission = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (Build.VERSION.SDK_INT >= 23 && activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{permission}, BasePermissionsActivity.REQUEST_CODE_EXTERNAL_STORAGE);
            emptyView.setText(getString(R.string.MusicTabPhonePermission));
            emptyView.setVisibility(View.VISIBLE);
            return;
        }
        loading = true;
        showLoading(true);
        Utilities.globalQueue.postRunnable(() -> {
            final ArrayList<String[]> found = new ArrayList<>();
            final String[] projection = {
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.DURATION
            };
            try (Cursor cursor = ApplicationLoader.applicationContext.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection, MediaStore.Audio.Media.IS_MUSIC + " != 0", null, MediaStore.Audio.Media.DATE_ADDED + " DESC")) {
                while (cursor != null && cursor.moveToNext()) {
                    final String path = cursor.getString(2);
                    if (path == null || !new File(path).exists()) {
                        continue;
                    }
                    String artist = cursor.getString(0);
                    if ("<unknown>".equals(artist)) {
                        artist = null;
                    }
                    found.add(new String[]{artist, cursor.getString(1), path, String.valueOf(cursor.getLong(3) / 1000)});
                }
            } catch (Exception e) {
                FileLog.e(e);
            }
            // Embedded cover art, for the first files on the list, at row size: a few hundred full-size covers at
            // once could run the phone out of memory.
            final ArrayList<android.graphics.Bitmap> covers = new ArrayList<>();
            for (int i = 0; i < found.size(); i++) {
                covers.add(i < 80 ? MusicLibrary.readEmbeddedCover(found.get(i)[2], 160) : null);
            }
            AndroidUtilities.runOnUIThread(() -> {
                loading = false;
                endReached = true;
                for (int i = 0; i < found.size(); i++) {
                    final String[] row = found.get(i);
                    final Entry entry = new Entry();
                    final MusicLibrary.Track existing = library.getTrack("file:" + row[2]);
                    entry.messageObject = existing != null ? library.getMessageObject(existing) : library.localMessage(row[2], row[1], row[0], Long.parseLong(row[3]));
                    if (entry.messageObject != null && entry.messageObject.audioCover == null) {
                        entry.messageObject.audioCover = covers.get(i);
                    }
                    entry.title = row[1];
                    entry.performer = row[0];
                    all.add(entry);
                }
                showLoading(false);
                applyQuery();
            });
        });
    }

    private void loadLibrary() {
        endReached = true;
        for (MusicLibrary.Track track : library.getLibraryTracks()) {
            final Entry entry = new Entry();
            entry.track = track;
            entry.messageObject = library.getMessageObject(track);
            entry.title = track.title;
            entry.performer = track.performer;
            all.add(entry);
        }
        applyQuery();
    }

    @Override
    public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == BasePermissionsActivity.REQUEST_CODE_EXTERNAL_STORAGE && source == SOURCE_PHONE && grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            emptyView.setVisibility(View.GONE);
            loadPhone();
        }
    }

    // ------------------------------------------------------------------ filtering and adding

    private void setQuery(String q) {
        query = TextUtils.isEmpty(q) ? null : q;
        applyQuery();
    }

    @SuppressLint("NotifyDataSetChanged")
    private void applyQuery() {
        shown.clear();
        final List<String> tokens = MusicSearch.tokenize(query);
        if (tokens.isEmpty()) {
            shown.addAll(all);
        } else {
            // Songs from friends are also found by the friend's name.
            shown.addAll(MusicSearch.rank(all, tokens, (e, t) -> MusicSearch.titleScore(e.title, e.fromName == null ? e.performer : (e.performer == null ? e.fromName : e.performer + " " + e.fromName), t), Integer.MAX_VALUE));
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        if (emptyView != null) {
            if (shown.isEmpty() && !loading) {
                emptyView.setText(query != null ? LocaleController.formatString(R.string.MusicTabNoResults, query.trim()) : getString(source == SOURCE_PHONE ? R.string.MusicTabNoPhoneSongs : source == SOURCE_FRIENDS ? R.string.MusicTabNoFriendSongs : R.string.MusicTabNoSongsInChat));
                emptyView.setVisibility(View.VISIBLE);
            } else {
                emptyView.setVisibility(View.GONE);
            }
        }
        if (simpleActionBar != null) {
            final int count = totalCount >= 0 ? totalCount : all.size();
            simpleActionBar.setSubtitle(loading && all.isEmpty() ? null : LocaleController.formatPluralString("MusicTabSongsCount", count));
        }
        updateButton(false);
    }

    private boolean isAlready(Entry entry) {
        final MusicLibrary.Playlist playlist = library.getPlaylist(playlistId);
        if (playlist != null) {
            return entry.track != null ? library.hasSong(playlist, entry.track) : library.hasSong(playlist, entry.messageObject);
        }
        final String key = entry.track != null ? entry.track.key : MusicLibrary.keyFor(entry.messageObject);
        final MusicLibrary.Track track = key == null ? null : library.getTrack(key);
        return track != null && track.inLibrary;
    }

    private int selectableCount() {
        int n = 0;
        for (Entry entry : shown) {
            if (!isAlready(entry)) {
                n++;
            }
        }
        return n;
    }

    private void updateButton(boolean animated) {
        if (addButton == null) {
            return;
        }
        final int n = selected.size();
        addButton.setText(n == 0 ? getString(R.string.MusicTabSelectSongs) : LocaleController.formatPluralString("MusicTabAddSongsCount", n), animated);
        addButton.setEnabled(n > 0);
        buttonContainer.setVisibility(all.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void addSelected() {
        if (selected.isEmpty()) {
            return;
        }
        final ArrayList<Entry> ordered = new ArrayList<>();
        for (Entry entry : all) {
            if (selected.contains(entry)) {
                ordered.add(entry);
            }
        }
        final ArrayList<MessageObject> messages = new ArrayList<>();
        final ArrayList<MusicLibrary.Track> fromLibrary = new ArrayList<>();
        for (Entry entry : ordered) {
            if (entry.track != null) {
                fromLibrary.add(entry.track);
            } else {
                messages.add(entry.messageObject);
            }
        }
        final MusicLibrary.ImportResult imported = library.importMessages(messages, MusicLibrary.ME);
        final MusicLibrary.Playlist playlist = library.getPlaylist(playlistId);
        final String text;
        if (playlist != null) {
            final ArrayList<MusicLibrary.Track> tracks = new ArrayList<>(fromLibrary);
            tracks.addAll(imported.tracks);
            final int count = library.addToPlaylist(playlist, tracks, MusicLibrary.ME);
            text = LocaleController.formatString(R.string.MusicTabAddedToPlaylist, playlist.title, LocaleController.formatPluralString("MusicTabSongsCount", count));
        } else if (source == SOURCE_FRIENDS) {
            text = LocaleController.formatString(R.string.MusicTabAddedFromFriends, LocaleController.formatPluralString("MusicTabSongsCount", imported.added.size()));
        } else {
            text = LocaleController.formatString(R.string.MusicTabAddedToMusic, LocaleController.formatPluralString("MusicTabSongsCount", imported.added.size()), sourceTitle());
        }
        finishFragment();
        AndroidUtilities.runOnUIThread(() -> BulletinFactory.global().createSimpleBulletin(R.raw.done, text).show(), 250);
    }

    // ------------------------------------------------------------------ adapter

    private class ListAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        ListAdapter(Context context) {
            this.context = context;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return true;
        }

        @Override
        public int getItemCount() {
            return shown.size();
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            final MusicTrackCell cell = new MusicTrackCell(context, resourceProvider);
            cell.setSelectable(true);
            cell.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            final Entry entry = shown.get(position);
            final MusicTrackCell cell = (MusicTrackCell) holder.itemView;
            MusicLibrary.Track track = entry.track;
            if (track == null) {
                track = new MusicLibrary.Track();
                track.title = entry.title;
                track.performer = entry.performer;
            }
            final boolean already = isAlready(entry);
            final String cleaned = MusicLibrary.cleanArtist(entry.performer);
            String line = cleaned == null ? getString(R.string.AudioUnknownArtist) : cleaned;
            if (entry.fromId != 0 && entry.fromName != null) {
                // Who sent it, with their photo before the line.
                line = LocaleController.formatString(R.string.MusicTabFromFriendLine, line, entry.fromName);
            }
            cell.set(track, entry.messageObject, already ? LocaleController.formatString(playlistId != null ? R.string.MusicTabArtistInPlaylist : R.string.MusicTabArtistInMusic, line) : line, entry.fromId, position < shown.size() - 1);
            cell.setChecked(selected.contains(entry), false);
            cell.setAlpha(already ? 0.5f : 1f);
        }
    }
}
