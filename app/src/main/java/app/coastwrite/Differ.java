package app.coastwrite;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/**
 * Compares two texts the way a writer reads them: word by word, preferring
 * the largest stretches the two texts share, and noticing text that was moved
 * rather than rewritten.
 *
 * 1. Both texts become tokens: words, single punctuation marks, line breaks
 *    (a trailing space belongs to the token before it, so spacing alone is not
 *    a change).
 * 2. Alignment, largest first: runs of k tokens that occur exactly once in each
 *    text are anchors (k = 4, then 2, then 1); each anchor grows into the
 *    longest run of equal tokens around it, and the in-order set of runs that
 *    covers the most text is kept (a heaviest chain, not just the most
 *    anchors). The stretches between them are aligned the same way, again and
 *    again, so a split or merged paragraph still lines up word for word.
 * 3. Clean-up: a tiny equal stretch ("the", a comma) between two bigger changes
 *    is folded into them, so a rewritten sentence reads as one change instead
 *    of confetti.
 * 4. Moves: a stretch removed in one place that comes back (as a run of at
 *    least a few words) somewhere else is a move, shown as such on both sides.
 *
 * The result: the marked stretches in each text and a map between the two
 * (for scrolling them side by side). Pure Java (no Android), so it can be
 * tested on its own.
 */
final class Differ
{
    // kinds of marked text
    static final int SAME = 0, REMOVED = 1, ADDED = 2, MOVED_AWAY = 3, MOVED_HERE = 4;

    private static final int MAX_CHAIN_RUNS = 3000;
    private static final int MOVE_K = 4;              // shingle length that finds a move
    private static final int MOVE_MIN_TOKENS = 6;     // a move is at least this many tokens ...
    private static final int MOVE_MIN_WORDS = 4;      // ... of which this many words
    private static final int MOVE_MIN_CHARS = 20;     // ... and this many characters
    private static final int MOVE_MAX_CANDIDATES = 8; // places looked at per shingle (repetitive text)

    /** Marked text: chars [from, to) of one of the texts. */
    static final class Mark
    {
        final int kind, from, to;
        Mark (int kind, int from, int to) { this.kind = kind; this.from = from; this.to = to; }
    }

    static final class Result
    {
        String a, b;
        final List<Mark> inA = new ArrayList<>(), inB = new ArrayList<>();   // removed / added (or moved)
        final List<int[]> changes = new ArrayList<>();    // {a from, a to, b from, b to} chars, in order
        int[] sameA0 = new int[0], sameA1 = new int[0], sameB0 = new int[0], sameB1 = new int[0];
        int addedWords, removedWords, moves;
        boolean identical;

        /** The place in b that corresponds to char offset x of a. */
        int aToB (int x) { return map (x, sameA0, sameA1, sameB0, sameB1); }
        int bToA (int x) { return map (x, sameB0, sameB1, sameA0, sameA1); }

        private static int map (int x, int[] f0, int[] f1, int[] t0, int[] t1)
        {
            int lo = 0, hi = f0.length - 1, i = -1;
            while (lo <= hi)
            {
                int mid = (lo + hi) >>> 1;
                if (f0[mid] <= x) { i = mid; lo = mid + 1; } else hi = mid - 1;
            }
            if (i < 0) return 0;                                       // in a change at the very start
            if (x < f1[i]) return t0[i] + Math.min (x - f0[i], t1[i] - t0[i]);
            return t1[i];                                              // in the change after it
        }
    }

    // ---- tokens ---------------------------------------------------------------------------------
    static final class Tokens
    {
        final String text;
        int n;
        int[] start = new int[64], end = new int[64], key = new int[64];
        boolean[] word = new boolean[64], newline = new boolean[64];
        Tokens (String text) { this.text = text; }

        void add (int s, int e, int k, boolean w, boolean nl)
        {
            if (n == start.length)
            {
                int c = n * 2;
                start = Arrays.copyOf (start, c); end = Arrays.copyOf (end, c); key = Arrays.copyOf (key, c);
                word = Arrays.copyOf (word, c); newline = Arrays.copyOf (newline, c);
            }
            start[n] = s; end[n] = e; key[n] = k; word[n] = w; newline[n] = nl;
            ++n;
        }
    }

