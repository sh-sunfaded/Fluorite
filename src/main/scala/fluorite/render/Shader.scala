package fluorite.render

/**
 * 埋め込みシェーダ。セル背景・装飾・カーソル(単色クアッド)とグリフ(アトラスの濃度 × 前景色)を 1 本で描く。
 * 頂点: pos(px, 左上原点) / uv(負なら単色) / color(RGBA)。頂点 1 個 = Float 8 個 = 32 バイト。
 */
object Shader:
  final val FloatsPerVertex = 8
  final val Stride = FloatsPerVertex * 4

  val VertexSource: String =
    """#version 330 core
      |layout(location = 0) in vec2 a_pos;
      |layout(location = 1) in vec2 a_uv;
      |layout(location = 2) in vec4 a_color;
      |uniform vec2 u_size;
      |out vec2 v_uv;
      |out vec4 v_color;
      |void main() {
      |  gl_Position = vec4(a_pos.x / u_size.x * 2.0 - 1.0, 1.0 - a_pos.y / u_size.y * 2.0, 0.0, 1.0);
      |  v_uv = a_uv;
      |  v_color = a_color;
      |}
      |""".stripMargin

  val FragmentSource: String =
    """#version 330 core
      |in vec2 v_uv;
      |in vec4 v_color;
      |uniform sampler2D u_tex;
      |out vec4 o_color;
      |void main() {
      |  if (v_uv.x < 0.0) {
      |    o_color = v_color;
      |  } else {
      |    o_color = vec4(v_color.rgb, v_color.a * texture(u_tex, v_uv).r);
      |  }
      |}
      |""".stripMargin

  /** present 用(M13): 頂点バッファなしの全画面 quad(gl_VertexID の 4 頂点トライアングルストリップ)。FBO のテクスチャをそのままコピーする。 */
  val PresentVertexSource: String =
    """#version 330 core
      |out vec2 v_uv;
      |void main() {
      |  vec2 p = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
      |  v_uv = p;
      |  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
      |}
      |""".stripMargin

  val PresentFragmentSource: String =
    """#version 330 core
      |in vec2 v_uv;
      |uniform sampler2D u_tex;
      |out vec4 o_color;
      |void main() {
      |  o_color = texture(u_tex, v_uv);
      |}
      |""".stripMargin

  /** コンパイル済みプログラムと uniform の場所。 */
  final case class Program(id: Int, uSize: Int, uTex: Int)

  def build(): Program =
    val id = Gl.buildProgram(VertexSource, FragmentSource)
    Program(id, Gl.uniformLocation(id, "u_size"), Gl.uniformLocation(id, "u_tex"))

  /** 頂点バッファ(Float 配列)。クアッドを積んで、Renderer が転送・描画する。 */
  final class QuadBuffer:
    var data = new Array[Float](4096 * FloatsPerVertex)
    var quads = 0

    def clear(): Unit = quads = 0

    private def ensure(): Unit =
      if (quads + 1) * 4 * FloatsPerVertex > data.length then data = java.util.Arrays.copyOf(data, data.length * 2)

    private def vertex(o: Int, x: Float, y: Float, u: Float, v: Float, r: Float, g: Float, b: Float, a: Float): Unit =
      data(o) = x
      data(o + 1) = y
      data(o + 2) = u
      data(o + 3) = v
      data(o + 4) = r
      data(o + 5) = g
      data(o + 6) = b
      data(o + 7) = a

    /** rgb は 0xRRGGBB。 */
    def quad(x0: Float, y0: Float, x1: Float, y1: Float, u0: Float, v0: Float, u1: Float, v1: Float, rgb: Int, alpha: Float): Unit =
      ensure()
      val r = ((rgb >> 16) & 0xff) / 255f
      val g = ((rgb >> 8) & 0xff) / 255f
      val b = (rgb & 0xff) / 255f
      val o = quads * 4 * FloatsPerVertex
      vertex(o, x0, y0, u0, v0, r, g, b, alpha)
      vertex(o + FloatsPerVertex, x1, y0, u1, v0, r, g, b, alpha)
      vertex(o + 2 * FloatsPerVertex, x1, y1, u1, v1, r, g, b, alpha)
      vertex(o + 3 * FloatsPerVertex, x0, y1, u0, v1, r, g, b, alpha)
      quads += 1

    /** 別のバッファの頂点データ(nFloats 個)を、y を dy ずらして末尾へ足す(行キャッシュの再利用。M12)。 */
    def appendShifted(src: Array[Float], nFloats: Int, dy: Float): Unit =
      val quadFloats = 4 * FloatsPerVertex
      val o = quads * quadFloats
      while o + nFloats > data.length do data = java.util.Arrays.copyOf(data, data.length * 2)
      System.arraycopy(src, 0, data, o, nFloats)
      var i = o + 1
      val e = o + nFloats
      while i < e do
        data(i) += dy
        i += FloatsPerVertex
      quads += nFloats / quadFloats

    /** 積んだクアッドのうち [fromQuad, quads) の頂点データのコピー。 */
    def copyFrom(fromQuad: Int): Array[Float] =
      java.util.Arrays.copyOfRange(data, fromQuad * 4 * FloatsPerVertex, quads * 4 * FloatsPerVertex)

    /** 単色の矩形(uv が負 = テクスチャを引かない)。 */
    def rect(x0: Int, y0: Int, x1: Int, y1: Int, rgb: Int): Unit =
      if x1 > x0 && y1 > y0 then quad(x0.toFloat, y0.toFloat, x1.toFloat, y1.toFloat, -1f, -1f, -1f, -1f, rgb, 1f)
