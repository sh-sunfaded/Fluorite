package fluorite.c

import scala.scalanative.unsafe.*

/**
 * セル配列(Screen.cells: 1 セル = cp, fg, bg, fl の 4 Int)を行単位でまとめて書く処理(実装は c/fluorite_cells.cpp)。
 * 公開 API は Array だけで、範囲はここで検査する。セルの位置はセル番号(Int 4 つで 1)で渡す。
 */
@extern
private object CellsNative:
  def fl_cells_clear(c: Ptr[Int], n: Int, bgv: Int): Unit = extern
  def fl_cells_put_ascii(c: Ptr[Int], src: Ptr[Byte], n: Int, fgv: Int, bgv: Int, flv: Int): Int = extern
  def fl_cells_put_run(c: Ptr[Int], src: Ptr[Int], n: Int, wtab: Ptr[Byte], room: Int, fgv: Int, bgv: Int, flv: Int,
                       used: Ptr[Int]): Int = extern

object CellsC:
  /** 1 セルの Int の数と並び(c/fluorite_cells.cpp の kInts / kCp…と同じ)。 */
  final val CellInts = 4

  /** C 側が定数で持つセル属性ビット(c/fluorite_cells.cpp の kWide / kWideSpacer)。CellFlags と同じ値であること(Grid が確かめる)。 */
  final val WideBit = 0x1000
  final val WideSpacerBit = 0x2000

  private val usedBox = new Array[Int](1)

  private def checkCells(c: Array[Int], j: Int, n: Int): Unit =
    if j < 0 || n < 0 || j > c.length / CellInts - n then throw new ArrayIndexOutOfBoundsException(s"cells [$j, ${j + n}) of ${c.length / CellInts}")

  private def check(a: Array[Byte], j: Int, n: Int): Unit =
    if j < 0 || n < 0 || j > a.length - n then throw new ArrayIndexOutOfBoundsException(s"bytes [$j, ${j + n}) of ${a.length}")

  private def check(a: Array[Int], j: Int, n: Int): Unit =
    if j < 0 || n < 0 || j > a.length - n then throw new ArrayIndexOutOfBoundsException(s"ints [$j, ${j + n}) of ${a.length}")

  /** セル [j, j + n) を空白にする(cp = fg = fl = 0、bg = bgv)。 */
  def clear(c: Array[Int], j: Int, n: Int, bgv: Int): Unit =
    if n > 0 then
      checkCells(c, j, n)
      CellsNative.fl_cells_clear(c.at(j * CellInts), n, bgv)

  /**
   * 印字可能な ASCII の src[from, from + n) をセル [j, j + n) に書く(fg / bg / fl は全セル同じ値)。
   * 全角の頭/スペーサのセルに当たったらその手前で止まり、書いた数を返す。
   */
  def putAscii(c: Array[Int], j: Int, src: Array[Byte], from: Int, n: Int, fgv: Int, bgv: Int, flv: Int): Int =
    if n <= 0 then 0
    else
      checkCells(c, j, n); check(src, from, n)
      CellsNative.fl_cells_put_ascii(c.at(j * CellInts), src.at(from), n, fgv, bgv, flv)

  /**
   * コードポイント列 src[from, from + n) を、セル [j, j + room) に幅表 wtab(CharWidth の BMP 表)どおりに書く。
   * BMP 外・幅 0 / 制御・全角系のセル・収まらない全角の手前で止まる。書いたセル数を返し、消費したコードポイント数は `runUsed`。
   */
  def putRun(c: Array[Int], j: Int, src: Array[Int], from: Int, n: Int, wtab: Array[Byte], room: Int, fgv: Int, bgv: Int, flv: Int): Int =
    if n <= 0 || room <= 0 then
      usedBox(0) = 0
      0
    else
      checkCells(c, j, room); check(src, from, n)
      if wtab.length != 0x10000 then throw new IllegalArgumentException("wtab must cover the BMP")
      CellsNative.fl_cells_put_run(c.at(j * CellInts), src.at(from), n, wtab.at(0), room, fgv, bgv, flv, usedBox.at(0))

  /** 直前の putRun で消費したコードポイント数。 */
  def runUsed: Int = usedBox(0)
