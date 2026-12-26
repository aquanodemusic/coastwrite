package app.coastwrite;

import java.util.ArrayList;
import java.util.List;

/**
 * What Delta mode shows (DeltaTrack works it out): the stretches of the page
 * that are new (added) or came from somewhere else (moved), and notes at the
 * places where words were taken out - struck through - or moved away from.
 *
 * Pure Java (no Android), so it can be tested on its own.
 */
final class DeltaNotes
{
    static final int MAX_SHOWN = 480;      // longer removed text is shortened in the middle

    /** A note at char offset {@code at} of the page: text removed there (REMOVED) or moved away (MOVED_AWAY). */
    static final class Note
    {
        final int at, kind;
        final String shown;
        Note (int at, int kind, String shown) { this.at = at; this.kind = kind; this.shown = shown; }
        @Override public String toString() { return (kind == Differ.REMOVED ? "-" : "~") + at + "[" + shown + "]"; }
    }

    final List<Differ.Mark> marks = new ArrayList<>();   // in the page: ADDED / MOVED_HERE
    final List<Note> notes = new ArrayList<>();          // in order of place
    final List<int[]> changes = new ArrayList<>();       // {offset in the page, kind} for the scrollbar
    boolean identical;

    /** Removed text as the note shows it: spacing at its ends trimmed, a removed line break as ¶, very long text shortened. */
    static String shown (String s)
    {
        int a = 0, b = s.length();
        boolean nlBefore = false, nlAfter = false;
        while (a < b && Character.isWhitespace (s.charAt (a))) { nlBefore |= s.charAt (a) == '\n'; ++a; }
        while (b > a && Character.isWhitespace (s.charAt (b - 1))) { nlAfter |= s.charAt (b - 1) == '\n'; --b; }
        if (a == b) return nlBefore || nlAfter ? "¶" : "␣";
        String core = s.substring (a, b).replaceAll ("\n{3,}", "\n\n");
        if (core.length() > MAX_SHOWN)
        {
            int head = MAX_SHOWN * 3 / 4, tail = MAX_SHOWN - head;
            core = core.substring (0, cut (core, head, false)).trim() + " … " + core.substring (cut (core, core.length() - tail, true)).trim();
        }
        return (nlBefore ? "¶ " : "") + core + (nlAfter ? " ¶" : "");
    }

    /** A cut near i that doesn't split a word (or a surrogate pair). */
    private static int cut (String s, int i, boolean forward)
    {
        int j = i;
        for (int n = 0; n < 24 && j > 0 && j < s.length() && ! Character.isWhitespace (s.charAt (j)); ++n) j += forward ? 1 : -1;
        if (j <= 0 || j >= s.length() || ! Character.isWhitespace (s.charAt (j))) j = i;
        if (j > 0 && j < s.length() && Character.isLowSurrogate (s.charAt (j))) j += forward ? 1 : -1;
        return Math.max (0, Math.min (s.length(), j));
    }

    /** Where moved text used to be: ⇄ and its first few words. */
    static String excerpt (String s)
    {
        String t = s.trim().replace ('\n', ' ');
        String[] w = t.split ("\\s+");
        StringBuilder e = new StringBuilder ("⇄ ");
        for (int i = 0; i < w.length && i < 3; ++i) e.append (i > 0 ? " " : "").append (w[i]);
        String out = e.toString();
        if (out.length() > 30) out = out.substring (0, Character.isHighSurrogate (out.charAt (28)) ? 28 : 29).trim();
        return out + (w.length > 3 || out.length() < e.length() ? "…" : "");
    }
}
