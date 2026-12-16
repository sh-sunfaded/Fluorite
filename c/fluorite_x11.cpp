// M21: X11 の PRIMARY selection(GLFW が X11 の時だけ使う。Wayland は c/fluorite_wayland.cpp の zwp_primary_selection_v1)。
// GLFW には CLIPBOARD しか無い。GLFW の Display に対して SelectionRequest を拾うと、glfwPollEvents が同じキューから先に拾って
// PRIMARY への要求を拒否してしまう競合があるので、selection 専用の別の Display 接続と非表示の window を持ち、そこで所有・応答・取得する。
// libX11 は GLFW が dlopen したものを RTLD_NOLOAD で借りる(ヘッダに依存しないよう、必要な構造体の配置は手で持つ。LP64 の Xlib ABI)。
// イベントは fl_xp_poll が毎フレーム(メインスレッド)で処理する。スレッドは使わない。INCR は扱わない(選択テキストは小さい)。
#include <dlfcn.h>
#include <stdint.h>
#include <stdlib.h>
#include <time.h>

namespace {
typedef unsigned long XID;
typedef XID Atom;
typedef XID Window;
typedef unsigned long Time;
struct Display;

constexpr int kGlfwPlatformX11 = 0x00060004;
constexpr Atom kXaPrimary = 1;
constexpr Atom kXaAtom = 4;
constexpr Atom kXaString = 31;
constexpr int kSelectionClear = 29;
constexpr int kSelectionRequest = 30;
constexpr int kSelectionNotify = 31;
constexpr int kPropModeReplace = 0;
constexpr Atom kNone = 0;

struct XSelectionRequestEvent {
  int type;
  unsigned long serial;
  int send_event;
  Display* display;
  Window owner, requestor;
  Atom selection, target, property;
  Time time;
};
struct XSelectionEvent {
  int type;
  unsigned long serial;
  int send_event;
  Display* display;
  Window requestor;
  Atom selection, target, property;
  Time time;
};
struct XSelectionClearEvent {
  int type;
  unsigned long serial;
  int send_event;
  Display* display;
  Window window;
  Atom selection;
  Time time;
};
union XEvent {
  int type;
  XSelectionRequestEvent xselectionrequest;
  XSelectionEvent xselection;
  XSelectionClearEvent xselectionclear;
  long pad[24];
};

typedef Display* (*OpenDisplayFn)(const char*);
typedef int (*CloseDisplayFn)(Display*);
typedef Window (*DefaultRootFn)(Display*);
typedef Window (*CreateSimpleWindowFn)(Display*, Window, int, int, unsigned, unsigned, unsigned, unsigned long, unsigned long);
typedef int (*DestroyWindowFn)(Display*, Window);
typedef Atom (*InternAtomFn)(Display*, const char*, int);
typedef int (*SetSelOwnerFn)(Display*, Atom, Window, Time);
typedef Window (*GetSelOwnerFn)(Display*, Atom);
typedef int (*ConvertSelFn)(Display*, Atom, Atom, Atom, Window, Time);
typedef int (*PendingFn)(Display*);
typedef int (*NextEventFn)(Display*, XEvent*);
typedef int (*ChangePropFn)(Display*, Window, Atom, Atom, int, int, const unsigned char*, int);
typedef int (*SendEventFn)(Display*, Window, int, long, XEvent*);
typedef int (*GetPropFn)(Display*, Window, Atom, long, long, int, Atom, Atom*, int*, unsigned long*, unsigned long*, unsigned char**);
typedef int (*FreeFn)(void*);
typedef int (*FlushFn)(Display*);
typedef int (*DeletePropFn)(Display*, Window, Atom);
typedef int (*GetPlatformFn)();

OpenDisplayFn xOpenDisplay;
CloseDisplayFn xCloseDisplay;
DefaultRootFn xDefaultRoot;
CreateSimpleWindowFn xCreateSimpleWindow;
DestroyWindowFn xDestroyWindow;
InternAtomFn xInternAtom;
SetSelOwnerFn xSetSelOwner;
GetSelOwnerFn xGetSelOwner;
ConvertSelFn xConvertSel;
PendingFn xPending;
NextEventFn xNextEvent;
ChangePropFn xChangeProp;
SendEventFn xSendEvent;
GetPropFn xGetProp;
FreeFn xFree;
FlushFn xFlush;
DeletePropFn xDeleteProp;

Display* dpy = nullptr;
Window win = 0;
Atom aUtf8, aTargets, aText, aProp, aIncr, aTimestamp;

// 出す側
char* xText = nullptr;
int xTextLen = 0;
int xOwns = 0;

// 受ける側
constexpr int kRecvMax = 1 << 20;
constexpr long long kRecvTimeoutMs = 1000;
int xState = 0;  // 0 なし / 1 受信中 / 2 完了 / 3 失敗
char* xRecv = nullptr;
int xRecvLen = 0;
long long xStart = 0;
Atom xTarget = 0;  // 今要求している target(UTF8_STRING → 拒否されたら STRING)

long long nowMs() {
  timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return (long long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

// UTF-8 → Latin-1(STRING 用)。Latin-1 に無い文字は '?'
int toLatin1(const char* s, int n, unsigned char* out) {
  int o = 0;
  for (int i = 0; i < n;) {
    unsigned char c = (unsigned char)s[i];
    unsigned cp;
    int len;
    if (c < 0x80) { cp = c; len = 1; }
    else if ((c & 0xE0) == 0xC0) { cp = c & 0x1F; len = 2; }
    else if ((c & 0xF0) == 0xE0) { cp = c & 0x0F; len = 3; }
    else if ((c & 0xF8) == 0xF0) { cp = c & 0x07; len = 4; }
    else { cp = '?'; len = 1; }
    for (int k = 1; k < len && i + k < n; k++) cp = (cp << 6) | ((unsigned char)s[i + k] & 0x3F);
    out[o++] = cp < 256 ? (unsigned char)cp : '?';
    i += len;
  }
  return o;
}
// Latin-1 → UTF-8。out は n*2 以上
int fromLatin1(const unsigned char* s, int n, char* out) {
  int o = 0;
  for (int i = 0; i < n; i++) {
    if (s[i] < 0x80) out[o++] = (char)s[i];
    else {
      out[o++] = (char)(0xC0 | (s[i] >> 6));
      out[o++] = (char)(0x80 | (s[i] & 0x3F));
    }
  }
  return o;
}

void refuse(const XSelectionRequestEvent& rq) {
  XEvent ev = {};
  ev.xselection.type = kSelectionNotify;
  ev.xselection.requestor = rq.requestor;
  ev.xselection.selection = rq.selection;
  ev.xselection.target = rq.target;
  ev.xselection.property = kNone;
  ev.xselection.time = rq.time;
  xSendEvent(dpy, rq.requestor, 0, 0, &ev);
}

void onSelectionRequest(const XSelectionRequestEvent& rq) {
  Atom prop = rq.property != kNone ? rq.property : rq.target;  // 古いクライアントは property を空で送ることがある
  bool ok = false;
  if (rq.selection == kXaPrimary && xOwns && xText != nullptr) {
    if (rq.target == aTargets) {
      Atom list[5] = {aTargets, aTimestamp, aUtf8, kXaString, aText};
      xChangeProp(dpy, rq.requestor, prop, kXaAtom, 32, kPropModeReplace, (const unsigned char*)list, 5);
      ok = true;
    } else if (rq.target == aUtf8 || rq.target == aText) {
      xChangeProp(dpy, rq.requestor, prop, aUtf8, 8, kPropModeReplace, (const unsigned char*)xText, xTextLen);
      ok = true;
    } else if (rq.target == kXaString) {
      unsigned char* l1 = (unsigned char*)malloc((size_t)xTextLen + 1);
      if (l1 != nullptr) {
        int n = toLatin1(xText, xTextLen, l1);
        xChangeProp(dpy, rq.requestor, prop, kXaString, 8, kPropModeReplace, l1, n);
        free(l1);
        ok = true;
      }
    }
  }
  if (!ok) {
    refuse(rq);
    return;
  }
  XEvent ev = {};
  ev.xselection.type = kSelectionNotify;
  ev.xselection.requestor = rq.requestor;
  ev.xselection.selection = rq.selection;
  ev.xselection.target = rq.target;
  ev.xselection.property = prop;
  ev.xselection.time = rq.time;
  xSendEvent(dpy, rq.requestor, 0, 0, &ev);
}

void finishRecv(int state) {
  xState = state;
  if (state != 2 && xRecv != nullptr) {
    free(xRecv);
    xRecv = nullptr;
    xRecvLen = 0;
  }
}

void requestTarget(Atom target) {
  xTarget = target;
  xDeleteProp(dpy, win, aProp);
  xConvertSel(dpy, kXaPrimary, target, aProp, win, 0);
  xFlush(dpy);
}

void onSelectionNotify(const XSelectionEvent& e) {
  if (xState != 1 || e.selection != kXaPrimary) return;
  if (e.property == kNone) {
    // 拒否された。UTF8_STRING なら STRING で 1 回だけ試す
    if (xTarget == aUtf8) requestTarget(kXaString);
    else finishRecv(3);
    return;
  }
  Atom type = 0;
  int fmt = 0;
  unsigned long nitems = 0, after = 0;
  unsigned char* data = nullptr;
  int r = xGetProp(dpy, win, e.property, 0, (kRecvMax / 4) + 1, 1 /* delete */, 0 /* AnyPropertyType */, &type, &fmt, &nitems, &after, &data);
  if (r != 0 || data == nullptr || type == aIncr || fmt != 8) {
    if (data != nullptr) xFree(data);
    finishRecv(3);
    return;
  }
  int n = (int)(nitems < (unsigned long)kRecvMax ? nitems : (unsigned long)kRecvMax);
  char* buf = (char*)malloc((size_t)n * 2 + 1);
  if (buf == nullptr) {
    xFree(data);
    finishRecv(3);
    return;
  }
  int len;
  if (xTarget == kXaString) {
    len = fromLatin1(data, n, buf);
  } else {
    for (int i = 0; i < n; i++) buf[i] = (char)data[i];
    len = n;
    // UTF-8 の途中で切れていたら戻す
    if (nitems > (unsigned long)n) while (len > 0 && (((unsigned char)buf[len]) & 0xC0) == 0x80) len--;
  }
  xFree(data);
  if (xRecv != nullptr) free(xRecv);
  xRecv = buf;
  xRecvLen = len;
  xState = 2;
}
}  // namespace

extern "C" {
// name は Display 名(nullptr なら $DISPLAY)。テスト用に GLFW のプラットフォーム判定を介さない入口。使える状態になったら 1
int fl_xp_init_display(const char* name) {
  dpy = nullptr;
  win = 0;
  xOwns = 0;
  xState = 0;
  void* lib = dlopen("libX11.so.6", RTLD_NOW | RTLD_NOLOAD);
  if (lib == nullptr) lib = dlopen("libX11.so.6", RTLD_NOW);  // GLFW が積んでいなければ(テスト)自分で開く
  if (lib == nullptr) return 0;
  xOpenDisplay = (OpenDisplayFn)dlsym(lib, "XOpenDisplay");
  xCloseDisplay = (CloseDisplayFn)dlsym(lib, "XCloseDisplay");
  xDefaultRoot = (DefaultRootFn)dlsym(lib, "XDefaultRootWindow");
  xCreateSimpleWindow = (CreateSimpleWindowFn)dlsym(lib, "XCreateSimpleWindow");
  xDestroyWindow = (DestroyWindowFn)dlsym(lib, "XDestroyWindow");
  xInternAtom = (InternAtomFn)dlsym(lib, "XInternAtom");
  xSetSelOwner = (SetSelOwnerFn)dlsym(lib, "XSetSelectionOwner");
  xGetSelOwner = (GetSelOwnerFn)dlsym(lib, "XGetSelectionOwner");
  xConvertSel = (ConvertSelFn)dlsym(lib, "XConvertSelection");
  xPending = (PendingFn)dlsym(lib, "XPending");
  xNextEvent = (NextEventFn)dlsym(lib, "XNextEvent");
  xChangeProp = (ChangePropFn)dlsym(lib, "XChangeProperty");
  xSendEvent = (SendEventFn)dlsym(lib, "XSendEvent");
  xGetProp = (GetPropFn)dlsym(lib, "XGetWindowProperty");
  xFree = (FreeFn)dlsym(lib, "XFree");
  xFlush = (FlushFn)dlsym(lib, "XFlush");
  xDeleteProp = (DeletePropFn)dlsym(lib, "XDeleteProperty");
  dlclose(lib);
  if (!xOpenDisplay || !xCloseDisplay || !xDefaultRoot || !xCreateSimpleWindow || !xDestroyWindow || !xInternAtom || !xSetSelOwner || !xGetSelOwner ||
      !xConvertSel || !xPending || !xNextEvent || !xChangeProp || !xSendEvent || !xGetProp || !xFree || !xFlush || !xDeleteProp)
    return 0;
  dpy = xOpenDisplay(name);
  if (dpy == nullptr) return 0;
  win = xCreateSimpleWindow(dpy, xDefaultRoot(dpy), 0, 0, 1, 1, 0, 0, 0);
  if (win == 0) {
    xCloseDisplay(dpy);
    dpy = nullptr;
    return 0;
  }
  aUtf8 = xInternAtom(dpy, "UTF8_STRING", 0);
  aTargets = xInternAtom(dpy, "TARGETS", 0);
  aText = xInternAtom(dpy, "TEXT", 0);
  aProp = xInternAtom(dpy, "FLUORITE_PRIMARY", 0);
  aIncr = xInternAtom(dpy, "INCR", 0);
  aTimestamp = xInternAtom(dpy, "TIMESTAMP", 0);
  xFlush(dpy);
  return 1;
}

// GLFW(3.4)のプラットフォームが X11 なら fl_xp_init_display(nullptr)。それ以外(Wayland / 関数が無い)は 0
int fl_xp_init() {
  auto getPlatform = (GetPlatformFn)dlsym(RTLD_DEFAULT, "glfwGetPlatform");
  if (getPlatform == nullptr || getPlatform() != kGlfwPlatformX11) return 0;
  return fl_xp_init_display(nullptr);
}

// text(NUL 終端の UTF-8)を PRIMARY の持ち主として出す。出せたら 1。空文字列は何もしない
int fl_xp_set(const char* text) {
  if (dpy == nullptr || text == nullptr) return 0;
  int n = 0;
  while (text[n] != 0) n++;
  if (n == 0) return 0;
  char* copy = (char*)malloc((size_t)n);
  if (copy == nullptr) return 0;
  for (int i = 0; i < n; i++) copy[i] = text[i];
  if (xText != nullptr) free(xText);
  xText = copy;
  xTextLen = n;
  xSetSelOwner(dpy, kXaPrimary, win, 0 /* CurrentTime */);
  xOwns = xGetSelOwner(dpy, kXaPrimary) == win ? 1 : 0;
  xFlush(dpy);
  return xOwns;
}
int fl_xp_owns() { return xOwns; }
// 他のクライアントが PRIMARY を持っているか(同期の問い合わせが 1 往復)
int fl_xp_has_external() {
  if (dpy == nullptr || xOwns) return 0;
  Window o = xGetSelOwner(dpy, kXaPrimary);
  return (o != 0 && o != win) ? 1 : 0;
}
int fl_xp_request() {
  if (dpy == nullptr || xState == 1 || xOwns || !fl_xp_has_external()) return 0;
  if (xRecv != nullptr) {
    free(xRecv);
    xRecv = nullptr;
  }
  xRecvLen = 0;
  xState = 1;
  xStart = nowMs();
  requestTarget(aUtf8);
  return 1;
}
// 毎フレーム呼ぶ。SelectionRequest に応答し、SelectionNotify で受信を進める。戻り値は Wayland 側(fl_ps_poll)と同じ: 0 なし / 1 受信中 / 2 完了 / 3 失敗
int fl_xp_poll() {
  if (dpy == nullptr) return 0;
  while (xPending(dpy) > 0) {
    XEvent ev;
    xNextEvent(dpy, &ev);
    switch (ev.type) {
      case kSelectionRequest: onSelectionRequest(ev.xselectionrequest); break;
      case kSelectionClear:
        if (ev.xselectionclear.selection == kXaPrimary) xOwns = 0;
        break;
      case kSelectionNotify: onSelectionNotify(ev.xselection); break;
      default: break;
    }
  }
  if (xState == 1 && nowMs() - xStart > kRecvTimeoutMs) finishRecv(3);
  return xState;
}
int fl_xp_result_len() { return xState == 2 ? xRecvLen : 0; }
int fl_xp_result(char* buf, int cap) {
  if (xState != 2 || xRecv == nullptr || cap <= 0) return 0;
  int n = xRecvLen < cap - 1 ? xRecvLen : cap - 1;
  if (n < xRecvLen) while (n > 0 && (((unsigned char)xRecv[n]) & 0xC0) == 0x80) n--;
  for (int i = 0; i < n; i++) buf[i] = xRecv[i];
  buf[n] = 0;
  return n;
}
void fl_xp_ack() {
  if (xState == 2 || xState == 3) {
    if (xRecv != nullptr) free(xRecv);
    xRecv = nullptr;
    xRecvLen = 0;
    xState = 0;
  }
}
// テスト・終了処理用
void fl_xp_shutdown() {
  if (dpy != nullptr) {
    if (xOwns) xSetSelOwner(dpy, kXaPrimary, 0, 0);
    xDestroyWindow(dpy, win);
    xCloseDisplay(dpy);
  }
  dpy = nullptr;
  win = 0;
  xOwns = 0;
  xState = 0;
}
}
