package app.coastwrite;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * "Compare with…": the open text stays an ordinary, editable page; the other
 * file sits beside it (or above it, on a narrow screen) read-only. The other
 * file is the old side (red: only there), the open text the new side (green:
 * only here); moved text is violet in both. The two scroll together, the
 * changes are marked along each scrollbar, ⌃ / ⌄ step through them, ⇄ swaps
 * old and new, and the comparison follows the writing (a moment after typing
 * stops).
 *
 * This view is the compare bar; {@link #otherPane()} is the read-only page,
 * placed by the activity.
 */
final class ComparePanel extends LinearLayout
{
    interface Host
    {
        void closeCompare();
        void sideBySideChanged (boolean on);
    }

    private static final long REDO_DELAY_MS = 700;
    private static final int MAX_SCROLL_MARKS = 1500;

    private final Host host;
    private Palette pal;
    private final Handler handler = new Handler (Looper.getMainLooper());

    private final View bar, rule;
    private final ImageButton layoutButton, swapButton, prevButton, nextButton, closeButton;
    private final TextView info;

    // the pages
    private final FlingEditText editor;
    private final ScrollThumb editorThumb;
    private final TextView editorHead;
    private final LinearLayout otherPane;
    private final TextView otherHead;
    private final FlingEditText other;
    private final ScrollThumb otherThumb;

    // what is compared
    private boolean active, swapped, sideBySide;
    private String otherName = "", openName = "";
    private Differ.Result result;
    private int generation, textVersion;
    private int currentChange = -1;
    private boolean syncing;
    private final Runnable redo = this::run;

    // the marks this view put into the two pages
    private final Set<Object> editorMarks = Collections.newSetFromMap (new IdentityHashMap<>());
    private final ArrayList<Object> otherMarks = new ArrayList<>();

    ComparePanel (Context c, Palette pal, FlingEditText editor, ScrollThumb editorThumb, TextView editorHead, Host host)
    {
        super (c);
        this.host = host;
        this.pal = pal;
        this.editor = editor;
        this.editorThumb = editorThumb;
        this.editorHead = editorHead;
        setOrientation (VERTICAL);

        LinearLayout top = new LinearLayout (c);
        top.setOrientation (HORIZONTAL);
        top.setGravity (Gravity.CENTER_VERTICAL);
        top.setPadding (dp (4), 0, dp (4), 0);
        bar = top;
        layoutButton = button (R.drawable.ic_columns, "Side by side");
        layoutButton.setOnClickListener (v -> { setSideBySide (! sideBySide); host.sideBySideChanged (sideBySide); });
        top.addView (layoutButton, new LayoutParams (dp (44), dp (44)));
        swapButton = button (R.drawable.ic_swap, "Swap old and new");
        swapButton.setOnClickListener (v -> { swapped = ! swapped; currentChange = -1; updateHeads(); run(); });
        top.addView (swapButton, new LayoutParams (dp (44), dp (44)));
        info = new TextView (c);
        info.setTextSize (13);
        info.setSingleLine (true);
        info.setEllipsize (TextUtils.TruncateAt.END);
        info.setGravity (Gravity.CENTER);
        info.setPadding (dp (4), 0, dp (4), 0);
        top.addView (info, new LayoutParams (0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        prevButton = button (R.drawable.ic_prev, "Previous change");
        prevButton.setOnClickListener (v -> step (-1));
        top.addView (prevButton, new LayoutParams (dp (44), dp (44)));
        nextButton = button (R.drawable.ic_next, "Next change");
        nextButton.setOnClickListener (v -> step (1));
        top.addView (nextButton, new LayoutParams (dp (44), dp (44)));
        closeButton = button (R.drawable.ic_close, "Close compare");
        closeButton.setOnClickListener (v -> host.closeCompare());
        top.addView (closeButton, new LayoutParams (dp (44), dp (44)));
        addView (top, new LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, dp (48)));
        rule = new View (c);
        addView (rule, new LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, Math.max (1, dp (0.75f))));

        // the other file: a page that can be read, scrolled, selected and copied, not changed
        otherPane = new LinearLayout (c);
        otherPane.setOrientation (VERTICAL);
        otherHead = head (c);
        otherPane.addView (otherHead, new LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        other = new FlingEditText (c);
        other.setBackground (null);
        other.setGravity (Gravity.TOP | Gravity.START);
        other.setPadding (editor.getPaddingLeft(), editor.getPaddingTop(), editor.getPaddingRight(), editor.getPaddingBottom());
        other.setInputType (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        other.setHorizontallyScrolling (false);
        other.setVerticalScrollBarEnabled (false);
        other.setSaveEnabled (false);
        other.setKeyListener (null);           // read-only
        other.setTextIsSelectable (true);
        other.setShowSoftInputOnFocus (false);
        FrameLayout frame = new FrameLayout (c);
        frame.addView (other, new FrameLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        otherThumb = new ScrollThumb (c, other);
        frame.addView (otherThumb, new FrameLayout.LayoutParams (dp (28), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));
        otherPane.addView (frame, new LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // the two pages scroll together
        editor.scrollListener = v -> sync (editor, other);
        other.scrollListener = v -> sync (other, editor);

        applyPalette (pal);
    }

    View otherPane() { return otherPane; }

    boolean active() { return active; }

    private ImageButton button (int icon, String description)
    {
        ImageButton b = new ImageButton (getContext());
        b.setImageResource (icon);
        b.setContentDescription (description);
        b.setScaleType (android.widget.ImageView.ScaleType.CENTER);
        return b;
    }

    /** The small name line over a page while comparing. */
    static TextView head (Context c)
    {
        TextView t = new TextView (c);
        t.setTextSize (12);
        t.setSingleLine (true);
        t.setEllipsize (TextUtils.TruncateAt.MIDDLE);
        t.setTypeface (Typeface.create ("sans-serif-medium", Typeface.NORMAL));
        float d = c.getResources().getDisplayMetrics().density;
        t.setPadding (Math.round (20 * d), Math.round (6 * d), Math.round (20 * d), Math.round (2 * d));
        return t;
    }

    // ---- look ---------------------------------------------------------------------------------------
    void applyPalette (Palette p)
    {
        pal = p;
        bar.setBackgroundColor (p.background);
        rule.setBackgroundColor (p.divider);
        for (ImageButton b : new ImageButton[] { layoutButton, swapButton, prevButton, nextButton, closeButton })
        {
            b.setColorFilter (p.icon);
            b.setBackground (MainActivity.ripple (getContext(), true));
        }
        info.setTextColor (p.hint);
        otherPane.setBackgroundColor (p.dark ? 0xFF16191C : 0xFFF3F1EC);   // a shade apart: the page that can't be changed
        other.setTextColor (p.text);
        other.setHighlightColor (p.selection);
        otherThumb.setColour (p.accent);
        updateHeads();
        if (active) { paint(); showInfo(); }
    }

    void setTextStyle (Typeface tf, float sp, float lineSpacing)
    {
        other.setTypeface (tf);
        other.setTextSize (TypedValue.COMPLEX_UNIT_SP, sp);
        other.setLineSpacing (0, lineSpacing);
    }

    void setSideBySide (boolean on)
    {
        sideBySide = on;
        // the button shows what a tap switches to
        layoutButton.setImageResource (on ? R.drawable.ic_stacked : R.drawable.ic_columns);
        layoutButton.setContentDescription (on ? "One above the other" : "Side by side");
    }

    private void updateHeads()
    {
        otherHead.setText ((swapped ? "+ " : "− ") + otherName + "  · read-only");
        otherHead.setTextColor (swapped ? pal.added : pal.removed);
        editorHead.setText ((swapped ? "− " : "+ ") + openName + "  · editable");
        editorHead.setTextColor (swapped ? pal.removed : pal.added);
    }

    // ---- starting and stopping ------------------------------------------------------------------------
    /** Compares the open text (new) with another file's text (old). */
    void start (String otherName, String otherText, String openName)
    {
        this.otherName = otherName;
        this.openName = openName;
        active = true;
        swapped = false;
        currentChange = -1;
        result = null;
        clearMarks();
        other.setText (otherText);
        other.scrollTo (0, 0);
        updateHeads();
        run();
    }

    void stop()
    {
        active = false;
        ++generation;
        handler.removeCallbacks (redo);
        clearMarks();
        result = null;
        other.setText ("");
    }

    /** The open text changed: compare again once the writing pauses. */
    void editorChanged()
    {
        if (! active) return;
        ++textVersion;
        handler.removeCallbacks (redo);
        handler.postDelayed (redo, REDO_DELAY_MS);
    }

    /** Whether a span in the open text is one of this view's marks. */
    boolean owns (Object span) { return editorMarks.contains (span); }

    private void run()
    {
        if (! active) return;
        handler.removeCallbacks (redo);
        final int gen = ++generation, version = textVersion;
        final String mine = editor.getText().toString(), theirs = other.getText().toString();
        final String a = swapped ? mine : theirs, b = swapped ? theirs : mine;
        if (result == null) info.setText ("Comparing…");
        // a thread of its own (with room for the alignment's recursion)
        Thread t = new Thread (null, () -> {
            Differ.Result r;
            try { r = Differ.compare (a, b, () -> gen != generation); }
            catch (OutOfMemoryError | StackOverflowError e) { r = null; }
            final Differ.Result res = r;
            handler.post (() -> {
                if (gen != generation || ! active) return;
                if (version != textVersion) return;       // written on meanwhile: a newer one is coming
                if (res == null) { info.setText ("Too large to compare"); return; }
                result = res;
                if (currentChange >= res.changes.size()) currentChange = res.changes.size() - 1;
                paint();
                showInfo();
                sync (editor, other);
            });
        }, "compare", 64L << 20);
        t.setPriority (Thread.NORM_PRIORITY - 1);
        t.start();
    }

    // ---- marks ----------------------------------------------------------------------------------------
    private void clearMarks()
    {
        Editable e = editor.getText();
        for (Object o : editorMarks) e.removeSpan (o);
        editorMarks.clear();
        Editable o = other.getText();
        for (Object m : otherMarks) o.removeSpan (m);
        otherMarks.clear();
        editorThumb.setMarks (new int[0], new int[0]);
        otherThumb.setMarks (new int[0], new int[0]);
    }

    private int colour (int kind)
    {
        switch (kind)
        {
            case Differ.REMOVED: return pal.removed;
            case Differ.ADDED:   return pal.added;
            default:             return pal.moved;
        }
    }

    private void paint()
    {
        clearMarks();
        if (result == null) return;
        Editable mine = editor.getText(), theirs = other.getText();
        List<Differ.Mark> mineMarks = swapped ? result.inA : result.inB, theirMarks = swapped ? result.inB : result.inA;
        int alpha = pal.dark ? 0x58 : 0x40;
        for (Differ.Mark m : mineMarks)
        {
            if (m.to > mine.length()) break;            // written on since: the next comparison catches up
            Object span = new BackgroundColorSpan (Palette.alpha (colour (m.kind), alpha));
            mine.setSpan (span, m.from, m.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            editorMarks.add (span);
        }
        for (Differ.Mark m : theirMarks)
        {
            if (m.to > theirs.length()) break;
            Object span = new BackgroundColorSpan (Palette.alpha (colour (m.kind), alpha));
            theirs.setSpan (span, m.from, m.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            otherMarks.add (span);
        }

        // every change along each scrollbar (also where text is only on the other side)
        int n = Math.min (result.changes.size(), MAX_SCROLL_MARKS);
        int[] mAt = new int[n], mCol = new int[n], oAt = new int[n], oCol = new int[n];
        for (int i = 0; i < n; ++i)
        {
            int[] c = result.changes.get (i);
            int mineFrom = swapped ? c[0] : c[2], mineTo = swapped ? c[1] : c[3];
            int theirFrom = swapped ? c[2] : c[0], theirTo = swapped ? c[3] : c[1];
            mAt[i] = mineFrom;
            oAt[i] = theirFrom;
            mCol[i] = sideColour (mineMarks, mineFrom, mineTo, ! swapped);
            oCol[i] = sideColour (theirMarks, theirFrom, theirTo, swapped);
        }
        editorThumb.setMarks (mAt, mCol);
        otherThumb.setMarks (oAt, oCol);
    }

    /** A change's colour on one side: what is marked there; nothing there: what the other side has. */
    private int sideColour (List<Differ.Mark> marks, int from, int to, boolean newSide)
    {
        if (to > from)
        {
            Differ.Mark m = markAt (marks, from);
            if (m != null) return colour (m.kind);
        }
        return newSide ? pal.removed : pal.added;
    }

    private static Differ.Mark markAt (List<Differ.Mark> marks, int offset)
    {
        int lo = 0, hi = marks.size() - 1;
        while (lo <= hi)
        {
            int mid = (lo + hi) >>> 1;
            Differ.Mark m = marks.get (mid);
            if (m.to <= offset) lo = mid + 1;
            else if (m.from > offset) hi = mid - 1;
            else return m;
        }
        return null;
    }

    private void showInfo()
    {
        if (result == null) return;
        if (result.identical)
        {
            info.setText (result.a.equals (result.b) ? "The texts are identical" : "Identical apart from spacing");
            prevButton.setEnabled (false);
            nextButton.setEnabled (false);
            return;
        }
        prevButton.setEnabled (true);
        nextButton.setEnabled (true);
        SpannableStringBuilder s = new SpannableStringBuilder();
        append (s, "+" + result.addedWords, pal.added);
        s.append ("  ");
        append (s, "−" + result.removedWords, pal.removed);
        if (result.moves > 0) { s.append ("  "); append (s, "⇄" + result.moves, pal.moved); }
        int n = result.changes.size();
        s.append (currentChange >= 0 ? "   " + (currentChange + 1) + " / " + n : "   " + n + (n == 1 ? " change" : " changes"));
        info.setText (s);
    }

    private static void append (SpannableStringBuilder s, String text, int colour)
    {
        int at = s.length();
        s.append (text);
        s.setSpan (new ForegroundColorSpan (colour), at, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    // ---- moving around --------------------------------------------------------------------------------
    private void step (int dir)
    {
        if (result == null || result.changes.isEmpty()) return;
        int n = result.changes.size();
        currentChange = currentChange < 0 ? (dir > 0 ? 0 : n - 1) : ((currentChange + dir) % n + n) % n;
        int[] c = result.changes.get (currentChange);
        int mine = Math.min (swapped ? c[0] : c[2], editor.length());
        int theirs = Math.min (swapped ? c[2] : c[0], other.length());
        // both pages show the change a third of the way down
        syncing = true;
        try
        {
            reveal (editor, mine);
            reveal (other, theirs);
        }
        finally { syncing = false; }
        showInfo();
    }

    private static void reveal (FlingEditText v, int offset)
    {
        v.stopFling();
        Layout layout = v.getLayout();
        if (layout == null) return;
        int top = layout.getLineTop (layout.getLineForOffset (offset)) + v.getTotalPaddingTop();
        v.scrollTo (0, Math.max (0, Math.min (v.maxScrollY(), top - v.getHeight() / 3)));
    }

    /** Scrolls one page so it shows the same place as the other (the top lines lined up). */
    private void sync (FlingEditText from, FlingEditText to)
    {
        if (syncing || ! active || result == null) return;
        Layout lf = from.getLayout(), lt = to.getLayout();
        if (lf == null || lt == null || from.getHeight() == 0) return;
        syncing = true;
        try
        {
            int y;
            int max = from.maxScrollY();
            if (from.getScrollY() <= 0) y = 0;
            else if (max > 0 && from.getScrollY() >= max - 1) y = to.maxScrollY();
            else
            {
                int fy = from.getScrollY() - from.getTotalPaddingTop();
                int line = lf.getLineForVertical (Math.max (0, fy));
                int lineTop = lf.getLineTop (line), lineH = Math.max (1, lf.getLineBottom (line) - lineTop);
                float frac = Math.max (0f, Math.min (1f, (fy - lineTop) / (float) lineH));
                int off = Math.min (lf.getLineStart (line), from == editor ? (swapped ? result.a : result.b).length() : from.length());
                boolean fromIsA = (from == editor) == swapped;
                int mapped = Math.max (0, Math.min (to.length(), fromIsA ? result.aToB (off) : result.bToA (off)));
                int tl = lt.getLineForOffset (mapped);
                int tTop = lt.getLineTop (tl), tH = lt.getLineBottom (tl) - tTop;
                y = tTop + Math.round (frac * tH) + to.getTotalPaddingTop();
            }
            to.stopFling();
            to.scrollTo (0, Math.max (0, Math.min (to.maxScrollY(), y)));
        }
        finally { syncing = false; }
    }

    private int dp (float v)
    {
        return Math.round (TypedValue.applyDimension (TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
