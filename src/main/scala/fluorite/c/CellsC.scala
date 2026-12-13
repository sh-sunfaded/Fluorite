package fluorite.c

import scala.scalanative.unsafe.*

/**
 * セル配列を行単位でまとめて書く処理(実装は c/fluorite_cells.cpp)。公開 API は Array だけで、範囲はここで検査する。
 */
@extern
private object CellsNative:
  def fl_cells_clear(cp: Ptr[Int], fg: Ptr[Int], bg: Ptr[Int], fl: Ptr[Int], n: Int, bgv: Int): Unit = extern

object CellsC:
  private def check(a: Array[Int], j: Int, n: Int): Unit =
    if j < 0 || n < 0 || j > a.length - n then throw new ArrayIndexOutOfBoundsException(s"cells [$j, ${j + n}) of ${a.length}")

  /** 4 配列の [j, j + n) を空白にする(cp = fg = fl = 0、bg = bgv)。 */
  def clear(cp: Array[Int], fg: Array[Int], bg: Array[Int], fl: Array[Int], j: Int, n: Int, bgv: Int): Unit =
    if n > 0 then
      check(cp, j, n); check(fg, j, n); check(bg, j, n); check(fl, j, n)
      CellsNative.fl_cells_clear(cp.at(j), fg.at(j), bg.at(j), fl.at(j), n, bgv)
