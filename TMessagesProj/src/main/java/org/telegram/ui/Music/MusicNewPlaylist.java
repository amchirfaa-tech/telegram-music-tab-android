/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.CheckBox2;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.List;

/** New playlist (name, cover emoji and colours, optional members) and "Add to playlist". */
final class MusicNewPlaylist {

    private MusicNewPlaylist() {
    }

    /** The first colour that fewest playlists have, so a new one can be told apart at a glance. */
    private static int freshColor(MusicLibrary library) {
        final int[] used = new int[MusicLibrary.PLAYLIST_HUES.length];
        for (MusicLibrary.Playlist p : library.getPlaylists()) {
            for (int i = 0; i < used.length; i++) {
                if (p.hue1 == MusicLibrary.PLAYLIST_HUES[i]) {
                    used[i]++;
                }
            }
        }
        int best = 0;
        for (int i = 1; i < used.length; i++) {
            if (used[i] < used[best]) {
                best = i;
            }
        }
        return best;
    }

    static void show(BaseFragment fragment, List<MusicLibrary.Track> tracks) {
        final Context context = fragment.getParentActivity();
        if (context == null) {
            return;
        }
        final Theme.ResourcesProvider rp = fragment.getResourceProvider();
        final MusicLibrary library = MusicLibrary.getInstance(fragment.getCurrentAccount());
        final int[] emoji = {0};
        final int[] hue = {freshColor(library)};
        final ArrayList<Long> members = new ArrayList<>();

        final LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);

        final ImageView preview = new ImageView(context);
        final Runnable updatePreview = () -> preview.setImageDrawable(new MusicArt.CoverDrawable(
            MusicLibrary.PLAYLIST_HUES[hue[0]], MusicLibrary.PLAYLIST_HUES[hue[0]] + 60, MusicLibrary.PLAYLIST_EMOJI[emoji[0]], dp(16)));
        updatePreview.run();
        layout.addView(preview, LayoutHelper.createLinear(84, 84, Gravity.CENTER_HORIZONTAL, 0, 4, 0, 12));

