package fluorite.c

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

@extern
private[c] object GlfwX:
  def glfwInit(): CInt = extern
  def glfwTerminate(): Unit = extern
  def glfwWindowHint(hint: CInt, value: CInt): Unit = extern
  def glfwWindowHintString(hint: CInt, value: CString): Unit = extern
  def glfwCreateWindow(w: CInt, h: CInt, title: CString, monitor: Ptr[Byte], share: Ptr[Byte]): Ptr[Byte] = extern
  def glfwDestroyWindow(win: Ptr[Byte]): Unit = extern
  def glfwSetWindowTitle(win: Ptr[Byte], title: CString): Unit = extern
  def glfwMakeContextCurrent(win: Ptr[Byte]): Unit = extern
  def glfwSwapInterval(interval: CInt): Unit = extern
  def glfwSwapBuffers(win: Ptr[Byte]): Unit = extern
  def glfwPollEvents(): Unit = extern
  def glfwGetFramebufferSize(win: Ptr[Byte], w: Ptr[CInt], h: Ptr[CInt]): Unit = extern
  def glfwWindowShouldClose(win: Ptr[Byte]): CInt = extern
  def glfwSetKeyCallback(win: Ptr[Byte], cb: CFuncPtr5[Ptr[Byte], CInt, CInt, CInt, CInt, Unit]): CVoidPtr = extern
  def glfwSetCharCallback(win: Ptr[Byte], cb: CFuncPtr2[Ptr[Byte], CUnsignedInt, Unit]): CVoidPtr = extern
  def glfwSetMouseButtonCallback(win: Ptr[Byte], cb: CFuncPtr4[Ptr[Byte], CInt, CInt, CInt, Unit]): CVoidPtr = extern
  def glfwSetCursorPosCallback(win: Ptr[Byte], cb: CFuncPtr3[Ptr[Byte], CDouble, CDouble, Unit]): CVoidPtr = extern
  def glfwSetScrollCallback(win: Ptr[Byte], cb: CFuncPtr3[Ptr[Byte], CDouble, CDouble, Unit]): CVoidPtr = extern
  def glfwSetFramebufferSizeCallback(win: Ptr[Byte], cb: CFuncPtr3[Ptr[Byte], CInt, CInt, Unit]): CVoidPtr = extern
  def glfwSetWindowFocusCallback(win: Ptr[Byte], cb: CFuncPtr2[Ptr[Byte], CInt, Unit]): CVoidPtr = extern
  def glfwGetCursorPos(win: Ptr[Byte], x: Ptr[CDouble], y: Ptr[CDouble]): Unit = extern
  def glfwSetWindowSize(win: Ptr[Byte], w: CInt, h: CInt): Unit = extern
  def glfwGetWindowSize(win: Ptr[Byte], w: Ptr[CInt], h: Ptr[CInt]): Unit = extern
  def glfwSetClipboardString(win: Ptr[Byte], s: CString): Unit = extern
  def glfwGetClipboardString(win: Ptr[Byte]): CString = extern
  def glfwGetEGLDisplay(): Ptr[Byte] = extern
  def glfwGetEGLSurface(win: Ptr[Byte]): Ptr[Byte] = extern
  def glfwSetErrorCallback(cb: CFuncPtr2[CInt, CString, Unit]): CVoidPtr = extern

/**
 * GLFW の安全なラッパ。ウィンドウは Long のハンドルで扱う。
 * コールバックは glfwPollEvents の中でメインスレッドから呼ばれる(スレッドは作らない)。
 */
