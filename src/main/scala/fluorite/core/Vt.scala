package fluorite.core

/**
 * VT パーサ(M2)。alacritty/vte 0.15 の状態機械(Paul Williams の DEC ANSI パーサ)と同じ挙動を純 Scala で実装する。
 *
 * vte と同じ点:
 *  - 7bit 系のみ。Ground の 0x80-0x9F は UTF-8 としてデコードし、孤立バイト/U+0080-U+009F は execute に渡す
 *    (8bit C1 での CSI/OSC/DCS 開始は行わない)。非 Ground 状態では 0x9C(DCS passthrough の終端)以外の C1 は無視
 *  - CSI の private marker(`<=>?`)は intermediates に入る(例: `CSI ? 1049 h` → intermediates = "?")
 *  - SOS/PM/APC は ST か ESC \ まで読み捨てる(ハンドラには何も渡さない)
 *  - OSC は BEL と ESC \ の両方で終端し、`bellTerminated` で区別する。ESC \ の場合は OSC の dispatch の後に
 *    ESC \ 自体が escDispatch(byte = '\\')として通知される
 *
 * vte と異なる点(意図的):
 *  - print の引数は Int(コードポイント)。Scala の Char は 16bit で、絵文字などを表せないため
 *  - execute の引数は Int(0x00-0x9F)。Scala の Byte は符号付きで C1 が負数になるため
 *  - OSC のバッファ上限は 1 MiB(vte の std 版は無制限)。超過分は捨てる
 *  - vte に無い SOS/PM/APC 専用の通知は無い(必要になった時点で拡張する)
 */
enum ParserState:
  case Ground, Escape, EscapeIntermediate
  case CsiEntry, CsiParam, CsiIntermediate, CsiIgnore
  case DcsEntry, DcsParam, DcsIntermediate, DcsPassthrough, DcsIgnore
  case OscString
  /** SOS / PM / APC は vte と同様に 1 状態で扱う。 */
  case SosPmApcString

/**
 * CSI / DCS のパラメータ列。最大 32 個(サブパラメータも 1 個と数える)。値は 0..65535 に飽和する。
 * `a;b:c:d;e` は 3 つのパラメータ `[a] [b,c,d] [e]` になる。
 */
final class Params:
  private val vals = new Array[Int](Params.Max)
  /** 各パラメータの先頭位置に、そのパラメータが持つ値の数(サブパラメータ込み)を入れる。 */
  private val subs = new Array[Int](Params.Max)
  private var curSub = 0
  private var n = 0
  /** トップレベルのパラメータの先頭位置(count を最初に呼んだ時に作る。-1 = 未作成)。 */
  private val tops = new Array[Int](Params.Max)
  private var topN = -1
  /** サブパラメータ(`:`)を 1 つも含まない(M12)。そのとき top-level の i 番目は vals(i) で、count = length。 */
  private var plainP = true

  /** パラメータ + サブパラメータの総数。 */
  def length: Int = n
  def isEmpty: Boolean = n == 0
  def isFull: Boolean = n == Params.Max

  private[core] def clear(): Unit =
    curSub = 0
    n = 0
    topN = -1
    plainP = true

  private[core] def push(item: Int): Unit =
    subs(n - curSub) = curSub + 1
    vals(n) = item
    curSub = 0
    n += 1
    topN = -1

  private[core] def extend(item: Int): Unit =
    subs(n - curSub) = curSub + 1
    vals(n) = item
    curSub += 1
    n += 1
    topN = -1
    plainP = false

  // ---- 割り当てなしの読み出し(M10: ホットパスで toVector を作らないため)

  /** トップレベルのパラメータの数(toVector.length と同じ)。 */
  def count: Int =
    if plainP then n
    else
      if topN < 0 then
        var i = 0
        var k = 0
        while i < n do
          tops(k) = i
          k += 1
          i += subs(i)
        topN = k
      topN

  /** トップレベルのパラメータ i の先頭の値(toVector(i)(0) と同じ)。i は count 未満。 */
  def value(i: Int): Int =
    if plainP then vals(i)
    else
      count: Unit
      vals(tops(i))

  /** トップレベルのパラメータ i の値の数(サブパラメータ込み。toVector(i).length と同じ)。 */
  def subCount(i: Int): Int =
    if plainP then 1
    else
      count: Unit
      subs(tops(i))

  /** トップレベルのパラメータ i の j 番目の値(toVector(i)(j) と同じ)。 */
  def sub(i: Int, j: Int): Int =
    count: Unit
    vals(tops(i) + j)

  /** トップレベルのパラメータごとの値(サブパラメータ込み)。 */
  def toVector: Vector[Vector[Int]] =
    val out = Vector.newBuilder[Vector[Int]]
    var i = 0
    while i < n do
      val k = subs(i)
      out += Vector.tabulate(k)(j => vals(i + j))
      i += k
    out.result()

  override def toString: String = toVector.map(_.mkString(":")).mkString("[", ";", "]")

