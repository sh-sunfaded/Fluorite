package fluorite.core

/** 選択の種類。Simple = ドラッグ、Word = ダブルクリック、Lines = トリプルクリック、Block = 矩形。 */
enum SelectionKind:
  case Simple, Word, Lines, Block

/** グリッド上の点。line は「絶対行」(画面の y + Grid.scrollEpoch)で、スクロールしても同じ内容を指す。 */
final case class SelPoint(col: Int, line: Long)

/** 選択範囲(画面座標、両端含む)。start <= end(行優先)。y は履歴なら負。 */
final case class SelRange(x0: Int, y0: Int, x1: Int, y1: Int, block: Boolean)

/**
 * 選択範囲(M6)。アンカーとヘッドの 2 点を絶対行で持ち、種類に応じて単語や行へ広げた範囲を Grid から求める。
 * 単一クリックのまま動かしていない Simple は空(何も選ばない)。
 */
final class Selection:
  private var kindV = SelectionKind.Simple
  private var anchorV: Option[SelPoint] = None
  private var headV = SelPoint(0, 0)

  def kind: SelectionKind = kindV
  def anchor: Option[SelPoint] = anchorV
  def head: SelPoint = headV

  /** 選択を始める。 */
  def start(k: SelectionKind, col: Int, line: Long): Unit =
    kindV = k
    anchorV = Some(SelPoint(col, line))
    headV = SelPoint(col, line)

  /** ドラッグでヘッドを動かす。 */
  def update(col: Int, line: Long): Unit =
    if anchorV.isDefined then headV = SelPoint(col, line)

  def clear(): Unit = anchorV = None

  def active: Boolean = anchorV.isDefined

  /** 見た目上の範囲(画面座標)。空なら None。履歴から消えた部分は切り詰める。 */
  def range(g: Grid): Option[SelRange] =
    anchorV match
      case None => None
      case Some(a) =>
        val epoch = g.scrollEpoch
        val ay = (a.line - epoch).toInt
        val hy = (headV.line - epoch).toInt
        val (sx, sy, ex, ey) =
          if ay < hy || (ay == hy && a.col <= headV.col) then (a.col, ay, headV.col, hy) else (headV.col, hy, a.col, ay)
        kindV match
          case SelectionKind.Simple =>
            if a.col == headV.col && ay == hy then None else clip(g, SelRange(sx, sy, ex, ey, block = false))
          case SelectionKind.Block =>
            if a.col == headV.col && ay == hy then None
            else clip(g, SelRange(math.min(a.col, headV.col), sy, math.max(a.col, headV.col), ey, block = true))
          case SelectionKind.Word =>
            val (wsx, wsy) = Selection.wordStart(g, sx, sy)
            val (wex, wey) = Selection.wordEnd(g, ex, ey)
            clip(g, SelRange(wsx, wsy, wex, wey, block = false))
          case SelectionKind.Lines =>
            val ys = Selection.lineStart(g, sy)
            val ye = Selection.lineEnd(g, ey)
            clip(g, SelRange(0, ys, g.cols - 1, ye, block = false))

  private def clip(g: Grid, r: SelRange): Option[SelRange] =
    val minY = -g.historySize
    val maxY = g.rows - 1
    if r.y1 < minY || r.y0 > maxY then None
    else
      val y0 = math.max(r.y0, minY)
      val x0 = if r.y0 < minY then 0 else r.x0
      val y1 = math.min(r.y1, maxY)
      val x1 = if r.y1 > maxY then g.cols - 1 else r.x1
      Some(SelRange(math.max(x0, 0), y0, math.min(x1, g.cols - 1), y1, r.block))

  /** (x, y) の画面セルが選択に含まれるか。 */
  def contains(g: Grid, x: Int, y: Int): Boolean =
    range(g).exists(Selection.contains(_, x, y))

  /** 選択されている画面行の範囲 [y0, y1](描画の更新範囲用)。 */
  def rowSpan(g: Grid): Option[(Int, Int)] = range(g).map(r => (r.y0, r.y1))

  /** 選択テキスト。空なら None。 */
  def text(g: Grid): Option[String] = range(g).map(Selection.extract(g, _)).filter(_.nonEmpty)

