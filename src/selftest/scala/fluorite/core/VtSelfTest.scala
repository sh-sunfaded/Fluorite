package fluorite.core

import java.nio.charset.StandardCharsets.ISO_8859_1
import scala.collection.mutable.ArrayBuffer

/**
 * M2 のゴールデンテスト(`--selftest` から実行)。外部テストフレームワークは使わない。
 *
 *  - group "vte":     vte 0.15 のテストスイート(src/lib.rs の tests)から移植
 *  - group "alacritty-*": https://alacritty.org/misc-alacritty-escapes.html の全エントリを流し、期待どおりの dispatch が起きること
 *  - group "extra":   状態遷移の追加ケース(SOS/PM/APC、CAN/SUB、intermediate あふれ、CSI ignore など)
 *
 * どのケースも「一括」「1 バイトずつ」「あらゆる 2 分割」の 3 通りで流し、結果が同一であることを確認する。
 */
object VtSelfTest:
  enum Ev:
    case Print(cp: Int)
    case Exec(b: Int)
    case Esc(inter: String, ignore: Boolean, byte: Int)
    case Csi(params: Vector[Vector[Int]], inter: String, ignore: Boolean, action: Char)
    case Osc(params: Vector[String], bell: Boolean)
    case Hook(params: Vector[Vector[Int]], inter: String, ignore: Boolean, action: Char)
    case Put(b: Int)
    case Unhook

  import Ev.*

  /** テスト用の記録ハンドラ。バイト列は ISO-8859-1 で String 化して保持する。 */
  class Recorder extends TermHandler:
    val events: ArrayBuffer[Ev] = ArrayBuffer.empty

    private def str(a: Array[Byte]): String = new String(a, ISO_8859_1)

    override def print(codePoint: Int): Unit = events += Print(codePoint)
    override def execute(b: Int): Unit = events += Exec(b)
    override def escDispatch(i: Array[Byte], ignore: Boolean, byte: Int): Unit = events += Esc(str(i), ignore, byte)
    override def csiDispatch(p: Params, i: Array[Byte], ignore: Boolean, action: Char): Unit =
      events += Csi(p.toVector, str(i), ignore, action)
    override def oscDispatch(p: Array[Array[Byte]], bell: Boolean): Unit =
      events += Osc(p.toVector.map(str), bell)
    override def hook(p: Params, i: Array[Byte], ignore: Boolean, action: Char): Unit =
      events += Hook(p.toVector, str(i), ignore, action)
    override def put(b: Int): Unit = events += Put(b)
    override def unhook(): Unit = events += Unhook

  final case class Case(group: String, name: String, input: Array[Byte], expected: Vector[Ev])

  private def s(str: String): Array[Byte] = str.getBytes(ISO_8859_1)
  private def bs(xs: Int*): Array[Byte] = xs.map(_.toByte).toArray
  private def cat(parts: Array[Byte]*): Array[Byte] = parts.toArray.flatten

  private def pv(p: String): Vector[Vector[Int]] =
    p.split(";", -1).toVector.map(_.split(":", -1).toVector.map(x => if x.isEmpty then 0 else x.toInt))
  private def ov(p: String): Vector[String] = p.split(";", -1).toVector

  private val E = "\u001b"

  // ------------------------------------------------------------------ vte から移植

  private def vteCases: Vector[Case] =
    def c(name: String, in: Array[Byte], ex: Ev*): Case = Case("vte", name, in, ex.toVector)
    val utf8Osc = "echo '¯\\_(ツ)_/¯' && sleep 1"
    Vector(
      c("parse_osc", s(s"$E]2;jwilm@jwilm-desk: ~/code/alacritty\u0007"), Osc(Vector("2", "jwilm@jwilm-desk: ~/code/alacritty"), true)),
      c("parse_empty_osc", s(s"$E]\u0007"), Osc(Vector(""), true)),
      c("parse_osc_max_params", s(s"$E]" + ";" * (Params.Max + 1) + E), Osc(Vector.fill(16)(""), false)),
      c("osc_bell_terminated", s(s"$E]11;ff/00/ff\u0007"), Osc(Vector("11", "ff/00/ff"), true)),
      c("osc_c0_st_terminated", s(s"$E]11;ff/00/ff$E\\"), Osc(Vector("11", "ff/00/ff"), false), Esc("", false, '\\')),
      c(
        "parse_osc_with_utf8_arguments",
        cat(bs(0x0d), s(s"$E]2;"), utf8Osc.getBytes("UTF-8"), bs(0x07)),
        Exec(0x0d),
        Osc(Vector("2", new String(utf8Osc.getBytes("UTF-8"), ISO_8859_1)), true),
      ),
      c(
        "osc_containing_string_terminator",
        cat(s(s"$E]2;"), bs(0xe6, 0x9c, 0xab), s(s"$E\\")),
        Osc(Vector("2", "æ\u009c«"), false),
        Esc("", false, '\\'),
      ),
      c("exceed_max_buffer_size", s(s"$E]52;s" + "a" * 1124 + "\u0007"), Osc(Vector("52", "s" + "a" * 1124), true)),
      c(
        "parse_csi_max_params",
        s(s"$E[" + "1;" * (Params.Max - 1) + "p"),
        Csi(Vector.fill(Params.Max - 1)(Vector(1)) :+ Vector(0), "", false, 'p'),
      ),
      c(
        "parse_csi_params_ignore_long_params",
        s(s"$E[" + "1;" * Params.Max + "p"),
        Csi(Vector.fill(Params.Max)(Vector(1)), "", true, 'p'),
      ),
      c("parse_csi_params_trailing_semicolon", s(s"$E[4;m"), Csi(Vector(Vector(4), Vector(0)), "", false, 'm')),
      c("parse_csi_params_leading_semicolon", s(s"$E[;4m"), Csi(Vector(Vector(0), Vector(4)), "", false, 'm')),
      c("parse_long_csi_param", s(s"$E[9223372036854775808m"), Csi(Vector(Vector(65535)), "", false, 'm')),
      c("csi_reset", s(s"$E[3;1$E[?1049h"), Csi(Vector(Vector(1049)), "?", false, 'h')),
      c(
        "csi_subparameters",
        s(s"$E[38:2:255:0:255;1m"),
        Csi(Vector(Vector(38, 2, 255, 0, 255), Vector(1)), "", false, 'm'),
      ),
      c(
        "parse_dcs_max_params",
        s(s"${E}P" + "1;" * (Params.Max + 1) + "p"),
        Hook(Vector.fill(Params.Max)(Vector(1)), "", true, 'p'),
      ),
      c("dcs_reset", s(s"$E[3;1${E}P1$$tx\u009c"), Hook(Vector(Vector(1)), "$", false, 't'), Put('x'), Unhook),
      c(
        "parse_dcs",
        s(s"${E}P0;1|17/ab\u009c"),
        Hook(Vector(Vector(0), Vector(1)), "", false, '|'),
        Put('1'),
        Put('7'),
        Put('/'),
        Put('a'),
        Put('b'),
        Unhook,
      ),
      c(
        "intermediate_reset_on_dcs_exit",
        s(s"${E}P=1sZZZ$E+\\"),
        Hook(Vector(Vector(1)), "=", false, 's'),
        Put('Z'),
        Put('Z'),
        Put('Z'),
        Unhook,
        Esc("+", false, '\\'),
      ),
      c("esc_reset", s(s"$E[3;1$E(A"), Esc("(", false, 'A')),
      c("esc_reset_intermediates", s(s"$E[?2004l$E#8"), Csi(Vector(Vector(2004)), "?", false, 'l'), Esc("#", false, '8')),
      c(
        "params_buffer_filled_with_subparam",
        s(s"$E[" + ":" * Params.Max + "x" + E),
        Csi(Vector(Vector.fill(Params.Max)(0)), "", true, 'x'),
      ),
      c(
        "unicode",
        bs(0xf0, 0x9f, 0x8e, 0x89, '_', 0xf0, 0x9f, 0xa6, 0x80, 0xf0, 0x9f, 0xa6, 0x80, '_', 0xf0, 0x9f, 0x8e, 0x89),
        Print(0x1f389),
        Print('_'),
        Print(0x1f980),
        Print(0x1f980),
        Print('_'),
        Print(0x1f389),
      ),
      c("invalid_utf8", bs('a', 0xef, 0xbc, 'b'), Print('a'), Print(0xfffd), Print('b')),
      c("partial_utf8 (rocket)", bs(0xf0, 0x9f, 0x9a, 0x80), Print(0x1f680)),
      c("partial_utf8_separating_utf8", bs(0xc4, 0xb8, 0xf0, 0x9f, 0x8e, 0x89), Print(0x138), Print(0x1f389)),
      c("partial_invalid_utf8", bs('a', 0xef, 0xbc, 'b'), Print('a'), Print(0xfffd), Print('b')),
      c("partial_invalid_utf8_split", bs(0xe4, 0xbf, 0x99, 0xb5), Print(0x4fd9), Print(0xfffd)),
      c("partial_utf8_into_esc", bs(0xd8, 0x1b, '0', '1', '2'), Print(0xfffd), Esc("", false, '0'), Print('1'), Print('2')),
      c(
        "c1s",
        bs(0x00, 0x1f, 0x80, 0x90, 0x98, 0x9b, 0x9c, 0x9d, 0x9e, 0x9f, 'a'),
        Exec(0), Exec(31), Exec(128), Exec(144), Exec(152), Exec(155), Exec(156), Exec(157), Exec(158), Exec(159), Print('a'),
      ),
      c("execute_anywhere", bs(0x18, 0x1a), Exec(0x18), Exec(0x1a)),
      c(
        "partial_utf8_split (zdzblo)",
        bs(0xc5, 0xba, 'd', 0xc5, 0xba, 'b', 0xc5, 0x82, 'o'),
        Print(0x17a), Print('d'), Print(0x17a), Print('b'), Print(0x142), Print('o'),
      ),
      c("partial_utf8_c1_split", bs(0xc2, 0x8d), Exec(0x8d)),
      c("partial_utf8_c1_sandwich", bs(0xc2, 0x8d, 0xc2, 'a'), Exec(0x8d), Print(0xfffd), Print('a')),
    )

  // ------------------------------------------------------------------ alacritty エスケープ一覧

  private def escCase(label: String, inter: String, fin: Char): Case =
    Case("alacritty-ESC", label, s(s"$E$inter$fin"), Vector(Esc(inter, false, fin)))

  /** prefix = private marker(params の前)、inter = params の後の intermediates。 */
  private def csiCase(label: String, prefix: String, params: String, inter: String, fin: Char): Case =
    Case("alacritty-CSI", label, s(s"$E[$prefix$params$inter$fin"), Vector(Csi(pv(params), prefix + inter, false, fin)))

  private def oscCases(label: String, body: String): Vector[Case] =
    Vector(
      Case("alacritty-OSC", s"$label (BEL)", s(s"$E]$body\u0007"), Vector(Osc(ov(body), true))),
      Case("alacritty-OSC", s"$label (ST)", s(s"$E]$body$E\\"), Vector(Osc(ov(body), false), Esc("", false, '\\'))),
    )

  private def alacrittyCases: Vector[Case] =
    val b = Vector.newBuilder[Case]

    // ESC codes(表の全行)
    for (inter, name) <- Seq("(" -> "ESC (", ")" -> "ESC )", "*" -> "ESC *", "+" -> "ESC +"); cs <- Seq('B', '0') do
      b += escCase(s"$name $cs", inter, cs)
    b += escCase("ESC =", "", '=')
    b += escCase("ESC >", "", '>')
    b += escCase("ESC 7", "", '7')
    b += escCase("ESC 8", "", '8')
    b += escCase("ESC # 8", "#", '8')
    for f <- "DEHMZ" do b += escCase(s"ESC $f", "", f)

    // CSI(表の全行。パラメータ付きの代表形で流す)
    val plain = "`@AaBbCcDdEeFfGgHIJKLMnPrSsTXZu"
    for f <- plain do
      val p = if "Hfr".contains(f) then "1;1" else "2"
      b += csiCase(s"CSI $f", "", p, "", f)
    for f <- "HfJKmr" do b += csiCase(s"CSI $f (no params)", "", "", "", f)
    for m <- Seq(4, 20) do
      b += csiCase(s"CSI $m h", "", m.toString, "", 'h')
      b += csiCase(s"CSI $m l", "", m.toString, "", 'l')
    for m <- Seq(1, 3, 6, 7, 12, 25, 1000, 1002, 1004, 1005, 1006, 1007, 1042, 1049, 2004, 2026) do
      b += csiCase(s"CSI ? $m h", "?", m.toString, "", 'h')
      b += csiCase(s"CSI ? $m l", "?", m.toString, "", 'l')
    // CSI m: 対応(0-9, 21-25, 27-49, 58, 59, 90-97, 100-107)と、alacritty が拒否する値(11-19, 51-55)。
    // 拒否は意味層の話で、パーサは vte と同様にどれも dispatch する。
    val sgr = (0 to 9) ++ (21 to 25) ++ (27 to 49) ++ Seq(58, 59) ++ (90 to 97) ++ (100 to 107) ++ (11 to 19) ++ (51 to 55)
    for n <- sgr do b += csiCase(s"CSI $n m", "", n.toString, "", 'm')
    for p <- Seq("38;5;196", "38;2;1;2;3", "48;5;7", "48;2;1;2;3", "38:2::255:0:255", "58:2::1:2:3", "58;5;9", "4:3", "0;1;4;38;5;196") do
      b += csiCase(s"CSI $p m", "", p, "", 'm')
    b += csiCase("CSI $ p", "", "", "$", 'p')
    b += csiCase("CSI ? $ p", "?", "25", "$", 'p')
    b += csiCase("CSI SP q", "", "2", " ", 'q')
    for p <- Seq("22;0", "22;2", "23;0", "23;2", "8;24;80", "18", "14", "21") do b += csiCase(s"CSI $p t", "", p, "", 't')
    for n <- (1 to 13) ++ Seq(15) ++ (19 to 21) ++ Seq(24) do b += csiCase(s"CSI $n t (rejected)", "", n.toString, "", 't')
    b += csiCase("CSI ? u", "?", "", "", 'u')
    b += csiCase("CSI = u", "=", "5;1", "", 'u')
    b += csiCase("CSI < u", "<", "1", "", 'u')
    b += csiCase("CSI > u", ">", "1", "", 'u')
    b += csiCase("CSI 5 n", "", "5", "", 'n')
    b += csiCase("CSI 6 n", "", "6", "", 'n')

    // OSC(表の全行。BEL / ST の両終端)
    for (l, body) <- Seq(
        "OSC 0" -> "0;title",
        "OSC 1" -> "1;icon",
        "OSC 2" -> "2;title",
        "OSC 4" -> "4;1;rgb:ff/00/00",
        "OSC 4 query" -> "4;1;?",
        "OSC 8" -> "8;;http://example.com",
        "OSC 8 id" -> "8;id=a;http://example.com",
        "OSC 8 close" -> "8;;",
        "OSC 10" -> "10;?",
        "OSC 11" -> "11;rgb:ff/ff/ff",
        "OSC 12" -> "12;#ff00ff",
        "OSC 50" -> "50;CursorShape=1",
        "OSC 52" -> "52;c;SGVsbG8=",
        "OSC 52 query" -> "52;p;?",
        "OSC 104" -> "104;1;2",
        "OSC 104 (all)" -> "104",
        "OSC 110" -> "110",
        "OSC 111" -> "111",
        "OSC 112" -> "112",
      )
    do b ++= oscCases(l, body)

    // DCS(表の全行: DCS = s は alacritty では拒否(CSI ? 2026 h/l を使う)。パーサは hook/put/unhook を通知する)
    b += Case("alacritty-DCS", "DCS = 1 s", s(s"${E}P=1s$E\\"), Vector(Hook(Vector(Vector(1)), "=", false, 's'), Unhook, Esc("", false, '\\')))
    b += Case("alacritty-DCS", "DCS = 2 s", s(s"${E}P=2s$E\\"), Vector(Hook(Vector(Vector(2)), "=", false, 's'), Unhook, Esc("", false, '\\')))
    b.result()

  /** ページ(misc-alacritty-escapes)の表の全行。matches は、その行に対応する dispatch イベントの判定。 */
  final case class Entry(name: String, matches: Ev => Boolean)

  private def escE(name: String, inter: String, fin: Option[Char]): Entry =
    Entry(name, { case Esc(i, _, bt) => i == inter && fin.forall(_.toInt == bt); case _ => false })
  private def csiE(name: String, inter: String, fin: Char): Entry =
    Entry(name, { case Csi(_, i, _, a) => i == inter && a == fin; case _ => false })
  private def oscE(n: Int): Entry =
    Entry(s"OSC $n", { case Osc(ps, _) => ps.headOption.contains(n.toString); case _ => false })

  val alacrittyEntries: Vector[Entry] =
    Vector(
      escE("ESC (", "(", None), escE("ESC )", ")", None), escE("ESC *", "*", None), escE("ESC +", "+", None),
      escE("ESC =", "", Some('=')), escE("ESC >", "", Some('>')), escE("ESC 7", "", Some('7')), escE("ESC 8", "", Some('8')),
      escE("ESC # 8", "#", Some('8')), escE("ESC D", "", Some('D')), escE("ESC E", "", Some('E')),
      escE("ESC H", "", Some('H')), escE("ESC M", "", Some('M')), escE("ESC Z", "", Some('Z')),
    ) ++ "`@AaBbCcDdEeFfGgHhIJKLlMmnPrSsTtuXZ".map(f => csiE(s"CSI $f", "", f)) ++ Vector(
      csiE("CSI ? h", "?", 'h'), csiE("CSI ? l", "?", 'l'), csiE("CSI $ p", "$", 'p'), csiE("CSI ? $ p", "?$", 'p'),
      csiE("CSI SP q", " ", 'q'), csiE("CSI ? u", "?", 'u'), csiE("CSI = u", "=", 'u'), csiE("CSI < u", "<", 'u'),
      csiE("CSI > u", ">", 'u'),
    ) ++ Seq(0, 1, 2, 4, 8, 10, 11, 12, 50, 52, 104, 110, 111, 112).map(oscE) ++ Vector(
      Entry("DCS = s", { case Hook(_, i, _, a) => i == "=" && a == 's'; case _ => false }),
    )

  // ------------------------------------------------------------------ 追加ケース

  private def extraCases: Vector[Case] =
    def c(name: String, in: Array[Byte], ex: Ev*): Case = Case("extra", name, in, ex.toVector)
    Vector(
      c("CAN aborts CSI", s(s"$E[1;2\u0018x"), Exec(0x18), Print('x')),
      c("SUB aborts CSI", s(s"$E[1;2\u001ax"), Exec(0x1a), Print('x')),
      c("C0 inside CSI executes and continues", s(s"$E[1\n2H"), Exec(10), Csi(Vector(Vector(12)), "", false, 'H')),
      c("ESC restarts CSI", s(s"$E[1;2$E[3m"), Csi(Vector(Vector(3)), "", false, 'm')),
      c("CSI with bad marker in params goes to ignore", s(s"$E[1?mx"), Print('x')),
      c("CSI ignore swallows until final", s(s"$E[1?234;5mx"), Print('x')),
      c("CSI too many intermediates", s(s"$E[ !\"m"), Csi(Vector(Vector(0)), " !", true, 'm')),
      c("ESC too many intermediates", s(s"$E   A"), Esc("  ", true, 'A')),
      c("DEL is printed in Ground (vte)", bs(0x7f), Print(0x7f)),
      c("SOS is swallowed until ST", s(s"${E}Xabc$E\\Z"), Esc("", false, '\\'), Print('Z')),
      c("PM is swallowed until ST", s(s"$E^abc$E\\Z"), Esc("", false, '\\'), Print('Z')),
      c("APC is swallowed until ST", s(s"$E" + "_Gi=1;abc" + s"$E\\Z"), Esc("", false, '\\'), Print('Z')),
      c("CAN ends APC", s(s"$E" + "_abc\u0018Z"), Exec(0x18), Print('Z')),
      c("OSC CAN dispatches then executes", s(s"$E]2;t\u0018"), Osc(Vector("2", "t"), false), Exec(0x18)),
      c("DCS CAN unhooks then executes", s(s"${E}P1qab\u0018"), Hook(Vector(Vector(1)), "", false, 'q'), Put('a'), Put('b'), Unhook, Exec(0x18)),
      c("DCS C0 passes through", s(s"${E}Pq\n\u009c"), Hook(Vector(Vector(0)), "", false, 'q'), Put(10), Unhook),
      c("DCS with bad marker in params is ignored", s(s"${E}P1?q\u0001abc$E\\Z"), Esc("", false, '\\'), Print('Z')),
      c("ESC + C0 executes inside Escape", s(s"$E\nM"), Exec(10), Esc("", false, 'M')),
      c("ESC ESC M", s(s"$E${E}M"), Esc("", false, 'M')),
      c("subparam separators in DCS", s(s"${E}P1:2;3q$E\\"), Hook(Vector(Vector(1, 2), Vector(3)), "", false, 'q'), Unhook, Esc("", false, '\\')),
      c("U+0080..U+009F as UTF-8 execute", bs(0xc2, 0x85), Exec(0x85)),
      // vte: 不正な先頭バイト(C0)は U+FFFD。続く孤立 C1 バイト(0x80-0x9F)は execute、0xA0 以上の孤立継続バイトは U+FFFD
      c("overlong C0 80 is rejected", bs(0xc0, 0x80), Print(0xfffd), Exec(0x80)),
      c("surrogate ED A0 80 is rejected", bs(0xed, 0xa0, 0x80), Print(0xfffd), Print(0xfffd), Exec(0x80)),
      c("F5 is rejected", bs(0xf5), Print(0xfffd)),
      c("U+10FFFF is accepted", bs(0xf4, 0x8f, 0xbf, 0xbf), Print(0x10ffff)),
    )

  // ------------------------------------------------------------------ 実行

  private def play(input: Array[Byte], chunks: Seq[(Int, Int)]): Vector[Ev] =
    val rec = new Recorder
    val parser = new VtParser(rec)
    for (o, l) <- chunks do parser.advance(input, o, l)
    rec.events.toVector

  /** 全ケースを実行し、PASS/FAIL を `out` に流す。全部通れば true。 */
  def run(out: String => Unit): Boolean =
    val cases = vteCases ++ alacrittyCases ++ extraCases
    var failed = 0
    var runs = 0

    def fail(msg: String): Unit =
      failed += 1
      out(s"FAIL: M2 $msg")

    for cs <- cases do
      val n = cs.input.length
      val whole = play(cs.input, Seq((0, n)))
      runs += 1
      if whole != cs.expected then
        fail(s"[${cs.group}] ${cs.name}: expected ${cs.expected} but got $whole")
      else
        val bytewise = play(cs.input, (0 until n).map(i => (i, 1)))
        runs += 1
        if bytewise != whole then fail(s"[${cs.group}] ${cs.name}: byte-wise feed differs: $bytewise")
        var k = 1
        while k < n do
          val split = play(cs.input, Seq((0, k), (k, n - k)))
          runs += 1
          if split != whole then fail(s"[${cs.group}] ${cs.name}: split at $k differs: $split")
          k += 1

    // M12: 一括 UTF-8 デコード + CSI fast-path が、1 バイトずつの状態機械と同じイベント列になること(ランダムな入力)
    locally {
      val toks: Vector[Array[Byte]] = Vector(
        s("abc"), s("hello world"), "日本語".getBytes("UTF-8"), "é".getBytes("UTF-8"), "😀🎉".getBytes("UTF-8"), "á".getBytes("UTF-8"),
        bs(0xe3, 0x81), bs(0xf0, 0x9f), bs(0xf0), bs(0xc3), bs(0x80), bs(0x9b), bs(0xa9), bs(0xbf), bs(0xc0, 0x80), bs(0xc1), bs(0xed, 0xa0, 0x80), bs(0xf4, 0x90, 0x80, 0x80),
        bs(0xf5), bs(0xff), bs(0xe0, 0x80, 0x80), bs(0xc2, 0x85), s("\r\n"), s("\t"), s("\u0007"), s("\u0018"), s("\u001a"), s("\u007f"),
        s(s"$E[m"), s(s"$E[0m"), s(s"$E[1;31;48;5;200m"), s(s"$E[38;2;1;2;3m"), s(s"$E[H"), s(s"$E[10;20H"), s(s"$E[;5H"), s(s"$E[3C"), s(s"$E[K"), s(s"$E[2J"),
        s(s"$E[4:3m"), s(s"$E[?25l"), s(s"$E[?1049h"), s(s"$E[>11u"), s(s"$E[ q"), s(s"$E[" + (1 to 34).mkString(";") + "m"),
        s(s"$E[99999999m"), s(s"$E["), s(E), s(s"$E]2;title\u0007"), s(s"$E]8;;http://x$E\\"), s(s"${E}P1qabc$E\\"), s(s"${E}_apc$E\\"), s(s"${E}7"), s(s"${E}M"), s(s"$E[1\n2H"),
      )
      var seed = 20261212L
      def rnd(n: Int): Int =
        seed = seed * 6364136223846793005L + 1442695040888963407L
        ((seed >>> 33) % n).toInt
      var trial = 0
      var bad = 0
      while trial < 400 && bad < 3 do
        val parts = (0 until (1 + rnd(12))).map(_ => toks(rnd(toks.size)))
        val in = cat(parts*)
        val n = in.length
        val slow = play(in, (0 until n).map(i => (i, 1)))
        val whole = play(in, Seq((0, n)))
        runs += 2
        if whole != slow then
          bad += 1
          fail(s"[fuzz] whole feed differs from byte-wise: input=${in.map(b => f"${b & 0xff}%02x").mkString(" ")}\n  slow=$slow\n  whole=$whole")
        else
          var chunks = Vector.empty[(Int, Int)]
          var pos = 0
          while pos < n do
            val l = math.min(1 + rnd(9), n - pos)
            chunks :+= ((pos, l))
            pos += l
          val rand = play(in, chunks)
          runs += 1
          if rand != slow then
            bad += 1
            fail(s"[fuzz] random chunks differ from byte-wise: input=${in.map(b => f"${b & 0xff}%02x").mkString(" ")} chunks=$chunks")
        trial += 1
    }

    // is_idle(vte の test_is_idle_*)
    def idleCheck(name: String, parts: Seq[(Array[Byte], Boolean)]): Unit =
      val parser = new VtParser(new Recorder)
      for (part, expected) <- parts do
        parser.advance(part)
        if parser.isIdle != expected then fail(s"[vte] $name: isIdle=${parser.isIdle}, expected $expected")
    idleCheck("is_idle_base", Seq((Array.emptyByteArray, true)))
    idleCheck("is_idle_plain", Seq((s("hello world"), true)))
    idleCheck("is_idle_utf8", Seq((s("h"), true), (bs(0xc3), false), (bs(0xa9), true)))
    idleCheck(
      "is_idle_osc",
      Seq((s(""), true), (s(s"$E]0;ti"), false), (s("tle"), false), (s("\u0007"), true), (s("data"), true)),
    )

    // terminated / advanceUntilTerminated(同期更新 CSI ? 2026 h で止まる)
    locally {
      final class Sync extends Recorder:
        var stop = false
        override def csiDispatch(p: Params, i: Array[Byte], ignore: Boolean, action: Char): Unit =
          super.csiDispatch(p, i, ignore, action)
          if action == 'h' && i.sameElements(s("?")) && p.toVector == Vector(Vector(2026)) then stop = true
        override def terminated: Boolean = stop
      val h = new Sync
      val parser = new VtParser(h)
      val in = s(s"a$E[?2026hb")
      val used = parser.advanceUntilTerminated(in, 0, in.length)
      if used != 9 || h.events.toVector != Vector(Print('a'), Csi(Vector(Vector(2026)), "?", false, 'h')) then
        fail(s"[extra] advanceUntilTerminated: used=$used events=${h.events}")
      h.stop = false
      parser.advance(in, used, in.length - used)
      if h.events.lastOption != Some(Print('b')) then fail(s"[extra] resume after terminated: ${h.events}")
    }

    // エスケープ一覧の全数照合: 各行に対応する dispatch が、alacritty-* のケースの期待イベントに含まれること
    val alacCases = cases.filter(_.group.startsWith("alacritty-"))
    val uncovered = alacrittyEntries.filterNot(e => alacCases.exists(_.expected.exists(e.matches)))
    for e <- uncovered do fail(s"[alacritty] entry not covered: ${e.name}")
    out(s"INFO: M2 alacritty escape list: ${alacrittyEntries.size - uncovered.size}/${alacrittyEntries.size} entries covered")

    val byGroup = cases.groupBy(_.group).view.mapValues(_.size).toMap
    val summary = Seq("vte", "alacritty-ESC", "alacritty-CSI", "alacritty-OSC", "alacritty-DCS", "extra")
      .map(g => s"$g=${byGroup.getOrElse(g, 0)}")
      .mkString(", ")
    if failed == 0 then
      out(s"PASS: M2 vt parser: ${cases.size} cases ($summary), $runs feeds (whole / byte-wise / every 2-way split)")
      true
    else
      out(s"FAIL: M2 vt parser: $failed failure(s) in ${cases.size} cases")
      false
