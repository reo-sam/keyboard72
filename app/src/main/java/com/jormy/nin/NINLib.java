package com.jormy.nin;

@Api
public class NINLib {
    @Api
    public static native int getUnicodeBackIndex(String str, int i);

    @Api
    public static native int getUnicodeFrontIndex(String str, int i);

    @Api
    public static native void init(int i, int i2, int i3, int i4);

    @Api
    public static native void memTestStep();

    @Api
    public static native void onChangeAppOrTextbox(String str, String str2, String str3);

    @Api
    public static native void onEditorChangeTypeClass(String str, String str2);

    @Api
    public static native void onExternalSelChange();

    @Api
    public static native void onTextSelection(String str, String str2, String str3, String str4);

    @Api
    public static native void onTouchEvent(int i, int i2, float f, float f2, float f3, float f4, long j);

    @Api
    public static native void onWordDestruction(String str, String str2);

    @Api
    public static native int processBackspaceAllowance(String str, String str2, int i);

    @Api
    public static native long processSoftKeyboardCursorMovementLeft(String str);

    @Api
    public static native long processSoftKeyboardCursorMovementRight(String str);

    @Api
    public static native void step();

    @Api
    public static native long syncTiming(long j);

    static {
        System.loadLibrary("gl2jni");
    }


    // Keyboard 72: boots the engine and prepares the code a start runs, before the
    // keyboard is shown (background thread). `profile` is the file that lists it.
    public static native void preload(String profile);

    // Keyboard 72: gives unused memory back; for when the keyboard rests or is hidden (any thread).
    public static native void trimMemory();

    // Keyboard 72: shuts the engine down; the next call boots a fresh one (GL thread).
    public static native boolean restartEngine();

    // Keyboard 72: the boot screen's log from line `next` on (see boot_log.h), UTF-8.
    public static native byte[] bootLog(int next);

    // Keyboard 72: start-up progress, 0 (no engine) to 6 (ready); see ninlib_exports.cpp.
    public static native int engineStage();


    // Keyboard 72: the field's keyboard and return key types, engine numbering
    // (see FieldRules).
    public static native void setFieldTypes(int keyboardType, int returnKeyType);

    // Keyboard 72: whether a tap on the globe key is for voice typing (see VoiceKey) and not
    // the engine's, and, after a step, whether it was tapped, once each.
    public static native void setVoiceKey(boolean on);

    public static native boolean voiceKeyTapped();

    // Keyboard 72: after a step, how often shift was tapped with the cursor inside a word.
    public static native int shiftTapsInWord();

    // Keyboard 72: after a step, the commands "<{...}>" that the editing menu's held keys and
    // shortcuts gave since the last one, null if none; that menu closed, if it is open; and
    // whether moving the cursor selects, which it shows (see edit_menu.h).
    public static native String editCommands();

    public static native void closeEditMenu();

    public static native void setSelecting(boolean on);

    // Keyboard 72: the width of the screen, before init. A one-handed keyboard stays on one side of a wide one.
    public static native void setScreenInches(float width);

    // Keyboard 72: the sizes set on the engine's RESIZE page and its zoom, null if there is no
    // keyboard yet, and those of another screen of the phone in their place (see ScreenSizes).
    public static native int[] readSizes();

    public static native boolean writeSizes(int[] sizes);

    // Keyboard 72: a message on the space bar for a moment, UTF-8.
    public static native void showOnSpaceBar(byte[] text);

    // Keyboard 72 backups (launch page): the engine's own export text, and its importer.
    public static native byte[] backupExport(int kind);

    public static native int backupImport(byte[] text);

    // The same without the engine's USE DATA question, for a full backup (see FullBackup).
    public static native int backupRestore(byte[] text);

    // Keyboard 72's list of shortcuts (launch page, see Shortcuts): opens the engine's box for one, or removes it.
    public static native boolean editShortcut(byte[] group, byte[] key);

    public static native boolean removeShortcut(byte[] group, byte[] key);

    // Keyboard 72 themes (launch page, see Themes): the engine's dark (0) and light (1)
    // theme as text, and which of the two to show.
    public static native boolean writeTheme(int slot, byte[] text);

    public static native byte[] readTheme(int slot);

    public static native void setAppearance(int slot);

    // The one it shows; -1 if neither (an app can have a theme of its own).
    public static native int shownTheme();

    // A theme's text with some properties changed ("back : #554e4aff" a line), null if
    // the engine doesn't take them, and the properties it has.
    public static native byte[] editTheme(byte[] text, byte[] spec);

    public static native byte[] themeSpec(byte[] text);

    // How solid the background is, 1 to 0 (see_through.h).
    public static native void setBackgroundOpacity(float opacity);

    // Keyboard 72: where to write down why the engine stopped the app, and what
    // it is running now, null if nothing (see CrashReport).
    public static native void setCrashNoteFile(String path);

    public static native String engineBusy();
}
