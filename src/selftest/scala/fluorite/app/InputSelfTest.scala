package fluorite.app

import fluorite.c.EglC
import fluorite.core.*
import fluorite.render.{Font, Renderer}

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import scala.collection.mutable.ArrayBuffer

/**
 * M6 のテスト(`--selftest` から実行): キーバインド、選択、マウスレポート、クリップボード(OSC 52 / ブラケットペースト)、
 * 応答の PTY 接続、リサイズ(再配置・TIOCSWINSZ)、選択とリサイズの描画(オフスクリーン GL)。
 */
object InputSelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private val E = "\u001b"

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  // ------------------------------------------------------------------ 道具

  private def lat(b: Array[Byte]): String = new String(b, ISO_8859_1)
  private def lat(b: Option[Array[Byte]]): Option[String] = b.map(lat)

  /** Session + 書き込みの記録 + メモリのクリップボード。 */
  private final class Rig(cols: Int, rows: Int, sb: Int = 100, mode: Osc52Mode = Osc52Mode.CopyPaste, geo: Geometry = Geometry(10, 20, 0, 0)):
    val written = new java.io.ByteArrayOutputStream
    val clip = new MemoryClipboard
    var clock = 0L
    val grid = new Grid(cols, rows, sb)
    val s = new Session(grid, b => written.write(b, 0, b.length), clip, mode, KeyBindings.default, geo, 3, () => clock)
    val input: InputHandler = s.input
    def out: String = new String(written.toByteArray, UTF_8)
    def outLat: String = lat(written.toByteArray)
    def reset(): Unit = written.reset()
    def feed(t: String): Rig =
      s.feed(t)
      this

  private def sel(g: Grid, kind: SelectionKind, x0: Int, y0: Int, x1: Int, y1: Int): Option[String] =
    val s = new Selection
    s.start(kind, x0, y0 + g.scrollEpoch)
    s.update(x1, y1 + g.scrollEpoch)
    s.text(g)

  private def gridWith(cols: Int, rows: Int, text: String, sb: Int = 100): Grid =
    val g = new Grid(cols, rows, sb)
    val p = new VtParser(g)
    p.advance(text.getBytes(UTF_8))
    g

  private def feed(g: Grid, text: String): Unit = new VtParser(g).advance(text.getBytes(UTF_8))

  private def cfgBindings(toml: String): KeyBindings =
    Config.parse(toml) match
      case Right(l) => KeyBindings.withConfig(l.config.keyboardBindings)._1
      case Left(e) => throw new Fail(e)

  private val C = Mods.Control
  private val S = Mods.Shift
  private val A = Mods.Alt

  // ------------------------------------------------------------------ 定義

  private def define(): Unit =
    if tests.isEmpty then
      keyTests()
      encoderTests()
      inputTests()
      selectionTests()
      mouseTests()
      clipboardTests()
      replyTests()
      ptyWriteTests()
      resizeTests()
      glTests()

  // ---- キーバインド

  private def keyTests(): Unit =
    val kb = KeyBindings.default
    test("keys: Ctrl+Shift+C is Copy and Ctrl+Shift+V is Paste") {
      eq("copy", kb.lookup("c", C | S, 0), Some(Action.Copy))
      eq("paste", kb.lookup("v", C | S, 0), Some(Action.Paste))
    }
    test("keys: Ctrl+Insert is Copy, Shift+Insert is PasteSelection") {
      eq("copy", kb.lookup("insert", C, 0), Some(Action.Copy))
      eq("paste selection", kb.lookup("insert", S, 0), Some(Action.PasteSelection))
    }
    test("keys: modifiers must match exactly (Ctrl+C and Ctrl+Shift+Alt+C are not bound)") {
      eq("ctrl+c", kb.lookup("c", C, 0), None)
      eq("plain c", kb.lookup("c", 0, 0), None)
      eq("ctrl+shift+alt+c", kb.lookup("c", C | S | A, 0), None)
    }
    test("keys: CapsLock / NumLock bits in mods are ignored") {
      eq("caps+num", kb.lookup("c", C | S | 0x10 | 0x20, 0), Some(Action.Copy))
    }
    test("keys: mode-dependent bindings (Shift+PageUp scrolls only outside the alternate screen)") {
      eq("normal", kb.lookup("pageup", S, 0), Some(Action.ScrollPageUp))
      eq("alt screen", kb.lookup("pageup", S, KeyMode.AltScreen), None)
    }
    test("keys: font-size bindings (Ctrl+=, Ctrl+-, Ctrl+0) and the default fullscreen key") {
      eq("inc", kb.lookup("equals", C, 0), Some(Action.IncreaseFontSize))
      eq("dec", kb.lookup("minus", C, 0), Some(Action.DecreaseFontSize))
      eq("reset", kb.lookup("0", C, 0), Some(Action.ResetFontSize))
      eq("f11", kb.lookup("f11", 0, 0), Some(Action.ToggleFullscreen))
    }
    test("keys: Ctrl+L is not bound by default (the shell gets form feed)") {
      eq("ctrl+l", kb.lookup("l", C, 0), None)
    }
    test("keys: a configured binding overrides a default with the same trigger") {
      val k = cfgBindings("[[keyboard.bindings]]\nkey = \"V\"\nmods = \"Control|Shift\"\naction = \"None\"\n")
      eq("overridden", k.lookup("v", C | S, 0), Some(Action.NoAction))
      eq("other default intact", k.lookup("c", C | S, 0), Some(Action.Copy))
    }
    test("keys: configured chars / command / action bindings") {
      val k = cfgBindings(
        "[[keyboard.bindings]]\nkey = \"Return\"\nmods = \"Shift\"\nchars = \"\\u001b[13;2u\"\n[[keyboard.bindings]]\nkey = \"P\"\nmods = \"Alt\"\ncommand = { program = \"notify-send\", args = [\"a\", \"b\"] }\n[[keyboard.bindings]]\nkey = \"Q\"\nmods = \"Control\"\naction = \"Quit\"\n"
      )
      eq("chars", k.lookup("return", S, 0), Some(Action.Send("\u001b[13;2u")))
      eq("command", k.lookup("p", A, 0), Some(Action.Run("notify-send", Vector("a", "b"))))
      eq("action", k.lookup("q", C, 0), Some(Action.Quit))
    }
    test("keys: configured key names are normalized (Enter, Backspace, PageUp, Key1, +)") {
      val k = cfgBindings(
        "[[keyboard.bindings]]\nkey = \"Enter\"\nmods = \"Alt\"\nchars = \"x\"\n[[keyboard.bindings]]\nkey = \"Backspace\"\nmods = \"Control\"\nchars = \"y\"\n[[keyboard.bindings]]\nkey = \"Key1\"\nmods = \"Alt\"\nchars = \"z\"\n[[keyboard.bindings]]\nkey = \"PageUp\"\nmods = \"Alt\"\nchars = \"w\"\n"
      )
      eq("enter", k.lookup("return", A, 0), Some(Action.Send("x")))
      eq("backspace", k.lookup("back", C, 0), Some(Action.Send("y")))
      eq("key1", k.lookup("1", A, 0), Some(Action.Send("z")))
      eq("pageup", k.lookup("pageup", A, 0), Some(Action.Send("w")))
      eq("plus", KeyBindings.normalizeKey("+"), "plus")
    }
    test("keys: mode filters in config (AppCursor required, ~Alt forbidden)") {
      val k = cfgBindings(
        "[[keyboard.bindings]]\nkey = \"Up\"\nmods = \"Control\"\nmode = \"AppCursor\"\nchars = \"A\"\n[[keyboard.bindings]]\nkey = \"Down\"\nmods = \"Control\"\nmode = \"~Alt\"\nchars = \"B\"\n"
      )
      eq("appcursor on", k.lookup("up", C, KeyMode.AppCursor), Some(Action.Send("A")))
      eq("appcursor off", k.lookup("up", C, 0), None)
      eq("not alt", k.lookup("down", C, 0), Some(Action.Send("B")))
      eq("alt", k.lookup("down", C, KeyMode.AltScreen), None)
    }
    test("keys: the last matching binding wins") {
      val k = new KeyBindings(Vector(Binding("x", 0, 0, 0, Action.Copy), Binding("x", 0, 0, 0, Action.Paste)))
      eq("last", k.lookup("x", 0, 0), Some(Action.Paste))
    }
    test("keys: unknown actions, modifiers and modes are skipped with a warning") {
      val (bs, w) = KeyBindings.fromConfig(
        Vector(
          KeyBinding("A", "Control", "", Some("Frobnicate")),
          KeyBinding("B", "Hyper", "", Some("Copy")),
          KeyBinding("C", "", "Weird", Some("Copy")),
          KeyBinding("D", "", "", Some("Copy")),
        )
      )
      eq("kept", bs.map(_.key), Vector("d"))
      eq("warnings", w.length, 3)
    }
    test("keys: GLFW key codes map to names") {
      eq("A", KeyBindings.keyName(65), Some("a"))
      eq("0", KeyBindings.keyName(48), Some("0"))
      eq("F1", KeyBindings.keyName(290), Some("f1"))
      eq("F12", KeyBindings.keyName(301), Some("f12"))
      eq("enter", KeyBindings.keyName(257), Some("return"))
      eq("backspace", KeyBindings.keyName(259), Some("back"))
      eq("up", KeyBindings.keyName(265), Some("up"))
      eq("left shift is not a key", KeyBindings.keyName(340), None)
    }
    test("keys: modifier and mode string parsing") {
      eq("all mods", Mods.parse("Control|Shift|Alt|Super"), Some(15))
      eq("aliases", Mods.parse("ctrl | option | command"), Some(C | A | Mods.Super))
      eq("empty", Mods.parse(""), Some(0))
      eq("unknown", Mods.parse("Control|Hyper"), None)
      eq("modes", KeyMode.parse("AppCursor|~Vi"), Some((KeyMode.AppCursor, KeyMode.Vi)))
      eq("unknown mode", KeyMode.parse("Bogus"), None)
    }
    test("keys: the mode bits come from the Grid (app cursor, app keypad, alternate screen)") {
      val g = gridWith(10, 3, "")
      eq("none", KeyMode.of(g), 0)
      feed(g, s"$E[?1h$E=$E[?1049h")
      eq("all", KeyMode.of(g), KeyMode.AppCursor | KeyMode.AppKeypad | KeyMode.AltScreen)
    }

  // ---- キーのエンコード

  private def enc(key: String, mods: Int = 0, appCursor: Boolean = false, appKeypad: Boolean = false): Option[String] =
    KeyEncoder.encode(key, mods, appCursor, appKeypad).map(lat)

  private def encoderTests(): Unit =
    test("encode: Enter, Tab, Escape, Backspace") {
      eq("enter", enc("return"), Some("\r"))
      eq("tab", enc("tab"), Some("\t"))
      eq("shift+tab", enc("tab", S), Some(s"$E[Z"))
      eq("escape", enc("escape"), Some(E))
      eq("backspace", enc("back"), Some("\u007f"))
      eq("ctrl+backspace", enc("back", C), Some("\b"))
      eq("alt+backspace", enc("back", A), Some(s"$E\u007f"))
      eq("alt+enter", enc("return", A), Some(s"$E\r"))
    }
    test("encode: arrow keys in normal and application cursor mode") {
      eq("up", enc("up"), Some(s"$E[A"))
      eq("down", enc("down"), Some(s"$E[B"))
      eq("right", enc("right"), Some(s"$E[C"))
      eq("left", enc("left"), Some(s"$E[D"))
      eq("app up", enc("up", appCursor = true), Some(s"${E}OA"))
      eq("app left", enc("left", appCursor = true), Some(s"${E}OD"))
    }
    test("encode: modified arrows use the xterm 1;m form (Shift 2, Alt 3, Ctrl 5, Ctrl+Shift 6, Super 9)") {
      eq("shift", enc("up", S), Some(s"$E[1;2A"))
      eq("alt", enc("right", A), Some(s"$E[1;3C"))
      eq("ctrl", enc("up", C), Some(s"$E[1;5A"))
      eq("ctrl+shift", enc("left", C | S), Some(s"$E[1;6D"))
      eq("shift+alt", enc("up", S | A), Some(s"$E[1;4A"))
      eq("super", enc("down", Mods.Super), Some(s"$E[1;9B"))
      eq("modifiers win over app cursor", enc("up", C, appCursor = true), Some(s"$E[1;5A"))
    }
    test("encode: Home / End / Insert / Delete / PageUp / PageDown") {
      eq("home", enc("home"), Some(s"$E[H"))
      eq("end", enc("end"), Some(s"$E[F"))
      eq("app home", enc("home", appCursor = true), Some(s"${E}OH"))
      eq("insert", enc("insert"), Some(s"$E[2~"))
      eq("delete", enc("delete"), Some(s"$E[3~"))
      eq("pageup", enc("pageup"), Some(s"$E[5~"))
      eq("pagedown", enc("pagedown"), Some(s"$E[6~"))
      eq("ctrl+delete", enc("delete", C), Some(s"$E[3;5~"))
      eq("shift+end", enc("end", S), Some(s"$E[1;2F"))
    }
    test("encode: function keys") {
      eq("f1", enc("f1"), Some(s"${E}OP"))
      eq("f4", enc("f4"), Some(s"${E}OS"))
      eq("f5", enc("f5"), Some(s"$E[15~"))
      eq("f12", enc("f12"), Some(s"$E[24~"))
      eq("f13", enc("f13"), Some(s"$E[25~"))
      eq("ctrl+f5", enc("f5", C), Some(s"$E[15;5~"))
      eq("shift+f1", enc("f1", S), Some(s"$E[1;2P"))
    }
    test("encode: Ctrl+letter gives the control character, Alt adds an ESC prefix") {
      eq("ctrl+a", enc("a", C), Some("\u0001"))
      eq("ctrl+c", enc("c", C), Some("\u0003"))
      eq("ctrl+z", enc("z", C), Some("\u001a"))
      eq("ctrl+shift+a", enc("a", C | S), Some("\u0001"))
      eq("ctrl+space", enc("space", C), Some("\u0000"))
      eq("ctrl+[", enc("lbracket", C), Some(E))
      eq("ctrl+\\", enc("backslash", C), Some("\u001c"))
      eq("alt+ctrl+a", enc("a", C | A), Some(s"$E\u0001"))
    }
    test("encode: printable keys without Ctrl are left to the character callback") {
      eq("a", enc("a"), None)
      eq("shift+a", enc("a", S), None)
      eq("alt+a", enc("a", A), None)
      eq("1", enc("1"), None)
      eq("ctrl+f-less key", enc("minus", C), None)
    }
    test("encode: keypad Enter") {
      eq("plain", enc("numpadenter"), Some("\r"))
      eq("app keypad", enc("numpadenter", appKeypad = true), Some(s"${E}OM"))
    }

  // ---- 入力ハンドラ(キー → PTY)

  private def inputTests(): Unit =
    test("input: a special key is written to the PTY (Up honours application cursor mode)") {
      val r = new Rig(10, 3)
      eq("handled", r.input.keyEvent(265, 1, 0), true)
      eq("normal", r.out, s"$E[A")
      r.reset()
      r.feed(s"$E[?1h")
      r.input.keyEvent(265, 1, 0): Unit
      eq("app cursor", r.out, s"${E}OA")
    }
    test("input: key repeat is sent, key release is not") {
      val r = new Rig(10, 3)
      r.input.keyEvent(265, 2, 0): Unit
      eq("repeat", r.out, s"$E[A")
      r.reset()
      eq("release not handled", r.input.keyEvent(265, 0, 0), false)
      eq("nothing written", r.out, "")
    }
    test("input: Escape goes to the PTY and does not quit") {
      val r = new Rig(10, 3)
      r.input.keyEvent(256, 1, 0): Unit
      eq("written", r.out, E)
      eq("quit", r.input.quitRequested, false)
    }
    test("input: characters are written as UTF-8; Alt adds an ESC prefix") {
      val r = new Rig(10, 3)
      r.input.charEvent('a'): Unit
      r.input.charEvent(0x65e5)
      eq("text", r.out, "a日")
      r.reset()
      r.input.keyEvent(66, 1, A): Unit // Alt+B のキーイベント(束縛なし・特殊キーでもない)
      r.input.charEvent('b')
      eq("alt prefix", r.out, s"${E}b")
      r.reset()
      r.input.keyEvent(66, 0, 0): Unit
      r.input.charEvent(0x1F600)
      eq("emoji outside BMP", r.out, "😀")
    }
    test("input: a key consumed by a binding does not also produce its character") {
      val r = new Rig(10, 3)
      r.input.keyEvent(67, 1, C | S): Unit // Ctrl+Shift+C = Copy
      r.input.charEvent('C')
      eq("no echo of the char", r.out, "")
      r.input.charEvent('x') // 次の文字は通常どおり
      eq("next char passes", r.out, "x")
    }
    test("input: Ctrl+C reaches the PTY as ETX") {
      val r = new Rig(10, 3)
      r.input.keyEvent(67, 1, C): Unit
      eq("etx", r.out, "\u0003")
    }
    test("input: Quit and unhandled actions") {
      val r = new Rig(10, 3)
      val seen = ArrayBuffer.empty[Action]
      r.input.onUnhandledAction = a => seen += a
      r.input.bindings = KeyBindings.withConfig(Vector(KeyBinding("q", "Control", "", Some("Quit"))))._1
      r.input.keyEvent(81, 1, C): Unit
      eq("quit", r.input.quitRequested, true)
      r.input.keyEvent(61, 1, C): Unit // Ctrl+= = IncreaseFontSize
      eq("unhandled", seen.toVector, Vector(Action.IncreaseFontSize))
    }
    test("input: a configured chars binding is written and clears the selection") {
      val r = new Rig(10, 3)
      r.input.bindings = KeyBindings.withConfig(Vector(KeyBinding("Return", "Shift", "", None, Some("\u001b[13;2u"))))._1
      r.input.selection.start(SelectionKind.Lines, 0, 0)
      r.input.keyEvent(257, 1, S): Unit
      eq("written", r.out, s"$E[13;2u")
      eq("selection cleared", r.input.selection.active, false)
    }

  // ---- 選択

  private def selectionTests(): Unit =
    test("selection: dragging selects the cells between the two points, inclusive") {
      val g = gridWith(20, 3, "hello world")
      eq("text", sel(g, SelectionKind.Simple, 0, 0, 4, 0), Some("hello"))
      eq("middle", sel(g, SelectionKind.Simple, 6, 0, 10, 0), Some("world"))
    }
    test("selection: a click without moving selects nothing") {
      val g = gridWith(20, 3, "hello")
      eq("empty", sel(g, SelectionKind.Simple, 2, 0, 2, 0), None)
    }
    test("selection: dragging backwards gives the same text") {
      val g = gridWith(20, 3, "hello world")
      eq("reverse", sel(g, SelectionKind.Simple, 4, 0, 0, 0), Some("hello"))
    }
    test("selection: multiple lines are joined with newlines, trailing blanks trimmed, no final newline") {
      val g = gridWith(10, 4, "ab\r\ncd\r\nef")
      eq("lines", sel(g, SelectionKind.Simple, 0, 0, 1, 2), Some("ab\ncd\nef"))
      eq("partial first/last", sel(g, SelectionKind.Simple, 1, 0, 0, 2), Some("b\ncd\ne"))
    }
    test("selection: a blank line inside a multi-line selection stays as an empty line") {
      val g = gridWith(10, 4, "a\r\n\r\nc")
      eq("text", sel(g, SelectionKind.Simple, 0, 0, 0, 2), Some("a\n\nc"))
    }
    test("selection: block selection takes the same columns from every row") {
      val g = gridWith(10, 3, "abcdef\r\nghijkl\r\nmnopqr")
      eq("block", sel(g, SelectionKind.Block, 1, 0, 3, 2), Some("bcd\nhij\nnop"))
      eq("block reversed", sel(g, SelectionKind.Block, 3, 2, 1, 0), Some("bcd\nhij\nnop"))
    }
    test("selection: double click selects the word under the cursor (underscore belongs to the word)") {
      val g = gridWith(20, 3, "foo bar_baz qux")
      eq("middle word", sel(g, SelectionKind.Word, 6, 0, 6, 0), Some("bar_baz"))
      eq("first word", sel(g, SelectionKind.Word, 1, 0, 1, 0), Some("foo"))
      eq("last word", sel(g, SelectionKind.Word, 14, 0, 14, 0), Some("qux"))
    }
    test("selection: word boundaries stop at the semantic escape characters") {
      val g = gridWith(20, 3, "f(x) a:b \"q\"")
      eq("inside parens", sel(g, SelectionKind.Word, 2, 0, 2, 0), Some("x"))
      eq("colon splits", sel(g, SelectionKind.Word, 5, 0, 5, 0), Some("a"))
      eq("the colon itself", sel(g, SelectionKind.Word, 6, 0, 6, 0), Some(":"))
      eq("quotes", sel(g, SelectionKind.Word, 10, 0, 10, 0), Some("q"))
    }
    test("selection: double click on a separator selects only that cell") {
      val g = gridWith(20, 3, "foo bar")
      eq("space is blank", sel(g, SelectionKind.Word, 3, 0, 3, 0), None)
      val g2 = gridWith(20, 3, "foo(bar)")
      eq("paren", sel(g2, SelectionKind.Word, 3, 0, 3, 0), Some("("))
    }
    test("selection: dragging after a double click extends by whole words") {
      val g = gridWith(30, 3, "one two three four")
      eq("two words", sel(g, SelectionKind.Word, 5, 0, 9, 0), Some("two three"))
      eq("backwards", sel(g, SelectionKind.Word, 9, 0, 1, 0), Some("one two three"))
    }
    test("selection: a word continues across a wrapped line") {
      val g = gridWith(10, 3, "aaaaaaaaaabbbbb")
      eq("word", sel(g, SelectionKind.Word, 2, 0, 2, 0), Some("aaaaaaaaaabbbbb"))
      eq("from the second row", sel(g, SelectionKind.Word, 3, 1, 3, 1), Some("aaaaaaaaaabbbbb"))
    }
    test("selection: wide characters are selected whole and their spacers are not duplicated") {
      val g = gridWith(20, 3, "日本語 z")
      eq("word on the head cell", sel(g, SelectionKind.Word, 2, 0, 2, 0), Some("日本語"))
      eq("word on the spacer cell", sel(g, SelectionKind.Word, 3, 0, 3, 0), Some("日本語"))
      eq("drag", sel(g, SelectionKind.Simple, 0, 0, 3, 0), Some("日本"))
    }
    test("selection: triple click selects the whole logical line") {
      val g = gridWith(20, 3, "one two\r\nthree")
      eq("line 0", sel(g, SelectionKind.Lines, 4, 0, 4, 0), Some("one two"))
      eq("line 1", sel(g, SelectionKind.Lines, 0, 1, 0, 1), Some("three"))
      eq("two lines", sel(g, SelectionKind.Lines, 0, 0, 0, 1), Some("one two\nthree"))
    }
    test("selection: a wrapped line is one logical line and is copied without a newline inside") {
      val g = gridWith(10, 3, "aaaaaaaaaabbbbb")
      eq("triple on the first row", sel(g, SelectionKind.Lines, 0, 0, 0, 0), Some("aaaaaaaaaabbbbb"))
      eq("triple on the second row", sel(g, SelectionKind.Lines, 2, 1, 2, 1), Some("aaaaaaaaaabbbbb"))
      eq("drag across the wrap", sel(g, SelectionKind.Simple, 3, 0, 3, 1), Some("aaaaaaabbbb"))
    }
    test("selection: scrollback lines can be selected") {
      val g = gridWith(10, 3, "l0\r\nl1\r\nl2\r\nl3\r\nl4")
      eq("history", g.historySize, 2)
      eq("history rows", sel(g, SelectionKind.Simple, 0, -2, 1, 0), Some("l0\nl1\nl2"))
      eq("triple in history", sel(g, SelectionKind.Lines, 0, -1, 0, -1), Some("l1"))
    }
    test("selection: it follows its text when the screen scrolls") {
      val g = gridWith(10, 3, "a\r\nb\r\nc")
      val s = new Selection
      s.start(SelectionKind.Lines, 0, 1 + g.scrollEpoch) // "b"
      eq("before", s.text(g), Some("b"))
      feed(g, "\r\nd")
      eq("after one scroll", s.text(g), Some("b"))
      eq("its row moved up", s.rowSpan(g), Some((0, 0)))
      feed(g, "\r\ne\r\nf")
      eq("now in the history", s.rowSpan(g), Some((-2, -2)))
      eq("still the same text", s.text(g), Some("b"))
    }
    test("selection: text that has left the history is no longer selected") {
      val g = gridWith(10, 3, "a\r\nb\r\nc", sb = 2)
      val s = new Selection
      s.start(SelectionKind.Lines, 0, 0L + g.scrollEpoch)
      feed(g, "\r\nd\r\ne\r\nf\r\ng\r\nh")
      eq("gone", s.text(g), None)
      eq("no rows", s.rowSpan(g), None)
    }
    test("selection: contains and the clipped row span") {
      val r = SelRange(2, 0, 4, 2, block = false)
      eq("before start", Selection.contains(r, 1, 0), false)
      eq("start", Selection.contains(r, 2, 0), true)
      eq("middle row", Selection.contains(r, 9, 1), true)
      eq("after end", Selection.contains(r, 5, 2), false)
      eq("end", Selection.contains(r, 4, 2), true)
      eq("outside rows", Selection.contains(r, 3, 3), false)
      eq("block", Selection.contains(SelRange(2, 0, 4, 2, block = true), 9, 1), false)
    }
    test("selection: clear and active") {
      val s = new Selection
      eq("initially", s.active, false)
      s.start(SelectionKind.Simple, 1, 1)
      eq("started", s.active, true)
      s.clear()
      eq("cleared", s.active, false)
      eq("no range", s.range(new Grid(5, 2)), None)
    }
    test("clicks: consecutive clicks on the same cell count up to 3 and then start over") {
      val c = new ClickCounter(400)
      eq("1", c.register(0, 3, 4, 1000), 1)
      eq("2", c.register(0, 3, 4, 1200), 2)
      eq("3", c.register(0, 3, 4, 1300), 3)
      eq("back to 1", c.register(0, 3, 4, 1400), 1)
    }
    test("clicks: a pause, another cell or another button starts over") {
      val c = new ClickCounter(400)
      c.register(0, 3, 4, 0): Unit
      eq("too slow", c.register(0, 3, 4, 1000), 1)
      eq("other cell", c.register(0, 4, 4, 1100), 1)
      eq("other row", c.register(0, 4, 5, 1200), 1)
      eq("other button", c.register(2, 4, 5, 1300), 1)
    }
    test("selection: mouse drag through the input handler selects text and remembers it as the primary selection") {
      val r = new Rig(20, 3)
      r.feed("hello world")
      r.input.cursorPos(5, 5) // 列 0 行 0
      r.input.mouseButton(0, 1, 0)
      r.input.cursorPos(45, 5) // 列 4
      r.input.mouseButton(0, 0, 0)
      eq("text", r.input.selection.text(r.grid), Some("hello"))
      eq("primary", r.input.primary, "hello")
      eq("nothing sent to the app", r.out, "")
    }
    test("selection: double and triple click through the input handler") {
      val r = new Rig(20, 3)
      r.feed("hello world")
      r.input.cursorPos(75, 5) // 列 7(world)
      def click(t: Long): Unit =
        r.clock = t
        r.input.mouseButton(0, 1, 0)
        r.input.mouseButton(0, 0, 0)
      click(0)
      eq("single", r.input.selection.text(r.grid), None)
      click(100)
      eq("double", r.input.selection.text(r.grid), Some("world"))
      click(200)
      eq("triple", r.input.selection.text(r.grid), Some("hello world"))
    }
    test("selection: window coordinates are converted with the padding and the HiDPI scale") {
      val r = new Rig(20, 6, geo = Geometry(10, 20, 6, 4, 2.0))
      r.feed("0123456789")
      r.input.cursorPos(50, 30) // px (100, 60) → 余白を引いて (94, 56) → 列 9 行 2
      eq("cell", r.input.currentCell, (9, 2))
      r.input.cursorPos(-10, -10)
      eq("clamped at top-left", r.input.currentCell, (0, 0))
      r.input.cursorPos(10000, 10000)
      eq("clamped at bottom-right", r.input.currentCell, (19, 5))
    }
    test("selection: dragging above the window scrolls up into the history and extends the selection (every 15ms)") {
      val r = new Rig(10, 3, 100)
      r.feed((1 to 20).map(i => f"line$i%02d").mkString("\r\n"))
      val before = r.grid.displayOffset
      r.input.cursorPos(5, 25) // 行 1
      r.input.mouseButton(0, 1, 0)
      r.input.cursorPos(5, -30) // ウィンドウの上(端から 5 + 30 px)→ 35 / 20 の切り上げ = 2 行
      r.clock = 1000
      r.input.pumpDragScroll()
      eq("scrolled 2 lines", r.grid.displayOffset, before + 2)
      r.input.pumpDragScroll() // 15ms 未満: 何もしない
      eq("no scroll within 15ms", r.grid.displayOffset, before + 2)
      r.clock = 1015
      r.input.pumpDragScroll()
      eq("scrolled again", r.grid.displayOffset, before + 4)
      yes("selection grew into the history", r.input.selection.text(r.grid).exists(_.contains("\n")))
    }
    test("selection: dragging below the window scrolls back down; inside the window nothing scrolls; a plain release stops it") {
      val r = new Rig(10, 3, 100)
      r.feed((1 to 20).map(i => f"line$i%02d").mkString("\r\n"))
      r.grid.scrollDisplay(10)
      r.input.cursorPos(5, 5)
      r.input.mouseButton(0, 1, 0)
      r.input.cursorPos(5, 30) // 行 1: 端でも外でもない
      r.clock = 1000
      r.input.pumpDragScroll()
      eq("no scroll in the middle", r.grid.displayOffset, 10)
      r.input.cursorPos(5, 70) // 下の外(グリッドは 60px): 端から 5 + 10 → 1 行
      r.clock = 1100
      r.input.pumpDragScroll()
      eq("scrolled down", r.grid.displayOffset, 9)
      r.input.mouseButton(0, 0, 0)
      r.clock = 1200
      r.input.pumpDragScroll()
      eq("stops after release", r.grid.displayOffset, 9)
    }
    test("selection: pressing inside the window and holding still does not auto-scroll (the pointer position at the press is the base)") {
      val r = new Rig(10, 3, 100)
      r.feed((1 to 20).map(i => f"line$i%02d").mkString("\r\n"))
      val before = r.grid.displayOffset
      r.input.cursorPos(5, 25) // 行 1。ボタンを押す前の移動
      r.input.mouseButton(0, 1, 0) // 押して動かさない
      for t <- 1000L to 1300L by 15L do
        r.clock = t
        r.input.pumpDragScroll()
      eq("no scroll while holding still", r.grid.displayOffset, before)
      // 前のドラッグで窓の外にいた位置が、次の押下に残らない
      r.input.cursorPos(5, -40)
      r.input.mouseButton(0, 0, 0)
      r.input.cursorPos(5, 25)
      r.input.mouseButton(0, 1, 0)
      r.clock = 2000
      r.input.pumpDragScroll()
      eq("no scroll after re-pressing inside", r.grid.displayOffset, before)
    }
    test("selection: typing clears it") {
      val r = new Rig(20, 3)
      r.feed("hello")
      r.input.selection.start(SelectionKind.Lines, 0, 0)
      r.input.charEvent('x')
      eq("cleared", r.input.selection.active, false)
    }

  // ---- マウスレポート

  private def ev(kind: MouseKind, button: Int, col: Int, row: Int, mods: Int = 0): MouseEvent = MouseEvent(kind, button, col, row, mods)

  private def modes(seq: String): Grid = gridWith(300, 3, seq)

  private def mouseTests(): Unit =
    test("mouse SGR: press and release of the left button (1-based coordinates)") {
      val g = modes(s"$E[?1000h$E[?1006h")
      eq("press", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0))), Some(s"$E[<0;1;1M"))
      eq("release", lat(MouseReport.encode(g, ev(MouseKind.Release, 0, 0, 0))), Some(s"$E[<0;1;1m"))
      eq("elsewhere", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 9, 4))), Some(s"$E[<0;10;5M"))
    }
    test("mouse SGR: button numbers (left 0, middle 1, right 2)") {
      val g = modes(s"$E[?1000h$E[?1006h")
      eq("middle", lat(MouseReport.encode(g, ev(MouseKind.Press, 1, 2, 3))), Some(s"$E[<1;3;4M"))
      eq("right", lat(MouseReport.encode(g, ev(MouseKind.Press, 2, 2, 3))), Some(s"$E[<2;3;4M"))
      eq("right release keeps its number", lat(MouseReport.encode(g, ev(MouseKind.Release, 2, 2, 3))), Some(s"$E[<2;3;4m"))
    }
    test("mouse SGR: modifiers add 4 (Shift), 8 (Alt), 16 (Ctrl)") {
      val g = modes(s"$E[?1000h$E[?1006h")
      eq("shift", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0, S))), Some(s"$E[<4;1;1M"))
      eq("alt", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0, A))), Some(s"$E[<8;1;1M"))
      eq("ctrl", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0, C))), Some(s"$E[<16;1;1M"))
      eq("all", lat(MouseReport.encode(g, ev(MouseKind.Press, 2, 0, 0, C | S | A))), Some(s"$E[<30;1;1M"))
    }
    test("mouse SGR: coordinates beyond 223 are fine") {
      val g = modes(s"$E[?1000h$E[?1006h")
      eq("wide", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 299, 1))), Some(s"$E[<0;300;2M"))
    }
    test("mouse SGR: motion adds 32 (35 when no button is held)") {
      val g = modes(s"$E[?1003h$E[?1006h")
      eq("drag with left", lat(MouseReport.encode(g, ev(MouseKind.Motion, 0, 4, 2))), Some(s"$E[<32;5;3M"))
      eq("drag with right", lat(MouseReport.encode(g, ev(MouseKind.Motion, 2, 4, 2))), Some(s"$E[<34;5;3M"))
      eq("no button", lat(MouseReport.encode(g, ev(MouseKind.Motion, -1, 4, 2))), Some(s"$E[<35;5;3M"))
    }
    test("mouse SGR: wheel is 64 / 65 / 66 / 67 and reports as a press") {
      val g = modes(s"$E[?1000h$E[?1006h")
      eq("up", lat(MouseReport.encode(g, ev(MouseKind.Wheel, 0, 1, 1))), Some(s"$E[<64;2;2M"))
      eq("down", lat(MouseReport.encode(g, ev(MouseKind.Wheel, 1, 1, 1))), Some(s"$E[<65;2;2M"))
      eq("left", lat(MouseReport.encode(g, ev(MouseKind.Wheel, 2, 1, 1))), Some(s"$E[<66;2;2M"))
      eq("right", lat(MouseReport.encode(g, ev(MouseKind.Wheel, 3, 1, 1))), Some(s"$E[<67;2;2M"))
      eq("ctrl+up", lat(MouseReport.encode(g, ev(MouseKind.Wheel, 0, 1, 1, C))), Some(s"$E[<80;2;2M"))
    }
    test("mouse legacy: press is ESC [ M with 32 added to button and 1-based coordinates") {
      val g = modes(s"$E[?1000h")
      eq("press", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0))), Some(s"$E[M" + " !!"))
      eq("press at 9,4 right", lat(MouseReport.encode(g, ev(MouseKind.Press, 2, 9, 4))), Some(s"$E[M" + "\"*%"))
    }
    test("mouse legacy: release is button 3 whatever button was held") {
      val g = modes(s"$E[?1000h")
      eq("release", lat(MouseReport.encode(g, ev(MouseKind.Release, 0, 0, 0))), Some(s"$E[M" + "#!!"))
      eq("right release", lat(MouseReport.encode(g, ev(MouseKind.Release, 2, 0, 0))), Some(s"$E[M" + "#!!"))
      eq("release with ctrl", lat(MouseReport.encode(g, ev(MouseKind.Release, 0, 0, 0, C))), Some(s"$E[M" + "3!!"))
    }
    test("mouse legacy: wheel and modifiers") {
      val g = modes(s"$E[?1000h")
      eq("wheel up", lat(MouseReport.encode(g, ev(MouseKind.Wheel, 0, 0, 0))), Some(s"$E[M" + "`!!"))
      eq("wheel down", lat(MouseReport.encode(g, ev(MouseKind.Wheel, 1, 0, 0))), Some(s"$E[M" + "a!!"))
      eq("shift press", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0, S))), Some(s"$E[M" + "$!!"))
    }
    test("mouse legacy: the last encodable coordinate is 223; beyond it nothing is sent") {
      val g = modes(s"$E[?1000h")
      eq("col 222 (x=223)", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 222, 0))), Some(s"$E[M" + " \u00ff!"))
      eq("col 223 (x=224)", MouseReport.encode(g, ev(MouseKind.Press, 0, 223, 0)), None)
    }
    test("mouse UTF-8 (1005) is ignored (M16): the legacy X10 encoding stays") {
      val g = modes(s"$E[?1000h$E[?1005h")
      eq("legacy", lat(MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0))), Some(s"$E[M" + " !!"))
      eq("beyond 223", MouseReport.encode(g, ev(MouseKind.Press, 0, 223, 0)), None)
    }
    test("mouse modes: nothing is reported when no mode is on") {
      val g = modes("")
      eq("press", MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0)), None)
      eq("active", MouseReport.active(g), false)
    }
    test("mouse modes: 1000 reports clicks and wheel but not motion") {
      val g = modes(s"$E[?1000h$E[?1006h")
      eq("press", MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0)).isDefined, true)
      eq("wheel", MouseReport.encode(g, ev(MouseKind.Wheel, 0, 0, 0)).isDefined, true)
      eq("motion", MouseReport.encode(g, ev(MouseKind.Motion, 0, 1, 0)), None)
    }
    test("mouse modes: 1002 reports motion only while a button is held; 1003 always") {
      val g2 = modes(s"$E[?1002h$E[?1006h")
      eq("drag", MouseReport.encode(g2, ev(MouseKind.Motion, 0, 1, 0)).isDefined, true)
      eq("hover", MouseReport.encode(g2, ev(MouseKind.Motion, -1, 1, 0)), None)
      val g3 = modes(s"$E[?1003h$E[?1006h")
      eq("hover with 1003", MouseReport.encode(g3, ev(MouseKind.Motion, -1, 1, 0)).isDefined, true)
    }
    test("mouse modes: turning a mode off (and RIS) stops reporting") {
      val g = modes(s"$E[?1000h$E[?1006h")
      feed(g, s"$E[?1000l")
      eq("off", MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0)), None)
      feed(g, s"$E[?1002h${E}c")
      eq("after RIS", MouseReport.encode(g, ev(MouseKind.Press, 0, 0, 0)), None)
    }
    test("mouse: with reporting on, clicks go to the app and do not select") {
      val r = new Rig(20, 5)
      r.feed(s"hello$E[?1000h$E[?1006h")
      r.input.cursorPos(35, 45) // 列 3 行 2
      r.input.mouseButton(0, 1, 0)
      eq("press", r.out, s"$E[<0;4;3M")
      r.reset()
      r.input.mouseButton(0, 0, 0)
      eq("release", r.out, s"$E[<0;4;3m")
      eq("no selection", r.input.selection.active, false)
    }
    test("mouse: GLFW's right and middle buttons are reported as 2 and 1") {
      val r = new Rig(20, 5)
      r.feed(s"$E[?1000h$E[?1006h")
      r.input.mouseButton(1, 1, 0)
      eq("right", r.out, s"$E[<2;1;1M")
      r.reset()
      r.input.mouseButton(2, 1, 0)
      eq("middle", r.out, s"$E[<1;1;1M")
    }
    test("mouse: Shift overrides reporting and selects instead") {
      val r = new Rig(20, 5)
      r.feed(s"hello world$E[?1000h$E[?1006h")
      r.input.cursorPos(5, 5)
      r.input.mouseButton(0, 1, S)
      r.input.cursorPos(45, 5)
      r.input.mouseButton(0, 0, S)
      eq("nothing reported", r.out, "")
      eq("selected", r.input.selection.text(r.grid), Some("hello"))
    }
    test("mouse: drag motion is reported once per cell with the held button") {
      val r = new Rig(20, 5)
      r.feed(s"$E[?1002h$E[?1006h")
      r.input.cursorPos(5, 5)
      r.input.mouseButton(0, 1, 0)
      r.reset()
      r.input.cursorPos(6, 6) // 同じセル
      eq("same cell", r.out, "")
      r.input.cursorPos(15, 6) // 列 1
      r.input.cursorPos(16, 7) // 同じセル
      eq("one motion", r.out, s"$E[<32;2;1M")
    }
    test("mouse: hover is reported with 1003 and not with 1002") {
      val r = new Rig(20, 5)
      r.feed(s"$E[?1002h$E[?1006h")
      r.input.cursorPos(15, 5)
      eq("1002 hover", r.out, "")
      r.feed(s"$E[?1003h")
      r.input.cursorPos(25, 5)
      eq("1003 hover", r.out, s"$E[<35;3;1M")
    }
    test("mouse: the wheel is reported once per line when reporting, with the pointer position") {
      val r = new Rig(20, 5)
      r.feed(s"$E[?1000h$E[?1006h")
      r.input.cursorPos(25, 25) // 列 2 行 1
      r.input.scroll(2.0)
      eq("two ups", r.out, s"$E[<64;3;2M" * 2)
      r.reset()
      r.input.scroll(-1.0)
      eq("one down", r.out, s"$E[<65;3;2M")
    }
    test("mouse: 1007 is ignored (M16): the wheel on the alternate screen sends nothing without reporting") {
      val r = new Rig(20, 5)
      r.feed(s"$E[?1049h$E[?1007h")
      r.input.scroll(1.0)
      eq("alt screen", r.out, "")
      r.feed(s"$E[?1007h$E[?1000h$E[?1006h")
      r.input.scroll(1.0)
      eq("reporting wins", r.out, s"$E[<64;1;1M")
    }

  // ---- クリップボード

  private def b64(s: String): String = java.util.Base64.getEncoder.encodeToString(s.getBytes(UTF_8))

  private def clipboardTests(): Unit =
    test("osc52: setting the clipboard reaches the real clipboard") {
      val r = new Rig(20, 3)
      r.feed(s"$E]52;c;${b64("hello")}\u0007")
      eq("clipboard", r.clip.content, "hello")
      eq("consumed", r.grid.clipboardStore, None)
    }
    test("osc52: UTF-8 text and the ST terminator") {
      val r = new Rig(20, 3)
      r.feed(s"$E]52;c;${b64("日本語 ✓")}$E\\")
      eq("clipboard", r.clip.content, "日本語 ✓")
    }
    test("osc52: p and s targets are stored in the one clipboard too; an empty target means c") {
      val r = new Rig(20, 3)
      r.feed(s"$E]52;p;${b64("P")}\u0007")
      eq("p", r.clip.content, "P")
      r.feed(s"$E]52;;${b64("X")}\u0007")
      eq("empty target", r.clip.content, "X")
    }
    test("osc52: invalid base64 is ignored and leaves the clipboard alone") {
      val r = new Rig(20, 3)
      r.clip.content = "keep"
      r.feed(s"$E]52;c;!!not base64!!\u0007")
      eq("clipboard", r.clip.content, "keep")
    }
    test("osc52: a query is never answered (write only, M16)") {
      val r = new Rig(20, 3)
      r.clip.content = "hello"
      r.feed(s"$E]52;c;?\u0007")
      eq("no reply", r.out, "")
      r.feed(s"$E]52;c;${b64("往復 ok")}\u0007$E]52;c;?\u0007")
      eq("set then query: still no reply", r.out, "")
      eq("clipboard", r.clip.content, "往復 ok")
    }
    test("osc52: permissions (Disabled blocks the write; every other mode only writes, M16)") {
      def run(m: Osc52Mode): (String, String) =
        val r = new Rig(20, 3, mode = m)
        r.clip.content = "old"
        r.feed(s"$E]52;c;${b64("new")}\u0007")
        val afterSet = r.clip.content
        r.reset()
        r.feed(s"$E]52;c;?\u0007")
        (afterSet, r.out)
      eq("disabled", run(Osc52Mode.Disabled), ("old", ""))
      eq("only copy", run(Osc52Mode.OnlyCopy), ("new", ""))
      eq("only paste", run(Osc52Mode.OnlyPaste), ("old", ""))
      eq("copy+paste", run(Osc52Mode.CopyPaste), ("new", ""))
    }
    test("osc52: the [terminal] osc52 setting is read from the config (default CopyPaste)") {
      eq("default", Config().terminal.osc52, Osc52Mode.CopyPaste)
      eq("only copy", Config.parse("[terminal]\nosc52 = \"OnlyCopy\"\n").toOption.get.config.terminal.osc52, Osc52Mode.OnlyCopy)
      eq("disabled", Config.parse("[terminal]\nosc52 = \"disabled\"\n").toOption.get.config.terminal.osc52, Osc52Mode.Disabled)
      val bad = Config.parse("[terminal]\nosc52 = \"Sometimes\"\n").toOption.get
      yes("warns on a bad value", bad.warnings.exists(_.contains("osc52")))
      eq("[terminal.shell] is read", Config.parse("[terminal.shell]\nprogram = \"/bin/fish\"\nargs = [\"-l\"]\n").toOption.get.config.shell, Some(ShellConfig("/bin/fish", Vector("-l"))))
    }
    test("paste: bracketed paste wraps the text in ESC[200~ ... ESC[201~") {
      eq("wrapped", lat(Paste.format("hello", bracketed = true)), s"$E[200~hello$E[201~")
      eq("newlines are kept", lat(Paste.format("a\nb", bracketed = true)), s"$E[200~a\nb$E[201~")
    }
    test("paste: ESC inside bracketed text is removed so it cannot end the bracket early") {
      eq("stripped", lat(Paste.format(s"x$E[201~rm -rf", bracketed = true)), s"$E[200~x[201~rm -rf$E[201~")
    }
    test("paste: without bracketed mode newlines become carriage returns") {
      eq("lf", lat(Paste.format("a\nb", bracketed = false)), "a\rb")
      eq("crlf", lat(Paste.format("a\r\nb\n", bracketed = false)), "a\rb\r")
      eq("utf8", Paste.format("日", bracketed = false).toVector, "日".getBytes(UTF_8).toVector)
    }
    test("paste: the Paste action follows mode 2004 as the app sets and resets it") {
      val r = new Rig(20, 3)
      r.clip.content = "clip"
      r.input.exec(Action.Paste)
      eq("plain", r.out, "clip")
      r.reset()
      r.feed(s"$E[?2004h")
      r.input.exec(Action.Paste)
      eq("bracketed", r.out, s"$E[200~clip$E[201~")
      r.reset()
      r.feed(s"$E[?2004l")
      r.input.exec(Action.Paste)
      eq("plain again", r.out, "clip")
    }
    test("paste: Ctrl+Shift+V pastes the clipboard through the key path") {
      val r = new Rig(20, 3)
      r.clip.content = "from clipboard"
      r.input.keyEvent(86, 1, C | S): Unit
      eq("pasted", r.out, "from clipboard")
    }
    test("paste: an empty clipboard pastes nothing") {
      val r = new Rig(20, 3)
      r.input.exec(Action.Paste)
      eq("nothing", r.out, "")
    }
    test("copy: the Copy action puts the selected text on the clipboard; without a selection it does nothing") {
      val r = new Rig(20, 3)
      r.feed("hello world")
      r.clip.content = "before"
      r.input.exec(Action.Copy)
      eq("no selection", r.clip.content, "before")
      r.input.selection.start(SelectionKind.Simple, 6, 0L + r.grid.scrollEpoch)
      r.input.selection.update(10, 0L + r.grid.scrollEpoch)
      r.input.keyEvent(67, 1, C | S): Unit // Ctrl+Shift+C
      eq("copied", r.clip.content, "world")
    }
    test("copy: a multi-line selection is copied with newlines and the copy-paste cycle returns it to the app") {
      val r = new Rig(20, 4)
      r.feed("ab\r\ncd")
      r.input.selection.start(SelectionKind.Lines, 0, 0L + r.grid.scrollEpoch)
      r.input.selection.update(0, 1L + r.grid.scrollEpoch)
      r.input.exec(Action.Copy)
      eq("clipboard", r.clip.content, "ab\ncd")
      r.input.exec(Action.Paste)
      eq("pasted with CR", r.out, "ab\rcd")
    }
    test("paste: PasteSelection (Shift+Insert, middle click) uses the last selection, falling back to the clipboard") {
      val r = new Rig(20, 3)
      r.clip.content = "clip"
      r.input.keyEvent(260, 1, S): Unit
      eq("fallback", r.out, "clip")
      r.reset()
      r.feed("hello world")
      r.input.cursorPos(5, 5)
      r.input.mouseButton(0, 1, 0)
      r.input.cursorPos(45, 5)
      r.input.mouseButton(0, 0, 0)
      r.input.mouseButton(2, 1, 0) // 中ボタン
      eq("primary", r.out, "hello")
    }
    test("session: OSC 52 set works (and the query stays silent) through Session.feed end to end") {
      val r = new Rig(20, 3)
      r.s.feed(s"$E]52;c;${b64("via session")}\u0007$E]52;c;?\u0007")
      eq("clipboard", r.clip.content, "via session")
      eq("no reply", r.out, "")
    }

  // ---- 応答の PTY 接続

  private def replyTests(): Unit =
    test("replies: DSR 5n and 6n (cursor position) reach the PTY") {
      val r = new Rig(20, 5)
      r.feed(s"$E[5n")
      eq("status", r.out, s"$E[0n")
      r.reset()
      r.feed(s"ab$E[3;4H$E[6n")
      eq("cursor position", r.out, s"$E[3;4R")
    }
    test("replies: device attributes and DECRQM reach the PTY") {
      val r = new Rig(20, 5)
      r.feed(s"$E[c")
      eq("DA1", r.out, s"$E[?6c")
      r.reset()
      r.feed(s"$E[?2004h$E[?2004$$p")
      eq("DECRQM set", r.out, s"$E[?2004;1$$y")
      r.reset()
      r.feed(s"$E[4$$p")
      eq("DECRQM ANSI mode reset", r.out, s"$E[4;2$$y")
    }
    test("replies: OSC color queries are answered") {
      val r = new Rig(20, 5)
      r.feed(s"$E]11;?\u0007")
      yes(s"reply '${r.out}'", r.out.startsWith(s"$E]11;rgb:") && r.out.endsWith("\u0007"))
    }
    test("replies: a program running on a real PTY receives the terminal's answer (DSR 5n round trip)") {
      val pty = new Pty
      pty.open(40, 6, Vector("sh", "-c", "stty raw -echo; printf '\\033[5n'; r=$(dd bs=1 count=4 2>/dev/null | od -An -c | tr -d ' '); printf 'GOT:%s:END\\n' \"$r\""))
      try
        val g = new Grid(40, 6, 10)
        val s = new Session(g, b => pty.write(b): Unit, new MemoryClipboard, Osc52Mode.CopyPaste, KeyBindings.default, Geometry(8, 16, 0, 0))
        val buf = new Array[Byte](4096)
        val deadline = System.nanoTime() / 1000000L + 10000
        var done = false
        while !done && System.nanoTime() / 1000000L < deadline do
          val ready = pty.poll(-1, 100)
          if ready < 0 then done = true
          else if (ready & 1) != 0 then
            val n = pty.read(buf)
            if n > 0 then s.feed(buf, 0, n) else if n == 0 then done = true
          done = done || g.screenText.exists(_.contains(":END"))
        eq("screen", g.screenText.exists(_.contains("GOT:033[0n:END")), true)
      finally
        pty.terminate()
        pty.close()
    }

  // ---- PTY への書き込み(待たない書き込み + 送信キュー)

  private def ptyWriteTests(): Unit =
    test("pty write: the send queue keeps the byte order across push, partial consume and growth") {
      val q = new WriteQueue
      val src = Array.tabulate[Byte](10000)(i => (i % 251).toByte)
      q.push(src, 0, 3000)
      q.consume(1000)
      q.push(src, 3000, 7000)
      eq("size", q.size, 9000)
      val got = java.util.Arrays.copyOfRange(q.array, q.offset, q.offset + q.size)
      eq("content", got.toVector, src.slice(1000, 10000).toVector)
      q.consume(9000)
      eq("empty", q.isEmpty, true)
      q.push(src, 5, 2)
      eq("reused from the front", (q.offset, q.size, q.array(q.offset), q.array(q.offset + 1)), (0, 2, src(5), src(6)))
    }
    test("pty write: a large paste to a child that is not reading returns at once and the rest waits in the queue") {
      val pty = new Pty
      pty.open(40, 6, Vector("sleep", "5"))
      try
        val g = new Grid(40, 6, 10)
        val s = new Session(g, b => pty.write(b): Unit, new MemoryClipboard, Osc52Mode.CopyPaste, KeyBindings.default, Geometry(8, 16, 0, 0))
        val text = ("x" * 99 + "\n") * 10000 // 1 MB。カーネルの PTY バッファ(数 KiB)よりずっと大きい
        val t0 = System.nanoTime()
        s.input.paste(text)
        val ms = (System.nanoTime() - t0) / 1000000L
        yes(s"paste returned in ${ms}ms (< 1000ms)", ms < 1000)
        yes(s"queued ${pty.pendingBytes} bytes", pty.pendingBytes > 0 && pty.pendingBytes <= text.length)
        yes("still pending after a flush while the child sleeps", pty.flush() > 0)
      finally
        pty.terminate()
        pty.close()
    }
    test("pty write: more than the queue limit is refused (Overflow) without blocking, and smaller writes still work") {
      val pty = new Pty
      pty.open(40, 6, Vector("sleep", "5"))
      try
        val t0 = System.nanoTime()
        eq("overflow", pty.write(new Array[Byte](Pty.MaxPending + 1)), Pty.Overflow)
        eq("nothing queued", pty.pendingBytes, 0)
        eq("small write accepted", pty.write("ok".getBytes(UTF_8)), 2)
        yes("did not block", (System.nanoTime() - t0) / 1000000L < 1000)
      finally
        pty.terminate()
        pty.close()
    }
    test("pty write: a big paste into cat while reading its echo and output does not deadlock, and everything arrives") {
      val pty = new Pty
      pty.open(80, 24, Vector("cat"))
      try
        val marker = "FLUORITE_PASTE_END"
        val payload = (("y" * 99 + "\n") * 3000 + marker + "\n").getBytes(UTF_8) // 約 300 KB
        eq("accepted", pty.write(payload), payload.length)
        val buf = new Array[Byte](65536)
        val acc = new java.io.ByteArrayOutputStream
        val deadline = System.nanoTime() / 1000000L + 20000
        var seen = 0
        var eof = false
        while !eof && seen < 2 && System.nanoTime() / 1000000L < deadline do
          val ready = pty.poll(-1, 100)
          if ready < 0 then eof = true
          else
            if (ready & 4) != 0 then pty.flush(): Unit
            if (ready & 1) != 0 then
              val n = pty.read(buf)
              if n > 0 then acc.write(buf, 0, n) else if n == 0 then eof = true
          // tty のエコーと cat の出力で、マーカーは 2 回出る
          val t = new String(acc.toByteArray, UTF_8)
          seen = t.split(marker, -1).length - 1
        eq(s"marker seen twice (got ${acc.size} bytes)", seen, 2)
        eq("queue drained", pty.pendingBytes, 0)
      finally
        pty.terminate()
        pty.close()
    }

  // ---- リサイズ

  private def texts(g: Grid): Vector[String] = (-g.historySize until g.rows).map(g.lineText).toVector

  /** 不変条件: カーソルが範囲内、全角の対応、履歴の上限。 */
  private def checkInvariants(g: Grid, limit: Int, label: String): Unit =
    yes(s"$label: cursor x ${g.cursorX} in 0..${g.cols - 1}", g.cursorX >= 0 && g.cursorX < g.cols)
    yes(s"$label: cursor y ${g.cursorY} in 0..${g.rows - 1}", g.cursorY >= 0 && g.cursorY < g.rows)
    yes(s"$label: history ${g.historySize} <= $limit", g.historySize <= limit)
    for y <- -g.historySize until g.rows; x <- 0 until g.cols do
      val f = g.cellAt(x, y).flags
      if (f & CellFlags.Wide) != 0 then
        yes(s"$label: wide cell at ($x,$y) has a spacer", x + 1 < g.cols && (g.cellAt(x + 1, y).flags & CellFlags.WideSpacer) != 0)
      if (f & CellFlags.WideSpacer) != 0 then
        yes(s"$label: spacer at ($x,$y) follows a wide cell", x > 0 && (g.cellAt(x - 1, y).flags & CellFlags.Wide) != 0)

  private def resizeTests(): Unit =
    test("resize: narrowing wraps a long line and marks the rows as wrapped") {
      val g = gridWith(10, 3, "abcdefghij")
      g.resize(5, 3)
      eq("cols", g.cols, 5)
      eq("row 0", g.lineText(0), "abcde")
      eq("row 1", g.lineText(1), "fghij")
      eq("wrapped", g.isWrapped(0), true)
      eq("not wrapped", g.isWrapped(1), false)
      eq("cursor", (g.cursorX, g.cursorY, g.cursorWrapPending), (4, 1, true))
    }
    test("resize: widening joins the wrapped rows back into the original line") {
      val g = gridWith(10, 3, "abcdefghij")
      g.resize(5, 3)
      g.resize(10, 3)
      eq("row 0", g.lineText(0), "abcdefghij")
      eq("not wrapped", g.isWrapped(0), false)
      eq("row 1", g.lineText(1), "")
      eq("cursor", (g.cursorX, g.cursorY, g.cursorWrapPending), (9, 0, true))
    }
    test("resize: the cursor follows its character through a reflow") {
      val g = gridWith(10, 3, "abcdefg")
      eq("before", (g.cursorX, g.cursorY), (7, 0))
      g.resize(5, 3)
      eq("after", (g.cursorX, g.cursorY), (2, 1))
      g.resize(10, 3)
      eq("back", (g.cursorX, g.cursorY), (7, 0))
    }
    test("resize: a cursor at the end of a full row keeps the pending wrap, so the next character continues the line") {
      val g = gridWith(10, 3, "abcde")
      g.resize(5, 3)
      eq("cursor", (g.cursorX, g.cursorY, g.cursorWrapPending), (4, 0, true))
      feed(g, "X")
      eq("row 1", g.lineText(1), "X")
      eq("wrapped", g.isWrapped(0), true)
    }
    test("resize: hard line breaks are not joined") {
      val g = gridWith(10, 3, "abcdefgh\r\nxy")
      g.resize(4, 5)
      eq("rows", texts(g).take(3), Vector("abcd", "efgh", "xy"))
      eq("wrapped 0", g.isWrapped(0), true)
      eq("wrapped 1", g.isWrapped(1), false)
      eq("cursor", (g.cursorX, g.cursorY), (2, 2))
    }
    test("resize: a wide character that does not fit at the end of a row moves down with a leading spacer") {
      val g = gridWith(10, 3, "abcd日")
      g.resize(5, 3)
      eq("row 0", g.lineText(0), "abcd")
      eq("row 1", g.lineText(1), "日")
      yes("leading spacer", (g.cellAt(4, 0).flags & CellFlags.LeadingSpacer) != 0)
      eq("wrapped", g.isWrapped(0), true)
      g.resize(10, 3)
      eq("joined again", g.lineText(0), "abcd日")
      yes("no spacer left", (g.cellAt(4, 0).flags & CellFlags.LeadingSpacer) == 0 && (g.cellAt(4, 0).flags & CellFlags.Wide) != 0)
    }
    test("resize: fewer rows push the top lines into the scrollback and keep the cursor on its line") {
      val g = gridWith(10, 5, "L0\r\nL1\r\nL2\r\nL3\r\nL4")
      g.resize(10, 3)
      eq("history", g.historySize, 2)
      eq("hist -2", g.lineText(-2), "L0")
      eq("hist -1", g.lineText(-1), "L1")
      eq("screen", texts(g).drop(2), Vector("L2", "L3", "L4"))
      eq("cursor", (g.cursorX, g.cursorY), (2, 2))
    }
    test("resize: more rows pull lines back from the scrollback") {
      val g = gridWith(10, 5, "L0\r\nL1\r\nL2\r\nL3\r\nL4")
      g.resize(10, 3)
      g.resize(10, 5)
      eq("history", g.historySize, 0)
      eq("screen", texts(g), Vector("L0", "L1", "L2", "L3", "L4"))
      eq("cursor", (g.cursorX, g.cursorY), (2, 4))
    }
    test("resize: more rows with no scrollback add empty rows below and leave the cursor where it was") {
      val g = gridWith(10, 3, "a\r\nb")
      g.resize(10, 6)
      eq("history", g.historySize, 0)
      eq("screen", texts(g), Vector("a", "b", "", "", "", ""))
      eq("cursor", (g.cursorX, g.cursorY), (1, 1))
    }
    test("resize: the scrollback is reflowed with the screen and survives a round trip") {
      val g = gridWith(10, 3, "0123456789ABCDE\r\nx\r\ny\r\nz")
      eq("before", texts(g), Vector("0123456789", "ABCDE", "x", "y", "z"))
      g.resize(5, 3)
      eq("narrow", texts(g), Vector("01234", "56789", "ABCDE", "x", "y", "z"))
      eq("history rows", g.historySize, 3)
      eq("wrapped in history", (g.isWrapped(-3), g.isWrapped(-2), g.isWrapped(-1)), (true, true, false))
      eq("cursor", (g.cursorX, g.cursorY), (1, 2))
      g.resize(15, 3)
      eq("wide", texts(g), Vector("0123456789ABCDE", "x", "y", "z"))
      eq("history", g.historySize, 1)
    }
    test("resize: the scrollback limit still applies after a resize") {
      val g = gridWith(10, 6, "L0\r\nL1\r\nL2\r\nL3\r\nL4\r\nL5", sb = 2)
      g.resize(10, 2)
      eq("history", g.historySize, 2)
      eq("oldest kept", g.lineText(-2), "L2")
      eq("screen", texts(g).drop(2), Vector("L4", "L5"))
    }
    test("resize: the scroll region goes back to the whole screen") {
      val g = gridWith(10, 5, s"$E[2;3r")
      eq("region set", (g.regTop, g.regBot), (1, 2))
      g.resize(10, 4)
      eq("region reset", (g.regTop, g.regBot), (0, 3))
      g.resize(12, 7)
      eq("region reset again", (g.regTop, g.regBot), (0, 6))
    }
    test("resize: the cursor is clamped into the new screen") {
      val g = gridWith(10, 5, s"$E[5;9H")
      eq("before", (g.cursorX, g.cursorY), (8, 4))
      g.resize(3, 3)
      checkInvariants(g, 100, "clamped")
    }
    test("resize: the alternate screen is clipped, not reflowed, and stays active") {
      val g = gridWith(10, 3, s"main$E[?1049h$E[Habcdefghij")
      g.resize(5, 3)
      eq("still alt", g.isAltScreen, true)
      eq("alt row", g.lineText(0), "abcde")
      eq("not wrapped", g.isWrapped(0), false)
      feed(g, s"$E[?1049l")
      eq("primary back", g.lineText(0), "main")
    }
    test("resize: tab stops are kept and the new columns get one every 8") {
      val g = new Grid(10, 3)
      g.resize(20, 3)
      eq("8", g.isTabStop(8), true)
      eq("10", g.isTabStop(10), false)
      eq("16", g.isTabStop(16), true)
      g.resize(5, 3)
      eq("shrunk", (g.isTabStop(0), g.isTabStop(4)), (true, false))
    }
    test("resize: the same size changes nothing") {
      val g = gridWith(10, 3, "abcdefghij\r\nxyz")
      val before = (texts(g), g.cursorX, g.cursorY)
      g.resize(10, 3)
      eq("unchanged", (texts(g), g.cursorX, g.cursorY), before)
    }
    test("resize: printing keeps working after a resize (the new width is used for wrapping)") {
      val g = gridWith(10, 3, "ab")
      g.resize(4, 3)
      feed(g, "cdefgh")
      eq("rows", texts(g).take(2), Vector("abcd", "efgh"))
      eq("wrapped", g.isWrapped(0), true)
    }
    test("resize: a one-column terminal drops the wide characters that cannot fit instead of failing") {
      val g = gridWith(4, 3, "日a")
      g.resize(1, 3)
      eq("text", g.lineText(0), "a")
      checkInvariants(g, 100, "one column")
    }
    test("resize: shrinking and growing a screen of short lines gives the same lines back") {
      val g = gridWith(20, 6, "one\r\ntwo words\r\nthree\r\nfour")
      val before = texts(g)
      g.resize(6, 6)
      g.resize(20, 6)
      eq("same", texts(g), before)
    }
    test("resize: colors and attributes travel with the characters") {
      val g = gridWith(10, 3, s"$E[31mred$E[0m ok$E[44m!")
      g.resize(3, 4)
      eq("first row", g.lineText(0), "red")
      eq("fg red kept", Color.value(g.cellAt(0, 0).fg), 1)
      eq("rows", texts(g).take(3), Vector("red", " ok", "!"))
      eq("bg blue kept", Color.value(g.cellAt(0, 2).bg), 4)
      eq("default bg elsewhere", g.cellAt(1, 1).bg, 0)
    }
    for seed <- Seq(1, 7, 42, 2025) do
      test(s"resize: random resizes and output keep the invariants (seed $seed)") {
        var st = seed.toLong * 6364136223846793005L + 1442695040888963407L
        def rnd(n: Int): Int =
          st = st * 6364136223846793005L + 1442695040888963407L
          (((st >>> 33) & 0x7fffffffL) % n).toInt
        val g = new Grid(20, 6, 30)
        val p = new VtParser(g)
        val alphabet = Vector("a", "bc", "日", "xyz", "\r\n", "\r\n", " ", "é", "\t", "0123456789")
        for step <- 0 until 250 do
          val k = rnd(10)
          if k < 6 then
            val sb = new StringBuilder
            for _ <- 0 until 1 + rnd(8) do sb.append(alphabet(rnd(alphabet.length)))
            p.advance(sb.toString.getBytes(UTF_8))
          else if k == 6 then p.advance(s"$E[${1 + rnd(8)};${1 + rnd(30)}H".getBytes(UTF_8))
          else
            g.resize(1 + rnd(30), 1 + rnd(10))
            eq(s"region reset at step $step", (g.regTop, g.regBot), (0, g.rows - 1))
          checkInvariants(g, 30, s"seed $seed step $step")
      }
    test("resize: Session.resize reflows, drops the selection and tells the PTY the new size once") {
      val r = new Rig(10, 3)
      val seen = ArrayBuffer.empty[(Int, Int)]
      r.s.onResize = (c, rows) => seen += ((c, rows))
      r.feed("abcdefghij")
      r.input.selection.start(SelectionKind.Lines, 0, 0)
      eq("changed", r.s.resize(5, 4), true)
      eq("grid", (r.grid.cols, r.grid.rows), (5, 4))
      eq("selection dropped", r.input.selection.active, false)
      eq("notified", seen.toVector, Vector((5, 4)))
      eq("unchanged size", r.s.resize(5, 4), false)
      eq("not notified again", seen.length, 1)
    }
    test("resize: a new PTY starts with the size it was opened with (stty size)") {
      val pty = new Pty
      pty.open(40, 10, Vector("sh", "-c", "stty size; echo FIN"))
      try
        val got = readUntil(pty, "FIN", 10000)
        yes(s"child output: $got", got.exists(_.contains("10 40")))
      finally
        pty.terminate()
        pty.close()
    }
    test("resize: the PTY gets the new size through TIOCSWINSZ (stty size in the child shows it)") {
      val pty = new Pty
      pty.open(40, 10, Vector("sh", "-c", "sleep 0.5; stty size; echo FIN"))
      try
        pty.resize(100, 30)
        val got = readUntil(pty, "FIN", 10000)
        yes(s"child output: $got", got.exists(_.contains("30 100")))
      finally
        pty.terminate()
        pty.close()
    }
    test("resize: Gui sizing rules give the grid size for a framebuffer (cells that fit, padding removed, at least 1x1)") {
      val f = Font.open(fontPath, 16).toOption.get
      try
        val c = Config.parse("[window]\npadding = { x = 5, y = 7 }\n").toOption.get.config
        eq("exact", Apply.gridSize(c, f, 20 * f.cellWidth + 10, 10 * f.cellHeight + 14), (20, 10))
        eq("one pixel short", Apply.gridSize(c, f, 20 * f.cellWidth + 9, 10 * f.cellHeight + 13), (19, 9))
        eq("tiny", Apply.gridSize(c, f, 1, 1), (1, 1))
      finally f.close()
    }

  /** pty から marker が出るまで読む。 */
  private def readUntil(pty: Pty, marker: String, timeoutMs: Int): Option[String] =
    val acc = new java.io.ByteArrayOutputStream
    val buf = new Array[Byte](4096)
    val deadline = System.nanoTime() / 1000000L + timeoutMs
    var found = false
    var eof = false
    while !found && !eof && System.nanoTime() / 1000000L < deadline do
      val ready = pty.poll(-1, 100)
      if ready < 0 then eof = true
      else if (ready & 1) != 0 then
        val n = pty.read(buf)
        if n > 0 then acc.write(buf, 0, n)
        else if n == 0 then eof = true
      found = new String(acc.toByteArray, UTF_8).contains(marker)
    if found then Some(new String(acc.toByteArray, UTF_8)) else None

  // ---- 描画(オフスクリーン GL)

  private var fontPath = ""

  private def glTests(): Unit =
    final class Shot(cols: Int, rows: Int, text: String, selText: CellColor = CellBackground, selBg: CellColor = CellForeground):
      val font: Font = Font.open(fontPath, 16).toOption.get
      val grid: Grid = gridWith(cols, rows, text)
      val width: Int = cols * font.cellWidth + 4
      val height: Int = rows * font.cellHeight + 4
      val r = new Renderer(font, width, height, selectionText = selText, selectionBackground = selBg)
      val selection = new Selection
      r.setSelection(selection)
      private var pix = new Array[Byte](0)
      def draw(): Shot =
        r.render(grid): Unit
        pix = r.readPixels()
        this
      def px(x: Int, y: Int): Int =
        val o = (y * width + x) * 4
        ((pix(o) & 0xff) << 16) | ((pix(o + 1) & 0xff) << 8) | (pix(o + 2) & 0xff)
      def close(): Unit =
        r.close()
        font.close()

    def withShot(cols: Int, rows: Int, text: String, selText: CellColor = CellBackground, selBg: CellColor = CellForeground)(body: Shot => Unit): Unit =
      val s = new Shot(cols, rows, text, selText, selBg)
      try body(s)
      finally s.close()

    test("render: selected cells are drawn with the selection colors (default: foreground and background swapped)") {
      withShot(12, 3, s"$E[?25l") { s =>
        val cw = s.font.cellWidth
        s.selection.start(SelectionKind.Simple, 2, 0L)
        s.selection.update(4, 0L)
        s.draw()
        eq("selected blank cell", s.px(3 * cw + 1, 1), 0xd8d8d8)
        eq("start cell", s.px(2 * cw + 1, 1), 0xd8d8d8)
        eq("end cell", s.px(4 * cw + 1, 1), 0xd8d8d8)
        eq("before", s.px(1 * cw + 1, 1), 0x181818)
        eq("after", s.px(5 * cw + 1, 1), 0x181818)
      }
    }
    test("render: configured selection colors (text + background) are used") {
      withShot(12, 3, s"$E[?25l", Rgb(0x112233), Rgb(0x445566)) { s =>
        val cw = s.font.cellWidth
        s.selection.start(SelectionKind.Lines, 0, 0L)
        s.draw()
        eq("whole row 0", s.px(7 * cw + 1, 1), 0x445566)
        eq("row 1 untouched", s.px(1, s.font.cellHeight + 1), 0x181818)
      }
    }
    test("render: selection text color is applied to the glyph pixels") {
      withShot(12, 3, s"$E[?25lH", Rgb(0xff0000), Rgb(0x0000ff)) { s =>
        s.selection.start(SelectionKind.Lines, 0, 0L)
        s.draw()
        var fgSeen = false
        for y <- 0 until s.font.cellHeight; x <- 0 until s.font.cellWidth do if s.px(x, y) == 0xff0000 then fgSeen = true
        yes("a glyph pixel in the selection text color", fgSeen)
        eq("background", s.px(s.font.cellWidth * 6 + 1, 1), 0x0000ff)
      }
    }
    test("render: clearing the selection redraws the rows back to normal") {
      withShot(12, 3, s"$E[?25l") { s =>
        s.selection.start(SelectionKind.Lines, 0, 0L)
        s.draw()
        eq("selected", s.px(1, 1), 0xd8d8d8)
        s.selection.clear()
        s.draw()
        eq("normal", s.px(1, 1), 0x181818)
        yes("it redrew a row", s.r.lastDirtyRows >= 1)
      }
    }
    test("render: changing the selection only redraws the rows it touched before or touches now") {
      withShot(12, 5, s"$E[?25l") { s =>
        s.draw()
        s.selection.start(SelectionKind.Lines, 0, 2L)
        s.draw()
        eq("one row", s.r.lastDirtyRows, 1)
        s.draw()
        eq("nothing when unchanged", s.r.lastDirtyRows, 0)
        s.selection.update(0, 3L)
        s.draw()
        eq("the old and the new range rows (2 and 3)", s.r.lastDirtyRows, 2)
      }
    }
    test("render: a selection that follows scrolled text is drawn on the new row") {
      withShot(12, 3, s"${E}[?25lx\r\ny\r\nz") { s =>
        s.selection.start(SelectionKind.Lines, 0, 1L + s.grid.scrollEpoch) // y
        s.draw()
        eq("row 1", s.px(1, s.font.cellHeight + 1) != 0x181818 || s.px(s.font.cellWidth * 6, s.font.cellHeight + 1) == 0xd8d8d8, true)
        feed(s.grid, "\r\nw")
        s.draw()
        eq("moved up to row 0", s.px(s.font.cellWidth * 6, 1), 0xd8d8d8)
        eq("row 1 plain", s.px(s.font.cellWidth * 6, s.font.cellHeight + 1), 0x181818)
      }
    }
    test("render: Renderer.resize recreates the framebuffer and the whole screen is redrawn") {
      val font = Font.open(fontPath, 16).toOption.get
      try
        val g = gridWith(4, 2, s"$E[?25l")
        val r = new Renderer(font, 4 * font.cellWidth, 2 * font.cellHeight)
        try
          r.render(g): Unit
          eq("old size", (r.width, r.height), (4 * font.cellWidth, 2 * font.cellHeight))
          r.resize(8 * font.cellWidth + 3, 5 * font.cellHeight + 2)
          eq("new size", (r.width, r.height), (8 * font.cellWidth + 3, 5 * font.cellHeight + 2))
          g.resize(8, 5)
          val n = r.render(g)
          eq("full redraw", n, 5)
          val pix = r.readPixels()
          eq("buffer size", pix.length, r.width * r.height * 4)
          val o = ((r.height - 1) * r.width + (r.width - 1)) * 4
          eq("corner is background", ((pix(o) & 0xff) << 16) | ((pix(o + 1) & 0xff) << 8) | (pix(o + 2) & 0xff), 0x181818)
        finally r.close()
      finally font.close()
    }
    test("render: text keeps its colors and positions after the grid is reflowed and the renderer resized") {
      val font = Font.open(fontPath, 16).toOption.get
      try
        val g = gridWith(10, 3, s"$E[?25l$E[41mA$E[0m")
        val r = new Renderer(font, 10 * font.cellWidth, 3 * font.cellHeight)
        try
          r.render(g): Unit
          g.resize(5, 4)
          r.resize(5 * font.cellWidth, 4 * font.cellHeight)
          r.render(g): Unit
          val pix = r.readPixels()
          val o = (1 * r.width + 1) * 4
          eq("A still has a red background", ((pix(o) & 0xff) << 16) | ((pix(o + 1) & 0xff) << 8) | (pix(o + 2) & 0xff), Grid.defaultPalette(1))
        finally r.close()
      finally font.close()
    }

  // ------------------------------------------------------------------ 実行

  /** 全テストを実行し、PASS/FAIL を out に流す。全部通れば true。 */
  def run(out: String => Unit): Boolean =
    define()
    sys.env.get("FLUORITE_TEST_FONT").filter(_.nonEmpty).orElse(Font.resolve("monospace")) match
      case None =>
        out("FAIL: M6 input: no test font (set FLUORITE_TEST_FONT or install a monospace font for fontconfig)")
        return false
      case Some(p) => fontPath = p
    val egl = EglC.open()
    if egl.nonEmpty then out(s"FAIL: M6 input: offscreen EGL/GL 3.3 context unavailable: $egl")
    var failed = if egl.isEmpty then 0 else 1
    var ran = 0
    try
      for (name, body) <- tests do
        if egl.nonEmpty && (name.startsWith("render:") || name.startsWith("resize: Gui sizing")) then ()
        else
          ran += 1
          try body()
          catch
            case f: Fail =>
              failed += 1
              out(s"FAIL: M6 $name: ${f.getMessage}")
            case e: Throwable =>
              failed += 1
              out(s"FAIL: M6 $name: unexpected ${e.getClass.getName}: ${e.getMessage} @ ${e.getStackTrace.take(5).mkString(" < ")}")
    finally EglC.close()
    if failed == 0 then
      out(s"PASS: M6 input: ${tests.size} cases")
      true
    else
      out(s"FAIL: M6 input: $failed failure(s), $ran of ${tests.size} cases run")
      false
