// M21 Phase A3: c/fluorite_x11.cpp(X11 の PRIMARY)の検証。別の X クライアント(このファイル内の「他アプリ」役)と突き合わせる。
// 使い方は tools/x11-primary-test.sh(Xvfb を起動して実行する)。
#include <X11/Xlib.h>
#include <X11/Xatom.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <time.h>
#include <unistd.h>

extern "C" {
int fl_xp_init_display(const char* name);
int fl_xp_set(const char* text);
int fl_xp_owns();
int fl_xp_has_external();
int fl_xp_request();
int fl_xp_poll();
int fl_xp_result_len();
int fl_xp_result(char* buf, int cap);
void fl_xp_ack();
void fl_xp_shutdown();
}

static int failures = 0;
#define CHECK(cond, msg) do { if (cond) printf("PASS %s\n", msg); else { printf("FAIL %s\n", msg); failures++; } } while (0)

struct Other {
  Display* d;
  Window w;
  Atom utf8, targets, prop;
  std::string text;      // 出す文字列
  bool offerUtf8 = true; // false なら UTF8_STRING を拒否(STRING だけ)
  bool incr = false;     // true なら INCR で答える(失敗確認用)
  std::string got;       // 受け取った文字列
  bool gotNotify = false, gotNone = false;
  Atom lastType = 0;
  std::string targetsList;

  Other(const char* name) {
    d = XOpenDisplay(name);
    w = XCreateSimpleWindow(d, DefaultRootWindow(d), 0, 0, 1, 1, 0, 0, 0);
    utf8 = XInternAtom(d, "UTF8_STRING", False);
    targets = XInternAtom(d, "TARGETS", False);
    prop = XInternAtom(d, "OTHER_PROP", False);
  }
  void own(const std::string& t) {
    text = t;
    XSetSelectionOwner(d, XA_PRIMARY, w, CurrentTime);
    XFlush(d);
  }
  void pump() {
    while (XPending(d) > 0) {
      XEvent ev;
      XNextEvent(d, &ev);
      if (ev.type == SelectionRequest) {
        XSelectionRequestEvent& rq = ev.xselectionrequest;
        XEvent r = {};
        r.xselection.type = SelectionNotify;
        r.xselection.requestor = rq.requestor;
        r.xselection.selection = rq.selection;
        r.xselection.target = rq.target;
        r.xselection.time = rq.time;
        r.xselection.property = None;
        if (rq.target == targets) {
          Atom l[3] = {targets, offerUtf8 ? utf8 : XA_STRING, XA_STRING};
          XChangeProperty(d, rq.requestor, rq.property, XA_ATOM, 32, PropModeReplace, (unsigned char*)l, 3);
          r.xselection.property = rq.property;
        } else if (incr && rq.target == utf8) {
          Atom incrA = XInternAtom(d, "INCR", False);
          long sz = (long)text.size();
          XChangeProperty(d, rq.requestor, rq.property, incrA, 32, PropModeReplace, (unsigned char*)&sz, 1);
          r.xselection.property = rq.property;
        } else if (rq.target == utf8 && offerUtf8) {
          XChangeProperty(d, rq.requestor, rq.property, utf8, 8, PropModeReplace, (const unsigned char*)text.data(), (int)text.size());
          r.xselection.property = rq.property;
        } else if (rq.target == XA_STRING) {
          // 簡易: ASCII / Latin-1 範囲の UTF-8 だけ想定して 1 バイトへ
          std::string l1;
          for (size_t i = 0; i < text.size(); i++) {
            unsigned char c = (unsigned char)text[i];
            if (c < 0x80) l1 += (char)c;
            else if (c == 0xC3 && i + 1 < text.size()) { l1 += (char)(((unsigned char)text[i + 1]) + 0x40); i++; }
          }
          XChangeProperty(d, rq.requestor, rq.property, XA_STRING, 8, PropModeReplace, (const unsigned char*)l1.data(), (int)l1.size());
          r.xselection.property = rq.property;
        }
        XSendEvent(d, rq.requestor, False, 0, &r);
        XFlush(d);
      } else if (ev.type == SelectionNotify) {
        gotNotify = true;
        XSelectionEvent& e = ev.xselection;
        if (e.property == None) { gotNone = true; continue; }
        Atom type; int fmt; unsigned long n, after; unsigned char* data = nullptr;
        XGetWindowProperty(d, w, e.property, 0, 1 << 20, True, AnyPropertyType, &type, &fmt, &n, &after, &data);
        lastType = type;
        if (data != nullptr) {
          if (type == XA_ATOM) {
            targetsList.clear();
            Atom* a = (Atom*)data;
            for (unsigned long i = 0; i < n; i++) { char* nm = XGetAtomName(d, a[i]); targetsList += nm; targetsList += ' '; XFree(nm); }
          } else got.assign((const char*)data, n);
          XFree(data);
        }
      }
    }
  }
  void convert(Atom target) {
    got.clear();
    gotNotify = gotNone = false;
    XConvertSelection(d, XA_PRIMARY, target, prop, w, CurrentTime);
    XFlush(d);
  }
};

static long long nowMs() { timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); return (long long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000; }