object Params:
  val Max = 32

/**
 * パーサからの意味イベント。M3 で Grid がこれを実装する。全メソッドの既定実装は何もしない。
 * 引数の配列(intermediates, osc params)はパーサが再利用しないので保持してよいが、`Params` は次の dispatch で書き換わる。
 */
trait TermHandler:
  /** 表示可能な文字(コードポイント)。DEL(0x7F)も vte と同様に print で届く。 */
  def print(codePoint: Int): Unit = ()

  /**
   * 印字可能な ASCII(0x20-0x7E)の連続 bytes[from, until)。既定は 1 文字ずつ print する。
   * まとめて書けるハンドラ(Grid)は上書きして速くする。結果は print を順に呼んだ時と同じでなければならない。
   */
  def printAscii(bytes: Array[Byte], from: Int, until: Int): Unit =
    var i = from
    while i < until do
      print(bytes(i).toInt)
      i += 1

  /** C0(0x00-0x1F)、C1(0x80-0x9F)の制御機能。 */
  def execute(b: Int): Unit = ()

  /** ESC [intermediates] byte。 */
  def escDispatch(intermediates: Array[Byte], ignore: Boolean, byte: Int): Unit = ()

  /** CSI params [intermediates] action。private marker(`?` 等)は intermediates の先頭に入る。 */
  def csiDispatch(params: Params, intermediates: Array[Byte], ignore: Boolean, action: Char): Unit = ()

  /**
   * M12: パーサの CSI fast-path 用。intermediates も private marker も `:` も無い、数字と `;` だけの CSI(SGR / CUP / CUF / EL など)。
   * `csiDispatch(params, 空, false, action)` と同じ結果にならなければならない。既定はそのまま転送する。
   */
  def csiSimple(params: Params, action: Char): Unit = csiDispatch(params, VtParser.NoIntermediates, false, action)

  /**
   * M12: Ground の ESC を含まない UTF-8 の連続を一括デコードした結果(コードポイント cps[from, until))。C0(< 0x20)・C1(0x80-0x9F)は
   * 含む。既定は print / execute を順に呼ぶ(パーサの 1 バイトずつの経路と同じ結果になる)。
   */
  def printRun(cps: Array[Int], from: Int, until: Int): Unit =
    var i = from
    while i < until do
      val cp = cps(i)
      if cp < 0x20 || (cp >= 0x80 && cp <= 0x9f) then execute(cp) else print(cp)
      i += 1

  /** OSC。params は `;` 区切り(最大 16 個)。 */
  def oscDispatch(params: Array[Array[Byte]], bellTerminated: Boolean): Unit = ()

  /** DCS の開始(final 文字が来た時点)。以降の本体は put、終端で unhook。 */
  def hook(params: Params, intermediates: Array[Byte], ignore: Boolean, action: Char): Unit = ()
  def put(b: Int): Unit = ()
  def unhook(): Unit = ()

  /** true を返すと `advanceUntilTerminated` が次のバイトの前で止まる(同期更新などで使う)。 */
  def terminated: Boolean = false

