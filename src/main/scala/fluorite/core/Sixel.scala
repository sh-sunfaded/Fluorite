package fluorite.core

/** デコード済みの sixel 画像。rgba は RGBA8(非プリマルチプライド)、行は上から下。 */
final class SixelImage(val width: Int, val height: Int, val rgba: Array[Byte]):
  /** 0xAARRGGBB。 */
  def pixel(x: Int, y: Int): Int =
    val o = (y * width + x) * 4
    ((rgba(o + 3) & 0xff) << 24) | ((rgba(o) & 0xff) << 16) | ((rgba(o + 1) & 0xff) << 8) | (rgba(o + 2) & 0xff)

/**
 * sixel(DCS q ... ST)の本体のデコーダ(M8)。1 バイトずつ `put` し、終端で `finish` する(中断・分割に強い)。
 * 対応: `#n` 色の選択、`#n;2;r;g;b`(パーセント)と `#n;1;h;l;s`(HLS)の定義、`!n` 繰り返し、`$` キャリッジリターン、
 * `-` 改行(次の 6 ドットの帯)、`"Pan;Pad;Ph;Pv` ラスタ属性(アスペクト比と画像サイズ)、0x3F-0x7E のデータ(下位ビットが上)。
 *
 * 色レジスタは 256 個(初期は VT340 の 16 色 + 黒)。範囲外の色番号・不正な色定義・サイズ超過はエラー(以降のバイトは無視し、
 * `finish` が Left を返す)。描かれなかった画素は、transparentBg なら透明、そうでなければ background で塗る。
 */
final class SixelDecoder(maxWidth: Int, maxHeight: Int, background: Int, transparentBg: Boolean):
  private val palette = Array.tabulate(256)(i => if i < 16 then SixelDecoder.vt340(i) else 0)
  private var color = 0

  private var capW = 0
  private var capH = 0
  private var buf = new Array[Int](0) // 0 = 未描画、描画済みは 0xFF000000 | rgb
  private var x = 0
  private var y0 = 0 // 現在の帯の最上段の行
  private var usedW = 0
  private var usedH = 0

  // ラスタ属性
  private var pan = 1
  private var pad = 1
  private var declW = 0
  private var declH = 0

  // 構文の状態: 0 = データ、'#' / '!' / '"' = 数値の読み取り中
  private var cmd = 0
  private val nums = new Array[Int](8)
  private var nNums = 0
  private var cur = -1
  private var repeat = 1

  private var err: Option[String] = None

  def error: Option[String] = err

  private def fail(msg: String): Unit = if err.isEmpty then err = Some(msg)

  private def push(): Unit =
    if cur >= 0 || nNums > 0 then
      if nNums < nums.length then
        nums(nNums) = math.max(cur, 0)
        nNums += 1
    cur = -1

  private def endCommand(): Unit =
    // 数値の最後を取り込む(`#3` のように ; が無い場合も、`#` だけの場合は数値 0 個)
    if cur >= 0 then
      if nNums < nums.length then
        nums(nNums) = cur
        nNums += 1
    cur = -1
    val c = cmd
    cmd = 0
    c match
      case '#' => defineOrSelect()
      case '!' =>
        repeat = if nNums >= 1 && nums(0) > 0 then nums(0) else 1
      case '"' =>
        if nNums >= 2 then
          pan = math.max(nums(0), 1)
          pad = math.max(nums(1), 1)
        if nNums >= 4 then
          declW = nums(2)
          declH = nums(3)
          if declW > maxWidth || declH > maxHeight then fail(s"raster size ${declW}x$declH exceeds ${maxWidth}x$maxHeight")
          else ensure(declW, declH)
        else if nNums != 0 && nNums != 2 then fail("malformed raster attributes")
      case _ => ()

  private def defineOrSelect(): Unit =
    if nNums == 0 then fail("missing color number")
    else
      val n = nums(0)
      if n > 255 then fail(s"color register $n out of range")
      else if nNums == 1 then color = n
      else if nNums == 5 then
        val a = nums(2)
        val b = nums(3)
        val c = nums(4)
        nums(1) match
          case 2 =>
            if a > 100 || b > 100 || c > 100 then fail("color component over 100%")
            else
              palette(n) = (SixelDecoder.pct(a) << 16) | (SixelDecoder.pct(b) << 8) | SixelDecoder.pct(c)
              color = n
          case 1 =>
            if a > 360 || b > 100 || c > 100 then fail("invalid HLS color")
            else
              palette(n) = SixelDecoder.hls(a, b, c)
              color = n
          case t => fail(s"unknown color space $t")
      else fail("malformed color definition")

  private def ensure(w: Int, h: Int): Unit =
    if w > capW || h > capH then
      val nw = math.min(maxWidth, math.max(w, math.max(capW * 2, 64)))
      val nh = math.min(maxHeight, math.max(h, math.max(capH * 2, 6)))
      if w > maxWidth || h > maxHeight then fail(s"image exceeds ${maxWidth}x$maxHeight")
      else
        val nb = new Array[Int](nw * nh)
        var r = 0
        while r < capH do
          System.arraycopy(buf, r * capW, nb, r * nw, capW)
          r += 1
        buf = nb
        capW = nw
        capH = nh

  /** 1 バイト。 */
  def put(b: Int): Unit =
    if err.isEmpty then
      if cmd != 0 then
        if b >= '0' && b <= '9' then
          cur = (if cur < 0 then 0 else cur) * 10 + (b - '0')
          if cur > 100000 then cur = 100000
        else if b == ';' then
          if cur < 0 then cur = 0
          push()
        else
          endCommand()
          data(b)
      else data(b)

  private def data(b: Int): Unit =
    if err.isEmpty then
      if b == '#' || b == '!' || b == '"' then
        cmd = b
        nNums = 0
        cur = -1
      else if b == '$' then
        x = 0
        repeat = 1
      else if b == '-' then
        x = 0
        y0 += 6
        repeat = 1
        if y0 > maxHeight then fail(s"image taller than $maxHeight")
      else if b >= 0x3f && b <= 0x7e then
        val bits = b - 0x3f
        val n = repeat
        repeat = 1
        if x + n > maxWidth then fail(s"image wider than $maxWidth")
        else
          ensure(x + n, y0 + 6)
          if err.isEmpty then
            val rgb = 0xff000000 | palette(color)
            var i = 0
            while i < 6 do
              if (bits & (1 << i)) != 0 then
                val row = (y0 + i) * capW
                var k = 0
                while k < n do
                  buf(row + x + k) = rgb
                  k += 1
              i += 1
            x += n
            if x > usedW then usedW = x
            if y0 + 6 > usedH then usedH = y0 + 6

  /** 終端。画像、またはエラーメッセージ。 */
  def finish(): Either[String, SixelImage] =
    if err.isEmpty && cmd != 0 then endCommand()
    err match
      case Some(e) => Left(e)
      case None =>
        val w = math.max(usedW, declW)
        val h0 = math.max(usedH, declH)
        if w == 0 || h0 == 0 then Left("empty sixel image")
        else
          val vf = if pan > pad then math.max(1, math.round(pan.toDouble / pad).toInt) else 1
          val h = h0 * vf
          if h > maxHeight then Left(s"image taller than $maxHeight")
          else
            ensure(w, h0)
            if err.isDefined then Left(err.get)
            else
              val out = new Array[Byte](w * h * 4)
              val bgA = if transparentBg then 0 else 0xff
              val bgR = (background >> 16) & 0xff
              val bgG = (background >> 8) & 0xff
              val bgB = background & 0xff
              var yy = 0
              while yy < h do
                val sy = yy / vf
                var xx = 0
                while xx < w do
                  val p = buf(sy * capW + xx)
                  val o = (yy * w + xx) * 4
                  if p != 0 then
                    out(o) = ((p >> 16) & 0xff).toByte
                    out(o + 1) = ((p >> 8) & 0xff).toByte
                    out(o + 2) = (p & 0xff).toByte
                    out(o + 3) = 0xff.toByte
                  else if bgA != 0 then
                    out(o) = bgR.toByte
                    out(o + 1) = bgG.toByte
                    out(o + 2) = bgB.toByte
                    out(o + 3) = 0xff.toByte
                  xx += 1
                yy += 1
              Right(new SixelImage(w, h, out))

