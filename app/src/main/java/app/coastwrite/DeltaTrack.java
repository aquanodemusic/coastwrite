package app.coastwrite;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Delta mode's record of everything done to the text since it was opened, word by word.
 *
 * A word is whatever stands between spaces (or line breaks), kept together with the spacing
 * after it. The record holds every word the page has had: each one either on the page now or
 * taken out, and either there from the start or written since. Every change to the page is
 * applied to it:
 *
 *  - a word that was there from the start and gets changed or taken out stays in the record
 *    as taken out (red), and its new version is written (green);
 *  - a word written since and then taken out - deleted, undone, rewritten - stays as taken
 *    out too (red), except while it is still being written over the same spot: then the
 *    first version taken out is what is remembered, not every step in between;
 *  - a word written right where the very same word was taken out brings that one back, as
 *    it was (from the start, or written since): text taken out and put back exactly is as if
 *    nothing had happened;
 *  - new words go in after whatever was taken out at that spot.
 *
 * Text taken out in one place that is on the page again somewhere else (a cut and a paste)
 * shows as moved (violet). Stretches nobody touched stay one piece of the opened text, so a
 * long file costs little. Pure Java (no Android), so it can be tested on its own.
 */
final class DeltaTrack
{
    static final int MOVE_MIN_WORDS = 2, MOVE_MIN_CHARS = 10, MOVE_MAX_CANDIDATES = 8;
    private static final int ALIGN_ABOVE = 2;
    private static final int LOOK_BACK = 64;         // how far back a word typed again looks for itself        // more changed words than this on both sides: line them up properly

    /** A piece of the record: one word with its spacing, or (untouched since opening) a run of them. */
    static final class Seg
    {
        boolean alive;       // on the page now (else: taken out)
        boolean typed;       // written since the file was opened (else: there from the start)
        String text;         // its text; null: the opened text's [from, to)
        int from, to;        // where it is in the opened text (words there from the start)

        Seg (boolean alive, boolean typed, String text, int from, int to)
        {
            this.alive = alive; this.typed = typed; this.text = text; this.from = from; this.to = to;
        }
    }

    final String original;
    final ArrayList<Seg> segs = new ArrayList<>();

    /** A record of a text just opened: nothing done to it yet. */
    DeltaTrack (String original)
    {
        this.original = original;
        if (! original.isEmpty()) segs.add (new Seg (true, false, null, 0, original.length()));
    }

    String textOf (Seg s) { return s.text != null ? s.text : original.substring (s.from, s.to); }

    private int lengthOf (Seg s) { return s.text != null ? s.text.length() : s.to - s.from; }

    /** How long the page is, as the record has it. */
    int aliveLength()
    {
        int n = 0;
        for (Seg s : segs) if (s.alive) n += lengthOf (s);
        return n;
    }

    /** The page as the record has it. */
    String aliveText()
    {
        StringBuilder b = new StringBuilder();
        for (Seg s : segs) if (s.alive) b.append (textOf (s));
        return b.toString();
    }

    // ---- words -----------------------------------------------------------------------------------
    static boolean space (char c) { return Character.isWhitespace (c); }

    /** Where the words of s start, and s's length at the end: word i is [b[i], b[i+1]). */
    static int[] bounds (CharSequence s)
    {
        int len = s.length();
        int[] b = new int[8];
        int n = 0, i = 0;
        b[n++] = 0;
        while (i < len)
        {
            while (i < len && ! space (s.charAt (i))) ++i;
            while (i < len && space (s.charAt (i))) ++i;
            if (n == b.length) b = java.util.Arrays.copyOf (b, n * 2);
            b[n++] = i;
        }
        if (len == 0) return new int[] { 0 };
        return java.util.Arrays.copyOf (b, n);
    }

    /** The word itself, without its spacing. */
    static String word (String w)
    {
        int a = 0, b = w.length();
        while (a < b && space (w.charAt (a))) ++a;
        while (b > a && space (w.charAt (b - 1))) --b;
        return w.substring (a, b);
    }

    private String wordOf (Seg s) { return word (textOf (s)); }

    /** Where the stretch of words touched by a change at pos starts: the word before it (a change can join words). */
    static int regionStart (CharSequence t, int pos)
    {
        int j = pos - 1;
        while (j >= 0 && space (t.charAt (j))) --j;
        while (j >= 0 && ! space (t.charAt (j))) --j;
        return j + 1;
    }

