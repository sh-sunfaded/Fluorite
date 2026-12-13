package fluorite.c

import scala.scalanative.unsafe.*

/**
 * セル配列を行単位でまとめて書く処理(実装は c/fluorite_cells.cpp)。公開 API は Array だけで、範囲はここで検査する。
 */
@extern
private object CellsNative:
  def fl_cells_clear(cp: Ptr[Int], fg: Ptr[Int], bg: Ptr[Int], fl: Ptr[Int], n: Int, bgv: Int): Unit = extern
  def fl_cells_put_ascii(cp: Ptr[Int], fg: Ptr[Int], bg: Ptr[Int], fl: Ptr[Int], src: Ptr[Byte], n: Int, fgv: Int, bgv: Int, flv: Int): Int = extern
  def fl_cells_put_run(cp: Ptr[Int], fg: Ptr[Int], bg: Ptr[Int], fl: Ptr[Int], src: Ptr[Int], n: Int, wtab: Ptr[Byte], room: Int,
                       fgv: Int, bgv: Int, flv: Int, used: Ptr[Int]): Int = extern

object CellsC:
  /** C 側が定数で持つセル属性ビット(c/fluorite_cells.cpp の kWide / kWideSpacer)。CellFlags と同じ値であること(Grid が確かめる)。 */
  final val WideBit = 0x1000
  final val WideSpacerBit = 0x2000

  private val usedBox = new Array[Int](1)

  private def check(a: Array[Int], j: Int, n: Int): Unit =
    if j < 0 || n < 0 || j > a.length - n then throw new ArrayIndexOutOfBoundsException(s"cells [$j, ${j + n}) of ${a.length}")

  /** 4 配列の [j, j + n) を空白にする(cp = fg = fl = 0、bg = bgv)。 */
  def clear(cp: Array[Int], fg: Array[Int], bg: Array[Int], fl: Array[Int], j: Int, n: Int, bgv: Int): Unit =
    if n > 0 then
      check(cp, j, n); check(fg, j, n); check(bg, j, n); check(fl, j, n)
      CellsNative.fl_cells_clear(cp.at(j), fg.at(j), bg.at(j), fl.at(j), n, bgv)

  private def check(a: Array[Byte], j: Int, n: Int): Unit =
    if j < 0 || n < 0 || j > a.length - n then throw new ArrayIndexOutOfBoundsException(s"bytes [$j, ${j + n}) of ${a.length}")

  /**
   * 印字可能な ASCII の src[from, from + n) を 4 配列の [j, j + n) に書く(fg / bg / fl は全セル同じ値)。
   * 全角の頭/スペーサのセルに当たったらその手前で止まり、書いた数を返す。
   */
  def putAscii(cp: Array[Int], fg: Array[Int], bg: Array[Int], fl: Array[Int], j: Int, src: Array[Byte], from: Int, n: Int,
               fgv: Int, bgv: Int, flv: Int): Int =
    if n <= 0 then 0
    else
      check(cp, j, n); check(fg, j, n); check(bg, j, n); check(fl, j, n); check(src, from, n)
      CellsNative.fl_cells_put_ascii(cp.at(j), fg.at(j), bg.at(j), fl.at(j), src.at(from), n, fgv, bgv, flv)

  /**
   * コードポイント列 src[from, from + n) を、4 配列の [j, j + room) に幅表 wtab(CharWidth の BMP 表)どおりに書く。
   * BMP 外・幅 0 / 制御・全角系のセル・収まらない全角の手前で止まる。書いたセル数を返し、消費したコードポイント数は `runUsed`。
   */
  def putRun(cp: Array[Int], fg: Array[Int], bg: Array[Int], fl: Array[Int], j: Int, src: Array[Int], from: Int, n: Int,
             wtab: Array[Byte], room: Int, fgv: Int, bgv: Int, flv: Int): Int =
    if n <= 0 || room <= 0 then
      usedBox(0) = 0
      0
    else
      check(cp, j, room); check(fg, j, room); check(bg, j, room); check(fl, j, room); check(src, from, n)
      if wtab.length != 0x10000 then throw new IllegalArgumentException("wtab must cover the BMP")
      CellsNative.fl_cells_put_run(cp.at(j), fg.at(j), bg.at(j), fl.at(j), src.at(from), n, wtab.at(0), room, fgv, bgv, flv, usedBox.at(0))

  /** 直前の putRun で消費したコードポイント数。 */
  def runUsed: Int = usedBox(0)
