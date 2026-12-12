package fluorite.core

import fluorite.c.PtyC

/**
 * PTY 管理(M1)。posix_openpt/grantpt/unlockpt/ptsname_r でペアを作り、
 * slave 側で $SHELL(無ければ /bin/sh)を fork + setsid + TIOCSCTTY + dup2 + execve で起動する。
 * 単スレッド・poll ベース。unsafe な処理は fluorite.c.PtyC に閉じ込めてある。
 */
final class Pty:
  var masterFd: Int = -1
  var slaveName: String = ""
  var childPid: Int = -1
  private var exitCode: Int = -1 // -1: 未終了 / 未取得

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

  /** master へ全バイトを書く。戻り値は書いたバイト数、失敗時 -1。 */
  def write(bytes: Array[Byte]): Int =
    var off = 0
    var failed = false
    while off < bytes.length && !failed do
      val n = PtyC.writeFd(masterFd, bytes, off, bytes.length - off)
      if n > 0 then off += n
      else if n != PtyC.Retry then failed = true
    if failed then -1 else off

  /** master から読む。>0: バイト数 / 0: EOF(子が slave を閉じた) / -2: 再試行 / -1: エラー。 */
  def read(buf: Array[Byte]): Int = PtyC.readFd(masterFd, buf, buf.length)

  /** master と otherFd(負なら無視)を poll。ビット 1 = master、2 = otherFd。0 はタイムアウト、-1 はエラー。 */
  def poll(otherFd: Int, timeoutMs: Int): Int = PtyC.pollIn(masterFd, otherFd, timeoutMs)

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
    if masterFd >= 0 then
      PtyC.closeFd(masterFd): Unit
      masterFd = -1

object Pty:
  /**
   * 起動する argv。command も cwd も無ければ従来どおりシェル 1 つ。
   * それ以外は /bin/sh -c で「cwd へ移動 → exec」する(PATH 検索と chdir を sh に任せ、fork 後のコードは増やさない)。
   */
  private[core] def argvFor(shell: String, command: Seq[String], cwd: Option[String]): Array[String] =
    if command.isEmpty && cwd.isEmpty then Array(shell)
    else
      val prog = if command.isEmpty then Vector(shell) else command.toVector
      Array("/bin/sh", "-c", "if [ -n \"$0\" ]; then cd -- \"$0\" || exit 1; fi; exec \"$@\"", cwd.getOrElse("")) ++ prog

  /** 最小限の環境変数に、設定の [env] を重ねたもの(設定が優先。空文字の値は変数を消す)。 */
  def environment(shell: String, extra: Map[String, String]): Array[String] =
    val base = minimalEnv(shell).map { kv => val i = kv.indexOf('='); (kv.substring(0, i), kv.substring(i + 1)) }
    val merged = (base.toMap ++ extra).filter(_._2.nonEmpty)
    // 元の順序を保ち、新しいキーは後ろへ
    val order = base.map(_._1).distinct ++ extra.keys.toVector.sorted.filterNot(k => base.exists(_._1 == k))
    order.filter(merged.contains).map(k => s"$k=${merged(k)}").toArray

  /** 子プロセスに渡す最小限の環境変数。 */
  private[core] def minimalEnv(shell: String): Array[String] =
    val e = sys.env
    val b = Array.newBuilder[String]
    b += "TERM=xterm-256color"
    b += "COLORTERM=truecolor"
    b += s"SHELL=$shell"
    b += s"PATH=${e.getOrElse("PATH", "/usr/bin:/bin")}"
    for k <- Seq("HOME", "USER", "LOGNAME", "LANG", "PWD") do
      e.get(k).foreach(v => b += s"$k=$v")
    b.result()
