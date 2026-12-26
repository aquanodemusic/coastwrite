package app.coastwrite;

/** The two colour schemes: paper by day, deep water by night. */
final class Palette
{
    final boolean dark;
    final int background, text, hint, icon, divider, accent, selection, pressed;
    final int removed, added, moved;     // the compare view: text taken out, put in, moved

    private Palette (boolean dark, int background, int text, int hint, int icon, int divider,
                     int accent, int selection, int pressed, int removed, int added, int moved)
    {
        this.removed = removed;
        this.added = added;
        this.moved = moved;
        this.dark = dark;
        this.background = background;
        this.text = text;
        this.hint = hint;
        this.icon = icon;
        this.divider = divider;
        this.accent = accent;
        this.selection = selection;
        this.pressed = pressed;
    }

    static final Palette LIGHT = new Palette (false,
        0xFFFBFAF7, 0xFF22272B, 0xFFA3A9AE, 0xFF4A5560, 0xFFE6E2DA,
        0xFF2F7D8C, 0x552F7D8C, 0x14000000,
        0xFFC94C5A, 0xFF3D9A5F, 0xFF8466CC);

    static final Palette DARK = new Palette (true,
        0xFF1B1E21, 0xFFDCE1E4, 0xFF5E676E, 0xFFA9B3BC, 0xFF2B3035,
        0xFF5FB3C2, 0x665FB3C2, 0x1AFFFFFF,
        0xFFE57A86, 0xFF6CC48D, 0xFFAE96EE);

    /** colour c at alpha (0..255) */
    static int alpha (int c, int a) { return (c & 0x00FFFFFF) | (a << 24); }

    static Palette of (boolean dark) { return dark ? DARK : LIGHT; }
}
