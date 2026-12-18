package fluorite.c

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/**
 * simd_sn の整数/byte Batch カーネル(M24 で Fluorite 側に追加。resources/scala-native/simd/intk.c)の範囲検査つき入口。
 * 配列を引数に取り、unsafe は c/ 層のここに閉じ込める。カーネルは非整列でも動く(Scala の配列は 32B 整列でないため)。
 */
object SimdC:
  private def check(len: Int, from: Int, n: Int, what: String): Unit =
    if from < 0 || n < 0 || from > len - n then throw new ArrayIndexOutOfBoundsException(s"$what [$from, ${from + n}) of $len")

  /** bytes[from, until) の先頭から続く印字可能な ASCII(0x20-0x7E)の長さ。 */
  def asciiRun(bytes: Array[Byte], from: Int, until: Int): Int =
    val n = until - from
    if n <= 0 then 0
    else
      check(bytes.length, from, n, "bytes")
      simd.IntKernels.simdsn_u8_ascii_run(bytes.at(from), n)

  /** a[0, n) と b[0, n) で最初に違う位置(全部同じなら n)。 */
  def mismatch(a: Array[Int], b: Array[Int], n: Int): Int =
    if n <= 0 then 0
    else
      check(a.length, 0, n, "a"); check(b.length, 0, n, "b")
      simd.IntKernels.simdsn_u32_mismatch(a.at(0).asInstanceOf[Ptr[CUnsignedInt]], b.at(0).asInstanceOf[Ptr[CUnsignedInt]], n)

  /** dst[from, from + n) を v で埋める。 */
  def fill(dst: Array[Int], from: Int, n: Int, v: Int): Unit =
    if n > 0 then
      check(dst.length, from, n, "dst")
      simd.IntKernels.simdsn_u32_fill(v.toUInt, dst.at(from).asInstanceOf[Ptr[CUnsignedInt]], n)
