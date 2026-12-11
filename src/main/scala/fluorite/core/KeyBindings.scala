package fluorite.core

/** 修飾キー(GLFW の mods と同じビット)。 */
object Mods:
  final val Shift = 1
  final val Control = 2
  final val Alt = 4
  final val Super = 8
  /** CapsLock / NumLock のビットを落とすためのマスク。 */
  final val Mask = 0xf

  /** "Control|Shift" のような設定の文字列。未知の名前は None。 */
  def parse(s: String): Option[Int] =
    var m = 0
    var ok = true
    for part <- s.split('|').map(_.trim).filter(_.nonEmpty) do
      part.toLowerCase match
        case "shift" => m |= Shift
        case "control" | "ctrl" => m |= Control
        case "alt" | "option" => m |= Alt
        case "super" | "command" | "cmd" | "windows" => m |= Super
        case "none" => ()
        case _ => ok = false
    if ok then Some(m) else None

/** キーバインドが見るターミナルのモード。vi / 検索は M7 で使う(構造だけ先に用意)。 */
object KeyMode:
  final val AppCursor = 1
  final val AppKeypad = 2
  final val AltScreen = 4
  final val Vi = 8
  final val Search = 16

  /** "AppCursor|~Alt" → (必要なビット, 禁止のビット)。未知の名前は None。 */
  def parse(s: String): Option[(Int, Int)] =
    var on = 0
    var off = 0
    var ok = true
    for raw <- s.split('|').map(_.trim).filter(_.nonEmpty) do
      val neg = raw.startsWith("~")
      val bit = raw.stripPrefix("~").toLowerCase match
        case "appcursor" => AppCursor
        case "appkeypad" => AppKeypad
        case "alt" => AltScreen
        case "vi" => Vi
        case "search" => Search
        case _ =>
          ok = false
          0
      if neg then off |= bit else on |= bit
    if ok then Some((on, off)) else None

  /** Grid の現在のモード。 */
  def of(g: Grid): Int =
    (if g.appCursor then AppCursor else 0) | (if g.appKeypad then AppKeypad else 0) | (if g.isAltScreen then AltScreen else 0)

/** キーが引き起こす動作。 */
enum Action:
  case Copy, Paste, PasteSelection
  case IncreaseFontSize, DecreaseFontSize, ResetFontSize
  case ClearHistory
  case ScrollPageUp, ScrollPageDown, ScrollLineUp, ScrollLineDown, ScrollToTop, ScrollToBottom
  case ToggleFullscreen, Quit, SpawnNewInstance
  /** vi モードの切り替え / 検索を始める(前向き・後ろ向き)/ ヒントモードへ。 */
  case ToggleViMode, SearchForward, SearchBackward, StartHint
  /** 文字入力として通す(束縛を無かったことにして、そのキーの通常の入力を送る)。 */
  case ReceiveChar
  /** 何もしない(既定の束縛を打ち消す)。 */
  case NoAction
  /** 文字列を PTY へ送る(設定の `chars`)。 */
  case Send(text: String)
  /** コマンドを起動する(設定の `command`)。 */
  case Run(program: String, args: Vector[String])

/** 1 つの束縛。key は正規化済みの名前(`KeyBindings.normalizeKey`)、mods は完全一致、モードは on / off のビットで絞る。 */
final case class Binding(key: String, mods: Int, modeOn: Int, modeOff: Int, action: Action)

/**
 * キー入力 → アクション(M6)。後ろにある束縛ほど優先する(設定の束縛を既定の後ろに足すので、設定が既定を上書きできる)。
 * 修飾キーは完全一致(Ctrl+Shift+C と Ctrl+C は別物)。
 */
final class KeyBindings(val bindings: Vector[Binding]):
  def lookup(key: String, mods: Int, mode: Int): Option[Action] =
    val m = mods & Mods.Mask
    var i = bindings.length - 1
    var found: Option[Action] = None
    while found.isEmpty && i >= 0 do
      val b = bindings(i)
      if b.key == key && b.mods == m && (mode & b.modeOn) == b.modeOn && (mode & b.modeOff) == 0 then found = Some(b.action)
      i -= 1
    found

  def ++(more: Seq[Binding]): KeyBindings = new KeyBindings(bindings ++ more)

