/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.music.MusicCloud;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.SimpleActionBarDoneButton;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.EditTextCell;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.ShadowSectionCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ImageUpdater;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RadialProgressView;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.ScaleStateListAnimator;
import org.telegram.ui.Components.SectionsScrollView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A playlist's picture and name, for a new playlist or one there is. A playlist on this phone has a picture of its own.
 * A shared playlist and its group are one, so here it is the group's photo and name that change, with Telegram's own
 * photo chooser and the group's rules about who may. Without a picture a playlist shows an emoji on a colour.
 */
public class MusicEditPlaylistActivity extends BaseFragment implements ImageUpdater.ImageUpdaterDelegate, MusicLibrary.Listener, MusicCloud.Listener, NotificationCenter.NotificationCenterDelegate {

    private static final int DONE = 1;
    private static final int PICTURE_DP = 132;
    private static final int RADIUS_DP = 30;
    /** A group's name can have 128 characters, and the emoji goes in front of it. */
    private static final int NAME_LENGTH = 100;
    /** How long a photo may take from the last byte sent to the group having it. */
    private static final long PHOTO_WAIT = 15_000;

    /** Null for a new playlist. */
    private final String playlistId;
    /** What goes into a new playlist, or null. */
    private final List<MusicLibrary.Track> tracks;
    private MusicLibrary library;
    private MusicCloud cloud;
    private MusicLibrary.Playlist playlist;

    private ImageUpdater imageUpdater;
    /** The chooser uploads what is chosen: it goes to the playlist's group. */
    private boolean forGroup;
    /** A new playlist's picture until there is a playlist to give it to. */
    private File chosen;
    /** The group's next photo: on its way, or there already ({@link #arrived}) but still shown from this phone. */
    private TLRPC.FileLocation sending;
    /** The group is to get another photo or none, and hasn't yet. */
    private boolean changing;
    /** Telegram was asked for that. It is done when the group's photo isn't {@link #knownPhotoId} any more. */
    private boolean asked;
    private long knownPhotoId;
    private boolean arrived;

    private String emoji;
    private int hue1;
    private int hue2;
    private boolean lookChanged;

    private SectionsScrollView scrollView;
    private SimpleActionBarDoneButton doneButton;
    private FrameLayout picture;
    private BackupImageView cover;
    private View progress;
    private TextView setPhoto;
    private TextView removePhoto;
    private EditTextCell name;
    private LinearLayout look;
    private View colors;
    private TextInfoPrivacyCell hint;
    private final ArrayList<TextView> emojiViews = new ArrayList<>();
    private final ArrayList<View> colorViews = new ArrayList<>();

    private MusicEditPlaylistActivity(String playlistId, List<MusicLibrary.Track> tracks) {
        this.playlistId = playlistId;
        this.tracks = tracks;
    }

    /** A new playlist, with these songs in it unless null. */
    static MusicEditPlaylistActivity forNew(List<MusicLibrary.Track> tracks) {
        return new MusicEditPlaylistActivity(null, tracks);
    }

    static MusicEditPlaylistActivity of(MusicLibrary.Playlist playlist) {
        return new MusicEditPlaylistActivity(playlist.id, null);
    }

    @Override
    public boolean onFragmentCreate() {
        library = MusicLibrary.getInstance(currentAccount);
        cloud = MusicCloud.getInstance(currentAccount);
        if (playlistId != null) {
            playlist = library.getPlaylist(playlistId);
            if (playlist == null) {
                return false;
            }
            emoji = playlist.emoji;
            hue1 = playlist.hue1;
            hue2 = playlist.hue2;
        } else {
            hue1 = freshHue();
            hue2 = hue1 + 60;
        }
        if (TextUtils.isEmpty(emoji)) {
            emoji = MusicLibrary.PLAYLIST_EMOJI[0];
        }
        makeImageUpdater();
        library.addListener(this);
        cloud.addListener(this);
        getNotificationCenter().addObserver(this, NotificationCenter.fileUploadFailed);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        library.removeListener(this);
        cloud.removeListener(this);
        getNotificationCenter().removeObserver(this, NotificationCenter.fileUploadFailed);
        AndroidUtilities.cancelRunOnUIThread(giveUpPhoto);
        clearImageUpdater();
    }

