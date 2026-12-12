package fluorite.render

import fluorite.core.{CellBackground, CellColor, CellFlags as F, CellForeground, Color, Grid, Overlay, Rgb, SelRange, Selection}

/**
 * OpenGL 3.3 core レンダラ。Grid を走査して、変わった行(Damage)だけを内部の FBO に描き直し、
 * present で既定フレームバッファへ転送する。FBO を持つので、ウィンドウが無くても(EGL オフスクリーンでも)
 * readPixels で結果を検証できる。
 *
 * 描画の順序: 行ごとにクリア → 背景クアッド → グリフクアッド → 装飾(下線・打ち消し線・カーソル形状)。
 * 呼び出しは GL コンテキストを持つスレッド(メイン)から。
 */
final class Renderer(
    val font: Font,
    initWidth: Int,
    initHeight: Int,
    atlasTextureSize: Int = 1024,
    atlasMaxSlots: Int = Int.MaxValue,
    val padX: Int = 0,
    val padY: Int = 0,
    /** カーソルの太さ(セルに対する割合)。None なら 2px 固定。 */
    val cursorThickness: Option[Double] = None,
    /** 太字の標準 8 色を明るい色で描く(alacritty の draw_bold_text_with_bright_colors)。 */
    val boldBright: Boolean = false,
    /** 選択範囲の文字色・背景色(alacritty の colors.selection)。既定は前景と背景を入れ替える。 */
    val selectionText: CellColor = CellBackground,
    val selectionBackground: CellColor = CellForeground,
):
  private var widthV = initWidth
  private var heightV = initHeight

  /** FBO の大きさ(ピクセル)。`resize` で変わる。 */
  def width: Int = widthV
  def height: Int = heightV

  private val cw = font.cellWidth
  private val ch = font.cellHeight

  private val program = Shader.build()
  val atlas = new GlyphAtlas(font, atlasTextureSize, atlasMaxSlots)

  private val vao = Gl.genVertexArray()
  private val vbo = Gl.genBuffer()
  private val ebo = Gl.genBuffer()
  private var indexQuads = 0

  private val fboTex = Gl.genTexture()
  private val fbo = Gl.genFramebuffer()

  private val bgBuf = new Shader.QuadBuffer
  private val glyphBuf = new Shader.QuadBuffer
  private val decoBuf = new Shader.QuadBuffer

  private var damage: Damage = null

  // sixel 画像(M8): 画像ごとの RGBA テクスチャ(グリフアトラスとは別)。タイルは 1 セル分のクアッドで描く
  private final class ImgTex(val placed: fluorite.core.PlacedImage, val tex: Int)
  private val imgTex = scala.collection.mutable.HashMap.empty[Int, ImgTex]
  private var seenImageVersion = -1L
  private val imgQuads = scala.collection.mutable.ArrayBuffer.empty[(Int, Float, Float, Float, Float, Float, Float, Float, Float)]
  private val imgBuf = new Shader.QuadBuffer

  /** 同期出力(DEC 2026)で保留中なら true。present はウィンドウへ転送しない(FBO への描画は続く)。 */
  private var holdV = false
  def hold: Boolean = holdV
  /** 保留が解けた(または保留なしだった)時に present で実際に転送した回数(テスト用)。 */
  var presented = 0
  /** present が呼ばれたが保留で止めた回数(テスト用)。 */
  var presentsHeld = 0
  private var needFull = true

  // 選択範囲(M6)。変わった時に、前後の範囲の行を描き直す
  private var selection: Selection = null
  private var curSel: Option[SelRange] = None
  private var prevSel: Option[SelRange] = None

  // 重ね描き(検索・ヒント・vi・最下行の入力欄)
  private var overlay: Overlay = Overlay.none
  private var prevOverlayVersion = -1L
  private var prevOffset = 0

  def setOverlay(o: Overlay): Unit = overlay = o

  /** カーソルの点滅の位相(false の間はカーソルを描かない。M9)。 */
  var cursorOn = true

  /** 描画する選択範囲を設定する(null で無し)。範囲の変化は次の render で反映される。 */
  def setSelection(s: Selection): Unit = selection = s

  /** FBO を新しい大きさに作り直して全面を描き直させる(ウィンドウのリサイズ)。 */
  def resize(newW: Int, newH: Int): Unit =
    require(newW > 0 && newH > 0)
    if newW != widthV || newH != heightV then
      widthV = newW
      heightV = newH
      Gl.bindTexture(Gl.GL_TEXTURE_2D, fboTex)
      Gl.texImage2D(Gl.GL_TEXTURE_2D, Gl.GL_RGBA8, newW, newH, Gl.GL_RGBA, Gl.GL_UNSIGNED_BYTE, null)
      Gl.bindFramebuffer(Gl.GL_FRAMEBUFFER, fbo)
      if Gl.checkFramebufferStatus(Gl.GL_FRAMEBUFFER) != Gl.GL_FRAMEBUFFER_COMPLETE then
        throw new IllegalStateException("framebuffer incomplete after resize")
      damage = null
      needFull = true
      Gl.check("Renderer.resize")

  /** 統計(テスト用)。 */
  var framesDrawn = 0
  var lastDirtyRows = 0
  var totalRowsDrawn = 0
  var flushes = 0

  Gl.bindVertexArray(vao)
  Gl.bindBuffer(Gl.GL_ARRAY_BUFFER, vbo)
  Gl.vertexAttribPointer(0, 2, Gl.GL_FLOAT, Shader.Stride, 0)
  Gl.vertexAttribPointer(1, 2, Gl.GL_FLOAT, Shader.Stride, 8)
  Gl.vertexAttribPointer(2, 4, Gl.GL_FLOAT, Shader.Stride, 16)
  Gl.enableVertexAttribArray(0)
  Gl.enableVertexAttribArray(1)
  Gl.enableVertexAttribArray(2)
  Gl.bindBuffer(Gl.GL_ELEMENT_ARRAY_BUFFER, ebo)

  Gl.bindTexture(Gl.GL_TEXTURE_2D, fboTex)
  Gl.texImage2D(Gl.GL_TEXTURE_2D, Gl.GL_RGBA8, width, height, Gl.GL_RGBA, Gl.GL_UNSIGNED_BYTE, null)
  Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_MIN_FILTER, Gl.GL_NEAREST)
  Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_MAG_FILTER, Gl.GL_NEAREST)
  Gl.bindFramebuffer(Gl.GL_FRAMEBUFFER, fbo)
  Gl.framebufferTexture2D(Gl.GL_FRAMEBUFFER, Gl.GL_COLOR_ATTACHMENT0, Gl.GL_TEXTURE_2D, fboTex)
  if Gl.checkFramebufferStatus(Gl.GL_FRAMEBUFFER) != Gl.GL_FRAMEBUFFER_COMPLETE then
    throw new IllegalStateException("framebuffer incomplete")
  Gl.check("Renderer init")

  atlas.onFlush = () =>
    flush()
    atlas.nextBatch()

  /** 全面を描き直させる(ウィンドウが露出した時など)。 */
  def invalidate(): Unit =
    needFull = true
    if damage != null then damage.invalidate()

  // ---- 色

  private def resolve(grid: Grid, c: Int, isFg: Boolean): Int =
    Color.kind(c) match
      case 0 => grid.dynamicColor(if isFg then 0 else 1)
      case 1 => grid.paletteColor(Color.value(c))
      case _ => Color.value(c)

  private def dim(rgb: Int): Int =
    // alacritty の dim_factor 0.66
    val r = ((rgb >> 16) & 0xff) * 66 / 100
    val g = ((rgb >> 8) & 0xff) * 66 / 100
    val b = (rgb & 0xff) * 66 / 100
    (r << 16) | (g << 8) | b

  // ---- 描画

  /** Grid の変わった行だけを FBO に描く。描き直した行数を返す(0 なら何も描かない)。 */
  def render(grid: Grid): Int =
    require(grid.cols * cw + 2 * padX <= width && grid.rows * ch + 2 * padY <= height, "grid does not fit the framebuffer")
    if damage == null || damage.cols != grid.cols || damage.rows != grid.rows then
      damage = new Damage(grid.cols, grid.rows)
      needFull = true
    damage.update(grid, cursorOn): Unit
    if grid.imageVersion != seenImageVersion then
      syncImageTextures(grid)
      seenImageVersion = grid.imageVersion
    curSel = if selection == null then None else selection.range(grid)
    val off = grid.displayOffset
    if curSel != prevSel || off != prevOffset then
      // 選択範囲は Grid の座標。表示の行へはオフセットを足す(変更前後の両方の範囲を描き直す)
      for (r, o) <- Seq((curSel, off), (prevSel, prevOffset)) do
        r.foreach { rr =>
          var yy = math.max(rr.y0 + o, 0)
          while yy <= math.min(rr.y1 + o, grid.rows - 1) do
            damage.dirty(yy) = true
            yy += 1
        }
      prevSel = curSel
      prevOffset = off
    if overlay.version != prevOverlayVersion then
      java.util.Arrays.fill(damage.dirty, true)
      prevOverlayVersion = overlay.version
    var n = 0
    var cy = 0
    while cy < grid.rows do
      if damage.dirty(cy) then n += 1
      cy += 1
    // 全行が dirty(パレット変更など)なら、行の外の余白も含めて全面クリアする
    val full = needFull || n == grid.rows
    lastDirtyRows = if full then grid.rows else n
    if n == 0 && !full then 0
    else
      Gl.bindFramebuffer(Gl.GL_FRAMEBUFFER, fbo)
      Gl.viewport(0, 0, width, height)
      Gl.useProgram(program.id)
      Gl.uniform2f(program.uSize, width.toFloat, height.toFloat)
      Gl.uniform1i(program.uTex, 0)
      Gl.uniform1i(program.uImg, 1)
      Gl.activeTexture(Gl.GL_TEXTURE0)
      Gl.bindTexture(Gl.GL_TEXTURE_2D, atlas.texture)
      Gl.bindVertexArray(vao)
      Gl.enable(Gl.GL_BLEND)
      Gl.blendFunc(Gl.GL_SRC_ALPHA, Gl.GL_ONE_MINUS_SRC_ALPHA)
      val bg = grid.dynamicColor(1)
      Gl.clearColor(((bg >> 16) & 0xff) / 255f, ((bg >> 8) & 0xff) / 255f, (bg & 0xff) / 255f, 1f)
      bgBuf.clear()
      glyphBuf.clear()
      decoBuf.clear()
      atlas.nextBatch()
      if full then
        Gl.disable(Gl.GL_SCISSOR_TEST)
        Gl.clear(Gl.GL_COLOR_BUFFER_BIT)
      else Gl.enable(Gl.GL_SCISSOR_TEST)
      var y = 0
      var drawn = 0
      while y < grid.rows do
        if full || damage.dirty(y) then
          if !full then
            Gl.scissor(0, height - (padY + (y + 1) * ch), width, ch)
            Gl.clear(Gl.GL_COLOR_BUFFER_BIT)
          buildRow(grid, y, bg)
          drawn += 1
        y += 1
      Gl.disable(Gl.GL_SCISSOR_TEST)
      flush()
      needFull = false
      framesDrawn += 1
      totalRowsDrawn += drawn
      Gl.check("Renderer.render")
      drawn

  // カーソルの太さ(px): 設定があればセルの割合、なければ 2px 固定
  private val beamWidth: Int = cursorThickness.map(t => math.max(1, math.round(cw * t).toInt)).getOrElse(math.min(2, cw))
  private val underlineHeight: Int = cursorThickness.map(t => math.max(1, math.round(ch * t).toInt)).getOrElse(math.min(2, ch))

  private def buildRow(grid: Grid, y: Int, clearBg: Int): Unit =
    val py = padY + y * ch
    val off = grid.displayOffset
    val gy = y - off // Grid の座標の行
    val bottom = if y == grid.rows - 1 then overlay.bottomLine else None
    val viCur = overlay.viCursor
    val curVisible = grid.showCursor && cursorOn && grid.cursorY + off == y && viCur.isEmpty
    val curShape = grid.cursorShape
    var x = 0
    while x < grid.cols do
      val c0 = grid.viewCellAt(x, y)
      val c = bottom match
        case Some(t) => fluorite.core.Cell(if x < t.length then t.charAt(x).toInt else 0x20, 0, 0, 0, 0, 0)
        case None =>
          val lbl = overlay.label(x, gy)
          if lbl != 0 then c0.copy(cp = lbl) else c0
      val flags = c.flags
      val px = padX + x * cw
      val isSpacer = (flags & (F.WideSpacer | F.LeadingSpacer)) != 0
      val span = if (flags & F.Wide) != 0 then 2 else 1
      val onCursor = curVisible && grid.cursorX == x
      val block = onCursor && curShape == 0

      var fg =
        if boldBright && (flags & F.Bold) != 0 && Color.kind(c.fg) == 1 && Color.value(c.fg) < 8 then grid.paletteColor(Color.value(c.fg) + 8)
        else resolve(grid, c.fg, isFg = true)
      var bg = resolve(grid, c.bg, isFg = false)
      if (flags & F.Inverse) != 0 then
        val t = fg
        fg = bg
        bg = t
      if (flags & F.Dim) != 0 then fg = dim(fg)
      if curSel.exists(r => Selection.contains(r, x, gy)) then
        val cf = fg
        val cb = bg
        fg = selectionText match
          case CellBackground => cb
          case CellForeground => cf
          case Rgb(v) => v
        bg = selectionBackground match
          case CellForeground => cf
          case CellBackground => cb
          case Rgb(v) => v
      if bottom.isDefined then
        fg = grid.dynamicColor(1)
        bg = grid.dynamicColor(0)
      else
        val mk = overlay.matchKind(x, gy)
        if overlay.label(x, gy) != 0 then
          fg = 0x181818
          bg = 0x90a959
        else if mk == 2 then
          fg = 0xffffff
          bg = 0xac4242
        else if mk == 1 then
          fg = 0x181818
          bg = 0xf4bf75
        if viCur.contains((x, gy)) then
          val t = fg
          fg = bg
          bg = t
      if block then
        // ブロックカーソル: 背景をカーソル色(既定は文字色)、文字は元の背景色
        val textColor = fg
        fg = grid.cursorTextOverride.getOrElse(bg)
        bg = grid.cursorColorOverride.getOrElse(textColor)
      if (flags & F.Hidden) != 0 then fg = bg

      if bg != clearBg then bgBuf.rect(px, py, px + span * cw, py + ch, bg)

      val tileRef = grid.viewImageAt(x, y)
      if tileRef != 0 && bottom.isEmpty then addImageTile(grid, tileRef, px, py)

      if !isSpacer then
        if c.cp > 0x20 && (flags & F.Hidden) == 0 then
          val e = atlas.lookup(c.cp, span, (if (flags & F.Bold) != 0 then 1 else 0) | (if (flags & F.Italic) != 0 then 2 else 0))
          glyphBuf.quad(px.toFloat, py.toFloat, (px + span * cw).toFloat, (py + ch).toFloat, e.u0, e.v0, e.u1, e.v1, fg, 1f)
        if c.zw.nonEmpty && (flags & F.Hidden) == 0 then
          // 幅 0 の文字(結合文字など)は同じセルに重ねて描く(alacritty と同じ)
          val style = (if (flags & F.Bold) != 0 then 1 else 0) | (if (flags & F.Italic) != 0 then 2 else 0)
          var k = 0
          while k < c.zw.length do
            val zc = c.zw.codePointAt(k)
            val e = atlas.lookup(zc, span, style)
            glyphBuf.quad(px.toFloat, py.toFloat, (px + span * cw).toFloat, (py + ch).toFloat, e.u0, e.v0, e.u1, e.v1, fg, 1f)
            k += Character.charCount(zc)
        decorate(grid, c, px, py, span, if block then fg else resolve(grid, c.fg, isFg = true))
      if onCursor && !block then
        val col = grid.cursorColorOverride.getOrElse(resolve(grid, c.fg, isFg = true))
        curShape match
          case 2 => decoBuf.rect(px, py, px + beamWidth, py + ch, col) // ビーム
          case _ => decoBuf.rect(px, py + ch - underlineHeight, px + span * cw, py + ch, col) // アンダーライン
      x += 1

  /** 下線(5 種)と打ち消し線。 */
  private def decorate(grid: Grid, c: fluorite.core.Cell, px: Int, py: Int, span: Int, textColor: Int): Unit =
    val flags = c.flags
    val w = span * cw
    val t = font.lineThickness
    val color = if Color.kind(c.ul) == 0 then textColor else resolve(grid, c.ul, isFg = true)
    val ut = font.underlineTop
    if (flags & F.Underline) != 0 then decoBuf.rect(px, py + ut, px + w, py + ut + t, color)
    if (flags & F.DoubleUnderline) != 0 then
      val lower = math.min(ut + t + 1, ch - t)
      val upper = math.max(0, lower - t - 1)
      decoBuf.rect(px, py + lower, px + w, py + lower + t, color)
      decoBuf.rect(px, py + upper, px + w, py + upper + t, color)
    if (flags & F.DottedUnderline) != 0 then
      var i = 0
      while i < w do
        decoBuf.rect(px + i, py + ut, px + i + 1, py + ut + t, color)
        i += 2
    if (flags & F.DashedUnderline) != 0 then
      val seg = math.max(2, cw / 4)
      var i = 0
      while i < w do
        decoBuf.rect(px + i, py + ut, math.min(px + i + seg, px + w), py + ut + t, color)
        i += 2 * seg
    if (flags & F.Undercurl) != 0 then
      val wave = Array(0, 1, 2, 1)
      var i = 0
      while i < w do
        val dy = math.min(wave((px + i) % 4), ch - t - ut)
        decoBuf.rect(px + i, py + ut + dy, px + i + 1, py + ut + dy + t, color)
        i += 1
    if (flags & F.Strike) != 0 then decoBuf.rect(px, py + font.strikeTop, px + w, py + font.strikeTop + t, textColor)

  /** 画像のタイル 1 個(セル 1 個分)のクアッドを積む。 */
  private def addImageTile(grid: Grid, ref: Int, px: Int, py: Int): Unit =
    val id = Grid.tileId(ref)
    imgTex.get(id).foreach { t =>
      val im = t.placed.image
      val tx = Grid.tileX(ref)
      val ty = Grid.tileY(ref)
      val sx0 = tx * t.placed.cellW
      val sy0 = ty * t.placed.cellH
      val sx1 = math.min(im.width, sx0 + t.placed.cellW)
      val sy1 = math.min(im.height, sy0 + t.placed.cellH)
      if sx1 > sx0 && sy1 > sy0 then
        val dw = (sx1 - sx0).toFloat * cw / t.placed.cellW
        val dh = (sy1 - sy0).toFloat * ch / t.placed.cellH
        imgQuads += ((id, px.toFloat, py.toFloat, px + dw, py + dh, sx0.toFloat / im.width, sy0.toFloat / im.height, sx1.toFloat / im.width, sy1.toFloat / im.height))
    }

  /** Grid の画像一覧に合わせてテクスチャを作る / 捨てる。 */
  private def syncImageTextures(grid: Grid): Unit =
    val live = grid.imageIds.toSet
    for id <- imgTex.keys.toVector do
      val t = imgTex(id)
      if !live.contains(id) || !grid.image(id).exists(_ eq t.placed) then
        Gl.deleteTexture(t.tex)
        imgTex.remove(id)
    for id <- live if !imgTex.contains(id) do
      grid.image(id).foreach { p =>
        val tex = Gl.genTexture()
        Gl.activeTexture(Gl.GL_TEXTURE0 + 1)
        Gl.bindTexture(Gl.GL_TEXTURE_2D, tex)
        Gl.pixelStore(Gl.GL_UNPACK_ALIGNMENT, 1)
        Gl.texImage2D(Gl.GL_TEXTURE_2D, Gl.GL_RGBA8, p.image.width, p.image.height, Gl.GL_RGBA, Gl.GL_UNSIGNED_BYTE, p.image.rgba)
        Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_MIN_FILTER, Gl.GL_NEAREST)
        Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_MAG_FILTER, Gl.GL_NEAREST)
        Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_WRAP_S, Gl.GL_CLAMP_TO_EDGE)
        Gl.texParameteri(Gl.GL_TEXTURE_2D, Gl.GL_TEXTURE_WRAP_T, Gl.GL_CLAMP_TO_EDGE)
        Gl.activeTexture(Gl.GL_TEXTURE0)
        imgTex(id) = new ImgTex(p, tex)
      }
    Gl.check("Renderer.syncImageTextures")

  /** 積んだ画像のタイルを、画像ごとにまとめて描く。 */
  private def drawImages(): Unit =
    if imgQuads.nonEmpty then
      val ids = imgQuads.map(_._1).distinct
      for id <- ids do
        imgTex.get(id).foreach { t =>
          Gl.activeTexture(Gl.GL_TEXTURE0 + 1)
          Gl.bindTexture(Gl.GL_TEXTURE_2D, t.tex)
          Gl.activeTexture(Gl.GL_TEXTURE0)
          imgBuf.clear()
          for q <- imgQuads if q._1 == id do imgBuf.quad(q._2, q._3, q._4, q._5, q._6 + 2f, q._7, q._8 + 2f, q._9, 0xffffff, 1f)
          drawBuffer(imgBuf)
        }
      imgQuads.clear()

  /** 溜めたクアッドを描く(背景 → 画像 → グリフ → 装飾の順)。 */
  private def flush(): Unit =
    flushes += 1
    drawBuffer(bgBuf)
    drawImages()
    drawBuffer(glyphBuf)
    drawBuffer(decoBuf)

  private def drawBuffer(b: Shader.QuadBuffer): Unit =
    if b.quads > 0 then
      ensureIndices(b.quads)
      Gl.bindBuffer(Gl.GL_ARRAY_BUFFER, vbo)
      Gl.bufferDataFloats(Gl.GL_ARRAY_BUFFER, b.data, b.quads * 4 * Shader.FloatsPerVertex, Gl.GL_STREAM_DRAW)
      Gl.drawElements(Gl.GL_TRIANGLES, b.quads * 6, Gl.GL_UNSIGNED_INT, 0)
      b.clear()

  /** 要素バッファに少なくとも quads 個分の添字(0,1,2, 0,2,3 を 4 頂点ずつずらす)を用意する。 */
  private def ensureIndices(quads: Int): Unit =
    if quads > indexQuads then
      val cap = math.max(quads, math.max(1024, indexQuads * 2))
      val idx = new Array[Int](cap * 6)
      var q = 0
      while q < cap do
        val v = q * 4
        val o = q * 6
        idx(o) = v
        idx(o + 1) = v + 1
        idx(o + 2) = v + 2
        idx(o + 3) = v
        idx(o + 4) = v + 2
        idx(o + 5) = v + 3
        q += 1
      Gl.bindBuffer(Gl.GL_ELEMENT_ARRAY_BUFFER, ebo)
      Gl.bufferDataInts(Gl.GL_ELEMENT_ARRAY_BUFFER, idx, idx.length, Gl.GL_STATIC_DRAW)
      indexQuads = cap

  // ---- 出力

  /** FBO の内容を既定フレームバッファ(ウィンドウ)へ転送する。 */
  def present(winW: Int, winH: Int): Unit =
    if holdV then presentsHeld += 1
    else doPresent(winW, winH)

  /** 同期出力の保留が長引いた時に強制的に解く時間(ms。alacritty と同じ 150ms)。 */
  var syncTimeoutMs = 150L
  private var syncSince = -1L
  private var pendingPresent = false
  /** タイムアウトで保留を解いた回数(テスト用)。 */
  var syncTimeouts = 0

  /**
   * 1 フレーム分の進行(Gui のループが毎回呼ぶ)。Grid が同期出力(BSU)の保留中なら、描画も転送もせずに false を返す
   * (Damage は前回の状態を保つので、ESU の後の最初のフレームで保留中の変更がすべて 1 度に描かれて転送される)。
   * 保留が syncTimeoutMs を超えたら Grid の保留を解く。保留でなければ、変更があるか force なら描いて転送し true を返す。
   */
  def frame(grid: Grid, winW: Int, winH: Int, nowMs: Long, force: Boolean = false): Boolean =
    if grid.syncUpdate then
      if syncSince < 0 then syncSince = nowMs
      else if nowMs - syncSince >= syncTimeoutMs then
        grid.endSync()
        syncSince = -1
        syncTimeouts += 1
    else syncSince = -1
    holdV = grid.syncUpdate
    if holdV then
      presentsHeld += 1
      pendingPresent = pendingPresent || force
      false
    else
      val dirty = render(grid)
      if dirty > 0 || pendingPresent || force then
        pendingPresent = false
        presenter(winW, winH)
        true
      else false

  /** frame が実際に転送する時に呼ぶ処理(既定はウィンドウへ blit)。ウィンドウの無いテストが差し替える。 */
  var presenter: (Int, Int) => Unit = (w, h) => doPresent(w, h)

  /** 画像のテクスチャ数(テスト用)。 */
  def imageTextures: Int = imgTex.size

  private def doPresent(winW: Int, winH: Int): Unit =
    presented += 1
    Gl.bindFramebuffer(Gl.GL_READ_FRAMEBUFFER, fbo)
    Gl.bindFramebuffer(Gl.GL_DRAW_FRAMEBUFFER, 0)
    Gl.disable(Gl.GL_SCISSOR_TEST)
    Gl.blitFramebuffer(0, 0, width, height, 0, 0, winW, winH, Gl.GL_COLOR_BUFFER_BIT, Gl.GL_NEAREST)
    Gl.bindFramebuffer(Gl.GL_FRAMEBUFFER, fbo)
    Gl.check("Renderer.present")

  /** FBO 全体を RGBA8 で読む。行は上から下(画面の見た目と同じ向き)。 */
  def readPixels(): Array[Byte] =
    Gl.bindFramebuffer(Gl.GL_FRAMEBUFFER, fbo)
    Gl.pixelStore(Gl.GL_PACK_ALIGNMENT, 1)
    val raw = Gl.readPixelsRgba(0, 0, width, height)
    val out = new Array[Byte](raw.length)
    val stride = width * 4
    var y = 0
    while y < height do
      System.arraycopy(raw, (height - 1 - y) * stride, out, y * stride, stride)
      y += 1
    out

  def close(): Unit =
    imgTex.values.foreach(t => Gl.deleteTexture(t.tex))
    imgTex.clear()
    atlas.close()
    Gl.deleteTexture(fboTex)
    // 実行時のフォントサイズ変更(M9)でレンダラを作り直すので、GL のオブジェクトもすべて返す
    Gl.deleteFramebuffer(fbo)
    Gl.deleteBuffer(vbo)
    Gl.deleteBuffer(ebo)
    Gl.deleteVertexArray(vao)
    Gl.deleteProgram(program.id)
