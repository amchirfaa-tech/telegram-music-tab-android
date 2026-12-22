/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.messenger.music.MusicPlayer;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BackDrawable;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** An artist's or an album's songs, with Play and Shuffle. */
public class MusicCollectionActivity extends BaseFragment implements MusicLibrary.Listener, MusicPlayer.Listener {

    public static MusicCollectionActivity forArtist(String name) {
        final Bundle args = new Bundle();
        args.putString("artist", name);
        return new MusicCollectionActivity(args);
    }

    public static MusicCollectionActivity forAlbum(String key) {
        final Bundle args = new Bundle();
        args.putString("album", key);
        return new MusicCollectionActivity(args);
    }

    private MusicLibrary library;
    private MusicPlayer player;
    private String artistName;
    private String albumKey;
    private final ArrayList<MusicLibrary.Track> tracks = new ArrayList<>();
    private String title;
    private String subtitle;

    private RecyclerListView listView;
    private ListAdapter adapter;

    public MusicCollectionActivity(Bundle args) {
        super(args);
    }

    @Override
    public boolean onFragmentCreate() {
        library = MusicLibrary.getInstance(currentAccount);
        player = MusicPlayer.getInstance(currentAccount);
        artistName = arguments.getString("artist");
        albumKey = arguments.getString("album");
        library.addListener(this);
        player.addListener(this);
        load();
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        library.removeListener(this);
        player.removeListener(this);
        super.onFragmentDestroy();
    }

    private String context() {
        return artistName != null ? MusicPlayer.artistContext(artistName) : MusicPlayer.albumContext(albumKey);
    }

