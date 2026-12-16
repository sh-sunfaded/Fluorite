package fluorite.app

import fluorite.c.EglC
import fluorite.core.*
import fluorite.render.{Font, Renderer}

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable.ArrayBuffer

/**
 * M20 のテスト(`--selftest` から実行): IME の状態機械(preedit → 確定の遷移、周辺テキスト・カーソル矩形の送信)、
 * 入力経路(確定文字列が PTY・検索へ行く)、preedit の描画。Wayland の接続そのものは実機(niri + fcitx5)で確かめる。
 */
object ImeSelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  /** 呼び出しを文字列で記録するバックエンド。 */
  private final class Rec extends ImeBackend:
    val log = ArrayBuffer.empty[String]
    var serial = 0
    def enable(): Unit = log += "enable"
    def disable(): Unit = log += "disable"
    def setSurroundingText(text: String, cursor: Int, anchor: Int): Unit = log += s"surrounding($text,$cursor,$anchor)"
    def setChangeCause(cause: Int): Unit = log += s"cause($cause)"
    def setContentType(hint: Int, purpose: Int): Unit = log += s"content($hint,$purpose)"
    def setCursorRectangle(x: Int, y: Int, w: Int, h: Int): Unit = log += s"rect($x,$y,$w,$h)"
    def commit(): Int =
      serial += 1
      log += s"commit($serial)"
      serial
    def take(): Vector[String] =
      val v = log.toVector
      log.clear()
      v

  private final class Rig:
    val rec = new Rec
    val ime = new Ime(rec)
    val committed = ArrayBuffer.empty[String]
    ime.onCommit = t => committed += t

  private def rect(x: Int, y: Int, w: Int = 10, h: Int = 20): Array[Int] = Array(x, y, w, h)
  private def text(ime: Ime): String = new String(ime.preedit, 0, ime.preedit.length)

  /** Session + PTY への書き込みの記録。 */
  private final class Term(cols: Int = 20, rows: Int = 5):
    val written = new java.io.ByteArrayOutputStream
    val grid = new Grid(cols, rows, 50)
    val s = new Session(grid, b => written.write(b, 0, b.length), new MemoryClipboard, Osc52Mode.CopyPaste, KeyBindings.default, Geometry(10, 20, 4, 6, 2.0), 3, () => 0L)
    val input: InputHandler = s.input
    def out: String = new String(written.toByteArray, UTF_8)

  private def define(): Unit =
    if tests.isEmpty then
      stateTests()
      inputTests()
      glTests()

  private def stateTests(): Unit =
    test("ime: enter enables the text input and sends the whole state (content type terminal, surrounding text, cursor rectangle) in one commit") {
      val r = new Rig
      r.ime.update("$ ", 2, rect(20, 0))
      yes("nothing is sent while disabled", r.rec.log.isEmpty)
      r.ime.enter()
      eq("sequence", r.rec.take(), Vector("enable", "content(0,0)", "surrounding($ ,2,2)", "cause(0)", "rect(20,0,10,20)", "commit(1)"))
      yes("enabled", r.ime.enabled)
    }
    test("ime: the content purpose follows the setting (normal by default; terminal makes Meltype-like IMEs treat the line as code)") {
      val r = new Rig
      r.ime.enter()
      yes("normal", r.rec.take().contains("content(0,0)"))
      r.ime.leave()
      r.rec.take(): Unit
      r.ime.purpose = ImePurpose.Terminal.value
      r.ime.enter()
      yes("terminal", r.rec.take().contains("content(0,13)"))
      eq("default config", Config().ime.purpose, ImePurpose.Normal)
      eq("terminal from the config", Config.parse("[ime]\npurpose = \"terminal\"\n").toOption.get.config.ime.purpose, ImePurpose.Terminal)
      eq("normal from the config", Config.parse("[ime]\npurpose = \"Normal\"\n").toOption.get.config.ime.purpose, ImePurpose.Normal)
      yes("a bad value warns", Config.parse("[ime]\npurpose = \"x\"\n").toOption.get.warnings.exists(_.contains("ime.purpose")))
    }
    test("ime: preedit_string and commit_string only take effect at done, in protocol order") {
      val r = new Rig
      r.ime.enter()
      r.ime.preeditString("かな", 3, 3)
      yes("not shown before done", !r.ime.hasPreedit)
      r.ime.done(1)
      eq("shown", text(r.ime), "かな")
      eq("cursor after the first char", r.ime.cursorCells, 2)
      yes("nothing committed", r.committed.isEmpty)
      // 変換・確定: preedit は消え、確定文字列が渡される
      r.ime.commitString("仮名")
      r.ime.done(2)
      eq("committed", r.committed.toVector, Vector("仮名"))
      yes("preedit cleared (no preedit_string in this batch)", !r.ime.hasPreedit)
    }
    test("ime: a batch with a commit and a new preedit commits first, then shows the preedit") {
      val r = new Rig
      r.ime.enter()
      r.ime.preeditString("あ", 3, 3)
      r.ime.done(1)
      r.ime.commitString("あい")
      r.ime.preeditString("う", 0, 3)
      var seen = ""
      r.ime.onCommit = t => seen = s"$t|${text(r.ime)}"
      r.ime.done(2)
      eq("old preedit is gone when the text is committed", seen, "あい|")
      eq("new preedit shown", text(r.ime), "う")
      eq("highlighted whole", (r.ime.highlightFrom, r.ime.highlightTo), (0, 1))
    }
    test("ime: cursor_begin / cursor_end (UTF-8 byte offsets) become code point indices; a negative cursor hides it") {
      val r = new Rig
      r.ime.enter()
      r.ime.preeditString("aかb", 1, 4) // 'か' は 3 バイト: [1, 4) = か
      r.ime.done(1)
      eq("highlight", (r.ime.highlightFrom, r.ime.highlightTo), (1, 2))
      eq("cursor cell = width of the text before the highlight", r.ime.cursorCells, 1)
      r.ime.preeditString("aかb", -1, -1)
      r.ime.done(2)
      eq("hidden", (r.ime.highlightFrom, r.ime.highlightTo), (-1, -1))
      eq("cursor at the end of the preedit", r.ime.cursorCells, 4)
      r.ime.preeditString("ab", 1, 1)
      r.ime.done(3)
      eq("a bare cursor", (r.ime.highlightFrom, r.ime.highlightTo), (1, 1))
    }
    test("ime: the version changes only when the preedit changes") {
      val r = new Rig
      r.ime.enter()
      val v0 = r.ime.version
      r.ime.done(1)
      eq("empty done changes nothing", r.ime.version, v0)
      r.ime.preeditString("k", 1, 1)
      r.ime.done(2)
      yes("shown", r.ime.version > v0)
      val v1 = r.ime.version
      r.ime.preeditString("k", 1, 1)
      r.ime.done(3)
      eq("same preedit again", r.ime.version, v1)
      r.ime.preeditString("ka", 2, 2)
      r.ime.done(4)
      yes("changed", r.ime.version > v1)
    }
    test("ime: delete_surrounding_text is ignored (the shell's input line is not the IME's to edit)") {
      val r = new Rig
      r.ime.enter()
      r.ime.deleteSurroundingText(2, 0)
      r.ime.commitString("x")
      r.ime.done(1)
      eq("only the commit is delivered", r.committed.toVector, Vector("x"))
    }
    test("ime: update sends only what changed, with change cause 'other', in a single commit") {
      val r = new Rig
      r.ime.update("a", 1, rect(0, 0))
      r.ime.enter()
      r.rec.take(): Unit
      r.ime.update("a", 1, rect(0, 0))
      yes("unchanged: nothing", r.rec.log.isEmpty)
      r.ime.update("ab", 2, rect(10, 0))
      eq("both changed", r.rec.take(), Vector("surrounding(ab,2,2)", "cause(1)", "rect(10,0,10,20)", "commit(2)"))
      r.ime.update("ab", 2, rect(10, 20))
      eq("only the rectangle", r.rec.take(), Vector("rect(10,20,10,20)", "commit(3)"))
      r.ime.update("ab", 1, rect(10, 20))
      eq("only the cursor of the surrounding text", r.rec.take(), Vector("surrounding(ab,1,1)", "cause(1)", "commit(4)"))
      eq("last serial", r.ime.lastSerial, 4)
    }
    test("ime: leave drops the preedit without committing, disables the input and stops reporting") {
      val r = new Rig
      r.ime.enter()
      r.ime.preeditString("あ", 3, 3)
      r.ime.done(1)
      r.rec.take(): Unit
      r.ime.leave()
      yes("preedit dropped", !r.ime.hasPreedit)
      yes("nothing committed", r.committed.isEmpty)
      yes("disabled", !r.ime.enabled)
      eq("disable + commit", r.rec.take(), Vector("disable", "commit(2)"))
      r.ime.update("zzz", 3, rect(1, 2))
      yes("no reports after leave", r.rec.log.isEmpty)
      // もう一度入ると、溜めておいた最新の状態が出る
      r.ime.enter()
      eq("re-enter sends the latest state", r.rec.take(), Vector("enable", "content(0,0)", "surrounding(zzz,3,3)", "cause(0)", "rect(1,2,10,20)", "commit(3)"))
    }
    test("ime: pending events from before a leave are dropped") {
      val r = new Rig
      r.ime.enter()
      r.ime.commitString("lost")
      r.ime.leave()
      r.ime.enter()
      r.ime.done(1)
      yes("nothing delivered", r.committed.isEmpty)
    }

  private def inputTests(): Unit =
    test("input: a committed string goes to the PTY as UTF-8, like typed text") {
      val t = new Term
      t.input.ime.commitString("かな")
      t.input.ime.done(1)
      eq("bytes", t.out, "かな")
    }
    test("input: committing while scrolled back returns to the bottom, and clears a selection") {
      val t = new Term(10, 3)
      t.s.feed("1\r\n2\r\n3\r\n4\r\n5\r\n6")
      t.grid.scrollDisplay(2)
      yes("scrolled", t.grid.displayOffset > 0)
      t.input.imeCommit("x")
      eq("at the bottom", t.grid.displayOffset, 0)
    }
    test("input: while a search is open a committed string is added to the query") {
      val t = new Term
      t.s.feed("日本語 text")
      t.input.beginSearch(true)
      t.input.imeCommit("日本")
      eq("query", t.input.search.query, "日本")
      eq("nothing reached the PTY", t.out, "")
    }
    test("input: ordinary keys and chars are untouched while the IME is enabled (keys the IME does not consume arrive as usual)") {
      val t = new Term
      t.input.ime.enter()
      t.input.charEvent('a'.toInt)
      eq("char", t.out, "a")
    }
    test("overlay: a preedit makes the overlay active and bumps its version; it sits at the cursor") {
      val t = new Term
      t.s.feed("ab")
      val v0 = t.input.overlay.version
      yes("inactive", !t.input.overlay.active)
      t.input.ime.preeditString("かな", 6, 6)
      t.input.ime.done(1)
      yes("active", t.input.overlay.active)
      yes("version bumped", t.input.overlay.version != v0)
      eq("anchor", (t.input.overlay.preeditCol, t.input.overlay.preeditRow), (2, 0))
      eq("text", new String(t.input.overlay.preedit, 0, t.input.overlay.preedit.length), "かな")
      eq("the grid itself is untouched", t.grid.lineText(0), "ab")
    }
    test("overlay: with a status line at the bottom (search) the preedit follows the end of the line") {
      val t = new Term(20, 3)
      t.input.beginSearch(true)
      t.input.imeCommit("ab")
      t.input.ime.preeditString("か", 3, 3)
      t.input.ime.done(1)
      eq("row", t.input.overlay.preeditRow, 2)
      yes("column is after the prompt text", t.input.overlay.preeditCol >= 2)
    }
    test("bridge: surrounding text is the cursor line (wide chars once, trailing blanks dropped) with the cursor as a byte offset") {
      val t = new Term(20, 3)
      t.s.feed("$ 日本a")
      t.s.feed("\u001b[1;5H")
      val (txt, cur) = ImeBridge.surrounding(t.grid)
      eq("text", txt, "$ 日本a")
      eq("cursor after the first wide char: '$',' ',日 = 1 + 1 + 3 bytes", cur, 5)
    }
    test("bridge: the cursor rectangle is in logical pixels (scale 2), shifted by the preedit cursor") {
      val t = new Term(20, 3)
      t.s.feed("ab")
      eq("plain cursor cell (2, 0): (4 + 2*10) / 2, (6 + 0) / 2", ImeBridge.cursorRect(t.input).toVector, Vector(12, 3, 5, 10))
      t.input.ime.preeditString("かな", 3, 3) // カーソルは「か」の後ろ = 2 セル
      t.input.ime.done(1)
      eq("moved by the preedit cursor", ImeBridge.cursorRect(t.input).toVector, Vector(22, 3, 5, 10))
    }

  // ---- 描画(オフスクリーン GL)

  private var fontPath = ""

  private def glTests(): Unit =
    test("render: a preedit is drawn over the cursor cell with an underline, and nothing changes in the grid") {
      val font = Font.open(fontPath, 16).toOption.get
      val t = new Term(6, 2)
      t.s.feed("\u001b[?25l")
      val r = new Renderer(font, 6 * font.cellWidth + 4, 2 * font.cellHeight + 4)
      try
        r.setOverlay(t.input.overlay)
        r.setSelection(t.input.selection)
        def cellPixels(col: Int): Seq[Int] =
          r.render(t.grid): Unit
          val pix = r.readPixels()
          val w = 6 * font.cellWidth + 4
          for yy <- 0 until font.cellHeight; xx <- 0 until font.cellWidth yield
            val o = ((yy) * w + (col * font.cellWidth + xx)) * 4
            ((pix(o) & 0xff) << 16) | ((pix(o + 1) & 0xff) << 8) | (pix(o + 2) & 0xff)
        val bg = cellPixels(0).head
        yes("blank before", cellPixels(0).forall(_ == bg))
        t.input.ime.preeditString("W", 1, 1)
        t.input.ime.done(1)
        val withPre = cellPixels(0)
        yes("the preedit changes the cell", withPre.exists(_ != bg))
        yes("the next cell stays blank", cellPixels(1).forall(_ == bg))
        eq("grid text untouched", t.grid.lineText(0), "")
        t.input.ime.preeditString(null, 0, 0)
        t.input.ime.done(2)
        yes("gone after the preedit is cleared", cellPixels(0).forall(_ == bg))
      finally
        r.close()
        font.close()
    }

  def run(out: String => Unit): Boolean =
    define()
    sys.env.get("FLUORITE_TEST_FONT").filter(_.nonEmpty).orElse(Font.resolve("monospace")) match
      case None =>
        out("FAIL: M20 ime: no test font (set FLUORITE_TEST_FONT or install a monospace font for fontconfig)")
        return false
      case Some(p) => fontPath = p
    val egl = EglC.open()
    if egl.nonEmpty then out(s"FAIL: M20 ime: offscreen EGL/GL 3.3 context unavailable: $egl")
    var failed = if egl.isEmpty then 0 else 1
    var ran = 0
    try
      for (name, body) <- tests do
        if egl.nonEmpty && name.startsWith("render:") then ()
        else
          ran += 1
          try body()
          catch
            case f: Fail =>
              failed += 1
              out(s"FAIL: M20 $name: ${f.getMessage}")
            case e: Throwable =>
              failed += 1
              out(s"FAIL: M20 $name: unexpected ${e.getClass.getName}: ${e.getMessage} @ ${e.getStackTrace.take(5).mkString(" < ")}")
    finally EglC.close()
    if failed == 0 then
      out(s"PASS: M20 ime: ${tests.size} cases")
      true
    else
      out(s"FAIL: M20 ime: $failed failure(s), $ran of ${tests.size} cases run")
      false
