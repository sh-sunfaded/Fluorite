package fluorite.render

import fluorite.core.Grid

/**
 * ダメージトラッキング(GL 非依存)。前回描いた状態(セル + カーソル + パレット)を覚えておき、
 * 今回の Grid との差分から「描き直す行」を求める。
 */
final class Damage(val cols: Int, val rows: Int):
  private val n = cols * rows
  private val pCp = new Array[Int](n)
  private val pFg = new Array[Int](n)
  private val pBg = new Array[Int](n)
  private val pFl = new Array[Int](n)
  private val pUl = new Array[Int](n)
  private val pImg = new Array[Int](n)
  private val pZw = Array.fill[String](n)("")
  private var valid = false

  // 前回のカーソル(表示, x, y, 形)とパレット署名
  private var pCurVisible = false
  private var pCurX = -1
  private var pCurY = -1
  private var pCurShape = -1
  private var pPalette = 0L

  /** 描き直す行(update が毎回埋める)。 */
  val dirty = new Array[Boolean](rows)

  /** 次の update ですべての行を dirty にする。 */
  def invalidate(): Unit = valid = false

  /** Grid と比べて dirty を更新し、dirty な行数を返す。前回の状態は今回のものに置き換わる。 */
  def update(grid: Grid, cursorOn: Boolean = true): Int =
    require(grid.cols == cols && grid.rows == rows, "grid size changed")
    val palette = paletteSignature(grid)
    val all = !valid || palette != pPalette
    var y = 0
    while y < rows do
      var d = all
      var x = 0
      while x < cols do
        val c = grid.viewCellAt(x, y)
        val i = y * cols + x
        val im = grid.viewImageAt(x, y)
        if c.cp != pCp(i) || (c.zw ne pZw(i)) && c.zw != pZw(i) || c.fg != pFg(i) || c.bg != pBg(i) || c.flags != pFl(i) || c.ul != pUl(i) || im != pImg(i) then
          d = true
          pImg(i) = im
          pCp(i) = c.cp
          pZw(i) = c.zw
          pFg(i) = c.fg
          pBg(i) = c.bg
          pFl(i) = c.flags
          pUl(i) = c.ul
        x += 1
      dirty(y) = d
      y += 1
    val cy = grid.cursorY + grid.displayOffset
    val visible = grid.showCursor && cursorOn && cy >= 0 && cy < rows
    val cx = grid.cursorX
    val shape = grid.cursorShape
    if valid && (visible != pCurVisible || cx != pCurX || cy != pCurY || shape != pCurShape) then
      if pCurY >= 0 && pCurY < rows then dirty(pCurY) = true
      if cy >= 0 && cy < rows then dirty(cy) = true
    pCurVisible = visible
    pCurX = cx
    pCurY = cy
    pCurShape = shape
    pPalette = palette
    valid = true
    var count = 0
    y = 0
    while y < rows do
      if dirty(y) then count += 1
      y += 1
    count

  /** OSC 4 / 10 / 11 / 12 によるパレット変更を検出するための署名。 */
  private def paletteSignature(grid: Grid): Long =
    var h = 1469598103934665603L
    var i = 0
    while i < 256 do
      h = (h ^ grid.paletteColor(i)) * 1099511628211L
      i += 1
    i = 0
    while i < 3 do
      h = (h ^ grid.dynamicColor(i)) * 1099511628211L
      i += 1
    h
