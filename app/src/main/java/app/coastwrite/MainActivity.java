package app.coastwrite;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.database.Cursor;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.SubMenu;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Coastwrite - a minimal plain-text editor in the spirit of Coastline.
 *
 * One screen: a top bar (the file menu on the left, the file's name in the
 * middle, the settings menu on the right) over the page. Text is read and
 * written as UTF-8; a byte-order mark and Windows line endings are kept as
 * the file had them. Unsaved work survives the app being closed (a draft in
 * the app's own storage) and the last file opens again on the next start.
 */
public class MainActivity extends Activity
{
    // ---- settings ---------------------------------------------------------------------------------
    static final String[] FONT_NAMES    = { "Sans", "Sans Light", "Condensed", "Serif", "Monospace" };
    static final String[] FONT_FAMILIES = { "sans-serif", "sans-serif-light", "sans-serif-condensed", "serif", "monospace" };
    static final int[]    FONT_SIZES    = { 12, 14, 16, 18, 20, 22, 24, 28, 32 };
    static final float[]  LINE_SPACINGS = { 1.0f, 1.15f, 1.3f, 1.5f, 1.75f, 2.0f };
    static final String[] SPACING_NAMES = { "1.0", "1.15", "1.3", "1.5", "1.75", "2.0" };

    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final long AUTOSAVE_DELAY_MS = 1200;

    private static final int M_LOAD = 1, M_SAVE = 2, M_SAVE_AS = 3, M_QUIT = 4, M_CLOSE = 5, M_COMPARE = 6;
    private static final int G_FONT = 10, G_SIZE = 11, G_SPACING = 12;
    private static final int M_FONT = 100, M_SIZE = 200, M_SPACING = 300;
    private static final int M_AUTOSAVE = 400, M_DARK = 401, M_HIDDEN = 402;

    private SharedPreferences prefs;
    private Palette pal;

    private LinearLayout root;
    private View bar, rule;
    private ImageButton menuButton, undoButton, redoButton, searchButton, moreButton;
    private DeltaButton deltaButton;
    private TextView title;
    private FlingEditText editor;
    private ScrollThumb thumb;
    private LinearLayout split, editorPane;   // while comparing: [the other file | the page]
    private View splitRule;
    private TextView editorHead;

    // ---- compare ------------------------------------------------------------------------------------
    private ComparePanel compare;

    // ---- undo / redo, Delta mode ----------------------------------------------------------------
    private final UndoHistory history = new UndoHistory();
    private Delta delta;

    // ---- find -----------------------------------------------------------------------------------
    private static final int MAX_MARKS = 5000;      // matches marked on the page (all are counted)
    private LinearLayout findBar;
    private View findRule;
    private EditText query;
    private TextView findCount;
    private ImageButton replaceButton, prevButton, nextButton, closeButton;
    private String lastReplacement = "";              // what "Replace all…" offers again
    private final ArrayList<Integer> matches = new ArrayList<>();
    private int matchLen, current = -1;
    private final ArrayList<BackgroundColorSpan> marks = new ArrayList<>();
    private BackgroundColorSpan currentMark;
    private final Runnable research = () -> runSearch (false);

    // ---- the document -----------------------------------------------------------------------------
    private File file;            // what Save writes to, or
    private Uri uri;              // a document handed over by another app
    private String uriName;
    private boolean modified, loading, hadBom, crlf;

    private final Handler handler = new Handler (Looper.getMainLooper());
    private final Runnable autoSave = () -> { if (modified && canAutoSave()) save (true); };
    private Runnable afterPermission;
    private boolean quitting;

    // =============================================================================================
    @Override
    protected void onCreate (Bundle state)
    {
        super.onCreate (state);
        prefs = getSharedPreferences ("coastwrite", MODE_PRIVATE);
        if (! prefs.contains ("dark"))
        {
            boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            prefs.edit().putBoolean ("dark", night).apply();
        }
        pal = Palette.of (prefs.getBoolean ("dark", false));

        buildUi();
        applyTextSettings();
        applyPalette();

        if (! openFromIntent (getIntent()))
            restoreSession();
        if (! delta.tracking()) delta.startOver (Delta.UNTITLED, editor.getText().toString());
        boolean deltaOn = prefs.getBoolean ("delta", false);
        deltaButton.setOn (deltaOn);
        delta.setShown (deltaOn);
        updateUndoButtons();
    }

    private void buildUi()
    {
        root = new LinearLayout (this);
        root.setOrientation (LinearLayout.VERTICAL);

        // top bar: [menu]  name  [more]
        LinearLayout top = new LinearLayout (this);
        top.setOrientation (LinearLayout.HORIZONTAL);
        top.setGravity (Gravity.CENTER_VERTICAL);
        top.setPadding (dp (4), 0, dp (4), 0);
        bar = top;

        menuButton = barButton (R.drawable.ic_menu, "File");
        menuButton.setOnClickListener (v -> showFileMenu());
        top.addView (menuButton, new LinearLayout.LayoutParams (dp (48), dp (48)));

        title = new TextView (this);
        title.setGravity (Gravity.CENTER);
        title.setSingleLine (true);
        title.setEllipsize (TextUtils.TruncateAt.MIDDLE);
        title.setTextSize (17);
        title.setTypeface (Typeface.create ("sans-serif-medium", Typeface.NORMAL));
        title.setPadding (dp (8), 0, dp (8), 0);
        top.addView (title, new LinearLayout.LayoutParams (0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        undoButton = barButton (R.drawable.ic_undo, "Undo");
        undoButton.setOnClickListener (v -> undo());
        top.addView (undoButton, new LinearLayout.LayoutParams (dp (40), dp (48)));

        redoButton = barButton (R.drawable.ic_redo, "Redo");
        redoButton.setOnClickListener (v -> redo());
        top.addView (redoButton, new LinearLayout.LayoutParams (dp (40), dp (48)));

        deltaButton = new DeltaButton (this, new DeltaButton.Listener()
        {
            @Override public void toggle() { toggleDelta(); }
            @Override public void forget() { forgetDelta(); }
            @Override public void heldTooShort() { toast ("Hold “d” for 3 seconds to make Delta forget"); }
        });
        top.addView (deltaButton, new LinearLayout.LayoutParams (dp (44), dp (48)));

        searchButton = barButton (R.drawable.ic_search, "Find");
        searchButton.setOnClickListener (v -> { if (findBar.getVisibility() == View.VISIBLE) closeFind(); else openFind(); });
        top.addView (searchButton, new LinearLayout.LayoutParams (dp (44), dp (48)));

        moreButton = barButton (R.drawable.ic_more, "Settings");
        moreButton.setOnClickListener (v -> showSettingsMenu());
        top.addView (moreButton, new LinearLayout.LayoutParams (dp (48), dp (48)));

        root.addView (top, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, dp (56)));

        rule = new View (this);
        root.addView (rule, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, Math.max (1, dp (0.75f))));

        // the find bar (under the top bar, while finding): [ query ] 3 / 12  replace  ^  v  x
        findBar = new LinearLayout (this);
        findBar.setOrientation (LinearLayout.HORIZONTAL);
        findBar.setGravity (Gravity.CENTER_VERTICAL);
        findBar.setPadding (dp (16), 0, dp (4), 0);
        query = new EditText (this);
        query.setSingleLine (true);
        query.setBackground (null);
        query.setTextSize (16);
        query.setHint ("Find in text");
        query.setPadding (0, 0, dp (8), 0);
        query.setInputType (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        query.setImeOptions (EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        query.addTextChangedListener (new TextWatcher()
        {
            @Override public void beforeTextChanged (CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged (CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged (Editable s) { runSearch (true); }
        });
        query.setOnEditorActionListener ((v, action, ev) -> {
            boolean enter = ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER;
            if (action == EditorInfo.IME_ACTION_SEARCH || enter)
            {
                if (ev == null || ev.getAction() == KeyEvent.ACTION_DOWN)
                    step (ev != null && ev.isShiftPressed() ? -1 : 1);
                return true;
            }
            return false;
        });
        query.setOnKeyListener ((v, code, ev) -> {
            if (code == KeyEvent.KEYCODE_ESCAPE && ev.getAction() == KeyEvent.ACTION_UP) { closeFind(); return true; }
            return false;
        });
        findBar.addView (query, new LinearLayout.LayoutParams (0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        findCount = new TextView (this);
        findCount.setTextSize (13);
        findCount.setSingleLine (true);
        findCount.setPadding (dp (4), 0, dp (6), 0);
        findBar.addView (findCount, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        replaceButton = barButton (R.drawable.ic_replace, "Replace all…");
        replaceButton.setOnClickListener (v -> askReplaceAll());
        findBar.addView (replaceButton, new LinearLayout.LayoutParams (dp (44), dp (44)));
        prevButton = barButton (R.drawable.ic_prev, "Previous match");
        prevButton.setOnClickListener (v -> step (-1));
        findBar.addView (prevButton, new LinearLayout.LayoutParams (dp (44), dp (44)));
        nextButton = barButton (R.drawable.ic_next, "Next match");
        nextButton.setOnClickListener (v -> step (1));
        findBar.addView (nextButton, new LinearLayout.LayoutParams (dp (44), dp (44)));
        closeButton = barButton (R.drawable.ic_close, "Close find");
        closeButton.setOnClickListener (v -> closeFind());
        findBar.addView (closeButton, new LinearLayout.LayoutParams (dp (44), dp (44)));
        findBar.setVisibility (View.GONE);
        root.addView (findBar, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, dp (48)));
        findRule = new View (this);
        findRule.setVisibility (View.GONE);
        root.addView (findRule, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, Math.max (1, dp (0.75f))));

        // the page
        editor = new FlingEditText (this);
        editor.setBackground (null);
        editor.setGravity (Gravity.TOP | Gravity.START);
        editor.setPadding (dp (20), dp (14), dp (20), dp (14));
        editor.setInputType (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editor.setImeOptions (EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        editor.setHorizontallyScrolling (false);
        editor.setVerticalScrollBarEnabled (false);   // the page's own pill (ScrollThumb) instead
        editor.setHint ("Start writing…");
        editor.setSaveEnabled (false);       // the draft file keeps unsaved text, not the (size-limited) state bundle
        editor.addTextChangedListener (new TextWatcher()
        {
            private int changedFrom, changedTo;
            private String replaced = "";
            @Override public void beforeTextChanged (CharSequence s, int a, int b, int c)
            {
                replaced = loading || history.applying() ? "" : s.subSequence (a, a + b).toString();
                if (! loading && delta != null) delta.beforeChange (s, a, b);
            }
            @Override public void onTextChanged (CharSequence s, int a, int b, int c)
            {
                changedFrom = a;
                changedTo = a + c;
                if (! loading) history.record (a, replaced, s.subSequence (a, a + c).toString());
                if (! loading && delta != null) delta.afterChange (s, a, b, c);    // undo and redo too: Delta follows every change
                replaced = "";
            }
            @Override public void afterTextChanged (Editable s)
            {
                if (thumb != null) thumb.invalidate();   // the text's height may have changed
                if (! loading && changedTo > changedFrom) stripPastedColours (s, changedFrom, changedTo);
                if (compare != null) compare.editorChanged();
                if (undoButton != null) updateUndoButtons();
                if (findBar != null && findBar.getVisibility() == View.VISIBLE)
                {
                    handler.removeCallbacks (research);    // the matches follow the writing
                    handler.postDelayed (research, 300);
                }
                if (loading) return;
                if (! modified) setModified (true);
                if (canAutoSave())
                {
                    handler.removeCallbacks (autoSave);
                    handler.postDelayed (autoSave, AUTOSAVE_DELAY_MS);
                }
            }
        });
        // the page, with its scrollbar pill along the right edge
        FrameLayout page = new FrameLayout (this);
        page.addView (editor, new FrameLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        thumb = new ScrollThumb (this, editor);
        page.addView (thumb, new FrameLayout.LayoutParams (dp (28), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));
        editorPane = new LinearLayout (this);
        editorPane.setOrientation (LinearLayout.VERTICAL);
        editorHead = ComparePanel.head (this);          // the page's name, while comparing
        editorHead.setVisibility (View.GONE);
        editorPane.addView (editorHead, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        editorPane.addView (page, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // "Compare with…": its bar under the top bar, the other file (read-only) beside or above the page
        compare = new ComparePanel (this, pal, editor, thumb, editorHead, new ComparePanel.Host()
        {
            @Override public void closeCompare() { MainActivity.this.closeCompare(); }
            @Override public void sideBySideChanged (boolean on)
            {
                prefs.edit().putBoolean ("sideBySide", on).apply();
                layoutSplit (on);
            }
        });
        compare.setVisibility (View.GONE);
        root.addView (compare, 2, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Delta mode draws over the page; undo / redo also from the keyboard and the text menu
        delta = new Delta (this, pal, editor, thumb);
        editor.history = new FlingEditText.History()
        {
            @Override public void undo() { MainActivity.this.undo(); }
            @Override public void redo() { MainActivity.this.redo(); }
        };

        split = new LinearLayout (this);
        View otherPane = compare.otherPane();
        otherPane.setVisibility (View.GONE);
        split.addView (otherPane);
        splitRule = new View (this);
        splitRule.setVisibility (View.GONE);
        split.addView (splitRule);
        split.addView (editorPane);
        layoutSplit (false);
        root.addView (split, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView (root);

        // draw behind the system bars and keep clear of them (and the keyboard) ourselves
        if (Build.VERSION.SDK_INT >= 30)
        {
            getWindow().setDecorFitsSystemWindows (false);
            root.setOnApplyWindowInsetsListener ((v, insets) -> {
                Insets i = insets.getInsets (WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                v.setPadding (i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        }
    }

    private ImageButton barButton (int icon, String description)
    {
        ImageButton b = new ImageButton (this);
        b.setImageResource (icon);
        b.setContentDescription (description);
        b.setBackground (ripple (this, true));
        b.setScaleType (android.widget.ImageView.ScaleType.CENTER);
        return b;
    }

    // ---- look ---------------------------------------------------------------------------------------
    private void applyTextSettings()
    {
        int font = clamp (prefs.getInt ("font", 0), 0, FONT_FAMILIES.length - 1);
        editor.setTypeface (Typeface.create (FONT_FAMILIES[font], Typeface.NORMAL));
        editor.setTextSize (TypedValue.COMPLEX_UNIT_SP, prefs.getInt ("size", 16));
        editor.setLineSpacing (0, prefs.getFloat ("spacing", 1.3f));
        if (compare != null)
            compare.setTextStyle (Typeface.create (FONT_FAMILIES[font], Typeface.NORMAL), prefs.getInt ("size", 16), prefs.getFloat ("spacing", 1.3f));
        if (delta != null)
            delta.setTextStyle (Typeface.create (FONT_FAMILIES[font], Typeface.NORMAL), editor.getTextSize());
    }

    private void applyPalette()
    {
        root.setBackgroundColor (pal.background);
        getWindow().getDecorView().setBackgroundColor (pal.background);
        bar.setBackgroundColor (pal.background);
        rule.setBackgroundColor (pal.divider);
        title.setTextColor (pal.text);
        for (ImageButton b : new ImageButton[] { menuButton, undoButton, redoButton, searchButton, moreButton, replaceButton, prevButton, nextButton, closeButton })
        {
            b.setColorFilter (pal.icon);
            b.setBackground (ripple (this, true));
        }
        deltaButton.setPalette (pal);
        delta.applyPalette (pal);
        findBar.setBackgroundColor (pal.background);
        findRule.setBackgroundColor (pal.divider);
        query.setTextColor (pal.text);
        query.setHintTextColor (pal.hint);
        query.setHighlightColor (pal.selection);
        findCount.setTextColor (pal.hint);
        editor.setTextColor (pal.text);
        editor.setHintTextColor (pal.hint);
        editor.setHighlightColor (pal.selection);
        thumb.setColour (pal.accent);
        compare.applyPalette (pal);
        editorPane.setBackgroundColor (pal.background);
        splitRule.setBackgroundColor (pal.divider);
        if (Build.VERSION.SDK_INT >= 29)
        {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setColor (pal.accent);
            cursor.setSize (dp (2), 1);
            editor.setTextCursorDrawable (cursor);
            tint (editor.getTextSelectHandle());
            tint (editor.getTextSelectHandleLeft());
            tint (editor.getTextSelectHandleRight());
            GradientDrawable qc = new GradientDrawable();
            qc.setColor (pal.accent);
            qc.setSize (dp (2), 1);
            query.setTextCursorDrawable (qc);
        }
        if (findBar.getVisibility() == View.VISIBLE) runSearch (false);   // the marks in the new colours
        updateTitle();

        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30)
        {
            w.setStatusBarColor (0);
            w.setNavigationBarColor (0);
            w.setNavigationBarContrastEnforced (false);
            WindowInsetsController c = w.getInsetsController();
            if (c != null)
            {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance (pal.dark ? 0 : light, light);
            }
        }
        else
        {
            w.setStatusBarColor (pal.background);
            w.setNavigationBarColor (pal.background);
            int flags = w.getDecorView().getSystemUiVisibility();
            int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | (Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
            w.getDecorView().setSystemUiVisibility (pal.dark ? flags & ~light : flags | light);
        }
    }

    /** Text copied from a marked place (find, compare) and pasted back brings its colours along: not wanted. */
    private void stripPastedColours (Editable s, int from, int to)
    {
        for (Object o : s.getSpans (from, to, android.text.style.CharacterStyle.class))
        {
            if (! (o instanceof BackgroundColorSpan || o instanceof ForegroundColorSpan || o instanceof android.text.style.StrikethroughSpan)) continue;
            if (o == currentMark || marks.contains (o) || (compare != null && compare.owns (o)) || (delta != null && delta.owns (o))) continue;
            s.removeSpan (o);
        }
    }

    private void tint (Drawable d)
    {
        if (d != null) d.setTint (pal.accent);
    }

    static Drawable ripple (Context c, boolean borderless)
    {
        TypedArray a = c.obtainStyledAttributes (new int[] {
            borderless ? android.R.attr.selectableItemBackgroundBorderless : android.R.attr.selectableItemBackground });
        Drawable d = a.getDrawable (0);
        a.recycle();
        return d;
    }

    static int dialogTheme (Palette p)
    {
        return p.dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert;
    }

    static void tintButtonsOnShow (AlertDialog d, Palette p)
    {
        d.setOnShowListener (x -> {
            for (int which : new int[] { AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL })
            {
                Button b = d.getButton (which);
                if (b != null) b.setTextColor (p.accent);
            }
        });
    }

    private Context menuContext()
    {
        return new ContextThemeWrapper (this, pal.dark ? android.R.style.Theme_Material : android.R.style.Theme_Material_Light);
    }

    private void updateTitle()
    {
        String name = file != null ? file.getName() : uri != null ? uriName : "Untitled";
        SpannableStringBuilder s = new SpannableStringBuilder (name);
        if (modified)
        {
            int at = s.length();
            s.append ("  •");
            s.setSpan (new ForegroundColorSpan (pal.accent), at, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        title.setText (s);
    }

    private void setModified (boolean m)
    {
        modified = m;
        updateTitle();
    }

    // ---- menus --------------------------------------------------------------------------------------
    private void showFileMenu()
    {
        PopupMenu pm = new PopupMenu (menuContext(), menuButton, Gravity.START);
        Menu m = pm.getMenu();
        m.add (0, M_LOAD, 0, "Load file");
        m.add (0, M_SAVE, 1, "Save");
        m.add (0, M_SAVE_AS, 2, "Save as…");
        m.add (0, M_COMPARE, 3, "Compare with…");
        m.add (0, M_CLOSE, 4, "Close file");
        m.add (0, M_QUIT, 5, "Quit");
        pm.setOnMenuItemClickListener (item -> {
            switch (item.getItemId())
            {
                case M_LOAD:    loadFile(); return true;
                case M_SAVE:    save (false); return true;
                case M_SAVE_AS: saveAs (null); return true;
                case M_COMPARE: compareWith(); return true;
                case M_CLOSE:   closeFile(); return true;
                case M_QUIT:    quit(); return true;
            }
            return false;
        });
        pm.show();
    }

    private void showSettingsMenu()
    {
        PopupMenu pm = new PopupMenu (menuContext(), moreButton, Gravity.END);
        Menu m = pm.getMenu();

        SubMenu font = m.addSubMenu (0, 0, 0, "Font");
        for (int i = 0; i < FONT_NAMES.length; ++i)
            font.add (G_FONT, M_FONT + i, i, FONT_NAMES[i]).setChecked (i == prefs.getInt ("font", 0));
        font.setGroupCheckable (G_FONT, true, true);

        SubMenu size = m.addSubMenu (0, 0, 1, "Font size");
        for (int i = 0; i < FONT_SIZES.length; ++i)
            size.add (G_SIZE, M_SIZE + i, i, FONT_SIZES[i] + " sp").setChecked (FONT_SIZES[i] == prefs.getInt ("size", 16));
        size.setGroupCheckable (G_SIZE, true, true);

        SubMenu spacing = m.addSubMenu (0, 0, 2, "Line spacing");
        float current = prefs.getFloat ("spacing", 1.3f);
        for (int i = 0; i < LINE_SPACINGS.length; ++i)
            spacing.add (G_SPACING, M_SPACING + i, i, SPACING_NAMES[i])
                   .setChecked (Math.abs (LINE_SPACINGS[i] - current) < 0.01f);
        spacing.setGroupCheckable (G_SPACING, true, true);

        m.add (0, M_AUTOSAVE, 3, "Auto save").setCheckable (true).setChecked (prefs.getBoolean ("autosave", false));
        m.add (0, M_DARK, 4, "Dark mode").setCheckable (true).setChecked (pal.dark);
        m.add (0, M_HIDDEN, 5, "Show hidden files").setCheckable (true).setChecked (prefs.getBoolean ("hidden", false));

        pm.setOnMenuItemClickListener (this::onSetting);
        pm.show();
    }

    private boolean onSetting (MenuItem item)
    {
        int id = item.getItemId();
        if (id >= M_FONT && id < M_FONT + FONT_NAMES.length)
            prefs.edit().putInt ("font", id - M_FONT).apply();
        else if (id >= M_SIZE && id < M_SIZE + FONT_SIZES.length)
            prefs.edit().putInt ("size", FONT_SIZES[id - M_SIZE]).apply();
        else if (id >= M_SPACING && id < M_SPACING + LINE_SPACINGS.length)
            prefs.edit().putFloat ("spacing", LINE_SPACINGS[id - M_SPACING]).apply();
        else if (id == M_AUTOSAVE)
        {
            boolean on = ! prefs.getBoolean ("autosave", false);
            prefs.edit().putBoolean ("autosave", on).apply();
            if (on && ! hasDocument())
                toast ("Auto save starts once the file has been saved");
            else if (on && modified)
                save (true);
            else
                toast (on ? "Auto save on" : "Auto save off");
        }
        else if (id == M_DARK)
        {
            boolean dark = ! pal.dark;
            prefs.edit().putBoolean ("dark", dark).apply();
            pal = Palette.of (dark);
            applyPalette();
        }
        else if (id == M_HIDDEN)
        {
            boolean on = ! prefs.getBoolean ("hidden", false);
            prefs.edit().putBoolean ("hidden", on).apply();
            toast (on ? "Hidden files are shown" : "Hidden files are hidden");
        }
        else
            return false;
        applyTextSettings();
        return true;
    }

    // ---- file actions -------------------------------------------------------------------------------
    private boolean hasDocument() { return file != null || uri != null; }

    private boolean canAutoSave() { return prefs.getBoolean ("autosave", false) && hasDocument(); }

    private File startFolder()
    {
        if (file != null && file.getParentFile() != null) return file.getParentFile();
        String last = prefs.getString ("lastDir", null);
        if (last != null) return new File (last);
        File docs = Environment.getExternalStoragePublicDirectory (Environment.DIRECTORY_DOCUMENTS);
        return docs.isDirectory() ? docs : Environment.getExternalStorageDirectory();
    }

    private void loadFile()
    {
        whenSafeToLeave (() -> withStorage (() ->
            FileBrowser.show (this, pal, prefs.getBoolean ("hidden", false), FileBrowser.Mode.OPEN, startFolder(), "",
                              (f, folder) -> { rememberFolder (folder); openFile (f); })));
    }

    /** Close file: back to an empty, untitled page (asks first when there are unsaved changes). */
    private void closeFile()
    {
        if (! hasDocument() && ! modified) return;     // nothing loaded: nothing to close
        whenSafeToLeave (() -> {
            delta.close();                  // Delta ends for this file (its memory only; the file stays)
            file = null;
            uri = null;
            uriName = null;
            hadBom = false;
            crlf = false;
            showText ("");
            delta.startOver (Delta.UNTITLED, "");
            rememberDocument();
            updateTitle();
        });
    }

    /** What Delta remembers the open document by: its place in storage. */
    private String documentKey()
    {
        if (file != null) return "file:" + file.getAbsolutePath();
        if (uri != null) return "uri:" + uri;
        return Delta.UNTITLED;
    }

    // ---- compare ------------------------------------------------------------------------------------
    private boolean comparing() { return compare.active(); }

    /** Compare with…: the open text (as it is now, saved or not) against a file picked in the browser. */
    private void compareWith()
    {
        withStorage (() ->
            FileBrowser.show (this, pal, prefs.getBoolean ("hidden", false), FileBrowser.Mode.OPEN, startFolder(), "",
                              "Compare with…", (f, folder) -> {
                                  rememberFolder (folder);
                                  try (InputStream in = new FileInputStream (f))
                                  {
                                      String other = decodeText (readAll (in));
                                      String mine = file != null ? file.getName() : uri != null ? uriName : "Untitled";
                                      String theirs = f.equals (file) ? f.getName() + " (as saved)" : f.getName();
                                      openCompare (theirs, other, mine);
                                  }
                                  catch (IOException | OutOfMemoryError e)
                                  {
                                      error ("Couldn't open " + f.getName(), e);
                                  }
                              }));
    }

    private void openCompare (String otherName, String otherText, String openName)
    {
        editor.stopFling();
        boolean wide = getResources().getConfiguration().screenWidthDp >= 600;
        boolean sideBySide = prefs.getBoolean ("sideBySide", wide);
        compare.setSideBySide (sideBySide);
        layoutSplit (sideBySide);
        delta.setPaused (true);             // the comparison has the page's colours meanwhile
        compare.setVisibility (View.VISIBLE);
        compare.otherPane().setVisibility (View.VISIBLE);
        splitRule.setVisibility (View.VISIBLE);
        editorHead.setVisibility (View.VISIBLE);
        compare.start (otherName, otherText, openName);
    }

    private void closeCompare()
    {
        if (! comparing()) return;
        compare.stop();
        compare.setVisibility (View.GONE);
        compare.otherPane().setVisibility (View.GONE);
        splitRule.setVisibility (View.GONE);
        editorHead.setVisibility (View.GONE);
        delta.setPaused (false);
    }

    /** The other file beside the page (side by side) or above it. */
    private void layoutSplit (boolean sideBySide)
    {
        split.setOrientation (sideBySide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        int rule = Math.max (1, dp (0.75f));
        for (View v : new View[] { compare.otherPane(), editorPane })
            v.setLayoutParams (sideBySide ? new LinearLayout.LayoutParams (0, ViewGroup.LayoutParams.MATCH_PARENT, 1)
                                          : new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        splitRule.setLayoutParams (sideBySide ? new LinearLayout.LayoutParams (rule, ViewGroup.LayoutParams.MATCH_PARENT)
                                              : new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, rule));
    }

    /** Save: straight into the open file; a file that was never saved asks where. */
    private void save (boolean quiet)
    {
        handler.removeCallbacks (autoSave);
        if (file != null)
        {
            if (writeFile (file, quiet)) saved (quiet);
        }
        else if (uri != null)
        {
            if (writeUri (uri)) saved (quiet);
            else if (! quiet) { toast ("This document can't be written back - choose where to save it"); saveAs (null); }
        }
        else if (! quiet)
            saveAs (null);
    }

    private void saveAs (Runnable then)
    {
        String suggested = file != null ? file.getName() : uri != null && uriName != null ? uriName : "Untitled.txt";
        withStorage (() ->
            FileBrowser.show (this, pal, prefs.getBoolean ("hidden", false), FileBrowser.Mode.SAVE, startFolder(), suggested,
                              (f, folder) -> {
                                  rememberFolder (folder);
                                  if (writeFile (f, false))
                                  {
                                      file = f;
                                      uri = null;
                                      delta.movedTo (documentKey());
                                      saved (false);
                                      if (then != null) then.run();
                                  }
                              }));
    }

    private void saved (boolean quiet)
    {
        history.markSaved();
        setModified (false);
        clearDraft();
        rememberDocument();
        if (! quiet) toast ("Saved " + (file != null ? file.getName() : uriName));
    }

    private void quit()
    {
        whenSafeToLeave (() -> {
            quitting = true;
            clearDraft();
            finishAndRemoveTask();
        });
    }

    /** Runs next once nothing unsaved would be lost: asks Save / Discard / Cancel when there is. */
    private void whenSafeToLeave (Runnable next)
    {
        if (! modified) { next.run(); return; }
        if (canAutoSave())
        {
            save (true);
            if (! modified) { next.run(); return; }
        }
        String name = file != null ? file.getName() : uri != null ? uriName : "this text";
        AlertDialog d = new AlertDialog.Builder (this, dialogTheme (pal))
            .setTitle ("Unsaved changes")
            .setMessage ("Save the changes to " + name + "?")
            .setPositiveButton ("Save", (x, w) -> {
                if (hasDocument())
                {
                    save (false);
                    if (! modified) next.run();
                }
                else
                    saveAs (next);
            })
            .setNeutralButton ("Discard", (x, w) -> { setModified (false); clearDraft(); next.run(); })
            .setNegativeButton ("Cancel", null)
            .create();
        tintButtonsOnShow (d, pal);
        d.show();
    }

    // ---- reading and writing ----------------------------------------------------------------------
    private void openFile (File f)
    {
        try (InputStream in = new FileInputStream (f))
        {
            String text = decode (readAll (in));
            file = f;
            uri = null;
            showText (text);
            delta.open (documentKey(), text);
            rememberDocument();
        }
        catch (IOException | OutOfMemoryError e)
        {
            error ("Couldn't open " + f.getName(), e);
        }
    }

    private void openUri (Uri u)
    {
        try (InputStream in = getContentResolver().openInputStream (u))
        {
            if (in == null) throw new IOException ("no data");
            String text = decode (readAll (in));
            try { getContentResolver().takePersistableUriPermission (u, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); }
            catch (SecurityException ignored) {}
            uri = u;
            uriName = displayName (u);
            file = null;
            showText (text);
            delta.open (documentKey(), text);
            rememberDocument();
        }
        catch (IOException | SecurityException | OutOfMemoryError e)
        {
            error ("Couldn't open this document", e);
        }
    }

    private void showText (String text)
    {
        handler.removeCallbacks (autoSave);
        closeCompare();
        clearMarks();
        delta.beforeNewText();
        loading = true;
        editor.setText (text);
        editor.setSelection (0);
        editor.scrollTo (0, 0);
        loading = false;
        history.clear();
        updateUndoButtons();
        setModified (false);
        clearDraft();
    }

    private static byte[] readAll (InputStream in) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        for (int n; (n = in.read (buf)) > 0; )
        {
            out.write (buf, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException ("the file is larger than 16 MB");
        }
        return out.toByteArray();
    }

    private String decode (byte[] b)
    {
        hadBom = b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF;
        String s = new String (b, hadBom ? 3 : 0, b.length - (hadBom ? 3 : 0), StandardCharsets.UTF_8);
        crlf = s.contains ("\r\n");
        return crlf ? s.replace ("\r\n", "\n") : s;
    }

    /** UTF-8 text without a byte-order mark, with \n line endings (for comparing; the open file's settings stay). */
    private static String decodeText (byte[] b)
    {
        boolean bom = b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF;
        String s = new String (b, bom ? 3 : 0, b.length - (bom ? 3 : 0), StandardCharsets.UTF_8);
        return s.contains ("\r\n") ? s.replace ("\r\n", "\n") : s;
    }

    private byte[] encode()
    {
        String s = editor.getText().toString();
        if (crlf) s = s.replace ("\n", "\r\n");
        byte[] body = s.getBytes (StandardCharsets.UTF_8);
        if (! hadBom) return body;
        byte[] out = new byte[body.length + 3];
        out[0] = (byte) 0xEF; out[1] = (byte) 0xBB; out[2] = (byte) 0xBF;
        System.arraycopy (body, 0, out, 3, body.length);
        return out;
    }

    private boolean writeFile (File f, boolean quiet)
    {
        try (FileOutputStream out = new FileOutputStream (f, false))
        {
            out.write (encode());
            out.getFD().sync();
            return true;
        }
        catch (IOException | SecurityException e)
        {
            if (! quiet) error ("Couldn't save " + f.getName(), e);
            else toast ("Auto save failed: " + e.getMessage());
            return false;
        }
    }

    private boolean writeUri (Uri u)
    {
        try (OutputStream out = getContentResolver().openOutputStream (u, "wt"))
        {
            if (out == null) return false;
            out.write (encode());
            return true;
        }
        catch (IOException | SecurityException | IllegalArgumentException e)
        {
            return false;
        }
    }

    private String displayName (Uri u)
    {
        try (Cursor c = getContentResolver().query (u, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null))
        {
            if (c != null && c.moveToFirst() && ! c.isNull (0)) return c.getString (0);
        }
        catch (RuntimeException ignored) {}
        String last = u.getLastPathSegment();
        return last != null ? last : "Document";
    }

    // ---- session: the last file, and unsaved text as a draft ---------------------------------------
    private File draftFile() { return new File (getFilesDir(), "draft.txt"); }

    private void rememberFolder (File folder)
    {
        if (folder != null) prefs.edit().putString ("lastDir", folder.getAbsolutePath()).apply();
    }

    private void rememberDocument()
    {
        prefs.edit()
             .putString ("lastFile", file != null ? file.getAbsolutePath() : null)
             .putString ("lastUri", uri != null ? uri.toString() : null)
             .putBoolean ("bom", hadBom)
             .putBoolean ("crlf", crlf)
             .apply();
    }

    private void writeDraft()
    {
        try (FileOutputStream out = new FileOutputStream (draftFile()))
        {
            out.write (editor.getText().toString().getBytes (StandardCharsets.UTF_8));
            rememberDocument();
            prefs.edit().putBoolean ("draft", true).apply();
        }
        catch (IOException ignored) {}
    }

    private void clearDraft()
    {
        if (prefs.getBoolean ("draft", false))
        {
            prefs.edit().putBoolean ("draft", false).apply();
            //noinspection ResultOfMethodCallIgnored
            draftFile().delete();
        }
    }

    private void restoreSession()
    {
        String lastFile = prefs.getString ("lastFile", null);
        String lastUri = prefs.getString ("lastUri", null);
        if (prefs.getBoolean ("draft", false) && draftFile().exists())
        {
            try (InputStream in = new FileInputStream (draftFile()))
            {
                String text = new String (readAll (in), StandardCharsets.UTF_8);
                file = lastFile != null ? new File (lastFile) : null;
                uri = file == null && lastUri != null ? Uri.parse (lastUri) : null;
                uriName = uri != null ? displayName (uri) : null;
                hadBom = prefs.getBoolean ("bom", false);
                crlf = prefs.getBoolean ("crlf", false);
                delta.beforeNewText();
                loading = true;
                editor.setText (text);
                editor.setSelection (text.length());
                loading = false;
                history.clear();
                history.markUnsaved();
                updateUndoButtons();
                setModified (true);
                // Delta carries on; if it never saw this file, it starts from the file as saved
                String key = documentKey();
                if (delta.remembers (key)) delta.open (key, text);
                else
                {
                    String saved = savedText();
                    delta.open (key, saved != null ? saved : hasDocument() ? text : "", text);
                }
                return;
            }
            catch (IOException | OutOfMemoryError ignored) {}
        }
        if (lastFile != null && new File (lastFile).canRead())
            openFile (new File (lastFile));
        else if (lastUri != null)
        {
            Uri u = Uri.parse (lastUri);
            boolean granted = false;
            for (android.content.UriPermission p : getContentResolver().getPersistedUriPermissions())
                granted |= p.getUri().equals (u);
            if (granted) openUri (u);
        }
        if (! hasDocument()) delta.startOver (Delta.UNTITLED, editor.getText().toString());
        updateTitle();
    }

    /** The open document as it is saved (null: can't be read). */
    private String savedText()
    {
        try (InputStream in = file != null ? new FileInputStream (file) : uri != null ? getContentResolver().openInputStream (uri) : null)
        {
            return in != null ? decodeText (readAll (in)) : null;
        }
        catch (IOException | SecurityException | OutOfMemoryError e)
        {
            return null;
        }
    }

    @Override
    protected void onPause()
    {
        super.onPause();
        handler.removeCallbacks (autoSave);
        delta.saveNow();                     // Delta's record of the writing, so it carries on next time
        if (quitting) return;
        if (modified)
        {
            if (canAutoSave()) save (true);
            if (modified) writeDraft();
        }
    }

    // ---- intents: "open with" ---------------------------------------------------------------------
    private boolean openFromIntent (Intent intent)
    {
        if (intent == null || intent.getData() == null) return false;
        String action = intent.getAction();
        if (! Intent.ACTION_VIEW.equals (action) && ! Intent.ACTION_EDIT.equals (action)) return false;
        Uri u = intent.getData();
        if ("file".equals (u.getScheme()) && u.getPath() != null)
            withStorage (() -> openFile (new File (u.getPath())));
        else
            openUri (u);
        return true;
    }

    @Override
    protected void onNewIntent (Intent intent)
    {
        super.onNewIntent (intent);
        if (intent.getData() != null)
            whenSafeToLeave (() -> openFromIntent (intent));
    }

    // ---- storage permission -------------------------------------------------------------------------
    private boolean hasStorage()
    {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission (Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void withStorage (Runnable r)
    {
        if (hasStorage()) { r.run(); return; }
        afterPermission = r;
        if (Build.VERSION.SDK_INT >= 30)
        {
            AlertDialog d = new AlertDialog.Builder (this, dialogTheme (pal))
                .setTitle ("Access to your files")
                .setMessage ("To load and save text files anywhere on this device, Coastwrite needs the \"All files access\" permission. Turn it on in the next screen, then come back.")
                .setPositiveButton ("Continue", (x, w) -> {
                    try
                    {
                        startActivity (new Intent (Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                                   Uri.parse ("package:" + getPackageName())));
                    }
                    catch (ActivityNotFoundException e)
                    {
                        startActivity (new Intent (Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                })
                .setNegativeButton ("Not now", (x, w) -> afterPermission = null)
                .create();
            tintButtonsOnShow (d, pal);
            d.show();
        }
        else
            requestPermissions (new String[] { Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE }, 1);
    }

    @Override
    public void onRequestPermissionsResult (int code, String[] permissions, int[] results)
    {
        super.onRequestPermissionsResult (code, permissions, results);
        Runnable r = afterPermission;
        afterPermission = null;
        if (r != null && hasStorage()) r.run();
        else if (r != null) toast ("Coastwrite can't reach your files without the storage permission");
    }

    @Override
    protected void onResume()
    {
        super.onResume();
        if (Build.VERSION.SDK_INT >= 30 && afterPermission != null)
        {
            Runnable r = afterPermission;
            afterPermission = null;
            if (hasStorage()) handler.post (r);
        }
    }

    // ---- find -------------------------------------------------------------------------------------
    private void openFind()
    {
        editor.stopFling();
        boolean wasOpen = findBar.getVisibility() == View.VISIBLE;
        findBar.setVisibility (View.VISIBLE);
        findRule.setVisibility (View.VISIBLE);
        // a selection (on one line) is what is looked for
        int a = Math.min (editor.getSelectionStart(), editor.getSelectionEnd());
        int b = Math.max (editor.getSelectionStart(), editor.getSelectionEnd());
        if (a >= 0 && b > a && b - a <= 200)
        {
            String sel = editor.getText().subSequence (a, b).toString();
            if (sel.indexOf ('\n') < 0) query.setText (sel);
        }
        query.requestFocus();
        query.selectAll();
        InputMethodManager imm = (InputMethodManager) getSystemService (INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput (query, InputMethodManager.SHOW_IMPLICIT);
        if (wasOpen || query.length() > 0) runSearch (true);
    }

    private void closeFind()
    {
        handler.removeCallbacks (research);
        int at = current >= 0 && current < matches.size() ? matches.get (current) : -1;
        clearMarks();
        findBar.setVisibility (View.GONE);
        findRule.setVisibility (View.GONE);
        editor.requestFocus();
        // the cursor goes to the match last shown (selected), so writing carries on from there
        if (at >= 0 && at + matchLen <= editor.length())
            editor.setSelection (at, at + matchLen);
        InputMethodManager imm = (InputMethodManager) getSystemService (INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow (query.getWindowToken(), 0);
    }

    @Override
    public void onBackPressed()
    {
        if (findBar.getVisibility() == View.VISIBLE) { closeFind(); return; }
        if (comparing()) { closeCompare(); return; }
        super.onBackPressed();
    }

    private void clearMarks()
    {
        Editable t = editor.getText();
        for (BackgroundColorSpan m : marks) t.removeSpan (m);
        marks.clear();
        if (currentMark != null) t.removeSpan (currentMark);
        currentMark = null;
        matches.clear();
        current = -1;
    }

    /** Every place the query occurs (ignoring case), marked; jump = show the first from the cursor on. */
    private void runSearch (boolean jump)
    {
        handler.removeCallbacks (research);
        int keepAt = current >= 0 && current < matches.size() ? matches.get (current) : -1;
        clearMarks();
        String q = query.getText().toString();
        matchLen = q.length();
        if (q.isEmpty()) { findCount.setText (""); return; }

        matches.addAll (findAll (editor.getText().toString(), q));

        if (matches.isEmpty()) { findCount.setText ("No matches"); return; }
        Editable t = editor.getText();
        int soft = (pal.accent & 0x00FFFFFF) | (pal.dark ? 0x40000000 : 0x30000000);
        for (int k = 0; k < matches.size() && k < MAX_MARKS; ++k)
        {
            BackgroundColorSpan m = new BackgroundColorSpan (soft);
            t.setSpan (m, matches.get (k), matches.get (k) + matchLen, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            marks.add (m);
        }

        // the match to show: the one kept (writing on), else the first at or after the cursor
        int from = keepAt >= 0 && ! jump ? keepAt : Math.min (editor.getSelectionStart(), editor.getSelectionEnd());
        int pick = 0;
        for (int k = 0; k < matches.size(); ++k)
            if (matches.get (k) >= Math.max (0, from)) { pick = k; break; }
        show (pick, jump);
    }

    private void step (int dir)
    {
        if (matches.isEmpty()) { runSearch (true); if (matches.isEmpty()) return; }
        int n = matches.size();
        show (((current + dir) % n + n) % n, true);
    }

    private void show (int k, boolean scroll)
    {
        current = k;
        Editable t = editor.getText();
        if (currentMark != null) t.removeSpan (currentMark);
        int at = matches.get (k);
        currentMark = new BackgroundColorSpan ((pal.accent & 0x00FFFFFF) | (pal.dark ? 0xA0000000 : 0x80000000));
        t.setSpan (currentMark, at, at + matchLen, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        findCount.setText ((k + 1) + " / " + matches.size());
        if (scroll) scrollToOffset (at);
    }

    /** Where q occurs in text, ignoring case, without overlaps. */
    private static ArrayList<Integer> findAll (String text, String q)
    {
        ArrayList<Integer> found = new ArrayList<>();
        if (q.isEmpty()) return found;
        String lt = text.toLowerCase (Locale.ROOT), lq = q.toLowerCase (Locale.ROOT);
        if (lt.length() == text.length() && lq.length() == q.length())
        {
            for (int i = lt.indexOf (lq); i >= 0; i = lt.indexOf (lq, i + Math.max (1, lq.length())))
                found.add (i);
        }
        else   // a rare letter whose lower case is longer: compare in place
        {
            for (int i = 0; i + q.length() <= text.length(); ++i)
                if (text.regionMatches (true, i, q, 0, q.length())) { found.add (i); i += q.length() - 1; }
        }
        return found;
    }

    // ---- replace all ----------------------------------------------------------------------------
    /** Replace all…: asks what every match of the find bar's text becomes, then changes them all at once. */
    private void askReplaceAll()
    {
        String q = query.getText().toString();
        if (q.isEmpty()) { toast ("Type what to find first"); query.requestFocus(); return; }
        int n = findAll (editor.getText().toString(), q).size();
        if (n == 0) { toast ("No matches to replace"); return; }

        final EditText field = new EditText (this);
        field.setSingleLine (true);
        field.setHint ("Replace with (empty removes it)");
        field.setText (lastReplacement);
        field.selectAll();
        field.setTextColor (pal.text);
        field.setHintTextColor (pal.hint);
        field.setHighlightColor (pal.selection);
        field.setInputType (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions (EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        if (field.getBackground() != null) field.getBackground().setTint (pal.accent);
        LinearLayout wrap = new LinearLayout (this);
        wrap.setPadding (dp (20), dp (8), dp (20), 0);
        wrap.addView (field, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        String shown = q.length() > 40 ? q.substring (0, 39) + "…" : q;
        AlertDialog d = new AlertDialog.Builder (this, dialogTheme (pal))
            .setTitle ("Replace all")
            .setMessage ((n == 1 ? "Replace the 1 occurrence" : "Replace all " + n + " occurrences") + " of “" + shown + "” with:")
            .setView (wrap)
            .setPositiveButton ("Replace all", (x, w) -> replaceAll (q, field.getText().toString()))
            .setNegativeButton ("Cancel", null)
            .create();
        field.setOnEditorActionListener ((v, action, ev) -> {
            boolean enter = ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER;
            if (action == EditorInfo.IME_ACTION_DONE || enter)
            {
                if (ev == null || ev.getAction() == KeyEvent.ACTION_DOWN)
                {
                    d.dismiss();
                    replaceAll (q, field.getText().toString());
                }
                return true;
            }
            return false;
        });
        tintButtonsOnShow (d, pal);
        if (d.getWindow() != null)
            d.getWindow().setSoftInputMode (android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
        field.requestFocus();
    }

    /** Every match of q (ignoring case, as marked) becomes with, in one change; the view stays on the same words. */
    private void replaceAll (String q, String with)
    {
        lastReplacement = with;
        handler.removeCallbacks (research);
        clearMarks();
        editor.stopFling();

        Editable t = editor.getText();
        String text = t.toString();
        ArrayList<Integer> found = findAll (text, q);   // afresh: the text may have changed meanwhile
        if (found.isEmpty()) { toast ("No matches to replace"); runSearch (false); return; }

        int len = q.length(), repLen = with.length();
        int first = found.get (0), end = found.get (found.size() - 1) + len;
        StringBuilder mid = new StringBuilder (Math.max (16, end - first + found.size() * Math.max (0, repLen - len)));
        int at = first, changed = 0;
        for (int i : found)
        {
            mid.append (text, at, i).append (with);
            if (repLen != len || ! text.regionMatches (i, with, 0, len)) ++changed;
            at = i + len;
        }
        if (changed == 0) { toast ("Nothing to change - it already reads “" + with + "” everywhere"); runSearch (false); return; }

        // keep the cursor and the top of the view on the same words
        int selA = mapOffset (editor.getSelectionStart(), found, len, repLen);
        int selB = mapOffset (editor.getSelectionEnd(), found, len, repLen);
        android.text.Layout lay = editor.getLayout();
        int pad = editor.getTotalPaddingTop(), y = editor.getScrollY();
        int anchor = -1, within = 0;
        if (lay != null)
        {
            int line = lay.getLineForVertical (Math.max (0, y - pad));
            anchor = mapOffset (lay.getLineStart (line), found, len, repLen);
            within = y - (lay.getLineTop (line) + pad);
        }

        t.replace (first, end, mid);          // one edit: marks the file changed, auto save and compare follow
        int max = editor.length();
        editor.setSelection (clamp (selA, 0, max), clamp (selB, 0, max));
        final int anchorAt = anchor, offset = within;
        editor.post (() -> {
            android.text.Layout l = editor.getLayout();
            if (l != null && anchorAt >= 0)
            {
                int line = l.getLineForOffset (Math.min (anchorAt, editor.length()));
                editor.scrollTo (0, clamp (l.getLineTop (line) + editor.getTotalPaddingTop() + offset, 0, editor.maxScrollY()));
            }
            thumb.invalidate();
        });

        runSearch (false);                    // whatever still matches (e.g. when the replacement contains it)
        toast ("Replaced " + changed + (changed == 1 ? " occurrence" : " occurrences"));
    }

    /** Where an offset in the old text lands after every match (len long) became repLen long. */
    private static int mapOffset (int o, ArrayList<Integer> found, int len, int repLen)
    {
        if (o < 0) return o;
        int shift = 0;
        for (int i : found)
        {
            if (i >= o) break;
            if (i + len > o) return i + shift + repLen;   // inside a match: just after its replacement
            shift += repLen - len;
        }
        return o + shift;
    }

    /** The page moved so the offset sits a third of the way down (if it is not in view already). */
    private void scrollToOffset (int offset)
    {
        editor.stopFling();
        android.text.Layout layout = editor.getLayout();
        if (layout == null) { editor.post (() -> scrollToOffset (offset)); return; }
        int line = layout.getLineForOffset (offset);
        int top = layout.getLineTop (line) + editor.getTotalPaddingTop();
        int bottom = layout.getLineBottom (line) + editor.getTotalPaddingTop();
        int y = editor.getScrollY(), h = editor.getHeight();
        if (top >= y + dp (8) && bottom <= y + h - dp (8)) return;
        int target = Math.max (0, Math.min (editor.maxScrollY(), top - h / 3));
        editor.scrollTo (0, target);
        thumb.invalidate();
    }

    // ---- undo / redo ------------------------------------------------------------------------------
    private void undo() { stepHistory (true); }

    private void redo() { stepHistory (false); }

    private void stepHistory (boolean back)
    {
        if (back ? ! history.canUndo() : ! history.canRedo()) return;
        editor.stopFling();
        Editable t = editor.getText();
        android.view.inputmethod.BaseInputConnection.removeComposingSpans (t);   // the keyboard starts afresh from here
        int at = back ? history.undo ((from, to, s) -> t.replace (from, to, s)) : history.redo ((from, to, s) -> t.replace (from, to, s));
        if (at < 0) return;
        editor.setSelection (clamp (at, 0, editor.length()));
        if (history.atSavedState() && modified)
        {
            // back to the text as saved: nothing to save any more
            handler.removeCallbacks (autoSave);
            setModified (false);
            clearDraft();
        }
        InputMethodManager imm = (InputMethodManager) getSystemService (INPUT_METHOD_SERVICE);
        if (imm != null) imm.restartInput (editor);
        scrollToOffset (editor.getSelectionEnd());
        updateUndoButtons();
    }

    private void updateUndoButtons()
    {
        boolean u = history.canUndo(), r = history.canRedo();
        if (undoButton.isEnabled() != u) { undoButton.setEnabled (u); undoButton.setImageAlpha (u ? 255 : 80); }
        if (redoButton.isEnabled() != r) { redoButton.setEnabled (r); redoButton.setImageAlpha (r ? 255 : 80); }
    }

    // ---- Delta mode ---------------------------------------------------------------------------------
    private void toggleDelta()
    {
        boolean on = ! delta.shown();
        prefs.edit().putBoolean ("delta", on).apply();
        deltaButton.setOn (on);
        delta.setShown (on);
        if (on && comparing()) toast ("Delta on - it shows once the comparison is closed");
        else toast (on ? "Delta on: changes since the file was opened" : "Delta off");
    }

    /** Held for 3 seconds: Delta forgets everything it remembers (its own memory only, never any text). */
    private void forgetDelta()
    {
        delta.forgetAll();
        toast ("Delta forgot everything - your text is untouched");
    }

    // ---- keyboard shortcuts (hardware keyboards) ----------------------------------------------------
    @Override
    public boolean onKeyShortcut (int keyCode, KeyEvent event)
    {
        if (event.isCtrlPressed())
        {
            if (keyCode == KeyEvent.KEYCODE_S && event.isShiftPressed()) { saveAs (null); return true; }
            if (keyCode == KeyEvent.KEYCODE_S) { save (false); return true; }
            if (keyCode == KeyEvent.KEYCODE_O) { loadFile(); return true; }
            if (keyCode == KeyEvent.KEYCODE_F) { openFind(); return true; }
            if (keyCode == KeyEvent.KEYCODE_H)
            {
                if (findBar.getVisibility() != View.VISIBLE) openFind();
                if (query.length() > 0) askReplaceAll();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_G) { if (findBar.getVisibility() == View.VISIBLE) step (event.isShiftPressed() ? -1 : 1); else openFind(); return true; }
        }
        return super.onKeyShortcut (keyCode, event);
    }

    // ---- small things -------------------------------------------------------------------------------
    private void toast (String s) { Toast.makeText (this, s, Toast.LENGTH_SHORT).show(); }

    private void error (String what, Throwable e)
    {
        String detail = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        AlertDialog d = new AlertDialog.Builder (this, dialogTheme (pal))
            .setTitle (what)
            .setMessage (detail)
            .setPositiveButton ("OK", null)
            .create();
        tintButtonsOnShow (d, pal);
        d.show();
    }

    private int dp (float v)
    {
        return Math.round (TypedValue.applyDimension (TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private static int clamp (int v, int lo, int hi) { return Math.max (lo, Math.min (hi, v)); }
}
