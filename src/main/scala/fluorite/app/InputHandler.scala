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

  /** Quit アクションが実行されたか。 */
  var quitRequested = false

  /** 実行するものが無い(フォントサイズ変更・新しいウィンドウなど)アクションの受け取り先。 */
  var onUnhandledAction: Action => Unit = _ => ()

  /** 直近に選択を確定したテキスト。GLFW には PRIMARY selection が無いので、中ボタン / Shift+Insert はこれを貼る。 */
  var primary = ""

  private var mods = 0
  private var suppressChar = false
  private var dragging = false
  private var buttonHeld = -1
  private var curCol = 0
  private var curRow = 0
  private var lastMotion: (Int, Int) = (-1, -1)

  // ------------------------------------------------------------------ キー

  /** GLFW のキーイベント。処理したら true。 */
  def keyEvent(key: Int, action: Int, modsIn: Int): Boolean =
    mods = modsIn & Mods.Mask
    if action == 0 then
      suppressChar = false
      false
    else
      KeyBindings.keyName(key) match
        case None => false
        case Some(name) =>
          val mode = KeyMode.of(grid)
          bindings.lookup(name, mods, mode) match
            case Some(Action.ReceiveChar) | None =>
              KeyEncoder.encode(name, mods, grid.appCursor, grid.appKeypad) match
                case Some(bytes) =>
                  selection.clear()
                  write(bytes)
                  suppressChar = true
                  true
                case None => false
            case Some(a) =>
              suppressChar = true
              exec(a)
              true

  /** GLFW の文字イベント(Unicode コードポイント)。Alt を押していたら ESC を前置する。 */
  def charEvent(cp: Int): Unit =
    if suppressChar then suppressChar = false
    else
      selection.clear()
      val text = new String(Character.toChars(cp))
      write(((if (mods & Mods.Alt) != 0 then "\u001b" else "") + text).getBytes(UTF_8))

  /** アクションを実行する。 */
  def exec(a: Action): Unit =
    a match
      case Action.Copy => copy()
      case Action.Paste => paste(clipboard.get())
      case Action.PasteSelection => paste(if primary.nonEmpty then primary else clipboard.get())
      case Action.Send(t) =>
        selection.clear()
        write(t.getBytes(UTF_8))
      case Action.Quit => quitRequested = true
      case Action.NoAction | Action.ReceiveChar => ()
      case other => onUnhandledAction(other)

  /** 選択テキストをクリップボードへ。選択が無ければ何もしない。 */
  def copy(): Unit = selection.text(grid).foreach(clipboard.set)

  /** 貼り付け。ブラケットペーストのモードに従う。 */
  def paste(text: String): Unit =
    if text.nonEmpty then
      selection.clear()
      write(Paste.format(text, grid.bracketedPaste))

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
    if reporting then
      if (c, r) != lastMotion then
        lastMotion = (c, r)
        send(MouseEvent(MouseKind.Motion, buttonHeld, c, r, mods))
    else if dragging then selection.update(c, r + grid.scrollEpoch)

  /** マウスボタン(GLFW のボタン番号, action 1 = 押す / 0 = 離す, mods)。 */
  def mouseButton(glfwButton: Int, action: Int, modsIn: Int): Unit =
    mods = modsIn & Mods.Mask
    val b = reportButton(glfwButton)
    if reporting then
      if action == 1 then
        buttonHeld = b
        send(MouseEvent(MouseKind.Press, b, curCol, curRow, mods))
      else
        buttonHeld = -1
        send(MouseEvent(MouseKind.Release, b, curCol, curRow, mods))
    else if glfwButton == 0 then
      if action == 1 then
        val n = clicks.register(0, curCol, curRow, now())
        val kind = n match
          case 1 => if (mods & Mods.Control) != 0 && (mods & Mods.Alt) != 0 then SelectionKind.Block else SelectionKind.Simple
          case 2 => SelectionKind.Word
          case _ => SelectionKind.Lines
        selection.start(kind, curCol, curRow + grid.scrollEpoch)
        dragging = true
      else
        dragging = false
        selection.text(grid).foreach(t => primary = t)
    else if glfwButton == 2 && action == 1 then paste(if primary.nonEmpty then primary else clipboard.get())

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
      else MouseReport.wheelAsArrows(grid, up, n * scrollMultiplier).foreach(write)

  /** ウィンドウのリサイズなど、座標の意味が変わった時: 選択と進行中のドラッグを捨てる。 */
  def reset(): Unit =
    selection.clear()
    dragging = false
    buttonHeld = -1
    lastMotion = (-1, -1)
    clicks.reset()

  def isDragging: Boolean = dragging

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
