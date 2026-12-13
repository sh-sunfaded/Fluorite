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
   * 内部用: セルが Screen の副表(CellExtra: 下線色・リンク・幅 0 の文字)を持っている。
   * Grid の外(cellAt の Cell など)には出さない。
   */
  final val Extra = 0x8000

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

  def copyFrom(o: Cursor): Unit =
    x = o.x
    y = o.y
    wrapPending = o.wrapPending
    fg = o.fg
    bg = o.bg
    flags = o.flags
    ul = o.ul
    link = o.link

  def resetAll(): Unit =
    x = 0
    y = 0
    wrapPending = false
    resetAttrs()

  def resetAttrs(): Unit =
    fg = Color.Default
    bg = Color.Default
    flags = 0
    ul = Color.Default
    link = 0

/**
 * 滅多に使わないセルの属性(M10)。普段のセルは cp / fg / bg / fl の 4 つの Int だけで済ませ、
 * これらを持つセルだけ fl の Extra ビットを立てて Screen の副表に入れる(alacritty の CellExtra と同じ考え方)。
 * 不変なので、セルのコピーでは同じオブジェクトを共有してよい。
 */
final class CellExtra(val ul: Int, val link: Int, val zw: String)

/**
 * 1 画面分のセル格納(リングバッファ)。画面 rows 行 + スクロールバック(最大 maxHistory 行)を 1 本のリングで持つ。
 * 行の物理位置は `lineIdx(y)`。y = 0 が画面の先頭行、y < 0 がスクロールバック(-1 が一番新しい履歴)。
 * 全ゼロのセルが「空白(デフォルト色・属性なし)」。
 *
 * M11(alacritty の Row::occ / Storage に倣う):
 *  - リングの容量 cap は可変。初めは可視行だけで、履歴が要るたびに GrowStep 行ずつ maxHistory まで伸ばす。
 *  - 物理行ごとに occ(先頭から何セル目までが「空白でないかもしれない」か)と tailBg(occ 以降のセルの背景)を持つ。
 *    不変条件: 物理行 r の [occ(r), cols) のセルは cp = fg = fl = 0 かつ bg = tailBg(r)。
 *    セルを書く側は touch で occ を伸ばす約束。行の消去は [0, occ) だけ掃除すればよい。
 */
