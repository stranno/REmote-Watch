package io.github.remotewatch.ui;

import android.content.Context;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import io.github.remotewatch.core.CardSwipe;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Captures only configured interior gestures. Never excludes native system gestures. */
public final class CardHost extends FrameLayout {
    private final Predicate<CardSwipe.Direction> allowed;
    private final Consumer<CardSwipe.Direction> swipe;
    private final float edge, threshold;
    private float startX, startY;
    private boolean eligible;
    private CardSwipe.Direction direction;

    public CardHost(Context context, Predicate<CardSwipe.Direction> allowed,
                    Consumer<CardSwipe.Direction> swipe) {
        super(context);
        this.allowed = allowed;
        this.swipe = swipe;
        float density = getResources().getDisplayMetrics().density;
        edge = 24 * density;
        threshold = 36 * density;
    }

    private void begin(MotionEvent event) {
        startX = event.getX();
        startY = event.getY();
        direction = null;
        eligible = (allowed.test(CardSwipe.Direction.LEFT) ||
                allowed.test(CardSwipe.Direction.UP) || allowed.test(CardSwipe.Direction.DOWN)) &&
                CardSwipe.interior(startX, startY, getWidth(), getHeight(), edge,
                        getResources().getConfiguration().isScreenRound());
    }

    private void cancel() {
        eligible = false;
        direction = null;
    }

    private boolean detect(MotionEvent event) {
        if (!eligible || event.getPointerCount() != 1) return false;
        if (direction != null) return true;
        float dx = event.getX() - startX, dy = event.getY() - startY;
        if (!CardSwipe.deliberate(dx, dy, threshold)) return false;
        CardSwipe.Direction candidate = CardSwipe.direction(dx, dy, threshold);
        // Reject unbound, disabled and rightward gestures for their entire sequence.
        if (candidate == null || !allowed.test(candidate)) {
            cancel();
            return false;
        }
        direction = candidate;
        return true;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> begin(event);
            case MotionEvent.ACTION_MOVE -> { return detect(event); }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> cancel();
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // If a non-clickable child did not accept DOWN, the host may recognize a swipe.
            begin(event);
            return eligible;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN ||
                event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            cancel();
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            detect(event);
        } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            CardSwipe.Direction completed = CardSwipe.direction(event.getX() - startX,
                    event.getY() - startY, threshold);
            CardSwipe.Direction deliver = eligible && direction != null && direction == completed &&
                    allowed.test(direction) ? direction : null;
            cancel();
            if (deliver != null) swipe.accept(deliver);
        }
        return true;
    }
}
