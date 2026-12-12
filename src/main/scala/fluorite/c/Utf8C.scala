package fluorite.c

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/**
 * 一括 UTF-8 デコード(M12)。実装は c/ の fluorite_utf8.cpp(simdutf をベンダリング)。
 * 公開 API は Array だけ(unsafe な型は外に出さない)。
 */
@extern
private object Utf8Native:
  def fl_utf8_decode(src: Ptr[Byte], len: CSize, dst: Ptr[Int]): CUnsignedLongInt = extern

object Utf8C:
  /** 最後の decode が消費したバイト数。 */
  var consumed = 0

  /**
   * src[off, off + len) の ESC(0x1b)の手前までをコードポイントにして dst の先頭から書く(dst.length >= len が必要)。
   * 不正なバイトは maximal subpart ごとに U+FFFD 1 個。末尾の「有効だが途中で切れた」シーケンスは消費しない。
   * 書いたコードポイント数を返し、消費したバイト数は `consumed`。
   */
  def decode(src: Array[Byte], off: Int, len: Int, dst: Array[Int]): Int =
    require(off >= 0 && len >= 0 && off + len <= src.length && dst.length >= len)
    if len == 0 then
      consumed = 0
      0
    else
      val r = Utf8Native.fl_utf8_decode(src.at(off), len.toCSize, dst.at(0))
      consumed = (r >> 32).toInt
      (r & 0xffffffffL.toULong).toInt
