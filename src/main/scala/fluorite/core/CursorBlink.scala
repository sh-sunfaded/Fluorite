package fluorite.core

/**
 * カーソルの点滅の状態(M9)。タイマー(スレッド)は使わず、イベントループが毎回 `update(now, enabled)` で時刻を渡して
 * 位相を求める。操作(キー入力・カーソル移動)があると `reset` で「点灯」から数え直し、最後の操作から timeoutMs 経つと
 * 点灯のまま止まる(alacritty の blink_timeout)。
 */
final class CursorBlink(var intervalMs: Long = 750L, var timeoutMs: Long = 5000L):
  private var epoch = 0L
  private var on = true

  /** 今、点灯しているか(点滅しない時は常に true)。 */
  def visible: Boolean = on

  /** 操作があった。ここから点灯で数え直す。 */
  def reset(now: Long): Unit =
    epoch = now
    on = true

  /** 時刻を進めて位相を更新する。表示が変わったら true。 */
  def update(now: Long, enabled: Boolean): Boolean =
    val next =
      if !enabled || intervalMs <= 0 then true
      else
        val t = now - epoch
        if t < 0 || (timeoutMs > 0 && t >= timeoutMs) then true
        else (t / intervalMs) % 2 == 0
    val changed = next != on
    on = next
    changed

  /** 次に位相が変わる時刻(ms)。変わらないなら None(待ち時間の計算用)。 */
  def nextChange(now: Long, enabled: Boolean): Option[Long] =
    if !enabled || intervalMs <= 0 then None
    else
      val t = now - epoch
      if t < 0 || (timeoutMs > 0 && t >= timeoutMs) then None
      else Some(epoch + (t / intervalMs + 1) * intervalMs)
