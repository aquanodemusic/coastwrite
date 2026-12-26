package app.coastwrite;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.widget.EditText;
import android.widget.OverScroller;

/**
 * The page: an EditText that keeps gliding after a swipe and slows down
 * gently, like other Android lists (a plain EditText stops dead the moment
 * the finger lets go). A touch during the glide stops it (no cursor jump);
 * swiping again from there scrolls on and gives it a new push - in the same
 * direction on top of the speed it still had.
 */
final class FlingEditText extends EditText
{
    private final OverScroller scroller;
    private final int touchSlop, minFling, maxFling;
    private VelocityTracker velocity;
    private float downY, lastY;
    private boolean dragged, swallowGesture;
    private float carriedVelocity;   // what was left of the glide when the finger came down

    FlingEditText (Context context)
    {
        super (context);
        scroller = new OverScroller (context);
        ViewConfiguration vc = ViewConfiguration.get (context);
        touchSlop = vc.getScaledTouchSlop();
        minFling = vc.getScaledMinimumFlingVelocity();
        maxFling = vc.getScaledMaximumFlingVelocity();
    }

    /** Told whenever the page scrolls (the compare view keeps the other text alongside). */
    interface ScrollListener { void scrolled (FlingEditText v); }
    ScrollListener scrollListener;

    @Override protected void onScrollChanged (int l, int t, int ol, int ot)
    {
        super.onScrollChanged (l, t, ol, ot);
        if (scrollListener != null) scrollListener.scrolled (this);
    }

    /** Draws under the text (Delta mode's tints) and over it (its notes). */
    interface Overlay { void draw (Canvas c); }
    Overlay underlay, overlay;

    /** Undo and redo: the app's own (Ctrl+Z, Ctrl+Shift+Z / Ctrl+Y, and the text menu's Undo / Redo). */
    interface History { void undo(); void redo(); }
    History history;

    /** Told when the page changes size (its text wraps differently). */
    interface SizeListener { void sizeChanged (int w, int h); }
    SizeListener sizeListener;

    @Override protected void onDraw (Canvas c)
    {
        if (underlay != null) underlay.draw (c);
        super.onDraw (c);
        if (overlay != null) overlay.draw (c);
    }

    @Override protected void onSizeChanged (int w, int h, int ow, int oh)
    {
        super.onSizeChanged (w, h, ow, oh);
        if (sizeListener != null && w != ow) sizeListener.sizeChanged (w, h);
    }

    @Override public boolean onKeyShortcut (int keyCode, KeyEvent e)
    {
        if (history != null && e.isCtrlPressed() && ! e.isAltPressed())
        {
            if (keyCode == KeyEvent.KEYCODE_Z) { if (e.isShiftPressed()) history.redo(); else history.undo(); return true; }
            if (keyCode == KeyEvent.KEYCODE_Y) { history.redo(); return true; }
        }
        return super.onKeyShortcut (keyCode, e);
    }

    @Override public boolean onTextContextMenuItem (int id)
    {
        if (history != null && id == android.R.id.undo) { history.undo(); return true; }
        if (history != null && id == android.R.id.redo) { history.redo(); return true; }
        return super.onTextContextMenuItem (id);
    }

    int maxScrollY()
    {
        Layout layout = getLayout();
        if (layout == null) return 0;
        return Math.max (0, layout.getHeight() + getTotalPaddingTop() + getTotalPaddingBottom() - getHeight());
    }

    void stopFling()
    {
        if (! scroller.isFinished()) scroller.forceFinished (true);
    }

    @SuppressLint ("ClickableViewAccessibility")
    @Override public boolean onTouchEvent (MotionEvent e)
    {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement (e);

        switch (e.getActionMasked())
        {
            case MotionEvent.ACTION_DOWN:
                downY = lastY = e.getY();
                dragged = false;
                // a touch while it glides stops it (no cursor jump); this
                // gesture is then ours: a swipe scrolls on and pushes again
                swallowGesture = ! scroller.isFinished();
                carriedVelocity = swallowGesture ? scroller.getCurrVelocity() * Math.signum (scroller.getFinalY() - scroller.getCurrY()) : 0f;
                stopFling();
                if (swallowGesture) return true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs (e.getY() - downY) > touchSlop) dragged = true;
                if (swallowGesture)
                {
                    if (dragged)
                    {
                        int y = Math.max (0, Math.min (maxScrollY(), getScrollY() + Math.round (lastY - e.getY())));
                        scrollTo (0, y);
                    }
                    lastY = e.getY();
                    return true;
                }
                lastY = e.getY();
                break;
            case MotionEvent.ACTION_UP:
            {
                boolean wasSwallowed = swallowGesture;
                swallowGesture = false;
                velocity.computeCurrentVelocity (1000, maxFling);
                float vy = velocity.getYVelocity();
                if (wasSwallowed)
                {
                    // a second swipe: the new push, plus the old glide if it goes the same way
                    float v = -vy;
                    if (dragged && Math.abs (vy) > minFling)
                    {
                        if (Math.signum (v) == Math.signum (carriedVelocity))
                            v += carriedVelocity;
                        v = Math.max (-maxFling * 1.5f, Math.min (maxFling * 1.5f, v));
                        scroller.fling (0, getScrollY(), 0, Math.round (v), 0, 0, 0, maxScrollY());
                        postInvalidateOnAnimation();
                    }
                    recycle();
                    return true;
                }
                boolean handled = super.onTouchEvent (e);
                if (dragged && Math.abs (vy) > minFling && maxScrollY() > 0)
                {
                    scroller.fling (0, getScrollY(), 0, Math.round (-vy), 0, 0, 0, maxScrollY());
                    postInvalidateOnAnimation();
                }
                recycle();
                return handled;
            }
            case MotionEvent.ACTION_CANCEL:
                swallowGesture = false;
                recycle();
                break;
        }
        return super.onTouchEvent (e);
    }

    private void recycle()
    {
        if (velocity != null) { velocity.recycle(); velocity = null; }
    }

    @Override public void computeScroll()
    {
        if (scroller.computeScrollOffset())
        {
            scrollTo (0, Math.min (scroller.getCurrY(), maxScrollY()));
            postInvalidateOnAnimation();
        }
        else super.computeScroll();
    }
}