object Selection:
  /** alacritty の既定の semantic_escape_chars。 */
  val DefaultSeparators: String = ",│`|:\"' ()[]{}<>\t"

  /** ダブルクリックの単語境界に使う文字(テストや設定から差し替え可)。 */
  var separators: String = DefaultSeparators

  def contains(r: SelRange, x: Int, y: Int): Boolean =
    if y < r.y0 || y > r.y1 then false
    else if r.block then x >= r.x0 && x <= r.x1
    else if r.y0 == r.y1 then x >= r.x0 && x <= r.x1
    else if y == r.y0 then x >= r.x0
    else if y == r.y1 then x <= r.x1
    else true

  private def isSep(g: Grid, x: Int, y: Int): Boolean =
    val c = g.cellAt(x, y)
    if (c.flags & CellFlags.WideSpacer) != 0 then isSep(g, math.max(x - 1, 0), y)
    else
      val cp = if c.cp == 0 then ' ' else c.cp
      separators.indexOf(cp) >= 0

  /** 行 y の手前の行が折り返しで y へ続いているか。 */
  private def continuesFromAbove(g: Grid, y: Int): Boolean = y - 1 >= -g.historySize && g.isWrapped(y - 1)

  /** 論理行(折り返しの連なり)の先頭の行。 */
  def lineStart(g: Grid, y: Int): Int =
    var r = y
    while continuesFromAbove(g, r) do r -= 1
    r

  /** 論理行の最後の行。 */
  def lineEnd(g: Grid, y: Int): Int =
    var r = y
    while r < g.rows - 1 && g.isWrapped(r) do r += 1
    r

  /** (x, y) を含む単語の先頭。区切り文字の上なら、そのセルだけ。折り返しをまたぐ。 */
  def wordStart(g: Grid, x0: Int, y0: Int): (Int, Int) =
    val cx = math.min(math.max(x0, 0), g.cols - 1)
    if isSep(g, cx, y0) then (headOfWide(g, cx, y0), y0)
    else
      var x = cx
      var y = y0
      var go = true
      while go do
        if x > 0 then
          if isSep(g, x - 1, y) then go = false else x -= 1
        else if continuesFromAbove(g, y) && !isSep(g, g.cols - 1, y - 1) then
          y -= 1
          x = g.cols - 1
        else go = false
      (headOfWide(g, x, y), y)

  def wordEnd(g: Grid, x0: Int, y0: Int): (Int, Int) =
    val cx = math.min(math.max(x0, 0), g.cols - 1)
    if isSep(g, cx, y0) then (tailOfWide(g, cx, y0), y0)
    else
      var x = cx
      var y = y0
      var go = true
      while go do
        if x < g.cols - 1 then
          if isSep(g, x + 1, y) then go = false else x += 1
        else if y < g.rows - 1 && g.isWrapped(y) && !isSep(g, 0, y + 1) then
          y += 1
          x = 0
        else go = false
      (tailOfWide(g, x, y), y)

  private def headOfWide(g: Grid, x: Int, y: Int): Int =
    if x > 0 && (g.cellAt(x, y).flags & CellFlags.WideSpacer) != 0 then x - 1 else x
  private def tailOfWide(g: Grid, x: Int, y: Int): Int =
    if (g.cellAt(x, y).flags & CellFlags.Wide) != 0 && x + 1 < g.cols then x + 1 else x

  /**
   * 範囲のテキスト。全角のスペーサは飛ばし、空のセルは空白にする。
   * 行末の空白は削り、折り返しで続く行は改行を入れずにつなぐ。最後の行の後ろには改行を付けない。
   */
  def extract(g: Grid, r: SelRange): String =
    val sb = new java.lang.StringBuilder
    var y = r.y0
    while y <= r.y1 do
      val xa = if r.block then r.x0 else if y == r.y0 then r.x0 else 0
      val xb = if r.block then r.x1 else if y == r.y1 then r.x1 else g.cols - 1
      val rowStart = sb.length
      var x = xa
      // HT が書いたタブ文字の後ろは、次のタブ位置か空白以外のセルまで飛ばす(alacritty の line_to_string)
      var tabMode = false
      while x <= xb do
        val c = g.cellAt(x, y)
        val blank = c.cp == 0 || c.cp == ' '
        if tabMode && (g.isTabStop(x) || !blank) then tabMode = false
        if !tabMode then
          if c.cp == '\t' then tabMode = true
          if (c.flags & (CellFlags.WideSpacer | CellFlags.LeadingSpacer)) == 0 then
            sb.appendCodePoint(if c.cp == 0 then ' ' else c.cp)
            sb.append(c.zw)
        x += 1
      val continues = !r.block && g.isWrapped(y) && y < r.y1
      if !continues then
        var end = sb.length
        while end > rowStart && sb.charAt(end - 1) == ' ' do end -= 1
        sb.setLength(end)
        if y < r.y1 then sb.append('\n')
      y += 1
    sb.toString

/** ダブル / トリプルクリックの判定。同じボタン・同じセルで、前のクリックから thresholdMs 以内なら回数を進める(3 の次は 1)。 */
final class ClickCounter(val thresholdMs: Long = 400L):
  private var lastButton = -1
  private var lastCol = -1
  private var lastRow = -1
  private var lastTime = Long.MinValue
  private var count = 0

  def register(button: Int, col: Int, row: Int, nowMs: Long): Int =
    if button == lastButton && col == lastCol && row == lastRow && nowMs - lastTime <= thresholdMs then count = if count >= 3 then 1 else count + 1
    else count = 1
    lastButton = button
    lastCol = col
    lastRow = row
    lastTime = nowMs
    count

  def reset(): Unit =
    lastButton = -1
    count = 0
