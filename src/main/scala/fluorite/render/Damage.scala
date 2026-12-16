package fluorite.render

import fluorite.core.Grid

/**
 * ダメージトラッキング(GL 非依存)。M12 で pull 型(毎フレーム全セルを前回のスナップショットと比べる)から push 型へ:
 * セルを書き換える経路(Screen の touch / clearRange / clearRow / copyRow ...)が物理行ごとの dirty を立て、
 * ここでは表示中の各行について「その物理行が dirty」「前回その表示行に出していた物理行と違う(スクロール・表示オフセット)」
 * 「画面の格納が替わった(代替画面・リサイズ・リングの再配置)」「パレットが変わった」だけを見る。1 フレームのコストは O(rows)。
 * Ghostty の damage-tracking と同じ考え方(書いた側が知らせる)。
 */
final class Damage(val cols: Int, val rows: Int):
  /** 前回その表示行に出した物理行(-1 = 未描画)。 */
  private val shown = Array.fill(rows)(-1)
  private var pToken = Long.MinValue
  private var valid = false

  // 前回のカーソル(表示, x, y, 形)とパレット署名
  private var pCurVisible = false
  private var pCurX = -1
  private var pCurY = -1
  private var pCurShape = -1
  private var pPalette = 0L

  /** 描き直す行(update が毎回埋める)。 */
  val dirty = new Array[Boolean](rows)

  /** 1 行を dirty にする(次の update が上書きするので、update の後・描画の前に呼ぶ)。範囲外は無視。 */
  def markRow(y: Int): Unit = if y >= 0 && y < rows then dirty(y) = true

  /** 次の update ですべての行を dirty にする。 */
  def invalidate(): Unit = valid = false

  /** Grid の push 型 dirty を読んで dirty を更新し、dirty な行数を返す。読んだ物理行の Grid 側のフラグは下ろす。 */
  def update(grid: Grid, cursorOn: Boolean = true): Int =
    require(grid.cols == cols && grid.rows == rows, "grid size changed")
    val palette = paletteSignature(grid)
    val token = grid.storageToken
    val all = !valid || palette != pPalette || token != pToken
    val off = grid.displayOffset
    var count = 0
    var y = 0
    while y < rows do
      val r = grid.physRow(y - off)
      var d = all || shown(y) != r
      if grid.physRowDirty(r) then
        d = true
        grid.clearPhysRowDirty(r)
      shown(y) = r
      dirty(y) = d
      y += 1
    val cy = grid.cursorY + off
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
    pToken = token
    valid = true
    y = 0
    while y < rows do
      if dirty(y) then count += 1
      y += 1
    count

  /** 直近の update が見たパレット署名(行キャッシュを捨てる判断に使う)。 */
  def paletteSig: Long = pPalette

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
