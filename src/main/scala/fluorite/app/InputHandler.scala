package fluorite.app

import fluorite.core.*

import java.nio.charset.StandardCharsets.UTF_8

/** マウス座標 → セルの変換に使う寸法。scale はウィンドウ座標 → フレームバッファのピクセルの倍率(HiDPI)。 */
final case class Geometry(cellW: Int, cellH: Int, padX: Int, padY: Int, scale: Double = 1.0)

/**
 * キー・文字・マウス・スクロールの入力を、PTY へのバイト列・選択・クリップボード操作へ変える(M6)。
 * GLFW には依存しない(コールバックから値を渡されるだけ)ので、selftest でそのまま検証できる。
 *
 * 入力の流れ:
 *  - キー: 束縛を引く → あればアクションを実行 / 無ければ特殊キーのエンコード(文字キーは文字コールバックへ)
 *  - マウス: レポートモード中(Shift なし)は PTY へレポート、それ以外は選択
 *  - スクロール: レポートモード中はホイールのレポート、代替画面では矢印キー(1007)
 */
final class InputHandler(
    grid: Grid,
    write: Array[Byte] => Unit,
    clipboard: Clipboard,
    var bindings: KeyBindings,
    var geometry: Geometry,
    scrollMultiplier: Int = 3,
    now: () => Long = () => System.nanoTime() / 1000000L,
):
  val selection = new Selection
  private val clicks = new ClickCounter

  // ---- M7: 検索 / vi / ヒント
  val search = new SearchState
  val hints = new HintState
  val vi: ViMode = new ViMode(
    grid,
    selection,
    search,
    t =>
      clipboard.set(t)
      primary = t
    ,
    fwd => beginSearch(fwd),
  )

  /** ヒントで「開く」を選んだ時の動作(URL / パスを渡す)。実機では xdg-open を起動する。 */
  var opener: String => Unit = _ => ()

  /** フォントサイズの変更要求(+1 / -1 / 0 = 元のサイズへ)。実際の再オープンは Gui が行う(M9)。 */
  var onFontSize: Option[Int => Unit] = None

  /** ウィンドウがフォーカスを持っているか。 */
  var focused = true

  /** フォーカスの変化。モード 1004(フォーカス報告)が有効なら ESC [ I / ESC [ O を PTY へ送る(M9)。 */
  def focusEvent(gained: Boolean): Unit =
    focused = gained
    if grid.focusInOut then write((if gained then "\u001b[I" else "\u001b[O").getBytes(UTF_8))

  private var extraVersion = 0L

  /** IME(M20): preedit の表示と確定文字列。確定は通常の文字入力と同じ道(検索・ヒント・vi・PTY)へ流す。 */
  val ime = new Ime
  ime.onCommit = t => imeCommit(t)

  /** preedit を置くセル(表示の座標)。最下行のステータス / 入力欄が出ている間は、その行の末尾。 */
  private def preeditCell: (Int, Int) =
    val bl = overlay.bottomLine
    if bl.isDefined then
      var w = 0
      val it = bl.get.codePoints().iterator()
      while it.hasNext do w += math.max(CharWidth.of(it.nextInt()), 0)
      (math.min(w, grid.cols - 1), grid.rows - 1)
    else (grid.cursorX, grid.cursorY + grid.displayOffset)

  /** 端末の内容の上へ重ねて描くもの(検索のマッチ・ヒントのラベル・vi カーソル・最下行の入力欄)。 */
  val overlay: Overlay = new Overlay:
    def version: Long = search.version + vi.version + hints.version + extraVersion + ime.version
    override def active: Boolean = search.active || hints.active || vi.active || ime.hasPreedit
    def bottomLine: Option[String] =
      if search.active then Some(search.prompt)
      else if hints.active then Some(hints.prompt(grid.cols))
      else if vi.active then Some(vi.status)
      else None
    def matchKind(x: Int, y: Int): Int =
      if search.active then search.kindAt(x, y) else if hints.active then (if hints.matchAt(x, y) != 0 then Overlay.HintMatch else 0) else 0
    def label(x: Int, y: Int): Int = if hints.active then hints.labelAt(x, y) else 0
    def viCursor: Option[(Int, Int)] = if vi.active then Some((vi.x, vi.y)) else None
    override def preedit: Array[Int] = ime.preedit
    override def preeditFrom: Int = ime.highlightFrom
    override def preeditTo: Int = ime.highlightTo
    override def preeditCol: Int = preeditCell._1
    override def preeditRow: Int = preeditCell._2

  /** 出力のたびに呼ぶ: 検索・ヒント・vi カーソルを、スクロールした内容に合わせ直す。 */
  def onOutput(): Unit =
    vi.sync()
    if search.active then search.refresh(grid)
    hints.refresh(grid)

  /** PTY へ打鍵を送る。表示が上にスクロールしていたら末尾へ戻す(alacritty と同じ)。 */
  private def toPty(b: Array[Byte]): Unit =
    grid.scrollDisplayToBottom()
    write(b)

  private def modeBits: Int =
    KeyMode.of(grid) | (if vi.active then KeyMode.Vi else 0) | (if search.active then KeyMode.Search else 0)

  // ---- 検索
  def beginSearch(forward: Boolean): Unit =
    val off = grid.displayOffset
    if vi.active then search.begin(forward, vi.x, vi.y)
    else if forward then search.begin(true, 0, -off)
    else search.begin(false, grid.cols - 1, grid.rows - 1 - off)

  private def searchFocused(): Unit =
    search.focused.foreach { m =>
      grid.scrollToRow(m.y0)
      if vi.active then vi.moveTo(m.x0, m.y0, jump = true)
    }
    extraVersion += 1

  private def searchSetQuery(q: String): Unit =
    search.setQuery(grid, q)
    searchFocused()

  private def searchKey(name: String, mods: Int): Boolean =
    name match
      case "return" =>
        search.step(sameDirection = (mods & Mods.Shift) == 0): Unit
        searchFocused()
        true
      case "escape" =>
        search.close()
        extraVersion += 1
        true
      case "back" =>
        if search.query.nonEmpty then
          val cps = search.query.codePoints().toArray
          searchSetQuery(new String(cps, 0, cps.length - 1))
        true
      case "u" if (mods & Mods.Control) != 0 =>
        searchSetQuery("")
        true
      case _ => false

  // ---- ヒント
  private def doHint(h: Hint, a: HintAction): Unit =
    a match
      case HintAction.Copy =>
        clipboard.set(h.text)
        primary = h.text
      case HintAction.Open => opener(h.text)
    hints.close()

  /** Quit アクションが実行されたか。 */
  var quitRequested = false

  /** 実行するものが無い(フォントサイズ変更・新しいウィンドウなど)アクションの受け取り先。 */
  var onUnhandledAction: Action => Unit = _ => ()

  /** 直近に選択を確定したテキスト(内部の primary)。システムの PRIMARY が使えない時(primarySel.available が false)の中ボタン / Shift+Insert はこれを貼る。 */
  var primary = ""

  /** システムの PRIMARY selection(M21)。実機では Gui が Wayland / X11 の実装を入れる。選択の確定(マウスのボタン解放)で set する。 */
  var primarySel: PrimarySelection = PrimarySelection.none
  private var primaryPastePending = false

  /**
   * 中ボタン / Shift+Insert の貼り付け(M21)。順序: 他アプリの PRIMARY(非同期で取る)→ 内部 primary → CLIPBOARD。
   * 自分が PRIMARY の持ち主の間は、自分のテキスト(内部 primary)を使う(自分への receive は待たない)。
   */
  def pastePrimary(): Unit =
    if primarySel.available && !primarySel.owns && primarySel.hasExternal then
      if !primaryPastePending then
        if primarySel.request() then primaryPastePending = true else pastePrimaryFallback()
    else pastePrimaryFallback()

  private def pastePrimaryFallback(): Unit = paste(if primary.nonEmpty then primary else clipboard.get())

  /** 毎フレーム(Gui のループから)呼ぶ。PRIMARY の受信を進め、届いたら貼る。失敗・空なら内部 primary → CLIPBOARD。 */
  def pumpPrimary(): Unit =
    if primarySel.available then
      val st = primarySel.poll()
      if primaryPastePending && st != PrimarySelection.StatePending then
        primaryPastePending = false
        val text = if st == PrimarySelection.StateDone then primarySel.result() else ""
        primarySel.ack()
        if text.nonEmpty then paste(text) else pastePrimaryFallback()

  private var mods = 0
  private var suppressChar = false
  private var dragging = false
  private var dragY = Double.NaN
  private var lastDragScrollMs = 0L
  private val DragScrollIntervalMs = 15L
  private val DragScrollEdgePx = 5.0
  private val DragScrollStepPx = 20.0
  private var buttonHeld = -1
  private var curCol = 0
  private var curRow = 0
  private var lastMotion: (Int, Int) = (-1, -1)

  // ------------------------------------------------------------------ キー

  /** kitty keyboard protocol(M8)でのエンコード。通常モード(検索・ヒント・vi 以外)で、Grid のフラグが立っている時だけ。 */
  private def kitty(name: String, event: Int): Option[Array[Byte]] =
    if grid.kbdMode == 0 || search.active || hints.active || vi.active then None
    else KittyKeys.encode(name, mods, grid.kbdMode, event, grid.appCursor, grid.appKeypad)

  /** GLFW のキーイベント(action: 0 = 離す、1 = 押す、2 = 繰り返し)。処理したら true。 */
  def keyEvent(key: Int, action: Int, modsIn: Int): Boolean =
    mods = modsIn & Mods.Mask
    if action == 0 then
      suppressChar = false
      // kitty: イベントの種類を報告するモードでは離したことも送る(割り当てのあるキーは送らない)
      KeyBindings.keyName(key).flatMap { name =>
        bindings.lookup(name, mods, modeBits) match
          case Some(a) if a != Action.ReceiveChar => None
          case _ => kitty(name, KittyKeys.Release)
      } match
        case Some(bytes) =>
          write(bytes)
          true
        case None => false
    else
      KeyBindings.keyName(key) match
        case None => false
        case Some(name) =>
          bindings.lookup(name, mods, modeBits) match
            case Some(a) if a != Action.ReceiveChar =>
              suppressChar = true
              exec(a)
              true
            case found =>
              if search.active then
                val h = searchKey(name, mods)
                suppressChar = h && name != "back"
                h
              else if hints.active then
                if name == "escape" then
                  hints.close()
                  suppressChar = true
                  true
                else if (mods & Mods.Control) != 0 && name.length == 1 then
                  hints.byLabel(name(0)).foreach(doHint(_, HintAction.Open))
                  suppressChar = true
                  true
                else false
              else if vi.active then
                val h = vi.key(name, mods)
                suppressChar = h
                h
              else
                val enc = kitty(name, if action == 2 then KittyKeys.Repeat else KittyKeys.Press)
                  .orElse(KeyEncoder.encode(name, mods, grid.appCursor, grid.appKeypad))
                enc match
                  case Some(bytes) =>
                    selection.clear()
                    toPty(bytes)
                    suppressChar = true
                    true
                  case None => false

  /** GLFW の文字イベント(Unicode コードポイント)。Alt を押していたら ESC を前置する。 */
  def charEvent(cp: Int): Unit =
    if suppressChar then suppressChar = false
    else if search.active then
      searchSetQuery(search.query + new String(Character.toChars(cp)))
    else if hints.active then hints.byLabel(cp).foreach(doHint(_, HintAction.Copy))
    else if vi.active then vi.char(cp)
    else
      selection.clear()
      val text = new String(Character.toChars(cp))
      toPty(((if (mods & Mods.Alt) != 0 then "\u001b" else "") + text).getBytes(UTF_8))

  /** IME の確定文字列(M20)。GLFW の文字イベントと同じ行き先へ渡す(Alt の ESC 前置きは無し)。 */
  def imeCommit(text: String): Unit =
    if text.nonEmpty then
      if search.active then searchSetQuery(search.query + text)
      else if hints.active then text.codePoints().forEach(cp => hints.byLabel(cp).foreach(doHint(_, HintAction.Copy)))
      else if vi.active then text.codePoints().forEach(cp => vi.char(cp))
      else
        selection.clear()
        toPty(text.getBytes(UTF_8))

  /** アクションを実行する。 */
  def exec(a: Action): Unit =
    a match
      case Action.Copy => copy()
      case Action.Paste => paste(clipboard.get())
      case Action.PasteSelection => pastePrimary()
      case Action.Send(t) =>
        selection.clear()
        toPty(t.getBytes(UTF_8))
      case Action.ScrollPageUp => grid.scrollDisplay(grid.rows)
      case Action.ScrollPageDown => grid.scrollDisplay(-grid.rows)
      case Action.ScrollLineUp => grid.scrollDisplay(1)
      case Action.ScrollLineDown => grid.scrollDisplay(-1)
      case Action.ScrollToTop => grid.scrollDisplayToTop()
      case Action.ScrollToBottom => grid.scrollDisplayToBottom()
      case Action.ToggleViMode =>
        if vi.active then vi.exit()
        else
          if search.active then search.close()
          vi.enter()
      case Action.SearchForward => beginSearch(true)
      case Action.SearchBackward => beginSearch(false)
      case Action.StartHint => hints.begin(grid)
      case Action.IncreaseFontSize if onFontSize.isDefined => onFontSize.foreach(_(1))
      case Action.DecreaseFontSize if onFontSize.isDefined => onFontSize.foreach(_(-1))
      case Action.ResetFontSize if onFontSize.isDefined => onFontSize.foreach(_(0))
      case Action.Quit => quitRequested = true
      case Action.NoAction | Action.ReceiveChar => ()
      case other => onUnhandledAction(other)

  /** 選択テキストをクリップボードへ。選択が無ければ何もしない。 */
  def copy(): Unit = selection.text(grid).foreach(clipboard.set)

  /** 貼り付け。ブラケットペーストのモードに従う。 */
  def paste(text: String): Unit =
    if text.nonEmpty then
      selection.clear()
      toPty(Paste.format(text, grid.bracketedPaste))

  // ------------------------------------------------------------------ マウス

  private def cellOf(xWin: Double, yWin: Double): (Int, Int) =
    val g = geometry
    val px = xWin * g.scale - g.padX
    val py = yWin * g.scale - g.padY
    val c = math.floor(px / g.cellW).toInt
    val r = math.floor(py / g.cellH).toInt
    (math.min(math.max(c, 0), grid.cols - 1), math.min(math.max(r, 0), grid.rows - 1))

  /** GLFW のボタン(0 = 左 / 1 = 右 / 2 = 中)→ レポートのボタン番号(0 = 左 / 1 = 中 / 2 = 右)。 */
  private def reportButton(glfwButton: Int): Int =
    glfwButton match
      case 0 => 0
      case 1 => 2
      case 2 => 1
      case other => other

  private def reporting: Boolean = MouseReport.active(grid) && (mods & Mods.Shift) == 0

  private def send(ev: MouseEvent): Unit = MouseReport.encode(grid, ev).foreach(write)

  /** カーソルの移動(ウィンドウ座標)。 */
  def cursorPos(xWin: Double, yWin: Double): Unit =
    val (c, r) = cellOf(xWin, yWin)
    curCol = c
    curRow = r
    dragY = yWin // 押した時にも最新の位置が基準になるよう、ドラッグ中でなくても常に更新する
    if reporting then
      if (c, r) != lastMotion then
        lastMotion = (c, r)
        send(MouseEvent(MouseKind.Motion, buttonHeld, c, r, mods))
    else if dragging then selection.update(c, (r - grid.displayOffset) + grid.scrollEpoch)

  /**
   * ドラッグ中にポインタがグリッドの上下の端(5px 以内)か外にある間、表示を履歴の方へ / 下へ自動でスクロールして選択を伸ばす
   * (alacritty の SELECTION_SCROLLING と同じ式: 端からの距離 ÷ 20px の切り上げ行を 15ms ごとに)。イベントループから毎回呼ぶ(スレッドもタイマーも使わない)。
   */
  def pumpDragScroll(): Unit =
    if dragging && !reporting && !dragY.isNaN then
      val t = now()
      if t - lastDragScrollMs >= DragScrollIntervalMs then
        val g = geometry
        val py = dragY * g.scale - g.padY
        val gridH = grid.rows.toDouble * g.cellH
        val edge = DragScrollEdgePx * g.scale
        val step = DragScrollStepPx * g.scale
        val delta = if py < edge then edge - py else if py > gridH - edge then gridH - edge - py else 0.0
        if delta != 0.0 then
          lastDragScrollMs = t
          val lines = math.max(1, math.ceil(math.abs(delta) / step).toInt)
          grid.scrollDisplay(if delta > 0 then lines else -lines)
          val row = if delta > 0 then 0 else grid.rows - 1
          curRow = row
          selection.update(curCol, (row - grid.displayOffset) + grid.scrollEpoch)

  /** マウスボタン(GLFW のボタン番号, action 1 = 押す / 0 = 離す, mods)。 */
  def mouseButton(glfwButton: Int, action: Int, modsIn: Int): Unit =
    mods = modsIn & Mods.Mask
    val b = reportButton(glfwButton)
    if hints.active && !reporting then
      // ヒントモード: 候補をクリックで選ぶ(Ctrl + クリックは開く)。それ以外は何もしない
      if glfwButton == 0 && action == 1 then
        hints.at(curCol, curRow - grid.displayOffset) match
          case Some(h) => doHint(h, if (mods & Mods.Control) != 0 then HintAction.Open else HintAction.Copy)
          case None => ()
    else if reporting then
      if action == 1 then
        buttonHeld = b
        send(MouseEvent(MouseKind.Press, b, curCol, curRow, mods))
      else
        buttonHeld = -1
        send(MouseEvent(MouseKind.Release, b, curCol, curRow, mods))
    else if glfwButton == 0 && action == 1 && grid.hyperlinkAt(curCol, curRow - grid.displayOffset).isDefined then
      // OSC 8 のハイパーリンクのセルをクリックしたら開く(M9)
      grid.hyperlinkAt(curCol, curRow - grid.displayOffset).foreach { case (_, uri) => opener(uri) }
    else if glfwButton == 0 then
      if action == 1 then
        val n = clicks.register(0, curCol, curRow, now())
        val kind = n match
          case 1 => if (mods & Mods.Control) != 0 && (mods & Mods.Alt) != 0 then SelectionKind.Block else SelectionKind.Simple
          case 2 => SelectionKind.Word
          case _ => SelectionKind.Lines
        selection.start(kind, curCol, (curRow - grid.displayOffset) + grid.scrollEpoch)
        dragging = true
      else
        dragging = false
        selection.text(grid).foreach { t =>
          primary = t
          primarySel.set(t)
        }
    else if glfwButton == 2 && action == 1 then pastePrimary()

  /** ホイール(dy > 0 が上)。 */
  def scroll(dy: Double): Unit =
    val n = math.ceil(math.abs(dy)).toInt
    if n > 0 then
      val up = dy > 0
      if reporting then
        var i = 0
        while i < n do
          send(MouseEvent(MouseKind.Wheel, if up then 0 else 1, curCol, curRow, mods))
          i += 1
      // 通常画面(レポートなし): 表示を履歴の方へスクロールする(1007 の代替スクロールは M16 で廃止)
      else if !grid.isAltScreen then grid.scrollDisplay((if up then 1 else -1) * n * scrollMultiplier)

  /** ウィンドウのリサイズなど、座標の意味が変わった時: 選択と進行中のドラッグを捨てる。 */
  def reset(): Unit =
    hints.close()
    if vi.active then vi.moveTo(vi.x, vi.y)
    if search.active then search.refresh(grid)
    selection.clear()
    dragging = false
    buttonHeld = -1
    lastMotion = (-1, -1)
    clicks.reset()

  def currentCell: (Int, Int) = (curCol, curRow)