    /** Where the stretch of words touched by a change ending at end stops: after the word there, with its spacing. */
    static int regionEnd (CharSequence t, int end)
    {
        int len = t.length(), j = end;
        while (j < len && ! space (t.charAt (j))) ++j;
        while (j < len && space (t.charAt (j))) ++j;
        return j;
    }

    // ---- applying a change -------------------------------------------------------------------------
    /** Thrown when the record and the page have parted ways (the record is then made anew). */
    static final class OutOfStep extends RuntimeException
    {
        OutOfStep (String what) { super (what); }
    }

    /**
     * The page changed: at pos, removed became inserted. The words touched by the change were
     * oldRegion and are newRegion now, both from regionStart (a) on.
     */
    void edit (int a, String oldRegion, String newRegion, int pos, String removed, String inserted)
    {
        // only what really changed: keyboards rewrite a whole word to add one letter
        int p = 0, rl = removed.length(), il = inserted.length();
        while (p < rl && p < il && removed.charAt (p) == inserted.charAt (p)) ++p;
        int q = 0;
        while (q < rl - p && q < il - p && removed.charAt (rl - 1 - q) == inserted.charAt (il - 1 - q)) ++q;
        if (p == rl && p == il) return;
        int remFrom = pos + p - a, remTo = pos + rl - q - a;           // what was taken out, within oldRegion

        int s0 = locate (a);
        int e0 = locate (a + oldRegion.length());
        // the pieces from what was taken out just before the stretch to the first word after it
        while (s0 > 0 && ! segs.get (s0 - 1).alive) --s0;
        ArrayList<Seg> work = new ArrayList<>();
        for (int i = s0; i < e0; ++i)
        {
            Seg s = segs.get (i);
            if (s.alive && s.text == null && ! s.typed) explode (s, work);
            else work.add (s);
        }
        StringBuilder had = new StringBuilder();
        int oldN = 0;
        for (Seg s : work) if (s.alive) { had.append (textOf (s)); ++oldN; }
        if (! had.toString().equals (oldRegion)) throw new OutOfStep ("region");

        int[] ob = bounds (oldRegion), nb = bounds (newRegion);
        if (oldRegion.isEmpty()) ob = new int[] { 0 };
        int newN = newRegion.isEmpty() ? 0 : nb.length - 1;
        if ((oldRegion.isEmpty() ? 0 : ob.length - 1) != oldN) throw new OutOfStep ("words");
        String[] nt = new String[newN];
        for (int j = 0; j < newN; ++j) nt[j] = newRegion.substring (nb[j], nb[j + 1]);
        String[] ow = new String[oldN];
        for (int i = 0; i < oldN; ++i) ow[i] = word (oldRegion.substring (ob[i], ob[i + 1]));

        // which old words are still there (the same word, maybe other spacing)
        int[] match = new int[oldN];
        java.util.Arrays.fill (match, -1);
        boolean[] matched = new boolean[newN];
        int pre = 0;
        while (pre < oldN && pre < newN && ow[pre].equals (word (nt[pre]))) { match[pre] = pre; matched[pre] = true; ++pre; }
        int suf = 0;
        while (suf < oldN - pre && suf < newN - pre && ow[oldN - 1 - suf].equals (word (nt[newN - 1 - suf])))
        {
            match[oldN - 1 - suf] = newN - 1 - suf;
            matched[newN - 1 - suf] = true;
            ++suf;
        }
        int midOld = oldN - pre - suf, midNew = newN - pre - suf;
        if (midOld > 0 && midNew > 0 && midOld + midNew > ALIGN_ABOVE)
        {
            // several words changed at once (Replace all, a paste over a selection): line up what stayed
            StringBuilder mo = new StringBuilder(), mn = new StringBuilder();
            for (int i = pre; i < oldN - suf; ++i) mo.append (oldRegion, ob[i], ob[i + 1]);
            for (int j = pre; j < newN - suf; ++j) mn.append (nt[j]);
            for (int[] r : Differ.sameWords (mo.toString(), mn.toString()))
                for (int x = 0; x < r[2]; ++x)
                {
                    match[pre + r[0] + x] = pre + r[1] + x;
                    matched[pre + r[1] + x] = true;
                }
        }

        if (midOld > 0 && midNew > 0 && midOld + midNew > ALIGN_ABOVE) resync (ow, nt, match, matched);

        // the changed stretches between words that stayed: {old from, old to, new from, new to}
        ArrayList<int[]> chunks = new ArrayList<>();
        for (int i = 0, j = 0; i < oldN || j < newN; )
        {
            if (i < oldN && j < newN && match[i] == j) { ++i; ++j; continue; }
            int i0 = i, j0 = j;
            while (i < oldN && match[i] < 0) ++i;
            while (j < newN && ! matched[j]) ++j;
            if (i == i0 && j == j0) throw new OutOfStep ("order");
            chunks.add (new int[] { i0, i, j0, j });
        }

        ArrayList<Seg> out = new ArrayList<>();
        Set<Seg> added = Collections.newSetFromMap (new IdentityHashMap<>());
        int k = 0, c = 0;
        boolean keepTyped = false;                   // for the chunk being gone through
        for (Seg s : work)
        {
            if (! s.alive) { out.add (s); continue; }
            // new words that go in before this one (written where nothing changed)
            while (c < chunks.size() && chunks.get (c)[0] == chunks.get (c)[1] && chunks.get (c)[1] == k)
                put (chunks.get (c++), nt, out, added);
            if (match[k] >= 0)
            {
                setText (s, nt[match[k]]);
                out.add (s);
            }
            else
            {
                int[] ch = chunks.get (c);
                if (k == ch[0])
                {
                    // a word written over the spot where words were taken out: only the first version counts
                    Seg before = ! out.isEmpty() ? out.get (out.size() - 1) : s0 > 0 ? segs.get (s0 - 1) : null;
                    boolean replacing = before != null && ! before.alive;
                    boolean tookOut = remTo > remFrom && ob[ch[0]] < remTo && remFrom < ob[ch[1]];
                    keepTyped = tookOut && ! replacing;
                }
                if (! s.typed) { s.alive = false; out.add (s); }
                else if (keepTyped) { s.alive = false; out.add (s); }
                // else: a word still being written - its newer version replaces it
                if (k == ch[1] - 1) { put (ch, nt, out, added); ++c; }
            }
            ++k;
        }
        while (c < chunks.size()) put (chunks.get (c++), nt, out, added);

        // the first word after the stretch: what was taken out just before it may have changed too
        boolean tail = e0 < segs.size();
        if (tail) out.add (segs.get (e0));

        // a word written right where the same word was taken out - or with new words written in front
        // of it - brings that one back instead
        ArrayList<Seg> done = new ArrayList<>(out.size());
        Set<Seg> taken = Collections.newSetFromMap (new IdentityHashMap<>());
        int gap = 0;                                  // where the words taken out just before start
        for (Seg t : out)
        {
            if (! t.alive) { done.add (t); continue; }
            String w = t.typed ? word (t.text) : "";
            if (! w.isEmpty())
            {
                // right where it was taken out: it comes back there
                int back = -1;
                for (int i = gap; i < done.size() && back < 0; ++i)
                    if (! done.get (i).alive && wordOf (done.get (i)).equals (w)) back = i;
                if (back >= 0)
                {
                    Seg b = done.get (back);
                    b.alive = true;
                    setText (b, t.text);
                    gap = back + 1;                   // what was taken out after it is still a gap
                    continue;
                }
                // or a little before, with new words written in front of it since: it moves to where it is now
                Seg found = null;
                boolean before = false, stop = false;
                int steps = 0;
                for (int i = done.size() - 1; i >= 0 && steps < LOOK_BACK; --i, ++steps)
                {
                    Seg x = done.get (i);
                    if (x.alive && ! x.typed) { stop = true; break; }
                    if (! x.alive && wordOf (x).equals (w)) { found = x; done.remove (i); if (i < gap) --gap; break; }
                }
                if (found == null && ! stop)
                    for (int i = s0 - 1; i >= 0 && steps < LOOK_BACK; --i, ++steps)
                    {
                        Seg x = segs.get (i);
                        if (x.alive && ! x.typed) break;
                        if (! x.alive && ! taken.contains (x) && wordOf (x).equals (w)) { found = x; before = true; break; }
                    }
                if (found != null)
                {
                    // in front of what was taken out right here (that still belongs to the words after it)
                    found.alive = true;
                    setText (found, t.text);
                    if (before) taken.add (found);
                    done.add (gap, found);
                    ++gap;
                    continue;
                }
            }
            done.add (t);
            gap = done.size();
        }
        if (tail) ++e0;
        if (! taken.isEmpty())
        {
            // the ones brought back from before the stretch leave their old place
            for (int i = s0 - 1; i >= 0 && ! taken.isEmpty(); --i)
                if (taken.remove (segs.get (i))) { segs.remove (i); --s0; --e0; }
        }

        segs.subList (s0, e0).clear();
        segs.addAll (s0, done);
        compact();
    }

