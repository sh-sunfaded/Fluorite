package fluorite.c

import scala.scalanative.libc.{errno, stdlib}
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/**
 * PTY / プロセス / poll の安全な薄いラッパ。公開 API は Int / String / Array[Byte] のみで、
 * unsafe な型は外に出さない(fluorite.core / fluorite.app は純 Scala のまま使える)。
 *
 * 定数は Linux x86_64 で実測した値(C ヘッダと突き合わせ済み)。
 */
object PtyC:
  private val O_RDWR = 2
  private val O_NOCTTY = 0x100
  private val TIOCSWINSZ = 0x5414L // 注意: 0x5413 は TIOCGWINSZ
  private val TIOCSCTTY = 0x540eL
  private val POLLIN: Short = 0x1
  private val POLLOUT: Short = 0x4
  private val POLLERR: Short = 0x8
  private val POLLHUP: Short = 0x10
  private val EIO = 5
  private val EINTR = 4
  private val EAGAIN = 11
  private val WNOHANG = 1
  private val F_GETFL = 3
  private val F_SETFL = 4
  private val O_NONBLOCK = 0x800

  /** read/write の戻り値: データ無しで再試行すべき場合(EINTR/EAGAIN)。 */
  val Retry: Int = -2

  /** master 側を開く(posix_openpt + grantpt + unlockpt)。失敗時 -1。 */
  def openMaster(): Int =
    val fd = Posix.posix_openpt(O_RDWR | O_NOCTTY)
    if fd < 0 then -1
    else if Posix.grantpt(fd) != 0 || Posix.unlockpt(fd) != 0 then
      Posix.close(fd)
      -1
    else fd

  /** slave 側のデバイス名(例 /dev/pts/3)。失敗時は空文字列。 */
  def slaveName(master: Int): String =
    val buf = stackalloc[Byte](256)
    if Posix.ptsname_r(master, buf, 256.toUSize) != 0 then "" else fromCString(buf)

  def setWinsize(fd: Int, cols: Int, rows: Int): Int =
    // winsize は 4 つの unsigned short(ws_row, ws_col, ws_xpixel, ws_ypixel)。可変長引数にはバッファのポインタをそのまま渡す
    val ws = stackalloc[CUnsignedShort](4)
    ws(0) = rows.toUShort
    ws(1) = cols.toUShort
    ws(2) = 0.toUShort
    ws(3) = 0.toUShort
    Posix.ioctlPtr(fd, TIOCSWINSZ.toUSize, ws.asInstanceOf[Ptr[Byte]])

  /**
   * slave 側でプログラムを起動する(fork + setsid + TIOCSCTTY + dup2 + execve)。
   * 親では子の pid、失敗時は -1 を返す。argv/envp は fork 前に確保し、子では確保しない。
   */
  def spawn(master: Int, slave: String, argv: Array[String], envp: Array[String]): Int =
    Zone { (z: Zone) ?=>
      val slavePath = toCString(slave)(using z)
      val argvPtr = alloc[CString](argv.length + 1)(using z)
      var i = 0
      while i < argv.length do
        argvPtr(i) = toCString(argv(i))(using z)
        i += 1
      argvPtr(argv.length) = null
      val envpPtr = alloc[CString](envp.length + 1)(using z)
      i = 0
      while i < envp.length do
        envpPtr(i) = toCString(envp(i))(using z)
        i += 1
      envpPtr(envp.length) = null

      val pid = Posix.fork()
      if pid == 0 then
        // 子プロセス: 新セッション → slave を制御端末にして 0/1/2 へ
        Posix.setsid()
        val sfd = Posix.open(slavePath, O_RDWR)
        if sfd < 0 then Posix._exit(126)
        // 第 3 引数は 0(奪い取らない)。可変長引数(CVarArg)で 0 を渡すと CVarArg の箱へのポインタが渡るため、
        // 固定引数の ioctlPtr に null を渡して 0 にする。
        Posix.ioctlPtr(sfd, TIOCSCTTY.toUSize, null)
        Posix.dup2(sfd, 0)
        Posix.dup2(sfd, 1)
        Posix.dup2(sfd, 2)
        if sfd > 2 then Posix.close(sfd)
        Posix.close(master)
        Posix.execve(argvPtr(0), argvPtr, envpPtr)
        Posix._exit(127)
      pid
    }

  /**
   * コマンドを、終了を待たない別プロセスとして起動する(xdg-open でブラウザを開くなど)。
   * `sh -c '"$@" </dev/null >/dev/null 2>&1 &'` を fork/exec して、その sh だけを回収する(sh は即終了し、
   * 本体は init の子になるのでゾンビも残らない)。スレッドは使わない。起動できなくても false にはならない(sh までは起動した)。
   */
  def runDetached(command: Array[String], envp: Array[String]): Boolean =
    if command.isEmpty then false
    else
      val argv = Array("/bin/sh", "-c", "\"$@\" </dev/null >/dev/null 2>&1 &", "sh") ++ command
      Zone { (z: Zone) ?=>
        val argvPtr = alloc[CString](argv.length + 1)(using z)
        var i = 0
        while i < argv.length do
          argvPtr(i) = toCString(argv(i))(using z)
          i += 1
        argvPtr(argv.length) = null
        val envpPtr = alloc[CString](envp.length + 1)(using z)
        i = 0
        while i < envp.length do
          envpPtr(i) = toCString(envp(i))(using z)
          i += 1
        envpPtr(envp.length) = null
        val pid = Posix.fork()
        if pid == 0 then
          Posix.execve(argvPtr(0), argvPtr, envpPtr): Unit
          Posix._exit(127)
        if pid < 0 then false
        else
          val st = stackalloc[CInt]()
          Posix.waitpid(pid, st, 0): Unit
          true
      }

  /** 読み取り。>0: バイト数 / 0: EOF(EIO 含む) / Retry: 再試行 / -1: エラー。 */
  def readFd(fd: Int, buf: Array[Byte], len: Int): Int =
    if len <= 0 || len > buf.length then -1
    else
      val n = Posix.read(fd, buf.at(0), len.toUSize)
      if n >= 0 then n.toInt
      else
        val e = errno.errno
        if e == EIO then 0
        else if e == EINTR || e == EAGAIN then Retry
        else -1

  /** 書き込み(部分書き込みは呼び出し側でループ)。>=0: 書けたバイト数 / Retry / -1。 */
  def writeFd(fd: Int, buf: Array[Byte], off: Int, len: Int): Int =
    if len <= 0 then 0
    else if off < 0 || off + len > buf.length then -1
    else
      val n = Posix.write(fd, buf.at(off), len.toUSize)
      if n >= 0 then n.toInt
      else
        val e = errno.errno
        if e == EINTR || e == EAGAIN then Retry else -1

  def closeFd(fd: Int): Int = Posix.close(fd)

  /** fd を O_NONBLOCK にする(read / write が待たずに Retry を返すようになる)。失敗時 -1。 */
  def setNonBlocking(fd: Int): Int =
    val fl = Posix.fcntlInt(fd, F_GETFL, 0)
    if fl < 0 then -1 else Posix.fcntlInt(fd, F_SETFL, fl | O_NONBLOCK)

  /**
   * fdA と fdB の読み取り可否を poll する(負の fd は無視される)。
   * 戻り値のビット: 1 = fdA が読める(HUP/ERR 含む), 2 = fdB が読める。0 = タイムアウト, -1 = エラー。
   */
  def pollIn(fdA: Int, fdB: Int, timeoutMs: Int): Int = pollIo(fdA, fdB, -1, timeoutMs)

  /**
   * pollIn に加えて、fdW(負なら無視)の書き込み可否も待つ。戻り値のビット 4 = fdW へ書ける、または fdW が HUP/ERR
   * (送信キューを掃き出す。エラーなら flush がキューを捨てる)。fdW は fdA と同じ fd でもよい。
   */
  def pollIo(fdA: Int, fdB: Int, fdW: Int, timeoutMs: Int): Int =
    val fds = stackalloc[PollFd](3)
    val a = fds
    val b = fds + 1
    val w = fds + 2
    a._1 = fdA
    a._2 = POLLIN
    a._3 = 0.toShort
    b._1 = fdB
    b._2 = POLLIN
    b._3 = 0.toShort
    w._1 = fdW
    w._2 = POLLOUT
    w._3 = 0.toShort
    val r = Posix.poll(fds, 3.toUSize, timeoutMs)
    if r < 0 then (if errno.errno == EINTR then 0 else -1)
    else
      val mask = (POLLIN | POLLERR | POLLHUP).toShort
      var out = 0
      if (a._3 & mask) != 0 then out |= 1
      if (b._3 & mask) != 0 then out |= 2
      if (w._3 & (POLLOUT | POLLERR | POLLHUP).toShort) != 0 then out |= 4
      out

  /** 子の終了を非ブロッキングで確認。-1: まだ実行中 / -2: waitpid エラー / >=0: 終了コード(シグナル死は 128+sig)。 */
  def waitNoHang(pid: Int): Int =
    val st = stackalloc[CInt]()
    val r = Posix.waitpid(pid, st, WNOHANG)
    if r == 0 then -1
    else if r < 0 then -2
    else
      val s = !st
      if (s & 0x7f) == 0 then (s >> 8) & 0xff else 128 + (s & 0x7f)

  def kill(pid: Int, sig: Int): Int = Posix.kill(pid, sig)
  val SIGHUP: Int = 1
  val SIGKILL: Int = 9
