package fluorite.core

/**
 * PTY 管理。M1 で本実装。
 * 方針: posix_openpt/grantpt/unlockpt/ptsname でペアを作り、posix_spawn でシェルを slave 側に起動。
 * termios 設定、TIOCSWINSZ でのリサイズ通知、プロセス終了検出も M1。
 */
final class Pty:
  var masterFd: Int = -1
  var slaveName: String = ""

  def open(cols: Int, rows: Int): Unit =
    // M1: fluorite.c.Posix 経由で posix_openpt 等を叩く
    ()

  def write(bytes: Array[Byte]): Int = -1 // M1

  def read(buf: Array[Byte]): Int = -1 // M1

  def resize(cols: Int, rows: Int): Unit = () // M1: TIOCSWINSZ

  def close(): Unit = () // M1
