# Nin4life

Keyboard 72 under a new name (from 72.0.4 on), with parts of Keyboard 67.

**[How to](#how-to)**: voice typing, day and night mode, themes, the editing menu and more, with pictures.

Nintype (or keyboard 69 on android) ported to arm64. Tested on a pixel 10. Forked from lurebat's
[Keyboard 71](https://github.com/lurebat/keyboard71), which is itself a (very good!) attempt at fixing up and modernizing nintype.

This packages the original nintype engine inside dynarmic (the emulator/recompiler from yuzu and related) with a bunch of compatibility fixes and patches to strip dynarmic down to only the bare minimum needed. Memory usage is up a bit from the original (extra 100MB or so, ish) but all the original memory leaks are fixed. Network access/servermode removed so there isn't a weird permission popping up. 

This took a mind boggling amount of LLM usage (probably 1-5B tokens split between opus 5.5 and astra? mostly documentation/research) but most of the actual high level decisions and design choices were made by me. Feel free to fork/download/whatever, I may not be very available to fix things. 

It's very hard (impossible?) to make extensive changes to the binary as one person without LLMs, so I might clean up and publish the messy research repo documenting the decompiled version at some point, also working on a native port but no clue if that'll work.

Thanks for a great keyboard jormy!

#nintype4lyfe

## How to

Tap a line to open it. The app's own manual has all of this and more.

<details open>
<summary><b>Voice typing: speak instead of typing</b></summary>

Nin4life does not listen itself: a tap on its globe key opens a voice keyboard that you install beside it, such as
[Volla Speech](https://github.com/AlphaMiro9/Volla-Speech) or
[Offline Voice Input](https://github.com/notune/android_transcribe_app). From 72.0.10 on.

1. Install the voice keyboard, open it once and set it up there (microphone, language). Then find the list of keyboards
   in Android's settings and switch it on. The list's name differs: "Manage keyboards" on a OnePlus, "On-screen keyboard" on others.
2. Open the Nin4life app, scroll down to **07 Voice typing** and tap the name of the voice keyboard.
3. The globe key now has a small microphone. Tap it.
4. Speak. The voice keyboard's own keyboard or back button returns to Nin4life. In Volla Speech it is the button at the left.

Holding the globe still opens its menu.

<img src="docs/how-to/voice-typing.jpg" width="400" alt="Voice typing in four steps: Volla Speech switched on in Android's list of keyboards, chosen under 07 Voice typing in the Nin4life app, the globe key with a small microphone circled on the keyboard, and Volla Speech listening with its keyboard button circled">

</details>

<details>
<summary><b>Day and night mode</b></summary>

Off at first. In the Nin4life app, under **05 Themes**, tap **Choose a theme**, then **Light and dark**. Pick one theme under
**In light mode** and one under **In dark mode**. The keyboard then changes with Android's dark mode. From 72.0.9 on.

<img src="docs/how-to/day-and-night.png" width="400" alt="The Themes page with Light and dark chosen: first In light mode with a light theme, then In dark mode with a dark theme, and the keyboard in both">

</details>

<details>
<summary><b>Themes</b></summary>

In the Nin4life app, under **05 Themes**, tap **Choose a theme** and pick one of the 27. You can change its background and letters
and save it under a name.

<img src="docs/how-to/themes.jpg" width="400" alt="The Themes page with the theme Sunset chosen and the orange keyboard it gives, then a navy background and amber letters chosen and the keyboard with those">

</details>

<details>
<summary><b>Editing menu: cut, copy, paste, undo, move the cursor</b></summary>

Slide right from the globe key onto the space bar, in one go. Tap **abc** to get the letters back. From 72.0.12 on.

<img src="docs/how-to/editing-menu.jpg" width="400" alt="An arrow from the globe key to the right along the space bar, the editing menu with its keys, and the same menu with select lit">

</details>

<details>
<summary><b>Your own text on a key</b></summary>

Hold a letter until a pencil shows and let go. Tap **TEXT..**, type your text, tap **set!**, then **YES**: until you do, nothing
is saved. From then on, hold the letter for a moment and let go.

<img src="docs/how-to/own-text-on-a-key.jpg" width="400" alt="Five steps on the keyboard: the pencil over the held letter S, the button TEXT.., the text See you with set!, the button YES, and See you showing over the held S">

</details>

<details>
<summary><b>All your shortcuts in one place</b></summary>

In the Nin4life app, under **08 Shortcuts**, tap **See your shortcuts**. Tap one to change or remove it. From 72.0.12 on.

<img src="docs/how-to/shortcuts-page.png" width="400" alt="The Shortcuts page with made-up examples, such as brb for be right back, and the buttons Change and Remove">

</details>

<details>
<summary><b>Emoji</b></summary>

Hold the globe key, slide up to "emoji" and let go.

<img src="docs/how-to/emoji.jpg" width="400" alt="The menu of the held globe key with emoji marked, and the emoji board in color">

</details>

<details>
<summary><b>Backup and restore</b></summary>

In the Nin4life app, under **04 Backup and restore**. Make a copy before every update, or choose a folder once for a weekly one.
The file holds words you have typed, so don't keep it in a shared folder.

<img src="docs/how-to/backup.png" width="400" alt="The part Backup and restore of the app's page, with Everything, Export, Choose a folder and Import numbered 1 to 4">

</details>

The pictures were drawn on a computer by the keyboard's own engine and the app's own pages (72.0.13), with made-up text. Only
Android's list of keyboards and the open Volla Speech are screenshots from a phone.

## Changes

- Runs on modern arm64-only phones. Some extra documentation here:
  [app/src/main/cpp/README.md](app/src/main/cpp/README.md)
- Multiple memory leaks in the original nintype binary fixed, now should be stable for 30+ min
  open time (indefinitely, really, but not tested for that long)
- Lots of optimizations in the binary, faster frametime and drawing, unnecessary 
  logging/diagnostics/etc. removed, frames no longer get rendered while not visible, 
  rendering paused when not typing to save battery, etc., 
- Should open properly on any input field now without having to close/reopen 
- Password fields of every kind (including PINs) are now detected correctly and characters aren't
  doubled up sometimes (hopefully)
- Number and phone fields open the number pad, date fields the number board,
  and the enter key shows the field's action (go, search, send, etc)
- Input field behavior directly exposed and customizable
- Password manager suggestions (Bitwarden etc.) show up in the keyboard's top
  bar
- Backup and restore of everything in one file, or of settings, shortcuts or learned words in the
  format of the original Nintype, so those go both ways
- Variable haptics
- Newer emoji and kaomoji fonts, so the emoji and kaomoji pickers don't have blank spots.
- A separate button to restart the engine in the app without having to open the nintype menu, so that
  if it freezes (which it shouldn't) you can reset easily
- New settings page and icon

### 72.0.1

- Text tracking rewritten (by [srwi](https://github.com/srwi/keyboard72), with changes): the keyboard asks the
  app for the text around the cursor each time instead of keeping its own copy. The copy went stale when an app
  changed its text, and crashed the keyboard
- When Android takes the keyboard's OpenGL context away, the engine restarts in place (about as long as a first
  start) instead of the app closing

### 72.0.2

Parts of Noorquacker's [Keyboard 67](https://github.com/Noorquacker/keyboard67), fitted to this app:

- Emoji are drawn in color with the phone's own emoji font, on the emoji board and everywhere else in the keyboard
- The emoji board lists newer emoji, as far as the phone can draw them
- Flags, families and skin tones stay whole in the recent emoji, and backspace removes them whole
- The engine starts in the background when the keyboard service does, with the code it needed last time
- Less work per frame and touch in the emulator, and next to none while the keyboard is open but not used

### 72.0.3

- Crash report on the launch page: why the keyboard last closed or stopped taking touches, with the version and
  the app it was up in, to save or share. It has no typed text, learned words or field contents, and stays on the
  phone unless you send it

### 72.0.4

- The app is called Nin4life. The name is set in `app/build.gradle` alone (`appLabel`); the application id and the
  keyboard service keep theirs, so it installs as an update
- A manual on the launch page, with a search: how to type, correct, teach words, use emoji and shortcuts, set
  things up and look after the app. It is one text file, `app/src/main/res/raw/manual.txt`, written fresh from the
  engine's own help pages and tried out against the engine

### 72.0.5

- The manual covers more: symbols with the space bar held, the symbol board under the period key, flicks from the
  space bar, your own shortcuts and actions, the option search and Simple Mode. Its topics were checked against the
  [Nintype Manual](https://www.reddit.com/r/nintype/comments/2wvmsj/manual_the_nintype_manual/) by Secretss and
  others on r/nintype, and only what this engine does is in it

### 72.0.6

- Weekly copy of the learned words: choose a folder once on the launch page, and once a week, while the keyboard is
  open and nobody types, the words export is written there. A new copy is read back before the oldest beyond the
  newest four is removed. Import takes the files like any words export

### 72.0.7

- Better guesses before the keyboard has learned anything: every English word is rated by how often people use it
  (most of the 77,000 had the same rating), 3,400 newer words and 190,000 word pairs are in. On simulated swipes over
  text that was not used for tuning, about a quarter fewer words of everyday text came out wrong, at the same speed.
  Learned words and ratings stay as they are. How it was made, its sources and their terms:
  [research/wordlist](research/wordlist/README.md)
- The first start after this update takes a few seconds longer, because the engine builds its dictionary again

### 72.0.8

- The manual explains the launch page: every kind of input field, its three choices, Incognito, Reset defaults, Extras
  and the crash report

### 72.0.9

- Themes on the launch page: pick one of the engine's 27, change its background color, letters and key shapes, save
  it under a name and pick it again later, or keep all of them in a file. The keyboard shows every choice at once. A
  theme made in the engine's own editor shows up there too, and is saved before another one takes its place
- The background can be see-through, down to 30% solid, with the letters solid
- One theme as before, or one for Android's light mode and one for dark mode
- Nothing looks different until something is chosen
- The keyboard learns from use. Until now only corrections changed how likely a word is; a word you simply use now
  climbs too, a rare one quickly, an everyday one hardly. In simulated typing, after about 10,000 words by one writer,
  about 30% fewer words of that writer's later text came out wrong, and other text was guessed as well as before.
  Fields set to Private teach nothing, and a word you delete or correct soon after does not count
- Deleting a word and typing another teaches the keyboard again which of the two you meant. That had been lost since
  Keyboard 71
- The words export and the weekly copy hold the learned word pairs as well. Older files import as before
- Fixed: the keyboard closed after about 950 swiped words without a restart, because the emulator never used the
  addresses of closed files again
- A word that is deleted and typed again within about a second may come out as another one: the engine's own rule,
  back together with learning from deletions
- Fixed: a word the list writes with a capital, such as a name or a day, lost it once its rating changed, by a
  correction or a thumb. An old fault of the engine that learning from use would have made common
- Less memory: the engine is packed in the APK and only the parts that run are unpacked, freed memory goes back to
  Android when the keyboard rests or is hidden, and the emulator keeps less about the code it translated

### 72.0.10

- Voice typing: a tap on the globe key can open another keyboard, such as a voice keyboard, chosen on the launch page.
  Holding the globe, or sliding on it, opens its menu, and a small microphone marks it. It is off until a keyboard is
  chosen, and the globe is then as it was
- The space bar says "Saved", "Not saved" or "Removed" after the shortcut box closes, for letters, Expandify, pins and
  space with a letter
- Fixed: a tap near the right end of "set!" in the box for a shortcut's text could close it and lose the text, on an
  unseen close button
- Fixed: the keyboard closed when a key's only shortcut was deleted
- Shift with the cursor inside a word switches that word's first letter between capital and small
- One backup of everything: words with their pairs, settings, shortcuts, themes, saved themes and the launch page's
  choices in one file, by hand or once a week. It brings the shortcuts back without a question and asks only about the
  words. The weekly files of 72.0.6 to 72.0.9 still import and are left alone; the first new one is made when the
  keyboard next rests
- The manual has voice typing, paste and clipboard history on a key, shortcuts on space with a letter, the emoji row
  and the joined backup

### 72.0.11

- Fixed: shift with the cursor inside a word could damage it ("what" became "wWhat"). The engine went by where it
  remembered the cursor in the word, which can be a letter off after a slide along the space bar. Now the word is read
  from the text field at that moment, and nothing outside its first part is touched. 72.0.9 had the fault as well
- The manual explains Expandify under its own name, with how to change and remove an entry

### 72.0.12

- An editing menu: slide right from the globe key for cut, copy, paste, the clipboard history, select, select all,
  arrows by character, word and line, delete to the right, undo and redo. The arrows and delete repeat while held. It
  stays open until abc. The board is the engine's own kind (`assets/calc.syskeylayout`, which nothing used)
- New actions for shortcuts, under MORE: editmenu, delete, cut, copy, selectall, undo and redo
- With voice typing off, the globe's menu opens after a short hold, as it does with voice typing on, and not at the
  first touch. The slide to the right needs that moment
- A page that lists all shortcuts and Expandify texts, says how each is used, and changes or removes one
- A `<{...}>` command no longer drops the word being typed when both reach the app at once, and the engine hears at
  once what a cut, a paste or an undo did to the text

### 72.0.13

- Fixed: a word deleted or replaced right after it was typed could stay in the top bar, joined to the next one
  ("fishfish"), and Expandify then looked for that. Compose text fields show a change only once its batch has ended,
  and the engine was told of the text before that. 72.0.9 to 72.0.12 had the fault
- Fixed: a tap at the end of a word still being typed could put the word into the text a second time. The engine takes
  text that ends in its own word for its own typing, so it is now told to let go of the word first
- An app that reports changes late no longer makes the engine lose the word being typed
- Undo and redo are sent as Ctrl+Z and Ctrl+Shift+Z. Android's own command reached only Android's own text fields
- The manual says how to put delete on the quick slide down from backspace

### 72.0.14

- Fixed: turned sideways, the keyboard stayed as narrow and as high as it was upright, and on a foldable it kept the
  size of the other screen. Android makes a new keyboard service each time another keyboard was used in between, voice
  typing for example, but the keyboard went on asking the first one for the size of the screen. Keyboard 71 and 72
  have the same code
- Each screen of a foldable keeps its own size. What was set on RESIZE with the phone open used to count for the small
  screen too. A screen that the app has not seen before starts at the normal size

### 72.0.15

The one-handed keyboard on a wide screen: a phone held sideways, or a foldable opened. The engine kept 50 units (about 100
pixels) free beside the keys whatever the width, so that sideways it covered nearly the whole screen.

![The one-handed keyboard sideways, for each hand, before and after](docs/one-hand-sideways.jpg)

- Fixed: it stays on its side, and starts about as wide as the one-handed keyboard is upright
- Fixed: it is as high as the keyboard for two hands, and no longer rises over the text. A height set on RESIZE with one
  hand is kept
- Fixed: both hands have the same size. What is set for one counts for the other
- Fixed: the arrow that changes hands could go missing. RESIZE now always leaves room for it
- Fixed: SPLIT, CENTER and MOVE on RESIZE took the one-handed keyboard apart. With one hand on, SPLIT and CENTER do
  nothing, also upright, FULLSIZE brings its first size back, and MOVE keeps it near its side
- Fixed: switching to or from one hand just as the keyboard changed its size could store one size in place of the other

## Building

You need JDK 17 and an Android SDK with platform 33, build-tools 33.0.1,
NDK 27.2.12479018 and CMake 3.22.1.

```sh
./build-apk.sh assembleRelease
```

The APK ends up in `app/build/outputs/apk/`. `build-apk.sh` keeps the SDK and
Gradle's cache inside the project folder (`.android-sdk`, `.gradle-home`)
unless `ANDROID_HOME` or `GRADLE_USER_HOME` is set. Only arm64 is built.

An APK updates an installed one, and keeps its words and settings, only if both have the same application id and
signing key and the new one a higher `versionCode` (`app/build.gradle`).

dynarmic is included in `third_party/dynarmic`; `VENDORED.md` there says which
version it is and what was changed.