package fluorite.core

/**
 * PTY へ書き切れなかったバイト列の送信キュー(FIFO)。データは array の [offset, offset + size) に連続して置く。
 * 先頭から consume で消費し、末尾へ push で足す。空になったら先頭へ戻し、大きく伸びた配列は手放す。
 * スレッドは使わない(Gui のループが poll の POLLOUT を見て掃き出す)。
 */
final class WriteQueue:
  private var buf = new Array[Byte](0)
  private var head = 0
  private var len = 0

  def size: Int = len
  def isEmpty: Boolean = len == 0
  def nonEmpty: Boolean = len != 0
  /** 掃き出し用: 未送信のデータは array(offset until offset + size)。 */
  def array: Array[Byte] = buf
  def offset: Int = head

  /** bytes(off until off + n)を末尾へ足す。 */
  def push(bytes: Array[Byte], off: Int, n: Int): Unit =
    require(off >= 0 && n >= 0 && off + n <= bytes.length)
    if n > 0 then
      if head + len + n > buf.length then
        if len + n <= buf.length then
          // 前に詰めれば入る
          System.arraycopy(buf, head, buf, 0, len)
        else
          val nb = new Array[Byte](math.max(len + n, math.max(4096, buf.length * 2)))
          System.arraycopy(buf, head, nb, 0, len)
          buf = nb
        head = 0
      System.arraycopy(bytes, off, buf, head + len, n)
      len += n

  /** 先頭から n バイトを送信済みとして捨てる。 */
  def consume(n: Int): Unit =
    require(n >= 0 && n <= len)
    head += n
    len -= n
    if len == 0 then
      head = 0
      if buf.length > WriteQueue.KeepBytes then buf = new Array[Byte](0)

  def clear(): Unit =
    head = 0
    len = 0
    if buf.length > WriteQueue.KeepBytes then buf = new Array[Byte](0)

object WriteQueue:
  /** 空になった時に手元に残す配列の大きさの上限(大きな貼り付けのあとのメモリを返す)。 */
  final val KeepBytes = 64 * 1024
