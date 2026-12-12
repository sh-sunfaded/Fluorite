package fluorite.core

/**
 * 画面の決定論的なテキストダンプ(M9。`--dump` と検収ハーネス用)。同じバイト列を同じ大きさの Grid へ流せば、
 * 常に同じ文字列になる(時刻や乱数を含まない)。内容: 大きさ・カーソル・モード・kitty のフラグ・画像の数・
 * 端末への応答・スクロールバック・画面・非既定の色/属性の連(ラン)。
 */
object Dump:
  private def flagNames(f: Int): String =
    import CellFlags as F
    val names = Vector(
      F.Bold -> "bold", F.Dim -> "dim", F.Italic -> "italic", F.Underline -> "underline", F.DoubleUnderline -> "dunderline",
      F.Inverse -> "inverse", F.Hidden -> "hidden", F.Strike -> "strike", F.Blink -> "blink", F.Wide -> "wide",
    )
    names.collect { case (b, n) if (f & b) != 0 => n }.mkString(",")

  private def colorName(c: Int): String =
    Color.kind(c) match
      case 0 => "-"
      case 1 => s"i${Color.value(c)}"
      case _ => f"#${Color.value(c)}%06x"

  private def esc(s: String): String =
    val sb = new java.lang.StringBuilder
    s.foreach { c =>
      if c < 0x20 || c == 0x7f then sb.append(f"\\x${c.toInt}%02x") else sb.append(c)
    }
    sb.toString

  /** replies は Grid が端末へ返したバイト列(DSR や DA など)。 */
  def render(g: Grid, replies: Seq[Array[Byte]] = Nil): String =
    val sb = new java.lang.StringBuilder
    def line(s: String): Unit = sb.append(s).append('\n')
    line("# fluorite dump v1")
    line(s"size: ${g.cols}x${g.rows}")
    line(s"cursor: x=${g.cursorX} y=${g.cursorY} shape=${g.cursorShape} visible=${g.showCursor} blinking=${g.cursorBlinking} wrapPending=${g.cursorWrapPending}")
    line(s"screen: ${if g.isAltScreen then "alt" else "main"} history=${g.historySize} region=${g.regTop}..${g.regBot}")
    line(s"title: ${g.title.map(esc).getOrElse("-")} cwd: ${g.cwd.map(esc).getOrElse("-")}")
    line(s"modes: appCursor=${g.appCursor} appKeypad=${g.appKeypad} autoWrap=${g.autoWrap} origin=${g.originMode} insert=${g.insertMode} lnm=${g.lineFeedNewLine} bracketedPaste=${g.bracketedPaste}")
    line(s"mouse: click=${g.mouseClick} drag=${g.mouseDrag} motion=${g.mouseMotion} sgr=${g.sgrMouse} utf8=${g.utf8Mouse} focus=${g.focusInOut} altScroll=${g.alternateScroll}")
    line(s"sync: depth=${g.syncDepth} kitty: flags=${g.kbdMode} stack=${g.keyboardStack.mkString("[", ",", "]")}")
    line(s"images: live=${g.imageCount} placed=${g.imagesPlaced} bell=${g.bellCount}")
    line(s"replies: ${replies.size}")
    replies.foreach(r => line("  " + esc(new String(r, java.nio.charset.StandardCharsets.UTF_8))))
    line(s"-- scrollback (${g.historySize}) --")
    var y = -g.historySize
    while y < 0 do
      line(f"h${-y}%05d | ${g.lineText(y)}")
      y += 1
    line(s"-- screen (${g.rows}) --")
    y = 0
    while y < g.rows do
      line(f"s$y%03d | ${g.lineText(y)}")
      y += 1
    line("-- styles --")
    y = -g.historySize
    while y < g.rows do
      var x = 0
      val runs = Vector.newBuilder[String]
      while x < g.cols do
        val c = g.cellAt(x, y)
        val plain = c.fg == 0 && c.bg == 0 && (c.flags & ~(CellFlags.WideSpacer | CellFlags.LeadingSpacer)) == 0
        if plain then x += 1
        else
          var e = x
          while e + 1 < g.cols && { val n = g.cellAt(e + 1, y); n.fg == c.fg && n.bg == c.bg && (n.flags & ~(CellFlags.WideSpacer | CellFlags.LeadingSpacer)) == (c.flags & ~(CellFlags.WideSpacer | CellFlags.LeadingSpacer)) } do e += 1
          val fl = flagNames(c.flags)
          runs += s"[$x-$e fg=${colorName(c.fg)} bg=${colorName(c.bg)}${if fl.isEmpty then "" else " " + fl}]"
          x = e + 1
      val r = runs.result()
      if r.nonEmpty then line(f"${if y < 0 then s"h${-y}%05d" else f"s$y%03d"} ${r.mkString(" ")}")
      y += 1
    sb.toString

  /** バイト列を cols x rows の Grid へ一括で流してダンプする。 */
  def of(input: Array[Byte], cols: Int, rows: Int, scrollback: Int = 1000): String =
    val g = new Grid(cols, rows, scrollback)
    val replies = scala.collection.mutable.ArrayBuffer.empty[Array[Byte]]
    g.onReply = b => replies += b
    new VtParser(g).advance(input)
    render(g, replies.toSeq)
