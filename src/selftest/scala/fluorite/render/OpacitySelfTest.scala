package fluorite.render

import fluorite.c.{EglC, GlInfo}
import fluorite.core.{Config, Grid, VtParser}

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable.ArrayBuffer

/**
 * M22 のテスト(`--selftest` から実行): 背景の透過(`[window] opacity`)。
 * 設定のパース(GL 不要)と、オフスクリーンの FBO を RGBA で読んだ結果(premultiplied)を検証する。
 * RenderSelfTest と同じ作法で、フォントは環境変数 FLUORITE_TEST_FONT、無ければ fontconfig の monospace。
 */
object OpacitySelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private val E = "\u001b"
  private val DefBg = 0x181818
  private val PixelSize = 16

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  private def near(label: String, actual: Int, expected: Int, tol: Int = 2): Unit =
    if math.abs(actual - expected) > tol then throw new Fail(s"$label: expected <$expected> ±$tol but got <$actual>")

  private val tests = ArrayBuffer.empty[(String, Boolean, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, false, () => body))
  private def glTest(name: String)(body: => Unit): Unit = tests += ((name, true, () => body))

  private var fontPath = ""
  private var font: Font = null

  // ------------------------------------------------------------------ 設定(GL 不要)

  private def load(text: String): Config.Loaded =
    Config.parse(text, Some("/cfg"), "test.toml", _ => None) match
      case Right(l) => l
      case Left(e) => throw new Fail(s"unexpected config error: $e")

  private def parseTests(): Unit =
    test("config: opacity defaults to 1.0 with no warning") {
      val l = load("")
      eq("opacity", l.config.window.opacity, 1.0f)
      eq("warnings", l.warnings, Vector())
    }
    test("config: opacity = 0.85 and an integer opacity = 1 are accepted without warnings") {
      val a = load("[window]\nopacity = 0.85\n")
      eq("0.85", a.config.window.opacity, 0.85f)
      eq("warnings 0.85", a.warnings, Vector())
      val b = load("[window]\nopacity = 1\n")
      eq("1", b.config.window.opacity, 1.0f)
      eq("warnings 1", b.warnings, Vector())
      val c = load("[window]\nopacity = 0\n")
      eq("0", c.config.window.opacity, 0.0f)
      eq("warnings 0", c.warnings, Vector())
    }
    test("config: an out-of-range opacity is clamped with a warning") {
      val hi = load("[window]\nopacity = 1.5\n")
      eq("1.5 clamped", hi.config.window.opacity, 1.0f)
      yes("warning for 1.5", hi.warnings.exists(_.startsWith("window.opacity: ")))
      val lo = load("[window]\nopacity = -0.2\n")
      eq("-0.2 clamped", lo.config.window.opacity, 0.0f)
      yes("warning for -0.2", lo.warnings.exists(_.startsWith("window.opacity: ")))
    }

  // ------------------------------------------------------------------ 描画(RGBA、premultiplied)

  private final class Gfx(val cols: Int, val rows: Int, opacity: Float):
    val grid = new Grid(cols, rows, 50)
    private val parser = new VtParser(grid)
    val cw: Int = font.cellWidth
    val ch: Int = font.cellHeight
    val width: Int = cols * cw + 3 // 右と下に余白
    val height: Int = rows * ch + 2
    val r = new Renderer(font, width, height, 1024, Int.MaxValue, opacity = opacity)
    private var pix: Array[Byte] = new Array[Byte](0)

    def feed(s: String): Gfx =
      parser.advance(s.getBytes(UTF_8))
      this

    def draw(): Int =
      val n = r.render(grid)
      pix = r.readPixels()
      n

    /** (x, y) は FBO の左上原点。(R, G, B, A)。 */
    def rgba(x: Int, y: Int): (Int, Int, Int, Int) =
      val o = (y * width + x) * 4
      (pix(o) & 0xff, pix(o + 1) & 0xff, pix(o + 2) & 0xff, pix(o + 3) & 0xff)

    def close(): Unit = r.close()

  private def withGfx(cols: Int, rows: Int, opacity: Float)(body: Gfx => Unit): Unit =
    val g = new Gfx(cols, rows, opacity)
    try body(g)
    finally g.close()

  private def half(c: Int): Int = math.round(c * 0.5f)

  /** 文字 c の濃度が最大の画素(セル内の x, y と濃度)。 */
  private def inkPeak(c: Char): (Int, Int, Int) =
    val bmp = font.rasterize(c.toInt, 1)
    var best = -1
    var bi = 0
    var i = 0
    while i < bmp.length do
      val v = bmp(i) & 0xff
      if v > best then
        best = v
        bi = i
      i += 1
    (bi % font.cellWidth, bi / font.cellWidth, best)

  private def renderTests(): Unit =
    glTest("render: the default background and the margin are premultiplied clear values (opacity 0.5)") {
      withGfx(20, 4, 0.5f) { g =>
        g.feed(s"$E[?25l").feed("ab").draw()
        val (r, gg, b, a) = g.rgba(10 * g.cw + 1, 1 * g.ch + 1) // 空のセル
        near("cell R", r, half((DefBg >> 16) & 0xff))
        near("cell G", gg, half((DefBg >> 8) & 0xff))
        near("cell B", b, half(DefBg & 0xff))
        near("cell A", a, 128)
        val (mr, _, _, ma) = g.rgba(g.cols * g.cw + 1, 1) // 右の余白
        near("margin R", mr, half((DefBg >> 16) & 0xff))
        near("margin A", ma, 128)
        val (_, _, _, ba) = g.rgba(1, g.rows * g.ch + 1) // 下の余白
        near("bottom margin A", ba, 128)
      }
    }
    glTest("render: opacity 1.0 leaves every alpha at 255") {
      withGfx(20, 4, 1f) { g =>
        g.feed(s"$E[?25l").feed("ab").draw()
        eq("cell", g.rgba(10 * g.cw + 1, 1 * g.ch + 1), (0x18, 0x18, 0x18, 255))
        eq("margin", g.rgba(g.cols * g.cw + 1, 1)._4, 255)
      }
    }
    glTest("render: glyph pixels and SGR backgrounds stay opaque") {
      withGfx(20, 4, 0.5f) { g =>
        g.feed(s"$E[?25l").feed("W").feed(s"$E[48;2;10;200;30m  $E[0m").draw()
        val (px, py, cov) = inkPeak('W')
        yes(s"W has strong ink (peak $cov)", cov >= 200)
        val (_, _, _, a) = g.rgba(px, py)
        // alpha = cov + clear alpha * (1 - cov)
        near("glyph alpha", a, math.round(cov + 128.0 * (255 - cov) / 255.0).toInt)
        // 色付きの背景(SGR 48;2)は opacity に関係なく不透明: 2 セル目(桁 1)の左上の隅
        eq("SGR background", g.rgba(g.cw + 1, 1), (10, 200, 30, 255))
        eq("SGR background (2nd cell)", g.rgba(2 * g.cw + 1, 1), (10, 200, 30, 255))
      }
    }
    glTest("render: partial redraws do not accumulate the opacity") {
      withGfx(20, 4, 0.5f) { g =>
        g.feed(s"$E[?25l").feed("aXY").draw()
        val (px, py, cov) = inkPeak('a')
        val gy = 1 * g.ch + py
        // 行 1(桁 0)に 'a' を書き直す。他の文字を替えて、毎回その行だけが部分更新される
        g.feed(s"$E[2;1Ha")
        g.draw()
        val glyph0 = g.rgba(px, gy)._4
        val empty0 = g.rgba(10 * g.cw + 1, 1 * g.ch + 1)
        near("empty cell A after 1st partial", empty0._4, 128)
        near("empty cell R after 1st partial", empty0._1, half((DefBg >> 16) & 0xff))
        for k <- 1 to 3 do
          g.feed(s"$E[2;1Ha" + ("QZK".charAt(k - 1)).toString)
          val n = g.draw()
          yes(s"step $k redraws something", n > 0)
          val e = g.rgba(10 * g.cw + 1, 1 * g.ch + 1)
          near(s"empty cell A step $k", e._4, empty0._4)
          near(s"empty cell R step $k", e._1, empty0._1)
          near(s"glyph A step $k", g.rgba(px, gy)._4, glyph0)
          // 触っていない行 0 の空きも保たれる
          near(s"untouched row A step $k", g.rgba(10 * g.cw + 1, 1)._4, 128)
        yes(s"glyph has ink (peak $cov)", cov > 0)
      }
    }

  def run(out: String => Unit): Boolean =
    parseTests()
    val path = sys.env.get("FLUORITE_TEST_FONT").filter(_.nonEmpty).orElse(Font.resolve("monospace"))
    path match
      case None =>
        out("FAIL: M22 opacity: no test font (set FLUORITE_TEST_FONT or install a monospace font for fontconfig)")
        return false
      case Some(p) => fontPath = p
    Font.open(fontPath, PixelSize) match
      case Left(msg) =>
        out(s"FAIL: M22 opacity: $msg")
        return false
      case Right(f) => font = f
    renderTests()
    val egl = EglC.open()
    val glReady = egl.isEmpty
    if !glReady then out(s"FAIL: M22 opacity: offscreen EGL/GL 3.3 context unavailable: $egl")
    else out(s"INFO: M22 GL ${GlInfo.getString(GlInfo.GL_VERSION)} / ${GlInfo.getString(GlInfo.GL_RENDERER)}, font $fontPath ${font.cellWidth}x${font.cellHeight}px")
    var failed = if glReady then 0 else 1
    var ran = 0
    try
      for (name, needsGl, body) <- tests do
        if needsGl && !glReady then ()
        else
          ran += 1
          try body()
          catch
            case f: Fail =>
              failed += 1
              out(s"FAIL: M22 $name: ${f.getMessage}")
            case e: Throwable =>
              failed += 1
              out(s"FAIL: M22 $name: unexpected ${e.getClass.getName}: ${e.getMessage} @ ${e.getStackTrace.take(6).mkString(" < ")}")
    finally
      font.close()
      EglC.close()
    if failed == 0 then
      out(s"PASS: M22 opacity: ${tests.size} cases")
      true
    else
      out(s"FAIL: M22 opacity: $failed failure(s), $ran of ${tests.size} cases run")
      false