    private static boolean space (char c) { return c == ' ' || c == '\t' || c == '\r' || c == ' ' || c == '\f'; }

    private static boolean wordChar (char c) { return Character.isLetterOrDigit (c) || Character.isSurrogate (c) || c == '_'; }

    static Tokens tokenize (String s, HashMap<String, Integer> ids)
    {
        Tokens t = new Tokens (s);
        int len = s.length();
        int i = 0;
        while (i < len)
        {
            char c = s.charAt (i);
            int j;
            boolean w = false, nl = false, indent = false;
            if (c == '\n') { j = i + 1; nl = true; }
            else if (space (c)) { j = i; while (j < len && space (s.charAt (j))) ++j; indent = true; }  // only at a line's start
            else if (wordChar (c)) { j = i; while (j < len && wordChar (s.charAt (j))) ++j; w = true; }
            else j = i + 1;
            String k = s.substring (i, j);
            Integer id = ids.get (k);
            if (id == null) { id = ids.size(); ids.put (k, id); }
            int e = j;
            if (! nl && ! indent) while (e < len && space (s.charAt (e))) ++e;   // spacing after it is part of it
            t.add (i, e, id, w, nl);
            i = e;
        }
        return t;
    }

    /**
     * Tokens as Delta mode counts words: whatever stands between spaces (or line breaks) is a
     * word, and the spacing after it belongs to it (spacing at the very start is a token of its
     * own). Spacing alone is never a difference: tokens are equal when their words are.
     */
    static Tokens tokenizeWords (String s, HashMap<String, Integer> ids)
    {
        Tokens t = new Tokens (s);
        int len = s.length();
        int i = 0;
        while (i < len)
        {
            int j = i;
            while (j < len && ! Character.isWhitespace (s.charAt (j))) ++j;
            int e = j;
            boolean nl = false;
            while (e < len && Character.isWhitespace (s.charAt (e))) { nl |= s.charAt (e) == '\n'; ++e; }
            String k = s.substring (i, j);
            Integer id = ids.get (k);
            if (id == null) { id = ids.size(); ids.put (k, id); }
            t.add (i, e, id, j > i, nl);
            i = e;
        }
        return t;
    }

    /** Compares old text a with new text b word by word (words: between spaces), as Delta mode counts them. */
    static Result compareWords (String sa, String sb, Cancel cancel)
    {
        HashMap<String, Integer> ids = new HashMap<>();
        Tokens ta = tokenizeWords (sa, ids), tb = tokenizeWords (sb, ids);
        Differ d = new Differ (ta, tb);
        d.cancelCheck = cancel;
        d.align (0, ta.n, 0, tb.n, 4);
        d.cleanUp();
        return d.result (sa, sb);
    }

    /** The equal runs {a0, b0, len} (in words, in order) of two texts compared word by word, without clean-up. */
    static List<int[]> sameWords (String sa, String sb)
    {
        HashMap<String, Integer> ids = new HashMap<>();
        Tokens ta = tokenizeWords (sa, ids), tb = tokenizeWords (sb, ids);
        Differ d = new Differ (ta, tb);
        d.align (0, ta.n, 0, tb.n, 4);
        return new ArrayList<> (d.blocks);
    }

    // ---- alignment --------------------------------------------------------------------------------
    private final Tokens ta, tb;
    private final int[] a, b;
    private final ArrayList<int[]> blocks = new ArrayList<>();   // equal runs {a0, b0, len}, in order
    private volatile boolean cancelled;

    private Differ (Tokens ta, Tokens tb)
    {
        this.ta = ta; this.tb = tb;
        a = Arrays.copyOf (ta.key, ta.n);
        b = Arrays.copyOf (tb.key, tb.n);
    }

    interface Cancel { boolean cancelled(); }

    /** Compares old text a with new text b. */
    static Result compare (String sa, String sb, Cancel cancel)
    {
        HashMap<String, Integer> ids = new HashMap<>();
        Tokens ta = tokenize (sa, ids), tb = tokenize (sb, ids);
        Differ d = new Differ (ta, tb);
        d.cancelCheck = cancel;
        d.align (0, ta.n, 0, tb.n, 4);
        d.cleanUp();
        return d.result (sa, sb);
    }

    private Cancel cancelCheck;

