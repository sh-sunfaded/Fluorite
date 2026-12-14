package fluorite.core

/** 端末内の一致。Grid の座標(履歴は y < 0)で、終端のセルも含む。 */
final case class Match(x0: Int, y0: Int, x1: Int, y1: Int):
  def startsBefore(x: Int, y: Int): Boolean = y0 < y || (y0 == y && x0 < x)
  def startsAtOrAfter(x: Int, y: Int): Boolean = y0 > y || (y0 == y && x0 >= x)
  def contains(x: Int, y: Int): Boolean =
    (y > y0 || (y == y0 && x >= x0)) && (y < y1 || (y == y1 && x <= x1))

object Search:
  /** 論理行(折り返しでつながった行)。text の i 番目の文字はセル (xs(i), ys(i)) にあり、wide はそのスペーサを含めて幅 2。 */
  final class Line(val text: Array[Int], val xs: Array[Int], val ys: Array[Int], val widths: Array[Int])

  /** 履歴を含む全行を論理行に分ける。最後の行の末尾の「未使用のセル」は含めない。 */
  def logicalLines(g: Grid): Vector[Line] = logicalLines(g, -g.historySize, g.rows - 1)

  /**
   * 行 [yFrom, yTo] に掛かる論理行だけを、上から順に(yFrom を含む論理行はその先頭の行から)。
   * 箱詰めを避けるため、Int の可変長配列に直接書き、セルは Cell を作らずに読む。
   */
  def logicalLines(g: Grid, yFrom: Int, yTo: Int): Vector[Line] =
    val out = Vector.newBuilder[Line]
    val t = new IntBuf
    val xs = new IntBuf
    val ys = new IntBuf
    val ws = new IntBuf
    val lo = -g.historySize
    var y = math.max(yFrom, lo)
    while y > lo && g.isWrapped(y - 1) do y -= 1
    val end = math.min(yTo, g.rows - 1)
    var go = y <= end
    while go do
      // この行の最後の使用済みセル(連続する行の途中では全セルを使う)
      var last = g.cols - 1
      val cont = g.isWrapped(y) && y < g.rows - 1
      if !cont then
        while last >= 0 && g.cpAt(last, y) == 0 && (g.flagsAt(last, y) & (CellFlags.WideSpacer | CellFlags.LeadingSpacer)) == 0 do last -= 1
      var x = 0
      while x <= last do
        val f = g.flagsAt(x, y)
        if (f & (CellFlags.WideSpacer | CellFlags.LeadingSpacer)) == 0 then
          val cp = g.cpAt(x, y)
          t += (if cp == 0 then ' ' else cp)
          xs += x
          ys += y
          ws += (if (f & CellFlags.Wide) != 0 then 2 else 1)
        x += 1
      if !cont then
        // 末尾の未使用セル(cp == 0 だった空白)を落とす。実際に書かれた空白は残す
        out += new Line(t.result(), xs.result(), ys.result(), ws.result())
        t.clear(); xs.clear(); ys.clear(); ws.clear()
        if y >= end then go = false
      y += 1
      if y >= g.rows then go = false
    out.result()

  /** Int の可変長配列(java.util.ArrayList[Int] は 1 要素ごとに箱を作るので使わない)。 */
  private final class IntBuf:
    private var a = new Array[Int](256)
    private var n = 0
    def +=(v: Int): Unit =
      if n == a.length then a = java.util.Arrays.copyOf(a, n * 2)
      a(n) = v
      n += 1
    def clear(): Unit = n = 0
    def result(): Array[Int] = java.util.Arrays.copyOf(a, n)

  private def toMatch(l: Line, s: Int, e: Int): Match =
    val last = e - 1
    Match(l.xs(s), l.ys(s), l.xs(last) + l.widths(last) - 1, l.ys(last))

  /** バッファ全体(履歴含む)の一致を、上から下の順に。limit 件まで。 */
  def findAll(g: Grid, re: Regex, limit: Int = 10000): Vector[Match] = findIn(g, re, -g.historySize, g.rows - 1, limit)

  /** 行 [yFrom, yTo] に掛かる論理行の一致を、上から下の順に。limit 件まで。 */
  def findIn(g: Grid, re: Regex, yFrom: Int, yTo: Int, limit: Int): Vector[Match] =
    val out = Vector.newBuilder[Match]
    var n = 0
    for l <- logicalLines(g, yFrom, yTo) if n < limit do
      if l.text.nonEmpty then
        for (s, e) <- re.findAll(l.text) if n < limit do
          out += toMatch(l, s, e)
          n += 1
    out.result()

