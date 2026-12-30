# arm64 compatibility shim for the original engine

The keyboard's engine (`src/main/jniLibs/armeabi/libgl2jni.so`) is a 32-bit ARM library with no source. Current phones often cannot load 32-bit code at all. This directory builds a replacement `libgl2jni.so` for **arm64-v8a**. The replacement runs the untouched original engine on an ARM32 CPU emulator. The CPU emulator is the [dynarmic](https://github.com/azahar-emu/dynarmic) JIT used by the Citra/Azahar emulators (vendored in `third_party/dynarmic` with its arm64 backend only, plus a Boost header subset in `third_party/boost-headers`).

`NINLib` still loads `gl2jni`, and the original 15 native methods exist unchanged (a few new ones serve the launch page). The original library is packaged as `assets/nintype/libgl2jni-armeabi.nin` by the `packNinEngine` Gradle task: the same bytes, compressed in pieces. On the first native call that needs it, the shim loads and links that file and runs its constructors. It then forwards every `NINLib` call into it. The engine draws Nintype's own interface through the phone's real OpenGL ES.

## How it works

| File | Role |
| --- | --- |
| `guest.{h,cpp}` | 4 GiB guest address space backed 1:1 by one host reservation (guest pointer + base = host pointer). Also: ELF loader and relocations (including GNU IFUNC resolvers), import stubs, re-entrant host→guest calls, Linux kuser helpers (plain guest code: one core needs no exclusives), the hardware floating point redirects. Imports, JNI tables and the end-of-call marker are `svc` traps. |
| `engine_image.{h,cpp}` | Reads any part of the packed library without unpacking the rest. |
| `cpu.h`, `cpu_dynarmic.cpp` | The CPU backend. dynarmic reaches guest memory through a page table into the host reservation; nested calls run on a second JIT instance. |
| `bionic_hle.cpp` | The engine's libc/libm/liblog imports, served by the host libc. Includes conversions for structures whose 32-bit layout differs (`stat`, `dirent`, `tm`, `FILE`, open flags). File mappings are real host `mmap`s placed inside guest memory, so the engine's dictionary files behave exactly as on a device. |
| `gles_bridge.cpp` | All 76 GLES2 imports forwarded to the real driver, with pointer translation (client-side vertex arrays, textures, shader sources). |
| `jni_bridge.cpp` | Guest `JNIEnv`/`JavaVM` tables. Decodes `Call…Method`/`V`/`A` by method signature. Provides the `AAssetManager` imports. |
| `android_java.{h,cpp}` | The real Java side: handle tables between 32-bit guest handles and JNI references, cached classes, exceptions logged and cleared. |
| `ninlib_exports.cpp` | The `Java_com_jormy_nin_NINLib_*` natives, lazy boot, one lock around the engine, restart. |
| `emoji.{h,cpp}` | Emoji drawn by Android in color, and kept whole in the engine's lists. |
| `startup_profile.{h,cpp}` | The list of engine code to compile ahead at the next start. |
| `crash_note.{h,cpp}` | Leaves the reason, the engine's failed check and its function names in a file when the shim stops the app (`CrashReport.kt`). |
| `backup.{h,cpp}` | Export and import through the engine's own backup code (launch page). |
| `voice_key.{h,cpp}` | A tap on the globe key goes to the app, a hold or a slide up opens the engine's menu (`VoiceKey.kt`), a slide to the right the editing menu. |
| `edit_menu.{h,cpp}` | The editing menu's board: opens it, repeats its held keys, lights Select, and adds its commands to the engine's actions for shortcuts. |
| `shortcut_list.{h,cpp}` | Opens the box of one shortcut, or removes it, for the launch page's list (`Shortcuts.kt`). |
| `shortcut_note.{h,cpp}` | "Saved" or "Not saved" on the space bar after the shortcut box, and the unseen close area of the text box. |
| `word_caps.{h,cpp}` | Shift inside a word switches its first letter. |
| `screen_sizes.{h,cpp}` | Reads and sets what the engine's RESIZE page and zoom set, so that each screen of a foldable can have its own (`ScreenSizes.kt`). |
| `one_hand.{h,cpp}` | The one-handed keyboard on a wide screen: on one side, as high as the one for two hands, the same size for both hands. |
| `themes.{h,cpp}` | Reads, sets and edits the engine's light and dark themes, and tells it which to show (launch page, `Themes.kt`). |
| `see_through.{h,cpp}` | Makes the background see-through and leaves the letters solid. |
| `guest_string.h` | The engine's `std::string`, for `backup` and `themes`. |
| `engine_patch.{h,cpp}`, `diag_bypass.cpp`, `jni_sync_bypass.cpp`, `hot_dispatch.cpp`, `*_sites.inc` | Hash-checked instruction patches to the loaded engine (see Switches). |
| `fastlibc_blob.h` | Guest-native (ARM32) code built by `native/build_native.py`: `memcpy`/`strcmp`/`malloc`… from `native/fastlibc.c`, and the VFP floating point routines from `native/vfpfloat.c`. These run inside the emulator instead of crossing into the host. Other clang versions produce different (equivalent) code; the checked-in blob is the tested one. |

