package fluorite.app

import fluorite.c.{CpuC, EglC}
import fluorite.core.*
import fluorite.render.{Font, Renderer}

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import scala.collection.mutable.ArrayBuffer

/**
 * M9 のテスト(`--selftest` から実行): `--dump` の決定論性、フォーカス報告、実行時のフォントサイズ変更、太字・斜体の face、
 * カーソルの点滅、設定の env の子プロセスへの反映、OSC 8 のクリック。
 */
object ParitySelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private val E = "\u001b"

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  private val C = Mods.Control

  test("pacer: interval follows the frame cost, clamped to [min, max]") {
    val p = new FramePacer(8, 32)
    eq("before any frame", p.adaptiveMs, 8)
    for _ <- 0 until 20 do p.observe(1.0)
    eq("cheap frames stay at the floor", p.adaptiveMs, 8)
    for _ <- 0 until 40 do p.observe(9.0)
    yes(s"costly frames raise it (${p.adaptiveMs})", p.adaptiveMs >= 16 && p.adaptiveMs <= 19)
    for _ <- 0 until 40 do p.observe(100.0)
    eq("clamped at the ceiling", p.adaptiveMs, 32)
    for _ <- 0 until 80 do p.observe(1.0)
    eq("comes back down", p.adaptiveMs, 8)
  }
  test("pacer: a large output backlog weakens the interval; min 0 disables pacing") {
    val p = new FramePacer(8, 32)
    for _ <- 0 until 40 do p.observe(10.0)
    yes("adaptive", p.intervalMs(1000) > 8)
    eq("backlog weakens to the floor", p.intervalMs(2L << 20), 8)
    eq("recovers when the backlog clears", p.intervalMs(1000), p.adaptiveMs)
    val off = new FramePacer(0, 32)
    off.observe(50.0)
    eq("disabled", off.intervalMs(0), 0)
    eq("disabled with backlog", off.intervalMs(5L << 20), 0)
  }

  private def show(s: String): String = s.replace(E, "\\e")

  private def dump(text: String, cols: Int = 20, rows: Int = 5): String = Dump.of(text.getBytes(UTF_8), cols, rows)

  private final class Rig(cols: Int, rows: Int):
    val written = new java.io.ByteArrayOutputStream
    val clip = new MemoryClipboard
    val grid = new Grid(cols, rows, 100)
    val s = new Session(grid, b => written.write(b, 0, b.length), clip, Osc52Mode.CopyPaste, KeyBindings.default, Geometry(10, 20, 0, 0), 3, () => 0L)
    val input: InputHandler = s.input
    val opened = ArrayBuffer.empty[String]
    input.opener = u => opened += u
    def out: String = show(new String(written.toByteArray, UTF_8))
    def reset(): Unit = written.reset()
    def feed(t: String): Rig =
      s.feed(t)
      this
    /** セル (col, row) の中央をクリックして離す。 */
    def click(col: Int, row: Int, mods: Int = 0): Unit =
      input.cursorPos(col * 10 + 5, row * 20 + 10)
      input.mouseButton(0, 1, mods)
      input.mouseButton(0, 0, mods)

  // 上の pacer のテストはオブジェクトの初期化時に登録されるので、tests.isEmpty では「定義済みか」を判定できない
  private var defined = false

  private def define(): Unit =
    if !defined then
      defined = true
      dumpTests()
      focusTests()
      fontSizeTests()
      faceTests()
      blinkTests()
      envTests()
      hyperlinkTests()
      glTests()

  // ---- --dump

  private def dumpTests(): Unit =
    test("dump: the same input gives the same dump twice (deterministic)") {
      val script = s"ls\r\n$E[31mred$E[0m plain\r\n$E[1;4mbold$E[0m\r\n日本語\r\n$E[?1049h$E[HALT"
      eq("twice", dump(script), dump(script))
    }
    test("dump: feeding byte by byte or in one piece gives the same dump") {
      val script = s"a\r\n$E[32mb$E[0m\r\n$E[2;3Hxyz$E]0;title\u0007$E[?2004h"
      val g = new Grid(20, 5, 1000)
      val p = new VtParser(g)
      val replies = ArrayBuffer.empty[Array[Byte]]
      g.onReply = b => replies += b
      script.getBytes(UTF_8).foreach(b => p.advance(Array(b)))
      eq("same", Dump.render(g, replies.toSeq), dump(script))
    }
    test("dump: different input gives a different dump") {
      yes("differs", dump("abc") != dump("abd"))
    }
    test("dump: header lines show the size, the cursor and the screen") {
      val d = dump("ab\r\ncd", 12, 4)
      yes("version", d.startsWith("# fluorite dump v1\n"))
      yes("size", d.contains("\nsize: 12x4\n"))
      yes("cursor", d.contains("\ncursor: x=2 y=1 "))
      yes("rows", d.contains("\ns000 | ab\n") && d.contains("\ns001 | cd\n"))
    }
    test("dump: the scrollback is listed oldest first") {
      val d = dump("l1\r\nl2\r\nl3\r\nl4\r\nl5", 10, 3)
      yes("history count", d.contains("history=2"))
      yes("order", d.indexOf("h00002 | l1") >= 0 && d.indexOf("h00002 | l1") < d.indexOf("h00001 | l2"))
      yes("screen", d.contains("s000 | l3") && d.contains("s002 | l5"))
    }
    test("dump: colors and attributes appear as runs") {
      val d = dump(s"$E[31mab$E[0m c$E[1;38;2;1;2;3md$E[0m")
      yes("indexed red", d.contains("s000 [0-1 fg=i1 bg=-]"))
      yes("bold truecolor", d.contains("[4-4 fg=#010203 bg=- bold]"))
    }
    test("dump: terminal modes, mouse modes, kitty flags and the sync depth are included") {
      val d = dump(s"$E[?1h$E[?2004h$E[?1004h$E[?1000h$E[?1006h$E[>5u$E[?2026h")
      yes("appCursor", d.contains("appCursor=true"))
      yes("bracketed", d.contains("bracketedPaste=true"))
      yes("focus", d.contains("focus=true"))
      yes("click and sgr", d.contains("click=true") && d.contains("sgr=true"))
      yes("kitty", d.contains("kitty: flags=5 stack=[5]"))
      yes("sync", d.contains("sync: depth=1"))
    }
    test("dump: replies the terminal sent (DSR, DA) are recorded and control bytes are escaped") {
      val d = dump(s"$E[5n$E[6n")
      yes("two replies", d.contains("replies: 2"))
      yes("ok report", d.contains("  \\x1b[0n"))
      yes("cursor report", d.contains("  \\x1b[1;1R"))
    }
    test("dump: the title, the alternate screen flag and the scroll region are included") {
      val d = dump(s"$E]2;my title\u0007$E[2;4r$E[?1049h")
      yes("title", d.contains("title: my title"))
      yes("alt", d.contains("screen: alt"))
      yes("region", d.contains("region=1..3"))
    }
    test("dump: the bell count is included") {
      yes("bell", dump("a\u0007\u0007").contains("bell=2"))
    }
    test("dump: wide characters take one entry per character in the text") {
      yes("wide", dump("日本語", 10, 2).contains("s000 | 日本語"))
    }
    test("dump: a sequence split across two writes is the same as one write") {
      val a = "x$E[31"
      val g = new Grid(20, 5, 100)
      val p = new VtParser(g)
      p.advance(s"x$E[3".getBytes(UTF_8))
      p.advance(s"1my$E[0m".getBytes(UTF_8))
      eq("split", Dump.render(g), dump(s"x$E[31my$E[0m"))
      yes("unused", a.nonEmpty)
    }
    test("dump: the command line understands --dump, a file, and --size") {
      val o = Cli.parse(Array("--dump", "in.txt", "--size", "40x10")).toOption.get
      eq("flags", (o.dump, o.dumpFile, o.dumpCols, o.dumpRows), (true, Some("in.txt"), 40, 10))
      yes("bad size", Cli.parse(Array("--dump", "--size", "40")).isLeft)
      yes("bad number", Cli.parse(Array("--dump", "--size", "0x10")).isLeft)
      eq("stdin", Cli.parse(Array("--dump")).toOption.get.dumpFile, None)
    }
    test("dump: the version is 0.1.2 (requires AVX2+FMA) and --bench is accepted") {
      eq("version", Cli.Version, "fluorite 0.1.2 (requires AVX2+FMA)")
      yes("bench", Cli.parse(Array("--bench")).toOption.exists(_.bench))
    }
    // 陰性(AVX2 / FMA の無い CPU が起動時に exit 2 すること)は、そういう機が無いので、机上で確かめた(c/fluorite_cpu.cpp の constructor)
    test("cpu: this machine has AVX2+FMA, which the build requires (M23)") {
      yes("avx2+fma", CpuC.hasAvx2Fma)
    }

  // ---- フォーカス報告

  private def focusTests(): Unit =
    test("focus: with mode 1004 gaining and losing focus send CSI I and CSI O") {
      val r = new Rig(20, 4)
      r.feed(s"$E[?1004h")
      r.input.focusEvent(false)
      r.input.focusEvent(true)
      eq("sequences", r.out, "\\e[O\\e[I")
    }
    test("focus: without mode 1004 nothing is sent") {
      val r = new Rig(20, 4)
      r.input.focusEvent(false)
      r.input.focusEvent(true)
      eq("nothing", r.out, "")
    }
    test("focus: ?1004l turns the reports off again") {
      val r = new Rig(20, 4)
      r.feed(s"$E[?1004h$E[?1004l")
      r.input.focusEvent(false)
      eq("nothing", r.out, "")
    }
    test("focus: RIS turns the reports off") {
      val r = new Rig(20, 4)
      r.feed(s"$E[?1004h${E}c")
      r.input.focusEvent(false)
      eq("nothing", r.out, "")
    }
    test("focus: the handler remembers whether the window has focus") {
      val r = new Rig(20, 4)
      eq("initial", r.input.focused, true)
      r.input.focusEvent(false)
      eq("lost", r.input.focused, false)
      r.input.focusEvent(true)
      eq("gained", r.input.focused, true)
    }

  // ---- フォントサイズ

  private def fontSizeTests(): Unit =
    test("font size: +1 and -1 move by one point and 0 goes back to the configured size") {
      eq("up", Apply.nextFontSize(11.25, 1, 11.25), 12.25)
      eq("down", Apply.nextFontSize(11.25, -1, 11.25), 10.25)
      eq("reset", Apply.nextFontSize(15.0, 0, 11.25), 11.25)
    }
    test("font size: the size never goes below 1 pt or above 128 pt") {
      eq("min", Apply.nextFontSize(1.5, -1, 11.25), 1.0)
      eq("stays", Apply.nextFontSize(1.0, -1, 11.25), 1.0)
      eq("max", Apply.nextFontSize(128.0, 1, 11.25), 128.0)
    }
    test("font size: the default bindings (Ctrl+=, Ctrl+-, Ctrl+0) ask for a change and send nothing to the app") {
      val r = new Rig(20, 4)
      val asked = ArrayBuffer.empty[Int]
      r.input.onFontSize = Some(d => asked += d)
      r.input.keyEvent(61, 1, C): Unit // =
      r.input.keyEvent(45, 1, C): Unit // -
      r.input.keyEvent(48, 1, C): Unit // 0
      eq("requests", asked.toVector, Vector(1, -1, 0))
      eq("nothing sent", r.out, "")
    }
    test("font size: the actions can be called directly (config bindings use them too)") {
      val r = new Rig(20, 4)
      val asked = ArrayBuffer.empty[Int]
      r.input.onFontSize = Some(d => asked += d)
      r.input.exec(Action.IncreaseFontSize)
      r.input.exec(Action.DecreaseFontSize)
      r.input.exec(Action.ResetFontSize)
      eq("requests", asked.toVector, Vector(1, -1, 0))
    }
    test("font size: a bigger size gives bigger cells and fewer columns and rows in the same window") {
      val small = Apply.openFont(Config().copy(font = Config().font.copy(size = 10.0))).toOption.get
      val big = Apply.openFont(Config().copy(font = Config().font.copy(size = 16.0))).toOption.get
      try
        yes("width", big.cellWidth > small.cellWidth)
        yes("height", big.cellHeight > small.cellHeight)
        val (c1, r1) = Apply.gridSize(Config(), small, 800, 600)
        val (c2, r2) = Apply.gridSize(Config(), big, 800, 600)
        yes("fewer columns", c2 < c1)
        yes("fewer rows", r2 < r1)
      finally
        small.close()
        big.close()
    }
    test("font size: a size change reflows the text (the session resizes the grid)") {
      val r = new Rig(40, 4)
      r.feed("0123456789012345678901234567890123456789")
      val resized = ArrayBuffer.empty[(Int, Int)]
      r.s.onResize = (c, rr) => resized += ((c, rr))
      yes("changed", r.s.resize(20, 4))
      eq("notified", resized.toVector, Vector((20, 4)))
      eq("wrapped", r.grid.lineText(1), "01234567890123456789")
    }

  // ---- 太字・斜体

  private def faceTests(): Unit =
    def regular: String = Font.resolve("monospace").get
    def styled(style: String): Option[String] = Font.resolve("monospace", Some(style)).filter(_ != regular)

    test("faces: fontconfig finds a separate bold and italic file by weight / slant") {
      eq("bold differs", styled("Bold").isDefined, true)
      eq("italic differs (Oblique counts)", styled("Italic").isDefined, true)
      eq("bold italic differs", styled("Bold Italic").isDefined, true)
      yes("bold italic is its own file", styled("Bold Italic") != styled("Bold") && styled("Bold Italic") != styled("Italic"))
    }
    test("faces: a font opened with bold and italic faces reports them") {
      val f = Font.open(regular, 16, Nil, Map(1 -> styled("Bold").get, 2 -> styled("Italic").get)).toOption.get
      try
        eq("bold", f.hasVariant(1), true)
        eq("italic", f.hasVariant(2), true)
        eq("bold italic not given", f.hasVariant(3), false)
      finally f.close()
    }
    test("faces: bold glyphs are different bitmaps from regular glyphs") {
      val f = Font.open(regular, 16, Nil, Map(1 -> styled("Bold").get)).toOption.get
      try
        yes("A", !java.util.Arrays.equals(f.rasterize('A'.toInt, 1, 0), f.rasterize('A'.toInt, 1, 1)))
        yes("bold has more ink", f.rasterize('A'.toInt, 1, 1).map(_ & 0xff).sum > f.rasterize('A'.toInt, 1, 0).map(_ & 0xff).sum)
      finally f.close()
    }
    test("faces: italic glyphs are different bitmaps from regular glyphs") {
      val f = Font.open(regular, 16, Nil, Map(2 -> styled("Italic").get)).toOption.get
      try yes("H", !java.util.Arrays.equals(f.rasterize('H'.toInt, 1, 0), f.rasterize('H'.toInt, 1, 2)))
      finally f.close()
    }
    test("faces: bold italic is a third bitmap") {
      val f = Font.open(regular, 16, Nil, Map(1 -> styled("Bold").get, 2 -> styled("Italic").get, 3 -> styled("Bold Italic").get)).toOption.get
      try
        val b = f.rasterize('H'.toInt, 1, 1)
        val i = f.rasterize('H'.toInt, 1, 2)
        val bi = f.rasterize('H'.toInt, 1, 3)
        yes("not bold", !java.util.Arrays.equals(b, bi))
        yes("not italic", !java.util.Arrays.equals(i, bi))
      finally f.close()
    }
    test("faces: without a variant, italic uses the regular glyph and bold is the regular glyph emboldened (M21)") {
      val f = Font.open(regular, 16).toOption.get
      try
        val reg = f.rasterize('A'.toInt, 1, 0)
        eq("italic", java.util.Arrays.equals(reg, f.rasterize('A'.toInt, 1, 2)), true)
        val w = f.cellWidth
        val expected = reg.clone()
        for y <- 0 until f.cellHeight; x <- 1 until w do
          val l = reg(y * w + x - 1) & 0xff
          if l > (expected(y * w + x) & 0xff) then expected(y * w + x) = l.toByte
        eq("bold = right dilation of the regular glyph", java.util.Arrays.equals(expected, f.rasterize('A'.toInt, 1, 1)), true)
        eq("bold differs from regular", java.util.Arrays.equals(reg, f.rasterize('A'.toInt, 1, 1)), false)
        eq("bold italic is emboldened too", java.util.Arrays.equals(expected, f.rasterize('A'.toInt, 1, 3)), true)
      finally f.close()
    }
    test("faces: a variant that is the same file as the regular font is not loaded") {
      val f = Font.open(regular, 16, Nil, Map(1 -> regular)).toOption.get
      try eq("none", f.hasVariant(1), false)
      finally f.close()
    }
    test("faces: the cell size comes from the regular face, not from a variant") {
      val a = Font.open(regular, 16).toOption.get
      val b = Font.open(regular, 16, Nil, Map(1 -> styled("Bold").get)).toOption.get
      try eq("same cell", (a.cellWidth, a.cellHeight), (b.cellWidth, b.cellHeight))
      finally
        a.close()
        b.close()
    }
    test("faces: the configured font resolves bold and italic variants (Apply.openFont)") {
      val f = Apply.openFont(Config()).toOption.get
      try
        eq("bold", f.hasVariant(1), true)
        eq("italic", f.hasVariant(2), true)
        eq("bold italic", f.hasVariant(3), true)
      finally f.close()
    }

  // ---- カーソルの点滅

  private def blinkTests(): Unit =
    test("blink: a cursor that does not blink is always visible") {
      val b = new CursorBlink(750)
      b.update(0, enabled = false): Unit
      b.update(900, enabled = false): Unit
      eq("visible", b.visible, true)
    }
    test("blink: the phase flips every interval, starting visible") {
      val b = new CursorBlink(750, 0)
      b.reset(0)
      eq("t=0", (b.update(0, true), b.visible), (false, true))
      b.update(749, true): Unit
      eq("t=749", b.visible, true)
      eq("t=750 changes", (b.update(750, true), b.visible), (true, false))
      b.update(1499, true): Unit
      eq("t=1499", b.visible, false)
      eq("t=1500 changes", (b.update(1500, true), b.visible), (true, true))
    }
    test("blink: activity restarts the cycle with the cursor visible") {
      val b = new CursorBlink(750, 0)
      b.reset(0)
      b.update(800, true): Unit
      eq("hidden", b.visible, false)
      b.reset(800)
      eq("visible after reset", b.visible, true)
      b.update(1549, true): Unit
      eq("still visible", b.visible, true)
      b.update(1550, true): Unit
      eq("hidden again", b.visible, false)
    }
    test("blink: after the timeout (5 s without activity) the cursor stays visible") {
      val b = new CursorBlink(750, 5000)
      b.reset(0)
      b.update(4500, true): Unit
      eq("blinking at 4.5 s", b.visible, (4500 / 750) % 2 == 0)
      b.update(5000, true): Unit
      eq("steady at 5 s", b.visible, true)
      b.update(5800, true): Unit
      eq("steady later", b.visible, true)
    }
    test("blink: a custom interval is used") {
      val b = new CursorBlink(100, 0)
      b.reset(0)
      b.update(150, true): Unit
      eq("hidden", b.visible, false)
      b.update(250, true): Unit
      eq("visible", b.visible, true)
    }
    test("blink: the phase flips exactly on interval boundaries and stays lit after the timeout") {
      val b = new CursorBlink(750, 5000)
      b.reset(1000)
      eq("before the first boundary", b.update(1749, true), false)
      eq("lit", b.visible, true)
      eq("first boundary", b.update(1750, true), true)
      eq("dark", b.visible, false)
      eq("second boundary", b.update(2500, true), true)
      eq("lit again", b.visible, true)
      eq("disabled stays lit", b.update(3300, false), false)
      eq("after timeout", b.update(7000, true), false)
      eq("stays lit", b.visible, true)
    }
    test("blink: turning blinking off makes the cursor visible at once") {
      val b = new CursorBlink(750, 0)
      b.reset(0)
      b.update(800, true): Unit
      eq("hidden", b.visible, false)
      b.update(900, false): Unit
      eq("visible", b.visible, true)
    }
    test("blink: the config interval and the DECSCUSR blinking styles reach the grid flag the loop reads") {
      val cfg = Config.parse("[cursor]\nblink_interval = 400\n[cursor.style]\nblinking = \"On\"\nshape = \"Beam\"\n").toOption.get.config
      eq("interval", cfg.cursor.blinkIntervalMs, 400)
      val g = Apply.newGrid(cfg, 10, 3)
      eq("config blinking", g.cursorBlinking, true)
      feed(g, s"$E[2 q")
      eq("steady block", g.cursorBlinking, false)
      feed(g, s"$E[1 q")
      eq("blinking block", g.cursorBlinking, true)
    }

  private def feed(g: Grid, text: String): Unit = new VtParser(g).advance(text.getBytes(ISO_8859_1))

  // ---- env

  private def envTests(): Unit =
    test("env: the [env] table is read from the config") {
      val cfg = Config.parse("[env]\nFLUORITE_M9 = \"hello\"\nTERM = \"alacritty\"\n").toOption.get.config
      eq("env", cfg.env, Map("FLUORITE_M9" -> "hello", "TERM" -> "alacritty"))
    }
    test("env: configured variables are added to the child's environment and override the defaults") {
      val e = Pty.environment("/bin/sh", Map("FLUORITE_M9" -> "x", "TERM" -> "alacritty")).toVector
      yes("added", e.contains("FLUORITE_M9=x"))
      yes("overridden", e.contains("TERM=alacritty") && !e.contains("TERM=xterm-256color"))
      yes("defaults kept", e.exists(_.startsWith("PATH=")) && e.contains("COLORTERM=truecolor"))
    }
    test("env: an empty value removes the variable") {
      val e = Pty.environment("/bin/sh", Map("COLORTERM" -> "")).toVector
      yes("removed", !e.exists(_.startsWith("COLORTERM=")))
    }
    test("env: the order of the default variables is stable and new keys come last, sorted") {
      val a = Pty.environment("/bin/sh", Map("ZZ" -> "1", "AA" -> "2")).toVector
      eq("again", Pty.environment("/bin/sh", Map("ZZ" -> "1", "AA" -> "2")).toVector, a)
      eq("tail", a.takeRight(2), Vector("AA=2", "ZZ=1"))
    }
    test("env: the parent's environment is inherited (WAYLAND_DISPLAY, SSH_AUTH_SOCK, ...) and the terminal's values win") {
      val parent = Map(
        "WAYLAND_DISPLAY" -> "wayland-1", "SSH_AUTH_SOCK" -> "/run/agent.sock", "PATH" -> "/p",
        "TERM" -> "dumb", "SHELL" -> "/bin/zsh", "COLORTERM" -> "", "EMPTY" -> ""
      )
      eq("env", Pty.environment("/bin/sh", Map.empty, parent).toVector,
        Vector("TERM=xterm-256color", "COLORTERM=truecolor", "SHELL=/bin/sh", "PATH=/p", "SSH_AUTH_SOCK=/run/agent.sock", "WAYLAND_DISPLAY=wayland-1"))
    }
    test("env: startup tokens and the parent's LINES / COLUMNS are not passed on") {
      val parent = Map("DESKTOP_STARTUP_ID" -> "id", "XDG_ACTIVATION_TOKEN" -> "tok", "LINES" -> "10", "COLUMNS" -> "20", "PATH" -> "/p")
      eq("env", Pty.environment("/bin/sh", Map.empty, parent).toVector,
        Vector("TERM=xterm-256color", "COLORTERM=truecolor", "SHELL=/bin/sh", "PATH=/p"))
    }
    test("env: without PATH in the parent a default PATH is given, and [env] can remove or override inherited variables") {
      val parent = Map("SSH_AUTH_SOCK" -> "/run/agent.sock", "LANG" -> "C.UTF-8")
      eq("env", Pty.environment("/bin/sh", Map("SSH_AUTH_SOCK" -> "", "LANG" -> "ja_JP.UTF-8", "NEW" -> "1"), parent).toVector,
        Vector("TERM=xterm-256color", "COLORTERM=truecolor", "SHELL=/bin/sh", "LANG=ja_JP.UTF-8", "PATH=/usr/bin:/bin", "NEW=1"))
    }
    test("env: a real child process sees a variable of Fluorite's own environment that was not passed before") {
      val old = Set("TERM", "COLORTERM", "SHELL", "PATH", "HOME", "USER", "LOGNAME", "LANG", "PWD", "OLDPWD", "SHLVL", "_", "IFS", "PS1", "PS2", "PS4", "OPTIND")
      val ident = "[A-Za-z_][A-Za-z0-9_]*".r
      val pick = sys.env.toVector.sortBy(_._1).find { (k, v) =>
        ident.matches(k) && !old.contains(k) && !Pty.Dropped.contains(k) && v.nonEmpty && v.forall(c => c >= ' ' && c < 0x7f)
      }
      pick match
        case None => yes("no suitable variable in this environment (skipped)", true)
        case Some((k, v)) =>
          val pty = new Pty
          pty.open(200, 24, Seq("sh", "-c", "printf '<%s>' \"$" + k + "\""))
          val sb = new java.lang.StringBuilder
          val buf = new Array[Byte](4096)
          var tries = 0
          var eof = false
          while !eof && tries < 200 do
            if (pty.poll(-1, 50) & 1) != 0 then
              val n = pty.read(buf)
              if n > 0 then sb.append(new String(buf, 0, n, UTF_8))
              else if n == 0 then eof = true
            tries += 1
          pty.terminate()
          pty.close()
          yes(s"$k: output was <${sb.toString.trim}>", sb.toString.contains(s"<$v>"))
    }
    test("pty: the child is a session leader whose controlling terminal is the pty (/dev/tty opens)") {
      val pty = new Pty
      // /proc/$$/stat の 6 番目が session、7 番目が tty_nr(comm は "(sh)" で空白を含まない)
      pty.open(80, 24, Seq("sh", "-c",
        "if exec 3</dev/tty; then set -- $(cat /proc/$$/stat); echo \"CTTY pid=$$ sid=$6 tty=$7\"; else echo NO-CTTY; fi"))
      val sb = new java.lang.StringBuilder
      val buf = new Array[Byte](4096)
      var tries = 0
      var eof = false
      while !eof && tries < 200 do
        if (pty.poll(-1, 50) & 1) != 0 then
          val n = pty.read(buf)
          if n > 0 then sb.append(new String(buf, 0, n, UTF_8))
          else if n == 0 then eof = true
        tries += 1
      pty.terminate()
      pty.close()
      val out = sb.toString.trim
      val ok = "CTTY pid=(\\d+) sid=(\\d+) tty=(\\d+)".r.findFirstMatchIn(out) match
        case Some(m) => m.group(1) == m.group(2) && m.group(3) != "0"
        case None => false
      yes(s"output was <$out>", ok)
    }
    test("env: a real child process sees the configured variable") {
      val pty = new Pty
      pty.open(80, 24, Seq("sh", "-c", "echo \"M9=$FLUORITE_M9_TEST\""), None, Map("FLUORITE_M9_TEST" -> "visible-in-child"))
      val sb = new java.lang.StringBuilder
      val buf = new Array[Byte](4096)
      var tries = 0
      var eof = false
      while !eof && tries < 200 do
        val ready = pty.poll(-1, 50)
        if (ready & 1) != 0 then
          val n = pty.read(buf)
          if n > 0 then sb.append(new String(buf, 0, n, UTF_8))
          else if n == 0 then eof = true
        tries += 1
      pty.terminate()
      pty.close()
      yes(s"output was <${sb.toString.trim}>", sb.toString.contains("M9=visible-in-child"))
    }
    test("env: without configuration the child gets TERM=xterm-256color") {
      val pty = new Pty
      pty.open(80, 24, Seq("sh", "-c", "echo \"T=$TERM\""))
      val sb = new java.lang.StringBuilder
      val buf = new Array[Byte](4096)
      var tries = 0
      var eof = false
      while !eof && tries < 200 do
        if (pty.poll(-1, 50) & 1) != 0 then
          val n = pty.read(buf)
          if n > 0 then sb.append(new String(buf, 0, n, UTF_8))
          else if n == 0 then eof = true
        tries += 1
      pty.terminate()
      pty.close()
      yes(s"output was <${sb.toString.trim}>", sb.toString.contains("T=xterm-256color"))
    }

  // ---- OSC 8 のクリック

  private def hyperlinkTests(): Unit =
    test("hyperlink: clicking a cell of an OSC 8 link opens its URI") {
      val r = new Rig(30, 4)
      r.feed(s"go $E]8;;https://example.com/a\u0007link$E]8;;\u0007 end")
      r.click(4, 0)
      eq("opened", r.opened.toVector, Vector("https://example.com/a"))
    }
    test("hyperlink: every cell of the link works, the cells around it do not") {
      val r = new Rig(30, 4)
      r.feed(s"go $E]8;;https://example.com/a\u0007link$E]8;;\u0007 end")
      r.click(2, 0)
      r.click(7, 0)
      eq("before and after", r.opened.toVector, Vector())
      r.click(6, 0)
      eq("last cell", r.opened.toVector, Vector("https://example.com/a"))
    }
    test("hyperlink: clicking plain text opens nothing and starts a selection as before") {
      val r = new Rig(30, 4)
      r.feed("plain text")
      r.input.cursorPos(15, 10)
      r.input.mouseButton(0, 1, 0)
      eq("nothing opened", r.opened.toVector, Vector())
      eq("selecting", r.input.selection.active, true)
    }
    test("hyperlink: two links on one line open their own URIs") {
      val r = new Rig(40, 4)
      r.feed(s"$E]8;;http://one\u0007aa$E]8;;\u0007 $E]8;;http://two\u0007bb$E]8;;\u0007")
      r.click(0, 0)
      r.click(3, 0)
      eq("both", r.opened.toVector, Vector("http://one", "http://two"))
    }
    test("hyperlink: a link in the scrollback can be clicked when the view is scrolled up") {
      val r = new Rig(30, 3)
      r.feed(s"$E]8;;http://old\u0007old$E]8;;\u0007\r\n1\r\n2\r\n3\r\n4")
      r.input.scroll(5.0)
      eq("scrolled", r.grid.displayOffset > 0, true)
      val row = -(-r.grid.historySize) + 0 // 履歴の先頭が表示のどの行か
      val viewRow = (0 until 3).find(y => r.grid.hyperlinkAt(0, y - r.grid.displayOffset).isDefined).getOrElse(row)
      r.click(1, viewRow)
      eq("opened", r.opened.toVector, Vector("http://old"))
    }
    test("hyperlink: a link with an id is opened too") {
      val r = new Rig(30, 4)
      r.feed(s"$E]8;id=q;http://with-id\u0007xx$E]8;;\u0007")
      r.click(1, 0)
      eq("opened", r.opened.toVector, Vector("http://with-id"))
    }
    test("hyperlink: with mouse reporting on the click goes to the application instead") {
      val r = new Rig(30, 4)
      r.feed(s"$E[?1000h$E[?1006h$E]8;;http://x\u0007xx$E]8;;\u0007")
      r.click(1, 0)
      eq("not opened", r.opened.toVector, Vector())
      yes("reported", r.out.contains("\\e[<0;2;1M"))
    }
    test("hyperlink: text written over the link removes it") {
      val r = new Rig(30, 4)
      r.feed(s"$E]8;;http://x\u0007xx$E]8;;\u0007\r${E}[0mzz")
      r.click(1, 0)
      eq("not opened", r.opened.toVector, Vector())
    }

  // ---- 描画(オフスクリーン GL)

  private var fontPath = ""

  private def glTests(): Unit =
    final class Shot(cols: Int, rows: Int):
      val font: Font = Apply.openFont(Config()).toOption.get
      val g = new Grid(cols, rows, 50)
      val p = new VtParser(g)
      val width: Int = cols * font.cellWidth + 4
      val height: Int = rows * font.cellHeight + 4
      val r = new Renderer(font, width, height)
      private var pix = new Array[Byte](0)
      def cw: Int = font.cellWidth
      def ch: Int = font.cellHeight
      def feed(t: String): Shot =
        p.advance(t.getBytes(UTF_8))
        this
      def draw(): Shot =
        r.render(g): Unit
        pix = r.readPixels()
        this
      def px(x: Int, y: Int): Int =
        val o = (y * width + x) * 4
        ((pix(o) & 0xff) << 16) | ((pix(o + 1) & 0xff) << 8) | (pix(o + 2) & 0xff)
      /** セルの画素列(比較用)。 */
      def cell(col: Int, row: Int): Vector[Int] =
        Vector.tabulate(cw * ch)(i => px(col * cw + i % cw, row * ch + i / cw))
      def close(): Unit =
        r.close()
        font.close()

    def withShot(cols: Int, rows: Int)(body: Shot => Unit): Unit =
      val s = new Shot(cols, rows)
      try body(s)
      finally s.close()

    test("render faces: a bold cell is drawn with the bold face (more lit pixels than the regular one)") {
      withShot(6, 2) { s =>
        s.feed(s"$E[?25lH$E[2;1H$E[1mH").draw()
        val bg = s.px(0, 0)
        val normal = s.cell(0, 0).count(_ != bg)
        val bold = s.cell(0, 1).count(_ != bg)
        yes(s"bold $bold > regular $normal", bold > normal)
      }
    }
    test("render faces: an italic cell differs from the regular one") {
      withShot(6, 2) { s =>
        s.feed(s"$E[?25lH$E[2;1H$E[3mH").draw()
        yes("differs", s.cell(0, 0) != s.cell(0, 1))
      }
    }
    test("render faces: bold + italic differs from both") {
      withShot(6, 3) { s =>
        s.feed(s"$E[?25lH$E[2;1H$E[1mH$E[3;1H$E[1;3mH").draw()
        yes("not bold", s.cell(0, 1) != s.cell(0, 2))
        yes("not regular", s.cell(0, 0) != s.cell(0, 2))
      }
    }
    test("render blink: the block cursor is drawn when cursorOn and hidden when not") {
      withShot(6, 2) { s =>
        s.r.cursorOn = true
        s.draw()
        val on = s.px(1, 1)
        s.r.cursorOn = false
        s.draw()
        val off = s.px(1, 1)
        yes(s"on=$on off=$off", on != off)
        eq("off is the background", off, 0x181818)
        s.r.cursorOn = true
        s.draw()
        eq("on again", s.px(1, 1), on)
      }
    }
    test("render blink: toggling the phase redraws only the cursor row") {
      withShot(6, 4) { s =>
        s.draw()
        s.r.cursorOn = false
        s.r.render(s.g): Unit
        eq("one row", s.r.lastDirtyRows, 1)
      }
    }

  // ------------------------------------------------------------------ 実行

  /** 全テストを実行し、PASS/FAIL を out に流す。全部通れば true。 */
  def run(out: String => Unit): Boolean =
    define()
    sys.env.get("FLUORITE_TEST_FONT").filter(_.nonEmpty).orElse(Font.resolve("monospace")) match
      case None =>
        out("FAIL: M9 parity: no test font (set FLUORITE_TEST_FONT or install a monospace font for fontconfig)")
        return false
      case Some(p) => fontPath = p
    val egl = EglC.open()
    if egl.nonEmpty then out(s"FAIL: M9 parity: offscreen EGL/GL 3.3 context unavailable: $egl")
    var failed = if egl.isEmpty then 0 else 1
    var ran = 0
    try
      for (name, body) <- tests do
        if egl.nonEmpty && name.startsWith("render ") then ()
        else
          ran += 1
          try body()
          catch
            case f: Fail =>
              failed += 1
              out(s"FAIL: M9 $name: ${f.getMessage}")
            case e: Throwable =>
              failed += 1
              out(s"FAIL: M9 $name: unexpected ${e.getClass.getName}: ${e.getMessage} @ ${e.getStackTrace.take(5).mkString(" < ")}")
    finally EglC.close()
    if failed == 0 then
      out(s"PASS: M9 parity: ${tests.size} cases")
      true
    else
      out(s"FAIL: M9 parity: $failed failure(s), $ran of ${tests.size} cases run")
      false