    /** The colour that fewest playlists have, so a new one can be told apart at a glance. */
    private int freshHue() {
        int best = 0;
        int fewest = Integer.MAX_VALUE;
        for (int hue : MusicLibrary.PLAYLIST_HUES) {
            int used = 0;
            for (MusicLibrary.Playlist p : library.getPlaylists()) {
                if (p.hue1 == hue) {
                    used++;
                }
            }
            if (used < fewest) {
                fewest = used;
                best = hue;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ view

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    protected SectionsScrollView getScrollViewForSimpleGlass() {
        return scrollView;
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        simpleActionBar.setBackButtonImage(R.drawable.ic_ab_back);
        simpleActionBar.setTitle(getString(playlistId == null ? R.string.MusicTabNewPlaylist : R.string.MusicTabEditPlaylist));
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == DONE) {
                    done();
                } else if (id == -1 && onBackPressed(true)) {
                    finishFragment();
                }
            }
        });
        doneButton = simpleActionBar.createDoneButton(DONE, getString(playlistId == null ? R.string.Create : R.string.Save));

        final LinearLayout content = new SectionsScrollView.SectionsLinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        scrollView = new SectionsScrollView(context, content, resourceProvider);
        scrollView.setDrawBackground(true);
        scrollView.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        content.addView(createPicture(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        name = new EditTextCell(context, getString(R.string.MusicTabPlaylistName), false, false, NAME_LENGTH, resourceProvider) {
            @Override
            protected void onTextChanged(CharSequence newText) {
                updateDone(true);
            }
        };
        name.setShowLimitWhenNear(20);
        name.hideKeyboardOnEnter();
        if (playlist != null) {
            name.setText(playlist.title);
        }
        content.addView(name, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        look = createLook(context);
        content.addView(look, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        hint = new TextInfoPrivacyCell(context, 12, resourceProvider);
        content.addView(hint, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final FrameLayout root = new FrameLayout(context);
        root.addView(scrollView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = root;

        if (arrived) {
            // Its file is the group's now.
            sending = null;
        }
        applyColors();
        update();
        updateDone(false);
        return fragmentView;
    }

    /** The picture, and under it what can be done with it. */
    private View createPicture(Context context) {
        final FrameLayout header = new FrameLayout(context);
        header.setTag(RecyclerListView.TAG_NOT_SECTION);

        picture = new FrameLayout(context);
        picture.setOnClickListener(v -> choosePhoto());
        ScaleStateListAnimator.apply(picture, 0.03f, 1.2f);
        cover = new BackupImageView(context);
        cover.setRoundRadius(dp(RADIUS_DP));
        picture.addView(cover, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        final RadialProgressView spinner = new RadialProgressView(context, resourceProvider);
        spinner.setSize(dp(36));
        spinner.setProgressColor(0xFFFFFFFF);
        spinner.setBackground(Theme.createRoundRectDrawable(dp(RADIUS_DP), 0x55000000));
        spinner.setVisibility(View.GONE);
        picture.addView(progress = spinner, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        header.addView(picture, LayoutHelper.createFrame(PICTURE_DP, PICTURE_DP, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 8, 0, 0));

        final LinearLayout buttons = new LinearLayout(context);
        setPhoto = createButton(context);
        setPhoto.setOnClickListener(v -> choosePhoto());
        removePhoto = createButton(context);
        removePhoto.setText(getString(R.string.MusicTabRemovePhoto));
        removePhoto.setOnClickListener(v -> askToRemovePhoto());
        buttons.addView(setPhoto, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 48));
        buttons.addView(removePhoto, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 48, 8, 0, 0, 0));
        header.addView(buttons, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, 48, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 8 + PICTURE_DP + 6, 0, 6));
        return header;
    }

    /** It looks 34 dp tall and takes touches on 48. */
    private TextView createButton(Context context) {
        final TextView button = new TextView(context);
        button.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        button.setTypeface(AndroidUtilities.bold());
        button.setSingleLine(true);
        button.setGravity(Gravity.CENTER);
        return button;
    }

    /** What a playlist without a picture shows: an emoji on a colour. */
    private LinearLayout createLook(Context context) {
        final LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.addView(new ShadowSectionCell(context, 12, resourceProvider), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final HeaderCell header = new HeaderCell(context, resourceProvider);
        header.setText(getString(R.string.MusicTabCover));
        layout.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        final ArrayList<String> choice = new ArrayList<>();
        Collections.addAll(choice, MusicLibrary.PLAYLIST_EMOJI);
        boolean listed = false;
        for (String one : choice) {
            listed |= sameEmoji(one, emoji);
        }
        if (!listed) {
            // A group's name can start with any.
            choice.add(0, emoji);
        }
        emojiViews.clear();
        final LinearLayout emojiRow = new LinearLayout(context);
        emojiRow.setPadding(dp(14), 0, dp(10), 0);
        for (String one : choice) {
            final TextView view = new TextView(context);
            view.setText(one);
            view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 24);
            view.setGravity(Gravity.CENTER);
            view.setContentDescription(one);
            view.setOnClickListener(v -> {
                emoji = one;
                lookChanged = true;
                update();
            });
            emojiViews.add(view);
            emojiRow.addView(view, LayoutHelper.createLinear(44, 44, 0, 0, 4, 0));
        }
        layout.addView(scrolling(context, emojiRow), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 2, 0, 8));

        colorViews.clear();
        final LinearLayout colorRow = new LinearLayout(context);
        colorRow.setPadding(dp(14), 0, dp(10), 0);
        for (int i = 0; i < MusicLibrary.PLAYLIST_HUES.length; i++) {
            final int hue = MusicLibrary.PLAYLIST_HUES[i];
            final FrameLayout frame = new FrameLayout(context);
            final View dot = new View(context);
            dot.setBackground(new MusicArt.CoverDrawable(hue, hue + 60, null, 0, true));
            frame.addView(dot, LayoutHelper.createFrame(28, 28, Gravity.CENTER));
            frame.setContentDescription(LocaleController.formatString(R.string.MusicTabColorN, i + 1));
            frame.setOnClickListener(v -> {
                hue1 = hue;
                hue2 = hue + 60;
                lookChanged = true;
                update();
            });
            colorViews.add(frame);
            colorRow.addView(frame, LayoutHelper.createLinear(44, 44, 0, 0, 4, 0));
        }
        layout.addView(colors = scrolling(context, colorRow), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 0, 0, 10));
        return layout;
    }

    private static View scrolling(Context context, View row) {
        final HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        return scroll;
    }

    /** The same emoji may come with or without the mark that asks for its coloured form. */
    private static boolean sameEmoji(String a, String b) {
        return a.replace("\uFE0F", "").equals(b.replace("\uFE0F", ""));
    }

    private void applyColors() {
        final int white = getThemedColor(Theme.key_windowBackgroundWhite);
        final int pressed = Theme.blendOver(white, getThemedColor(Theme.key_listSelector));
        for (TextView button : new TextView[]{setPhoto, removePhoto}) {
            button.setBackground(new InsetDrawable(Theme.createSimpleSelectorRoundRectDrawable(dp(17), white, pressed), 0, dp(7), 0, dp(7)));
            button.setPadding(dp(16), 0, dp(16), 0);
        }
        setPhoto.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4));
        removePhoto.setTextColor(getThemedColor(Theme.key_text_RedRegular));
        for (TextView view : emojiViews) {
            // The default colour is partly see-through, and emoji would be too.
            view.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        }
    }

