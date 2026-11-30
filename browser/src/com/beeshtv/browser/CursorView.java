package com.beeshtv.browser;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

/**
 * The on-screen pointer, moved with the D-pad. Holding a direction starts slow, for precise aim, and
 * speeds up over about half a second. Pushing against an edge reports how far it would have gone, so
 * the page can scroll instead. It fades out when left alone and comes back on the next press.
 *
 * It's a small view the size of the arrow that moves by translation, so moving it never redraws
 * anything: the page and any video under it keep their full frame rate.
 */
final class CursorView extends View {
    interface Listener {
        void onMove(float x, float y);
        /** The pointer is held against an edge; scroll the page by this much. */
        void onEdge(float dx, float dy);
    }

    static final int LEFT = 1, RIGHT = 2, UP = 4, DOWN = 8;
    private static final long FADE_AFTER_MS = 6000;

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG),
            fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float minSpeed, maxSpeed, pad, radius, stroke;
    private Listener listener;
    private float x = -1, y = -1;
    private int held;
    private long heldSince, wokeAt;

    CursorView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        minSpeed = 4 * d;
        maxSpeed = 26 * d;
        // A solid white dot with its hot spot in the middle and two rings round it, dark then white, so
        // it shows on dark and white pages alike.
        pad = sizePx(c) / 2f;
        radius = 8 * d;
        stroke = 2.4f * d;
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(stroke);
        edge.setColor(0xE6000000);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.8f * d);
        ring.setColor(0xFFFFFFFF);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
        // Hidden until the first press puts it in the middle of the screen.
        setAlpha(0f);
    }

    /** The ring plus room for its edge. */
    static int sizePx(Context c) {
        return Math.round(36 * c.getResources().getDisplayMetrics().density);
    }

    void setListener(Listener l) { listener = l; }
    float pointerX() { return x; }
    float pointerY() { return y; }

    private int areaW() { return ((View) getParent()).getWidth(); }
    private int areaH() { return ((View) getParent()).getHeight(); }

    /** A direction key went down (true) or up (false). */
    void press(int dir, boolean down) {
        if (!placed()) return;
        if (down) {
            if (glide != null) glide.cancel();
            if ((held & dir) == 0) {
                if (held == 0) heldSince = SystemClock.uptimeMillis();
                held |= dir;
                wake();
                // A tap moves one small step at once, for fine aim; holding then speeds up.
                if (heldSince == SystemClock.uptimeMillis() || held == dir) step(dir, minSpeed * 2);
                removeCallbacks(tick);
                postOnAnimation(tick);
            }
        } else {
            held &= ~dir;
        }
    }

    private void step(int dir, float by) {
        float dx = (dir & RIGHT) != 0 ? by : (dir & LEFT) != 0 ? -by : 0;
        float dy = (dir & DOWN) != 0 ? by : (dir & UP) != 0 ? -by : 0;
        float nx = Math.max(0, Math.min(areaW() - 1, x + dx)), ny = Math.max(0, Math.min(areaH() - 1, y + dy));
        if (nx == x && ny == y) {
            if (listener != null) listener.onEdge(dx * 4, dy * 4);
            return;
        }
        moveTo(nx, ny);
        if (listener != null) listener.onMove(x, y);
    }

    /** Puts the pointer in the middle the first time it's needed, once the screen has a size. */
    private boolean placed() {
        if (x >= 0) return true;
        if (areaW() == 0) return false;
        moveTo(areaW() / 2f, areaH() / 2f);
        return true;
    }

    /** Slides quickly to a point (a jump to the next link, say), then reports the move. */
    void glideTo(float nx, float ny) {
        if (!placed()) return;
        wake();
        if (glide != null) glide.cancel();
        float fx = x, fy = y;
        float tx = Math.max(0, Math.min(areaW() - 1, nx)), ty = Math.max(0, Math.min(areaH() - 1, ny));
        glide = android.animation.ValueAnimator.ofFloat(0f, 1f);
        glide.setDuration(120);
        glide.setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
        glide.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            moveTo(fx + (tx - fx) * t, fy + (ty - fy) * t);
        });
        glide.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (listener != null) listener.onMove(x, y);
            }
        });
        glide.start();
    }

    /** One fixed step that way, for when there's nothing to jump to. */
    void nudge(int dir, float by) {
        if (!placed()) return;
        wake();
        step(dir, by);
    }

    private android.animation.ValueAnimator glide;

    void moveTo(float nx, float ny) {
        x = nx;
        y = ny;
        setTranslationX(x - pad);
        setTranslationY(y - pad);
    }

    /** Shows the pointer again and restarts the fade timer (at most a few times a second). */
    void wake() {
        if (!placed()) return;
        long now = SystemClock.uptimeMillis();
        if (getAlpha() == 1f && now - wokeAt < 300) return;
        wokeAt = now;
        animate().cancel();
        setAlpha(1f);
        removeCallbacks(fade);
        postDelayed(fade, FADE_AFTER_MS);
    }

    private final Runnable fade = () -> animate().alpha(0f).setDuration(400).start();

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (held == 0) return;
            float t = Math.min(1f, (SystemClock.uptimeMillis() - heldSince) / 550f);
            float speed = minSpeed + (maxSpeed - minSpeed) * t * t;
            float dx = ((held & RIGHT) != 0 ? speed : 0) - ((held & LEFT) != 0 ? speed : 0);
            float dy = ((held & DOWN) != 0 ? speed : 0) - ((held & UP) != 0 ? speed : 0);
            float nx = Math.max(0, Math.min(areaW() - 1, x + dx));
            float ny = Math.max(0, Math.min(areaH() - 1, y + dy));
            float overX = x + dx - nx, overY = y + dy - ny;
            if (nx != x || ny != y) {
                moveTo(nx, ny);
                if (listener != null) listener.onMove(x, y);
            }
            if ((overX != 0 || overY != 0) && listener != null) listener.onEdge(overX * 1.6f, overY * 1.6f);
            wake();
            postOnAnimation(this);
        }
    };

    @Override
    protected void onDraw(Canvas c) {
        c.drawCircle(pad, pad, radius, fill);
        c.drawCircle(pad, pad, radius + stroke / 2, edge);
        c.drawCircle(pad, pad, radius + stroke + ring.getStrokeWidth() / 2, ring);
    }
}
