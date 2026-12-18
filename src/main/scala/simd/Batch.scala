/* SPDX-License-Identifier: LGPL-3.0-only */
package simd

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/** Batch kernels operating on raw float arrays.
  *
  * Each kernel crosses the FFI once per array (T10) and loops over the array in C;
  * there is no per-Vec allocation. Tail elements are handled in the same C call
  * (SPEC §4 "端数はバッチ内で処理する"). `dot16` (AVX-512) still calls the C
  * wrapper once per 16 lanes.
  */
object Batch {

  /** Dot product of two arrays of length `n`: one call into `simdsn_batch8_dot` (T10).
    * `a` and `b` must be 32-byte aligned.
    *
    * Reduction order (ADR-013): each chunk of 8 is reduced with the Vec8f tree, the chunk
    * results are added in index order into a Float accumulator, then the `n mod 8` tail
    * is added as `acc += a(i) * b(i)`. The result is bit-identical to summing
    * `Vec8f.dot` per chunk. */
  def dot(a: Ptr[Float], b: Ptr[Float], n: Int): Float =
    gen.functions.simdsn_batch8_dot(a, b, n)

  /** Dot product using Vec16f (AVX-512). Requires 64-byte aligned slices. */
  def dot16(a: Ptr[Float], b: Ptr[Float], n: Int): Float = {
    var i = 0
    var sum = 0.0f
    while (i + 16 <= n) {
      sum += gen.avx512.functions.simdsn_vec16f_dot(a + i, b + i)
      i += 16
    }
    while (i < n) {
      sum += a(i) * b(i)
      i += 1
    }
    sum
  }

  /** Element-wise `dst(i) = a(i) + b(i)`: one call into `simdsn_batch8_add`, scalar tail.
    * All pointers must be 32-byte aligned. Bit-exact with the scalar reference. */
  def add(a: Ptr[Float], b: Ptr[Float], dst: Ptr[Float], n: Int): Unit =
    gen.functions.simdsn_batch8_add(a, b, dst, n)

  /** Element-wise `dst(i) = a(i) * b(i) + c(i)` with a single rounding: one call into
    * `simdsn_batch8_fma`. The tail also uses `fmaf` (single rounding), so the result is
    * bit-identical to `Vec8f.fma` for every element (ADR-015). All pointers must be
    * 32-byte aligned. */
  def fma(a: Ptr[Float], b: Ptr[Float], c: Ptr[Float], dst: Ptr[Float], n: Int): Unit =
    gen.functions.simdsn_batch8_fma(a, b, c, dst, n)
}