/** バイト列状態機械。単スレッド前提。 */
final class VtParser(handler: TermHandler):
  import ParserState.*
  import VtParser.*

  /**
   * ハンドラが Grid ならその参照(それ以外は null)。advance の速い経路(印字の run・Ground の C0・CSI fast-path)では
   * final クラスの Grid を直接呼び、トレイト TermHandler 経由の動的ディスパッチを避ける(LF scroll のプロファイルで約 6%)。
   */
  private val grid: Grid = handler match
    case g: Grid => g
    case _ => null

  private val MaxIntermediates = 2
  private val MaxOscParams = 16
  private val MaxOscRaw = 1 << 20

  /** 状態は Int で持つ(enum の比較より分岐が速い)。値は ParserState の ordinal。 */
  private var st: Int = Ground.ordinal

  private val intermediates = new Array[Byte](MaxIntermediates)
  private var intermediateIdx = 0
  private val params = new Params
  private var param = 0
  private var ignoring = false

  private var oscRaw = new Array[Byte](256)
  private var oscLen = 0
  private val oscStart = new Array[Int](MaxOscParams)
  private val oscEnd = new Array[Int](MaxOscParams)
  private var oscNum = 0

  // UTF-8 デコーダ(Ground のみ)。utf8Count > 0 なら途中。
  private var utf8Count = 0
  private var utf8Need = 0
  private var utf8Cp = 0
  private var utf8Lo = 0x80
  private var utf8Hi = 0xbf

  /** 一括 UTF-8 デコードの出力(M12)。 */
  private val cpBuf = new Array[Int](65536)

  /** どのシーケンスの途中でもなく、UTF-8 の途中でもない。 */
  def isIdle: Boolean = st == SGround && utf8Count == 0

  def reset(): Unit =
    st = SGround
    utf8Count = 0
    resetParams()
    oscLen = 0
    oscNum = 0

  /** 旧 API 互換。 */
  def feed(bytes: Array[Byte]): Unit = advance(bytes, 0, bytes.length)

  def advance(bytes: Array[Byte]): Unit = advance(bytes, 0, bytes.length)

  def advance(bytes: Array[Byte], off: Int, len: Int): Unit =
    var i = off
    val end = off + len
    while i < end do
      val b = bytes(i) & 0xff
      if st == SGround && utf8Count == 0 && b >= 0x20 && b < 0x7f then
        // 印字可能な ASCII の連続はまとめて渡す(1 文字ずつの print と同じ結果になる)
        // 残りが VecAsciiMin バイト以上なら C の AVX2 カーネル(simdsn_u8_ascii_run)で run の終わりを探す。短い残りは 1 バイトずつの方が速い
        var j = i + 1
        if end - j >= VtParser.VecAsciiMin then j += fluorite.c.SimdC.asciiRun(bytes, j, end)
        else while j < end && { val c = bytes(j); c >= 0x20 && c < 0x7f } do j += 1
        if grid ne null then grid.printAscii(bytes, i, j) else handler.printAscii(bytes, i, j)
        i = j
      else if b >= 0x80 && st == SGround && utf8Count == 0 then
        // M12: 非 ASCII を含む run は ESC の手前まで C の一括デコーダ(simdutf)に通す。途中で切れた末尾だけ 1 バイトずつの経路へ
        val n = fluorite.c.Utf8C.decode(bytes, i, math.min(end - i, cpBuf.length), cpBuf)
        val used = fluorite.c.Utf8C.consumed
        if used > 0 then
          if grid ne null then grid.printRun(cpBuf, 0, n) else handler.printRun(cpBuf, 0, n)
          i += used
        else
          step(b)
          i += 1
      else if b < 0x20 && b != 0x1b && st == SGround && utf8Count == 0 then
        // Ground の C0(CR / LF など)は状態機械を通さずに execute(ground() の b < 0x20 の枝と同じ)
        if grid ne null then grid.execute(b) else handler.execute(b)
        i += 1
      else if b == 0x1b && st == SGround && utf8Count == 0 then
        val j = csiFast(bytes, i, end)
        if j > i then i = j
        else
          step(b)
          i += 1
      else
        step(b)
        i += 1

  /**
   * M12 の CSI fast-path。bytes(i) = ESC で Ground の時、`ESC [ 数字と ; ... 終端(0x40-0x7e)` を状態機械を通さず 1 回で読んで
   * handler.csiSimple に渡す。読めたら終端の次の位置、読めなければ(別の文字・32 個超のパラメータ・チャンクの途中で終わる)i を返し、
   * 呼び出し側が 1 バイトずつの経路に戻る(この時点では状態を何も変えていない)。結果は状態機械を通した時と同じ。
   * Ghostty の stream.zig に倣って、先頭のプライベートマーカー(`? > < =`、DECSET の `ESC [ ? 25 h` など)と
   * サブパラメータ(`:`、`ESC [ 38 : 2 :: r : g : b m` など)もこの経路で読む。マーカーは intermediates 1 個として渡す
   * (状態機械の csiEntry が collect するのと同じ)。2 個目以降のマーカーなど、状態機械が ignore にする形は読まずに戻る。
   */
  private def csiFast(bytes: Array[Byte], i: Int, end: Int): Int =
    if i + 2 >= end || bytes(i + 1) != '[' then i
    else
      params.clear()
      var pv = 0
      var j = i + 2
      val m = bytes(j).toInt
      val marker = if m >= 0x3c && m <= 0x3f then m else 0
      if marker != 0 then j += 1
      var result = i
      var go = true
      while go && j < end do
        val c = bytes(j).toInt
        if c >= 0x30 && c <= 0x39 then
          pv = math.min(math.min(pv * 10, 0xffff) + (c - 0x30), 0xffff)
          j += 1
        else if c == 0x3b then
          if params.isFull then go = false
          else
            params.push(pv)
            pv = 0
            j += 1
        else if c == 0x3a then
          if params.isFull then go = false
          else
            params.extend(pv)
            pv = 0
            j += 1
        else if c >= 0x40 && c <= 0x7e then
          if !params.isFull then
            params.push(pv)
            param = 0
            intermediateIdx = 0
            ignoring = false
            if marker == 0 then
              if grid ne null then grid.csiSimple(params, c.toChar) else handler.csiSimple(params, c.toChar)
            else
              val im = VtParser.OneIntermediate(marker)
              if grid ne null then grid.csiDispatch(params, im, false, c.toChar) else handler.csiDispatch(params, im, false, c.toChar)
            result = j + 1
          go = false
        else go = false
      result

  /** handler.terminated が true になったら止まる。処理したバイト数を返す。 */
  def advanceUntilTerminated(bytes: Array[Byte], off: Int, len: Int): Int =
    var i = 0
    while i < len && !handler.terminated do
      step(bytes(off + i) & 0xff)
      i += 1
    i

  private def step(b: Int): Unit =
    if st == SGround then ground(b) else nonGround(b)

  // ---------------------------------------------------------------- Ground / UTF-8

  private def ground(b: Int): Unit =
    var pending = true // b をまだ処理していない
    if utf8Count > 0 then
      if b >= utf8Lo && b <= utf8Hi then
        utf8Cp = (utf8Cp << 6) | (b & 0x3f)
        utf8Lo = 0x80
        utf8Hi = 0xbf
        utf8Need -= 1
        pending = false
        if utf8Need == 0 then
          utf8Count = 0
          val cp = utf8Cp
          if cp <= 0x9f then handler.execute(cp) else handler.print(cp)
      else
        // 不正な継続: 途中まで読んだ分を U+FFFD 1 個にして、b は改めて処理する
        utf8Count = 0
        handler.print(0xfffd)
    if pending then
      if b < 0x80 then
        if b == 0x1b then
          st = SEscape
          resetParams()
        else if b < 0x20 then handler.execute(b)
        else handler.print(b)
      else if b >= 0xc2 && b <= 0xf4 then
        utf8Count = 1
        utf8Lo = 0x80
        utf8Hi = 0xbf
        if b <= 0xdf then
          utf8Need = 1
          utf8Cp = b & 0x1f
        else if b <= 0xef then
          utf8Need = 2
          utf8Cp = b & 0x0f
          if b == 0xe0 then utf8Lo = 0xa0
          else if b == 0xed then utf8Hi = 0x9f
        else
          utf8Need = 3
          utf8Cp = b & 0x07
          if b == 0xf0 then utf8Lo = 0x90
          else if b == 0xf4 then utf8Hi = 0x8f
      else if b <= 0x9f then handler.execute(b) // 孤立した C1 バイト
      else handler.print(0xfffd) // 孤立した継続バイト / 不正な先頭バイト

  // ---------------------------------------------------------------- 非 Ground

  private def nonGround(b: Int): Unit =
    (st: @scala.annotation.switch) match
      case SCsiEntry => csiEntry(b)
      case SCsiIgnore => csiIgnore(b)
      case SCsiIntermediate => csiIntermediate(b)
      case SCsiParam => csiParam(b)
      case SDcsEntry => dcsEntry(b)
      case SDcsIgnore => anywhere(b)
      case SDcsIntermediate => dcsIntermediate(b)
      case SDcsParam => dcsParam(b)
      case SDcsPassthrough => dcsPassthrough(b)
      case SEscape => esc(b)
      case SEscapeIntermediate => escIntermediate(b)
      case SOscString => oscString(b)
      case SSosPmApcString => anywhere(b)
      case _ => ground(b)

  private def isC0Execute(b: Int): Boolean =
    (b >= 0x00 && b <= 0x17) || b == 0x19 || (b >= 0x1c && b <= 0x1f)

  private def anywhere(b: Int): Unit =
    if b == 0x18 || b == 0x1a then
      handler.execute(b)
      st = SGround
    else if b == 0x1b then
      resetParams()
      st = SEscape

  private def csiEntry(b: Int): Unit =
    if isC0Execute(b) then handler.execute(b)
    else if b >= 0x20 && b <= 0x2f then
      collect(b)
      st = SCsiIntermediate
    else if b >= 0x30 && b <= 0x39 then
      paramNext(b)
      st = SCsiParam
    else if b == 0x3a then
      subparam()
      st = SCsiParam
    else if b == 0x3b then
      nextParam()
      st = SCsiParam
    else if b >= 0x3c && b <= 0x3f then
      collect(b)
      st = SCsiParam
    else if b >= 0x40 && b <= 0x7e then csiDispatch(b)
    else anywhere(b)

  private def csiIgnore(b: Int): Unit =
    if isC0Execute(b) then handler.execute(b)
    else if b >= 0x20 && b <= 0x3f then ()
    else if b >= 0x40 && b <= 0x7e then st = SGround
    else if b == 0x7f then ()
    else anywhere(b)

  private def csiIntermediate(b: Int): Unit =
    if isC0Execute(b) then handler.execute(b)
    else if b >= 0x20 && b <= 0x2f then collect(b)
    else if b >= 0x30 && b <= 0x3f then st = SCsiIgnore
    else if b >= 0x40 && b <= 0x7e then csiDispatch(b)
    else anywhere(b)

  private def csiParam(b: Int): Unit =
    if isC0Execute(b) then handler.execute(b)
    else if b >= 0x20 && b <= 0x2f then
      collect(b)
      st = SCsiIntermediate
    else if b >= 0x30 && b <= 0x39 then paramNext(b)
    else if b == 0x3a then subparam()
    else if b == 0x3b then nextParam()
    else if b >= 0x3c && b <= 0x3f then st = SCsiIgnore
    else if b >= 0x40 && b <= 0x7e then csiDispatch(b)
    else if b == 0x7f then ()
    else anywhere(b)

  private def dcsEntry(b: Int): Unit =
    if isC0Execute(b) then ()
    else if b >= 0x20 && b <= 0x2f then
      collect(b)
      st = SDcsIntermediate
    else if b >= 0x30 && b <= 0x39 then
      paramNext(b)
      st = SDcsParam
    else if b == 0x3a then
      subparam()
      st = SDcsParam
    else if b == 0x3b then
      nextParam()
      st = SDcsParam
    else if b >= 0x3c && b <= 0x3f then
      collect(b)
      st = SDcsParam
    else if b >= 0x40 && b <= 0x7e then hookAction(b)
    else if b == 0x7f then ()
    else anywhere(b)

  private def dcsIntermediate(b: Int): Unit =
    if isC0Execute(b) then ()
    else if b >= 0x20 && b <= 0x2f then collect(b)
    else if b >= 0x30 && b <= 0x3f then st = SDcsIgnore
    else if b >= 0x40 && b <= 0x7e then hookAction(b)
    else if b == 0x7f then ()
    else anywhere(b)

  private def dcsParam(b: Int): Unit =
    if isC0Execute(b) then ()
    else if b >= 0x20 && b <= 0x2f then
      collect(b)
      st = SDcsIntermediate
    else if b >= 0x30 && b <= 0x39 then paramNext(b)
    else if b == 0x3a then subparam()
    else if b == 0x3b then nextParam()
    else if b >= 0x3c && b <= 0x3f then st = SDcsIgnore
    else if b >= 0x40 && b <= 0x7e then hookAction(b)
    else if b == 0x7f then ()
    else anywhere(b)

  private def dcsPassthrough(b: Int): Unit =
    if (b >= 0x00 && b <= 0x17) || b == 0x19 || (b >= 0x1c && b <= 0x7e) then handler.put(b)
    else if b == 0x18 || b == 0x1a then
      handler.unhook()
      handler.execute(b)
      st = SGround
    else if b == 0x1b then
      handler.unhook()
      resetParams()
      st = SEscape
    else if b == 0x9c then
      handler.unhook()
      st = SGround
    // 0x7f とその他の 0x80 以上は無視

  private def esc(b: Int): Unit =
    if isC0Execute(b) then handler.execute(b)
    else if b >= 0x20 && b <= 0x2f then
      collect(b)
      st = SEscapeIntermediate
    else if b == 0x50 then
      resetParams()
      st = SDcsEntry
    else if b == 0x58 || b == 0x5e || b == 0x5f then st = SSosPmApcString
    else if b == 0x5b then
      resetParams()
      st = SCsiEntry
    else if b == 0x5d then
      oscLen = 0
      oscNum = 0
      st = SOscString
    else if (b >= 0x30 && b <= 0x7e) then
      // 0x30-0x4f, 0x51-0x57, 0x59-0x5a, 0x5c, 0x60-0x7e(上で個別処理した 0x50/0x58/0x5b/0x5d/0x5e/0x5f を除く)
      escDispatch(b)
    else if b == 0x18 || b == 0x1a then
      handler.execute(b)
      st = SGround
    // 0x1b(Escape のまま)、0x7f、0x80 以上は無視

  private def escIntermediate(b: Int): Unit =
    if isC0Execute(b) then handler.execute(b)
    else if b >= 0x20 && b <= 0x2f then collect(b)
    else if b >= 0x30 && b <= 0x7e then escDispatch(b)
    else if b == 0x7f then ()
    else anywhere(b)

  private def oscString(b: Int): Unit =
    if (b >= 0x00 && b <= 0x06) || (b >= 0x08 && b <= 0x17) || b == 0x19 || (b >= 0x1c && b <= 0x1f) then ()
    else if b == 0x07 then
      oscFinish(b)
      st = SGround
    else if b == 0x18 || b == 0x1a then
      oscFinish(b)
      handler.execute(b)
      st = SGround
    else if b == 0x1b then
      oscFinish(b)
      resetParams()
      st = SEscape
    else if b == 0x3b then oscPutParam()
    else oscPut(b)

  // ---------------------------------------------------------------- アクション

  private def resetParams(): Unit =
    intermediateIdx = 0
    ignoring = false
    param = 0
    params.clear()

  private def collect(b: Int): Unit =
    if intermediateIdx == MaxIntermediates then ignoring = true
    else
      intermediates(intermediateIdx) = b.toByte
      intermediateIdx += 1

  private def subparam(): Unit =
    if params.isFull then ignoring = true
    else
      params.extend(param)
      param = 0

  private def nextParam(): Unit =
    if params.isFull then ignoring = true
    else
      params.push(param)
      param = 0

  private def paramNext(b: Int): Unit =
    if params.isFull then ignoring = true
    else
      param = math.min(param * 10, 0xffff)
      param = math.min(param + (b - '0'), 0xffff)

  /**
   * intermediates の配列。ハンドラが保持してよい約束なので、0 個と 1 個の時は使い回しの配列(中身を変えない)を渡し、
   * 2 個の時だけ新しく作る(CSI ごとの割り当てを無くす)。
   */
  private def currentIntermediates(): Array[Byte] =
    if intermediateIdx == 0 then VtParser.NoIntermediates
    else if intermediateIdx == 1 then VtParser.OneIntermediate(intermediates(0) & 0xff)
    else java.util.Arrays.copyOf(intermediates, intermediateIdx)

  private def csiDispatch(b: Int): Unit =
    if params.isFull then ignoring = true else params.push(param)
    handler.csiDispatch(params, currentIntermediates(), ignoring, b.toChar)
    st = SGround

  private def hookAction(b: Int): Unit =
    if params.isFull then ignoring = true else params.push(param)
    handler.hook(params, currentIntermediates(), ignoring, b.toChar)
    st = SDcsPassthrough

  private def escDispatch(b: Int): Unit =
    handler.escDispatch(currentIntermediates(), ignoring, b)
    st = SGround

  private def oscPut(b: Int): Unit =
    if oscLen < MaxOscRaw then
      if oscLen == oscRaw.length then oscRaw = java.util.Arrays.copyOf(oscRaw, math.min(oscRaw.length * 2, MaxOscRaw))
      oscRaw(oscLen) = b.toByte
      oscLen += 1

  /** `;` は oscRaw に入れず、パラメータの境界だけ記録する(vte と同じ)。 */
  private def oscPutParam(): Unit =
    val idx = oscLen
    if oscNum == 0 then
      oscStart(0) = 0
      oscEnd(0) = idx
      oscNum = 1
    else if oscNum < MaxOscParams then
      oscStart(oscNum) = oscEnd(oscNum - 1)
      oscEnd(oscNum) = idx
      oscNum += 1

  private def oscFinish(terminator: Int): Unit =
    oscPutParam()
    val out = new Array[Array[Byte]](oscNum)
    var i = 0
    while i < oscNum do
      out(i) = java.util.Arrays.copyOfRange(oscRaw, oscStart(i), oscEnd(i))
      i += 1
    handler.oscDispatch(out, terminator == 0x07)
    oscLen = 0
    oscNum = 0

object VtParser:
  /** ASCII run の終わりを C のカーネルで探す最小の残りバイト数(これより短い残りは Scala の 1 バイトずつ)。 */
  private final val VecAsciiMin = 32
  // 状態の番号(ParserState の ordinal と同じ順)
  private final val SGround = 0
  private final val SEscape = 1
  private final val SEscapeIntermediate = 2
  private final val SCsiEntry = 3
  private final val SCsiParam = 4
  private final val SCsiIntermediate = 5
  private final val SCsiIgnore = 6
  private final val SDcsEntry = 7
  private final val SDcsParam = 8
  private final val SDcsIntermediate = 9
  private final val SDcsPassthrough = 10
  private final val SDcsIgnore = 11
  private final val SOscString = 12
  private final val SSosPmApcString = 13

  private[core] val NoIntermediates: Array[Byte] = new Array[Byte](0)
  private[core] val OneIntermediate: Array[Array[Byte]] = Array.tabulate(256)(b => Array(b.toByte))
