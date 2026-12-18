package simd.gen

// This file was generated using sn-bindgen 0.4.5: https://sn-bindgen.indoorvivants.com/

import _root_.scala.scalanative.unsafe.*
import _root_.scala.scalanative.unsigned.*
import _root_.scala.scalanative.libc.*
import _root_.scala.scalanative.*


@extern
private[gen] object extern_functions:
  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_batch8_add(a : Ptr[Float], b : Ptr[Float], dst : Ptr[Float], n : CInt): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_batch8_dot(a : Ptr[Float], b : Ptr[Float], n : CInt): Float = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_batch8_fma(a : Ptr[Float], b : Ptr[Float], c : Ptr[Float], dst : Ptr[Float], n : CInt): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_add(a : Ptr[Float], b : Ptr[Float], dst : Ptr[Float]): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_dot(a : Ptr[Float], b : Ptr[Float]): Float = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_fill(x : Float, dst : Ptr[Float]): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_fma(a : Ptr[Float], b : Ptr[Float], c : Ptr[Float], dst : Ptr[Float]): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_load(src : Ptr[Float], dst : Ptr[Float]): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_loadu(src : Ptr[Float], dst : Ptr[Float]): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_mul(a : Ptr[Float], b : Ptr[Float], dst : Ptr[Float]): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_store(src : Ptr[Float], dst : Ptr[Float]): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_storeu(src : Ptr[Float], dst : Ptr[Float]): Unit = extern

  /**
   * [bindgen] header: /home/user/IdeaProjects/simd_sn/src/main/resources/scala-native/simd/avx2.h
  */
  def simdsn_vec8f_sub(a : Ptr[Float], b : Ptr[Float], dst : Ptr[Float]): Unit = extern

object functions:
  import extern_functions.*
  export extern_functions.*


object all:
  export _root_.simd.gen.functions.simdsn_batch8_add
  export _root_.simd.gen.functions.simdsn_batch8_dot
  export _root_.simd.gen.functions.simdsn_batch8_fma
  export _root_.simd.gen.functions.simdsn_vec8f_add
  export _root_.simd.gen.functions.simdsn_vec8f_dot
  export _root_.simd.gen.functions.simdsn_vec8f_fill
  export _root_.simd.gen.functions.simdsn_vec8f_fma
  export _root_.simd.gen.functions.simdsn_vec8f_load
  export _root_.simd.gen.functions.simdsn_vec8f_loadu
  export _root_.simd.gen.functions.simdsn_vec8f_mul
  export _root_.simd.gen.functions.simdsn_vec8f_store
  export _root_.simd.gen.functions.simdsn_vec8f_storeu
  export _root_.simd.gen.functions.simdsn_vec8f_sub