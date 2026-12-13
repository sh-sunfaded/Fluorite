package fluorite.c

import scala.scalanative.unsafe.*

@extern
private[c] object ReaderX:
  def fl_reader_start(fd: CInt): CInt = extern
  def fl_reader_notify_fd(): CInt = extern
  def fl_reader_available(): CLongLong = extern
  def fl_reader_drain(buf: Ptr[Byte], cap: CInt): CInt = extern
  def fl_reader_eof(): CInt = extern
  def fl_reader_stop(): Unit = extern
  def fl_reader_wakeups(): CLongLong = extern
  def fl_reader_full_waits(): CLongLong = extern
  def fl_reader_reads(): CLongLong = extern
  def fl_reader_wait_more(lowerNs: CLongLong): CInt = extern

/**
 * M17: PTY の読み取りスレッド(C 側、c/fluorite_reader.cpp)。スレッドは C の中で作り、Scala のオブジェクトには触れない。
 * メインスレッドは notifyFd を poll し、drain でリング(1 MiB)から自分の配列へ写すだけ。
 */
object ReaderC:
  import ReaderX.*

  /** master fd の読み取りスレッドを始める。false なら従来どおりメインスレッドで読む。 */
  def start(masterFd: Int): Boolean = fl_reader_start(masterFd) != 0
  /** リングにデータが入った(または EOF)時に読めるようになる fd。 */
  def notifyFd: Int = fl_reader_notify_fd()
  /** リングに溜まっているバイト数。 */
  def available: Long = fl_reader_available()
  /** リングから buf へ写す(最大 buf.length)。写したバイト数。 */
  def drain(buf: Array[Byte]): Int = if buf.length == 0 then 0 else fl_reader_drain(buf.at(0), buf.length)
  /** 子が slave を閉じた(読み取りスレッドは終わった)。残りは drain で取り出せる。 */
  def eof: Boolean = fl_reader_eof() != 0
  /** スレッドを止めて join する。master fd はこの後で閉じる。 */
  def stop(): Unit = fl_reader_stop()
  /** 続きが lowerNs 以内に届くか待つ(foot の delayed-render の下限)。届いたら(または EOF)true。 */
  def waitMore(lowerNs: Long): Boolean = fl_reader_wait_more(lowerNs) != 0
  def wakeups: Long = fl_reader_wakeups()
  def fullWaits: Long = fl_reader_full_waits()
  def reads: Long = fl_reader_reads()