    private boolean stop()
    {
        if (cancelCheck != null && cancelCheck.cancelled()) cancelled = true;
        return cancelled;
    }

    private void align (int aLo, int aHi, int bLo, int bHi, int k)
    {
        if (stop()) return;
        // common start and end
        int p = 0;
        while (aLo + p < aHi && bLo + p < bHi && a[aLo + p] == b[bLo + p]) ++p;
        if (p > 0) { blocks.add (new int[] { aLo, bLo, p }); aLo += p; bLo += p; }
        int s = 0;
        while (aHi - s > aLo && bHi - s > bLo && a[aHi - s - 1] == b[bHi - s - 1]) ++s;
        int[] tail = s > 0 ? new int[] { aHi - s, bHi - s, s } : null;
        aHi -= s; bHi -= s;

        if (aLo < aHi && bLo < bHi)
        {
            List<int[]> chain = null;
            for (int kk = Math.min (k, 4); kk >= 1 && chain == null; kk = kk == 4 ? 2 : kk - 1)
                chain = chain (aLo, aHi, bLo, bHi, kk);
            if (chain != null)
            {
                int pa = aLo, pb = bLo;
                for (int[] r : chain)
                {
                    align (pa, r[0], pb, r[1], 4);
                    blocks.add (r);
                    pa = r[0] + r[2]; pb = r[1] + r[2];
                }
                align (pa, aHi, pb, bHi, 4);
            }
            // nothing in common worth anchoring on: the whole stretch is a change
        }
        if (tail != null) blocks.add (tail);
    }

    private long shingle (int[] x, int i, int k)
    {
        long h = 1469598103934665603L;
        for (int q = 0; q < k; ++q) h = (h ^ x[i + q]) * 1099511628211L;
        return h;
    }

    /** The heaviest in-order set of maximal equal runs grown from unique k-token anchors (null: none). */
    private List<int[]> chain (int aLo, int aHi, int bLo, int bHi, int k)
    {
        if (aHi - aLo < k || bHi - bLo < k) return null;
        // positions of k-shingles: unique on both sides
        HashMap<Long, int[]> inA = new HashMap<>();
        for (int i = aLo; i + k <= aHi; ++i)
        {
            long h = shingle (a, i, k);
            int[] e = inA.get (h);
            if (e == null) inA.put (h, new int[] { i, 1, -1, 0 });
            else e[1]++;
        }
        for (int j = bLo; j + k <= bHi; ++j)
        {
            int[] e = inA.get (shingle (b, j, k));
            if (e != null && e[1] == 1) { e[2] = j; e[3]++; }
        }
        ArrayList<int[]> pairs = new ArrayList<>();
        for (int[] e : inA.values())
            if (e[1] == 1 && e[3] == 1 && same (e[0], e[2], k)) pairs.add (new int[] { e[0], e[2] });
        if (pairs.isEmpty()) return null;
        pairs.sort ((x, y) -> Integer.compare (x[0], y[0]));

        // grow each anchor into its maximal run (one run per stretch of a diagonal)
        ArrayList<int[]> runs = new ArrayList<>();
        HashMap<Integer, Integer> diagEnd = new HashMap<>();
        for (int[] pr : pairs)
        {
            int d = pr[1] - pr[0];
            Integer end = diagEnd.get (d);
            if (end != null && pr[0] < end) continue;
            int i0 = pr[0], j0 = pr[1];
            while (i0 > aLo && j0 > bLo && a[i0 - 1] == b[j0 - 1]) { --i0; --j0; }
            int i1 = pr[0] + k, j1 = pr[1] + k;
            while (i1 < aHi && j1 < bHi && a[i1] == b[j1]) { ++i1; ++j1; }
            diagEnd.put (d, i1);
            runs.add (new int[] { i0, j0, i1 - i0 });
        }
        if (runs.size() > MAX_CHAIN_RUNS)
        {
            runs.sort ((x, y) -> Integer.compare (y[2], x[2]));
            runs = new ArrayList<> (runs.subList (0, MAX_CHAIN_RUNS));
        }
        runs.sort ((x, y) -> x[0] != y[0] ? Integer.compare (x[0], y[0]) : Integer.compare (x[1], y[1]));

        // heaviest chain: runs in order on both sides, not overlapping, covering the most tokens
        int r = runs.size();
        long[] best = new long[r];
        int[] prev = new int[r];
        int top = -1;
        for (int i = 0; i < r; ++i)
        {
            int[] x = runs.get (i);
            best[i] = weight (x);
            prev[i] = -1;
            for (int j = 0; j < i; ++j)
            {
                int[] y = runs.get (j);
                if (y[0] + y[2] <= x[0] && y[1] + y[2] <= x[1] && best[j] + weight (x) > best[i])
                {
                    best[i] = best[j] + weight (x);
                    prev[i] = j;
                }
            }
            if (top < 0 || best[i] > best[top]) top = i;
            if ((i & 255) == 0 && stop()) return null;
        }
        ArrayList<int[]> chain = new ArrayList<>();
        for (int i = top; i >= 0; i = prev[i]) chain.add (0, runs.get (i));
        return chain;
    }

