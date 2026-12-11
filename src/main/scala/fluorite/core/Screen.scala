package fluorite.core

/** セル属性ビット。 */
object CellFlags:
  final val Bold = 0x1
  final val Dim = 0x2
  final val Italic = 0x4
  final val Underline = 0x8
  final val DoubleUnderline = 0x10
  final val Undercurl = 0x20
  final val DottedUnderline = 0x40
  final val DashedUnderline = 0x80
  final val Inverse = 0x100
  final val Hidden = 0x200
  final val Strike = 0x400
  final val Blink = 0x800
  /** 下線系すべて。 */
  final val AllUnderlines = Underline | DoubleUnderline | Undercurl | DottedUnderline | DashedUnderline
  /** 全角文字の先頭セル。 */
  final val Wide = 0x1000
  /** 全角文字の 2 セル目(中身は空)。 */
  final val WideSpacer = 0x2000
  /** 行末に全角文字が収まらず折り返した時に、行末へ置く穴埋めセル。 */
  final val LeadingSpacer = 0x4000

/**
 * 色の表現(Int)。上位 8bit が種別、下位 24bit が値。
 *  - 0 = デフォルト(前景/背景)
 *  - (1<<24) | index = パレット(0-255。SGR 30-37/90-97 は 0-15)
 *  - (2<<24) | 0xRRGGBB = TrueColor
 */
object Color:
  final val Default = 0
  def indexed(i: Int): Int = (1 << 24) | (i & 0xff)
  def rgb(r: Int, g: Int, b: Int): Int = (2 << 24) | ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff)
  def rgb(v: Int): Int = (2 << 24) | (v & 0xffffff)
  def kind(c: Int): Int = c >>> 24
  def value(c: Int): Int = c & 0xffffff

/** カーソル + SGR テンプレート(DECSC/DECRC で丸ごと保存・復元される。alacritty の Cursor 相当)。 */
final class Cursor:
  var x = 0
  var y = 0
  /** 行末で次の文字を書くと折り返す状態(DECAWM の遅延折り返し)。 */
  var wrapPending = false
  var fg = Color.Default
  var bg = Color.Default
  var flags = 0
  var ul = Color.Default
  /** OSC 8 のハイパーリンク id(0 = なし)。 */
  var link = 0
  /** G0..G3 の文字集合: 0 = ASCII、1 = DEC 特殊文字(罫線)。 */
  val charsets = new Array[Int](4)
  /** GL に呼び出されている文字集合の番号(SI = 0 / SO = 1)。 */
  var activeCharset = 0

  def copyFrom(o: Cursor): Unit =
    x = o.x
    y = o.y
    wrapPending = o.wrapPending
    fg = o.fg
    bg = o.bg
    flags = o.flags
    ul = o.ul
    link = o.link
    System.arraycopy(o.charsets, 0, charsets, 0, 4)
    activeCharset = o.activeCharset

  def resetAll(): Unit =
    x = 0
    y = 0
    wrapPending = false
    resetAttrs()
    java.util.Arrays.fill(charsets, 0)
    activeCharset = 0

  def resetAttrs(): Unit =
    fg = Color.Default
    bg = Color.Default
    flags = 0
    ul = Color.Default
    link = 0

/**
 * 1 画面分のセル格納(リングバッファ)。画面 rows 行 + スクロールバック maxHistory 行を 1 本のリングで持つ。
 * 行の物理位置は `lineIdx(y)`。y = 0 が画面の先頭行、y < 0 がスクロールバック(-1 が一番新しい履歴)。
 * 全ゼロのセルが「空白(デフォルト色・属性なし)」。
 */
