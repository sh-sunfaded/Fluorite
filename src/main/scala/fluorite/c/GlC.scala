package fluorite.c

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/** OpenGL 3.3 core の C 関数(必要なものだけ)。列挙値・サイズは Int で受ける(ABI は GLenum/GLint/GLsizei と同じ)。 */
@extern
private[c] object GlX:
  def glGetError(): CInt = extern
  def glClearColor(r: CFloat, g: CFloat, b: CFloat, a: CFloat): Unit = extern
  def glClear(mask: CInt): Unit = extern
  def glViewport(x: CInt, y: CInt, w: CInt, h: CInt): Unit = extern
  def glScissor(x: CInt, y: CInt, w: CInt, h: CInt): Unit = extern
  def glEnable(cap: CInt): Unit = extern
  def glDisable(cap: CInt): Unit = extern
  def glBlendFunc(src: CInt, dst: CInt): Unit = extern
  def glBlendFuncSeparate(srcRGB: CInt, dstRGB: CInt, srcAlpha: CInt, dstAlpha: CInt): Unit = extern
  def glPixelStorei(name: CInt, value: CInt): Unit = extern
  def glFinish(): Unit = extern

  def glCreateShader(kind: CInt): CInt = extern
  def glShaderSource(shader: CInt, count: CInt, src: Ptr[CString], len: Ptr[CInt]): Unit = extern
  def glCompileShader(shader: CInt): Unit = extern
  def glGetShaderiv(shader: CInt, name: CInt, out: Ptr[CInt]): Unit = extern
  def glGetShaderInfoLog(shader: CInt, max: CInt, len: Ptr[CInt], log: CString): Unit = extern
  def glDeleteShader(shader: CInt): Unit = extern
  def glCreateProgram(): CInt = extern
  def glAttachShader(program: CInt, shader: CInt): Unit = extern
  def glLinkProgram(program: CInt): Unit = extern
  def glGetProgramiv(program: CInt, name: CInt, out: Ptr[CInt]): Unit = extern
  def glGetProgramInfoLog(program: CInt, max: CInt, len: Ptr[CInt], log: CString): Unit = extern
  def glUseProgram(program: CInt): Unit = extern
  def glDeleteProgram(program: CInt): Unit = extern
  def glGetUniformLocation(program: CInt, name: CString): CInt = extern
  def glUniform1i(loc: CInt, v: CInt): Unit = extern
  def glUniform2f(loc: CInt, a: CFloat, b: CFloat): Unit = extern

  def glGenVertexArrays(n: CInt, out: Ptr[CInt]): Unit = extern
  def glBindVertexArray(vao: CInt): Unit = extern
  def glGenBuffers(n: CInt, out: Ptr[CInt]): Unit = extern
  def glBindBuffer(target: CInt, buf: CInt): Unit = extern
  def glBufferData(target: CInt, size: Long, data: Ptr[Byte], usage: CInt): Unit = extern
  def glVertexAttribPointer(idx: CInt, size: CInt, kind: CInt, normalized: CUnsignedChar, stride: CInt, offset: Ptr[Byte]): Unit = extern
  def glEnableVertexAttribArray(idx: CInt): Unit = extern
  def glDrawElements(mode: CInt, count: CInt, kind: CInt, offset: Ptr[Byte]): Unit = extern

  def glGenTextures(n: CInt, out: Ptr[CInt]): Unit = extern
  def glDeleteTextures(n: CInt, in: Ptr[CInt]): Unit = extern
  def glDeleteBuffers(n: CInt, in: Ptr[CInt]): Unit = extern
  def glDeleteVertexArrays(n: CInt, in: Ptr[CInt]): Unit = extern
  def glDeleteFramebuffers(n: CInt, in: Ptr[CInt]): Unit = extern
  def glBindTexture(target: CInt, tex: CInt): Unit = extern
  def glActiveTexture(unit: CInt): Unit = extern
  def glTexParameteri(target: CInt, name: CInt, value: CInt): Unit = extern
  def glTexImage2D(target: CInt, level: CInt, internal: CInt, w: CInt, h: CInt, border: CInt, format: CInt, kind: CInt, data: Ptr[Byte]): Unit = extern
  def glTexSubImage2D(target: CInt, level: CInt, x: CInt, y: CInt, w: CInt, h: CInt, format: CInt, kind: CInt, data: Ptr[Byte]): Unit = extern
  def glReadPixels(x: CInt, y: CInt, w: CInt, h: CInt, format: CInt, kind: CInt, data: Ptr[Byte]): Unit = extern

  def glGenFramebuffers(n: CInt, out: Ptr[CInt]): Unit = extern
  def glBindFramebuffer(target: CInt, fbo: CInt): Unit = extern
  def glFramebufferTexture2D(target: CInt, attachment: CInt, texTarget: CInt, tex: CInt, level: CInt): Unit = extern
  def glCheckFramebufferStatus(target: CInt): CInt = extern
  def glDrawArrays(mode: CInt, first: CInt, count: CInt): Unit = extern
  def glDrawArraysInstanced(mode: CInt, first: CInt, count: CInt, instances: CInt): Unit = extern
  def glVertexAttribDivisor(idx: CInt, divisor: CInt): Unit = extern

