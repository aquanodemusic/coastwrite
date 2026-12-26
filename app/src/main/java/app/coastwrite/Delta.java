package app.coastwrite;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Layout;
import android.text.Spanned;
import android.text.TextPaint;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Delta mode ("d" in the top bar): the page itself shows everything done to
 * it since the file was opened, word by word - new words green, moved text
 * violet (the colours of "Compare with…"), and where words were taken out
 * (deleted, undone, written over - also words written since and taken out
 * again), a small note above the line with those words struck through, and a
 * mark pointing at the spot. Words taken out and put back exactly as they
 * were show nothing. DeltaTrack keeps the record; every change to the page
 * goes into it as it happens.
 *
 * Delta remembers, for every file by its place in storage, the text as it was
 * opened and the record (in the app's own storage, never in the file), so it
 * carries on across saving, other files and restarts; Close file ends it for
 * that file. Forgetting (holding "d" for 3 seconds) only ever deletes that
 * memory - never a file, never the text on the page.
 */
final class Delta
{
    static final String UNTITLED = "untitled";
    private static final long SHOW_DELAY_MS = 120, SAVE_DELAY_MS = 1500;
    private static final int MAX_SCROLL_MARKS = 1500;
    private static final int MAX_NOTE_SPANS = 1500;    // more notes than this: the ones nearest the cursor

    private final FlingEditText editor;
    private final ScrollThumb thumb;
    private final File dir;
    private final Handler handler = new Handler (Looper.getMainLooper());
    private Palette pal;

    // the document, how it was when opened, and the record of what happened to it since
    private String key;
    private String opened = "";
    private DeltaTrack track;
    private boolean unsaved;
    private final Runnable save = this::saveNow;

    // the change going on (between before and after it)
    private int changeAt = -1, changeFrom, changeTo;
    private String changeOld, changeRemoved;

    // showing
    private boolean shown, paused;
    private final Runnable show = this::repaint;
    private final Set<Object> spans = Collections.newSetFromMap (new IdentityHashMap<>());
    private boolean ownThumbMarks;
    private final int basePaddingBottom;

    // look of the notes
    private final float density;
    final float padX;
    private final float radius;
    private final Paint fill = new Paint (Paint.ANTI_ALIAS_FLAG), line = new Paint (Paint.ANTI_ALIAS_FLAG);
    private float wrapWidth;

    Delta (Context c, Palette pal, FlingEditText editor, ScrollThumb thumb)
    {
        this.pal = pal;
        this.editor = editor;
        this.thumb = thumb;
        dir = new File (c.getFilesDir(), "delta");
        density = c.getResources().getDisplayMetrics().density;
        padX = 2 * density;
        radius = 3 * density;
        line.setStyle (Paint.Style.STROKE);
        line.setStrokeWidth (Math.max (1f, 1.1f * density));
        basePaddingBottom = editor.getPaddingBottom();
        editor.underlay = this::drawUnder;
        editor.overlay = this::draw;
        editor.sizeListener = (w, h) -> {
            float ww = w - editor.getTotalPaddingLeft() - editor.getTotalPaddingRight();
            if (Math.abs (ww - wrapWidth) >= 1) { wrapWidth = ww; editor.post (this::relayoutNotes); }
        };
        applyPalette (pal);
    }

    // ---- memory: how each file was when it was opened, and its record --------------------------------
    private String nameOf (String k)
    {
        try
        {
            byte[] h = MessageDigest.getInstance ("SHA-256").digest (k.getBytes (StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder();
            for (byte b : h) s.append (String.format ("%02x", b & 0xFF));
            return s.toString();
        }
        catch (NoSuchAlgorithmException e)
        {
            return Integer.toHexString (k.hashCode());
        }
    }

    private File openedOf (String k) { return new File (dir, nameOf (k) + ".txt"); }

    private File recordOf (String k) { return new File (dir, nameOf (k) + ".rec"); }

    private static String read (File f)
    {
        if (! f.isFile()) return null;
        try (InputStream in = new FileInputStream (f))
        {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read (buf)) > 0; ) out.write (buf, 0, n);
            return new String (out.toByteArray(), StandardCharsets.UTF_8);
        }
        catch (IOException | OutOfMemoryError e)
        {
            return null;
        }
    }

    private void write (File f, String text)
    {
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File tmp = new File (dir, f.getName() + ".new");
        try (FileOutputStream out = new FileOutputStream (tmp))
        {
            out.write (text.getBytes (StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        catch (IOException | OutOfMemoryError e)
        {
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        if (! tmp.renameTo (f)) { f.delete(); tmp.renameTo (f); }
    }

    private static void delete (File f)
    {
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** Whether Delta remembers this document. */
    boolean remembers (String k) { return openedOf (k).isFile(); }

    /** Whether a document is being followed. */
    boolean tracking() { return key != null; }

    /** Writes the record down (when the writing pauses, and when the app goes to the background). */
    void saveNow()
    {
        handler.removeCallbacks (save);
        if (! unsaved || key == null || track == null) return;
        try { write (recordOf (key), track.save()); }
        catch (OutOfMemoryError ignored) {}
        unsaved = false;
    }

    /** A document is on the page: Delta carries on with its record, or starts from the page. */
    void open (String k, String text) { open (k, text, text); }

    /**
     * A document is on the page (text): Delta carries on with its record; if it never saw this
     * document, it starts from ifNew (the file as saved, under a restored draft).
     */
    void open (String k, String ifNew, String text)
    {
        saveNow();
        key = k;
        String remembered = read (openedOf (k));
        if (remembered == null)
        {
            startOver (k, ifNew);
            if (! ifNew.equals (text)) { rebuild (text); saveNow(); }
            return;
        }
        opened = remembered;
        track = null;
        String rec = read (recordOf (k));
        if (rec != null)
        {
            DeltaTrack t = DeltaTrack.load (opened, rec);
            if (t != null && t.aliveText().equals (text)) track = t;
        }
        unsaved = false;
        if (track == null) rebuild (text);
        repaintSoon (0);
    }

    /**
     * The record doesn't fit the page (changed elsewhere, or never kept): made anew from a
     * comparison of the opened text with the page, or - if even that fails - started over.
     */
    private void rebuild (String text)
    {
        if (opened.equals (text)) { track = new DeltaTrack (opened); unsaved = true; return; }
        final String o = opened;
        final DeltaTrack[] made = new DeltaTrack[1];
        Thread t = new Thread (null, () -> {
            try { made[0] = DeltaTrack.between (o, text); }
            catch (RuntimeException | OutOfMemoryError | StackOverflowError ignored) {}
        }, "delta", 64L << 20);
        t.start();
        try { t.join(); }
        catch (InterruptedException ignored) {}
        if (made[0] != null) { track = made[0]; unsaved = true; }
        else startOver (key, text);
    }

    /** A fresh start for this document: from text (a new page, or a file Delta forgot). */
    void startOver (String k, String text)
    {
        key = k;
        opened = text;
        track = new DeltaTrack (text);
        write (openedOf (k), text);
        delete (recordOf (k));
        unsaved = false;
        repaintSoon (0);
    }

    /** Close file: Delta ends for that document (its memory goes, the file stays as it is). */
    void close()
    {
        handler.removeCallbacks (save);
        if (key != null) { delete (openedOf (key)); delete (recordOf (key)); }
        key = null;
        opened = "";
        track = null;
        unsaved = false;
        clearMarks();
    }

    /** Save as…: the document now lives somewhere else; Delta goes with it. */
    void movedTo (String k)
    {
        if (k.equals (key) || track == null) return;
        String was = key;
        key = k;
        write (openedOf (k), opened);
        write (recordOf (k), track.save());
        unsaved = false;
        if (UNTITLED.equals (was)) { delete (openedOf (was)); delete (recordOf (was)); }
    }

    /** Forgets everything Delta remembers (only its own memory); the page as it is now is the new start. */
    void forgetAll()
    {
        handler.removeCallbacks (save);
        File[] all = dir.listFiles();
        if (all != null) for (File f : all) delete (f);
        if (key != null) startOver (key, editor.getText().toString());
        else clearMarks();
    }

    // ---- following the writing -------------------------------------------------------------------
    /** A change is about to happen to the page: count chars from pos are replaced. */
    void beforeChange (CharSequence page, int pos, int count)
    {
        changeAt = -1;
        if (track == null) return;
        changeFrom = DeltaTrack.regionStart (page, pos);
        changeTo = DeltaTrack.regionEnd (page, pos + count);
        changeOld = page.subSequence (changeFrom, changeTo).toString();
        changeRemoved = page.subSequence (pos, pos + count).toString();
        changeAt = pos;
    }

    /** The change happened: before chars from pos became count new ones. */
    void afterChange (CharSequence page, int pos, int before, int count)
    {
        if (track == null) return;
        boolean ok = changeAt == pos && changeRemoved.length() == before;
        changeAt = -1;
        if (ok)
        {
            try
            {
                String inserted = page.subSequence (pos, pos + count).toString();
                String now = page.subSequence (changeFrom, changeTo - before + count).toString();
                track.edit (changeFrom, changeOld, now, pos, changeRemoved, inserted);
                ok = track.aliveLength() == page.length();
            }
            catch (RuntimeException | StackOverflowError e)
            {
                ok = false;
            }
        }
        if (! ok) rebuild (page.toString());      // never out of step with the page
        unsaved = true;
        handler.removeCallbacks (save);
        handler.postDelayed (save, SAVE_DELAY_MS);
        repaintSoon (SHOW_DELAY_MS);
    }

    // ---- showing -------------------------------------------------------------------------------------
    boolean shown() { return shown; }

    void setShown (boolean on)
    {
        shown = on;
        if (active()) repaint();
        else { handler.removeCallbacks (show); clearMarks(); }
    }

    /** While comparing with another file, that has the page; Delta waits. */
    void setPaused (boolean p)
    {
        if (paused == p) return;
        paused = p;
        if (p) { handler.removeCallbacks (show); clearMarks(); }
        else if (active()) repaint();
    }

    private boolean active() { return shown && ! paused && key != null && track != null; }

    private void repaintSoon (long ms)
    {
        handler.removeCallbacks (show);
        if (active()) handler.postDelayed (show, ms);
    }

    /** Whether a span on the page is one of Delta's marks. */
    boolean owns (Object span) { return spans.contains (span); }

    void applyPalette (Palette p)
    {
        pal = p;
        editor.invalidate();
    }

    void setTextStyle (Typeface tf, float px)
    {
        relayoutNotes();
    }

    /** The notes' size or the page's width changed: they are put in place anew. */
    private void relayoutNotes()
    {
        if (! active()) return;
        clearSpans();
        repaint();
    }

    private void repaint()
    {
        handler.removeCallbacks (show);
        if (active()) paint (track.view());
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

    /** The page is about to get a whole new text (loading, closing): the marks go with the old one. */
    void beforeNewText()
    {
        handler.removeCallbacks (show);
        changeAt = -1;
        clearMarks();
    }

    private void clearMarks()
    {
        clearSpans();
        setEndBand (0);
    }

    private void clearSpans()
    {
        Editable t = editor.getText();
        for (Object o : spans) t.removeSpan (o);
        spans.clear();
        floating.clear();
        if (ownThumbMarks) { thumb.setMarks (new int[0], new int[0]); ownThumbMarks = false; }
        editor.invalidate();
    }

    /**
     * Puts the marks and the removed words on the page. Only what differs from what is there
     * already changes (each removed-words span that comes or goes lays its line out again, so
     * a long session doesn't slow the writing down).
     */
    private void paint (DeltaNotes d)
    {
        Editable t = editor.getText();
        int len = t.length();

        // what is on the page already
        java.util.HashMap<String, Object> there = new java.util.HashMap<>();
        for (Object o : spans)
        {
            int a = t.getSpanStart (o), b = t.getSpanEnd (o);
            if (a < 0) continue;
            if (o instanceof MarkSpan) there.put ("m" + ((MarkSpan) o).kind + ":" + a + ":" + b, o);
            else if (o instanceof RemovedSpan) there.put ("r" + a + ":" + b + ":" + ((RemovedSpan) o).key, o);
        }
        Set<Object> keep = Collections.newSetFromMap (new IdentityHashMap<>());

        for (Differ.Mark m : d.marks)
        {
            if (m.to > len) break;
            Object s = there.remove ("m" + m.kind + ":" + m.from + ":" + m.to);
            if (s == null)
            {
                s = new MarkSpan (m.kind);
                t.setSpan (s, m.from, m.to, m.kind == Differ.ADDED ? Spanned.SPAN_INCLUSIVE_INCLUSIVE : Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                spans.add (s);
            }
            keep.add (s);
        }

        // removed words, in place: drawn in the line where they were. A space at a line's end isn't
        // drawn, so removed words that would sit on one go in front of the next word (the next line's
        // start) instead; placing them changes the lines, so this is done until it settles
        Layout lay = editor.getLayout();
        Set<Integer> pushed = new java.util.HashSet<>();
        for (Object o : spans)
            if (o instanceof RemovedSpan && ((RemovedSpan) o).wholeWord)
            {
                int a = t.getSpanStart (o);
                if (a >= 0 && midLine (t, a)) pushed.add (a);
            }
        if (lay != null)
            for (DeltaNotes.Note n : d.notes)
                if (midLine (t, n.at) && lay.getLineStart (lay.getLineForOffset (n.at)) == n.at) pushed.add (n.at);
        Set<Object> placed = null;
        for (int round = 0; round < 4; ++round)
        {
            placed = placeRemoved (d, t, pushed, there);
            lay = editor.getLayout();
            if (lay == null) break;
            Set<Integer> want = new java.util.HashSet<> (pushed);       // once moved, they stay (no back and forth)
            for (Object o : placed)
            {
                RemovedSpan r = (RemovedSpan) o;
                int a = t.getSpanStart (r);
                if (a < 0 || ! r.bySpace) continue;
                int ln = lay.getLineForOffset (a);
                if (a + 1 >= lay.getLineEnd (ln) && ln + 1 < lay.getLineCount()) want.add (a + 1);
            }
            if (want.equals (pushed)) break;
            pushed = want;
        }
        keep.addAll (placed);
        for (java.util.Iterator<Object> i = spans.iterator(); i.hasNext(); )
        {
            Object o = i.next();
            if (! keep.contains (o)) { t.removeSpan (o); i.remove(); }
        }
        setEndBand (floating.isEmpty() ? 0 : editor.getLineHeight());

        int n = Math.min (d.changes.size(), MAX_SCROLL_MARKS);
        int[] marks = new int[n], col = new int[n];
        for (int i = 0; i < n; ++i)
        {
            marks[i] = Math.min (d.changes.get (i)[0], len);
            col[i] = colour (d.changes.get (i)[1]);
        }
        if (n > 0 || ownThumbMarks) thumb.setMarks (marks, col);
        ownThumbMarks = n > 0;
        editor.invalidate();
    }

    static final int BY_LETTER = 0, BY_WORD = 1, BY_SPACE = 2, BY_NEXT_WORD = 3;

    /** Whether removed words at offset at are inside a line (after a space, not at a line's start). */
    private static boolean midLine (CharSequence t, int at)
    {
        if (at <= 0 || at >= t.length()) return false;
        char before = t.charAt (at - 1);
        return before != '\n' && Character.isWhitespace (before);
    }

    /**
     * What removed words at offset at are drawn with, {start, end, how}, so the line still breaks
     * only where it would: inside a line, the space before the next word (they follow it) - or,
     * if that space ends a line (pushed), the whole next word (in front of it); at a line's start, the
     * next word's first letter (they go in front of it); at the very end, the last word (they
     * follow it). Null: the page ends with an empty line (or has no words at all).
     */
    private static int[] hostFor (CharSequence t, int at, boolean pushed)
    {
        int len = t.length();
        if (at < len)
        {
            if (midLine (t, at))
            {
                if (! pushed) return new int[] { at - 1, at, BY_SPACE };
                // in front of the whole next word: the two wrap together
                int e = at;
                while (e < len && ! Character.isWhitespace (t.charAt (e))) ++e;
                return new int[] { at, e, BY_NEXT_WORD };
            }
            int q = at;
            while (q < len && Character.isWhitespace (t.charAt (q))) ++q;
            if (q < len) return new int[] { q, q + (Character.isHighSurrogate (t.charAt (q)) && q + 1 < len ? 2 : 1), BY_LETTER };
        }
        int k = len - 1;
        while (k >= 0 && t.charAt (k) != '\n' && Character.isWhitespace (t.charAt (k))) --k;
        if (k < 0 || t.charAt (k) == '\n') return null;
        int s = k;
        while (s > 0 && ! Character.isWhitespace (t.charAt (s - 1))) --s;
        return new int[] { s, k + 1, BY_WORD };
    }

    /** Puts the removed words on the page (reusing what is there); returns their spans. */
    private Set<Object> placeRemoved (DeltaNotes d, Editable t, Set<Integer> pushed, java.util.HashMap<String, Object> there)
    {
        java.util.TreeMap<Integer, ArrayList<Object[]>> at = new java.util.TreeMap<>();   // start -> {kind, text, after, end, bySpace}
        floating.clear();
        for (DeltaNotes.Note n : d.notes)
        {
            int[] h = hostFor (t, n.at, pushed.contains (n.at));
            if (h == null) { floating.add (new Object[] { n.kind, inline (n.shown) }); continue; }
            boolean after = h[2] == BY_WORD || h[2] == BY_SPACE;
            at.computeIfAbsent (h[0], x -> new ArrayList<>()).add (new Object[] { n.kind, inline (n.shown), after, h[1], h[2] == BY_SPACE, h[2] == BY_NEXT_WORD });
        }
        List<Integer> hosts = new ArrayList<> (at.keySet());
        if (hosts.size() > MAX_NOTE_SPANS)
        {
            // very many: the ones nearest the cursor
            int cursor = editor.getSelectionStart(), mid = 0;
            while (mid < hosts.size() && hosts.get (mid) < cursor) ++mid;
            int from = Math.max (0, Math.min (mid - MAX_NOTE_SPANS / 2, hosts.size() - MAX_NOTE_SPANS));
            hosts = hosts.subList (from, from + MAX_NOTE_SPANS);
        }
        Set<Object> placed = Collections.newSetFromMap (new IdentityHashMap<>());
        for (int h : hosts)
        {
            ArrayList<Object[]> parts = at.get (h);
            parts.sort ((x, y) -> Boolean.compare ((Boolean) x[2], (Boolean) y[2]));    // before the letter first
            RemovedSpan r = new RemovedSpan (this, parts);
            int end = h;
            for (Object[] p : parts) end = Math.max (end, (Integer) p[3]);
            String k = "r" + h + ":" + end + ":" + r.key;
            Object s = there.remove (k);
            if (s == null)
            {
                // one placed in an earlier round of this showing
                for (Object o : spans)
                    if (o instanceof RemovedSpan && ! placed.contains (o) && t.getSpanStart (o) == h && t.getSpanEnd (o) == end && ((RemovedSpan) o).key.equals (r.key)) { s = o; break; }
            }
            if (s == null)
            {
                t.setSpan (r, h, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                spans.add (r);
                s = r;
            }
            placed.add (s);
        }
        // the ones not placed this round go
        for (java.util.Iterator<Object> i = spans.iterator(); i.hasNext(); )
        {
            Object o = i.next();
            if (o instanceof RemovedSpan && ! placed.contains (o)) { t.removeSpan (o); i.remove(); there.values().remove (o); }
        }
        return placed;
    }

    /** Removed text on one line: its line breaks as ¶. */
    private static String inline (String shown) { return shown.replaceAll ("\\s*\n\\s*", " ¶ "); }

    // ---- the look -----------------------------------------------------------------------------------
    float wrapWidth()
    {
        Layout l = editor.getLayout();
        if (l != null && l.getWidth() > 0) return l.getWidth();
        if (wrapWidth > 0) return wrapWidth;
        int w = editor.getWidth() - editor.getTotalPaddingLeft() - editor.getTotalPaddingRight();
        return w > 0 ? w : 4096;      // not laid out yet: placed again once it is
    }

    /** Removed words on an empty page: they get a line of room under it. */
    private void setEndBand (int band)
    {
        int want = basePaddingBottom + band;
        if (editor.getPaddingBottom() != want)
            editor.setPadding (editor.getPaddingLeft(), editor.getPaddingTop(), editor.getPaddingRight(), want);
    }

    /** One stretch of removed words (or where something moved away from), drawn at x on baseline y; returns where it ends. */
    float drawPart (Canvas c, int kind, String text, float width, float x, float y, Paint paint)
    {
        partPaint.set (paint);
        Paint.FontMetrics fm = partPaint.getFontMetrics();
        fill.setColor (Palette.alpha (colour (kind), pal.dark ? 0x58 : 0x40));
        c.drawRoundRect (x, y + fm.ascent, x + width + 2 * padX, y + fm.descent, radius, radius, fill);
        partPaint.setColor (Palette.alpha (pal.text, pal.dark ? 0xC0 : 0xB8));
        c.drawText (text, x + padX, y, partPaint);
        if (kind == Differ.REMOVED)
        {
            line.setColor (Palette.alpha (pal.removed, 0xE0));
            line.setStrokeWidth (Math.max (density, partPaint.getTextSize() * 0.06f));
            float sy = y - partPaint.getTextSize() * 0.3f;
            c.drawLine (x + padX, sy, x + padX + width, sy, line);
        }
        return x + width + 2 * padX;
    }

    private final TextPaint partPaint = new TextPaint (Paint.ANTI_ALIAS_FLAG);
    private final ArrayList<Object[]> floating = new ArrayList<>();    // removed words with no word left to sit by

    // ---- drawing --------------------------------------------------------------------------------------
    /** New and moved text: tinted under the words (as in Compare with…), hugging the letters. */
    private void drawUnder (Canvas c)
    {
        if (spans.isEmpty()) return;
        Layout l = editor.getLayout();
        if (l == null) return;
        Editable t = editor.getText();
        int y0 = editor.getScrollY() - editor.getTotalPaddingTop(), y1 = y0 + editor.getHeight();
        int first = l.getLineForVertical (Math.max (0, y0)), last = l.getLineForVertical (Math.max (0, y1));
        int from = l.getLineStart (first), to = l.getLineEnd (last);
        MarkSpan[] marks = t.getSpans (from, to, MarkSpan.class);
        if (marks.length == 0) return;
        // removed words drawn by a letter: the tint leaves them out
        java.util.HashMap<Integer, RemovedSpan> startsAt = new java.util.HashMap<>(), endsAt = new java.util.HashMap<>();
        for (RemovedSpan r : t.getSpans (from, to, RemovedSpan.class))
        {
            if (! spans.contains (r)) continue;
            startsAt.put (t.getSpanStart (r), r);
            endsAt.put (t.getSpanEnd (r), r);
        }
        Paint.FontMetrics fm = editor.getPaint().getFontMetrics();
        c.save();
        c.translate (editor.getTotalPaddingLeft(), editor.getTotalPaddingTop());
        int alpha = pal.dark ? 0x58 : 0x40;
        for (MarkSpan m : marks)
        {
            if (! spans.contains (m)) continue;
            int s = t.getSpanStart (m), e = t.getSpanEnd (m);
            if (s < 0 || e <= s) continue;
            fill.setColor (Palette.alpha (colour (m.kind), alpha));
            int l0 = Math.max (first, l.getLineForOffset (s)), l1 = Math.min (last, l.getLineForOffset (e));
            for (int ln = l0; ln <= l1; ++ln)
            {
                int ls = l.getLineStart (ln), le = l.getLineEnd (ln);
                int a = Math.max (s, ls), b = Math.min (e, le);
                while (b > a && Character.isWhitespace (t.charAt (b - 1)) && (t.charAt (b - 1) == '\n' || b == le)) --b;
                if (b <= a) continue;
                float x0 = l.getPrimaryHorizontal (a);
                float x1 = l.getPrimaryHorizontal (b);
                if (b == le && ln < l.getLineCount() - 1 && x1 <= x0) x1 = l.getLineRight (ln);
                RemovedSpan r = startsAt.get (a);
                if (r != null) x0 += r.before;
                r = endsAt.get (b);
                if (r != null) x1 -= r.after;
                if (x1 <= x0) continue;
                float base = l.getLineBaseline (ln);
                c.drawRoundRect (x0, base + fm.ascent, x1, base + fm.descent, radius, radius, fill);
            }
        }
        c.restore();
    }

    /** Removed words on a page with no words left: under its (empty) last line. */
    private void draw (Canvas c)
    {
        if (floating.isEmpty()) return;
        Layout l = editor.getLayout();
        if (l == null) return;
        c.save();
        c.translate (editor.getTotalPaddingLeft(), editor.getTotalPaddingTop());
        int last = l.getLineCount() - 1;
        float y = l.getLineBaseline (last) + (editor.length() == 0 ? editor.getLineHeight() : 0);   // under the hint on an empty page
        float x = 0, space = editor.getPaint().measureText (" ");
        for (Object[] f : floating)
        {
            String text = (String) f[1];
            float w = editor.getPaint().measureText (text);
            float room = wrapWidth() - x - 2 * padX;
            if (w > room)
            {
                text = android.text.TextUtils.ellipsize (text, editor.getPaint(), Math.max (room, space * 3), android.text.TextUtils.TruncateAt.MIDDLE).toString();
                w = editor.getPaint().measureText (text);
            }
            x = drawPart (c, (Integer) f[0], text, w, x, y, editor.getPaint()) + space;
        }
        c.restore();
    }

    // ---- marks in the page -------------------------------------------------------------------------
    /** New (ADDED) or moved-here (MOVED_HERE) text; only marks the place, Delta tints it. */
    static final class MarkSpan
    {
        final int kind;
        MarkSpan (int kind) { this.kind = kind; }
    }

    // ---- removed words in the page -----------------------------------------------------------------
    /**
     * Sits on one letter - the first of the word after the removed words, or (at the very end)
     * the last one - and draws the removed words right there in the line, red and struck
     * through (where something moved away from: violet, ⇄ and its first words), then the
     * letter. The line makes room for them like for any word; a stretch too long for a line
     * is shortened in its middle. Only drawn: the text itself never holds them.
     */
    static final class RemovedSpan extends android.text.style.ReplacementSpan
    {
        final Delta owner;
        final int[] kinds;
        final String[] texts;
        final int afterFrom;          // parts [0, afterFrom) go before the letter, the rest after it
        final boolean bySpace;        // sits on a space: the parts follow it
        final boolean wholeWord;      // sits on the whole next word (its space would end a line)
        final String key;
        float before, after;          // how wide they are, before and after the letter
        private String[] shown;
        private float[] widths;
        private float laidSize = -1, laidLimit = -1;
        private Typeface laidFace;
        private final TextPaint tp = new TextPaint (Paint.ANTI_ALIAS_FLAG);

        RemovedSpan (Delta owner, List<Object[]> parts)
        {
            this.owner = owner;
            int n = parts.size(), af = n;
            boolean sp = false, ww = false;
            kinds = new int[n];
            texts = new String[n];
            StringBuilder k = new StringBuilder();
            for (int i = 0; i < n; ++i)
            {
                Object[] p = parts.get (i);
                kinds[i] = (Integer) p[0];
                texts[i] = (String) p[1];
                if ((Boolean) p[2] && af == n) af = i;
                sp |= (Boolean) p[4];
                ww |= (Boolean) p[5];
                k.append ((Boolean) p[2] ? '>' : '<').append (kinds[i]).append (texts[i]).append ('\u0000');
            }
            afterFrom = af;
            bySpace = sp;
            wholeWord = ww;
            key = (sp ? "s" : "") + (ww ? "w" : "") + k;
        }

        private void measure (Paint paint, CharSequence text, int start, int end)
        {
            // what has to fit on one line with them: the space, or the whole word they sit by
            float host = paint.measureText (text, start, end);
            if (afterFrom > 0)
            {
                int we = end;
                while (we < text.length() && ! Character.isWhitespace (text.charAt (we))) ++we;
                host = paint.measureText (text, start, we);
            }
            float limit = owner.wrapWidth() - host;
            if (laidSize == paint.getTextSize() && laidFace == paint.getTypeface() && laidLimit == limit) return;
            tp.set (paint);
            int n = texts.length;
            float space = tp.measureText (" "), pad = owner.padX;
            float[] w = new float[n];
            float total = 0;
            for (int i = 0; i < n; ++i) total += w[i] = tp.measureText (texts[i]);
            float avail = Math.max (space * 4, limit * 0.97f - n * (space + 2 * pad));
            shown = texts.clone();
            if (total > avail)
                for (int i = 0; i < n; ++i)
                {
                    float share = Math.max (space * 3, avail * w[i] / total);
                    if (w[i] <= share) continue;
                    String e = android.text.TextUtils.ellipsize (texts[i], tp, share, android.text.TextUtils.TruncateAt.MIDDLE).toString();
                    shown[i] = e.isEmpty() ? "…" : e;
                    w[i] = tp.measureText (shown[i]);
                }
            before = after = 0;
            for (int i = 0; i < n; ++i)
            {
                float unit = w[i] + 2 * pad + space;
                if (i < afterFrom) before += unit; else after += unit;
            }
            widths = w;
            laidSize = paint.getTextSize();
            laidFace = paint.getTypeface();
            laidLimit = limit;
        }

        @Override
        public int getSize (Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm)
        {
            float host = paint.measureText (text, start, end);
            measure (paint, text, start, end);
            if (fm != null) paint.getFontMetricsInt (fm);       // the line keeps its height
            return (int) Math.ceil (before + host + after);
        }

        @Override
        public void draw (Canvas c, CharSequence text, int start, int end, float x, int top, int y, int bottom, Paint paint)
        {
            float host = paint.measureText (text, start, end);
            measure (paint, text, start, end);
            float space = paint.measureText (" ");
            float cx = x;
            for (int i = 0; i < afterFrom; ++i) cx = owner.drawPart (c, kinds[i], shown[i], widths[i], cx, y, paint) + space;
            if (bySpace)
            {
                if (x > 0.5f) cx += host;                       // a space at a line's start isn't shown
                for (int i = afterFrom; i < texts.length; ++i) cx = owner.drawPart (c, kinds[i], shown[i], widths[i], cx, y, paint) + space;
                return;
            }
            c.drawText (text, start, end, cx, y, paint);
            cx += host;
            for (int i = afterFrom; i < texts.length; ++i) cx = owner.drawPart (c, kinds[i], shown[i], widths[i], cx + space, y, paint);
        }
    }
}
