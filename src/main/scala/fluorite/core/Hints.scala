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
    val found = scala.collection.mutable.ArrayBuffer.empty[(String, String, Match)]
    for l <- Search.logicalLines(g, yTop, yBottom) if l.text.nonEmpty && l.ys.last >= yTop && l.ys.head <= yBottom do
      def add(kind: String, re: Regex, trim: String => String): Unit =
        for (s, e) <- re.findAll(l.text) do
          val raw0 = new String(l.text, s, e - s)
          // パスのパターンは直前の区切り文字(空白や引用符)も含めて一致するので、先頭の 1 文字を除く
          val lead = if kind == "path" && raw0.nonEmpty && raw0(0) != '/' && raw0(0) != '~' && raw0(0) != '.' then 1 else 0
          val t = trim(raw0.drop(lead))
          if t.nonEmpty then
            val s2 = s + lead
            val newEnd = s2 + t.codePointCount(0, t.length)
            val last = newEnd - 1
            val m = Match(l.xs(s2), l.ys(s2), l.xs(last) + l.widths(last) - 1, l.ys(last))
            if m.y1 >= yTop && m.y0 <= yBottom then found += ((kind, t, m))
      add("url", urlRe, trimUrl)
      val urls = found.filter(_._1 == "url").map(_._3)
      // パスは URL に含まれる部分を除く
      val before = found.length
      add("path", pathRe, s => s.reverse.dropWhile(c => ".,;:".indexOf(c) >= 0).reverse)
      var k = found.length - 1
      while k >= before do
        val m = found(k)._3
        if urls.exists(u => u.contains(m.x0, m.y0) || u.contains(m.x1, m.y1)) then found.remove(k)
        k -= 1
    val sorted = found.toVector.sortBy(h => (-h._3.y0, h._3.x0)) // 下の候補から
    sorted.take(Labels.length).zipWithIndex.map { case ((kind, t, m), i) => Hint(kind, t, m, Labels(i)) }

/** ヒントモードの状態。 */
final class HintState:
  var active = false
  var hints: Vector[Hint] = Vector.empty
  var version = 0L

  // 描画はセルごとに labelAt / matchAt を引くので、候補を配列にも持ち、クロージャとボクシングなしで回す
  private var arr: Array[Hint] = Array.empty

  def begin(g: Grid): Unit =
    val off = g.displayOffset
    val next = Hints.scan(g, -off, g.rows - 1 - off)
    // 出力のたびにも呼ばれるので、開いている間に候補(種類・文字列・位置・ラベル)が前と同じなら、
    // 索引を作り直さず version も上げない(全行の描き直しを省く)
    if !active || next != hints then
      hints = next
      arr = next.toArray
      version += 1
    active = true

  def close(): Unit =
    active = false
    hints = Vector.empty
    arr = Array.empty
    version += 1

  /** ラベル文字から候補。 */
  def byLabel(c: Int): Option[Hint] = hints.find(_.label == c)

  /** そのセルを含む候補(マウスクリック用)。 */
  def at(x: Int, y: Int): Option[Hint] = hints.find(_.m.contains(x, y))

  /** ラベルの文字をそのセルに重ねる(各候補の先頭セル)。 */
  def labelAt(x: Int, y: Int): Int =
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