    /** A run's worth: its characters (so words count for more than commas). */
    private long weight (int[] run)
    {
        return ta.end[run[0] + run[2] - 1] - ta.start[run[0]] + run[2];
    }

    private boolean same (int i, int j, int k)
    {
        for (int q = 0; q < k; ++q) if (a[i + q] != b[j + q]) return false;
        return true;
    }

    // ---- clean-up ---------------------------------------------------------------------------------
    /** Folds tiny equal stretches between bigger changes into them. */
    private void cleanUp()
    {
        // blocks in order, adjacent ones joined
        ArrayList<int[]> bl = new ArrayList<>();
        for (int[] x : blocks)
        {
            if (x[2] <= 0) continue;
            int[] last = bl.isEmpty() ? null : bl.get (bl.size() - 1);
            if (last != null && last[0] + last[2] == x[0] && last[1] + last[2] == x[1]) last[2] += x[2];
            else bl.add (new int[] { x[0], x[1], x[2] });
        }
        boolean again = true;
        while (again)
        {
            again = false;
            for (int i = 0; i < bl.size(); ++i)
            {
                int[] x = bl.get (i);
                if (x[2] > 4) continue;
                boolean nl = false;
                for (int q = 0; q < x[2]; ++q) nl |= ta.newline[x[0] + q];
                if (nl) continue;
                int pa = i > 0 ? bl.get (i - 1)[0] + bl.get (i - 1)[2] : 0;
                int pb = i > 0 ? bl.get (i - 1)[1] + bl.get (i - 1)[2] : 0;
                int na = i + 1 < bl.size() ? bl.get (i + 1)[0] : ta.n;
                int nb = i + 1 < bl.size() ? bl.get (i + 1)[1] : tb.n;
                int before = Math.max (chars (ta, pa, x[0]), chars (tb, pb, x[1]));
                int after  = Math.max (chars (ta, x[0] + x[2], na), chars (tb, x[1] + x[2], nb));
                int self = chars (ta, x[0], x[0] + x[2]);
                if (before > 0 && after > 0 && self <= before && self <= after)
                {
                    bl.remove (i--);
                    again = true;
                }
            }
        }
        blocks.clear();
        blocks.addAll (bl);
        slideToBoundaries();
    }

    /**
     * A pure insertion or deletion can often sit in several places with the same result
     * (".¶¶Nobody … things" or "Nobody … things.¶¶"): it goes where it starts and ends at a
     * paragraph, line or sentence boundary, so a moved or added paragraph is a whole one.
     */
    private void slideToBoundaries()
    {
        ArrayList<int[]> bl = new ArrayList<>();
        bl.add (new int[] { 0, 0, 0 });
        bl.addAll (blocks);
        bl.add (new int[] { ta.n, tb.n, 0 });
        for (int i = 1; i < bl.size(); ++i)
        {
            int[] prev = bl.get (i - 1), next = bl.get (i);
            int ga = next[0] - (prev[0] + prev[2]), gb = next[1] - (prev[1] + prev[2]);
            if ((ga == 0) == (gb == 0)) continue;           // nothing there, or a replacement
            boolean inA = ga > 0;
            int[] x = inA ? a : b;
            Tokens t = inA ? ta : tb;
            int len = inA ? ga : gb;
            int s0 = inA ? prev[0] + prev[2] : prev[1] + prev[2];
            int lo = 0, hi = 0;
            while (lo < prev[2] && x[s0 - lo - 1] == x[s0 + len - lo - 1]) ++lo;
            while (hi < next[2] && x[s0 + hi] == x[s0 + len + hi]) ++hi;
            if (lo == 0 && hi == 0) continue;
            int best = 0, bestScore = Integer.MIN_VALUE;
            for (int d = -lo; d <= hi; ++d)
            {
                int sc = startScore (t, s0 + d) + endScore (t, s0 + d + len);
                if (sc >= bestScore) { bestScore = sc; best = d; }
            }
            if (best == 0) continue;
            prev[2] += best;
            next[0] += best; next[1] += best; next[2] -= best;
        }
        blocks.clear();
        for (int i = 1; i + 1 < bl.size(); ++i) if (bl.get (i)[2] > 0) blocks.add (bl.get (i));
    }

