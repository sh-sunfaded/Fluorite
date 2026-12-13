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
