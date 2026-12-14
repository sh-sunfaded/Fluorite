package fluorite.core

/**
 * 画面幅の変更に伴う再配置(M6)。履歴を含む全行を「折り返しフラグで連結した論理行」に戻し、新しい幅で折り直す。
 * 論理行の末尾の空白(完全に既定のセル)は捨てるので、狭めて広げると元の見た目に戻る。
 * 行末に全角文字が収まらないときは、alacritty と同じく行末へ LeadingSpacer を置いて次の行へ送る。
 */
object Reflow:
  /** 再配置の結果。cursorWrapPending は「カーソルが行末の文字の直後にいる」状態。 */
  final class Result(val screen: Screen, val cursorX: Int, val cursorY: Int, val cursorWrapPending: Boolean)

  /**
   * 2 パスで折り直す(M19)。以前は「全セルを論理行バッファへ写す → 折り直した行バッファへ写す → 新しい Screen へ写す」の 3 回で、
   * 7 チャンネルのバッファを 2 本(履歴を含む全セル分 × 2)確保していた。今は古い Screen のセルを直接読み、
   *  - パス 1: 行数とカーソルの位置だけを数える(何も書かない)
   *  - パス 2: 新しい Screen の窓(履歴 + 画面)に入る行だけを、新しい Screen へ直接書く
   * 確保するのは、論理行 1 本ぶんの「古いセルの位置」の Int 配列(使い回す)と、論理行ごとの行数表だけ。
   */
  private final class Walker(old: Screen, newCols: Int, newRows: Int, curX: Int, curY: Int, curWrapPending: Boolean):
    /** 論理行 1 本の古いセルの位置(LeadingSpacer を除く)。 */
    private var idx = new Array[Int](math.max(old.cols * 2, 16))
    private var n = 0
    /** 論理行ごとの、その行までで出力した行数(パス 1 で作る)。 */
    var lineEnd = new Array[Int](math.max(old.rows, 16))
    var lineKeep = 0
    var rowsOut = 0
    var cursorLine = -1
    var newCurRow = 0
    var newCurCol = 0
    var newPending = false

    private def isBlank(i: Int): Boolean =
      val c = idx(i)
      old.cp(c) == 0 && old.fg(c) == 0 && old.bg(c) == 0 && (old.fl(c) & ~CellFlags.Extra) == 0 && old.ulAt(c) == 0 && old.linkAt(c) == 0 && old.zwAt(c) == null

    /** sink == null がパス 1。sink があればパス 2: 出力の行 [first, first + count) を sink の行 0 から書く。 */
    def layout(sink: Screen, first: Int, hist: Int): Unit =
      rowsOut = 0
      cursorLine = -1
      newCurRow = 0
      newCurCol = 0
      newPending = false
      var lastNonEmpty = -1
      var curCursorOff = 0
      var li = 0
      var y = -old.histLen

      // 出力の行 r を窓の行(履歴は負)へ。パス 1 と窓の外は Int.MinValue
      def win(r: Int): Int = if sink == null then Int.MinValue else { val k = r - first; if k >= 0 && k < hist + newRows then k - hist else Int.MinValue }

      def startRow(): Unit =
        val w = win(rowsOut)
        if w != Int.MinValue then sink.markFull(w)
        rowsOut += 1

      while y < old.rows && (sink == null || li < lineKeep) do
        // ---- 論理行を集める
        n = 0
        var cursorOff = 0
        var done = false
        while !done do
          val b = old.base(y)
          if y == curY then
            var kept = 0
            var x = 0
            while x < curX && x < old.cols do
              if (old.fl(b + x) & CellFlags.LeadingSpacer) == 0 then kept += 1
              x += 1
            cursorLine = li
            cursorOff = n + kept + (if curWrapPending then 1 else 0)
          if n + old.cols > idx.length then idx = java.util.Arrays.copyOf(idx, math.max(n + old.cols, idx.length * 2))
          var x = 0
          while x < old.cols do
            if (old.fl(b + x) & CellFlags.LeadingSpacer) == 0 then
              idx(n) = b + x
              n += 1
            x += 1
          done = !old.wrappedPhys(old.lineIdx(y)) || y == old.rows - 1
          y += 1
        // 末尾の空白を捨てる。カーソルの行は、カーソルの手前までは(空白でも)残す
        var end = n
        val keepMin = if cursorLine == li then cursorOff else 0
        while end > keepMin && end > 0 && isBlank(end - 1) do end -= 1
        val to = math.max(end, math.min(n, keepMin))
        if to > 0 then lastNonEmpty = li

        // ---- 新しい幅で折り直す
        startRow()
        var row = rowsOut - 1
        var col = 0
        var i = 0
        var cursorPlaced = false
        while i < to do
          val f = old.fl(idx(i))
          val w = if (f & CellFlags.Wide) != 0 && i + 1 < to && (old.fl(idx(i + 1)) & CellFlags.WideSpacer) != 0 then 2 else 1
          val orphanSpacer = (f & CellFlags.WideSpacer) != 0 && (i == 0 || (old.fl(idx(i - 1)) & CellFlags.Wide) == 0)
          if w > newCols || orphanSpacer then
            // 収まらない全角文字(1 桁の端末など)と孤立したスペーサは捨てる
            if li == cursorLine && i == cursorOff then
              newCurRow = row
              newCurCol = col
              cursorPlaced = true
            i += w
          else
            if col + w > newCols then
              // 行末に収まらない: 全角なら穴埋めのセルを置き、折り返して次の行へ
              val wy = win(row)
              if wy != Int.MinValue then
                if w == 2 && col == newCols - 1 then sink.setCell(sink.base(wy) + col, 0, 0, 0, CellFlags.LeadingSpacer)
                sink.setWrappedPhys(sink.lineIdx(wy), wy < newRows - 1)
              startRow()
              row = rowsOut - 1
              col = 0
            if li == cursorLine && i == cursorOff then
              newCurRow = row
              newCurCol = col
              cursorPlaced = true
            val wy = win(row)
            if wy != Int.MinValue then
              var k = 0
              while k < w do
                val c = idx(i + k)
                val d = sink.base(wy) + col + k
                sink.setCell(d, old.cp(c), old.fg(c), old.bg(c), old.fl(c) & ~CellFlags.Extra)
                if (old.fl(c) & CellFlags.Extra) != 0 then
                  val ul = old.ulAt(c)
                  val lk = old.linkAt(c)
                  val zw = old.zwAt(c)
                  if ul != 0 || lk != 0 || zw != null then sink.setExtra(d, ul, lk, zw)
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
        if sink == null then
          if li >= lineEnd.length then lineEnd = java.util.Arrays.copyOf(lineEnd, lineEnd.length * 2)
          lineEnd(li) = rowsOut
        li += 1

      if sink == null then
        // カーソルより下の空の論理行は捨てる(画面の下の空白)
        lineKeep = math.max(cursorLine + 1, lastNonEmpty + 1)
        rowsOut = if lineKeep == 0 then 0 else lineEnd(lineKeep - 1)

  def run(old: Screen, newCols: Int, newRows: Int, maxHistory: Int, curX: Int, curY: Int, curWrapPending: Boolean): Result =
    require(newCols > 0 && newRows > 0)
    val wk = new Walker(old, newCols, newRows, curX, curY, curWrapPending)
    wk.layout(null, 0, 0)
    var newCurRow = wk.newCurRow
    if wk.cursorLine < 0 then
      // 画面外(来ないはずだが)
      newCurRow = math.max(wk.rowsOut - 1, 0)

    // ---- 画面の窓を決める: 下端に寄せ、カーソルが窓の外に出るなら窓をカーソルまで戻す
    val total = math.max(wk.rowsOut, newCurRow + 1)
    var top = math.max(0, total - newRows)
    if newCurRow < top then top = newCurRow
    val hist = math.min(top, maxHistory)
    val first = top - hist
    val s = new Screen(newCols, newRows, maxHistory, old.styles)
    s.reserve(hist)
    s.histLen = hist
    wk.layout(s, first, hist)
    new Result(s, wk.newCurCol, newCurRow - top, wk.newPending)
