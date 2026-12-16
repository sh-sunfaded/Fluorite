package fluorite.core

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Paths}
import scala.collection.mutable

/** フォント 1 種類の指定(family と、あれば style)。 */
final case class FontDesc(family: String, style: Option[String] = None)

/** [font]。size は pt(alacritty と同じ)。 */
final case class FontConfig(
    normal: FontDesc = FontDesc("monospace"),
    bold: FontDesc = FontDesc("monospace", Some("Bold")),
    italic: FontDesc = FontDesc("monospace", Some("Italic")),
    boldItalic: FontDesc = FontDesc("monospace", Some("Bold Italic")),
    size: Double = 11.25,
)

/** カーソル/選択範囲の色指定: RGB、またはセルの前景/背景色を使う。 */
sealed trait CellColor
case object CellForeground extends CellColor
case object CellBackground extends CellColor
final case class Rgb(rgb: Int) extends CellColor

/** [colors]。色は 0xRRGGBB。normal/bright は black, red, green, yellow, blue, magenta, cyan, white の順。 */
final case class ColorsConfig(
    background: Int = 0x181818,
    foreground: Int = 0xd8d8d8,
    normal: Vector[Int] = Vector(0x181818, 0xac4242, 0x90a959, 0xf4bf75, 0x6a9fb5, 0xaa759f, 0x75b5aa, 0xd8d8d8),
    bright: Vector[Int] = Vector(0x6b6b6b, 0xc55555, 0xaac474, 0xfeca88, 0x82b8c8, 0xc28cb8, 0x93d3c3, 0xf8f8f8),
    cursorText: CellColor = CellBackground,
    cursorColor: CellColor = CellForeground,
    selectionText: CellColor = CellBackground,
    selectionBackground: CellColor = CellForeground,
    indexed: Map[Int, Int] = Map.empty,
    drawBoldTextWithBrightColors: Boolean = false,
)

/** [window]。dimensions が 0 のときは Fluorite の既定(800x600 ピクセル)を使う。 */
final case class WindowConfig(
    columns: Int = 0,
    lines: Int = 0,
    paddingX: Int = 0,
    paddingY: Int = 0,
    title: String = "Fluorite",
    dynamicTitle: Boolean = true,
    /** 背景の透過率(alacritty の window.opacity。0.0 以上 1.0 以下。M22)。 */
    opacity: Float = 1.0f,
)

/** [scrolling]。history は 0..100000 に丸める。 */
final case class ScrollingConfig(history: Int = 10000, multiplier: Int = 3)

enum CursorShape(val gridCode: Int):
  case Block extends CursorShape(0)
  case Underline extends CursorShape(1)
  case Beam extends CursorShape(2)

enum CursorBlinking:
  case Never, Off, On, Always
  /** 初期状態で点滅するか。 */
  def blinks: Boolean = this == On || this == Always

/** [cursor]。thickness はセルに対する割合(0.0〜1.0)。 */
final case class CursorConfig(
    shape: CursorShape = CursorShape.Block,
    blinking: CursorBlinking = CursorBlinking.Off,
    thickness: Double = 0.15,
    blinkIntervalMs: Int = 750,
    /** 非フォーカス時にブロックカーソルを中空で描く(alacritty の cursor.unfocused_hollow、既定 true。M21)。 */
    unfocusedHollow: Boolean = true,
)

/** [[keyboard.bindings]] の 1 件。M5 では保持するだけ(適用は M6)。 */
final case class KeyBinding(
    key: String,
    mods: String = "",
    mode: String = "",
    action: Option[String] = None,
    chars: Option[String] = None,
    command: Option[String] = None,
    commandArgs: Vector[String] = Vector.empty,
)

/** shell = "zsh" または { program = "zsh", args = ["-l"] }。 */
final case class ShellConfig(program: String, args: Vector[String] = Vector.empty)

/** OSC 52(クリップボード)の許可。CopyPaste = 設定も問い合わせも許可、OnlyCopy = 設定だけ、OnlyPaste = 問い合わせだけ。 */
enum Osc52Mode(val allowsCopy: Boolean, val allowsPaste: Boolean):
  case Disabled extends Osc52Mode(false, false)
  case OnlyCopy extends Osc52Mode(true, false)
  case OnlyPaste extends Osc52Mode(false, true)
  case CopyPaste extends Osc52Mode(true, true)

