package fluorite.core

/**
 * vi モード(M7)。端末の内容(履歴含む)の上を動くカーソルと、v / V / Ctrl+v の選択、y のヤンク、/ ? n N の検索連携。
 * 座標は Grid の座標(履歴は y < 0)。キー入力の解釈だけを持ち、描画(vi カーソルの重ね描き)は Overlay が担当する。
 *
 * 対応するコマンド(数字の接頭辞で回数指定可):
 *  h j k l / 矢印、w W b B e E、0 ^ $、gg G、H M L、Ctrl+d / u / f / b、{ }、
 *  v V Ctrl+v(選択)、y(ヤンク)、/ ? n N(検索)、i q(vi を抜ける)、Esc(選択を解除 → 抜ける)。
 */
final class ViMode(
    g: Grid,
    val selection: Selection,
    val search: SearchState,
    copy: String => Unit,
    startSearch: Boolean => Unit,
):
  var active = false
  var x = 0
  var y = 0
  private var count = 0
  private var pendingG = false
  var visual: Option[SelectionKind] = None
  var version = 0L
  private var epoch0 = 0L

  private def bump(): Unit = version += 1

  /** 出力でテキストがスクロールした分だけ、カーソルを同じテキストの上に保つ。 */
  def sync(): Unit =
    val e = g.scrollEpoch
    if active && e != epoch0 then
      y = clampY(y - (e - epoch0).toInt)
      bump()
    epoch0 = e

  /** 端末のカーソルの位置から始める。 */
  def enter(): Unit =
    active = true
    epoch0 = g.scrollEpoch
    x = g.cursorX
    y = g.cursorY
    count = 0
    pendingG = false
    visual = None
    bump()

  def exit(): Unit =
    active = false
    visual = None
    selection.clear()
    count = 0
    pendingG = false
    g.scrollDisplayToBottom()
    bump()

  // ------------------------------------------------------------------ 位置の操作

  private def top: Int = -g.historySize
  private def bottom: Int = g.rows - 1

  private def clampX(v: Int): Int = math.min(math.max(v, 0), g.cols - 1)
  private def clampY(v: Int): Int = math.min(math.max(v, top), bottom)

  /** 全角の 2 セル目なら頭のセルへ。 */
  private def headOf(cx: Int, cy: Int): Int =
    if cx > 0 && (g.cellAt(cx, cy).flags & CellFlags.WideSpacer) != 0 then cx - 1 else cx

  /** カーソルを動かし、画面に見えるようにし、選択中なら選択を伸ばす。jump は大きな移動(中央付近へ)。 */
  def moveTo(nx: Int, ny: Int, jump: Boolean = false): Unit =
    y = clampY(ny)
    x = headOf(clampX(nx), y)
    ensureVisible(jump)
    if visual.isDefined then selection.update(x, y + g.scrollEpoch)
    bump()

  private def ensureVisible(jump: Boolean): Unit =
    val off = g.displayOffset
    val vr = y + off
    if vr < 0 || vr >= g.rows then
      if jump then g.scrollToRow(y)
      else if vr < 0 then g.setDisplayOffset(-y)
      else g.setDisplayOffset(g.rows - 1 - y)

  // ------------------------------------------------------------------ 文字の分類(単語移動)

  private val Blank = 0
  private val WordC = 1
  private val Punct = 2

  /** 位置 (cx, cy) の分類。cx == cols は行末(改行)の仮想位置で、空白。big = WORD(空白かどうかだけ)。 */
  private def cls(cx: Int, cy: Int, big: Boolean): Int =
    if cx >= g.cols then Blank
    else
      val c = g.cellAt(cx, cy)
      val cp = if (c.flags & CellFlags.WideSpacer) != 0 then g.cellAt(math.max(cx - 1, 0), cy).cp else c.cp
      if cp == 0 || Regex.isSpace(cp) then Blank
      else if big then WordC
      else if Regex.isWordChar(cp) then WordC
      else Punct

  /** 位置を 1 つ進める(行末の仮想位置を挟む。折り返しの行は挟まない)。端なら None。 */
  private def nextPos(p: (Int, Int)): Option[(Int, Int)] =
    val (px, py) = p
    if px < g.cols - 1 then Some((px + 1, py))
    else if px == g.cols - 1 && !(g.isWrapped(py) && py < bottom) then Some((g.cols, py))
    else if py < bottom then Some((0, py + 1))
    else None

  private def prevPos(p: (Int, Int)): Option[(Int, Int)] =
    val (px, py) = p
    if px > 0 then Some((px - 1, py))
    else if py > top then
      if g.isWrapped(py - 1) then Some((g.cols - 1, py - 1)) else Some((g.cols, py - 1))
    else None

  private def clsAt(p: (Int, Int), big: Boolean): Int = cls(p._1, p._2, big)

  private def wordForward(p0: (Int, Int), big: Boolean): (Int, Int) =
    var p = p0
    val c0 = clsAt(p, big)
    var go = true
    if c0 != Blank then
      while go do
        nextPos(p) match
          case Some(n) if clsAt(n, big) == c0 => p = n
          case Some(n) =>
            p = n
            go = false
          case None => go = false
    go = clsAt(p, big) == Blank
    while go do
      nextPos(p) match
        case Some(n) =>
          p = n
          go = clsAt(p, big) == Blank
        case None => go = false
    p

  private def wordBackward(p0: (Int, Int), big: Boolean): (Int, Int) =
    var p = prevPos(p0).getOrElse(p0)
    var go = clsAt(p, big) == Blank
    while go do
      prevPos(p) match
        case Some(n) =>
          p = n
          go = clsAt(p, big) == Blank
        case None => go = false
    val c = clsAt(p, big)
    go = c != Blank
    while go do
      prevPos(p) match
        case Some(n) if clsAt(n, big) == c => p = n
        case _ => go = false
    p

  private def wordEnd(p0: (Int, Int), big: Boolean): (Int, Int) =
    var p = nextPos(p0).getOrElse(p0)
    var go = clsAt(p, big) == Blank
    while go do
      nextPos(p) match
        case Some(n) =>
          p = n
          go = clsAt(p, big) == Blank
        case None => go = false
    val c = clsAt(p, big)
    go = c != Blank
    while go do
      nextPos(p) match
        case Some(n) if clsAt(n, big) == c => p = n
        case _ => go = false
    p

  private def lastNonBlank(cy: Int): Int =
    var cx = g.cols - 1
    while cx > 0 && cls(cx, cy, big = true) == Blank do cx -= 1
    cx

  private def firstNonBlank(cy: Int): Int =
    var cx = 0
    while cx < g.cols - 1 && cls(cx, cy, big = true) == Blank do cx += 1
    if cls(cx, cy, big = true) == Blank then 0 else cx

  private def rowBlank(cy: Int): Boolean =
    var cx = 0
    var blank = true
    while blank && cx < g.cols do
      if cls(cx, cy, big = true) != Blank then blank = false
      cx += 1
    blank

  // ------------------------------------------------------------------ キー入力

  private def n: Int = math.max(count, 1)

  private def repeat(f: => Unit): Unit =
    var i = 0
    val k = n
    while i < k do
      f
      i += 1

  private def moveWord(f: ((Int, Int), Boolean) => (Int, Int), big: Boolean): Unit =
    var p = (x, y)
    repeat { p = f(p, big) }
    moveTo(math.min(p._1, g.cols - 1), p._2)

  private def startVisual(k: SelectionKind): Unit =
    if visual.contains(k) then
      visual = None
      selection.clear()
    else
      visual = Some(k)
      selection.start(k, x, y + g.scrollEpoch)
    bump()

  private def yank(): Unit =
    selection.text(g).foreach(copy)
    visual = None
    selection.clear()
    bump()

  /** 一致の先頭へ移動。 */
  private def jumpTo(m: Option[Match]): Unit = m.foreach(mm => moveTo(mm.x0, mm.y0, jump = true))

  /** 通常の文字(h j k l など)。 */
  def char(cp: Int): Unit =
    sync()
    if pendingG then
      pendingG = false
      if cp == 'g' then
        moveTo(0, top, jump = true)
        count = 0
      else count = 0
    else if cp >= '1' && cp <= '9' || (cp == '0' && count > 0) then count = math.min(count * 10 + (cp - '0'), 99999)
    else
      cp match
        case 'h' => moveTo(x - n, y)
        case 'l' => moveTo(x + n, y)
        case 'j' => moveTo(x, y + n)
        case 'k' => moveTo(x, y - n)
        case '0' => moveTo(0, y)
        case '^' => moveTo(firstNonBlank(y), y)
        case '$' => moveTo(lastNonBlank(y), y)
        case 'w' => moveWord(wordForward, big = false)
        case 'W' => moveWord(wordForward, big = true)
        case 'b' => moveWord(wordBackward, big = false)
        case 'B' => moveWord(wordBackward, big = true)
        case 'e' => moveWord(wordEnd, big = false)
        case 'E' => moveWord(wordEnd, big = true)
        case 'g' =>
          pendingG = true
          bump()
          return
        case 'G' => moveTo(0, bottom, jump = true)
        case 'H' => moveTo(x, -g.displayOffset)
        case 'M' => moveTo(x, -g.displayOffset + g.rows / 2)
        case 'L' => moveTo(x, -g.displayOffset + g.rows - 1)
        case '{' =>
          var yy = y
          repeat {
            yy -= 1
            while yy > top && !rowBlank(yy) do yy -= 1
          }
          moveTo(0, yy, jump = true)
        case '}' =>
          var yy = y
          repeat {
            yy += 1
            while yy < bottom && !rowBlank(yy) do yy += 1
          }
          moveTo(0, yy, jump = true)
        case 'v' => startVisual(SelectionKind.Simple)
        case 'V' => startVisual(SelectionKind.Lines)
        case 'y' => yank()
        case '/' => startSearch(true)
        case '?' => startSearch(false)
        case 'n' => jumpTo(search.stepFrom(g, x, y, sameDirection = true))
        case 'N' => jumpTo(search.stepFrom(g, x, y, sameDirection = false))
        case 'i' | 'q' => exit()
        case _ => ()
      count = 0

  /** 名前付きのキー(GLFW のキー名、Mods)。処理したら true。 */
  def key(name: String, mods: Int): Boolean =
    sync()
    val ctrl = (mods & Mods.Control) != 0
    val half = math.max(g.rows / 2, 1)
    val page = math.max(g.rows - 1, 1)
    def scrollBy(lines: Int): Unit =
      // 画面もカーソルも同じだけ(lines > 0 で下へ)動かす。画面が端で動けない分はカーソルだけが動く
      g.scrollDisplay(-lines)
      moveTo(x, y + lines)
    if ctrl then
      name match
        case "d" =>
          scrollBy(half)
          true
        case "u" =>
          scrollBy(-half)
          true
        case "f" =>
          scrollBy(page)
          true
        case "b" =>
          scrollBy(-page)
          true
        case "v" =>
          startVisual(SelectionKind.Block)
          true
        case _ => false
    else
      name match
        case "escape" =>
          if visual.isDefined then
            visual = None
            selection.clear()
            bump()
          else exit()
          true
        case "left" =>
          char('h')
          true
        case "right" =>
          char('l')
          true
        case "up" =>
          char('k')
          true
        case "down" =>
          char('j')
          true
        case "home" =>
          char('0')
          true
        case "end" =>
          char('$')
          true
        case "pageup" =>
          scrollBy(-page)
          true
        case "pagedown" =>
          scrollBy(page)
          true
        case "return" =>
          char('j')
          true
        case _ => false

  /** 最下行のステータス。 */
  def status: String =
    val mode = visual match
      case Some(SelectionKind.Lines) => "VISUAL LINE"
      case Some(SelectionKind.Block) => "VISUAL BLOCK"
      case Some(_) => "VISUAL"
      case None => "VI"
    val pend = if count > 0 then s" $count" else if pendingG then " g" else ""
    s"-- $mode --$pend  line ${y + g.historySize + 1}/${g.historySize + g.rows}, col ${x + 1}"
