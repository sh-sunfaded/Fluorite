package fluorite.c

import scala.scalanative.unsafe.*

/** GL の文字列(バージョン・レンダラ)を引く。検査専用なので selftest 側にだけ置く(M16)。 */
@extern
private[c] object GlInfoX:
  def glGetString(name: CInt): CString = extern

object GlInfo:
  final val GL_VERSION = 0x1f02
  final val GL_RENDERER = 0x1f01

  def getString(name: Int): String =
    val s = GlInfoX.glGetString(name)
    if s == null then "" else fromCString(s)
