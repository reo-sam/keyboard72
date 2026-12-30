// The 15 com.jormy.nin.NINLib natives, implemented by running the original
// 32-bit engine (asset nintype/libgl2jni-armeabi.nin) under emulation.
//
// Boot is lazy and happens on the first call that needs the engine; syncTiming
// only records its argument (it arrives on the main thread before the GL
// thread exists) and is replayed with the current time right before boot's
// first init, which keeps the Java-millis/engine-clock anchor consistent.
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <jni.h>
#include <sys/system_properties.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>

#include <atomic>
#include <cstring>
#include <memory>
#include <mutex>

#include "android_java.h"
#include "backup.h"
#include "boot_log.h"
#include "crash_note.h"
#include "edit_menu.h"
#include "engine.h"
#include "log.h"
#include "one_hand.h"
#include "screen_sizes.h"
#include "see_through.h"
#include "shortcut_list.h"
#include "shortcut_note.h"
#include "startup_profile.h"
#include "themes.h"
#include "voice_key.h"
#include "word_caps.h"
#include "word_use.h"

namespace {

constexpr const char* kEngineAsset = "nintype/libgl2jni-armeabi.nin";  // see engine_image.h

std::mutex g_bootLock;
// Never destroyed when the process exits: dynarmic's own statics may be gone by then.
auto& g_java = *new std::unique_ptr<nin::AndroidJavaHost>;
auto& g_engine = *new std::unique_ptr<nin::Engine>;

int64_t nowMillis() {
  timeval tv{};
  gettimeofday(&tv, nullptr);
  return int64_t(tv.tv_sec) * 1000 + tv.tv_usec / 1000;
}

double monotonicMs() {
  timespec ts{};
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return ts.tv_sec * 1e3 + ts.tv_nsec / 1e6;
}

std::unique_ptr<nin::EngineImage> openEngineImage(JNIEnv* env) {
  // The asset stays open while the engine runs, and so does its manager.
  static jobject manager = nullptr;
  if (!manager) {
    jclass utils = env->FindClass("com/jormy/nin/Utils");
    jmethodID get = env->GetStaticMethodID(utils, "assetManager", "()Landroid/content/res/AssetManager;");
    jobject local = env->CallStaticObjectMethod(utils, get);
    manager = env->NewGlobalRef(local);
    env->DeleteLocalRef(local);
    env->DeleteLocalRef(utils);
  }
  AAssetManager* mgr = AAssetManager_fromJava(env, manager);
  AAsset* asset = mgr ? AAssetManager_open(mgr, kEngineAsset, AASSET_MODE_BUFFER) : nullptr;
  if (!asset) {
    NIN_LOGE("engine asset %s missing from the APK", kEngineAsset);
    nin::writeCrashNote("the engine is missing from the app\n");
    std::abort();
  }
  // Stored uncompressed in the APK, so this maps the file.
  auto* data = static_cast<const uint8_t*>(AAsset_getBuffer(asset));
  const size_t size = data ? size_t(AAsset_getLength(asset)) : 0;
  return std::make_unique<nin::EngineImage>(data, size, !AAsset_isAllocated(asset), [asset] { AAsset_close(asset); });
}

// Start-up progress for the keyboard's boot screen (NINLib.engineStage), read
// from the UI thread while the GL thread boots and initializes the engine.
enum Stage : int { kNoEngine = 0, kLoading = 1, kStarting = 2, kBooted = 3, kInitializing = 4, kDrawing = 5, kReady = 6 };
std::atomic<int> g_stage{kNoEngine};
int g_stepsDrawn = 0;  // GL thread

// Starting ahead of time (NINLib.preload): a background thread boots the engine
// and translates the code a start runs, until the keyboard wants the engine.
std::atomic<bool> g_wanted{false};
bool g_preloaded = false;        // the running engine was; guarded by g_bootLock
std::string g_profilePath;       // guarded by g_bootLock until the keyboard is up
size_t g_profileBlocks = 0;      // in the list as loaded or last saved
int g_touches = 0;               // GL thread
constexpr int kTouchesToSave = 200;  // a few words: their code belongs to a smooth start as well

void saveProfile() {
  std::vector<uint64_t> blocks = g_engine->guest().compiledBlocks();
  const size_t count = blocks.size();
  nin::saveStartupProfile(g_profilePath, std::move(blocks), g_profileBlocks);
  g_profileBlocks = std::max(g_profileBlocks, count);
}

void boot(JNIEnv* env) {  // with g_bootLock
  g_java = std::make_unique<nin::AndroidJavaHost>();
  nin::Platform platform;
  // The engine logs several lines per frame; forwarding them to logcat costs
  // a syscall each. Opt in with `adb shell setprop debug.nin.enginelogs 1`.
  char prop[PROP_VALUE_MAX] = {};
  __system_property_get("debug.nin.enginelogs", prop);
  platform.echo_engine_logs = prop[0] == '1';
  platform.before_constructors = [] {
    g_stage = kStarting;
    nin::bootLog(nin::BootLine::Step, "starting engine");
  };
  nin::bootLogBegin();
  nin::bootLog(nin::BootLine::Step, "loading engine");
  g_stage = kLoading;
  g_engine = std::make_unique<nin::Engine>(g_java.get(), platform);
  g_java->setEnv(env);
  std::lock_guard<std::recursive_mutex> engine(g_engine->lock());
  int64_t t0 = nowMillis();
  std::unique_ptr<nin::EngineImage> image = openEngineImage(env);
  char size[48];
  std::snprintf(size, sizeof size, "read libgl2jni.so, %.1f MB (armeabi)", image->size() / 1048576.0);
  nin::bootLog(nin::BootLine::Info, size);
  g_engine->boot(std::move(image));
  g_java->endCall();
  g_stage = kBooted;
  NIN_LOGI("engine booted in %lld ms", (long long)(nowMillis() - t0));
}

// The engine call that is running, for a keyboard that stops responding (NINLib.engineBusy).
std::atomic<double> g_busySince{0};  // 0 when none is
std::atomic<const char*> g_busyIn{""};

// Holds the engine lock for one JNI entry and releases local handles after.
class Entry {
 public:
  Entry(JNIEnv* env, jclass cls) {
    g_wanted = true;
    {
      std::lock_guard<std::mutex> lock(g_bootLock);
      if (!g_engine) boot(env);
      if (g_preloaded) {
        g_preloaded = false;
        nin::bootLogBegin();
        nin::bootLog(nin::BootLine::Step, "engine loaded ahead of time");
      }
    }
    lock_ = std::unique_lock<std::recursive_mutex>(g_engine->lock());
    if (++nesting() == 1) g_busySince = monotonicMs();
    g_java->setEnv(env);
    cls_ = g_java->wrapLocal(cls);
  }
  ~Entry() {
    if (--nesting() > 0) return;
    g_java->endCall();
    g_busySince = 0;
    g_busyIn = "";
  }
  uint32_t cls() const { return cls_; }
  uint32_t str(jstring s) { return g_java->wrapLocal(s); }
  uint64_t call(const char* name, std::vector<uint32_t> words) {
    g_busyIn = name;
    words.insert(words.begin(), {g_engine->guestEnv(), cls_});
    return g_engine->callExport(std::string("Java_com_jormy_nin_NINLib_") + name, words);
  }

