// M17: PTY の読み取りスレッド(C 側)。Scala 側はスレッドを作らない。このファイルの中だけで pthread を使う。
// 読み取りスレッドは PTY master を poll + read し、固定長(1 MiB)の静的リングバッファへ書く。メインスレッドは
// fl_reader_drain でリングから自分の配列へコピーするだけ(Scala のオブジェクトにはスレッドから一切触れない)。
// スレッド側は malloc もしない(リングも状態もすべて静的)。シグナルはすべてブロックし、メインスレッドに任せる。
//
// io-gather(Ghostty と同じ考え方): データが流れ続けている間は、通知(パイプへの 1 バイト)をすぐには送らず、
// 「データが途切れた(1 ms 何も来ない)」「最初の未通知バイトから 3 ms」「未通知が 256 KiB」のどれかで 1 回だけ送る。
// メインスレッドが poll で眠っている時の起こし方を減らし、起きた時にまとめて処理させる(起きている間はリングを直接見るので遅れない)。
//
// バックプレッシャ: リングが満杯なら、読み取りスレッドは PTY を読まずに待つ(カーネルの PTY バッファが詰まり、子の write が止まる。
// alacritty と同じ)。メインスレッドが drain で空きを作ると、待っている時だけ wake パイプで起こす。
// EOF / EIO(子が slave を閉じた)はフラグで知らせる。master が O_NONBLOCK でも(EAGAIN は poll へ戻るだけ)動く。
#include <atomic>
#include <cerrno>
#include <csignal>
#include <cstdint>
#include <cstring>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <time.h>
#include <unistd.h>

namespace {
constexpr uint64_t kCap = 1u << 20;          // リングの大きさ(2 の冪)
constexpr uint64_t kReadChunk = 64u << 10;   // 1 回の read の上限
constexpr uint64_t kGatherBytes = 256u << 10; // これだけ溜まったら通知
constexpr long kGatherBudgetNs = 3000000L;   // 最初の未通知バイトから 3 ms で通知
constexpr int kGatherIdleMs = 1;             // 1 ms 何も来なければ通知

alignas(64) unsigned char ring[kCap];
alignas(64) std::atomic<uint64_t> head{0};   // 書いた総バイト数(読み取りスレッドだけが書く)
alignas(64) std::atomic<uint64_t> tail{0};   // 取り出した総バイト数(メインスレッドだけが書く)
alignas(64) std::atomic<int> notified{0};    // 通知バイトを送って、まだメインが drain していない
std::atomic<int> eofFlag{0};
std::atomic<int> stopFlag{0};
std::atomic<int> waitingSpace{0};
std::atomic<uint64_t> wakeups{0};             // 通知した回数(計測用)
std::atomic<uint64_t> fullWaits{0};           // リング満杯で待った回数(計測用)
std::atomic<uint64_t> reads{0};               // read が返したデータの回数(計測用)

int masterFd = -1;
long startNs = 0;
int notifyR = -1, notifyW = -1;
int wakeR = -1, wakeW = -1;
pthread_t thread;
bool running = false;

long nowNs() {
  timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return ts.tv_sec * 1000000000L + ts.tv_nsec;
}

void drainPipe(int fd) {
  unsigned char b[64];
  while (read(fd, b, sizeof b) > 0) {
  }
}

void notifyMain() {
  if (notified.exchange(1, std::memory_order_acq_rel) == 0) {
    unsigned char one = 1;
    ssize_t r;
    do r = write(notifyW, &one, 1); while (r < 0 && errno == EINTR);
    wakeups.fetch_add(1, std::memory_order_relaxed);
  }
}

void* readerMain(void*) {
  sigset_t all;
  sigfillset(&all);
  pthread_sigmask(SIG_BLOCK, &all, nullptr);
  uint64_t unnotified = 0;  // 通知していないバイト数
  long gatherStart = 0;
  while (!stopFlag.load(std::memory_order_acquire)) {
    uint64_t h = head.load(std::memory_order_relaxed);
    uint64_t t = tail.load(std::memory_order_acquire);
    uint64_t freeBytes = kCap - (h - t);
    if (freeBytes == 0) {
      // 満杯: 溜まっている分は通知してから、メインが空けるまで待つ
      if (unnotified > 0) { notifyMain(); unnotified = 0; }
      waitingSpace.store(1, std::memory_order_seq_cst);
      if (tail.load(std::memory_order_seq_cst) == t && !stopFlag.load()) {
        fullWaits.fetch_add(1, std::memory_order_relaxed);
        pollfd w = {wakeR, POLLIN, 0};
        poll(&w, 1, 100);
      }
      waitingSpace.store(0, std::memory_order_seq_cst);
      drainPipe(wakeR);
      continue;
    }
    int timeout = -1;
    if (unnotified > 0) {
      long left = kGatherBudgetNs - (nowNs() - gatherStart);
      if (left <= 0 || unnotified >= kGatherBytes) { notifyMain(); unnotified = 0; continue; }
      timeout = kGatherIdleMs;
    }
    pollfd fds[2] = {{masterFd, POLLIN, 0}, {wakeR, POLLIN, 0}};
    int pr = poll(fds, 2, timeout);
    if (pr < 0) {
      if (errno == EINTR) continue;
      break;
    }
    if (pr == 0) {  // 途切れた: 溜めた分を通知
      notifyMain();
      unnotified = 0;
      continue;
    }
    if (fds[1].revents & POLLIN) drainPipe(wakeR);
    if (fds[0].revents & (POLLIN | POLLHUP | POLLERR)) {
      uint64_t off = h & (kCap - 1);
      uint64_t n = freeBytes;
      if (n > kCap - off) n = kCap - off;
      if (n > kReadChunk) n = kReadChunk;
      ssize_t r = read(masterFd, ring + off, n);
      if (r > 0) {
        head.store(h + (uint64_t)r, std::memory_order_release);
        reads.fetch_add(1, std::memory_order_relaxed);
        if (unnotified == 0) gatherStart = nowNs();
        unnotified += (uint64_t)r;
      } else if (r == 0 || (errno != EINTR && errno != EAGAIN)) {
        // 子がまだ slave を開いていない間も master は HUP / EIO になる(fork 直後)。何も読んでいないうちの 500 ms は待ち直す
        if (h == 0 && nowNs() - startNs < 500000000L) {
          pollfd w = {wakeR, POLLIN, 0};
          poll(&w, 1, 5);
          continue;
        }
        // EOF / EIO: 子が slave を閉じた
        eofFlag.store(1, std::memory_order_release);
        notified.store(0, std::memory_order_relaxed);
        notifyMain();
        break;
      }
    }
  }
  return nullptr;
}

bool makePipe(int& r, int& w) {
  int p[2];
  if (pipe2(p, O_CLOEXEC | O_NONBLOCK) != 0) return false;
  r = p[0];
  w = p[1];
  return true;
}

void closePipes() {
  int* fds[] = {&notifyR, &notifyW, &wakeR, &wakeW};
  for (int* fd : fds) {
    if (*fd >= 0) close(*fd);
    *fd = -1;
  }
}
}

