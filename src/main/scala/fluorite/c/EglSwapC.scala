package fluorite.c

import scala.scalanative.unsafe.*

@extern
private[c] object EglSwapX:
  def fl_egl_init(dpy: Ptr[Byte]): CInt = extern
  def fl_egl_swap(dpy: Ptr[Byte], surf: Ptr[Byte], rects: Ptr[CInt], n: CInt): CInt = extern
  def fl_egl_last_buffer_age(): CInt = extern

/**
 * eglSwapBuffersWithDamage / buffer age(M13)。実装は c/fluorite_egl.cpp。ハンドルは Long、矩形は (x, y, w, h)(原点は左下)の Int 配列。
 */
object EglSwapC:
  import EglSwapX.*

  private def ptr(h: Long): Ptr[Byte] = scala.scalanative.runtime.fromRawPtr[Byte](scala.scalanative.runtime.Intrinsics.castLongToRawPtr(h))

  private var dpy = 0L
  private var surf = 0L
  /** swap with damage が使える(EXT / KHR のどちらか)。 */
  var damageSupported = false
  /** EGL_EXT_buffer_age が使える。 */
  var bufferAgeSupported = false

  /** GLFW の EGL ディスプレイ / サーフェスで初期化する。EGL でなければ(0)何も使えない。 */
  def init(display: Long, surface: Long): Unit =
    dpy = display
    surf = surface
    val bits = if display == 0L || surface == 0L then 0 else fl_egl_init(ptr(display))
    damageSupported = (bits & 1) != 0
    bufferAgeSupported = (bits & 2) != 0

  /** 使えるのは EGL のサーフェスがある時だけ。false なら呼び出し側は glfwSwapBuffers を使う。 */
  def available: Boolean = dpy != 0L && surf != 0L

  /** 直近の swap の直前に問い合わせた buffer age(未対応・未問い合わせなら -1)。 */
  def lastBufferAge: Int = fl_egl_last_buffer_age()

  /** rects の先頭 n 個(4 つ組)を damage として swap。n == 0 または未対応なら全面の eglSwapBuffers。 */
  def swap(rects: Array[Int], n: Int): Boolean =
    if n > 0 && damageSupported then fl_egl_swap(ptr(dpy), ptr(surf), rects.at(0), n) != 0
    else fl_egl_swap(ptr(dpy), ptr(surf), null, 0) != 0