    private static boolean sentenceEnd (Tokens t, int i)
    {
        if (i < 0 || t.word[i] || t.newline[i]) return false;
        char c = t.text.charAt (t.start[i]);
        return c == '.' || c == '!' || c == '?' || c == ':' || c == ';' || c == '…' || c == '"' || c == '”';
    }

    /** How good a place p is for a change to begin. */
    private static int startScore (Tokens t, int p)
    {
        if (p == 0) return 5;
        if (t.newline[p - 1]) return p >= 2 && t.newline[p - 2] ? 5 : 4;
        if (sentenceEnd (t, p - 1)) return 2;
        return t.word[p - 1] ? 1 : 0;
    }

    /** How good a place p is for a change to end (it covers tokens up to p - 1). */
    private static int endScore (Tokens t, int p)
    {
        if (p == t.n) return 5;
        if (t.newline[p - 1]) return t.newline[p] ? 3 : 5;
        if (sentenceEnd (t, p - 1)) return 2;
        return t.word[p - 1] ? 1 : 0;
    }

    private static int chars (Tokens t, int from, int to)
    {
        return from >= to ? 0 : t.end[to - 1] - t.start[from];
    }

    // ---- moves and the result -------------------------------------------------------------------
    private Result result (String sa, String sb)
    {
        Result res = new Result();
        res.a = sa; res.b = sb;
        if (cancelled) return res;

        // the changes: gaps between equal blocks, as {a0, a1, b0, b1} (tokens)
        ArrayList<int[]> gaps = new ArrayList<>();
        int pa = 0, pb = 0;
        for (int[] x : blocks)
        {
            if (x[0] > pa || x[1] > pb) gaps.add (new int[] { pa, x[0], pb, x[1] });
            pa = x[0] + x[2]; pb = x[1] + x[2];
        }
        if (pa < ta.n || pb < tb.n) gaps.add (new int[] { pa, ta.n, pb, tb.n });
        res.identical = gaps.isEmpty();

        // moves: a run removed in one change that turns up as added in another
        int[] moveA = new int[ta.n], moveB = new int[tb.n];
        Arrays.fill (moveA, -1); Arrays.fill (moveB, -1);
        res.moves = findMoves (gaps, moveA, moveB);

        // equal stretches in characters (for lining the two texts up)
        int nb = blocks.size();
        res.sameA0 = new int[nb]; res.sameA1 = new int[nb]; res.sameB0 = new int[nb]; res.sameB1 = new int[nb];
        for (int i = 0; i < nb; ++i)
        {
            int[] x = blocks.get (i);
            res.sameA0[i] = ta.start[x[0]]; res.sameA1[i] = ta.end[x[0] + x[2] - 1];
            res.sameB0[i] = tb.start[x[1]]; res.sameB1[i] = tb.end[x[1] + x[2] - 1];
        }

        // what is marked in each text, and where each change is
        for (int[] g : gaps)
        {
            res.changes.add (new int[] { charAt (ta, g[0]), charAt (ta, g[1]), charAt (tb, g[2]), charAt (tb, g[3]) });
            for (int i = g[0]; i < g[1]; ++i)
            {
                if (ta.word[i] && moveA[i] < 0) res.removedWords++;
                addMark (res.inA, moveA[i] >= 0 ? MOVED_AWAY : REMOVED, ta.start[i], ta.end[i]);
            }
            for (int j = g[2]; j < g[3]; ++j)
            {
                if (tb.word[j] && moveB[j] < 0) res.addedWords++;
                addMark (res.inB, moveB[j] >= 0 ? MOVED_HERE : ADDED, tb.start[j], tb.end[j]);
            }
        }
        return res;
    }

