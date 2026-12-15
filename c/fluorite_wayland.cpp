// Wayland の frame callback(kitty / foot と同じフレーム制御)の C shim。
// GLFW が Wayland で動いている時だけ使う。wl_surface.frame を swap の直前に要求し、コンポジタが「次のフレームを描いてよい」と
// 返すまで次の描画を待つ。swap interval は常に 0 にできるので、eglSwapBuffers が vsync で止まらず、その間も PTY を読める。
// libwayland-client は GLFW 3.4 が dlopen したものを RTLD_NOLOAD で借りる(同じインスタンスでないとプロキシを共有できない)。
// コールバックは glfwPollEvents の中(メインスレッド)で届く。スレッドは使わない。
#include <dlfcn.h>
#include <cstdint>

namespace {
struct wl_proxy;
struct wl_interface;
typedef void (*DoneFn)(void* data, wl_proxy* cb, uint32_t time);
struct CallbackListener { DoneFn done; };

typedef wl_proxy* (*MarshalFlagsFn)(wl_proxy*, uint32_t, const wl_interface*, uint32_t, uint32_t, ...);
typedef int (*AddListenerFn)(wl_proxy*, void (**)(void), void*);
typedef void (*DestroyFn)(wl_proxy*);
typedef uint32_t (*GetVersionFn)(wl_proxy*);
typedef int (*DisplayFdFn)(void*);
typedef int (*GetPlatformFn)();
typedef void* (*GetWlWindowFn)(void*);
typedef void* (*GetWlDisplayFn)();

constexpr int kGlfwPlatformWayland = 0x00060003;
constexpr uint32_t kWlSurfaceFrame = 3;

MarshalFlagsFn marshalFlags = nullptr;
AddListenerFn addListener = nullptr;
DestroyFn destroyProxy = nullptr;
GetVersionFn getVersion = nullptr;
const wl_interface* callbackInterface = nullptr;
wl_proxy* surface = nullptr;
int displayFd = -1;
void* wlDisplay = nullptr;
wl_proxy* pending = nullptr;
long long dones = 0;
long long requests = 0;

void onDone(void*, wl_proxy* cb, uint32_t) {
  if (cb == pending) pending = nullptr;
  destroyProxy(cb);
  dones++;
}
CallbackListener listener = {onDone};
}

extern "C" {
// glfwWindow(GLFWwindow*)が Wayland のウィンドウなら準備して 1、それ以外(X11 / 関数が無い)は 0
int fl_wl_init(void* glfwWindow) {
  surface = nullptr;
  pending = nullptr;
  displayFd = -1;
  wlDisplay = nullptr;
  if (glfwWindow == nullptr) return 0;
  auto getPlatform = (GetPlatformFn)dlsym(RTLD_DEFAULT, "glfwGetPlatform");
  auto getWlWindow = (GetWlWindowFn)dlsym(RTLD_DEFAULT, "glfwGetWaylandWindow");
  auto getWlDisplay = (GetWlDisplayFn)dlsym(RTLD_DEFAULT, "glfwGetWaylandDisplay");
  if (getPlatform == nullptr || getWlWindow == nullptr || getWlDisplay == nullptr) return 0;
  if (getPlatform() != kGlfwPlatformWayland) return 0;
  void* lib = dlopen("libwayland-client.so.0", RTLD_NOW | RTLD_NOLOAD);
  if (lib == nullptr) return 0;
  marshalFlags = (MarshalFlagsFn)dlsym(lib, "wl_proxy_marshal_flags");
  addListener = (AddListenerFn)dlsym(lib, "wl_proxy_add_listener");
  destroyProxy = (DestroyFn)dlsym(lib, "wl_proxy_destroy");
  getVersion = (GetVersionFn)dlsym(lib, "wl_proxy_get_version");
  callbackInterface = (const wl_interface*)dlsym(lib, "wl_callback_interface");
  auto displayGetFd = (DisplayFdFn)dlsym(lib, "wl_display_get_fd");
  // 参照カウントを戻す(GLFW が持っている限りアンロードされない)
  dlclose(lib);
  if (!marshalFlags || !addListener || !destroyProxy || !getVersion || !callbackInterface || !displayGetFd) return 0;
  void* dpy = getWlDisplay();
  surface = (wl_proxy*)getWlWindow(glfwWindow);
  if (dpy == nullptr || surface == nullptr) {
    surface = nullptr;
    return 0;
  }
  displayFd = displayGetFd(dpy);
  wlDisplay = dpy;
  return 1;
}

// 次の swap(= wl_surface.commit)に frame callback の要求を載せる。前の要求が未完了なら何もしない(重ねない)
void fl_wl_request_frame() {
  if (surface == nullptr || pending != nullptr) return;
  wl_proxy* cb = marshalFlags(surface, kWlSurfaceFrame, callbackInterface, getVersion(surface), 0, nullptr);
  if (cb == nullptr) return;
  addListener(cb, (void (**)(void))&listener, nullptr);
  pending = cb;
  requests++;
}

// 要求した frame callback がまだ届いていなければ 1
int fl_wl_frame_pending() { return pending != nullptr ? 1 : 0; }

// 長く届かない(隠れたウィンドウ等)時の打ち切り: 未完了の要求を捨てる(届いた時の done はそのまま破棄される)
void fl_wl_abandon_frame() { pending = nullptr; }

int fl_wl_display_fd() { return displayFd; }
long long fl_wl_requests() { return requests; }
long long fl_wl_dones() { return dones; }
}

