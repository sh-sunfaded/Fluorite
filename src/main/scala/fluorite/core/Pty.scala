package fluorite.core

import fluorite.c.PtyC

/**
 * PTY 管理(M1)。posix_openpt/grantpt/unlockpt/ptsname_r でペアを作り、
 * slave 側で $SHELL(無ければ /bin/sh)を fork + setsid + TIOCSCTTY + dup2 + execve で起動する。
 * 単スレッド・poll ベース。unsafe な処理は fluorite.c.PtyC に閉じ込めてある。
 *
 * master は O_NONBLOCK。書き込みは待たない: カーネルのバッファに入りきらなかった分は送信キュー(WriteQueue)に積み、
 * poll が書き込み可(ビット 4)を返した時に flush で掃き出す。子が標準入力を読まない間に大きな貼り付けや応答を送っても、
 * GUI のループが止まらず、子の出力を読み続けられる(書き込み待ちと読み取り待ちのデッドロックを起こさない)。
 */
final class Pty:
  var masterFd: Int = -1
  var slaveName: String = ""
  var childPid: Int = -1
  private var exitCode: Int = -1 // -1: 未終了 / 未取得
  private val outQ = new WriteQueue

  /**
   * PTY を作ってシェルを起動する。失敗時は IOException。
   * command が空でなければシェルの代わりにそれを実行し(PATH を探す)、cwd があればそこへ移ってから実行する。
   */
  def open(cols: Int, rows: Int, command: Seq[String] = Nil, cwd: Option[String] = None, env: Map[String, String] = Map.empty): Unit =
    require(cols > 0 && rows > 0)
    val m = PtyC.openMaster()
    if m < 0 then throw new java.io.IOException("posix_openpt/grantpt/unlockpt failed")
    masterFd = m
    slaveName = PtyC.slaveName(m)
    if slaveName.isEmpty then
      close()
      throw new java.io.IOException("ptsname_r failed")
    PtyC.setWinsize(m, cols, rows)
    val shell = sys.env.get("SHELL").filter(_.nonEmpty).getOrElse("/bin/sh")
    val argv = Pty.argvFor(shell, command, cwd)
    val pid = PtyC.spawn(m, slaveName, argv, Pty.environment(shell, env))
    if pid < 0 then
      close()
      throw new java.io.IOException("fork failed")
    childPid = pid
    if PtyC.setNonBlocking(m) < 0 then
      terminate()
      close()
      throw new java.io.IOException("fcntl(O_NONBLOCK) failed")

  /** 送信キューに残っている(まだ子へ渡せていない)バイト数。 */
  def pendingBytes: Int = outQ.size

  /**
   * master へ書く。待たない: 今書けた分の残りは送信キューへ積み、順序を保って後で flush が送る。
   * 戻り値は受け付けたバイト数(= bytes.length)、Pty.Overflow(キューが上限を超えるので受け付けなかった)、
   * -1(書き込みエラー。子が終了したなど。キューは捨てる)。
   */
  def write(bytes: Array[Byte]): Int =
    if masterFd < 0 then -1
    else if bytes.isEmpty then 0
    else if outQ.size.toLong + bytes.length > Pty.MaxPending then Pty.Overflow
    else if outQ.nonEmpty then
      outQ.push(bytes, 0, bytes.length)
      bytes.length
    else
      var off = 0
      var stop = false
      while off < bytes.length && !stop do
        val n = PtyC.writeFd(masterFd, bytes, off, bytes.length - off)
        if n > 0 then off += n
        else if n == PtyC.Retry then stop = true // カーネルのバッファが満杯(EAGAIN)。残りはキューへ
        else
          outQ.clear()
          return -1
      if off < bytes.length then outQ.push(bytes, off, bytes.length - off)
      bytes.length

  /**
   * 送信キューを、書ける限り掃き出す(待たない)。戻り値は残りのバイト数、書き込みエラー時は -1(キューは捨てる)。
   * poll がビット 4(書き込み可)を返した時に呼ぶ。キューが空なら何もしない(システムコールも呼ばない)。
   */
  def flush(): Int =
    var stop = false
    while outQ.nonEmpty && !stop do
      val n = PtyC.writeFd(masterFd, outQ.array, outQ.offset, outQ.size)
      if n > 0 then outQ.consume(n)
      else if n == PtyC.Retry then stop = true
      else
        outQ.clear()
        return -1
    outQ.size

  /** master から読む。>0: バイト数 / 0: EOF(子が slave を閉じた) / -2: 再試行 / -1: エラー。 */
  def read(buf: Array[Byte]): Int = PtyC.readFd(masterFd, buf, buf.length)

  /**
   * master と otherFd(負なら無視)を poll。ビット 1 = master が読める、2 = otherFd、
   * 4 = 送信キューがあり master へ書ける(flush を呼ぶ)。0 はタイムアウト、-1 はエラー。
   */
  def poll(otherFd: Int, timeoutMs: Int): Int = PtyC.pollIo(masterFd, otherFd, writeWaitFd, timeoutMs)

  /** 送信キューがある間は master fd(書き込み可を待つ fd)、無ければ -1。読み取りスレッドを使う時に PtyC.pollIo へ渡す。 */
  def writeWaitFd: Int = if outQ.nonEmpty then masterFd else -1

  def resize(cols: Int, rows: Int): Unit =
    if masterFd >= 0 then PtyC.setWinsize(masterFd, cols, rows): Unit

  /** 子が終了していれば終了コード(シグナル死は 128+sig)、実行中なら -1。 */
  def tryReap(): Int =
    if exitCode < 0 && childPid > 0 then
      val r = PtyC.waitNoHang(childPid)
      if r >= 0 then exitCode = r
      else if r == -2 then exitCode = 0 // 既に回収済み等。これ以上待たない
    exitCode

  /** 終了を最大 timeoutMs 待つ。終了していれば終了コード、まだなら -1。 */
  def waitExit(timeoutMs: Int): Int =
    var waited = 0
    var r = tryReap()
    while r < 0 && waited < timeoutMs do
      Thread.sleep(10)
      waited += 10
      r = tryReap()
    r

  /** SIGHUP → 猶予後に SIGKILL で子を止めて回収する。 */
  def terminate(): Unit =
    if childPid > 0 && tryReap() < 0 then
      PtyC.kill(childPid, PtyC.SIGHUP): Unit
      if waitExit(500) < 0 then
        PtyC.kill(childPid, PtyC.SIGKILL): Unit
        waitExit(500): Unit

  def close(): Unit =
    outQ.clear()
    if masterFd >= 0 then
      PtyC.closeFd(masterFd): Unit
      masterFd = -1

