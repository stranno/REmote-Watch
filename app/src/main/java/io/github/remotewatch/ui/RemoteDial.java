package io.github.remotewatch.ui;

import android.content.Context;
import io.github.remotewatch.R;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.customview.widget.ExploreByTouchHelper;
import io.github.remotewatch.core.DialGeometry;
import io.github.remotewatch.core.RemoteKey;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** All eight sectors plus OK have full radial hit areas and virtual accessible buttons. */
public final class RemoteDial extends View {
    private static final int BG = Color.BLACK, PAD = 0xff20343c, AUX = 0xff1a222b;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path[] slices = new Path[8];
    private final Set<RemoteKey> keys;
    private final Consumer<RemoteKey> send;
    private final Runnable cards;
    private final ExploreByTouchHelper accessibility;
    private final int slop;
    private float cx, cy, radius, downX, downY;
    private RemoteKey pressed;
    private boolean moved;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path[] icons = new Path[8];
    private final int accent;
    private final boolean vibrate, animatePress;
    private RemoteKey pulse;
    private float intensity;
    private final android.animation.ValueAnimator fade = android.animation.ValueAnimator.ofFloat(1f, 0f);

    public RemoteDial(Context context, Set<RemoteKey> keys, Consumer<RemoteKey> send, Runnable cards,
                      int accent, boolean vibrate, boolean animatePress) {
        super(context);
        this.keys = EnumSet.copyOf(keys);
        this.send = send;
        this.cards = cards;
        this.accent = accent;
        this.vibrate = vibrate;
        this.animatePress = animatePress;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        paint.setPathEffect(new android.graphics.CornerPathEffect(dp(4)));
        fade.setDuration(125);
        fade.addUpdateListener(a -> {
            intensity = (float)a.getAnimatedValue();
            invalidate();
        });
        for (int i = 0; i < icons.length; i++) icons[i] = DialIcon.forKey(DialGeometry.RING[i]);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        for (int i = 0; i < slices.length; i++) slices[i] = new Path();
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        accessibility = new ExploreByTouchHelper(this) {
            @Override protected int getVirtualViewAt(float x, float y) {
                RemoteKey key = hit(x, y);
                return key == null || !hasAction(key) ? INVALID_ID : key.ordinal();
            }
            @Override protected void getVisibleVirtualViews(List<Integer> ids) {
                for (RemoteKey key : DialGeometry.RING) if (hasAction(key)) ids.add(key.ordinal());
                if (RemoteDial.this.keys.contains(RemoteKey.OK)) ids.add(RemoteKey.OK.ordinal());
            }
            @Override protected void onPopulateNodeForVirtualView(int id, AccessibilityNodeInfoCompat node) {
                RemoteKey key = RemoteKey.values()[id];
                node.setClassName("android.widget.Button");
                node.setContentDescription(description(key));
                node.setBoundsInParent(bounds(key));
                node.setEnabled(isEnabled());
                node.setClickable(true);
                node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK);
            }
            @Override protected boolean onPerformActionForVirtualView(int id, int action, android.os.Bundle arguments) {
                if (action != AccessibilityNodeInfo.ACTION_CLICK || !isEnabled()) return false;
                RemoteKey key = RemoteKey.values()[id];
                if (!hasAction(key)) return false;
                sendEventForVirtualView(id, android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED);
                dispatch(key);
                return true;
            }
        };
        ViewCompat.setAccessibilityDelegate(this, accessibility);
    }

    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
    private RemoteKey hit(float x, float y) { return DialGeometry.hit(x - cx, y - cy, radius); }
    private String description(RemoteKey key) {
        return switch (key) {
            case UP -> getContext().getString(R.string.ui_up); case DOWN -> getContext().getString(R.string.ui_down); case LEFT -> getContext().getString(R.string.ui_left); case RIGHT -> getContext().getString(R.string.ui_right);
            case OK -> getContext().getString(R.string.ui_select); case BACK -> getContext().getString(R.string.ui_back); case HOME -> getContext().getString(R.string.ui_home); case MENU -> getContext().getString(R.string.ui_open_remote_cards);
            case PLAY_PAUSE -> getContext().getString(R.string.ui_play_or_pause); default -> key.name();
        };
    }
    private boolean hasAction(RemoteKey key) {
        return key == RemoteKey.MENU || keys.contains(key);
    }
    private void dispatch(RemoteKey key) {
        if (vibrate) performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        if (animatePress) {
            fade.cancel();
            pulse = key;
            fade.start();
        }
        // This visible sector is strictly local; TV's MENU remains on the media card.
        if (key == RemoteKey.MENU) cards.run();
        else send.accept(key);
    }
    private int index(RemoteKey key) {
        for (int i = 0; i < DialGeometry.RING.length; i++) if (DialGeometry.RING[i] == key) return i;
        return -1;
    }
    private Rect bounds(RemoteKey key) {
        if (key == RemoteKey.OK) {
            float r = radius * DialGeometry.HUB;
            return new Rect((int)(cx-r), (int)(cy-r), (int)(cx+r), (int)(cy+r));
        }
        int i = index(key);
        if (i < 0) return new Rect(0, 0, 1, 1);
        RectF r = new RectF();
        slices[i].computeBounds(r, true);
        Rect result = new Rect();
        r.roundOut(result);
        return result;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        cx = w / 2f; cy = h / 2f;
        radius = Math.max(0, Math.min(cx, cy) - dp(3));
        float inner = radius * DialGeometry.HUB + dp(2);
        RectF outer = new RectF(cx-radius, cy-radius, cx+radius, cy+radius);
        RectF hub = new RectF(cx-inner, cy-inner, cx+inner, cy+inner);
        for (int i = 0; i < slices.length; i++) {
            float start = i * 45f - 22.5f + 1.7f;
            float sweep = 45f - 3.4f;
            Path p = slices[i];
            p.reset();
            p.arcTo(outer, start, sweep, true);
            p.arcTo(hub, start + sweep, -sweep);
            p.close();
        }
        accessibility.invalidateRoot();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(BG);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        for (int i = 0; i < slices.length; i++) {
            RemoteKey key = DialGeometry.RING[i];
            int base = key == RemoteKey.MENU ? 0xff29454c : (i % 2 == 0 ? PAD : AUX);
            float light = highlight(key);
            paint.setColor(androidx.core.graphics.ColorUtils.blendARGB(base, accent, light));
            canvas.drawPath(slices[i], paint);
            double angle = Math.toRadians(i * 45);
            float iconRadius = radius * ((key == RemoteKey.UP || key == RemoteKey.DOWN) ? .57f : .68f);
            float x = cx + (float)Math.cos(angle) * iconRadius;
            float y = cy + (float)Math.sin(angle) * iconRadius;
            stroke.setColor(androidx.core.graphics.ColorUtils.blendARGB(
                    isEnabled() && hasAction(key) ? Color.WHITE : 0xff89989c, BG, light));
            stroke.setStrokeWidth(i % 2 == 0 ? 2.8f : 2.1f);
            float scale = Math.min(dp(1), radius / 88f) * (1f - .09f * light);
            canvas.save();
            canvas.translate(x, y);
            canvas.scale(scale, scale);
            canvas.drawPath(icons[i], stroke);
            canvas.restore();
        }
        float light = highlight(RemoteKey.OK);
        paint.setColor(androidx.core.graphics.ColorUtils.blendARGB(
                isEnabled() ? accent : 0xff648681, Color.WHITE, light * .6f));
        canvas.drawCircle(cx, cy, (radius * DialGeometry.HUB - dp(1)) * (1f - .07f * light), paint);
        paint.setColor(BG);
        paint.setTextSize(dp(19));
        canvas.drawText("OK", cx, cy - (paint.ascent()+paint.descent())/2, paint);
    }

    private float highlight(RemoteKey key) {
        return pressed == key ? 1f : pulse == key ? intensity : 0f;
    }

    @Override protected void onDetachedFromWindow() {
        fade.cancel();
        intensity = 0;
        super.onDetachedFromWindow();
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (!enabled) pressed = null;
        invalidate();
        if (accessibility != null) accessibility.invalidateRoot();
    }
    @Override public boolean dispatchHoverEvent(MotionEvent event) {
        return accessibility.dispatchHoverEvent(event) || super.dispatchHoverEvent(event);
    }
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        return accessibility.dispatchKeyEvent(event) || super.dispatchKeyEvent(event);
    }
    @Override protected void onFocusChanged(boolean gain, int direction, Rect previous) {
        super.onFocusChanged(gain, direction, previous);
        if (accessibility != null) accessibility.onFocusChanged(gain, direction, previous);
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        // Always consume a gesture started on the dial, but emit at most one key on a short release.
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                downX = event.getX(); downY = event.getY();
                moved = false;
                pressed = isEnabled() ? hit(downX, downY) : null;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (Math.hypot(event.getX()-downX, event.getY()-downY) > slop) { moved = true; pressed = null; }
            }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> { moved = true; pressed = null; }
            case MotionEvent.ACTION_UP -> {
                RemoteKey key = pressed;
                pressed = null;
                if (!moved && Math.hypot(event.getX()-downX, event.getY()-downY) <= slop
                        && isEnabled() && key != null && key == hit(event.getX(), event.getY()) && hasAction(key)) {
                    performClick();
                    accessibility.sendEventForVirtualView(key.ordinal(), android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED);
                    dispatch(key);
                }
            }
        }
        invalidate();
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
}