object GlfwC:
  import GlfwX.*

  private val GLFW_CONTEXT_VERSION_MAJOR = 0x22002
  private val GLFW_CONTEXT_VERSION_MINOR = 0x22003
  private val GLFW_OPENGL_PROFILE = 0x22008
  private val GLFW_OPENGL_CORE_PROFILE = 0x32001
  private val GLFW_OPENGL_FORWARD_COMPAT = 0x22006
  private val GLFW_CONTEXT_CREATION_API = 0x2200b
  private val GLFW_EGL_CONTEXT_API = 0x36002
  private val GLFW_NATIVE_CONTEXT_API = 0x36001
  // GLFW 3.4 のウィンドウ識別子(Wayland の app_id、X11 の WM_CLASS の class / instance)
  private val GLFW_X11_CLASS_NAME = 0x24001
  private val GLFW_X11_INSTANCE_NAME = 0x24002
  private val GLFW_WAYLAND_APP_ID = 0x26001
  // 背景の透過(M22): opacity が 1 未満の時だけ要求する(alacritty と同じ)
  private val GLFW_TRANSPARENT_FRAMEBUFFER = 0x2000a

  /** (key, action, mods) */
  var onKey: (Int, Int, Int) => Unit = (_, _, _) => ()

  /** Unicode コードポイント */
  var onChar: Int => Unit = _ => ()

  /** (ボタン 0 = 左 / 1 = 右 / 2 = 中, action, mods)。GLFW のボタン番号のまま。 */
  var onMouseButton: (Int, Int, Int) => Unit = (_, _, _) => ()

  /** カーソル位置(ウィンドウ座標) */
  var onCursorPos: (Double, Double) => Unit = (_, _) => ()

  /** スクロール量(x, y)。y > 0 が上。 */
  var onScroll: (Double, Double) => Unit = (_, _) => ()

  /** フレームバッファのピクセルサイズが変わった */
  var onFramebufferSize: (Int, Int) => Unit = (_, _) => ()

  /** ウィンドウのフォーカス(true = 得た)。 */
  var onFocus: Boolean => Unit = _ => ()

  /** 直近のエラーメッセージ(GLFW のエラーコールバックで更新) */
  var lastError: String = ""

  private def keyCb(w: Ptr[Byte], key: CInt, scancode: CInt, action: CInt, mods: CInt): Unit = onKey(key, action, mods)
  private def charCb(w: Ptr[Byte], cp: CUnsignedInt): Unit = onChar(cp.toInt)
  private def mouseCb(w: Ptr[Byte], button: CInt, action: CInt, mods: CInt): Unit = onMouseButton(button, action, mods)
  private def cursorCb(w: Ptr[Byte], x: CDouble, y: CDouble): Unit = onCursorPos(x, y)
  private def scrollCb(w: Ptr[Byte], x: CDouble, y: CDouble): Unit = onScroll(x, y)
  private def fbSizeCb(w: Ptr[Byte], width: CInt, height: CInt): Unit = onFramebufferSize(width, height)
  private def focusCb(w: Ptr[Byte], focused: CInt): Unit = onFocus(focused != 0)
  private def errCb(code: CInt, msg: CString): Unit = lastError = s"GLFW error 0x${code.toHexString}: ${fromCString(msg)}"

  private def ptr(h: Long): Ptr[Byte] = scala.scalanative.runtime.fromRawPtr[Byte](scala.scalanative.runtime.Intrinsics.castLongToRawPtr(h))

  def init(): Boolean =
    glfwSetErrorCallback(CFuncPtr2.fromScalaFunction(errCb)): Unit
    glfwInit() != 0

  def terminate(): Unit = glfwTerminate()

  /** GL 3.3 core のウィンドウを作ってコンテキストをカレントにする。失敗時 0。 */
  def createWindow(w: Int, h: Int, title: String, opacity: Float = 1f): Long =
    // 識別子は title と独立に固定する。GLFW は既定では Wayland の app_id を設定せず、X11 の class は title に従うため、明示する
    glfwWindowHintString(GLFW_WAYLAND_APP_ID, c"Fluorite")
    glfwWindowHintString(GLFW_X11_CLASS_NAME, c"Fluorite")
    glfwWindowHintString(GLFW_X11_INSTANCE_NAME, c"Fluorite")
    glfwWindowHint(GLFW_TRANSPARENT_FRAMEBUFFER, if opacity < 1f then 1 else 0)
    glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3)
    glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3)
    glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE)
    glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, 1)
    // M13: swap with damage / buffer age のため、まず EGL のコンテキストで作る(Wayland は元から EGL)。作れなければ既定(GLX など)で作り直す。
    // FLUORITE_NATIVE_CONTEXT=1 なら最初から既定
    def create(api: Int): Ptr[Byte] =
      glfwWindowHint(GLFW_CONTEXT_CREATION_API, api)
      Zone { (z: Zone) ?=> glfwCreateWindow(w, h, toCString(title)(using z), null, null) }
    var win = if sys.env.get("FLUORITE_NATIVE_CONTEXT").contains("1") then null else create(GLFW_EGL_CONTEXT_API)
    if win == null then win = create(GLFW_NATIVE_CONTEXT_API)
    if win == null then 0L
    else
      glfwMakeContextCurrent(win)
      glfwSetKeyCallback(win, CFuncPtr5.fromScalaFunction(keyCb)): Unit
      glfwSetCharCallback(win, CFuncPtr2.fromScalaFunction(charCb)): Unit
      glfwSetMouseButtonCallback(win, CFuncPtr4.fromScalaFunction(mouseCb)): Unit
      glfwSetCursorPosCallback(win, CFuncPtr3.fromScalaFunction(cursorCb)): Unit
      glfwSetScrollCallback(win, CFuncPtr3.fromScalaFunction(scrollCb)): Unit
      glfwSetFramebufferSizeCallback(win, CFuncPtr3.fromScalaFunction(fbSizeCb)): Unit
      glfwSetWindowFocusCallback(win, CFuncPtr2.fromScalaFunction(focusCb)): Unit
      win.toLong

  /** EGL のコンテキストなら、そのディスプレイとサーフェス(Long のハンドル)。EGL でなければ 0。 */
  def eglDisplay(): Long = glfwGetEGLDisplay().toLong
  def eglSurface(h: Long): Long = glfwGetEGLSurface(ptr(h)).toLong

  def destroyWindow(h: Long): Unit = glfwDestroyWindow(ptr(h))
  def swapInterval(n: Int): Unit = glfwSwapInterval(n)
  def swapBuffers(h: Long): Unit = glfwSwapBuffers(ptr(h))
  def pollEvents(): Unit = glfwPollEvents()
  def shouldClose(h: Long): Boolean = glfwWindowShouldClose(ptr(h)) != 0

  /** (幅, 高さ) のピクセル数。 */
  def framebufferSize(h: Long): (Int, Int) =
    val wh = stackalloc[CInt](2)
    glfwGetFramebufferSize(ptr(h), wh, wh + 1)
    (!wh, !(wh + 1))

  /** ウィンドウ(画面座標)の大きさ。フレームバッファとの比が HiDPI の倍率。 */
  def windowSize(h: Long): (Int, Int) =
    val wh = stackalloc[CInt](2)
    glfwGetWindowSize(ptr(h), wh, wh + 1)
    (!wh, !(wh + 1))

  /** ウィンドウの大きさを変える(スモークテストでリサイズ経路を動かすのに使う)。 */
  def setWindowSize(h: Long, w: Int, ht: Int): Unit = glfwSetWindowSize(ptr(h), w, ht)

  /** カーソル位置(ウィンドウ座標)。 */
  def cursorPos(h: Long): (Double, Double) =
    val xy = stackalloc[CDouble](2)
    glfwGetCursorPos(ptr(h), xy, xy + 1)
    (!xy, !(xy + 1))

  /** ウィンドウのタイトルを変える。 */
  def setTitle(h: Long, title: String): Unit =
    Zone { (z: Zone) ?=> glfwSetWindowTitle(ptr(h), toCString(title)(using z)) }

  /** システムのクリップボードへ書く(X11 / Wayland)。 */
  def setClipboard(h: Long, text: String): Unit =
    Zone { (z: Zone) ?=> glfwSetClipboardString(ptr(h), toCString(text)(using z)) }

  /** システムのクリップボードの文字列。空・文字列以外のときは ""。 */
  def clipboard(h: Long): String =
    val c = glfwGetClipboardString(ptr(h))
    if c == null then "" else fromCString(c)