/**
 * `[terminal]`。osc52 の既定は CopyPaste(M6 の仕様どおり、問い合わせにも応答する)。
 * alacritty の既定は OnlyCopy なので、問い合わせを許したくなければ `osc52 = "OnlyCopy"` にする。
 */
final case class TerminalConfig(osc52: Osc52Mode = Osc52Mode.CopyPaste)

/**
 * `[ime]`(Fluorite 独自、M20)。purpose は IME へ知らせる入力欄の種類(zwp_text_input_v3 の content_purpose)。
 *  - "normal"(既定): ふつうの入力欄。IME が ON なら最初から日本語で入力できる(GUI アプリと同じ)
 *  - "terminal": 端末。Meltype のようにコード入力欄として扱う IME は、プロンプトの行を英数のまま通す(日本語にするには IME 側の操作が要る)
 */
final case class ImeConfig(purpose: ImePurpose = ImePurpose.Normal)

enum ImePurpose(val value: Int):
  case Normal extends ImePurpose(0)
  case Terminal extends ImePurpose(13)

/** alacritty.toml 互換の設定。既定値は alacritty 0.17.0 のもの(`terminal.osc52` だけ上記の理由で異なる)。 */
final case class Config(
    font: FontConfig = FontConfig(),
    colors: ColorsConfig = ColorsConfig(),
    window: WindowConfig = WindowConfig(),
    scrolling: ScrollingConfig = ScrollingConfig(),
    cursor: CursorConfig = CursorConfig(),
    keyboardBindings: Vector[KeyBinding] = Vector.empty,
    shell: Option[ShellConfig] = None,
    env: Map[String, String] = Map.empty,
    workingDirectory: Option[String] = None,
    terminal: TerminalConfig = TerminalConfig(),
    ime: ImeConfig = ImeConfig(),
)

