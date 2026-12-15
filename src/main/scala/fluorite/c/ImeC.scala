package fluorite.c

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

@extern
private[c] object ImeX:
  def fl_im_init(): CInt = extern
  def fl_im_enable(): Unit = extern
  def fl_im_disable(): Unit = extern
  def fl_im_set_surrounding(text: CString, cursor: CInt, anchor: CInt): Unit = extern
  def fl_im_set_change_cause(cause: CUnsignedInt): Unit = extern
  def fl_im_set_content_type(hint: CUnsignedInt, purpose: CUnsignedInt): Unit = extern
  def fl_im_set_cursor_rect(x: CInt, y: CInt, w: CInt, h: CInt): Unit = extern
  def fl_im_commit(): CUnsignedInt = extern
  def fl_im_next(kind: Ptr[CInt], a: Ptr[CInt], b: Ptr[CInt]): CInt = extern
  def fl_im_text(buf: Ptr[CChar], cap: CInt): CInt = extern

/**
 * Wayland の zwp_text_input_v3(IME 連携、M20)。実装は c/fluorite_wayland.cpp。
 * Wayland でない(X11 / XWayland)・コンポジタが対応していない場合は init が false を返し、何も使わない(X11 は GLFW の XIM のまま)。
 * イベントは C 側のキューに溜まり、next で取り出す(コールバックは使わない)。
 */
object ImeC:
  import ImeX.*

  /** text_input_v3 から届いたイベント。kind: 1 = enter, 2 = leave, 3 = preedit_string(a = cursor_begin, b = cursor_end, text),
   *  4 = commit_string(text), 5 = delete_surrounding_text(a = before, b = after), 6 = done(a = serial)。 */
  final case class Event(kind: Int, a: Int, b: Int, text: String)

  /** WaylandC.init が成功した後に呼ぶ。text_input を作れたら true。 */
  def init(): Boolean = fl_im_init() != 0
  def enable(): Unit = fl_im_enable()
  def disable(): Unit = fl_im_disable()
  /** text は 4000 バイトまで(超える分は呼び出し側で切る)。cursor / anchor は UTF-8 のバイト位置。 */
  def setSurrounding(text: String, cursor: Int, anchor: Int): Unit =
    Zone { (z: Zone) ?=> fl_im_set_surrounding(toCString(text)(using z), cursor, anchor) }
  def setChangeCause(cause: Int): Unit = fl_im_set_change_cause(cause.toUInt)
  def setContentType(hint: Int, purpose: Int): Unit = fl_im_set_content_type(hint.toUInt, purpose.toUInt)
  def setCursorRect(x: Int, y: Int, w: Int, h: Int): Unit = fl_im_set_cursor_rect(x, y, w, h)
  /** commit を送り、その通し番号(done の serial と突き合わせる)を返す。 */
  def commit(): Int = fl_im_commit().toInt

  private val TextCap = 2048

  /** 溜まったイベントを 1 つ取り出す。無ければ null。 */
  def next(): Event =
    val v = stackalloc[CInt](3)
    if fl_im_next(v, v + 1, v + 2) == 0 then null
    else
      val buf = stackalloc[CChar](TextCap)
      val n = fl_im_text(buf, TextCap)
      val text = if n > 0 then fromCString(buf) else ""
      Event(!v, !(v + 1), !(v + 2), text)
