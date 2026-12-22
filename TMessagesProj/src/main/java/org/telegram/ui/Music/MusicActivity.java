/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.messenger.music.MusicPlayer;
import org.telegram.messenger.music.MusicCloud;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BackDrawable;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.SimpleActionBarMenu;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.ShadowSectionCell;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.AudioPlayerAlert;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.PlayPauseDrawable;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.MainTabsActivity;
import org.telegram.utils.glass.BaseFragmentSimpleGlass;
import org.telegram.utils.glass.source.GlassSourceRenderNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The Music tab: a library built from songs the user already has in Telegram, playlists (solo or shared), artists and
 * albums, with search and an Add button. It takes the Settings tab's place in the bottom bar; Settings stays one tap
 * away on the Profile tab.
 */
public class MusicActivity extends BaseFragment implements MainTabsActivity.TabFragmentDelegate, MusicLibrary.Listener, MusicPlayer.Listener, MusicCloud.Listener {

    private static final int TAB_ALL = 0;
    private static final int TAB_PLAYLISTS = 1;
    private static final int TAB_ARTISTS = 2;
    private static final int TAB_ALBUMS = 3;

    private static final int MENU_SEARCH = 1;
    private static final int MENU_ADD = 2;
    private static final int MENU_OTHER = 3;
    private static final int MENU_NEW_PLAYLIST = 4;

    private static final int TYPE_CHIPS = 0;
    private static final int TYPE_HEADER = 1;
    private static final int TYPE_TRACK = 2;
    private static final int TYPE_PLAYLIST = 3;
    private static final int TYPE_ARTIST = 4;
    private static final int TYPE_ALBUM_PAIR = 5;
    private static final int TYPE_PLAYLIST_SHELF = 6;
    private static final int TYPE_ARTIST_SHELF = 7;
    private static final int TYPE_SHADOW = 8;
    private static final int TYPE_INFO = 9;
    private static final int TYPE_ACTION = 10;
    private static final int TYPE_EMPTY = 11;
    private static final int TYPE_LIVE = 12;

    private static final int ACTION_ADD_MUSIC = 1;
    private static final int ACTION_SHUFFLE = 2;

    private static final class Row {
        final int type;
        Object data;
        CharSequence text;
        int id;
        boolean divider;

        Row(int type) {
            this.type = type;
        }
    }

    private boolean hasMainTabs;
    private MusicLibrary library;
    private MusicPlayer player;
    private MusicCloud cloud;

    private FrameLayout contentView;
    private RecyclerListView listView;
    private LinearLayoutManager layoutManager;
    private ListAdapter adapter;
    private ActionBarMenuItem searchItem;
    private MiniPlayerView miniPlayer;

    private int currentTab = TAB_ALL;
    private String query;
    private final ArrayList<Row> rows = new ArrayList<>();
    private int navigationBarHeight;

    // A finger on the list: rows are made again only once it lifts. Making them again takes the touched row out of the
    // list, which cancels the tap, so a tap on a playlist could be lost to a session update arriving at that moment.
    private boolean touching;
    private long touchedAt;
    private boolean rowsPending;

    public MusicActivity(Bundle args) {
        super(args);
    }