extern "C" {
// master fd の読み取りスレッドを始める。成功で 1、失敗(パイプ / スレッドが作れない)で 0。0 なら呼び出し側は従来の読み方を使う
int fl_reader_start(int fd) {
  if (running || fd < 0) return 0;
  head.store(0);
  tail.store(0);
  notified.store(0);
  eofFlag.store(0);
  stopFlag.store(0);
  waitingSpace.store(0);
  wakeups.store(0);
  fullWaits.store(0);
  reads.store(0);
  masterFd = fd;
  startNs = nowNs();
  if (!makePipe(notifyR, notifyW) || !makePipe(wakeR, wakeW)) {
    closePipes();
    return 0;
  }
  if (pthread_create(&thread, nullptr, readerMain, nullptr) != 0) {
    closePipes();
    return 0;
  }
  running = true;
  return 1;
}

// メインスレッドが poll する fd(読めるようになったらリングにデータがある / EOF)
int fl_reader_notify_fd() { return notifyR; }

// リングに溜まっているバイト数
long long fl_reader_available() {
  return (long long)(head.load(std::memory_order_acquire) - tail.load(std::memory_order_relaxed));
}

// リングから最大 cap バイトを buf へ写し、写したバイト数を返す(メインスレッドだけが呼ぶ)
int fl_reader_drain(unsigned char* buf, int cap) {
  if (!running || cap <= 0) return 0;
  drainPipe(notifyR);
  notified.store(0, std::memory_order_seq_cst);
  uint64_t t = tail.load(std::memory_order_relaxed);
  uint64_t h = head.load(std::memory_order_acquire);
  uint64_t n = h - t;
  if (n > (uint64_t)cap) n = (uint64_t)cap;
  if (n == 0) return 0;
  uint64_t off = t & (kCap - 1);
  uint64_t first = n < kCap - off ? n : kCap - off;
  memcpy(buf, ring + off, first);
  if (n > first) memcpy(buf + first, ring, n - first);
  tail.store(t + n, std::memory_order_seq_cst);
  if (waitingSpace.load(std::memory_order_seq_cst)) {
    unsigned char one = 1;
    ssize_t r = write(wakeW, &one, 1);
    (void)r;
  }
  return (int)n;
}

// 子が slave を閉じた(読み取りスレッドは終わっている)。リングに残りがあれば先に drain すること
int fl_reader_eof() { return eofFlag.load(std::memory_order_acquire); }

// スレッドを止めて join する(master fd は閉じない。閉じるのは呼び出し側で、この後)
void fl_reader_stop() {
  if (!running) return;
  stopFlag.store(1, std::memory_order_release);
  unsigned char one = 1;
  ssize_t r = write(wakeW, &one, 1);
  (void)r;
  pthread_join(thread, nullptr);
  running = false;
  closePipes();
  masterFd = -1;
}

// foot の delayed-render(下限): リングの書き込み位置が lowerNs 以内に進むか(EOF も)を 50 us 刻みで見る。進めば 1。
// メインスレッドが「今あるものを描く前に、続きがすぐ来るなら待つ」ために使う(上限は呼び出し側が持つ)
int fl_reader_wait_more(long long lowerNs) {
  if (!running) return 0;
  uint64_t h0 = head.load(std::memory_order_acquire);
  long t0 = nowNs();
  for (;;) {
    if (head.load(std::memory_order_acquire) != h0 || eofFlag.load(std::memory_order_acquire)) return 1;
    if (nowNs() - t0 >= lowerNs) return 0;
    timespec ts = {0, 50000};
    nanosleep(&ts, nullptr);
  }
}

long long fl_reader_wakeups() { return (long long)wakeups.load(); }
long long fl_reader_full_waits() { return (long long)fullWaits.load(); }
long long fl_reader_reads() { return (long long)reads.load(); }
}
