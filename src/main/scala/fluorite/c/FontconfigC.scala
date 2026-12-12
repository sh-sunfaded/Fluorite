package fluorite.c

import scala.scalanative.unsafe.*

@extern
private[c] object FcX:
  def FcInit(): CInt = extern
  def FcPatternCreate(): Ptr[Byte] = extern
  def FcPatternDestroy(p: Ptr[Byte]): Unit = extern
  def FcPatternAddString(p: Ptr[Byte], obj: CString, value: CString): CInt = extern
  def FcPatternAddInteger(p: Ptr[Byte], obj: CString, value: CInt): CInt = extern
  def FcConfigSubstitute(config: Ptr[Byte], p: Ptr[Byte], kind: CInt): CInt = extern
  def FcDefaultSubstitute(p: Ptr[Byte]): Unit = extern
  def FcFontMatch(config: Ptr[Byte], p: Ptr[Byte], result: Ptr[CInt]): Ptr[Byte] = extern
  def FcFontSort(config: Ptr[Byte], p: Ptr[Byte], trim: CInt, csp: Ptr[Ptr[Byte]], result: Ptr[CInt]): Ptr[Byte] = extern
  def FcFontSetDestroy(set: Ptr[Byte]): Unit = extern
  def FcPatternGetString(p: Ptr[Byte], obj: CString, n: CInt, value: Ptr[CString]): CInt = extern

/** fontconfig の安全なラッパ。フォントファイルのパスだけを返す。 */
object FontconfigC:
  import FcX.*

  private val FcMatchPattern = 0
  private val FcResultMatch = 0
  private val FC_MONO = 100

  private def fileOf(pat: Ptr[Byte])(using z: Zone): Option[String] =
    val out = alloc[CString](1)
    if FcPatternGetString(pat, c"file", 0, out) == FcResultMatch then Some(fromCString(!out)) else None

  private def makePattern(family: String, style: Option[String] = None)(using z: Zone): Ptr[Byte] =
    val pat = FcPatternCreate()
    FcPatternAddString(pat, c"family", toCString(family)): Unit
    style.foreach { s =>
      // "Bold" / "Italic" / "Bold Italic" は style 文字列ではなく weight / slant で探す(DejaVu のように Oblique と名乗る
      // フォントでも斜体が見つかる)。それ以外の style は文字列のまま渡す
      val words = s.toLowerCase.split("[ _-]+").filter(_.nonEmpty).toSet
      val known = Set("bold", "italic", "oblique", "regular", "normal", "book")
      if words.nonEmpty && words.subsetOf(known) then
        if words.contains("bold") then FcPatternAddInteger(pat, c"weight", 200): Unit // FC_WEIGHT_BOLD
        if words.contains("italic") || words.contains("oblique") then FcPatternAddInteger(pat, c"slant", 100): Unit // FC_SLANT_ITALIC
      else FcPatternAddString(pat, c"style", toCString(s)): Unit
    }
    FcPatternAddInteger(pat, c"spacing", FC_MONO): Unit
    FcConfigSubstitute(null, pat, FcMatchPattern): Unit
    FcDefaultSubstitute(pat)
    pat

  /** family(例 "monospace")にもっとも合うフォントファイル。見つからなければ None。 */
  def matchFile(family: String, style: Option[String] = None): Option[String] =
    Zone { (z: Zone) ?=>
      if FcInit() == 0 then None
      else
        val pat = makePattern(family, style)
        val res = alloc[CInt](1)
        val m = FcFontMatch(null, pat, res)
        val r = if m == null then None else fileOf(m)
        if m != null then FcPatternDestroy(m)
        FcPatternDestroy(pat)
        r
    }

  /** family に近い順のフォントファイル(最大 max 件)。フォールバックチェーン用。 */
  def sortedFiles(family: String, max: Int): Vector[String] =
    Zone { (z: Zone) ?=>
      if FcInit() == 0 then Vector.empty
      else
        val pat = makePattern(family)
        val res = alloc[CInt](1)
        val set = FcFontSort(null, pat, 1, null, res)
        val out = Vector.newBuilder[String]
        if set != null then
          val n = !set.asInstanceOf[Ptr[CInt]] // FcFontSet.nfont
          val fonts = !(set + 8L).asInstanceOf[Ptr[Ptr[Ptr[Byte]]]] // FcFontSet.fonts
          var i = 0
          while i < n && i < max do
            fileOf(!(fonts + i.toLong)).foreach(out += _)
            i += 1
          FcFontSetDestroy(set)
        FcPatternDestroy(pat)
        out.result().distinct
    }
