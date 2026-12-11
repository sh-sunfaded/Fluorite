package fluorite.c

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

@extern
private[c] object FtX:
  def FT_Init_FreeType(lib: Ptr[Ptr[Byte]]): CInt = extern
  def FT_New_Face(lib: Ptr[Byte], path: CString, index: Long, face: Ptr[Ptr[Byte]]): CInt = extern
  def FT_Done_Face(face: Ptr[Byte]): CInt = extern
  def FT_Set_Pixel_Sizes(face: Ptr[Byte], w: CUnsignedInt, h: CUnsignedInt): CInt = extern
  def FT_Get_Char_Index(face: Ptr[Byte], cp: Long): CUnsignedInt = extern
  def FT_Load_Glyph(face: Ptr[Byte], index: CUnsignedInt, flags: CInt): CInt = extern
  def FT_Load_Char(face: Ptr[Byte], cp: Long, flags: CInt): CInt = extern

/**
 * FreeType の安全なラッパ(x86_64 Linux の構造体レイアウトを直読みする。fluorite.c に閉じ込めてある)。
 * face は Long ハンドル。0 は無効。
 */
object FreeTypeC:
  import FtX.*

  private val FT_LOAD_RENDER = 4
  private var library: Ptr[Byte] = null

  private def ptr(h: Long): Ptr[Byte] = scala.scalanative.runtime.fromRawPtr[Byte](scala.scalanative.runtime.Intrinsics.castLongToRawPtr(h))
  private def i32(p: Ptr[Byte], off: Int): Int = !(p + off.toLong).asInstanceOf[Ptr[CInt]]
  private def i64(p: Ptr[Byte], off: Int): Long = !(p + off.toLong).asInstanceOf[Ptr[Long]]

  /** FreeType を初期化する。成功なら true。 */
  def init(): Boolean =
    if library != null then true
    else
      val out = stackalloc[Ptr[Byte]](1)
      if FT_Init_FreeType(out) != 0 then false
      else
        library = !out
        true

  /** フォントファイルを開く。失敗時 0。 */
  def newFace(path: String, index: Int): Long =
    if !init() then 0L
    else
      Zone { (z: Zone) ?=>
        val out = alloc[Ptr[Byte]](1)(using z)
        if FT_New_Face(library, toCString(path)(using z), index.toLong, out) != 0 then 0L else (!out).toLong
      }

  def doneFace(face: Long): Unit = FT_Done_Face(ptr(face)): Unit

  def setPixelSize(face: Long, px: Int): Boolean = FT_Set_Pixel_Sizes(ptr(face), 0.toUInt, px.toUInt) == 0

  /** コードポイントのグリフ番号。0 は無し(.notdef)。 */
  def charIndex(face: Long, cp: Int): Int = FT_Get_Char_Index(ptr(face), cp.toLong).toInt

  /**
   * サイズ指定後のメトリクス(ピクセル): [ascender, descender(負), height, maxAdvance]。
   * FT_FaceRec.size(offset 160) → FT_SizeRec.metrics(offset 24): x_ppem, y_ppem, x_scale, y_scale, ascender, descender, height, max_advance(26.6)。
   */
  def sizeMetrics(face: Long): Array[Int] =
    val size = !(ptr(face) + 160L).asInstanceOf[Ptr[Ptr[Byte]]]
    val m = size + 24L
    def px(off: Int): Int = ((i64(m, off) + 32L) >> 6).toInt
    // ascender は切り上げ、descender は切り下げ(FreeType が整数ピクセルに丸める値をそのまま使う)
    Array(px(24), px(32), px(40), px(48))

  /** FT_FaceRec の下線位置・太さ(font units)と units_per_EM。[units_per_EM, underline_position, underline_thickness] */
  def underlineUnits(face: Long): Array[Int] =
    val f = ptr(face)
    def i16(off: Int): Int = (!(f + off.toLong).asInstanceOf[Ptr[CShort]]).toInt
    Array(i16(136), i16(148), i16(150))

  /**
   * グリフを読み込んでラスタライズする(FT_LOAD_RENDER)。
   * 戻り値: [width, rows, left, top, advance(px, 四捨五入), pixelMode]。失敗時は null。
   * 直後に bitmapPixels で 8bit 濃度(0..255)の width*rows を取り出す。
   */
  def loadGlyph(face: Long, glyphIndex: Int): Array[Int] =
    val f = ptr(face)
    if FT_Load_Glyph(f, glyphIndex.toUInt, FT_LOAD_RENDER) != 0 then null
    else
      val slot = !(f + 152L).asInstanceOf[Ptr[Ptr[Byte]]]
      val advance = ((i64(slot, 128) + 32L) >> 6).toInt // FT_GlyphSlotRec.advance.x
      val rows = i32(slot, 152)
      val width = i32(slot, 156)
      val mode = (!(slot + 178L)).toInt & 0xff
      Array(width, rows, i32(slot, 192), i32(slot, 196), advance, mode)

  /** loadGlyph 直後のビットマップを width*rows の濃度配列にして返す(1bit モノクロは 0/255 に展開)。 */
  def bitmapPixels(face: Long): Array[Byte] =
    val slot = !(ptr(face) + 152L).asInstanceOf[Ptr[Ptr[Byte]]]
    val rows = i32(slot, 152)
    val width = i32(slot, 156)
    val pitch = i32(slot, 160)
    val buf = !(slot + 168L).asInstanceOf[Ptr[Ptr[Byte]]]
    val mode = (!(slot + 178L)).toInt & 0xff
    val out = new Array[Byte](width * rows)
    if buf != null && width > 0 && rows > 0 then
      var y = 0
      while y < rows do
        // pitch は負のこともある(下から上に並ぶ)
        val rowPtr = if pitch >= 0 then buf + (y.toLong * pitch) else buf + ((rows - 1 - y).toLong * -pitch)
        var x = 0
        while x < width do
          out(y * width + x) =
            if mode == 1 then (if (((!(rowPtr + (x >> 3).toLong)).toInt >> (7 - (x & 7))) & 1) != 0 then 0xff.toByte else 0.toByte)
            else !(rowPtr + x.toLong)
          x += 1
        y += 1
    out