    private static final int RESYNC_WINDOW = 16, RESYNC_RUN = 3;

    /**
     * Within long stretches the alignment left unmatched (repetitive text has nothing unique to
     * line up on), walk both sides word by word and pick up again wherever a few words agree.
     */
    private static void resync (String[] ow, String[] nt, int[] match, boolean[] matched)
    {
        int oldN = ow.length, newN = nt.length;
        HashMap<String, Integer> ids = new HashMap<>();
        int[] o = new int[oldN], n = new int[newN];
        for (int i = 0; i < oldN; ++i) o[i] = ids.computeIfAbsent (ow[i], x -> ids.size());
        for (int j = 0; j < newN; ++j) n[j] = ids.computeIfAbsent (word (nt[j]), x -> ids.size());
        // from one pair of words that stayed to the next
        int pi = -1, pj = -1;
        for (int k = 0; k <= oldN; ++k)
        {
            if (k < oldN && match[k] < 0) continue;
            int i1 = k, j1 = k < oldN ? match[k] : newN;
            int x = pi + 1, y = pj + 1;
            if (i1 - x > 8 && j1 - y > 8)
                while (x < i1 && y < j1)
                {
                    if (o[x] == n[y]) { match[x] = y; matched[y] = true; ++x; ++y; continue; }
                    boolean found = false;
                    for (int step = 1; step <= 2 * RESYNC_WINDOW && ! found; ++step)
                        for (int dx = Math.max (0, step - RESYNC_WINDOW); dx <= Math.min (step, RESYNC_WINDOW) && ! found; ++dx)
                        {
                            int px = x + dx, py = y + step - dx;
                            if (px >= i1 || py >= j1) continue;
                            int run = 0;
                            while (run < RESYNC_RUN && px + run < i1 && py + run < j1 && o[px + run] == n[py + run]) ++run;
                            if (run == RESYNC_RUN || (run > 0 && (px + run == i1 || py + run == j1)))
                            {
                                x = px;
                                y = py;
                                found = true;
                            }
                        }
                    if (! found) { ++x; ++y; }      // nothing agrees nearby: take it as one word for another and go on
                }
            pi = i1;
            pj = j1;
        }
    }

