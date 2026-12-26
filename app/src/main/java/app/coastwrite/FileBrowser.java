package app.coastwrite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Environment;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Coastwrite's own small file explorer, as a dialog: folders first, then files,
 * hidden ones (starting with a dot) only when asked for. OPEN picks a file,
 * SAVE picks a folder and a name (".txt" is added when the name has no
 * extension) and asks before overwriting. Above the top of a storage volume
 * sits a list of all volumes (internal storage, SD cards).
 */
final class FileBrowser
{
    enum Mode { OPEN, SAVE }

    interface Listener { void onPicked (File file, File folder); }

    private final Activity activity;
    private final Palette pal;
    private final boolean showHidden;
    private final Mode mode;
    private final Listener listener;

    private File dir;                       // null = the list of storage volumes
    private final List<File> entries = new ArrayList<>();
    private AlertDialog dialog;
    private TextView pathView, emptyView;
    private ImageButton upButton;
    private EditText nameField;
    private BaseAdapter adapter;

    static void show (Activity a, Palette pal, boolean showHidden, Mode mode, File startDir,
                      String suggestedName, Listener listener)
    {
        show (a, pal, showHidden, mode, startDir, suggestedName, null, listener);
    }

    /** As above, with a title of its own (null: "Load file" / "Save as"). */
    static void show (Activity a, Palette pal, boolean showHidden, Mode mode, File startDir,
                      String suggestedName, String title, Listener listener)
    {
        FileBrowser fb = new FileBrowser (a, pal, showHidden, mode, listener);
        fb.title = title;
        fb.build (startDir, suggestedName);
    }

    private String title;

    private FileBrowser (Activity a, Palette pal, boolean showHidden, Mode mode, Listener l)
    {
        this.activity = a;
        this.pal = pal;
        this.showHidden = showHidden;
        this.mode = mode;
        this.listener = l;
    }

    private int dp (float v)
    {
        return Math.round (TypedValue.applyDimension (TypedValue.COMPLEX_UNIT_DIP, v,
                                                      activity.getResources().getDisplayMetrics()));
    }