/**
 * 端末 1 つぶん(Grid + パーサ + クリップボードの橋渡し + 入力)をまとめたもの(M6)。
 * PTY の出力は feed で受け、Grid の応答(DSR / DA / DECRQM など)と入力はすべて write へ流れる。
 * リサイズは resize で Grid を再配置し、onResize(新しい桁数, 行数)で PTY へ TIOCSWINSZ を送らせる。
 */
final class Session(
    val grid: Grid,
    val write: Array[Byte] => Unit,
    val clipboard: Clipboard,
    osc52: Osc52Mode,
    bindings: KeyBindings,
    geometry: Geometry,
    scrollMultiplier: Int = 3,
    now: () => Long = () => System.nanoTime() / 1000000L,
    var onResize: (Int, Int) => Unit = (_, _) => (),
):
  val parser = new VtParser(grid)
  val bridge = new ClipboardBridge(grid, clipboard, osc52)
  val input = new InputHandler(grid, write, clipboard, bindings, geometry, scrollMultiplier, now)
  grid.onReply = write

  /** PTY の出力を Grid へ流し、OSC 52 を実クリップボードへ反映する。 */
  def feed(buf: Array[Byte], off: Int, n: Int): Unit =
    parser.advance(buf, off, n)
    bridge.process()
    input.onOutput()

  def feed(text: String): Unit =
    val b = text.getBytes(UTF_8)
    feed(b, 0, b.length)

  /** 桁数・行数が変わっていれば Grid を再配置して PTY へ通知する。変えたら true。 */
  def resize(cols: Int, rows: Int): Boolean =
    if cols == grid.cols && rows == grid.rows then false
    else
      grid.resize(cols, rows)
      input.reset()
      onResize(cols, rows)
      true
