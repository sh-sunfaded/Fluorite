package fluorite.render

import fluorite.c.{FontconfigC, FreeTypeC}

import scala.collection.mutable

/**
 * 等幅フォント(FreeType)。先頭の face がセル寸法を決め、グリフが無ければ後続の face(フォールバックチェーン)を順に探す。
 * チェーンにも無い文字は、fallbackFor(fontconfig で文字を持つフォント)の候補を順に開いて探し、見つかった face を加える。
 * どの face にも無い文字は「豆腐」(枠線)をセル幅(全角なら 2 セル分)いっぱいに描く。
 */
final class Font private (
    val path: String,
    val pixelSize: Int,
    initial: Vector[Long],
    variants: Map[Int, Long] = Map.empty,
    fallbackFor: Int => Seq[String] = _ => Nil,
):
  /** 通常の face と、後から加えたフォールバックの face。 */
  private val faces = mutable.ArrayBuffer.from(initial)
  /** どの候補にも無かった文字(毎フレーム探し直さないための記録)。 */
  private val noFallback = mutable.HashSet.empty[Int]
  private val primary = faces.head
  private val metrics = FreeTypeC.sizeMetrics(primary)

  val ascent: Int = math.max(metrics(0), 1)
  private val descent: Int = math.max(-metrics(1), 0)
  val cellHeight: Int = ascent + descent

  /** セル幅 = 'M' の送り幅(取れなければ最大送り幅)。 */
  val cellWidth: Int =
    val idx = FreeTypeC.charIndex(primary, 'M'.toInt)
    val info = if idx == 0 then null else FreeTypeC.loadGlyph(primary, idx)
    math.max(if info != null && info(4) > 0 then info(4) else metrics(3), 1)

  /** テスト用: 先頭の face と descent(下線の式を独立に計算し直すため)。 */
  private[fluorite] def facePrimaryForTest: Long = primary
  private[fluorite] def descentForTest: Int = descent

  private val upem: Int = math.max(FreeTypeC.underlineUnits(primary)(0), 1)

  /** 下線・打ち消し線の太さ(px)。 */
  val lineThickness: Int =
    math.max(1, math.round(math.abs(FreeTypeC.underlineUnits(primary)(2)).toFloat * pixelSize / upem))

  /**
   * 下線の位置と太さ(M21 Track B3): alacritty 0.17.0 / crossfont 0.8.1 の式に合わせる。
   *   位置・太さは font units を px へ換算した小数のまま(丸めない)。フォントが下線の情報を持たない(位置が 0)なら、太さ = round(|descent| / 5)、位置 = descent / 2。
   *   上端 y = round(baseline - 位置 - 太さ / 2)(baseline = セル上端から ascent)、太さは 1 以上、y ≤ セル下端 - 太さ(この上限は丸めない)。
   *   alacritty は y と太さが小数の矩形を GL で描く(アンチエイリアス無し)ので、行の中心(k + 0.5)が [y, y + 太さ) に入る行が塗られる。
   * underlineTop = 塗られる最初の行(セル上端から)、underlineRows = 塗られる行数。
   */
  private val ul: (Int, Int) =
    val u = FreeTypeC.underlineUnits(primary)
    var pos = u(1).toFloat * pixelSize / upem // 負 = ベースラインより下
    var thick = math.abs(u(2)).toFloat * pixelSize / upem
    if pos == 0f then
      thick = math.round(descent.toFloat / 5f).toFloat
      pos = -descent.toFloat / 2f
    val t = math.max(thick, 1f)
    var y = math.round(ascent.toFloat - pos - t / 2f).toFloat
    val maxY = cellHeight.toFloat - t
    if y > maxY then y = maxY
    val first = math.ceil(y.toDouble - 0.5).toInt
    var last = first
    while last.toFloat + 0.5f < y + t do last += 1
    val top = math.max(0, math.min(cellHeight - 1, first))
    (top, math.max(1, math.min(cellHeight - top, last - first)))

  val underlineTop: Int = ul._1
  val underlineRows: Int = ul._2

  /** 打ち消し線の上端(セル上端からの px)。 */
  val strikeTop: Int = math.max(0, ascent * 6 / 10 - lineThickness / 2)

  /** 太字(1)・斜体(2)・太字斜体(3)の専用 face を持っているか(M9)。 */
  def hasVariant(style: Int): Boolean = variants.contains(style)

  /** faces のうち文字を持つ最初のもの: (face, glyphIndex)。style の専用 face に文字があればそれを優先する。 */
  private def lookup(cp: Int, style: Int = 0): (Long, Int) =
    variants.get(style) match
      case Some(f) =>
        val g = FreeTypeC.charIndex(f, cp)
        if g != 0 then (f, g) else lookupChain(cp)
      case None => lookupChain(cp)

  private def lookupChain(cp: Int): (Long, Int) =
    val (f, g) = lookupOpen(cp)
    if g != 0 || noFallback.contains(cp) then (f, g)
    else
      openFallback(cp) match
        case Some(r) => r
        case None =>
          noFallback += cp
          (0L, 0)

  /** 開いている face の中から cp を持つもの。 */
  private def lookupOpen(cp: Int): (Long, Int) =
    var i = 0
    var res = (0L, 0)
    while i < faces.length && res._2 == 0 do
      val g = FreeTypeC.charIndex(faces(i), cp)
      if g != 0 then res = (faces(i), g)
      i += 1
    res

  /**
   * fontconfig が cp を持つと言う候補を順に開き、実際に cp を持っていた最初の face を faces に加える。
   * 文字集合の表示と FreeType の結果が食い違う候補は閉じて飛ばす。
   */
  private def openFallback(cp: Int): Option[(Long, Int)] =
    val cands = fallbackFor(cp)
    var i = 0
    var res: Option[(Long, Int)] = None
    while i < cands.length && res.isEmpty do
      val f = FreeTypeC.newFace(cands(i), 0)
      if f != 0L then
        val g = if FreeTypeC.setPixelSize(f, pixelSize) then FreeTypeC.charIndex(f, cp) else 0
        if g != 0 then
          faces += f
          res = Some((f, g))
        else FreeTypeC.doneFace(f)
      i += 1
    res

  def hasGlyph(cp: Int): Boolean = lookup(cp)._2 != 0

  /** 空白として何も描かない文字。 */
  def isBlank(cp: Int): Boolean = cp == 0 || cp == 0x20 || cp == 0xa0

  /**
   * セルに合わせた濃度ビットマップ(幅 span*cellWidth、高さ cellHeight、各 0..255)を作る。
   * 行は上から下。グリフはセルでクリップする。span = 2 は全角文字。
   */
  def rasterize(cp: Int, span: Int, style: Int = 0): Array[Byte] =
    val w = span * cellWidth
    val out = new Array[Byte](w * cellHeight)
    if !isBlank(cp) then
      val (face, idx) = lookup(cp, style)
      val info = if idx == 0 then null else FreeTypeC.loadGlyph(face, idx)
      if info == null then tofu(out, w)
      else
        val bw = info(0)
        val bh = info(1)
        val pixels = FreeTypeC.bitmapPixels(face)
        // 送り幅がセルより狭ければ中央寄せ(全角セルに半角幅のグリフが来た場合)
        val center = if info(4) > 0 && info(4) < w then (w - info(4)) / 2 else 0
        val ox = info(2) + center
        val oy = ascent - info(3)
        var y = 0
        while y < bh do
          val dy = oy + y
          if dy >= 0 && dy < cellHeight then
            var x = 0
            while x < bw do
              val dx = ox + x
              if dx >= 0 && dx < w then
                val o = dy * w + dx
                if (pixels(y * bw + x) & 0xff) > (out(o) & 0xff) then out(o) = pixels(y * bw + x)
              x += 1
          y += 1
        // M21 Track B: 太字が要るのに実の太字 face で描かなかった場合(太字の face が無いフォント、フォールバックのグリフ)は合成する
        if (style & 1) != 0 && !usesBoldFace(face) then embolden(out, w)
    out

  /** face が太字ビットを持つ専用 face(variants の太字・太字斜体)か。 */
  private def usesBoldFace(face: Long): Boolean = variants.exists { case (st, f) => (st & 1) != 0 && f == face }

  /**
   * 太字の合成(M21): 濃度ビットマップを右へ 1px 膨張させる。out[x] = max(in[x], in[x-1])。決定的で、セルの右端からはみ出す分は捨てる。
   * GlyphAtlas のキーは (cp, span, style) なので、結果はそのままキャッシュに乗る。
   */
  private[render] def embolden(out: Array[Byte], w: Int): Unit =
    val h = out.length / w
    var y = 0
    while y < h do
      val row = y * w
      var x = w - 1
      while x >= 1 do
        val l = out(row + x - 1) & 0xff
        if l > (out(row + x) & 0xff) then out(row + x) = l.toByte
        x -= 1
      y += 1

  /** 豆腐: 1px の枠線。セルの上下左右を 1px 空け、縦は文字の高さ程度にする。 */
  private def tofu(out: Array[Byte], w: Int): Unit =
    val x0 = 1
    val x1 = w - 2
    val y0 = math.max(1, ascent - math.max(ascent * 7 / 10, 3))
    val y1 = math.min(cellHeight - 2, ascent)
    var y = y0
    while y <= y1 do
      var x = x0
      while x <= x1 do
        if x == x0 || x == x1 || y == y0 || y == y1 then out(y * w + x) = 0xff.toByte
        x += 1
      y += 1

  def close(): Unit =
    faces.foreach(FreeTypeC.doneFace)
    variants.values.foreach(FreeTypeC.doneFace)

