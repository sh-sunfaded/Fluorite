package fluorite.app

import fluorite.c.{PtyC, ReaderC}
import fluorite.core.Pty

/**
 * M17: C 側の PTY 読み取りスレッド(リング 1 MiB)の検査。
 *  1. seq 1 1500000(約 12 MiB、リングを何周もする)を、半端な大きさの配列で drain して 1 バイトずつ期待値と比べる。
 *     途中でメインスレッドを 300 ms 止め、リングが満杯になってスレッドが待つ(バックプレッシャ)ことも確かめる
 *  2. すぐ終わる子(true)で EOF が届く
 *  3. 出し続ける子(yes)の途中で止めて join できる
 *  4. 読み取りスレッドを使っていても、子が読まない間の書き込みは待たずに送信キューへ積まれ、書き込み可を待って全部届く
 */
object ReaderSelfTest:
  private def millis(): Long = System.nanoTime() / 1000000L

  /** 期待するストリーム("1\r\n2\r\n...")と突き合わせる。 */
  private final class SeqChecker:
    private var line = 1
    private var cur = "1\r\n".getBytes("US-ASCII")
    private var pos = 0
    var checked = 0L
    var mismatchAt = -1L
    def feed(buf: Array[Byte], n: Int): Unit =
      var i = 0
      while i < n && mismatchAt < 0 do
        if buf(i) != cur(pos) then mismatchAt = checked
        else
          pos += 1
          if pos == cur.length then
            line += 1
            cur = s"$line\r\n".getBytes("US-ASCII")
            pos = 0
          checked += 1
        i += 1
    def linesDone: Int = line - 1

  def run(log: String => Unit): Boolean =
    var failures = 0
    var cases = 0
    def check(name: String, ok: Boolean, detail: => String): Unit =
      cases += 1
      if !ok then
        failures += 1
        log(s"FAIL: M17 reader: $name: $detail")

    // 1. 正しさ + 折り返し + バックプレッシャ
    locally {
      val pty = new Pty
      pty.open(80, 24, Seq("seq", "1", "1500000"))
      val started = ReaderC.start(pty.masterFd)
      check("start", started, "fl_reader_start failed")
      if started then
        val checker = new SeqChecker
        val buf = new Array[Byte](7919)
        val deadline = millis() + 60000L
        var paused = false
        var eofSeen = false
        while !eofSeen && checker.mismatchAt < 0 && millis() < deadline do
          PtyC.pollIn(ReaderC.notifyFd, -1, 100): Unit
          var n = ReaderC.drain(buf)
          while n > 0 do
            checker.feed(buf, n)
            n = ReaderC.drain(buf)
          if !paused && checker.checked > (3L << 20) then
            paused = true
            Thread.sleep(300) // この間にリングが満杯になり、読み取りスレッドが待つ
          if ReaderC.eof && ReaderC.available == 0 then eofSeen = true
        val wakeups = ReaderC.wakeups
        val fullWaits = ReaderC.fullWaits
        val reads = ReaderC.reads
        pty.terminate()
        ReaderC.stop()
        pty.close()
        check("stream", checker.mismatchAt < 0, s"mismatch at byte ${checker.mismatchAt}")
        check("complete", checker.linesDone == 1500000 && eofSeen, s"lines=${checker.linesDone} eof=$eofSeen")
        check("backpressure", fullWaits > 0, s"ring never filled (full-waits=$fullWaits)")
        // io-gather: 通知は read の回数より少ない(何回かの read をまとめて 1 回起こす)
        check("gather", wakeups > 0 && wakeups < reads, s"wakeups=$wakeups reads=$reads")
        log(s"INFO: M17 reader: ${checker.checked} bytes, ${checker.linesDone} lines, reads=$reads wakeups=$wakeups full-waits=$fullWaits")
    }

    // 2. すぐ終わる子
    locally {
      val pty = new Pty
      pty.open(80, 24, Seq("true"))
      if ReaderC.start(pty.masterFd) then
        val t0 = millis()
        val buf = new Array[Byte](4096)
        while !(ReaderC.eof && ReaderC.available == 0) && millis() - t0 < 5000 do
          PtyC.pollIn(ReaderC.notifyFd, -1, 100): Unit
          ReaderC.drain(buf): Unit
        val eof = ReaderC.eof
        pty.terminate()
        ReaderC.stop()
        pty.close()
        check("eof", eof, "no EOF within 5 s")
      else check("start(2)", false, "fl_reader_start failed")
    }

    // 3. 出し続ける子の途中で止める(join が戻る)
    locally {
      val pty = new Pty
      pty.open(80, 24, Seq("yes"))
      if ReaderC.start(pty.masterFd) then
        val buf = new Array[Byte](65536)
        var got = 0L
        val t0 = millis()
        while got < (4L << 20) && millis() - t0 < 10000 do
          PtyC.pollIn(ReaderC.notifyFd, -1, 100): Unit
          got += math.max(0, ReaderC.drain(buf))
        pty.terminate()
        val t1 = millis()
        ReaderC.stop()
        val joinMs = millis() - t1
        pty.close()
        check("stop", got >= (4L << 20) && joinMs < 1000, s"got=$got join=${joinMs}ms")
        // 止めた後でもう一度始められる
        val again = new Pty
        again.open(80, 24, Seq("sh", "-c", "echo again"))
        val ok = ReaderC.start(again.masterFd)
        var text = ""
        val t2 = millis()
        while ok && !text.contains("again") && millis() - t2 < 5000 do
          PtyC.pollIn(ReaderC.notifyFd, -1, 100): Unit
          val n = ReaderC.drain(buf)
          if n > 0 then text += new String(buf, 0, n, "US-ASCII")
        again.terminate()
        if ok then ReaderC.stop()
        again.close()
        check("restart", ok && text.contains("again"), s"text='$text'")
      else check("start(3)", false, "fl_reader_start failed")
    }

    // 4. 読み取りスレッドと待たない書き込みの同居: 子が読まない間に書いた分は送信キューに積まれ、
    //    Gui のループと同じく notifyFd と master の書き込み可を一緒に待って掃き出せば、全部届く
    locally {
      val pty = new Pty
      pty.open(80, 24, Seq("sh", "-c", "sleep 0.3; head -c 300000 >/dev/null; echo WRITE-DONE"))
      if ReaderC.start(pty.masterFd) then
        val line = ("x" * 99 + "\n").getBytes("US-ASCII")
        val chunk = Array.concat(Seq.fill(3000)(line)*)
        val t0 = millis()
        val accepted = pty.write(chunk)
        val writeMs = millis() - t0
        val queued = pty.pendingBytes
        val buf = new Array[Byte](65536)
        var tail = ""
        while !tail.contains("WRITE-DONE") && millis() - t0 < 15000 do
          val ready = PtyC.pollIo(ReaderC.notifyFd, -1, pty.writeWaitFd, 100)
          if (ready & 4) != 0 then pty.flush(): Unit
          var n = ReaderC.drain(buf)
          while n > 0 do
            tail = (tail + new String(buf, 0, n, "US-ASCII")).takeRight(64)
            n = ReaderC.drain(buf)
        val left = pty.pendingBytes
        pty.terminate()
        ReaderC.stop()
        pty.close()
        check("write-queue", accepted == chunk.length && queued > 0 && writeMs < 100, s"accepted=$accepted queued=$queued write=${writeMs}ms")
        check("write-drain", tail.contains("WRITE-DONE") && left == 0, s"done=${tail.contains("WRITE-DONE")} left=$left")
      else check("start(4)", false, "fl_reader_start failed")
    }

    if failures == 0 then log(s"PASS: M17 reader: $cases cases")
    else log(s"FAIL: M17 reader: $failures failure(s), $cases cases")
    failures == 0