    @Override
    public void onThemeColorsChanged() {
        super.onThemeColorsChanged();
        if (setPhoto != null) {
            applyColors();
            update();
        }
    }

    // ------------------------------------------------------------------ state

    private boolean hasPhoto() {
        return sending != null || chosen != null || playlist != null && library.pictureKind(playlist) != MusicLibrary.PICTURE_COVER;
    }

    private void update() {
        if (cover == null) {
            return;
        }
        final boolean hasPhoto = hasPhoto();
        final MusicArt.CoverDrawable plain = new MusicArt.CoverDrawable(hue1, hue2, hasPhoto ? null : emoji, dp(RADIUS_DP));
        final String filter = PICTURE_DP + "_" + PICTURE_DP;
        if (sending != null) {
            cover.setImage(ImageLocation.getForLocal(sending), filter, plain, null);
        } else if (chosen != null) {
            cover.setImage(ImageLocation.getForPath(chosen.getPath()), filter, plain, null);
        } else {
            final MusicPhoto photo = MusicPhoto.of(currentAccount, playlist);
            if (photo != null) {
                photo.show(cover, PICTURE_DP, RADIUS_DP);
            } else {
                cover.setImageDrawable(plain);
            }
        }
        final String action = getString(hasPhoto ? R.string.MusicTabSetNewPhoto : R.string.MusicTabSetPhoto);
        setPhoto.setText(action);
        picture.setContentDescription(getString(R.string.AccDescrProfilePicture) + ", " + action);
        removePhoto.setVisibility(hasPhoto && !changing ? View.VISIBLE : View.GONE);
        setPhoto.setVisibility(changing ? View.INVISIBLE : View.VISIBLE);

        // With a picture, the emoji and the colour show nowhere.
        look.setVisibility(hasPhoto ? View.GONE : View.VISIBLE);
        colors.setVisibility(playlist == null || cloud.canColor(playlist) ? View.VISIBLE : View.GONE);
        final int tint = Theme.multAlpha(getThemedColor(Theme.key_featuredStickers_addButton), 0.18f);
        for (TextView view : emojiViews) {
            final boolean selected = sameEmoji(view.getText().toString(), emoji);
            view.setSelected(selected);
            view.setBackground(selected ? Theme.createRoundRectDrawable(dp(14), tint) : null);
        }
        for (int i = 0; i < colorViews.size(); i++) {
            final boolean selected = MusicLibrary.PLAYLIST_HUES[i] == hue1;
            colorViews.get(i).setSelected(selected);
            colorViews.get(i).setBackground(selected ? ring(hue1) : null);
        }
        final String songs = getString(R.string.MusicTabPhotoHint);
        hint.setText(playlist == null ? (hasPhoto ? songs + " " : "") + getString(R.string.MusicTabNewPlaylistHint)
            : playlist.isShared() ? getString(R.string.MusicTabSharedPhotoHint) + " " + songs : songs);
        updateDone(true);
    }