object Config:
  /** スクロールバックの上限(alacritty と同じ)。 */
  final val MaxScrollingHistory = 100000

  /** 読み込み結果。warnings は「未知キー」「型の違い」「読めなかった import」など、無視して続行した事柄。 */
  final case class Loaded(config: Config, warnings: Vector[String])

  /** ファイルの中身を返す関数(テストで差し替える)。読めなければ None。 */
  type Reader = String => Option[String]

  val fileReader: Reader = path =>
    try Some(new String(Files.readAllBytes(Paths.get(path)), UTF_8))
    catch case _: java.io.IOException | _: java.nio.file.InvalidPathException => None

  /** import の再帰上限(alacritty と同じ)。 */
  private val ImportLimit = 5

  /** 設定ファイルを読む。TOML の文法エラーは「path: line N: ...」で返す。 */
  def load(path: String, read: Reader = fileReader): Either[String, Loaded] =
    read(path) match
      case None => Left(s"$path: cannot read the file")
      case Some(text) => parse(text, Some(dirOf(path)), path, read)

  /** 文字列から読む。baseDir は import の相対パスの基準。 */
  def parse(text: String, baseDir: Option[String] = None, origin: String = "<config>", read: Reader = fileReader): Either[String, Loaded] =
    val warnings = mutable.ArrayBuffer.empty[String]
    Toml.parse(text) match
      case Left(e) => Left(s"$origin: $e")
      case Right(root) =>
        val merged = resolveImports(root, baseDir, origin, read, warnings, 0)
        Right(Loaded(fromTable(merged, warnings), warnings.toVector))

  /** 既定の設定ファイルの探索順(最初に存在するもの)。 */
  def defaultPaths(env: Map[String, String]): Vector[String] =
    val home = env.get("HOME").filter(_.nonEmpty)
    val xdg = env.get("XDG_CONFIG_HOME").filter(_.nonEmpty).orElse(home.map(_ + "/.config"))
    Vector(
      xdg.map(_ + "/fluorite/fluorite.toml"),
      xdg.map(_ + "/alacritty/alacritty.toml"),
      home.map(_ + "/.alacritty.toml"),
      Some("/etc/alacritty/alacritty.toml"),
    ).flatten

  private def dirOf(path: String): String =
    val i = path.lastIndexOf('/')
    if i < 0 then "." else if i == 0 then "/" else path.substring(0, i)

  private def expandHome(p: String): String =
    if p == "~" || p.startsWith("~/") then sys.env.get("HOME").getOrElse("") + p.drop(1) else p

  // ---- import

  private def resolveImports(
      root: TomlTable,
      baseDir: Option[String],
      origin: String,
      read: Reader,
      warnings: mutable.ArrayBuffer[String],
      depth: Int,
  ): TomlTable =
    // import は旧形式(トップレベル)と新形式([general] の中)の両方を受け付ける
    val paths = mutable.ArrayBuffer.empty[String]
    def collect(v: Option[TomlValue], where: String): Unit =
      v match
        case None => ()
        case Some(a: TomlArray) =>
          a.items.foreach {
            case TomlString(s) => paths += s
            case _ => warnings += s"$origin: $where: expected an array of strings"
          }
        case Some(_) => warnings += s"$origin: $where: expected an array of strings"
    collect(root.get("import"), "import")
    root.map.remove("import"): Unit
    root.get("general") match
      case Some(g: TomlTable) =>
        collect(g.get("import"), "general.import")
        g.map.remove("import"): Unit
      case _ => ()

    if paths.isEmpty then root
    else
      var base = new TomlTable
      for p <- paths do
        if depth >= ImportLimit then warnings += s"$origin: import '$p' skipped (nesting deeper than $ImportLimit)"
        else
          val expanded = expandHome(p)
          val full = if expanded.startsWith("/") then expanded else baseDir.map(_ + "/" + expanded).getOrElse(expanded)
          read(full) match
            case None => warnings += s"$origin: import '$p' skipped (cannot read $full)"
            case Some(text) =>
              Toml.parse(text) match
                case Left(e) => warnings += s"$full: $e (import skipped)"
                case Right(t) => base = merge(base, resolveImports(t, Some(dirOf(full)), full, read, warnings, depth + 1))
      merge(base, root)

  /** over が base を上書きする。テーブルは再帰的に混ぜ、それ以外(配列を含む)は置き換える。 */
  def merge(base: TomlTable, over: TomlTable): TomlTable =
    val out = new TomlTable
    for (k, v) <- base.map do out.map(k) = v
    for (k, v) <- over.map do
      (out.map.get(k), v) match
        case (Some(b: TomlTable), o: TomlTable) => out.map(k) = merge(b, o)
        case _ => out.map(k) = v
    out

  // ---- スキーマへの変換

  /** セクション(テーブル)を読むための小さなヘルパ。読んだキーを覚え、finish で未知キーを警告する。 */
  private final class Sec(val t: TomlTable, val path: String, w: mutable.ArrayBuffer[String]):
    private val used = mutable.Set.empty[String]

    private def kind(v: TomlValue): String =
      v match
        case _: TomlString => "string"
        case _: TomlInteger => "integer"
        case _: TomlFloat => "float"
        case _: TomlBool => "boolean"
        case _: TomlDate => "date"
        case _: TomlArray => "array"
        case _: TomlTable => "table"

    private def mismatch(k: String, want: String, got: TomlValue): None.type =
      w += s"$path$k: expected $want, got ${kind(got)} (ignored)"
      None

    def raw(k: String): Option[TomlValue] =
      used += k
      t.get(k)

    def str(k: String): Option[String] =
      raw(k) match
        case Some(TomlString(s)) => Some(s)
        case Some(o) => mismatch(k, "a string", o)
        case None => None

    def dbl(k: String): Option[Double] =
      raw(k) match
        case Some(TomlFloat(d)) => Some(d)
        case Some(TomlInteger(n)) => Some(n.toDouble)
        case Some(o) => mismatch(k, "a number", o)
        case None => None

    def int(k: String): Option[Long] =
      raw(k) match
        case Some(TomlInteger(n)) => Some(n)
        case Some(o) => mismatch(k, "an integer", o)
        case None => None

    def bool(k: String): Option[Boolean] =
      raw(k) match
        case Some(TomlBool(b)) => Some(b)
        case Some(o) => mismatch(k, "a boolean", o)
        case None => None

    def sec(k: String): Option[Sec] =
      raw(k) match
        case Some(x: TomlTable) => Some(new Sec(x, s"$path$k.", w))
        case Some(o) => mismatch(k, "a table", o)
        case None => None

    /** 知っているが Fluorite ではまだ使わないキー(警告しない)。 */
    def ignore(ks: String*): Unit = used ++= ks

    def finish(): Unit =
      for k <- t.keys if !used(k) do w += s"unknown key '$path$k' (ignored)"

  private def parseColor(s: String): Option[Int] =
    val body = if s.startsWith("#") then s.drop(1) else if s.startsWith("0x") || s.startsWith("0X") then s.drop(2) else ""
    if body.length == 6 && body.forall(c => Character.digit(c, 16) >= 0) then Some(Integer.parseInt(body, 16)) else None

  private def fromTable(root: TomlTable, w: mutable.ArrayBuffer[String]): Config =
    val top = new Sec(root, "", w)
    var cfg = Config()

    // [font]
    top.sec("font").foreach { f =>
      var font = cfg.font
      def desc(name: String, default: FontDesc): FontDesc =
        f.sec(name) match
          case None => default
          case Some(s) =>
            val d = FontDesc(s.str("family").getOrElse(default.family), s.str("style").orElse(default.style))
            s.finish()
            d
      val normal = f.sec("normal") match
        case None => font.normal
        case Some(s) =>
          // style を省略した normal は style 無し(alacritty と同じ)
          val d = FontDesc(s.str("family").getOrElse(font.normal.family), s.str("style"))
          s.finish()
          d
      font = font.copy(normal = normal)
      // bold/italic/bold_italic の family は省略すれば normal の family
      font = font.copy(
        bold = desc("bold", FontDesc(normal.family, Some("Bold"))),
        italic = desc("italic", FontDesc(normal.family, Some("Italic"))),
        boldItalic = desc("bold_italic", FontDesc(normal.family, Some("Bold Italic"))),
      )
      f.dbl("size").foreach(sz => if sz > 0 then font = font.copy(size = sz) else w += "font.size: must be positive (ignored)")
      f.ignore("offset", "glyph_offset", "builtin_box_drawing", "use_thin_strokes")
      f.finish()
      cfg = cfg.copy(font = font)
    }

    // [colors]
    top.sec("colors").foreach { c =>
      var colors = cfg.colors
      def color(s: Sec, k: String): Option[Int] =
        s.str(k).flatMap { v =>
          val r = parseColor(v)
          if r.isEmpty then w += s"${s.path}$k: invalid color '$v' (expected \"#rrggbb\" or \"0xrrggbb\") (ignored)"
          r
        }
      def cellColor(s: Sec, k: String): Option[CellColor] =
        s.str(k).flatMap {
          case "CellForeground" => Some(CellForeground)
          case "CellBackground" => Some(CellBackground)
          case v =>
            val r = parseColor(v)
            if r.isEmpty then w += s"${s.path}$k: invalid color '$v' (ignored)"
            r.map(Rgb(_))
        }
      c.sec("primary").foreach { p =>
        color(p, "background").foreach(v => colors = colors.copy(background = v))
        color(p, "foreground").foreach(v => colors = colors.copy(foreground = v))
        p.ignore("dim_foreground", "bright_foreground")
        p.finish()
      }
      c.sec("cursor").foreach { s =>
        cellColor(s, "text").foreach(v => colors = colors.copy(cursorText = v))
        cellColor(s, "cursor").foreach(v => colors = colors.copy(cursorColor = v))
        s.finish()
      }
      c.sec("selection").foreach { s =>
        cellColor(s, "text").foreach(v => colors = colors.copy(selectionText = v))
        cellColor(s, "background").foreach(v => colors = colors.copy(selectionBackground = v))
        s.finish()
      }
      val names = Vector("black", "red", "green", "yellow", "blue", "magenta", "cyan", "white")
      c.sec("normal").foreach { s =>
        colors = colors.copy(normal = names.zipWithIndex.map((n, i) => color(s, n).getOrElse(colors.normal(i))))
        s.finish()
      }
      c.sec("bright").foreach { s =>
        colors = colors.copy(bright = names.zipWithIndex.map((n, i) => color(s, n).getOrElse(colors.bright(i))))
        s.finish()
      }
      c.raw("indexed_colors") match
        case Some(a: TomlArray) =>
          for item <- a.items do
            item match
              case t: TomlTable =>
                val s = new Sec(t, "colors.indexed_colors.", w)
                val idx = s.int("index")
                val col = color(s, "color")
                s.finish()
                (idx, col) match
                  case (Some(i), Some(v)) if i >= 16 && i <= 255 => colors = colors.copy(indexed = colors.indexed + (i.toInt -> v))
                  case _ => w += "colors.indexed_colors: each entry needs index (16-255) and color (ignored)"
              case _ => w += "colors.indexed_colors: expected an array of tables (ignored)"
        case Some(_) => w += "colors.indexed_colors: expected an array of tables (ignored)"
        case None => ()
      c.bool("draw_bold_text_with_bright_colors").foreach(b => colors = colors.copy(drawBoldTextWithBrightColors = b))
      c.ignore("dim", "transparent_background_colors", "footer_bar", "line_indicator", "hints", "search")
      c.finish()
      cfg = cfg.copy(colors = colors)
    }

    // [window]
    top.sec("window").foreach { s =>
      var win = cfg.window
      s.sec("dimensions").foreach { d =>
        d.int("columns").foreach(n => win = win.copy(columns = math.max(n, 0L).toInt))
        d.int("lines").foreach(n => win = win.copy(lines = math.max(n, 0L).toInt))
        d.finish()
      }
      s.sec("padding").foreach { p =>
        p.int("x").foreach(n => win = win.copy(paddingX = math.max(n, 0L).toInt))
        p.int("y").foreach(n => win = win.copy(paddingY = math.max(n, 0L).toInt))
        p.finish()
      }
      s.str("title").foreach(v => win = win.copy(title = v))
      s.bool("dynamic_title").foreach(v => win = win.copy(dynamicTitle = v))
      // 背景の透過率(alacritty と同じく 0.0〜1.0。範囲の外は警告して丸める)
      s.dbl("opacity").foreach { v =>
        val o = math.max(0.0, math.min(v, 1.0)).toFloat
        if v < 0.0 || v > 1.0 then w += s"window.opacity: $v is out of range, clamped to $o"
        win = win.copy(opacity = o)
      }
      // decorations などは使っていないので値を持たない(alacritty の設定ファイルのために、警告なしで読み飛ばす)
      s.ignore("decorations", "blur", "startup_mode", "dynamic_padding", "class", "position", "option_as_alt", "level", "identity",
        "resize_increments", "decorations_theme_variant")
      s.finish()
      cfg = cfg.copy(window = win)
    }

    // [scrolling]
    top.sec("scrolling").foreach { s =>
      var sc = cfg.scrolling
      s.int("history").foreach { n =>
        sc = sc.copy(history = math.max(0L, math.min(n, MaxScrollingHistory.toLong)).toInt)
        if n < 0 || n > MaxScrollingHistory then w += s"scrolling.history: $n is out of range, clamped to ${sc.history}"
      }
      s.int("multiplier").foreach(n => sc = sc.copy(multiplier = math.max(0L, math.min(n, 1000L)).toInt))
      s.finish()
      cfg = cfg.copy(scrolling = sc)
    }

    // [cursor]: style は { shape, blinking } のテーブル、または旧形式の文字列
    top.sec("cursor").foreach { s =>
      var cur = cfg.cursor
      def shape(v: String): Unit =
        v.toLowerCase match
          case "block" => cur = cur.copy(shape = CursorShape.Block)
          case "underline" => cur = cur.copy(shape = CursorShape.Underline)
          case "beam" => cur = cur.copy(shape = CursorShape.Beam)
          case _ => w += s"cursor.style.shape: unknown shape '$v' (expected Block, Underline or Beam) (ignored)"
      def blinking(v: String): Unit =
        v.toLowerCase match
          case "never" => cur = cur.copy(blinking = CursorBlinking.Never)
          case "off" => cur = cur.copy(blinking = CursorBlinking.Off)
          case "on" => cur = cur.copy(blinking = CursorBlinking.On)
          case "always" => cur = cur.copy(blinking = CursorBlinking.Always)
          case _ => w += s"cursor.style.blinking: unknown value '$v' (ignored)"
      s.raw("style") match
        case Some(x: TomlTable) =>
          val st = new Sec(x, "cursor.style.", w)
          st.str("shape").foreach(shape)
          st.str("blinking").foreach(blinking)
          st.finish()
        case Some(TomlString(v)) => shape(v)
        case Some(_) => w += "cursor.style: expected a table or a string (ignored)"
        case None => ()
      s.dbl("thickness").foreach(v => cur = cur.copy(thickness = math.max(0.0, math.min(1.0, v))))
      s.int("blink_interval").foreach(v => cur = cur.copy(blinkIntervalMs = math.max(10L, math.min(v, 100000L)).toInt))
      s.bool("unfocused_hollow").foreach(v => cur = cur.copy(unfocusedHollow = v))
      s.ignore("blink_timeout", "vi_mode_style")
      s.finish()
      cfg = cfg.copy(cursor = cur)
    }

    // [keyboard]: bindings は保持するだけ
    top.sec("keyboard").foreach { k =>
      k.raw("bindings") match
        case Some(a: TomlArray) =>
          val out = Vector.newBuilder[KeyBinding]
          for item <- a.items do
            item match
              case t: TomlTable =>
                val b = new Sec(t, "keyboard.bindings.", w)
                val key = b.str("key")
                val kb = KeyBinding(
                  key = key.getOrElse(""),
                  mods = b.str("mods").getOrElse(""),
                  mode = b.str("mode").getOrElse(""),
                  action = b.str("action"),
                  chars = b.str("chars"),
                  command = b.raw("command") match
                    case Some(TomlString(c)) => Some(c)
                    case Some(c: TomlTable) => c.get("program").collect { case TomlString(p) => p }
                    case _ => None
                  ,
                  commandArgs = b.raw("command") match
                    case Some(c: TomlTable) =>
                      c.get("args").collect { case a2: TomlArray => a2.items.toVector.collect { case TomlString(x) => x } }.getOrElse(Vector.empty)
                    case _ => Vector.empty
                  ,
                )
                b.finish()
                if key.isEmpty then w += "keyboard.bindings: an entry without 'key' (ignored)" else out += kb
              case _ => w += "keyboard.bindings: expected an array of tables (ignored)"
          cfg = cfg.copy(keyboardBindings = out.result())
        case Some(_) => w += "keyboard.bindings: expected an array of tables (ignored)"
        case None => ()
      k.finish()
    }

    // [general]: import は resolveImports が取り除き済み
    top.sec("general").foreach { g =>
      g.str("working_directory").foreach(v => cfg = cfg.copy(workingDirectory = Some(v)))
      g.ignore("live_config_reload", "ipc_socket")
      g.finish()
    }

    // shell(トップレベルと [terminal.shell] の両方を受ける。後者が優先)
    def readShell(key: String, holder: Sec): Unit =
      holder.raw(key) match
        case Some(TomlString(p)) => cfg = cfg.copy(shell = Some(ShellConfig(p)))
        case Some(t: TomlTable) =>
          val s = new Sec(t, s"${holder.path}$key.", w)
          val args = s.raw("args") match
            case Some(a: TomlArray) => a.items.toVector.collect { case TomlString(x) => x }
            case _ => Vector.empty[String]
          s.str("program").foreach(p => cfg = cfg.copy(shell = Some(ShellConfig(p, args))))
          s.finish()
        case Some(_) => w += s"${holder.path}$key: expected a string or a table (ignored)"
        case None => ()
    readShell("shell", top)
    // [terminal]
    top.sec("terminal").foreach { t =>
      t.str("osc52").foreach { v =>
        v.toLowerCase match
          case "disabled" => cfg = cfg.copy(terminal = cfg.terminal.copy(osc52 = Osc52Mode.Disabled))
          case "onlycopy" => cfg = cfg.copy(terminal = cfg.terminal.copy(osc52 = Osc52Mode.OnlyCopy))
          case "onlypaste" => cfg = cfg.copy(terminal = cfg.terminal.copy(osc52 = Osc52Mode.OnlyPaste))
          case "copypaste" => cfg = cfg.copy(terminal = cfg.terminal.copy(osc52 = Osc52Mode.CopyPaste))
          case _ => w += s"terminal.osc52: unknown mode '$v' (ignored)"
      }
      readShell("shell", t)
      t.finish()
    }
    top.sec("ime").foreach { t =>
      t.str("purpose").foreach { v =>
        v.toLowerCase match
          case "normal" => cfg = cfg.copy(ime = cfg.ime.copy(purpose = ImePurpose.Normal))
          case "terminal" => cfg = cfg.copy(ime = cfg.ime.copy(purpose = ImePurpose.Terminal))
          case _ => w += s"ime.purpose: unknown purpose '$v' (ignored)"
      }
      t.finish()
    }
    top.sec("env").foreach { e =>
      val m = Map.newBuilder[String, String]
      for k <- e.t.keys do
        e.raw(k) match
          case Some(TomlString(v)) => m += k -> v
          case Some(TomlInteger(v)) => m += k -> v.toString
          case Some(TomlBool(v)) => m += k -> v.toString
          case _ => w += s"env.$k: expected a string (ignored)"
      cfg = cfg.copy(env = m.result())
    }

    // 知っているが Fluorite ではまだ使わないセクション(中身は見ない)
    top.ignore("selection", "mouse", "hints", "bell", "debug")
    top.finish()
    cfg
