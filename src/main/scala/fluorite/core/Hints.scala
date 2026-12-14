package fluorite.core

/** 見つかったヒント: テキストと、その場所(Grid の座標、終端含む)と、選ぶためのラベル。 */
final case class Hint(kind: String, text: String, m: Match, label: Char)

/** ヒントで選んだ後の動作。 */
enum HintAction:
  case Copy, Open

/**
 * ヒント(M7): 画面に見えている範囲から URL とパスを見つけ、ラベルを振る。ラベルは一番下の候補が '1'、上に向かって
 * '2'..'9'、'a'..'z'(合計 35 個まで)。
 */
object Hints:
  val Labels: String = "123456789abcdefghijklmnopqrstuvwxyz"

  val UrlPattern: String = "(?:https?|ftp|ssh|git|file|mailto|magnet|ipfs):(?://)?[^\\s<>\"'`\\x00-\\x1f{}|\\\\^]+"
  val PathPattern: String = "(?:^|[\\s\"'(\\[=<>])(?:~|\\.{1,2})?/[\\w.+@%~:=,-]+(?:/[\\w.+@%~:=,-]*)*"

  private lazy val urlRe = Regex.compile(UrlPattern).toOption.get
  private lazy val pathRe = Regex.compile(PathPattern).toOption.get

  /** URL の末尾から句読点や、対応する開きが無い閉じ括弧を取り除く。 */
  def trimUrl(s: String): String =
    var t = s
    var go = true
    while go && t.nonEmpty do
      val c = t.last
      if ".,;:!?'\"`".indexOf(c) >= 0 then t = t.dropRight(1)
      else if (c == ')' || c == ']' || c == '}' || c == '>') then
        val open = c match
          case ')' => '('
          case ']' => '['
          case '}' => '{'
          case _ => '<'
        if t.count(_ == open) < t.count(_ == c) then t = t.dropRight(1) else go = false
      else go = false
    t

  /** 表示中の行(Grid の y が [yTop, yBottom])にあるヒントの一覧。最下段の候補が先頭(ラベル '1')。 */
  def scan(g: Grid, yTop: Int, yBottom: Int): Vector[Hint] =
    val sc = new Scanner
    sc.scan(g, yTop, yBottom)
    sc.toVector

  /**
   * 候補の探索(M19)。論理行・正規表現の作業領域・候補の配列を持ち、scan のたびに使い回す(文字列・タプル・並べ替えの
   * 確保をしない)。文字列にするのは、残った候補を Hint にする時だけ。結果は、従来の scan(Hint の Vector)と同じ。
   */
  final class Scanner extends Search.LineVisitor:
    private val sc = new Search.LineScratch
    // 候補(挿入順)。kind は 0 = url / 1 = path。text はコードポイントを pool に溜めて tStart / tLen で指す
    private var kind = new Array[Int](64)
    private var cx0 = new Array[Int](64)
    private var cy0 = new Array[Int](64)
    private var cx1 = new Array[Int](64)
    private var cy1 = new Array[Int](64)
    private var tStart = new Array[Int](64)
    private var tLen = new Array[Int](64)
    private var pool = new Array[Int](1024)
    private var poolN = 0
    private var n = 0
    private var order = new Array[Int](64) // 並べ替えた後の候補の番号(下の候補から)
    private var yTop = 0
    private var yBottom = 0

    /** 並べ替えた後の候補の数(Labels.length まで)。 */
    var count = 0

    def scan(g: Grid, yTop: Int, yBottom: Int): Unit =
      this.yTop = yTop
      this.yBottom = yBottom
      n = 0
      poolN = 0
      Search.forEachLine(g, yTop, yBottom, sc, this)
      // 下の候補から(y の降順、同じ行は x の昇順)。安定な挿入ソート(同じ位置なら挿入順 = url が先)
      if order.length < n then order = new Array[Int](math.max(n, order.length * 2))
      var i = 0
      while i < n do
        var j = i
        while j > 0 && before(i, order(j - 1)) do
          order(j) = order(j - 1)
          j -= 1
        order(j) = i
        i += 1
      count = math.min(n, Labels.length)

    private def before(a: Int, b: Int): Boolean = cy0(a) > cy0(b) || (cy0(a) == cy0(b) && cx0(a) < cx0(b))

    def line(l: Search.LineScratch): Boolean =
      if l.n > 0 && l.ys(l.n - 1) >= yTop && l.ys(0) <= yBottom then
        val u0 = n
        collect(l, 0, urlRe)
        val u1 = n
        collect(l, 1, pathRe)
        // パスは URL に含まれる部分を除く
        var w = u1
        var k = u1
        while k < n do
          if !insideUrl(k, u0, u1) then
            if w != k then move(k, w)
            w += 1
          k += 1
        n = w
      true

    private def insideUrl(k: Int, u0: Int, u1: Int): Boolean =
      var u = u0
      var found = false
      while !found && u < u1 do
        found = contains(u, cx0(k), cy0(k)) || contains(u, cx1(k), cy1(k))
        u += 1
      found

    private def contains(u: Int, x: Int, y: Int): Boolean =
      (y > cy0(u) || (y == cy0(u) && x >= cx0(u))) && (y < cy1(u) || (y == cy1(u) && x <= cx1(u)))

    private def move(from: Int, to: Int): Unit =
      kind(to) = kind(from)
      cx0(to) = cx0(from)
      cy0(to) = cy0(from)
      cx1(to) = cx1(from)
      cy1(to) = cy1(from)
      tStart(to) = tStart(from)
      tLen(to) = tLen(from)

    private def collect(l: Search.LineScratch, k: Int, re: Regex): Unit =
      val text = l.text
      var from = 0
      var go = true
      while go && from <= l.n do
        if re.find(text, l.n, from) then
          val s = re.matchStart
          val e = re.matchEnd
          if e > s then
            from = e
            // パスのパターンは直前の区切り文字(空白や引用符)も含めて一致するので、先頭の 1 文字を除く
            var st = s
            var en = e
            if k == 1 && text(s) != '/' && text(s) != '~' && text(s) != '.' then st += 1
            if k == 0 then en = trimUrlEnd(text, st, en) else en = trimPathEnd(text, st, en)
            if en > st then
              val last = en - 1
              val x0 = l.xs(st)
              val y0 = l.ys(st)
              val x1 = l.xs(last) + l.ws(last) - 1
              val y1 = l.ys(last)
              if y1 >= yTop && y0 <= yBottom then add(k, x0, y0, x1, y1, text, st, en)
          else from = s + 1
        else go = false

    private def add(k: Int, x0: Int, y0: Int, x1: Int, y1: Int, text: Array[Int], st: Int, en: Int): Unit =
      if n == kind.length then
        val c = n * 2
        kind = java.util.Arrays.copyOf(kind, c)
        cx0 = java.util.Arrays.copyOf(cx0, c)
        cy0 = java.util.Arrays.copyOf(cy0, c)
        cx1 = java.util.Arrays.copyOf(cx1, c)
        cy1 = java.util.Arrays.copyOf(cy1, c)
        tStart = java.util.Arrays.copyOf(tStart, c)
        tLen = java.util.Arrays.copyOf(tLen, c)
      val len = en - st
      if poolN + len > pool.length then pool = java.util.Arrays.copyOf(pool, math.max(poolN + len, pool.length * 2))
      System.arraycopy(text, st, pool, poolN, len)
      kind(n) = k
      cx0(n) = x0
      cy0(n) = y0
      cx1(n) = x1
      cy1(n) = y1
      tStart(n) = poolN
      tLen(n) = len
      poolN += len
      n += 1

    /** URL の末尾の句読点と、対応する開きが無い閉じ括弧を落とした終端(trimUrl と同じ)。 */
    private def trimUrlEnd(t: Array[Int], st: Int, end0: Int): Int =
      var en = end0
      var go = true
      while go && en > st do
        val c = t(en - 1)
        if c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?' || c == '\'' || c == '"' || c == '`' then en -= 1
        else if c == ')' || c == ']' || c == '}' || c == '>' then
          val open = c match
            case ')' => '('
            case ']' => '['
            case '}' => '{'
            case _ => '<'
          var opens = 0
          var closes = 0
          var i = st
          while i < en do
            if t(i) == open then opens += 1
            else if t(i) == c then closes += 1
            i += 1
          if opens < closes then en -= 1 else go = false
        else go = false
      en

    private def trimPathEnd(t: Array[Int], st: Int, end0: Int): Int =
      var en = end0
      while en > st && (t(en - 1) == '.' || t(en - 1) == ',' || t(en - 1) == ';' || t(en - 1) == ':') do en -= 1
      en

    /** i 番目(並べ替え後)の候補が、既存の Hint と同じ(種類・文字列・位置・ラベル)か。 */
    def sameAs(i: Int, h: Hint): Boolean =
      val c = order(i)
      h.label == Labels(i) && h.kind == (if kind(c) == 0 then "url" else "path") &&
        h.m.x0 == cx0(c) && h.m.y0 == cy0(c) && h.m.x1 == cx1(c) && h.m.y1 == cy1(c) && textEq(c, h.text)

    private def textEq(c: Int, s: String): Boolean =
      if s.codePointCount(0, s.length) != tLen(c) then false
      else
        var ci = 0
        var si = 0
        var ok = true
        while ok && ci < tLen(c) do
          val cp = s.codePointAt(si)
          ok = cp == pool(tStart(c) + ci)
          si += Character.charCount(cp)
          ci += 1
        ok

    def hint(i: Int): Hint =
      val c = order(i)
      Hint(if kind(c) == 0 then "url" else "path", new String(pool, tStart(c), tLen(c)), Match(cx0(c), cy0(c), cx1(c), cy1(c)), Labels(i))

    def toVector: Vector[Hint] =
      val b = Vector.newBuilder[Hint]
      var i = 0
      while i < count do
        b += hint(i)
        i += 1
      b.result()