object Font:
  /** fontconfig で family(既定 monospace)に合うフォントファイルを解決する。 */
  def resolve(family: String = "monospace"): Option[String] = FontconfigC.matchFile(family)

  /** family と style(例 "Bold")に合うフォントファイル。 */
  def resolve(family: String, style: Option[String]): Option[String] = FontconfigC.matchFile(family, style)

  /** フォールバック候補(fontconfig の近い順。先頭は resolve と同じ)。 */
  def fallbackChain(family: String = "monospace", max: Int = 4): Vector[String] = FontconfigC.sortedFiles(family, max)

  /** cp を持つシステムのフォント(近い順)。等幅を先に、無ければ等幅でないものも候補にする。 */
  def systemFallback(cp: Int): Seq[String] =
    (FontconfigC.filesWithChar(cp, mono = true, max = 4) ++ FontconfigC.filesWithChar(cp, mono = false, max = 4)).distinct

  /**
   * パス指定で開く。fallbacks はフォールバックチェーン(先頭 face に無い文字用)。
   * fallbackFor は、チェーンにも無い文字のための候補(文字ごとに呼ばれる。既定は無し)。
   */
  def open(
      path: String,
      pixelSize: Int,
      fallbacks: Seq[String] = Nil,
      styles: Map[Int, String] = Map.empty,
      fallbackFor: Int => Seq[String] = _ => Nil,
  ): Either[String, Font] =
    require(pixelSize > 0)
    val primary = FreeTypeC.newFace(path, 0)
    if primary == 0L then Left(s"cannot open font: $path")
    else if !FreeTypeC.setPixelSize(primary, pixelSize) then
      FreeTypeC.doneFace(primary)
      Left(s"cannot set pixel size $pixelSize: $path")
    else
      val rest = fallbacks.filter(_ != path).distinct.flatMap { p =>
        val f = FreeTypeC.newFace(p, 0)
        if f != 0L && FreeTypeC.setPixelSize(f, pixelSize) then Some(f)
        else
          if f != 0L then FreeTypeC.doneFace(f)
          None
      }
      // 太字・斜体の専用 face(通常と同じファイルなら使わない)
      val vs = styles.filter(_._2 != path).flatMap { case (st, p) =>
        val f = FreeTypeC.newFace(p, 0)
        if f != 0L && FreeTypeC.setPixelSize(f, pixelSize) then Some(st -> f)
        else
          if f != 0L then FreeTypeC.doneFace(f)
          None
      }
      Right(new Font(path, pixelSize, primary +: rest.toVector, vs, fallbackFor))

  /** 既定のフォントを開く: 環境変数 FLUORITE_TEST_FONT があればそれ、無ければ fontconfig の monospace。 */
  def openDefault(pixelSize: Int): Either[String, Font] =
    val fromEnv = sys.env.get("FLUORITE_TEST_FONT").filter(_.nonEmpty)
    fromEnv.orElse(resolve()) match
      case None => Left("no monospace font found (fontconfig returned nothing; set FLUORITE_TEST_FONT)")
      case Some(p) => open(p, pixelSize, fallbackChain().filter(_ != p), fallbackFor = systemFallback)
