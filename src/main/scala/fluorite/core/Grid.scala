package fluorite.core

import java.nio.charset.StandardCharsets
import scala.collection.mutable.ArrayBuffer

/** セル 1 個のスナップショット(テスト・描画用。内部は並列配列で保持する)。 */
/** zw はセルに付いた幅 0 の文字(結合文字など。無ければ空文字列)。 */
final case class Cell(cp: Int, fg: Int, bg: Int, flags: Int, ul: Int, link: Int, zw: String = "")

/**
 * 端末の意味層(M3)。VtParser のイベント(TermHandler)を受けて、グリッド(セル配列 + リング式スクロールバック)、
 * カーソル、モード、SGR、OSC の状態を更新する。挙動の基準は alacritty_terminal(term/mod.rs と vte の ansi.rs)。
 *
 * 画面外への応答(DSR/DA/DECRQM/色の問い合わせ)は `onReply` に渡す(M1 の PTY 書き込みへ繋ぐ)。
 * 単スレッド前提。unsafe は使わない。
 */
final class Grid(initCols: Int, initRows: Int, val scrollbackLimit: Int = Grid.DefaultScrollback) extends TermHandler:
  require(initCols > 0 && initRows > 0 && scrollbackLimit >= 0)
  import CellFlags as F

  private var colsN = initCols
  private var rowsN = initRows

  /** 現在の桁数・行数(`resize` で変わる)。 */
  def cols: Int = colsN
  def rows: Int = rowsN

  private var primary = new Screen(initCols, initRows, scrollbackLimit)
  private var altScreen = new Screen(initCols, initRows, 0)
  private var scr: Screen = primary
  private var inAlt = false

  private def cur: Cursor = scr.cursor

  // ------------------------------------------------------------------ 状態(公開は読み取り用)

  /** DECSTBM のスクロールリージョン(両端含む、0 起点)。 */
  var regTop = 0
  var regBot: Int = initRows - 1

  private var tabs = new Array[Boolean](initCols)

  // モード
  var insertMode = false // IRM (4)
  var lineFeedNewLine = false // LNM (20)
  var appCursor = false // DECCKM (1)
  var originMode = false // DECOM (6)
  var autoWrap = true // DECAWM (7)
  var cursorBlinking = false // 12
  var showCursor = true // DECTCEM (25)
  var mouseClick = false // 1000
  var mouseDrag = false // 1002
  var mouseMotion = false // 1003
  var focusInOut = false // 1004
  var utf8Mouse = false // 1005
  var sgrMouse = false // 1006
  var alternateScroll = false // 1007
  var urgencyHints = false // 1042
  var bracketedPaste = false // 2004
  /** 2026(同期出力)。BSU(h)で深さを 1 増やし、ESU(l)で 1 減らす。深さが 0 より大きい間は「保留中」(M8)。 */
  var syncDepth = 0
  def syncUpdate: Boolean = syncDepth > 0

  /** 保留を強制的に解く(ESU が来ないまま長引いた時のタイムアウト用)。 */
  def endSync(): Unit = syncDepth = 0
  var appKeypad = false // ESC = / ESC >

  // OSC / 記録系
  var title: Option[String] = None
  private val titleStack = ArrayBuffer.empty[Option[String]]
  var cwd: Option[String] = None
  var cursorShape = 0 // 0 = Block, 1 = Underline, 2 = Beam
  var cursorStyleDefault = true // DECSCUSR 0 / 未設定
  var clipboardStore: Option[(Char, String)] = None // OSC 52(set): (対象, base64)
  var clipboardLoadRequests = 0 // OSC 52(query)の回数
  var lastClipboardLoad: Option[Char] = None
  var bellCount = 0
  private var precedingChar = -1

  // キーボードモード(kitty)。M8 で入力側が使う。
  private var kbdStack = ArrayBuffer.empty[Int]
  /** 表示していない側の画面の kitty keyboard のスタック(alacritty と同じく、代替画面とメイン画面で別々に持つ)。 */
  private var inactiveKbdStack = ArrayBuffer.empty[Int]
  var kbdMode = 0

  // ハイパーリンク(OSC 8): セルに入る link id は 1 起点
  private val links = ArrayBuffer.empty[(Option[String], String)]

  // 動的カラー(OSC 4 / 10-12): -1 = 上書きなし
  private val paletteOverride = Array.fill(256)(-1)
  private val dynOverride = Array.fill(3)(-1) // 0 = fg(10), 1 = bg(11), 2 = cursor(12)

  /** 画面外への応答の送り先(DSR/DA/DECRQM/OSC 色問い合わせ)。既定は捨てる。 */
  var onReply: Array[Byte] => Unit = _ => ()

  resetTabs()

  // ------------------------------------------------------------------ 読み取り API

  def cursorX: Int = cur.x
  def cursorY: Int = cur.y
  def cursorWrapPending: Boolean = cur.wrapPending
  def isAltScreen: Boolean = inAlt
  def historySize: Int = scr.histLen
  def currentFg: Int = cur.fg
  def currentFlags: Int = cur.flags
  def isTabStop(x: Int): Boolean = x >= 0 && x < cols && tabs(x)
  def keyboardStack: Vector[Int] = kbdStack.toVector
  def titleStackDepth: Int = titleStack.size

  /** y = 0 が画面の先頭、y < 0 が履歴(-1 が最新)。範囲外は空白セル。 */
  def cellAt(x: Int, y: Int): Cell =
    if x < 0 || x >= cols || !scr.validRow(y) then Cell(0, 0, 0, 0, 0, 0)
    else
      val i = scr.idx(x, y)
      val e = scr.extraAt(i)
      if e == null then Cell(scr.cp(i), scr.fg(i), scr.bg(i), scr.fl(i), 0, 0)
      else Cell(scr.cp(i), scr.fg(i), scr.bg(i), scr.fl(i) & ~F.Extra, e.ul, e.link, if e.zw == null then "" else e.zw)

  def isWrapped(y: Int): Boolean = scr.validRow(y) && scr.wrapped(scr.lineIdx(y))

  /** 1 行の文字列(全角のスペーサは飛ばし、右端の空白は除く)。 */
  def lineText(y: Int): String =
    if !scr.validRow(y) then ""
    else
      val sb = new java.lang.StringBuilder
      var x = 0
      while x < cols do
        val i = scr.idx(x, y)
        val f = scr.fl(i)
        if (f & (F.WideSpacer | F.LeadingSpacer)) == 0 then
          sb.appendCodePoint(if scr.cp(i) == 0 then ' ' else scr.cp(i))
          val z = scr.zwAt(i)
          if z != null then sb.append(z)
        x += 1
      var end = sb.length
      while end > 0 && sb.charAt(end - 1) == ' ' do end -= 1
      sb.substring(0, end)

  def screenText: Vector[String] = Vector.tabulate(rows)(lineText)

  def hyperlinkAt(x: Int, y: Int): Option[(Option[String], String)] =
    val l = cellAt(x, y).link
    if l > 0 && l <= links.size then Some(links(l - 1)) else None

  /** 現在のパレット色(OSC 4 の上書きを反映した RGB)。 */
  def paletteColor(i: Int): Int = if paletteOverride(i & 0xff) >= 0 then paletteOverride(i & 0xff) else basePalette(i & 0xff)
  def dynamicColor(which: Int): Int =
    if dynOverride(which) >= 0 then dynOverride(which) else baseDyn(which)

  // ---- 設定(M5): OSC による上書きの「下」にある基準の色。OSC 104 / 110-112 はここへ戻る
  private val basePalette = Array.tabulate(256)(Grid.defaultPalette)
  private val baseDyn = Array.tabulate(3)(Grid.defaultDynamic)

  /** 設定されたカーソルの色 / 文字色(None = セルの前景 / 背景を使う)。 */
  var configCursorColor: Option[Int] = None
  var configCursorText: Option[Int] = None

  /** 起動時のカーソル形状・点滅(設定)。RIS と DECSCUSR 0 はここへ戻る。 */
  var defaultCursorShape = 0
  var defaultCursorBlinking = false

  /** 基準のパレット(256 色)と前景・背景・カーソル色を差し替える。OSC で上書き済みの色はそのまま。 */
  def setBaseColors(palette: Array[Int], fg: Int, bg: Int, cursor: Int): Unit =
    require(palette.length == 256)
    System.arraycopy(palette, 0, basePalette, 0, 256)
    baseDyn(0) = fg
    baseDyn(1) = bg
    baseDyn(2) = cursor

  /** OSC 12 で上書き済みならその色、なければ設定のカーソル色(どちらも無ければ None)。 */
  def cursorColorOverride: Option[Int] = if dynOverride(2) >= 0 then Some(dynOverride(2)) else configCursorColor

  /** 設定された「ブロックカーソル上の文字色」。 */
  def cursorTextOverride: Option[Int] = configCursorText

  /** 設定のカーソル形状を現在の形状にも反映する。 */
  def applyCursorStyle(shape: Int, blinking: Boolean): Unit =
    defaultCursorShape = shape
    defaultCursorBlinking = blinking
    cursorShape = shape
    cursorBlinking = blinking

  // ------------------------------------------------------------------ ビューポート(M7)

  // 表示オフセット = 履歴を何行ぶん遡って表示しているか(0 = 末尾)。上にいる間は新しい出力で履歴が増えた分だけ
  // 自動でずらすので、表示は動かない(追従しない)。末尾(0)にいる間は出力に追従する。
  private var viewStored = 0
  private var viewBase = 0L
  private var viewScreen: Screen = null

  /** 現在の表示オフセット(0..historySize)。代替画面では常に 0。 */
  def displayOffset: Int =
    if viewStored == 0 || (viewScreen ne scr) then 0
    else math.min(math.max(viewStored + (scr.scrolled - viewBase).toInt, 0), scr.histLen)

  /** 表示オフセットを絶対指定する(範囲に丸める)。 */
  def setDisplayOffset(n: Int): Unit =
    viewStored = math.min(math.max(n, 0), scr.histLen)
    viewBase = scr.scrolled
    viewScreen = scr

  /** delta > 0 で上(過去)へ、< 0 で下へ。 */
  def scrollDisplay(delta: Int): Unit = setDisplayOffset(displayOffset + delta)

  def scrollDisplayToBottom(): Unit = setDisplayOffset(0)
  def scrollDisplayToTop(): Unit = setDisplayOffset(scr.histLen)

  /** 画面座標の行 y(履歴は負)が表示範囲に入るようにスクロールする。入っていなければ中央付近へ。 */
  def scrollToRow(y: Int): Unit =
    val off = displayOffset
    val viewRow = y + off
    if viewRow < 0 || viewRow >= rows then setDisplayOffset(rows / 2 - y)

  /** 表示上の行 yView(0 = 表示の先頭)のセル。オフセットを反映する。 */
  def viewCellAt(x: Int, yView: Int): Cell = cellAt(x, yView - displayOffset)

  // ------------------------------------------------------------------ リサイズ(M6)

  /** 現在の画面の先頭から履歴へ押し出した行数の累計。選択範囲(絶対行 = y + scrollEpoch)の基準。 */
  def scrollEpoch: Long = scr.scrolled

  /**
   * 桁数・行数を変える。メイン画面は履歴を含めて新しい幅で折り直す(折り返しフラグに従う)。
   * 代替画面は折り直さず、左上を基準に切り詰める / 空白で伸ばす。
   * カーソルは画面内へクランプ、スクロールリージョンは全画面に戻し、タブストップは新しい桁を 8 刻みで補う。
   */
  def resize(newCols: Int, newRows: Int): Unit =
    require(newCols > 0 && newRows > 0)
    if newCols != colsN || newRows != rowsN then
      val oldCols = colsN
      // メイン画面
      val p = primary
      val rr = Reflow.run(p, newCols, newRows, scrollbackLimit, p.cursor.x, p.cursor.y, p.cursor.wrapPending)
      rr.screen.cursor.copyFrom(p.cursor)
      rr.screen.cursor.x = rr.cursorX
      rr.screen.cursor.y = rr.cursorY
      rr.screen.cursor.wrapPending = rr.cursorWrapPending
      rr.screen.saved.copyFrom(p.saved)
      clampCursor(rr.screen.saved, newCols, newRows)
      // 代替画面
      val a = altScreen
      val ns = new Screen(newCols, newRows, 0)
      var y = 0
      while y < math.min(rowsN, newRows) do
        val n = math.min(oldCols, newCols)
        System.arraycopy(a.cp, a.base(y), ns.cp, ns.base(y), n)
        System.arraycopy(a.fg, a.base(y), ns.fg, ns.base(y), n)
        System.arraycopy(a.bg, a.base(y), ns.bg, ns.base(y), n)
        System.arraycopy(a.fl, a.base(y), ns.fl, ns.base(y), n)
        var k = 0
        while k < n do
          ns.copyExtraFrom(a, a.base(y) + k, ns.base(y) + k)
          k += 1
        ns.wrapped(ns.lineIdx(y)) = a.wrapped(a.lineIdx(y)) && newCols == oldCols
        y += 1
      ns.cursor.copyFrom(a.cursor)
      clampCursor(ns.cursor, newCols, newRows)
      ns.saved.copyFrom(a.saved)
      clampCursor(ns.saved, newCols, newRows)
      var yy = 0
      while yy < newRows do
        ns.sanitizeRow(yy)
        yy += 1
      val wasAlt = inAlt
      primary = rr.screen
      altScreen = ns
      scr = if wasAlt then altScreen else primary
      colsN = newCols
      rowsN = newRows
      val nt = new Array[Boolean](newCols)
      var x = 0
      while x < newCols do
        nt(x) = if x < oldCols then tabs(x) else x % 8 == 0
        x += 1
      tabs = nt
      regTop = 0
      regBot = newRows - 1
      setDisplayOffset(0)

  private def clampCursor(c: Cursor, nc: Int, nr: Int): Unit =
    c.x = math.min(c.x, nc - 1)
    c.y = math.min(c.y, nr - 1)
    c.wrapPending = false

  // ------------------------------------------------------------------ 内部ユーティリティ

  private def reply(s: String): Unit = onReply(s.getBytes(StandardCharsets.UTF_8))

  private def resetTabs(): Unit =
    var i = 0
    while i < cols do
      tabs(i) = i % 8 == 0
      i += 1

  /** alacritty の goto: DECOM ならリージョン相対。 */
  private def goto(line: Int, col: Int): Unit =
    val (off, maxY) = if originMode then (regTop, regBot) else (0, rows - 1)
    cur.y = math.max(math.min(line + off, maxY), 0)
    cur.x = math.min(math.max(col, 0), cols - 1)
    cur.wrapPending = false

  private def erase(y: Int, x0: Int, x1: Int): Unit =
    if x1 > x0 then
      scr.clearRange(y, x0, x1, cur.bg)
      if x1 >= cols then scr.wrapped(scr.lineIdx(y)) = false
      scr.sanitizeRow(y)

  private def linefeed(): Unit =
    if cur.y == regBot then scrollUp(1)
    else if cur.y + 1 < rows then
      cur.y += 1

  private def scrollUp(n: Int): Unit = scr.scrollUp(regTop, regBot, n, cur.bg)
  private def scrollDown(n: Int): Unit = scr.scrollDown(regTop, regBot, n, cur.bg)

  private def wrapline(): Unit =
    if autoWrap then
      scr.wrapped(scr.lineIdx(cur.y)) = true
      if cur.y + 1 >= regBot + 1 then linefeed() else cur.y += 1
      cur.x = 0
      cur.wrapPending = false

  /** 1 セル書く(全角セルの上書きで壊れる相方の後始末込み)。 */
  private def putCell(x: Int, cpv: Int, extra: Int): Unit =
    val i = scr.idx(x, cur.y)
    val old = scr.fl(i)
    if (old & (F.Wide | F.WideSpacer)) != 0 then
      if (old & F.Wide) != 0 && x < cols - 1 then scr.fl(i + 1) = scr.fl(i + 1) & ~F.WideSpacer
      else if x > 0 then
        scr.cp(i - 1) = 0
        scr.fl(i - 1) = scr.fl(i - 1) & ~F.Wide
        scr.setZw(i - 1, null)
      if x <= 1 && scr.validRow(cur.y - 1) then
        val pl = scr.idx(cols - 1, cur.y - 1)
        scr.fl(pl) = scr.fl(pl) & ~F.LeadingSpacer
    if x == cols - 1 && (extra & F.LeadingSpacer) == 0 then scr.wrapped(scr.lineIdx(cur.y)) = false
    scr.cp(i) = cpv
    scr.fg(i) = cur.fg
    scr.bg(i) = cur.bg
    scr.fl(i) = cur.flags | extra // Extra ビットも消える
    if cur.ul != 0 || cur.link != 0 then scr.setExtra(i, cur.ul, cur.link, 0, null)

  private def mapCharset(cp: Int): Int =
    if cur.charsets(cur.activeCharset) == 1 then Grid.decGraphics(cp) else cp

  /** alacritty の Term::input。 */
  private def input(c0: Int): Unit =
    val width = CharWidth.of(c0)
    // 幅 0(結合文字など)は直前のセルに付ける(alacritty の push_zerowidth)。制御文字相当(unicode-width が None)は書かない。
    // 全角が 1 桁の端末には載らないので捨てる
    if width == 0 then pushZeroWidth(c0)
    else if width > 0 && width <= cols then
      val c = mapCharset(c0)
      if cur.wrapPending then wrapline()
      if insertMode && cur.x + width < cols then
        val b = scr.base(cur.y)
        var col = cols - width - 1
        while col >= cur.x do
          shiftCell(b + col, b + col + width)
          col -= 1
      var written = true
      if width == 1 then putCell(cur.x, c, 0)
      else
        if cur.x + 1 >= cols then
          if autoWrap then
            // 全角が収まらない: 行末に穴埋めセルを置いて折り返す
            putCell(cur.x, 0, F.LeadingSpacer)
            wrapline()
          else
            cur.wrapPending = true
            written = false
        if written then
          putCell(cur.x, c, F.Wide)
          cur.x += 1
          putCell(cur.x, 0, F.WideSpacer)
      if written then
        if cur.x + 1 < cols then cur.x += 1 else cur.wrapPending = true
        if insertMode then scr.sanitizeRow(cur.y)

  /** 幅 0 の文字を直前のセル(折り返し待ちならカーソルのセル、全角のスペーサならその頭)に付ける。 */
  private def pushZeroWidth(c: Int): Unit =
    var x = cur.x
    if !cur.wrapPending then x = math.max(x - 1, 0)
    if (scr.fl(scr.idx(x, cur.y)) & F.WideSpacer) != 0 then x = math.max(x - 1, 0)
    val i = scr.idx(x, cur.y)
    val z = scr.zwAt(i)
    // 異常な入力(結合文字の延々とした連続)でセルが際限なく伸びないよう、1 セル 32 文字(UTF-16)で打ち切る
    if z == null then scr.setZw(i, new String(Character.toChars(c)))
    else if z.length < Grid.MaxZeroWidth then scr.setZw(i, z + new String(Character.toChars(c)))

  /** セルの中身を dst へ移す(src は呼び出し側が後で上書きする前提のスワップ相当)。 */
  private def shiftCell(src: Int, dst: Int): Unit =
    scr.cp(dst) = scr.cp(src)
    scr.fg(dst) = scr.fg(src)
    scr.bg(dst) = scr.bg(src)
    scr.fl(dst) = scr.fl(src)
    scr.copyExtra(src, dst)

  private def blankCell(i: Int): Unit =
    scr.cp(i) = 0
    scr.fg(i) = 0
    scr.bg(i) = cur.bg
    scr.fl(i) = 0 // Extra ビットも消える(下線色・リンク・画像・幅 0 の文字もなくなる)

  // ------------------------------------------------------------------ TermHandler

  /**
   * 印字可能な ASCII の連続(M10)。挿入モードでなく、G0 が ASCII なら行ごとにまとめて書く。それ以外は 1 文字ずつ print と同じ。
   * 全角セルを上書きする時など、普通のセル以外に当たった時は putCell(相方の後始末込み)に任せる。
   */
  override def printAscii(bytes: Array[Byte], from: Int, until: Int): Unit =
    if insertMode || cur.charsets(cur.activeCharset) != 0 then super.printAscii(bytes, from, until)
    else
      var i = from
      while i < until do
        if cur.wrapPending then wrapline()
        val y = cur.y
        val b = scr.base(y)
        val fg = cur.fg
        val bg = cur.bg
        val flags = cur.flags
        val ul = cur.ul
        val link = cur.link
        val hasExtra = ul != 0 || link != 0
        // 行末に達するか(折り返し待ちになるか)、入力が尽きるまで、同じ行に書く
        var rowDone = false
        while i < until && !rowDone do
          val x = cur.x
          val c = bytes(i).toInt
          val j = b + x
          if (scr.fl(j) & (F.Wide | F.WideSpacer)) != 0 then putCell(x, c, 0)
          else
            if x == cols - 1 then scr.wrapped(scr.lineIdx(y)) = false
            scr.cp(j) = c
            scr.fg(j) = fg
            scr.bg(j) = bg
            scr.fl(j) = flags // Extra ビットも消える
            if hasExtra then scr.setExtra(j, ul, link, 0, null)
          i += 1
          if x + 1 < cols then cur.x = x + 1
          else
            cur.wrapPending = true
            rowDone = true
      precedingChar = bytes(until - 1).toInt

  override def print(codePoint: Int): Unit =
    input(codePoint)
    precedingChar = codePoint

  override def execute(b: Int): Unit =
    b match
      case 0x09 => putTab()
      case 0x08 =>
        if cur.x > 0 then
          cur.x -= 1
          cur.wrapPending = false
      case 0x0d =>
        cur.x = 0
        cur.wrapPending = false
      case 0x0a | 0x0b | 0x0c => linefeed() // LNM が立っていても CR はしない(alacritty は LF を常に linefeed として扱う)
      case 0x07 => bellCount += 1
      case 0x0f => cur.activeCharset = 0
      case 0x0e => cur.activeCharset = 1
      case _ => ()

  /** alacritty の put_tab(1): 空白のセルにはタブ文字を書いてから(コピー時にタブとして戻る)、次のタブ位置へ進む。 */
  private def putTab(): Unit =
    if cur.wrapPending then wrapline()
    else
      val i = scr.idx(cur.x, cur.y)
      if scr.cp(i) == 0 || scr.cp(i) == ' ' then scr.cp(i) = '\t'
      var done = false
      while !done do
        if cur.x + 1 == cols then done = true
        else
          cur.x += 1
          if tabs(cur.x) then done = true

  private def forwardTabs(n: Int): Unit =
    var k = 0
    while k < n && cur.x != cols - 1 do
      var c = cur.x
      var found = false
      var i = c + 1
      while i < cols && !found do
        c = i
        if tabs(i) then found = true
        i += 1
      cur.x = c
      k += 1

  private def backwardTabs(n: Int): Unit =
    var k = 0
    while k < n && cur.x != 0 do
      var c = cur.x
      var i = c - 1
      var found = false
      while i >= 0 && !found do
        if tabs(i) then
          c = i
          found = true
        i -= 1
      cur.x = c
      k += 1

  override def escDispatch(intermediates: Array[Byte], ignore: Boolean, byte: Int): Unit =
    val inter = new String(intermediates, StandardCharsets.ISO_8859_1)
    def charsetIndex: Int =
      inter match
        case "(" => 0
        case ")" => 1
        case "*" => 2
        case "+" => 3
        case _ => -1
    (byte.toChar, inter) match
      case ('B', _) => if charsetIndex >= 0 then cur.charsets(charsetIndex) = 0
      case ('0', _) => if charsetIndex >= 0 then cur.charsets(charsetIndex) = 1
      case ('D', "") => linefeed()
      case ('E', "") =>
        linefeed()
        cur.x = 0
        cur.wrapPending = false
      case ('H', "") => tabs(cur.x) = true
      case ('M', "") =>
        if cur.y == regTop then scrollDown(1) else cur.y = math.max(cur.y - 1, 0)
      case ('Z', "") => identify(None)
      case ('c', "") => reset()
      case ('7', "") => scr.saved.copyFrom(cur)
      case ('8', "#") => decaln()
      case ('8', "") => cur.copyFrom(scr.saved)
      case ('=', "") => appKeypad = true
      case ('>', "") => appKeypad = false
      case _ => ()

  private def decaln(): Unit =
    var y = 0
    while y < rows do
      scr.clearRow(y, 0)
      val b = scr.base(y)
      var x = 0
      while x < cols do
        scr.cp(b + x) = 'E'
        x += 1
      y += 1

  /** RIS(ESC c)相当。 */
  def reset(): Unit =
    if inAlt then
      scr = primary
      inAlt = false
    primary.cursor.resetAll()
    primary.saved.resetAll()
    altScreen.cursor.resetAll()
    altScreen.saved.resetAll()
    primary.clearScreen(0)
    primary.clearHistory()
    setDisplayOffset(0)
    altScreen.clearScreen(0)
    regTop = 0
    regBot = rows - 1
    resetTabs()
    titleStack.clear()
    title = None
    kbdStack.clear()
    inactiveKbdStack.clear()
    kbdMode = 0
    insertMode = false
    lineFeedNewLine = false
    appCursor = false
    originMode = false
    autoWrap = true
    cursorBlinking = defaultCursorBlinking
    showCursor = true
    mouseClick = false
    mouseDrag = false
    mouseMotion = false
    focusInOut = false
    utf8Mouse = false
    sgrMouse = false
    alternateScroll = false
    urgencyHints = false
    bracketedPaste = false
    syncDepth = 0
    images.clear()
    imageVersion += 1
    appKeypad = false
    cursorShape = defaultCursorShape
    cursorStyleDefault = true
    precedingChar = -1

  private def identify(intermediate: Option[Char]): Unit =
    intermediate match
      case None => reply("\u001b[?6c")
      case Some('>') => reply(s"\u001b[>0;${Grid.VersionNumber};1c")
      case _ => ()

  /** CSI の数値引数: トップレベルの i 番目の先頭値。無い / 0 なら default(alacritty の next_param_or)。 */
  private def arg(params: Params, i: Int, default: Int): Int =
    if i < params.count && params.value(i) != 0 then params.value(i) else default

  /**
   * CSI。intermediates(private marker 込み)は 0〜2 バイトを 1 つの Int(1 バイト目 | 2 バイト目 << 8)にして分岐する。
   * 割り当てを避けるため、パラメータは Params から直接読む(M10)。
   */
  override def csiDispatch(params: Params, intermediates: Array[Byte], ignore: Boolean, action: Char): Unit =
    if ignore || intermediates.length > 2 then ()
    else
      val ik =
        if intermediates.length == 0 then 0
        else if intermediates.length == 1 then intermediates(0) & 0xff
        else (intermediates(0) & 0xff) | ((intermediates(1) & 0xff) << 8)
      if action == 'c' then
        // DA は intermediates によらない(先頭の 1 文字で種類を決める)
        if arg(params, 0, 0) == 0 then identify(if ik == 0 then None else Some((ik & 0xff).toChar))
      else if ik == 0 then csiPlain(params, action)
      else if ik == '?' then
        action match
          case 'h' => setPrivateModes(params, on = true)
          case 'l' => setPrivateModes(params, on = false)
          case 'u' => reply(s"\u001b[?${kbdMode}u")
          case _ => ()
      else if ik == '$' then
        if action == 'p' then reportMode(arg(params, 0, 0))
      else if ik == ('?' | ('$' << 8)) then
        if action == 'p' then reportPrivateMode(arg(params, 0, 0))
      else if ik == ' ' then
        if action == 'q' then setCursorStyle(arg(params, 0, 0))
      else if action == 'u' then
        if ik == '=' then
          val mode = arg(params, 0, 0) & 0x1f
          kbdMode = arg(params, 1, 1) match
            case 3 => kbdMode & ~mode
            case 2 => kbdMode | mode
            case _ => mode
          if kbdStack.nonEmpty then kbdStack(kbdStack.size - 1) = kbdMode
        else if ik == '>' then
          if kbdStack.size >= 16 then kbdStack.remove(0)
          kbdStack += (arg(params, 0, 0) & 0x1f)
          kbdMode = kbdStack.last
        else if ik == '<' then
          val n = arg(params, 0, 1)
          kbdStack.dropRightInPlace(n)
          kbdMode = kbdStack.lastOption.getOrElse(0)

  private def setPrivateModes(params: Params, on: Boolean): Unit =
    var i = 0
    while i < params.count do
      setPrivateMode(params.value(i), on)
      i += 1

  /** intermediates の無い CSI。 */
  private def csiPlain(params: Params, action: Char): Unit =
    (action: @scala.annotation.switch) match
      case '@' => insertBlank(arg(params, 0, 1))
      // CUU/CUD/CNL/CPL は alacritty と同じく goto(現在行 ± n): DECOM 中はリージョンの先頭が二重に足される(alacritty の挙動)
      case 'A' => goto(cur.y - arg(params, 0, 1), cur.x)
      case 'B' | 'e' => goto(cur.y + arg(params, 0, 1), cur.x)
      case 'b' =>
        if precedingChar >= 0 then
          var k = arg(params, 0, 1)
          val c = precedingChar
          while k > 0 do
            input(c)
            k -= 1
      case 'C' | 'a' =>
        cur.x = math.min(cur.x + arg(params, 0, 1), cols - 1)
        cur.wrapPending = false
      case 'D' =>
        cur.x = math.max(cur.x - arg(params, 0, 1), 0)
        cur.wrapPending = false
      case 'd' => goto(arg(params, 0, 1) - 1, cur.x)
      case 'E' => goto(cur.y + arg(params, 0, 1), 0)
      case 'F' => goto(cur.y - arg(params, 0, 1), 0)
      case 'G' | '`' =>
        cur.x = math.min(arg(params, 0, 1) - 1, cols - 1)
        cur.wrapPending = false
      case 'g' =>
        arg(params, 0, 0) match
          case 0 => tabs(cur.x) = false
          case 3 => java.util.Arrays.fill(tabs, false)
          case _ => ()
      case 'H' | 'f' => goto(arg(params, 0, 1) - 1, arg(params, 1, 1) - 1)
      case 'h' =>
        var i = 0
        while i < params.count do
          setMode(params.value(i), on = true)
          i += 1
      case 'l' =>
        var i = 0
        while i < params.count do
          setMode(params.value(i), on = false)
          i += 1
      case 'I' => forwardTabs(arg(params, 0, 1))
      case 'J' => clearScreenMode(arg(params, 0, 0))
      case 'K' => clearLineMode(arg(params, 0, 0))
      case 'L' => insertBlankLines(arg(params, 0, 1))
      case 'M' => deleteLines(arg(params, 0, 1))
      case 'm' => sgr(params)
      case 'n' =>
        arg(params, 0, 0) match
          case 5 => reply("\u001b[0n")
          case 6 => reply(s"\u001b[${cur.y + 1};${cur.x + 1}R")
          case _ => ()
      case 'P' => deleteChars(arg(params, 0, 1))
      case 'r' =>
        val top = arg(params, 0, 1)
        val bottom = if params.count > 1 && params.value(1) != 0 then params.value(1) else rows
        setScrollingRegion(top, bottom)
      case 'S' => scrollUp(arg(params, 0, 1))
      case 's' => scr.saved.copyFrom(cur)
      case 'T' => scrollDown(arg(params, 0, 1))
      case 't' =>
        arg(params, 0, 1) match
          case 18 => reply(s"\u001b[8;$rows;${cols}t")
          case 22 => pushTitle()
          case 23 => popTitle()
          case _ => () // alacritty が拒否する値(1-13, 15, 19-21, 24 など)は無視
      case 'u' => cur.copyFrom(scr.saved)
      case 'X' => eraseChars(arg(params, 0, 1))
      case 'Z' => backwardTabs(arg(params, 0, 1))
      case _ => ()

  // ---- 編集

  private def insertBlank(n0: Int): Unit =
    val n = math.min(n0, cols - cur.x)
    val b = scr.base(cur.y)
    val dst = cur.x + n
    var i = cols - 1
    while i >= dst do
      shiftCell(b + i - n, b + i)
      i -= 1
    var x = cur.x
    while x < dst do
      blankCell(b + x)
      x += 1
    scr.sanitizeRow(cur.y)

  private def deleteChars(n0: Int): Unit =
    val n = math.min(n0, cols - cur.x)
    val b = scr.base(cur.y)
    var i = cur.x
    while i < cols - n do
      shiftCell(b + i + n, b + i)
      i += 1
    while i < cols do
      blankCell(b + i)
      i += 1
    scr.sanitizeRow(cur.y)

  private def eraseChars(n: Int): Unit =
    erase(cur.y, cur.x, math.min(cur.x + n, cols))

  private def insertBlankLines(n0: Int): Unit =
    if cur.y >= regTop && cur.y <= regBot then scr.scrollDown(cur.y, regBot, n0, cur.bg)

  private def deleteLines(n0: Int): Unit =
    if cur.y >= regTop && cur.y <= regBot then scr.scrollUp(cur.y, regBot, n0, cur.bg)

  private def clearLineMode(mode: Int): Unit =
    mode match
      case 0 => if !cur.wrapPending then erase(cur.y, cur.x, cols)
      case 1 => erase(cur.y, 0, cur.x + 1)
      case 2 => erase(cur.y, 0, cols)
      case _ => ()

  /** 画面で最後の「空でない」セルを含む行(無ければ -1)。空の判定は alacritty の Cell::is_empty と同じ。 */
  private def lastNonEmptyRow(): Int =
    var y = rows - 1
    var found = -1
    while y >= 0 && found < 0 do
      if scr.wrapped(scr.lineIdx(y)) then found = y // 折り返し(WRAPLINE)の付いた行末は空ではない
      else
        val b = scr.base(y)
        var x = cols - 1
        while x >= 0 && found < 0 do
          if !isEmptyCell(b + x) then found = y
          x -= 1
      y -= 1
    found

  private def isEmptyCell(i: Int): Boolean =
    val c = scr.cp(i)
    (c == 0 || c == ' ' || c == '\t') && scr.bg(i) == 0 && scr.fg(i) == 0 && scr.zwAt(i) == null && scr.imgAt(i) == 0 &&
      (scr.fl(i) & (F.Inverse | F.AllUnderlines | F.Strike | F.WideSpacer | F.LeadingSpacer)) == 0

  private def clearScreenMode(mode: Int): Unit =
    mode match
      case 0 =>
        erase(cur.y, cur.x, cols)
        var y = cur.y + 1
        while y < rows do
          scr.clearRow(y, cur.bg)
          y += 1
      case 1 =>
        var y = 0
        while y < cur.y do
          scr.clearRow(y, cur.bg)
          y += 1
        erase(cur.y, 0, math.min(cur.x + 1, cols))
      case 2 =>
        // alacritty と同じ: メイン画面では、最後の空でない行までを履歴へ送ってから画面を消す(clear_viewport)。
        // 代替画面は消すだけ
        if !inAlt then
          val positions = lastNonEmptyRow() + 1
          if positions > 0 then scr.scrollUp(0, rows - 1, positions, cur.bg)
        scr.clearScreen(cur.bg)
      case 3 =>
        scr.clearHistory()
        setDisplayOffset(0)
      case _ => ()

  private def setScrollingRegion(top: Int, bottom: Int): Unit =
    val bottomClamped = math.min(bottom, rows)
    if top < bottom && top < bottomClamped then
      regTop = top - 1
      regBot = bottomClamped - 1
      goto(0, 0)

  // ---- モード

  private def setMode(mode: Int, on: Boolean): Unit =
    mode match
      case 4 => insertMode = on
      case 20 => lineFeedNewLine = on
      case _ => ()

  private def setPrivateMode(mode: Int, on: Boolean): Unit =
    mode match
      case 1 => appCursor = on
      case 3 =>
        // DECCOLM: 桁数は変えず、リージョン解除 + 画面消去 + ホーム(alacritty の deccolm)
        regTop = 0
        regBot = rows - 1
        var y = 0
        while y < rows do
          scr.clearRow(y, cur.bg)
          y += 1
        goto(0, 0)
      case 6 =>
        originMode = on
        if on then goto(0, 0)
      case 7 => autoWrap = on
      case 12 => cursorBlinking = on
      case 25 => showCursor = on
      case 1049 => if on then enterAlt() else leaveAlt()
      case 1000 =>
        mouseClick = on
        if on then
          mouseDrag = false
          mouseMotion = false
      case 1002 =>
        mouseDrag = on
        if on then
          mouseClick = false
          mouseMotion = false
      case 1003 =>
        mouseMotion = on
        if on then
          mouseClick = false
          mouseDrag = false
      case 1004 => focusInOut = on
      case 1005 =>
        utf8Mouse = on
        if on then sgrMouse = false
      case 1006 =>
        sgrMouse = on
        if on then utf8Mouse = false
      case 1007 => alternateScroll = on
      case 1042 => urgencyHints = on
      case 2004 => bracketedPaste = on
      case 2026 => syncDepth = if on then math.min(syncDepth + 1, 64) else math.max(syncDepth - 1, 0)
      case _ => () // 未知のモードは無視(alacritty と同じ)

  private def enterAlt(): Unit =
    if !inAlt then
      altScreen.cursor.copyFrom(primary.cursor)
      primary.saved.copyFrom(primary.cursor)
      altScreen.clearScreen(altScreen.cursor.bg)
      scr = altScreen
      inAlt = true
      swapKeyboardStacks()

  private def leaveAlt(): Unit =
    if inAlt then
      scr = primary
      inAlt = false
      primary.cursor.copyFrom(primary.saved)
      swapKeyboardStacks()

  /** alacritty の swap_alt: 画面を切り替えたら、その画面の kitty keyboard のスタックに入れ替えてモードを取り直す。 */
  private def swapKeyboardStacks(): Unit =
    val t = kbdStack
    kbdStack = inactiveKbdStack
    inactiveKbdStack = t
    kbdMode = kbdStack.lastOption.getOrElse(0)

  private def modeState(on: Boolean): Int = if on then 1 else 2

  private def reportMode(mode: Int): Unit =
    val state = mode match
      case 4 => modeState(insertMode)
      case 20 => modeState(lineFeedNewLine)
      case _ => 0
    reply(s"\u001b[$mode;$state$$y")

  private def reportPrivateMode(mode: Int): Unit =
    val state = mode match
      case 1 => modeState(appCursor)
      case 6 => modeState(originMode)
      case 7 => modeState(autoWrap)
      case 12 => modeState(cursorBlinking)
      case 25 => modeState(showCursor)
      case 1049 => modeState(inAlt)
      case 1000 => modeState(mouseClick)
      case 1002 => modeState(mouseDrag)
      case 1003 => modeState(mouseMotion)
      case 1004 => modeState(focusInOut)
      case 1005 => modeState(utf8Mouse)
      case 1006 => modeState(sgrMouse)
      case 1007 => modeState(alternateScroll)
      case 1042 => modeState(urgencyHints)
      case 2004 => modeState(bracketedPaste)
      case 2026 => 2 // alacritty と同じく常に Reset を返す(同期更新はパーサ側で扱う)
      case _ => 0
    reply(s"\u001b[?$mode;$state$$y")

  private def setCursorStyle(id: Int): Unit =
    id match
      case 0 =>
        cursorStyleDefault = true
        cursorShape = defaultCursorShape
        cursorBlinking = defaultCursorBlinking
      case 1 | 2 | 3 | 4 | 5 | 6 =>
        cursorStyleDefault = false
        cursorShape = if id <= 2 then 0 else if id <= 4 then 1 else 2
        cursorBlinking = id % 2 == 1
      case _ => ()

  private def pushTitle(): Unit =
    if titleStack.size >= 4096 then titleStack.remove(0)
    titleStack += title

  private def popTitle(): Unit =
    if titleStack.nonEmpty then title = titleStack.remove(titleStack.size - 1)

  // ---- SGR

  /** SGR。Params から直接読む(割り当てなし)。`;` 区切りと `:` 区切りの色の読み方は alacritty と同じ。 */
  private def sgr(p: Params): Unit =
    val n = p.count
    var i = 0
    while i < n do
      val idx = i
      val v0 = p.value(idx)
      i += 1
      if p.subCount(idx) == 1 then
        v0 match
          case 0 => cur.resetAttrs()
          case 1 => cur.flags |= F.Bold
          case 2 => cur.flags |= F.Dim
          case 3 => cur.flags |= F.Italic
          case 4 => setUnderline(F.Underline)
          case 5 | 6 => cur.flags |= F.Blink
          case 7 => cur.flags |= F.Inverse
          case 8 => cur.flags |= F.Hidden
          case 9 => cur.flags |= F.Strike
          case 21 => cur.flags &= ~F.Bold // alacritty: 21 は CancelBold(二重下線ではない)
          case 22 => cur.flags &= ~(F.Bold | F.Dim)
          case 23 => cur.flags &= ~F.Italic
          case 24 => cur.flags &= ~F.AllUnderlines
          case 25 => cur.flags &= ~F.Blink
          case 27 => cur.flags &= ~F.Inverse
          case 28 => cur.flags &= ~F.Hidden
          case 29 => cur.flags &= ~F.Strike
          case 39 => cur.fg = Color.Default
          case 49 => cur.bg = Color.Default
          case 59 => cur.ul = Color.Default
          case 38 | 48 | 58 =>
            // `;` 区切り: 後続のパラメータ(各グループの先頭値)から色を読む。失敗しても読んだ分は消費する
            var pos = i
            var color = 0
            var ok = false
            def byteAt(): Int =
              if pos < n then
                val v = p.value(pos)
                pos += 1
                if v <= 255 then v else -1
              else -1
            val kind =
              if pos < n then
                val k = p.value(pos)
                pos += 1
                k
              else -1
            if kind == 2 then
              val r = byteAt()
              if r >= 0 then
                val g = byteAt()
                if g >= 0 then
                  val b = byteAt()
                  if b >= 0 then
                    color = Color.rgb(r, g, b)
                    ok = true
            else if kind == 5 then
              val c = byteAt()
              if c >= 0 then
                color = Color.indexed(c)
                ok = true
            i = pos
            if ok then applyColor(v0, color)
          case v =>
            if v >= 30 && v <= 37 then cur.fg = Color.indexed(v - 30)
            else if v >= 40 && v <= 47 then cur.bg = Color.indexed(v - 40)
            else if v >= 90 && v <= 97 then cur.fg = Color.indexed(v - 90 + 8)
            else if v >= 100 && v <= 107 then cur.bg = Color.indexed(v - 100 + 8)
      else
        v0 match
          case 4 =>
            p.sub(idx, 1) match
              case 0 => cur.flags &= ~F.AllUnderlines
              case 2 => setUnderline(F.DoubleUnderline)
              case 3 => setUnderline(F.Undercurl)
              case 4 => setUnderline(F.DottedUnderline)
              case 5 => setUnderline(F.DashedUnderline)
              case _ => setUnderline(F.Underline)
          case 38 | 48 | 58 =>
            val c = colonColor(p, idx)
            if c != -1 then applyColor(v0, c)
          case _ => ()

  private def setUnderline(flag: Int): Unit =
    cur.flags = (cur.flags & ~F.AllUnderlines) | flag

  private def applyColor(code: Int, c: Int): Unit =
    code match
      case 38 => cur.fg = c
      case 48 => cur.bg = c
      case _ => cur.ul = c

  /**
   * `38:5:n` / `38:2:r:g:b` / `38:2::r:g:b`(色空間 id 付き)。idx はトップレベルのパラメータの番号(先頭が 38 など)。
   * 読めなければ -1(色の値は常に 0 以上)。
   */
  private def colonColor(p: Params, idx: Int): Int =
    val restLen = p.subCount(idx) - 1 // 先頭の 38 を除いた数
    if restLen <= 0 then -1
    else
      val rgbStart = if restLen > 4 then 2 else 1
      // seq(0) = rest(0)(色の種類)、seq(m) = rest(rgbStart + m - 1)
      val seqLen = 1 + math.max(restLen - rgbStart, 0)
      def seq(m: Int): Int = if m == 0 then p.sub(idx, 1) else p.sub(idx, 1 + rgbStart + m - 1)
      def byte(m: Int): Int = if m < seqLen && seq(m) <= 255 then seq(m) else -1
      seq(0) match
        case 2 =>
          val r = byte(1)
          val g = byte(2)
          val b = byte(3)
          if r >= 0 && g >= 0 && b >= 0 then Color.rgb(r, g, b) else -1
        case 5 =>
          val c = byte(1)
          if c >= 0 then Color.indexed(c) else -1
        case _ => -1

  // ---- OSC

  private def str(b: Array[Byte]): String = new String(b, StandardCharsets.UTF_8)

  override def oscDispatch(params: Array[Array[Byte]], bellTerminated: Boolean): Unit =
    if params.isEmpty || params(0).isEmpty then ()
    else
      val terminator = if bellTerminated then "\u0007" else "\u001b\\"
      val code = str(params(0))
      code match
        case "0" | "2" =>
          if params.length >= 2 then title = Some(params.drop(1).map(str).mkString(";").trim)
        case "4" =>
          if params.length > 1 && params.length % 2 == 1 then
            var k = 1
            while k + 1 < params.length do
              Grid.parseNumber(str(params(k))).foreach { index =>
                val spec = str(params(k + 1))
                Grid.xparseColor(spec) match
                  case Some(rgb) => paletteOverride(index) = rgb
                  case None => if spec == "?" then colorReply(s"4;$index", paletteColor(index), terminator)
              }
              k += 2
        case "7" =>
          if params.length >= 2 then
            val url = str(params(1))
            if url.isEmpty then cwd = None
            else if url.startsWith("file:") then cwd = Some(url)
        case "8" =>
          if params.length > 2 then
            val uri = params.drop(2).map(str).mkString(";")
            if uri.isEmpty then cur.link = 0
            else
              val id = str(params(1)).split(':').collectFirst { case kv if kv.startsWith("id=") => kv.drop(3) }
              cur.link = registerLink(id, uri)
        case "10" | "11" | "12" =>
          if params.length >= 2 then
            var dyn = code.toInt
            var k = 1
            var stop = false
            while k < params.length && !stop do
              val which = dyn - 10
              if which > 2 then stop = true
              else
                val spec = str(params(k))
                Grid.xparseColor(spec) match
                  case Some(rgb) => dynOverride(which) = rgb
                  case None => if spec == "?" then colorReply(dyn.toString, dynamicColor(which), terminator)
                dyn += 1
                k += 1
        case "50" =>
          if params.length >= 2 then
            val a = str(params(1))
            if a.startsWith("CursorShape=") && a.length >= 13 then
              a.charAt(12) match
                case '0' => setShape(0)
                case '1' => setShape(2) // OSC 50 の 1 は Beam
                case '2' => setShape(1) // 2 は Underline
                case _ => ()
        case "52" =>
          if params.length >= 3 then
            val clip = if params(1).isEmpty then 'c' else params(1)(0).toChar
            val data = str(params(2))
            if data == "?" then
              clipboardLoadRequests += 1
              lastClipboardLoad = Some(clip)
            else clipboardStore = Some((clip, data))
        case "104" =>
          if params.length == 1 || params(1).isEmpty then java.util.Arrays.fill(paletteOverride, -1)
          else params.drop(1).foreach(p => Grid.parseNumber(str(p)).foreach(i => paletteOverride(i) = -1))
        case "110" => dynOverride(0) = -1
        case "111" => dynOverride(1) = -1
        case "112" => dynOverride(2) = -1
        case _ => () // OSC 1(アイコン名)など alacritty が拒否/未対応のものは無視

  private def setShape(s: Int): Unit =
    cursorShape = s
    cursorStyleDefault = false

  private def registerLink(id: Option[String], uri: String): Int =
    val key = (id, uri)
    val existing = links.indexOf(key)
    if existing >= 0 then existing + 1
    else
      links += key
      links.size

  private def colorReply(prefix: String, rgb: Int, terminator: String): Unit =
    val r = (rgb >> 16) & 0xff
    val g = (rgb >> 8) & 0xff
    val b = rgb & 0xff
    reply(f"\u001b]$prefix;rgb:$r%02x$r%02x/$g%02x$g%02x/$b%02x$b%02x$terminator")

  // ---- DCS: 記録 + sixel(DCS q)

  var dcsHookCount = 0
  var dcsUnhookCount = 0
  var lastDcs: Option[(String, Char)] = None

  private var sixel: SixelDecoder = null

  override def hook(params: Params, intermediates: Array[Byte], ignore: Boolean, action: Char): Unit =
    dcsHookCount += 1
    lastDcs = Some((new String(intermediates, StandardCharsets.ISO_8859_1), action))
    sixel = null
    if action == 'q' && intermediates.isEmpty && !ignore then
      // P2: 1 と 2 は背景を塗らない(透過)。0 や省略は、描かれなかった画素を端末の背景色で塗る
      val p2 = if params.count > 1 then params.value(1) else 0
      sixel = new SixelDecoder(sixelMaxWidth, sixelMaxHeight, dynamicColor(1), transparentBg = p2 == 1 || p2 == 2)

  override def put(b: Int): Unit =
    if sixel != null then sixel.put(b)

  override def unhook(): Unit =
    dcsUnhookCount += 1
    if sixel != null then
      val d = sixel
      sixel = null
      d.finish() match
        case Right(img) => placeImage(img)
        case Left(e) => lastSixelError = Some(e)

  // ---- sixel 画像(M8): セルごとのタイル参照(Screen.img)で持つので、スクロール・消去・上書きはセルと同じに動く

  /** 画像 1 枚あたりの最大の大きさ(ピクセル)。超えた画像は捨てる。 */
  var sixelMaxWidth = Grid.SixelMaxWidth
  var sixelMaxHeight = Grid.SixelMaxHeight

  /** 1 セルのピクセル寸法(画像をセルへ割り当てる基準)。描画側が設定する。 */
  var cellPxW = 10
  var cellPxH = 20

  /** 直近の sixel のエラー(なければ None)。 */
  var lastSixelError: Option[String] = None
  var imagesPlaced = 0

  private val images = scala.collection.mutable.HashMap.empty[Int, PlacedImage]
  private var nextImageId = 1

  /** 画像の追加・破棄のたびに増える(描画側のテクスチャ管理用)。 */
  var imageVersion = 0L

  def imageCount: Int = images.size
  def image(id: Int): Option[PlacedImage] = images.get(id)
  def imageIds: Iterable[Int] = images.keys

  /** セル(表示座標)のタイル参照。0 = 画像なし。 */
  def viewImageAt(x: Int, yView: Int): Int = imageAt(x, yView - displayOffset)

  def imageAt(x: Int, y: Int): Int =
    if x < 0 || x >= cols || !scr.validRow(y) then 0 else scr.imgAt(scr.idx(x, y))

  private def usedImageIds(): java.util.BitSet =
    val used = new java.util.BitSet(Grid.MaxImages + 1)
    // 有効な行(履歴 + 画面)だけを見る。ED 3 などで捨てた履歴の行に残ったタイルは参照に数えない
    for s <- Seq(primary, altScreen) do
      var y = -s.histLen
      while y < s.rows do
        var i = s.base(y)
        val end = i + s.cols
        while i < end do
          val t = s.imgAt(i)
          if t != 0 then used.set(Grid.tileId(t))
          i += 1
        y += 1
    used

  /** 参照されなくなった画像を捨てる。 */
  private def collectImages(): Unit =
    val used = usedImageIds()
    val dead = images.keys.filter(k => !used.get(k)).toVector
    dead.foreach(images.remove)
    if dead.nonEmpty then imageVersion += 1

  private def allocImageId(): Int =
    if images.size >= Grid.ImageGcThreshold then collectImages()
    if images.size >= Grid.MaxImages then 0
    else
      while images.contains(nextImageId) do nextImageId = nextImageId % Grid.MaxImages + 1
      val id = nextImageId
      nextImageId = nextImageId % Grid.MaxImages + 1
      id

  /** カーソル位置から画像を置く。置いた後、カーソルは画像の下の行の左端へ。 */
  private def placeImage(img: SixelImage): Unit =
    val tw = (img.width + cellPxW - 1) / cellPxW
    val th = (img.height + cellPxH - 1) / cellPxH
    if tw > Grid.MaxTiles || th > Grid.MaxTiles then lastSixelError = Some(s"image needs ${tw}x$th cells (limit ${Grid.MaxTiles})")
    else
      val id = allocImageId()
      if id == 0 then lastSixelError = Some("too many images")
      else
        lastSixelError = None
        images(id) = PlacedImage(img, cellPxW, cellPxH)
        imageVersion += 1
        imagesPlaced += 1
        val x0 = cur.x
        var ty = 0
        while ty < th do
          val x1 = math.min(cols, x0 + tw)
          erase(cur.y, x0, x1)
          var tx = 0
          while x0 + tx < x1 do
            scr.setImg(scr.idx(x0 + tx, cur.y), Grid.tile(id, tx, ty))
            tx += 1
          // 画像の最終行の右端のセルより右は、折り返しの印を付けない
          linefeed()
          ty += 1
        cur.x = 0
        cur.wrapPending = false

