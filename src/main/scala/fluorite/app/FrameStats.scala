package fluorite.app

/**
 * frame pacing の自前計装(M11)。「PTY から読んだ時刻 → swapBuffers した時刻」の差を 1ms 階級のヒストグラムにする。
 * 読んだ後、次の present までの最初の読み取りだけを起点にする(同じフレームに入る後続の読み取りは数えない)。
 * 環境変数 FLUORITE_FRAME_STATS=1 のときだけ Gui が有効にする。
 */
final class FrameStats:
  private val MaxBin = 100
  private val bins = new Array[Int](MaxBin + 1)
  private var pendingNs = 0L
  private var count = 0

  /** PTY を読んだ。 */
  def onRead(nowNs: Long): Unit = if pendingNs == 0L then pendingNs = nowNs

  /** swapBuffers した。読み取りが溜まっていれば、その遅延を記録する。 */
  def onPresent(nowNs: Long): Unit =
    if pendingNs != 0L then
      val ms = ((nowNs - pendingNs) / 1000000L).toInt
      bins(math.min(math.max(ms, 0), MaxBin)) += 1
      count += 1
      pendingNs = 0L

  def samples: Int = count

  // M12: 時間の内訳(PTY 読み取り + パース / 描画(Damage + 頂点生成 + GL)/ swapBuffers)
  private var feedNs = 0L
  private var renderNs = 0L
  private var swapNs = 0L
  private var readBytes = 0L
  private var reads = 0
  private var renders = 0
  def addFeed(ns: Long, bytes: Int): Unit =
    feedNs += ns
    readBytes += bytes
    reads += 1
  def addRender(ns: Long, drew: Boolean): Unit =
    renderNs += ns
    if drew then renders += 1
  def addSwap(ns: Long): Unit = swapNs += ns
  /** Renderer 内の内訳(dirty 検出 / 行の組み立て / flush)。 */
  var rendererSplit = ""
  var eglInfo = ""

  /** 分位点(ms の階級の下端)。サンプルが無ければ -1。 */
  def percentile(p: Double): Int =
    if count == 0 then -1
    else
      val target = math.max(1, math.ceil(p * count).toInt)
      var acc = 0
      var i = 0
      while i <= MaxBin do
        acc += bins(i)
        if acc >= target then return i
        i += 1
      MaxBin

  def report(): String =
    val sb = new java.lang.StringBuilder
    sb.append(s"frame stats: PTY read -> swapBuffers latency, $count sample(s)")
    if count > 0 then
      sb.append(s", p50=${percentile(0.5)}ms p99=${percentile(0.99)}ms max=${bins.lastIndexWhere(_ > 0)}ms\n")
      var i = 0
      while i <= MaxBin do
        if bins(i) > 0 then sb.append(f"  ${i}%3d${if i == MaxBin then "+" else " "}ms ${bins(i)}%7d ${"#" * math.max(1, (50L * bins(i) / count).toInt)}\n")
        i += 1
    else sb.append('\n')
    if eglInfo.nonEmpty then sb.append(s"frame stats: $eglInfo\n")
    if rendererSplit.nonEmpty then sb.append(s"frame stats: renderer split $rendererSplit\n")
    sb.append(f"frame stats: time split feed(read+parse)=${feedNs / 1e6}%.0fms render=${renderNs / 1e6}%.0fms swap=${swapNs / 1e6}%.0fms; $reads read(s) / $readBytes bytes, $renders frame(s) drawn\n")
    sb.toString