    private void put (int[] ch, String[] nt, List<Seg> out, Set<Seg> added)
    {
        for (int j = ch[2]; j < ch[3]; ++j)
        {
            Seg s = new Seg (true, true, nt[j], 0, 0);
            out.add (s);
            added.add (s);
        }
    }

    private void setText (Seg s, String t)
    {
        if (! s.typed && t.length() == s.to - s.from && original.startsWith (t, s.from)) s.text = null;
        else s.text = t;
    }

    /** The first piece on the page that starts at char offset x (a run is split there), or the end. */
    private int locate (int x)
    {
        int off = 0;
        for (int i = 0; i < segs.size(); ++i)
        {
            Seg s = segs.get (i);
            if (! s.alive) continue;
            if (off == x) return i;
            int len = lengthOf (s);
            if (x < off + len)
            {
                if (s.text != null || s.typed) throw new OutOfStep ("inside a word");
                int cut = s.from + (x - off);
                segs.set (i, new Seg (true, false, null, s.from, cut));
                segs.add (i + 1, new Seg (true, false, null, cut, s.to));
                return i + 1;
            }
            off += len;
        }
        if (off != x) throw new OutOfStep ("past the end");
        return segs.size();
    }

    /** An untouched run, one piece per word. */
    private void explode (Seg run, List<Seg> into)
    {
        int[] b = bounds (original.substring (run.from, run.to));
        if (b.length <= 2) { into.add (run); return; }
        for (int i = 0; i + 1 < b.length; ++i) into.add (new Seg (true, false, null, run.from + b[i], run.from + b[i + 1]));
    }

    /** Untouched neighbours become one run again. */
    private void compact()
    {
        ArrayList<Seg> out = new ArrayList<> (segs.size());
        for (Seg y : segs)
        {
            Seg x = out.isEmpty() ? null : out.get (out.size() - 1);
            if (x != null && x.alive && y.alive && ! x.typed && ! y.typed && x.text == null && y.text == null && x.to == y.from)
                x.to = y.to;
            else out.add (y);
        }
        if (out.size() != segs.size()) { segs.clear(); segs.addAll (out); }
    }