object KeyBindings:
  /** 設定ファイルや GLFW のキー名を、比較用の小文字の名前に揃える。 */
  def normalizeKey(name: String): String =
    val n = name.trim.toLowerCase
    n match
      case "enter" => "return"
      case "backspace" => "back"
      case "esc" => "escape"
      case "pgup" | "prior" => "pageup"
      case "pgdn" | "pgdown" | "next" => "pagedown"
      case "ins" => "insert"
      case "del" => "delete"
      case "+" => "plus"
      case "-" => "minus"
      case "=" => "equals"
      case "," => "comma"
      case "." => "period"
      case "/" => "slash"
      case "\\" => "backslash"
      case ";" => "semicolon"
      case "'" => "apostrophe"
      case "`" => "grave"
      case "[" => "lbracket"
      case "]" => "rbracket"
      case " " => "space"
      case _ if n.startsWith("key") && n.length == 4 && n(3).isDigit => n.substring(3)
      case _ => n

  /** GLFW のキーコード → 正規化したキー名。修飾キーなど対象外は None。 */
  def keyName(glfwKey: Int): Option[String] =
    glfwKey match
      case k if k >= 65 && k <= 90 => Some(('a' + (k - 65)).toChar.toString)
      case k if k >= 48 && k <= 57 => Some(('0' + (k - 48)).toChar.toString)
      case k if k >= 290 && k <= 314 => Some(s"f${k - 289}")
      case k if k >= 320 && k <= 329 => Some(s"numpad${k - 320}")
      case 32 => Some("space")
      case 39 => Some("apostrophe")
      case 44 => Some("comma")
      case 45 => Some("minus")
      case 46 => Some("period")
      case 47 => Some("slash")
      case 59 => Some("semicolon")
      case 61 => Some("equals")
      case 91 => Some("lbracket")
      case 92 => Some("backslash")
      case 93 => Some("rbracket")
      case 96 => Some("grave")
      case 256 => Some("escape")
      case 257 => Some("return")
      case 258 => Some("tab")
      case 259 => Some("back")
      case 260 => Some("insert")
      case 261 => Some("delete")
      case 262 => Some("right")
      case 263 => Some("left")
      case 264 => Some("down")
      case 265 => Some("up")
      case 266 => Some("pageup")
      case 267 => Some("pagedown")
      case 268 => Some("home")
      case 269 => Some("end")
      case 330 => Some("numpaddecimal")
      case 331 => Some("numpaddivide")
      case 332 => Some("numpadmultiply")
      case 333 => Some("numpadsubtract")
      case 334 => Some("numpadadd")
      case 335 => Some("numpadenter")
      case _ => None

  private def actionOf(name: String): Option[Action] =
    name.toLowerCase match
      case "copy" => Some(Action.Copy)
      case "paste" => Some(Action.Paste)
      case "pasteselection" => Some(Action.PasteSelection)
      case "increasefontsize" => Some(Action.IncreaseFontSize)
      case "decreasefontsize" => Some(Action.DecreaseFontSize)
      case "resetfontsize" => Some(Action.ResetFontSize)
      case "clearhistory" => Some(Action.ClearHistory)
      case "scrollpageup" => Some(Action.ScrollPageUp)
      case "scrollpagedown" => Some(Action.ScrollPageDown)
      case "scrolllineup" => Some(Action.ScrollLineUp)
      case "scrolllinedown" => Some(Action.ScrollLineDown)
      case "scrolltotop" => Some(Action.ScrollToTop)
      case "scrolltobottom" => Some(Action.ScrollToBottom)
      case "togglefullscreen" => Some(Action.ToggleFullscreen)
      case "quit" => Some(Action.Quit)
      case "spawnnewinstance" | "createnewwindow" => Some(Action.SpawnNewInstance)
      case "togglevimode" => Some(Action.ToggleViMode)
      case "searchforward" => Some(Action.SearchForward)
      case "searchbackward" => Some(Action.SearchBackward)
      case "hint" | "starthint" => Some(Action.StartHint)
      case "receivechar" => Some(Action.ReceiveChar)
      case "none" => Some(Action.NoAction)
      case _ => None

  private def b(key: String, mods: Int, action: Action, on: Int = 0, off: Int = 0): Binding = Binding(key, mods, on, off, action)

  /** alacritty の既定の束縛のうち、Fluorite が扱うもの(Linux / BSD)。 */
  val defaults: Vector[Binding] =
    import Mods.{Control as C, Shift as S}
    Vector(
      b("c", C | S, Action.Copy),
      b("v", C | S, Action.Paste),
      b("insert", C, Action.Copy),
      b("insert", S, Action.PasteSelection),
      b("0", C, Action.ResetFontSize),
      b("equals", C, Action.IncreaseFontSize),
      b("plus", C, Action.IncreaseFontSize),
      b("numpadadd", C, Action.IncreaseFontSize),
      b("minus", C, Action.DecreaseFontSize),
      b("numpadsubtract", C, Action.DecreaseFontSize),
      b("pageup", S, Action.ScrollPageUp, off = KeyMode.AltScreen),
      b("pagedown", S, Action.ScrollPageDown, off = KeyMode.AltScreen),
      b("home", S, Action.ScrollToTop, off = KeyMode.AltScreen),
      b("end", S, Action.ScrollToBottom, off = KeyMode.AltScreen),
      b("n", C | S, Action.SpawnNewInstance),
      b("home", C | S, Action.ScrollToTop),
      b("end", C | S, Action.ScrollToBottom),
      b("up", C | S, Action.ScrollLineUp),
      b("down", C | S, Action.ScrollLineDown),
      b("space", C | S, Action.ToggleViMode),
      b("f", C | S, Action.SearchForward),
      b("b", C | S, Action.SearchBackward),
      b("o", C | S, Action.StartHint),
      b("f11", 0, Action.ToggleFullscreen),
    )

  /** 既定の束縛だけ。 */
  def default: KeyBindings = new KeyBindings(defaults)

  /** 設定の `[[keyboard.bindings]]` を束縛へ変換する。解釈できないものは警告を付けて飛ばす。 */
  def fromConfig(cfg: Vector[fluorite.core.KeyBinding]): (Vector[Binding], Vector[String]) =
    val out = Vector.newBuilder[Binding]
    val warns = Vector.newBuilder[String]
    for kb <- cfg do
      val mods = Mods.parse(kb.mods)
      val mode = KeyMode.parse(kb.mode)
      val action: Option[Action] =
        kb.chars.map(Action.Send(_)).orElse(kb.command.map(Action.Run(_, kb.commandArgs))).orElse(kb.action.flatMap(actionOf))
      if mods.isEmpty then warns += s"keyboard binding '${kb.key}': unknown modifier in '${kb.mods}' (ignored)"
      else if mode.isEmpty then warns += s"keyboard binding '${kb.key}': unknown mode in '${kb.mode}' (ignored)"
      else if action.isEmpty then warns += s"keyboard binding '${kb.key}': unknown action '${kb.action.getOrElse("")}' (ignored)"
      else out += Binding(normalizeKey(kb.key), mods.get, mode.get._1, mode.get._2, action.get)
    (out.result(), warns.result())

  /** 既定の束縛 + 設定の束縛(設定が優先)。警告も返す。 */
  def withConfig(cfg: Vector[fluorite.core.KeyBinding]): (KeyBindings, Vector[String]) =
    val (bs, w) = fromConfig(cfg)
    (new KeyBindings(defaults ++ bs), w)