 private:
  static int& nesting() {
    static thread_local int n = 0;
    return n;
  }
  std::unique_lock<std::recursive_mutex> lock_;
  uint32_t cls_ = 0;
};

uint32_t bits(float f) {
  uint32_t w;
  std::memcpy(&w, &f, 4);
  return w;
}

bool g_synced = false;

// Lightweight performance log: every 2 s, frames per second and average/max
// time spent in the engine per frame (step) and per touch event, as seen from Java.
struct Stats {
  double windowStart = 0;
  int frames = 0, touches = 0;
  double frameTotal = 0, frameMax = 0, touchTotal = 0, touchMax = 0;
  void frame(double now, double ms) {
    if (windowStart == 0) windowStart = now;
    frames++;
    frameTotal += ms;
    frameMax = std::max(frameMax, ms);
    if (now - windowStart >= 2000) {
      NIN_LOGI("perf: %.0f frames/s, step avg %.2f ms max %.2f ms | touch avg %.2f ms max %.2f ms (%d touches)",
               frames * 1000.0 / (now - windowStart), frameTotal / frames, frameMax,
               touches ? touchTotal / touches : 0.0, touchMax, touches);
      *this = Stats();
      windowStart = now;
    }
  }
  void touch(double ms) {
    touches++;
    touchTotal += ms;
    touchMax = std::max(touchMax, ms);
  }
} g_stats;

// The Java render loop relies on eglSwapBuffers to wait for the display. With
// the screen off (the original app paused rendering on lock; this fork keeps
// it running so the keyboard works on the lock screen), or while the engine is
// idle and draws nothing, the swap returns at once and the loop spins at
// thousands of steps per second. Keep steps at least 4 ms apart: shorter than
// any display's refresh interval, so normal frames never wait.
void paceSteps() {
  constexpr double kMinStepMs = 4.0;
  static double last = 0;  // only the GL thread steps
  double now = monotonicMs();
  if (now - last < kMinStepMs) {
    usleep(useconds_t((kMinStepMs - (now - last)) * 1000));
    now = monotonicMs();
  }
  last = now;
}


void maybeSync(Entry& e) {
  if (g_synced) return;
  g_synced = true;
  // The original synced when the view was created; use the current time so the
  // Java-millis/engine-clock anchor stays consistent after the (slow) boot.
  uint64_t ms = uint64_t(nowMillis());
  e.call("syncTiming", {uint32_t(ms), uint32_t(ms >> 32)});
}

std::string bytesOf(JNIEnv* env, jbyteArray array) {
  std::string bytes(size_t(env->GetArrayLength(array)), '\0');
  env->GetByteArrayRegion(array, 0, jsize(bytes.size()), reinterpret_cast<jbyte*>(bytes.data()));
  return bytes;
}

jbyteArray byteArray(JNIEnv* env, const std::string& bytes) {
  jbyteArray out = env->NewByteArray(jsize(bytes.size()));
  env->SetByteArrayRegion(out, 0, jsize(bytes.size()), reinterpret_cast<const jbyte*>(bytes.data()));
  return out;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_jormy_nin_NINLib_syncTiming(JNIEnv*, jclass, jlong) {
  // Called from the NINView constructor on the main thread: deferred to the
  // first engine call on the GL thread (see maybeSync).
  return 0;
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_init(JNIEnv* env, jclass cls, jint w, jint h, jint sw, jint sh) {
  Entry e(env, cls);
  maybeSync(e);
  int64_t t0 = nowMillis();
  if (g_stage < kInitializing) {
    g_stage = kInitializing;
    nin::bootLog(nin::BootLine::Step, "loading dictionaries + layout");
  }
  nin::noteSurface(w, sw, sh);
  e.call("init", {uint32_t(w), uint32_t(h), uint32_t(sw), uint32_t(sh)});
  if (g_stage == kInitializing) {
    g_stage = kDrawing;
    g_stepsDrawn = 0;
    nin::bootLog(nin::BootLine::Step, "drawing keyboard");
  }
  NIN_LOGI("engine init (%dx%d) in %lld ms", w, h, (long long)(nowMillis() - t0));
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_step(JNIEnv* env, jclass cls) {
  paceSteps();  // before taking the engine lock
  Entry e(env, cls);
  maybeSync(e);
  nin::finishImport(*g_engine);
  nin::countUsedWords(*g_engine);
  double t0 = monotonicMs();
  e.call("step", {});
  nin::finishWordCaps(*g_engine);
  nin::showShortcutNote(*g_engine);
  nin::editMenuStep(*g_engine);
  double t1 = monotonicMs();
  // The first frames after init compile the drawing code (~0.2 s each); the
  // second one shows the whole keyboard.
  if (g_stage == kDrawing && ++g_stepsDrawn >= 2) {
    g_stage = kReady;
    nin::bootLogEnd();
    g_engine->guest().image().startDone();
    saveProfile();
  }
  g_stats.frame(t1, t1 - t0);
}

// Starts the engine before the keyboard is shown (not part of the original API).
// Called on a background thread when the service is created. Boots the engine,
// then translates the code that earlier starts ran (startup_profile.h), a little
// at a time, and stops as soon as the keyboard calls into the engine. Running
// that code is left to the GL thread, which has the EGL context.
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_preload(JNIEnv* env, jclass, jstring path) {
  constexpr size_t kBatch = 32;
  std::vector<uint64_t> blocks;
  {
    std::lock_guard<std::mutex> lock(g_bootLock);
    if (g_profilePath.empty()) {
      const char* chars = env->GetStringUTFChars(path, nullptr);
      g_profilePath = chars ? chars : "";
      if (chars) env->ReleaseStringUTFChars(path, chars);
    }
    if (g_engine) return;
    const bool ahead = !g_wanted;
    boot(env);
    blocks = nin::loadStartupProfile(g_profilePath, g_engine->guest());
    g_profileBlocks = blocks.size();
    if (ahead && !g_wanted) {
      g_preloaded = true;
      nin::bootLogClear();
    }
  }
  const double t0 = monotonicMs();
  size_t done = 0;
  while (done < blocks.size() && !g_wanted) {
    std::lock_guard<std::mutex> lock(g_bootLock);  // the engine can't be restarted meanwhile
    if (!g_engine || g_wanted) break;
    std::lock_guard<std::recursive_mutex> engine(g_engine->lock());
    const size_t n = std::min(kBatch, blocks.size() - done);
    g_engine->guest().precompile(blocks.data() + done, n);
    done += n;
    if (done == blocks.size()) g_engine->guest().image().startDone();
  }
  NIN_LOGI("preload: translated %zu of %zu blocks in %.0f ms", done, blocks.size(), monotonicMs() - t0);
}

// Gives memory back that the engine freed or won't need soon (not part of the
// original API). For when the keyboard rests or is hidden: the engine waits
// meanwhile, about a millisecond.
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_trimMemory(JNIEnv*, jclass) {
  std::lock_guard<std::mutex> lock(g_bootLock);
  if (!g_engine) return;
  std::lock_guard<std::recursive_mutex> engine(g_engine->lock());
  g_engine->guest().trimHeap();
  g_engine->guest().image().trim();
}

// Restart from the launch page (not part of the original API): shuts the
// running engine down so the next call boots a fresh one, which reads boot-time
// settings (the debug.nin.* switches) again. Called on the GL thread, outside any other
// engine call, with the EGL context current (the engine's GL objects are
// released). Every engine call comes from this thread, so none is waiting on
// the engine's lock; the boot lock keeps any other from booting meanwhile.
// Returns whether an engine was running. Its saved state (words, settings) is
// on disk; what it held only in memory is gone, as after a process restart.
JNIEXPORT jboolean JNICALL Java_com_jormy_nin_NINLib_restartEngine(JNIEnv* env, jclass) {
  std::lock_guard<std::mutex> boot(g_bootLock);
  if (!g_engine) return JNI_FALSE;
  {
    std::lock_guard<std::recursive_mutex> engine(g_engine->lock());
    g_java->setEnv(env);
    g_engine->shutdown();
    g_java->releaseGlobals();
  }
  g_engine.reset();
  g_java.reset();
  g_synced = false;
  g_preloaded = false;
  g_stage = kNoEngine;
  NIN_LOGI("engine shut down for a restart");
  return JNI_TRUE;
}

// The boot screen's log lines from `next` on (boot_log.h), as UTF-8 bytes:
// engine lines are not guaranteed to be valid modified UTF-8 for NewStringUTF.
JNIEXPORT jbyteArray JNICALL Java_com_jormy_nin_NINLib_bootLog(JNIEnv* env, jclass, jint next) {
  std::string text = nin::bootLogRead(uint32_t(next));
  jbyteArray out = env->NewByteArray(jsize(text.size()));
  env->SetByteArrayRegion(out, 0, jsize(text.size()), reinterpret_cast<const jbyte*>(text.data()));
  return out;
}

// The file for the shim's own crash note (crash_note.h). No engine needed.
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_setCrashNoteFile(JNIEnv* env, jclass, jstring path) {
  const char* chars = env->GetStringUTFChars(path, nullptr);
  if (chars) nin::setCrashNoteFile(chars);
  if (chars) env->ReleaseStringUTFChars(path, chars);
}

// What the engine is at, from any thread and without waiting for it; null if
// nothing or if it is starting. Names of functions only.
JNIEXPORT jstring JNICALL Java_com_jormy_nin_NINLib_engineBusy(JNIEnv* env, jclass) {
  std::unique_lock<std::mutex> loaded(g_bootLock, std::try_to_lock);  // can't be unloaded meanwhile
  if (!loaded) return env->NewStringUTF("the engine is being started or stopped");
  const double since = g_busySince;
  if (!g_engine || since == 0) return nullptr;
  char head[96];
  std::snprintf(head, sizeof head, "the engine is %.1f s into \"%s\"", (monotonicMs() - since) / 1000, g_busyIn.load());
  return env->NewStringUTF((std::string(head) + "; last call out of it: " + g_engine->guest().lastImport()).c_str());
}

// Start-up progress (Stage above). No locks: polled from the UI thread.
JNIEXPORT jint JNICALL Java_com_jormy_nin_NINLib_engineStage(JNIEnv*, jclass) { return g_stage.load(); }

// The globe key as the way to a voice keyboard (voice_key.h). Whether it is one: any
// thread, no engine needed. Whether it was tapped, once each: on the GL thread after a step.
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_setVoiceKey(JNIEnv*, jclass, jboolean on) { nin::setVoiceKey(on); }

JNIEXPORT jboolean JNICALL Java_com_jormy_nin_NINLib_voiceKeyTapped(JNIEnv*, jclass) { return nin::takeVoiceKeyTap(); }

// How often shift was tapped with the cursor inside a word (word_caps.h), since the last call. On the GL thread after a step.
JNIEXPORT jint JNICALL Java_com_jormy_nin_NINLib_shiftTapsInWord(JNIEnv*, jclass) { return nin::takeWordCapsTaps(); }

// Commands to the text field, from the editing menu's keys that are held and from shortcuts (edit_menu.h), since the last
// call. On the GL thread after a step.
JNIEXPORT jstring JNICALL Java_com_jormy_nin_NINLib_editCommands(JNIEnv* env, jclass) {
  const std::string commands = nin::takeEditCommands();
  return commands.empty() ? nullptr : env->NewStringUTF(commands.c_str());
}

// Back to the letters, for another text field. On the GL thread.
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_closeEditMenu(JNIEnv* env, jclass cls) {
  Entry e(env, cls);
  nin::closeEditMenu(*g_engine);
}

// Whether moving the cursor selects, which the editing menu shows. On the GL thread.
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_setSelecting(JNIEnv*, jclass, jboolean on) { nin::setSelecting(on); }

// How wide the screen is, before init: a one-handed keyboard does not reach across a wide one (one_hand.h).
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_setScreenInches(JNIEnv*, jclass, jfloat width) { nin::setScreenInches(width); }

// The keyboard's sizes as set in the engine, for a phone with more than one screen (screen_sizes.h). On the GL thread.
JNIEXPORT jintArray JNICALL Java_com_jormy_nin_NINLib_readSizes(JNIEnv* env, jclass cls) {
  Entry e(env, cls);
  const std::vector<int32_t> sizes = nin::readSizes(*g_engine);
  if (sizes.empty()) return nullptr;
  jintArray out = env->NewIntArray(jsize(sizes.size()));
  env->SetIntArrayRegion(out, 0, jsize(sizes.size()), sizes.data());
  return out;
}

JNIEXPORT jboolean JNICALL Java_com_jormy_nin_NINLib_writeSizes(JNIEnv* env, jclass cls, jintArray sizes) {
  Entry e(env, cls);
  std::vector<int32_t> numbers(size_t(env->GetArrayLength(sizes)));
  env->GetIntArrayRegion(sizes, 0, jsize(numbers.size()), numbers.data());
  return nin::writeSizes(*g_engine, numbers);
}

// A message on the space bar, UTF-8. On the GL thread.
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_showOnSpaceBar(JNIEnv* env, jclass cls, jbyteArray text) {
  Entry e(env, cls);
  nin::showOnSpaceBar(*g_engine, bytesOf(env, text), 3);
}

// The field's keyboard and return key types (not part of the original API):
// the globals the engine's iOS host set, watched by Moopad::update.
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_setFieldTypes(JNIEnv* env, jclass cls, jint keyboardType,
                                                              jint returnKeyType) {
  Entry e(env, cls);
  g_engine->callExport("_Z27ninkeyboard_on_keyboardtypei", {uint32_t(keyboardType)});
  g_engine->callExport("_Z36ninkeyboard_on_keyboardreturnkeytypei", {uint32_t(returnKeyType)});
}

// Backups for the launch page (not part of the original API). Called on the GL
// thread while the keyboard is shown; see backup.h.
JNIEXPORT jbyteArray JNICALL Java_com_jormy_nin_NINLib_backupExport(JNIEnv* env, jclass cls, jint kind) {
  Entry e(env, cls);
  std::string text;
  if (!nin::exportBackup(*g_engine, kind, text)) return nullptr;
  jbyteArray out = env->NewByteArray(jsize(text.size()));
  env->SetByteArrayRegion(out, 0, jsize(text.size()), reinterpret_cast<const jbyte*>(text.data()));
  return out;
}

JNIEXPORT jint JNICALL Java_com_jormy_nin_NINLib_backupImport(JNIEnv* env, jclass cls, jbyteArray text) {
  Entry e(env, cls);
  std::string bytes(size_t(env->GetArrayLength(text)), '\0');
  env->GetByteArrayRegion(text, 0, jsize(bytes.size()), reinterpret_cast<jbyte*>(bytes.data()));
  return nin::importBackup(*g_engine, bytes);
}

JNIEXPORT jint JNICALL Java_com_jormy_nin_NINLib_backupRestore(JNIEnv* env, jclass cls, jbyteArray text) {
  Entry e(env, cls);
  return nin::restoreBackup(*g_engine, bytesOf(env, text));
}

// One of the user's shortcuts, for the launch page's list (shortcut_list.h). On the GL thread.
JNIEXPORT jboolean JNICALL Java_com_jormy_nin_NINLib_editShortcut(JNIEnv* env, jclass cls, jbyteArray group, jbyteArray key) {
  Entry e(env, cls);
  return nin::editShortcut(*g_engine, bytesOf(env, group), bytesOf(env, key));
}

JNIEXPORT jboolean JNICALL Java_com_jormy_nin_NINLib_removeShortcut(JNIEnv* env, jclass cls, jbyteArray group, jbyteArray key) {
  Entry e(env, cls);
  return nin::removeShortcut(*g_engine, bytesOf(env, group), bytesOf(env, key));
}

// Themes (not part of the original API); see themes.h. Slot: 0 dark, 1 light.
// All on the GL thread.
JNIEXPORT jboolean JNICALL Java_com_jormy_nin_NINLib_writeTheme(JNIEnv* env, jclass cls, jint slot, jbyteArray text) {
  Entry e(env, cls);
  return nin::writeTheme(*g_engine, nin::ThemeSlot(slot), bytesOf(env, text));
}

JNIEXPORT jbyteArray JNICALL Java_com_jormy_nin_NINLib_readTheme(JNIEnv* env, jclass cls, jint slot) {
  Entry e(env, cls);
  std::string text;
  return nin::readTheme(*g_engine, nin::ThemeSlot(slot), text) ? byteArray(env, text) : nullptr;
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_setAppearance(JNIEnv* env, jclass cls, jint slot) {
  Entry e(env, cls);
  nin::setAppearance(*g_engine, nin::ThemeSlot(slot));
}

JNIEXPORT jint JNICALL Java_com_jormy_nin_NINLib_shownTheme(JNIEnv* env, jclass cls) {
  Entry e(env, cls);
  return nin::shownTheme(*g_engine);
}

// Changes some properties of a theme and hands it back, null if the engine
// doesn't take them; themeSpec lists them.
JNIEXPORT jbyteArray JNICALL Java_com_jormy_nin_NINLib_editTheme(JNIEnv* env, jclass cls, jbyteArray text, jbyteArray spec) {
  Entry e(env, cls);
  const std::string edited = nin::editTheme(*g_engine, bytesOf(env, text), bytesOf(env, spec));
  return edited.empty() ? nullptr : byteArray(env, edited);
}

JNIEXPORT jbyteArray JNICALL Java_com_jormy_nin_NINLib_themeSpec(JNIEnv* env, jclass cls, jbyteArray text) {
  Entry e(env, cls);
  return byteArray(env, nin::themeSpec(*g_engine, bytesOf(env, text)));
}

// Any thread; no engine needed.
JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_setBackgroundOpacity(JNIEnv*, jclass, jfloat opacity) {
  nin::setBackgroundOpacity(opacity);
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_memTestStep(JNIEnv* env, jclass cls) {
  Entry e(env, cls);
  e.call("memTestStep", {});
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_onTouchEvent(JNIEnv* env, jclass cls, jint id, jint action, jfloat x,
                                                             jfloat y, jfloat pressure, jfloat size, jlong ms) {
  Entry e(env, cls);
  maybeSync(e);
  if (!nin::editMenuTouch(*g_engine, id, action, x, y)) return;
  const bool opensEditing = nin::steadyFinger(id, action == 0, x, y);
  if (opensEditing) action = 2;
  nin::leaveGlobe(opensEditing);
  double t0 = monotonicMs();
  e.call("onTouchEvent", {uint32_t(id), uint32_t(action), bits(x), bits(y), bits(pressure), bits(size),
                          uint32_t(uint64_t(ms)), uint32_t(uint64_t(ms) >> 32)});
  nin::leaveGlobe(false);
  if (opensEditing) {
    nin::ignoreFinger(id);
    nin::openEditMenu(*g_engine);
  }
  g_stats.touch(monotonicMs() - t0);
  if (g_touches < kTouchesToSave && ++g_touches == kTouchesToSave) saveProfile();
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_onChangeAppOrTextbox(JNIEnv* env, jclass cls, jstring a, jstring b,
                                                                     jstring c) {
  Entry e(env, cls);
  maybeSync(e);
  e.call("onChangeAppOrTextbox", {e.str(a), e.str(b), e.str(c)});
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_onEditorChangeTypeClass(JNIEnv* env, jclass cls, jstring a,
                                                                        jstring b) {
  Entry e(env, cls);
  maybeSync(e);
  e.call("onEditorChangeTypeClass", {e.str(a), e.str(b)});
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_onExternalSelChange(JNIEnv* env, jclass cls) {
  Entry e(env, cls);
  maybeSync(e);
  e.call("onExternalSelChange", {});
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_onTextSelection(JNIEnv* env, jclass cls, jstring a, jstring b,
                                                                jstring c, jstring d) {
  Entry e(env, cls);
  maybeSync(e);
  e.call("onTextSelection", {e.str(a), e.str(b), e.str(c), e.str(d)});
}

JNIEXPORT void JNICALL Java_com_jormy_nin_NINLib_onWordDestruction(JNIEnv* env, jclass cls, jstring a, jstring b) {
  Entry e(env, cls);
  maybeSync(e);
  e.call("onWordDestruction", {e.str(a), e.str(b)});
}

JNIEXPORT jint JNICALL Java_com_jormy_nin_NINLib_processBackspaceAllowance(JNIEnv* env, jclass cls, jstring a,
                                                                         jstring b, jint n) {
  Entry e(env, cls);
  maybeSync(e);
  return jint(uint32_t(e.call("processBackspaceAllowance", {e.str(a), e.str(b), uint32_t(n)})));
}

JNIEXPORT jint JNICALL Java_com_jormy_nin_NINLib_getUnicodeBackIndex(JNIEnv* env, jclass cls, jstring s, jint i) {
  Entry e(env, cls);
  return jint(uint32_t(e.call("getUnicodeBackIndex", {e.str(s), uint32_t(i)})));
}

JNIEXPORT jint JNICALL Java_com_jormy_nin_NINLib_getUnicodeFrontIndex(JNIEnv* env, jclass cls, jstring s, jint i) {
  Entry e(env, cls);
  return jint(uint32_t(e.call("getUnicodeFrontIndex", {e.str(s), uint32_t(i)})));
}

JNIEXPORT jlong JNICALL Java_com_jormy_nin_NINLib_processSoftKeyboardCursorMovementLeft(JNIEnv* env, jclass cls,
                                                                                      jstring s) {
  Entry e(env, cls);
  maybeSync(e);
  return jlong(e.call("processSoftKeyboardCursorMovementLeft", {e.str(s)}));
}

JNIEXPORT jlong JNICALL Java_com_jormy_nin_NINLib_processSoftKeyboardCursorMovementRight(JNIEnv* env, jclass cls,
                                                                                       jstring s) {
  Entry e(env, cls);
  maybeSync(e);
  return jlong(e.call("processSoftKeyboardCursorMovementRight", {e.str(s)}));
}

}  // extern "C"