    private static int charAt (Tokens t, int token) { return token < t.n ? t.start[token] : t.text.length(); }

    private static void addMark (List<Mark> l, int kind, int from, int to)
    {
        if (to <= from) return;
        if (! l.isEmpty())
        {
            Mark last = l.get (l.size() - 1);
            if (last.kind == kind && last.to == from) { l.set (l.size() - 1, new Mark (kind, last.from, to)); return; }
        }
        l.add (new Mark (kind, from, to));
    }

    private int findMoves (List<int[]> gaps, int[] moveA, int[] moveB)
    {
        // where each added shingle sits (which gap, which token)
        HashMap<Long, ArrayList<int[]>> added = new HashMap<>();
        for (int g = 0; g < gaps.size(); ++g)
        {
            int[] x = gaps.get (g);
            for (int j = x[2]; j + MOVE_K <= x[3]; ++j)
            {
                ArrayList<int[]> l = added.computeIfAbsent (shingle (b, j, MOVE_K), h -> new ArrayList<>());
                if (l.size() < MOVE_MAX_CANDIDATES) l.add (new int[] { g, j });
            }
        }
        if (added.isEmpty()) return 0;

        ArrayList<int[]> cands = new ArrayList<>();   // {a0, b0, len, chars}
        HashMap<Long, Integer> diagEnd = new HashMap<>();
        for (int g = 0; g < gaps.size(); ++g)
        {
            int[] x = gaps.get (g);
            for (int i = x[0]; i + MOVE_K <= x[1]; ++i)
            {
                ArrayList<int[]> l = added.get (shingle (a, i, MOVE_K));
                if (l == null) continue;
                for (int[] at : l)
                {
                    if (at[0] == g) continue;     // removed and added in the same place: a rewrite, not a move
                    int j = at[1];
                    if (! same (i, j, MOVE_K)) continue;
                    long diag = ((long) g << 40) ^ ((long) at[0] << 20) ^ (j - i + (1L << 19));
                    Integer end = diagEnd.get (diag);
                    if (end != null && i < end) continue;
                    int[] y = gaps.get (at[0]);
                    int i0 = i, j0 = j;
                    while (i0 > x[0] && j0 > y[2] && a[i0 - 1] == b[j0 - 1]) { --i0; --j0; }
                    int i1 = i + MOVE_K, j1 = j + MOVE_K;
                    while (i1 < x[1] && j1 < y[3] && a[i1] == b[j1]) { ++i1; ++j1; }
                    diagEnd.put (diag, i1);
                    int words = 0;
                    for (int q = i0; q < i1; ++q) if (ta.word[q]) ++words;
                    int ch = chars (ta, i0, i1);
                    if (i1 - i0 >= MOVE_MIN_TOKENS && words >= MOVE_MIN_WORDS && ch >= MOVE_MIN_CHARS)
                        cands.add (new int[] { i0, j0, i1 - i0, ch });
                }
            }
            if (stop()) return 0;
        }
        // the biggest moves first; a token belongs to one move at most
        cands.sort ((p, q) -> Integer.compare (q[3], p[3]));
        ArrayList<int[]> accepted = new ArrayList<>();
        for (int[] c : cands)
        {
            boolean free = true;
            for (int q = 0; q < c[2] && free; ++q) free = moveA[c[0] + q] < 0 && moveB[c[1] + q] < 0;
            if (! free) continue;
            for (int q = 0; q < c[2]; ++q) { moveA[c[0] + q] = -2; moveB[c[1] + q] = -2; }
            accepted.add (c);
        }
        // number them in the order they appear in the new text
        accepted.sort ((p, q) -> Integer.compare (p[1], q[1]));
        for (int id = 0; id < accepted.size(); ++id)
        {
            int[] c = accepted.get (id);
            for (int q = 0; q < c[2]; ++q) { moveA[c[0] + q] = id; moveB[c[1] + q] = id; }
        }
        return accepted.size();
    }
}
