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

// ======================================================================================================================
// M21: zwp_primary_selection_v1(Wayland の PRIMARY selection)。
// GLFW には CLIPBOARD しか無いので、選択(PRIMARY)は自前で出し入れする。M20 と同じ流儀:
// インターフェース表は手で持つ(wayland-scanner の出力と同じ内容)、libwayland-client は RTLD_NOLOAD で借りる、
// registry は専用キューで往復する、コールバックは glfwPollEvents の中(メインスレッド)で届く、スレッドは使わない。
// text_input 用の wl_seat とは別に bind する(text_input が無いコンポジタでも PRIMARY が動くように)。
//  - 出す: fl_ps_set(text) で source を作って set_selection。serial は専用の wl_pointer listener が記録した直近のボタン serial(無ければ 0)
//  - 受ける: selection イベントで外部の offer を覚え、fl_ps_request() で receive(pipe)、fl_ps_poll() が毎フレーム非同期に読む
// 自分が selection の持ち主の間は fl_ps_owns() が 1 を返す(その間の貼り付けは Scala 側が自分のテキストを使う。自分への receive は待たない)。
// ======================================================================================================================
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

namespace {
struct PsOffer;
struct PsDeviceListener {
  void (*dataOffer)(void*, wl_proxy*, wl_proxy*);
  void (*selection)(void*, wl_proxy*, wl_proxy*);
};
struct PsOfferListener { void (*offer)(void*, wl_proxy*, const char*); };
struct PsSourceListener {
  void (*send)(void*, wl_proxy*, const char*, int32_t);
  void (*cancelled)(void*, wl_proxy*);
};
struct PsSeatListener {
  void (*capabilities)(void*, wl_proxy*, uint32_t);
  void (*name)(void*, wl_proxy*, const char*);
};
struct PsPointerListener {
  void (*enter)(void*, wl_proxy*, uint32_t, wl_proxy*, int32_t, int32_t);
  void (*leave)(void*, wl_proxy*, uint32_t, wl_proxy*);
  void (*motion)(void*, wl_proxy*, uint32_t, int32_t, int32_t);
  void (*button)(void*, wl_proxy*, uint32_t, uint32_t, uint32_t, uint32_t);
  void (*axis)(void*, wl_proxy*, uint32_t, uint32_t, int32_t);
};

const wl_interface* psSourceTypes[1] = {nullptr};   // create_source の new_id(zwp_primary_selection_source_v1)
const wl_interface* psGetDeviceTypes[2] = {nullptr, nullptr};  // zwp_primary_selection_device_v1, wl_seat
const wl_interface* psDataOfferTypes[1] = {nullptr};  // data_offer の new_id / selection の offer
const wl_interface* psSetSelTypes[2] = {nullptr, nullptr};  // ?source, (serial は型なし)

wl_message psMgrRequests[3] = {
    {"create_source", "n", psSourceTypes},
    {"get_device", "no", psGetDeviceTypes},
    {"destroy", "", nullTypes},
};
wl_message psDevRequests[2] = {
    {"set_selection", "?ou", psSetSelTypes},
    {"destroy", "", nullTypes},
};
wl_message psDevEvents[2] = {
    {"data_offer", "n", psDataOfferTypes},
    {"selection", "?o", psDataOfferTypes},
};
wl_message psOfferRequests[2] = {
    {"receive", "sh", nullTypes},
    {"destroy", "", nullTypes},
};
wl_message psOfferEvents[1] = {{"offer", "s", nullTypes}};
wl_message psSourceRequests[2] = {
    {"offer", "s", nullTypes},
    {"destroy", "", nullTypes},
};
wl_message psSourceEvents[2] = {
    {"send", "sh", nullTypes},
    {"cancelled", "", nullTypes},
};
wl_interface psMgrInterface = {"zwp_primary_selection_device_manager_v1", 1, 3, psMgrRequests, 0, nullptr};
wl_interface psDevInterface = {"zwp_primary_selection_device_v1", 1, 2, psDevRequests, 2, psDevEvents};
wl_interface psOfferInterface = {"zwp_primary_selection_offer_v1", 1, 2, psOfferRequests, 1, psOfferEvents};
wl_interface psSourceInterface = {"zwp_primary_selection_source_v1", 1, 2, psSourceRequests, 2, psSourceEvents};

constexpr uint32_t kPsMgrCreateSource = 0;
constexpr uint32_t kPsMgrGetDevice = 1;
constexpr uint32_t kPsDevSetSelection = 0;
constexpr uint32_t kPsOfferReceive = 0;
constexpr uint32_t kPsOfferDestroy = 1;
constexpr uint32_t kPsSourceOffer = 0;
constexpr uint32_t kPsSourceDestroy = 1;
constexpr uint32_t kSeatGetPointer = 0;
constexpr uint32_t kMarshalDestroy = 1;  // WL_MARSHAL_FLAG_DESTROY
constexpr uint32_t kSeatCapPointer = 1;

const wl_interface* psPointerInterface = nullptr;
wl_proxy* psSeat = nullptr;
wl_proxy* psManager = nullptr;
wl_proxy* psDevice = nullptr;
wl_proxy* psPointer = nullptr;
uint32_t psLastSerial = 0;

// registry の global を拾う(最初の wl_seat と primary_selection_device_manager_v1)
uint32_t psSeatName = 0, psSeatVersion = 0, psMgrName = 0;
void onPsGlobal(void*, wl_proxy*, uint32_t name, const char* iface, uint32_t version) {
  if (iface == nullptr) return;
  if (psSeatName == 0 && __builtin_strcmp(iface, "wl_seat") == 0) {
    psSeatName = name;
    psSeatVersion = version < 1 ? version : 1;
  } else if (psMgrName == 0 && __builtin_strcmp(iface, "zwp_primary_selection_device_manager_v1") == 0) {
    psMgrName = name;
  }
}
void onPsGlobalRemove(void*, wl_proxy*, uint32_t) {}
RegistryListener psRegistryListener = {onPsGlobal, onPsGlobalRemove};

// ---- ポインタのボタン serial(set_selection に渡す)
void onPtrEnter(void*, wl_proxy*, uint32_t, wl_proxy*, int32_t, int32_t) {}
void onPtrLeave(void*, wl_proxy*, uint32_t, wl_proxy*) {}
void onPtrMotion(void*, wl_proxy*, uint32_t, int32_t, int32_t) {}
void onPtrButton(void*, wl_proxy*, uint32_t serial, uint32_t, uint32_t, uint32_t) { psLastSerial = serial; }
void onPtrAxis(void*, wl_proxy*, uint32_t, uint32_t, int32_t) {}
PsPointerListener psPointerListener = {onPtrEnter, onPtrLeave, onPtrMotion, onPtrButton, onPtrAxis};

void onPsSeatCaps(void*, wl_proxy*, uint32_t caps) {
  if ((caps & kSeatCapPointer) != 0 && psPointer == nullptr && psSeat != nullptr && psPointerInterface != nullptr) {
    psPointer = marshalFlags(psSeat, kSeatGetPointer, psPointerInterface, 1, 0, nullptr);
    if (psPointer != nullptr) addListener(psPointer, (void (**)(void))&psPointerListener, nullptr);
  }
}
void onPsSeatName(void*, wl_proxy*, const char*) {}
PsSeatListener psSeatListener = {onPsSeatCaps, onPsSeatName};

// ---- 外部の offer(受ける側)
constexpr int kOfferPool = 8;
constexpr uint32_t kMimeUtf8 = 1, kMimePlain = 2, kMimeUtf8String = 4, kMimeText = 8, kMimeString = 16;
struct PsOffer {
  wl_proxy* proxy;  // 空きは nullptr
  uint32_t mimes;
};
PsOffer psOffers[kOfferPool];
PsOffer* psCurrent = nullptr;  // 今の selection の offer(無ければ nullptr)

void onOfferMime(void* data, wl_proxy*, const char* mime) {
  PsOffer* o = (PsOffer*)data;
  if (o == nullptr || mime == nullptr) return;
  if (__builtin_strcmp(mime, "text/plain;charset=utf-8") == 0) o->mimes |= kMimeUtf8;
  else if (__builtin_strcmp(mime, "text/plain") == 0) o->mimes |= kMimePlain;
  else if (__builtin_strcmp(mime, "UTF8_STRING") == 0) o->mimes |= kMimeUtf8String;
  else if (__builtin_strcmp(mime, "TEXT") == 0) o->mimes |= kMimeText;
  else if (__builtin_strcmp(mime, "STRING") == 0) o->mimes |= kMimeString;
}
PsOfferListener psOfferListener = {onOfferMime};

void releaseOffer(PsOffer* o) {
  if (o == nullptr || o->proxy == nullptr) return;
  marshalFlags(o->proxy, kPsOfferDestroy, nullptr, 1, kMarshalDestroy);
  o->proxy = nullptr;
  o->mimes = 0;
}
void onDataOffer(void*, wl_proxy*, wl_proxy* offer) {
  if (offer == nullptr) return;
  PsOffer* slot = nullptr;
  for (int i = 0; i < kOfferPool; i++)
    if (psOffers[i].proxy == nullptr) { slot = &psOffers[i]; break; }
  if (slot == nullptr) {
    // プールが満杯(selection の来ない offer が溜まった): 現在のもの以外を 1 つ捨てて使う
    for (int i = 0; i < kOfferPool; i++)
      if (&psOffers[i] != psCurrent) { releaseOffer(&psOffers[i]); slot = &psOffers[i]; break; }
  }
  if (slot == nullptr) {
    marshalFlags(offer, kPsOfferDestroy, nullptr, 1, kMarshalDestroy);
    return;
  }
  slot->proxy = offer;
  slot->mimes = 0;
  addListener(offer, (void (**)(void))&psOfferListener, slot);
}
void onPsSelection(void*, wl_proxy*, wl_proxy* offer) {
  psCurrent = nullptr;
  for (int i = 0; i < kOfferPool; i++)
    if (psOffers[i].proxy != nullptr && psOffers[i].proxy == offer) psCurrent = &psOffers[i];
  // 今の selection 以外の offer は不要
  for (int i = 0; i < kOfferPool; i++)
    if (&psOffers[i] != psCurrent) releaseOffer(&psOffers[i]);
}
PsDeviceListener psDeviceListener = {onDataOffer, onPsSelection};

// ---- 自分の source(出す側)
wl_proxy* psSource = nullptr;
char* psText = nullptr;
int psTextLen = 0;
constexpr int kWriters = 4;
struct PsWriter { int fd; int off; char* data; int len; };
PsWriter psWriters[kWriters];

void closeWriter(PsWriter* w) {
  if (w->fd >= 0) close(w->fd);
  if (w->data != nullptr) free(w->data);
  w->fd = -1;
  w->data = nullptr;
}
// 書けるだけ書く(ノンブロッキング)。終わったら(または相手が閉じたら)閉じる
void pumpWriter(PsWriter* w) {
  while (w->fd >= 0 && w->off < w->len) {
    ssize_t n = write(w->fd, w->data + w->off, (size_t)(w->len - w->off));
    if (n > 0) { w->off += (int)n; continue; }
    if (n < 0 && errno == EINTR) continue;
    if (n < 0 && errno == EAGAIN) return;  // pipe が一杯。次のフレームで続ける
    break;  // EPIPE など: 諦める
  }
  closeWriter(w);
}
void onSourceSend(void*, wl_proxy*, const char*, int32_t fd) {
  PsWriter* slot = nullptr;
  for (int i = 0; i < kWriters; i++)
    if (psWriters[i].fd < 0) { slot = &psWriters[i]; break; }
  if (slot == nullptr || psText == nullptr || psTextLen <= 0) {
    close(fd);
    return;
  }
  char* copy = (char*)malloc((size_t)psTextLen);
  if (copy == nullptr) {
    close(fd);
    return;
  }
  for (int i = 0; i < psTextLen; i++) copy[i] = psText[i];
  int fl = fcntl(fd, F_GETFL);
  if (fl >= 0) fcntl(fd, F_SETFL, fl | O_NONBLOCK);
  slot->fd = fd;
  slot->off = 0;
  slot->data = copy;
  slot->len = psTextLen;
  pumpWriter(slot);
}
void onSourceCancelled(void*, wl_proxy* src) {
  if (src == psSource) psSource = nullptr;
  marshalFlags(src, kPsSourceDestroy, nullptr, 1, kMarshalDestroy);
}
PsSourceListener psSourceListener = {onSourceSend, onSourceCancelled};

// ---- 受信(1 回に 1 つ)
constexpr int kRecvMax = 1 << 20;  // 1 MiB
constexpr long long kRecvTimeoutMs = 1000;
int psRecvFd = -1;
char* psRecvBuf = nullptr;
int psRecvLen = 0;
long long psRecvStart = 0;
int psRecvState = 0;  // 0 なし / 1 受信中 / 2 完了(結果あり) / 3 失敗
long long nowMs() {
  timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return (long long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}
void endRecv(int state) {
  if (psRecvFd >= 0) close(psRecvFd);
  psRecvFd = -1;
  psRecvState = state;
  if (state != 2 && psRecvBuf != nullptr) {
    free(psRecvBuf);
    psRecvBuf = nullptr;
    psRecvLen = 0;
  }
}
}  // namespace

extern "C" {
// fl_wl_init が成功した後に呼ぶ。primary_selection_device_manager_v1 を束ねて device を作れたら 1(X11 / コンポジタが対応していない等は 0)
int fl_ps_init() {
  psDevice = nullptr;
  psPointer = nullptr;
  psSource = nullptr;
  psCurrent = nullptr;
  psLastSerial = 0;
  psRecvState = 0;
  for (int i = 0; i < kOfferPool; i++) psOffers[i].proxy = nullptr;
  for (int i = 0; i < kWriters; i++) { psWriters[i].fd = -1; psWriters[i].data = nullptr; }
  if (wlDisplay == nullptr || marshalFlags == nullptr || addListener == nullptr || destroyProxy == nullptr) return 0;
  void* lib = dlopen("libwayland-client.so.0", RTLD_NOW | RTLD_NOLOAD);
  if (lib == nullptr) return 0;
  auto createQueue = (CreateQueueFn)dlsym(lib, "wl_display_create_queue");
  auto roundtripQueue = (RoundtripQueueFn)dlsym(lib, "wl_display_roundtrip_queue");
  auto destroyQueue = (DestroyQueueFn)dlsym(lib, "wl_event_queue_destroy");
  setQueue = (SetQueueFn)dlsym(lib, "wl_proxy_set_queue");
  flushDisplay = (FlushFn)dlsym(lib, "wl_display_flush");
  auto registryIf = (const wl_interface*)dlsym(lib, "wl_registry_interface");
  const wl_interface* seatIf = (const wl_interface*)dlsym(lib, "wl_seat_interface");
  psPointerInterface = (const wl_interface*)dlsym(lib, "wl_pointer_interface");
  dlclose(lib);
  if (!createQueue || !roundtripQueue || !destroyQueue || !setQueue || !flushDisplay || !registryIf || !seatIf || !psPointerInterface) return 0;
  psSourceTypes[0] = &psSourceInterface;
  psGetDeviceTypes[0] = &psDevInterface;
  psGetDeviceTypes[1] = seatIf;
  psDataOfferTypes[0] = &psOfferInterface;
  psSetSelTypes[0] = &psSourceInterface;
  // 書き込み先(pipe)を相手が閉じても死なないように
  signal(SIGPIPE, SIG_IGN);

  wl_event_queue* q = createQueue(wlDisplay);
  if (q == nullptr) return 0;
  wl_proxy* registry = marshalFlags((wl_proxy*)wlDisplay, kDisplayGetRegistry, registryIf, getVersion((wl_proxy*)wlDisplay), 0, nullptr);
  if (registry == nullptr) {
    destroyQueue(q);
    return 0;
  }
  setQueue(registry, q);
  psSeatName = psMgrName = 0;
  addListener(registry, (void (**)(void))&psRegistryListener, nullptr);
  roundtripQueue(wlDisplay, q);
  int ok = 0;
  if (psSeatName != 0 && psMgrName != 0) {
    psSeat = marshalFlags(registry, kRegistryBind, seatIf, psSeatVersion, 0, psSeatName, seatIf->name, psSeatVersion, nullptr);
    psManager = marshalFlags(registry, kRegistryBind, &psMgrInterface, 1, 0, psMgrName, psMgrInterface.name, 1, nullptr);
    if (psSeat != nullptr && psManager != nullptr) {
      // 束ねたものはイベントを既定のキュー(GLFW が glfwPollEvents で回すもの)へ移す(M20 と同じ)
      setQueue(psSeat, nullptr);
      setQueue(psManager, nullptr);
      psDevice = marshalFlags(psManager, kPsMgrGetDevice, &psDevInterface, 1, 0, nullptr, psSeat);
      if (psDevice != nullptr) {
        addListener(psDevice, (void (**)(void))&psDeviceListener, nullptr);
        addListener(psSeat, (void (**)(void))&psSeatListener, nullptr);  // capabilities でポインタを作る
        ok = 1;
      }
    }
  }
  destroyProxy(registry);
  destroyQueue(q);
  if (flushDisplay != nullptr) flushDisplay(wlDisplay);
  return ok;
}

// 直近のポインタのボタン serial(押下・解放)。まだ無ければ 0
unsigned fl_ps_last_serial() { return psLastSerial; }

// text(NUL 終端の UTF-8)を PRIMARY へ出す。出せたら 1。空文字列は何もしない(0)
int fl_ps_set(const char* text) {
  if (psDevice == nullptr || psManager == nullptr || text == nullptr) return 0;
  int n = 0;
  while (text[n] != 0) n++;
  if (n == 0) return 0;
  char* copy = (char*)malloc((size_t)n);
  if (copy == nullptr) return 0;
  for (int i = 0; i < n; i++) copy[i] = text[i];
  if (psSource != nullptr) {
    marshalFlags(psSource, kPsSourceDestroy, nullptr, 1, kMarshalDestroy);  // 破棄した source には cancelled が来ない
    psSource = nullptr;
  }
  if (psText != nullptr) free(psText);
  psText = copy;
  psTextLen = n;
  wl_proxy* src = marshalFlags(psManager, kPsMgrCreateSource, &psSourceInterface, 1, 0, nullptr);
  if (src == nullptr) return 0;
  addListener(src, (void (**)(void))&psSourceListener, nullptr);
  marshalFlags(src, kPsSourceOffer, nullptr, 1, 0, "text/plain;charset=utf-8");
  marshalFlags(src, kPsSourceOffer, nullptr, 1, 0, "text/plain");
  marshalFlags(src, kPsSourceOffer, nullptr, 1, 0, "UTF8_STRING");
  marshalFlags(psDevice, kPsDevSetSelection, nullptr, 1, 0, src, (uint32_t)psLastSerial);
  psSource = src;
  if (flushDisplay != nullptr && wlDisplay != nullptr) flushDisplay(wlDisplay);
  return 1;
}

// 自分が今の PRIMARY の持ち主なら 1(cancelled が来るまで)
int fl_ps_owns() { return psSource != nullptr ? 1 : 0; }

// 外部の PRIMARY に貼れる文字列があるか(自分のものは含めない: その場合は fl_ps_owns を使う)
int fl_ps_has_external() { return (psCurrent != nullptr && psCurrent->mimes != 0 && psSource == nullptr) ? 1 : 0; }

// 外部の offer から文字列を要求する(fl_ps_poll が結果を読む)。要求できたら 1。受信中・offer なしは 0
int fl_ps_request() {
  if (psRecvState == 1 || psCurrent == nullptr || psCurrent->proxy == nullptr || psCurrent->mimes == 0 || psSource != nullptr) return 0;
  const char* mime = (psCurrent->mimes & kMimeUtf8) ? "text/plain;charset=utf-8"
      : (psCurrent->mimes & kMimeUtf8String) ? "UTF8_STRING"
      : (psCurrent->mimes & kMimePlain) ? "text/plain"
      : (psCurrent->mimes & kMimeText) ? "TEXT"
      : "STRING";
  int fds[2];
  if (pipe2(fds, O_CLOEXEC | O_NONBLOCK) != 0) return 0;
  char* buf = (char*)malloc((size_t)kRecvMax + 1);
  if (buf == nullptr) {
    close(fds[0]);
    close(fds[1]);
    return 0;
  }
  if (psRecvBuf != nullptr) free(psRecvBuf);
  psRecvBuf = buf;
  psRecvLen = 0;
  marshalFlags(psCurrent->proxy, kPsOfferReceive, nullptr, 1, 0, mime, fds[1]);
  if (flushDisplay != nullptr && wlDisplay != nullptr) flushDisplay(wlDisplay);
  close(fds[1]);
  psRecvFd = fds[0];
  psRecvStart = nowMs();
  psRecvState = 1;
  return 1;
}

// 毎フレーム呼ぶ。出す側の書き込みを進め、受信中なら読む。戻り値: 0 = 何も無い / 1 = 受信中 / 2 = 完了(fl_ps_result で取る) / 3 = 失敗(タイムアウト等)
// 完了・失敗は fl_ps_result(完了時)または fl_ps_ack で受け取るまで保つ
int fl_ps_poll() {
  for (int i = 0; i < kWriters; i++)
    if (psWriters[i].fd >= 0) pumpWriter(&psWriters[i]);
  if (psRecvState != 1) return psRecvState;
  for (;;) {
    if (psRecvLen >= kRecvMax) {
      // 上限まで: UTF-8 の途中で切らない
      int n = psRecvLen;
      while (n > 0 && (((unsigned char)psRecvBuf[n]) & 0xC0) == 0x80) n--;
      psRecvLen = n;
      endRecv(2);
      return 2;
    }
    ssize_t n = read(psRecvFd, psRecvBuf + psRecvLen, (size_t)(kRecvMax - psRecvLen));
    if (n > 0) { psRecvLen += (int)n; continue; }
    if (n == 0) { endRecv(2); return 2; }
    if (errno == EINTR) continue;
    if (errno == EAGAIN) break;
    endRecv(3);
    return 3;
  }
  if (nowMs() - psRecvStart > kRecvTimeoutMs) {
    endRecv(3);
    return 3;
  }
  return 1;
}

// 完了した受信の文字列(UTF-8、NUL 終端)を buf へ写してバイト数を返す(cap - 1 まで)。結果を受け取った扱いにして状態を 0 に戻す
int fl_ps_result(char* buf, int cap) {
  if (psRecvState != 2 || psRecvBuf == nullptr || cap <= 0) return 0;
  int n = psRecvLen < cap - 1 ? psRecvLen : cap - 1;
  if (n < psRecvLen) while (n > 0 && (((unsigned char)psRecvBuf[n]) & 0xC0) == 0x80) n--;
  for (int i = 0; i < n; i++) buf[i] = psRecvBuf[i];
  buf[n] = 0;
  return n;
}
// 完了した受信のバイト数(fl_ps_result に渡す cap の目安: これ + 1)
int fl_ps_result_len() { return psRecvState == 2 ? psRecvLen : 0; }
// 完了・失敗の結果を受け取り済みにして状態を 0 に戻す
void fl_ps_ack() {
  if (psRecvState == 2 || psRecvState == 3) {
    if (psRecvBuf != nullptr) free(psRecvBuf);
    psRecvBuf = nullptr;
    psRecvLen = 0;
    psRecvState = 0;
  }
}
}