object SixelDecoder:
  /** 0..100(%)→ 0..255。 */
  def pct(v: Int): Int = (v * 255 + 50) / 100

  private val vt340Pct = Array(
    (0, 0, 0), (20, 20, 80), (80, 13, 13), (20, 80, 20), (80, 20, 80), (20, 80, 80), (80, 80, 20), (53, 53, 53),
    (26, 26, 26), (33, 33, 60), (60, 26, 26), (33, 60, 33), (60, 33, 60), (33, 60, 60), (60, 60, 33), (80, 80, 80),
  )

  def vt340(i: Int): Int =
    val (r, g, b) = vt340Pct(i)
    (pct(r) << 16) | (pct(g) << 8) | pct(b)

  /** DEC の HLS(色相 0 が青、120 が赤、240 が緑)→ 0xRRGGBB。 */
  def hls(hDeg: Int, lPct: Int, sPct: Int): Int =
    val h = ((hDeg + 240) % 360) / 360.0
    val l = lPct / 100.0
    val s = sPct / 100.0
    if s == 0 then
      val v = math.round(l * 255).toInt
      (v << 16) | (v << 8) | v
    else
      val q = if l < 0.5 then l * (1 + s) else l + s - l * s
      val p = 2 * l - q
      def f(t0: Double): Int =
        var t = t0
        if t < 0 then t += 1
        if t > 1 then t -= 1
        val v =
          if t < 1.0 / 6 then p + (q - p) * 6 * t
          else if t < 0.5 then q
          else if t < 2.0 / 3 then p + (q - p) * (2.0 / 3 - t) * 6
          else p
        math.round(v * 255).toInt
      (f(h + 1.0 / 3) << 16) | (f(h) << 8) | f(h - 1.0 / 3)
