package fluorite.core

/**
 * 画面幅の変更に伴う再配置(M6)。履歴を含む全行を「折り返しフラグで連結した論理行」に戻し、新しい幅で折り直す。
 * 論理行の末尾の空白(完全に既定のセル)は捨てるので、狭めて広げると元の見た目に戻る。
 * 行末に全角文字が収まらないときは、alacritty と同じく行末へ LeadingSpacer を置いて次の行へ送る。
 */
object Reflow:
  /** 再配置の結果。cursorWrapPending は「カーソルが行末の文字の直後にいる」状態。 */
  final class Result(val screen: Screen, val cursorX: Int, val cursorY: Int, val cursorWrapPending: Boolean)

  /** 7 チャンネル(+ 幅 0 の文字)のセルを溜める伸長バッファ。 */
  private final class Buf(var cap: Int):
    var cp = new Array[Int](cap)
    var fg = new Array[Int](cap)
    var bg = new Array[Int](cap)
    var fl = new Array[Int](cap)
    var ul = new Array[Int](cap)
    var link = new Array[Int](cap)
    // 幅 0 の文字(結合文字など)はめったに無いので、詰める文字が最初に現れた時に確保する。null の間は全セルが null
    var zw: Array[String] = null
    var len = 0

    def zwAt(i: Int): String = if zw == null then null else zw(i)

    def setZw(i: Int, z: String): Unit =
      if z != null && zw == null then zw = new Array[String](cap)
      if zw != null then zw(i) = z

    private def grow(need: Int): Unit =
      if need > cap then
        val n = math.max(need, cap * 2)
        cp = java.util.Arrays.copyOf(cp, n)
        fg = java.util.Arrays.copyOf(fg, n)
        bg = java.util.Arrays.copyOf(bg, n)
        fl = java.util.Arrays.copyOf(fl, n)
        ul = java.util.Arrays.copyOf(ul, n)
        link = java.util.Arrays.copyOf(link, n)
        if zw != null then zw = java.util.Arrays.copyOf(zw, n)
        cap = n

    def reserve(extra: Int): Unit = grow(len + extra)

    def push(c: Int, f: Int, b: Int, fls: Int, u: Int, l: Int, z: String = null): Unit =
      grow(len + 1)
      setZw(len, z)
      cp(len) = c
      fg(len) = f
      bg(len) = b
      fl(len) = fls
      ul(len) = u
      link(len) = l
      len += 1

    def isBlank(i: Int): Boolean = cp(i) == 0 && fg(i) == 0 && bg(i) == 0 && fl(i) == 0 && ul(i) == 0 && link(i) == 0 && zwAt(i) == null

  /** 論理行 1 本: セル列(Buf の [from, to))。 */
  private final case class Logical(from: Int, to: Int)

  def run(old: Screen, newCols: Int, newRows: Int, maxHistory: Int, curX: Int, curY: Int, curWrapPending: Boolean): Result =
    require(newCols > 0 && newRows > 0)
    // ---- 1. 論理行へ連結(LeadingSpacer は折り返しの穴埋めなので捨てる)
    val src = new Buf(math.max(old.cols * (old.rows + old.histLen), 16))
    val lines = scala.collection.mutable.ArrayBuffer.empty[Logical]
    var lineStart = 0
    var cursorLine = -1
    var cursorOff = 0
    var y = -old.histLen
    while y < old.rows do
      val b = old.base(y)
      if y == curY then
        var kept = 0
        var x = 0
        while x < curX && x < old.cols do
          if (old.fl(b + x) & CellFlags.LeadingSpacer) == 0 then kept += 1
          x += 1
        cursorLine = lines.size
        cursorOff = (src.len - lineStart) + kept + (if curWrapPending then 1 else 0)
      var x = 0
      while x < old.cols do
        val i = b + x
        if (old.fl(i) & CellFlags.LeadingSpacer) == 0 then src.push(old.cp(i), old.fg(i), old.bg(i), old.fl(i) & ~CellFlags.Extra, old.ulAt(i), old.linkAt(i), old.zwAt(i))
        x += 1
      if !old.wrappedPhys(old.lineIdx(y)) || y == old.rows - 1 then
        var end = src.len
        // カーソルの行は、カーソルの手前までは(空白でも)残す
        val keepMin = if cursorLine == lines.size then lineStart + cursorOff else lineStart
        while end > keepMin && end > lineStart && src.isBlank(end - 1) do end -= 1
        lines += Logical(lineStart, math.max(end, math.min(src.len, keepMin)))
        lineStart = src.len
      y += 1
    // カーソルより下の空の論理行は捨てる(画面の下の空白)
    while lines.size > cursorLine + 1 && lines.last.to == lines.last.from do lines.remove(lines.size - 1)

    // ---- 2. 新しい幅で折り直す
    // out は倍々に伸ばさず、最初から見込みの大きさで確保する。論理行 1 本は幅 newCols の行に最大 1 + 長さ / (newCols - 1) 行
    // (行末に全角が収まらない時の穴埋めで 1 行に newCols - 1 セルしか入らないことがある。幅 1 では全角を捨てるので 1 セル)。
    // 全論理行の合計を上限として、画面の行数の分を足す。上限なので伸長(Buf.grow)は起きない
    val estRows = lines.size.toLong + src.len / math.max(newCols - 1, 1) + newRows + 8
    val out = new Buf(math.max(math.min(estRows * newCols, Int.MaxValue.toLong / 2).toInt, 16))
    val wrappedOut = scala.collection.mutable.ArrayBuffer.empty[Boolean]
    var rowsOut = 0
    var newCurRow = 0
    var newCurCol = 0
    var newPending = false

    def startRow(): Unit =
      out.reserve(newCols)
      var k = 0
      while k < newCols do
        out.push(0, 0, 0, 0, 0, 0)
        k += 1
      wrappedOut += false
      rowsOut += 1

    var li = 0
    while li < lines.size do
      val ln = lines(li)
      startRow()
      var row = rowsOut - 1
      var col = 0
      var i = ln.from
      var cursorPlaced = false
      while i < ln.to do
        val f = src.fl(i)
        val w = if (f & CellFlags.Wide) != 0 && i + 1 < ln.to && (src.fl(i + 1) & CellFlags.WideSpacer) != 0 then 2 else 1
        val orphanSpacer = (f & CellFlags.WideSpacer) != 0 && (i == ln.from || (src.fl(i - 1) & CellFlags.Wide) == 0)
        if w > newCols || orphanSpacer then
          // 収まらない全角文字(1 桁の端末など)と孤立したスペーサは捨てる
          if li == cursorLine && i - ln.from == cursorOff then
            newCurRow = row
            newCurCol = col
            cursorPlaced = true
          i += w
        else
          if col + w > newCols then
            // 行末に収まらない: 全角なら穴埋めのセルを置き、折り返して次の行へ
            if w == 2 && col == newCols - 1 then out.fl((rowsOut - 1) * newCols + col) = CellFlags.LeadingSpacer
            wrappedOut(rowsOut - 1) = true
            startRow()
            row = rowsOut - 1
            col = 0
          if li == cursorLine && i - ln.from == cursorOff then
            newCurRow = row
            newCurCol = col
            cursorPlaced = true
          var k = 0
          while k < w do
            val o = row * newCols + col + k
            out.cp(o) = src.cp(i + k)
            out.fg(o) = src.fg(i + k)
            out.bg(o) = src.bg(i + k)
            out.fl(o) = src.fl(i + k)
            out.ul(o) = src.ul(i + k)
            out.link(o) = src.link(i + k)
            out.setZw(o, src.zwAt(i + k))
            k += 1
          col += w
          i += w
      if li == cursorLine && !cursorPlaced then
        // カーソルは論理行の末尾(最後のセルの直後)
        if col >= newCols then
          newCurRow = row
          newCurCol = newCols - 1
          newPending = true
        else
          newCurRow = row
          newCurCol = col
      li += 1
    out.len = rowsOut * newCols
    if cursorLine < 0 then
      // 画面外(来ないはずだが)
      newCurRow = math.max(rowsOut - 1, 0)

    // ---- 3. 画面の窓を決める: 下端に寄せ、カーソルが窓の外に出るなら窓をカーソルまで戻す
    val total = math.max(rowsOut, newCurRow + 1)
    var top = math.max(0, total - newRows)
    if newCurRow < top then top = newCurRow
    val hist = math.min(top, maxHistory)
    val first = top - hist
    val s = new Screen(newCols, newRows, maxHistory, old.styles)
    s.reserve(hist)
    s.histLen = hist
    var r = 0
    while r < hist + newRows do
      val srcRow = first + r
      val yy = r - hist
      if srcRow < rowsOut then
        val d = s.base(yy)
        val o = srcRow * newCols
        var k = 0
        while k < newCols do
          s.setCell(d + k, out.cp(o + k), out.fg(o + k), out.bg(o + k), out.fl(o + k))
          if out.ul(o + k) != 0 || out.link(o + k) != 0 || out.zwAt(o + k) != null then
            s.setExtra(d + k, out.ul(o + k), out.link(o + k), out.zwAt(o + k))
          k += 1
        s.setWrappedPhys(s.lineIdx(yy), wrappedOut(srcRow) && yy < newRows - 1)
        s.markFull(yy)
      r += 1
    new Result(s, newCurCol, newCurRow - top, newPending)
