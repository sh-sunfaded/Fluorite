package fluorite.render

/**
 * OpenGL 3.3 core レンダラ。M4 で本実装。
 * グリフアトラス + シェーダ、ダメージトラッキング、装飾(下線/打消し線等)、カーソル形状。
 * GL の呼び出しは fluorite.c 経由の @extern に閉じ込める。
 */
final class Renderer:
  def render(grid: fluorite.core.Grid): Unit =
    // M4: グリッドを描画する
    ()