    /** There is always a playlist to create; to save, only once something has changed. A photo is set at once. */
    private void updateDone(boolean animated) {
        doneButton.setActive(playlistId == null || hasChanges(), animated);
    }

    private static InsetDrawable ring(int hue) {
        final GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setStroke(dp(2), MusicArt.hsl(hue, 0.62f, 0.56f));
        return new InsetDrawable(ring, dp(3));
    }

    private String title() {
        return name == null ? "" : name.getText().toString().trim();
    }

    private boolean hasChanges() {
        return playlist != null && (!title().equals(playlist.title)
            || lookChanged && !hasPhoto() && (!sameEmoji(emoji, playlist.emoji == null ? "" : playlist.emoji) || hue1 != playlist.hue1));
    }

    private void done() {
        if (doneButton.isLoading()) {
            return;
        }
        final String title = title();
        if (playlistId == null) {
            create(title);
        } else if (title.isEmpty()) {
            AndroidUtilities.shakeViewSpring(name, 6);
            name.editText.requestFocus();
        } else if (mayEdit()) {
            if (hasChanges()) {
                cloud.edit(playlist, title, emoji, hue1, hue2);
            }
            finishFragment();
        }
    }

    private void create(String title) {
        AndroidUtilities.hideKeyboard(name.editText);
        final MusicLibrary.Playlist p = library.createPlaylist(title.isEmpty() ? getString(R.string.MusicTabUntitled) : title, emoji, hue1, hue2);
        if (tracks != null && !tracks.isEmpty()) {
            library.addToPlaylist(p, tracks, MusicLibrary.ME);
        }
        final Runnable open = () -> presentFragment(MusicPlaylistActivity.of(p.id, false), true);
        if (chosen == null) {
            open.run();
        } else {
            doneButton.setLoading(true, true);
            library.setPhoto(p, chosen, open);
        }
    }

