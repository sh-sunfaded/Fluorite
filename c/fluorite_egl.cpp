// M13: eglSwapBuffersWithDamage の C shim。拡張の有無は実行時に eglQueryString で調べ、関数は eglGetProcAddress で取る。
// (unsafe / 関数ポインタは c/ の中だけに閉じ込める。Scala 側は整数だけを渡す)
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <cstring>

namespace {
typedef EGLBoolean (*SwapDamageFn)(EGLDisplay, EGLSurface, EGLint*, EGLint);
SwapDamageFn swapDamage = nullptr;
bool hasBufferAge = false;
int lastAge = -1;

bool hasExt(const char* exts, const char* name) {
  if (exts == nullptr) return false;
  size_t n = strlen(name);
  const char* p = exts;
  while ((p = strstr(p, name)) != nullptr) {
    bool startOk = (p == exts || p[-1] == ' ');
    bool endOk = (p[n] == ' ' || p[n] == '\0');
    if (startOk && endOk) return true;
    p += n;
  }
  return false;
}
}

extern "C" {
// 戻り値のビット: 1 = swap with damage が使える、2 = buffer age が使える。0 = どちらも無い(eglSwapBuffers のみ)
int fl_egl_init(void* dpy) {
  swapDamage = nullptr;
  hasBufferAge = false;
  lastAge = -1;
  if (dpy == nullptr) return 0;
  const char* exts = eglQueryString((EGLDisplay)dpy, EGL_EXTENSIONS);
  int r = 0;
  if (hasExt(exts, "EGL_KHR_swap_buffers_with_damage"))
    swapDamage = (SwapDamageFn)eglGetProcAddress("eglSwapBuffersWithDamageKHR");
  if (swapDamage == nullptr && hasExt(exts, "EGL_EXT_swap_buffers_with_damage"))
    swapDamage = (SwapDamageFn)eglGetProcAddress("eglSwapBuffersWithDamageEXT");
  if (swapDamage != nullptr) r |= 1;
  if (hasExt(exts, "EGL_EXT_buffer_age")) { hasBufferAge = true; r |= 2; }
  return r;
}

// rects = (x, y, w, h) * n(原点は左下)。n == 0 なら全面の eglSwapBuffers。戻り値 1 = 成功
int fl_egl_swap(void* dpy, void* surf, int* rects, int n) {
  if (dpy == nullptr || surf == nullptr) return 0;
  if (hasBufferAge) {
    EGLint age = -1;
    if (eglQuerySurface((EGLDisplay)dpy, (EGLSurface)surf, EGL_BUFFER_AGE_EXT, &age)) lastAge = age;
  }
  if (n > 0 && swapDamage != nullptr) return swapDamage((EGLDisplay)dpy, (EGLSurface)surf, rects, n) ? 1 : 0;
  return eglSwapBuffers((EGLDisplay)dpy, (EGLSurface)surf) ? 1 : 0;
}

// 現在のスレッドのコンテキストが EGL のものなら、その display / draw surface(そうでなければ nullptr)。
// GLFW は context creation API が「native」だと、Wayland のように実体が EGL でも glfwGetEGLSurface を拒否する(GLFW_NO_WINDOW_CONTEXT)ための代替
void* fl_egl_current_display() { return (void*)eglGetCurrentDisplay(); }
void* fl_egl_current_surface() { return (void*)eglGetCurrentSurface(EGL_DRAW); }

int fl_egl_last_buffer_age() { return lastAge; }
}
