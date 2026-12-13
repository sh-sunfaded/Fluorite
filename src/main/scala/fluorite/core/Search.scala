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

  /** findAll が返す一致の上限。 */
  val Limit = 10000

  /** 伸びる Int 配列(論理行を組み立てる作業用。箱詰めしない)。 */
  private final class IntBuf:
    var a = new Array[Int](256)
    var n = 0
    def add(v: Int): Unit =
      if n == a.length then a = java.util.Arrays.copyOf(a, n * 2)
      a(n) = v
      n += 1
    def result(): Array[Int] = java.util.Arrays.copyOf(a, n)

  /** 履歴を含む全行を論理行に分ける。最後の行の末尾の「未使用のセル」は含めない。 */
  def logicalLines(g: Grid): Vector[Line] =
    val out = Vector.newBuilder[Line]
    scanLines(g, -g.historySize, g.rows)(out += _)
    out.result()

  /**
   * 行 [from, until) を論理行に分けて、上から順に f へ渡す。from は論理行の先頭(from - 1 が折り返していない)、
   * until は論理行の終わり(until - 1 が折り返していないか最終行)であること。走査した行数を返す。
   */
  private[core] def scanLines(g: Grid, from: Int, until: Int)(f: Line => Unit): Int =
    val t = new IntBuf
    val xs = new IntBuf
    val ys = new IntBuf
    val ws = new IntBuf
    def flush(): Unit =
      f(new Line(t.result(), xs.result(), ys.result(), ws.result()))
      t.n = 0
      xs.n = 0
      ys.n = 0
      ws.n = 0
    val spacer = CellFlags.WideSpacer | CellFlags.LeadingSpacer
    val lo = math.max(from, -g.historySize)
    val hi = math.min(until, g.rows)
    var y = lo
    while y < hi do
      // この行の最後の使用済みセル(連続する行の途中では全セルを使う)
      var last = g.cols - 1
      val cont = g.isWrapped(y) && y < g.rows - 1
      if !cont then
        // 末尾の未使用セル(cp == 0 だった空白)を落とす。実際に書かれた空白は残す
        while last >= 0 && g.cpAt(last, y) == 0 && (g.flagsAt(last, y) & spacer) == 0 do last -= 1
      var x = 0
      while x <= last do
        val fl = g.flagsAt(x, y)
        if (fl & spacer) == 0 then
          val cp = g.cpAt(x, y)
          t.add(if cp == 0 then ' ' else cp)
          xs.add(x)
          ys.add(y)
          ws.add(if (fl & CellFlags.Wide) != 0 then 2 else 1)
        x += 1
      if !cont || y == hi - 1 then flush()
      y += 1
    math.max(0, hi - lo)

  private def toMatch(l: Line, s: Int, e: Int): Match =
    val last = e - 1
    Match(l.xs(s), l.ys(s), l.xs(last) + l.widths(last) - 1, l.ys(last))

  /** バッファ全体(履歴含む)の一致を、上から下の順に。limit 件まで。 */
  def findAll(g: Grid, re: Regex, limit: Int = Limit): Vector[Match] =
    val out = Vector.newBuilder[Match]
    findIn(g, re, -g.historySize, g.rows, limit, out)
    out.result()

  /** 行 [from, until)(scanLines と同じ条件)の一致を out へ足す。limit 件で止める。(足した件数, 走査した行数) を返す。 */
  private[core] def findIn(g: Grid, re: Regex, from: Int, until: Int, limit: Int, out: scala.collection.mutable.Growable[Match]): (Int, Int) =
    var n = 0
    val rows = scanLines(g, from, until) { l =>
      if n < limit && l.text.nonEmpty then
        val it = re.findAll(l.text).iterator
        while n < limit && it.hasNext do
          val (s, e) = it.next()
          out += toMatch(l, s, e)
          n += 1
    }
    (n, rows)

/**
 * 検索の状態(M7)。クエリ(正規表現。大文字を含まなければ大文字小文字を区別しない)、一致の一覧、フォーカス中の一致。
 * 方向は「Enter が進む向き」。ラップする(端まで行ったら反対側の端へ)。
 *
 * 出力があったときは markStale で「古い」と印を付けるだけにし、一致は次に読まれたとき(描画のときなど)に一度だけ求め直す。
 * 求め直しは差分で行う: 前回からスクロールで履歴へ入った行と画面の行だけを走査し、それより上の履歴の一致は
 * 行番号をずらして使い回す(履歴の行は書き換わらないため)。画面の取り替え・リサイズ・履歴の消去などでは全体を走査する。
 */
