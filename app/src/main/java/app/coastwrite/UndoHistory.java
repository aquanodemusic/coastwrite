package app.coastwrite;

import java.util.ArrayList;

/**
 * Undo and redo for the page, word by word. A word is whatever stands between
 * spaces (or line breaks); every step is one word and the spacing around it:
 * typing on joins the step until a new word begins, backspacing joins it until
 * it reaches into the word before, and the keyboard reworking the word being
 * typed stays in its step. Writing somewhere else, switching between writing
 * and deleting, or one change of several words at once (a paste, a selection
 * deleted, Replace all) is a step of its own.
 *
 * Pure Java (no Android), so it can be tested on its own; the activity
 * applies the steps to the page.
 */
final class UndoHistory
{
    private static final int MAX_STEPS = 5000;
    private static final long MAX_CHARS = 8_000_000;   // kept text in all steps together

    /** One step: at, before became after. */
    static final class Step
    {
        int at;
        String before, after;
        boolean closed;      // nothing more joins it
        Step (int at, String before, String after) { this.at = at; this.before = before; this.after = after; }
        long size() { return before.length() + after.length(); }
    }

    /** Applies a step to the page: replaces [from, to) with text. */
    interface Target { void replace (int from, int to, String text); }

    private final ArrayList<Step> steps = new ArrayList<>();
    private int done;                 // steps [0, done) are done, [done, size) can be redone
    private int savedAt = 0;          // done at the last save (-1: no longer reachable)
    private long chars;
    private boolean applying;

    boolean canUndo() { return done > 0; }
    boolean canRedo() { return done < steps.size(); }
    boolean applying() { return applying; }

    /** A fresh page (loaded, closed): nothing to undo; this is the saved state. */
    void clear()
    {
        steps.clear();
        done = 0;
        chars = 0;
        savedAt = 0;
    }

    /** The text is as saved now (nothing after this joins what came before). */
    void markSaved()
    {
        if (done > 0) steps.get (done - 1).closed = true;
        savedAt = done;
    }

    /** The text differs from anything saved (a restored draft). */
    void markUnsaved() { savedAt = -1; }

    /** Whether the text is back where it was at the last save. */
    boolean atSavedState() { return savedAt == done; }

    /** One word with spacing before and/or after it (or just spacing). */
    static boolean oneWord (String s)
    {
        int i = 0, n = s.length();
        while (i < n && Character.isWhitespace (s.charAt (i))) ++i;
        while (i < n && ! Character.isWhitespace (s.charAt (i))) ++i;
        while (i < n && Character.isWhitespace (s.charAt (i))) ++i;
        return i == n;
    }

    /** Records a change the page went through: at, before became after. */
    void record (int at, String before, String after)
    {
        if (applying) return;
        // only what really changed: keyboards rewrite a whole word to add one letter
        int bl = before.length(), al = after.length(), p = 0, q = 0;
        while (p < bl && p < al && before.charAt (p) == after.charAt (p)) ++p;
        while (q < bl - p && q < al - p && before.charAt (bl - 1 - q) == after.charAt (al - 1 - q)) ++q;
        if (p == bl && p == al) return;
        before = before.substring (p, bl - q);
        after = after.substring (p, al - q);
        at += p;

        // a new change drops what could have been redone
        if (done < steps.size())
        {
            for (int i = steps.size() - 1; i >= done; --i) chars -= steps.remove (i).size();
            if (savedAt > done) savedAt = -1;
        }
        Step last = done > 0 && done != savedAt ? steps.get (done - 1) : null;
        if (last != null && ! last.closed && join (last, at, before, after))
        {
            if (last.before.equals (last.after))                    // written and taken back again: no step at all
            {
                steps.remove (--done);
                chars -= last.size();
            }
        }
        else
        {
            if (last != null) last.closed = true;
            Step s = new Step (at, before, after);
            steps.add (s);
            chars += s.size();
            ++done;
        }
        trim();
    }

    /** Joins a change into the step before it, if it carries on the same word. */
    private boolean join (Step s, int at, String before, String after)
    {
        long old = s.size();
        boolean deleting = after.isEmpty();
        int end = s.at + s.after.length();
        if (! s.after.isEmpty())
        {
            // a step that wrote something: writing on at its end, or the keyboard reworking / backspacing what it wrote
            if (at < s.at || at + before.length() > end) return false;
            if (deleting && at + before.length() < end) return false;       // deleting from its middle: something else
            int from = at - s.at;
            String joined = s.after.substring (0, from) + after + s.after.substring (from + before.length());
            if (! oneWord (joined)) return false;                            // a new word begins
            s.after = joined;
            chars += s.size() - old;
            return true;
        }
        // a step that deleted: backspacing on, or deleting forward, within one word
        if (! deleting) return false;
        if (at + before.length() == s.at)
        {
            String joined = before + s.before;
            if (! oneWord (joined)) return false;
            s.at = at;
            s.before = joined;
        }
        else if (at == s.at)
        {
            String joined = s.before + before;
            if (! oneWord (joined)) return false;
            s.before = joined;
        }
        else return false;
        chars += s.size() - old;
        return true;
    }

    private void trim()
    {
        while (steps.size() > 1 && (steps.size() > MAX_STEPS || chars > MAX_CHARS) && done > 1)
        {
            chars -= steps.remove (0).size();
            --done;
            savedAt = savedAt > 0 ? savedAt - 1 : -1;
        }
    }

    /** Takes back the last step; returns where the cursor goes (-1: nothing to undo). */
    int undo (Target t)
    {
        if (! canUndo()) return -1;
        Step s = steps.get (--done);
        s.closed = true;
        applying = true;
        try { t.replace (s.at, s.at + s.after.length(), s.before); }
        finally { applying = false; }
        return s.at + s.before.length();
    }

    /** Does the step that was taken back again; returns where the cursor goes (-1: nothing to redo). */
    int redo (Target t)
    {
        if (! canRedo()) return -1;
        Step s = steps.get (done++);
        s.closed = true;
        applying = true;
        try { t.replace (s.at, s.at + s.before.length(), s.after); }
        finally { applying = false; }
        return s.at + s.after.length();
    }
}
