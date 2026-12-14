package fluorite.core

/** 端末内の一致。Grid の座標(履歴は y < 0)で、終端のセルも含む。 */
final case class Match(x0: Int, y0: Int, x1: Int, y1: Int):
  def startsBefore(x: Int, y: Int): Boolean = y0 < y || (y0 == y && x0 < x)
  def startsAtOrAfter(x: Int, y: Int): Boolean = y0 > y || (y0 == y && x0 >= x)
  def contains(x: Int, y: Int): Boolean =
    (y > y0 || (y == y0 && x >= x0)) && (y < y1 || (y == y1 && x <= x1))

object Search:
  /** 論理行(折り返しでつながった行)1 本ぶんの作業領域。text の i 番目の文字はセル (xs(i), ys(i)) にあり、ws は wide のスペーサを含めた幅(1 / 2)。使い回す(M19)。 */
  final class LineScratch:
    var text = new Array[Int](256)
    var xs = new Array[Int](256)
    var ys = new Array[Int](256)
    var ws = new Array[Int](256)
    var n = 0

    def add(cp: Int, x: Int, y: Int, w: Int): Unit =
      if n == text.length then
        val c = n * 2
        text = java.util.Arrays.copyOf(text, c)
        xs = java.util.Arrays.copyOf(xs, c)
        ys = java.util.Arrays.copyOf(ys, c)
        ws = java.util.Arrays.copyOf(ws, c)
      text(n) = cp
      xs(n) = x
      ys(n) = y
      ws(n) = w
      n += 1

    def clear(): Unit = n = 0

  /** forEachLine が論理行ごとに呼ぶ。false を返すと打ち切る。 */
  trait LineVisitor:
    def line(l: LineScratch): Boolean

  /**
   * 行 [yFrom, yTo] に掛かる論理行を、上から順に(yFrom を含む論理行はその先頭の行から)v へ渡す。最後の行の末尾の
   * 「未使用のセル」は含めない。セルは Cell を作らずに読み、sc は呼び出しをまたいで使い回せる(M19)。
   */
  def forEachLine(g: Grid, yFrom: Int, yTo: Int, sc: LineScratch, v: LineVisitor): Unit =
    sc.clear()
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
          sc.add(if cp == 0 then ' ' else cp, x, y, if (f & CellFlags.Wide) != 0 then 2 else 1)
        x += 1
      if !cont then
        if !v.line(sc) then go = false
        sc.clear()
        if y >= end then go = false
      y += 1
      if y >= g.rows then go = false

  /** 論理行(配列のコピー)。Hints が使う互換用。 */
  final class Line(val text: Array[Int], val xs: Array[Int], val ys: Array[Int], val widths: Array[Int])

  def logicalLines(g: Grid, yFrom: Int, yTo: Int): Vector[Line] =
    val out = Vector.newBuilder[Line]
    forEachLine(g, yFrom, yTo, new LineScratch, new LineVisitor:
      def line(l: LineScratch): Boolean =
        out += new Line(java.util.Arrays.copyOf(l.text, l.n), java.util.Arrays.copyOf(l.xs, l.n), java.util.Arrays.copyOf(l.ys, l.n), java.util.Arrays.copyOf(l.ws, l.n))
        true
    )
    out.result()

  /** 一致の一覧を 4 本の Int 配列で持つ(Match を作らない)。終端のセルも含む。 */
  final class MatchBuf:
    var x0 = new Array[Int](64)
    var y0 = new Array[Int](64)
    var x1 = new Array[Int](64)
    var y1 = new Array[Int](64)
    var n = 0

    def add(a: Int, b: Int, c: Int, d: Int): Unit =
      if n == x0.length then
        val cap = n * 2
        x0 = java.util.Arrays.copyOf(x0, cap)
        y0 = java.util.Arrays.copyOf(y0, cap)
        x1 = java.util.Arrays.copyOf(x1, cap)
        y1 = java.util.Arrays.copyOf(y1, cap)
      x0(n) = a
      y0(n) = b
      x1(n) = c
      y1(n) = d
      n += 1

    def clear(): Unit = n = 0

    def toVector: Vector[Match] =
      val b = Vector.newBuilder[Match]
      var i = 0
      while i < n do
        b += Match(x0(i), y0(i), x1(i), y1(i))
        i += 1
      b.result()

  /** 行 [yFrom, yTo] に掛かる論理行の一致を、上から下の順に out へ足す(今回足した数が limit まで)。作業領域は使い回す。 */
  final class Finder extends LineVisitor:
    private val sc = new LineScratch
    private var re: Regex = null
    private var out: MatchBuf = null
    private var limit = 0
    private var found = 0

    def run(g: Grid, re: Regex, yFrom: Int, yTo: Int, limit: Int, out: MatchBuf): Unit =
      this.re = re
      this.out = out
      this.limit = limit
      found = 0
      if limit > 0 then forEachLine(g, yFrom, yTo, sc, this)
      this.out = null

    def line(l: LineScratch): Boolean =
      if l.n > 0 then
        var from = 0
        var go = true
        while go && found < limit && from <= l.n do
          if re.find(l.text, l.n, from) then
            val s = re.matchStart
            val e = re.matchEnd
            if e > s then
              val last = e - 1
              out.add(l.xs(s), l.ys(s), l.xs(last) + l.ws(last) - 1, l.ys(last))
              found += 1
              from = e
            else from = s + 1
          else go = false
      found < limit

  /** バッファ全体(履歴含む)の一致を、上から下の順に。limit 件まで。 */
  def findAll(g: Grid, re: Regex, limit: Int = 10000): Vector[Match] = findIn(g, re, -g.historySize, g.rows - 1, limit)

  /** 行 [yFrom, yTo] に掛かる論理行の一致を、上から下の順に。limit 件まで。 */
  def findIn(g: Grid, re: Regex, yFrom: Int, yTo: Int, limit: Int): Vector[Match] =
    val out = new MatchBuf
    new Finder().run(g, re, yFrom, yTo, limit, out)
    out.toVector

