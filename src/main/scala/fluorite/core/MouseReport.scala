package fluorite.core

/** マウスイベントの種類。 */
enum MouseKind:
  case Press, Release, Motion, Wheel

/**
 * マウスレポート用のイベント。button は 0 = 左 / 1 = 中 / 2 = 右(Motion はボタンを押していなければ -1)。
 * Wheel は button = 0 が上、1 が下、2 が左、3 が右。col / row は 0 始まり。mods は Mods のビット。
 */
final case class MouseEvent(kind: MouseKind, button: Int, col: Int, row: Int, mods: Int)

/**
 * マウスレポートのエンコード(M6)。Grid が覚えているモード(1000 / 1002 / 1003 と 1005 / 1006)に従って、
 * PTY へ送るバイト列を作る。座標は 1 始まり。
 *  - SGR(1006): `ESC [ < b ; x ; y M`(離した時は `m`、ボタン番号はそのまま)
 *  - UTF-8(1005): `ESC [ M` + 3 文字(32 を足した値を UTF-8 で。2015 まで)
 *  - 従来(X10): `ESC [ M` + 3 バイト(32 を足した値、離した時のボタンは 3、座標は 223 まで)
 */
object MouseReport:
  /** いずれかのレポートモードが有効か(有効なら Shift なしの操作は選択ではなくレポートになる)。 */
  def active(g: Grid): Boolean = g.mouseClick || g.mouseDrag || g.mouseMotion

  private def modBits(mods: Int): Int =
    (if (mods & Mods.Shift) != 0 then 4 else 0) | (if (mods & Mods.Alt) != 0 then 8 else 0) | (if (mods & Mods.Control) != 0 then 16 else 0)

  /** このイベントをモードに従って送るべきか。 */
  def wanted(g: Grid, ev: MouseEvent): Boolean =
    ev.kind match
      case MouseKind.Press | MouseKind.Release | MouseKind.Wheel => active(g)
      case MouseKind.Motion => g.mouseMotion || (g.mouseDrag && ev.button >= 0)

  /** 送るバイト列。モードが無効・座標が表現できないときは None。 */
  def encode(g: Grid, ev: MouseEvent): Option[Array[Byte]] =
    if !wanted(g, ev) then None
    else
      val base = ev.kind match
        case MouseKind.Wheel => 64 + ev.button
        case MouseKind.Motion => 32 + (if ev.button < 0 then 3 else ev.button)
        case _ => ev.button
      val bits = base | modBits(ev.mods)
      val x = ev.col + 1
      val y = ev.row + 1
      if x < 1 || y < 1 then None
      else if g.sgrMouse then
        val last = if ev.kind == MouseKind.Release then 'm' else 'M'
        Some(s"\u001b[<$bits;$x;$y$last".getBytes(java.nio.charset.StandardCharsets.US_ASCII))
      else
        val b = if ev.kind == MouseKind.Release then 3 | modBits(ev.mods) else bits
        if g.utf8Mouse then
          if x > 2015 || y > 2015 then None
          else Some(("\u001b[M" + (32 + b).toChar + utf8Coord(x) + utf8Coord(y)).getBytes(java.nio.charset.StandardCharsets.UTF_8))
        else if x > 223 || y > 223 then None
        else Some(Array[Byte](0x1b, '['.toByte, 'M'.toByte, (32 + b).toByte, (32 + x).toByte, (32 + y).toByte))

  private def utf8Coord(n: Int): String = new String(Character.toChars(32 + n))

  /** 代替スクリーンのホイールを矢印キーへ変える(1007)。レポートモードが無効で、代替画面にいる時だけ。 */
  def wheelAsArrows(g: Grid, up: Boolean, lines: Int): Option[Array[Byte]] =
    if g.isAltScreen && g.alternateScroll && !active(g) && lines > 0 then
      val ch = if up then 'A' else 'B'
      val seq = (if g.appCursor then "\u001bO" else "\u001b[") + ch
      Some((seq * lines).getBytes(java.nio.charset.StandardCharsets.US_ASCII))
    else None

/** 貼り付けテキストの整形(M6)。 */
object Paste:
  /**
   * PTY へ送るバイト列。ブラケットペースト(2004)中は ESC[200~ 〜 ESC[201~ で囲み、本文の ESC は取り除く
   * (本文で囲みを閉じられないように)。そうでなければ改行を CR にそろえる。
   */
  def format(text: String, bracketed: Boolean): Array[Byte] =
    val body =
      if bracketed then "\u001b[200~" + text.replace("\u001b", "") + "\u001b[201~"
      else text.replace("\r\n", "\r").replace('\n', '\r')
    body.getBytes(java.nio.charset.StandardCharsets.UTF_8)
