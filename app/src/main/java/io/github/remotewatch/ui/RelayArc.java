package io.github.remotewatch.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/** Fixed to the card host. Progress never competes with the scroll view for touches. */
public final class RelayArc extends Drawable {
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int accent;
    private int progress = -1;
    private int opacity = 255;

    public RelayArc(int accent, float width) {
        this.accent = accent;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(width);
        stroke.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setProgress(int value) {
        if (progress == value) return;
        progress = value;
        invalidateSelf();
    }

    @Override public void draw(Canvas canvas) {
        if (progress < 0) return;
        Rect bounds = getBounds();
        float radius = Math.min(bounds.width(), bounds.height()) / 2f - stroke.getStrokeWidth();
        if (radius <= 0) return;
        float x = bounds.exactCenterX(), y = bounds.exactCenterY();
        stroke.setColor(0xff26343b);
        stroke.setAlpha(opacity);
        canvas.drawArc(x-radius, y-radius, x+radius, y+radius, 125, 290, false, stroke);
        if (progress == 0) return;
        stroke.setColor(accent);
        stroke.setAlpha(opacity);
        canvas.drawArc(x-radius, y-radius, x+radius, y+radius, 125, 290f * progress / 1000f, false, stroke);
    }

    @Override public void setAlpha(int alpha) { opacity = alpha; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { stroke.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
