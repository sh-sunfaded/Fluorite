// セル配列(Screen.cells)を行単位でまとめて書く C 側の処理。1 セルは 4 つの int32(cp, fg, bg, fl)を並べたもの。
// Scala Native 0.5 の java.util.Arrays.fill(Array[Int], from, to, v) は範囲検査が汎用の array_apply を通り、
// 値のボックス化とスタック検査で LF scroll の約 6 割を使っていた(--bench のプロファイル)。範囲は呼び出し側(CellsC)が検査する。
#include <cstdint>
#include <cstring>
#include <emmintrin.h>

extern "C" {

// セルの並び(Scala の Screen と同じ)
static const int32_t kCp = 0, kFg = 1, kBg = 2, kFl = 3, kInts = 4;

// セル属性ビット(Scala の CellFlags と同じ値。Grid の初期化で一致を確かめる)
static const int32_t kWide = 0x1000;
static const int32_t kWideSpacer = 0x2000;

// セル [0, n) を空白にする(cp = fg = fl = 0、bg = bgv)。既定の背景(0)なら memset、それ以外は 1 セル(16 バイト)ずつ型紙を書く
void fl_cells_clear(int32_t* c, int32_t n, int32_t bgv) {
  if (n <= 0) return;
  if (bgv == 0) {
    std::memset(c, 0, (size_t)n * kInts * sizeof(int32_t));
    // 下の型紙のループと同じ結果なので、clang は memset の枝を消してループに寄せてしまう(1 セル 16 バイトずつの書き込みで遅い)。
    // 空の asm で枝を残す
    __asm__ volatile("" ::: "memory");
    return;
  }
  const __m128i cell = _mm_set_epi32(0, bgv, 0, 0);  // 下位から cp, fg, bg, fl
  for (int32_t i = 0; i < n; i++) _mm_storeu_si128(reinterpret_cast<__m128i*>(c + i * kInts), cell);
}

// 印字可能な ASCII の src[0, n) を、1 行の連続セル [0, n) に書く。全角の頭/スペーサのセル(上書きに後始末が要る)に当たったら
// その手前で止め、書いた数を返す
int32_t fl_cells_put_ascii(int32_t* c, const uint8_t* src, int32_t n, int32_t fgv, int32_t bgv, int32_t flv) {
  for (int32_t k = 0; k < n; k++) {
    int32_t* p = c + k * kInts;
    if (p[kFl] & (kWide | kWideSpacer)) return k;
    p[kCp] = src[k];
    p[kFg] = fgv;
    p[kBg] = bgv;
    p[kFl] = flv;
  }
  return n;
}

// コードポイント列 src[0, n) を、行の残り room セルへ幅表 wtab(BMP、幅 + 1)どおりに書く。全角は頭(kWide)+ スペーサ(kWideSpacer)の
// 2 セル。BMP 外・幅 0 / 制御・全角系のセル・行末に収まらない全角に当たったらその手前で止める(呼び出し側の 1 文字ずつの経路に任せる)。
// *used に消費したコードポイント数を入れ、書いたセル数を返す
int32_t fl_cells_put_run(int32_t* c, const int32_t* src, int32_t n, const int8_t* wtab, int32_t room,
                         int32_t fgv, int32_t bgv, int32_t flv, int32_t* used) {
  int32_t k = 0, x = 0;
  while (k < n) {
    uint32_t ch = (uint32_t)src[k];
    if (ch >= 0x10000) break;
    int32_t w = wtab[ch] - 1;
    if (w < 1 || x + w > room) break;
    int32_t* p = c + x * kInts;
    if (p[kFl] & (kWide | kWideSpacer)) break;
    if (w == 2 && (p[kInts + kFl] & (kWide | kWideSpacer))) break;
    p[kCp] = (int32_t)ch;
    p[kFg] = fgv;
    p[kBg] = bgv;
    if (w == 1) {
      p[kFl] = flv;
      x += 1;
    } else {
      p[kFl] = flv | kWide;
      p[kInts + kCp] = 0;
      p[kInts + kFg] = fgv;
      p[kInts + kBg] = bgv;
      p[kInts + kFl] = flv | kWideSpacer;
      x += 2;
    }
    k++;
  }
  *used = k;
  return x;
}

}
