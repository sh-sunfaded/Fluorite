package fluorite.app

import fluorite.c.PtyC
import fluorite.core.{Config, GridSelfTest, Pty, VtSelfTest}
import fluorite.render.RenderSelfTest

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/** エントリポイント。`--selftest` で M2(VT パーサ)+ M3(グリッド)+ M4(GL 描画)+ M5(設定)+ M1(PTY 疎通)のテスト、引数なしでウィンドウ(GLFW + GL 3.3)、`--smoke` でウィンドウを 70 フレームだけ描いて終了。 */
object Main:
  private val Marker = "FLUORITE_M1_OK"
  private val Cols = 80
  private val Rows = 24

  def main(args: Array[String]): Unit =
    val code = Cli.parse(args) match
      case Left(msg) =>
        System.err.println(s"fluorite: error: $msg\n\n${Cli.Usage}")
        2
      case Right(o) =>
        if o.help then
          println(Cli.Usage)
          0
        else if o.version then
          println(Cli.Version)
          0
        else if o.selftest then selftest()
        else if o.dump then dump(o)
        else if o.bench then bench()
        else
          loadConfig(o) match
            case Left(msg) =>
              System.err.println(s"fluorite: error: $msg")
              1
            case Right(cfg) => Gui.run(if o.smoke then 70 else 0, o, cfg)
    sys.exit(code)

  /**
   * 設定を読む。--config-file は読めなければエラー。指定が無ければ既定の場所(最初に見つかったもの)を読み、
   * 文法エラーは警告にして既定値で続行する。警告(未知キーなど)は stderr に出す。
   */
  private def loadConfig(o: Cli.Options): Either[String, Config] =
    def report(l: Config.Loaded): Config =
      l.warnings.foreach(w => System.err.println(s"fluorite: warning: $w"))
      l.config
    o.configFile match
      case Some(p) => Config.load(p).map(report)
      case None =>
        Config.defaultPaths(sys.env).find(p => new java.io.File(p).isFile) match
          case None => Right(Config())
          case Some(p) =>
            Config.load(p) match
              case Right(l) => Right(report(l))
              case Left(e) =>
                System.err.println(s"fluorite: warning: $e (using defaults)")
                Right(Config())

  /** `--dump`: FILE(省略時は stdin)を Grid へ一括で流し、画面のダンプを stdout へ出す(M9)。 */
  private def dump(o: Cli.Options): Int =
    try
      val input = o.dumpFile match
        case Some(p) => java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(p))
        case None => System.in.readAllBytes()
      val text = fluorite.core.Dump.of(input, o.dumpCols, o.dumpRows)
      System.out.write(text.getBytes(StandardCharsets.UTF_8))
      System.out.flush()
      0
    catch
      case e: java.io.IOException =>
        System.err.println(s"fluorite: error: ${e.getMessage}")
        1

  /** `--bench`: パーサ + Grid の処理量(MB/s)。vtebench の代わりの簡易計測(M9)。 */
  private def bench(): Int =
    val mb = 32
    def mk(chunk: String): Array[Byte] =
      val c = chunk.getBytes(StandardCharsets.UTF_8)
      val out = new ByteArrayOutputStream(mb << 20)
      while out.size < (mb << 20) do out.write(c, 0, c.length)
      out.toByteArray
    val line = "The quick brown fox jumps over the lazy dog 0123456789 ABCDEFGHIJKLMNOPQRSTUVWXYZ abcdefghijklm\r\n"
    val cases = Vector(
      "pure LF scroll (x CR LF)" -> mk("x\r\n"),
      "ascii lines (scrolling)" -> mk(line),
      "sgr colors (scrolling)" -> mk("\u001b[31mred\u001b[0m \u001b[1;32mbold green\u001b[0m \u001b[38;2;10;20;30mtruecolor\u001b[0m \u001b[48;5;123mbg256\u001b[0m plain text here\r\n"),
      "wide chars (scrolling)" -> mk("日本語のテキストを表示します。全角と半角 mixed text 한국어도 含みます。\r\n"),
      "cursor movement" -> mk("\u001b[H\u001b[2Kline\u001b[10;20H*\u001b[5B\u001b[3Dx\u001b[A"),
      "dense unicode / emoji" -> mk("é ü ñ → ✓ ★ 😀 ½ ¼ ≈ ∞ ░▒▓█\r\n"),
    )
    var total = 0.0
    for (name, data) <- cases do
      val g = new fluorite.core.Grid(120, 40, 10000)
      val p = new fluorite.core.VtParser(g)
      val t0 = System.nanoTime()
      p.advance(data)
      val secs = (System.nanoTime() - t0) / 1e9
      val rate = data.length / 1048576.0 / secs
      total += rate
      println(f"bench: $name%-28s ${data.length / 1048576}%d MiB in ${secs}%.3f s = ${rate}%.1f MiB/s")
    println(f"bench: mean ${total / cases.size}%.1f MiB/s")
    // マイクロベンチ: 1 種類のシーケンスだけを 8 MiB。Grid に流した時と、何もしないハンドラ(パーサだけ)の時を測る
    val micro = Vector(
      "print ascii (no scroll)" -> ("The quick brown fox jumps over the lazy dog 0123456789 ABCDEFGHIJKLMNOPQRSTUVWXYZ" + "\r"),
      "print wide (no scroll)" -> ("日本語のテキスト한국어" + "\r"),
      "LF (scroll)" -> "\n",
      "CR LF + short text" -> "ab\r\n",
      "SGR single (31m)" -> "\u001b[31m",
      "SGR reset (0m)" -> "\u001b[0m",
      "SGR multi (1;38;2;..;48;5;..)" -> "\u001b[1;38;2;10;20;30;48;5;123m",
      "CUP (10;20H)" -> "\u001b[10;20H",
      "CUF / CUU (C, A)" -> "\u001b[C\u001b[A",
      "EL (K)" -> "\u001b[K",
      "OSC title" -> "\u001b]2;title\u0007",
    )
    def micro8(chunk: String): Array[Byte] =
      val c = chunk.getBytes(StandardCharsets.UTF_8)
      val out = new ByteArrayOutputStream(8 << 20)
      while out.size < (8 << 20) do out.write(c, 0, c.length)
      out.toByteArray
    def rate(data: Array[Byte], h: fluorite.core.TermHandler): Double =
      val p = new fluorite.core.VtParser(h)
      val t0 = System.nanoTime()
      p.advance(data)
      data.length / 1048576.0 / ((System.nanoTime() - t0) / 1e9)
    for (name, chunk) <- micro do
      val data = micro8(chunk)
      val grid = rate(data, new fluorite.core.Grid(120, 40, 10000))
      val parser = rate(data, new fluorite.core.TermHandler {})
      println(f"micro: $name%-32s grid ${grid}%8.1f MiB/s   parser only ${parser}%8.1f MiB/s")
    0

  /** M2 → M3 → M4 → M5 → M6 → M7 → M8 → M9 → M1 の順に全部実行する(片方が落ちても残りは実行)。全部 PASS なら 0。 */
  private def selftest(): Int =
    val m2 = VtSelfTest.run(println)
    val m3 = GridSelfTest.run(println)
    val m4 = RenderSelfTest.run(println)
    val m5 = ConfigSelfTest.run(println)
    val m6 = InputSelfTest.run(println)
    val m7 = SearchSelfTest.run(println)
    val m8 = KittySelfTest.run(println)
    val m9 = ParitySelfTest.run(println)
    val m1 = ptySelftest() == 0
    if m1 && m2 && m3 && m4 && m5 && m6 && m7 && m8 && m9 then 0 else 1

  private def millis(): Long = System.nanoTime() / 1000000L

  /** PTY でシェルを起動し、`echo FLUORITE_M1_OK` の出力を master から読めるか確認する。 */
  private def ptySelftest(): Int =
    val pty = new Pty
    try pty.open(Cols, Rows)
    catch
      case e: java.io.IOException =>
        println(s"FAIL: PTY open: ${e.getMessage}")
        return 1

    val acc = new ByteArrayOutputStream
    val buf = new Array[Byte](4096)
    var found = false
    var eof = false
    var reason = ""
    try
      pty.write(s"echo $Marker\n".getBytes(StandardCharsets.UTF_8))
      val deadline = millis() + 10000L
      while !found && !eof && millis() < deadline do
        val ready = pty.poll(-1, 100)
        if ready < 0 then
          eof = true
          reason = "poll error"
        else if (ready & 1) != 0 then
          val n = pty.read(buf)
          if n > 0 then acc.write(buf, 0, n)
          else if n == 0 then
            eof = true
            reason = "EOF before marker"
          else if n != PtyC.Retry then
            eof = true
            reason = "read error"
        // tty の入力エコー("echo FLUORITE_M1_OK")を誤検出しないよう、直前が CR/LF の出力(行頭)だけを数える
        val text = new String(acc.toByteArray, StandardCharsets.ISO_8859_1)
        found = text.contains("\n" + Marker) || text.contains("\r" + Marker)
      if !found && reason.isEmpty then reason = "timeout (10s)"
    finally
      // 後始末: シェルを exit させ、止まらなければ強制終了
      if pty.masterFd >= 0 && pty.tryReap() < 0 then pty.write("exit\n".getBytes(StandardCharsets.UTF_8)): Unit
      if pty.waitExit(2000) < 0 then pty.terminate()
      pty.close()

    if found then
      println(s"PASS: saw $Marker (captured ${acc.size} bytes)")
      0
    else
      val tail = new String(acc.toByteArray, StandardCharsets.ISO_8859_1).takeRight(200)
      println(s"FAIL: $reason (captured ${acc.size} bytes, tail=${tail.flatMap(c => if c < ' ' || c > '~' then f"\\x${c.toInt}%02x" else c.toString)})")
      1