    private void load() {
        tracks.clear();
        if (artistName != null) {
            final MusicLibrary.Artist artist = library.getArtist(artistName);
            title = artist != null ? artist.name : artistName;
            if (artist != null) {
                tracks.addAll(artist.tracks);
            }
        } else {
            final MusicLibrary.Album album = library.getAlbum(albumKey);
            title = album != null ? album.title : "";
            if (album != null) {
                tracks.addAll(album.tracks);
                subtitle = album.artist;
            }
        }
        final String count = LocaleController.formatPluralString("MusicTabSongsCount", tracks.size()) + ", " + MusicLibrary.formatTotal(library.totalDuration(tracks));
        subtitle = TextUtils.isEmpty(subtitle) ? count : subtitle + ", " + count;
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
    public View createView(Context context) {
        setHasOwnBackground(true);
        simpleActionBar.setBackButtonDrawable(new BackDrawable(false));
        simpleActionBar.setTitle(title);
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        final FrameLayout contentView = new FrameLayout(context);
        fragmentView = contentView;
        listView = new RecyclerListView(context, resourceProvider);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setLayoutManager(new LinearLayoutManager(context));
        listView.setVerticalScrollBarEnabled(false);
        listView.setItemAnimator(null);
        listView.setAdapter(adapter = new ListAdapter(context));
        listView.setOnItemClickListener((view, position) -> {
            final int index = position - 1;
            if (index < 0 || index >= tracks.size()) {
                return;
            }
            final MusicLibrary.Track track = tracks.get(index);
            if (player.isPlayingContext(context()) && player.currentTrack() == track) {
                player.togglePlayPause();
            } else {
                player.play(context(), tracks, track, 0);
            }
        });
        listView.setOnItemLongClickListener((view, position) -> {
            final int index = position - 1;
            if (index < 0 || index >= tracks.size()) {
                return false;
            }
            MusicPlaylistPicker.show(this, Collections.singletonList(tracks.get(index)));
            return true;
        });
        contentView.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        return fragmentView;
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

    @SuppressLint("NotifyDataSetChanged")
    @Override
    public void onMusicLibraryChanged() {
        load();
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    @Override
    public void onMusicPlayerChanged() {
        if (listView == null) {
            return;
        }
        for (int i = 0; i < listView.getChildCount(); i++) {
            final View child = listView.getChildAt(i);
            final int index = listView.getChildAdapterPosition(child) - 1;
            if (child instanceof MusicTrackCell && index >= 0 && index < tracks.size()) {
                ((MusicTrackCell) child).setCurrent(tracks.get(index) == player.currentTrack(), player.isPlaying());
            }
        }
    }

    private class ListAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        ListAdapter(Context context) {
            this.context = context;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return holder.getItemViewType() == 1;
        }

        @Override
        public int getItemViewType(int position) {
            return position == 0 ? 0 : 1;
        }

        @Override
        public int getItemCount() {
            return tracks.size() + 1;
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            final View view = viewType == 0 ? new HeaderView(context) : new MusicTrackCell(context, resourceProvider);
            view.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new RecyclerListView.Holder(view);
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            if (position == 0) {
                ((HeaderView) holder.itemView).update();
                return;
            }
            final MusicLibrary.Track track = tracks.get(position - 1);
            final MusicTrackCell cell = (MusicTrackCell) holder.itemView;
            final String sub = artistName != null
                ? (TextUtils.isEmpty(track.album) ? MusicFormat.time(track.duration) : track.album)
                : MusicFormat.time(track.duration);
            cell.set(track, library.getMessageObject(track), null, sub, 0, position < tracks.size());
            cell.setCurrent(track == player.currentTrack(), player.isPlaying());
        }
    }

    /** Big cover, title, subtitle, Play and Shuffle. */
    private class HeaderView extends LinearLayout {
        private final BackupImageView cover;
        private final TextView titleView;
        private final TextView subtitleView;

        HeaderView(Context context) {
            super(context);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setPadding(0, dp(20), 0, dp(16));
            setTag(RecyclerListView.TAG_NOT_SECTION);

            cover = new BackupImageView(context);
            addView(cover, LayoutHelper.createLinear(132, 132, Gravity.CENTER_HORIZONTAL));

            titleView = new TextView(context);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
            titleView.setTypeface(AndroidUtilities.bold());
            titleView.setGravity(Gravity.CENTER);
            titleView.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            addView(titleView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 24, 14, 24, 0));

            subtitleView = new TextView(context);
            subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            subtitleView.setGravity(Gravity.CENTER);
            subtitleView.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
            addView(subtitleView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 24, 4, 24, 0));

            final LinearLayout buttons = new LinearLayout(context);
            buttons.setOrientation(HORIZONTAL);
            buttons.addView(button(context, getString(R.string.MusicTabPlay), true, v -> player.play(context(), tracks, null, 0)), LayoutHelper.createLinear(0, 48, 1f, 0, 0, 6, 0));
            buttons.addView(button(context, getString(R.string.MusicTabShuffle), false, v -> {
                final ArrayList<MusicLibrary.Track> shuffled = new ArrayList<>(tracks);
                Collections.shuffle(shuffled);
                player.play(context(), shuffled, null, 0);
            }), LayoutHelper.createLinear(0, 48, 1f, 6, 0, 0, 0));
            addView(buttons, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 16, 18, 16, 0));
        }

        private TextView button(Context context, CharSequence text, boolean filled, OnClickListener click) {
            final TextView view = new TextView(context);
            view.setText(text);
            view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            view.setTypeface(AndroidUtilities.bold());
            view.setGravity(Gravity.CENTER);
            final int accent = getThemedColor(Theme.key_featuredStickers_addButton);
            view.setTextColor(filled ? getThemedColor(Theme.key_featuredStickers_buttonText) : accent);
            view.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(24), filled ? accent : Theme.multAlpha(accent, 0.12f), Theme.multAlpha(filled ? 0xFFFFFFFF : accent, 0.2f)));
            view.setOnClickListener(click);
            return view;
        }

        void update() {
            if (artistName != null) {
                cover.setRoundRadius(dp(66));
                cover.setImageDrawable(MusicArt.artistCover(title));
            } else {
                cover.setRoundRadius(dp(20));
                final List<MusicLibrary.Track> list = tracks;
                if (!list.isEmpty()) {
                    MusicArt.setTrackCover(cover, list.get(0), library.getMessageObject(list.get(0)), null, 132, 20);
                }
            }
            titleView.setText(title);
            subtitleView.setText(subtitle);
        }
    }
}
