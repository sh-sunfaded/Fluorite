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
  def logicalLines(g: Grid): Vector[Line] =
    val out = Vector.newBuilder[Line]
    val t = new java.util.ArrayList[Int]
    val xs = new java.util.ArrayList[Int]
    val ys = new java.util.ArrayList[Int]
    val ws = new java.util.ArrayList[Int]
    def flush(): Unit =
      // 末尾の未使用セル(cp == 0 だった空白)を落とす。実際に書かれた空白は残す
      out += new Line(t.stream().mapToInt(i => i).toArray, xs.stream().mapToInt(i => i).toArray, ys.stream().mapToInt(i => i).toArray, ws.stream().mapToInt(i => i).toArray)
      t.clear()
      xs.clear()
      ys.clear()
      ws.clear()
    var y = -g.historySize
    while y < g.rows do
      // この行の最後の使用済みセル(連続する行の途中では全セルを使う)
      var last = g.cols - 1
      val cont = g.isWrapped(y) && y < g.rows - 1
      if !cont then
        while last >= 0 && g.cellAt(last, y).cp == 0 && (g.cellAt(last, y).flags & (CellFlags.WideSpacer | CellFlags.LeadingSpacer)) == 0 do last -= 1
      var x = 0
      while x <= last do
        val c = g.cellAt(x, y)
        if (c.flags & (CellFlags.WideSpacer | CellFlags.LeadingSpacer)) == 0 then
          t.add(if c.cp == 0 then ' ' else c.cp)
          xs.add(x)
          ys.add(y)
          ws.add(if (c.flags & CellFlags.Wide) != 0 then 2 else 1)
        x += 1
      if !cont then flush()
      y += 1
    out.result()

  private def toMatch(l: Line, s: Int, e: Int): Match =
    val last = e - 1
    Match(l.xs(s), l.ys(s), l.xs(last) + l.widths(last) - 1, l.ys(last))

  /** バッファ全体(履歴含む)の一致を、上から下の順に。limit 件まで。 */
  def findAll(g: Grid, re: Regex, limit: Int = 10000): Vector[Match] =
    val out = Vector.newBuilder[Match]
    var n = 0
    for l <- logicalLines(g) if n < limit do
      if l.text.nonEmpty then
        for (s, e) <- re.findAll(l.text) if n < limit do
          out += toMatch(l, s, e)
          n += 1
    out.result()

  /** 論理行の中の、点 (x, y) を含む文字の添字。 */
  def textIndexAt(l: Line, x: Int, y: Int): Option[Int] =
    var i = 0
    var r: Option[Int] = None
    while r.isEmpty && i < l.text.length do
      if l.ys(i) == y && x >= l.xs(i) && x < l.xs(i) + l.widths(i) then r = Some(i)
      i += 1
    r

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

  private var byRow: Map[Int, Vector[(Int, Int, Int)]] = Map.empty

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
    recompute(g)
    focus = prev match
      case Some(p) =>
        val i = matches.indexWhere(m => m.y0 == p.y0 && m.x0 == p.x0)
        if i >= 0 then i else initialFocus()
      case None => initialFocus()
    reindex()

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
          matches = Search.findAll(g, r)
        case Left(e) =>
          regex = None
          error = Some(e)
          matches = Vector.empty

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

  private def reindex(): Unit =
    val b = scala.collection.mutable.Map.empty[Int, Vector[(Int, Int, Int)]]
    for (m, i) <- matches.zipWithIndex do
      val kind = if i == focus then 2 else 1
      var y = m.y0
      while y <= m.y1 do
        val a = if y == m.y0 then m.x0 else 0
        val z = if y == m.y1 then m.x1 else Int.MaxValue
        b(y) = b.getOrElse(y, Vector.empty) :+ ((a, z, kind))
        y += 1
    byRow = b.toMap
    version += 1

  /** セル (x, y) のマッチの種類(0 なし / 1 / 2 フォーカス)。 */
  def kindAt(x: Int, y: Int): Int =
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
    val sign = if forward then "/" else "?"
    val info = error match
      case Some(e) => s"  [$e]"
      case None => if query.isEmpty then "" else if matches.isEmpty then "  [no match]" else s"  [${focus + 1}/${matches.length}]"
    sign + query + info