// ======================================================================================================================
// M20: zwp_text_input_v3(Wayland の IME 連携。クライアント側のプロトコル)。
// fcitx5 などの IME はコンポジタ経由で text_input_v3 のイベント(preedit_string / commit_string / delete_surrounding_text / done)を
// このクライアントへ送ってくる。こちらは enter で enable → set_* → commit を送り、カーソル位置の矩形と周辺テキストを報告する。
// zwp_input_method_v2 は IME 本体(fcitx5 など)が使う側のプロトコルで、端末のようなクライアントが束ねるものではない(束ねると IME の席を奪う)。
// プロトコルのインターフェース表は wayland-scanner の出力と同じ内容を手で持つ(ヘッダ・生成コードに依存しない)。
// イベントは固定長のキューに溜め、Scala 側が fl_im_next で取り出す(C から Scala へのコールバックは使わない)。
// コールバックは glfwPollEvents の中(メインスレッド)で届く。スレッドは使わない。
// ======================================================================================================================
namespace {
struct wl_message {
  const char* name;
  const char* signature;
  const wl_interface** types;
};
struct wl_interface {
  const char* name;
  int version;
  int method_count;
  const wl_message* methods;
  int event_count;
  const wl_message* events;
};
struct wl_event_queue;

typedef wl_proxy* (*GetQueueFn)(void*);
typedef wl_event_queue* (*CreateQueueFn)(void*);
typedef int (*RoundtripQueueFn)(void*, wl_event_queue*);
typedef void (*SetQueueFn)(wl_proxy*, wl_event_queue*);
typedef void (*DestroyQueueFn)(wl_event_queue*);
typedef int (*FlushFn)(void*);
struct RegistryListener {
  void (*global)(void*, wl_proxy*, uint32_t, const char*, uint32_t);
  void (*globalRemove)(void*, wl_proxy*, uint32_t);
};
struct TextInputListener {
  void (*enter)(void*, wl_proxy*, wl_proxy*);
  void (*leave)(void*, wl_proxy*, wl_proxy*);
  void (*preeditString)(void*, wl_proxy*, const char*, int32_t, int32_t);
  void (*commitString)(void*, wl_proxy*, const char*);
  void (*deleteSurroundingText)(void*, wl_proxy*, uint32_t, uint32_t);
  void (*done)(void*, wl_proxy*, uint32_t);
};

const wl_interface* nullTypes[4] = {nullptr, nullptr, nullptr, nullptr};
const wl_interface* tiSurfaceTypes[1] = {nullptr};  // wl_surface(初期化で埋める)
const wl_interface* mgrGetTypes[2] = {nullptr, nullptr};  // zwp_text_input_v3, wl_seat(初期化で埋める)

wl_message tiRequests[8] = {
    {"destroy", "", nullTypes},
    {"enable", "", nullTypes},
    {"disable", "", nullTypes},
    {"set_surrounding_text", "sii", nullTypes},
    {"set_text_change_cause", "u", nullTypes},
    {"set_content_type", "uu", nullTypes},
    {"set_cursor_rectangle", "iiii", nullTypes},
    {"commit", "", nullTypes},
};
wl_message tiEvents[6] = {
    {"enter", "o", tiSurfaceTypes},
    {"leave", "o", tiSurfaceTypes},
    {"preedit_string", "?sii", nullTypes},
    {"commit_string", "?s", nullTypes},
    {"delete_surrounding_text", "uu", nullTypes},
    {"done", "u", nullTypes},
};
wl_message mgrRequests[2] = {
    {"destroy", "", nullTypes},
    {"get_text_input", "no", mgrGetTypes},
};
wl_interface tiInterface = {"zwp_text_input_v3", 1, 8, tiRequests, 6, tiEvents};
wl_interface mgrInterface = {"zwp_text_input_manager_v3", 1, 2, mgrRequests, 0, nullptr};

constexpr uint32_t kRegistryBind = 0;
constexpr uint32_t kDisplayGetRegistry = 1;
constexpr uint32_t kMgrGetTextInput = 1;
constexpr uint32_t kTiEnable = 1;
constexpr uint32_t kTiDisable = 2;
constexpr uint32_t kTiSetSurroundingText = 3;
constexpr uint32_t kTiSetTextChangeCause = 4;
constexpr uint32_t kTiSetContentType = 5;
constexpr uint32_t kTiSetCursorRectangle = 6;
constexpr uint32_t kTiCommit = 7;

SetQueueFn setQueue = nullptr;
FlushFn flushDisplay = nullptr;
wl_proxy* imManager = nullptr;
wl_proxy* imSeat = nullptr;
wl_proxy* textInput = nullptr;
uint32_t imSerial = 0;

// registry の global を拾う(最初の wl_seat と text_input_manager_v3)
const wl_interface* seatInterface = nullptr;
uint32_t seatName = 0, seatVersion = 0, mgrName = 0, mgrVersion = 0;
void onGlobal(void*, wl_proxy*, uint32_t name, const char* iface, uint32_t version) {
  if (iface == nullptr) return;
  if (seatName == 0 && __builtin_strcmp(iface, "wl_seat") == 0) {
    seatName = name;
    seatVersion = version < 1 ? version : 1;
  } else if (mgrName == 0 && __builtin_strcmp(iface, "zwp_text_input_manager_v3") == 0) {
    mgrName = name;
    mgrVersion = 1;
  }
}
void onGlobalRemove(void*, wl_proxy*, uint32_t) {}
RegistryListener registryListener = {onGlobal, onGlobalRemove};

// ---- イベントのキュー
constexpr int kQueueSize = 64;
constexpr int kTextMax = 2048;
struct ImeEvent {
  int kind;  // 1 enter / 2 leave / 3 preedit / 4 commit_string / 5 delete_surrounding / 6 done
  int a, b;
  int len;
  char text[kTextMax];
};
ImeEvent queue[kQueueSize];
int qHead = 0, qCount = 0;
ImeEvent current;

ImeEvent* push(int kind, int a, int b) {
  if (qCount >= kQueueSize) return nullptr;
  ImeEvent* e = &queue[(qHead + qCount) % kQueueSize];
  e->kind = kind;
  e->a = a;
  e->b = b;
  e->len = 0;
  e->text[0] = 0;
  qCount++;
  return e;
}
void setText(ImeEvent* e, const char* text) {
  if (e == nullptr || text == nullptr) return;
  int n = 0;
  while (text[n] != 0 && n < kTextMax - 1) n++;
  // UTF-8 の途中で切らない
  if (text[n] != 0) while (n > 0 && (((unsigned char)text[n]) & 0xC0) == 0x80) n--;
  for (int i = 0; i < n; i++) e->text[i] = text[i];
  e->text[n] = 0;
  e->len = n;
}

void onEnter(void*, wl_proxy*, wl_proxy*) { push(1, 0, 0); }
void onLeave(void*, wl_proxy*, wl_proxy*) { push(2, 0, 0); }
void onPreedit(void*, wl_proxy*, const char* text, int32_t b, int32_t e) { setText(push(3, b, e), text); }
void onCommitString(void*, wl_proxy*, const char* text) { setText(push(4, 0, 0), text); }
void onDelete(void*, wl_proxy*, uint32_t before, uint32_t after) { push(5, (int)before, (int)after); }
void onTiDone(void*, wl_proxy*, uint32_t serial) {
  // done は欠かせない(取りこぼすと preedit が確定しない)ので、満杯なら最も古いものを捨てて場所を作る
  if (qCount >= kQueueSize) {
    qHead = (qHead + 1) % kQueueSize;
    qCount--;
  }
  push(6, (int)serial, 0);
}
TextInputListener textInputListener = {onEnter, onLeave, onPreedit, onCommitString, onDelete, onTiDone};

}  // namespace

