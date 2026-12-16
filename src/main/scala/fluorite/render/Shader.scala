package fluorite.render

/**
 * 埋め込みシェーダ。セル背景・装飾・カーソル(単色クアッド)とグリフ(アトラスの濃度 × 前景色)を 1 本で描く。
 * インスタンス描画(Ghostty / WezTerm と同じ): クアッド 1 個 = インスタンス 1 個 = Float 12 個 = 48 バイト
 * (rect = x0, y0, x1, y1(px, 左上原点) / uvRect = u0, v0, u1, v1(u0 が負なら単色) / color(RGBA))。
 * 4 隅は頂点シェーダが gl_VertexID から作る(トライアングルストリップ)。以前は 4 頂点 × 32 バイト + 添字 6 個で 152 バイトを送っていた。
 */
object Shader:
  final val FloatsPerQuad = 12
  final val Stride = FloatsPerQuad * 4

  val VertexSource: String =
    """#version 330 core
      |layout(location = 0) in vec4 a_rect;
      |layout(location = 1) in vec4 a_uvRect;
      |layout(location = 2) in vec4 a_color;
      |uniform vec2 u_size;
      |out vec2 v_uv;
      |out vec4 v_color;
      |void main() {
      |  // 隅: 0 = (0,0), 1 = (1,0), 2 = (0,1), 3 = (1,1)。値は 0 か 1 だけなので選ぶだけ(補間の丸めは入らない)
      |  bool rx = (gl_VertexID & 1) != 0;
      |  bool ry = (gl_VertexID & 2) != 0;
      |  vec2 pos = vec2(rx ? a_rect.z : a_rect.x, ry ? a_rect.w : a_rect.y);
      |  gl_Position = vec4(pos.x / u_size.x * 2.0 - 1.0, 1.0 - pos.y / u_size.y * 2.0, 0.0, 1.0);
      |  v_uv = vec2(rx ? a_uvRect.z : a_uvRect.x, ry ? a_uvRect.w : a_uvRect.y);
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

  /** インスタンスバッファ(Float 配列)。クアッドを積んで、Renderer が転送・描画する。 */
  final class QuadBuffer:
    var data = new Array[Float](4096 * FloatsPerQuad)
    var quads = 0

    def clear(): Unit = quads = 0

    private def ensure(): Unit =
      if (quads + 1) * FloatsPerQuad > data.length then data = java.util.Arrays.copyOf(data, data.length * 2)

    /** rgb は 0xRRGGBB。 */
    def quad(x0: Float, y0: Float, x1: Float, y1: Float, u0: Float, v0: Float, u1: Float, v1: Float, rgb: Int, alpha: Float): Unit =
      ensure()
      val o = quads * FloatsPerQuad
      data(o) = x0
      data(o + 1) = y0
      data(o + 2) = x1
      data(o + 3) = y1
      data(o + 4) = u0
      data(o + 5) = v0
      data(o + 6) = u1
      data(o + 7) = v1
      data(o + 8) = ((rgb >> 16) & 0xff) / 255f
      data(o + 9) = ((rgb >> 8) & 0xff) / 255f
      data(o + 10) = (rgb & 0xff) / 255f
      data(o + 11) = alpha
      quads += 1

    /** 別のバッファのクアッド(nFloats 個)を、y を dy ずらして末尾へ足す(行キャッシュの再利用。M12)。 */
    def appendShifted(src: Array[Float], nFloats: Int, dy: Float): Unit =
      val o = quads * FloatsPerQuad
      while o + nFloats > data.length do data = java.util.Arrays.copyOf(data, data.length * 2)
      System.arraycopy(src, 0, data, o, nFloats)
      var i = o + 1
      val e = o + nFloats
      while i < e do
        data(i) += dy
        data(i + 2) += dy
        i += FloatsPerQuad
      quads += nFloats / FloatsPerQuad

    /** 積んだクアッドのうち [fromQuad, quads) のデータを dst の先頭へ写し、写した float の数を返す(dst は足りる大きさであること)。 */
    def copyInto(fromQuad: Int, dst: Array[Float]): Int =
      val n = (quads - fromQuad) * FloatsPerQuad
      System.arraycopy(data, fromQuad * FloatsPerQuad, dst, 0, n)
      n

    /** 単色の矩形(uv が負 = テクスチャを引かない)。 */
    def rect(x0: Int, y0: Int, x1: Int, y1: Int, rgb: Int): Unit =
      if x1 > x0 && y1 > y0 then quad(x0.toFloat, y0.toFloat, x1.toFloat, y1.toFloat, -1f, -1f, -1f, -1f, rgb, 1f)

    /** 単色の矩形で透過率を指定するもの(部分更新のクリア色など)。 */
    def rectA(x0: Int, y0: Int, x1: Int, y1: Int, rgb: Int, alpha: Float): Unit =
      if x1 > x0 && y1 > y0 then quad(x0.toFloat, y0.toFloat, x1.toFloat, y1.toFloat, -1f, -1f, -1f, -1f, rgb, alpha)
