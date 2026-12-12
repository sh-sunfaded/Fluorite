package fluorite.render

import java.util.LinkedHashMap

/**
 * グリフアトラス(R8 テクスチャ)。1 グリフ = 1 スロット(全角 2 セル分が入る固定サイズ + 1px のパディング)。
 * 満杯なら LRU で最も使われていないスロットを再利用する。
 * 再利用するスロットが「現在の描画バッチで既に使われている」場合は onFlush でバッチを描き切ってから上書きする。
 */
final class GlyphAtlas(font: Font, textureSize: Int = 1024, maxSlots: Int = Int.MaxValue):
  /** アトラス内の 1 グリフ(セルを覆うクアッドの uv)。 */
  final class Entry(val slot: Int, val u0: Float, val v0: Float, val u1: Float, val v1: Float):
    var batch = -1
    /** このグリフを最後に使ったフレーム(M13: 今のフレームで使ったものは追い出さない)。 */
    var frame = -1

  private val cw = font.cellWidth
  private val ch = font.cellHeight
  private val slotW = 2 * cw + 2
  private val slotH = ch + 2
  private val perRow = textureSize / slotW
  require(perRow > 0 && textureSize / slotH > 0, "atlas texture too small for this font")

  /** 使えるスロット数。 */
  val capacity: Int = math.min(perRow * (textureSize / slotH), maxSlots)
  require(capacity > 0)

  val texture: Int = Gl.genTexture()
  private val lru = new LinkedHashMap[Int, Entry](256, 0.75f, true)
  private var nextFree = 0
  private val freeSlots = scala.collection.mutable.ArrayBuffer.empty[Int]

  /** 現在のフレーム番号(Renderer が render の頭で nextFrame、終わりで endFrame を呼ぶ)。 */
  private var frameId = 0
  /** フレーム末尾の追い出しで、常に空けておくスロット数。フレーム内の新規グリフは普通これで足りる(追い出しが起きない)。 */
  val reserve: Int = math.max(1, math.min(256, capacity / 4))
  /** フレームの途中で追い出しが起きた回数(足りなかった時のフォールバック。テスト・計測用)。 */
  var midFrameEvictions = 0

  var hits = 0
  var misses = 0
  var evictions = 0

  /** 現在のバッチ番号。描画側が flush のたびに nextBatch で進める。 */
  var batchId = 0
  var onFlush: () => Unit = () => ()

  def nextBatch(): Unit = batchId += 1

  /** 新しいフレームの開始(これ以降に使ったグリフにこのフレームの印が付く)。 */
  def nextFrame(): Unit = frameId += 1

  /**
   * フレームの末尾(描画が済んだ後): 空きスロットが reserve に満たなければ、最も使われていない(今のフレームで使っていない)ものから
   * 追い出して空ける。フレームの途中では、空きがある限り追い出さない(参照中のグリフの UV を壊さない)。
   */
  def endFrame(): Unit =
    var free = freeSlots.size + (capacity - nextFree)
    if free < reserve then
      val it = lru.entrySet().iterator()
      while free < reserve && it.hasNext do
        val e = it.next()
        if e.getValue.frame != frameId then
          freeSlots += e.getValue.slot
          it.remove()
          evictions += 1
          free += 1
  def size: Int = lru.size

  Gl.bindTexture(Gl.GL_TEXTURE_2D, texture)
  Gl.pixelStore(Gl.GL_UNPACK_ALIGNMENT, 1)
  Gl.texImage2D(Gl.GL_TEXTURE_2D, Gl.GL_R8, textureSize, textureSize, Gl.GL_RED, Gl.GL_UNSIGNED_BYTE, new Array[Byte](textureSize * textureSize))
  Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_MIN_FILTER, Gl.GL_NEAREST)
  Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_MAG_FILTER, Gl.GL_NEAREST)
  Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_WRAP_S, Gl.GL_CLAMP_TO_EDGE)
  Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_WRAP_T, Gl.GL_CLAMP_TO_EDGE)

  private def key(cp: Int, span: Int, style: Int): Int = cp | ((span - 1) << 28) | (style << 29)

  /** グリフを探す(無ければラスタライズしてアップロード)。 */
  def lookup(cp: Int, span: Int, style: Int = 0): Entry =
    val k = key(cp, span, style)
    val found = lru.get(k)
    if found != null then
      hits += 1
      found.batch = batchId
      found.frame = frameId
      found
    else
      misses += 1
      val slot = allocSlot()
      val e = upload(slot, cp, span, style)
      e.batch = batchId
      e.frame = frameId
      lru.put(k, e)
      e

  private def allocSlot(): Int =
    if freeSlots.nonEmpty then freeSlots.remove(freeSlots.size - 1)
    else if nextFree < capacity then
      val s = nextFree
      nextFree += 1
      s
    else
      // 空きが無い(フレーム末尾の追い出しで足りなかった): 今のフレームで使っていない最も古いものを追い出す。無ければ最も古いもの。
      midFrameEvictions += 1
      var eldest: java.util.Map.Entry[Int, Entry] = null
      val it = lru.entrySet().iterator()
      val first = it.next()
      eldest = first
      var scan = first
      while scan.getValue.frame == frameId && it.hasNext do scan = it.next()
      if scan.getValue.frame != frameId then eldest = scan
      if eldest.getValue.batch == batchId then onFlush() // このバッチが参照しているスロットを上書きする前に描き切る(batchId が進む)
      val victimIt = lru.entrySet().iterator()
      while victimIt.next() ne eldest do ()
      victimIt.remove()
      val slot = eldest.getValue.slot
      evictions += 1
      slot

  private def upload(slot: Int, cp: Int, span: Int, style: Int): Entry =
    val bmp = font.rasterize(cp, span, style)
    val w = span * cw
    val padded = new Array[Byte](slotW * slotH)
    var y = 0
    while y < ch do
      System.arraycopy(bmp, y * w, padded, (y + 1) * slotW + 1, w)
      y += 1
    val sx = (slot % perRow) * slotW
    val sy = (slot / perRow) * slotH
    Gl.bindTexture(Gl.GL_TEXTURE_2D, texture)
    Gl.pixelStore(Gl.GL_UNPACK_ALIGNMENT, 1)
    Gl.texSubImage2D(Gl.GL_TEXTURE_2D, sx, sy, slotW, slotH, Gl.GL_RED, Gl.GL_UNSIGNED_BYTE, padded)
    val t = textureSize.toFloat
    new Entry(slot, (sx + 1) / t, (sy + 1) / t, (sx + 1 + w) / t, (sy + 1 + ch) / t)

  def close(): Unit = Gl.deleteTexture(texture)