// shim と相手を交互に回し、cond が真になるまで(最大 ~2 秒)
template <class F> static bool spin(Other& o, F cond) {
  long long t0 = nowMs();
  while (nowMs() - t0 < 2000) {
    fl_xp_poll();
    o.pump();
    if (cond()) return true;
    usleep(2000);
  }
  return false;
}

int main() {
  if (!fl_xp_init_display(nullptr)) { printf("FAIL init (DISPLAY が無い?)\n"); return 2; }
  Other o(nullptr);

  // 1. こちらが出す → 他アプリが UTF8_STRING で取る
  const char* jp = "日本語 abc\n二行目";
  CHECK(fl_xp_set(jp) == 1 && fl_xp_owns() == 1, "set: PRIMARY の持ち主になる");
  o.convert(o.utf8);
  CHECK(spin(o, [&] { return o.gotNotify; }) && o.got == jp, "出す: UTF8_STRING で他アプリが同じ文字列を取れる");

  // 2. TARGETS
  o.convert(o.targets);
  spin(o, [&] { return o.gotNotify; });
  CHECK(o.targetsList.find("UTF8_STRING") != std::string::npos && o.targetsList.find("STRING") != std::string::npos, "出す: TARGETS に UTF8_STRING と STRING");

  // 3. STRING(Latin-1。範囲外は '?')
  fl_xp_set("café 日");
  o.convert(XA_STRING);
  spin(o, [&] { return o.gotNotify; });
  CHECK(o.got == "caf\xe9 ?", "出す: STRING は Latin-1(範囲外は ?)");

  // 4. 未対応の target は拒否
  o.convert(XInternAtom(o.d, "image/png", False));
  spin(o, [&] { return o.gotNotify; });
  CHECK(o.gotNone, "出す: 未対応の target は拒否(property = None)");

  // 5. 大きなテキスト(100 KB)
  std::string big;
  while (big.size() < 100000) big += "あいう0123456789\n";
  fl_xp_set(big.c_str());
  o.convert(o.utf8);
  spin(o, [&] { return o.gotNotify; });
  CHECK(o.got == big, "出す: 100 KB でも欠けない");

  // 6. 他アプリが持ち主になる → こちらは SelectionClear で owns が 0
  o.own("他アプリの選択");
  CHECK(spin(o, [&] { return fl_xp_owns() == 0; }), "取られる: 他アプリが持ち主になると owns が 0");
  CHECK(fl_xp_has_external() == 1, "取る: 他アプリが持ち主なら has_external");

  // 7. 受ける(UTF8_STRING)
  CHECK(fl_xp_request() == 1, "取る: request が受理される");
  int st = 1;
  spin(o, [&] { st = fl_xp_poll(); return st != 1; });
  char buf[256];
  int n = st == 2 ? fl_xp_result(buf, sizeof buf) : 0;
  CHECK(st == 2 && std::string(buf, n) == "他アプリの選択", "取る: 他アプリの文字列を受け取れる");
  fl_xp_ack();
  CHECK(fl_xp_poll() == 0, "取る: ack の後は 0 に戻る");

  // 8. UTF8_STRING を拒否する持ち主 → STRING へ落として Latin-1 を UTF-8 に直す
  o.offerUtf8 = false;
  o.own("caf\xc3\xa9");
  CHECK(fl_xp_request() == 1, "取る(STRING): request が受理される");
  st = 1;
  spin(o, [&] { st = fl_xp_poll(); return st != 1; });
  n = st == 2 ? fl_xp_result(buf, sizeof buf) : 0;
  CHECK(st == 2 && std::string(buf, n) == "caf\xc3\xa9", "取る(STRING): UTF8_STRING 拒否 → STRING で受けて UTF-8 に直る");
  fl_xp_ack();
  o.offerUtf8 = true;

  // 9. INCR は未対応: 失敗で戻る(固まらない)
  o.incr = true;
  o.own("incr");
  CHECK(fl_xp_request() == 1, "INCR: request は受理される");
  st = 1;
  spin(o, [&] { st = fl_xp_poll(); return st != 1; });
  CHECK(st == 3, "INCR: 未対応なので失敗(3)");
  fl_xp_ack();
  o.incr = false;

  // 10. 持ち主が応答しない → タイムアウトで失敗(固まらない)
  o.own("silent");
  CHECK(fl_xp_request() == 1, "タイムアウト: request は受理される");
  st = 1;
  long long t0 = nowMs();
  while (nowMs() - t0 < 3000 && (st = fl_xp_poll()) == 1) usleep(5000);  // 相手は pump しない
  CHECK(st == 3 && nowMs() - t0 < 2500, "タイムアウト: 1 秒ほどで失敗(3)に倒れる");
  fl_xp_ack();

  // 11. 自分が持ち主の時の request は受け付けない(貼り付けは Scala が内部のテキストで行う)
  fl_xp_set("mine");
  CHECK(fl_xp_request() == 0 && fl_xp_has_external() == 0, "自分が持ち主: request / has_external は 0");

  fl_xp_shutdown();
  printf(failures == 0 ? "ALL OK\n" : "FAILED: %d\n", failures);
  return failures == 0 ? 0 : 1;
}