object Pty:
  /** 送信キューの上限(バイト)。子が読まないまま貼り付けや応答が溜まり続けても、メモリを使い切らない。 */
  final val MaxPending: Int = 16 * 1024 * 1024
  /** write の戻り値: キューが上限を超えるため受け付けなかった。 */
  final val Overflow: Int = -3

  /**
   * 起動する argv。command も cwd も無ければ従来どおりシェル 1 つ。
   * それ以外は /bin/sh -c で「cwd へ移動 → exec」する(PATH 検索と chdir を sh に任せ、fork 後のコードは増やさない)。
   */
  private[core] def argvFor(shell: String, command: Seq[String], cwd: Option[String]): Array[String] =
    if command.isEmpty && cwd.isEmpty then Array(shell)
    else
      val prog = if command.isEmpty then Vector(shell) else command.toVector
      Array("/bin/sh", "-c", "if [ -n \"$0\" ]; then cd -- \"$0\" || exit 1; fi; exec \"$@\"", cwd.getOrElse("")) ++ prog

  /**
   * 子プロセスに渡す環境変数: 親(Fluorite 自身)の環境をそのまま引き継ぎ、端末として決まっている値で上書きし、
   * 設定の [env] を重ねたもの(設定が優先。空文字の値は変数を消す)。
   * WAYLAND_DISPLAY / DISPLAY / SSH_AUTH_SOCK / XDG_RUNTIME_DIR / DBUS_SESSION_BUS_ADDRESS などはここで子へ渡る。
   * 順序は、上書きする 3 つ(TERM / COLORTERM / SHELL)→ 親から引き継いだもの(名前順)→ [env] で増えたもの(名前順)。
   */
  def environment(shell: String, extra: Map[String, String], parent: Map[String, String] = sys.env): Array[String] =
    val base = baseEnv(shell, parent)
    val merged = (base.toMap ++ extra).filter(_._2.nonEmpty)
    val baseKeys = base.map(_._1)
    val baseSet = baseKeys.toSet
    val order = baseKeys ++ extra.keys.toVector.sorted.filterNot(baseSet.contains)
    order.filter(merged.contains).map(k => s"$k=${merged(k)}").toArray

  /** 子へ渡さない変数。起動通知のトークンは Fluorite 自身のためのもので、子が使うと別のウィンドウの起動扱いになる。
   * LINES / COLUMNS は親の端末の大きさで、子の端末の大きさとは合わない(大きさは TIOCSWINSZ で伝える)。 */
  val Dropped: Set[String] = Set("DESKTOP_STARTUP_ID", "XDG_ACTIVATION_TOKEN", "LINES", "COLUMNS")

  /** 設定の [env] を重ねる前の環境(キーと値の組、順序つき)。 */
  private[core] def baseEnv(shell: String, parent: Map[String, String]): Vector[(String, String)] =
    val fixed = Vector("TERM" -> "xterm-256color", "COLORTERM" -> "truecolor", "SHELL" -> shell)
    val fixedKeys = fixed.map(_._1).toSet
    val inherited = parent.iterator
      .filter((k, v) => k.nonEmpty && v.nonEmpty && !k.contains('=') && !fixedKeys.contains(k) && !Dropped.contains(k))
      .toVector
      .sortBy(_._1)
    val path = if parent.get("PATH").exists(_.nonEmpty) then Vector.empty else Vector("PATH" -> "/usr/bin:/bin")
    (fixed ++ inherited ++ path)