final class Screen(val cols: Int, val rows: Int, val maxHistory: Int):
  require(cols > 0 && rows > 0 && maxHistory >= 0)
  private val cap = rows + maxHistory
  val cp = new Array[Int](cap * cols)
  val fg = new Array[Int](cap * cols)
  val bg = new Array[Int](cap * cols)
  val fl = new Array[Int](cap * cols)
  val ul = new Array[Int](cap * cols)
  val link = new Array[Int](cap * cols)
  /** sixel 画像のタイル(0 = なし。上位 11 ビットが画像 id、次の 10 ビットが列、下位 10 ビットが行。M8)。 */
  val img = new Array[Int](cap * cols)
  /** その行が次の行へ折り返されている(自動折り返しで継続している)。 */
  val wrapped = new Array[Boolean](cap)

  /** 画面の先頭行(y = 0)のリング上の位置。 */
  private var top = 0
  /** 履歴の行数(0..maxHistory)。 */
  var histLen = 0
  /** 画面の先頭からスクロールで履歴へ押し出した行数の累計(選択範囲がスクロールに追従するための基準。M6)。 */
  var scrolled = 0L

  val cursor = new Cursor
  val saved = new Cursor

  def lineIdx(y: Int): Int =
    val v = (top + y) % cap
    if v < 0 then v + cap else v

  def base(y: Int): Int = lineIdx(y) * cols

  def idx(x: Int, y: Int): Int = base(y) + x

  /** y が表現可能な行か(履歴を含む)。 */
  def validRow(y: Int): Boolean = y >= -histLen && y < rows

  def clearRange(y: Int, x0: Int, x1: Int, bgColor: Int): Unit =
    val b = base(y)
    var x = x0
    while x < x1 do
      cp(b + x) = 0
      fg(b + x) = 0
      bg(b + x) = bgColor
      fl(b + x) = 0
      ul(b + x) = 0
      link(b + x) = 0
      img(b + x) = 0
      x += 1

  def clearRow(y: Int, bgColor: Int): Unit =
    clearRange(y, 0, cols, bgColor)
    wrapped(lineIdx(y)) = false

  def copyRow(srcY: Int, dstY: Int): Unit =
    val s = base(srcY)
    val d = base(dstY)
    System.arraycopy(cp, s, cp, d, cols)
    System.arraycopy(fg, s, fg, d, cols)
    System.arraycopy(bg, s, bg, d, cols)
    System.arraycopy(fl, s, fl, d, cols)
    System.arraycopy(ul, s, ul, d, cols)
    System.arraycopy(link, s, link, d, cols)
    System.arraycopy(img, s, img, d, cols)
    wrapped(lineIdx(dstY)) = wrapped(lineIdx(srcY))

  /** 画面全体を消去(履歴は残す)。 */
  def clearScreen(bgColor: Int): Unit =
    var y = 0
    while y < rows do
      clearRow(y, bgColor)
      y += 1

  def clearHistory(): Unit =
    // 履歴行は画面の先頭より前にある。リングを進めずに論理的に捨てるだけでよい(中身は再利用時に上書きされる)
    histLen = 0

  /**
   * [regTop, regBot](両端含む)を n 行上へスクロール。空いた下側は bgColor で埋める。
   * regTop == 0 のときはリングを回して、押し出された行を履歴にする(alacritty と同じ。regBot が画面末尾でない場合、
   * リージョンより下の行は元の位置へ戻す)。
   */
  def scrollUp(regTop: Int, regBot: Int, n0: Int, bgColor: Int): Unit =
    val n = math.min(n0, regBot - regTop + 1)
    if n > 0 then
      if regTop == 0 then
        top = (top + n) % cap
        histLen = math.min(histLen + n, maxHistory)
        scrolled += n
        var r = rows - 1
        while r > regBot do
          copyRow(r - n, r)
          r -= 1
        var k = regBot - n + 1
        while k <= regBot do
          clearRow(k, bgColor)
          k += 1
      else
        var r = regTop
        while r <= regBot - n do
          copyRow(r + n, r)
          r += 1
        var k = regBot - n + 1
        while k <= regBot do
          clearRow(k, bgColor)
          k += 1

  /** [regTop, regBot] を n 行下へスクロール。空いた上側は bgColor で埋める(履歴には触れない)。 */
  def scrollDown(regTop: Int, regBot: Int, n0: Int, bgColor: Int): Unit =
    val n = math.min(n0, regBot - regTop + 1)
    if n > 0 then
      var r = regBot
      while r >= regTop + n do
        copyRow(r - n, r)
        r -= 1
      var k = regTop
      while k < regTop + n do
        clearRow(k, bgColor)
        k += 1

  /** 行内の全角の頭/スペーサの対応が壊れていたら、孤立したセルを空白にする。 */
  def sanitizeRow(y: Int): Unit =
    val b = base(y)
    var x = 0
    while x < cols do
      val f = fl(b + x)
      if (f & CellFlags.WideSpacer) != 0 && (x == 0 || (fl(b + x - 1) & CellFlags.Wide) == 0) then
        cp(b + x) = 0
        fl(b + x) = f & ~CellFlags.WideSpacer
      else if (f & CellFlags.Wide) != 0 && (x == cols - 1 || (fl(b + x + 1) & CellFlags.WideSpacer) == 0) then
        cp(b + x) = 0
        fl(b + x) = f & ~CellFlags.Wide
      x += 1
