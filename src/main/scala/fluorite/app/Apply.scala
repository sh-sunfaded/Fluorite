package fluorite.app

import fluorite.core.{CellBackground, CellForeground, Config, Grid, Rgb}
import fluorite.render.{Font, Renderer}

/**
 * Config を各層へ配る(M5)。フォントは fontconfig で解決してセル寸法を決め、そこからウィンドウと Grid の大きさを求める。
 * 色・スクロールバック・カーソルは Grid と Renderer に渡す。
 */
object Apply:
  /** 設定の size(pt)をピクセルにする(96 dpi 前提)。 */
  def pixelSize(pt: Double, dpi: Double = 96.0): Int = math.max(1, math.round(pt * dpi / 72.0).toInt)

  /** 実行時のフォントサイズ変更(M9)。delta = +1 / -1 は 1pt 刻み(alacritty の既定の font.size_step)、0 は設定の元のサイズ。 */
  def nextFontSize(current: Double, delta: Int, base: Double): Double =
    if delta == 0 then base else math.min(math.max(current + delta, 1.0), 128.0)

  /** 4 種のフォントを fontconfig で解決した結果(ファイルのパス)。M5 で実際に描くのは normal のみ。 */
  final case class ResolvedFonts(normal: Option[String], bold: Option[String], italic: Option[String], boldItalic: Option[String])

  def resolveFonts(cfg: Config): ResolvedFonts =
    def r(d: fluorite.core.FontDesc): Option[String] = Font.resolve(d.family, d.style)
    ResolvedFonts(r(cfg.font.normal), r(cfg.font.bold), r(cfg.font.italic), r(cfg.font.boldItalic))

  /** 設定のフォント(normal)を開く。フォールバックは fontconfig の近い順。 */
  def openFont(cfg: Config): Either[String, Font] =
    val px = pixelSize(cfg.font.size)
    Font.resolve(cfg.font.normal.family, cfg.font.normal.style) match
      case None => Left(s"font '${cfg.font.normal.family}' not found by fontconfig")
      case Some(p) =>
        val chain = Font.fallbackChain(cfg.font.normal.family, 4).filter(_ != p)
        // 太字・斜体・太字斜体は、fontconfig が通常と別のファイルを返した時だけ専用 face にする
        val styles = Seq(
          1 -> Font.resolve(cfg.font.bold.family, cfg.font.bold.style),
          2 -> Font.resolve(cfg.font.italic.family, cfg.font.italic.style),
          3 -> Font.resolve(cfg.font.boldItalic.family, cfg.font.boldItalic.style),
        ).collect { case (k, Some(path)) if path != p => k -> path }.toMap
        Font.open(p, px, chain, styles)

  /** 256 色のパレット: 0-7 = normal、8-15 = bright、16-255 = 標準のキューブ/グレー + indexed_colors。 */
  def palette(cfg: Config): Array[Int] =
    val p = Array.tabulate(256)(Grid.defaultPalette)
    for i <- 0 until 8 do
      p(i) = cfg.colors.normal(i)
      p(8 + i) = cfg.colors.bright(i)
    for (i, c) <- cfg.colors.indexed do p(i) = c
    p

  /** 色・カーソルの設定を Grid に反映する(OSC による上書きはその上に載る)。 */
  def configureGrid(g: Grid, cfg: Config): Unit =
    val c = cfg.colors
    val cursorFixed = c.cursorColor match
      case Rgb(v) => Some(v)
      case _ => None
    g.setBaseColors(palette(cfg), c.foreground, c.background, cursorFixed.getOrElse(c.foreground))
    g.configCursorColor = cursorFixed
    g.configCursorText = c.cursorText match
      case Rgb(v) => Some(v)
      case CellForeground | CellBackground => None
    g.applyCursorStyle(cfg.cursor.shape.gridCode, cfg.cursor.blinking.blinks)

  /** スクロールバック上限・色・カーソルを反映した Grid を作る。 */
  def newGrid(cfg: Config, cols: Int, rows: Int): Grid =
    val g = new Grid(cols, rows, cfg.scrolling.history)
    configureGrid(g, cfg)
    g

  /** 起動時のウィンドウサイズ(ピクセル)。dimensions が 0 なら 800x600。 */
  def windowSize(cfg: Config, font: Font): (Int, Int) =
    val w = cfg.window
    if w.columns > 0 && w.lines > 0 then (w.columns * font.cellWidth + 2 * w.paddingX, w.lines * font.cellHeight + 2 * w.paddingY)
    else (800, 600)

  /** ウィンドウ(フレームバッファ)の大きさに収まるセル数。 */
  def gridSize(cfg: Config, font: Font, fbW: Int, fbH: Int): (Int, Int) =
    val w = cfg.window
    (math.max((fbW - 2 * w.paddingX) / font.cellWidth, 1), math.max((fbH - 2 * w.paddingY) / font.cellHeight, 1))

  /** padding・カーソルの太さ・太字の色を反映したレンダラ。 */
  def newRenderer(cfg: Config, font: Font, fbW: Int, fbH: Int): Renderer =
    new Renderer(
      font,
      fbW,
      fbH,
      padX = cfg.window.paddingX,
      padY = cfg.window.paddingY,
      cursorThickness = Some(cfg.cursor.thickness),
      boldBright = cfg.colors.drawBoldTextWithBrightColors,
      selectionText = cfg.colors.selectionText,
      selectionBackground = cfg.colors.selectionBackground,
    )
