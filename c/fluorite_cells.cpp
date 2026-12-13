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

}
