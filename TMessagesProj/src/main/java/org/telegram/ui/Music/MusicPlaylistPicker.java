/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.LocaleController.getString;

import android.view.ViewGroup;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.RecyclerListView;

import java.util.List;

/** "Add to playlist": the playlists with their pictures, and first of all a new one. */
final class MusicPlaylistPicker extends BottomSheet {

    static void show(BaseFragment fragment, List<MusicLibrary.Track> tracks) {
        if (fragment.getParentActivity() != null) {
            fragment.showDialog(new MusicPlaylistPicker(fragment, tracks));
        }
    }

    private MusicPlaylistPicker(BaseFragment fragment, List<MusicLibrary.Track> tracks) {
        super(fragment.getParentActivity(), false, fragment.getResourceProvider());
        fixNavigationBar();
        setTitle(getString(R.string.MusicTabAddToPlaylist), true);
        final MusicLibrary library = MusicLibrary.getInstance(fragment.getCurrentAccount());
        final List<MusicLibrary.Playlist> playlists = library.getPlaylists();
        final RecyclerListView list = new RecyclerListView(getContext(), resourcesProvider);
        list.setLayoutManager(new LinearLayoutManager(getContext()));
        list.setVerticalScrollBarEnabled(false);
        list.setAdapter(new RecyclerListView.SelectionAdapter() {
            @Override
            public boolean isEnabled(RecyclerView.ViewHolder holder) {
                return true;
            }

            @Override
            public int getItemCount() {
                return 1 + playlists.size();
            }

            @Override
            public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
                final MusicRowCell cell = new MusicRowCell(getContext(), resourcesProvider);
                cell.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return new RecyclerListView.Holder(cell);
            }

            @Override
            public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
                final MusicRowCell cell = (MusicRowCell) holder.itemView;
                if (position == 0) {
                    cell.setNew(getString(R.string.MusicTabNewPlaylist), false);
                } else {
                    final MusicLibrary.Playlist p = playlists.get(position - 1);
                    cell.setPlaylist(p, MusicFormat.playlistLine(library, p), false);
                }
            }
        });
        list.setOnItemClickListener((view, position) -> {
            dismiss();
            if (position == 0) {
                fragment.presentFragment(MusicEditPlaylistActivity.forNew(tracks));
                return;
            }
            final MusicLibrary.Playlist p = playlists.get(position - 1);
            final int added = library.addToPlaylist(p, tracks, MusicLibrary.ME);
            BulletinFactory.of(fragment).createSimpleBulletin(R.raw.done, added == 0
                ? LocaleController.formatString(R.string.MusicTabAlreadyIn, p.title)
                : LocaleController.formatString(R.string.MusicTabAddedToPlaylist, p.title, LocaleController.formatPluralString("MusicTabSongsCount", added))).show();
        });
        setCustomView(list);
    }

    /** The list takes the finger; from its first row on, dragging down moves the sheet. */
    @Override
    protected boolean canDismissWithSwipe() {
        return false;
    }
}
