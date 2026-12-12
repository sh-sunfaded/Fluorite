package fluorite.app

/**
 * 適応 frame 間隔(M13)。PTY が出力を流し続けている間、前回の転送から何 ms 空けてから描くかを決める。
 *
 * 間隔 = clamp(コストの EMA × factor, minMs, maxMs)。コストは直近のフレームの「描画 + swap」の所要時間(ms)。
 * 描画が重いほど間隔が伸び、軽いほど下限(minMs)に近づく。minMs = 0 なら間引きなし(常に 0)。
 * 出力バックログが大きい(この間隔の間に読んだバイト数が backlogBytes 以上)ときは、間隔を下限へ弱める。
 * バックログが捌ければ(読んだ量が減れば)次の判定で元に戻る。
 */
final class FramePacer(val minMs: Int, val maxMs: Int, val factor: Double = 2.0, val alpha: Double = 0.25, val backlogBytes: Int = 1 << 20):
  require(minMs >= 0 && maxMs >= minMs)

  private var ema = 0.0
  private var seeded = false

  /** 直近フレームのコスト(描画 + swap、ms)を取り込む。 */
  def observe(costMs: Double): Unit =
    if seeded then ema += alpha * (costMs - ema)
    else
      ema = costMs
      seeded = true

  def costEma: Double = ema

  /** 適応した間隔(ms)。バックログを考えない値。 */
  def adaptiveMs: Int =
    if minMs == 0 then 0
    else math.min(maxMs, math.max(minMs, math.ceil(ema * factor).toInt))

  /** 実際に使う間隔。bytesSincePresent = 前回の転送以降に読んだバイト数(未処理出力の目安)。 */
  def intervalMs(bytesSincePresent: Long): Int =
    if minMs == 0 then 0
    else if bytesSincePresent >= backlogBytes then minMs
    else adaptiveMs
