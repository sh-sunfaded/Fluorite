package fluorite.core

import java.nio.charset.StandardCharsets.UTF_8

/**
 * IME への送信口(M20)。実機では Wayland の zwp_text_input_v3(app/ImeBridge)、テストでは呼び出しの記録。
 * 座標はサーフェスのローカル座標(論理ピクセル)、文字列の位置は UTF-8 のバイト位置。
 */
trait ImeBackend:
  def enable(): Unit
  def disable(): Unit
  def setSurroundingText(text: String, cursor: Int, anchor: Int): Unit
  /** 0 = IME 自身の変更、1 = それ以外(端末の出力など)。 */
  def setChangeCause(cause: Int): Unit
  def setContentType(hint: Int, purpose: Int): Unit
  def setCursorRectangle(x: Int, y: Int, w: Int, h: Int): Unit
  /** 溜めた状態を確定し、送った commit の通し番号を返す。 */
  def commit(): Int

object ImeBackend:
  /** 何もしない(IME を使わない環境)。 */
  val none: ImeBackend = new ImeBackend:
    def enable(): Unit = ()
    def disable(): Unit = ()
    def setSurroundingText(text: String, cursor: Int, anchor: Int): Unit = ()
    def setChangeCause(cause: Int): Unit = ()
    def setContentType(hint: Int, purpose: Int): Unit = ()
    def setCursorRectangle(x: Int, y: Int, w: Int, h: Int): Unit = ()
    def commit(): Int = 0

/**
 * IME の状態機械(M20)。zwp_text_input_v3 のイベント(enter / leave / preedit_string / commit_string / delete_surrounding_text / done)を受け、
 *  - preedit(未確定文字列)とそのカーソル位置を持つ。表示は Overlay 経由でレンダラが「カーソル位置への一時上書き」として描く(Grid は書き換えない)
 *  - 確定文字列(commit_string)は done のたびに onCommit へ渡す(通常の入力と同じ道で PTY へ行く)
 *  - 状態(周辺テキスト・カーソル矩形)を、変わった時だけ backend へ送る
 *
 * done の処理順はプロトコルの通り: 今の preedit を消す → 周辺テキストの削除(端末では行わない)→ 確定文字列を入れる → 新しい preedit を置く。
 * done までのイベントは溜めるだけで、表示にも確定にも反映しない。
 */