Behavior notes:
- `syncTiming` arrives on the main thread before the GL thread exists. It is deferred and replayed with the current time at the first engine call, which keeps the Java-millis/engine-clock anchor consistent.
- `/proc` is hidden from the engine. It only reads it for memory statistics and crash reports, and the 64-bit host's values do not fit its 32-bit parsing.
- The engine runs single-threaded (it never started a thread in the paths tested). Mutexes are no-ops, and `pthread_create` is refused with a log message.
- **GNU indirect functions.** `__atomic_fetch_add_4` (which the engine's own code uses for every `std::string` reference count, ~79,000 call sites) is an IFUNC. The symbol is a resolver that returns the real implementation. The loader calls it once, as Android's linker does, and links the result. Before this was done, every reference-count update was a no-op. No string was ever freed (the heap grew ~1.7 MB/s even with the keyboard idle, and the app died after a few minutes), and a copied string that was later modified changed all its copies.
- **Frame pacing.** The Java render loop relies on `eglSwapBuffers` to wait for the display. The original app paused rendering while the screen was locked. This fork removed that so the keyboard works on the lock screen. With the screen off, or while the engine is idle and draws nothing, the swap returns at once and the loop spun at ~5,000 steps/s. `SoftKeyboard` now pauses the render thread while the screen is off; hiding the keyboard already stopped it, because the surface is destroyed. As a safety net, `step` keeps at least 4 ms between frames. That is shorter than any display's refresh interval, so normal frames never wait.
- **At rest.** The engine freezes itself 0.5 to 3 seconds after the last touch or animation and draws nothing from then on. `NINView` then steps it at 60 per second for 2 seconds and after that 4 times per second, which keeps its own timers going. A touch, a text change or a surface change wakes it at once.
- **Start-up.** Compiling the engine's code is most of a cold start. `SoftKeyboard.onCreate` calls `NINLib.preload` on a background thread, which loads the engine, runs its constructors and compiles the blocks that the last start used (`startup-blocks.bin` in the code cache, written when the keyboard is ready and after 200 touches). The list is only addresses: a missing, damaged or outdated file costs time and nothing else. If the keyboard is shown before this is done, it waits for the engine to load and for the group of blocks in hand, then goes on.
- **Memory.** Of the library's 29 MB, only the data and what is used of the code are in memory: `Guest::provideCode` brings in a function, with the constants and jump tables between its instructions, right before it is translated (about 7 MB after a start). Its symbol, relocation and unwind tables are read from the file when they are needed. Anything not brought in is not accessible; translated code that still got there would fault, and dynarmic's fastmem handler then goes through `Callbacks`, which brings the page in. Reads of constants in the code are resolved when it is translated. The guest allocator never lowers its top, and it reuses a block of more than 4 KB only for the same size, so its heap grows with use although what is in use does not (over 9,700 words: 18 to 64 MB, of it 10 MB in use). `NINLib.trimMemory` gives the pages inside free blocks back to the system: `NINView` calls it after 5 seconds at rest, `SoftKeyboard` 3 seconds after the keyboard was hidden.
- **File mappings.** The engine maps its word files anew once or twice per word and unmaps the old ones. The addresses are used again; before that, the 128 MB set aside for them ran out after a little over a thousand words, and the app stopped with "guest mmap arena exhausted".
- **Engine assertions.** The engine's assertion handler prints a stack trace built from `/proc/<pid>/maps`. The shim serves a synthetic maps file listing the guest mappings; other `/proc` files stay hidden. One known assertion is the engine's own: its infinite-loop guard in `PathSearch::gatherRoughEstimatedPlanarCoverages` fires after about 28 swipes are merged into one word without a space, and then the engine aborts deliberately. When the shim stops on an error, it logs the guest `pc`/`lr` and likely return addresses found on the guest stack.
- **Version label.** The engine labels itself with its 2017 build date ("v. Sep  9 2017" in the spacebar menu, "NIN v. …" on the spacebar after a restart, the options page). Gradle passes the app's `versionName` as `NIN_VERSION_LABEL` (at most 11 characters), and those strings are rewritten in guest memory at load.
- **Fallback font.** The engine draws text with its own FreeType, one-color glyph outlines and no shaping. A character missing from the current font goes to backup fonts, and `assets/notoemoji.ttf` is the last resort for every character. It is now the current monochrome Noto Emoji plus Noto text glyphs for the kaomoji board, kana, CJK punctuation, fullwidth forms, box drawing and geometric shapes (`third_party/notoemoji`). The 2014 font it replaces left blank cells in the emoji picker (185 of 1033 emoji) and in the kaomoji board (117 of 144 entries). Emoji go to Android first (next point); this font is what is left when Android has no glyph.
- **Color emoji** (from [Keyboard 67](https://github.com/Noorquacker/keyboard67)). The engine renders each string into a texture of its own. Twelve of its functions are redirected through its import table, which its own calls go through too, to handlers in `emoji.cpp`. While a string is rendered, whole emoji (flags, keycaps, skin tones, families) are measured and drawn by `EmojiRenderer.kt` with the phone's emoji font and copied into that texture; everything else still goes through FreeType. Strings made of nothing but emoji are shown without the theme's tint. The emoji board's list (`bonusthings/ios10emojis.strext`, now up to Unicode 18) is reduced to what the phone can draw. The engine remembers a recent emoji as at most two code points, so longer ones get a number outside of Unicode and are kept in `emoji-sequences.txt` in the app's files. The textures are the engine's own, so a restart after a lost OpenGL context draws them again. The handlers rely on object layouts and are installed only if the engine's SHA-256 matches.
- **Hardware floating point.** The engine was built for soft-float armeabi, so every float operation called a libgcc routine of 20–60 integer instructions. At load, the first instruction of 46 of these routines (`__aeabi_fadd`, `__divsf3`, `__cmpsf2`, conversions, the double versions…) becomes a branch to a VFP version in `vfpfloat.c` that keeps the soft-float calling convention. The results are the same bits as the originals' (NaN payloads aside). That libgcc is not correctly rounded for additions involving denormals, nor for some double subtractions (exponent gap of exactly 33). The VFP code sends those inputs to the original routine through a trampoline, so the engine computes exactly what it did on a phone. A differential test checked this (2.9 M comparisons, 0 mismatches). `NIN_SOFT_FLOAT=1` keeps the original routines.
- **Diagnostics I/O.** While typing, the engine polls `/proc/self/stat` about 50 times per frame for memory statistics (answered "not found" without a system call). It rewrites a crash breadcrumb (`memtracklatest.trackey`) several times per frame and rotates a memory log (`shinglogs/mninmem.logs`) every few frames. Those two go to `/dev/null` and never exist on disk. They only feed the engine's own crash reports. Learning, dictionary and settings files are untouched. Engine log lines are no longer copied to logcat. Turn that on with `adb shell setprop debug.nin.enginelogs 1` and restart the keyboard.
- **Engine patches.** A few hash-checked instruction patches cut work the engine does on every frame: its memory tracking and diagnostic reports, rebuilding its Java class/method cache, float-call veneers and three single-threaded atomic helpers. Each one checks the engine's SHA-256 and the original instructions before writing, and keeps results, allocation order and random number use identical. They are on by default; see Switches.
- **Restart.** `NINLib.restartEngine` (the launch page's Restart engine button) shuts the engine down on the GL thread, closing its host files and descriptors and deleting its GL objects and Java global references, and the next call boots a fresh one. Boot-time switches (below) then apply without restarting the app. The same happens when Android takes the OpenGL context away (`NINView.Renderer.onSurfaceCreated`): the engine can't upload its textures and shaders again, and without a restart it draws a black keyboard.

## Building

A normal Gradle build (see the top-level README) needs the SDK, NDK r27 (override with `-Pnin.ndkVersion=…`) and CMake 3.22.1. Native code is always built optimized (`CMAKE_BUILD_TYPE` is forced to Release; Gradle would otherwise build debug APKs' native code at `-O0`).

### dynarmic changes

dynarmic is vendored in `third_party/dynarmic`; its `VENDORED.md` lists the source commits and the local changes. The largest cuts the arm64 backend's per-block bookkeeping (`backend/arm64/address_space.{h,cpp}`): on a test phone after typing, the keyboard's native heap fell from 289 to 103 MB (total PSS 517 to 330 MB) with unchanged typing times. Later the hash tables that were left became plain arrays of offsets; measured under emulation with Android's allocator, everything the shim allocates went from 105 to 11 MB after a start (not measured on a phone).

### Crash notes

Android's record of a crash (`ApplicationExitInfo`) can't see into the emulator, so `Guest::fatal` writes its own note first. The engine's own assertions end in `Shing::reportAssert` and then `raise`; that function is redirected like the emoji ones to keep the check and its source line, and only if they are constants of the engine. Its message is left out, since it can hold anything. `NINLib.engineBusy` says from another thread which engine call is running and what it last called; `NINView.checkTouches` asks when the oldest touch has waited for seconds.

### Backups

`backup.cpp` serves the launch page's export and import buttons. It calls the engine's own exporters (`Moopad::getSettingsExport`, `getWordExport`, `getReadableWordExport`, `SpaceCompleter::getShortcutsExport`) and hands file text to `ImportationModule::importText`, the path behind the engine's "import from clipboard". It also patches the two import prompts to open at a real point rather than `RoenGL::pagemid()`, whose page size is never set on Android.

The engine's exports leave out the pairs of words it has learned (`appdata/emkeycache`). `backup.cpp` adds them after the engine's own text, under a header the engine skips, so older versions read the file too. On import it takes them off, and merges them once the user has accepted the engine's prompt: the larger count of the two, so that importing twice changes nothing.

A full backup (`FullBackup.kt`) holds the engine's exports of settings, shortcuts and words as they are, the two themes and the app's own choices, each with its size and checksum. The app checks these first, since the engine stops on some damaged data. `restoreBackup` then reads the exports in without the engine's USE DATA question; the engine still asks before it starts on the words. Settings are replaced, shortcuts are added key by key.

### Voice key

The engine opens the globe's menu when a finger lands. While a voice keyboard is chosen, `voice_key.cpp` makes that wait for a hold or for a slide of 30 units in any direction, keeps the finger's place until then, so that a wobbling tap types nothing, and hands a plain tap to `SoftKeyboard.openVoiceKeyboard`. The mark is a second picture of the globe. When it is off none of this applies, and a tap action set in the engine's own Globe options stays in force.

### Shortcut box

The note is not a guess from the button: `shortcut_note.cpp` watches the box open and close, and compares the store (`SCDB`) with the action the engine was asked to set. The box for the text draws "set!" at its right end and had its close area over part of it, larger than the ✕ that shows. That area is gone, the ✕ works.

### Shift inside a word

The engine has this itself (`Moopad::justCursorCapitalize`, the diamond on the shift key), but only for a cursor moved with the space bar, and it then replaces the word by the two halves it remembers. If the last movement's text comes after the finger is up, or a space is typed there, those halves are not what stands around the cursor, and the replacement lands a letter off. `word_caps.cpp` takes the engine's change away and only reports the tap; `TextSyncController.switchCapital` reads the word from the field and changes what stands before the cursor, with no absolute positions. The same remembered halves serve the flick up from the space bar and backspace, so they are corrected, or the change is dropped, when they differ from the text.

### Learning from use

The engine changes a word's rating only on corrections: about 0.025 up for the word that was meant and down for the other, with one count for and one against the pairs they make with the word before. `word_use.cpp` hooks the function that every finished word passes through. Once three more words are typed or 20 seconds have passed, and unless the word was destroyed meanwhile (`Moopad::onWordDestruction`), its rating rises as if its share of all words had grown by 1 in 30,000. The word list gives each share its rating, so a rare word goes from 0.64 to 0.73 with the first use and to 0.80 after five, and "the" stays put. At 1 in 10,000 ordinary text began to suffer. Counting pairs in the same way made no difference. The engine's option for adjusting word scores by itself turns this off as well.

The engine ignores a report of the text (`Moopad::onTextboxCursorSelection`) that ends in the word it is typing, or in anything it sent within the last half second: it takes that for its own typing. So when the word is no longer marked in the field, after a tap or an app's own command, `TextSyncController` sends `onExternalSelChange` first, which makes it drop the word.

`TextSyncController.performBackspacing` reports the word that backspace takes, as the engine's own backspace rules did before the app replaced them. Without that report a deleted and retyped word taught nothing.

`field_types.cpp` keeps the board each field gets in the field rules' hands. The engine, written for iOS, switched to URL peck mode by itself whenever the enter key was go, Google, search or Yahoo; one instruction in `Moopad::updateAndMonitorIOSKeyboardTypeChange` now leaves that to the keyboard type the rules send.

### Themes

The engine keeps a dark and a light theme and shows the one for the iOS keyboard appearance its host reports through `ninkeyboard_on_keyboardstyle` (0 dark, 1 light). Nothing reported it on Android, so it always showed the dark one. `SoftKeyboard` now sends it before every field, and `NINView` after every engine start, since a fresh engine is back at dark. With one theme for everything, the default, that is still always the dark one. The engine changes over with its next frame, and an idle one redraws only when it is told of a field again. Its own "force dark" and "force light" settings still win.

`writeTheme` follows the engine's own steps for USE on a preset, so its theme menus and editor show the same themes. A theme's text is what the engine itself saves; it aborts on anything else, so `Themes.isTheme` checks first. `assets/theme_previews/themes.tsv` identifies the presets by the CRC-32 of that text as read back. Eight have two: the engine fills in a color the preset leaves open when it first draws the theme.

`editTheme` changes single properties. The engine can write a theme as readable lines and read those (`exportToThemeSpec`, `importFromThemeSpec`), but the lines leave some properties out, so only the changed ones are read onto a copy of the theme. `ThemeChanges` decides which properties a new background, letters or key strength mean; without a change of its own a theme keeps the text it had.

### See-through background

A theme's colors have an alpha, but the engine draws every frame over opaque black, so a see-through color only gets darker. `see_through.cpp` sits between the engine's GL calls and the driver: once the background and the key shapes are drawn, it scales the picture's color and alpha by the opacity, and lets the letters and all else blend on top with the right alpha. The window's surface already has an alpha channel. This costs one pass over the picture a frame, and at 100% nothing at all.

## Switches

These are read when the engine boots. All but `enginelogs` are on by default; turn one off with `adb shell setprop debug.nin.<name> 0` and restart the engine (Restart engine on the launch page). `adb logcat -s nin-shim` shows what is active.

| Property | Effect |
| --- | --- |
| `diag_bypass` | Skips the engine's memory tracking and diagnostic reports. |
| `jni_sync_bypass` | Keeps the engine's Java class/method cache instead of rebuilding it every frame. With `diag_bypass`: about 62% fewer emulated instructions per typed word and 79% per idle frame. |
| `float_dispatch`, `byte_cas`, `refcount_add` | Shorter float-call dispatch and synchronization helpers, a further 5.6%. |
| `color_emoji` | Emoji drawn by Android. Off: the engine's own one-color outlines. |
| `jit_fastmem` | Direct JIT access to emulated memory: on a test phone it cut touch handling from 7.4 to 6.2 ms, frame time unchanged. It installs dynarmic's SIGSEGV handler next to ART's. |
| `enginelogs` | Copies the engine's own log lines to logcat (off by default). |

On a device, `adb logcat -s nin-shim` prints the boot time and, every 2 s while the keyboard is shown, `perf: N frames/s, step avg … | touch avg …` (engine time per frame and per touch event).
