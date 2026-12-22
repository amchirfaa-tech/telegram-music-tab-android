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
import android.text.TextPaint;
import android.view.View;

import org.telegram.messenger.LiteMode;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.Components.CubicBezierInterpolator;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Members floating at the two sides of the cover: they drift slowly, pulse with the music, wear a green ring while they
 * listen, fly in when they join, and send reactions that rise out of their bubble.
 */
@SuppressLint("ViewConstructor")
public class MusicBubblesView extends View {

    private static final int MAX_PER_LANE = 3;

    private static final class Bubble {
        long userId;
        MusicArt.UserAvatar avatar;
        boolean live;
        int lane;
        int slot;
        float phase;
        float size;
        long appearStart;
        float fromX = Float.NaN;
        float fromY = Float.NaN;
        float x;
        float y;
    }

    private static final class Floater {
        String emoji;
        float x;
        float y;
        long start;
    }

    private final ArrayList<Bubble> bubbles = new ArrayList<>();
    private final ArrayList<Floater> floaters = new ArrayList<>();
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint emojiPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final long startTime = System.currentTimeMillis();
    private boolean playing;
    private float ownReactionX = Float.NaN;
    private float ownReactionY = Float.NaN;

    public MusicBubblesView(Context context) {
        super(context);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dp(2.5f));
        ringPaint.setColor(0xFF4BD566);
        // A light edge keeps a photo apart from the cover behind it.
        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setStrokeWidth(dp(1.5f));
        edgePaint.setColor(0xB3FFFFFF);
        glowPaint.setColor(0x4D4BD566);
        shadowPaint.setColor(0x59000000);
        emojiPaint.setTextAlign(Paint.Align.CENTER);
        emojiPaint.setTextSize(dp(28));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    private float leftLane;
    private float rightLane;
    private float laneTop;
    private float laneBottom;

    /**
     * The middles of the two lanes, and the height they may use: below the buttons and above the song's name. Bubbles
     * stay inside it and shrink a little when it is tight, so they never overlap or cover the controls.
     */
    public void setLanes(float left, float right, float top, float bottom) {
        if (leftLane != left || rightLane != right || laneTop != top || laneBottom != bottom) {
            leftLane = left;
            rightLane = right;
            laneTop = top;
            laneBottom = bottom;
            invalidate();
        }
    }

    /** Where the user's own reactions start: the reaction button. */
    public void setOwnReactionOrigin(float x, float y) {
        ownReactionX = x;
        ownReactionY = y;
    }

    public void setPlaying(boolean playing) {
        if (this.playing != playing) {
            this.playing = playing;
            invalidate();
        }
    }

    /** Other members (not the user); {@code live} are listening now. */
    public void setMembers(List<Long> ids, Set<Long> live) {
        final ArrayList<Bubble> next = new ArrayList<>();
        final HashSet<Long> seen = new HashSet<>();
        for (int i = 0; i < ids.size() && next.size() < MAX_PER_LANE * 2; i++) {
            final long id = ids.get(i);
            if (!seen.add(id)) {
                continue;
            }
            Bubble bubble = find(id);
            if (bubble == null) {
                bubble = new Bubble();
                bubble.userId = id;
                bubble.avatar = new MusicArt.UserAvatar(this, UserConfig.selectedAccount, id, 48);
                if (isAttachedToWindow()) {
                    bubble.avatar.attach();
                }
                bubble.phase = (float) (Math.abs(id * 2654435761L % 1000) / 1000.0 * Math.PI * 2);
            }
            bubble.live = live.contains(id);
            final int index = next.size();
            bubble.lane = index % 2;
            bubble.slot = index / 2;
            bubble.size = dp(48 - (index % 3) * 5);
            bubble.avatar.setTextSize((int) (bubble.size * 0.38f));
            next.add(bubble);
        }
        for (Bubble old : bubbles) {
            if (!next.contains(old)) {
                old.avatar.detach();
            }
        }
        bubbles.clear();
        bubbles.addAll(next);
        updateDescription();
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        for (Bubble b : bubbles) {
            b.avatar.attach();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        for (Bubble b : bubbles) {
            b.avatar.detach();
        }
    }

    private Bubble find(long id) {
        for (Bubble b : bubbles) {
            if (b.userId == id) {
                return b;
            }
        }
        return null;
    }

    /** A new member's bubble flies in from a point, such as the Add member button. */
    public void flyIn(long userId, float fromX, float fromY) {
        final Bubble bubble = find(userId);
        if (bubble != null) {
            bubble.fromX = fromX;
            bubble.fromY = fromY;
            bubble.appearStart = System.currentTimeMillis();
            invalidate();
        }
    }

    public void react(long userId, String emoji) {
        final Floater f = new Floater();
        f.emoji = emoji;
        final Bubble bubble = find(userId);
        if (bubble != null) {
            f.x = bubble.x;
            f.y = bubble.y - bubble.size / 2f;
        } else if (!Float.isNaN(ownReactionX)) {
            f.x = ownReactionX;
            f.y = ownReactionY;
        } else {
            f.x = (leftLane + rightLane) / 2f;
            f.y = laneBottom;
        }
        f.start = System.currentTimeMillis();
        floaters.add(f);
        invalidate();
    }

    private void updateDescription() {
        final StringBuilder sb = new StringBuilder();
        for (Bubble b : bubbles) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(MusicFormat.fullName(b.userId));
            if (b.live) {
                sb.append(", ").append(LocaleController.getString(R.string.MusicTabListeningNow));
            }
        }
        setContentDescription(sb);
    }

