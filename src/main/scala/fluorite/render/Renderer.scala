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
    /** 非フォーカス時にカーソルを中空の枠で描く(alacritty の cursor.unfocused_hollow。M21)。 */
    val unfocusedHollow: Boolean = true,
    /** 選択範囲の文字色・背景色(alacritty の colors.selection)。既定は前景と背景を入れ替える。 */
    val selectionText: CellColor = CellBackground,
    val selectionBackground: CellColor = CellForeground,
    /** 既定背景の透過率(alacritty の window.opacity。M22)。FBO は premultiplied で持つ。 */
    val opacity: Float = 1f,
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

  // present(M13): FBO のテクスチャを default framebuffer へ全画面 quad でコピーする(glBlitFramebuffer は使わない)
  private val presentProgram = Gl.buildProgram(Shader.PresentVertexSource, Shader.PresentFragmentSource)
  private val presentTexLoc = Gl.uniformLocation(presentProgram, "u_tex")
  private val presentVao = Gl.genVertexArray()

  private val vao = Gl.genVertexArray()
  private val vbo = Gl.genBuffer()

  private val fboTex = Gl.genTexture()
  private val fbo = Gl.genFramebuffer()

  private val bgBuf = new Shader.QuadBuffer
  /** 部分更新のクリア矩形(M22)。ブレンドを切って上書きする。 */
  private val clearBuf = new Shader.QuadBuffer
  private val glyphBuf = new Shader.QuadBuffer
  private val decoBuf = new Shader.QuadBuffer

  private var damage: Damage = null

  // ---- 行キャッシュ(M12。termwiz の Line::compute_shape_hash 方式): 行の内容のハッシュが同じなら、前に作ったクアッドを y だけずらして再利用する。
  // 対象は「内容だけで見た目が決まる行」(カーソルのある行・選択にかかる行・重ね描き中の行は除く)。アトラスのスロットが追い出されたら全部捨てる。
  /** false にすると毎回 buildRow する(テスト・比較用)。 */
  var lineCache = true
  /** 1 行ぶんのクアッド。配列は枠ごとに持ち、行を覚え直す時に中身だけ書き換える(足りない時だけ大きくする。M19)。 */
  private final class RowQuads:
    var baseY = 0
    var bg = new Array[Float](0)
    var nBg = 0
    var glyph = new Array[Float](0)
    var nGlyph = 0
    var deco = new Array[Float](0)
    var nDeco = 0
  private val CacheSize = 1024
  private val cacheKeys = new Array[Long](CacheSize)
  private val cacheVals = new Array[RowQuads](CacheSize)
  private var cacheEvictions = 0
  private var cachePalette = 0L
  /** 行キャッシュの命中・失敗の回数(テスト・計測用)。 */
  var cacheHits = 0
  var cacheMisses = 0
  private def clearCache(): Unit = java.util.Arrays.fill(cacheVals.asInstanceOf[Array[AnyRef]], null)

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

  /** ウィンドウがフォーカスを持っているか(M21)。持っていない間は、unfocusedHollow ならカーソルを中空の枠で描く。 */
  var focused = true
  private var prevFocused = true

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
      dmgFull = true
      Gl.check("Renderer.resize")

  // ---- present の damage(M13): 前回の present 以降に描き直した矩形(EGL の形式: x, y, w, h、原点は左下)。全面なら dmgFull
  private val dmgRects = new Array[Int](4 * 32)
  private var dmgN = 0
  private var dmgFull = true

  private def addDamage(yTop: Int, yBottom: Int): Unit =
    // 行 yTop..yBottom(両端含む)を 1 矩形で
    if !dmgFull then
      if dmgN >= 32 then dmgFull = true
      else
        val h = (yBottom - yTop + 1) * ch
        dmgRects(dmgN * 4) = 0
        dmgRects(dmgN * 4 + 1) = height - (padY + yTop * ch + h)
        dmgRects(dmgN * 4 + 2) = width
        dmgRects(dmgN * 4 + 3) = h
        dmgN += 1

  /**
   * 直前の present の damage を取り出して空にする。全面(または多すぎる)なら 0 を返す。そうでなければ矩形の数を返し、
   * 矩形は `damageRects`(x, y, w, h の並び)にある。
   */
  def takeDamage(): Int =
    val n = if dmgFull then 0 else dmgN
    dmgFull = false
    dmgN = 0
    n
  def damageRects: Array[Int] = dmgRects

  /** 統計(テスト用)。 */
  var framesDrawn = 0
  var lastDirtyRows = 0
  var totalRowsDrawn = 0
  var flushes = 0
  /** scissor + clear で描き直した矩形の数(隣り合う dirty 行は 1 つ。テスト・計測用)。 */
  var damageRectCount = 0

  Gl.bindVertexArray(vao)
  Gl.bindBuffer(Gl.GL_ARRAY_BUFFER, vbo)
  // インスタンス描画: 3 つの属性はどれもクアッド(インスタンス)ごとに 1 回進む
  Gl.vertexAttribPointer(0, 4, Gl.GL_FLOAT, Shader.Stride, 0)
  Gl.vertexAttribPointer(1, 4, Gl.GL_FLOAT, Shader.Stride, 16)
  Gl.vertexAttribPointer(2, 4, Gl.GL_FLOAT, Shader.Stride, 32)
  Gl.enableVertexAttribArray(0)
  Gl.enableVertexAttribArray(1)
  Gl.enableVertexAttribArray(2)
  Gl.vertexAttribDivisor(0, 1)
  Gl.vertexAttribDivisor(1, 1)
  Gl.vertexAttribDivisor(2, 1)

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
    dmgFull = true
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
    if focused != prevFocused then
      prevFocused = focused
      damage.markRow(grid.cursorY + grid.displayOffset) // カーソルの形が変わる行を描き直す
    if damage.paletteSig != cachePalette then
      cachePalette = damage.paletteSig
      clearCache()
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
    if full then dmgFull = true
    lastDirtyRows = if full then grid.rows else n
    if n == 0 && !full then 0
    else
      Gl.bindFramebuffer(Gl.GL_FRAMEBUFFER, fbo)
      Gl.viewport(0, 0, width, height)
      Gl.useProgram(program.id)
      Gl.uniform2f(program.uSize, width.toFloat, height.toFloat)
      Gl.uniform1i(program.uTex, 0)
      Gl.activeTexture(Gl.GL_TEXTURE0)
      Gl.bindTexture(Gl.GL_TEXTURE_2D, atlas.texture)
      Gl.bindVertexArray(vao)
      Gl.enable(Gl.GL_BLEND)
      // FBO は premultiplied で持つ: RGB は src の alpha 掛かり、A は 1 で足す(alacritty と同じ glBlendFuncSeparate。M22)
      Gl.blendFuncSeparate(Gl.GL_SRC_ALPHA, Gl.GL_ONE_MINUS_SRC_ALPHA, Gl.GL_ONE, Gl.GL_ONE_MINUS_SRC_ALPHA)
      val bg = grid.dynamicColor(1)
      Gl.clearColor(((bg >> 16) & 0xff) / 255f * opacity, ((bg >> 8) & 0xff) / 255f * opacity, (bg & 0xff) / 255f * opacity, opacity)
      // クリア矩形の色も premultiplied にする(ブレンドを切って書くので、そのまま FBO の値になる)
      val bgPre =
        if opacity >= 1f then bg
        else
          def ch8(sh: Int): Int = math.round(((bg >> sh) & 0xff) * opacity)
          (ch8(16) << 16) | (ch8(8) << 8) | ch8(0)
      bgBuf.clear()
      clearBuf.clear()
      glyphBuf.clear()
      decoBuf.clear()
      atlas.nextBatch()
      // 全面なら glClear。部分更新の行は、scissor + clear ではなくクリア色の不透明な矩形を背景の先頭に積む
      // (実 GPU のドライバで、scissor 付きの clear のあと 1px だけ古い色が残ることがあった: RenderSelfTest の damage テスト)
      atlas.nextFrame()
      Gl.disable(Gl.GL_SCISSOR_TEST)
      if full then Gl.clear(Gl.GL_COLOR_BUFFER_BIT)
      var y = 0
      var drawn = 0
      val cacheOn = lineCache && !overlay.active
      val off = grid.displayOffset
      val curRow = if grid.showCursor && cursorOn then grid.cursorY + off else -1
      while y < grid.rows do
        if full || damage.dirty(y) then
          // 隣り合う dirty 行は 1 つの矩形にまとめて、scissor + clear を 1 回で済ませる(alacritty の damage.rs と同じ考え方)
          var y1 = y
          if !full then
            while y1 + 1 < grid.rows && damage.dirty(y1 + 1) do y1 += 1
            clearBuf.rectA(0, padY + y * ch, width, padY + (y1 + 1) * ch, bgPre, opacity)
            addDamage(y, y1)
            damageRectCount += 1
          var yy = y
          while yy <= y1 do
            if cacheOn && yy != curRow && !selectionTouches(yy - off) then drawRowCached(grid, yy, off, bg)
            else buildRow(grid, yy, bg)
            drawn += 1
            yy += 1
          y = y1
        y += 1
      flush()
      needFull = false
      atlas.endFrame()
      framesDrawn += 1
      totalRowsDrawn += drawn
      Gl.check("Renderer.render")
      drawn

  private def selectionTouches(gy: Int): Boolean =
    curSel match
      case Some(r) => gy >= r.y0 && gy <= r.y1
      case None => false

  /** 行キャッシュ越しに 1 行を積む。命中ならクアッドを y だけずらして足し、外れたら buildRow して結果を覚える。 */
  private def drawRowCached(grid: Grid, y: Int, off: Int, clearBg: Int): Unit =
    if atlas.evictions != cacheEvictions then
      cacheEvictions = atlas.evictions
      clearCache()
    val key = grid.rowHash(y - off)
    val slot = (key ^ (key >>> 32)).toInt & (CacheSize - 1)
    val py = padY + y * ch
    val e = cacheVals(slot)
    if e != null && cacheKeys(slot) == key then
      cacheHits += 1
      val dy = (py - e.baseY).toFloat
      if e.nBg > 0 then bgBuf.appendShifted(e.bg, e.nBg, dy)
      if e.nGlyph > 0 then glyphBuf.appendShifted(e.glyph, e.nGlyph, dy)
      if e.nDeco > 0 then decoBuf.appendShifted(e.deco, e.nDeco, dy)
    else
      cacheMisses += 1
      val b0 = bgBuf.quads
      val g0 = glyphBuf.quads
      val d0 = decoBuf.quads
      val f0 = flushes
      val ev0 = atlas.evictions
      buildRow(grid, y, clearBg)
      // 行の途中でバッチを描き切った(アトラスの追い出し)なら、積んだ範囲が途切れているので覚えない
      if flushes == f0 && atlas.evictions == ev0 then
        var r = cacheVals(slot)
        if r == null then
          r = new RowQuads
          cacheVals(slot) = r
        cacheKeys(slot) = key
        r.baseY = py
        val nb = (bgBuf.quads - b0) * Shader.FloatsPerQuad
        if r.bg.length < nb then r.bg = new Array[Float](math.max(nb, r.bg.length * 2))
        r.nBg = bgBuf.copyInto(b0, r.bg)
        val ng = (glyphBuf.quads - g0) * Shader.FloatsPerQuad
        if r.glyph.length < ng then r.glyph = new Array[Float](math.max(ng, r.glyph.length * 2))
        r.nGlyph = glyphBuf.copyInto(g0, r.glyph)
        val nd = (decoBuf.quads - d0) * Shader.FloatsPerQuad
        if r.deco.length < nd then r.deco = new Array[Float](math.max(nd, r.deco.length * 2))
        r.nDeco = decoBuf.copyInto(d0, r.deco)

  // カーソルの太さ(px): 設定があればセルの割合、なければ 2px 固定
  private val beamWidth: Int = cursorThickness.map(t => math.max(1, math.round(cw * t).toInt)).getOrElse(math.min(2, cw))
  private val hollowThickness: Int = math.max(1, math.round(cw * cursorThickness.getOrElse(0.15)).toInt)
  private val underlineHeight: Int = cursorThickness.map(t => math.max(1, math.round(cw * t).toInt)).getOrElse(math.min(2, cw))

  private def buildRow(grid: Grid, y: Int, clearBg: Int): Unit =
    val py = padY + y * ch
    val off = grid.displayOffset
    val gy = y - off // Grid の座標の行
    // 行ごとに 1 回だけ取り出す(セルごとに Option・タプル・クロージャを作らない。M19)
    val bottom: String = if y == grid.rows - 1 then overlay.bottomLine.orNull else null
    val viCur = overlay.viCursor
    val hasVi = viCur.isDefined
    val viX = if hasVi then viCur.get._1 else -1
    val viY = if hasVi then viCur.get._2 else -1
    val sel: SelRange = curSel.orNull
    // IME の preedit(M20): この行に置くなら、桁ごとの文字と属性を作る(カーソル位置への一時上書き。Grid は書き換えない)
    val pe = overlay.preedit
    var peCol = -1
    var peLen = 0
    var peCp: Array[Int] = null
    var peFl: Array[Int] = null
    if pe.length > 0 && overlay.preeditRow == y then
      val from = overlay.preeditFrom
      val to = overlay.preeditTo
      peCol = math.max(math.min(overlay.preeditCol, grid.cols - 1), 0)
      peCp = new Array[Int](grid.cols - peCol)
      peFl = new Array[Int](grid.cols - peCol)
      var k = 0
      while k < pe.length do
        val w = math.max(fluorite.core.CharWidth.of(pe(k)), 0)
        if w > 0 && peLen + w <= peCp.length then
          val hl = if from >= 0 && to > from && k >= from && k < to then F.Inverse else 0
          peCp(peLen) = pe(k)
          peFl(peLen) = F.Underline | hl | (if w == 2 then F.Wide else 0)
          if w == 2 then
            peFl(peLen + 1) = F.Underline | hl | F.WideSpacer
          peLen += w
        k += 1
    val curVisible = grid.showCursor && cursorOn && grid.cursorY + off == y && !hasVi && pe.length == 0
    val curShape = grid.cursorShape
    var x = 0
    while x < grid.cols do
      // セルの各チャンネルを直接読む(Cell を作らない)
      var cp = 0
      var cfg = 0
      var cbg = 0
      var flags = 0
      var cul = 0
      var zw: String = null
      var lbl = 0
      if bottom != null then
        cp = if x < bottom.length then bottom.charAt(x).toInt else 0x20
      else
        val ci = grid.cellIdx(x, gy)
        if ci >= 0 then
          cp = grid.cpI(ci)
          cfg = grid.fgI(ci)
          cbg = grid.bgI(ci)
          flags = grid.flagsI(ci)
          cul = grid.ulI(ci)
          zw = grid.zwI(ci)
        lbl = overlay.label(x, gy)
        if lbl != 0 then cp = lbl
      if peCol >= 0 && x >= peCol && x < peCol + peLen then
        val pk = x - peCol
        cp = peCp(pk)
        flags = peFl(pk)
        cfg = 0
        cbg = 0
        cul = 0
        zw = null
        lbl = 0
      val px = padX + x * cw
      val isSpacer = (flags & (F.WideSpacer | F.LeadingSpacer)) != 0
      val span = if (flags & F.Wide) != 0 then 2 else 1
      val onCursor = curVisible && grid.cursorX == x
      val hollow = onCursor && !focused && unfocusedHollow
      val block = onCursor && curShape == 0 && !hollow

      var fg =
        if boldBright && (flags & F.Bold) != 0 && Color.kind(cfg) == 1 && Color.value(cfg) < 8 then grid.paletteColor(Color.value(cfg) + 8)
        else resolve(grid, cfg, isFg = true)
      var bg = resolve(grid, cbg, isFg = false)
      if (flags & F.Inverse) != 0 then
        val t = fg
        fg = bg
        bg = t
      if (flags & F.Dim) != 0 then fg = dim(fg)
      if sel != null && Selection.contains(sel, x, gy) then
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
      if bottom != null then
        fg = grid.dynamicColor(1)
        bg = grid.dynamicColor(0)
      else
        val mk = overlay.matchKind(x, gy)
        if lbl != 0 then
          fg = 0x181818
          bg = 0x90a959
        else if mk == 2 then
          // フォーカス中のマッチ(alacritty 0.17.0 の colors.search.focused_match の既定: fg #181818 / bg #f4bf75、枠は無い)
          fg = 0x181818
          bg = 0xf4bf75
        else if mk == 3 then
          // ヒントの候補(従来どおり。alacritty の hints.start の既定: fg #181818 / bg #f4bf75)
          fg = 0x181818
          bg = 0xf4bf75
        else if mk == 1 then
          // 通常のマッチ(colors.search.matches の既定: fg #181818 / bg #ac4242)
          fg = 0x181818
          bg = 0xac4242
        if hasVi && viX == x && viY == gy then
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

      if !isSpacer then
        if cp > 0x20 && (flags & F.Hidden) == 0 then
          val e = atlas.lookup(cp, span, (if (flags & F.Bold) != 0 then 1 else 0) | (if (flags & F.Italic) != 0 then 2 else 0))
          glyphBuf.quad(px.toFloat, py.toFloat, (px + span * cw).toFloat, (py + ch).toFloat, e.u0, e.v0, e.u1, e.v1, fg, 1f)
        if zw != null && zw.nonEmpty && (flags & F.Hidden) == 0 then
          // 幅 0 の文字(結合文字など)は同じセルに重ねて描く(alacritty と同じ)
          val style = (if (flags & F.Bold) != 0 then 1 else 0) | (if (flags & F.Italic) != 0 then 2 else 0)
          var k = 0
          while k < zw.length do
            val zc = zw.codePointAt(k)
            val e = atlas.lookup(zc, span, style)
            glyphBuf.quad(px.toFloat, py.toFloat, (px + span * cw).toFloat, (py + ch).toFloat, e.u0, e.v0, e.u1, e.v1, fg, 1f)
            k += Character.charCount(zc)
        decorate(grid, flags, cul, px, py, span, if block then fg else resolve(grid, cfg, isFg = true))
      if hollow then
        // 非フォーカス: セルの枠だけ(文字はそのまま)。alacritty の hollow: 4 辺、太さは beam と同じ(round(cw * thickness) 以上 1)
        val col = grid.cursorColorOverride.getOrElse(resolve(grid, cfg, isFg = true))
        val t = hollowThickness
        val x1 = px + span * cw
        decoBuf.rect(px, py, x1, py + t, col)
        decoBuf.rect(px, py + ch - t, x1, py + ch, col)
        decoBuf.rect(px, py + t, px + t, py + ch - t, col)
        decoBuf.rect(x1 - t, py + t, x1, py + ch - t, col)
      else if onCursor && !block then
        val col = grid.cursorColorOverride.getOrElse(resolve(grid, cfg, isFg = true))
        curShape match
          case 2 => decoBuf.rect(px, py, px + beamWidth, py + ch, col) // ビーム
          case _ => decoBuf.rect(px, py + ch - underlineHeight, px + span * cw, py + ch, col) // アンダーライン
      x += 1

  /** 下線(5 種)と打ち消し線。 */
  private def decorate(grid: Grid, flags: Int, ul: Int, px: Int, py: Int, span: Int, textColor: Int): Unit =
    val w = span * cw
    val t = font.underlineRows
    val color = if Color.kind(ul) == 0 then textColor else resolve(grid, ul, isFg = true)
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
    if (flags & F.Strike) != 0 then decoBuf.rect(px, py + font.strikeTop, px + w, py + font.strikeTop + font.lineThickness, textColor)

  /** 溜めたクアッドを描く(背景 → グリフ → 装飾の順)。 */
  private def flush(): Unit =
    flushes += 1
    if clearBuf.quads > 0 then
      // クリア矩形はブレンドを切って上書きする(重ねると透過率が積み重なるため)
      Gl.disable(Gl.GL_BLEND)
      drawBuffer(clearBuf)
      Gl.enable(Gl.GL_BLEND)
    drawBuffer(bgBuf)
    drawBuffer(glyphBuf)
    drawBuffer(decoBuf)

  private def drawBuffer(b: Shader.QuadBuffer): Unit =
    if b.quads > 0 then
      Gl.bindBuffer(Gl.GL_ARRAY_BUFFER, vbo)
      Gl.bufferDataFloats(Gl.GL_ARRAY_BUFFER, b.data, b.quads * Shader.FloatsPerQuad, Gl.GL_STREAM_DRAW)
      Gl.drawArraysInstanced(Gl.GL_TRIANGLE_STRIP, 0, 4, b.quads)
      b.clear()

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
      if force then dmgFull = true
      false
    else
      val dirty = render(grid)
      if dirty > 0 || pendingPresent || force then
        if force then dmgFull = true
        pendingPresent = false
        presenter(winW, winH)
        true
      else false

  /** frame が実際に転送する時に呼ぶ処理(既定はウィンドウへ全画面 quad)。ウィンドウの無いテストが差し替える。 */
  var presenter: (Int, Int) => Unit = (w, h) => doPresent(w, h)

  private def doPresent(winW: Int, winH: Int): Unit =
    presented += 1
    Gl.bindFramebuffer(Gl.GL_FRAMEBUFFER, 0)
    Gl.viewport(0, 0, winW, winH)
    Gl.disable(Gl.GL_BLEND)
    Gl.disable(Gl.GL_SCISSOR_TEST)
    Gl.useProgram(presentProgram)
    Gl.uniform1i(presentTexLoc, 0)
    Gl.activeTexture(Gl.GL_TEXTURE0)
    Gl.bindTexture(Gl.GL_TEXTURE_2D, fboTex)
    Gl.bindVertexArray(presentVao)
    Gl.drawArrays(Gl.GL_TRIANGLE_STRIP, 0, 4)
    Gl.enable(Gl.GL_BLEND)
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
    atlas.close()
    Gl.deleteTexture(fboTex)
    // 実行時のフォントサイズ変更(M9)でレンダラを作り直すので、GL のオブジェクトもすべて返す
    Gl.deleteFramebuffer(fbo)
    Gl.deleteBuffer(vbo)
    Gl.deleteVertexArray(vao)
    Gl.deleteVertexArray(presentVao)
    Gl.deleteProgram(program.id)
    Gl.deleteProgram(presentProgram)
