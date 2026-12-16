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

/**
 * Wayland の PRIMARY selection(zwp_primary_selection_v1、M21)。実装は c/fluorite_wayland.cpp。
 * WaylandC.init が成功した後に init する。Wayland でない・コンポジタが対応していない場合は init が false を返し、何も使わない。
 */
object PrimaryC:
  import PrimaryX.*

  def init(): Boolean = fl_ps_init() != 0

  /** PrimarySelection として渡す口。 */
  val backend: PrimarySelection = new PrimarySelection:
    def available = true
    def set(text: String): Unit = if text.nonEmpty then Zone { (z: Zone) ?=> fl_ps_set(toCString(text)(using z)); () }
    def owns: Boolean = fl_ps_owns() != 0
    def hasExternal: Boolean = fl_ps_has_external() != 0
    def request(): Boolean = fl_ps_request() != 0
    def poll(): Int = fl_ps_poll()
    def result(): String =
      val n = fl_ps_result_len()
      if n <= 0 then ""
      else
        Zone { (z: Zone) ?=>
          val buf = alloc[CChar](n + 1)(using z)
          fl_ps_result(buf, n + 1)
          fromCString(buf)
        }
    def ack(): Unit = fl_ps_ack()