    /** The group's admins can take the right away at any time. */
    private boolean mayEdit() {
        if (playlist == null || cloud.canEdit(playlist)) {
            return true;
        }
        BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.MusicTabOnlyAdminsEdit), MusicPlaylistActivity.MESSAGE_LINES).show();
        return false;
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (!super.onBackPressed(invoked)) {
            return false;
        }
        if (!hasChanges()) {
            return true;
        }
        if (invoked) {
            showDialog(new AlertDialog.Builder(getParentActivity(), resourceProvider)
                .setTitle(getString(R.string.UnsavedChanges))
                .setMessage(getString(R.string.MusicTabUnsavedText))
                .setPositiveButton(getString(R.string.Save), (dialog, which) -> done())
                .setNegativeButton(getString(R.string.PassportDiscard), (dialog, which) -> finishFragment())
                .create());
        }
        return false;
    }

    /** A swipe would drop what was typed without a word. */
    @Override
    public boolean canBeginSlide() {
        return !hasChanges() && super.canBeginSlide();
    }

    private void closeScreen() {
        if (isLastFragment()) {
            finishFragment();
        } else {
            removeSelfFromStack();
        }
    }

    @Override
    public void onMusicLibraryChanged() {
        if (playlistId == null) {
            return;
        }
        playlist = library.getPlaylist(playlistId);
        if (playlist == null) {
            closeScreen();
            return;
        }
        if (playlist.isShared() != forGroup) {
            // Shared to a group a moment ago, while this screen was open.
            clearImageUpdater();
            makeImageUpdater();
        }
        update();
    }

    /** The group got another photo or lost it, here or in its chat. */
    @Override
    public void onSessionChanged(MusicLibrary.Playlist p) {
        if (playlist == null || p != playlist) {
            return;
        }
        final long photoId = groupPhotoId();
        if (asked && photoId != knownPhotoId) {
            knownPhotoId = photoId;
            if (arrived) {
                // Another one after that.
                sending = null;
            }
            arrived = true;
            setChanging(false);
        } else {
            update();
        }
    }

    // ------------------------------------------------------------------ picture

    private void makeImageUpdater() {
        forGroup = playlist != null && playlist.isShared();
        // A group's photo can be a video or an emoji that moves; a playlist's own is a still picture.
        imageUpdater = new ImageUpdater(forGroup, forGroup ? ImageUpdater.FOR_TYPE_GROUP : ImageUpdater.FOR_TYPE_PLAYLIST, forGroup);
        imageUpdater.setUploadAfterSelect(forGroup);
        imageUpdater.parentFragment = this;
        imageUpdater.setDelegate(this);
    }

    /** A photo on its way to the group still arrives there. */
    private void clearImageUpdater() {
        imageUpdater.clear();
        if (!forGroup) {
            imageUpdater.parentFragment = null;
            imageUpdater.setDelegate(null);
        }
    }

    private void choosePhoto() {
        if (changing || doneButton.isLoading() || !mayEdit()) {
            return;
        }
        AndroidUtilities.hideKeyboard(name.editText);
        imageUpdater.openMenu(hasPhoto(), null, null, ImageUpdater.TYPE_DEFAULT);
    }

    private void askToRemovePhoto() {
        if (!mayEdit()) {
            return;
        }
        if (playlist == null) {
            chosen = null;
            update();
            return;
        }
        final AlertDialog dialog = new AlertDialog.Builder(getParentActivity(), resourceProvider)
            .setTitle(getString(R.string.MusicTabRemovePhoto))
            .setMessage(getString(playlist.isShared() ? R.string.AreYouSureDeletePhotoEveryone : R.string.AreYouSureDeletePhoto))
            .setPositiveButton(getString(R.string.Remove), (d, which) -> {
                if (playlist == null || !mayEdit()) {
                    return;
                }
                sending = null;
                if (playlist.isShared()) {
                    if (groupPhotoId() != 0) {
                        setChanging(true);
                        waitForAnswer();
                    }
                    cloud.removePhoto(playlist);
                } else {
                    library.setPhoto(playlist, null, null);
                }
            })
            .setNegativeButton(getString(R.string.Cancel), null)
            .create();
        showDialog(dialog);
        dialog.redPositive();
    }

    @Override
    public void didUploadPhoto(TLRPC.InputFile photo, TLRPC.InputFile video, double videoStartTimestamp, String videoPath, TLRPC.PhotoSize bigSize, TLRPC.PhotoSize smallSize, boolean isVideo, TLRPC.VideoSize emojiMarkup) {
        AndroidUtilities.runOnUIThread(() -> {
            if (playlistId != null && playlist == null) {
                return;
            }
            if (!forGroup) {
                final File file = FileLoader.getInstance(currentAccount).getPathToAttach(bigSize, true);
                if (playlist == null) {
                    chosen = file;
                    update();
                } else {
                    library.setPhoto(playlist, file, null);
                }
            } else if (photo != null || video != null || emojiMarkup != null) {
                waitForAnswer();
                getMessagesController().changeChatAvatar(playlist.chatId, null, photo, video, emojiMarkup, videoStartTimestamp, videoPath, smallSize.location, bigSize.location, null);
            } else {
                sending = bigSize.location;
                arrived = false;
                asked = false;
                setChanging(true);
            }
        });
    }

    private long groupPhotoId() {
        final TLRPC.Chat chat = cloud.getChat(playlist);
        return chat == null || chat.photo == null ? 0 : chat.photo.photo_id;
    }

    private void setChanging(boolean changing) {
        this.changing = changing;
        AndroidUtilities.cancelRunOnUIThread(giveUpPhoto);
        AndroidUtilities.updateViewVisibilityAnimated(progress, changing, 1f, true);
        update();
    }

    /** Telegram's own code says nothing when a photo fails, so this screen looks for itself. */
    private void waitForAnswer() {
        knownPhotoId = groupPhotoId();
        asked = true;
        AndroidUtilities.runOnUIThread(giveUpPhoto, PHOTO_WAIT);
    }

    /** What Telegram was asked for can still come: it holds its answer back when a photo changes too often. */
    private final Runnable giveUpPhoto = () -> {
        // Did it come without a notice?
        onSessionChanged(playlist);
        if (!changing) {
            return;
        }
        sending = null;
        setChanging(false);
        if (BulletinFactory.canShowBulletin(this)) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, getString(asked ? R.string.MusicTabPhotoNoAnswer : R.string.MusicTabPhotoFailed), MusicPlaylistActivity.MESSAGE_LINES).show();
        }
    };

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.fileUploadFailed) {
            // Once the photo chooser has heard of it too: was it its photo?
            AndroidUtilities.runOnUIThread(() -> {
                if (!asked && !imageUpdater.isUploadingImage()) {
                    giveUpPhoto.run();
                }
            });
        }
    }

    @Override
    public String getInitialSearchString() {
        return title();
    }

    // ------------------------------------------------------------------ what the photo chooser needs

    @Override
    public void onResume() {
        super.onResume();
        AndroidUtilities.requestAdjustResize(getParentActivity(), classGuid);
        imageUpdater.onResume();
        update();
    }

    @Override
    public void onPause() {
        super.onPause();
        imageUpdater.onPause();
    }

    @Override
    public void onTransitionAnimationEnd(boolean isOpen, boolean backward) {
        super.onTransitionAnimationEnd(isOpen, backward);
        if (isOpen && !backward && playlistId == null && name != null) {
            name.editText.requestFocus();
            AndroidUtilities.showKeyboard(name.editText);
        }
    }

    @Override
    public void dismissCurrentDialog() {
        if (!imageUpdater.dismissCurrentDialog(visibleDialog)) {
            super.dismissCurrentDialog();
        }
    }

    @Override
    public boolean dismissDialogOnPause(Dialog dialog) {
        return imageUpdater.dismissDialogOnPause(dialog) && super.dismissDialogOnPause(dialog);
    }

    @Override
    public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] grantResults) {
        imageUpdater.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        imageUpdater.onActivityResult(requestCode, resultCode, data);
    }
}
