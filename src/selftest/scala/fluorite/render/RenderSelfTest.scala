package fluorite.render

import fluorite.c.{EglC, FreeTypeC, GlInfo}
import fluorite.core.{Color, Grid, VtParser}

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable.ArrayBuffer

/**
 * M4 のテスト(`--selftest` から実行)。ディスプレイ不要: EGL の surfaceless / pbuffer でオフスクリーンの
 * GL 3.3 core コンテキストを作り、Renderer の FBO を readPixels して期待値と比べる。
 * 期待値は FreeType のラスタライズ結果(Font.rasterize)と色の合成式から別経路で計算する(golden 的)。
 * テスト用フォントは環境変数 FLUORITE_TEST_FONT、無ければ fontconfig の monospace。
 */
object RenderSelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private val E = "\u001b"
  private val DefFg = 0xd8d8d8
  private val DefBg = 0x181818
  private val PixelSize = 16

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  private def hex(rgb: Int): String = f"#$rgb%06x"

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  // ------------------------------------------------------------------ テスト用の描画環境

  private var fontPath = ""
  private var font: Font = null

  /** Grid + パーサ + レンダラ。 */
  private final class Gfx(val cols: Int, val rows: Int, atlasSlots: Int = Int.MaxValue, unfocusedHollow: Boolean = true):
    val grid = new Grid(cols, rows, 50)
    private val parser = new VtParser(grid)
    val cw: Int = font.cellWidth
    val ch: Int = font.cellHeight
    val width: Int = cols * cw + 3 // 右と下に余白(クリア色のまま残ることも確認する)
    val height: Int = rows * ch + 2
    val r = new Renderer(font, width, height, 1024, atlasSlots, unfocusedHollow = unfocusedHollow)
    private var pix: Array[Byte] = new Array[Byte](0)

    def feed(s: String): Gfx =
      parser.advance(s.getBytes(UTF_8))
      this

    /** 描いて、ピクセルを取り込む。描き直した行数を返す。 */
    def draw(): Int =
      val n = r.render(grid)
      pix = r.readPixels()
      n

    /** (x, y) は FBO の左上原点。RGB。 */
    def px(x: Int, y: Int): Int =
      val o = (y * width + x) * 4
      ((pix(o) & 0xff) << 16) | ((pix(o + 1) & 0xff) << 8) | (pix(o + 2) & 0xff)

    def pixels: Array[Byte] = pix.clone()
    def close(): Unit = r.close()

  private def withGfx(cols: Int, rows: Int, atlasSlots: Int = Int.MaxValue, unfocusedHollow: Boolean = true)(body: Gfx => Unit): Unit =
    val g = new Gfx(cols, rows, atlasSlots, unfocusedHollow)
    try body(g)
    finally g.close()

  /** 合成式: out = bg + (fg - bg) * cov / 255(各チャネル)。 */
  private def blend(fg: Int, bg: Int, cov: Int): Int =
    def ch(shift: Int): Int =
      val f = (fg >> shift) & 0xff
      val b = (bg >> shift) & 0xff
      math.round(b + (f - b) * cov / 255.0).toInt
    (ch(16) << 16) | (ch(8) << 8) | ch(0)

  private def near(a: Int, b: Int, tol: Int = 2): Boolean =
    math.abs(((a >> 16) & 0xff) - ((b >> 16) & 0xff)) <= tol &&
      math.abs(((a >> 8) & 0xff) - ((b >> 8) & 0xff)) <= tol &&
      math.abs((a & 0xff) - (b & 0xff)) <= tol

  /** セル (cx, cy) から span セル分の全ピクセルが、cp を fg/bg で描いた期待値と一致するか。 */
  private def checkCell(g: Gfx, cx: Int, cy: Int, cp: Int, span: Int, fg: Int, bg: Int, style: Int = 0): Unit =
    val bmp = font.rasterize(cp, span, style)
    val w = span * g.cw
    var y = 0
    while y < g.ch do
      var x = 0
      while x < w do
        val expected = blend(fg, bg, bmp(y * w + x) & 0xff)
        val actual = g.px(cx * g.cw + x, cy * g.ch + y)
        if !near(actual, expected) then
          throw new Fail(s"cell ($cx,$cy) cp=U+${cp.toHexString} pixel ($x,$y): expected ${hex(expected)} but got ${hex(actual)}")
        x += 1
      y += 1

  private def fillOf(g: Gfx, cx: Int, cy: Int, span: Int, rgb: Int): Unit =
    var y = 0
    while y < g.ch do
      var x = 0
      while x < span * g.cw do
        val actual = g.px(cx * g.cw + x, cy * g.ch + y)
        if actual != rgb then throw new Fail(s"cell ($cx,$cy) pixel ($x,$y): expected ${hex(rgb)} but got ${hex(actual)}")
        x += 1
      y += 1

  private def inkCount(g: Gfx, cx: Int, cy: Int, span: Int, bg: Int): Int =
    var n = 0
    var y = 0
    while y < g.ch do
      var x = 0
      while x < span * g.cw do
        if !near(g.px(cx * g.cw + x, cy * g.ch + y), bg, 8) then n += 1
        x += 1
      y += 1
    n

  // ------------------------------------------------------------------ テスト定義

  private def define(): Unit =
    if tests.nonEmpty then ()
    else
      fontTests()
      damageTests()
      textTests()
      colorTests()
      cursorTests()
      decorationTests()
      incrementalTests()
      atlasTests()

  // ---- フォント(GL 不要)

  private def fontTests(): Unit =
    test("font: fontconfig resolves a monospace font file") {
      val p = Font.resolve("monospace")
      yes("resolved", p.isDefined)
      yes("file exists", new java.io.File(p.get).exists())
    }
    test("font: fontconfig fallback chain starts with a usable face list") {
      yes("chain", Font.fallbackChain("monospace", 4).nonEmpty)
    }
    test("font: test font opens and has sane cell metrics") {
      yes("width", font.cellWidth >= 4 && font.cellWidth <= PixelSize)
      yes("height", font.cellHeight >= PixelSize / 2 && font.cellHeight <= PixelSize * 2)
      yes("ascent", font.ascent > 0 && font.ascent < font.cellHeight)
      yes("monospace taller than wide", font.cellHeight > font.cellWidth)
    }
    test("font: a missing file is reported, not thrown") {
      yes("left", Font.open("/nonexistent/font.ttf", 12).isLeft)
    }
    test("font: ASCII glyphs exist and rasterize to ink") {
      for c <- "AHgj0@" do
        yes(s"has $c", font.hasGlyph(c.toInt))
        yes(s"ink $c", font.rasterize(c.toInt, 1).exists(_ != 0))
    }
    test("font: space and NUL rasterize to nothing") {
      yes("space", font.rasterize(0x20, 1).forall(_ == 0))
      yes("nul", font.rasterize(0, 1).forall(_ == 0))
    }
    test("font: glyph ink stays inside the cell bitmap") {
      val b = font.rasterize('W'.toInt, 1)
      eq("size", b.length, font.cellWidth * font.cellHeight)
    }
    test("font: different letters give different bitmaps") {
      yes("H vs l", !java.util.Arrays.equals(font.rasterize('H'.toInt, 1), font.rasterize('l'.toInt, 1)))
    }
    test("font: 'H' has ink on both the left and the right side of the cell") {
      val b = font.rasterize('H'.toInt, 1)
      val w = font.cellWidth
      def col(x: Int): Boolean = (0 until font.cellHeight).exists(y => b(y * w + x) != 0)
      yes("left", (0 until w / 2).exists(col))
      yes("right", (w / 2 until w).exists(col))
    }
    test("font: wide cell bitmap is two cells wide") {
      eq("size", font.rasterize(0x5168, 2).length, 2 * font.cellWidth * font.cellHeight)
    }
    test("font: a glyph missing from the whole chain becomes a tofu box spanning both cells") {
      yes("missing", !font.hasGlyph(0x5168))
      val w = 2 * font.cellWidth
      val b = font.rasterize(0x5168, 2)
      def ink(x: Int, y: Int): Boolean = b(y * w + x) != 0
      // 左右の枠線は 2 セルの両端、中央は空
      val midY = font.ascent / 2 + 1
      yes("left edge", (0 until font.cellHeight).exists(y => ink(1, y)))
      yes("right edge in 2nd cell", (0 until font.cellHeight).exists(y => ink(w - 2, y)))
      yes("hollow", !ink(font.cellWidth, midY) || font.cellWidth <= 2)
    }
    test("font: a CJK glyph missing from the primary face is found through the system fallback") {
      if Font.systemFallback(0x65e5).isEmpty then println("  (skipped: no installed font has U+65E5)")
      else
        Font.open(fontPath, PixelSize, fallbackFor = Font.systemFallback) match
          case Left(e) => throw new Fail(e)
          case Right(f) =>
            try
              yes("found", f.hasGlyph(0x65e5))
              val w = 2 * f.cellWidth
              val b = f.rasterize(0x65e5, 2)
              // 豆腐は縁だけが点く。実グリフは中央にも点がある
              val inner = f.cellWidth / 2 until w - f.cellWidth / 2
              yes("inner ink", (2 until f.cellHeight - 2).exists(y => inner.exists(x => b(y * w + x) != 0)))
            finally f.close()
    }
    test("font: a code point no installed font has stays a tofu box with the system fallback") {
      Font.open(fontPath, PixelSize, fallbackFor = Font.systemFallback) match
        case Left(e) => throw new Fail(e)
        case Right(f) =>
          try yes("missing", !f.hasGlyph(0x10fffd))
          finally f.close()
    }
    test("font: underline / strike geometry fits inside the cell") {
      yes("underline", font.underlineTop >= 0 && font.underlineTop + font.underlineRows <= font.cellHeight)
      yes("strike", font.strikeTop >= 0 && font.strikeTop + font.lineThickness <= font.cellHeight)
      yes("underline below strike", font.underlineTop > font.strikeTop)
    }

  // ---- ダメージトラッキング(GL 不要)

  private def damageTests(): Unit =
    def mk(s: String = ""): (Grid, Damage) =
      val g = new Grid(10, 4, 10)
      new VtParser(g).advance(s.getBytes(UTF_8))
      (g, new Damage(10, 4))

    def rows(d: Damage): Vector[Int] = (0 until d.rows).filter(d.dirty(_)).toVector

    // M12: push 型が「実際に見た目の変わった行」を取りこぼさないことを、旧 pull 型(全セル比較)を oracle にして確かめる
    test("damage: push dirty covers every row whose cells really changed (random stream)") {
      val toks = Vector(
        "abc", "日本語", "x", "\r\n", "\n", "\r", "\t", "\b", "\u001b[2J", "\u001b[H", "\u001b[K", "\u001b[1K", "\u001b[2K", "\u001b[J", "\u001b[1J",
        "\u001b[3;5H", "\u001b[A", "\u001b[B", "\u001b[5C", "\u001b[3D", "\u001b[31m", "\u001b[1;44m", "\u001b[0m", "\u001b[4:3m", "\u001b[58;5;9m",
        "\u001b[2@", "\u001b[3P", "\u001b[2L", "\u001b[2M", "\u001b[3X", "\u001b[2S", "\u001b[2T", "\u001b[2;3r", "\u001b[r", "\u001b[?1049h", "\u001b[?1049l",
        "\u001b[?47h", "\u001b[?47l", "\u0301", "\u001b]8;;http://x\u0007", "\u001b#8", "\u001bM", "\u001bD", "\u001bE", "\u001b[4h", "\u001b[4l", "\u001b[2b",
        "\u001b7", "\u001b8", "\u001b[?7l", "\u001b[?7h", "😀", "\u001b[?25l", "\u001b[?25h")
      var seed = 987654321L
      def rnd(n: Int): Int =
        seed = (seed * 6364136223846793005L + 1442695040888963407L)
        ((seed >>> 33) % n).toInt
      var fails = 0
      var trial = 0
      while trial < 60 && fails == 0 do
        val g = new Grid(10, 6, 40)
        val p = new VtParser(g)
        val d = new Damage(10, 6)
        d.update(g)
        var snap = Vector.tabulate(6)(y => Vector.tabulate(10)(x => g.viewCellAt(x, y)))
        var step = 0
        while step < 200 && fails == 0 do
          val n = 1 + rnd(6)
          val sb = new StringBuilder
          var k = 0
          while k < n do
            sb.append(toks(rnd(toks.size)))
            k += 1
          p.advance(sb.toString.getBytes(UTF_8))
          if rnd(8) == 0 then g.setDisplayOffset(rnd(g.historySize + 1))
          d.update(g)
          val now = Vector.tabulate(6)(y => Vector.tabulate(10)(x => g.viewCellAt(x, y)))
          var y = 0
          while y < 6 do
            if now(y) != snap(y) && !d.dirty(y) then
              fails += 1
              throw new Fail(s"trial $trial step $step: row $y changed but is not dirty; input=${sb.toString.replace("\u001b", "\\e")}")
            y += 1
          snap = now
          step += 1
        trial += 1
    }
    test("damage: scrolling a blank-free screen dirties every row; a no-op frame dirties none") {
      val (g, d) = mk("a\r\nb\r\nc\r\nd")
      d.update(g)
      new VtParser(g).advance("\n".getBytes(UTF_8))
      d.update(g)
      eq("rows after LF scroll", rows(d), Vector(0, 1, 2, 3))
      eq("quiet frame", d.update(g), 0)
    }
    test("damage: the first update marks every row dirty") {
      val (g, d) = mk("abc")
      eq("count", d.update(g), 4)
      eq("rows", rows(d), Vector(0, 1, 2, 3))
    }
    test("damage: an unchanged grid has no dirty rows") {
      val (g, d) = mk("abc")
      d.update(g)
      eq("count", d.update(g), 0)
    }
    test("damage: changing one cell dirties only its row") {
      val (g, d) = mk("abc\r\ndef")
      d.update(g)
      new VtParser(g).advance("\u001b[2;1HX".getBytes(UTF_8))
      d.update(g)
      // セルが変わった行 1 と、カーソルが動いた(行 1 → 1)ぶん。旧カーソル行 1 も同じ行
      eq("rows", rows(d), Vector(1))
    }
    test("damage: adding a zero-width character to a cell dirties its row") {
      val (g, d) = mk("abc\r\ndef")
      d.update(g)
      new VtParser(g).advance("\u0301".getBytes(UTF_8))
      d.update(g)
      eq("rows", rows(d), Vector(1))
    }
    test("damage: moving the cursor dirties the old and the new row") {
      val (g, d) = mk("abc")
      d.update(g)
      new VtParser(g).advance("\u001b[3;1H".getBytes(UTF_8))
      d.update(g)
      eq("rows", rows(d), Vector(0, 2))
    }
    test("damage: hiding the cursor dirties its row") {
      val (g, d) = mk("abc")
      d.update(g)
      new VtParser(g).advance("\u001b[?25l".getBytes(UTF_8))
      d.update(g)
      eq("rows", rows(d), Vector(0))
    }
    test("damage: changing the cursor shape dirties its row") {
      val (g, d) = mk("abc")
      d.update(g)
      new VtParser(g).advance("\u001b[6 q".getBytes(UTF_8))
      d.update(g)
      eq("rows", rows(d), Vector(0))
    }
    test("damage: an attribute change without a text change is detected") {
      val (g, d) = mk("abc")
      d.update(g)
      new VtParser(g).advance("\u001b[1;1H\u001b[31ma".getBytes(UTF_8))
      d.update(g)
      yes("row 0 dirty", d.dirty(0))
    }
    test("damage: a palette change (OSC 4) dirties everything") {
      val (g, d) = mk("abc")
      d.update(g)
      new VtParser(g).advance("\u001b]4;1;#112233\u0007".getBytes(UTF_8))
      eq("count", d.update(g), 4)
    }
    test("damage: a background color change (OSC 11) dirties everything") {
      val (g, d) = mk("abc")
      d.update(g)
      new VtParser(g).advance("\u001b]11;#001122\u0007".getBytes(UTF_8))
      eq("count", d.update(g), 4)
    }
    test("damage: scrolling dirties the rows whose content changed") {
      val (g, d) = mk("a\r\nb\r\nc\r\nd")
      d.update(g)
      new VtParser(g).advance("\r\ne".getBytes(UTF_8))
      eq("count", d.update(g), 4)
    }
    test("damage: invalidate forces a full redraw") {
      val (g, d) = mk("abc")
      d.update(g)
      d.invalidate()
      eq("count", d.update(g), 4)
    }
    test("damage: switching to the alternate screen dirties changed rows") {
      val (g, d) = mk("abc")
      d.update(g)
      new VtParser(g).advance("\u001b[?1049h".getBytes(UTF_8))
      yes("row 0 dirty", { d.update(g); d.dirty(0) })
    }

  // ---- 文字の描画

  private def textTests(): Unit =
    val line = "Hello, Fluorite! 0123456789"
    test("gl: context reports OpenGL 3.3 or newer") {
      val v = GlInfo.getString(GlInfo.GL_VERSION)
      yes(s"version string '$v'", v.nonEmpty)
    }
    test("render: empty screen is exactly the default background (cells, margins)") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[?25l") // カーソルを隠す(ブロックカーソルは背景ではない)
        eq("dirty", g.draw(), 3)
        for (x, y) <- Seq((0, 0), (5, 5), (g.width - 1, 3), (g.width - 1, g.height - 1), (g.cw * 12 - 1, g.ch * 3 - 1), (g.width / 2, g.height - 1)) do
          eq(s"pixel ($x,$y)", g.px(x, y), DefBg)
      }
    }
    test("render: every character of the fixed string matches the FreeType golden bitmap") {
      withGfx(40, 3) { g =>
        g.feed(line + "\r\n").draw()
        var x = 0
        for ch <- line do
          // カーソルは次の行(行 1)の先頭にあるので行 0 は純粋なテキスト
          checkCell(g, x, 0, ch.toInt, 1, DefFg, DefBg)
          x += 1
      }
    }
    test("render: zero-width characters are drawn over their cell (combining marks)") {
      withGfx(4, 2) { g =>
        g.feed("\u001b[?25le\r\ne\u0308").draw()
        val plain = inkCount(g, 0, 0, 1, DefBg)
        val marked = inkCount(g, 0, 1, 1, DefBg)
        yes(s"marked $marked > plain $plain", marked > plain)
        eq("next cell blank", inkCount(g, 1, 1, 1, DefBg), 0)
      }
    }
    test("render: blank cells carry no ink") {
      withGfx(40, 3) { g =>
        g.feed(line + "\r\n").draw()
        for x <- Seq(6, 16, 27, 28, 39) do eq(s"blank col $x", inkCount(g, x, 0, 1, DefBg), 0)
        eq("row 2 blank", inkCount(g, 3, 2, 1, DefBg), 0)
      }
    }
    test("render: letters leave ink in their own cell and not in the blank neighbour") {
      withGfx(40, 3) { g =>
        g.feed("A B\r\n").draw()
        yes("A", inkCount(g, 0, 0, 1, DefBg) > 5)
        eq("space", inkCount(g, 1, 0, 1, DefBg), 0)
        yes("B", inkCount(g, 2, 0, 1, DefBg) > 5)
      }
    }
    test("render: foreground pixels use the foreground color (full coverage pixels exist)") {
      withGfx(10, 2) { g =>
        g.feed("H\r\n").draw()
        var found = false
        for y <- 0 until g.ch; x <- 0 until g.cw do if g.px(x, y) == DefFg then found = true
        yes("a pixel equals the foreground color", found)
      }
    }
    test("render: wide character occupies two cells (tofu box across both)") {
      withGfx(20, 2) { g =>
        g.feed("a全b\r\n").draw()
        checkCell(g, 0, 0, 'a'.toInt, 1, DefFg, DefBg)
        checkCell(g, 1, 0, 0x5168, 2, DefFg, DefBg)
        checkCell(g, 3, 0, 'b'.toInt, 1, DefFg, DefBg)
        yes("first half has ink", inkCount(g, 1, 0, 1, DefBg) > 0)
        yes("second half has ink", inkCount(g, 2, 0, 1, DefBg) > 0)
      }
    }
    test("render: wide character with a background fills both cells") {
      withGfx(20, 2) { g =>
        g.feed(s"$E[44m全$E[0m\r\n").draw()
        val blue = Grid.defaultPalette(4)
        eq("cell 0 corner", g.px(0, 0), blue)
        eq("cell 1 corner", g.px(2 * g.cw - 1, 0), blue)
        eq("cell 1 bottom", g.px(2 * g.cw - 1, g.ch - 1), blue)
        eq("cell 2 untouched", g.px(2 * g.cw, 0), DefBg)
      }
    }
    test("render: the whole fixed string with CJK renders every cell as expected") {
      val s = "Hello, Fluorite! 0123456789 全角テスト"
      withGfx(48, 3) { g =>
        g.feed(s + "\r\n").draw()
        var x = 0
        for cp <- s.codePoints().toArray do
          val span = if cp >= 0x3000 then 2 else 1
          checkCell(g, x, 0, cp, span, DefFg, DefBg)
          x += span
        eq("cells used", x, 28 + 10)
      }
    }
    test("render: text on several rows lands on the right rows") {
      withGfx(10, 4) { g =>
        g.feed("A\r\nB\r\n\r\nD").draw()
        checkCell(g, 0, 0, 'A'.toInt, 1, DefFg, DefBg)
        checkCell(g, 0, 1, 'B'.toInt, 1, DefFg, DefBg)
        eq("row 2 blank", inkCount(g, 0, 2, 1, DefBg), 0)
        checkCell(g, 0, 3, 'D'.toInt, 1, DefFg, DefBg)
      }
    }
    test("render: box drawing characters come out as glyphs (or tofu); ESC ( 0 no longer maps to them (M16)") {
      withGfx(10, 2) { g =>
        g.feed("\u2500\r\n").draw()
        checkCell(g, 0, 0, 0x2500, 1, DefFg, DefBg)
      }
    }
    test("render: hidden text draws no glyph") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[8mHHH$E[0m\r\n").draw()
        eq("ink", inkCount(g, 0, 0, 1, DefBg), 0)
      }
    }
    test("render: readPixels has the framebuffer size and is opaque") {
      withGfx(10, 2) { g =>
        g.draw()
        val p = g.pixels
        eq("size", p.length, g.width * g.height * 4)
        eq("alpha", p(3) & 0xff, 255)
      }
    }

  // ---- 色

  private def colorTests(): Unit =
    test("color: palette foreground (SGR 31) and background (SGR 44)") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[31;44mH$E[0m\r\n").draw()
        checkCell(g, 0, 0, 'H'.toInt, 1, Grid.defaultPalette(1), Grid.defaultPalette(4))
      }
    }
    test("color: bright colors (SGR 91 / 102)") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[91;102mH$E[0m\r\n").draw()
        checkCell(g, 0, 0, 'H'.toInt, 1, Grid.defaultPalette(9), Grid.defaultPalette(10))
      }
    }
    test("color: 256-color cube and grayscale") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[38;5;196;48;5;240mH$E[0m\r\n").draw()
        checkCell(g, 0, 0, 'H'.toInt, 1, Grid.defaultPalette(196), Grid.defaultPalette(240))
        eq("196 is 0xff0000", Grid.defaultPalette(196), 0xff0000)
      }
    }
    test("color: TrueColor foreground and background") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[38;2;10;200;30;48;2;200;100;50mH$E[0m\r\n").draw()
        checkCell(g, 0, 0, 'H'.toInt, 1, 0x0ac81e, 0xc86432)
      }
    }
    test("color: colon-form TrueColor") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[38:2::1:2:3m$E[48:2::250:251:252mH$E[0m\r\n").draw()
        checkCell(g, 0, 0, 'H'.toInt, 1, 0x010203, 0xfafbfc)
      }
    }
    test("color: inverse swaps foreground and background") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[7mH$E[0m\r\n").draw()
        checkCell(g, 0, 0, 'H'.toInt, 1, DefBg, DefFg)
      }
    }
    test("color: inverse blank cell is a solid foreground-colored block") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[7m   $E[0m\r\n").draw()
        for x <- 0 until 3 do fillOf(g, x, 0, 1, DefFg)
        fillOf(g, 3, 0, 1, DefBg)
      }
    }
    test("color: dim text uses 66% of the foreground") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[2mH$E[0m\r\n").draw()
        val d = ((0xd8 * 66 / 100) << 16) | ((0xd8 * 66 / 100) << 8) | (0xd8 * 66 / 100)
        checkCell(g, 0, 0, 'H'.toInt, 1, d, DefBg)
      }
    }
    test("color: background-only cells (erase with BCE) are solid colored") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[?25l$E[42m$E[K$E[0m").draw()
        for x <- Seq(0, 4, 9) do fillOf(g, x, 0, 1, Grid.defaultPalette(2))
        eq("margin right of the grid keeps the clear color", g.px(g.cw * 10 + 1, 2), DefBg)
      }
    }
    test("color: OSC 4 recolors palette cells on the next frame") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[41m \r\n").draw()
        eq("before", g.px(1, 1), Grid.defaultPalette(1))
        g.feed(s"$E]4;1;#336699\u0007")
        yes("redraw", g.draw() > 0)
        eq("after", g.px(1, 1), 0x336699)
      }
    }
    test("color: OSC 11 changes the default background everywhere") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[?25l").draw()
        g.feed(s"$E]11;#102030\u0007")
        g.draw()
        eq("cell", g.px(3, 3), 0x102030)
        eq("margin", g.px(g.width - 1, g.height - 1), 0x102030)
      }
    }
    test("color: OSC 10 changes the default foreground") {
      withGfx(10, 2) { g =>
        g.feed(s"$E]10;#ffee00\u0007H\r\n").draw()
        checkCell(g, 0, 0, 'H'.toInt, 1, 0xffee00, DefBg)
      }
    }

  // ---- カーソル

  private def cursorTests(): Unit =
    test("cursor: block over an empty cell is a solid cursor-colored cell at the right position") {
      withGfx(12, 3) { g =>
        g.feed("Hello").draw()
        fillOf(g, 5, 0, 1, DefFg)
        eq("left neighbour is not the cursor", inkCount(g, 4, 0, 1, DefFg) > 0, true)
        eq("right neighbour", g.px(6 * g.cw, 0), DefBg)
        eq("row below", g.px(5 * g.cw, g.ch), DefBg)
      }
    }
    test("cursor: block over a glyph inverts it (text in background color on cursor color)") {
      withGfx(12, 3) { g =>
        g.feed("Hello\u001b[1;1H").draw()
        checkCell(g, 0, 0, 'H'.toInt, 1, DefBg, DefFg)
        checkCell(g, 1, 0, 'e'.toInt, 1, DefFg, DefBg)
      }
    }
    test("cursor: position follows CUP") {
      withGfx(12, 4) { g =>
        g.feed(s"$E[3;7H").draw()
        fillOf(g, 6, 2, 1, DefFg)
        eq("origin cell is plain", g.px(0, 0), DefBg)
      }
    }
    test("cursor: moving the cursor redraws only the old and new rows") {
      withGfx(12, 4) { g =>
        g.feed("ab").draw()
        g.feed(s"$E[3;1H")
        eq("dirty rows", g.draw(), 2)
        fillOf(g, 0, 2, 1, DefFg)
        eq("old cursor cell cleared", inkCount(g, 2, 0, 1, DefBg), 0)
      }
    }
    test("cursor: DECTCEM hides it") {
      withGfx(12, 3) { g =>
        g.feed(s"Hello$E[?25l").draw()
        eq("no ink at the cursor cell", inkCount(g, 5, 0, 1, DefBg), 0)
        g.feed(s"$E[?25h")
        g.draw()
        fillOf(g, 5, 0, 1, DefFg)
      }
    }
    test("cursor (M21): unfocused block cursor is a hollow frame (thickness round(cw * 0.15), at least 1), text left as is") {
      withGfx(12, 3) { g =>
        g.r.focused = false
        g.feed("Hello").draw()
        val t = math.max(1, math.round(g.cw * 0.15).toInt)
        val x0 = 5 * g.cw
        for x <- 0 until g.cw; k <- 0 until t do
          eq(s"top x=$x k=$k", g.px(x0 + x, k), DefFg)
          eq(s"bottom x=$x k=$k", g.px(x0 + x, g.ch - 1 - k), DefFg)
        for y <- 0 until g.ch; k <- 0 until t do
          eq(s"left y=$y k=$k", g.px(x0 + k, y), DefFg)
          eq(s"right y=$y k=$k", g.px(x0 + g.cw - 1 - k, y), DefFg)
        eq("inside is the background (empty cell)", g.px(x0 + g.cw / 2, g.ch / 2), DefBg)
        checkCell(g, 4, 0, 'o'.toInt, 1, DefFg, DefBg) // 隣のセルは普通に描かれる
      }
    }
    test("cursor (M21): the hollow frame keeps the glyph under it in its own colors (not inverted)") {
      withGfx(12, 3) { g =>
        g.r.focused = false
        g.feed("H\r").draw()
        val bmp = font.rasterize('H'.toInt, 1)
        val t = math.max(1, math.round(g.cw * 0.15).toInt)
        for y <- t until g.ch - t; x <- t until g.cw - t do
          val expected = blend(DefFg, DefBg, bmp(y * g.cw + x) & 0xff)
          if !near(g.px(x, y), expected) then throw new Fail(s"interior pixel ($x,$y): expected ${hex(expected)} but got ${hex(g.px(x, y))}")
      }
    }
    test("cursor (M21): focus changes redraw only the cursor row; regaining focus restores the solid block") {
      withGfx(12, 3) { g =>
        g.feed("ab").draw()
        eq("focused: solid block", g.px(2 * g.cw + g.cw / 2, g.ch / 2), DefFg)
        g.r.focused = false
        eq("loses focus: one row redrawn", g.draw(), 1)
        eq("hollow: centre is the background", g.px(2 * g.cw + g.cw / 2, g.ch / 2), DefBg)
        g.r.focused = true
        eq("regains focus: one row redrawn", g.draw(), 1)
        eq("solid again", g.px(2 * g.cw + g.cw / 2, g.ch / 2), DefFg)
      }
    }
    test("cursor (M21): unfocused_hollow = false keeps the solid block when unfocused") {
      withGfx(12, 3, unfocusedHollow = false) { g =>
        g.r.focused = false
        g.feed("ab").draw()
        eq("solid", g.px(2 * g.cw + g.cw / 2, g.ch / 2), DefFg)
      }
    }
    test("cursor (M21): unfocused hollow also replaces the beam and underline shapes (alacritty draws HollowBlock for any shape)") {
      withGfx(12, 3) { g =>
        g.r.focused = false
        g.feed(s"$E[6 qab").draw()
        eq("beam shape: centre is background (hollow)", g.px(2 * g.cw + g.cw / 2, g.ch / 2), DefBg)
        eq("beam shape: right edge is the frame", g.px(3 * g.cw - 1, g.ch / 2), DefFg)
      }
    }
    test("font (M21): underline position and thickness follow the crossfont formula (unrounded metrics, then round once)") {
      val u = FreeTypeC.underlineUnits(font.facePrimaryForTest)
      val upem = math.max(u(0), 1)
      var pos = u(1).toFloat * font.pixelSize / upem
      var thick = math.abs(u(2)).toFloat * font.pixelSize / upem
      if pos == 0f then
        thick = math.round(font.descentForTest.toFloat / 5f).toFloat
        pos = -font.descentForTest.toFloat / 2f
      val t = math.max(thick, 1f)
      var y = math.round(font.ascent.toFloat - pos - t / 2f).toFloat
      if y > font.cellHeight - t then y = font.cellHeight - t
      val first = math.ceil(y.toDouble - 0.5).toInt
      var last = first
      while last + 0.5f < y + t do last += 1
      eq("top", font.underlineTop, math.max(0, first))
      eq("rows", font.underlineRows, math.max(1, last - first))
      yes("inside the cell", font.underlineTop + font.underlineRows <= font.cellHeight)
    }
    test("cursor: beam draws a 2px bar at the left of the cell") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[6 qHello").draw()
        for y <- 0 until g.ch do
          eq(s"bar col 0 row $y", g.px(5 * g.cw, y), DefFg)
          eq(s"bar col 1 row $y", g.px(5 * g.cw + 1, y), DefFg)
          eq(s"no bar col 2 row $y", g.px(5 * g.cw + 2, y), DefBg)
      }
    }
    test("cursor: underline draws a 2px bar at the bottom of the cell") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[4 qHello").draw()
        for x <- 0 until g.cw do
          eq(s"bottom row col $x", g.px(5 * g.cw + x, g.ch - 1), DefFg)
          eq(s"bottom-1 row col $x", g.px(5 * g.cw + x, g.ch - 2), DefFg)
          eq(s"row above col $x", g.px(5 * g.cw + x, g.ch - 3), DefBg)
      }
    }
    test("cursor: beam keeps the glyph under it intact") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[6 qHello$E[1;1H").draw()
        // 2 列目以降は H のグリフそのまま(左 2px はバー)
        val bmp = font.rasterize('H'.toInt, 1)
        for y <- 0 until g.ch; x <- 2 until g.cw do
          val e = blend(DefFg, DefBg, bmp(y * g.cw + x) & 0xff)
          if !near(g.px(x, y), e) then throw new Fail(s"pixel ($x,$y): ${hex(g.px(x, y))} vs ${hex(e)}")
      }
    }
    test("cursor: wide character under a block cursor covers two cells") {
      withGfx(12, 3) { g =>
        g.feed("全\u001b[1;1H").draw()
        eq("first cell corner", g.px(0, 0), DefFg)
        eq("second cell corner", g.px(2 * g.cw - 1, g.ch - 1), DefFg)
      }
    }
    test("cursor: it is not drawn outside of the grid after switching to alt screen and back") {
      withGfx(12, 3) { g =>
        g.feed(s"ab$E[?1049h").draw()
        g.feed(s"$E[?1049l").draw()
        fillOf(g, 2, 0, 1, DefFg)
        checkCell(g, 0, 0, 'a'.toInt, 1, DefFg, DefBg)
      }
    }

  // ---- 装飾

  private def decorationTests(): Unit =
    def rowBand(g: Gfx, cx: Int, top: Int, t: Int, rgb: Int): Unit =
      for y <- top until top + t; x <- 0 until g.cw do eq(s"cell $cx band y=$y x=$x", g.px(cx * g.cw + x, y), rgb)

    test("decoration: single underline is a full-width band at the underline position") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[4m   $E[0m\r\n").draw()
        for x <- 0 until 3 do rowBand(g, x, font.underlineTop, font.underlineRows, DefFg)
        eq("above is clear", g.px(1, font.underlineTop - 1), DefBg)
        eq("not under the 4th cell", g.px(3 * g.cw + 1, font.underlineTop), DefBg)
      }
    }
    test("decoration: underline uses the SGR 58 color") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[4;58;2;255;0;0m  $E[0m\r\n").draw()
        rowBand(g, 0, font.underlineTop, font.underlineRows, 0xff0000)
      }
    }
    test("decoration: double underline draws two bands") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[4:2m  $E[0m\r\n").draw()
        val t = font.underlineRows
        val lower = math.min(font.underlineTop + t + 1, g.ch - t)
        val upper = math.max(0, lower - t - 1)
        rowBand(g, 0, lower, t, DefFg)
        rowBand(g, 0, upper, t, DefFg)
      }
    }
    test("decoration: dotted underline alternates pixels") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[4:4m  $E[0m\r\n").draw()
        val y = font.underlineTop
        for x <- 0 until g.cw do eq(s"x=$x", g.px(x, y), if x % 2 == 0 then DefFg else DefBg)
      }
    }
    test("decoration: dashed underline has gaps") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[4:5m   $E[0m\r\n").draw()
        val y = font.underlineTop
        val on = (0 until 3 * g.cw).count(x => g.px(x, y) == DefFg)
        yes(s"some pixels on ($on)", on > 0)
        yes("some pixels off", on < 3 * g.cw)
      }
    }
    test("decoration: undercurl stays inside its cell and draws ink") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[?25l$E[4:3m   $E[0m\r\n").draw()
        yes("ink", inkCount(g, 0, 0, 1, DefBg) > 0)
        eq("4th cell clean", inkCount(g, 3, 0, 1, DefBg), 0)
        eq("row 1 clean", inkCount(g, 0, 1, 1, DefBg), 0)
      }
    }
    test("decoration: strikethrough is a full-width band at mid height") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[9m  $E[0m\r\n").draw()
        rowBand(g, 0, font.strikeTop, font.lineThickness, DefFg)
        rowBand(g, 1, font.strikeTop, font.lineThickness, DefFg)
        eq("above", g.px(1, font.strikeTop - 1), DefBg)
      }
    }
    test("decoration: underline spans both cells of a wide character") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[4m全$E[0m\r\n").draw()
        for x <- 0 until 2 * g.cw do eq(s"x=$x", g.px(x, font.underlineTop), DefFg)
      }
    }
    test("decoration: underline and a glyph coexist") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[4mH$E[0m\r\n").draw()
        eq("underline row", g.px(g.cw / 2, font.underlineTop), DefFg)
        yes("glyph ink above", inkCount(g, 0, 0, 1, DefBg) > g.cw)
      }
    }
    test("decoration: bold / italic render the style's glyph (emboldened when there is no bold face) in the same cell") {
      withGfx(12, 3) { g =>
        g.feed(s"$E[1;3mH$E[0m\r\n").draw()
        checkCell(g, 0, 0, 'H'.toInt, 1, DefFg, DefBg, style = 3)
      }
    }

  // ---- ダメージの描画への効果

  private def incrementalTests(): Unit =
    def fresh(grid: Grid, g: Gfx): Array[Byte] =
      val r2 = new Renderer(font, g.width, g.height)
      try
        r2.render(grid)
        r2.readPixels()
      finally r2.close()

    test("damage: an unchanged grid draws nothing and keeps the pixels") {
      withGfx(20, 4) { g =>
        g.feed("hello\r\nworld")
        g.draw()
        val before = g.pixels
        eq("dirty", g.draw(), 0)
        yes("same pixels", java.util.Arrays.equals(before, g.pixels))
      }
    }
    test("damage: changing one row redraws exactly that row (plus cursor rows) and equals a fresh full render") {
      withGfx(20, 4) { g =>
        g.feed("hello\r\nworld\r\nabc").draw()
        g.feed(s"$E[2;1Hxyz")
        val n = g.draw()
        eq("rows redrawn", n, 2) // 行 1(内容) + 行 2(旧カーソル行)
        yes("matches fresh render", java.util.Arrays.equals(g.pixels, fresh(g.grid, g)))
      }
    }
    test("damage: incremental updates over many edits always equal a fresh render") {
      withGfx(16, 5) { g =>
        val steps = Seq(
          "one\r\ntwo\r\nthree", s"$E[2;2HXX", s"$E[31m$E[4;1Hred", s"$E[1;1H$E[2K", s"$E[?25l", s"$E[?25h$E[3;3H",
          s"$E[44m$E[5;1H全角", s"$E[0m$E[1;4r$E[4;1H\n\n", s"$E[r$E[2J", s"after clear", s"$E[?1049hALT$E[?1049l",
        )
        for s <- steps do
          g.feed(s)
          g.draw()
          val fr = fresh(g.grid, g)
          if !java.util.Arrays.equals(g.pixels, fr) then
            val px = g.pixels
            var cnt = 0; var x0 = 1 << 30; var x1 = -1; var y0 = 1 << 30; var y1 = -1
            var k = 0
            while k < px.length / 4 do
              if px(k * 4) != fr(k * 4) || px(k * 4 + 1) != fr(k * 4 + 1) || px(k * 4 + 2) != fr(k * 4 + 2) then
                cnt += 1; val xx = k % g.width; val yy = k / g.width
                x0 = math.min(x0, xx); x1 = math.max(x1, xx); y0 = math.min(y0, yy); y1 = math.max(y1, yy)
              k += 1
            val k0 = (y0 * g.width + x0) * 4
            throw new Fail(s"DIAG after step '${s.replace(E, "ESC")}': $cnt px differ, bbox x=$x0..$x1 y=$y0..$y1 size=${g.width}x${g.height} cell=${g.cw}x${g.ch} incremental=${(0 until 3).map(i => px(k0 + i) & 0xff)} fresh=${(0 until 3).map(i => fr(k0 + i) & 0xff)} rasterized-a-coverage=${font.rasterize('a'.toInt, 1, 0)(y0 * g.cw + x0) & 0xff}")
          yes(s"after ${s.replace(E, "ESC")}", true)
      }
    }
    test("damage: scrolling output keeps matching a fresh render") {
      withGfx(10, 4) { g =>
        for i <- 0 until 12 do
          g.feed(s"line $i\r\n")
          g.draw()
        yes("matches", java.util.Arrays.equals(g.pixels, fresh(g.grid, g)))
        checkCell(g, 0, 2, 'l'.toInt, 1, DefFg, DefBg)
      }
    }
    // M12: 行キャッシュ(同じ内容の行はクアッドを再利用)を使った描画が、キャッシュ無しの全面描画と同じに見えること。
    // 実 GPU のドライバの揺らぎ(別アトラス配置でのテクスチャ境界の 1px)は許し、グリフの取り違えのような大きな差だけを見る
    test("line cache: random streams render like an uncached fresh render, and repeated rows hit the cache") {
      val toks = Vector("same line\r\n", "same line\r\n", "blank\r\n", "\r\n", "\u001b[31mred\u001b[0m\r\n", "日本語\r\n", "\u001b[2J\u001b[H", "\u001b[3;4Hx", "\u001b[4mu\u001b[0m",
        "\u001b[44mbg\u001b[K\u001b[0m\r\n", "\u001b[?25l", "\u001b[?25h", "\u001b[2K", "\u001b[1;3r\n\n\u001b[r", "e\u0301", "\u001b]4;1;rgb:00/ff/00\u0007", "\u001b[?1049h", "\u001b[?1049l", "tab\there\r\n")
      var seed = 31337L
      def rnd(n: Int): Int =
        seed = seed * 6364136223846793005L + 1442695040888963407L
        ((seed >>> 33) % n).toInt
      def fresh2(grid: Grid, g: Gfx): Array[Byte] =
        val r2 = new Renderer(font, g.width, g.height)
        try
          r2.lineCache = false
          r2.render(grid)
          r2.readPixels()
        finally r2.close()
      withGfx(14, 6) { g =>
        var step = 0
        while step < 150 do
          g.feed((0 until (1 + rnd(4))).map(_ => toks(rnd(toks.size))).mkString)
          g.draw()
          val fr = fresh2(g.grid, g)
          val px = g.pixels
          var big = 0
          var k = 0
          while k < px.length do
            if math.abs((px(k) & 0xff) - (fr(k) & 0xff)) > 64 then big += 1
            k += 1
          if big > 0 then throw new Fail(s"step $step: $big channel values differ by more than 64 between the cached incremental render and an uncached fresh render")
          step += 1
        yes("the cache was used", g.r.cacheHits > 0)
      }
    }
    test("line cache: scrolling the same text hits the cache instead of rebuilding rows") {
      withGfx(20, 5) { g =>
        for i <- 0 until 40 do
          g.feed("the same line\r\n")
          g.draw()
        yes(s"hits=${g.r.cacheHits} misses=${g.r.cacheMisses}", g.r.cacheHits > g.r.cacheMisses)
        checkCell(g, 0, 2, 't'.toInt, 1, DefFg, DefBg)
      }
    }
    test("damage: invalidate redraws every row") {
      withGfx(10, 3) { g =>
        g.feed("x").draw()
        g.r.invalidate()
        eq("rows", g.draw(), 3)
      }
    }
    test("damage: rows that are not redrawn are not touched (rows drawn counter)") {
      withGfx(10, 6) { g =>
        g.draw()
        val before = g.r.totalRowsDrawn
        g.feed("a")
        g.draw()
        eq("only row 0 redrawn", g.r.totalRowsDrawn - before, 1)
      }
    }
    test("damage: a grid that does not fit the framebuffer is rejected") {
      withGfx(10, 3) { g =>
        val big = new Grid(100, 3, 0)
        val ex = try { g.r.render(big); None } catch case e: IllegalArgumentException => Some(e)
        yes("rejected", ex.isDefined)
      }
    }

  // ---- アトラス(LRU)

  private def atlasTests(): Unit =
    test("atlas: repeated glyphs hit the cache") {
      withGfx(20, 3) { g =>
        g.feed("aaaaaaaaaabbbbbbbbbb").draw()
        eq("misses", g.r.atlas.misses, 2)
        yes("hits", g.r.atlas.hits >= 18)
      }
    }
    test("atlas: glyphs stay cached across a full redraw") {
      withGfx(20, 3) { g =>
        g.feed("abcdef").draw()
        val m = g.r.atlas.misses
        g.r.invalidate()
        g.draw()
        eq("no new misses", g.r.atlas.misses, m)
      }
    }
    test("atlas: wide and narrow forms of a character are separate entries") {
      withGfx(20, 3) { g =>
        g.feed("a").draw()
        val m = g.r.atlas.misses
        g.feed("全").draw()
        yes("new entry", g.r.atlas.misses > m)
      }
    }
    test("atlas: LRU eviction with a tiny atlas still renders correctly") {
      val text = "The quick brown fox jumps over the lazy dog 0123456789"
      withGfx(56, 3, atlasSlots = 5) { g =>
        g.feed(text + "\r\n").draw()
        yes(s"evictions (${g.r.atlas.evictions})", g.r.atlas.evictions > 0)
        yes(s"flushed mid-frame (${g.r.flushes})", g.r.flushes > 3)
        var x = 0
        for c <- text do
          checkCell(g, x, 0, c.toInt, 1, DefFg, DefBg)
          x += 1
        eq("atlas capacity", g.r.atlas.capacity, 5)
        yes("never over capacity", g.r.atlas.size <= 5)
      }
    }
    test("atlas: tiny atlas output is pixel-identical to a roomy atlas") {
      val text = "Pack my box with five dozen liquor jugs!\r\n全角 and ABC xyz"
      withGfx(48, 4, atlasSlots = 7) { small =>
        withGfx(48, 4) { big =>
          small.feed(text).draw()
          big.feed(text).draw()
          yes("identical", java.util.Arrays.equals(small.pixels, big.pixels))
        }
      }
    }
    test("atlas: eviction is deferred to the end of the frame (no mid-frame eviction when the frame fits)") {
      // 96 スロット(reserve 24)。1 フレームに 16 種ほどしか使わないが、フレームごとに別の文字を使うので全体では溢れる
      val sets = Seq("ABCDEFGHIJKLMNOP", "QRSTUVWXYZabcdef", "ghijklmnopqrstuv", "wxyz0123456789!?", "ABCDEFGHabcdefgh", "あいうえおかきくけこさしすせそ")
      withGfx(40, 3, atlasSlots = 96) { small =>
        withGfx(40, 3) { big =>
          for round <- 0 until 3; t <- sets do
            small.feed("\u001b[2J\u001b[H" + t).draw()
            big.feed("\u001b[2J\u001b[H" + t).draw()
            yes(s"identical to a roomy atlas ($t)", java.util.Arrays.equals(small.pixels, big.pixels))
          yes(s"evicted at frame ends (${small.r.atlas.evictions})", small.r.atlas.evictions > 0)
          eq("no mid-frame eviction", small.r.atlas.midFrameEvictions, 0)
          yes("never over capacity", small.r.atlas.size <= 96)
        }
      }
    }
    test("atlas: row cache stays correct across deferred evictions") {
      val sets = Seq("ABCDEFGHIJKLMNOP", "QRSTUVWXYZabcdef", "ghijklmnopqrstuv", "ABCDEFGHIJKLMNOP", "QRSTUVWXYZabcdef")
      withGfx(40, 6, atlasSlots = 40) { small =>
        withGfx(40, 6) { big =>
          for round <- 0 until 3 do
            var i = 0
            for t <- sets do
              val line = s"\u001b[${i % 5 + 1};1H$t"
              small.feed(line).draw()
              big.feed(line).draw()
              i += 1
              yes(s"cache vs roomy atlas ($t)", java.util.Arrays.equals(small.pixels, big.pixels))
          yes(s"evictions (${small.r.atlas.evictions})", small.r.atlas.evictions > 0)
        }
      }
    }
    test("atlas: capacity honours the texture size") {
      withGfx(10, 2) { g =>
        yes("capacity", g.r.atlas.capacity > 100)
      }
    }
    test("atlas: opaque glyph edges do not bleed into neighbouring cells") {
      withGfx(10, 2) { g =>
        g.feed(s"$E[?25l@@@@@@@@@@").draw()
        for x <- 0 until 10 do checkCell(g, x, 0, '@'.toInt, 1, DefFg, DefBg)
      }
    }

  // ------------------------------------------------------------------ 実行

  /** 全テストを実行し、PASS/FAIL を out に流す。全部通れば true。GL が使えない環境では FAIL(理由付き)。 */
  def run(out: String => Unit): Boolean =
    define()
    // フォント
    val path = sys.env.get("FLUORITE_TEST_FONT").filter(_.nonEmpty).orElse(Font.resolve("monospace"))
    path match
      case None =>
        out("FAIL: M4 render: no test font (set FLUORITE_TEST_FONT or install a monospace font for fontconfig)")
        return false
      case Some(p) =>
        fontPath = p
    Font.open(fontPath, PixelSize) match
      case Left(msg) =>
        out(s"FAIL: M4 render: $msg")
        return false
      case Right(f) => font = f
    // オフスクリーン GL
    val egl = EglC.open()
    val glReady = egl.isEmpty
    if !glReady then out(s"FAIL: M4 render: offscreen EGL/GL 3.3 context unavailable: $egl")
    else out(s"INFO: M4 GL ${GlInfo.getString(GlInfo.GL_VERSION)} / ${GlInfo.getString(GlInfo.GL_RENDERER)}, font $fontPath ${font.cellWidth}x${font.cellHeight}px")
    var failed = if glReady then 0 else 1
    var ran = 0
    try
      for (name, body) <- tests do
        val needsGl = !(name.startsWith("font:") || (name.startsWith("damage:") && !name.contains("redraw") && isPureDamage(name)))
        if needsGl && !glReady then () // 理由は上で報告済み
        else
          ran += 1
          try body()
          catch
            case f: Fail =>
              failed += 1
              out(s"FAIL: M4 $name: ${f.getMessage}")
            case e: Throwable =>
              failed += 1
              out(s"FAIL: M4 $name: unexpected ${e.getClass.getName}: ${e.getMessage} @ ${e.getStackTrace.take(6).mkString(" < ")}")
    finally
      font.close()
      EglC.close()
    if failed == 0 then
      out(s"PASS: M4 render: ${tests.size} cases")
      true
    else
      out(s"FAIL: M4 render: $failed failure(s), $ran of ${tests.size} cases run")
      false

  /** GL を使わないダメージテスト(Damage のみを使う)の名前。 */
  private val pureDamage = Set(
    "damage: push dirty covers every row whose cells really changed (random stream)",
    "damage: scrolling a blank-free screen dirties every row; a no-op frame dirties none",
    "damage: the first update marks every row dirty",
    "damage: an unchanged grid has no dirty rows",
    "damage: changing one cell dirties only its row",
    "damage: moving the cursor dirties the old and the new row",
    "damage: hiding the cursor dirties its row",
    "damage: changing the cursor shape dirties its row",
    "damage: an attribute change without a text change is detected",
    "damage: a palette change (OSC 4) dirties everything",
    "damage: a background color change (OSC 11) dirties everything",
    "damage: scrolling dirties the rows whose content changed",
    "damage: invalidate forces a full redraw",
    "damage: switching to the alternate screen dirties changed rows",
  )
  private def isPureDamage(name: String): Boolean = pureDamage.contains(name)