    @Override
    public boolean onFragmentCreate() {
        hasMainTabs = arguments != null && arguments.getBoolean("hasMainTabs", false);
        library = MusicLibrary.getInstance(currentAccount);
        player = MusicPlayer.getInstance(currentAccount);
        cloud = MusicCloud.getInstance(currentAccount);
        library.ensureLoaded();
        library.addListener(this);
        player.addListener(this);
        cloud.addListener(this);
        cloud.start();
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        library.removeListener(this);
        player.removeListener(this);
        cloud.removeListener(this);
        AndroidUtilities.cancelRunOnUIThread(updateRowsRunnable);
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

    @Override
    public GlassSourceRenderNode getGlassSource() {
        return getBaseSimpleGlass().getGlassSource();
    }

    @Override
    public GlassSourceRenderNode getFrostedGlassSource() {
        return getBaseSimpleGlass().getFrostedGlassSource();
    }

    @Override
    public boolean canParentTabsSlide(MotionEvent ev, boolean forward) {
        if (listView == null || isSearching()) {
            return !isSearching();
        }
        // The playlist and artist shelves and the section pills scroll sideways first.
        final View child = listView.findChildViewUnder(ev.getX() - listView.getLeft(), ev.getY() - listView.getTop());
        if (child instanceof PlaylistShelf || child instanceof ArtistShelf || child instanceof ChipsView) {
            return !child.canScrollHorizontally(forward ? 1 : -1);
        }
        return true;
    }

    @Override
    public void onParentScrollToTop() {
        if (listView != null) {
            listView.smoothScrollToPosition(0);
        }
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        if (!hasMainTabs) {
            simpleActionBar.setBackButtonDrawable(new BackDrawable(false));
        }
        simpleActionBar.setTitle(getString(R.string.MusicTab));
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_ADD) {
                    MusicAddSheet.show(MusicActivity.this, null);
                } else if (id == MENU_NEW_PLAYLIST) {
                    MusicNewPlaylist.show(MusicActivity.this, null);
                }
            }
        });

        final SimpleActionBarMenu menu = simpleActionBar.createMenu();
        searchItem = menu.addItem(MENU_SEARCH, R.drawable.outline_header_search).setIsSearchField(true).setActionBarMenuItemSearchListener(new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
            @Override
            public void onSearchExpand() {
                query = "";
                updateRows();
            }

            @Override
            public void onSearchCollapse() {
                query = null;
                updateRows();
            }

            @Override
            public void onTextChanged(EditText editText) {
                query = editText.getText().toString();
                updateRows();
            }
        });
        searchItem.setSearchFieldHint(getString(R.string.MusicTabSearchHint));
        searchItem.setContentDescription(getString(R.string.Search));
        final ActionBarMenuItem addItem = menu.addItem(MENU_ADD, R.drawable.msg_add);
        addItem.setContentDescription(getString(R.string.MusicTabAddMusic));
        final ActionBarMenuItem otherItem = menu.addItem(MENU_OTHER, R.drawable.ic_ab_other);
        otherItem.setContentDescription(getString(R.string.AccDescrMoreOptions));
        otherItem.addSubItem(MENU_NEW_PLAYLIST, R.drawable.msg_add, getString(R.string.MusicTabNewPlaylist));

        contentView = new FrameLayout(context);
        fragmentView = contentView;

        listView = new RecyclerListView(context, resourceProvider) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                final int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    touching = true;
                    touchedAt = SystemClock.elapsedRealtime();
                }
                final boolean result = super.dispatchTouchEvent(ev);
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    touching = false;
                    if (rowsPending) {
                        rowsPending = false;
                        // After the tap's click, which runs right after the lift.
                        AndroidUtilities.cancelRunOnUIThread(updateRowsRunnable);
                        AndroidUtilities.runOnUIThread(updateRowsRunnable, 100);
                    }
                }
                return result;
            }

            @Override
            protected boolean allowSelectChildAtPosition(View child) {
                // A shelf is a row of its own taps; pressing between its cards highlights nothing.
                return !(child instanceof PlaylistShelf || child instanceof ArtistShelf);
            }
        };
        // Rounder than Telegram's 16 dp settings cards: these hold covers, which are rounded too.
        listView.setSections(dp(12), dp(20), false);
        listView.setSectionsDrawBackground(true);
        listView.setLayoutManager(layoutManager = new LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false));
        listView.setVerticalScrollBarEnabled(false);
        listView.setItemAnimator(null);
        listView.setAdapter(adapter = new ListAdapter(context));
        listView.setOnItemClickListener((view, position) -> onRowClick(view, position));
        listView.setOnItemLongClickListener((view, position) -> onRowLongClick(view, position));
        contentView.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        miniPlayer = new MiniPlayerView(context);
        miniPlayer.setVisibility(View.GONE);
        contentView.addView(miniPlayer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 60, Gravity.BOTTOM, 12, 0, 12, 0));

        if (hasMainTabs) {
            ViewCompat.setOnApplyWindowInsetsListener(fragmentView, this::onInsetsInternal);
        }
        updateRows();
        updateMiniPlayer();
        return fragmentView;
    }

    @Override
    public void onResume() {
        super.onResume();
        library.checkAlbums(library.getLibraryTracks());
        cloud.refreshAll();
        updateRows();
        updateMiniPlayer();
    }

    private final Runnable updateRowsRunnable = this::updateRows;

    @Override
    public void onPause() {
        super.onPause();
        // A touch that ends on another screen never lifts here.
        touching = false;
    }

    @Override
    public void onCloudError(MusicLibrary.Playlist p, String text) {
        if (text != null && fragmentView != null && fragmentView.isShown()) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, text, MusicPlaylistActivity.MESSAGE_LINES).show();
        }
    }

    /** Someone started or stopped listening together in a shared playlist: the banner follows. */
    @Override
    public void onSessionChanged(MusicLibrary.Playlist p) {
        AndroidUtilities.cancelRunOnUIThread(updateRowsRunnable);
        AndroidUtilities.runOnUIThread(updateRowsRunnable, 150);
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
        if (miniPlayer != null) {
            miniPlayer.updateColors();
        }
    }

    // ------------------------------------------------------------------ insets

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        navigationBarHeight = bottom;
        updateListPadding();
    }

    private int tabsHeight() {
        return hasMainTabs ? dp(DialogsActivity.MAIN_TABS_HEIGHT + DialogsActivity.MAIN_TABS_MARGIN) : 0;
    }

    private void updateListPadding() {
        if (listView == null) {
            return;
        }
        final boolean mini = miniPlayer != null && miniPlayer.getVisibility() == View.VISIBLE;
        final int extra = (hasMainTabs ? dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS) : 0) + (mini ? dp(68) : 0);
        BaseFragmentSimpleGlass.setListViewParams(listView, mSystemInsets.top, mSystemInsets.bottom, ActionBar.getCurrentActionBarHeight(), extra);
        if (miniPlayer != null) {
            final FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) miniPlayer.getLayoutParams();
            lp.bottomMargin = navigationBarHeight + tabsHeight() + dp(8);
            miniPlayer.setLayoutParams(lp);
        }
    }

    // ------------------------------------------------------------------ data

    @Override
    public void onMusicLibraryChanged() {
        updateRows();
    }

    @Override
    public void onMusicPlayerChanged() {
        updateMiniPlayer();
        if (listView != null) {
            for (int i = 0; i < listView.getChildCount(); i++) {
                final View child = listView.getChildAt(i);
                if (child instanceof MusicTrackCell) {
                    final int position = listView.getChildAdapterPosition(child);
                    if (position >= 0 && position < rows.size() && rows.get(position).data instanceof MusicLibrary.Track) {
                        final MusicLibrary.Track track = (MusicLibrary.Track) rows.get(position).data;
                        ((MusicTrackCell) child).setCurrent(track == player.currentTrack(), player.isPlaying());
                    }
                }
            }
        }
    }

    @Override
    public void onMusicPlayerProgress() {
        if (miniPlayer != null && miniPlayer.getVisibility() == View.VISIBLE) {
            miniPlayer.updateProgress();
        }
    }

    private boolean isSearching() {
        return query != null;
    }

    @SuppressLint("NotifyDataSetChanged")
    private void updateRows() {
        if (adapter == null) {
            return;
        }
        // A press held for long is a scroll or a stuck touch, not a tap: rows go on being made then.
        if (touching && SystemClock.elapsedRealtime() - touchedAt < 3000) {
            rowsPending = true;
            return;
        }
        rowsPending = false;
        rows.clear();
        if (isSearching()) {
            fillSearch();
        } else {
            rows.add(new Row(TYPE_CHIPS));
            if (library.isEmpty()) {
                rows.add(new Row(TYPE_EMPTY));
            } else if (currentTab == TAB_ALL) {
                fillAll();
            } else if (currentTab == TAB_PLAYLISTS) {
                fillPlaylists();
            } else if (currentTab == TAB_ARTISTS) {
                fillArtists();
            } else {
                fillAlbums();
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void addHeader(CharSequence text) {
        final Row header = new Row(TYPE_HEADER);
        header.text = text;
        rows.add(header);
    }

    /** A section title that opens its whole list, like the pill of the same name. */
    private void addHeader(CharSequence text, int tab) {
        final Row header = new Row(TYPE_HEADER);
        header.text = text;
        header.data = tab;
        rows.add(header);
    }

    private void selectTab(int tab) {
        if (currentTab != tab) {
            currentTab = tab;
            updateRows();
            layoutManager.scrollToPositionWithOffset(0, 0);
        }
    }

    private void addShadow() {
        rows.add(new Row(TYPE_SHADOW));
    }

    private void addAction(int id, CharSequence text, int icon, boolean divider) {
        final Row row = new Row(TYPE_ACTION);
        row.id = id;
        row.text = text;
        row.data = icon;
        row.divider = divider;
        rows.add(row);
    }

    private void addTracks(List<MusicLibrary.Track> list) {
        for (int i = 0; i < list.size(); i++) {
            final Row row = new Row(TYPE_TRACK);
            row.data = list.get(i);
            row.divider = i < list.size() - 1;
            rows.add(row);
        }
    }

    private void fillAll() {
        final List<MusicLibrary.Playlist> playlists = library.getPlaylists();
        MusicLibrary.Playlist live = null;
        for (MusicLibrary.Playlist p : playlists) {
            if (p.isShared() && !library.liveListeners(p).isEmpty() && !player.inSession(p)) {
                live = p;
                break;
            }
        }
        if (live != null) {
            final Row row = new Row(TYPE_LIVE);
            row.data = live;
            rows.add(row);
            addShadow();
        }

        addHeader(getString(R.string.MusicTabPlaylists), playlists.isEmpty() ? -1 : TAB_PLAYLISTS);
        rows.add(new Row(TYPE_PLAYLIST_SHELF));
        addShadow();

        final List<MusicLibrary.Artist> artists = library.getArtists();
        if (!artists.isEmpty()) {
            addHeader(getString(R.string.MusicTabArtists), TAB_ARTISTS);
            rows.add(new Row(TYPE_ARTIST_SHELF));
            addShadow();
        }

        final List<MusicLibrary.Track> tracks = library.getLibraryTracks();
        addHeader(LocaleController.formatPluralString("MusicTabSongsCount", tracks.size()));
        if (tracks.size() > 1) {
            addAction(ACTION_SHUFFLE, getString(R.string.MusicTabShuffle), R.drawable.player_new_shuffle, true);
        }
        addAction(ACTION_ADD_MUSIC, getString(R.string.MusicTabAddMusic), R.drawable.msg_add, !tracks.isEmpty());
        addTracks(tracks);
        final Row info = new Row(TYPE_INFO);
        info.text = getString(R.string.MusicTabInfo);
        rows.add(info);
    }

    private void fillPlaylists() {
        final List<MusicLibrary.Playlist> playlists = library.getPlaylists();
        // Without a playlist, the row makes a new one.
        final Row fresh = new Row(TYPE_PLAYLIST);
        fresh.divider = !playlists.isEmpty();
        rows.add(fresh);
        for (int i = 0; i < playlists.size(); i++) {
            final Row row = new Row(TYPE_PLAYLIST);
            row.data = playlists.get(i);
            row.divider = i < playlists.size() - 1;
            rows.add(row);
        }
        final Row info = new Row(TYPE_INFO);
        info.text = getString(R.string.MusicTabPlaylistsInfo);
        rows.add(info);
    }

    private void fillArtists() {
        final List<MusicLibrary.Artist> artists = library.getArtists();
        for (int i = 0; i < artists.size(); i++) {
            final Row row = new Row(TYPE_ARTIST);
            row.data = artists.get(i);
            row.divider = i < artists.size() - 1;
            rows.add(row);
        }
        if (artists.isEmpty()) {
            final Row info = new Row(TYPE_INFO);
            info.text = getString(R.string.MusicTabNoArtists);
            rows.add(info);
        }
    }

    private void fillAlbums() {
        final List<MusicLibrary.Album> albums = library.getAlbums();
        for (int i = 0; i < albums.size(); i += 2) {
            final Row row = new Row(TYPE_ALBUM_PAIR);
            row.data = new MusicLibrary.Album[]{albums.get(i), i + 1 < albums.size() ? albums.get(i + 1) : null};
            rows.add(row);
        }
        final Row info = new Row(TYPE_INFO);
        info.text = getString(R.string.MusicTabAlbumsInfo);
        rows.add(info);
    }

    private void fillSearch() {
        if (TextUtils.isEmpty(query) || query.trim().isEmpty()) {
            final Row info = new Row(TYPE_INFO);
            info.text = getString(R.string.MusicTabSearchInfo);
            rows.add(info);
            return;
        }
        final MusicLibrary.SearchResult result = library.search(query, 30);
        if (result.total() == 0) {
            final Row info = new Row(TYPE_INFO);
            info.text = LocaleController.formatString(R.string.MusicTabNoResults, query.trim());
            rows.add(info);
            return;
        }
        if (!result.playlists.isEmpty()) {
            addHeader(getString(R.string.MusicTabPlaylists));
            for (int i = 0; i < result.playlists.size(); i++) {
                final Row row = new Row(TYPE_PLAYLIST);
                row.data = result.playlists.get(i);
                row.divider = i < result.playlists.size() - 1;
                rows.add(row);
            }
            addShadow();
        }
        if (!result.artists.isEmpty()) {
            addHeader(getString(R.string.MusicTabArtists));
            for (int i = 0; i < result.artists.size(); i++) {
                final Row row = new Row(TYPE_ARTIST);
                row.data = result.artists.get(i);
                row.divider = i < result.artists.size() - 1;
                rows.add(row);
            }
            addShadow();
        }
        if (!result.albums.isEmpty()) {
            addHeader(getString(R.string.MusicTabAlbums));
            for (int i = 0; i < result.albums.size(); i += 2) {
                final Row row = new Row(TYPE_ALBUM_PAIR);
                row.data = new MusicLibrary.Album[]{result.albums.get(i), i + 1 < result.albums.size() ? result.albums.get(i + 1) : null};
                rows.add(row);
            }
            addShadow();
        }
        if (!result.tracks.isEmpty()) {
            addHeader(getString(R.string.MusicTabSongs));
            addTracks(result.tracks);
            addShadow();
        }
    }

    // ------------------------------------------------------------------ actions

    private void onRowClick(View view, int position) {
        if (position < 0 || position >= rows.size()) {
            return;
        }
        final Row row = rows.get(position);
        if (row.type == TYPE_TRACK) {
            final MusicLibrary.Track track = (MusicLibrary.Track) row.data;
            if (player.isPlayingContext(MusicPlayer.CONTEXT_LIBRARY) && player.currentTrack() == track) {
                player.togglePlayPause();
            } else {
                player.play(MusicPlayer.CONTEXT_LIBRARY, library.getLibraryTracks(), track, 0);
            }
        } else if (row.type == TYPE_PLAYLIST && row.data == null) {
            MusicNewPlaylist.show(this, null);
        } else if (row.type == TYPE_PLAYLIST) {
            openPlaylist((MusicLibrary.Playlist) row.data, false);
        } else if (row.type == TYPE_ARTIST) {
            presentFragment(MusicCollectionActivity.forArtist(((MusicLibrary.Artist) row.data).name));
        } else if (row.type == TYPE_ACTION) {
            if (row.id == ACTION_ADD_MUSIC) {
                MusicAddSheet.show(this, null);
            } else if (row.id == ACTION_SHUFFLE) {
                final ArrayList<MusicLibrary.Track> shuffled = new ArrayList<>(library.getLibraryTracks());
                Collections.shuffle(shuffled);
                player.play(MusicPlayer.CONTEXT_LIBRARY, shuffled, null, 0);
            }
        } else if (row.type == TYPE_LIVE) {
            openPlaylist((MusicLibrary.Playlist) row.data, true);
        } else if (row.type == TYPE_HEADER && row.data instanceof Integer && (Integer) row.data >= 0) {
            selectTab((Integer) row.data);
        }
    }

    private boolean onRowLongClick(View view, int position) {
        if (position < 0 || position >= rows.size()) {
            return false;
        }
        final Row row = rows.get(position);
        if (row.type == TYPE_TRACK) {
            showTrackOptions(view, (MusicLibrary.Track) row.data);
            return true;
        }
        return false;
    }

    public void openPlaylist(MusicLibrary.Playlist playlist, boolean join) {
        if (playlist != null) {
            openPlaylist(playlist.id, join);
        }
    }

    private void openPlaylist(String playlistId, boolean join) {
        if (library.getPlaylist(playlistId) == null) {
            // Gone since the card was drawn: show the playlists as they are now.
            updateRows();
            return;
        }
        final MusicPlaylistActivity fragment = MusicPlaylistActivity.of(playlistId, join);
        // This tab's account, even if another one was selected since.
        fragment.setCurrentAccount(currentAccount);
        presentFragment(fragment);
    }

    void showTrackOptions(View anchor, MusicLibrary.Track track) {
        final ItemOptions options = ItemOptions.makeOptions(this, anchor);
        options.add(R.drawable.msg_add, getString(R.string.MusicTabAddToPlaylist), () -> MusicNewPlaylist.pickPlaylist(this, Collections.singletonList(track)));
        if (!track.isFromPhone() && track.dialogId != 0) {
            options.add(R.drawable.msg_message, getString(R.string.MusicTabShowInChat), () -> openMessage(track));
        }
        if (track.inLibrary) {
            options.add(R.drawable.msg_delete, getString(R.string.MusicTabRemove), true, () -> {
                final int index = library.libraryIndexOf(track);
                library.removeFromLibrary(track);
                BulletinFactory.of(this).createUndoBulletin(getString(R.string.MusicTabRemoved), () -> library.restoreToLibrary(track, index), null).show();
            });
        }
        options.show();
    }

    private void openMessage(MusicLibrary.Track track) {
        final Bundle args = new Bundle();
        if (track.dialogId > 0) {
            args.putLong("user_id", track.dialogId);
        } else {
            args.putLong("chat_id", -track.dialogId);
        }
        args.putInt("message_id", track.messageId);
        presentFragment(new ChatActivity(args));
    }

    // ------------------------------------------------------------------ mini player

    private void updateMiniPlayer() {
        if (miniPlayer == null) {
            return;
        }
        final MusicLibrary.Track track = player.currentTrack();
        final boolean show = track != null;
        if (show) {
            miniPlayer.set(track);
        }
        if ((miniPlayer.getVisibility() == View.VISIBLE) != show) {
            miniPlayer.setVisibility(show ? View.VISIBLE : View.GONE);
            updateListPadding();
        }
    }

    private void openNowPlaying() {
        final String ctx = player.getContext();
        if (ctx != null && ctx.startsWith("playlist:")) {
            final MusicLibrary.Playlist p = library.getPlaylist(ctx.substring("playlist:".length()));
            if (p != null) {
                openPlaylist(p, false);
                return;
            }
        }
        if (getParentActivity() != null) {
            showDialog(new AudioPlayerAlert(getContext(), getResourceProvider()));
        }
    }

    /** The song playing, above the tab bar: cover, title, artist, play/pause, next and a thin progress line. */
    private class MiniPlayerView extends FrameLayout {
        private final BackupImageView cover;
        private final TextView title;
        private final TextView subtitle;
        private final ImageView playButton;
        private final PlayPauseDrawable playDrawable;
        private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        private ImageView nextButton;
        /** Where the progress line ends, in whole pixels. */
        private int progressEnd;

        void updateColors() {
            setBackground(Theme.createRoundRectDrawable(dp(16), getThemedColor(Theme.key_windowBackgroundWhite)));
            title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            subtitle.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
            playButton.setColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            nextButton.setColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            progressPaint.setColor(getThemedColor(Theme.key_featuredStickers_addButton));
            trackPaint.setColor(Theme.multAlpha(getThemedColor(Theme.key_windowBackgroundWhiteGrayText), 0.2f));
            invalidate();
        }

        MiniPlayerView(Context context) {
            super(context);
            setWillNotDraw(false);
            setBackground(Theme.createRoundRectDrawable(dp(16), getThemedColor(Theme.key_windowBackgroundWhite)));
            setElevation(dp(6));
            setOnClickListener(v -> openNowPlaying());

            cover = new BackupImageView(context);
            addView(cover, LayoutHelper.createFrame(40, 40, Gravity.CENTER_VERTICAL | Gravity.LEFT, 10, 0, 0, 0));

            final LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);
            title = new TextView(context);
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            title.setTypeface(AndroidUtilities.bold());
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            texts.addView(title);
            subtitle = new TextView(context);
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
            texts.addView(subtitle);
            addView(texts, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 60, 0, 100, 0));

            playButton = new ImageView(context);
            playButton.setScaleType(ImageView.ScaleType.CENTER);
            playDrawable = new PlayPauseDrawable(20);
            playDrawable.setParent(playButton);
            playButton.setImageDrawable(playDrawable);
            playButton.setColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            playButton.setBackground(Theme.createSelectorDrawable(getThemedColor(Theme.key_listSelector), Theme.RIPPLE_MASK_CIRCLE_20DP));
            playButton.setOnClickListener(v -> player.togglePlayPause());
            addView(playButton, LayoutHelper.createFrame(44, 44, Gravity.CENTER_VERTICAL | Gravity.RIGHT, 0, 0, 48, 0));

            nextButton = new ImageView(context);
            nextButton.setScaleType(ImageView.ScaleType.CENTER);
            nextButton.setImageDrawable(new MusicIcons.SkipDrawable(true, dp(20)));
            nextButton.setColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            nextButton.setBackground(Theme.createSelectorDrawable(getThemedColor(Theme.key_listSelector), Theme.RIPPLE_MASK_CIRCLE_20DP));
            nextButton.setContentDescription(getString(R.string.MusicTabNext));
            nextButton.setOnClickListener(v -> player.next());
            addView(nextButton, LayoutHelper.createFrame(44, 44, Gravity.CENTER_VERTICAL | Gravity.RIGHT, 0, 0, 4, 0));

            progressPaint.setColor(getThemedColor(Theme.key_featuredStickers_addButton));
            trackPaint.setColor(Theme.multAlpha(getThemedColor(Theme.key_windowBackgroundWhiteGrayText), 0.2f));
        }

        void set(MusicLibrary.Track track) {
            title.setText(track.title);
            final String ctx = player.getContext();
            CharSequence sub = track.artistName() == null ? getString(R.string.AudioUnknownArtist) : track.artistName();
            if (ctx != null && ctx.startsWith("playlist:")) {
                final MusicLibrary.Playlist p = library.getPlaylist(ctx.substring("playlist:".length()));
                if (p != null) {
                    sub = sub + ", " + p.title;
                }
            }
            subtitle.setText(sub);
            final MessageObject messageObject = library.getMessageObject(track);
            MusicArt.setTrackCover(cover, track, messageObject, 40, 8);
            playDrawable.setPause(player.isPlaying(), true);
            playButton.setContentDescription(getString(player.isPlaying() ? R.string.AccActionPause : R.string.AccActionPlay));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            progressEnd = findProgressEnd();
            final float left = dp(16);
            final float right = getWidth() - dp(16);
            final float y = getHeight() - dp(3);
            rect.set(left, y, right, y + dp(2));
            canvas.drawRoundRect(rect, dp(1), dp(1), trackPaint);
            rect.set(left, y, progressEnd, y + dp(2));
            canvas.drawRoundRect(rect, dp(1), dp(1), progressPaint);
        }

        private int findProgressEnd() {
            final double duration = player.duration();
            final double progress = duration > 0 ? Math.min(1, player.position() / duration) : 0;
            return dp(16) + (int) Math.round((getWidth() - dp(32)) * progress);
        }

        /** Progress comes far more often than the line grows by a pixel. */
        void updateProgress() {
            if (findProgressEnd() != progressEnd) {
                invalidate();
            }
        }
    }

    // ------------------------------------------------------------------ adapter

    private class ListAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        ListAdapter(Context context) {
            this.context = context;
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).type;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            final int type = holder.getItemViewType();
            if (type == TYPE_HEADER) {
                final int position = holder.getAdapterPosition();
                return position >= 0 && position < rows.size() && opensTab(rows.get(position));
            }
            return type == TYPE_TRACK || type == TYPE_PLAYLIST || type == TYPE_ARTIST || type == TYPE_ACTION || type == TYPE_LIVE;
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view;
            switch (viewType) {
                case TYPE_CHIPS:
                    view = new ChipsView(context);
                    view.setTag(RecyclerListView.TAG_NOT_SECTION);
                    break;
                case TYPE_HEADER: {
                    // With room on the right for "Show all", level with the title.
                    final HeaderCell cell = new HeaderCell(context, Theme.key_windowBackgroundWhiteBlueHeader, 20, 7, 0, true, resourceProvider);
                    cell.getTextView2().setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueHeader));
                    ((FrameLayout.LayoutParams) cell.getTextView2().getLayoutParams()).topMargin = dp(16);
                    view = cell;
                    break;
                }
                case TYPE_TRACK: {
                    final MusicTrackCell cell = new MusicTrackCell(context, resourceProvider);
                    cell.setShowMenu(true);
                    view = cell;
                    break;
                }
                case TYPE_PLAYLIST:
                case TYPE_ARTIST:
                    view = new MusicRowCell(context, resourceProvider);
                    break;
                case TYPE_ALBUM_PAIR:
                    view = new AlbumPairView(context);
                    break;
                case TYPE_PLAYLIST_SHELF:
                    view = new PlaylistShelf(context);
                    break;
                case TYPE_ARTIST_SHELF:
                    view = new ArtistShelf(context);
                    break;
                case TYPE_SHADOW:
                    view = new ShadowSectionCell(context, 12, resourceProvider);
                    break;
                case TYPE_INFO:
                    view = new TextInfoPrivacyCell(context, resourceProvider);
                    break;
                case TYPE_ACTION: {
                    final TextCell cell = new TextCell(context, resourceProvider);
                    cell.setColors(Theme.key_windowBackgroundWhiteBlueText4, Theme.key_windowBackgroundWhiteBlueText4);
                    view = cell;
                    break;
                }
                case TYPE_EMPTY:
                    view = new EmptyView(context);
                    view.setTag(RecyclerListView.TAG_NOT_SECTION);
                    break;
                case TYPE_LIVE:
                default:
                    view = new LiveBannerView(context);
                    break;
            }
            view.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new RecyclerListView.Holder(view);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            final Row row = rows.get(position);
            switch (row.type) {
                case TYPE_CHIPS:
                    ((ChipsView) holder.itemView).update();
                    break;
                case TYPE_HEADER:
                    ((HeaderCell) holder.itemView).setText(row.text);
                    ((HeaderCell) holder.itemView).setText2(opensTab(row) ? getString(R.string.MusicTabShowAll) : "");
                    break;
                case TYPE_TRACK: {
                    final MusicTrackCell cell = (MusicTrackCell) holder.itemView;
                    final MusicLibrary.Track track = (MusicLibrary.Track) row.data;
                    final String artist = track.artistName() == null ? getString(R.string.AudioUnknownArtist) : track.artistName();
                    cell.set(track, library.getMessageObject(track), artist, 0, row.divider);
                    cell.setCurrent(track == player.currentTrack(), player.isPlaying());
                    cell.setHighlighted(library.recentlyAdded.contains(track.key));
                    cell.menuButton.setOnClickListener(v -> showTrackOptions(v, track));
                    break;
                }
                case TYPE_PLAYLIST: {
                    final MusicLibrary.Playlist p = (MusicLibrary.Playlist) row.data;
                    if (p == null) {
                        ((MusicRowCell) holder.itemView).setNew(getString(R.string.MusicTabNewPlaylist), row.divider);
                    } else {
                        ((MusicRowCell) holder.itemView).setPlaylist(p, playlistSubtitle(p), row.divider);
                    }
                    break;
                }
                case TYPE_ARTIST: {
                    final MusicLibrary.Artist artist = (MusicLibrary.Artist) row.data;
                    ((MusicRowCell) holder.itemView).setArtist(artist.name, LocaleController.formatPluralString("MusicTabSongsCount", artist.tracks.size()), row.divider);
                    break;
                }
                case TYPE_ALBUM_PAIR:
                    ((AlbumPairView) holder.itemView).set((MusicLibrary.Album[]) row.data);
                    break;
                case TYPE_PLAYLIST_SHELF:
                    ((PlaylistShelf) holder.itemView).update();
                    break;
                case TYPE_ARTIST_SHELF:
                    ((ArtistShelf) holder.itemView).update();
                    break;
                case TYPE_INFO:
                    ((TextInfoPrivacyCell) holder.itemView).setText(row.text);
                    break;
                case TYPE_ACTION:
                    ((TextCell) holder.itemView).setTextAndIcon(row.text, (Integer) row.data, row.divider);
                    break;
                case TYPE_LIVE:
                    ((LiveBannerView) holder.itemView).set((MusicLibrary.Playlist) row.data);
                    break;
            }
        }
    }

    private static boolean opensTab(Row row) {
        return row.type == TYPE_HEADER && row.data instanceof Integer && (Integer) row.data >= 0;
    }

    CharSequence playlistSubtitle(MusicLibrary.Playlist p) {
        final List<MusicLibrary.Track> tracks = library.playlistTracks(p);
        final StringBuilder sb = new StringBuilder(LocaleController.formatPluralString("MusicTabSongsCount", tracks.size()));
        if (!tracks.isEmpty()) {
            sb.append(", ").append(MusicLibrary.formatTotal(library.totalDuration(tracks)));
        }
        if (p.isShared()) {
            sb.append(", ").append(LocaleController.formatPluralString("MusicTabMembersCount", p.memberIds.size()));
        }
        return sb;
    }

    // ------------------------------------------------------------------ views

    /** All, Playlists, Artists, Albums: pills like the chat folders. */
    private class ChipsView extends HorizontalScrollView {
        private final LinearLayout layout;
        private final TextView[] chips = new TextView[4];

        ChipsView(Context context) {
            super(context);
            setHorizontalScrollBarEnabled(false);
            layout = new LinearLayout(context);
            layout.setOrientation(LinearLayout.HORIZONTAL);
            layout.setPadding(dp(14), dp(6), dp(14), dp(6));
            addView(layout);
            final int[] names = {R.string.MusicTabAll, R.string.MusicTabPlaylists, R.string.MusicTabArtists, R.string.MusicTabAlbums};
            for (int i = 0; i < 4; i++) {
                final int tab = i;
                final TextView chip = new TextView(context);
                chip.setText(getString(names[i]));
                chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
                chip.setTypeface(AndroidUtilities.bold());
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(dp(14), 0, dp(14), 0);
                chip.setOnClickListener(v -> selectTab(tab));
                chips[i] = chip;
                layout.addView(chip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 34, 0, 0, 8, 0));
            }
        }

        void update() {
            for (int i = 0; i < chips.length; i++) {
                final boolean selected = i == currentTab;
                final int accent = getThemedColor(Theme.key_featuredStickers_addButton);
                chips[i].setTextColor(selected ? getThemedColor(Theme.key_featuredStickers_buttonText) : getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
                chips[i].setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(17), selected ? accent : getThemedColor(Theme.key_windowBackgroundWhite), Theme.multAlpha(accent, 0.3f)));
                chips[i].setSelected(selected);
            }
        }
    }

    /** First run: the library is built from songs already in Telegram. */
    private class EmptyView extends LinearLayout {
        EmptyView(Context context) {
            super(context);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setPadding(dp(32), dp(48), dp(32), dp(32));

            final ImageView image = new ImageView(context);
            image.setImageResource(R.drawable.music_empty);
            addView(image, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

            final TextView title = new TextView(context);
            title.setText(getString(R.string.MusicTabEmptyTitle));
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
            title.setTypeface(AndroidUtilities.bold());
            title.setGravity(Gravity.CENTER);
            title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            addView(title, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 20, 0, 0));

            final TextView text = new TextView(context);
            text.setText(getString(R.string.MusicTabEmptyText));
            text.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            text.setGravity(Gravity.CENTER);
            text.setLineSpacing(dp(2), 1f);
            text.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
            addView(text, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 8, 0, 0));

            final TextView button = new TextView(context);
            button.setText(getString(R.string.MusicTabAddMusic));
            button.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            button.setTypeface(AndroidUtilities.bold());
            button.setGravity(Gravity.CENTER);
            button.setPadding(dp(28), 0, dp(28), 0);
            button.setTextColor(getThemedColor(Theme.key_featuredStickers_buttonText));
            button.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(22), getThemedColor(Theme.key_featuredStickers_addButton), Theme.multAlpha(0xFFFFFFFF, 0.2f)));
            button.setOnClickListener(v -> MusicAddSheet.show(MusicActivity.this, null));
            addView(button, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 44, Gravity.CENTER_HORIZONTAL, 0, 24, 0, 0));
        }
    }

    /** "Maya, Leo and Nora are listening" with a way to join them. */
    private class LiveBannerView extends FrameLayout {
        private final MusicAvatarsView avatars;
        private final LinearLayout texts;
        private final TextView title;
        private final TextView subtitle;
        private final TextView join;

        LiveBannerView(Context context) {
            super(context);
            avatars = new MusicAvatarsView(context, 30);
            addView(avatars, LayoutHelper.createFrame(76, 36, Gravity.CENTER_VERTICAL | Gravity.LEFT, 14, 0, 0, 0));

            texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);
            title = new TextView(context);
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            title.setTypeface(AndroidUtilities.bold());
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            texts.addView(title);
            subtitle = new TextView(context);
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGreenText));
            texts.addView(subtitle);
            addView(texts, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 96, 0, 92, 0));

            join = new TextView(context);
            join.setText(getString(R.string.MusicTabJoin));
            join.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            join.setTypeface(AndroidUtilities.bold());
            join.setGravity(Gravity.CENTER);
            join.setPadding(dp(16), 0, dp(16), 0);
            join.setTextColor(getThemedColor(Theme.key_featuredStickers_buttonText));
            join.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(16), getThemedColor(Theme.key_featuredStickers_addButton), Theme.multAlpha(0xFFFFFFFF, 0.2f)));
            addView(join, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, 32, Gravity.CENTER_VERTICAL | Gravity.RIGHT, 0, 0, 14, 0));
        }

        void set(MusicLibrary.Playlist p) {
            final List<Long> live = library.liveListeners(p);
            avatars.setPeople(live, true);
            // The names stand next to the photos, whether there is one or three.
            ((LayoutParams) texts.getLayoutParams()).leftMargin = dp(14) + avatars.peopleWidth() + dp(10);
            texts.requestLayout();
            // Read as one sentence over two lines: "Maya, Leo and 2 others / listening to 🎉 Today's Party".
            title.setText(MusicFormat.joinNames(live));
            subtitle.setText(LocaleController.formatString(R.string.MusicTabListeningTo, MusicArt.titleOf(p)));
            setContentDescription(MusicFormat.listening(live) + ", " + p.title);
            join.setOnClickListener(v -> openPlaylist(p, true));
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(dp(64), MeasureSpec.EXACTLY));
        }
    }

    /** Playlist cards with 140 dp covers, the first one making a new playlist. */
    private class PlaylistShelf extends RecyclerListView {
        private final ArrayList<MusicLibrary.Playlist> items = new ArrayList<>();

        PlaylistShelf(Context context) {
            super(context);
            setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
            setPadding(dp(10), 0, dp(10), dp(12));
            setClipToPadding(false);
            setAdapter(new SelectionAdapter() {
                @Override
                public boolean isEnabled(RecyclerView.ViewHolder holder) {
                    return true;
                }

                @Override
                public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
                    return new Holder(new CardView(parent.getContext(), 140, false));
                }

                @Override
                public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
                    final CardView card = (CardView) holder.itemView;
                    // A click on the card itself: a list inside a list does not pass item clicks on reliably. The card
                    // keeps its playlist's id, not its place, which is unknown while the shelf is being refreshed.
                    if (position == 0) {
                        card.setNew(getString(R.string.MusicTabNewPlaylist));
                        card.setOnClickListener(v -> MusicNewPlaylist.show(MusicActivity.this, null));
                    } else {
                        final MusicLibrary.Playlist p = items.get(position - 1);
                        card.set(MusicArt.playlistCover(p, dp(18)), p.title, LocaleController.formatPluralString("MusicTabSongsCount", p.items.size()), p.isShared() ? library.liveListeners(p).size() : -1);
                        final String playlistId = p.id;
                        card.setOnClickListener(v -> openPlaylist(playlistId, false));
                    }
                }

                @Override
                public int getItemCount() {
                    return items.size() + 1;
                }
            });
        }

        @SuppressLint("NotifyDataSetChanged")
        void update() {
            items.clear();
            items.addAll(library.getPlaylists());
            getAdapter().notifyDataSetChanged();
        }

        @Override
        public void setEnabled(boolean enabled) {
            // The list around it turns off rows it doesn't treat as tappable, and a turned-off list
            // never takes a swipe over from the card under the finger: a shelf stays on, so it scrolls.
            super.setEnabled(true);
        }
    }

    /** Artists as round avatars. */
    private class ArtistShelf extends RecyclerListView {
        private final ArrayList<MusicLibrary.Artist> items = new ArrayList<>();

        ArtistShelf(Context context) {
            super(context);
            setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
            setPadding(dp(10), 0, dp(10), dp(12));
            setClipToPadding(false);
            setAdapter(new SelectionAdapter() {
                @Override
                public boolean isEnabled(RecyclerView.ViewHolder holder) {
                    return true;
                }

                @Override
                public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
                    return new Holder(new CardView(parent.getContext(), 76, true));
                }

                @Override
                public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
                    final MusicLibrary.Artist a = items.get(position);
                    ((CardView) holder.itemView).set(MusicArt.artistCover(a.name), a.name, null, -1);
                    final String name = a.name;
                    holder.itemView.setOnClickListener(v -> presentFragment(MusicCollectionActivity.forArtist(name)));
                }

                @Override
                public int getItemCount() {
                    return items.size();
                }
            });
        }

        @SuppressLint("NotifyDataSetChanged")
        void update() {
            items.clear();
            items.addAll(library.getArtists());
            getAdapter().notifyDataSetChanged();
        }

        @Override
        public void setEnabled(boolean enabled) {
            // Stays on so it scrolls; see PlaylistShelf.
            super.setEnabled(true);
        }
    }

    /** A cover with a title and a subtitle under it; round for artists. */
    private class CardView extends LinearLayout {
        private final BackupImageView image;
        private final TextView title;
        private final TextView subtitle;
        private final TextView liveBadge;
        private final int size;

        CardView(Context context, int sizeDp, boolean round) {
            super(context);
            this.size = sizeDp;
            setOrientation(VERTICAL);
            setPadding(dp(6), dp(4), dp(6), 0);
            final FrameLayout imageFrame = new FrameLayout(context);
            image = new BackupImageView(context);
            image.setRoundRadius(round ? dp(sizeDp / 2f) : dp(18));
            imageFrame.addView(image, LayoutHelper.createFrame(sizeDp, sizeDp));
            liveBadge = new TextView(context);
            liveBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            liveBadge.setTypeface(AndroidUtilities.bold());
            liveBadge.setTextColor(0xFFFFFFFF);
            liveBadge.setPadding(dp(7), 0, dp(7), 0);
            liveBadge.setGravity(Gravity.CENTER);
            liveBadge.setBackground(Theme.createRoundRectDrawable(dp(10), getThemedColor(Theme.key_chats_onlineCircle)));
            liveBadge.setVisibility(GONE);
            imageFrame.addView(liveBadge, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, 20, Gravity.LEFT | Gravity.TOP, 8, 8, 0, 0));
            addView(imageFrame, LayoutHelper.createLinear(sizeDp, sizeDp, round ? Gravity.CENTER_HORIZONTAL : Gravity.LEFT));

            title = new TextView(context);
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            title.setTypeface(AndroidUtilities.bold());
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setGravity(round ? Gravity.CENTER : Gravity.LEFT);
            title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            addView(title, LayoutHelper.createLinear(sizeDp, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));

            subtitle = new TextView(context);
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
            addView(subtitle, LayoutHelper.createLinear(sizeDp, LayoutHelper.WRAP_CONTENT));
            setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(16), 0, getThemedColor(Theme.key_listSelector)));
        }

        void set(android.graphics.drawable.Drawable cover, CharSequence titleText, CharSequence subtitleText, int live) {
            image.setImageDrawable(cover);
            title.setText(titleText);
            // A card that showed New playlist (in accent) can come back for a playlist once the shelf scrolls.
            title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            subtitle.setText(subtitleText);
            subtitle.setVisibility(subtitleText == null ? GONE : VISIBLE);
            liveBadge.setVisibility(live > 0 ? VISIBLE : GONE);
            if (live > 0) {
                liveBadge.setText(LocaleController.formatString(R.string.MusicTabLiveCount, live));
            }
            setContentDescription(subtitleText == null ? titleText : titleText + ", " + subtitleText);
        }

        void setNew(CharSequence text) {
            // A tonal accent tile, like the Add songs button: an action, not an empty cover.
            final int accent = getThemedColor(Theme.key_featuredStickers_addButton);
            image.setImageDrawable(new MusicIcons.NewPlaylistDrawable(Theme.multAlpha(accent, 0.12f), accent, dp(18)));
            title.setText(text);
            title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4));
            subtitle.setVisibility(GONE);
            liveBadge.setVisibility(GONE);
            setContentDescription(text);
        }
    }

    /** Two album covers side by side. */
    private class AlbumPairView extends LinearLayout {
        private final AlbumView left;
        private final AlbumView right;

        AlbumPairView(Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            setPadding(dp(10), dp(6), dp(10), dp(6));
            left = new AlbumView(context);
            right = new AlbumView(context);
            addView(left, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
            addView(right, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        }

        void set(MusicLibrary.Album[] pair) {
            left.set(pair[0]);
            right.set(pair[1]);
        }
    }

    private class AlbumView extends LinearLayout {
        private final BackupImageView image;
        private final TextView title;
        private final TextView subtitle;

        AlbumView(Context context) {
            super(context);
            setOrientation(VERTICAL);
            setPadding(dp(6), dp(4), dp(6), dp(4));
            image = new BackupImageView(context) {
                @Override
                protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                    super.onMeasure(widthMeasureSpec, widthMeasureSpec);
                }
            };
            image.setRoundRadius(dp(14));
            addView(image, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            title = new TextView(context);
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            title.setTypeface(AndroidUtilities.bold());
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));
            subtitle = new TextView(context);
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
            addView(subtitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(16), 0, getThemedColor(Theme.key_listSelector)));
        }

        void set(MusicLibrary.Album album) {
            if (album == null) {
                setVisibility(INVISIBLE);
                setOnClickListener(null);
                return;
            }
            setVisibility(VISIBLE);
            final MusicLibrary.Track first = album.tracks.get(0);
            final MessageObject messageObject = library.getMessageObject(first);
            final int[] hues = MusicArt.huesFor(album.title + album.artist);
            image.setRoundRadius(dp(14));
            if (messageObject != null && (messageObject.audioCover != null || messageObject.getDocument() != null && !messageObject.getDocument().thumbs.isEmpty())) {
                MusicArt.setTrackCover(image, first, messageObject, 160, 14);
            } else {
                image.setImageDrawable(new MusicArt.CoverDrawable(hues[0], hues[1], MusicArt.initials(album.title), dp(14)));
            }
            title.setText(album.title);
            subtitle.setText(TextUtils.isEmpty(album.artist) ? LocaleController.formatPluralString("MusicTabSongsCount", album.tracks.size()) : album.artist);
            setContentDescription(album.title + ", " + album.artist);
            setOnClickListener(v -> presentFragment(MusicCollectionActivity.forAlbum(album.key())));
        }
    }
}
