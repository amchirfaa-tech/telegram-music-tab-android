/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.messenger.music.MusicPlayer;
import org.telegram.messenger.music.MusicCloud;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.EdgeToEdgeSupportMode;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.PlayPauseDrawable;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.SeekBarView;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.GroupCreateActivity;
import org.telegram.ui.ProfileActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/**
 * A playlist: the player on top (the stage, the only loud surface: the song's cover fills it, with members floating on
 * it) and the tracklist below (tap to play, drag to reorder). The tracklist starts at half height and rises over the
 * player as the songs are scrolled or its handle is dragged, so a long playlist gets the screen when it needs it. On a
 * phone held sideways the two stand side by side. Playback is the app's own MediaController, so the music goes on in
 * chats, in the background and in the notification.
 */
public class MusicPlaylistActivity extends BaseFragment implements MusicLibrary.Listener, MusicPlayer.Listener, MusicCloud.Listener, NotificationCenter.NotificationCenterDelegate {

    private static final int MENU_EDIT = 1;
    private static final int MENU_SHARE_TO_GROUP = 2;
    private static final int MENU_OPEN_GROUP = 3;
    private static final int MENU_DELETE = 8;
    /** Telegram cuts a message after two lines; one that says what to do has to be readable to its end. */
    static final int MESSAGE_LINES = 5;

    public static MusicPlaylistActivity of(String playlistId, boolean join) {
        final Bundle args = new Bundle();
        args.putString("playlist_id", playlistId);
        args.putBoolean("join", join);
        return new MusicPlaylistActivity(args);
    }

    private String playlistId;
    private boolean joinOnOpen;
    private MusicLibrary library;
    private MusicPlayer player;
    private MusicCloud cloud;
    private boolean sharing;
    private MusicLibrary.Playlist playlist;

    private View header;
    private BackupImageView headerCover;
    private StageView stage;
    private FrameLayout panel;
    private TextView panelTitle;
    private View grabber;
    private TextView addSongs;
    private android.graphics.drawable.Drawable addSongsIcon;
    private RecyclerListView listView;
    private TrackAdapter adapter;
    private ItemTouchHelper touchHelper;
    private final ArrayList<MusicLibrary.Item> items = new ArrayList<>();
    /** What the system keeps for itself at the edges: the navigation bar, a camera's cutout when held sideways. */
    private int leftInset;
    private int rightInset;
    private int bottomInset;

    /** How far the tracklist has risen over the stage: 0 at rest under the controls, 1 just under the pills. */
    private float sheetProgress;
    /** Pixels between those two places; 0 when the tracklist stays put (a short screen, or a screen reader on). */
    private int sheetRange;
    private ValueAnimator sheetAnimator;
    private float lastNestedDy;
    private View sheetHandle;
    private FrameLayout miniPlay;
    private ImageView miniPlayIcon;
    private PlayPauseDrawable miniPlayDrawable;

    public MusicPlaylistActivity(Bundle args) {
        super(args);
    }

