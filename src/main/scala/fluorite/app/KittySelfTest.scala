package fluorite.app

import fluorite.c.EglC
import fluorite.core.*
import fluorite.render.{Font, Renderer}

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import scala.collection.mutable.ArrayBuffer

/**
 * M8 のテスト(`--selftest` から実行): sixel デコーダと画像のセル配置、同期出力(DEC 2026)、kitty keyboard protocol。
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

  // ------------------------------------------------------------------ sixel の道具

  private val Red = 0xffff0000
  private val Green = 0xff00ff00
  private val Blue = 0xff0000ff

  private def decode(body: String, maxW: Int = 4096, maxH: Int = 4096, bg: Int = 0x112233, transparent: Boolean = true): Either[String, SixelImage] =
    val d = new SixelDecoder(maxW, maxH, bg, transparent)
    body.getBytes(ISO_8859_1).foreach(b => d.put(b & 0xff))
    d.finish()

  private def img(body: String, maxW: Int = 4096, maxH: Int = 4096, bg: Int = 0x112233, transparent: Boolean = true): SixelImage =
    decode(body, maxW, maxH, bg, transparent) match
      case Right(i) => i
      case Left(e) => throw new Fail(s"sixel did not decode: $e")

  private def err(body: String, maxW: Int = 4096, maxH: Int = 4096): String =
    decode(body, maxW, maxH) match
      case Left(e) => e
      case Right(i) => throw new Fail(s"sixel should not decode but gave ${i.width}x${i.height}")

  private def dcs(body: String, params: String = ""): String = s"${E}P${params}q$body$E\\"

  private def gridWith(cols: Int, rows: Int, text: String = "", sb: Int = 100): Grid =
    val g = new Grid(cols, rows, sb)
    if text.nonEmpty then feed(g, text)
    g

  private def feed(g: Grid, text: String): Unit = new VtParser(g).advance(text.getBytes(ISO_8859_1))

  /** セルのタイル参照: (画像 id, 列, 行)。画像なしは (0,0,0)。 */
  private def tile(g: Grid, x: Int, y: Int): (Int, Int, Int) =
    val v = g.imageAt(x, y)
    (Grid.tileId(v), Grid.tileX(v), Grid.tileY(v))

  private def hasImage(g: Grid, x: Int, y: Int): Boolean = g.imageAt(x, y) != 0

  /** w x h(h は 6 の倍数)の単色画像の sixel 本体。 */
  private def solid(w: Int, h: Int, r: Int = 100, g: Int = 0, b: Int = 0): String =
    s"#1;2;$r;$g;$b" + (0 until h / 6).map(_ => s"!$w~").mkString("-")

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
      sixelDecoderTests()
      sixelGridTests()
      syncModeTests()
      kittyEncodeTests()
      kittyStateTests()
      glTests()

  // ---- sixel デコーダ

  private def sixelDecoderTests(): Unit =
    test("sixel: the smallest image, one color and one dot (1x6, top row set)") {
      val i = img("#0;2;100;0;0@")
      eq("size", (i.width, i.height), (1, 6))
      eq("dot", i.pixel(0, 0), Red)
      eq("below is transparent", i.pixel(0, 1) >>> 24, 0)
    }
    test("sixel: the six bits of a data character are the six rows, low bit on top") {
      val i = img("#0;2;100;0;0A") // 'A' = 0x41 → bit 1
      eq("row 1", i.pixel(0, 1), Red)
      eq("row 0", i.pixel(0, 0) >>> 24, 0)
      val j = img("#0;2;100;0;0_") // '_' = 0x5f → bit 5
      eq("row 5", j.pixel(0, 5), Red)
      eq("row 4", j.pixel(0, 4) >>> 24, 0)
      val k = img("#0;2;100;0;0~") // all six
      eq("all rows", (0 until 6).map(k.pixel(0, _)).toSet, Set(Red))
    }
    test("sixel: color definitions are percentages of 255") {
      eq("green", img("#1;2;0;100;0~").pixel(0, 0), Green)
      eq("blue", img("#2;2;0;0;100~").pixel(0, 0), Blue)
      eq("half", img("#3;2;50;0;0~").pixel(0, 0), 0xff800000)
      eq("rounding", img("#4;2;1;1;1~").pixel(0, 0), 0xff030303)
    }
    test("sixel: a color can be selected again after it was defined, and the current color persists across data") {
      val i = img("#1;2;100;0;0#2;2;0;0;100#1~~#2~")
      eq("red twice", (i.pixel(0, 0), i.pixel(1, 0)), (Red, Red))
      eq("then blue", i.pixel(2, 0), Blue)
    }
    test("sixel: the default palette is the VT340 colors (register 1 is blue-ish, 15 is light gray)") {
      eq("1", img("#1~").pixel(0, 0), 0xff3333cc)
      eq("15", img("#15~").pixel(0, 0), 0xffcccccc)
      eq("0 is black", img("#0~").pixel(0, 0), 0xff000000)
    }
    test("sixel: HLS color definitions (hue 0 is blue, 120 red, 240 green)") {
      eq("blue", img("#0;1;0;50;100~").pixel(0, 0), Blue)
      eq("red", img("#0;1;120;50;100~").pixel(0, 0), Red)
      eq("green", img("#0;1;240;50;100~").pixel(0, 0), Green)
      eq("gray", img("#0;1;0;50;0~").pixel(0, 0), 0xff808080)
    }
    test("sixel: ! repeats the next data character") {
      val i = img("#1;2;100;0;0!5~")
      eq("width", i.width, 5)
      eq("all set", (0 until 5).map(i.pixel(_, 3)).toSet, Set(Red))
      eq("repeat applies once", img("#1;2;100;0;0!3~~").width, 4)
      eq("without a count", img("#1;2;100;0;0!~").width, 1)
      eq("large", img("#1;2;100;0;0!4000~").width, 4000)
    }
    test("sixel: $ returns to the left edge of the same band and overwrites with the new color") {
      val i = img("#1;2;100;0;0!3~$#2;2;0;0;100!1~")
      eq("overwritten", i.pixel(0, 0), Blue)
      eq("kept", (i.pixel(1, 0), i.pixel(2, 0)), (Red, Red))
      eq("size", (i.width, i.height), (3, 6))
    }
    test("sixel: $ lets a second pass fill other dots of the same band (two colors per band)") {
      val i = img("#1;2;100;0;0@@$#2;2;0;0;100A")
      eq("top red", i.pixel(0, 0), Red)
      eq("second row blue", i.pixel(0, 1), Blue)
    }
    test("sixel: - starts the next band six rows lower") {
      val i = img("#1;2;100;0;0~-#2;2;0;100;0~")
      eq("size", (i.width, i.height), (1, 12))
      eq("first band", i.pixel(0, 5), Red)
      eq("second band", i.pixel(0, 6), Green)
    }
    test("sixel: a trailing - does not add an empty band") {
      eq("height", img("#1;2;100;0;0~-").height, 6)
    }
    test("sixel: raster attributes declare the size and the image is at least that big") {
      val i = img("\"1;1;4;12#1;2;100;0;0@")
      eq("size", (i.width, i.height), (4, 12))
      eq("dot", i.pixel(0, 0), Red)
      eq("outside is transparent", i.pixel(3, 11) >>> 24, 0)
    }
    test("sixel: a pixel aspect ratio of 2:1 doubles the height") {
      val i = img("\"2;1;3;6#1;2;100;0;0~")
      eq("height", i.height, 12)
      eq("stretched", (i.pixel(0, 0), i.pixel(0, 1), i.pixel(0, 11)), (Red, Red, Red))
    }
    test("sixel: unpainted pixels are transparent or take the background color") {
      val t = img("#1;2;100;0;0~?", transparent = true)
      eq("transparent", t.pixel(1, 0) >>> 24, 0)
      val o = img("#1;2;100;0;0~?", transparent = false, bg = 0x112233)
      eq("opaque background", o.pixel(1, 0), 0xff112233)
      eq("painted stays", o.pixel(0, 0), Red)
    }
    test("sixel: whitespace, newlines and unknown characters between commands are ignored") {
      val i = img("#1;2;100;0;0 \n\r\t~ ~\u0001")
      eq("width", i.width, 2)
    }
    test("sixel: bytes can arrive one at a time (the decoder keeps its state)") {
      val body = "#1;2;100;0;0!3~-#2;2;0;0;100!3~"
      eq("same", img(body).rgba.toVector, img(body).rgba.toVector)
      val d = new SixelDecoder(100, 100, 0, true)
      body.getBytes(ISO_8859_1).foreach(b => d.put(b & 0xff))
      yes("ok", d.finish().isRight)
    }
    test("sixel errors: color registers above 255, color components above 100%, unknown color spaces, malformed definitions") {
      yes("register", err("#256~").contains("out of range"))
      yes("component", err("#1;2;101;0;0~").contains("over 100"))
      yes("space", err("#1;3;1;2;3~").contains("unknown color space"))
      yes("short", err("#1;2;1~").contains("malformed"))
      yes("hls", err("#1;1;361;50;50~").contains("HLS"))
      yes("empty", err("").contains("empty"))
      yes("only a color", err("#1;2;1;1;1").contains("empty"))
    }
    test("sixel errors: an error stops the decoding (later data is ignored) and is reported once") {
      val d = new SixelDecoder(100, 100, 0, true)
      "#999~~~~".getBytes(ISO_8859_1).foreach(b => d.put(b & 0xff))
      eq("error", d.error.isDefined, true)
      yes("left", d.finish().isLeft)
    }
    test("sixel limits: too wide, too tall, and a declared raster size over the limit are rejected") {
      yes("wide", err("#1~!20~", maxW = 16).contains("wider"))
      yes("tall", err("#1~-~-~", maxH = 12).nonEmpty)
      yes("declared", err("\"1;1;100;100#1~", maxW = 50, maxH = 50).contains("exceeds"))
      eq("at the limit", img("#1;2;100;0;0!16~", maxW = 16).width, 16)
      eq("height at the limit", img("#1~-~", maxH = 12).height, 12)
    }
    test("sixel limits: the aspect-stretched height counts against the limit") {
      yes("stretched", err("\"3;1;1;12#1~-~", maxH = 30).contains("taller"))
    }

  // ---- sixel と Grid

  private def sixelGridTests(): Unit =
    test("sixel grid: DCS q places the image at the cursor, one tile per cell, and moves the cursor below it") {
      val g = gridWith(20, 6)
      feed(g, dcs(solid(10, 6)))
      eq("placed", g.imagesPlaced, 1)
      yes("tile at the origin", hasImage(g, 0, 0))
      eq("tile coordinates", tile(g, 0, 0)._2 -> tile(g, 0, 0)._3, (0, 0))
      eq("not elsewhere", (hasImage(g, 1, 0), hasImage(g, 0, 1)), (false, false))
      eq("cursor below, at the left", (g.cursorX, g.cursorY), (0, 1))
    }
    test("sixel grid: an image bigger than a cell covers a grid of tiles (25x48 px at 10x20 = 3x3 cells)") {
      val g = gridWith(20, 8)
      feed(g, dcs(solid(25, 48)))
      eq("columns", (0 to 3).map(x => hasImage(g, x, 0)), Seq(true, true, true, false))
      eq("rows", (0 to 3).map(y => hasImage(g, 0, y)), Seq(true, true, true, false))
      eq("tile (2,0)", (tile(g, 2, 0)._2, tile(g, 2, 0)._3), (2, 0))
      eq("tile (0,2)", (tile(g, 0, 2)._2, tile(g, 0, 2)._3), (0, 2))
      eq("tile (1,1)", (tile(g, 1, 1)._2, tile(g, 1, 1)._3), (1, 1))
      eq("one id", Set(tile(g, 0, 0)._1, tile(g, 2, 2)._1).size, 1)
      eq("cursor", (g.cursorX, g.cursorY), (0, 3))
    }
    test("sixel grid: the image starts at the cursor column") {
      val g = gridWith(20, 6)
      feed(g, s"$E[1;6H" + dcs(solid(20, 6)))
      eq("columns", (4 to 8).map(x => hasImage(g, x, 0)), Seq(false, true, true, false, false))
    }
    test("sixel grid: an image wider than the screen is clipped at the right edge") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(150, 6)))
      eq("all columns", (0 until 10).forall(hasImage(g, _, 0)), true)
      eq("placed", g.imagesPlaced, 1)
      eq("cursor", (g.cursorX, g.cursorY), (0, 1))
    }
    test("sixel grid: text after the image goes below it and does not touch it") {
      val g = gridWith(20, 6)
      feed(g, dcs(solid(10, 6)) + "hi")
      eq("text below", g.lineText(1), "hi")
      yes("image intact", hasImage(g, 0, 0))
    }
    test("sixel grid: an image at the bottom of the screen scrolls the screen, and the image scrolls with the text") {
      val g = gridWith(10, 3)
      feed(g, "a\r\nb\r\nc\r" + dcs(solid(10, 6)))
      eq("history grew", g.historySize >= 1, true)
      yes("tile is on the last screen row or above", (-g.historySize until 3).exists(y => hasImage(g, 0, y)))
      eq("cursor at the bottom", g.cursorY, 2)
    }
    test("sixel grid: scrolling moves the image into the scrollback together with the text") {
      val g = gridWith(10, 3)
      feed(g, dcs(solid(10, 6)) + "x\r\n\r\n\r\n")
      eq("scrolled", g.historySize >= 1, true)
      yes("in the history", (-g.historySize until 0).exists(y => hasImage(g, 0, y)))
      eq("gone from the screen top", hasImage(g, 0, 0), false)
    }
    test("sixel grid: the viewport shows the image row when scrolled up") {
      val g = gridWith(10, 3)
      feed(g, dcs(solid(10, 6)) + "\r\n\r\n\r\n\r\n")
      val row = (-g.historySize until 0).find(y => hasImage(g, 0, y)).get
      g.scrollDisplay(-row)
      eq("visible at the view row", g.viewImageAt(0, row + g.displayOffset) != 0, true)
    }
    test("sixel erase: ED 2 removes the images from the screen") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(20, 12)) + s"$E[2J")
      eq("none", (0 until 4).flatMap(y => (0 until 10).map(hasImage(g, _, y))).count(identity), 0)
    }
    test("sixel erase: ED 0 and ED 1 remove only the part they erase") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(10, 60)) + s"$E[2;1H$E[J") // 行 2 の先頭から下を消す
      eq("row 0 stays", hasImage(g, 0, 0), true)
      eq("row 1 gone", hasImage(g, 0, 1), false)
      val h = gridWith(10, 4)
      feed(h, dcs(solid(10, 60)) + s"$E[2;1H$E[1J") // 行 0 から行 2 の先頭まで
      eq("row 0 gone", hasImage(h, 0, 0), false)
      eq("row 2 stays", hasImage(h, 0, 2), true)
    }
    test("sixel erase: EL erases the image cells it covers (to the end, to the start, the whole line)") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(30, 6)) + s"$E[1;2H$E[K")
      eq("to the end", (hasImage(g, 0, 0), hasImage(g, 1, 0), hasImage(g, 2, 0)), (true, false, false))
      val h = gridWith(10, 4)
      feed(h, dcs(solid(30, 6)) + s"$E[1;2H$E[1K")
      eq("to the start", (hasImage(h, 0, 0), hasImage(h, 1, 0), hasImage(h, 2, 0)), (false, false, true))
      val k = gridWith(10, 4)
      feed(k, dcs(solid(30, 6)) + s"$E[1;1H$E[2K")
      eq("whole line", (0 to 2).map(hasImage(k, _, 0)), Seq(false, false, false))
    }
    test("sixel erase: ECH and DCH remove / move image cells") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(40, 6)) + s"$E[1;2H$E[2X")
      eq("ECH", (0 to 3).map(hasImage(g, _, 0)), Seq(true, false, false, true))
      val h = gridWith(10, 4)
      feed(h, dcs(solid(40, 6)) + s"$E[1;1H$E[2P")
      eq("DCH shifted the tiles left", (tile(h, 0, 0)._2, tile(h, 1, 0)._2), (2, 3))
      eq("and cleared the end", (hasImage(h, 2, 0), hasImage(h, 3, 0)), (false, false))
    }
    test("sixel erase: ICH moves the tiles right with the text") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(20, 6)) + s"$E[1;1H$E[2@")
      eq("blank cells", (hasImage(g, 0, 0), hasImage(g, 1, 0)), (false, false))
      eq("shifted", (tile(g, 2, 0)._2, tile(g, 3, 0)._2), (0, 1))
    }
    test("sixel erase: writing text over an image cell removes that cell's tile") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(30, 6)) + s"$E[1;2Hx")
      eq("cells", (0 to 2).map(hasImage(g, _, 0)), Seq(true, false, true))
      eq("text", g.cellAt(1, 0).cp, 'x'.toInt)
    }
    test("sixel erase: DL and IL move the image with the rows") {
      val g = gridWith(10, 5)
      feed(g, s"a\r\nb" + s"$E[2;1H" + dcs(solid(10, 6)) + s"$E[1;1H$E[M")
      eq("moved up", hasImage(g, 0, 0), true)
      val h = gridWith(10, 5)
      feed(h, dcs(solid(10, 6)) + s"$E[1;1H$E[L")
      eq("moved down", (hasImage(h, 0, 0), hasImage(h, 0, 1)), (false, true))
    }
    test("sixel erase: the alternate screen has its own images and leaving it hides them") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(10, 6)) + s"$E[?1049h$E[3;1H" + dcs(solid(10, 6)))
      eq("alt has its own image, not the primary's", (hasImage(g, 0, 0), hasImage(g, 0, 2)), (false, true))
      feed(g, s"$E[?1049l")
      eq("primary image is back, alt's is hidden", (hasImage(g, 0, 0), hasImage(g, 0, 2)), (true, false))
      feed(g, s"$E[?1049h")
      eq("alt is cleared on entry", hasImage(g, 0, 2), false)
    }
    test("sixel erase: RIS removes every image") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(10, 6)) + s"${E}c")
      eq("count", g.imageCount, 0)
      eq("cells", hasImage(g, 0, 0), false)
    }
    test("sixel erase: a resize drops the images (they are not reflowed)") {
      val g = gridWith(10, 4)
      feed(g, dcs(solid(10, 6)))
      g.resize(8, 4)
      eq("none left", (0 until 4).exists(hasImage(g, 0, _)), false)
    }
    test("sixel images: images that are no longer referenced are discarded (no unbounded growth)") {
      val g = gridWith(10, 4)
      var i = 0
      while i < 300 do
        feed(g, dcs(solid(10, 6)) + s"$E[2J$E[3J$E[H") // ED 2 は履歴へ送るので(alacritty と同じ)、ED 3 で履歴も消す
        i += 1
      yes(s"count ${g.imageCount}", g.imageCount <= Grid.ImageGcThreshold + 1)
      feed(g, dcs(solid(10, 6)))
      eq("still places", hasImage(g, 0, 0), true)
    }
    test("sixel images: images still on screen survive the collection") {
      val g = gridWith(10, 80)
      var i = 0
      while i < 70 do
        feed(g, dcs(solid(10, 6)))
        i += 1
      eq("all on screen", (0 until 70).count(hasImage(g, 0, _)), 70)
      eq("all kept", (0 until 70).forall(y => g.image(tile(g, 0, y)._1).isDefined), true)
    }
    test("sixel params: P2 = 1 or 2 leaves the background transparent, 0 or none fills it with the terminal background") {
      val g = gridWith(10, 4)
      feed(g, dcs("#1;2;100;0;0~?", "0;1"))
      val t = g.image(tile(g, 0, 0)._1).get.image
      eq("transparent", t.pixel(1, 0) >>> 24, 0)
      val h = gridWith(10, 4)
      feed(h, dcs("#1;2;100;0;0~?", "0;2"))
      eq("2 is transparent too", h.image(tile(h, 0, 0)._1).get.image.pixel(1, 0) >>> 24, 0)
      val k = gridWith(10, 4)
      feed(k, dcs("#1;2;100;0;0~?", "0;0"))
      eq("opaque", k.image(tile(k, 0, 0)._1).get.image.pixel(1, 0), 0xff000000 | k.dynamicColor(1))
      val m = gridWith(10, 4)
      feed(m, dcs("#1;2;100;0;0~?"))
      eq("default is opaque", m.image(tile(m, 0, 0)._1).get.image.pixel(1, 0) >>> 24, 0xff)
    }
    test("sixel limits: an image over the size limit is dropped, reported, and the terminal keeps working") {
      val g = gridWith(10, 4)
      g.sixelMaxWidth = 16
      feed(g, dcs(solid(20, 6)) + "ok")
      eq("no image", g.imageCount, 0)
      yes("error", g.lastSixelError.exists(_.contains("wider")))
      eq("text after", g.lineText(0), "ok")
    }
    test("sixel limits: an image needing more than 1024 tiles in a direction is rejected") {
      val g = gridWith(10, 4)
      g.cellPxW = 1
      feed(g, dcs(s"#1;2;100;0;0!1100~"))
      eq("no image", g.imageCount, 0)
      yes("error", g.lastSixelError.exists(_.contains("cells")))
    }
    test("sixel grid: a broken sixel (bad color register) places nothing and later images work") {
      val g = gridWith(10, 4)
      feed(g, dcs("#300~"))
      eq("none", g.imageCount, 0)
      feed(g, dcs(solid(10, 6)))
      eq("recovered", (g.imageCount, g.lastSixelError), (1, None))
    }
    test("sixel grid: the sixel can arrive in single bytes (parser split) and gives the same image") {
      val g = gridWith(10, 4)
      val p = new VtParser(g)
      dcs(solid(20, 6)).getBytes(ISO_8859_1).foreach(b => p.advance(Array(b)))
      eq("tiles", (hasImage(g, 0, 0), hasImage(g, 1, 0), hasImage(g, 2, 0)), (true, true, false))
    }
    test("sixel grid: other DCS sequences are still only recorded and do not create images") {
      val g = gridWith(10, 4)
      feed(g, s"${E}P1$$qm$E\\")
      eq("no image", g.imageCount, 0)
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
      g.cellPxW = font.cellWidth
      g.cellPxH = font.cellHeight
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

    def solidFor(s: Shot, cells: Int, bands: Int, r: Int = 100, g: Int = 0, b: Int = 0): String =
      solid(cells * s.cw, bands * 6, r, g, b)

    test("sixel render: an image is drawn over its cells and the rest of the screen keeps the background") {
      withShot(10, 6) { s =>
        s.feed(dcs(solidFor(s, 2, 4))).draw()
        eq("tile (0,0)", s.corner(0, 0), 0xff0000)
        eq("tile (1,0)", s.corner(1, 0), 0xff0000)
        eq("outside to the right", s.corner(2, 0), Bg)
        eq("second row inside the image", s.corner(0, 1), 0xff0000)
        eq("below the image", s.corner(0, 3), Bg)
      }
    }
    test("sixel render: the image is cut at its real size (a 24 px image ends 5 px into the second cell row)") {
      withShot(10, 6) { s =>
        s.feed(dcs(solidFor(s, 1, 4))).draw()
        eq("inside", s.px(2, s.ch + 3), 0xff0000)
        eq("past the end", s.px(2, s.ch + 10), Bg)
      }
    }
    test("sixel render: an image starts at the cursor column") {
      withShot(10, 6) { s =>
        s.feed(s"$E[1;4H" + dcs(solidFor(s, 2, 3, 0, 100, 0))).draw()
        eq("left of the image", s.corner(2, 0), Bg)
        eq("first tile", s.corner(3, 0), 0x00ff00)
        eq("second tile", s.corner(4, 0), 0x00ff00)
        eq("after", s.corner(5, 0), Bg)
      }
    }
    test("sixel render: two images with different colors are both drawn") {
      withShot(10, 8) { s =>
        s.feed(dcs(solidFor(s, 1, 4)) + dcs(solidFor(s, 1, 4, 0, 0, 100))).draw()
        eq("first", s.corner(0, 0), 0xff0000)
        eq("second", s.corner(0, 2), 0x0000ff)
      }
    }
    test("sixel render: transparent pixels show the terminal background") {
      withShot(10, 6) { s =>
        s.feed(dcs(s"#1;2;100;0;0!${s.cw}~?", "0;1")).draw()
        eq("painted", s.px(2, 2), 0xff0000)
        eq("unpainted rows of the same cell", s.px(2, 8), Bg)
      }
    }
    test("sixel render: the image scrolls with the text") {
      withShot(10, 4) { s =>
        s.feed(dcs(solidFor(s, 1, 4)) + "\r\n\r\n\r\n\r\n").draw()
        yes("scrolled into history", s.g.historySize >= 2)
        eq("top row is not the image any more", s.corner(0, 0), Bg)
      }
    }
    test("sixel render: scrolling the view back shows the image from the history") {
      withShot(10, 4) { s =>
        s.feed(dcs(solidFor(s, 1, 4)) + "\r\n\r\n\r\n\r\n").draw()
        val row = (-s.g.historySize until 0).find(y => s.g.imageAt(0, y) != 0).get
        s.g.scrollDisplay(-row)
        s.draw()
        eq("image row in view", s.corner(0, row + s.g.displayOffset), 0xff0000)
      }
    }
    test("sixel render: erasing the screen removes the image from the picture and its texture") {
      withShot(10, 6) { s =>
        s.feed(dcs(solidFor(s, 1, 4))).draw()
        eq("has a texture", s.r.imageTextures, 1)
        s.feed(s"$E[2J").draw()
        eq("gone", s.corner(0, 0), Bg)
        yes("textures never outnumber the live images", s.r.imageTextures <= 1)
      }
    }
    test("sixel render: text written over an image cell replaces just that cell") {
      withShot(10, 6) { s =>
        s.feed(dcs(solidFor(s, 3, 3)) + s"$E[1;2HX").draw()
        eq("left tile stays", s.corner(0, 0), 0xff0000)
        eq("right tile stays", s.corner(2, 0), 0xff0000)
        eq("the middle is text on the background", s.corner(1, 0), Bg)
      }
    }
    test("sixel render: placing an image dirties the rows it covers") {
      withShot(10, 6) { s =>
        s.draw()
        s.feed(dcs(solidFor(s, 1, 4)))
        yes("redrew", s.r.render(s.g) > 0)
      }
    }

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
        out("FAIL: M8 sixel/sync/kitty: no test font (set FLUORITE_TEST_FONT or install a monospace font for fontconfig)")
        return false
      case Some(p) => fontPath = p
    val egl = EglC.open()
    if egl.nonEmpty then out(s"FAIL: M8 sixel/sync/kitty: offscreen EGL/GL 3.3 context unavailable: $egl")
    var failed = if egl.isEmpty then 0 else 1
    var ran = 0
    try
      for (name, body) <- tests do
        if egl.nonEmpty && (name.startsWith("sixel render:") || name.startsWith("sync render:")) then ()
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
      out(s"PASS: M8 sixel/sync/kitty: ${tests.size} cases")
      true
    else
      out(s"FAIL: M8 sixel/sync/kitty: $failed failure(s), $ran of ${tests.size} cases run")
      false
