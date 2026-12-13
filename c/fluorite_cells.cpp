// セル配列(Screen.cells)を行単位でまとめて書く C 側の処理。1 セルは 2 つの int32(8 バイト):
//   [0] コードポイント(下位 21 ビット)+ セルの形のビット(Wide / WideSpacer / LeadingSpacer / Extra を 9 ビット上へ)
//   [1] 見た目(fg, bg, 属性)の表の番号(Scala の StyleTable。0 は既定)
// Scala Native 0.5 の java.util.Arrays.fill(Array[Int], from, to, v) は範囲検査が汎用の array_apply を通り、
// 値のボックス化とスタック検査で LF scroll の約 6 割を使っていた(--bench のプロファイル)。範囲は呼び出し側(CellsC)が検査する。
#include <cstdint>
#include <cstring>
#include <emmintrin.h>

extern "C" {

// セルの並び(Scala の Screen と同じ)
static const int32_t kWord = 0, kStyle = 1, kInts = 2;

// セルの形のビット(Scala の CellFlags.Wide / WideSpacer を Screen.StructShift だけ上へ。Grid の初期化で一致を確かめる)
static const int32_t kWide = 0x1000 << 9;
static const int32_t kWideSpacer = 0x2000 << 9;

// セル [0, n) を空白にする(コードポイント 0・形のビットなし、見た目 = sid)。既定の見た目(0)なら memset、
// それ以外は 2 セル(16 バイト)ずつ型紙を書く
void fl_cells_clear(int32_t* c, int32_t n, int32_t sid) {
  if (n <= 0) return;
  if (sid == 0) {
    std::memset(c, 0, (size_t)n * kInts * sizeof(int32_t));
    // 下の型紙のループと同じ結果なので、clang は memset の枝を消してループに寄せてしまう。空の asm で枝を残す
    __asm__ volatile("" ::: "memory");
    return;
  }
  const __m128i two = _mm_set_epi32(sid, 0, sid, 0);  // 下位から word, style, word, style
  int32_t i = 0;
  for (; i + 1 < n; i += 2) _mm_storeu_si128(reinterpret_cast<__m128i*>(c + i * kInts), two);
  if (i < n) {
    c[i * kInts + kWord] = 0;
    c[i * kInts + kStyle] = sid;
  }
}

// 印字可能な ASCII の src[0, n) を、1 行の連続セル [0, n) に書く(見た目はすべて sid)。全角の頭/スペーサのセル
// (上書きに後始末が要る)に当たったらその手前で止め、書いた数を返す
int32_t fl_cells_put_ascii(int32_t* c, const uint8_t* src, int32_t n, int32_t sid) {
  for (int32_t k = 0; k < n; k++) {
    int32_t* p = c + k * kInts;
    if (p[kWord] & (kWide | kWideSpacer)) return k;
    p[kWord] = src[k];
    p[kStyle] = sid;
  }
  return n;
}

// コードポイント列 src[0, n) を、行の残り room セルへ幅表 wtab(BMP、幅 + 1)どおりに書く。全角は頭(kWide)+ スペーサ(kWideSpacer)の
// 2 セル。BMP 外・幅 0 / 制御・全角系のセル・行末に収まらない全角に当たったらその手前で止める(呼び出し側の 1 文字ずつの経路に任せる)。
// *used に消費したコードポイント数を入れ、書いたセル数を返す
int32_t fl_cells_put_run(int32_t* c, const int32_t* src, int32_t n, const int8_t* wtab, int32_t room,
                         int32_t sid, int32_t* used) {
  int32_t k = 0, x = 0;
  while (k < n) {
    uint32_t ch = (uint32_t)src[k];
    if (ch >= 0x10000) break;
    int32_t w = wtab[ch] - 1;
    if (w < 1 || x + w > room) break;
    int32_t* p = c + x * kInts;
    if (p[kWord] & (kWide | kWideSpacer)) break;
    if (w == 2 && (p[kInts + kWord] & (kWide | kWideSpacer))) break;
    p[kStyle] = sid;
    if (w == 1) {
      p[kWord] = (int32_t)ch;
      x += 1;
    } else {
      p[kWord] = (int32_t)ch | kWide;
      p[kInts + kWord] = kWideSpacer;
      p[kInts + kStyle] = sid;
      x += 2;
    }
    k++;
  }
  *used = k;
  return x;
}

}
