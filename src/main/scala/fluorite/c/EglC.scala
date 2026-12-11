package fluorite.c

import scala.scalanative.unsafe.*

@extern
private[c] object EglX:
  def eglGetDisplay(native: Ptr[Byte]): Ptr[Byte] = extern
  def eglGetPlatformDisplay(platform: CInt, native: Ptr[Byte], attribs: Ptr[Long]): Ptr[Byte] = extern
  def eglInitialize(dpy: Ptr[Byte], major: Ptr[CInt], minor: Ptr[CInt]): CInt = extern
  def eglTerminate(dpy: Ptr[Byte]): CInt = extern
  def eglBindAPI(api: CInt): CInt = extern
  def eglChooseConfig(dpy: Ptr[Byte], attribs: Ptr[CInt], configs: Ptr[Ptr[Byte]], size: CInt, num: Ptr[CInt]): CInt = extern
  def eglCreateContext(dpy: Ptr[Byte], config: Ptr[Byte], share: Ptr[Byte], attribs: Ptr[CInt]): Ptr[Byte] = extern
  def eglDestroyContext(dpy: Ptr[Byte], ctx: Ptr[Byte]): CInt = extern
  def eglCreatePbufferSurface(dpy: Ptr[Byte], config: Ptr[Byte], attribs: Ptr[CInt]): Ptr[Byte] = extern
  def eglDestroySurface(dpy: Ptr[Byte], surface: Ptr[Byte]): CInt = extern
  def eglMakeCurrent(dpy: Ptr[Byte], draw: Ptr[Byte], read: Ptr[Byte], ctx: Ptr[Byte]): CInt = extern
  def eglGetError(): CInt = extern
  def eglReleaseThread(): CInt = extern

/**
 * ディスプレイ不要のオフスクリーン GL 3.3 core コンテキスト(EGL)。selftest 用。
 * まず surfaceless プラットフォーム、だめなら既定ディスプレイ + pbuffer を試す。
 */
object EglC:
  import EglX.*

  private val EGL_NONE = 0x3038
  private val EGL_SURFACE_TYPE = 0x3033
  private val EGL_PBUFFER_BIT = 0x0001
  private val EGL_RENDERABLE_TYPE = 0x3040
  private val EGL_OPENGL_BIT = 0x0008
  private val EGL_OPENGL_API = 0x30a2
  private val EGL_WIDTH = 0x3057
  private val EGL_HEIGHT = 0x3056
  private val EGL_PLATFORM_SURFACELESS_MESA = 0x31dd
  private val EGL_CONTEXT_MAJOR_VERSION = 0x3098
  private val EGL_CONTEXT_MINOR_VERSION = 0x30fb
  private val EGL_CONTEXT_OPENGL_PROFILE_MASK = 0x30fd
  private val EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT = 0x0001

  private var dpy: Ptr[Byte] = null
  private var ctx: Ptr[Byte] = null
  private var surf: Ptr[Byte] = null

  /** 成功すれば空文字列、失敗すれば理由。成功後は現在のスレッドに GL コンテキストが乗っている。 */
  def open(): String =
    close()
    val errors = new StringBuilder
    var ok = false
    // 試行順: (surfaceless プラットフォーム, サーフェス無し) → (surfaceless, pbuffer) → (既定ディスプレイ, pbuffer)
    val attempts = Seq((true, false), (true, true), (false, true))
    var i = 0
    while !ok && i < attempts.length do
      val (surfaceless, pbuffer) = attempts(i)
      val r = tryOpen(surfaceless, pbuffer)
      if r.isEmpty then ok = true
      else
        errors.append(s"[surfaceless=$surfaceless pbuffer=$pbuffer] $r; ")
        close()
      i += 1
    if ok then "" else errors.toString

  private def tryOpen(surfaceless: Boolean, pbuffer: Boolean): String =
    Zone { (z: Zone) ?=>
      dpy =
        if surfaceless then eglGetPlatformDisplay(EGL_PLATFORM_SURFACELESS_MESA, null, null)
        else eglGetDisplay(null)
      if dpy == null then return s"no display (egl error 0x${eglGetError().toHexString})"
      val ver = alloc[CInt](2)(using z)
      if eglInitialize(dpy, ver, ver + 1) == 0 then return s"eglInitialize failed (0x${eglGetError().toHexString})"
      if eglBindAPI(EGL_OPENGL_API) == 0 then return "eglBindAPI(OpenGL) failed"
      val cfgAttr = alloc[CInt](5)(using z)
      cfgAttr(0) = EGL_RENDERABLE_TYPE
      cfgAttr(1) = EGL_OPENGL_BIT
      cfgAttr(2) = if pbuffer then EGL_SURFACE_TYPE else EGL_NONE
      cfgAttr(3) = if pbuffer then EGL_PBUFFER_BIT else EGL_NONE
      cfgAttr(4) = EGL_NONE
      val cfg = alloc[Ptr[Byte]](1)(using z)
      val n = alloc[CInt](1)(using z)
      if eglChooseConfig(dpy, cfgAttr, cfg, 1, n) == 0 || !n < 1 then return "eglChooseConfig: no config"
      val ctxAttr = alloc[CInt](7)(using z)
      ctxAttr(0) = EGL_CONTEXT_MAJOR_VERSION
      ctxAttr(1) = 3
      ctxAttr(2) = EGL_CONTEXT_MINOR_VERSION
      ctxAttr(3) = 3
      ctxAttr(4) = EGL_CONTEXT_OPENGL_PROFILE_MASK
      ctxAttr(5) = EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT
      ctxAttr(6) = EGL_NONE
      ctx = eglCreateContext(dpy, !cfg, null, ctxAttr)
      if ctx == null then return s"eglCreateContext(3.3 core) failed (0x${eglGetError().toHexString})"
      if pbuffer then
        val sAttr = alloc[CInt](5)(using z)
        sAttr(0) = EGL_WIDTH
        sAttr(1) = 64
        sAttr(2) = EGL_HEIGHT
        sAttr(3) = 64
        sAttr(4) = EGL_NONE
        surf = eglCreatePbufferSurface(dpy, !cfg, sAttr)
        if surf == null then return s"eglCreatePbufferSurface failed (0x${eglGetError().toHexString})"
      if eglMakeCurrent(dpy, surf, surf, ctx) == 0 then return s"eglMakeCurrent failed (0x${eglGetError().toHexString})"
      ""
    }

  def close(): Unit =
    if dpy != null then
      eglMakeCurrent(dpy, null, null, null): Unit
      if surf != null then eglDestroySurface(dpy, surf): Unit
      if ctx != null then eglDestroyContext(dpy, ctx): Unit
      eglTerminate(dpy): Unit
      eglReleaseThread(): Unit
    dpy = null
    ctx = null
    surf = null