        final EditTextBoldCursor name = new EditTextBoldCursor(context);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        name.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp));
        name.setHintText(getString(R.string.MusicTabPlaylistName));
        name.setHintColor(Theme.getColor(Theme.key_dialogTextGray3, rp));
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setBackground(null);
        name.setLineColors(Theme.getColor(Theme.key_dialogInputField, rp), Theme.getColor(Theme.key_dialogInputFieldActivated, rp), Theme.getColor(Theme.key_text_RedBold, rp));
        name.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, rp));
        name.setCursorSize(dp(20));
        name.setCursorWidth(1.5f);
        name.setPadding(0, dp(4), 0, dp(8));
        layout.addView(name, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 40, 24, 0, 24, 8));

        // Cover emoji
        final HorizontalScrollView emojiScroll = new HorizontalScrollView(context);
        emojiScroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout emojiRow = new LinearLayout(context);
        emojiRow.setPadding(dp(20), 0, dp(20), 0);
        emojiScroll.addView(emojiRow);
        final TextView[] emojiViews = new TextView[MusicLibrary.PLAYLIST_EMOJI.length];
        final int selectedBg = Theme.multAlpha(Theme.getColor(Theme.key_featuredStickers_addButton, rp), 0.18f);
        for (int i = 0; i < emojiViews.length; i++) {
            final int index = i;
            final TextView view = new TextView(context);
            view.setText(MusicLibrary.PLAYLIST_EMOJI[i]);
            // The default colour is partly see-through, and emoji would be too.
            view.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, rp));
            view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
            view.setGravity(Gravity.CENTER);
            view.setContentDescription(MusicLibrary.PLAYLIST_EMOJI[i]);
            view.setOnClickListener(v -> {
                emoji[0] = index;
                for (int k = 0; k < emojiViews.length; k++) {
                    emojiViews[k].setBackground(k == index ? Theme.createRoundRectDrawable(dp(20), selectedBg) : null);
                }
                updatePreview.run();
            });
            view.setBackground(i == 0 ? Theme.createRoundRectDrawable(dp(20), selectedBg) : null);
            emojiViews[i] = view;
            emojiRow.addView(view, LayoutHelper.createLinear(40, 40, 0, 0, 4, 0));
        }
        layout.addView(emojiScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 0, 0, 6));

        // Colours
        final LinearLayout colorRow = new LinearLayout(context);
        colorRow.setPadding(dp(22), 0, dp(22), 0);
        final View[] colorViews = new View[MusicLibrary.PLAYLIST_HUES.length];
        for (int i = 0; i < colorViews.length; i++) {
            final int index = i;
            final FrameLayout frame = new FrameLayout(context);
            final View dot = new View(context);
            dot.setBackground(new MusicArt.CoverDrawable(MusicLibrary.PLAYLIST_HUES[i], MusicLibrary.PLAYLIST_HUES[i] + 60, null, 0, true));
            frame.addView(dot, LayoutHelper.createFrame(28, 28, Gravity.CENTER));
            frame.setContentDescription(LocaleController.formatString(R.string.MusicTabColorN, i + 1));
            frame.setOnClickListener(v -> {
                hue[0] = index;
                for (int k = 0; k < colorViews.length; k++) {
                    colorViews[k].setBackground(k == index ? Theme.createRoundRectDrawable(dp(18), selectedBg) : null);
                }
                updatePreview.run();
            });
            frame.setBackground(i == hue[0] ? Theme.createRoundRectDrawable(dp(18), selectedBg) : null);
            colorViews[i] = frame;
            colorRow.addView(frame, LayoutHelper.createLinear(36, 36, 0, 0, 6, 0));
        }
        layout.addView(colorRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 40, 0, 0, 0, 10));

        // People come later, from the playlist's Add member button: sharing makes a group chat for the playlist.
        final TextView membersHint = new TextView(context);
        membersHint.setText(getString(R.string.MusicTabNewPlaylistHint));
        membersHint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        membersHint.setTextColor(Theme.getColor(Theme.key_dialogTextGray3, rp));
        layout.addView(membersHint, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 4, 24, 8));

        final AlertDialog.Builder builder = new AlertDialog.Builder(context, rp);
        builder.setTitle(getString(R.string.MusicTabNewPlaylist));
        builder.setView(layout);
        builder.setPositiveButton(getString(R.string.Create), (dialog, which) -> {
            final String title = name.getText() == null ? "" : name.getText().toString().trim();
            final int h = MusicLibrary.PLAYLIST_HUES[hue[0]];
            final MusicLibrary.Playlist p = library.createPlaylist(TextUtils.isEmpty(title) ? getString(R.string.MusicTabUntitled) : title, MusicLibrary.PLAYLIST_EMOJI[emoji[0]], h, h + 60);
            if (tracks != null && !tracks.isEmpty()) {
                library.addToPlaylist(p, tracks, MusicLibrary.ME);
            }
            fragment.presentFragment(MusicPlaylistActivity.of(p.id, false));
        });
        builder.setNegativeButton(getString(R.string.Cancel), null);
        final AlertDialog dialog = builder.create();
        fragment.showDialog(dialog);
        name.requestFocus();
        AndroidUtilities.runOnUIThread(() -> AndroidUtilities.showKeyboard(name), 200);
    }

    /** Add songs to a playlist: the existing ones, or a new one. */
    static void pickPlaylist(BaseFragment fragment, List<MusicLibrary.Track> tracks) {
        if (fragment.getParentActivity() == null) {
            return;
        }
        final MusicLibrary library = MusicLibrary.getInstance(fragment.getCurrentAccount());
        final List<MusicLibrary.Playlist> playlists = library.getPlaylists();
        final CharSequence[] items = new CharSequence[playlists.size() + 1];
        final int[] icons = new int[items.length];
        items[0] = getString(R.string.MusicTabNewPlaylist);
        icons[0] = R.drawable.msg_add;
        for (int i = 0; i < playlists.size(); i++) {
            items[i + 1] = playlists.get(i).emoji + "  " + playlists.get(i).title;
            icons[i + 1] = 0;
        }
        final BottomSheet.Builder builder = new BottomSheet.Builder(fragment.getParentActivity(), false, fragment.getResourceProvider());
        builder.setTitle(getString(R.string.MusicTabAddToPlaylist), true);
        builder.setItems(items, icons, (dialog, which) -> {
            if (which == 0) {
                show(fragment, tracks);
                return;
            }
            final MusicLibrary.Playlist p = playlists.get(which - 1);
            final int added = library.addToPlaylist(p, tracks, MusicLibrary.ME);
            BulletinFactory.of(fragment).createSimpleBulletin(R.raw.done, added == 0
                ? LocaleController.formatString(R.string.MusicTabAlreadyIn, p.title)
                : LocaleController.formatString(R.string.MusicTabAddedToPlaylist, p.title, LocaleController.formatPluralString("MusicTabSongsCount", added))).show();
        });
        fragment.showDialog(builder.create());
    }
}
