package fluorite.render

import fluorite.c.GlC

/**
 * GL の安全なファサード。fluorite.c.GlC(unsafe を閉じ込めた層)をそのまま公開し、
 * レンダラ側で使う小さなヘルパを足す。公開 API は Int / Float / String / Array だけ。
 */
object Gl:
  export GlC.*

  /** 頂点シェーダ + フラグメントシェーダからプログラムを作る。失敗時は IllegalStateException(ログ付き)。 */
  def buildProgram(vertexSource: String, fragmentSource: String): Int =
    val vs = compile(GlC.GL_VERTEX_SHADER, vertexSource)
    val fs = compile(GlC.GL_FRAGMENT_SHADER, fragmentSource)
    val prog = GlC.createProgram()
    GlC.attachShader(prog, vs)
    GlC.attachShader(prog, fs)
    val log = GlC.linkProgram(prog)
    GlC.deleteShader(vs)
    GlC.deleteShader(fs)
    if log.nonEmpty then throw new IllegalStateException(s"shader link failed: $log")
    prog

  private def compile(kind: Int, source: String): Int =
    val sh = GlC.createShader(kind)
    val log = GlC.compileShader(sh, source)
    if log.nonEmpty then throw new IllegalStateException(s"shader compile failed: $log")
    sh

  /** GL エラーが溜まっていれば IllegalStateException。 */
  def check(where: String): Unit =
    val e = GlC.getError()
    if e != GlC.GL_NO_ERROR then throw new IllegalStateException(s"GL error 0x${e.toHexString} at $where")