    // ---- what Delta shows ---------------------------------------------------------------------------
    /** The marks and notes for the page as it is. */
    DeltaNotes view()
    {
        DeltaNotes d = new DeltaNotes();
        Set<Seg> moved = findMoves();

        int off = 0;
        ArrayList<Seg> gap = new ArrayList<>();
        for (Seg s : segs)
        {
            if (! s.alive) { gap.add (s); continue; }
            boolean afterNote = false;
            if (! gap.isEmpty()) { afterNote = noteGap (d, gap, off, moved); gap.clear(); }
            int len = lengthOf (s);
            if (s.typed && ! word (s.text).isEmpty())
            {
                int kind = moved.contains (s) ? Differ.MOVED_HERE : Differ.ADDED;
                int end = off + len;
                Differ.Mark last = d.marks.isEmpty() ? null : d.marks.get (d.marks.size() - 1);
                if (last != null && last.kind == kind && last.to == off && ! afterNote) d.marks.set (d.marks.size() - 1, new Differ.Mark (kind, last.from, end));
                else
                {
                    d.marks.add (new Differ.Mark (kind, off, end));
                    d.changes.add (new int[] { off, kind });
                }
            }
            off += len;
        }
        if (! gap.isEmpty()) noteGap (d, gap, off, moved);
        d.changes.sort ((x, y) -> Integer.compare (x[0], y[0]));
        d.identical = d.marks.isEmpty() && d.notes.isEmpty();
        return d;
    }

    /** What was taken out at one spot: a note of the words (red), and where something moved away from (violet). */
    private boolean noteGap (DeltaNotes d, List<Seg> gap, int at, Set<Seg> moved)
    {
        StringBuilder removed = new StringBuilder(), away = new StringBuilder();
        boolean apart = false;
        for (Seg s : gap)
        {
            String t = textOf (s);
            if (word (t).isEmpty()) continue;
            if (moved.contains (s))
            {
                away.append (t);
                apart = true;
            }
            else
            {
                if (apart && removed.length() > 0) removed.append (" … ");
                removed.append (t);
                apart = false;
            }
        }
        if (away.length() > 0)
        {
            d.notes.add (new DeltaNotes.Note (at, Differ.MOVED_AWAY, DeltaNotes.excerpt (away.toString())));
            if (removed.length() == 0) d.changes.add (new int[] { at, Differ.MOVED_AWAY });
        }
        if (removed.length() > 0)
        {
            d.notes.add (new DeltaNotes.Note (at, Differ.REMOVED, DeltaNotes.shown (removed.toString())));
            d.changes.add (new int[] { at, Differ.REMOVED });
        }
        return away.length() > 0 || removed.length() > 0;
    }

    /**
     * Words taken out in one place and on the page again somewhere else (written since): the
     * longest such runs first, a few words at least.
     */
    private Set<Seg> findMoves()
    {
        Set<Seg> moved = Collections.newSetFromMap (new IdentityHashMap<>());
        ArrayList<Seg> out = new ArrayList<>(), in = new ArrayList<>();
        ArrayList<Integer> outGap = new ArrayList<>(), inRun = new ArrayList<>();
        int gapNo = 0, runNo = 0;
        boolean inGap = false, inTyped = false;
        for (Seg s : segs)
        {
            if (word (textOf (s)).isEmpty()) continue;
            if (! s.alive)
            {
                if (! inGap) { ++gapNo; inGap = true; }
                out.add (s);
                outGap.add (gapNo);
            }
            else
            {
                inGap = false;
                if (s.typed)
                {
                    if (! inTyped) { ++runNo; inTyped = true; }
                    in.add (s);
                    inRun.add (runNo);
                }
                else inTyped = false;
            }
        }
        if (out.isEmpty() || in.isEmpty()) return moved;

        HashMap<String, ArrayList<Integer>> where = new HashMap<>();
        for (int i = 0; i < out.size(); ++i)
        {
            ArrayList<Integer> l = where.computeIfAbsent (wordOf (out.get (i)), x -> new ArrayList<>());
            if (l.size() < MOVE_MAX_CANDIDATES) l.add (i);
        }
        ArrayList<int[]> found = new ArrayList<>();          // {out at, in at, words, chars}
        HashMap<Long, Integer> reached = new HashMap<>();   // a diagonal already followed, up to here
        for (int j = 0; j < in.size(); ++j)
        {
            ArrayList<Integer> l = where.get (wordOf (in.get (j)));
            if (l == null) continue;
            for (int i : l)
            {
                long diag = ((long) (i - j) << 32) ^ (outGap.get (i) * 31L + inRun.get (j));
                Integer r = reached.get (diag);
                if (r != null && r > j) continue;
                int n = 0, chars = 0;
                while (i + n < out.size() && j + n < in.size()
                       && outGap.get (i + n).equals (outGap.get (i)) && inRun.get (j + n).equals (inRun.get (j))
                       && wordOf (out.get (i + n)).equals (wordOf (in.get (j + n))))
                {
                    chars += wordOf (in.get (j + n)).length() + 1;
                    ++n;
                }
                reached.put (diag, j + n);
                if (n >= MOVE_MIN_WORDS && chars - 1 >= MOVE_MIN_CHARS) found.add (new int[] { i, j, n, chars });
            }
        }
        found.sort ((x, y) -> Integer.compare (y[3], x[3]));
        for (int[] f : found)
        {
            boolean free = true;
            for (int x = 0; x < f[2] && free; ++x) free = ! moved.contains (out.get (f[0] + x)) && ! moved.contains (in.get (f[1] + x));
            if (! free) continue;
            for (int x = 0; x < f[2]; ++x) { moved.add (out.get (f[0] + x)); moved.add (in.get (f[1] + x)); }
        }
        return moved;
    }