/** 置いた画像(元の画像と、置いた時のセル寸法)。 */
final case class PlacedImage(image: SixelImage, cellW: Int, cellH: Int)

object Grid:
  /** 1 セルに付ける幅 0 の文字の上限(UTF-16 の長さ)。 */
  final val MaxZeroWidth = 32
  /** sixel の最大サイズ(ピクセル)の既定。 */
  final val SixelMaxWidth = 4096
  final val SixelMaxHeight = 4096

  /** 画像 id は 1..MaxImages(11 ビット)。タイルは 列・行とも 0..1023。 */
  final val MaxImages = 2047
  final val MaxTiles = 1024
  final val ImageGcThreshold = 64

  def tile(id: Int, tx: Int, ty: Int): Int = (id << 20) | (tx << 10) | ty
  def tileId(v: Int): Int = v >>> 20
  def tileX(v: Int): Int = (v >> 10) & 0x3ff
  def tileY(v: Int): Int = v & 0x3ff

  /** スクロールバックの既定上限(行)。 */
  final val DefaultScrollback = 10000

  /** Secondary DA の version(alacritty 0.17.0 → 1700 相当)。 */
  final val VersionNumber = 1700

  /** DEC 特殊文字(罫線)への変換(alacritty の StandardCharset::SpecialCharacterAndLineDrawing)。 */
  def decGraphics(cp: Int): Int =
    cp match
      case 0x5f => ' '
      case 0x60 => 0x25c6
      case 0x61 => 0x2592
      case 0x62 => 0x2409
      case 0x63 => 0x240c
      case 0x64 => 0x240d
      case 0x65 => 0x240a
      case 0x66 => 0xb0
      case 0x67 => 0xb1
      case 0x68 => 0x2424
      case 0x69 => 0x240b
      case 0x6a => 0x2518
      case 0x6b => 0x2510
      case 0x6c => 0x250c
      case 0x6d => 0x2514
      case 0x6e => 0x253c
      case 0x6f => 0x23ba
      case 0x70 => 0x23bb
      case 0x71 => 0x2500
      case 0x72 => 0x23bc
      case 0x73 => 0x23bd
      case 0x74 => 0x251c
      case 0x75 => 0x2524
      case 0x76 => 0x2534
      case 0x77 => 0x252c
      case 0x78 => 0x2502
      case 0x79 => 0x2264
      case 0x7a => 0x2265
      case 0x7b => 0x3c0
      case 0x7c => 0x2260
      case 0x7d => 0xa3
      case 0x7e => 0xb7
      case _ => cp

  private val ansi16: Array[Int] = Array(
    0x181818, 0xac4242, 0x90a959, 0xf4bf75, 0x6a9fb5, 0xaa759f, 0x75b5aa, 0xd8d8d8,
    0x6b6b6b, 0xc55555, 0xaac474, 0xfeca88, 0x82b8c8, 0xc28cb8, 0x93d3c3, 0xf8f8f8,
  )
  private val cube = Array(0, 95, 135, 175, 215, 255)

  /** alacritty の既定パレット(0-15)+ xterm の 6x6x6 キューブ + グレースケール。 */
  def defaultPalette(i: Int): Int =
    if i < 16 then ansi16(i)
    else if i < 232 then
      val n = i - 16
      (cube(n / 36) << 16) | (cube((n / 6) % 6) << 8) | cube(n % 6)
    else
      val v = 8 + (i - 232) * 10
      (v << 16) | (v << 8) | v

  /** 動的カラーの既定: 0 = 前景、1 = 背景、2 = カーソル。 */
  def defaultDynamic(which: Int): Int =
    which match
      case 1 => 0x181818
      case _ => 0xd8d8d8

  /** 0-255 の十進数。それ以外は None(alacritty の parse_number)。 */
  def parseNumber(s: String): Option[Int] =
    if s.isEmpty || s.length > 3 || !s.forall(c => c >= '0' && c <= '9') then None
    else Some(s.toInt).filter(_ <= 255)

  private def hexValue(s: String): Option[Int] =
    if s.isEmpty || !s.forall(c => Character.digit(c, 16) >= 0) then None
    else Some(Integer.parseInt(s, 16))

  /** `#rgb` / `#rrggbb` / `rgb:r/g/b`(各 1-4 桁)。alacritty の xparse_color。 */
  def xparseColor(s: String): Option[Int] =
    if s.startsWith("#") then
      val body = s.drop(1)
      val n = body.length / 3
      def part(slice: String): Option[Int] =
        hexValue(slice).map(v => ((v << 4) >> (4 * math.max(slice.length - 1, 0))) & 0xff)
      for r <- part(body.substring(0, n)); g <- part(body.substring(n, 2 * n)); b <- part(body.substring(2 * n))
      yield (r << 16) | (g << 8) | b
    else if s.startsWith("rgb:") then
      val parts = s.drop(4).split("/", -1)
      def scale(p: String): Option[Int] =
        if p.length > 4 then None
        else hexValue(p).map(v => 255 * v / ((1 << (4 * p.length)) - 1))
      if parts.length != 3 then None
      else for r <- scale(parts(0)); g <- scale(parts(1)); b <- scale(parts(2)) yield (r << 16) | (g << 8) | b
    else None
