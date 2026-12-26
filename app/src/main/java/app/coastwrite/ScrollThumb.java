package app.coastwrite;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.view.MotionEvent;
import android.view.View;

/**
 * The scrollbar on the right of the page: a pill in the accent colour that
 * follows the text and can be dragged to move through it quickly. It shows
 * only while the text is taller than the page; touches away from the pill
 * go through to the text.
 */
final class ScrollThumb extends View
{
    private final FlingEditText editor;
    private final Paint paint = new Paint (Paint.ANTI_ALIAS_FLAG);
    private final RectF pill = new RectF();
    private final float density;
    private boolean dragging;
    private float grabOffset;

    ScrollThumb (Context context, FlingEditText editor)
    {
        super (context);
        this.editor = editor;
        density = context.getResources().getDisplayMetrics().density;
        editor.setOnScrollChangeListener ((v, x, y, ox, oy) -> invalidate());
        editor.addOnLayoutChangeListener ((v, l, t, r, b, ol, ot, or, ob) -> invalidate());
    }

    // places marked along the track (the compare view's changes), as text offsets and colours
    private int[] markAt = new int[0], markColour = new int[0];
    private final Paint markPaint = new Paint();

    void setMarks (int[] offsets, int[] colours)
    {
        markAt = offsets;
        markColour = colours;
        invalidate();
    }

    void setColour (int argb)
    {
        paint.setColor (argb);
        invalidate();
    }

    /** How far the text can scroll (0: it fits on the page). */
    private int maxScroll()
    {
        Layout layout = editor.getLayout();
        if (layout == null) return 0;
        int content = layout.getHeight() + editor.getTotalPaddingTop() + editor.getTotalPaddingBottom();
        return Math.max (0, content - editor.getHeight());
    }

    private boolean updatePill()
    {
        int max = maxScroll();
        if (max <= 0) return false;
        float track = getHeight() - 8 * density;
        float content = max + editor.getHeight();
        float len = Math.max (40 * density, track * editor.getHeight() / content);
        float top = 4 * density + (track - len) * Math.min (1f, editor.getScrollY() / (float) max);
        float w = (dragging ? 7 : 5) * density;
        float right = getWidth() - 4 * density;
        pill.set (right - w, top, right, top + len);
        return true;
    }

    @Override protected void onDraw (Canvas canvas)
    {
        if (! updatePill()) return;
        Layout layout = editor.getLayout();
        if (markAt.length > 0 && layout != null && layout.getHeight() > 0)
        {
            float track = getHeight() - 8 * density, h = layout.getHeight();
            float right = getWidth() - 13 * density, left = right - 5 * density;
            int len = editor.length();
            for (int i = 0; i < markAt.length; ++i)
            {
                float y = 4 * density + track * layout.getLineTop (layout.getLineForOffset (Math.min (markAt[i], len))) / h;
                markPaint.setColor (markColour[i]);
                canvas.drawRect (left, y, right, y + Math.max (2 * density, 3 * density), markPaint);
            }
        }
        paint.setAlpha (dragging ? 255 : 200);
        float r = pill.width() / 2;
        canvas.drawRoundRect (pill, r, r, paint);
    }

    @SuppressLint ("ClickableViewAccessibility")
    @Override public boolean onTouchEvent (MotionEvent e)
    {
        switch (e.getActionMasked())
        {
            case MotionEvent.ACTION_DOWN:
                // only a touch on (or right next to) the pill grabs it
                if (! updatePill() || e.getY() < pill.top - 16 * density || e.getY() > pill.bottom + 16 * density)
                    return false;
                dragging = true;
                editor.stopFling();
                grabOffset = e.getY() - pill.top;
                getParent().requestDisallowInterceptTouchEvent (true);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (! dragging) return false;
                {
                    int max = maxScroll();
                    float track = getHeight() - 8 * density - pill.height();
                    float f = track > 0 ? (e.getY() - grabOffset - 4 * density) / track : 0;
                    editor.scrollTo (0, Math.round (Math.max (0f, Math.min (1f, f)) * max));
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                invalidate();
                return true;
        }
        return dragging;
    }
}