    // ---- remembering ---------------------------------------------------------------------------------
    /** The record as text (the opened text itself is kept apart). */
    String save()
    {
        StringBuilder b = new StringBuilder ("coastwrite-delta 1\n");
        for (Seg s : segs)
        {
            b.append (s.alive ? 'A' : 'D').append (s.typed ? 'T' : 'O').append (' ')
             .append (s.from).append (' ').append (s.to).append (' ')
             .append (s.text == null ? -1 : s.text.length()).append ('\n');
            if (s.text != null) b.append (s.text);
        }
        return b.toString();
    }

    /** A record read back (null: it doesn't fit this opened text). */
    static DeltaTrack load (String original, String data)
    {
        try
        {
            if (! data.startsWith ("coastwrite-delta 1\n")) return null;
            DeltaTrack t = new DeltaTrack (original);
            t.segs.clear();
            int i = data.indexOf ('\n') + 1;
            while (i < data.length())
            {
                int nl = data.indexOf ('\n', i);
                if (nl < 0) return null;
                String[] h = data.substring (i, nl).split (" ");
                if (h.length != 4 || h[0].length() != 2) return null;
                boolean alive = h[0].charAt (0) == 'A', typed = h[0].charAt (1) == 'T';
                int from = Integer.parseInt (h[1]), to = Integer.parseInt (h[2]), len = Integer.parseInt (h[3]);
                i = nl + 1;
                String text = null;
                if (len >= 0)
                {
                    if (i + len > data.length()) return null;
                    text = data.substring (i, i + len);
                    i += len;
                }
                else if (typed || from < 0 || to < from || to > original.length()) return null;
                t.segs.add (new Seg (alive, typed, text, from, to));
            }
            return t;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * A record made from the opened text and the page as it is, when the changes in between
     * weren't seen (or the record was lost): taken out and written as a comparison finds them.
     */
    static DeltaTrack between (String original, String now)
    {
        DeltaTrack t = new DeltaTrack (original);
        t.segs.clear();
        int[] ba = bounds (original), bb = bounds (now);
        int na = original.isEmpty() ? 0 : ba.length - 1, nb = now.isEmpty() ? 0 : bb.length - 1;
        int ia = 0, ib = 0;
        List<int[]> same = Differ.sameWords (original, now);
        same.add (new int[] { na, nb, 0 });
        for (int[] r : same)
        {
            // the change before this stretch: taken out, then written
            for (; ia < r[0]; ++ia) t.segs.add (new Seg (false, false, null, ba[ia], ba[ia + 1]));
            for (; ib < r[1]; ++ib) t.segs.add (new Seg (true, true, now.substring (bb[ib], bb[ib + 1]), 0, 0));
            for (int x = 0; x < r[2]; ++x, ++ia, ++ib)
            {
                Seg w = new Seg (true, false, null, ba[ia], ba[ia + 1]);
                t.setText (w, now.substring (bb[ib], bb[ib + 1]));
                t.segs.add (w);
            }
        }
        t.compact();
        if (! t.aliveText().equals (now)) throw new OutOfStep ("between");
        return t;
    }
}
