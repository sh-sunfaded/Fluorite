package fluorite.app

import fluorite.c.ImeC
import fluorite.core.*

import java.nio.charset.StandardCharsets.UTF_8

/**
 * Wayland の text_input_v3(c/fluorite_wayland.cpp の shim)と core.Ime をつなぐ(M20)。
 * Ime が送る要求は ImeC へ、shim に溜まったイベントは pump で Ime へ渡す。X11 / XWayland では使わない(GLFW の XIM のまま)。
 */
object ImeBridge:
  val backend: ImeBackend = new ImeBackend:
    def enable(): Unit = ImeC.enable()
    def disable(): Unit = ImeC.disable()
    def setSurroundingText(text: String, cursor: Int, anchor: Int): Unit = ImeC.setSurrounding(text, cursor, anchor)
    def setChangeCause(cause: Int): Unit = ImeC.setChangeCause(cause)
    def setContentType(hint: Int, purpose: Int): Unit = ImeC.setContentType(hint, purpose)
    def setCursorRectangle(x: Int, y: Int, w: Int, h: Int): Unit = ImeC.setCursorRect(x, y, w, h)
    def commit(): Int = ImeC.commit()

  /** shim に溜まったイベントを Ime へ渡す(glfwPollEvents の後に呼ぶ)。 */
  def pump(ime: Ime, beforeEnter: () => Unit): Unit =
    var e = ImeC.next()
    while e != null do
      e.kind match
        case 1 =>
          // enter で最初に送る状態を、今の端末の状態にしておく
          beforeEnter()
          ime.enter()
        case 2 => ime.leave()
        case 3 => ime.preeditString(e.text, e.a, e.b)
        case 4 => ime.commitString(e.text)
        case 5 => ime.deleteSurroundingText(e.a, e.b)
        case 6 => ime.done(e.a)
        case _ => ()
      e = ImeC.next()

  /** text_input_v3 の set_surrounding_text の上限(バイト)。 */
  private val MaxSurrounding = 4000

  /** カーソル行のテキストと、カーソルの UTF-8 バイト位置。末尾の空白は落とす(カーソルより前は残す)。 */
  def surrounding(grid: Grid): (String, Int) =
    val y = grid.cursorY
    val sb = new java.lang.StringBuilder
    var cursorChars = 0
    var x = 0
    while x < grid.cols do
      if x == grid.cursorX then cursorChars = sb.length
      val f = grid.flagsAt(x, y)
      if (f & (CellFlags.WideSpacer | CellFlags.LeadingSpacer)) == 0 then
        val cp = grid.cpAt(x, y)
        sb.appendCodePoint(if cp == 0 then 0x20 else cp)
      x += 1
    if grid.cursorX >= grid.cols then cursorChars = sb.length
    var end = sb.length
    while end > cursorChars && sb.charAt(end - 1) == ' ' do end -= 1
    val text = sb.substring(0, end)
    val before = text.substring(0, math.min(cursorChars, text.length))
    var cursorBytes = before.getBytes(UTF_8).length
    // 上限を超える時は、カーソルより後ろを捨てる(それでも超えるなら先頭側を捨てる)
    var out = text
    if out.getBytes(UTF_8).length > MaxSurrounding then
      out = before
      if cursorBytes > MaxSurrounding then
        val bytes = before.getBytes(UTF_8)
        var start = bytes.length - MaxSurrounding
        while start < bytes.length && (bytes(start) & 0xc0) == 0x80 do start += 1
        out = new String(bytes, start, bytes.length - start, UTF_8)
        cursorBytes = bytes.length - start
    (out, cursorBytes)

  /** IME へ報告するカーソルの矩形(サーフェスのローカル座標 = 論理ピクセル)。preedit 中は preedit のカーソルの位置。 */
  def cursorRect(input: InputHandler): Array[Int] =
    val g = input.geometry
    val o = input.overlay
    val col = o.preeditCol + (if input.ime.hasPreedit then input.ime.cursorCells else 0)
    val px = g.padX + col * g.cellW
    val py = g.padY + o.preeditRow * g.cellH
    val s = if g.scale > 0 then g.scale else 1.0
    Array((px / s).round.toInt, (py / s).round.toInt, math.max((g.cellW / s).round.toInt, 1), math.max((g.cellH / s).round.toInt, 1))

  /** 端末の状態(周辺テキスト・カーソルの矩形)を Ime へ渡す。有効な間は変わった分が IME へ送られる。 */
  def sync(input: InputHandler, grid: Grid): Unit =
    val (text, cursor) = surrounding(grid)
    input.ime.update(text, cursor, cursorRect(input))
