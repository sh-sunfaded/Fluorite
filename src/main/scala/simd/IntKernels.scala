// SPDX-License-Identifier: LGPL-3.0-only
package simd

import scala.scalanative.unsafe.*

/** Integer / byte Batch kernels added on the Fluorite side (M24); see resources/scala-native/simd/intk.h.
  * Raw pointer ABI. Fluorite code reaches these only through the range-checked wrappers in fluorite.c.SimdC.
  */
@extern
object IntKernels:
  def simdsn_u8_ascii_run(p: Ptr[Byte], n: CInt): CInt = extern
  def simdsn_u32_mismatch(a: Ptr[CUnsignedInt], b: Ptr[CUnsignedInt], n: CInt): CInt = extern
  def simdsn_u32_fill(v: CUnsignedInt, dst: Ptr[CUnsignedInt], n: CInt): Unit = extern
