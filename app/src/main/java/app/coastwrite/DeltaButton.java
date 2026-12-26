package app.coastwrite;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * The "d" in the top bar: a tap turns Delta mode on and off (a filled disc
 * while it is on); holding it for 3 seconds - a ring fills up meanwhile -
 * makes Delta forget everything it remembers.
 */
final class DeltaButton extends View
{
    interface Listener
    {
        void toggle();
        void forget();
        void heldTooShort();
    }

    static final long HOLD_MS = 3000;
    private static final long TAP_MS = 450;       // longer than this is a hold, not a tap

    private final Listener listener;
    private final Paint letter = new Paint (Paint.ANTI_ALIAS_FLAG);
    private final Paint disc = new Paint (Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint (Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();
    private final float density;
    private Palette pal;
    private boolean on;

    private long downAt = -1;
    private boolean done;
    private final Runnable tick = new Runnable()
    {
        @Override public void run()
        {
            if (downAt < 0 || done) return;
            long held = SystemClock.uptimeMillis() - downAt;
            if (held >= HOLD_MS)
            {
                done = true;
                performHapticFeedback (HapticFeedbackConstants.LONG_PRESS);
                listener.forget();
            }
            else postOnAnimation (this);
            invalidate();
        }
    };

    DeltaButton (Context c, Listener listener)
    {
        super (c);
        this.listener = listener;
        density = c.getResources().getDisplayMetrics().density;
        letter.setTypeface (Typeface.create ("sans-serif-medium", Typeface.NORMAL));
        letter.setTextAlign (Paint.Align.CENTER);
        letter.setTextSize (android.util.TypedValue.applyDimension (android.util.TypedValue.COMPLEX_UNIT_SP, 20, c.getResources().getDisplayMetrics()));
        ring.setStyle (Paint.Style.STROKE);
        ring.setStrokeWidth (2.5f * density);
        ring.setStrokeCap (Paint.Cap.ROUND);
        setClickable (true);
        setFocusable (true);
        setContentDescription ("Delta mode");
    }

    void setPalette (Palette p)
    {
        pal = p;
        setBackground (MainActivity.ripple (getContext(), true));
        invalidate();
    }

    void setOn (boolean on)
    {
        this.on = on;
        setSelected (on);
        if (android.os.Build.VERSION.SDK_INT >= 30) setStateDescription (on ? "On" : "Off");
        invalidate();
    }

    @Override protected void onDraw (Canvas c)
    {
        if (pal == null) return;
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = 14 * density;
        if (on)
        {
            disc.setColor (pal.accent);
            c.drawCircle (cx, cy, r, disc);
        }
        letter.setColor (on ? pal.background : pal.icon);
        Paint.FontMetrics fm = letter.getFontMetrics();
        c.drawText ("d", cx, cy - (fm.ascent + fm.descent) / 2, letter);

        // holding: the ring fills up over the 3 seconds
        if (downAt >= 0)
        {
            long held = SystemClock.uptimeMillis() - downAt;
            float f = done ? 1f : Math.max (0f, Math.min (1f, (held - TAP_MS) / (float) (HOLD_MS - TAP_MS)));
            if (f > 0)
            {
                float rr = r + 3 * density;
                arc.set (cx - rr, cy - rr, cx + rr, cy + rr);
                ring.setColor (pal.removed);
                c.drawArc (arc, -90, 360 * f, false, ring);
            }
        }
    }

    @SuppressLint ("ClickableViewAccessibility")
    @Override public boolean onTouchEvent (MotionEvent e)
    {
        switch (e.getActionMasked())
        {
            case MotionEvent.ACTION_DOWN:
                downAt = SystemClock.uptimeMillis();
                done = false;
                drawableHotspotChanged (e.getX(), e.getY());
                setPressed (true);
                postOnAnimation (tick);
                return true;
            case MotionEvent.ACTION_MOVE:
            {
                float slop = 16 * density;
                if (downAt >= 0 && (e.getX() < -slop || e.getY() < -slop || e.getX() > getWidth() + slop || e.getY() > getHeight() + slop))
                    stopHolding();
                return true;
            }
            case MotionEvent.ACTION_UP:
            {
                if (downAt < 0) return true;
                long held = SystemClock.uptimeMillis() - downAt;
                boolean wasDone = done;
                stopHolding();
                if (wasDone) return true;
                if (held < TAP_MS) performClick();
                else listener.heldTooShort();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                stopHolding();
                return true;
        }
        return super.onTouchEvent (e);
    }

    private void stopHolding()
    {
        downAt = -1;
        removeCallbacks (tick);
        setPressed (false);
        invalidate();
    }

    @Override public boolean performClick()
    {
        super.performClick();
        listener.toggle();
        return true;
    }

    // the hold, for accessibility services: a long click
    @Override public void onInitializeAccessibilityNodeInfo (AccessibilityNodeInfo info)
    {
        super.onInitializeAccessibilityNodeInfo (info);
        info.addAction (new AccessibilityNodeInfo.AccessibilityAction (AccessibilityNodeInfo.ACTION_LONG_CLICK, "Forget Delta memory"));
        info.setLongClickable (true);
    }

    @Override public boolean performAccessibilityAction (int action, android.os.Bundle args)
    {
        if (action == AccessibilityNodeInfo.ACTION_LONG_CLICK) { listener.forget(); return true; }
        return super.performAccessibilityAction (action, args);
    }
}
