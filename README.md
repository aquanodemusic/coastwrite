<p align="center"><img src="docs/icon.png" width="96" alt="Coastwrite icon"></p>

# Coastwrite

Coastwrite is a minimal, plain text editor for Android, loosely based on the no longer maintained Coastline editor.
No accounts, no cloud and no libraries are needed, it free and open source.
A delta mode to see what you added / deleted / moved around is included, search and replace and other helpful gestures.


<p align="center">
  <img src="docs/load.png" width="240" alt="Loading a file">
  <img src="docs/settings.png" width="240" alt="The settings menu">
  <img src="docs/dark.png" width="240" alt="Dark mode">
</p>

## Features

- **Top bar:** ☰ on the left (Load file, Save, Save as…, Compare with…, Close file, Quit), ↶ ↷ (undo, redo), **d** (Delta mode), the magnifier (find) and ⋮ on the right (Font, Font size, Line spacing, Auto save, Dark mode, Show hidden files).
- **Undo / redo:** word by word - a word is whatever stands between spaces (or line breaks). ↶ takes back one word with its spacing, ↷ brings it back again.
* **Delta mode:** tap **d** (a filled disc while it is on) and the page shows every change since the file was opened, word by word, in the colours of "Compare with…": new words in green, moved text in violet, and words taken out stay right where they were, in the line, red and struck through, like tracked changes. That counts every word taken out - deleted, backspaced, undone or written over - also words you wrote since and took out again, so writing something, pressing ↶ and writing something else shows the undone words in red in front of the new ones. The removed words are only drawn: they are never in the text, so saving, find and the keyboard never see them. They wrap with the line like words (a removed line break shows as ¶, and a stretch too long for one line is shortened in its middle). **Holding d for 3 seconds** (a red ring fills up) makes Delta forget everything it remembers; it never touches a file or the text on the page, and starts again from the page as it is. While Compare with… is open, the comparison has the page and Delta waits.
- **Save** writes straight into the open file; a text that was never saved asks where (like Save as…).
- **Save as…** opens Coastwrite's own file browser: pick a folder, type a name (`.txt` is added when the name has no extension), make a new folder if needed; it asks before overwriting.
- **Smooth scrolling:** a swipe keeps gliding and slows down gently, like other Android lists; a touch stops it, and swiping again pushes it on.
* **Find:** the magnifier in the top bar (or Ctrl+F) opens a find bar under it. Every place the text occurs is marked (case doesn't matter), the count shows which one you are on (e.g. "3 / 12"), and ⌃ / ⌄ (or Enter, Shift+Enter, Ctrl+G) step through them. Selected text is looked for straight away. Closing the bar (✕, Back or Esc) leaves the match last shown selected, so you can carry on writing there.
- **Replace all…:** the replace button in the find bar (or Ctrl+H) asks what every match should become and changes them all at once - the same matches the find bar marks, case ignored. It says how many it will change first, remembers the last replacement, and an empty replacement removes the matches. The page stays on the same words.
- **Auto save** saves the open file 2 seconds after you stop typing, and when you leave the app.
- **Close file** empties the page back to an untitled text; with unsaved changes it asks Save / Discard / Cancel first. With nothing loaded it does nothing.
* **Compare with…** puts another file next to the open one, like a difference editor: your file stays an ordinary, editable page, and the other file sits beside it (or above it on a narrow screen) read-only. Text that is only in the other file is red, text that is only in yours is green, and moved text is violet on both sides. The two pages scroll together, every change is marked along the scrollbars, ⌃ / ⌄ step through the changes, ⇄ swaps old and new, and the layout button switches between side by side and one above the other. The comparison updates a moment after you stop typing. Comparing with the open file itself shows what changed since the last save. It compares word by word and looks for the largest matching stretches first, so split or merged paragraphs still line up, and a passage moved somewhere else is shown as a move rather than as a deletion plus an addition. Spacing at the end of words is ignored.
- **Quit** asks Save / Discard / Cancel when there are unsaved changes.
- Unsaved text survives the app being closed, and the last file opens again on the next start.
- UTF-8; a byte-order mark and Windows line endings are kept as the file had them. Files up to 16 MB.
- "Open with Coastwrite" for text files from other apps. 
- Hardware keyboards recognize the usual Ctrl+S, Ctrl+Shift+S, Ctrl+O, Ctrl+F, Ctrl+G, Ctrl+H, Ctrl+Z, Ctrl+Shift+Z / Ctrl+Y.

Android 7.0 (API 24) and later. On Android 11+ it asks once for "All files access", so it can load and save anywhere on the device like a file manager; on older versions the normal storage permission suffices.

## Building

### Android Studio

1. **File › Open** (or *Get from Version Control* with this repository's URL) and pick the project folder.
2. Let the Gradle sync finish - Android Studio downloads Gradle 8.14.5, the Android Gradle Plugin and SDK 35 by
   itself if they are missing, and writes `local.properties` with your SDK path.
3. Press **Run ▶** to install it on a phone or emulator (a debug build).

For an APK to share: **Build › Generate Signed App Bundle / APK… › APK**, with your own key.

Needs a recent Android Studio (2025 or newer, for Android Gradle Plugin 8.13); it brings its own JDK. If an older one
asks to upgrade the Gradle plugin or refuses the project, update Android Studio.

### Command line

With JDK 17+ and the Android SDK (`ANDROID_HOME` set, or `sdk.dir=…` in `local.properties`):

    ./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
    ./gradlew assembleRelease        # app/build/outputs/apk/release/

## Project layout

    app/src/main/java/app/coastwrite/
        MainActivity.java   the editor: top bar, menus, loading/saving, auto save, drafts, permissions
        ComparePanel.java   "Compare with…": the compare bar, the read-only page, marks, scrolling together
        Differ.java         the comparison itself (plain Java): word alignment, largest matches first, moves
        Delta.java          Delta mode: its memory per file, the tints under new and moved text, removed words drawn in the line
        DeltaTrack.java     Delta's record of the writing, word by word (plain Java): every change goes in as it happens
        DeltaNotes.java     what Delta shows (plain Java): marks, removed-text notes, the notes' wording
        DeltaButton.java    the "d" in the top bar: tap to switch, hold 3 seconds to forget
        UndoHistory.java    undo / redo (plain Java): one word per step
        FileBrowser.java    the built-in file browser (Load / Save as / Compare with)
        Palette.java        the light and dark colours
    app/src/main/res/       icons (vector drawables), theme, strings

Plain Java on the Android framework - no AndroidX or other dependencies, so the APK is about 65 KB. Enjoy writing!