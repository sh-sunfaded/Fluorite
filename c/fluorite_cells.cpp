// セル配列(Screen の cp / fg / bg / fl)を行単位でまとめて書く C 側の処理。
// Scala Native 0.5 の java.util.Arrays.fill(Array[Int], from, to, v) は範囲検査が汎用の array_apply を通り、
// 値のボックス化とスタック検査で LF scroll の約 6 割を使っていた(--bench のプロファイル)。範囲は呼び出し側(CellsC)が検査する。
#include <cstdint>

extern "C" {

// 4 配列の [0, n) を空白にする(cp = fg = fl = 0、bg = bgv)。配列ごとのループにして、コンパイラが memset / ベクトル化できるようにする
void fl_cells_clear(int32_t* cp, int32_t* fg, int32_t* bg, int32_t* fl, int32_t n, int32_t bgv) {
  for (int32_t i = 0; i < n; i++) cp[i] = 0;
  for (int32_t i = 0; i < n; i++) fg[i] = 0;
  for (int32_t i = 0; i < n; i++) bg[i] = bgv;
  for (int32_t i = 0; i < n; i++) fl[i] = 0;
}


// セル属性ビット(Scala の CellFlags と同じ値。CellsC の初期化で一致を確かめる)
static const int32_t kWide = 0x1000;
static const int32_t kWideSpacer = 0x2000;

// 印字可能な ASCII の src[0, n) を、1 行の連続セル [0, n) に書く。全角の頭/スペーサのセル(上書きに後始末が要る)に当たったら
// その手前で止め、書いた数を返す
int32_t fl_cells_put_ascii(int32_t* cp, int32_t* fg, int32_t* bg, int32_t* fl, const uint8_t* src, int32_t n,
                           int32_t fgv, int32_t bgv, int32_t flv) {
  for (int32_t k = 0; k < n; k++) {
    if (fl[k] & (kWide | kWideSpacer)) return k;
    cp[k] = src[k];
    fg[k] = fgv;
    bg[k] = bgv;
    fl[k] = flv;
  }
  return n;
}

// コードポイント列 src[0, n) を、行の残り room セルへ幅表 wtab(BMP、幅 + 1)どおりに書く。全角は頭(kWide)+ スペーサ(kWideSpacer)の
// 2 セル。BMP 外・幅 0 / 制御・全角系のセル・行末に収まらない全角に当たったらその手前で止める(呼び出し側の 1 文字ずつの経路に任せる)。
// *used に消費したコードポイント数を入れ、書いたセル数を返す
int32_t fl_cells_put_run(int32_t* cp, int32_t* fg, int32_t* bg, int32_t* fl, const int32_t* src, int32_t n,
                         const int8_t* wtab, int32_t room, int32_t fgv, int32_t bgv, int32_t flv, int32_t* used) {
  int32_t k = 0, x = 0;
  while (k < n) {
    uint32_t c = (uint32_t)src[k];
    if (c >= 0x10000) break;
    int32_t w = wtab[c] - 1;
    if (w < 1 || x + w > room) break;
    if (fl[x] & (kWide | kWideSpacer)) break;
    if (w == 2 && (fl[x + 1] & (kWide | kWideSpacer))) break;
    cp[x] = (int32_t)c;
    fg[x] = fgv;
    bg[x] = bgv;
    if (w == 1) {
      fl[x] = flv;
      x += 1;
    } else {
      fl[x] = flv | kWide;
      cp[x + 1] = 0;
      fg[x + 1] = fgv;
      bg[x + 1] = bgv;
      fl[x + 1] = flv | kWideSpacer;
      x += 2;
    }
    k++;
  }
  *used = k;
  return x;
}

}
