/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.CheckBox2;
import org.telegram.ui.Components.LayoutHelper;

/** A song row: cover, title, artist (and who added it), a menu button and an optional drag handle. */
@SuppressLint("ViewConstructor")
public class MusicTrackCell extends FrameLayout {

    private final Theme.ResourcesProvider resourcesProvider;
    public final BackupImageView cover;
    private MusicArt.UserAvatar byAvatar;
    private final EqualizerView equalizer;
    private final TextView titleView;
    private final TextView subtitleView;
    public final ImageView menuButton;
    public final ImageView dragHandle;
    private final CheckBox2 checkBox;
    private final LinearLayout textLayout;
    private boolean needDivider;
    private boolean current;
    private boolean highlighted;
    private boolean selectable;
    private final Paint highlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint currentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.RectF tintRect = new android.graphics.RectF();
    private float highlightAlpha;
    /** Accessibility actions added for reordering, so a recycled row can drop them. */
    public int accessibilityMoveUp;
    public int accessibilityMoveDown;

    public MusicTrackCell(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setWillNotDraw(false);

        cover = new BackupImageView(context);
        cover.setRoundRadius(dp(12));
        addView(cover, LayoutHelper.createFrame(44, 44, Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT), 16, 0, 16, 0));

        equalizer = new EqualizerView(context);
        equalizer.setVisibility(GONE);
        addView(equalizer, LayoutHelper.createFrame(44, 44, Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT), 16, 0, 16, 0));

        checkBox = new CheckBox2(context, 21, resourcesProvider);
        checkBox.setColor(-1, Theme.key_windowBackgroundWhite, Theme.key_checkboxCheck);
        checkBox.setDrawUnchecked(false);
        checkBox.setDrawBackgroundAsArc(3);
        checkBox.setVisibility(GONE);
        addView(checkBox, LayoutHelper.createFrame(24, 24, Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT), 44, 14, 44, 0));

        textLayout = new LinearLayout(context);
        textLayout.setOrientation(LinearLayout.VERTICAL);

        titleView = new TextView(context);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        textLayout.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        subtitleView = new TextView(context);
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        subtitleView.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        subtitleView.setCompoundDrawablePadding(dp(6));
        textLayout.addView(subtitleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        addView(textLayout, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 72, 0, 16, 0));

        menuButton = new ImageView(context);
        menuButton.setScaleType(ImageView.ScaleType.CENTER);
        menuButton.setImageResource(R.drawable.ic_ab_other);
        menuButton.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, resourcesProvider), Theme.RIPPLE_MASK_CIRCLE_20DP));
        menuButton.setContentDescription(LocaleController.getString(R.string.AccDescrMoreOptions));
        menuButton.setVisibility(GONE);
        addView(menuButton, LayoutHelper.createFrame(40, 40, Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT), 4, 0, 4, 0));

        dragHandle = new ImageView(context);
        dragHandle.setScaleType(ImageView.ScaleType.CENTER);
        dragHandle.setImageResource(R.drawable.list_reorder);
        dragHandle.setContentDescription(LocaleController.getString(R.string.MusicTabReorder));
        dragHandle.setVisibility(GONE);
        addView(dragHandle, LayoutHelper.createFrame(40, 40, Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT), 4, 0, 4, 0));

        updateColors();
    }

    public void updateColors() {
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider));
        subtitleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourcesProvider));
        final int icon = Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon, resourcesProvider);
        menuButton.setColorFilter(icon);
        dragHandle.setColorFilter(icon);
        final int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
        highlightPaint.setColor(accent);
        currentPaint.setColor(Theme.multAlpha(accent, 0.1f));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (byAvatar != null) {
            byAvatar.attach();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (byAvatar != null) {
            byAvatar.detach();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(dp(64), MeasureSpec.EXACTLY));
    }

    /**
     * @param playlist  the playlist this is a row of, whose picture stands in for a missing cover; or null
     * @param subtitle  artist, or artist and who added the song
     * @param addedBy   shows that member's avatar before the subtitle, 0 for none
     */
    public void set(MusicLibrary.Track track, MessageObject messageObject, MusicLibrary.Playlist playlist, CharSequence subtitle, long addedBy, boolean divider) {
        titleView.setText(track == null ? "" : (TextUtils.isEmpty(track.title) ? LocaleController.getString(R.string.AudioUnknownTitle) : track.title));
        subtitleView.setText(subtitle);
        if (byAvatar != null && (addedBy == 0 || byAvatar.userId != addedBy)) {
            byAvatar.detach();
            byAvatar = null;
        }
        if (addedBy != 0) {
            if (byAvatar == null) {
                byAvatar = new MusicArt.UserAvatar(subtitleView, UserConfig.selectedAccount, addedBy, 16);
                if (isAttachedToWindow()) {
                    byAvatar.attach();
                }
            }
            final MusicArt.UserAvatar avatar = byAvatar;
            avatar.setTextSize(dp(8));
            avatar.setBounds(0, 0, dp(16), dp(16));
            if (LocaleController.isRTL) {
                subtitleView.setCompoundDrawables(null, null, avatar, null);
            } else {
                subtitleView.setCompoundDrawables(avatar, null, null, null);
            }
        } else {
            subtitleView.setCompoundDrawables(null, null, null, null);
        }
        MusicArt.setTrackCover(cover, track, messageObject, playlist, 44, 12);
        needDivider = divider;
        updateRightPadding();
        setWillNotDraw(!divider && !highlighted && !current);
        invalidate();
    }

    public void setShowMenu(boolean show) {
        menuButton.setVisibility(show ? VISIBLE : GONE);
        updateRightPadding();
    }

    public void setShowDrag(boolean show) {
        dragHandle.setVisibility(show ? VISIBLE : GONE);
        final FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) menuButton.getLayoutParams();
        if (LocaleController.isRTL) {
            lp.leftMargin = dp(show ? 40 : 4);
        } else {
            lp.rightMargin = dp(show ? 40 : 4);
        }
        menuButton.setLayoutParams(lp);
        updateRightPadding();
    }

    private void updateRightPadding() {
        int end = 16;
        if (menuButton.getVisibility() == VISIBLE) {
            end += 32;
        }
        if (dragHandle.getVisibility() == VISIBLE) {
            end += 36;
        }
        final FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) textLayout.getLayoutParams();
        if (LocaleController.isRTL) {
            lp.leftMargin = dp(end);
            lp.rightMargin = dp(72);
        } else {
            lp.leftMargin = dp(72);
            lp.rightMargin = dp(end);
        }
        textLayout.setLayoutParams(lp);
    }

    public void setSelectable(boolean selectable) {
        this.selectable = selectable;
        checkBox.setVisibility(selectable ? VISIBLE : GONE);
    }

    public void setChecked(boolean checked, boolean animated) {
        if (selectable) {
            checkBox.setChecked(checked, animated);
        }
    }

    public boolean isChecked() {
        return selectable && checkBox.isChecked();
    }

    /** A song that is not in the shared playlist's group (yet): its cover is pale, and the line under its name says why. */
    public void setWaiting(boolean waiting) {
        cover.setAlpha(waiting ? 0.45f : 1f);
    }

    /** The song playing now: a soft accent tile behind the row, an accent title and moving bars over the cover. */
    public void setCurrent(boolean current, boolean playing) {
        this.current = current;
        equalizer.setVisibility(current ? VISIBLE : GONE);
        equalizer.setPlaying(current && playing);
        titleView.setTextColor(Theme.getColor(current ? Theme.key_windowBackgroundWhiteBlueText2 : Theme.key_windowBackgroundWhiteBlackText, resourcesProvider));
        titleView.setTypeface(current ? AndroidUtilities.bold() : null);
        setWillNotDraw(!needDivider && !highlighted && !current);
        invalidate();
    }

    /** A brief accent wash for a song that was just added. */
    public void setHighlighted(boolean value) {
        if (highlighted == value) {
            return;
        }
        highlighted = value;
        highlightAlpha = value ? 1f : 0f;
        setWillNotDraw(false);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // Both tints are tiles inset from the edges, rounded like the cards around them.
        tintRect.set(dp(6), dp(3), getWidth() - dp(6), getHeight() - dp(3));
        if (current) {
            canvas.drawRoundRect(tintRect, dp(16), dp(16), currentPaint);
        }
        if (highlighted && highlightAlpha > 0) {
            highlightPaint.setAlpha((int) (0x22 * highlightAlpha));
            canvas.drawRoundRect(tintRect, dp(16), dp(16), highlightPaint);
        }
        if (needDivider) {
            final Paint divider = Theme.getThemePaint(Theme.key_paint_divider, resourcesProvider);
            if (divider != null) {
                canvas.drawLine(LocaleController.isRTL ? 0 : dp(72), getHeight() - 1, getWidth() - (LocaleController.isRTL ? dp(72) : 0), getHeight() - 1, divider);
            }
        }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setText(titleView.getText() + ", " + subtitleView.getText());
        if (selectable) {
            info.setCheckable(true);
            info.setChecked(checkBox.isChecked());
        }
    }

    /** Three bars that move while the song plays; still when it is paused. */
    private static class EqualizerView extends View {
        private static final float[] STILL = {0.45f, 0.8f, 0.6f};
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private boolean playing;
        private long start = System.currentTimeMillis();

        EqualizerView(Context context) {
            super(context);
            paint.setColor(0xFFFFFFFF);
            shade.setColor(0x66000000);
        }

        void setPlaying(boolean value) {
            if (playing != value) {
                playing = value;
                start = System.currentTimeMillis();
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            rect.set(0, 0, getWidth(), getHeight());
            canvas.drawRoundRect(rect, dp(12), dp(12), shade);
            final float t = (System.currentTimeMillis() - start) / 1000f;
            final float barW = dp(3.5f);
            final float gap = dp(3);
            final float total = barW * 3 + gap * 2;
            float x = (getWidth() - total) / 2f;
            final float bottom = getHeight() / 2f + dp(8);
            for (int i = 0; i < 3; i++) {
                final float level = playing ? 0.35f + 0.65f * (float) Math.abs(Math.sin(t * (3.1f + i * 1.3f) + i * 1.7f)) : STILL[i];
                final float h = dp(16) * level;
                rect.set(x, bottom - h, x + barW, bottom);
                canvas.drawRoundRect(rect, barW / 2, barW / 2, paint);
                x += barW + gap;
            }
            if (playing && LiteModeAllows.animations()) {
                MusicArt.drawOn(this);
            }
        }
    }

    /** Power saving keeps the bars, the bubbles and the stage glow still, like voice chat animations. */
    static final class LiteModeAllows {
        static boolean animations() {
            return org.telegram.messenger.LiteMode.isEnabled(org.telegram.messenger.LiteMode.FLAG_CALLS_ANIMATIONS);
        }
    }
}
