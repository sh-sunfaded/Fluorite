package fluorite.app

import fluorite.c.GlfwC
import fluorite.core.{Config, Pty, VtParser}

import java.nio.charset.StandardCharsets

/**
 * ウィンドウ(GLFW)+ GL 3.3 core 描画 + PTY の単スレッドイベントループ(M4)。
 * PTY master をタイムアウト付きで poll → VtParser → Grid → Renderer → present。ESC で終了。
 * Grid のサイズは起動時のウィンドウで固定する(リサイズ追従は M6)。大きさ・フォント・色・カーソルなどは Config(M5)から。
 */
object Gui:
  /** maxFrames > 0 なら、そのループ回数(約 16ms ごと)を回したら終了する(スモークテスト用)。 */
  def run(maxFrames: Int, opts: Cli.Options = Cli.Options(), cfg: Config = Config()): Int =
    if !GlfwC.init() then
      System.err.println(s"fluorite: GLFW init failed (no display?) ${GlfwC.lastError}")
      return 1
    val font = Apply.openFont(cfg).orElse(fluorite.render.Font.openDefault(Apply.pixelSize(cfg.font.size))) match
      case Left(msg) =>
        System.err.println(s"fluorite: $msg")
        GlfwC.terminate()
        return 1
      case Right(f) => f
    val (winW, winH) = Apply.windowSize(cfg, font)
    val title = opts.title.getOrElse(cfg.window.title)
    val win = GlfwC.createWindow(winW, winH, title)
    if win == 0L then
      System.err.println(s"fluorite: cannot create a GL 3.3 core window. ${GlfwC.lastError}")
      font.close()
      GlfwC.terminate()
      return 1
    GlfwC.swapInterval(1)

    val (fbW, fbH) = GlfwC.framebufferSize(win)
    val (cols, rows) = Apply.gridSize(cfg, font, fbW, fbH)
    val grid = Apply.newGrid(cfg, cols, rows)
    val parser = new VtParser(grid)
    val renderer = Apply.newRenderer(cfg, font, fbW, fbH)
    val pty = new Pty
    // -e があればそれ、無ければ設定の shell、どちらも無ければ $SHELL
    val command = if opts.command.nonEmpty then opts.command else cfg.shell.map(s => s.program +: s.args).getOrElse(Vector.empty)
    val cwd = opts.workingDirectory.orElse(cfg.workingDirectory)
    try pty.open(cols, rows, command, cwd)
    catch
      case e: java.io.IOException =>
        System.err.println(s"fluorite: PTY open failed: ${e.getMessage}")
        renderer.close()
        font.close()
        GlfwC.destroyWindow(win)
        GlfwC.terminate()
        return 1
    grid.onReply = b => pty.write(b): Unit

    GlfwC.onKey = (key, action, _) =>
      if action == GlfwC.GLFW_PRESS || action == GlfwC.GLFW_REPEAT then
        val arrow = if grid.appCursor then "\u001bO" else "\u001b["
        key match
          case GlfwC.GLFW_KEY_ESCAPE => GlfwC.setShouldClose(win, true)
          case GlfwC.GLFW_KEY_ENTER => pty.write(Array[Byte]('\r'.toByte)): Unit
          case GlfwC.GLFW_KEY_BACKSPACE => pty.write(Array[Byte](0x7f)): Unit
          case GlfwC.GLFW_KEY_TAB => pty.write(Array[Byte]('\t'.toByte)): Unit
          case GlfwC.GLFW_KEY_UP => pty.write((arrow + "A").getBytes(StandardCharsets.US_ASCII)): Unit
          case GlfwC.GLFW_KEY_DOWN => pty.write((arrow + "B").getBytes(StandardCharsets.US_ASCII)): Unit
          case GlfwC.GLFW_KEY_RIGHT => pty.write((arrow + "C").getBytes(StandardCharsets.US_ASCII)): Unit
          case GlfwC.GLFW_KEY_LEFT => pty.write((arrow + "D").getBytes(StandardCharsets.US_ASCII)): Unit
          case _ => ()
    GlfwC.onChar = cp => pty.write(new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8)): Unit

    val buf = new Array[Byte](65536)
    var frames = 0
    var iterations = 0
    var lastW = 0
    var lastH = 0
    var done = false
    try
      while !done && !GlfwC.shouldClose(win) do
        // PTY をタイムアウト付きで待つ(イベント処理とフレームのため最大 16ms)
        var ready = pty.poll(-1, 16)
        var rounds = 0
        while !done && (ready & 1) != 0 && rounds < 16 do
          val n = pty.read(buf)
          if n > 0 then parser.advance(buf, 0, n)
          else if n == 0 then done = true // シェルが終了した
          rounds += 1
          ready = if done then 0 else pty.poll(-1, 0)
        GlfwC.pollEvents()
        val (w, h) = GlfwC.framebufferSize(win)
        val dirty = renderer.render(grid)
        if dirty > 0 || w != lastW || h != lastH then
          renderer.present(w, h)
          GlfwC.swapBuffers(win)
          lastW = w
          lastH = h
          frames += 1
        iterations += 1
        if maxFrames > 0 && iterations >= maxFrames then done = true
        if !done && pty.tryReap() >= 0 && (ready & 1) == 0 then done = true
    finally
      pty.terminate()
      pty.close()
      renderer.close()
      font.close()
      GlfwC.destroyWindow(win)
      GlfwC.terminate()
    if maxFrames > 0 then println(s"gui smoke: $iterations loop iterations, $frames frames presented, window ${fbW}x$fbH window (${cols}x$rows cells)")
    0
