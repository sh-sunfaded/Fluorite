package fluorite.app

import fluorite.core.Config

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/** エントリポイント。`--selftest` はリリースバイナリでは使えない(selftest ビルドが担当)。引数なしでウィンドウ(GLFW + GL 3.3)、`--smoke` でウィンドウを 70 フレームだけ描いて終了。 */
object Main:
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
        else if o.selftest then
          System.err.println("fluorite: --selftest is not available in the release binary; build the selftest binary with `sbt selftest/nativeLink` (see README)")
          2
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

  /**
   * `FLUORITE_BENCH=search fluorite --bench`: 履歴 10000 行を埋めた端末で、検索(/error)やヒントを開いたまま出力を流した時の処理量。
   * GUI と同じく 4 KiB ずつ Session.feed に渡し、描画が読む overlay.version を feed の後に 1 回ずつ読む(search / hints)。
   * `/frame` は GUI のループ(1 フレームに最大 16 回の読み込み)に合わせ、16 回の feed ごとに 1 回だけ読む(M19)。
   */
  private def benchSearch(): Int =
    val hist = sys.env.get("FLUORITE_BENCH_HIST").flatMap(_.toIntOption).getOrElse(10000)
    val mb = sys.env.get("FLUORITE_BENCH_MB").flatMap(_.toIntOption).getOrElse(2)
    def text(i: Int): String =
      (i % 4) match
        case 0 => s"src/main/scala/fluorite/core/Grid.scala:$i:12: error: value foo is not a member of Bar ($i)\r\n"
        case 1 => s"[info] compiling ${i % 97} Scala sources to /tmp/work/target/classes ...\r\n"
        case 2 => s"see https://github.com/example/repo/issues/$i for details, or ./docs/notes-$i.md\r\n"
        case _ => s"  at fluorite.core.Grid.print(Grid.scala:${i % 1000}) plain text line number $i padding padding\r\n"
    val fill = (0 until hist + 100).map(text).mkString.getBytes(StandardCharsets.UTF_8)
    val stream = {
      val out = new ByteArrayOutputStream(mb << 20)
      var i = 0
      while out.size < (mb << 20) do
        val b = text(i).getBytes(StandardCharsets.UTF_8)
        out.write(b, 0, b.length)
        i += 1
      out.toByteArray
    }
    for mode <- Vector("plain", "search", "hints", "search/frame", "hints/frame") do
      val g = new fluorite.core.Grid(120, 40, hist)
      val s = new Session(g, _ => (), new fluorite.core.MemoryClipboard, fluorite.core.Osc52Mode.CopyPaste,
        fluorite.core.KeyBindings.default, Geometry(10, 20, 0, 0))
      s.feed(fill, 0, fill.length)
      mode.takeWhile(_ != '/') match
        case "search" =>
          s.input.search.begin(true, 0, 0)
          s.input.search.setQuery(g, "error")
        case "hints" => s.input.hints.begin(g)
        case _ => ()
      val t0 = System.nanoTime()
      var off = 0
      var calls = 0
      while off < stream.length do
        val n = math.min(4096, stream.length - off)
        s.feed(stream, off, n)
        off += n
        calls += 1
        if !mode.endsWith("/frame") || calls % 16 == 0 then s.input.overlay.version: Unit
      val secs = (System.nanoTime() - t0) / 1e9
      println(f"bench-search: $mode%-12s hist=$hist ${stream.length / 1048576.0}%.0f MiB in ${secs}%.3f s = ${stream.length / 1048576.0 / secs}%.2f MiB/s, ${secs * 1000 / calls}%.3f ms per 4 KiB")
    0

  /** `--bench`: パーサ + Grid の処理量(MB/s)。vtebench の代わりの簡易計測(M9)。 */
  private def bench(): Int =
    if sys.env.get("FLUORITE_BENCH").contains("search") then return benchSearch()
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
