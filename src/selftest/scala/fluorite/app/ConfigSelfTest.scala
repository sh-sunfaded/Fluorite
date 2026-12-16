package fluorite.app

import fluorite.c.EglC
import fluorite.core.*
import fluorite.render.{Font, Renderer}

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable.ArrayBuffer

/**
 * M5 のテスト(`--selftest` から実行): TOML パーサ、alacritty.toml 互換の設定、各層への適用、CLI。
 * 適用のテストのうち描画に関わるものは EGL オフスクリーンの GL 3.3 で readPixels して確かめる(ディスプレイ不要)。
 */
object ConfigSelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private val E = "\u001b"

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  // ------------------------------------------------------------------ TOML ヘルパ

  /** パースして素朴な構造(Map / Vector / String / Long / Double / Boolean)にする。 */
  private def toml(src: String): Map[String, Any] =
    Toml.parse(src) match
      case Right(t) => Toml.toScala(t).asInstanceOf[Map[String, Any]]
      case Left(e) => throw new Fail(s"unexpected TOML error: $e")

  private def tomlError(src: String): TomlError =
    Toml.parse(src) match
      case Left(e) => e
      case Right(_) => throw new Fail("expected a TOML error but parsing succeeded")

  // ------------------------------------------------------------------ 設定ヘルパ

  /** 仮想ファイル群を読む Reader。 */
  private def vfs(files: Map[String, String]): Config.Reader = p => files.get(p)

  private def cfg(text: String): Config = loaded(text).config

  /** 4 種のフォントを fontconfig で解決した結果(ファイルのパス)。検査専用(M16 で Apply から移した)。 */
  private final case class ResolvedFonts(normal: Option[String], bold: Option[String], italic: Option[String], boldItalic: Option[String])

  private def resolveFonts(cfg: Config): ResolvedFonts =
    def r(d: FontDesc): Option[String] = Font.resolve(d.family, d.style)
    ResolvedFonts(r(cfg.font.normal), r(cfg.font.bold), r(cfg.font.italic), r(cfg.font.boldItalic))

  private def loaded(text: String, files: Map[String, String] = Map.empty, base: Option[String] = Some("/cfg")): Config.Loaded =
    Config.parse(text, base, "test.toml", vfs(files)) match
      case Right(l) => l
      case Left(e) => throw new Fail(s"unexpected config error: $e")

  private def warns(text: String): Vector[String] = loaded(text).warnings

  // ------------------------------------------------------------------ 定義

  private def define(): Unit =
    if tests.nonEmpty then ()
    else
      tomlTests()
      tomlErrorTests()
      configDefaultTests()
      configSchemaTests()
      configImportTests()
      configExampleTests()
      cliTests()
      ptyTests()
      applyTests()
      glApplyTests()

  // ---- TOML パーサ

  private def tomlTests(): Unit =
    test("toml: scalars (string, integer, float, boolean)") {
      eq("doc", toml("a = \"x\"\nb = 42\nc = 1.5\nd = true\ne = false\n"), Map("a" -> "x", "b" -> 42L, "c" -> 1.5, "d" -> true, "e" -> false))
    }
    test("toml: basic string escapes") {
      val m = toml("s = \"a\\tb\\n\\\"q\\\" \\\\ \\u00e9 \\U0001F600 \\b\\f\\r\"")
      eq("s", m("s"), "a\tb\n\"q\" \\ \u00e9 \uD83D\uDE00 \b\f\r")
    }
    test("toml: literal strings keep backslashes") {
      eq("s", toml("p = 'C:\\Users\\x\\n'")("p"), "C:\\Users\\x\\n")
    }
    test("toml: multi-line basic string trims the first newline and honours line-ending backslash") {
      val m = toml("a = \"\"\"\nRoses are red\nViolets are blue\"\"\"\nb = \"\"\"one \\\n    two \\\n  three\"\"\"\n")
      eq("a", m("a"), "Roses are red\nViolets are blue")
      eq("b", m("b"), "one two three")
    }
    test("toml: multi-line basic string may contain quotes") {
      eq("s", toml("s = \"\"\"a \"b\" \"\"c\"\"\"\"")("s"), "a \"b\" \"\"c\"")
    }
    test("toml: multi-line literal string is raw") {
      eq("s", toml("s = '''\nC:\\x\n  indented\n'''")("s"), "C:\\x\n  indented\n")
    }
    test("toml: integers (underscores, hex, octal, binary, signs)") {
      val m = toml("a = 1_000\nb = 0xDEAD_beef\nc = 0o755\nd = 0b1101\ne = +7\nf = -17\ng = 0\n")
      eq("m", m, Map("a" -> 1000L, "b" -> 0xdeadbeefL, "c" -> 493L, "d" -> 13L, "e" -> 7L, "f" -> -17L, "g" -> 0L))
    }
    test("toml: floats (exponent, signs, inf, nan)") {
      val m = toml("a = 3.14\nb = 1e3\nc = -0.5\nd = 6.02e+23\ne = 1_0.5\nf = inf\ng = -inf\nh = nan\n")
      eq("a", m("a"), 3.14)
      eq("b", m("b"), 1000.0)
      eq("c", m("c"), -0.5)
      eq("d", m("d"), 6.02e23)
      eq("e", m("e"), 10.5)
      eq("f", m("f"), Double.PositiveInfinity)
      eq("g", m("g"), Double.NegativeInfinity)
      yes("h", m("h").asInstanceOf[Double].isNaN)
    }
    test("toml: arrays, nested, mixed, multi-line with comments and a trailing comma") {
      val m = toml("a = [1, 2, 3]\nb = [ \"x\", 'y' ]\nc = [[1, 2], [\"a\"]]\nd = [\n  1, # one\n  2,\n  # three\n  3,\n]\ne = []\nf = [1, 2.5, \"s\"]\n")
      eq("a", m("a"), Vector(1L, 2L, 3L))
      eq("b", m("b"), Vector("x", "y"))
      eq("c", m("c"), Vector(Vector(1L, 2L), Vector("a")))
      eq("d", m("d"), Vector(1L, 2L, 3L))
      eq("e", m("e"), Vector())
      eq("f", m("f"), Vector(1L, 2.5, "s"))
    }
    test("toml: tables and dotted table headers") {
      val m = toml("[a]\nx = 1\n[a.b]\ny = 2\n[ c . d ]\nz = 3\n")
      eq("m", m, Map("a" -> Map("x" -> 1L, "b" -> Map("y" -> 2L)), "c" -> Map("d" -> Map("z" -> 3L))))
    }
    test("toml: dotted keys and quoted keys") {
      val m = toml("a.b.c = 1\na.b.d = 2\n\"quoted key\" = 3\n'lit.key' = 4\n\"x.y\".z = 5\n")
      eq("m", m, Map("a" -> Map("b" -> Map("c" -> 1L, "d" -> 2L)), "quoted key" -> 3L, "lit.key" -> 4L, "x.y" -> Map("z" -> 5L)))
    }
    test("toml: inline tables, nested and with dotted keys") {
      val m = toml("a = { x = 1, y = \"two\" }\nb = { c = { d = true }, e.f = 3 }\nc = {}\n")
      eq("a", m("a"), Map("x" -> 1L, "y" -> "two"))
      eq("b", m("b"), Map("c" -> Map("d" -> true), "e" -> Map("f" -> 3L)))
      eq("c", m("c"), Map())
    }
    test("toml: arrays of inline tables") {
      val m = toml("b = [{ key = \"V\", mods = \"Control\" }, { key = \"C\" }]\n")
      eq("b", m("b"), Vector(Map("key" -> "V", "mods" -> "Control"), Map("key" -> "C")))
    }
    test("toml: arrays of tables ([[keyboard.bindings]]) with sub-tables") {
      val m = toml("[[keyboard.bindings]]\nkey = \"N\"\nmods = \"Control\"\n[[keyboard.bindings]]\nkey = \"V\"\n[keyboard.bindings.extra]\nk = 1\n[[keyboard.bindings]]\nkey = \"Q\"\n")
      val b = m("keyboard").asInstanceOf[Map[String, Any]]("bindings").asInstanceOf[Vector[Map[String, Any]]]
      eq("count", b.length, 3)
      eq("first", b(0), Map("key" -> "N", "mods" -> "Control"))
      eq("second has sub-table", b(1), Map("key" -> "V", "extra" -> Map("k" -> 1L)))
      eq("third", b(2), Map("key" -> "Q"))
    }
    test("toml: comments (own line, end of line, # inside strings)") {
      val m = toml("# top\na = 1 # trailing\nb = \"not # a comment\"\n   # indented\nc = 'also # not'\n")
      eq("m", m, Map("a" -> 1L, "b" -> "not # a comment", "c" -> "also # not"))
    }
    test("toml: dates and times are read and skipped") {
      val m = toml("d = 1979-05-27\nt = 07:32:00\ndt = 1979-05-27T07:32:00Z\nsp = 1979-05-27 07:32:00\nx = 1\n")
      eq("d", m("d"), "date:1979-05-27")
      eq("t", m("t"), "date:07:32:00")
      eq("dt", m("dt"), "date:1979-05-27T07:32:00Z")
      eq("sp", m("sp"), "date:1979-05-27 07:32:00")
      eq("x", m("x"), 1L)
    }
    test("toml: CRLF line endings") {
      val m = toml("a = 1\r\n[t]\r\nb = \"x\"\r\nc = [1,\r\n 2]\r\n")
      eq("m", m, Map("a" -> 1L, "t" -> Map("b" -> "x", "c" -> Vector(1L, 2L))))
    }
    test("toml: an empty document and a comment-only document are empty tables") {
      eq("empty", toml(""), Map())
      eq("comments", toml("# a\n\n  # b\n"), Map())
    }
    test("toml: a realistic alacritty.toml fragment parses to the expected structure") {
      val m = toml("[font]\nsize = 12.0\n[font.normal]\nfamily = \"JetBrains Mono\"\nstyle = \"Regular\"\n[window]\ndimensions = { columns = 100, lines = 30 }\n[colors.primary]\nbackground = \"#1e1e2e\"\n")
      eq("m", m, Map(
        "font" -> Map("size" -> 12.0, "normal" -> Map("family" -> "JetBrains Mono", "style" -> "Regular")),
        "window" -> Map("dimensions" -> Map("columns" -> 100L, "lines" -> 30L)),
        "colors" -> Map("primary" -> Map("background" -> "#1e1e2e")),
      ))
    }
    test("toml: table order is preserved") {
      val t = Toml.parse("z = 1\na = 2\nm = 3\n").toOption.get
      eq("keys", t.keys, Vector("z", "a", "m"))
    }
    test("toml: values after a table keep going into that table, not the root") {
      val m = toml("top = 1\n[t]\na = 1\nb = 2\n")
      eq("m", m, Map("top" -> 1L, "t" -> Map("a" -> 1L, "b" -> 2L)))
    }
    test("toml: Unicode text in strings and comments") {
      eq("s", toml("s = \"日本語 ✓\" # コメント\n")("s"), "日本語 ✓")
    }

  private def tomlErrorTests(): Unit =
    test("toml error: duplicate key reports its line") {
      val e = tomlError("a = 1\nb = 2\na = 3\n")
      eq("line", e.line, 3)
      yes("message", e.message.contains("duplicate"))
    }
    test("toml error: unterminated string reports its line") {
      eq("line", tomlError("a = 1\nb = \"oops\nc = 3\n").line, 2)
    }
    test("toml error: invalid escape sequence") {
      val e = tomlError("a = \"bad \\q escape\"\n")
      eq("line", e.line, 1)
      yes("message", e.message.contains("escape"))
    }
    test("toml error: a table defined twice") {
      val e = tomlError("[a]\nx = 1\n[b]\ny = 1\n[a]\nz = 1\n")
      eq("line", e.line, 5)
      yes("message", e.message.contains("more than once"))
    }
    test("toml error: missing '=' after a key") {
      eq("line", tomlError("a = 1\nkey value\n").line, 2)
    }
    test("toml error: junk after a value") {
      eq("line", tomlError("a = 1 2\n").line, 1)
    }
    test("toml error: line numbers count lines inside multi-line strings") {
      eq("line", tomlError("a = \"\"\"\nx\ny\n\"\"\"\nb = = 2\n").line, 5)
    }
    test("toml error: invalid numbers (leading zero, double underscore, bad hex)") {
      eq("leading zero", tomlError("a = 01\n").line, 1)
      eq("underscores", tomlError("\n\na = 1__0\n").line, 3)
      eq("hex", tomlError("a = 0xZZ\n").line, 1)
    }
    test("toml error: unterminated array and inline table") {
      yes("array", tomlError("a = [1, 2\nb = 3\n").message.nonEmpty)
      eq("inline table with newline", tomlError("a = { x = 1,\n y = 2 }\n").line, 1)
    }
    test("toml error: cannot extend an inline table or redefine a value as a table") {
      eq("inline", tomlError("a = { x = 1 }\na.y = 2\n").line, 2)
      eq("value as table", tomlError("a = 1\n[a]\nb = 2\n").line, 2)
    }
    test("toml error: a key without a value and a bare value") {
      eq("no value", tomlError("a =\n").line, 1)
      eq("bare", tomlError("\n= 1\n").line, 2)
    }
    test("toml error: unicode escape out of range") {
      yes("surrogate", tomlError("a = \"\\ud800\"\n").message.nonEmpty)
    }

  // ---- 設定: 既定値(alacritty 0.17.0)

  private def configDefaultTests(): Unit =
    test("config: an empty file gives the defaults and no warnings") {
      val l = loaded("")
      eq("config", l.config, Config())
      eq("warnings", l.warnings, Vector())
    }
    test("config defaults: font matches alacritty (monospace, 11.25pt, Bold / Italic / Bold Italic)") {
      val f = Config().font
      eq("normal", f.normal, FontDesc("monospace", None))
      eq("bold", f.bold, FontDesc("monospace", Some("Bold")))
      eq("italic", f.italic, FontDesc("monospace", Some("Italic")))
      eq("bold italic", f.boldItalic, FontDesc("monospace", Some("Bold Italic")))
      eq("size", f.size, 11.25)
    }
    test("config defaults: colors match alacritty's default theme") {
      val c = Config().colors
      eq("background", c.background, 0x181818)
      eq("foreground", c.foreground, 0xd8d8d8)
      eq("normal", c.normal, Vector(0x181818, 0xac4242, 0x90a959, 0xf4bf75, 0x6a9fb5, 0xaa759f, 0x75b5aa, 0xd8d8d8))
      eq("bright", c.bright, Vector(0x6b6b6b, 0xc55555, 0xaac474, 0xfeca88, 0x82b8c8, 0xc28cb8, 0x93d3c3, 0xf8f8f8))
      eq("cursor", (c.cursorText, c.cursorColor), (CellBackground, CellForeground))
      eq("selection", (c.selectionText, c.selectionBackground), (CellBackground, CellForeground))
    }
    test("config defaults: the default palette is the one Grid uses") {
      val p = Apply.palette(Config())
      for i <- 0 until 256 do eq(s"color $i", p(i), Grid.defaultPalette(i))
    }
    test("config defaults: window, scrolling and cursor match alacritty") {
      val c = Config()
      eq("dimensions", (c.window.columns, c.window.lines), (0, 0))
      eq("padding", (c.window.paddingX, c.window.paddingY), (0, 0))
      eq("title", c.window.title, "Fluorite")
      eq("history", c.scrolling.history, 10000)
      eq("multiplier", c.scrolling.multiplier, 3)
      eq("history = Grid's default", c.scrolling.history, Grid.DefaultScrollback)
      eq("shape", c.cursor.shape, CursorShape.Block)
      eq("blinking", c.cursor.blinking, CursorBlinking.Off)
      eq("thickness", c.cursor.thickness, 0.15)
      eq("blink interval", c.cursor.blinkIntervalMs, 750)
    }

  // ---- 設定: スキーマ

  private def configSchemaTests(): Unit =
    test("config: [font] normal / bold / italic / bold_italic and size") {
      val c = cfg(
        "[font]\nsize = 14\n[font.normal]\nfamily = \"Fira Code\"\nstyle = \"Retina\"\n[font.bold]\nstyle = \"Heavy\"\n[font.italic]\nfamily = \"Other\"\n[font.bold_italic]\nfamily = \"X\"\nstyle = \"Y\"\n"
      ).font
      eq("normal", c.normal, FontDesc("Fira Code", Some("Retina")))
      eq("bold: family inherited from normal", c.bold, FontDesc("Fira Code", Some("Heavy")))
      eq("italic: own family, default style", c.italic, FontDesc("Other", Some("Italic")))
      eq("bold_italic", c.boldItalic, FontDesc("X", Some("Y")))
      eq("size (integer accepted)", c.size, 14.0)
    }
    test("config: font family without a style, and bold/italic following the normal family") {
      val c = cfg("[font.normal]\nfamily = \"Iosevka\"\n").font
      eq("normal", c.normal, FontDesc("Iosevka", None))
      eq("bold", c.bold, FontDesc("Iosevka", Some("Bold")))
      eq("boldItalic", c.boldItalic, FontDesc("Iosevka", Some("Bold Italic")))
    }
    test("config: [colors] primary, normal, bright") {
      val c = cfg(
        "[colors.primary]\nbackground = \"#101010\"\nforeground = \"0xeeeeee\"\n[colors.normal]\nred = \"#ff0000\"\nwhite = \"#fafafa\"\n[colors.bright]\nblack = \"#222222\"\n"
      ).colors
      eq("background", c.background, 0x101010)
      eq("foreground", c.foreground, 0xeeeeee)
      eq("normal red", c.normal(1), 0xff0000)
      eq("normal white", c.normal(7), 0xfafafa)
      eq("normal black untouched", c.normal(0), 0x181818)
      eq("bright black", c.bright(0), 0x222222)
      eq("bright red untouched", c.bright(1), 0xc55555)
    }
    test("config: [colors] cursor and selection (RGB or Cell*)") {
      val c = cfg("[colors.cursor]\ntext = \"#000000\"\ncursor = \"#ff00ff\"\n[colors.selection]\ntext = \"CellForeground\"\nbackground = \"#334455\"\n").colors
      eq("cursor text", c.cursorText, Rgb(0))
      eq("cursor", c.cursorColor, Rgb(0xff00ff))
      eq("selection text", c.selectionText, CellForeground)
      eq("selection background", c.selectionBackground, Rgb(0x334455))
    }
    test("config: [colors] indexed_colors and bold-with-bright") {
      val c = cfg("[colors]\ndraw_bold_text_with_bright_colors = true\n[[colors.indexed_colors]]\nindex = 16\ncolor = \"#d65d0e\"\n[[colors.indexed_colors]]\nindex = 255\ncolor = \"0x010203\"\n").colors
      eq("indexed", c.indexed, Map(16 -> 0xd65d0e, 255 -> 0x010203))
      eq("bright", c.drawBoldTextWithBrightColors, true)
    }
    test("config: an invalid color warns and keeps the default") {
      val l = loaded("[colors.primary]\nbackground = \"red\"\nforeground = \"#12345\"\n")
      eq("background", l.config.colors.background, 0x181818)
      eq("foreground", l.config.colors.foreground, 0xd8d8d8)
      eq("warnings", l.warnings.length, 2)
      yes("mentions the key", l.warnings.exists(_.contains("colors.primary.background")))
    }
    test("config: [window] dimensions, padding, title; dynamic_title and opacity are parsed; decorations is read silently") {
      val l = loaded("[window]\ntitle = \"My Term\"\ndecorations = \"None\"\ndimensions = { columns = 120, lines = 40 }\npadding = { x = 6, y = 4 }\nopacity = 0.9\ndynamic_title = false\n")
      val w = l.config.window
      eq("dims", (w.columns, w.lines), (120, 40))
      eq("padding", (w.paddingX, w.paddingY), (6, 4))
      eq("title", w.title, "My Term")
      eq("dynamic_title", w.dynamicTitle, false)
      eq("opacity", w.opacity, 0.9f)
      eq("no warnings", l.warnings, Vector())
    }
    test("title: OSC 0/2 title decides the window title unless dynamic_title = false; control chars are dropped") {
      val on = cfg("")
      val off = cfg("[window]\ndynamic_title = false\n")
      eq("default on", on.window.dynamicTitle, true)
      eq("none", Apply.windowTitle(on, "Fluorite", None), "Fluorite")
      eq("osc", Apply.windowTitle(on, "Fluorite", Some("vim: a.txt")), "vim: a.txt")
      eq("controls stripped", Apply.windowTitle(on, "Fluorite", Some("a\u001b]0;b\u0007c\u0085d\u007f")), "a]0;bcd")
      eq("empty falls back", Apply.windowTitle(on, "Fluorite", Some("")), "Fluorite")
      eq("only controls falls back", Apply.windowTitle(on, "Fluorite", Some("\u0007")), "Fluorite")
      eq("cli/config title is the base", Apply.windowTitle(on, "Mine", None), "Mine")
      eq("off ignores osc", Apply.windowTitle(off, "Fluorite", Some("vim")), "Fluorite")
      eq("japanese", Apply.windowTitle(on, "Fluorite", Some("日本語 ✓")), "日本語 ✓")
    }
    test("config: [window.dimensions] as a table header works the same as inline") {
      val w = cfg("[window.dimensions]\ncolumns = 90\nlines = 25\n").window
      eq("dims", (w.columns, w.lines), (90, 25))
    }
    test("config: [scrolling] history and multiplier, clamped to alacritty's range") {
      eq("normal", cfg("[scrolling]\nhistory = 5000\nmultiplier = 5\n").scrolling, ScrollingConfig(5000, 5))
      val big = loaded("[scrolling]\nhistory = 999999\n")
      eq("clamped", big.config.scrolling.history, 100000)
      yes("warned", big.warnings.exists(_.contains("scrolling.history")))
      eq("negative", cfg("[scrolling]\nhistory = -5\n").scrolling.history, 0)
      eq("zero", cfg("[scrolling]\nhistory = 0\n").scrolling.history, 0)
    }
    test("config: [cursor] style table (shape + blinking) and thickness") {
      val l = loaded("[cursor]\nthickness = 0.4\nunfocused_hollow = false\nblink_interval = 500\n[cursor.style]\nshape = \"Beam\"\nblinking = \"Always\"\n")
      eq("unfocused_hollow is read silently", l.warnings, Vector())
      val c = l.config.cursor
      eq("unfocused_hollow = false", c.unfocusedHollow, false)
      eq("unfocused_hollow defaults to true (alacritty)", loaded("").config.cursor.unfocusedHollow, true)
      eq("shape", c.shape, CursorShape.Beam)
      eq("blinking", c.blinking, CursorBlinking.Always)
      eq("blinks", c.blinking.blinks, true)
      eq("thickness", c.thickness, 0.4)
      eq("interval", c.blinkIntervalMs, 500)
    }
    test("config: [cursor] style as a plain string, case-insensitive, and every shape") {
      eq("Underline", cfg("[cursor]\nstyle = \"Underline\"\n").cursor.shape, CursorShape.Underline)
      eq("lowercase beam", cfg("[cursor.style]\nshape = \"beam\"\n").cursor.shape, CursorShape.Beam)
      eq("block", cfg("[cursor.style]\nshape = \"BLOCK\"\n").cursor.shape, CursorShape.Block)
      eq("blinking On", cfg("[cursor.style]\nblinking = \"On\"\n").cursor.blinking, CursorBlinking.On)
      eq("blinking Never is not blinking", cfg("[cursor.style]\nblinking = \"Never\"\n").cursor.blinking.blinks, false)
    }
    test("config: unknown cursor shape warns and keeps Block; thickness is clamped to 0..1") {
      val l = loaded("[cursor.style]\nshape = \"Star\"\n[cursor]\nthickness = 3.5\n")
      eq("shape", l.config.cursor.shape, CursorShape.Block)
      eq("thickness", l.config.cursor.thickness, 1.0)
      yes("warned", l.warnings.exists(_.contains("Star")))
    }
    test("config: [keyboard] bindings are parsed and kept (chars, action, command)") {
      val c = cfg(
        "[[keyboard.bindings]]\nkey = \"N\"\nmods = \"Control|Shift\"\naction = \"SpawnNewInstance\"\n[[keyboard.bindings]]\nkey = \"Home\"\nmode = \"AppCursor\"\nchars = \"\\u001bOH\"\n[[keyboard.bindings]]\nkey = \"P\"\nmods = \"Alt\"\ncommand = { program = \"notify-send\", args = [\"hi\", \"there\"] }\n"
      )
      val b = c.keyboardBindings
      eq("count", b.length, 3)
      eq("action", b(0), KeyBinding("N", "Control|Shift", "", Some("SpawnNewInstance"), None, None, Vector()))
      eq("chars", b(1), KeyBinding("Home", "", "AppCursor", None, Some("\u001bOH"), None, Vector()))
      eq("command", b(2), KeyBinding("P", "Alt", "", None, None, Some("notify-send"), Vector("hi", "there")))
    }
    test("config: a keyboard binding without a key is skipped with a warning") {
      val l = loaded("[[keyboard.bindings]]\nmods = \"Control\"\naction = \"Copy\"\n")
      eq("bindings", l.config.keyboardBindings, Vector())
      yes("warned", l.warnings.exists(_.contains("without 'key'")))
    }
    test("config: shell as a string or a table, env, general.working_directory") {
      eq("string", cfg("shell = \"/bin/zsh\"\n").shell, Some(ShellConfig("/bin/zsh")))
      eq("table", cfg("[shell]\nprogram = \"/usr/bin/fish\"\nargs = [\"-l\", \"--private\"]\n").shell, Some(ShellConfig("/usr/bin/fish", Vector("-l", "--private"))))
      eq("env", cfg("[env]\nTERM = \"xterm-256color\"\nFOO = \"bar\"\n").env, Map("TERM" -> "xterm-256color", "FOO" -> "bar"))
      eq("cwd", cfg("[general]\nworking_directory = \"/tmp\"\n").workingDirectory, Some("/tmp"))
    }
    test("config: unknown keys only warn; everything else still applies") {
      val l = loaded("bogus = 1\n[font]\nsize = 9\nweird = true\n[window]\nnope = \"x\"\ntitle = \"T\"\n")
      eq("size applied", l.config.font.size, 9.0)
      eq("title applied", l.config.window.title, "T")
      eq("warnings", l.warnings.toSet, Set("unknown key 'bogus' (ignored)", "unknown key 'font.weird' (ignored)", "unknown key 'window.nope' (ignored)"))
    }
    test("config: sections alacritty has but Fluorite does not use yet are accepted silently") {
      val l = loaded("[mouse]\nhide_when_typing = true\n[[hints.enabled]]\nregex = \"x\"\n[bell]\nduration = 0\n[selection]\nsave_to_clipboard = true\n[terminal]\nosc52 = \"CopyPaste\"\n[debug]\nlog_level = \"Warn\"\n[window]\nopacity = 0.8\nblur = true\nstartup_mode = \"Maximized\"\n[font]\nbuiltin_box_drawing = true\n[general]\nlive_config_reload = false\n")
      eq("warnings", l.warnings, Vector())
    }
    test("config: a value of the wrong type warns and the default stays") {
      val l = loaded("[font]\nsize = \"big\"\n[scrolling]\nhistory = \"lots\"\n[window]\ntitle = 5\n")
      eq("size", l.config.font.size, 11.25)
      eq("history", l.config.scrolling.history, 10000)
      eq("title", l.config.window.title, "Fluorite")
      eq("warnings", l.warnings.length, 3)
    }
    test("config: a non-positive font size warns and keeps the default") {
      val l = loaded("[font]\nsize = 0\n")
      eq("size", l.config.font.size, 11.25)
      yes("warned", l.warnings.nonEmpty)
    }
    test("config: a TOML syntax error is reported with file name and line") {
      Config.parse("[font]\nsize = 12\nsize = 13\n", None, "my.toml") match
        case Left(m) =>
          yes(s"message '$m'", m.startsWith("my.toml: line 3:"))
        case Right(_) => throw new Fail("expected an error")
    }
    test("config: default search paths prefer fluorite.toml, then alacritty's locations") {
      eq("paths", Config.defaultPaths(Map("HOME" -> "/h", "XDG_CONFIG_HOME" -> "/x")),
        Vector("/x/fluorite/fluorite.toml", "/x/alacritty/alacritty.toml", "/h/.alacritty.toml", "/etc/alacritty/alacritty.toml"))
      eq("XDG falls back to ~/.config", Config.defaultPaths(Map("HOME" -> "/h")).head, "/h/.config/fluorite/fluorite.toml")
    }
    test("config: loading a missing file is an error that names the file") {
      yes("message", Config.load("/definitely/not/here.toml").left.exists(_.contains("/definitely/not/here.toml")))
    }

  // ---- 設定: import

  private def configImportTests(): Unit =
    test("import: values from an imported file are inherited") {
      val l = loaded("general.import = [\"theme.toml\"]\n", Map("/cfg/theme.toml" -> "[colors.primary]\nbackground = \"#000011\"\n"))
      eq("bg", l.config.colors.background, 0x000011)
      eq("warnings", l.warnings, Vector())
    }
    test("import: the old top-level `import` form works too") {
      val l = loaded("import = [\"theme.toml\"]\n", Map("/cfg/theme.toml" -> "[scrolling]\nhistory = 77\n"))
      eq("history", l.config.scrolling.history, 77)
    }
    test("import: the importing file overrides the imported one, which fills the gaps") {
      val l = loaded(
        "[general]\nimport = [\"base.toml\"]\n[font]\nsize = 20\n",
        Map("/cfg/base.toml" -> "[font]\nsize = 8\n[font.normal]\nfamily = \"Base Mono\"\n"),
      )
      eq("size from the importer", l.config.font.size, 20.0)
      eq("family from the import", l.config.font.normal.family, "Base Mono")
    }
    test("import: later imports override earlier ones") {
      val l = loaded(
        "import = [\"a.toml\", \"b.toml\"]\n",
        Map("/cfg/a.toml" -> "[scrolling]\nhistory = 1\nmultiplier = 9\n", "/cfg/b.toml" -> "[scrolling]\nhistory = 2\n"),
      )
      eq("history from b", l.config.scrolling.history, 2)
      eq("multiplier from a", l.config.scrolling.multiplier, 9)
    }
    test("import: relative paths resolve against the importing file, nested too") {
      val l = loaded(
        "import = [\"themes/dark.toml\"]\n",
        Map(
          "/cfg/themes/dark.toml" -> "import = [\"palette.toml\"]\n[window]\ntitle = \"dark\"\n",
          "/cfg/themes/palette.toml" -> "[colors.primary]\nforeground = \"#abcdef\"\n",
          "/cfg/palette.toml" -> "[colors.primary]\nforeground = \"#000000\"\n",
        ),
      )
      eq("title", l.config.window.title, "dark")
      eq("palette relative to themes/", l.config.colors.foreground, 0xabcdef)
    }
    test("import: absolute paths are used as they are") {
      val l = loaded("import = [\"/etc/x/theme.toml\"]\n", Map("/etc/x/theme.toml" -> "[scrolling]\nhistory = 3\n"))
      eq("history", l.config.scrolling.history, 3)
    }
    test("import: a missing file only warns") {
      val l = loaded("import = [\"nope.toml\"]\n[scrolling]\nhistory = 4\n")
      eq("history", l.config.scrolling.history, 4)
      yes("warned", l.warnings.exists(w => w.contains("nope.toml") && w.contains("skipped")))
    }
    test("import: a syntax error in an imported file warns with its line and skips only that file") {
      val l = loaded("import = [\"bad.toml\", \"good.toml\"]\n", Map("/cfg/bad.toml" -> "a = 1\na = 2\n", "/cfg/good.toml" -> "[scrolling]\nhistory = 6\n"))
      eq("good applied", l.config.scrolling.history, 6)
      yes("warned with line", l.warnings.exists(w => w.contains("/cfg/bad.toml") && w.contains("line 2")))
    }
    test("import: a cycle stops at the nesting limit instead of looping") {
      val l = loaded("import = [\"a.toml\"]\n", Map("/cfg/a.toml" -> "import = [\"b.toml\"]\n", "/cfg/b.toml" -> "import = [\"a.toml\"]\n"))
      yes("warned", l.warnings.exists(_.contains("nesting")))
    }
    test("import: arrays are replaced, not appended") {
      val l = loaded(
        "import = [\"k.toml\"]\n[[keyboard.bindings]]\nkey = \"B\"\naction = \"Paste\"\n",
        Map("/cfg/k.toml" -> "[[keyboard.bindings]]\nkey = \"A\"\naction = \"Copy\"\n[[keyboard.bindings]]\nkey = \"C\"\naction = \"Copy\"\n"),
      )
      eq("bindings", l.config.keyboardBindings.map(_.key), Vector("B"))
    }
    test("import: `import` itself never shows up as an unknown key") {
      eq("warnings", loaded("import = [\"a.toml\"]\n", Map("/cfg/a.toml" -> "")).warnings, Vector())
    }
    test("import: merge of tables is recursive and keeps untouched keys") {
      val a = Toml.parse("[t]\nx = 1\ny = 2\n[u]\nk = 1\n").toOption.get
      val b = Toml.parse("[t]\ny = 20\nz = 30\n").toOption.get
      eq("merged", Toml.toScala(Config.merge(a, b)), Map("t" -> Map("x" -> 1L, "y" -> 20L, "z" -> 30L), "u" -> Map("k" -> 1L)))
    }
    test("import: a real file on disk is read relative to the importing file") {
      val dir = java.nio.file.Files.createTempDirectory("fluorite-m5")
      try
        java.nio.file.Files.write(dir.resolve("theme.toml"), "[colors.primary]\nbackground = \"#0a0b0c\"\n".getBytes(UTF_8)): Unit
        java.nio.file.Files.write(dir.resolve("alacritty.toml"), "[general]\nimport = [\"theme.toml\"]\n[scrolling]\nhistory = 1234\n".getBytes(UTF_8)): Unit
        Config.load(dir.resolve("alacritty.toml").toString) match
          case Right(l) =>
            eq("bg", l.config.colors.background, 0x0a0b0c)
            eq("history", l.config.scrolling.history, 1234)
          case Left(e) => throw new Fail(e)
      finally
        java.nio.file.Files.deleteIfExists(dir.resolve("theme.toml")): Unit
        java.nio.file.Files.deleteIfExists(dir.resolve("alacritty.toml")): Unit
        java.nio.file.Files.deleteIfExists(dir): Unit
    }

  // ---- 設定: 実際の alacritty.toml の例

  private val draculaLike =
    """# Dracula-like theme with a custom font
      |[font]
      |size = 13.5
      |
      |[font.normal]
      |family = "JetBrainsMono Nerd Font"
      |style = "Regular"
      |
      |[window]
      |padding = { x = 8, y = 8 }
      |dimensions = { columns = 110, lines = 32 }
      |title = "dracula"
      |
      |[colors.primary]
      |background = "#282a36"
      |foreground = "#f8f8f2"
      |
      |[colors.cursor]
      |text = "#282a36"
      |cursor = "#f8f8f2"
      |
      |[colors.normal]
      |black   = "#000000"
      |red     = "#ff5555"
      |green   = "#50fa7b"
      |yellow  = "#f1fa8c"
      |blue    = "#bd93f9"
      |magenta = "#ff79c6"
      |cyan    = "#8be9fd"
      |white   = "#bfbfbf"
      |
      |[colors.bright]
      |black   = "#4d4d4d"
      |red     = "#ff6e67"
      |green   = "#5af78e"
      |yellow  = "#f4f99d"
      |blue    = "#caa9fa"
      |magenta = "#ff92d0"
      |cyan    = "#9aedfe"
      |white   = "#e6e6e6"
      |
      |[scrolling]
      |history = 50000
      |
      |[cursor]
      |style = { shape = "Beam", blinking = "On" }
      |""".stripMargin

  private val minimalLegacy =
    """# a typical minimal config
      |[window]
      |opacity = 0.95
      |decorations = "full"
      |
      |[font]
      |size = 10
      |
      |[cursor.style]
      |shape = "Underline"
      |
      |[[keyboard.bindings]]
      |key = "Return"
      |mods = "Shift"
      |chars = "\n"
      |
      |[shell]
      |program = "/bin/bash"
      |args = ["--login"]
      |""".stripMargin

  private def configExampleTests(): Unit =
    test("example: a Dracula-style theme gives exactly the expected Config") {
      val l = loaded(draculaLike)
      eq("warnings", l.warnings, Vector())
      val c = l.config
      eq("font", c.font.normal, FontDesc("JetBrainsMono Nerd Font", Some("Regular")))
      eq("size", c.font.size, 13.5)
      eq("padding", (c.window.paddingX, c.window.paddingY), (8, 8))
      eq("dims", (c.window.columns, c.window.lines), (110, 32))
      eq("bg/fg", (c.colors.background, c.colors.foreground), (0x282a36, 0xf8f8f2))
      eq("cursor", (c.colors.cursorText, c.colors.cursorColor), (Rgb(0x282a36), Rgb(0xf8f8f2)))
      eq("normal", c.colors.normal, Vector(0x000000, 0xff5555, 0x50fa7b, 0xf1fa8c, 0xbd93f9, 0xff79c6, 0x8be9fd, 0xbfbfbf))
      eq("bright", c.colors.bright, Vector(0x4d4d4d, 0xff6e67, 0x5af78e, 0xf4f99d, 0xcaa9fa, 0xff92d0, 0x9aedfe, 0xe6e6e6))
      eq("history", c.scrolling.history, 50000)
      eq("cursor style", (c.cursor.shape, c.cursor.blinking), (CursorShape.Beam, CursorBlinking.On))
    }
    test("example: a minimal config keeps every unspecified value at its default") {
      val l = loaded(minimalLegacy)
      eq("warnings", l.warnings, Vector())
      val c = l.config
      eq("size", c.font.size, 10.0)
      eq("shape", c.cursor.shape, CursorShape.Underline)
      eq("shell", c.shell, Some(ShellConfig("/bin/bash", Vector("--login"))))
      eq("binding", c.keyboardBindings, Vector(KeyBinding("Return", "Shift", "", None, Some("\n"), None, Vector())))
      eq("colors default", c.colors, ColorsConfig())
      eq("history default", c.scrolling.history, 10000)
    }
    test("example: a theme file imported from the main config (the common split layout)") {
      val l = loaded(
        "[general]\nimport = [\"~/themes/x.toml\", \"local.toml\"]\n[font]\nsize = 12\n",
        Map("/cfg/local.toml" -> "[window]\ntitle = \"local\"\n"),
      )
      // ~ は HOME に展開される(このテストの reader には無いので読めず、警告になる)
      yes("import of ~/ is attempted", l.warnings.exists(_.contains("themes/x.toml")))
      eq("title from the readable import", l.config.window.title, "local")
      eq("size", l.config.font.size, 12.0)
    }

  // ---- CLI

  private def cli(args: String*): Either[String, Cli.Options] = Cli.parse(args.toArray)

  private def cliTests(): Unit =
    test("cli: no arguments give the defaults") {
      eq("options", cli(), Right(Cli.Options()))
    }
    test("cli: --config-file / -T / --working-directory take a value (also with =)") {
      eq("separate", cli("--config-file", "/a.toml", "-T", "Title", "--working-directory", "/tmp"),
        Right(Cli.Options(configFile = Some("/a.toml"), title = Some("Title"), workingDirectory = Some("/tmp"))))
      eq("equals", cli("--config-file=/b.toml", "--title=T2", "--working-directory=/x"),
        Right(Cli.Options(configFile = Some("/b.toml"), title = Some("T2"), workingDirectory = Some("/x"))))
    }
    test("cli: -e / --command takes everything after it") {
      eq("-e", cli("-T", "x", "-e", "vim", "-u", "NONE", "--title", "y").map(_.command), Right(Vector("vim", "-u", "NONE", "--title", "y")))
      eq("--command", cli("--command", "ls").map(_.command), Right(Vector("ls")))
      eq("title before -e still read", cli("-T", "x", "-e", "ls").map(_.title), Right(Some("x")))
    }
    test("cli: unknown options and stray arguments are errors") {
      yes("unknown", cli("--bogus").left.exists(_.contains("unknown option '--bogus'")))
      yes("unknown short", cli("-z").isLeft)
      yes("stray", cli("whatever").left.exists(_.contains("unexpected argument")))
    }
    test("cli: missing values are errors") {
      yes("--config-file", cli("--config-file").left.exists(_.contains("requires a value")))
      yes("-T", cli("-T").isLeft)
      yes("-e", cli("-e").left.exists(_.contains("requires a command")))
    }
    test("cli: --selftest / --smoke / --help / --version (--relay was removed)") {
      eq("selftest", cli("--selftest").map(_.selftest), Right(true))
      yes("relay removed", cli("--relay").isLeft)
      eq("smoke", cli("--smoke").map(_.smoke), Right(true))
      eq("help", cli("-h").map(_.help), Right(true))
      eq("help long", cli("--help").map(_.help), Right(true))
      eq("version", cli("-V").map(_.version), Right(true))
      eq("version long", cli("--version").map(_.version), Right(true))
    }
    test("cli: the usage text mentions every v0.1 option") {
      for o <- Seq("--config-file", "--title", "--working-directory", "--command", "--selftest", "--help") do
        yes(o, Cli.Usage.contains(o))
    }

  // ---- PTY への -e / --working-directory

  /** pty から marker が出るまで読む。出たら出力全体、時間切れなら None。 */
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

  private def ptyTests(): Unit =
    test("pty: -e runs the given command instead of the shell (PATH is searched)") {
      val pty = new Pty
      pty.open(80, 24, Vector("echo", "FLUORITE_M5_CMD_OK"))
      try yes("output", readUntil(pty, "FLUORITE_M5_CMD_OK", 10000).isDefined)
      finally
        pty.terminate()
        pty.close()
    }
    test("pty: -e passes its arguments through unchanged (spaces, quotes)") {
      val pty = new Pty
      pty.open(80, 24, Vector("printf", "%s|", "a b", "c\"d"))
      try
        val out = readUntil(pty, "c\"d|", 10000)
        yes("output", out.exists(_.contains("a b|c\"d|")))
      finally
        pty.terminate()
        pty.close()
    }
    test("pty: --working-directory starts the command in that directory") {
      val pty = new Pty
      pty.open(80, 24, Vector("pwd"), Some("/tmp"))
      try yes("pwd", readUntil(pty, "/tmp\r\n", 10000).isDefined)
      finally
        pty.terminate()
        pty.close()
    }
    test("pty: the cwd resolved from --working-directory / config reaches the child (CLI wins over config)") {
      def cwdOf(args: Seq[String], c: Config): Option[String] = Apply.workingDirectory(Cli.parse(args.toArray).toOption.get, c)
      val withCfg = cfg("[general]\nworking_directory = \"/usr\"\n")
      eq("config only", cwdOf(Nil, withCfg), Some("/usr"))
      eq("cli wins", cwdOf(Seq("--working-directory", "/tmp"), withCfg), Some("/tmp"))
      eq("cli only", cwdOf(Seq("--working-directory=/tmp"), Config()), Some("/tmp"))
      eq("neither", cwdOf(Nil, Config()), None)
      for (args, c, want) <- Seq((Seq("--working-directory", "/tmp"), withCfg, "/tmp\r\n"), (Seq.empty[String], withCfg, "/usr\r\n")) do
        val pty = new Pty
        pty.open(80, 24, Vector("pwd"), cwdOf(args, c))
        try yes(s"pwd $want", readUntil(pty, want, 10000).isDefined)
        finally
          pty.terminate()
          pty.close()
    }
    test("pty: a working directory that does not exist makes the command fail, not hang") {
      val pty = new Pty
      pty.open(80, 24, Vector("echo", "SHOULD_NOT_RUN"), Some("/definitely/not/a/dir"))
      try
        val out = readUntil(pty, "SHOULD_NOT_RUN", 3000)
        yes("not run", out.isEmpty)
        yes("exited", pty.waitExit(5000) >= 0)
      finally
        pty.terminate()
        pty.close()
    }

  // ---- 適用(GL 不要)

  private var fontPath = ""

  private def newTerm(c: Config, cols: Int = 20, rows: Int = 5): (Grid, VtParser) =
    val g = Apply.newGrid(c, cols, rows)
    (g, new VtParser(g))

  private def feed(p: VtParser, s: String): Unit = p.advance(s.getBytes(UTF_8))

  private def applyTests(): Unit =
    test("apply: scrolling.history sets the Grid's scrollback limit") {
      eq("limit", Apply.newGrid(cfg("[scrolling]\nhistory = 1234\n"), 10, 3).scrollbackLimit, 1234)
      eq("default", Apply.newGrid(Config(), 10, 3).scrollbackLimit, 10000)
    }
    test("apply: the history limit really caps the scrollback") {
      val (g, p) = newTerm(cfg("[scrolling]\nhistory = 7\n"), 10, 3)
      for i <- 0 until 50 do feed(p, s"line $i\r\n")
      eq("history", g.historySize, 7)
      eq("newest history line", g.lineText(-1), "line 47")
    }
    test("apply: history = 0 disables scrollback") {
      val (g, p) = newTerm(cfg("[scrolling]\nhistory = 0\n"), 10, 3)
      for i <- 0 until 20 do feed(p, s"l$i\r\n")
      eq("history", g.historySize, 0)
    }
    test("apply: colors set the Grid's palette, foreground and background") {
      val (g, _) = newTerm(cfg("[colors.primary]\nbackground = \"#101112\"\nforeground = \"#a0a1a2\"\n[colors.normal]\nred = \"#ff0001\"\n[colors.bright]\nwhite = \"#fffffe\"\n"))
      eq("bg", g.dynamicColor(1), 0x101112)
      eq("fg", g.dynamicColor(0), 0xa0a1a2)
      eq("red", g.paletteColor(1), 0xff0001)
      eq("bright white", g.paletteColor(15), 0xfffffe)
      eq("black untouched", g.paletteColor(0), 0x181818)
      eq("cube untouched", g.paletteColor(196), 0xff0000)
    }
    test("apply: indexed_colors override palette entries above 15") {
      val (g, _) = newTerm(cfg("[[colors.indexed_colors]]\nindex = 17\ncolor = \"#010203\"\n"))
      eq("17", g.paletteColor(17), 0x010203)
      eq("18 untouched", g.paletteColor(18), Grid.defaultPalette(18))
    }
    test("apply: OSC 4 / 10 / 11 still override the configured colors, and their resets return to the config") {
      val (g, p) = newTerm(cfg("[colors.primary]\nbackground = \"#101112\"\nforeground = \"#a0a1a2\"\n[colors.normal]\nred = \"#ff0001\"\n"))
      feed(p, s"$E]4;1;#111111\u0007$E]11;#222222\u0007$E]10;#333333\u0007")
      eq("OSC 4", g.paletteColor(1), 0x111111)
      eq("OSC 11", g.dynamicColor(1), 0x222222)
      eq("OSC 10", g.dynamicColor(0), 0x333333)
      feed(p, s"$E]104;1\u0007$E]111\u0007$E]110\u0007")
      eq("OSC 104", g.paletteColor(1), 0xff0001)
      eq("OSC 111", g.dynamicColor(1), 0x101112)
      eq("OSC 110", g.dynamicColor(0), 0xa0a1a2)
    }
    test("apply: an OSC 4 query answers with the configured color") {
      val (g, p) = newTerm(cfg("[colors.normal]\nred = \"#102030\"\n"))
      var reply = ""
      g.onReply = b => reply = new String(b, UTF_8)
      feed(p, s"$E]4;1;?\u0007")
      eq("reply", reply, s"$E]4;1;rgb:1010/2020/3030\u0007")
    }
    test("apply: cursor.style sets the Grid's shape and blinking") {
      val (g, _) = newTerm(cfg("[cursor.style]\nshape = \"Beam\"\nblinking = \"On\"\n"))
      eq("shape", g.cursorShape, 2)
      eq("blinking", g.cursorBlinking, true)
      val (u, _) = newTerm(cfg("[cursor]\nstyle = \"Underline\"\n"))
      eq("underline", u.cursorShape, 1)
      eq("not blinking", u.cursorBlinking, false)
      eq("default is block", newTerm(Config())._1.cursorShape, 0)
    }
    test("apply: DECSCUSR changes the cursor, DECSCUSR 0 and RIS go back to the configured style") {
      val (g, p) = newTerm(cfg("[cursor.style]\nshape = \"Beam\"\n"))
      feed(p, s"$E[2 q")
      eq("block via DECSCUSR", g.cursorShape, 0)
      feed(p, s"$E[0 q")
      eq("DECSCUSR 0", g.cursorShape, 2)
      feed(p, s"$E[4 q${E}c")
      eq("RIS", g.cursorShape, 2)
    }
    test("apply: cursor colors from the config") {
      val (g, _) = newTerm(cfg("[colors.cursor]\ntext = \"#000000\"\ncursor = \"#ff00ff\"\n"))
      eq("cursor", g.cursorColorOverride, Some(0xff00ff))
      eq("text", g.cursorTextOverride, Some(0))
      val (d, p) = newTerm(Config())
      eq("default cursor follows the cell", d.cursorColorOverride, None)
      feed(p, s"$E]12;#123456\u0007")
      eq("OSC 12 wins", d.cursorColorOverride, Some(0x123456))
    }
    test("apply: font.size (pt) becomes pixels at 96 dpi") {
      eq("11.25pt", Apply.pixelSize(11.25), 15)
      eq("12pt", Apply.pixelSize(12.0), 16)
      eq("tiny", Apply.pixelSize(0.1), 1)
      eq("72dpi", Apply.pixelSize(12.0, 72.0), 12)
    }
    test("apply: fontconfig resolves all four fonts of the default config to existing files") {
      val r = resolveFonts(Config())
      for (n, v) <- Seq("normal" -> r.normal, "bold" -> r.bold, "italic" -> r.italic, "bold italic" -> r.boldItalic) do
        yes(s"$n resolved", v.isDefined)
        yes(s"$n exists", new java.io.File(v.get).exists())
    }
    test("apply: font.normal.family is resolved through fontconfig (an unknown family still gets a fallback)") {
      yes("known", resolveFonts(cfg("[font.normal]\nfamily = \"DejaVu Sans Mono\"\n")).normal.exists(_.contains("DejaVu")))
      yes("unknown falls back", resolveFonts(cfg("[font.normal]\nfamily = \"No Such Font Family 12345\"\n")).normal.isDefined)
    }
    test("apply: font.size changes the cell size") {
      val small = Font.open(fontPath, Apply.pixelSize(9.0)).toOption.get
      val big = Font.open(fontPath, Apply.pixelSize(27.0)).toOption.get
      try
        yes(s"width ${small.cellWidth} < ${big.cellWidth}", small.cellWidth < big.cellWidth)
        yes(s"height ${small.cellHeight} < ${big.cellHeight}", small.cellHeight < big.cellHeight)
        yes("about 3x", big.cellHeight >= small.cellHeight * 2)
      finally
        small.close()
        big.close()
    }
    test("apply: Apply.openFont opens the configured font at the configured size") {
      Apply.openFont(cfg("[font]\nsize = 18\n[font.normal]\nfamily = \"monospace\"\n")) match
        case Right(f) =>
          try eq("pixel size", f.pixelSize, 24)
          finally f.close()
        case Left(e) => throw new Fail(e)
    }
    test("apply: window dimensions and padding decide the window size; the grid size is derived back from it") {
      val f = Font.open(fontPath, 16).toOption.get
      try
        val c = cfg("[window]\ndimensions = { columns = 100, lines = 30 }\npadding = { x = 5, y = 7 }\n")
        val (w, h) = Apply.windowSize(c, f)
        eq("width", w, 100 * f.cellWidth + 10)
        eq("height", h, 30 * f.cellHeight + 14)
        eq("grid size", Apply.gridSize(c, f, w, h), (100, 30))
        eq("default size", Apply.windowSize(Config(), f), (800, 600))
        eq("default grid", Apply.gridSize(Config(), f, 800, 600), (800 / f.cellWidth, 600 / f.cellHeight))
        eq("a window too small still has one cell", Apply.gridSize(c, f, 3, 3), (1, 1))
      finally f.close()
    }

  // ---- 適用(オフスクリーン GL で描画して確かめる)

  private def glApplyTests(): Unit =
    final class Shot(c: Config, cols: Int, rows: Int):
      val font: Font = Font.open(fontPath, 16).toOption.get
      val grid: Grid = Apply.newGrid(c, cols, rows)
      private val parser = new VtParser(grid)
      val width: Int = cols * font.cellWidth + 2 * c.window.paddingX + 4
      val height: Int = rows * font.cellHeight + 2 * c.window.paddingY + 4
      val r: Renderer = Apply.newRenderer(c, font, width, height)
      private var pix = new Array[Byte](0)
      def feed(s: String): Shot =
        parser.advance(s.getBytes(UTF_8))
        this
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

    def withShot(c: Config, cols: Int = 12, rows: Int = 3)(body: Shot => Unit): Unit =
      val s = new Shot(c, cols, rows)
      try body(s)
      finally s.close()

    test("render: the configured background color clears the whole framebuffer (cells, padding, margins)") {
      withShot(cfg("[colors.primary]\nbackground = \"#102030\"\n[window]\npadding = { x = 6, y = 4 }\n")) { s =>
        s.feed(s"$E[?25l").draw()
        for (x, y) <- Seq((0, 0), (3, 2), (s.width - 1, s.height - 1), (s.width / 2, s.height / 2)) do eq(s"($x,$y)", s.px(x, y), 0x102030)
      }
    }
    test("render: configured palette colors are what SGR colors draw") {
      withShot(cfg("[colors.normal]\nred = \"#ff0000\"\nblue = \"#00ff00\"\n[colors.bright]\ngreen = \"#0000ff\"\n")) { s =>
        s.feed(s"$E[?25l$E[41m $E[44m $E[102m $E[0m").draw()
        val cw = s.font.cellWidth
        eq("red cell", s.px(1, 1), 0xff0000)
        eq("blue cell (configured as green)", s.px(cw + 1, 1), 0x00ff00)
        eq("bright green cell (configured as blue)", s.px(2 * cw + 1, 1), 0x0000ff)
      }
    }
    test("render: a configured foreground color draws the text") {
      withShot(cfg("[colors.primary]\nforeground = \"#ffee00\"\n")) { s =>
        s.feed(s"$E[?25lH").draw()
        var found = false
        for y <- 0 until s.font.cellHeight; x <- 0 until s.font.cellWidth do if s.px(x, y) == 0xffee00 then found = true
        yes("a pixel in the foreground color", found)
      }
    }
    test("render: indexed_colors are drawn for 256-color SGR") {
      withShot(cfg("[[colors.indexed_colors]]\nindex = 20\ncolor = \"#0a0b0c\"\n")) { s =>
        s.feed(s"$E[?25l$E[48;5;20m ").draw()
        eq("pixel", s.px(1, 1), 0x0a0b0c)
      }
    }
    test("render: window.padding offsets the grid") {
      withShot(cfg("[window]\npadding = { x = 6, y = 4 }\n"), 8, 2) { s =>
        s.feed(s"$E[?25l$E[41m ").draw()
        eq("inside the first cell", s.px(6 + 1, 4 + 1), Grid.defaultPalette(1))
        eq("left of the padding", s.px(5, 4 + 1), 0x181818)
        eq("above the padding", s.px(6 + 1, 3), 0x181818)
        eq("cell right edge", s.px(6 + s.font.cellWidth - 1, 4 + 1), Grid.defaultPalette(1))
        eq("just beyond the cell", s.px(6 + s.font.cellWidth, 4 + 1), 0x181818)
      }
    }
    test("render: cursor.thickness decides the beam width (cell width * thickness)") {
      withShot(cfg("[cursor]\nthickness = 0.5\n[cursor.style]\nshape = \"Beam\"\n"), 12, 2) { s =>
        s.feed("ab").draw()
        val cx = 2 * s.font.cellWidth
        val w = math.round(s.font.cellWidth * 0.5).toInt
        for x <- 0 until w do eq(s"bar x=$x", s.px(cx + x, 1), 0xd8d8d8)
        eq("just right of the bar", s.px(cx + w, 1), 0x181818)
      }
    }
    test("render: cursor.thickness decides the underline height (cell width * thickness, as alacritty)") {
      withShot(cfg("[cursor]\nthickness = 0.3\n[cursor.style]\nshape = \"Underline\"\n"), 12, 2) { s =>
        s.feed("ab").draw()
        val cx = 2 * s.font.cellWidth
        val h = math.round(s.font.cellWidth * 0.3).toInt
        for y <- 0 until h do eq(s"row ${s.font.cellHeight - 1 - y}", s.px(cx + 1, s.font.cellHeight - 1 - y), 0xd8d8d8)
        eq("above the bar", s.px(cx + 1, s.font.cellHeight - 1 - h), 0x181818)
      }
    }
    test("render: cursor.style.shape = Block draws a solid cell; Beam draws only the left edge") {
      withShot(cfg(""), 12, 2) { s =>
        s.feed("ab").draw()
        eq("block fills the cell", s.px(2 * s.font.cellWidth + s.font.cellWidth - 1, 1), 0xd8d8d8)
      }
      withShot(cfg("[cursor.style]\nshape = \"Beam\"\n"), 12, 2) { s =>
        s.feed("ab").draw()
        eq("beam leaves the right side clear", s.px(2 * s.font.cellWidth + s.font.cellWidth - 1, 1), 0x181818)
      }
    }
    test("render: the configured cursor color is used for the block cursor") {
      withShot(cfg("[colors.cursor]\ncursor = \"#ff00ff\"\n"), 12, 2) { s =>
        s.feed("ab").draw()
        eq("cursor cell", s.px(2 * s.font.cellWidth + 1, 1), 0xff00ff)
      }
    }
    test("render: draw_bold_text_with_bright_colors brightens bold standard colors only when enabled") {
      withShot(cfg("[colors]\ndraw_bold_text_with_bright_colors = true\n"), 12, 2) { s =>
        s.feed(s"$E[?25l$E[1;31;41m ").draw() // 太字の赤 + 赤背景のセル。文字は空白なので背景だけ
        eq("background is not brightened", s.px(1, 1), Grid.defaultPalette(1))
      }
    }
    test("render: OSC 4 on top of a configured palette is drawn on the next frame") {
      withShot(cfg("[colors.normal]\nred = \"#ff0000\"\n"), 12, 2) { s =>
        s.feed(s"$E[?25l$E[41m ").draw()
        eq("configured", s.px(1, 1), 0xff0000)
        s.feed(s"$E]4;1;#00ff00\u0007").draw()
        eq("overridden", s.px(1, 1), 0x00ff00)
        s.feed(s"$E]104;1\u0007").draw()
        eq("back to the config", s.px(1, 1), 0xff0000)
      }
    }

  // ------------------------------------------------------------------ 実行

  /** 全テストを実行し、PASS/FAIL を out に流す。全部通れば true。 */
  def run(out: String => Unit): Boolean =
    define()
    sys.env.get("FLUORITE_TEST_FONT").filter(_.nonEmpty).orElse(Font.resolve("monospace")) match
      case None =>
        out("FAIL: M5 config: no test font (set FLUORITE_TEST_FONT or install a monospace font for fontconfig)")
        return false
      case Some(p) => fontPath = p
    val egl = EglC.open()
    if egl.nonEmpty then out(s"FAIL: M5 config: offscreen EGL/GL 3.3 context unavailable: $egl")
    var failed = if egl.isEmpty then 0 else 1
    var ran = 0
    try
      for (name, body) <- tests do
        if egl.nonEmpty && name.startsWith("render:") then () // 理由は上で報告済み
        else
          ran += 1
          try body()
          catch
            case f: Fail =>
              failed += 1
              out(s"FAIL: M5 $name: ${f.getMessage}")
            case e: Throwable =>
              failed += 1
              out(s"FAIL: M5 $name: unexpected ${e.getClass.getName}: ${e.getMessage} @ ${e.getStackTrace.take(5).mkString(" < ")}")
    finally EglC.close()
    if failed == 0 then
      out(s"PASS: M5 config: ${tests.size} cases")
      true
    else
      out(s"FAIL: M5 config: $failed failure(s), $ran of ${tests.size} cases run")
      false