/**
 * 検索の状態(M7)。クエリ(正規表現。大文字を含まなければ大文字小文字を区別しない)、一致の一覧、フォーカス中の一致。
 * 方向は「Enter が進む向き」。ラップする(端まで行ったら反対側の端へ)。
 */
final class SearchState:
  import Search.{Finder, MatchBuf}

  var active = false
  var forward = true
  var query = ""
  var regex: Option[Regex] = None
  var error: Option[String] = None

  /** 検索を始めた位置(Grid の座標)。最初のフォーカスはここから探す。 */
  var originX = 0
  var originY = 0

  // 一致の一覧(Grid の座標、上から下の順)は 4 本の Int 配列(cur)に持つ。Vector[Match] が要る呼び出し(テスト)には matches が作って返す。
  private val cur = new MatchBuf
  private var matchVec: Vector[Match] = Vector.empty
  private var matchVecOk = true
  private var focusIdx = -1
  private var ver = 0L
  private val finder = new Finder

  // 出力のたびの refresh は、すぐには求めず「古い」印だけを付ける。一致・フォーカス・version・索引を読む最初の呼び出し
  // (描画・キー操作)が、その時の Grid で 1 回だけ求め直す。PTY の読み込みが 1 フレームに何回あっても求め直しは 1 回になり、
  // 求めた結果は(その時の Grid から決まるので)毎回求め直した場合と同じ(M19)。
  private var stale: Grid = null

  /** 一致の一覧(読み取り用。出力のたびには作らない)。 */
  def matches: Vector[Match] =
    sync()
    if !matchVecOk then
      matchVec = cur.toVector
      matchVecOk = true
    matchVec

  /** フォーカス中の一致の番号(無ければ -1)。 */
  def focus: Int =
    sync()
    focusIdx

  /** 内容(一致・フォーカス)が変わるたびに増える。 */
  def version: Long =
    sync()
    ver

  // 描画がセルごとに引く索引: 一致を行ごとの区間に分けたもの(y の昇順)。区間 i は行 segY(i) の [segA(i), segZ(i)] で、
  // 種類は segK(i)(1 / 2 フォーカス)。求め直すたびに作り直すので、配列は 2 組(seg* と old*)を入れ替えて使い回し、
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

  // 求め直しを、新しく出た行だけで済ませるためのキャッシュ。
  // 履歴の行は押し出された後は変わらないので、「最新の履歴行(y = -1)を含む論理行より上」で終わる論理行の一致は
  // 絶対行(y + scrollEpoch)のまま覚えておき(毎回ずらして作り直さない)、次は境界から下だけを探す。
  // 画面の器(リサイズ・代替画面)・クエリ・上限で捨てる。
  private var fX0 = new Array[Int](64)
  private var fX1 = new Array[Int](64)
  private var fY0 = new Array[Long](64)
  private var fY1 = new Array[Long](64)
  private var fN = 0
  private var frozenEpoch = 0L
  private var frozenEndAbs = Long.MinValue // この絶対行から下はまだ探していない(論理行の先頭)
  private var frozenKey: AnyRef = null
  private var frozenRe: Regex = null
  private val Limit = 10000

  private def dropCache(): Unit =
    fN = 0
    frozenKey = null
    frozenRe = null
    frozenEndAbs = Long.MinValue

  private def clearMatches(): Unit =
    cur.clear()
    matchVecOk = false

  private def sync(): Unit =
    if stale != null then
      val g = stale
      stale = null
      doRefresh(g)

  def focused: Option[Match] =
    sync()
    if focusIdx >= 0 && focusIdx < cur.n then Some(Match(cur.x0(focusIdx), cur.y0(focusIdx), cur.x1(focusIdx), cur.y1(focusIdx))) else None

  def begin(fwd: Boolean, x: Int, y: Int): Unit =
    stale = null
    active = true
    forward = fwd
    query = ""
    regex = None
    error = None
    clearMatches()
    focusIdx = -1
    originX = x
    originY = y
    reindex()

  def close(): Unit =
    stale = null
    active = false
    dropCache()
    clearMatches()
    focusIdx = -1
    reindex()

  /** クエリを設定し、一致を求め直して最初のフォーカスを決める。 */
  def setQuery(g: Grid, q: String): Unit =
    stale = null
    query = q
    recompute(g)
    focusIdx = initialFocus()
    reindex()

  /** 内容が変わった(出力があった)ことを知らせる。求め直しは、次に一致・フォーカス・索引を読む時に 1 回だけ行う。 */
  def refresh(g: Grid): Unit = stale = g

  /** 一致を求め直す。フォーカスは同じ位置の一致に寄せる。 */
  private def doRefresh(g: Grid): Unit =
    val hadFocus = focusIdx >= 0 && focusIdx < cur.n
    val py = if hadFocus then cur.y0(focusIdx) else 0
    val px = if hadFocus then cur.x0(focusIdx) else 0
    regex match
      case Some(r) if query.nonEmpty => incremental(g, r)
      case _ => recompute(g)
    focusIdx =
      if hadFocus then
        var i = 0
        while i < cur.n && !(cur.y0(i) == py && cur.x0(i) == px) do i += 1
        if i < cur.n then i else initialFocus()
      else initialFocus()
    // 一致(位置と種類)が前と同じなら version を上げない(全行の描き直しを省く)
    reindex(onlyIfChanged = true)

  private def recompute(g: Grid): Unit =
    if query.isEmpty then
      regex = None
      error = None
      clearMatches()
    else
      Regex.compileSmart(query) match
        case Right(r) =>
          regex = Some(r)
          error = None
          dropCache()
          incremental(g, r)
        case Left(e) =>
          regex = None
          error = Some(e)
          clearMatches()

  /** Search.findAll(g, r) と同じ結果を cur に、前回から凍結できた一致を使い回して求める。 */
  private def incremental(g: Grid, r: Regex): Unit =
    val epoch = g.scrollEpoch
    val hist = g.historySize
    if (frozenKey ne g.contentKey) || (frozenRe ne r) || epoch < frozenEpoch then dropCache()
    // 次の境界: 最新の履歴行(y = -1)を含む論理行の先頭。そこより上で終わる論理行の一致は次から探さない
    var bound = 0
    if hist > 0 then
      bound = -1
      while bound > -hist && g.isWrapped(bound - 1) do bound -= 1
    clearMatches()
    if frozenKey == null then finder.run(g, r, -hist, g.rows - 1, Limit, cur)
    else
      val from = math.max((frozenEndAbs - epoch).toInt, -hist)
      // 一番上の論理行は、先頭が押し出されて切れていることがあるので探し直す(from より上にある時だけ)
      var topEnd = -hist
      while topEnd < g.rows - 1 && g.isWrapped(topEnd) do topEnd += 1
      val top = topEnd < from
      if top then finder.run(g, r, -hist, topEnd, Limit, cur)
      val cut = if top then topEnd else -hist - 1
      var i = 0
      while i < fN do
        val y0 = (fY0(i) - epoch).toInt
        if y0 > cut && y0 >= -hist then cur.add(fX0(i), y0, fX1(i), (fY1(i) - epoch).toInt)
        i += 1
      if cur.n >= Limit then
        cur.clear()
        finder.run(g, r, -hist, g.rows - 1, Limit, cur)
      else finder.run(g, r, from, g.rows - 1, Limit - cur.n, cur)
    if cur.n >= Limit then dropCache()
    else
      // 境界より上で終わる一致(先頭から連続した分)を、絶対行で凍結する
      var k = 0
      while k < cur.n && cur.y1(k) < bound do k += 1
      if k > fX0.length then
        val c = math.max(k, fX0.length * 2)
        fX0 = new Array[Int](c)
        fX1 = new Array[Int](c)
        fY0 = new Array[Long](c)
        fY1 = new Array[Long](c)
      var i = 0
      while i < k do
        fX0(i) = cur.x0(i)
        fX1(i) = cur.x1(i)
        fY0(i) = cur.y0(i).toLong + epoch
        fY1(i) = cur.y1(i).toLong + epoch
        i += 1
      fN = k
      frozenEpoch = epoch
      frozenEndAbs = bound.toLong + epoch
      frozenKey = g.contentKey
      frozenRe = r

  private def initialFocus(): Int =
    val n = cur.n
    if n == 0 then -1
    else if forward then
      var i = 0
      while i < n && !(cur.y0(i) > originY || (cur.y0(i) == originY && cur.x0(i) >= originX)) do i += 1
      if i < n then i else 0
    else
      var i = n - 1
      while i >= 0 && !{
          val atOrAfter = cur.y0(i) > originY || (cur.y0(i) == originY && cur.x0(i) >= originX)
          !atOrAfter || (cur.x0(i) == originX && cur.y0(i) == originY)
        }
      do i -= 1
      if i >= 0 then i else n - 1

  /** 次へ(sameDirection = true は検索の向き、false は逆向き)。ラップする。フォーカスした一致を返す。 */
  def step(sameDirection: Boolean): Option[Match] =
    sync()
    if cur.n == 0 then None
    else
      val fwd = forward == sameDirection
      focusIdx =
        if focusIdx < 0 then (if fwd then 0 else cur.n - 1)
        else if fwd then (focusIdx + 1) % cur.n
        else (focusIdx - 1 + cur.n) % cur.n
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
    while i < cur.n do
      need += cur.y1(i) - cur.y0(i) + 1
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
    while i < cur.n do
      val kind = if i == focusIdx then 2 else 1
      var y = cur.y0(i)
      while y <= cur.y1(i) do
        if n > 0 && y < segY(n - 1) then sorted = false
        segY(n) = y
        segA(n) = if y == cur.y0(i) then cur.x0(i) else 0
        segZ(n) = if y == cur.y1(i) then cur.x1(i) else Int.MaxValue
        segK(n) = kind
        n += 1
        y += 1
      i += 1
    segN = n
    if !sorted then sortSegments()
    val same = onlyIfChanged && n == prevN &&
      java.util.Arrays.equals(segY, 0, n, oldY, 0, n) && java.util.Arrays.equals(segA, 0, n, oldA, 0, n) &&
      java.util.Arrays.equals(segZ, 0, n, oldZ, 0, n) && java.util.Arrays.equals(segK, 0, n, oldK, 0, n)
    if !same then ver += 1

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
    sync()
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
    sync()
    val sign = if forward then "/" else "?"
    val info = error match
      case Some(e) => s"  [$e]"
      case None => if query.isEmpty then "" else if cur.n == 0 then "  [no match]" else s"  [${focusIdx + 1}/${cur.n}]"
    sign + query + info
