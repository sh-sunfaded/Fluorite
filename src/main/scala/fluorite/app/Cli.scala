package fluorite.app

/** コマンドライン(v0.1 で対応する alacritty のオプションだけ)。 */
object Cli:
  final case class Options(
      selftest: Boolean = false,
      relay: Boolean = false,
      smoke: Boolean = false,
      help: Boolean = false,
      version: Boolean = false,
      /** -e / --command。空ならシェルを起動する。 */
      command: Vector[String] = Vector.empty,
      configFile: Option[String] = None,
      title: Option[String] = None,
      workingDirectory: Option[String] = None,
  )

  val Version = "fluorite 0.1.0-SNAPSHOT"

  val Usage: String =
    """Usage: fluorite [OPTIONS] [-e <COMMAND>...]
      |
      |Options:
      |      --config-file <FILE>          Specify an alternative configuration file
      |  -T, --title <TITLE>               Defines the window title
      |      --working-directory <DIR>     Start the shell in the specified working directory
      |  -e, --command <COMMAND>...        Command and args to execute (must be the last argument)
      |      --selftest                    Run the built-in self tests
      |      --relay                       Relay a shell through stdin/stdout (no window)
      |      --smoke                       Open the window for 30 loop iterations and exit
      |  -h, --help                        Print help
      |  -V, --version                     Print version
      |""".stripMargin

  /** 解釈できなければ Left(メッセージ)。呼び出し側は exit 2 にする。 */
  def parse(args: Array[String]): Either[String, Options] =
    var o = Options()
    var i = 0
    var error: Option[String] = None

    // "--opt value" と "--opt=value" の両方を受ける
    def valueOf(name: String, inline: Option[String]): Option[String] =
      inline.orElse {
        if i + 1 < args.length then
          i += 1
          Some(args(i))
        else
          error = Some(s"option '$name' requires a value")
          None
      }

    while i < args.length && error.isEmpty do
      val a = args(i)
      val eqIdx = if a.startsWith("--") then a.indexOf('=') else -1
      val (name, inline) = if eqIdx > 0 then (a.substring(0, eqIdx), Some(a.substring(eqIdx + 1))) else (a, None)
      name match
        case "--selftest" => o = o.copy(selftest = true)
        case "--relay" => o = o.copy(relay = true)
        case "--smoke" => o = o.copy(smoke = true)
        case "-h" | "--help" => o = o.copy(help = true)
        case "-V" | "--version" => o = o.copy(version = true)
        case "--config-file" => valueOf(name, inline).foreach(v => o = o.copy(configFile = Some(v)))
        case "-T" | "--title" => valueOf(name, inline).foreach(v => o = o.copy(title = Some(v)))
        case "--working-directory" => valueOf(name, inline).foreach(v => o = o.copy(workingDirectory = Some(v)))
        case "-e" | "--command" =>
          // 以降はすべてコマンドとその引数
          val rest = args.drop(i + 1).toVector
          if rest.isEmpty then error = Some(s"option '$name' requires a command")
          else o = o.copy(command = rest)
          i = args.length
        case other if other.startsWith("-") => error = Some(s"unknown option '$other'")
        case other => error = Some(s"unexpected argument '$other'")
      i += 1
    error match
      case Some(e) => Left(e)
      case None => Right(o)
