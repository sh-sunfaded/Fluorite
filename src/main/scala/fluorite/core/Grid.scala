package fluorite.core

/** グリッドの1セル。M3 で属性を拡充する。 */
final case class Cell(ch: Char, fg: Int, bg: Int, flags: Int)

/**
 * リングバッファ方式のグリッド(表示部 + スクロールバック)。M3 で本実装。
 * 骨格では固定長バッファで保持する。
 */
final class Grid(val cols: Int, val rows: Int, val scrollback: Int):
  require(cols > 0 && rows > 0 && scrollback >= 0)
  private val cells: Array[Cell] = Array.fill(cols * (rows + scrollback))(Cell(' ', 7, 0, 0))

  def cellAt(x: Int, y: Int): Cell =
    require(x >= 0 && x < cols && y >= 0 && y < rows + scrollback)
    cells(y * cols + x)

  def put(x: Int, y: Int, c: Cell): Unit =
    require(x >= 0 && x < cols && y >= 0 && y < rows + scrollback)
    cells(y * cols + x) = c
