package simd.gen.common

// This file was generated using sn-bindgen 0.4.5: https://sn-bindgen.indoorvivants.com/

import _root_.scala.scalanative.unsafe.*
import _root_.scala.scalanative.unsigned.*
import _root_.scala.scalanative.libc.*
import _root_.scala.scalanative.*

object aliases:
  import _root_.simd.gen.common.aliases.*
  type size_t = libc.stddef.size_t
  object size_t:
    val _tag: Tag[size_t] = summon[Tag[libc.stddef.size_t]]
    inline def apply(inline o: libc.stddef.size_t): size_t = o
    extension (v: size_t)
      inline def value: libc.stddef.size_t = v


@extern
private[common] object extern_functions:
  import _root_.simd.gen.common.aliases.*
  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/common.h
  */
  def simdsn_alloc_aligned(bytes : size_t, alignment : size_t): Ptr[Byte] = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/common.h
  */
  def simdsn_free_aligned(p : Ptr[Byte]): Unit = extern

object functions:
  import _root_.simd.gen.common.aliases.*
  import extern_functions.*
  export extern_functions.*


object types:
    export _root_.simd.gen.common.aliases.*

object all:
  export _root_.simd.gen.common.aliases.size_t
  export _root_.simd.gen.common.functions.simdsn_alloc_aligned
  export _root_.simd.gen.common.functions.simdsn_free_aligned