/** ヒントモードの状態。 */
final class HintState:
  var active = false
  private var hintsV: Vector[Hint] = Vector.empty
  private var ver = 0L
  private val scanner = new Hints.Scanner

  /** 出力のたびの求め直しは、すぐには行わず、次に候補・version を読む時に 1 回だけ行う(Search と同じ。M19)。 */
  private var stale: Grid = null

  // 見えている範囲の内容の控え(2 組を入れ替えて使い回す)。前回の探索と同じ内容・同じ座標なら、探索の結果も同じなので走らせない。
  // 探索が読むのは、見えている行を含む論理行(折り返しでつながった行の全体)のセル(文字・フラグ)と折り返しの印だけ。
  private var snapCp = new Array[Int](0)
  private var snapFl = new Array[Int](0)
  private var snapWrap = new Array[Boolean](0)
  private var prevCp = new Array[Int](0)
  private var prevFl = new Array[Int](0)
  private var prevWrap = new Array[Boolean](0)
  private var snapN = 0 // 控えた行数 * 桁数
  private var snapRows = 0
  private var prevN = -1
  private var prevRows = 0
  private var prevKey = new Array[Long](6)
  private var curKey = new Array[Long](6)
  private var prevScreen: AnyRef = null
  private var snapValid = false

  def hints: Vector[Hint] =
    sync()
    hintsV

  def version: Long =
    sync()
    ver

  // 描画はセルごとに labelAt / matchAt を引くので、候補を配列にも持ち、クロージャとボクシングなしで回す
  private var arr: Array[Hint] = Array.empty

  /** 内容が変わった(出力があった)ことを知らせる。ヒントモードが開いている時だけ意味がある。 */
  def refresh(g: Grid): Unit = if active then stale = g

  private def sync(): Unit =
    if stale != null then
      val g = stale
      stale = null
      if active then scanNow(g)

  def begin(g: Grid): Unit =
    stale = null
    val wasActive = active
    if !wasActive then snapValid = false
    scanNow(g)
    active = true

  private def scanNow(g: Grid): Unit =
    val off = g.displayOffset
    val yTop = -off
    val yBottom = g.rows - 1 - off
    val unchanged = sameContent(g, yTop, yBottom) && active && snapValid
    if unchanged then () // 見えている内容も座標も前回と同じ: 候補も同じ
    else
      scanner.scan(g, yTop, yBottom)
      // 開いている間に候補(種類・文字列・位置・ラベル)が前と同じなら、索引を作り直さず version も上げない(全行の描き直しを省く)
      var same = active && scanner.count == arr.length
      var i = 0
      while same && i < scanner.count do
        same = scanner.sameAs(i, arr(i))
        i += 1
      if !same then
        hintsV = scanner.toVector
        arr = hintsV.toArray
        ver += 1
      snapValid = true

  /** 探索が読む範囲を snap* へ写し、前回(prev*)と同じ内容・同じ座標かを返す。同じでなければ今回を前回として覚える。 */
  private def sameContent(g: Grid, yTop: Int, yBottom: Int): Boolean =
    // 探索は論理行の単位で読むので、見えている範囲を折り返しの連なりの両端まで広げる
    val lo = -g.historySize
    var y0 = math.max(yTop, lo)
    while y0 > lo && g.isWrapped(y0 - 1) do y0 -= 1
    var y1 = math.min(yBottom, g.rows - 1)
    while y1 < g.rows - 1 && g.isWrapped(y1) do y1 += 1
    val cols = g.cols
    val rowsN = math.max(y1 - y0 + 1, 0)
    val need = rowsN * cols
    if snapCp.length < need then
      snapCp = new Array[Int](need)
      snapFl = new Array[Int](need)
    if snapWrap.length < rowsN then snapWrap = new Array[Boolean](rowsN)
    var r = 0
    while r < rowsN do
      val y = y0 + r
      snapWrap(r) = g.isWrapped(y)
      val b = r * cols
      var x = 0
      while x < cols do
        snapCp(b + x) = g.cpAt(x, y)
        snapFl(b + x) = g.flagsAt(x, y)
        x += 1
      r += 1
    snapN = need
    snapRows = rowsN
    curKey(0) = yTop
    curKey(1) = yBottom
    curKey(2) = y0
    curKey(3) = cols
    curKey(4) = g.rows
    curKey(5) = lo
    val same = prevN == need && prevRows == rowsN && (prevScreen eq g.contentKey) &&
      java.util.Arrays.equals(curKey, prevKey) &&
      java.util.Arrays.equals(snapCp, 0, need, prevCp, 0, need) && java.util.Arrays.equals(snapFl, 0, need, prevFl, 0, need) &&
      java.util.Arrays.equals(snapWrap, 0, rowsN, prevWrap, 0, rowsN)
    if !same then
      // 今回を前回にする(配列の入れ替え)
      var ti = prevCp; prevCp = snapCp; snapCp = ti
      ti = prevFl; prevFl = snapFl; snapFl = ti
      val tw = prevWrap; prevWrap = snapWrap; snapWrap = tw
      val tk = prevKey; prevKey = curKey; curKey = tk
      prevN = need
      prevRows = rowsN
      prevScreen = g.contentKey
    same

  def close(): Unit =
    stale = null
    active = false
    snapValid = false
    prevN = -1
    prevScreen = null
    hintsV = Vector.empty
    arr = Array.empty
    ver += 1

  /** ラベル文字から候補。 */
  def byLabel(c: Int): Option[Hint] = hints.find(_.label == c)

  /** そのセルを含む候補(マウスクリック用)。 */
  def at(x: Int, y: Int): Option[Hint] = hints.find(_.m.contains(x, y))

  /** ラベルの文字をそのセルに重ねる(各候補の先頭セル)。 */
  def labelAt(x: Int, y: Int): Int =
    sync()
    var r = 0
    var i = 0
    while i < arr.length do
      val h = arr(i)
      if h.m.x0 == x && h.m.y0 == y then
        r = h.label.toInt
        i = arr.length
      else i += 1
    r

  def matchAt(x: Int, y: Int): Int =
    sync()
    var r = 0
    var i = 0
    while i < arr.length do
      if arr(i).m.contains(x, y) then
        r = 1
        i = arr.length
      else i += 1
    r

  /** 最下行の一覧: [1] https://... [2] /path ...(幅に収める)。 */
  def prompt(cols: Int): String =
    val s = hints.reverse.map(h => s"[${h.label}] ${h.text}").mkString(" ")
    val head = if hints.isEmpty then "hints: nothing found (Esc)" else "hints: "
    val line = head + s
    if line.length <= cols then line else line.take(math.max(cols - 1, 0)) + "…"