final class SearchState:
  var active = false
  var forward = true
  var query = ""
  var regex: Option[Regex] = None
  var error: Option[String] = None
  private var ms: Vector[Match] = Vector.empty
  private var fc = -1

  /** 検索を始めた位置(Grid の座標)。最初のフォーカスはここから探す。 */
  var originX = 0
  var originY = 0

  private var ver = 0L

  private var byRow: Map[Int, Vector[(Int, Int, Int)]] = Map.empty

  // 出力があって一致が古くなっている(次に読まれたときに求め直す)
  private var stale = false
  private var staleGrid: Grid = null

  // ms を求めたときの Grid の状態(差分更新の基準)
  private var baseValid = false
  private var baseScreen = 0L
  private var baseEpoch = 0L
  private var baseHist = 0
  private var baseClears = 0L
  private var baseCols = 0
  private var baseRows = 0

  /** 検査・計測用: 一致を求めるために走査した行数の累計。 */
  private[fluorite] var rowsScanned = 0L
  /** 検査用: false なら差分更新をせず、毎回全体を走査する(差分更新との比較用)。 */
  private[fluorite] var incremental = true

  /** 一致の一覧(上から下の順)。古ければ先に求め直す。 */
  def matches: Vector[Match] =
    sync()
    ms

  /** フォーカス中の一致の番号(-1 はなし)。古ければ先に求め直す。 */
  def focus: Int =
    sync()
    fc

  /** 内容(一致・フォーカス)が変わるたびに増える。古ければ先に求め直す。 */
  def version: Long =
    sync()
    ver

  def focused: Option[Match] =
    sync()
    if fc >= 0 && fc < ms.length then Some(ms(fc)) else None

  def begin(fwd: Boolean, x: Int, y: Int): Unit =
    active = true
    forward = fwd
    query = ""
    regex = None
    error = None
    stale = false
    ms = Vector.empty
    fc = -1
    baseValid = false
    originX = x
    originY = y
    reindex()

  def close(): Unit =
    active = false
    stale = false
    staleGrid = null
    ms = Vector.empty
    fc = -1
    baseValid = false
    reindex()

  /** クエリを設定し、一致を求め直して最初のフォーカスを決める。 */
  def setQuery(g: Grid, q: String): Unit =
    query = q
    stale = false
    if q.isEmpty then
      regex = None
      error = None
    else
      Regex.compileSmart(q) match
        case Right(r) =>
          regex = Some(r)
          error = None
        case Left(e) =>
          regex = None
          error = Some(e)
    baseValid = false
    recompute(g)
    fc = initialFocus()
    reindex()

  /** 出力があった時に呼ぶ: 一致が古くなったことだけを記録する(求め直しは次に読まれた時に一度だけ)。 */
  def markStale(g: Grid): Unit =
    if active && regex.nonEmpty then
      stale = true
      staleGrid = g

  private def sync(): Unit =
    if stale then
      stale = false
      val g = staleGrid
      staleGrid = null
      refresh(g)

  /** 内容が変わった(出力があった)時に一致を求め直す。フォーカスは同じ位置の一致に寄せる。 */
  def refresh(g: Grid): Unit =
    stale = false
    staleGrid = null
    val prev = if fc >= 0 && fc < ms.length then Some(ms(fc)) else None
    recompute(g)
    fc = prev match
      case Some(p) =>
        val i = ms.indexWhere(m => m.y0 == p.y0 && m.x0 == p.x0)
        if i >= 0 then i else initialFocus()
      case None => initialFocus()
    reindex()

  /** 保持している正規表現で一致を求め直す(できれば差分で)。 */
  private def recompute(g: Grid): Unit =
    regex match
      case None =>
        ms = Vector.empty
        baseValid = false
      case Some(r) =>
        if !(incremental && baseValid && updateIncrementally(g, r)) then
          val out = Vector.newBuilder[Match]
          rowsScanned += Search.findIn(g, r, -g.historySize, g.rows, Search.Limit, out)._2
          ms = out.result()
        baseValid = true
        baseScreen = g.storageToken >>> 32 // 画面(Screen)の識別。リングの拡張(下位の世代)では論理行は変わらない
        baseEpoch = g.scrollEpoch
        baseHist = g.historySize
        baseClears = g.historyClears
        baseCols = g.cols
        baseRows = g.rows

  /**
   * 前回の一致を使い回して求め直す。使い回せない状況なら false(呼び出し側が全体を走査する)。
   * 履歴の行は書き換わらないので、前回の画面の先頭より上(を含む論理行の手前まで)の一致は、スクロールした分だけ
   * 行番号をずらせばそのまま正しい。容量の上限で消えた一番上の論理行は、途中から始まる行として走査し直す。
   */
  private def updateIncrementally(g: Grid, r: Regex): Boolean =
    val hist = g.historySize
    val delta = g.scrollEpoch - baseEpoch
    if (g.storageToken >>> 32) != baseScreen || g.historyClears != baseClears || g.cols != baseCols || g.rows != baseRows then false
    else if delta < 0 || hist < baseHist || hist.toLong > baseHist + delta || delta >= hist then false
    else if ms.length >= Search.Limit then false
    else
      val d = delta.toInt
      val top = -hist
      val dropped = baseHist + d - hist
      // 下側: 前回の画面の先頭(いまの -d)を含む論理行の先頭から下を走査し直す
      var b = -d
      while b > top && g.isWrapped(b - 1) do b -= 1
      // 上側: 容量の上限で行が消えていれば、一番上の論理行を走査し直す
      var firstEnd = top
      if dropped > 0 then
        var e = top
        while e < g.rows - 1 && g.isWrapped(e) do e += 1
        firstEnd = e + 1
      if firstEnd >= b then false
      else
        val kept = Vector.newBuilder[Match]
        var crosses = false
        val it = ms.iterator
        while it.hasNext do
          val m0 = it.next()
          val y0 = m0.y0 - d
          val y1 = m0.y1 - d
          if y1 >= firstEnd && y0 < b then
            if y0 >= firstEnd && y1 < b then kept += Match(m0.x0, y0, m0.x1, y1)
            else crosses = true // 論理行の境目をまたぐ(折り返しの印が変わった)。全体を走査し直す
        if crosses then false
        else
          val out = Vector.newBuilder[Match]
          var scanned = 0
          if firstEnd > top then scanned += Search.findIn(g, r, top, firstEnd, Search.Limit, out)._2
          out ++= kept.result()
          scanned += Search.findIn(g, r, b, g.rows, Search.Limit, out)._2
          val all = out.result()
          ms = if all.length > Search.Limit then all.take(Search.Limit) else all
          rowsScanned += scanned
          true

  private def initialFocus(): Int =
    if ms.isEmpty then -1
    else if forward then
      val i = ms.indexWhere(_.startsAtOrAfter(originX, originY))
      if i >= 0 then i else 0
    else
      val i = ms.lastIndexWhere(m => !m.startsAtOrAfter(originX, originY) || (m.x0 == originX && m.y0 == originY))
      if i >= 0 then i else ms.length - 1

  /** 次へ(sameDirection = true は検索の向き、false は逆向き)。ラップする。フォーカスした一致を返す。 */
  def step(sameDirection: Boolean): Option[Match] =
    sync()
    if ms.isEmpty then None
    else
      val fwd = forward == sameDirection
      fc =
        if fc < 0 then (if fwd then 0 else ms.length - 1)
        else if fwd then (fc + 1) % ms.length
        else (fc - 1 + ms.length) % ms.length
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

  private def reindex(): Unit =
    val b = scala.collection.mutable.Map.empty[Int, Vector[(Int, Int, Int)]]
    for (m, i) <- ms.zipWithIndex do
      val kind = if i == fc then 2 else 1
      var y = m.y0
      while y <= m.y1 do
        val a = if y == m.y0 then m.x0 else 0
        val z = if y == m.y1 then m.x1 else Int.MaxValue
        b(y) = b.getOrElse(y, Vector.empty) :+ ((a, z, kind))
        y += 1
    byRow = b.toMap
    ver += 1

  /** セル (x, y) のマッチの種類(0 なし / 1 / 2 フォーカス)。 */
  def kindAt(x: Int, y: Int): Int =
    sync()
    byRow.get(y) match
      case None => 0
      case Some(v) =>
        var k = 0
        var i = 0
        while i < v.length do
          val (a, z, kind) = v(i)
          if x >= a && x <= z && kind > k then k = kind
          i += 1
        k

  /** 最下行に出す入力欄。 */
  def prompt: String =
    sync()
    val sign = if forward then "/" else "?"
    val info = error match
      case Some(e) => s"  [$e]"
      case None => if query.isEmpty then "" else if ms.isEmpty then "  [no match]" else s"  [${fc + 1}/${ms.length}]"
    sign + query + info
