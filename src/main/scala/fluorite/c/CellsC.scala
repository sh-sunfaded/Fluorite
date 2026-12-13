package fluorite.c

import scala.scalanative.unsafe.*

/**
 * セル配列(Screen.cells: 1 セル = コードポイント + 形のビット、見た目の番号 の 2 Int)を行単位でまとめて書く処理(実装は c/fluorite_cells.cpp)。
 * 公開 API は Array だけで、範囲はここで検査する。セルの位置はセル番号(Int 4 つで 1)で渡す。
 */
@extern
private object CellsNative:
  def fl_cells_clear(c: Ptr[Int], n: Int, sid: Int): Unit = extern
  def fl_cells_put_ascii(c: Ptr[Int], src: Ptr[Byte], n: Int, sid: Int): Int = extern
  def fl_cells_put_run(c: Ptr[Int], src: Ptr[Int], n: Int, wtab: Ptr[Byte], room: Int, sid: Int,
                       used: Ptr[Int]): Int = extern

object CellsC:
  /** 1 セルの Int の数と並び(c/fluorite_cells.cpp の kInts / kWord / kStyle と同じ)。 */
  final val CellInts = 2

  /**
   * C 側が定数で持つセルの形のビット(c/fluorite_cells.cpp の kWide / kWideSpacer。セルの 1 つ目の Int の中の位置)。
   * CellFlags.Wide / WideSpacer を Screen.StructShift だけ上へずらした値であること(Grid が確かめる)。
   */
  final val WideBit = 0x1000 << 9
  final val WideSpacerBit = 0x2000 << 9

  private val usedBox = new Array[Int](1)

  private def checkCells(c: Array[Int], j: Int, n: Int): Unit =
    if j < 0 || n < 0 || j > c.length / CellInts - n then throw new ArrayIndexOutOfBoundsException(s"cells [$j, ${j + n}) of ${c.length / CellInts}")

  private def check(a: Array[Byte], j: Int, n: Int): Unit =
    if j < 0 || n < 0 || j > a.length - n then throw new ArrayIndexOutOfBoundsException(s"bytes [$j, ${j + n}) of ${a.length}")

  private def check(a: Array[Int], j: Int, n: Int): Unit =
    if j < 0 || n < 0 || j > a.length - n then throw new ArrayIndexOutOfBoundsException(s"ints [$j, ${j + n}) of ${a.length}")

  /** セル [j, j + n) を空白にする(コードポイント 0・形のビットなし、見た目の番号 = sid)。 */
  def clear(c: Array[Int], j: Int, n: Int, sid: Int): Unit =
    if n > 0 then
      checkCells(c, j, n)
      CellsNative.fl_cells_clear(c.at(j * CellInts), n, sid)

  /**
   * 印字可能な ASCII の src[from, from + n) をセル [j, j + n) に書く(見た目の番号は全セル sid)。
   * 全角の頭/スペーサのセルに当たったらその手前で止まり、書いた数を返す。
   */
  def putAscii(c: Array[Int], j: Int, src: Array[Byte], from: Int, n: Int, sid: Int): Int =
    if n <= 0 then 0
    else
      checkCells(c, j, n); check(src, from, n)
      CellsNative.fl_cells_put_ascii(c.at(j * CellInts), src.at(from), n, sid)

  /**
   * コードポイント列 src[from, from + n) を、セル [j, j + room) に幅表 wtab(CharWidth の BMP 表)どおりに書く。
   * BMP 外・幅 0 / 制御・全角系のセル・収まらない全角の手前で止まる。書いたセル数を返し、消費したコードポイント数は `runUsed`。
   */
  def putRun(c: Array[Int], j: Int, src: Array[Int], from: Int, n: Int, wtab: Array[Byte], room: Int, sid: Int): Int =
    if n <= 0 || room <= 0 then
      usedBox(0) = 0
      0
    else
      checkCells(c, j, room); check(src, from, n)
      if wtab.length != 0x10000 then throw new IllegalArgumentException("wtab must cover the BMP")
      CellsNative.fl_cells_put_run(c.at(j * CellInts), src.at(from), n, wtab.at(0), room, sid, usedBox.at(0))

  /** 直前の putRun で消費したコードポイント数。 */
  def runUsed: Int = usedBox(0)
