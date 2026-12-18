// M23: AVX2+FMA を必須にするバイナリの、起動時の CPU 検査。
// simd_sn(ベンダリング)の C と、バイナリ全体の -mavx2 -mfma のため、非対応の CPU では SIGILL で死ぬ。
// それを、分かりやすいエラーメッセージ + exit 2 に変える。検査は constructor で main より前(Scala Native ランタイムの
// 初期化より前)に走らせる。このファイルは -mavx2 を付けずにコンパイルする(cppObjects)ので、検査自体は AVX2 命令を使わない。
#include <unistd.h>

extern "C" {

// AVX2 と FMA の両方を持つなら 1。
int fluorite_cpu_has_avx2_fma(void) {
  __builtin_cpu_init(); // constructor の中でも安全に使えるよう、明示的に初期化する
  return (__builtin_cpu_supports("avx2") && __builtin_cpu_supports("fma")) ? 1 : 0;
}

// 優先度 101: ユーザーの constructor の中で最も早く(libc / ld.so の初期化は先に済んでいる)。stdio は使わず write(2) だけ。
__attribute__((constructor(101))) static void fluorite_cpu_check(void) {
  if (!fluorite_cpu_has_avx2_fma()) {
    static const char msg[] = "fluorite: this build requires a CPU with AVX2+FMA\n";
    ssize_t r = write(2, msg, sizeof(msg) - 1);
    (void)r;
    _exit(2);
  }
}

}