/**
 * 束縛にならなかったキーを PTY へのバイト列にする(M6)。GLFW の文字コールバックが来ないキー
 * (矢印・ファンクション・Ctrl+文字など)だけが対象で、通常の文字は文字コールバック側で送る。
 */
object KeyEncoder:
  /** xterm の修飾パラメータ(1 + shift 1 | alt 2 | ctrl 4 | super 8)。修飾なしなら 0。 */
  def modParam(mods: Int): Int =
    val m = mods & Mods.Mask
    if m == 0 then 0
    else
      1 + (if (m & Mods.Shift) != 0 then 1 else 0) + (if (m & Mods.Alt) != 0 then 2 else 0) +
        (if (m & Mods.Control) != 0 then 4 else 0) + (if (m & Mods.Super) != 0 then 8 else 0)

  private val Esc = "\u001b"

  private def csi(finalCh: String, mods: Int): String =
    val p = modParam(mods)
    if p == 0 then s"$Esc[$finalCh" else s"$Esc[1;$p$finalCh"

  private def tilde(n: Int, mods: Int): String =
    val p = modParam(mods)
    if p == 0 then s"$Esc[$n~" else s"$Esc[$n;$p~"

  private def ss3(finalCh: String, mods: Int): String =
    val p = modParam(mods)
    if p == 0 then s"${Esc}O$finalCh" else s"$Esc[1;$p$finalCh"

  /** Ctrl を押した文字キーの制御文字。対応が無ければ None。 */
  def controlChar(key: String): Option[Int] =
    key match
      case k if k.length == 1 && k(0) >= 'a' && k(0) <= 'z' => Some(k(0) - 'a' + 1)
      case "space" | "2" => Some(0)
      case "lbracket" | "3" => Some(27)
      case "backslash" | "4" => Some(28)
      case "rbracket" | "5" => Some(29)
      case "6" => Some(30)
      case "slash" | "7" => Some(31)
      case "8" => Some(127)
      case _ => None

  private val fKeys = Vector(15, 17, 18, 19, 20, 21, 23, 24, 25, 26, 28, 29, 31, 32, 33, 34)

  /** 送るバイト列。キーが特殊キーでなければ None(文字コールバックに任せる)。 */
  def encode(key: String, mods: Int, appCursor: Boolean, appKeypad: Boolean): Option[Array[Byte]] =
    val m = mods & Mods.Mask
    val ctrl = (m & Mods.Control) != 0
    val alt = (m & Mods.Alt) != 0
    val shift = (m & Mods.Shift) != 0
    val s: Option[String] = key match
      case "return" | "numpadenter" =>
        val base = if key == "numpadenter" && appKeypad then s"${Esc}OM" else "\r"
        Some(if alt then Esc + base else base)
      case "tab" => Some(if shift then s"$Esc[Z" else if alt then s"$Esc\t" else "\t")
      case "escape" => Some(if alt then s"$Esc$Esc" else Esc)
      case "back" => Some(if ctrl then "\b" else if alt then s"$Esc\u007f" else "\u007f")
      case "up" | "down" | "right" | "left" =>
        val ch = key match
          case "up" => "A"
          case "down" => "B"
          case "right" => "C"
          case _ => "D"
        Some(if m == 0 && appCursor then s"${Esc}O$ch" else csi(ch, m))
      case "home" => Some(if m == 0 && appCursor then s"${Esc}OH" else csi("H", m))
      case "end" => Some(if m == 0 && appCursor then s"${Esc}OF" else csi("F", m))
      case "insert" => Some(tilde(2, m))
      case "delete" => Some(tilde(3, m))
      case "pageup" => Some(tilde(5, m))
      case "pagedown" => Some(tilde(6, m))
      case k if k.length >= 2 && k(0) == 'f' && k.drop(1).forall(_.isDigit) =>
        val n = k.drop(1).toInt
        if n >= 1 && n <= 4 then Some(ss3(('P' + n - 1).toChar.toString, m))
        else if n >= 5 && n <= 4 + fKeys.length then Some(tilde(fKeys(n - 5), m))
        else None
      case k if ctrl && !(k.length == 1 && k(0).isDigit && shift) =>
        controlChar(k).map(c => (if alt then Esc else "") + c.toChar.toString)
      case _ => None
    s.map(_.getBytes(java.nio.charset.StandardCharsets.UTF_8))