    // ---------------------------------------------------------------------------------------------
    private void build (File startDir, String suggestedName)
    {
        final Context ctx = activity;
        LinearLayout box = new LinearLayout (ctx);
        box.setOrientation (LinearLayout.VERTICAL);
        box.setPadding (dp (8), dp (4), dp (8), 0);

        // path row: up arrow + where we are
        LinearLayout pathRow = new LinearLayout (ctx);
        pathRow.setOrientation (LinearLayout.HORIZONTAL);
        pathRow.setGravity (Gravity.CENTER_VERTICAL);
        upButton = new ImageButton (ctx);
        upButton.setImageResource (R.drawable.ic_up);
        upButton.setColorFilter (pal.icon);
        upButton.setBackground (MainActivity.ripple (ctx, true));
        upButton.setContentDescription ("Up");
        upButton.setOnClickListener (v -> goUp());
        pathRow.addView (upButton, new LinearLayout.LayoutParams (dp (44), dp (44)));
        pathView = new TextView (ctx);
        pathView.setTextColor (pal.accent);
        pathView.setTextSize (13);
        pathView.setSingleLine (true);
        pathView.setEllipsize (TextUtils.TruncateAt.START);
        pathView.setPadding (dp (4), 0, dp (8), 0);
        pathRow.addView (pathView, new LinearLayout.LayoutParams (0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView (pathRow);

        View rule = new View (ctx);
        rule.setBackgroundColor (pal.divider);
        box.addView (rule, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, Math.max (1, dp (0.75f))));

        // the listing
        final int listHeight = (int) (activity.getResources().getDisplayMetrics().heightPixels * (mode == Mode.SAVE ? 0.36f : 0.55f));
        ListView list = new ListView (ctx);
        list.setDivider (null);
        list.setSelector (MainActivity.ripple (ctx, false));
        adapter = new EntryAdapter();
        list.setAdapter (adapter);
        list.setOnItemClickListener ((parent, view, pos, id) -> clicked (entries.get (pos)));
        emptyView = new TextView (ctx);
        emptyView.setTextColor (pal.hint);
        emptyView.setGravity (Gravity.CENTER);
        emptyView.setPadding (dp (16), dp (24), dp (16), dp (24));

        android.widget.FrameLayout listFrame = new android.widget.FrameLayout (ctx);
        listFrame.addView (list);
        listFrame.addView (emptyView);
        list.setEmptyView (emptyView);
        box.addView (listFrame, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, listHeight));

        if (mode == Mode.SAVE)
        {
            nameField = new EditText (ctx);
            nameField.setSingleLine (true);
            nameField.setInputType (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            nameField.setImeOptions (EditorInfo.IME_ACTION_DONE);
            nameField.setHint ("File name");
            nameField.setTextColor (pal.text);
            nameField.setHintTextColor (pal.hint);
            nameField.getBackground().setTint (pal.accent);
            nameField.setText (suggestedName);
            int dot = suggestedName.lastIndexOf ('.');
            nameField.setSelection (0, dot > 0 ? dot : suggestedName.length());
            nameField.setOnEditorActionListener ((v, actionId, ev) -> { trySave(); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins (dp (8), 0, dp (8), dp (6));
            box.addView (nameField, 0, lp);     // on top, so the keyboard never covers it
        }

        AlertDialog.Builder b = new AlertDialog.Builder (ctx, MainActivity.dialogTheme (pal))
            .setTitle (title != null ? title : mode == Mode.OPEN ? "Load file" : "Save as")
            .setView (box)
            .setNegativeButton ("Cancel", null);
        if (mode == Mode.SAVE)
        {
            b.setPositiveButton ("Save", null);
            b.setNeutralButton ("New folder", null);
        }
        dialog = b.create();
        dialog.setOnShowListener (d -> {
            for (int which : new int[] { AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL })
            {
                Button btn = dialog.getButton (which);
                if (btn != null) btn.setTextColor (pal.accent);
            }
            if (mode == Mode.SAVE)
            {
                dialog.getButton (AlertDialog.BUTTON_POSITIVE).setOnClickListener (v -> trySave());
                dialog.getButton (AlertDialog.BUTTON_NEUTRAL).setOnClickListener (v -> newFolder());
            }
        });

        File start = startDir;
        while (start != null && ! (start.isDirectory() && start.canRead()))
            start = start.getParentFile();
        navigate (start != null ? start : Environment.getExternalStorageDirectory());
        dialog.show();
    }

    // ---------------------------------------------------------------------------------------------
    /** Roots of all mounted storage volumes: internal storage first, then SD cards / USB drives. */
    private List<File> volumes()
    {
        LinkedHashSet<File> roots = new LinkedHashSet<>();
        roots.add (Environment.getExternalStorageDirectory());
        File[] appDirs = activity.getExternalFilesDirs (null);
        if (appDirs != null)
            for (File f : appDirs)
            {
                if (f == null) continue;
                String p = f.getAbsolutePath();
                int cut = p.indexOf ("/Android/data/");
                if (cut > 0) roots.add (new File (p.substring (0, cut)));
            }
        return new ArrayList<> (roots);
    }

    private boolean isVolumeRoot (File d)
    {
        for (File v : volumes())
            if (v.getAbsolutePath().equals (d.getAbsolutePath()))
                return true;
        return false;
    }

    private void navigate (File d)
    {
        dir = d;
        entries.clear();
        if (d == null)
        {
            entries.addAll (volumes());
            pathView.setText ("Storage");
            emptyView.setText ("");
            upButton.setEnabled (false);
            upButton.setAlpha (0.3f);
        }
        else
        {
            pathView.setText (d.getAbsolutePath());
            upButton.setEnabled (true);
            upButton.setAlpha (1f);
            File[] list = d.listFiles();
            if (list == null)
                emptyView.setText ("This folder can't be read");
            else
            {
                emptyView.setText ("Empty folder");
                for (File f : list)
                {
                    if (! showHidden && f.getName().startsWith ("."))
                        continue;
                    entries.add (f);     // (in SAVE, files are shown so a name can be picked to overwrite)
                }
                entries.sort ((x, y) -> {
                    if (x.isDirectory() != y.isDirectory()) return x.isDirectory() ? -1 : 1;
                    return x.getName().compareToIgnoreCase (y.getName());
                });
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void goUp()
    {
        if (dir == null) return;
        File parent = dir.getParentFile();
        navigate (isVolumeRoot (dir) || parent == null || ! parent.canRead() ? null : parent);
    }

    private void clicked (File f)
    {
        if (dir == null || f.isDirectory())
        {
            if (f.canRead()) navigate (f);
            else Toast.makeText (activity, "This folder can't be read", Toast.LENGTH_SHORT).show();
            return;
        }
        if (mode == Mode.OPEN)
        {
            dialog.dismiss();
            listener.onPicked (f, dir);
        }
        else
        {
            nameField.setText (f.getName());
            int dot = f.getName().lastIndexOf ('.');
            nameField.setSelection (0, dot > 0 ? dot : f.getName().length());
        }
    }

    private void trySave()
    {
        if (dir == null)
        {
            Toast.makeText (activity, "Pick a folder first", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = nameField.getText().toString().trim();
        if (name.isEmpty() || name.contains ("/") || name.equals (".") || name.equals (".."))
        {
            Toast.makeText (activity, "Please enter a file name", Toast.LENGTH_SHORT).show();
            return;
        }
        if (name.lastIndexOf ('.') <= 0)
            name += ".txt";
        final File target = new File (dir, name);
        if (target.isDirectory())
        {
            navigate (target);
            return;
        }
        if (target.exists())
        {
            AlertDialog confirm = new AlertDialog.Builder (activity, MainActivity.dialogTheme (pal))
                .setMessage ("\"" + name + "\" already exists. Overwrite it?")
                .setPositiveButton ("Overwrite", (d, w) -> { dialog.dismiss(); listener.onPicked (target, dir); })
                .setNegativeButton ("Cancel", null)
                .create();
            MainActivity.tintButtonsOnShow (confirm, pal);
            confirm.show();
            return;
        }
        dialog.dismiss();
        listener.onPicked (target, dir);
    }

    private void newFolder()
    {
        if (dir == null) return;
        final EditText field = new EditText (activity);
        field.setSingleLine (true);
        field.setHint ("Folder name");
        field.setTextColor (pal.text);
        field.setHintTextColor (pal.hint);
        field.getBackground().setTint (pal.accent);
        LinearLayout wrap = new LinearLayout (activity);
        wrap.setPadding (dp (20), dp (8), dp (20), 0);
        wrap.addView (field, new LinearLayout.LayoutParams (ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog ask = new AlertDialog.Builder (activity, MainActivity.dialogTheme (pal))
            .setTitle ("New folder")
            .setView (wrap)
            .setPositiveButton ("Create", (d, w) -> {
                String n = field.getText().toString().trim();
                if (n.isEmpty() || n.contains ("/")) return;
                File f = new File (dir, n);
                if (f.isDirectory() || f.mkdirs()) navigate (f);
                else Toast.makeText (activity, "Couldn't create the folder", Toast.LENGTH_SHORT).show();
            })
            .setNegativeButton ("Cancel", null)
            .create();
        MainActivity.tintButtonsOnShow (ask, pal);
        ask.show();
    }

    // ---------------------------------------------------------------------------------------------
    private final class EntryAdapter extends BaseAdapter
    {
        @Override public int getCount() { return entries.size(); }
        @Override public Object getItem (int i) { return entries.get (i); }
        @Override public long getItemId (int i) { return i; }

        @Override public View getView (int i, View convert, ViewGroup parent)
        {
            Row row = convert instanceof Row ? (Row) convert : new Row (parent.getContext());
            File f = entries.get (i);
            boolean folder = dir == null || f.isDirectory();
            row.icon.setImageResource (folder ? R.drawable.ic_folder : R.drawable.ic_file);
            row.icon.setColorFilter (folder ? pal.accent : pal.icon);
            String name = f.getName();
            if (dir == null)
                name = f.equals (Environment.getExternalStorageDirectory()) ? "Internal storage" : "SD card / USB (" + f.getName() + ")";
            row.name.setText (name);
            row.name.setAlpha (f.getName().startsWith (".") ? 0.55f : 1f);
            row.info.setVisibility (folder ? View.GONE : View.VISIBLE);
            if (! folder) row.info.setText (size (f.length()));
            return row;
        }
    }

    private static String size (long n)
    {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format (Locale.US, "%.1f KB", n / 1024.0);
        return String.format (Locale.US, "%.1f MB", n / (1024.0 * 1024.0));
    }

    private final class Row extends LinearLayout
    {
        final ImageView icon;
        final TextView name, info;

        Row (Context c)
        {
            super (c);
            setOrientation (HORIZONTAL);
            setGravity (Gravity.CENTER_VERTICAL);
            setPadding (dp (12), 0, dp (12), 0);
            setMinimumHeight (dp (48));
            icon = new ImageView (c);
            addView (icon, new LayoutParams (dp (22), dp (22)));
            name = new TextView (c);
            name.setTextColor (pal.text);
            name.setTextSize (15);
            name.setSingleLine (true);
            name.setEllipsize (TextUtils.TruncateAt.MIDDLE);
            name.setPadding (dp (14), 0, dp (8), 0);
            addView (name, new LayoutParams (0, LayoutParams.WRAP_CONTENT, 1));
            info = new TextView (c);
            info.setTextColor (pal.hint);
            info.setTextSize (12);
            info.setTypeface (Typeface.DEFAULT);
            addView (info);
        }
    }
}
