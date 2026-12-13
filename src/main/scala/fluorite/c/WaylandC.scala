package fluorite.c

import scala.scalanative.unsafe.*

@extern
private[c] object WaylandX:
  def fl_wl_init(glfwWindow: Ptr[Byte]): CInt = extern
  def fl_wl_request_frame(): Unit = extern
  def fl_wl_frame_pending(): CInt = extern
  def fl_wl_abandon_frame(): Unit = extern
  def fl_wl_display_fd(): CInt = extern
  def fl_wl_requests(): CLongLong = extern
  def fl_wl_dones(): CLongLong = extern

/**
 * Wayland の frame callback によるフレーム制御(kitty / foot と同じ方式)。実装は c/fluorite_wayland.cpp。
 * Wayland でなければ init は false を返し、何も使わない(X11 は従来どおり)。
 */
object WaylandC:
  import WaylandX.*

  private def ptr(h: Long): Ptr[Byte] = scala.scalanative.runtime.fromRawPtr[Byte](scala.scalanative.runtime.Intrinsics.castLongToRawPtr(h))

  /** GLFW のウィンドウ(Long のハンドル)が Wayland なら準備して true。 */
  def init(win: Long): Boolean = fl_wl_init(ptr(win)) != 0
  /** 次の swap に frame callback の要求を載せる(swap の直前に呼ぶ)。 */
  def requestFrame(): Unit = fl_wl_request_frame()
  /** 要求した frame callback がまだ届いていない。 */
  def framePending: Boolean = fl_wl_frame_pending() != 0
  /** 届かない要求を諦める(隠れたウィンドウ等で長く待った時)。 */
  def abandonFrame(): Unit = fl_wl_abandon_frame()
  /** wl_display の fd(poll に足す。届いた callback で待ちを起こすため)。 */
  def displayFd: Int = fl_wl_display_fd()
  def requests: Long = fl_wl_requests()
  def dones: Long = fl_wl_dones()
