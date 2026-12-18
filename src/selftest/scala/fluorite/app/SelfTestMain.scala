package fluorite.app

import fluorite.c.PtyC
import fluorite.core.{GridSelfTest, Pty, SimdSelfTest, VtSelfTest}
import fluorite.render.{OpacitySelfTest, RenderSelfTest}

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/** selftest ビルド(`sbt selftest/nativeLink`)のエントリポイント。引数は無視する。リリースバイナリにはテストコードを入れない(M15)。 */
object SelfTestMain:
  private val Marker = "FLUORITE_M1_OK"
  private val Cols = 80
  private val Rows = 24

  def main(args: Array[String]): Unit = sys.exit(selftest())

  /** M2 → M3 → M4 → M5 → M6 → M7 → M8 → M9 → M17 → M20 → M21 → M22 → M24 → M1 の順に全部実行する(片方が落ちても残りは実行)。全部 PASS なら 0。 */
  private def selftest(): Int =
    val m2 = VtSelfTest.run(println)
    val m3 = GridSelfTest.run(println)
    val m4 = RenderSelfTest.run(println)
    val m5 = ConfigSelfTest.run(println)
    val m6 = InputSelfTest.run(println)
    val m7 = SearchSelfTest.run(println)
    val m8 = KittySelfTest.run(println)
    val m9 = ParitySelfTest.run(println)
    val m17 = ReaderSelfTest.run(println)
    val m20 = ImeSelfTest.run(println)
    val m21 = PrimarySelfTest.run(println)
    val m22 = OpacitySelfTest.run(println)
    val m24 = SimdSelfTest.run(println)
    val m1 = ptySelftest() == 0
    if m1 && m2 && m3 && m4 && m5 && m6 && m7 && m8 && m9 && m17 && m20 && m21 && m22 && m24 then 0 else 1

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