final class Screen(val cols: Int, val rows: Int, val maxHistory: Int):
  require(cols > 0 && rows > 0 && maxHistory >= 0)
  private val maxCap = rows + maxHistory
  private var cap = rows
  /**
   * セル: 1 セル = Int 4 つ(cp, fg, bg, fl)を並べた 1 本の配列。セル i の cp は cells(4i)。
   * 4 本の配列に分けていた時は、LF で一番古い行を使い回すたびに冷えたキャッシュ行を 4 本読んでいた(履歴 10000 行で LF が半分の速さ)。
   * 並べておけば 1 本で済む。C 側(fluorite.c.CellsC)も同じ並びを前提にする。
   */
  var cells = new Array[Int](cap * cols * Screen.CellInts)
  inline def cp(i: Int): Int = cells(i << 2)
  inline def fg(i: Int): Int = cells((i << 2) + 1)
  inline def bg(i: Int): Int = cells((i << 2) + 2)
  inline def fl(i: Int): Int = cells((i << 2) + 3)
  inline def setCp(i: Int, v: Int): Unit = cells(i << 2) = v
  inline def setFg(i: Int, v: Int): Unit = cells((i << 2) + 1) = v
  inline def setBg(i: Int, v: Int): Unit = cells((i << 2) + 2) = v
  inline def setFl(i: Int, v: Int): Unit = cells((i << 2) + 3) = v
  /** セル i の 4 つをまとめて書く(副表はそのまま。fl に Extra ビットが無ければ無視される)。 */
  inline def setCell(i: Int, cpv: Int, fgv: Int, bgv: Int, flv: Int): Unit =
    val b = i << 2
    cells(b) = cpv
    cells(b + 1) = fgv
    cells(b + 2) = bgv
    cells(b + 3) = flv
  /**
   * 物理行ごとの付帯情報(Ghostty の Row に倣って 1 行 = Int 4 つに並べる): occ(占有セル数)、tailBg(occ 以降のセルの背景色)、
   * 状態ビット(RowDirty / RowWrapped)、予備。以前は occ / tailBg / dirty / wrapped を 4 本の配列に分けて持っていて、
   * 長い履歴で一番古い行を使い回す LF のたびに冷えたキャッシュ行を 4 本読んでいた。並べれば 1 本で、隣の行の分も同じ行に乗る。
   *
   * dirty(M12、push 型ダメージ): 「前回の描画から書き換えた」。セルを書き換える経路(touch / clearRange / clearRow /
   * copyRow / markFull / sanitizeRow と、Grid の markDirty)が立て、描画側(Damage)が表示中の行だけ下ろす。
   * 表示していない履歴行のフラグは立ったままでよい(描き直しが 1 回増えるだけ)。
   * wrapped: その行が次の行へ折り返されている(自動折り返しで継続している)。
   */
  private var meta = new Array[Int](cap * Screen.MetaInts)
  private inline def occ(r: Int): Int = meta(r << 2)
  private inline def setOcc(r: Int, v: Int): Unit = meta(r << 2) = v
  private inline def tailBg(r: Int): Int = meta((r << 2) + 1)
  private inline def setTailBg(r: Int, v: Int): Unit = meta((r << 2) + 1) = v
  private inline def setDirtyR(r: Int): Unit = meta((r << 2) + 2) |= Screen.RowDirty
  /** この Screen の識別子と、リングの再配置(grow)の世代。変わったら描画側は全行を描き直す。 */
  private val id = Screen.nextId()
  private var gen = 0
  def token: Long = (id.toLong << 32) | gen.toLong
  def markDirty(y: Int): Unit = setDirtyR(lineIdx(y))
  def isDirtyPhys(r: Int): Boolean = (meta((r << 2) + 2) & Screen.RowDirty) != 0
  def clearDirtyPhys(r: Int): Unit = meta((r << 2) + 2) &= ~Screen.RowDirty
  /** 物理行 r が次の行へ折り返されているか。 */
  def wrappedPhys(r: Int): Boolean = (meta((r << 2) + 2) & Screen.RowWrapped) != 0
  def setWrappedPhys(r: Int, v: Boolean): Unit =
    val k = (r << 2) + 2
    meta(k) = if v then meta(k) | Screen.RowWrapped else meta(k) & ~Screen.RowWrapped
  /**
   * 副表: セルの位置 → CellExtra。fl に Extra ビットがあるセルだけが意味を持つ(ビットの無いセルの古い項目は無視する。
   * 消去のたびに表を掃除しないための約束)。下線色(ul)、OSC 8 のリンク id(link)、
   * 幅 0 の文字(zw: 結合文字など。alacritty の Cell の zerowidth)。
   */
  private var extras = new java.util.HashMap[Integer, CellExtra]()

  def extraAt(i: Int): CellExtra = if (fl(i) & CellFlags.Extra) == 0 then null else extras.get(i)
  def ulAt(i: Int): Int = { val e = extraAt(i); if e == null then 0 else e.ul }
  def linkAt(i: Int): Int = { val e = extraAt(i); if e == null then 0 else e.link }
  def zwAt(i: Int): String = { val e = extraAt(i); if e == null then null else e.zw }

  /** セル i の副表を置き換える(すべて空なら Extra ビットを下ろす)。fl の他のビットは変えない。 */
  def setExtra(i: Int, ul: Int, link: Int, zw: String): Unit =
    if ul == 0 && link == 0 && zw == null then
      if (fl(i) & CellFlags.Extra) != 0 then
        setFl(i, fl(i) & ~CellFlags.Extra)
        extras.remove(i)
    else
      setFl(i, fl(i) | CellFlags.Extra)
      extras.put(i, new CellExtra(ul, link, zw))

  def setZw(i: Int, z: String): Unit =
    val e = extraAt(i)
    if e == null then setExtra(i, 0, 0, z) else setExtra(i, e.ul, e.link, z)

  /** fl(dst) を fl(src) からコピーした後に呼ぶ: 副表も dst へ写す(Extra ビットは fl と一緒に写っている)。 */
  def copyExtra(src: Int, dst: Int): Unit =
    if (fl(src) & CellFlags.Extra) != 0 then extras.put(dst, extras.get(src))

  /** 別の Screen のセル si の副表を、このセル di へ写す(fl は呼び出し側がコピー済み)。 */
  def copyExtraFrom(o: Screen, si: Int, di: Int): Unit =
    if (o.fl(si) & CellFlags.Extra) != 0 then extras.put(di, o.extras.get(si))

  /** 画面の先頭行(y = 0)のリング上の位置。 */
  private var top = 0
  /** 履歴の行数(0..maxHistory)。 */
  var histLen = 0
  /** 画面の先頭からスクロールで履歴へ押し出した行数の累計(選択範囲がスクロールに追従するための基準。M6)。 */
  var scrolled = 0L

  val cursor = new Cursor
  val saved = new Cursor

  /** 現在確保している行数(テスト・計測用)。 */
  def capacity: Int = cap

  def lineIdx(y: Int): Int =
    // 普段の y(-cap < top + y < 2 * cap)は引き算 1 回で済ませ、剰余(除算)はそれ以外の時だけにする
    var v = top + y
    if v >= cap then
      v -= cap
      if v >= cap then v %= cap
    else if v < 0 then
      v += cap
      if v < 0 then
        v %= cap
        if v < 0 then v += cap
    v

  def base(y: Int): Int = lineIdx(y) * cols

  def idx(x: Int, y: Int): Int = base(y) + x

  /** y が表現可能な行か(履歴を含む)。 */
  def validRow(y: Int): Boolean = y >= -histLen && y < rows

  // ---- 占有(occ)

  /** 行 y の [0, end) にセルを書いた(または書く)ことを記録する。 */
  def touch(y: Int, end: Int): Unit =
    val r = lineIdx(y)
    setDirtyR(r)
    if occ(r) < end then setOcc(r, end)

  /** 行 y を全幅「使用中」にする(arraycopy などで丸ごと書いた時)。 */
  def markFull(y: Int): Unit =
    val r = lineIdx(y)
    setDirtyR(r)
    setOcc(r, cols)

  /**
   * 行 y の見た目を決める内容(使用範囲のセルの cp / fg / bg / flags と、下線色・幅 0 の文字)だけから求めるハッシュ(M12: 行キャッシュのキー。
   * termwiz の Line::compute_shape_hash と同じ考え方)。occ 以降は空白 + tailBg なので、occ と tailBg だけ足す。
   * 折り返しフラグ・OSC 8 のリンクは見た目に出ないので含めない。
   */
  def rowHash(y: Int): Long =
    val r = lineIdx(y)
    val b = r * cols
    val end = occ(r)
    var h = 0x9e3779b97f4a7c15L ^ (end.toLong * 0x100000001b3L) ^ (tailBg(r).toLong << 17)
    var x = 0
    while x < end do
      val i = b + x
      var f = fl(i)
      h = (h ^ (cp(i).toLong | (f.toLong << 32))) * 0xff51afd7ed558ccdL
      h ^= h >>> 32
      h = (h ^ (fg(i).toLong | (bg(i).toLong << 32))) * 0xc4ceb9fe1a85ec53L
      h ^= h >>> 29
      if (f & CellFlags.Extra) != 0 then
        val e = extras.get(i)
        if e != null then
          h = (h ^ (e.ul.toLong | ((if e.zw == null then 0 else e.zw.hashCode).toLong << 32))) * 0xff51afd7ed558ccdL
          h ^= h >>> 32
      x += 1
    h

  /** 行 y の、空白でないかもしれない範囲の終わり(occ 以降の背景が既定色でなければ行末まで)。 */
  def usedEnd(y: Int): Int =
    val r = lineIdx(y)
    if tailBg(r) != 0 then cols else occ(r)

  /** 検査用: 不変条件(occ 以降は空白 + 同じ背景)が守られているか。破れていれば説明を返す。 */
  def checkInvariants(): Option[String] =
    var r = 0
    while r < cap do
      var x = occ(r)
      while x < cols do
        val i = r * cols + x
        if cp(i) != 0 || fg(i) != 0 || fl(i) != 0 || bg(i) != tailBg(r) then
          return Some(s"row $r occ=${occ(r)} tailBg=${tailBg(r)}: cell $x cp=${cp(i)} fg=${fg(i)} bg=${bg(i)} fl=${fl(i)}")
        x += 1
      r += 1
    None

  /** 履歴を rows + n 行ぶん確保しておく(Reflow が履歴行を直接書く前に呼ぶ)。 */
  def reserve(n: Int): Unit = if rows + n > cap then grow(rows + n)

  /**
   * 容量を need 行以上へ伸ばす。リングを論理順(履歴の最古 → 画面の最下行)に並べ直して新しい配列へ写す
   * (副表のキーは物理位置なので付け替える)。
   */
  private def grow(need: Int): Unit =
    val newCap = math.min(maxCap, math.max(need, cap + Screen.GrowStep))
    if newCap > cap then
      val ncells = new Array[Int](newCap * cols * Screen.CellInts)
      val nmeta = new Array[Int](newCap * Screen.MetaInts)
      val total = rows + histLen
      val inv = new Array[Int](cap)
      java.util.Arrays.fill(inv, -1)
      var k = 0
      while k < total do
        val src = lineIdx(k - histLen)
        inv(src) = k
        System.arraycopy(cells, src * cols * Screen.CellInts, ncells, k * cols * Screen.CellInts, cols * Screen.CellInts)
        // dirty は落とす(gen が変わるので描画側は全行を描き直す)。wrapped は残す
        nmeta(k << 2) = occ(src)
        nmeta((k << 2) + 1) = tailBg(src)
        nmeta((k << 2) + 2) = meta((src << 2) + 2) & Screen.RowWrapped
        k += 1
      // 論理の範囲外の行は捨てるが、不変条件のため背景(tailBg 0)の行は 0 のまま(bg も 0)
      if !extras.isEmpty then
        val ne = new java.util.HashMap[Integer, CellExtra]()
        val it = extras.entrySet().iterator()
        while it.hasNext do
          val e = it.next()
          val key = e.getKey.intValue
          val nr = inv(key / cols)
          if nr >= 0 then ne.put(nr * cols + key % cols, e.getValue)
        extras = ne
      cells = ncells
      meta = nmeta
      gen += 1
      top = histLen
      cap = newCap

  // ---- 消去・コピー

  /**
   * [from, from + n) のセルを空白にする(cp = fg = fl = 0、bg = bgColor)。短い範囲はその場で、長い範囲は C でまとめて埋める。
   * java.util.Arrays.fill は Scala Native 0.5 では範囲検査で値をボックス化するので使わない(LF scroll の約 6 割を使っていた)。
   */
  private def blankCells(from: Int, n: Int, bgColor: Int): Unit =
    if n < Screen.ShortClear then
      var i = from
      val to = from + n
      while i < to do
        setCell(i, 0, 0, bgColor, 0)
        i += 1
    else fluorite.c.CellsC.clear(cells, from, n, bgColor)

  def clearRange(y: Int, x0: Int, x1: Int, bgColor: Int): Unit =
    if x1 > x0 then
      val r = lineIdx(y)
      setDirtyR(r)
      blankCells(r * cols + x0, x1 - x0, bgColor) // Extra ビットも消える(副表の古い項目は無視される)
      // 背景が行末の既定と違う色なら、その範囲は「使用中」
      if bgColor != tailBg(r) && occ(r) < x1 then setOcc(r, x1)

  /** 行を消す: 使用中の [0, occ) だけを掃除する。行末の背景が違う時だけ全幅(alacritty の Row::reset)。 */
  def clearRow(y: Int, bgColor: Int): Unit =
    val r = lineIdx(y)
    val n = if tailBg(r) != bgColor then cols else occ(r)
    if n > 0 then blankCells(r * cols, n, bgColor)
    val k = r << 2
    meta(k) = 0
    meta(k + 1) = bgColor
    meta(k + 2) = Screen.RowDirty // wrapped も下ろす

  def copyRow(srcY: Int, dstY: Int): Unit =
    val rs = lineIdx(srcY)
    val rd = lineIdx(dstY)
    val os = occ(rs)
    var n = math.max(os, occ(rd))
    if n < cols && tailBg(rs) != tailBg(rd) then n = cols
    if n > 0 then
      val s = rs * cols
      val d = rd * cols
      System.arraycopy(cells, s * Screen.CellInts, cells, d * Screen.CellInts, n * Screen.CellInts)
      if !extras.isEmpty then
        var x = 0
        while x < n do
          copyExtra(s + x, d + x)
          x += 1
    setOcc(rd, os)
    setTailBg(rd, tailBg(rs))
    meta((rd << 2) + 2) = (meta((rs << 2) + 2) & Screen.RowWrapped) | Screen.RowDirty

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
        val newHist = math.min(histLen + n, maxHistory)
        if rows + newHist > cap then grow(rows + newHist)
        top += n
        if top >= cap then top -= cap
        histLen = newHist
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

  /** 行内の全角の頭/スペーサの対応が壊れていたら、孤立したセルを空白にする(使用中の範囲だけ見ればよい)。 */
  def sanitizeRow(y: Int): Unit =
    val r = lineIdx(y)
    val b = r * cols
    val end = occ(r)
    var x = 0
    while x < end do
      val f = fl(b + x)
      if (f & CellFlags.WideSpacer) != 0 && (x == 0 || (fl(b + x - 1) & CellFlags.Wide) == 0) then
        setDirtyR(r)
        setCp(b + x, 0)
        setFl(b + x, f & ~CellFlags.WideSpacer)
        setZw(b + x, null)
      else if (f & CellFlags.Wide) != 0 && (x == cols - 1 || (fl(b + x + 1) & CellFlags.WideSpacer) == 0) then
        setDirtyR(r)
        setCp(b + x, 0)
        setFl(b + x, f & ~CellFlags.Wide)
        setZw(b + x, null)
      x += 1

object Screen:
  /** 1 セルの Int の数(cells の並び。fluorite.c.CellsC.CellInts と同じ)。 */
  final val CellInts = 4
  /** 1 行の付帯情報の Int の数(occ, tailBg, 状態ビット, 予備)。 */
  final val MetaInts = 4
  /** 行の状態ビット: 前回の描画から書き換えた。 */
  final val RowDirty = 0x1
  /** 行の状態ビット: 次の行へ折り返されている。 */
  final val RowWrapped = 0x2
  private var idCounter = 0
  private def nextId(): Int =
    idCounter += 1
    idCounter

  /** 履歴が必要になった時に一度に伸ばす行数(alacritty の MAX_CACHE_SIZE に倣う)。 */
  final val GrowStep = 1000

  /** これより短い範囲の消去は C を呼ばずにその場で書く(LF scroll のように 1 セルだけの消去が多い時の呼び出しの手間を省く)。 */
  final val ShortClear = 16
