package fluorite.app

import fluorite.c.EglC
import fluorite.core.*
import fluorite.render.{Font, Renderer}

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import scala.collection.mutable.ArrayBuffer

/**
 * M8 のテスト(`--selftest` から実行): DCS の記録、同期出力(DEC 2026)、kitty keyboard protocol。
 * 描画と同期の保留はオフスクリーン GL で readPixels して確かめる。
 */
object KittySelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private val E = "\u001b"

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  private val C = Mods.Control
  private val S = Mods.Shift
  private val A = Mods.Alt
  private val U = Mods.Super

  private def show(s: String): String = s.replace(E, "\\e")

  private def gridWith(cols: Int, rows: Int, text: String = "", sb: Int = 100): Grid =
    val g = new Grid(cols, rows, sb)
    if text.nonEmpty then feed(g, text)
    g

  private def feed(g: Grid, text: String): Unit = new VtParser(g).advance(text.getBytes(ISO_8859_1))

  // ------------------------------------------------------------------ kitty の道具

  private def kk(key: String, mods: Int, flags: Int, event: Int = KittyKeys.Press, text: Option[String] = None): Option[String] =
    KittyKeys.encode(key, mods, flags, event, appCursor = false, appKeypad = false, text).map(b => show(new String(b, UTF_8)))

  private def kcase(name: String, key: String, mods: Int, flags: Int, expected: Option[String], event: Int = KittyKeys.Press, text: Option[String] = None): Unit =
    test(s"kitty keys: $name") {
      eq(s"$key mods=$mods flags=$flags event=$event", kk(key, mods, flags, event, text), expected)
    }

  private final class Rig(cols: Int, rows: Int):
    val written = new java.io.ByteArrayOutputStream
    val clip = new MemoryClipboard
    val grid = new Grid(cols, rows, 100)
    val s = new Session(grid, b => written.write(b, 0, b.length), clip, Osc52Mode.CopyPaste, KeyBindings.default, Geometry(10, 20, 0, 0), 3, () => 0L)
    val input: InputHandler = s.input
    def out: String = show(new String(written.toByteArray, UTF_8))
    def reset(): Unit = written.reset()
    def feed(t: String): Rig =
      s.feed(t)
      this
    def key(k: Int, mods: Int = 0): Boolean =
      val h = input.keyEvent(k, 1, mods)
      input.keyEvent(k, 0, mods): Unit
      h

  // ------------------------------------------------------------------ 定義

  private def define(): Unit =
    if tests.isEmpty then
      dcsTests()
      syncModeTests()
      kittyEncodeTests()
      kittyStateTests()
      glTests()

  // ---- DCS(alacritty と同じく記録して無視する)

  private def dcsTests(): Unit =
    test("dcs: DCS q (sixel) is recorded and ignored; no image is created and the terminal keeps working") {
      val g = gridWith(10, 4)
      feed(g, s"${E}Pq#1;2;100;0;0!6~$E\\ok")
      eq("recorded", (g.dcsHookCount, g.dcsUnhookCount, g.lastDcs), (1, 1, Some(("", 'q'))))
      eq("text after", g.lineText(0).trim, "ok")
    }
    test("dcs: other DCS sequences are only recorded") {
      val g = gridWith(10, 4)
      feed(g, s"${E}P1$$qm$E\\")
      eq("recorded", g.dcsHookCount, 1)
      eq("unhooked", g.dcsUnhookCount, 1)
    }

  // ---- 同期出力(モード 2026)

  private def syncModeTests(): Unit =
    test("sync mode: ?2026h begins and ?2026l ends the hold") {
      val g = gridWith(10, 3)
      feed(g, s"$E[?2026h")
      eq("held", g.syncUpdate, true)
      feed(g, s"$E[?2026l")
      eq("released", g.syncUpdate, false)
    }
    test("sync mode: nested BSU stays held until the last ESU") {
      val g = gridWith(10, 3)
      feed(g, s"$E[?2026h$E[?2026h")
      eq("depth", g.syncDepth, 2)
      feed(g, s"$E[?2026l")
      eq("still held after one ESU", g.syncUpdate, true)
      feed(g, s"$E[?2026l")
      eq("released after the last", g.syncUpdate, false)
    }
    test("sync mode: an ESU without a BSU is harmless and the depth never goes negative") {
      val g = gridWith(10, 3)
      feed(g, s"$E[?2026l$E[?2026l$E[?2026h")
      eq("held by the single BSU", (g.syncUpdate, g.syncDepth), (true, 1))
    }
    test("sync mode: RIS and endSync clear the hold") {
      val g = gridWith(10, 3)
      feed(g, s"$E[?2026h$E[?2026h${E}c")
      eq("RIS", (g.syncUpdate, g.syncDepth), (false, 0))
      feed(g, s"$E[?2026h")
      g.endSync()
      eq("endSync", g.syncUpdate, false)
    }
    test("sync mode: DECRQM still reports mode 2026 as reset (like alacritty)") {
      val g = gridWith(10, 3)
      val replies = ArrayBuffer.empty[String]
      g.onReply = b => replies += show(new String(b, UTF_8))
      feed(g, s"$E[?2026$$p$E[?2026h$E[?2026$$p")
      eq("replies", replies.toVector, Vector("\\e[?2026;2$y", "\\e[?2026;2$y"))
    }
    test("sync mode: the text written during the hold is in the grid already (only the drawing is held)") {
      val g = gridWith(10, 3)
      feed(g, s"$E[?2026hhello")
      eq("text", g.lineText(0), "hello")
    }

  // ---- kitty keyboard protocol: エンコード

  private def kittyEncodeTests(): Unit =
    val Press = KittyKeys.Press
    val Rep = KittyKeys.Repeat
    val Rel = KittyKeys.Release
    val none: Option[String] = None
    def some(s: String): Option[String] = Some(s)

    kcase("flags 0 leave everything to the legacy encoder", "a", C, 0, none)
    kcase("disambiguate: Escape becomes CSI 27 u", "escape", 0, 1, some("\\e[27u"))
    kcase("disambiguate: Alt+Escape", "escape", A, 1, some("\\e[27;3u"))
    kcase("disambiguate: plain and Shift text keys are still plain text", "a", 0, 1, none)
    kcase("disambiguate: Shift+a is text", "a", S, 1, none)
    kcase("disambiguate: Ctrl+a", "a", C, 1, some("\\e[97;5u"))
    kcase("disambiguate: Alt+a", "a", A, 1, some("\\e[97;3u"))
    kcase("disambiguate: Ctrl+Shift+a", "a", C | S, 1, some("\\e[97;6u"))
    kcase("disambiguate: Super+a", "a", U, 1, some("\\e[97;9u"))
    kcase("disambiguate: Ctrl+Alt+a", "a", C | A, 1, some("\\e[97;7u"))
    kcase("disambiguate: Ctrl+digit, Ctrl+space and Ctrl+punctuation", "1", C, 1, some("\\e[49;5u"))
    kcase("disambiguate: Ctrl+space", "space", C, 1, some("\\e[32;5u"))
    kcase("disambiguate: Ctrl+comma", "comma", C, 1, some("\\e[44;5u"))
    kcase("disambiguate: Enter, Tab and Backspace stay legacy", "return", 0, 1, none)
    kcase("disambiguate: Tab stays legacy", "tab", 0, 1, none)
    kcase("disambiguate: Backspace stays legacy", "back", 0, 1, none)
    kcase("disambiguate: Shift+Tab stays legacy (CSI Z)", "tab", S, 1, none)
    kcase("disambiguate: Ctrl+Enter", "return", C, 1, some("\\e[13;5u"))
    kcase("disambiguate: Ctrl+Tab", "tab", C, 1, some("\\e[9;5u"))
    kcase("disambiguate: Alt+Backspace", "back", A, 1, some("\\e[127;3u"))
    kcase("functional keys without modifiers keep the legacy form", "up", 0, 1, none)
    kcase("functional keys: Shift+Up", "up", S, 1, some("\\e[1;2A"))
    kcase("functional keys: Ctrl+Right", "right", C, 1, some("\\e[1;5C"))
    kcase("functional keys: Ctrl+Home", "home", C, 1, some("\\e[1;5H"))
    kcase("functional keys: Alt+End", "end", A, 1, some("\\e[1;3F"))
    kcase("functional keys: Delete without modifiers is legacy", "delete", 0, 1, none)
    kcase("functional keys: Ctrl+Delete", "delete", C, 1, some("\\e[3;5~"))
    kcase("functional keys: Shift+PageUp", "pageup", S, 1, some("\\e[5;2~"))
    kcase("functional keys: F1 plain is legacy, Ctrl+F1 is CSI 1;5 P", "f1", C, 1, some("\\e[1;5P"))
    kcase("functional keys: Shift+F5", "f5", S, 1, some("\\e[15;2~"))
    kcase("functional keys: Ctrl+F12", "f12", C, 1, some("\\e[24;5~"))
    kcase("event types: press and repeat of Escape", "escape", 0, 3, some("\\e[27u"))
    kcase("event types: repeat of Escape", "escape", 0, 3, some("\\e[27;1:2u"), Rep)
    kcase("event types: release of Escape", "escape", 0, 3, some("\\e[27;1:3u"), Rel)
    kcase("event types: release of Ctrl+a", "a", C, 3, some("\\e[97;5:3u"), Rel)
    kcase("event types: repeat of Ctrl+a", "a", C, 3, some("\\e[97;5:2u"), Rep)
    kcase("event types: a plain text key has no release event without flag 8", "a", 0, 3, none, Rel)
    kcase("event types: Enter has no release event without flag 8", "return", 0, 3, none, Rel)
    kcase("event types: release of Up", "up", 0, 3, some("\\e[1;1:3A"), Rel)
    kcase("event types: repeat of Shift+Up", "up", S, 3, some("\\e[1;2:2A"), Rep)
    kcase("event types: release of Delete", "delete", 0, 3, some("\\e[3;1:3~"), Rel)
    kcase("event types: press of Up stays legacy", "up", 0, 3, none)
    kcase("event types alone (flag 2): release of Up is reported", "up", 0, 2, some("\\e[1;1:3A"), Rel)
    kcase("event types alone (flag 2): Escape press is legacy", "escape", 0, 2, none)
    kcase("report all: plain keys become CSI u", "a", 0, 8, some("\\e[97u"))
    kcase("report all: Shift+a", "a", S, 8, some("\\e[97;2u"))
    kcase("report all: Enter, Tab, Backspace and Escape", "return", 0, 8, some("\\e[13u"))
    kcase("report all: Tab", "tab", 0, 8, some("\\e[9u"))
    kcase("report all: Backspace", "back", 0, 8, some("\\e[127u"))
    kcase("report all: Escape", "escape", 0, 8, some("\\e[27u"))
    kcase("report all: space, digits and punctuation", "space", 0, 8, some("\\e[32u"))
    kcase("report all: digit", "1", 0, 8, some("\\e[49u"))
    kcase("report all: punctuation", "comma", 0, 8, some("\\e[44u"))
    kcase("report all: Ctrl+a", "a", C, 8, some("\\e[97;5u"))
    kcase("report all: keypad keys have their own codes", "numpad5", 0, 8, some("\\e[57404u"))
    kcase("report all: keypad Enter", "numpadenter", 0, 8, some("\\e[57414u"))
    kcase("report all: arrows keep their form", "up", 0, 8, none)
    kcase("report all: Shift+Up", "up", S, 8, some("\\e[1;2A"))
    kcase("report all without flag 2: no release events", "a", 0, 8, none, Rel)
    kcase("report all + events: release, repeat and press of a", "a", 0, 10, some("\\e[97;1:3u"), Rel)
    kcase("report all + events: repeat", "a", 0, 10, some("\\e[97;1:2u"), Rep)
    kcase("report all + events: press has no event field", "a", 0, 10, some("\\e[97u"))
    kcase("report all + events: release of Enter", "return", 0, 10, some("\\e[13;1:3u"), Rel)
    kcase("alternate keys: Shift+a reports the shifted key", "a", S, 12, some("\\e[97:65;2u"))
    kcase("alternate keys: Shift+1", "1", S, 12, some("\\e[49:33;2u"))
    kcase("alternate keys: Shift+semicolon", "semicolon", S, 12, some("\\e[59:58;2u"))
    kcase("alternate keys: no shift, no alternate", "a", 0, 12, some("\\e[97u"))
    kcase("alternate keys: Shift+space has no distinct shifted key", "space", S, 12, some("\\e[32;2u"))
    kcase("alternate keys: Ctrl+Shift+a", "a", C | S, 12, some("\\e[97:65;6u"))
    kcase("alternate keys with disambiguate only: Ctrl+Shift+a", "a", C | S, 5, some("\\e[97:65;6u"))
    kcase("alternate keys with disambiguate only: Shift+a is still text", "a", S, 5, none)
    kcase("associated text: a", "a", 0, 24, some("\\e[97;;97u"))
    kcase("associated text: Shift+a carries the uppercase letter", "a", S, 24, some("\\e[97;2;65u"))
    kcase("associated text: Ctrl+a has no text", "a", C, 24, some("\\e[97;5u"))
    kcase("associated text: Alt+a has no text", "a", A, 24, some("\\e[97;3u"))
    kcase("associated text: given text overrides (é)", "a", 0, 24, some("\\e[97;;233u"), Press, Some("é"))
    kcase("associated text: several code points are colon separated", "a", 0, 24, some("\\e[97;;97:98u"), Press, Some("ab"))
    kcase("associated text: not on release", "a", 0, 26, some("\\e[97;1:3u"), Rel)
    kcase("associated text: repeat carries it", "a", 0, 26, some("\\e[97;1:2;97u"), Rep)
    kcase("associated text: Enter has none", "return", 0, 24, some("\\e[13u"))
    kcase("associated text: keypad digit", "numpad5", 0, 24, some("\\e[57404;;53u"))
    kcase("associated text: Shift+1 is !", "1", S, 24, some("\\e[49;2;33u"))
    kcase("associated text with alternate keys: Shift+a", "a", S, 28, some("\\e[97:65;2;65u"))
    kcase("associated text without report-all is ignored: plain a is text", "a", 0, 16, none)
    kcase("all flags: release of Shift+Up", "up", S, 31, some("\\e[1;2:3A"), Rel)
    kcase("all flags: press of Ctrl+Shift+a", "a", C | S, 31, some("\\e[97:65;6u"))
    kcase("keys the protocol does not know are left to the legacy path", "capslock", 0, 31, none)

  // ---- kitty keyboard protocol: Grid の状態と入力

  private def kittyStateTests(): Unit =
    def withReplies(g: Grid): ArrayBuffer[String] =
      val r = ArrayBuffer.empty[String]
      g.onReply = b => r += show(new String(b, UTF_8))
      r

    test("kitty state: CSI > flags u pushes onto the stack and sets the mode") {
      val g = gridWith(10, 3)
      feed(g, s"$E[>5u")
      eq("mode", g.kbdMode, 5)
      feed(g, s"$E[>1u")
      eq("mode 2", g.kbdMode, 1)
      eq("stack", g.keyboardStack, Vector(5, 1))
    }
    test("kitty state: CSI < n u pops n entries and restores the previous mode") {
      val g = gridWith(10, 3)
      feed(g, s"$E[>5u$E[>1u$E[>8u$E[<u")
      eq("one pop", (g.kbdMode, g.keyboardStack), (1, Vector(5, 1)))
      feed(g, s"$E[<2u")
      eq("two pops", (g.kbdMode, g.keyboardStack), (0, Vector()))
      feed(g, s"$E[<9u")
      eq("popping an empty stack is harmless", g.kbdMode, 0)
    }
    test("kitty state: CSI = flags ; mode u sets (1), adds (2) and removes (3) bits") {
      val g = gridWith(10, 3)
      feed(g, s"$E[=5u")
      eq("replace (default)", g.kbdMode, 5)
      feed(g, s"$E[=2;2u")
      eq("union", g.kbdMode, 7)
      feed(g, s"$E[=1;3u")
      eq("difference", g.kbdMode, 6)
      feed(g, s"$E[=9;1u")
      eq("explicit replace", g.kbdMode, 9)
    }
    test("kitty state: a set changes the top of the stack, which a later pop and a query see") {
      val g = gridWith(10, 3)
      val r = withReplies(g)
      feed(g, s"$E[>1u$E[=5;1u$E[?u")
      eq("query sees the set", r.toVector, Vector("\\e[?5u"))
      eq("stack top", g.keyboardStack, Vector(5))
      feed(g, s"$E[<u")
      eq("popped", g.kbdMode, 0)
    }
    test("kitty state: CSI ? u answers with the current flags (0 when never enabled)") {
      val g = gridWith(10, 3)
      val r = withReplies(g)
      feed(g, s"$E[?u$E[>11u$E[?u$E[<u$E[?u")
      eq("replies", r.toVector, Vector("\\e[?0u", "\\e[?11u", "\\e[?0u"))
    }
    test("kitty state: only the five defined flag bits are kept") {
      val g = gridWith(10, 3)
      feed(g, s"$E[>255u")
      eq("mask", g.kbdMode, 31)
    }
    test("kitty state: the stack holds at most 16 entries (the oldest is dropped)") {
      val g = gridWith(10, 3)
      (1 to 20).foreach(i => feed(g, s"$E[>${i % 31}u"))
      eq("size", g.keyboardStack.size, 16)
      eq("newest kept", g.keyboardStack.last, 20 % 31)
    }
    test("kitty state: RIS clears the mode and the stack") {
      val g = gridWith(10, 3)
      feed(g, s"$E[>5u${E}c")
      eq("cleared", (g.kbdMode, g.keyboardStack), (0, Vector()))
    }
    test("kitty state: CSI u without a marker is still restore-cursor") {
      val g = gridWith(10, 3)
      feed(g, s"$E[2;3H$E[s$E[1;1H$E[u")
      eq("restored", (g.cursorX, g.cursorY), (2, 1))
    }
    test("kitty input: with flag 1 Escape and Ctrl+letters are sent as CSI u, and the char callback does not repeat them") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>1u")
      r.key(256): Unit
      eq("escape", r.out, "\\e[27u")
      r.reset()
      r.input.keyEvent(65, 1, C): Unit // Ctrl+a(GLFW は押下と離すの間に文字イベントを送りうる)
      r.input.charEvent(1)
      r.input.keyEvent(65, 0, C): Unit
      eq("ctrl+a", r.out, "\\e[97;5u")
    }
    test("kitty input: without the protocol keys are legacy (Escape is ESC, Ctrl+a is 0x01)") {
      val r = new Rig(20, 4)
      r.key(256): Unit
      r.key(65, C): Unit
      eq("legacy", r.out, "\\e\u0001")
    }
    test("kitty input: popping the mode brings the legacy encoding back") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>1u$E[<u")
      r.key(256): Unit
      eq("legacy again", r.out, "\\e")
    }
    test("kitty input: report-all sends a plain key as CSI u and swallows the character event") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>8u")
      r.input.keyEvent(65, 1, 0): Unit
      r.input.charEvent('a')
      eq("one sequence", r.out, "\\e[97u")
    }
    test("kitty input: with report-all + events, release and repeat are sent") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>10u")
      r.input.keyEvent(65, 1, 0): Unit
      r.input.keyEvent(65, 2, 0): Unit
      r.input.keyEvent(65, 0, 0): Unit
      eq("press, repeat, release", r.out, "\\e[97u\\e[97;1:2u\\e[97;1:3u")
    }
    test("kitty input: without flag 2 the release is not sent and a repeat looks like a press") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>8u")
      r.input.keyEvent(65, 1, 0): Unit
      r.input.keyEvent(65, 2, 0): Unit
      r.input.keyEvent(65, 0, 0): Unit
      eq("two presses only", r.out, "\\e[97u\\e[97u")
    }
    test("kitty input: Shift+letter with alternate keys and associated text") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>28u")
      r.key(65, S): Unit
      eq("sequence", r.out, "\\e[97:65;2;65u")
    }
    test("kitty input: arrows with modifiers get the CSI 1;mods form, plain arrows keep the application-cursor form") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>1u")
      r.key(265, C): Unit
      eq("ctrl+up", r.out, "\\e[1;5A")
      r.reset()
      r.feed(s"$E[?1h")
      r.key(265): Unit
      eq("plain up with DECCKM", r.out, "\\eOA")
    }
    test("kitty input: bound keys still run their action and send nothing (Ctrl+Shift+C with flag 8)") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>8u")
      r.feed("hi")
      r.input.selection.start(SelectionKind.Lines, 0, 0L)
      r.key(67, C | S): Unit
      eq("nothing written", r.out, "")
      eq("copied", r.clip.content, "hi")
    }
    test("kitty input: text typed with IME / dead keys (no key name) still arrives through the char event") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>8u")
      r.input.charEvent(0x3042)
      eq("plain text", r.out, "あ")
    }
    test("kitty input: the protocol is not applied while searching") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>8u")
      r.key(70, C | S): Unit // Ctrl+Shift+F
      r.input.keyEvent(65, 1, 0): Unit
      r.input.charEvent('a')
      eq("went into the search", r.input.search.query, "a")
      eq("not to the app", r.out, "")
    }
    test("kitty input: the query reply reaches the application through the Session") {
      val r = new Rig(20, 4)
      r.feed(s"$E[>9u$E[?u")
      eq("reply", r.out, "\\e[?9u")
    }

  // ---- 描画(オフスクリーン GL)

  private var fontPath = ""

  private val Bg = 0x181818

  private def glTests(): Unit =
    final class Shot(cols: Int, rows: Int):
      val font: Font = Font.open(fontPath, 16).toOption.get
      val g = new Grid(cols, rows, 50)
      val p = new VtParser(g)
      val width: Int = cols * font.cellWidth + 4
      val height: Int = rows * font.cellHeight + 4
      val r = new Renderer(font, width, height)
      var presents = 0
      r.presenter = (_, _) => presents += 1
      private var pix = new Array[Byte](0)
      p.advance(s"$E[?25l".getBytes(ISO_8859_1))
      def cw: Int = font.cellWidth
      def ch: Int = font.cellHeight
      def feed(t: String): Shot =
        p.advance(t.getBytes(ISO_8859_1))
        this
      def draw(): Shot =
        r.render(g): Unit
        pix = r.readPixels()
        this
      /** 同期の保留を考慮した 1 フレーム(frame)を進め、FBO を読む。 */
      def frame(nowMs: Long = 0L): Boolean =
        val shown = r.frame(g, width, height, nowMs)
        pix = r.readPixels()
        shown
      def px(x: Int, y: Int): Int =
        val o = (y * width + x) * 4
        ((pix(o) & 0xff) << 16) | ((pix(o + 1) & 0xff) << 8) | (pix(o + 2) & 0xff)
      def corner(col: Int, row: Int): Int = px(col * cw + 1, row * ch + 1)
      def close(): Unit =
        r.close()
        font.close()

    def withShot(cols: Int, rows: Int)(body: Shot => Unit): Unit =
      val s = new Shot(cols, rows)
      try body(s)
      finally s.close()

    // ---- 同期出力(描画の保留)

    test("sync render: nothing changed means no frame is presented") {
      withShot(10, 3) { s =>
        yes("first frame", s.frame())
        eq("second frame", s.frame(), false)
        eq("presents", s.presents, 1)
      }
    }
    test("sync render: during BSU the picture does not change and nothing is presented") {
      withShot(10, 3) { s =>
        s.frame(): Unit
        val before = s.corner(0, 0)
        s.feed(s"$E[?2026h$E[41m   ")
        eq("held frame", s.frame(), false)
        eq("framebuffer untouched", s.corner(0, 0), before)
        eq("presents", s.presents, 1)
        eq("held count", s.r.presentsHeld, 1)
      }
    }
    test("sync render: ESU presents everything written during the hold in one frame") {
      withShot(10, 3) { s =>
        s.frame(): Unit
        s.feed(s"$E[?2026h$E[41m ")
        s.frame(): Unit
        s.feed(s"$E[42m $E[44m ")
        s.frame(): Unit
        eq("still held, one present so far", s.presents, 1)
        eq("old picture", s.corner(1, 0), Bg)
        s.feed(s"$E[?2026l")
        eq("released frame", s.frame(), true)
        eq("one more present", s.presents, 2)
        eq("first cell", s.corner(0, 0), 0xac4242)
        eq("second cell", s.corner(1, 0), 0x90a959)
        eq("third cell", s.corner(2, 0), 0x6a9fb5)
      }
    }
    test("sync render: with nested BSU the picture stays held until the last ESU") {
      withShot(10, 3) { s =>
        s.frame(): Unit
        s.feed(s"$E[?2026h$E[?2026h$E[41m $E[?2026l")
        eq("held after the first ESU", s.frame(), false)
        eq("not drawn", s.corner(0, 0), Bg)
        s.feed(s"$E[?2026l")
        eq("shown after the last", s.frame(), true)
        eq("drawn", s.corner(0, 0), 0xac4242)
      }
    }
    test("sync render: RIS during a hold releases it") {
      withShot(10, 3) { s =>
        s.frame(): Unit
        s.feed(s"$E[?2026hx${E}c")
        eq("not held", s.g.syncUpdate, false)
        s.feed("y")
        yes("presents again", s.frame())
      }
    }
    test("sync render: a hold that never ends is released after the timeout (150 ms)") {
      withShot(10, 3) { s =>
        s.frame(0L): Unit
        s.feed(s"$E[?2026h$E[41m ")
        eq("t=0", s.frame(1000L), false)
        eq("t=100", s.frame(1100L), false)
        eq("timeouts so far", s.r.syncTimeouts, 0)
        eq("t=160 releases", s.frame(1160L), true)
        eq("timeout counted", s.r.syncTimeouts, 1)
        eq("grid released", s.g.syncUpdate, false)
        eq("drawn", s.corner(0, 0), 0xac4242)
      }
    }
    test("sync render: a normal BSU/ESU pair within one batch of output shows the final state in one frame") {
      withShot(10, 3) { s =>
        s.frame(): Unit
        s.feed(s"$E[?2026h$E[41m $E[42m $E[?2026l")
        eq("shown", s.frame(), true)
        eq("one present", s.presents, 2)
        eq("final state", (s.corner(0, 0), s.corner(1, 0)), (0xac4242, 0x90a959))
      }
    }
    test("sync render: a forced frame (window resized) during the hold is remembered and presented after it") {
      withShot(10, 3) { s =>
        s.frame(): Unit
        s.feed(s"$E[?2026h")
        eq("held", s.r.frame(s.g, s.width, s.height, 0L, force = true), false)
        s.feed(s"$E[?2026l")
        eq("presented after release even with nothing new", s.r.frame(s.g, s.width, s.height, 1L), true)
      }
    }

  // ------------------------------------------------------------------ 実行

  /** 全テストを実行し、PASS/FAIL を out に流す。全部通れば true。 */
  def run(out: String => Unit): Boolean =
    define()
    sys.env.get("FLUORITE_TEST_FONT").filter(_.nonEmpty).orElse(Font.resolve("monospace")) match
      case None =>
        out("FAIL: M8 sync/kitty: no test font (set FLUORITE_TEST_FONT or install a monospace font for fontconfig)")
        return false
      case Some(p) => fontPath = p
    val egl = EglC.open()
    if egl.nonEmpty then out(s"FAIL: M8 sync/kitty: offscreen EGL/GL 3.3 context unavailable: $egl")
    var failed = if egl.isEmpty then 0 else 1
    var ran = 0
    try
      for (name, body) <- tests do
        if egl.nonEmpty && (name.startsWith("sync render:")) then ()
        else
          ran += 1
          try body()
          catch
            case f: Fail =>
              failed += 1
              out(s"FAIL: M8 $name: ${f.getMessage}")
            case e: Throwable =>
              failed += 1
              out(s"FAIL: M8 $name: unexpected ${e.getClass.getName}: ${e.getMessage} @ ${e.getStackTrace.take(5).mkString(" < ")}")
    finally EglC.close()
    if failed == 0 then
      out(s"PASS: M8 sync/kitty: ${tests.size} cases")
      true
    else
      out(s"FAIL: M8 sync/kitty: $failed failure(s), $ran of ${tests.size} cases run")
      false
