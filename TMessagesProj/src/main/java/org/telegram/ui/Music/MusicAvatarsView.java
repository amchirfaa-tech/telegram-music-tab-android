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
import android.view.View;

import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.Theme;

import java.util.ArrayList;
import java.util.List;

/** Up to three overlapping member avatars, with a green ring for those listening now. They start at the left edge. */
@SuppressLint("ViewConstructor")
public class MusicAvatarsView extends View {

    private final int sizeDp;
    private final ArrayList<MusicArt.UserAvatar> avatars = new ArrayList<>();
    private boolean live;
    private boolean atRight;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cut = new Paint(Paint.ANTI_ALIAS_FLAG);

    public MusicAvatarsView(Context context, int sizeDp) {
        super(context);
        this.sizeDp = sizeDp;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(dp(2));
        ring.setColor(Theme.getColor(Theme.key_chats_onlineCircle));
        cut.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
    }

    public void setPeople(List<Long> ids, boolean live) {
        this.live = live;
        for (MusicArt.UserAvatar old : avatars) {
            old.detach();
        }
        avatars.clear();
        for (int i = 0; i < ids.size() && i < 3; i++) {
            final MusicArt.UserAvatar drawable = new MusicArt.UserAvatar(this, UserConfig.selectedAccount, ids.get(i), sizeDp);
            drawable.setTextSize(dp(sizeDp * 0.4f));
            if (isAttachedToWindow()) {
                drawable.attach();
            }
            avatars.add(drawable);
        }
        cut.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        invalidate();
    }

    /** For the end of a row: the avatars end at the right edge instead, also when there are fewer than three. */
    MusicAvatarsView alignRight(boolean atRight) {
        this.atRight = atRight;
        return this;
    }

    /** How wide the avatars are together, in pixels. */
    int peopleWidth() {
        return avatars.isEmpty() ? 0 : dp(sizeDp) + (avatars.size() - 1) * step() + dp(6);
    }

    private int step() {
        return (int) (dp(sizeDp) * 0.62f);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        for (MusicArt.UserAvatar a : avatars) {
            a.attach();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        for (MusicArt.UserAvatar a : avatars) {
            a.detach();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int size = dp(sizeDp);
        final int start = atRight ? getWidth() - peopleWidth() : 0;
        final float cy = getHeight() / 2f;
        for (int i = avatars.size() - 1; i >= 0; i--) {
            final int left = start + i * step() + dp(3);
            final float cx = left + size / 2f;
            canvas.drawCircle(cx, cy, size / 2f + dp(2.5f), cut);
            final MusicArt.UserAvatar drawable = avatars.get(i);
            drawable.setBounds(left, (int) (cy - size / 2f), left + size, (int) (cy + size / 2f));
            drawable.draw(canvas);
            if (live) {
                canvas.drawCircle(cx, cy, size / 2f + dp(1), ring);
            }
        }
    }
}