/**
 * 検索の状態(M7)。クエリ(正規表現。大文字を含まなければ大文字小文字を区別しない)、一致の一覧、フォーカス中の一致。
 * 方向は「Enter が進む向き」。ラップする(端まで行ったら反対側の端へ)。
 */
final class SearchState:
  var active = false
  var forward = true
  var query = ""
  var regex: Option[Regex] = None
  var error: Option[String] = None
  var matches: Vector[Match] = Vector.empty
  var focus = -1

  /** 検索を始めた位置(Grid の座標)。最初のフォーカスはここから探す。 */
  var originX = 0
  var originY = 0

  /** 内容(一致・フォーカス)が変わるたびに増える。 */
  var version = 0L

  // 描画がセルごとに引く索引: 一致を行ごとの区間に分けたもの(y の昇順)。区間 i は行 segY(i) の [segA(i), segZ(i)] で、
  // 種類は segK(i)(1 / 2 フォーカス)。出力のたびに作り直すので、配列は 2 組(seg* と old*)を入れ替えて使い回し、
  // 足りない時だけ大きくする。old* は直前の索引で、refresh で中身が変わったかを比べるのにも使う。
  private var segY = new Array[Int](16)
  private var segA = new Array[Int](16)
  private var segZ = new Array[Int](16)
  private var segK = new Array[Int](16)
  private var segN = 0
  private var oldY = new Array[Int](16)
  private var oldA = new Array[Int](16)
  private var oldZ = new Array[Int](16)
  private var oldK = new Array[Int](16)

  // 出力のたびの求め直し(refresh)を、新しく出た行だけで済ませるためのキャッシュ。
  // 履歴の行は押し出された後は変わらないので、「最新の履歴行(y = -1)を含む論理行より上」で終わる論理行の一致は
  // 絶対行(y + scrollEpoch)で覚えておき、次は境界から下だけを探す。画面の器(リサイズ・代替画面)・クエリ・上限で捨てる。
  private var frozen: Vector[Match] = Vector.empty // y は frozenEpoch 基準
  private var frozenEpoch = 0L
  private var frozenEndAbs = Long.MinValue // この絶対行から下はまだ探していない(論理行の先頭)
  private var frozenKey: AnyRef = null
  private var frozenRe: Regex = null
  private val Limit = 10000

  private def dropCache(): Unit =
    frozen = Vector.empty
    frozenKey = null
    frozenRe = null
    frozenEndAbs = Long.MinValue

  def focused: Option[Match] = if focus >= 0 && focus < matches.length then Some(matches(focus)) else None

  def begin(fwd: Boolean, x: Int, y: Int): Unit =
    active = true
    forward = fwd
    query = ""
    regex = None
    error = None
    matches = Vector.empty
    focus = -1
    originX = x
    originY = y
    reindex()

  def close(): Unit =
    active = false
    dropCache()
    matches = Vector.empty
    focus = -1
    reindex()

  /** クエリを設定し、一致を求め直して最初のフォーカスを決める。 */
  def setQuery(g: Grid, q: String): Unit =
    query = q
    recompute(g)
    focus = initialFocus()
    reindex()

  /** 内容が変わった(出力があった)時に一致を求め直す。フォーカスは同じ位置の一致に寄せる。 */
  def refresh(g: Grid): Unit =
    val prev = focused
    regex match
      case Some(r) if query.nonEmpty => matches = incremental(g, r)
      case _ => recompute(g)
    focus = prev match
      case Some(p) =>
        val i = matches.indexWhere(m => m.y0 == p.y0 && m.x0 == p.x0)
        if i >= 0 then i else initialFocus()
      case None => initialFocus()
    // 出力のたびに呼ばれるので、一致(位置と種類)が前と同じなら version を上げない(全行の描き直しを省く)
    reindex(onlyIfChanged = true)

  private def recompute(g: Grid): Unit =
    if query.isEmpty then
      regex = None
      error = None
      matches = Vector.empty
    else
      Regex.compileSmart(query) match
        case Right(r) =>
          regex = Some(r)
          error = None
          dropCache()
          matches = incremental(g, r)
        case Left(e) =>
          regex = None
          error = Some(e)
          matches = Vector.empty

  /** Search.findAll(g, r) と同じ結果を、前回から凍結できた一致を使い回して求める。 */
  private def incremental(g: Grid, r: Regex): Vector[Match] =
    val epoch = g.scrollEpoch
    val hist = g.historySize
    if (frozenKey ne g.contentKey) || (frozenRe ne r) || epoch < frozenEpoch then dropCache()
    // 次の境界: 最新の履歴行(y = -1)を含む論理行の先頭。そこより上で終わる論理行の一致は次から探さない
    var bound = 0
    if hist > 0 then
      bound = -1
      while bound > -hist && g.isWrapped(bound - 1) do bound -= 1
    val result =
      if frozenKey == null then Search.findAll(g, r, Limit)
      else
        val shift = (epoch - frozenEpoch).toInt
        val from = math.max((frozenEndAbs - epoch).toInt, -hist)
        // 一番上の論理行は、先頭が押し出されて切れていることがあるので探し直す(from より上にある時だけ)
        var topEnd = -hist
        while topEnd < g.rows - 1 && g.isWrapped(topEnd) do topEnd += 1
        val top = if topEnd < from then Search.findIn(g, r, -hist, topEnd, Limit) else Vector.empty
        val b = Vector.newBuilder[Match]
        b ++= top
        val cut = if topEnd < from then topEnd else -hist - 1
        for m <- frozen do
          val y0 = m.y0 - shift
          if y0 > cut && y0 >= -hist then b += Match(m.x0, y0, m.x1, m.y1 - shift)
        val kept = b.result()
        if kept.length >= Limit then Search.findAll(g, r, Limit)
        else kept ++ Search.findIn(g, r, from, g.rows - 1, Limit - kept.length)
    if result.length >= Limit then dropCache()
    else
      frozen = result.takeWhile(_.y1 < bound)
      frozenEpoch = epoch
      frozenEndAbs = bound.toLong + epoch
      frozenKey = g.contentKey
      frozenRe = r
    result

  private def initialFocus(): Int =
    if matches.isEmpty then -1
    else if forward then
      val i = matches.indexWhere(_.startsAtOrAfter(originX, originY))
      if i >= 0 then i else 0
    else
      val i = matches.lastIndexWhere(m => !m.startsAtOrAfter(originX, originY) || (m.x0 == originX && m.y0 == originY))
      if i >= 0 then i else matches.length - 1

  /** 次へ(sameDirection = true は検索の向き、false は逆向き)。ラップする。フォーカスした一致を返す。 */
  def step(sameDirection: Boolean): Option[Match] =
    if matches.isEmpty then None
    else
      val fwd = forward == sameDirection
      focus =
        if focus < 0 then (if fwd then 0 else matches.length - 1)
        else if fwd then (focus + 1) % matches.length
        else (focus - 1 + matches.length) % matches.length
      reindex()
      focused

  /** vi の n / N 用: active でなくても、保持している正規表現で一致を求め直して、点 (x, y) の次 / 前へ。 */
  def stepFrom(g: Grid, x: Int, y: Int, sameDirection: Boolean): Option[Match] =
    regex.flatMap { r =>
      val ms = Search.findAll(g, r)
      if ms.isEmpty then None
      else
        val fwd = forward == sameDirection
        val i =
          if fwd then ms.indexWhere(m => m.y0 > y || (m.y0 == y && m.x0 > x))
          else ms.lastIndexWhere(m => m.startsBefore(x, y))
        Some(if i >= 0 then ms(i) else if fwd then ms.head else ms.last)
    }

  /**
   * 一致から行ごとの区間の索引を作り直す。onlyIfChanged なら、前の索引と同じ時は version を上げない。
   * 索引の中身(区間の位置と種類)が同じなら一致の一覧とフォーカスも同じ(区間は z = Int.MaxValue で次の行へ続くので、
   * 一致への分け方が一通りに決まる)ので、描画と入力欄の表示は変わらない。
   */
  private def reindex(onlyIfChanged: Boolean = false): Unit =
    // 前回の索引を old 側へ退避し、seg 側へ書き直す
    var t = oldY; oldY = segY; segY = t
    t = oldA; oldA = segA; segA = t
    t = oldZ; oldZ = segZ; segZ = t
    t = oldK; oldK = segK; segK = t
    val prevN = segN
    var need = 0
    var i = 0
    while i < matches.length do
      val m = matches(i)
      need += m.y1 - m.y0 + 1
      i += 1
    if need > segY.length then
      val c = math.max(need, segY.length * 2)
      segY = new Array[Int](c)
      segA = new Array[Int](c)
      segZ = new Array[Int](c)
      segK = new Array[Int](c)
    var n = 0
    var sorted = true
    i = 0
    while i < matches.length do
      val m = matches(i)
      val kind = if i == focus then 2 else 1
      var y = m.y0
      while y <= m.y1 do
        if n > 0 && y < segY(n - 1) then sorted = false
        segY(n) = y
        segA(n) = if y == m.y0 then m.x0 else 0
        segZ(n) = if y == m.y1 then m.x1 else Int.MaxValue
        segK(n) = kind
        n += 1
        y += 1
      i += 1
    segN = n
    if !sorted then sortSegments()
    val same = onlyIfChanged && n == prevN &&
      java.util.Arrays.equals(segY, 0, n, oldY, 0, n) && java.util.Arrays.equals(segA, 0, n, oldA, 0, n) &&
      java.util.Arrays.equals(segZ, 0, n, oldZ, 0, n) && java.util.Arrays.equals(segK, 0, n, oldK, 0, n)
    if !same then version += 1

  /**
   * 一致は上から下の順に並ぶので区間も y の昇順になるはずだが、そうでない時の保険に y で並べ直す(安定なので同じ行の順序は保つ)。
   * kindAt は同じ行の区間の最大の種類を取るだけなので、同じ行の中の順序には依らない。
   */
  private def sortSegments(): Unit =
    val idx = (0 until segN).sortBy(k => segY(k)).toArray
    val y = idx.map(segY(_))
    val a = idx.map(segA(_))
    val z = idx.map(segZ(_))
    val k = idx.map(segK(_))
    System.arraycopy(y, 0, segY, 0, segN)
    System.arraycopy(a, 0, segA, 0, segN)
    System.arraycopy(z, 0, segZ, 0, segN)
    System.arraycopy(k, 0, segK, 0, segN)

  /** セル (x, y) のマッチの種類(0 なし / 1 / 2 フォーカス)。 */
  def kindAt(x: Int, y: Int): Int =
    // y 以上の最初の区間を二分探索で探し、同じ行の区間だけを見る
    var lo = 0
    var hi = segN
    while lo < hi do
      val mid = (lo + hi) >>> 1
      if segY(mid) < y then lo = mid + 1 else hi = mid
    var k = 0
    var i = lo
    while i < segN && segY(i) == y do
      if x >= segA(i) && x <= segZ(i) && segK(i) > k then k = segK(i)
      i += 1
    k

  /** 最下行に出す入力欄。 */
  def prompt: String =
    val sign = if forward then "/" else "?"
    val info = error match
      case Some(e) => s"  [$e]"
      case None => if query.isEmpty then "" else if matches.isEmpty then "  [no match]" else s"  [${focus + 1}/${matches.length}]"
    sign + query + info
