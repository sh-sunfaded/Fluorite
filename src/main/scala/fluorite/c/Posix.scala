package fluorite.c

import scala.scalanative.unsafe.*

/** pollfd 構造体(struct pollfd { int fd; short events; short revents; })。 */
type PollFd = CStruct3[CInt, CShort, CShort]

/** winsize 構造体(ws_row, ws_col, ws_xpixel, ws_ypixel)。 */
type Winsize = CStruct4[CUnsignedShort, CUnsignedShort, CUnsignedShort, CUnsignedShort]

/** POSIX の Cブリッジ。unsafe はこのパッケージに閉じ込める。 */
@extern
object Posix:
  def write(fd: CInt, buf: CVoidPtr, count: CSize): CSSize = extern
  def read(fd: CInt, buf: CVoidPtr, count: CSize): CSSize = extern
  def close(fd: CInt): CInt = extern

  // PTY
  def posix_openpt(flags: CInt): CInt = extern
  def grantpt(fd: CInt): CInt = extern
  def unlockpt(fd: CInt): CInt = extern
  def ptsname_r(fd: CInt, buf: CString, len: CSize): CInt = extern

  // プロセス
  def fork(): CInt = extern
  def setsid(): CInt = extern
  def execve(path: CString, argv: Ptr[CString], envp: Ptr[CString]): CInt = extern
  def waitpid(pid: CInt, status: Ptr[CInt], options: CInt): CInt = extern
  def kill(pid: CInt, sig: CInt): CInt = extern
  def _exit(code: CInt): Unit = extern

  // fd / ioctl / poll
  /**
   * 可変長引数(CVarArg)は値ではなく CVarArg の箱へのポインタとして渡ってしまう(fcntl と TIOCSCTTY で確認)。
   * そのため可変長の第 3 引数(mode)は使わず、必要になったら固定引数のバインディングを足す。
   */
  def open(path: CString, flags: CInt): CInt = extern
  def dup2(oldfd: CInt, newfd: CInt): CInt = extern
  /** ioctl の第 3 引数がポインタのとき用(可変長引数を介さず、同じ C 関数を固定引数として呼ぶ)。 */
  @name("ioctl")
  def ioctlPtr(fd: CInt, request: CUnsignedLongInt, arg: Ptr[Byte]): CInt = extern
  def poll(fds: Ptr[PollFd], nfds: CUnsignedLongInt, timeout: CInt): CInt = extern
  /** fcntl の第 3 引数が int のとき用。可変長引数(CVarArg)で渡すと値が正しく渡らなかったため、ioctlPtr と同じく固定引数で呼ぶ。 */
  @name("fcntl")
  def fcntlInt(fd: CInt, cmd: CInt, arg: CInt): CInt = extern

  // termios(構造体は不透明バッファとして扱う。Linux の sizeof(struct termios) = 60)
