/* SPDX-License-Identifier: LGPL-3.0-only */
package simd

import scala.scalanative.unsafe.*
import scala.annotation.targetName

/** Arithmetic operations on Vec4f, Vec8f, Vec16f.
  *
  * All element-wise operations are bit-exact against scalar references when
  * compiled with `-ffp-contract=off` (ADR-015). The reduction order of `dot`
  * follows the fixed tree defined in ADR-013.
  */
object VecOps {

  /* ---------------- Vec4f ---------------- */
  extension (a: Vec4f) {
    @targetName("Vec4f_add")
    inline def +(b: Vec4f)(using Zone): Vec4f = {
      val out = Vec4f.alloc
      gen.sse.functions.simdsn_vec4f_add(a.ptr, b.ptr, out.ptr)
      out
    }
    @targetName("Vec4f_sub")
    inline def -(b: Vec4f)(using Zone): Vec4f = {
      val out = Vec4f.alloc
      gen.sse.functions.simdsn_vec4f_sub(a.ptr, b.ptr, out.ptr)
      out
    }
    @targetName("Vec4f_mul")
    inline def *(b: Vec4f)(using Zone): Vec4f = {
      val out = Vec4f.alloc
      gen.sse.functions.simdsn_vec4f_mul(a.ptr, b.ptr, out.ptr)
      out
    }
    @targetName("Vec4f_fma")
    inline def fma(b: Vec4f, c: Vec4f)(using Zone): Vec4f = {
      val out = Vec4f.alloc
      gen.sse.functions.simdsn_vec4f_fma(a.ptr, b.ptr, c.ptr, out.ptr)
      out
    }
    @targetName("Vec4f_dot")
    inline def dot(b: Vec4f): Float =
      gen.sse.functions.simdsn_vec4f_dot(a.ptr, b.ptr)
  }

  /* ---------------- Vec8f ---------------- */
  extension (a: Vec8f) {
    @targetName("Vec8f_add")
    inline def +(b: Vec8f)(using Zone): Vec8f = {
      val out = Vec8f.alloc
      gen.functions.simdsn_vec8f_add(a.ptr, b.ptr, out.ptr)
      out
    }
    @targetName("Vec8f_sub")
    inline def -(b: Vec8f)(using Zone): Vec8f = {
      val out = Vec8f.alloc
      gen.functions.simdsn_vec8f_sub(a.ptr, b.ptr, out.ptr)
      out
    }
    @targetName("Vec8f_mul")
    inline def *(b: Vec8f)(using Zone): Vec8f = {
      val out = Vec8f.alloc
      gen.functions.simdsn_vec8f_mul(a.ptr, b.ptr, out.ptr)
      out
    }
    @targetName("Vec8f_fma")
    inline def fma(b: Vec8f, c: Vec8f)(using Zone): Vec8f = {
      val out = Vec8f.alloc
      gen.functions.simdsn_vec8f_fma(a.ptr, b.ptr, c.ptr, out.ptr)
      out
    }
    @targetName("Vec8f_dot")
    inline def dot(b: Vec8f): Float =
      gen.functions.simdsn_vec8f_dot(a.ptr, b.ptr)
  }

  /* ---------------- Vec16f ---------------- */
  extension (a: Vec16f) {
    @targetName("Vec16f_add")
    inline def +(b: Vec16f)(using Zone): Vec16f = {
      val out = Vec16f.alloc
      gen.avx512.functions.simdsn_vec16f_add(a.ptr, b.ptr, out.ptr)
      out
    }
    @targetName("Vec16f_sub")
    inline def -(b: Vec16f)(using Zone): Vec16f = {
      val out = Vec16f.alloc
      gen.avx512.functions.simdsn_vec16f_sub(a.ptr, b.ptr, out.ptr)
      out
    }
    @targetName("Vec16f_mul")
    inline def *(b: Vec16f)(using Zone): Vec16f = {
      val out = Vec16f.alloc
      gen.avx512.functions.simdsn_vec16f_mul(a.ptr, b.ptr, out.ptr)
      out
    }
    @targetName("Vec16f_fma")
    inline def fma(b: Vec16f, c: Vec16f)(using Zone): Vec16f = {
      val out = Vec16f.alloc
      gen.avx512.functions.simdsn_vec16f_fma(a.ptr, b.ptr, c.ptr, out.ptr)
      out
    }
    @targetName("Vec16f_dot")
    inline def dot(b: Vec16f): Float =
      gen.avx512.functions.simdsn_vec16f_dot(a.ptr, b.ptr)
  }
}