final class Ime(var backend: ImeBackend = ImeBackend.none):
  /** IME へ知らせる入力欄の種類(content_purpose。0 = normal、13 = terminal)。Meltype のような IME は terminal をコード入力欄として扱う。 */
  var purpose: Int = Ime.PurposeNormal

  /** 確定した文字列の行き先。 */
  var onCommit: String => Unit = _ => ()

  /** テキスト入力が有効(キーボードフォーカスがあり、enable を送った)か。 */
  private var on = false
  def enabled: Boolean = on

  /** 内容が変わるたびに増える(レンダラの再描画判断)。 */
  var version = 0L

  // ---- 表示中の preedit
  private var pre: Array[Int] = Ime.NoCps
  private var hlFrom = -1
  private var hlTo = -1

  // ---- done 待ちのイベント
  private var pPreedit: String = null
  private var pBegin = -1
  private var pEnd = -1
  private var pCommit: String = null
  private var pDeleteBefore = 0
  private var pDeleteAfter = 0

  // ---- 最後に報告した状態
  private var curSurr = ""
  private var curCursor = 0
  private var curRect = Ime.NoRect
  private var sentSurr: String = null
  private var sentCursor = -1
  private var sentRect: Array[Int] = null
  private var sentSerial = 0

  /** 直近に送った commit の通し番号(テスト・確認用)。 */
  def lastSerial: Int = sentSerial
  /** 直近の done の serial(テスト・確認用)。 */
  var lastDoneSerial = -1

  /** preedit のコードポイント(空 = なし)。呼び出し側は書き換えない。 */
  def preedit: Array[Int] = pre
  def hasPreedit: Boolean = pre.length > 0
  /** preedit のうち強調する範囲 [from, to)(コードポイントの添字)。範囲が無ければ (-1, -1)。 */
  def highlight: (Int, Int) = (hlFrom, hlTo)
  def highlightFrom: Int = hlFrom
  def highlightTo: Int = hlTo

  /** preedit の先頭からカーソルまでの表示幅(セル数)。カーソルが無ければ(隠す指定)全体の幅。 */
  def cursorCells: Int =
    val upto = if hlFrom >= 0 then math.min(hlFrom, pre.length) else pre.length
    var w = 0
    var i = 0
    while i < upto do
      w += Ime.cellWidth(pre(i))
      i += 1
    w

  // ------------------------------------------------------------------ プロトコルのイベント

  /** キーボードフォーカスがウィンドウに入った: 有効にして、今の状態を全部送る。 */
  def enter(): Unit =
    on = true
    backend.enable()
    backend.setContentType(0, purpose)
    sentSurr = null
    sentCursor = -1
    sentRect = null
    flushState(cause = 0, force = true)

  /** キーボードフォーカスが外れた: preedit は捨て(確定はしない)、無効にする。 */
  def leave(): Unit =
    resetPending()
    clearPreedit()
    if on then
      on = false
      backend.disable()
      sentSerial = backend.commit()

  def preeditString(text: String, cursorBegin: Int, cursorEnd: Int): Unit =
    pPreedit = if text == null then "" else text
    pBegin = cursorBegin
    pEnd = cursorEnd

  def commitString(text: String): Unit = pCommit = if text == null then "" else text

  def deleteSurroundingText(before: Int, after: Int): Unit =
    pDeleteBefore = before
    pDeleteAfter = after

  /** 状態の更新がひとまとまり届いた。溜めた分を、プロトコルの順に反映する。 */
  def done(serial: Int): Unit =
    lastDoneSerial = serial
    val oldPre = pre
    val oldFrom = hlFrom
    val oldTo = hlTo
    // 1. 今の preedit を消す  2. 周辺テキストの削除(端末のシェルの入力行は IME から消せないので無視する)
    clearPreedit(bump = false)
    // 3. 確定文字列(新しい preedit を置く前に渡す。プロトコルの順)
    val c = pCommit
    val np = pPreedit
    val nb = pBegin
    val ne = pEnd
    resetPending()
    if c != null && c.nonEmpty then onCommit(c)
    // 4. 新しい preedit(preedit_string が無かった done では、preedit は無し)
    if np != null && np.nonEmpty then
      pre = np.codePoints().toArray
      hlFrom = Ime.cpIndex(np, nb)
      hlTo = Ime.cpIndex(np, ne)
      if hlFrom >= 0 && hlTo < 0 then hlTo = hlFrom
      if hlFrom < 0 then hlTo = -1
      if hlTo < hlFrom then
        val t = hlFrom
        hlFrom = hlTo
        hlTo = t
    if !java.util.Arrays.equals(oldPre, pre) || oldFrom != hlFrom || oldTo != hlTo then version += 1

  // ------------------------------------------------------------------ 状態の報告

  /**
   * 端末側の状態を渡す(毎フレーム呼んでよい)。有効な間だけ、変わった項目を backend へ送り、1 回の commit にまとめる。
   * surrounding: カーソルのある行のテキスト、cursorBytes: そこでのカーソルの UTF-8 バイト位置。
   * rect: カーソル(preedit 中はそのカーソル)のサーフェスローカル座標の矩形 (x, y, w, h)。
   */
  def update(surrounding: String, cursorBytes: Int, rect: Array[Int]): Unit =
    curSurr = surrounding
    curCursor = cursorBytes
    curRect = rect
    if on then flushState(cause = 1, force = false)

  private def flushState(cause: Int, force: Boolean): Unit =
    val surrChanged = force || sentSurr == null || sentSurr != curSurr || sentCursor != curCursor
    val rectChanged = force || sentRect == null || !java.util.Arrays.equals(sentRect, curRect)
    if surrChanged || rectChanged then
      if surrChanged then
        backend.setSurroundingText(curSurr, curCursor, curCursor)
        backend.setChangeCause(cause)
        sentSurr = curSurr
        sentCursor = curCursor
      if rectChanged then
        backend.setCursorRectangle(curRect(0), curRect(1), curRect(2), curRect(3))
        sentRect = curRect.clone()
      sentSerial = backend.commit()

  private def resetPending(): Unit =
    pPreedit = null
    pBegin = -1
    pEnd = -1
    pCommit = null
    pDeleteBefore = 0
    pDeleteAfter = 0

  private def clearPreedit(bump: Boolean = true): Unit =
    if pre.length > 0 || hlFrom != -1 || hlTo != -1 then
      pre = Ime.NoCps
      hlFrom = -1
      hlTo = -1
      if bump then version += 1

object Ime:
  /** content_purpose の normal と terminal。 */
  final val PurposeNormal = 0
  final val PurposeTerminal = 13
  private val NoCps = new Array[Int](0)
  private val NoRect = Array(0, 0, 0, 0)

  /** 1 文字の表示幅(セル数)。幅 0 / 不明の文字も 1 セル分の場所を取る(端末の幅 0 文字は前のセルに重なるので、preedit では 0 のまま扱う)。 */
  def cellWidth(cp: Int): Int = math.max(CharWidth.of(cp), 0)

  /** UTF-8 のバイト位置 → コードポイントの添字。負(カーソルを隠す指定)は -1。範囲外は末尾へ丸める。 */
  def cpIndex(text: String, byteOffset: Int): Int =
    if byteOffset < 0 then -1
    else
      val bytes = text.getBytes(UTF_8)
      val n = math.min(byteOffset, bytes.length)
      // バイト列の先頭 n バイトぶんのコードポイント数(継続バイトを数えない)
      var count = 0
      var i = 0
      while i < n do
        if (bytes(i) & 0xc0) != 0x80 then count += 1
        i += 1
      count
