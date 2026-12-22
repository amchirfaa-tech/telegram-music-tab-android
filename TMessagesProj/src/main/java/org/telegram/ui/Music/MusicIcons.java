/*
 * Music tab concept for Telegram for Android.
 * It is licensed under GNU GPL v. 2 or later, like the rest of the app.
 */

package org.telegram.ui.Music;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;

import org.telegram.messenger.AndroidUtilities;

/** Player icons drawn in code at Telegram's weight: seek 10 s, previous/next and the new playlist card. */
final class MusicIcons {

    private MusicIcons() {
    }

    private abstract static class Base extends Drawable {
        protected final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        protected final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        protected final int size;

        Base(int size) {
            this.size = size;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            stroke.setColor(0xFFFFFFFF);
            fill.setColor(0xFFFFFFFF);
        }

        @Override
        public int getIntrinsicWidth() {
            return size;
        }

        @Override
        public int getIntrinsicHeight() {
            return size;
        }

        @Override
        public void setAlpha(int alpha) {
            stroke.setAlpha(alpha);
            fill.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            stroke.setColorFilter(colorFilter);
            fill.setColorFilter(colorFilter);
        }

        void setColor(int color) {
            setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** A circular arrow with "10" inside: back when {@code forward} is false. */
    static class SeekDrawable extends Base {
        private final boolean forward;
        private final RectF arc = new RectF();
        private final Path arrow = new Path();

        SeekDrawable(boolean forward, int size) {
            super(size);
            this.forward = forward;
            fill.setTextAlign(Paint.Align.CENTER);
            fill.setTypeface(AndroidUtilities.bold());
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            final Rect b = getBounds();
            final float s = Math.min(b.width(), b.height());
            final float cx = b.exactCenterX();
            final float cy = b.exactCenterY();
            final float r = s * 0.36f;
            stroke.setStrokeWidth(s * 0.075f);
            arc.set(cx - r, cy - r, cx + r, cy + r);
            canvas.save();
            if (forward) {
                canvas.scale(-1, 1, cx, cy);
            }
            // From the top, clockwise around, with the arrow head at the top pointing back (left).
            canvas.drawArc(arc, -90, 300, false, stroke);
            final float tipX = cx;
            final float tipY = cy - r;
            arrow.reset();
            arrow.moveTo(tipX + s * 0.13f, tipY - s * 0.11f);
            arrow.lineTo(tipX, tipY);
            arrow.lineTo(tipX + s * 0.13f, tipY + s * 0.11f);
            canvas.drawPath(arrow, stroke);
            canvas.restore();
            fill.setTextSize(s * 0.30f);
            final Paint.FontMetrics fm = fill.getFontMetrics();
            canvas.drawText("10", cx, cy - (fm.ascent + fm.descent) / 2f + s * 0.01f, fill);
        }
    }

    /** Previous or next: a triangle and a bar. */
    static class SkipDrawable extends Base {
        private final boolean next;
        private final Path path = new Path();
        private final RectF bar = new RectF();

        SkipDrawable(boolean next, int size) {
            super(size);
            this.next = next;
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            final Rect b = getBounds();
            final float s = Math.min(b.width(), b.height());
            final float cx = b.exactCenterX();
            final float cy = b.exactCenterY();
            canvas.save();
            if (!next) {
                canvas.scale(-1, 1, cx, cy);
            }
            final float h = s * 0.62f;
            final float w = s * 0.50f;
            final float left = cx - s * 0.32f;
            path.reset();
            path.moveTo(left, cy - h / 2);
            path.lineTo(left + w, cy);
            path.lineTo(left, cy + h / 2);
            path.close();
            fill.setPathEffect(new android.graphics.CornerPathEffect(s * 0.08f));
            canvas.drawPath(path, fill);
            bar.set(left + w + s * 0.03f, cy - h / 2, left + w + s * 0.15f, cy + h / 2);
            canvas.drawRoundRect(bar, s * 0.05f, s * 0.05f, fill);
            canvas.restore();
        }
    }

    /** The "New playlist" card: a tinted square with a plus. */
    static class NewPlaylistDrawable extends Drawable {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint plus = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float radius;

        NewPlaylistDrawable(int background, int accent, float radius) {
            this.radius = radius;
            bg.setColor(background);
            plus.setColor(accent);
            plus.setStyle(Paint.Style.STROKE);
            plus.setStrokeCap(Paint.Cap.ROUND);
            plus.setStrokeWidth(dp(3));
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            final Rect b = getBounds();
            rect.set(b);
            canvas.drawRoundRect(rect, radius, radius, bg);
            final float cx = rect.centerX();
            final float cy = rect.centerY();
            final float arm = Math.max(dp(7), Math.min(rect.width(), rect.height()) * 0.12f);
            canvas.drawLine(cx - arm, cy, cx + arm, cy, plus);
            canvas.drawLine(cx, cy - arm, cx, cy + arm, plus);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