extern "C" {
// fl_wl_init が成功した後に呼ぶ。zwp_text_input_manager_v3 を束ねて text_input を作れたら 1(コンポジタが対応していない等は 0)
int fl_im_init() {
  textInput = nullptr;
  qHead = qCount = 0;
  imSerial = 0;
  if (wlDisplay == nullptr || marshalFlags == nullptr || addListener == nullptr || destroyProxy == nullptr) return 0;
  void* lib = dlopen("libwayland-client.so.0", RTLD_NOW | RTLD_NOLOAD);
  if (lib == nullptr) return 0;
  auto createQueue = (CreateQueueFn)dlsym(lib, "wl_display_create_queue");
  auto roundtripQueue = (RoundtripQueueFn)dlsym(lib, "wl_display_roundtrip_queue");
  auto destroyQueue = (DestroyQueueFn)dlsym(lib, "wl_event_queue_destroy");
  setQueue = (SetQueueFn)dlsym(lib, "wl_proxy_set_queue");
  flushDisplay = (FlushFn)dlsym(lib, "wl_display_flush");
  auto registryIf = (const wl_interface*)dlsym(lib, "wl_registry_interface");
  seatInterface = (const wl_interface*)dlsym(lib, "wl_seat_interface");
  auto surfaceIf = (const wl_interface*)dlsym(lib, "wl_surface_interface");
  dlclose(lib);
  if (!createQueue || !roundtripQueue || !destroyQueue || !setQueue || !flushDisplay || !registryIf || !seatInterface || !surfaceIf) return 0;
  tiSurfaceTypes[0] = surfaceIf;
  mgrGetTypes[0] = &tiInterface;
  mgrGetTypes[1] = seatInterface;

  // GLFW のイベントを巻き込まないよう、registry は専用のキューで往復する
  wl_event_queue* q = createQueue(wlDisplay);
  if (q == nullptr) return 0;
  wl_proxy* registry = marshalFlags((wl_proxy*)wlDisplay, kDisplayGetRegistry, registryIf, getVersion((wl_proxy*)wlDisplay), 0, nullptr);
  if (registry == nullptr) {
    destroyQueue(q);
    return 0;
  }
  setQueue(registry, q);
  seatName = mgrName = 0;
  addListener(registry, (void (**)(void))&registryListener, nullptr);
  roundtripQueue(wlDisplay, q);
  int ok = 0;
  if (seatName != 0 && mgrName != 0) {
    imSeat = marshalFlags(registry, kRegistryBind, seatInterface, seatVersion, 0, seatName, seatInterface->name, seatVersion, nullptr);
    imManager = marshalFlags(registry, kRegistryBind, &mgrInterface, mgrVersion, 0, mgrName, mgrInterface.name, mgrVersion, nullptr);
    if (imSeat != nullptr && imManager != nullptr) {
      // 束ねたものはイベントを既定のキュー(GLFW が glfwPollEvents で回すもの)へ移す。text_input は manager のキューを引き継ぐので先に移す
      setQueue(imSeat, nullptr);
      setQueue(imManager, nullptr);
      textInput = marshalFlags(imManager, kMgrGetTextInput, &tiInterface, 1, 0, nullptr, imSeat);
      if (textInput != nullptr) {
        addListener(textInput, (void (**)(void))&textInputListener, nullptr);
        ok = 1;
      }
    }
  }
  destroyProxy(registry);
  destroyQueue(q);
  if (flushDisplay != nullptr) flushDisplay(wlDisplay);
  return ok;
}

void fl_im_enable() { if (textInput != nullptr) marshalFlags(textInput, kTiEnable, nullptr, 1, 0); }
void fl_im_disable() { if (textInput != nullptr) marshalFlags(textInput, kTiDisable, nullptr, 1, 0); }
// text は NUL 終端の UTF-8(4000 バイトまで)。cursor / anchor はそのバイト位置
void fl_im_set_surrounding(const char* text, int cursor, int anchor) {
  if (textInput != nullptr) marshalFlags(textInput, kTiSetSurroundingText, nullptr, 1, 0, text, (int32_t)cursor, (int32_t)anchor);
}
// cause: 0 = input method(IME 自身の変更)、1 = other
void fl_im_set_change_cause(unsigned cause) {
  if (textInput != nullptr) marshalFlags(textInput, kTiSetTextChangeCause, nullptr, 1, 0, (uint32_t)cause);
}
void fl_im_set_content_type(unsigned hint, unsigned purpose) {
  if (textInput != nullptr) marshalFlags(textInput, kTiSetContentType, nullptr, 1, 0, (uint32_t)hint, (uint32_t)purpose);
}
// サーフェスのローカル座標(論理ピクセル)
void fl_im_set_cursor_rect(int x, int y, int w, int h) {
  if (textInput != nullptr) marshalFlags(textInput, kTiSetCursorRectangle, nullptr, 1, 0, (int32_t)x, (int32_t)y, (int32_t)w, (int32_t)h);
}
// 溜めた状態を確定する。送った commit の通し番号(done の serial と突き合わせる)を返す
unsigned fl_im_commit() {
  if (textInput == nullptr) return 0;
  marshalFlags(textInput, kTiCommit, nullptr, 1, 0);
  imSerial++;
  if (flushDisplay != nullptr && wlDisplay != nullptr) flushDisplay(wlDisplay);
  return imSerial;
}
// 溜まったイベントを 1 つ取り出す。無ければ 0。kind は上の ImeEvent の通り。文字列は直後の fl_im_text で読む
int fl_im_next(int* kind, int* a, int* b) {
  if (qCount == 0) return 0;
  current = queue[qHead];
  qHead = (qHead + 1) % kQueueSize;
  qCount--;
  *kind = current.kind;
  *a = current.a;
  *b = current.b;
  return 1;
}
// 直前に取り出したイベントの文字列(UTF-8、NUL 終端)を buf へ写し、バイト数を返す
int fl_im_text(char* buf, int cap) {
  int n = current.len < cap - 1 ? current.len : cap - 1;
  if (n < 0) return 0;
  for (int i = 0; i < n; i++) buf[i] = current.text[i];
  buf[n] = 0;
  return n;
}
}
