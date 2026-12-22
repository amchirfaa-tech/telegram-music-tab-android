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
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.music.MusicLibrary;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;

import java.util.Collections;
import java.util.List;

/** A playlist or artist row: a 48 dp cover (round for artists), a title and a subtitle. Or the row for a new playlist. */
@SuppressLint("ViewConstructor")
public class MusicRowCell extends FrameLayout {

    private final Theme.ResourcesProvider resourcesProvider;
    private final BackupImageView image;
    private final LinearLayout texts;
    private final TextView title;
    private final TextView subtitle;
    private final MusicAvatarsView live;
    private boolean needDivider;

    public MusicRowCell(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setWillNotDraw(false);

        image = new BackupImageView(context);
        addView(image, LayoutHelper.createFrame(48, 48, Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT), 14, 0, 14, 0));

        texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        title = new TextView(context);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        title.setTypeface(AndroidUtilities.bold());
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        texts.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        subtitle = new TextView(context);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        subtitle.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        subtitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourcesProvider));
        texts.addView(subtitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        addView(texts, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

        live = new MusicAvatarsView(context, 22).alignRight(!LocaleController.isRTL);
        addView(live, LayoutHelper.createFrame(64, 30, Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT), 10, 0, 10, 0));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(dp(68), MeasureSpec.EXACTLY));
    }

    public void setPlaylist(MusicLibrary.Playlist p, CharSequence sub, boolean divider) {
        image.setRoundRadius(dp(12));
        image.setImageDrawable(MusicArt.playlistCover(p, dp(12)));
        set(p.title, sub, Theme.key_windowBackgroundWhiteBlackText, MusicLibrary.getInstance(UserConfig.selectedAccount).liveListeners(p), divider);
    }

    public void setArtist(String name, CharSequence sub, boolean divider) {
        image.setRoundRadius(dp(24));
        image.setImageDrawable(MusicArt.artistCover(name));
        set(name, sub, Theme.key_windowBackgroundWhiteBlackText, Collections.emptyList(), divider);
    }

    /** An action in the place of a playlist: the same tile as the first card on the shelf. */
    public void setNew(CharSequence text, boolean divider) {
        final int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
        image.setRoundRadius(dp(12));
        image.setImageDrawable(new MusicIcons.NewPlaylistDrawable(Theme.multAlpha(accent, 0.12f), accent, dp(12)));
        set(text, null, Theme.key_windowBackgroundWhiteBlueText4, Collections.emptyList(), divider);
    }

    private void set(CharSequence name, CharSequence sub, int color, List<Long> listening, boolean divider) {
        title.setText(name);
        title.setTextColor(Theme.getColor(color, resourcesProvider));
        subtitle.setText(sub);
        subtitle.setVisibility(sub == null ? GONE : VISIBLE);
        live.setPeople(listening, true);
        live.setVisibility(listening.isEmpty() ? GONE : VISIBLE);
        // The lines end where the photos of those listening begin.
        final int end = listening.isEmpty() ? dp(16) : dp(10 + 8) + live.peopleWidth();
        final LayoutParams lp = (LayoutParams) texts.getLayoutParams();
        lp.leftMargin = LocaleController.isRTL ? end : dp(76);
        lp.rightMargin = LocaleController.isRTL ? dp(76) : end;
        texts.requestLayout();
        needDivider = divider;
        setContentDescription(sub == null ? name : name + ", " + sub);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (needDivider) {
            final Paint divider = Theme.getThemePaint(Theme.key_paint_divider, resourcesProvider);
            if (divider != null) {
                canvas.drawLine(LocaleController.isRTL ? 0 : dp(76), getHeight() - 1, getWidth() - (LocaleController.isRTL ? dp(76) : 0), getHeight() - 1, divider);
            }
        }
    }
}
