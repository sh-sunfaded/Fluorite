package fluorite.core

import fluorite.c.SimdC

import scala.collection.mutable.ArrayBuffer

/**
 * M24 のテスト: 整数/byte の simd カーネル(simdsn_u8_ascii_run / u32_mismatch / u32_fill)。
 * スカラーの参照実装と、既知入力・境界長(0/1/31/32/33 とその前後)・非整列の開始位置・前後の番兵の無傷を比べる。
 */
object SimdSelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  private val Lens = Array(0, 1, 2, 7, 8, 9, 15, 16, 17, 31, 32, 33, 63, 64, 65, 100, 257)

  private def refRun(a: Array[Byte], from: Int, until: Int): Int =
    var j = from
    while j < until && { val c = a(j); c >= 0x20 && c < 0x7f } do j += 1
    j - from

  private def refMismatch(a: Array[Int], b: Array[Int], n: Int): Int =
    var i = 0
    while i < n && a(i) == b(i) do i += 1
    i

  private def cases(): Unit =
    test("ascii_run: empty and all-printable runs of every boundary length, at unaligned starts") {
      for n <- Lens; off <- 0 until 5 do
        val a = Array.fill[Byte](off + n + 3)('a'.toByte)
        eq(s"n=$n off=$off", SimdC.asciiRun(a, off, off + n), n)
    }
    test("ascii_run: a stop byte at every position of every boundary length") {
      val stops = Array[Int](0x00, 0x0a, 0x1b, 0x1f, 0x7f, 0x80, 0xc3, 0xff)
      for n <- Lens if n > 0; off <- Array(0, 1, 3); at <- 0 until n; s <- stops do
        val a = Array.fill[Byte](off + n + 2)('x'.toByte)
        a(off + at) = s.toByte
        eq(s"n=$n off=$off at=$at stop=$s", SimdC.asciiRun(a, off, off + n), at)
    }
    test("ascii_run: the printable range ends are 0x20 and 0x7e, and a stop past `until` is not seen") {
      val a = Array[Byte](0x20, 0x7e, 0x21, 0x7d, 0x7f, 0x20)
      eq("ends", SimdC.asciiRun(a, 0, 6), 4)
      val b = Array.fill[Byte](70)(0x41)
      b(40) = 0x0a
      eq("until before the stop", SimdC.asciiRun(b, 0, 40), 40)
      eq("until at the stop", SimdC.asciiRun(b, 0, 41), 40)
    }
    test("ascii_run: random bytes match the scalar reference") {
      val rnd = new java.util.Random(24)
      for _ <- 0 until 2000 do
        val n = rnd.nextInt(130)
        val off = rnd.nextInt(4)
        val a = new Array[Byte](off + n)
        var i = 0
        while i < a.length do
          a(i) = if rnd.nextInt(40) == 0 then rnd.nextInt(256).toByte else (0x20 + rnd.nextInt(0x5f)).toByte
          i += 1
        eq(s"n=$n off=$off", SimdC.asciiRun(a, off, off + n), refRun(a, off, off + n))
    }
    test("ascii_run: out-of-range arguments throw") {
      var threw = false
      try SimdC.asciiRun(new Array[Byte](4), 2, 9)
      catch case _: ArrayIndexOutOfBoundsException => threw = true
      yes("threw", threw)
    }
    test("mismatch: equal arrays give n; a difference at every position of every boundary length") {
      for n <- Lens do
        val a = Array.tabulate(n + 1)(i => i * 7 + 1)
        val b = a.clone()
        eq(s"equal n=$n", SimdC.mismatch(a, b, n), n)
        for at <- 0 until n do
          val c = a.clone()
          c(at) ^= 1 << (at % 31)
          eq(s"n=$n at=$at", SimdC.mismatch(a, c, n), at)
    }
    test("mismatch: a difference past n is not seen, and the first of several differences wins") {
      val a = new Array[Int](100)
      val b = new Array[Int](100)
      b(50) = 1
      b(70) = 1
      eq("past n", SimdC.mismatch(a, b, 50), 50)
      eq("first", SimdC.mismatch(a, b, 100), 50)
      b(0) = -1
      eq("negative values at 0", SimdC.mismatch(a, b, 100), 0)
    }
    test("mismatch: random arrays match the scalar reference") {
      val rnd = new java.util.Random(25)
      for _ <- 0 until 2000 do
        val n = rnd.nextInt(130)
        val a = Array.fill(n)(rnd.nextInt())
        val b = a.clone()
        if n > 0 && rnd.nextBoolean() then b(rnd.nextInt(n)) = rnd.nextInt()
        eq(s"n=$n", SimdC.mismatch(a, b, n), refMismatch(a, b, n))
    }
    test("fill: every boundary length and start leaves the sentinels around the range untouched") {
      val sentinel = 0x5a5a5a5a
      for n <- Lens; off <- 0 until 9 do
        val a = Array.fill(off + n + 9)(sentinel)
        SimdC.fill(a, off, n, 0xdeadbeef)
        var i = 0
        while i < a.length do
          val expected = if i >= off && i < off + n then 0xdeadbeef else sentinel
          if a(i) != expected then throw new Fail(s"n=$n off=$off i=$i: expected <$expected> but got <${a(i)}>")
          i += 1
    }
    test("fill: zero, negative one and length 0") {
      val a = Array.fill(40)(7)
      SimdC.fill(a, 3, 0, 9)
      eq("len 0 leaves all", a.count(_ == 7), 40)
      SimdC.fill(a, 0, 40, -1)
      eq("-1", a.count(_ == -1), 40)
      SimdC.fill(a, 0, 40, 0)
      eq("0", a.count(_ == 0), 40)
    }

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  def run(out: String => Unit): Boolean =
    cases()
    var failed = 0
    for (name, body) <- tests do
      try body()
      catch
        case f: Fail =>
          failed += 1
          out(s"FAIL: M24 $name: ${f.getMessage}")
        case e: Throwable =>
          failed += 1
          out(s"FAIL: M24 $name: unexpected ${e.getClass.getName}: ${e.getMessage}")
    if failed == 0 then
      out(s"PASS: M24 simd kernels: ${tests.size} cases")
      true
    else
      out(s"FAIL: M24 simd kernels: $failed failure(s) of ${tests.size} cases")
      false
