/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.LocaleController.getString;

import android.os.Bundle;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.DialogsActivity;

import java.util.ArrayList;

/**
 * Add music: from chats and channels, songs friends shared, Saved Messages or files on the phone; inside a playlist also
 * from Music itself. Every source ends in the same library, and songs already there are skipped.
 */
final class MusicAddSheet {

    private MusicAddSheet() {
    }

    static void show(BaseFragment fragment, MusicLibrary.Playlist target) {
        if (fragment.getParentActivity() == null) {
            return;
        }
        final String playlistId = target == null ? null : target.id;
        final ArrayList<CharSequence> items = new ArrayList<>();
        final ArrayList<Integer> icons = new ArrayList<>();
        final ArrayList<Runnable> actions = new ArrayList<>();

        if (target != null && !MusicLibrary.getInstance(fragment.getCurrentAccount()).getLibraryTracks().isEmpty()) {
            items.add(getString(R.string.MusicTabFromMusic));
            icons.add(R.drawable.msg_filled_data_music);
            actions.add(() -> fragment.presentFragment(MusicPickSongsActivity.forLibrary(playlistId)));
        }
        items.add(getString(R.string.MusicTabFromChats));
        icons.add(R.drawable.msg_channel);
        actions.add(() -> openChatPicker(fragment, playlistId));

        // Everything friends sent in private chats in one list, without opening each chat.
        items.add(getString(R.string.MusicTabFromFriends));
        icons.add(R.drawable.msg_contacts);
        actions.add(() -> fragment.presentFragment(MusicPickSongsActivity.forFriends(playlistId)));

        items.add(getString(R.string.SavedMessages));
        icons.add(R.drawable.msg_saved);
        actions.add(() -> fragment.presentFragment(MusicPickSongsActivity.forChat(UserConfig.getInstance(fragment.getCurrentAccount()).getClientUserId(), playlistId)));

        items.add(getString(R.string.MusicTabFromPhone));
        icons.add(R.drawable.msg2_folder);
        actions.add(() -> fragment.presentFragment(MusicPickSongsActivity.forPhone(playlistId)));

        final int[] iconArray = new int[icons.size()];
        for (int i = 0; i < iconArray.length; i++) {
            iconArray[i] = icons.get(i);
        }
        final BottomSheet.Builder builder = new BottomSheet.Builder(fragment.getParentActivity(), false, fragment.getResourceProvider());
        builder.setTitle(target == null ? getString(R.string.MusicTabAddMusic) : LocaleController.formatString(R.string.MusicTabAddSongsTo, target.title), true);
        builder.setItems(items.toArray(new CharSequence[0]), iconArray, (dialog, which) -> {
            if (which >= 0 && which < actions.size()) {
                actions.get(which).run();
            }
        });
        fragment.showDialog(builder.create());
    }

    /** A chat or channel first, then its songs: the chat's Music section, with search. */
    private static void openChatPicker(BaseFragment fragment, String playlistId) {
        final Bundle args = new Bundle();
        args.putBoolean("onlySelect", true);
        args.putBoolean("checkCanWrite", false);
        args.putBoolean("allowGlobalSearch", false);
        args.putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_DEFAULT);
        args.putString("selectAlertString", null);
        final DialogsActivity picker = new DialogsActivity(args);
        picker.setDelegate((dialogsFragment, dids, message, param, notify, scheduleDate, scheduleRepeatPeriod, topicsFragment) -> {
            if (dids == null || dids.isEmpty()) {
                return false;
            }
            dialogsFragment.presentFragment(MusicPickSongsActivity.forChat(dids.get(0).dialogId, playlistId), true);
            return true;
        });
        fragment.presentFragment(picker);
    }
}