    private static boolean animationsAllowed() {
        return LiteMode.isEnabled(LiteMode.FLAG_CALLS_ANIMATIONS);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final long now = System.currentTimeMillis();
        final boolean animate = animationsAllowed();
        final float t = animate ? (now - startTime) / 1000f : 0f;
        final float level = playing && animate ? 0.5f + 0.5f * (float) Math.sin(t * 2.2f) : 0f;

        // Each lane gets equal slots of at least 42 dp; who does not fit is left out, the ones listening last of all.
        final float room = laneBottom - laneTop;
        final int fits = Math.min(MAX_PER_LANE, (int) (room / dp(42)));
        final int fullestLane = Math.min(fits, (bubbles.size() + 1) / 2);
        // 13 dp are left between two photos for the rings around them.
        final float maxSize = fullestLane > 0 ? Math.max(dp(30), Math.min(dp(48), room / fullestLane - dp(13))) : 0;
        boolean needsFrame = false;

        for (Bubble b : bubbles) {
            if (b.slot >= fits) {
                b.x = b.lane == 0 ? leftLane : rightLane;
                b.y = laneBottom;
                continue;
            }
            final int perLane = (bubbles.size() + (b.lane == 0 ? 1 : 0)) / 2;
            final float size = Math.min(b.size, maxSize);
            final float laneSlot = room / Math.min(fits, perLane);
            float targetX = b.lane == 0 ? leftLane : rightLane;
            float targetY = laneTop + laneSlot * (b.slot + 0.5f);
            if (animate) {
                // Drift less when the slot is tight, so neighbours never touch.
                final float free = Math.max(0, Math.min(1, (laneSlot - size * 1.16f) / dp(16)));
                targetX += (float) (Math.sin(t * 0.7f + b.phase) * dp(6) + Math.sin(t * 0.31f + b.phase * 2) * dp(4));
                targetY += (float) ((Math.cos(t * 0.53f + b.phase * 1.3f) * dp(5) + Math.sin(t * 0.23f + b.phase) * dp(3)) * free);
            }
            float scale = 1f + (b.live ? (laneSlot > size * 1.3f ? 0.16f : 0.06f) : 0.04f) * level;
            if (b.appearStart > 0) {
                final float p = Math.min(1f, (now - b.appearStart) / 700f);
                final float e = CubicBezierInterpolator.EASE_OUT_BACK.getInterpolation(p);
                if (!Float.isNaN(b.fromX)) {
                    targetX = b.fromX + (targetX - b.fromX) * e;
                    targetY = b.fromY + (targetY - b.fromY) * e;
                }
                scale *= 0.4f + 0.6f * e;
                if (p >= 1f) {
                    b.appearStart = 0;
                } else {
                    needsFrame = true;
                }
            }
            b.x = targetX;
            b.y = targetY;
            final float r = size / 2f * scale;
            canvas.drawCircle(targetX, targetY + dp(2), r + dp(1), shadowPaint);
            if (b.live) {
                canvas.drawCircle(targetX, targetY, r + dp(6) + dp(4) * level, glowPaint);
            }
            b.avatar.setBounds((int) (targetX - r), (int) (targetY - r), (int) (targetX + r), (int) (targetY + r));
            b.avatar.draw(canvas);
            canvas.drawCircle(targetX, targetY, b.live ? r + dp(2.5f) : r + dp(0.5f), b.live ? ringPaint : edgePaint);
        }

        for (int i = floaters.size() - 1; i >= 0; i--) {
            final Floater f = floaters.get(i);
            final float p = (now - f.start) / 1600f;
            if (p >= 1f) {
                floaters.remove(i);
                continue;
            }
            final float rise = CubicBezierInterpolator.EASE_OUT.getInterpolation(p);
            emojiPaint.setAlpha((int) (255 * (p < 0.7f ? 1f : 1f - (p - 0.7f) / 0.3f)));
            final float s = 0.6f + 0.6f * Math.min(1f, p * 3f);
            canvas.save();
            canvas.scale(s, s, f.x, f.y - rise * dp(110));
            canvas.drawText(f.emoji, f.x + (float) Math.sin(p * 6 + f.start) * dp(8), f.y - rise * dp(110), emojiPaint);
            canvas.restore();
            needsFrame = true;
        }

        if (needsFrame) {
            invalidate();
        } else if (animate && !bubbles.isEmpty() && isShown()) {
            MusicArt.drawOn(this);
        }
    }
}
