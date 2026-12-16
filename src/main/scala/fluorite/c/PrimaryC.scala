package fluorite.c

import scala.scalanative.unsafe.*
import fluorite.core.PrimarySelection

@extern
private[c] object PrimaryX:
  def fl_ps_init(): CInt = extern
  def fl_ps_last_serial(): CUnsignedInt = extern
  def fl_ps_set(text: CString): CInt = extern
  def fl_ps_owns(): CInt = extern
  def fl_ps_has_external(): CInt = extern
  def fl_ps_request(): CInt = extern
  def fl_ps_poll(): CInt = extern
  def fl_ps_result(buf: Ptr[CChar], cap: CInt): CInt = extern
  def fl_ps_result_len(): CInt = extern
  def fl_ps_ack(): Unit = extern

  // X11 の PRIMARY(c/fluorite_x11.cpp)。Wayland 側(fl_ps_*)と同じ形
  def fl_xp_init(): CInt = extern
  def fl_xp_set(text: CString): CInt = extern
  def fl_xp_owns(): CInt = extern
  def fl_xp_has_external(): CInt = extern
  def fl_xp_request(): CInt = extern
  def fl_xp_poll(): CInt = extern
  def fl_xp_result(buf: Ptr[CChar], cap: CInt): CInt = extern
  def fl_xp_result_len(): CInt = extern
  def fl_xp_ack(): Unit = extern

/**
 * PRIMARY selection(M21)。Wayland は zwp_primary_selection_v1(c/fluorite_wayland.cpp、WaylandC.init が成功した後に init する)、
 * X11 は X の PRIMARY(c/fluorite_x11.cpp、GLFW が X11 の時だけ)。どちらも使えない時は init が false を返し、何も使わない。
 */
object PrimaryC:
  import PrimaryX.*

  private var x11 = false

  /** wayland: WaylandC.init の結果。Wayland が使えれば Wayland、そうでなければ(GLFW が X11 なら)X11。 */
  def init(wayland: Boolean): Boolean =
    x11 = false
    if wayland && fl_ps_init() != 0 then true
    else if !wayland && fl_xp_init() != 0 then
      x11 = true
      true
    else false

  /** PrimarySelection として渡す口。 */
  val backend: PrimarySelection = new PrimarySelection:
    def available = true
    def set(text: String): Unit = if text.nonEmpty then Zone { (z: Zone) ?=> (if x11 then fl_xp_set(toCString(text)(using z)) else fl_ps_set(toCString(text)(using z))): Unit }
    def owns: Boolean = (if x11 then fl_xp_owns() else fl_ps_owns()) != 0
    def hasExternal: Boolean = (if x11 then fl_xp_has_external() else fl_ps_has_external()) != 0
    def request(): Boolean = (if x11 then fl_xp_request() else fl_ps_request()) != 0
    def poll(): Int = if x11 then fl_xp_poll() else fl_ps_poll()
    def result(): String =
      val n = if x11 then fl_xp_result_len() else fl_ps_result_len()
      if n <= 0 then ""
      else
        Zone { (z: Zone) ?=>
          val buf = alloc[CChar](n + 1)(using z)
          if x11 then fl_xp_result(buf, n + 1) else fl_ps_result(buf, n + 1)
          fromCString(buf)
        }
    def ack(): Unit = if x11 then fl_xp_ack() else fl_ps_ack()