/**
 * GL の安全なラッパ。公開 API は Int / Float / String / Array だけ(unsafe な型は外に出さない)。
 * 呼び出しはすべてコンテキストを持つスレッド(メインスレッド)から行うこと。
 */
object GlC:
  import GlX.*

  // 使う定数(GL 4.6 のヘッダと突き合わせ済み)
  final val GL_COLOR_BUFFER_BIT = 0x4000
  final val GL_BLEND = 0x0be2
  final val GL_SCISSOR_TEST = 0x0c11
  final val GL_ONE = 0x0001
  final val GL_SRC_ALPHA = 0x0302
  final val GL_ONE_MINUS_SRC_ALPHA = 0x0303
  final val GL_TEXTURE_2D = 0x0de1
  final val GL_TEXTURE0 = 0x84c0
  final val GL_TEXTURE_MIN_FILTER = 0x2801
  final val GL_TEXTURE_MAG_FILTER = 0x2800
  final val GL_TEXTURE_WRAP_S = 0x2802
  final val GL_TEXTURE_WRAP_T = 0x2803
  final val GL_NEAREST = 0x2600
  final val GL_CLAMP_TO_EDGE = 0x812f
  final val GL_UNPACK_ALIGNMENT = 0x0cf5
  final val GL_PACK_ALIGNMENT = 0x0d05
  final val GL_RED = 0x1903
  final val GL_R8 = 0x8229
  final val GL_RGBA = 0x1908
  final val GL_RGBA8 = 0x8058
  final val GL_UNSIGNED_BYTE = 0x1401
  final val GL_UNSIGNED_INT = 0x1405
  final val GL_FLOAT = 0x1406
  final val GL_TRIANGLES = 0x0004
  final val GL_ARRAY_BUFFER = 0x8892
  final val GL_ELEMENT_ARRAY_BUFFER = 0x8893
  final val GL_STREAM_DRAW = 0x88e0
  final val GL_STATIC_DRAW = 0x88e4
  final val GL_VERTEX_SHADER = 0x8b31
  final val GL_FRAGMENT_SHADER = 0x8b30
  final val GL_COMPILE_STATUS = 0x8b81
  final val GL_LINK_STATUS = 0x8b82
  final val GL_FRAMEBUFFER = 0x8d40
  final val GL_TRIANGLE_STRIP = 0x0005
  final val GL_COLOR_ATTACHMENT0 = 0x8ce0
  final val GL_FRAMEBUFFER_COMPLETE = 0x8cd5
  final val GL_NO_ERROR = 0

  def getError(): Int = glGetError()
  def clearColor(r: Float, g: Float, b: Float, a: Float): Unit = glClearColor(r, g, b, a)
  def clear(mask: Int): Unit = glClear(mask)
  def viewport(x: Int, y: Int, w: Int, h: Int): Unit = glViewport(x, y, w, h)
  def scissor(x: Int, y: Int, w: Int, h: Int): Unit = glScissor(x, y, w, h)
  def enable(cap: Int): Unit = glEnable(cap)
  def disable(cap: Int): Unit = glDisable(cap)
  def blendFunc(src: Int, dst: Int): Unit = glBlendFunc(src, dst)
  def blendFuncSeparate(srcRgb: Int, dstRgb: Int, srcA: Int, dstA: Int): Unit = glBlendFuncSeparate(srcRgb, dstRgb, srcA, dstA)
  def pixelStore(name: Int, value: Int): Unit = glPixelStorei(name, value)
  def finish(): Unit = glFinish()

  // ---- シェーダ
  def createShader(kind: Int): Int = glCreateShader(kind)

  /** ソースを渡してコンパイルする。失敗時はログ、成功時は空文字列。 */
  def compileShader(shader: Int, source: String): String =
    Zone { (z: Zone) ?=>
      val src = alloc[CString](1)(using z)
      !src = toCString(source)(using z)
      glShaderSource(shader, 1, src, null)
      glCompileShader(shader)
      val ok = alloc[CInt](1)(using z)
      glGetShaderiv(shader, GL_COMPILE_STATUS, ok)
      if !ok != 0 then ""
      else
        val log = alloc[Byte](4096)(using z)
        glGetShaderInfoLog(shader, 4096, null, log)
        fromCString(log)
    }

  def deleteShader(shader: Int): Unit = glDeleteShader(shader)
  def createProgram(): Int = glCreateProgram()
  def attachShader(program: Int, shader: Int): Unit = glAttachShader(program, shader)

  /** リンクする。失敗時はログ、成功時は空文字列。 */
  def linkProgram(program: Int): String =
    Zone { (z: Zone) ?=>
      glLinkProgram(program)
      val ok = alloc[CInt](1)(using z)
      glGetProgramiv(program, GL_LINK_STATUS, ok)
      if !ok != 0 then ""
      else
        val log = alloc[Byte](4096)(using z)
        glGetProgramInfoLog(program, 4096, null, log)
        fromCString(log)
    }

  def useProgram(program: Int): Unit = glUseProgram(program)
  def deleteProgram(program: Int): Unit = glDeleteProgram(program)
  def uniformLocation(program: Int, name: String): Int =
    Zone { (z: Zone) ?=> glGetUniformLocation(program, toCString(name)(using z)) }
  def uniform1i(loc: Int, v: Int): Unit = glUniform1i(loc, v)
  def uniform2f(loc: Int, a: Float, b: Float): Unit = glUniform2f(loc, a, b)

  // ---- バッファ / VAO
  private def gen1(f: Ptr[CInt] => Unit): Int =
    val out = stackalloc[CInt](1)
    f(out)
    !out

  private def delete1(id: Int, f: Ptr[CInt] => Unit): Unit =
    val p = stackalloc[CInt](1)
    !p = id
    f(p)

  def deleteBuffer(id: Int): Unit = delete1(id, p => glDeleteBuffers(1, p))
  def deleteVertexArray(id: Int): Unit = delete1(id, p => glDeleteVertexArrays(1, p))
  def deleteFramebuffer(id: Int): Unit = delete1(id, p => glDeleteFramebuffers(1, p))

  def genVertexArray(): Int = gen1(p => glGenVertexArrays(1, p))
  def bindVertexArray(vao: Int): Unit = glBindVertexArray(vao)
  def genBuffer(): Int = gen1(p => glGenBuffers(1, p))
  def bindBuffer(target: Int, buf: Int): Unit = glBindBuffer(target, buf)

  /** 先頭 count 個の Float を転送する。 */
  def bufferDataFloats(target: Int, data: Array[Float], count: Int, usage: Int): Unit =
    glBufferData(target, count.toLong * 4L, if count == 0 then null else data.at(0).asInstanceOf[Ptr[Byte]], usage)

  /** 先頭 count 個の Int を転送する。 */
  def bufferDataInts(target: Int, data: Array[Int], count: Int, usage: Int): Unit =
    glBufferData(target, count.toLong * 4L, if count == 0 then null else data.at(0).asInstanceOf[Ptr[Byte]], usage)

  /** 頂点属性。offset はバイト単位。 */
  def vertexAttribPointer(idx: Int, size: Int, kind: Int, stride: Int, offset: Int): Unit =
    glVertexAttribPointer(idx, size, kind, 0.toUByte, stride, fromOffset(offset))
  def enableVertexAttribArray(idx: Int): Unit = glEnableVertexAttribArray(idx)

  /** 要素バッファのバイトオフセットから描く。 */
  def drawElements(mode: Int, count: Int, kind: Int, offsetBytes: Int): Unit =
    glDrawElements(mode, count, kind, fromOffset(offsetBytes))

  private def fromOffset(off: Int): Ptr[Byte] =
    scala.scalanative.runtime.fromRawPtr[Byte](scala.scalanative.runtime.Intrinsics.castLongToRawPtr(off.toLong))

  // ---- テクスチャ
  def genTexture(): Int = gen1(p => glGenTextures(1, p))
  def deleteTexture(tex: Int): Unit =
    val p = stackalloc[CInt](1)
    !p = tex
    glDeleteTextures(1, p)
  def bindTexture(target: Int, tex: Int): Unit = glBindTexture(target, tex)
  def activeTexture(unit: Int): Unit = glActiveTexture(unit)
  def texParameteri(target: Int, name: Int, value: Int): Unit = glTexParameteri(target, name, value)

  /** data が null なら未初期化の領域を確保する。 */
  def texImage2D(target: Int, internal: Int, w: Int, h: Int, format: Int, kind: Int, data: Array[Byte]): Unit =
    glTexImage2D(target, 0, internal, w, h, 0, format, kind, if data == null then null else data.at(0))

  def texSubImage2D(target: Int, x: Int, y: Int, w: Int, h: Int, format: Int, kind: Int, data: Array[Byte]): Unit =
    glTexSubImage2D(target, 0, x, y, w, h, format, kind, data.at(0))

  /** 現在の読み出しフレームバッファから RGBA8 を読む。行は下から上(GL の向き)。 */
  def readPixelsRgba(x: Int, y: Int, w: Int, h: Int): Array[Byte] =
    val out = new Array[Byte](w * h * 4)
    glReadPixels(x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, out.at(0))
    out

  // ---- フレームバッファ
  def genFramebuffer(): Int = gen1(p => glGenFramebuffers(1, p))
  def bindFramebuffer(target: Int, fbo: Int): Unit = glBindFramebuffer(target, fbo)
  def framebufferTexture2D(target: Int, attachment: Int, texTarget: Int, tex: Int): Unit =
    glFramebufferTexture2D(target, attachment, texTarget, tex, 0)
  def checkFramebufferStatus(target: Int): Int = glCheckFramebufferStatus(target)
  def drawArrays(mode: Int, first: Int, count: Int): Unit = glDrawArrays(mode, first, count)
  def drawArraysInstanced(mode: Int, first: Int, count: Int, instances: Int): Unit = glDrawArraysInstanced(mode, first, count, instances)
  /** 頂点属性 idx をインスタンスごと(divisor = 1)に進める。 */
  def vertexAttribDivisor(idx: Int, divisor: Int): Unit = glVertexAttribDivisor(idx, divisor)