    @Override
    public boolean onFragmentCreate() {
        playlistId = arguments.getString("playlist_id");
        joinOnOpen = arguments.getBoolean("join");
        library = MusicLibrary.getInstance(currentAccount);
        player = MusicPlayer.getInstance(currentAccount);
        cloud = MusicCloud.getInstance(currentAccount);
        playlist = library.getPlaylist(playlistId);
        if (playlist == null) {
            return false;
        }
        library.addListener(this);
        player.addListener(this);
        cloud.addListener(this);
        getNotificationCenter().addObserver(this, NotificationCenter.needDeleteDialog);
        cloud.refresh(playlist, true);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        library.removeListener(this);
        player.removeListener(this);
        cloud.removeListener(this);
        getNotificationCenter().removeObserver(this, NotificationCenter.needDeleteDialog);
        cancelSheetAnimation();
        MusicStageArt.release();
        super.onFragmentDestroy();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.needDeleteDialog && playlist != null && playlist.isShared() && (Long) args[0] == -playlist.chatId) {
            // The user deletes the playlist's group, or leaves it, in its chat opened from here. Telegram does that in
            // Chats, once the time to undo it is over: see MainTabsActivity.
            closeScreen();
        }
    }

    /** Leaves this screen, also when another one is on top of it: finishFragment() would close that one. */
    private void closeScreen() {
        if (isLastFragment()) {
            finishFragment();
        } else {
            removeSelfFromStack();
        }
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    /** The cover reaches every edge, also beside a camera's cutout. */
    @Override
    public EdgeToEdgeSupportMode getEdgeToEdgeSupportMode() {
        return EdgeToEdgeSupportMode.FULL;
    }

    @Override
    public boolean isLightStatusBar() {
        return false;
    }

    private String ctx() {
        return MusicPlayer.playlistContext(playlistId);
    }

    private boolean isActive() {
        return player.isPlayingContext(ctx());
    }

    // ------------------------------------------------------------------ view

    @Override
    public View createView(Context context) {
        actionBar.setAddToContainer(false);
        actionBar.setBackgroundColor(0);
        actionBar.setCastShadows(false);
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.addView(header = createHeader(context), 0, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP | Gravity.LEFT, 54, 0, 54, 0));
        actionBar.setAdditionalTextLeft(dp(32));
        actionBar.setTitleRightMargin(dp(32));
        applyStageHeaderColors();
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                onMenu(id);
            }
        });
        final ActionBarMenu menu = actionBar.createMenu();
        final ActionBarMenuItem other = menu.addItem(0, R.drawable.ic_ab_other);
        other.setContentDescription(getString(R.string.AccDescrMoreOptions));
        other.addSubItem(MENU_EDIT, R.drawable.msg_edit, getString(R.string.MusicTabEditPlaylist));
        other.addSubItem(MENU_SHARE_TO_GROUP, R.drawable.msg_groups, getString(R.string.MusicTabShareToGroup));
        other.addSubItem(MENU_OPEN_GROUP, R.drawable.msg_groups, getString(R.string.MusicTabOpenGroupChat));
        final ActionBarMenuSubItem deleteItem = other.addSubItem(MENU_DELETE, R.drawable.msg_delete, getString(R.string.MusicTabDeletePlaylist));
        deleteItem.setColors(getThemedColor(Theme.key_text_RedRegular), getThemedColor(Theme.key_text_RedRegular));
        other.setOnClickListener(v -> {
            other.setSubItemShown(MENU_SHARE_TO_GROUP, !playlist.isShared());
            other.setSubItemShown(MENU_OPEN_GROUP, playlist.isShared());
            deleteItem.setText(getString(playlist.isShared() ? R.string.MusicTabRemoveShared : R.string.MusicTabDeletePlaylist));
            other.toggleSubMenu();
        });

        final FrameLayout root = new FrameLayout(context) {
            private int panelLeft;

            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                final int w = MeasureSpec.getSize(widthMeasureSpec);
                final int h = MeasureSpec.getSize(heightMeasureSpec);
                if (w > h && h < dp(480) && w - leftInset - rightInset >= dp(500)) {
                    // A phone held sideways: one above the other, neither would have room.
                    stage.fit(true, w, h);
                    stage.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
                    panelLeft = stage.columnEnd(w);
                    panel.setPadding(0, 0, 0, 0);
                    panel.measure(MeasureSpec.makeMeasureSpec(w - panelLeft - Math.max(rightInset, dp(8)), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h - (actionBar.getMeasuredHeight() - ActionBar.getCurrentActionBarHeight()) - dp(8), MeasureSpec.EXACTLY));
                    sheetRange = 0;
                    setMeasuredDimension(w, h);
                    return;
                }
                panelLeft = 0;
                panel.setPadding(leftInset, 0, rightInset, 0);
                // A little over half for the player; the tracklist's header stays in view on the lowest window.
                final int most = h - dp(64 - 22) - bottomInset;
                stage.fit(false, w, most);
                final int stageH = Math.min(most, Math.max(stage.minHeight(), Math.max(Math.round(h * 0.56f), Math.min(dp(420), h - dp(240)))));
                stage.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(stageH, MeasureSpec.EXACTLY));
                final int restTop = stageH - dp(22);
                // It rises only as far as its songs need, so a short playlist stays put; and a screen reader moves
                // through rows one by one, so for it the tracklist stays where it starts.
                final int needed = dp(64) + items.size() * dp(64) + bottomInset + dp(12);
                int raisedTop = Math.max(stage.raisedPanelTop(), h - needed);
                if (AndroidUtilities.isAccessibilityTouchExplorationEnabled()) {
                    raisedTop = restTop;
                }
                raisedTop = Math.min(restTop, raisedTop);
                sheetRange = restTop - raisedTop;
                // As tall as when risen: at rest its lower part waits below the screen.
                panel.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h - raisedTop, MeasureSpec.EXACTLY));
                setMeasuredDimension(w, h);
            }

            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                stage.layout(0, 0, stage.getMeasuredWidth(), stage.getMeasuredHeight());
                final int top = (b - t) - panel.getMeasuredHeight();
                panel.layout(panelLeft, top, panelLeft + panel.getMeasuredWidth(), top + panel.getMeasuredHeight());
                applySheet();
            }

            // The songs scroll inside the tracklist: scrolling them up raises it over the stage first, and back at
            // the first song, scrolling down lowers it again, like Telegram's own player sheet.
            @Override
            public boolean onStartNestedScroll(View child, View target, int axes) {
                return target == listView && (axes & View.SCROLL_AXIS_VERTICAL) != 0 && sheetRange > 0;
            }

            @Override
            public void onNestedScrollAccepted(View child, View target, int axes) {
                super.onNestedScrollAccepted(child, target, axes);
                cancelSheetAnimation();
                lastNestedDy = 0;
            }

            @Override
            public void onNestedPreScroll(View target, int dx, int dy, int[] consumed) {
                if (sheetRange <= 0 || dy == 0) {
                    return;
                }
                lastNestedDy = dy;
                if (dy > 0 && sheetProgress < 1f || dy < 0 && sheetProgress > 0f && !target.canScrollVertically(-1)) {
                    final float before = sheetProgress;
                    setSheetProgress(sheetProgress + dy / (float) sheetRange);
                    consumed[1] = Math.round((sheetProgress - before) * sheetRange);
                }
            }

            @Override
            public boolean onNestedPreFling(View target, float velocityX, float velocityY) {
                if (sheetRange > 0 && sheetProgress > 0f && sheetProgress < 1f) {
                    animateSheet(velocityY > 0 ? 1f : 0f);
                    return true;
                }
                return false;
            }

            @Override
            public void onStopNestedScroll(View target) {
                super.onStopNestedScroll(target);
                settleSheet(lastNestedDy);
            }
        };
        root.setBackgroundColor(0xFF000000);
        fragmentView = root;

        stage = new StageView(context);
        root.addView(stage);

        panel = new FrameLayout(context);
        panel.setBackground(Theme.createRoundRectDrawable(dp(26), dp(26), 0, 0, getThemedColor(Theme.key_windowBackgroundWhite)));
        panel.setElevation(dp(8));
        root.addView(panel);

        // The header row is the tracklist's handle: drag it, or tap it, to raise or lower the list.
        sheetHandle = new View(context);
        sheetHandle.setOnTouchListener(new SheetDrag());
        sheetHandle.setOnClickListener(v -> animateSheet(sheetProgress > 0.5f ? 0f : 1f));
        panel.addView(sheetHandle, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 64, Gravity.TOP));

        grabber = new View(context);
        grabber.setBackground(Theme.createRoundRectDrawable(dp(2), Theme.multAlpha(getThemedColor(Theme.key_windowBackgroundWhiteGrayText), 0.35f)));
        panel.addView(grabber, LayoutHelper.createFrame(36, 4, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 8, 0, 0));

        panelTitle = new TextView(context);
        panelTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        panelTitle.setTypeface(AndroidUtilities.bold());
        panelTitle.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        panelTitle.setSingleLine(true);
        panelTitle.setEllipsize(TextUtils.TruncateAt.END);
        panel.addView(panelTitle, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 48, Gravity.TOP | Gravity.LEFT, 18, 14, 184, 0));
        panelTitle.setGravity(Gravity.CENTER_VERTICAL);

        final LinearLayout headerActions = new LinearLayout(context);
        headerActions.setOrientation(LinearLayout.HORIZONTAL);
        headerActions.setGravity(Gravity.CENTER_VERTICAL);

        // Play and pause stay at hand once the list covers the stage's controls.
        miniPlay = new FrameLayout(context);
        miniPlayIcon = new ImageView(context);
        miniPlayIcon.setScaleType(ImageView.ScaleType.CENTER);
        miniPlayDrawable = new PlayPauseDrawable(16);
        miniPlayDrawable.setParent(miniPlayIcon);
        miniPlayIcon.setImageDrawable(miniPlayDrawable);
        miniPlay.addView(miniPlayIcon, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        miniPlay.setOnClickListener(v -> player.togglePlayPause());
        miniPlay.setVisibility(View.GONE);
        headerActions.addView(miniPlay, LayoutHelper.createLinear(48, 48, 0, 0, 1, 0));

        addSongs = new TextView(context);
        addSongs.setText(getString(R.string.MusicTabAddSongs));
        addSongs.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        addSongs.setTypeface(AndroidUtilities.bold());
        addSongs.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4));
        addSongs.setGravity(Gravity.CENTER);
        addSongs.setPadding(dp(14), 0, dp(14), 0);
        addSongsIcon = context.getResources().getDrawable(R.drawable.msg_add).mutate();
        addSongsIcon.setColorFilter(new android.graphics.PorterDuffColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4), android.graphics.PorterDuff.Mode.SRC_IN));
        addSongsIcon.setBounds(0, 0, dp(20), dp(20));
        addSongs.setCompoundDrawables(addSongsIcon, null, null, null);
        addSongs.setCompoundDrawablePadding(dp(4));
        addSongs.setOnClickListener(v -> MusicAddSheet.show(this, playlist));
        // They look 34 dp tall and take touches on 48.
        headerActions.addView(addSongs, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 48));
        panel.addView(headerActions, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, 48, Gravity.TOP | Gravity.RIGHT, 0, 14, 14, 0));
        applyHeaderButtonColors();

        listView = new RecyclerListView(context, resourceProvider);
        listView.setLayoutManager(new LinearLayoutManager(context));
        listView.setVerticalScrollBarEnabled(false);
        listView.setClipToPadding(false);
        listView.setAdapter(adapter = new TrackAdapter(context));
        listView.setOnItemClickListener((view, position) -> onTrackClick(position));
        listView.setOnItemLongClickListener((view, position) -> {
            if (position >= 0 && position < items.size()) {
                showItemOptions(view, items.get(position));
                return true;
            }
            return false;
        });
        panel.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP, 0, 64, 0, 0));

        touchHelper = new ItemTouchHelper(new TouchCallback());
        touchHelper.attachToRecyclerView(listView);

        updateAll(false);
        if (joinOnOpen) {
            joinOnOpen = false;
            AndroidUtilities.runOnUIThread(this::join, 350);
        }
        return fragmentView;
    }

    /** The playlist's picture, beside its name, as in a chat. Telegram's header draws the name itself. */
    private View createHeader(Context context) {
        headerCover = new BackupImageView(context);
        final FrameLayout view = new FrameLayout(context) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                // The header is lower on a phone held sideways, and reaches up under the status bar.
                ((LayoutParams) headerCover.getLayoutParams()).bottomMargin = (ActionBar.getCurrentActionBarHeight() - dp(38)) / 2;
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            }
        };
        view.addView(headerCover, LayoutHelper.createFrame(38, 38, Gravity.BOTTOM | Gravity.LEFT, 2, 0, 0, 0));
        view.setOnClickListener(v -> openProfile());
        return view;
    }

    /** A shared playlist's profile is its group's. One on this phone has only a picture and a name to show. */
    private void openProfile() {
        presentFragment(playlist.isShared() ? ProfileActivity.of(-playlist.chatId) : MusicEditPlaylistActivity.of(playlist));
    }

    private void updateHeader() {
        final CharSequence line = membersLine();
        actionBar.setTitle(playlist.title);
        actionBar.setSubtitle(line);
        if (header != null) {
            header.setContentDescription(playlist.title + ", " + line);
        }
    }

    // ------------------------------------------------------------------ the rising tracklist

    private void setSheetProgress(float value) {
        sheetProgress = Math.max(0f, Math.min(1f, value));
        applySheet();
    }

    private void applySheet() {
        if (panel == null) {
            return;
        }
        if (sheetRange <= 0) {
            sheetProgress = 0f;
        }
        panel.setTranslationY((1f - sheetProgress) * sheetRange);
        if (stage != null) {
            stage.art.setDim(sheetProgress);
        }
        if (grabber != null) {
            // The grabber shows only when the list can actually be pulled up.
            grabber.setVisibility(sheetRange > 0 ? View.VISIBLE : View.INVISIBLE);
        }
        if (sheetHandle != null) {
            sheetHandle.setContentDescription(getString(sheetProgress > 0.5f ? R.string.MusicTabShowPlayer : R.string.MusicTabShowSongs));
            sheetHandle.setImportantForAccessibility(sheetRange > 0 ? View.IMPORTANT_FOR_ACCESSIBILITY_YES : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        if (miniPlay != null) {
            final boolean show = stage != null && stage.active && sheetProgress > 0f;
            miniPlay.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) {
                // It grows in over the last part of the rise, when the stage's controls go under the list.
                final float t = Math.max(0f, Math.min(1f, (sheetProgress - 0.35f) / 0.65f));
                miniPlay.setAlpha(t);
                miniPlay.setScaleX(0.6f + 0.4f * t);
                miniPlay.setScaleY(0.6f + 0.4f * t);
                miniPlay.setClickable(t > 0.5f);
            }
        }
    }

    private void cancelSheetAnimation() {
        if (sheetAnimator != null) {
            sheetAnimator.cancel();
            sheetAnimator = null;
        }
    }

    private void animateSheet(float to) {
        cancelSheetAnimation();
        if (sheetRange <= 0 || Math.abs(sheetProgress - to) < 0.001f) {
            setSheetProgress(to);
            return;
        }
        final ValueAnimator animator = ValueAnimator.ofFloat(sheetProgress, to);
        animator.addUpdateListener(a -> setSheetProgress((float) a.getAnimatedValue()));
        animator.setDuration((long) (160 + 180 * Math.abs(sheetProgress - to)));
        animator.setInterpolator(org.telegram.ui.Components.CubicBezierInterpolator.EASE_OUT_QUINT);
        sheetAnimator = animator;
        animator.start();
    }

    /** Where a drag let go: it goes on the way it was moving, unless it barely moved. */
    private void settleSheet(float lastDy) {
        if (sheetRange <= 0 || sheetAnimator != null && sheetAnimator.isRunning() || sheetProgress <= 0f || sheetProgress >= 1f) {
            return;
        }
        if (lastDy > 0) {
            animateSheet(sheetProgress > 0.15f ? 1f : 0f);
        } else if (lastDy < 0) {
            animateSheet(sheetProgress < 0.85f ? 0f : 1f);
        } else {
            animateSheet(sheetProgress > 0.5f ? 1f : 0f);
        }
    }

    /** Drags on the tracklist's header move it with the finger; a fling decides where it goes. */
    private class SheetDrag implements View.OnTouchListener {
        private float downY;
        private float lastY;
        private float startProgress;
        private boolean moved;
        private android.view.VelocityTracker velocity;

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouch(View v, MotionEvent event) {
            if (sheetRange <= 0) {
                return false;
            }
            // Screen coordinates: the header moves under the finger.
            final float y = event.getRawY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancelSheetAnimation();
                    downY = lastY = y;
                    startProgress = sheetProgress;
                    moved = false;
                    if (velocity != null) {
                        velocity.recycle();
                    }
                    velocity = android.view.VelocityTracker.obtain();
                    addMovement(event);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    addMovement(event);
                    if (!moved && Math.abs(y - downY) > android.view.ViewConfiguration.get(v.getContext()).getScaledTouchSlop()) {
                        moved = true;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (moved) {
                        setSheetProgress(startProgress - (y - downY) / sheetRange);
                    }
                    lastY = y;
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    addMovement(event);
                    float vy = 0;
                    if (velocity != null) {
                        velocity.computeCurrentVelocity(1000);
                        vy = velocity.getYVelocity();
                        velocity.recycle();
                        velocity = null;
                    }
                    if (!moved) {
                        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            v.performClick();
                        }
                    } else if (Math.abs(vy) > android.view.ViewConfiguration.get(v.getContext()).getScaledMinimumFlingVelocity() * 4) {
                        animateSheet(vy < 0 ? 1f : 0f);
                    } else {
                        settleSheet(downY - y);
                    }
                    return true;
            }
            return false;
        }

        private void addMovement(MotionEvent event) {
            if (velocity == null) {
                return;
            }
            final MotionEvent screen = MotionEvent.obtain(event);
            screen.setLocation(event.getRawX(), event.getRawY());
            velocity.addMovement(screen);
            screen.recycle();
        }
    }

    private void applyHeaderButtonColors() {
        if (miniPlay == null) {
            return;
        }
        final int accent = getThemedColor(Theme.key_featuredStickers_addButton);
        final int fill = Theme.multAlpha(accent, 0.1f);
        final int pressed = Theme.multAlpha(accent, 0.25f);
        final int edge = dp(7);
        miniPlay.setBackground(new android.graphics.drawable.InsetDrawable(Theme.createSimpleSelectorRoundRectDrawable(dp(17), fill, pressed), edge, edge, edge, edge));
        miniPlayIcon.setColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4));
        addSongs.setBackground(new android.graphics.drawable.InsetDrawable(Theme.createSimpleSelectorRoundRectDrawable(dp(17), fill, pressed), 0, edge, 0, edge));
        addSongs.setPadding(dp(14), 0, dp(14), 0);
    }

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        leftInset = left;
        rightInset = right;
        bottomInset = bottom;
        if (listView != null) {
            listView.setPadding(0, 0, 0, bottom + dp(12));
        }
        if (fragmentView != null) {
            fragmentView.requestLayout();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        cloud.refresh(playlist, false);
        updateAll(false);
    }

    /** The header sits on the dark stage in both themes, so its text and icons stay white. */
    private void applyStageHeaderColors() {
        if (actionBar == null) {
            return;
        }
        actionBar.setItemsColor(0xFFFFFFFF, false);
        actionBar.setItemsBackgroundColor(0x33FFFFFF, false);
        actionBar.setTitleColor(0xFFFFFFFF);
        actionBar.setSubtitleColor(0xD9FFFFFF);
    }

    /** Day and night: the stage is dark in both, the tracklist panel follows the theme. */
    @Override
    public void onThemeColorsChanged() {
        super.onThemeColorsChanged();
        applyStageHeaderColors();
        // Once more after the app's theme transition, which recolours headers to the theme.
        AndroidUtilities.runOnUIThread(this::applyStageHeaderColors, 450);
        if (panel == null) {
            return;
        }
        panel.setBackground(Theme.createRoundRectDrawable(dp(26), dp(26), 0, 0, getThemedColor(Theme.key_windowBackgroundWhite)));
        applyHeaderButtonColors();
        grabber.setBackground(Theme.createRoundRectDrawable(dp(2), Theme.multAlpha(getThemedColor(Theme.key_windowBackgroundWhiteGrayText), 0.35f)));
        panelTitle.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        final int accentText = getThemedColor(Theme.key_windowBackgroundWhiteBlueText4);
        addSongs.setTextColor(accentText);
        addSongsIcon.setColorFilter(new android.graphics.PorterDuffColorFilter(accentText, android.graphics.PorterDuff.Mode.SRC_IN));
        listView.getRecycledViewPool().clear();
        listView.setAdapter(null);
        listView.setAdapter(adapter);
    }

    // ------------------------------------------------------------------ updates

    @SuppressLint("NotifyDataSetChanged")
    private void updateAll(boolean animated) {
        playlist = library.getPlaylist(playlistId);
        if (playlist == null) {
            return;
        }
        final int countBefore = items.size();
        items.clear();
        items.addAll(playlist.sortedItems());
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
        if (fragmentView != null && countBefore != items.size()) {
            // How far the tracklist can rise depends on how many songs it holds.
            fragmentView.requestLayout();
        }
        final List<MusicLibrary.Track> tracks = library.playlistTracks(playlist);
        if (panelTitle != null) {
            panelTitle.setText(tracks.isEmpty()
                ? getString(R.string.MusicTabNoSongsYet)
                : LocaleController.formatPluralString("MusicTabSongsCount", tracks.size()) + ", " + MusicLibrary.formatTotal(library.totalDuration(tracks)));
        }
        updateHeader();
        if (stage != null) {
            MusicArt.setPlaylistCover(headerCover, currentAccount, playlist, 38, 10);
            stage.update(animated);
        }
        // The small play button shows only while this playlist plays.
        applySheet();
    }

    private CharSequence membersLine() {
        if (!playlist.isShared()) {
            return getString(sharing ? R.string.MusicTabSharing : R.string.MusicTabOnlyYou);
        }
        final MusicCloud.Session session = cloud.activeSession(playlist);
        final int live = session == null ? 0 : session.listeners.size();
        final String members = LocaleController.formatPluralString("MusicTabMembersCount", playlist.memberIds.size());
        return live > 0 ? members + ", " + LocaleController.formatString(R.string.MusicTabLiveCount, live) : members;
    }

    @Override
    public void onMusicLibraryChanged() {
        if (library.getPlaylist(playlistId) == null) {
            closeScreen();
            return;
        }
        updateAll(true);
    }

    @Override
    public void onMusicPlayerChanged() {
        if (stage != null) {
            stage.update(true);
        }
        applySheet();
        updateHeader();
        if (listView != null) {
            final MusicLibrary.Item current = currentItem();
            for (int i = 0; i < listView.getChildCount(); i++) {
                final View child = listView.getChildAt(i);
                final int position = listView.getChildAdapterPosition(child);
                if (child instanceof MusicTrackCell && position >= 0 && position < items.size()) {
                    ((MusicTrackCell) child).setCurrent(items.get(position) == current, player.isPlaying());
                }
            }
        }
    }

    /** The song of this playlist playing now, if it is this playlist that plays. */
    private MusicLibrary.Item currentItem() {
        return isActive() ? player.currentItem(playlist) : null;
    }

    @Override
    public void onMusicPlayerProgress() {
        if (stage != null) {
            stage.updateProgress();
        }
    }

    // ------------------------------------------------------------------ the group's activity

    private boolean isThis(MusicLibrary.Playlist p) {
        return p != null && playlistId.equals(p.id);
    }

    @Override
    public void onSharedSongAdded(MusicLibrary.Playlist p, long userId, MusicLibrary.Track track) {
        if (!isThis(p)) {
            return;
        }
        final TLRPC.User user = getMessagesController().getUser(userId);
        final CharSequence text = LocaleController.formatString(R.string.MusicTabRemoteAdded, MusicFormat.name(userId), track.title);
        if (user != null) {
            BulletinFactory.of(this).createUsersBulletin(user, text).show();
        } else {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.done, text).show();
        }
    }

    @Override
    public void onSharedMemberJoined(MusicLibrary.Playlist p, long userId) {
        if (!isThis(p) || stage == null) {
            return;
        }
        updateAll(true);
        stage.flyInFromAddMember(userId);
        final TLRPC.User user = getMessagesController().getUser(userId);
        if (user != null) {
            BulletinFactory.of(this).createUsersBulletin(user, LocaleController.formatString(R.string.MusicTabMemberJoined, MusicFormat.name(userId))).show();
        }
    }

    @Override
    public void onSessionChanged(MusicLibrary.Playlist p) {
        if (isThis(p)) {
            updateAll(true);
            if (pendingJoin && !cloud.isLoading(playlist)) {
                join();
            }
            announceRemoteControl();
            announceOtherVersions();
        }
    }

    private String shownVersions;

    /**
     * In a session, says who has an older or newer build of the app: phones on different builds can pick songs
     * differently, so the music would not stay the same for everyone. Once per screen for the same people.
     */
    private void announceOtherVersions() {
        if (playlist == null || !cloud.inSession(playlist)) {
            return;
        }
        final ArrayList<Long> older = cloud.olderAppMembers(playlist);
        final boolean newer = cloud.newerAppSeen(playlist);
        final String key = older + (newer ? "+newer" : "");
        if (older.isEmpty() && !newer || key.equals(shownVersions)) {
            return;
        }
        shownVersions = key;
        final String text = !older.isEmpty()
            ? LocaleController.formatString(R.string.MusicTabOlderApp, MusicFormat.joinNames(older))
            : getString(R.string.MusicTabNewerApp);
        BulletinFactory.of(this).createSimpleBulletin(R.raw.info, text, MESSAGE_LINES).setDuration(org.telegram.ui.Components.Bulletin.DURATION_PROLONG).show();
    }

    private long shownControllerId;
    private String shownControllerSong;

    private boolean isNextSong(String fromKey, String toKey) {
        final List<MusicLibrary.Item> sorted = playlist.sortedItems();
        for (int i = 0; i < sorted.size(); i++) {
            if (sorted.get(i).id.equals(fromKey)) {
                return sorted.get((i + 1) % sorted.size()).id.equals(toKey);
            }
        }
        return false;
    }

    /** In a session, says who changed the song when someone else did: the music changed under the user's hands. */
    private void announceRemoteControl() {
        final MusicCloud.Session s = cloud.inSession(playlist) ? cloud.activeSession(playlist) : null;
        if (s == null) {
            shownControllerId = 0;
            shownControllerSong = null;
            return;
        }
        // Only a different song is news: not a pause or a seek, nor a song that ended and gave way to the next one.
        final boolean changed = shownControllerSong != null && !s.clock.key.equals(shownControllerSong) && !isNextSong(shownControllerSong, s.clock.key);
        shownControllerId = s.hostId;
        shownControllerSong = s.clock.key;
        if (!changed || library.isMe(s.hostId)) {
            return;
        }
        final MusicLibrary.Item item = playlist.findItem(s.clock.key);
        final MusicLibrary.Track track = item == null ? null : library.getTrack(item.trackKey);
        final TLRPC.User user = getMessagesController().getUser(s.hostId);
        if (track != null && user != null) {
            BulletinFactory.of(this).createUsersBulletin(user, LocaleController.formatString(R.string.MusicTabRemotePlayed, MusicFormat.name(s.hostId), track.title)).show();
        }
    }

    @Override
    public void onCloudError(MusicLibrary.Playlist p, String text) {
        if (isThis(p) && text != null) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, text, MESSAGE_LINES).show();
        }
    }

    @Override
    public void onSongReaction(MusicLibrary.Playlist p, long userId, int messageId, String emoji) {
        if (!isThis(p) || stage == null) {
            return;
        }
        final MusicLibrary.Item current = player.currentItem(playlist);
        if (current != null && current.messageId == messageId) {
            stage.bubbles.react(userId, emoji);
        }
    }

    // ------------------------------------------------------------------ actions

    private void onTrackClick(int position) {
        if (position < 0 || position >= items.size()) {
            return;
        }
        final MusicLibrary.Item item = items.get(position);
        final MusicLibrary.Track track = library.getTrack(item.trackKey);
        if (track == null) {
            return;
        }
        if (item == currentItem()) {
            player.togglePlayPause();
        } else if (cloud.inSession(playlist) && !item.isPosted()) {
            // The others don't have it, so there is nothing to hear together.
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.MusicTabNotInGroupYet), MESSAGE_LINES).show();
        } else {
            player.playPlaylist(playlist, track, 0);
        }
    }

    private boolean pendingJoin;

    /** Listens together: joins the session someone is hosting, or starts one for the others. */
    private void join() {
        if (playlist == null || !playlist.isShared()) {
            return;
        }
        if (cloud.isLoading(playlist)) {
            // The group is still being read: join once its session is known, not start a second one.
            pendingJoin = true;
            cloud.refresh(playlist, false);
            stage.update(true);
            if (getConnectionsManager().getConnectionState() == ConnectionsManager.ConnectionStateWaitingForNetwork) {
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.WaitingForNetwork)).show();
            }
            return;
        }
        pendingJoin = false;
        if (library.sessionTracks(playlist).isEmpty() && !playlist.items.isEmpty()) {
            // Nothing is in the group yet for the others to hear.
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(playlist.isPosting() ? R.string.MusicTabStillPosting : R.string.MusicTabNotInGroupYet), MESSAGE_LINES).show();
            return;
        }
        final MusicCloud.Session followed = player.join(playlist);
        if (followed != null) {
            final ArrayList<Long> others = new ArrayList<>();
            for (Long id : followed.listeners) {
                if (!library.isMe(id)) {
                    others.add(id);
                }
            }
            BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check, LocaleController.formatString(R.string.MusicTabJoinedSession, MusicFormat.joinNames(others))).show();
        } else {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check, getString(R.string.MusicTabStartedSession)).show();
        }
    }

    private void playOnMyOwn() {
        pendingJoin = false;
        player.leave(playlist);
        player.playPlaylist(playlist, null, 0);
    }

    private void toggleMode() {
        if (!playlist.isShared()) {
            return;
        }
        if (pendingJoin) {
            pendingJoin = false;
            stage.update(true);
        } else if (player.isTogether(playlist)) {
            player.leave(playlist);
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.MusicTabNowOnYourOwn)).show();
        } else {
            join();
        }
    }

    /** A shared playlist's group chat; a playlist on this phone is shared to one of the user's groups first. */
    private void openGroupChat() {
        if (!playlist.isShared()) {
            pickGroupChat();
            return;
        }
        final Bundle args = new Bundle();
        args.putLong("chat_id", playlist.chatId);
        presentFragment(new ChatActivity(args));
    }

    /** Shares the playlist to a group the user is in: its songs are posted there and the group becomes the list. */
    private void pickGroupChat() {
        final Bundle args = new Bundle();
        args.putBoolean("onlySelect", true);
        args.putBoolean("checkCanWrite", true);
        args.putBoolean("allowGlobalSearch", false);
        args.putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_GROUPS_ONLY);
        final DialogsActivity picker = new DialogsActivity(args);
        picker.setDelegate((fragment, dids, message, param, notify, scheduleDate, scheduleRepeatPeriod, topicsFragment) -> {
            if (dids == null || dids.isEmpty() || dids.get(0).dialogId >= 0) {
                return false;
            }
            final long chatId = -dids.get(0).dialogId;
            final TLRPC.Chat chat = getMessagesController().getChat(chatId);
            final MusicLibrary.Playlist existing = library.playlistForChat(chatId);
            if (existing != null) {
                BulletinFactory.of(fragment).createSimpleBulletin(R.raw.info, LocaleController.formatString(R.string.MusicTabGroupHasPlaylist, existing.title)).show();
                return false;
            }
            final AlertDialog.Builder builder = new AlertDialog.Builder(fragment.getParentActivity(), resourceProvider);
            builder.setTitle(getString(R.string.MusicTabShareToGroup));
            String text = LocaleController.formatString(R.string.MusicTabShareToGroupText,
                chat == null ? "" : chat.title, LocaleController.formatPluralString("MusicTabSongsCount", playlist.items.size()));
            // From then on the two have one picture.
            if (ChatObject.hasPhoto(chat)) {
                text += " " + getString(R.string.MusicTabTakesGroupPhoto);
            } else if (library.photoFile(playlist) != null && chat != null && ChatObject.canChangeChatInfo(chat)) {
                text += " " + getString(R.string.MusicTabGroupTakesPhoto);
            }
            builder.setMessage(AndroidUtilities.replaceTags(text));
            builder.setPositiveButton(getString(R.string.MusicTabShare), (d, w) -> {
                fragment.finishFragment();
                setSharing(true);
                cloud.shareToGroup(playlist, chatId, error -> {
                    setSharing(false);
                    showShareResult(error, chat == null ? "" : chat.title);
                });
            });
            builder.setNegativeButton(getString(R.string.Cancel), null);
            fragment.showDialog(builder.create());
            return true;
        });
        presentFragment(picker);
    }

    private void setSharing(boolean sharing) {
        this.sharing = sharing;
        updateAll(true);
    }

    private void showShareResult(String error, String where) {
        if (error == null) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check, LocaleController.formatString(R.string.MusicTabSharedTo, where)).show();
        } else {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.error, MusicCloud.describeError(error), MESSAGE_LINES).show();
        }
    }

    /**
     * Adds people. A playlist on this phone is shared first: Telegram has no shared playlists on its servers yet, so
     * the playlist gets a group chat of its own, and then Telegram's own screen adds the people to it.
     */
    private void addMembers() {
        if (playlist.isShared()) {
            openMemberPicker();
            return;
        }
        if (getParentActivity() == null || sharing) {
            return;
        }
        final AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity(), resourceProvider);
        builder.setTitle(getString(R.string.MusicTabSharePlaylist));
        builder.setMessage(AndroidUtilities.replaceTags(LocaleController.formatString(R.string.MusicTabSharePlaylistText, MusicCloud.groupTitle(playlist))));
        builder.setPositiveButton(getString(R.string.MusicTabShare), (dialog, which) -> {
            setSharing(true);
            cloud.share(playlist, error -> {
                setSharing(false);
                if (error != null) {
                    showShareResult(error, null);
                    return;
                }
                openMemberPicker();
            });
        });
        builder.setNegativeButton(getString(R.string.Cancel), null);
        showDialog(builder.create());
    }

    private void openMemberPicker() {
        final TLRPC.Chat chat = getMessagesController().getChat(playlist.chatId);
        if (chat != null && !ChatObject.canAddUsers(chat)) {
            // Like any group: the owner decides whether members can add people.
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.MusicTabCantAddPeople)).show();
            return;
        }
        final Bundle args = new Bundle();
        args.putBoolean("addToGroup", true);
        args.putLong("chatId", playlist.chatId);
        final GroupCreateActivity picker = new GroupCreateActivity(args);
        picker.setTitle(getString(R.string.MusicTabAddMembers));
        final HashSet<Long> ignore = new HashSet<>(playlist.memberIds);
        picker.setIgnoreUsers(longSparse(ignore));
        picker.setDelegate2(new GroupCreateActivity.ContactsAddActivityDelegate() {
            @Override
            public void didSelectUsers(ArrayList<TLRPC.User> users, int fwdCount) {
                final ArrayList<TLRPC.User> chosen = new ArrayList<>();
                for (TLRPC.User user : users) {
                    if (user != null && !playlist.memberIds.contains(user.id)) {
                        chosen.add(user);
                    }
                }
                if (chosen.isEmpty()) {
                    return;
                }
                cloud.invite(playlist, chosen, MusicPlaylistActivity.this, () -> updateAll(true));
                for (TLRPC.User user : chosen) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (stage != null) {
                            stage.flyInFromAddMember(user.id);
                        }
                    }, 600);
                }
                BulletinFactory.of(MusicPlaylistActivity.this).createUsersBulletin(chosen, LocaleController.formatString(R.string.MusicTabMembersAdded, usersNames(chosen))).show();
            }
        });
        presentFragment(picker);
    }

    private static androidx.collection.LongSparseArray<TLObject> longSparse(HashSet<Long> ids) {
        final androidx.collection.LongSparseArray<TLObject> out = new androidx.collection.LongSparseArray<>();
        for (Long id : ids) {
            out.put(id, null);
        }
        return out;
    }

    private static String usersNames(List<TLRPC.User> users) {
        final ArrayList<Long> ids = new ArrayList<>();
        for (TLRPC.User user : users) {
            ids.add(user.id);
        }
        return MusicFormat.joinNames(ids);
    }

    private void onMenu(int id) {
        if (id == -1) {
            finishFragment();
        } else if (id == MENU_EDIT) {
            if (cloud.canEdit(playlist)) {
                presentFragment(MusicEditPlaylistActivity.of(playlist));
            } else {
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.MusicTabOnlyAdminsEdit), MESSAGE_LINES).show();
            }
        } else if (id == MENU_SHARE_TO_GROUP) {
            pickGroupChat();
        } else if (id == MENU_OPEN_GROUP) {
            openGroupChat();
        } else if (id == MENU_DELETE) {
            if (playlist.isShared()) {
                player.leave(playlist);
            }
            final MusicLibrary.DeletedPlaylist deleted = library.deletePlaylist(playlist);
            final String text = LocaleController.formatString(playlist.isShared() ? R.string.MusicTabSharedRemoved : R.string.MusicTabPlaylistDeleted, playlist.title);
            // The library tells its listeners first, and this screen closes: the message is for the one below.
            AndroidUtilities.runOnUIThread(() -> BulletinFactory.global().createUndoBulletin(text, () -> library.restorePlaylist(deleted), null).show());
        }
    }

    private void showItemOptions(View anchor, MusicLibrary.Item item) {
        final MusicLibrary.Track track = library.getTrack(item.trackKey);
        if (track == null) {
            return;
        }
        final ItemOptions options = ItemOptions.makeOptions(this, anchor);
        if (playlist.isShared() && !item.isPosted() && item.refused) {
            options.add(R.drawable.msg_retry, getString(R.string.MusicTabPostAgain), () -> cloud.postAgain(playlist));
        }
        options.add(R.drawable.msg_add, getString(R.string.MusicTabAddToPlaylist), () -> MusicPlaylistPicker.show(this, Collections.singletonList(track)));
        final boolean inGroup = playlist.isShared() && item.isPosted();
        final long showDialogId = inGroup ? -playlist.chatId : track.dialogId;
        final int showMessageId = inGroup ? item.messageId : track.messageId;
        if (showDialogId != 0 && showMessageId != 0 && !track.isFromPhone()) {
            options.add(R.drawable.msg_message, getString(R.string.MusicTabShowInChat), () -> {
                final Bundle args = new Bundle();
                if (showDialogId > 0) {
                    args.putLong("user_id", showDialogId);
                } else {
                    args.putLong("chat_id", -showDialogId);
                }
                args.putInt("message_id", showMessageId);
                presentFragment(new ChatActivity(args));
            });
        }
        if (cloud.canRemove(playlist, item)) {
            options.add(R.drawable.msg_delete, getString(R.string.MusicTabRemoveFromPlaylist), true, () -> {
                final boolean posted = playlist.isShared() && item.isPosted();
                final MusicLibrary.Item removed = library.removeFromPlaylist(playlist, item.id);
                if (playlist.isShared() && !posted) {
                    // Not in the group: it stops being posted now, and undo posts it again.
                    cloud.removeSong(playlist, item);
                }
                if (posted) {
                    // Gone at once here; deleted from the group for everyone unless undone.
                    BulletinFactory.of(this).createUndoBulletin(LocaleController.formatString(R.string.MusicTabRemovedFrom, track.title),
                        () -> library.restoreItem(playlist, removed), () -> cloud.removeSong(playlist, removed)).show();
                } else {
                    BulletinFactory.of(this).createUndoBulletin(LocaleController.formatString(R.string.MusicTabRemovedFrom, track.title), () -> library.restoreItem(playlist, removed), null).show();
                }
            });
        }
        options.show();
    }

    // ------------------------------------------------------------------ tracklist

    private class TrackAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        TrackAdapter(Context context) {
            this.context = context;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return true;
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            final MusicTrackCell cell = new MusicTrackCell(context, resourceProvider);
            cell.setShowMenu(true);
            cell.setShowDrag(true);
            cell.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            final RecyclerListView.Holder holder = new RecyclerListView.Holder(cell);
            cell.dragHandle.setOnTouchListener((v, event) -> {
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    touchHelper.startDrag(holder);
                }
                return false;
            });
            return holder;
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            final MusicLibrary.Item item = items.get(position);
            final MusicLibrary.Track track = library.getTrack(item.trackKey);
            final MusicTrackCell cell = (MusicTrackCell) holder.itemView;
            if (track == null) {
                return;
            }
            final boolean shared = playlist.isShared();
            final boolean waits = shared && !item.isPosted();
            final long by = shared && !waits && !library.isMe(item.addedBy) ? item.addedBy : 0;
            final CharSequence line = !waits ? MusicFormat.artistAddedBy(track, item.addedBy, shared)
                : getString(item.refused ? R.string.MusicTabNotPosted : R.string.MusicTabPosting);
            // No dividers: rows sit on the sheet like tiles, and the playing one gets a rounded tint.
            cell.set(track, library.getMessageObject(track), playlist, line, by, false);
            cell.setWaiting(waits);
            cell.setCurrent(item == currentItem(), player.isPlaying());
            cell.setHighlighted(library.recentlyAdded.contains(item.id));
            cell.menuButton.setOnClickListener(v -> showItemOptions(v, item));
            // Reordering without dragging, for TalkBack and switch access.
            if (cell.accessibilityMoveUp != 0) {
                androidx.core.view.ViewCompat.removeAccessibilityAction(cell, cell.accessibilityMoveUp);
                cell.accessibilityMoveUp = 0;
            }
            if (cell.accessibilityMoveDown != 0) {
                androidx.core.view.ViewCompat.removeAccessibilityAction(cell, cell.accessibilityMoveDown);
                cell.accessibilityMoveDown = 0;
            }
            if (position > 0) {
                cell.accessibilityMoveUp = androidx.core.view.ViewCompat.addAccessibilityAction(cell, getString(R.string.MusicTabMoveUp), (v, args) -> {
                    library.moveItem(playlist, item.id, position - 1);
                    return true;
                });
            }
            if (position < items.size() - 1) {
                cell.accessibilityMoveDown = androidx.core.view.ViewCompat.addAccessibilityAction(cell, getString(R.string.MusicTabMoveDown), (v, args) -> {
                    library.moveItem(playlist, item.id, position + 1);
                    return true;
                });
            }
        }
    }

    private class TouchCallback extends ItemTouchHelper.Callback {
        private String draggingId;
        private int toIndex = -1;

        @Override
        public int getMovementFlags(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
            return makeMovementFlags(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
        }

        @Override
        public boolean isLongPressDragEnabled() {
            return false;
        }

        @Override
        public boolean isItemViewSwipeEnabled() {
            return false;
        }

        @Override
        public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder source, @NonNull RecyclerView.ViewHolder target) {
            final int from = source.getAdapterPosition();
            final int to = target.getAdapterPosition();
            if (from < 0 || to < 0 || from >= items.size() || to >= items.size()) {
                return false;
            }
            if (draggingId == null) {
                draggingId = items.get(from).id;
            }
            Collections.swap(items, from, to);
            adapter.notifyItemMoved(from, to);
            toIndex = to;
            return true;
        }

        @Override
        public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
        }

        @Override
        public void onSelectedChanged(RecyclerView.ViewHolder viewHolder, int actionState) {
            if (actionState != ItemTouchHelper.ACTION_STATE_IDLE) {
                // A drag from the handle is not a long press on the row.
                listView.cancelClickRunnables(false);
            }
            super.onSelectedChanged(viewHolder, actionState);
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                viewHolder.itemView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));
                viewHolder.itemView.setElevation(dp(6));
            }
        }

        @Override
        public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
            super.clearView(recyclerView, viewHolder);
            viewHolder.itemView.setBackground(null);
            viewHolder.itemView.setElevation(0);
            if (draggingId != null && toIndex >= 0) {
                // One new rank between the new neighbours; nothing else changes.
                library.moveItem(playlist, draggingId, toIndex);
            }
            draggingId = null;
            toIndex = -1;
        }
    }

    // ------------------------------------------------------------------ the stage

    /**
     * The player. The song's cover is the picture behind everything, members float on its open part, and the song's
     * name, the seek bar and the controls stand on the dark below it, within the thumb's reach.
     */
    private class StageView extends FrameLayout {
        /** What gives way first, second and third when a window is too low for everything. */
        private static final int FULL = 0;
        private static final int NO_PILLS = 1;
        private static final int NO_SEEK = 2;
        private static final int NO_TITLE = 3;

        /** Heights in dp. Buttons are at least 48 dp to touch, also where they look smaller. */
        private static final int PILLS = 48;
        private static final int INFO = 52;
        private static final int SEEK = 40;
        private static final int CONTROLS = 62;

        /** The colour of listening together: rings, the lit button and the line about who listens. */
        private static final int LIVE = 0xFF7BE495;

        final MusicStageArt art;
        final MusicBubblesView bubbles;
        private final HorizontalScrollView pillsScroll;
        private final LinearLayout pills;
        private final TextView addMemberPill;
        private final TextView groupPill;
        private final TextView modePill;
        /** Closer together, see {@link #fitPills}. */
        private boolean pillsTight;
        private final FrameLayout infoLayout;
        private final TextView songTitle;
        private final TextView songSubtitle;
        private final ImageView reactButton;
        private final FrameLayout seekRow;
        private final SeekBarView seekBar;
        private final TextView timeLeft;
        private final TextView timeRight;
        private final LinearLayout controls;
        private final ArrayList<View> skipButtons = new ArrayList<>();
        private final PlayPauseDrawable playDrawable;
        private final FrameLayout playButton;
        private final LinearLayout idleLayout;
        private final TextView idleText;
        private final TextView idlePrimary;
        private final TextView idleSecondary;

        private boolean active;
        private boolean draggingSeek;
        private boolean held;
        /** The tracklist is beside the stage, not under it. */
        private boolean side;
        private int level = FULL;
        private int modeShown;

        StageView(Context context) {
            super(context);

            art = new MusicStageArt(context, currentAccount);
            art.setOnArtworkFound(() -> {
                if (adapter != null) {
                    adapter.notifyDataSetChanged();
                }
            });
            addView(art, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            bubbles = new MusicBubblesView(context);
            addView(bubbles, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            addView(actionBar, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

            pillsScroll = new HorizontalScrollView(context);
            pillsScroll.setHorizontalScrollBarEnabled(false);
            pills = new LinearLayout(context);
            pills.setPadding(dp(14), 0, dp(14), 0);
            pillsScroll.addView(pills);
            addMemberPill = pill(context, getString(R.string.MusicTabAddMember), R.drawable.msg_add);
            addMemberPill.setOnClickListener(v -> addMembers());
            groupPill = pill(context, getString(R.string.MusicTabGroupChat), R.drawable.msg_groups);
            groupPill.setOnClickListener(v -> openGroupChat());
            modePill = pill(context, getString(R.string.MusicTabTogether), R.drawable.msg_voice_headphones);
            modePill.setOnClickListener(v -> toggleMode());
            pills.addView(addMemberPill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, PILLS, 0, 0, 8, 0));
            pills.addView(groupPill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, PILLS, 0, 0, 8, 0));
            pills.addView(modePill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, PILLS));
            addView(pillsScroll);

            infoLayout = new FrameLayout(context);
            songTitle = new TextView(context);
            songTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 24);
            songTitle.setTypeface(AndroidUtilities.bold());
            songTitle.setTextColor(0xFFFFFFFF);
            songTitle.setSingleLine(true);
            songTitle.setEllipsize(TextUtils.TruncateAt.END);
            songTitle.setIncludeFontPadding(false);
            infoLayout.addView(songTitle, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT, 0, 0, 56, 0));
            songSubtitle = new TextView(context);
            songSubtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            songSubtitle.setTextColor(0xCCFFFFFF);
            songSubtitle.setSingleLine(true);
            songSubtitle.setEllipsize(TextUtils.TruncateAt.END);
            infoLayout.addView(songSubtitle, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT, 0, 31, 56, 0));
            reactButton = new ImageView(context);
            reactButton.setScaleType(ImageView.ScaleType.CENTER);
            reactButton.setImageResource(R.drawable.input_smile);
            reactButton.setColorFilter(0xFFFFFFFF);
            reactButton.setBackground(Theme.createSelectorDrawable(0x33FFFFFF, Theme.RIPPLE_MASK_CIRCLE_20DP));
            reactButton.setContentDescription(getString(R.string.MusicTabReact));
            reactButton.setOnClickListener(v -> showReactions(v));
            infoLayout.addView(reactButton, LayoutHelper.createFrame(48, 48, Gravity.CENTER_VERTICAL | Gravity.RIGHT));
            addView(infoLayout);

            seekRow = new FrameLayout(context) {
                @Override
                public boolean onInterceptTouchEvent(MotionEvent event) {
                    return held || super.onInterceptTouchEvent(event);
                }
            };
            timeLeft = timeText(context);
            timeRight = timeText(context);
            seekRow.addView(timeLeft, LayoutHelper.createFrame(48, LayoutHelper.MATCH_PARENT, Gravity.LEFT | Gravity.CENTER_VERTICAL));
            seekRow.addView(timeRight, LayoutHelper.createFrame(48, LayoutHelper.MATCH_PARENT, Gravity.RIGHT | Gravity.CENTER_VERTICAL));
            timeRight.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
            // It reads its track's colour from the theme each time it draws; on the stage that is white glass.
            seekBar = new SeekBarView(context, key -> key == Theme.key_player_progress ? 0xFFFFFFFF
                : key == Theme.key_player_progressBackground || key == Theme.key_player_progressCachedBackground ? 0x4DFFFFFF : getThemedColor(key));
            seekBar.setLineWidth(4);
            seekBar.setReportChanges(true);
            seekBar.setDelegate(new SeekBarView.SeekBarViewDelegate() {
                @Override
                public void onSeekBarDrag(boolean stop, float progress) {
                    if (stop) {
                        player.seekTo(progress);
                    }
                    setTime(timeLeft, MusicFormat.time(progress * player.duration()));
                }

                @Override
                public void onSeekBarPressed(boolean pressed) {
                    draggingSeek = pressed;
                }

                @Override
                public CharSequence getContentDescription() {
                    return LocaleController.formatString(R.string.AccDescrPlayerDuration, MusicFormat.time(player.position()), MusicFormat.time(player.duration()));
                }
            });
            seekRow.addView(seekBar, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, SEEK, Gravity.CENTER_VERTICAL, 44, 0, 44, 0));
            addView(seekRow);

            controls = new LinearLayout(context);
            controls.setOrientation(LinearLayout.HORIZONTAL);
            controls.setGravity(Gravity.CENTER);
            // Even columns; the play button is a circle in the middle one, not a pill stretched to fill it.
            addSkipButton(control(context, new MusicIcons.SeekDrawable(false, dp(28)), R.string.MusicTabSeekBack, v -> player.seekBy(-10)));
            addSkipButton(control(context, new MusicIcons.SkipDrawable(false, dp(26)), R.string.MusicTabPrevious, v -> player.previous()));
            playButton = new FrameLayout(context);
            playButton.setBackground(Theme.createSimpleSelectorCircleDrawable(dp(CONTROLS), 0xFFFFFFFF, 0xFFDDDDDD));
            final ImageView playIcon = new ImageView(context);
            playIcon.setScaleType(ImageView.ScaleType.CENTER);
            playDrawable = new PlayPauseDrawable(30);
            playDrawable.setParent(playIcon);
            playIcon.setImageDrawable(playDrawable);
            playIcon.setColorFilter(0xFF111111);
            playButton.addView(playIcon, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            playButton.setOnClickListener(v -> player.togglePlayPause());
            final FrameLayout playCell = new FrameLayout(context);
            playCell.addView(playButton, LayoutHelper.createFrame(CONTROLS, CONTROLS, Gravity.CENTER));
            controls.addView(playCell, LayoutHelper.createLinear(0, CONTROLS, 1.2f, Gravity.CENTER));
            addSkipButton(control(context, new MusicIcons.SkipDrawable(true, dp(26)), R.string.MusicTabNext, v -> player.next()));
            addSkipButton(control(context, new MusicIcons.SeekDrawable(true, dp(28)), R.string.MusicTabSeekForward, v -> player.seekBy(10)));
            addView(controls);

            idleLayout = new LinearLayout(context);
            idleLayout.setOrientation(LinearLayout.VERTICAL);
            idleLayout.setGravity(Gravity.CENTER_HORIZONTAL);
            idleText = new TextView(context);
            idleText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            idleText.setGravity(Gravity.CENTER);
            idleText.setSingleLine(true);
            idleText.setEllipsize(TextUtils.TruncateAt.END);
            idleLayout.addView(idleText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 20, 0, 20, 14));
            final LinearLayout idleButtons = new LinearLayout(context);
            idleButtons.setOrientation(LinearLayout.HORIZONTAL);
            idlePrimary = bigButton(context, true);
            idleSecondary = bigButton(context, false);
            idleButtons.addView(idlePrimary, LayoutHelper.createLinear(0, 48, 1f, 0, 0, 6, 0));
            idleButtons.addView(idleSecondary, LayoutHelper.createLinear(0, 48, 1f, 6, 0, 0, 0));
            idleLayout.addView(idleButtons, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 18, 0, 18, 0));
            addView(idleLayout);
        }

        private void addSkipButton(View button) {
            skipButtons.add(button);
            controls.addView(button, LayoutHelper.createLinear(0, 48, 1f, Gravity.CENTER));
        }

        private TextView pill(Context context, CharSequence text, int icon) {
            final TextView view = new TextView(context);
            view.setText(text);
            view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            view.setTypeface(AndroidUtilities.bold());
            view.setTextColor(0xFFFFFFFF);
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setPadding(dp(11), 0, dp(14), 0);
            view.setSingleLine(true);
            final android.graphics.drawable.Drawable d = context.getResources().getDrawable(icon).mutate();
            d.setColorFilter(new android.graphics.PorterDuffColorFilter(0xFFFFFFFF, android.graphics.PorterDuff.Mode.SRC_IN));
            d.setBounds(0, 0, dp(18), dp(18));
            view.setCompoundDrawables(d, null, null, null);
            view.setCompoundDrawablePadding(dp(6));
            setPillColor(view, 0x66000000);
            return view;
        }

        /** Dark glass with a light rim: it reads on a bright cover and on a black one. The touch area is taller. */
        private void setPillColor(TextView pill, int color) {
            final android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
            fill.setCornerRadius(dp(17));
            fill.setColor(color);
            fill.setStroke(Math.max(1, dp(0.66f)), 0x38FFFFFF);
            final android.graphics.drawable.GradientDrawable mask = new android.graphics.drawable.GradientDrawable();
            mask.setCornerRadius(dp(17));
            mask.setColor(0xFFFFFFFF);
            pill.setBackground(new android.graphics.drawable.InsetDrawable(
                new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x40FFFFFF), fill, mask), 0, dp(7), 0, dp(7)));
            // A new background resets it.
            pill.setPadding(dp(pillsTight ? 9 : 11), 0, dp(pillsTight ? 10 : 14), 0);
        }

        /**
         * On a narrow phone the pills are a little smaller and closer together when they would not fit otherwise: the last
         * one says whether the music is shared, and must not be cut off.
         */
        private void fitPills(int width) {
            float texts = 0;
            int count = 0;
            for (int i = 0; i < pills.getChildCount(); i++) {
                final TextView pill = (TextView) pills.getChildAt(i);
                if (pill.getVisibility() == VISIBLE) {
                    count++;
                    texts += pill.getPaint().measureText(pill.getText().toString()) * dp(14) / pill.getTextSize();
                }
            }
            final boolean tight = texts + count * dp(11 + 18 + 6 + 14) + Math.max(0, count - 1) * dp(8) + dp(14 + 14) > width;
            if (pillsTight == tight) {
                return;
            }
            pillsTight = tight;
            pills.setPadding(dp(tight ? 10 : 14), 0, dp(tight ? 10 : 14), 0);
            for (int i = 0; i < pills.getChildCount(); i++) {
                final TextView pill = (TextView) pills.getChildAt(i);
                pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, tight ? 13 : 14);
                pill.setPadding(dp(tight ? 9 : 11), 0, dp(tight ? 10 : 14), 0);
                pill.setCompoundDrawablePadding(dp(tight ? 4 : 6));
                ((LinearLayout.LayoutParams) pill.getLayoutParams()).rightMargin = i == pills.getChildCount() - 1 ? 0 : dp(tight ? 6 : 8);
            }
            pills.requestLayout();
        }

        private TextView timeText(Context context) {
            final TextView view = new TextView(context);
            view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            view.setTextColor(0xCCFFFFFF);
            view.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            view.setFontFeatureSettings("tnum");
            view.setText("0:00");
            return view;
        }

        private ImageView control(Context context, android.graphics.drawable.Drawable icon, int description, OnClickListener click) {
            final ImageView view = new ImageView(context);
            view.setScaleType(ImageView.ScaleType.CENTER);
            view.setImageDrawable(icon);
            view.setBackground(Theme.createSelectorDrawable(0x33FFFFFF, Theme.RIPPLE_MASK_CIRCLE_20DP));
            view.setContentDescription(getString(description));
            view.setOnClickListener(click);
            return view;
        }

        private TextView bigButton(Context context, boolean filled) {
            final TextView view = new TextView(context);
            view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            view.setTypeface(AndroidUtilities.bold());
            view.setGravity(Gravity.CENTER);
            view.setSingleLine(true);
            view.setEllipsize(TextUtils.TruncateAt.END);
            view.setPadding(dp(10), 0, dp(10), 0);
            view.setTextColor(filled ? 0xFF111111 : 0xFFFFFFFF);
            view.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(24), filled ? 0xFFFFFFFF : 0x33FFFFFF, filled ? 0xFFDDDDDD : 0x55FFFFFF));
            return view;
        }

        private CharSequence withHeadphones(CharSequence text) {
            final android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder("h  ");
            sb.setSpan(new org.telegram.ui.Components.ColoredImageSpan(R.drawable.msg_voice_headphones), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return sb.append(text);
        }

        private void showReactions(View anchor) {
            final ItemOptions options = ItemOptions.makeOptions(MusicPlaylistActivity.this, anchor);
            final LinearLayout row = new LinearLayout(anchor.getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(6), dp(4), dp(6), dp(4));
            for (String emoji : MusicCloud.SONG_REACTIONS) {
                final TextView view = new TextView(anchor.getContext());
                view.setText(emoji);
                // The default colour is partly see-through, and emoji would be too.
                view.setTextColor(getThemedColor(Theme.key_actionBarDefaultSubmenuItem));
                view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 26);
                view.setGravity(Gravity.CENTER);
                view.setBackground(Theme.createSelectorDrawable(getThemedColor(Theme.key_listSelector), Theme.RIPPLE_MASK_CIRCLE_20DP));
                view.setContentDescription(emoji);
                view.setOnClickListener(v -> {
                    options.dismiss();
                    final int[] loc = new int[2];
                    reactButton.getLocationInWindow(loc);
                    final int[] own = new int[2];
                    bubbles.getLocationInWindow(own);
                    bubbles.setOwnReactionOrigin(loc[0] - own[0] + reactButton.getWidth() / 2f, loc[1] - own[1]);
                    bubbles.react(library.me(), emoji);
                    cloud.reactToSong(playlist, player.currentItem(playlist), emoji);
                });
                row.addView(view, LayoutHelper.createLinear(44, 44));
            }
            options.addView(row);
            options.show();
        }

        void flyInFromAddMember(long userId) {
            final float x = pillsScroll.getLeft() + addMemberPill.getLeft() + addMemberPill.getWidth() / 2f - pillsScroll.getScrollX();
            final float y = pillsScroll.getTop() + addMemberPill.getTop() + addMemberPill.getHeight() / 2f;
            AndroidUtilities.runOnUIThread(() -> bubbles.flyIn(userId, x, y), 30);
        }

        // -------------------------------------------------------------- places

        /** Chooses what a window this size has room for. {@code most} is the height the stage may take. */
        void fit(boolean side, int width, int most) {
            this.side = side;
            actionBar.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST));
            level = FULL;
            while (level < NO_TITLE && minHeight() > most) {
                level++;
            }
            applyVisibility();
        }

        /** The least height the stage needs for what it shows. */
        int minHeight() {
            int height = actionBar.getMeasuredHeight() + dp(CONTROLS + 6) + bottomSpace();
            if (level < NO_TITLE) {
                height += dp(INFO + 6);
            }
            if (level < NO_SEEK) {
                height += dp(SEEK + 2);
            }
            if (level < NO_PILLS) {
                height += dp(PILLS - 2);
            }
            return height;
        }

        /** Under the controls: the tracklist's rounded edge lies over the stage, or the system's bar does. */
        private int bottomSpace() {
            return side ? bottomInset + dp(10) : dp(22 + 10);
        }

        /** Where the stage's own column ends when the tracklist is beside it. */
        int columnEnd(int width) {
            final int room = width - leftInset - rightInset;
            return leftInset + Math.max(dp(300), Math.min(dp(440), Math.round(room * 0.46f)));
        }

        private int pillsTop() {
            return actionBar.getMeasuredHeight() - dp(2);
        }

        /** Where the risen tracklist stops: just under the pills, so the header and pills stay in reach. */
        int raisedPanelTop() {
            return level < NO_PILLS ? pillsTop() + dp(PILLS + 2) : actionBar.getMeasuredHeight() + dp(2);
        }

        private void applyVisibility() {
            pillsScroll.setVisibility(level < NO_PILLS ? VISIBLE : GONE);
            infoLayout.setVisibility(active && level < NO_TITLE ? VISIBLE : GONE);
            seekRow.setVisibility(active && level < NO_SEEK ? VISIBLE : GONE);
            controls.setVisibility(active ? VISIBLE : GONE);
            idleLayout.setVisibility(active ? GONE : VISIBLE);
        }

        private void measure(View view, int width, int height) {
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            final int w = MeasureSpec.getSize(widthMeasureSpec);
            final int h = MeasureSpec.getSize(heightMeasureSpec);
            final int column = (side ? columnEnd(w) : w - rightInset) - leftInset;
            measure(art, w, h);
            measure(bubbles, w, h);
            actionBar.measure(MeasureSpec.makeMeasureSpec(column, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST));
            fitPills(column);
            measure(pillsScroll, column, dp(PILLS));
            measure(infoLayout, column - dp(40), dp(INFO));
            measure(seekRow, column - dp(28), dp(SEEK));
            // On a wide window the buttons stay together.
            measure(controls, Math.min(column - dp(24), dp(420)), dp(CONTROLS));
            idleLayout.measure(MeasureSpec.makeMeasureSpec(Math.min(column, dp(460)), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST));
            setMeasuredDimension(w, h);
        }

        private void place(View view, int left, int top) {
            view.layout(left, top, left + view.getMeasuredWidth(), top + view.getMeasuredHeight());
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            final int w = r - l;
            final int h = b - t;
            final int left = leftInset;
            final int right = side ? columnEnd(w) : w - rightInset;
            place(art, 0, 0);
            place(bubbles, 0, 0);
            place(actionBar, left, 0);
            place(pillsScroll, left, pillsTop());

            final int bottom = h - bottomSpace();
            final int controlsTop = bottom - dp(CONTROLS);
            place(controls, (left + right - controls.getMeasuredWidth()) / 2, controlsTop);
            final int seekTop = controlsTop - dp(SEEK + 2);
            place(seekRow, left + dp(14), seekTop);
            final int infoTop = (level < NO_SEEK ? seekTop : controlsTop) - dp(INFO + 6);
            place(infoLayout, left + dp(20), infoTop);
            final int idleTop = bottom - idleLayout.getMeasuredHeight();
            place(idleLayout, (left + right - idleLayout.getMeasuredWidth()) / 2, idleTop);

            // The open part of the cover: under the buttons and above the words.
            final int header = actionBar.getMeasuredHeight();
            final int openTop = level < NO_PILLS ? pillsTop() + dp(PILLS) : header;
            final int textTop = !active ? idleTop : level < NO_TITLE ? infoTop : controlsTop;
            final int idleEnd = idleText.getVisibility() == VISIBLE ? idleTop + idleText.getMeasuredHeight() : idleTop;
            final int textEnd = !active ? idleEnd : level < NO_TITLE ? infoTop + dp(INFO) : controlsTop;
            art.setPlaces(side ? right : w, header, openTop, textTop, textEnd, side);
            // Members float at its sides, so the middle of the cover stays free.
            final float inset = Math.max(dp(40), (right - left) * 0.14f);
            bubbles.setLanes(left + inset, right - inset, openTop + dp(2), textTop - dp(10));
        }

        // -------------------------------------------------------------- content

        void update(boolean animated) {
            if (playlist == null) {
                return;
            }
            final boolean wasActive = active;
            active = isActive();
            final MusicLibrary.Track track = active ? player.currentTrack() : null;
            applyVisibility();

            // pills
            final boolean shared = playlist.isShared();
            // Reactions are real reactions on the song's message in the group, so only a shared playlist has them.
            reactButton.setVisibility(shared ? VISIBLE : GONE);
            groupPill.setText(getString(shared ? R.string.MusicTabGroupChat : R.string.MusicTabShareToGroupShort));
            addMemberPill.setAlpha(sharing ? 0.5f : 1f);
            modePill.setVisibility(shared ? VISIBLE : GONE);
            final boolean together = player.isTogether(playlist);
            final int mode = together ? R.string.MusicTabTogether : pendingJoin ? R.string.MusicTabJoining : R.string.MusicTabOnMyOwn;
            if (modeShown != mode) {
                modeShown = mode;
                // Lit in the colour of the rings while on: whether the music is shared shows at a glance.
                setPillColor(modePill, together ? 0xF21E7A3A : 0x66000000);
                modePill.setText(getString(mode));
                modePill.setContentDescription(getString(together ? R.string.MusicTabModeTogetherDescription : R.string.MusicTabModeSoloDescription));
            }

            // members
            // Listeners first, so the people in the session are the ones shown when the group is big.
            final List<Long> listening = library.liveListeners(playlist);
            final ArrayList<Long> others = new ArrayList<>(listening);
            for (Long id : library.otherMembers(playlist)) {
                if (!others.contains(id)) {
                    others.add(id);
                }
            }
            final HashSet<Long> live = new HashSet<>(listening);
            bubbles.setMembers(others, live);
            bubbles.setPlaying(active && player.isPlaying());

            // song or ways to start
            if (active && track != null) {
                art.showSong(track, library.getMessageObject(track), MusicPhoto.of(currentAccount, playlist));
                held = player.isHeld(playlist);
                setTextIfChanged(songTitle, TextUtils.isEmpty(track.title) ? getString(R.string.AudioUnknownTitle) : track.title);
                final MusicLibrary.Item item = player.currentItem(playlist);
                // A call paused this phone only: say so, and leave play as the one way on, back to the others.
                setTextIfChanged(songSubtitle, held ? getString(R.string.MusicTabHeldLine) : MusicFormat.artistAddedBy(track, item == null ? 0 : item.addedBy, shared));
                songSubtitle.setTextColor(held ? 0xFFFFD27A : 0xCCFFFFFF);
                for (View button : skipButtons) {
                    button.setEnabled(!held);
                    button.setAlpha(held ? 0.35f : 1f);
                }
                seekRow.setAlpha(held ? 0.35f : 1f);
                playDrawable.setPause(player.isPlaying(), animated && wasActive);
                if (miniPlayDrawable != null) {
                    miniPlayDrawable.setPause(player.isPlaying(), animated && wasActive);
                    miniPlay.setContentDescription(getString(player.isPlaying() ? R.string.AccActionPause : R.string.AccActionPlay));
                }
                playButton.setContentDescription(getString(player.isPlaying() ? R.string.AccActionPause : R.string.AccActionPlay));
                updateProgress();
            } else {
                held = false;
                art.showPlaylist(playlist, MusicPhoto.of(currentAccount, playlist));
                updateWaysToStart(shared, live);
            }
            if (wasActive != active) {
                requestLayout();
            }
        }

        private void updateWaysToStart(boolean shared, HashSet<Long> live) {
            final boolean someoneListens = shared && !live.isEmpty();
            idleText.setTextColor(someoneListens ? LIVE : 0xE6FFFFFF);
            // How many songs there are says the tracklist below.
            idleText.setVisibility(someoneListens || playlist.items.isEmpty() ? VISIBLE : GONE);
            if (playlist.items.isEmpty()) {
                idleText.setText(getString(R.string.MusicTabEmptyPlaylist));
                idlePrimary.setText(getString(R.string.MusicTabAddSongs));
                idlePrimary.setOnClickListener(v -> MusicAddSheet.show(MusicPlaylistActivity.this, playlist));
                idleSecondary.setVisibility(GONE);
                return;
            }
            if (someoneListens) {
                idleText.setText("● " + MusicFormat.listening(new ArrayList<>(live)));
            }
            idleSecondary.setVisibility(VISIBLE);
            if (shared) {
                // Starting a session is the point of a shared playlist, also while nobody is listening yet.
                idlePrimary.setText(withHeadphones(getString(pendingJoin ? R.string.MusicTabJoining : R.string.MusicTabListenTogether)));
                idlePrimary.setOnClickListener(v -> join());
                idleSecondary.setText(getString(R.string.MusicTabPlayOnMyOwn));
                idleSecondary.setOnClickListener(v -> playOnMyOwn());
            } else {
                idlePrimary.setText(getString(R.string.MusicTabPlay));
                idlePrimary.setOnClickListener(v -> player.playPlaylist(playlist, null, 0));
                idleSecondary.setText(getString(R.string.MusicTabShuffle));
                idleSecondary.setOnClickListener(v -> {
                    final List<MusicLibrary.Track> tracks = library.playlistTracks(playlist);
                    if (!tracks.isEmpty()) {
                        player.playPlaylist(playlist, tracks.get(org.telegram.messenger.Utilities.fastRandom.nextInt(tracks.size())), 0);
                    }
                });
            }
        }

        private void setTextIfChanged(TextView view, CharSequence text) {
            if (!TextUtils.equals(view.getText(), text)) {
                view.setText(text);
            }
        }

        void updateProgress() {
            if (!active || draggingSeek) {
                return;
            }
            final double duration = player.duration();
            final double position = player.position();
            seekBar.setProgress(duration > 0 ? (float) (position / duration) : 0);
            setTime(timeLeft, MusicFormat.time(position));
            setTime(timeRight, "-" + MusicFormat.time(Math.max(0, duration - position)));
        }

        /** Progress comes several times a second: only a new text is worth a new picture. */
        private void setTime(TextView view, String time) {
            if (!time.contentEquals(view.getText())) {
                view.setText(time);
            }
        }
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        // Back first lowers a risen tracklist, then leaves.
        if (sheetRange > 0 && sheetProgress > 0.01f) {
            if (invoked) {
                animateSheet(0f);
            }
            return false;
        }
        return super.onBackPressed(invoked);
    }

    /** Keeps the group chat and the player one tap apart without stacking screens. */
    public static String linkedChatTitle(int account, long dialogId) {
        if (dialogId == 0) {
            return null;
        }
        if (dialogId == UserConfig.getInstance(account).getClientUserId()) {
            return getString(R.string.SavedMessages);
        }
        return DialogObject.getShortName(account, dialogId);
    }
}
