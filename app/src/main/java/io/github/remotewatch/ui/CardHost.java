package io.github.remotewatch.ui;

import android.content.Context;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import io.github.remotewatch.core.CardSwipe;
import java.util.function.Consumer;

/** Intercepts deliberate interior swipes, never requests system gesture exclusion. */
public final class CardHost extends FrameLayout {
    private final Consumer<CardSwipe.Direction> swipe;
    private final boolean vertical;
    private final float edge, threshold;
    private float startX, startY;
    private boolean eligible, intercepted;
    private CardSwipe.Direction direction;
    public CardHost(Context context, boolean vertical, Consumer<CardSwipe.Direction> swipe) {
        super(context);
        this.vertical = vertical;
        this.swipe = swipe;
        float density = getResources().getDisplayMetrics().density;
        edge = 24 * density;
        threshold = 36 * density;
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                startX = event.getX();
                startY = event.getY();
                intercepted = false;
                direction = null;
                eligible = CardSwipe.interior(startX, startY, getWidth(), getHeight(), edge,
                        getResources().getConfiguration().isScreenRound());
            }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> eligible = false;
            case MotionEvent.ACTION_MOVE -> {
                if (eligible && event.getPointerCount() == 1) {
                    direction = CardSwipe.direction(event.getX() - startX, event.getY() - startY, threshold, vertical);
                    if (direction != null) {
                        intercepted = true;
                        return true;
                    }
                }
            }
        }
        return false;
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!intercepted && !eligible) return super.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            eligible = false;
            direction = null;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            CardSwipe.Direction completed = eligible
                    ? CardSwipe.direction(event.getX() - startX, event.getY() - startY, threshold, vertical) : null;
            boolean deliver = completed != null && (direction == null || direction == completed);
            intercepted = false;
            eligible = false;
            direction = null;
            if (deliver) swipe.accept(completed);
        }
        return true;
    }
}
