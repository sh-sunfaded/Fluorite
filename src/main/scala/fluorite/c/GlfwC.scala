package fluorite.c

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

@extern
private[c] object GlfwX:
  def glfwInit(): CInt = extern
  def glfwTerminate(): Unit = extern
  def glfwWindowHint(hint: CInt, value: CInt): Unit = extern
  def glfwCreateWindow(w: CInt, h: CInt, title: CString, monitor: Ptr[Byte], share: Ptr[Byte]): Ptr[Byte] = extern
  def glfwDestroyWindow(win: Ptr[Byte]): Unit = extern
  def glfwMakeContextCurrent(win: Ptr[Byte]): Unit = extern
  def glfwSwapInterval(interval: CInt): Unit = extern
  def glfwSwapBuffers(win: Ptr[Byte]): Unit = extern
  def glfwPollEvents(): Unit = extern
  def glfwGetFramebufferSize(win: Ptr[Byte], w: Ptr[CInt], h: Ptr[CInt]): Unit = extern
  def glfwWindowShouldClose(win: Ptr[Byte]): CInt = extern
  def glfwSetWindowShouldClose(win: Ptr[Byte], value: CInt): Unit = extern
  def glfwSetKeyCallback(win: Ptr[Byte], cb: CFuncPtr5[Ptr[Byte], CInt, CInt, CInt, CInt, Unit]): CVoidPtr = extern
  def glfwSetCharCallback(win: Ptr[Byte], cb: CFuncPtr2[Ptr[Byte], CUnsignedInt, Unit]): CVoidPtr = extern
  def glfwSetErrorCallback(cb: CFuncPtr2[CInt, CString, Unit]): CVoidPtr = extern

/**
 * GLFW の安全なラッパ。ウィンドウは Long のハンドルで扱う。
 * コールバックは glfwPollEvents の中でメインスレッドから呼ばれる(スレッドは作らない)。
 */
object GlfwC:
  import GlfwX.*

  final val GLFW_PRESS = 1
  final val GLFW_REPEAT = 2
  final val GLFW_KEY_ESCAPE = 256
  final val GLFW_KEY_ENTER = 257
  final val GLFW_KEY_TAB = 258
  final val GLFW_KEY_BACKSPACE = 259
  final val GLFW_KEY_RIGHT = 262
  final val GLFW_KEY_LEFT = 263
  final val GLFW_KEY_DOWN = 264
  final val GLFW_KEY_UP = 265
  private val GLFW_CONTEXT_VERSION_MAJOR = 0x22002
  private val GLFW_CONTEXT_VERSION_MINOR = 0x22003
  private val GLFW_OPENGL_PROFILE = 0x22008
  private val GLFW_OPENGL_CORE_PROFILE = 0x32001
  private val GLFW_OPENGL_FORWARD_COMPAT = 0x22006

  /** (key, action, mods) */
  var onKey: (Int, Int, Int) => Unit = (_, _, _) => ()

  /** Unicode コードポイント */
  var onChar: Int => Unit = _ => ()

  /** 直近のエラーメッセージ(GLFW のエラーコールバックで更新) */
  var lastError: String = ""

  private def keyCb(w: Ptr[Byte], key: CInt, scancode: CInt, action: CInt, mods: CInt): Unit = onKey(key, action, mods)
  private def charCb(w: Ptr[Byte], cp: CUnsignedInt): Unit = onChar(cp.toInt)
  private def errCb(code: CInt, msg: CString): Unit = lastError = s"GLFW error 0x${code.toHexString}: ${fromCString(msg)}"

  private def ptr(h: Long): Ptr[Byte] = scala.scalanative.runtime.fromRawPtr[Byte](scala.scalanative.runtime.Intrinsics.castLongToRawPtr(h))

  def init(): Boolean =
    glfwSetErrorCallback(CFuncPtr2.fromScalaFunction(errCb)): Unit
    glfwInit() != 0

  def terminate(): Unit = glfwTerminate()

  /** GL 3.3 core のウィンドウを作ってコンテキストをカレントにする。失敗時 0。 */
  def createWindow(w: Int, h: Int, title: String): Long =
    glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3)
    glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3)
    glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE)
    glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, 1)
    val win = Zone { (z: Zone) ?=> glfwCreateWindow(w, h, toCString(title)(using z), null, null) }
    if win == null then 0L
    else
      glfwMakeContextCurrent(win)
      glfwSetKeyCallback(win, CFuncPtr5.fromScalaFunction(keyCb)): Unit
      glfwSetCharCallback(win, CFuncPtr2.fromScalaFunction(charCb)): Unit
      win.toLong

  def destroyWindow(h: Long): Unit = glfwDestroyWindow(ptr(h))
  def swapInterval(n: Int): Unit = glfwSwapInterval(n)
  def swapBuffers(h: Long): Unit = glfwSwapBuffers(ptr(h))
  def pollEvents(): Unit = glfwPollEvents()
  def shouldClose(h: Long): Boolean = glfwWindowShouldClose(ptr(h)) != 0
  def setShouldClose(h: Long, v: Boolean): Unit = glfwSetWindowShouldClose(ptr(h), if v then 1 else 0)

  /** (幅, 高さ) のピクセル数。 */
  def framebufferSize(h: Long): (Int, Int) =
    val wh = stackalloc[CInt](2)
    glfwGetFramebufferSize(ptr(h), wh, wh + 1)
    (!wh, !(wh + 1))
