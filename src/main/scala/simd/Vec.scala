/* SPDX-License-Identifier: LGPL-3.0-only */
package simd

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/* ------------------------------------------------------------------ */
/* Vec4f – 128-bit (4 floats), 16-byte aligned                        */
/* ------------------------------------------------------------------ */
opaque type Vec4f = Ptr[Float]

object Vec4f {
  inline def alloc(using Zone): Vec4f = {
    val bytes = (4 * 4).toUSize.asInstanceOf[gen.common.aliases.size_t]
    val align = 16.toUSize.asInstanceOf[gen.common.aliases.size_t]
    gen.common.functions.simdsn_alloc_aligned(bytes, align).asInstanceOf[Vec4f]
  }

  inline def fill(x: Float)(using Zone): Vec4f = {
    val v = alloc
    gen.sse.functions.simdsn_vec4f_fill(x, v)
    v
  }

  inline def load(src: Ptr[Float])(using Zone): Vec4f = {
    val v = alloc
    gen.sse.functions.simdsn_vec4f_loadu(src, v)
    v
  }

  inline def loadAligned(src: Ptr[Float])(using Zone): Vec4f = {
    val v = alloc
    gen.sse.functions.simdsn_vec4f_load(src, v)
    v
  }

  inline def apply(f0: Float, f1: Float, f2: Float, f3: Float)(using Zone): Vec4f = {
    val v = alloc
    v(0) = f0; v(1) = f1; v(2) = f2; v(3) = f3
    v
  }

  extension (v: Vec4f) {
    inline def ptr: Ptr[Float] = v
    inline def free: Unit =
      gen.common.functions.simdsn_free_aligned(v.asInstanceOf[Ptr[Byte]])
    inline def store(dst: Ptr[Float]): Unit =
      gen.sse.functions.simdsn_vec4f_storeu(v, dst)
    inline def storeAligned(dst: Ptr[Float]): Unit =
      gen.sse.functions.simdsn_vec4f_store(v, dst)
    inline def lane(i: Int): Float = v(i)
  }
}

/* ------------------------------------------------------------------ */
/* Vec8f – 256-bit (8 floats), 32-byte aligned                        */
/* ------------------------------------------------------------------ */
opaque type Vec8f = Ptr[Float]

object Vec8f {
  inline def alloc(using Zone): Vec8f = {
    val bytes = (8 * 4).toUSize.asInstanceOf[gen.common.aliases.size_t]
    val align = 32.toUSize.asInstanceOf[gen.common.aliases.size_t]
    gen.common.functions.simdsn_alloc_aligned(bytes, align).asInstanceOf[Vec8f]
  }

  inline def fill(x: Float)(using Zone): Vec8f = {
    val v = alloc
    gen.functions.simdsn_vec8f_fill(x, v)
    v
  }

  inline def load(src: Ptr[Float])(using Zone): Vec8f = {
    val v = alloc
    gen.functions.simdsn_vec8f_loadu(src, v)
    v
  }

  inline def loadAligned(src: Ptr[Float])(using Zone): Vec8f = {
    val v = alloc
    gen.functions.simdsn_vec8f_load(src, v)
    v
  }

  inline def apply(
      f0: Float, f1: Float, f2: Float, f3: Float,
      f4: Float, f5: Float, f6: Float, f7: Float
  )(using Zone): Vec8f = {
    val v = alloc
    v(0) = f0; v(1) = f1; v(2) = f2; v(3) = f3
    v(4) = f4; v(5) = f5; v(6) = f6; v(7) = f7
    v
  }

  extension (v: Vec8f) {
    inline def ptr: Ptr[Float] = v
    inline def free: Unit =
      gen.common.functions.simdsn_free_aligned(v.asInstanceOf[Ptr[Byte]])
    inline def store(dst: Ptr[Float]): Unit =
      gen.functions.simdsn_vec8f_storeu(v, dst)
    inline def storeAligned(dst: Ptr[Float]): Unit =
      gen.functions.simdsn_vec8f_store(v, dst)
    inline def lane(i: Int): Float = v(i)
  }
}

/* ------------------------------------------------------------------ */
/* Vec16f – 512-bit (16 floats), 64-byte aligned                      */
/* ------------------------------------------------------------------ */
opaque type Vec16f = Ptr[Float]

object Vec16f {
  inline def alloc(using Zone): Vec16f = {
    val bytes = (16 * 4).toUSize.asInstanceOf[gen.common.aliases.size_t]
    val align = 64.toUSize.asInstanceOf[gen.common.aliases.size_t]
    gen.common.functions.simdsn_alloc_aligned(bytes, align).asInstanceOf[Vec16f]
  }

  inline def fill(x: Float)(using Zone): Vec16f = {
    val v = alloc
    gen.avx512.functions.simdsn_vec16f_fill(x, v)
    v
  }

  inline def load(src: Ptr[Float])(using Zone): Vec16f = {
    val v = alloc
    gen.avx512.functions.simdsn_vec16f_loadu(src, v)
    v
  }

  inline def loadAligned(src: Ptr[Float])(using Zone): Vec16f = {
    val v = alloc
    gen.avx512.functions.simdsn_vec16f_load(src, v)
    v
  }

  inline def apply(
      f0: Float, f1: Float, f2: Float, f3: Float,
      f4: Float, f5: Float, f6: Float, f7: Float,
      f8: Float, f9: Float, f10: Float, f11: Float,
      f12: Float, f13: Float, f14: Float, f15: Float
  )(using Zone): Vec16f = {
    val v = alloc
    v(0) = f0; v(1) = f1; v(2) = f2; v(3) = f3
    v(4) = f4; v(5) = f5; v(6) = f6; v(7) = f7
    v(8) = f8; v(9) = f9; v(10) = f10; v(11) = f11
    v(12) = f12; v(13) = f13; v(14) = f14; v(15) = f15
    v
  }

  extension (v: Vec16f) {
    inline def ptr: Ptr[Float] = v
    inline def free: Unit =
      gen.common.functions.simdsn_free_aligned(v.asInstanceOf[Ptr[Byte]])
    inline def store(dst: Ptr[Float]): Unit =
      gen.avx512.functions.simdsn_vec16f_storeu(v, dst)
    inline def storeAligned(dst: Ptr[Float]): Unit =
      gen.avx512.functions.simdsn_vec16f_store(v, dst)
    inline def lane(i: Int): Float = v(i)
  }
}
