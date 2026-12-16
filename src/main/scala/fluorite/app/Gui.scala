package fluorite.app

import fluorite.c.GlfwC
import fluorite.core.{Clipboard, Config, CursorBlink, KeyBindings, KittyKeys, Mods, Pty}

/**
 * ウィンドウ(GLFW)+ GL 3.3 core 描画 + PTY の単スレッドイベントループ(M4)。
 * PTY master をタイムアウト付きで poll → Session(VtParser → Grid + OSC 52)→ Renderer → present。
 * 大きさ・フォント・色・カーソルなどは Config(M5)から。
 * M6: キー・マウス・クリップボード・リサイズは Session / InputHandler(GLFW 非依存)へ繋ぐだけ。
 * ESC は PTY へ送る(アプリが使うため)。終了はシェルの終了かウィンドウを閉じる。
 */
object Gui:
  /** maxFrames > 0 なら、そのループ回数(約 16ms ごと)を回したら終了する(スモークテスト用)。 */
  def run(maxFrames: Int, opts: Cli.Options = Cli.Options(), cfg: Config = Config()): Int =
    if !GlfwC.init() then
      System.err.println(s"fluorite: GLFW init failed (no display?) ${GlfwC.lastError}")
      return 1
    var font = Apply.openFont(cfg).orElse(fluorite.render.Font.openDefault(Apply.pixelSize(cfg.font.size))) match
      case Left(msg) =>
        System.err.println(s"fluorite: $msg")
        GlfwC.terminate()
        return 1
      case Right(f) => f
    val (winW, winH) = Apply.windowSize(cfg, font)
    val title = opts.title.getOrElse(cfg.window.title)
    val win = GlfwC.createWindow(winW, winH, title, cfg.window.opacity)
    if win == 0L then
      System.err.println(s"fluorite: cannot create a GL 3.3 core window. ${GlfwC.lastError}")
      font.close()
      GlfwC.terminate()
      return 1
    // M14: swap interval(既定 1)。Wayland の eglSwapBuffers は interval 1 だと vsync(約 16ms)でブロックし、単スレッドの PTY 読み取りも止まる。
    // 出力のバックログが大きい間(FramePacer の backlogBytes 以上)は実行時に 0 へ落とし、捌けたら baseInterval へ戻す
    val baseInterval = 1
    var curInterval = baseInterval
    GlfwC.swapInterval(baseInterval)
    // M13: EGL のサーフェスなら eglSwapBuffersWithDamage(あれば)で swap する
    fluorite.c.EglSwapC.init(GlfwC.eglDisplay(), GlfwC.eglSurface(win))
    // Wayland では frame callback でフレームを制御する(kitty / foot と同じ): swap interval は常に 0 にして eglSwapBuffers を
    // vsync で止めず、代わりに swap の前に wl_surface.frame を要求し、コンポジタの done が届くまで次の描画を待つ。
    // 待っている間も PTY は読み続ける。X11 や FLUORITE_WL_FRAME=0 では従来どおり(interval 1 + バックログ時 0)
    val wlInit = fluorite.c.WaylandC.init(win)
    val wlFrames = !sys.env.get("FLUORITE_WL_FRAME").contains("0") && wlInit
    // M20: Wayland なら IME(zwp_text_input_v3)と接続する。X11 / XWayland では GLFW の XIM のまま(XMODIFIERS=@im=...)
    val imeOn = wlInit && fluorite.c.ImeC.init()
    val primaryOn = fluorite.c.PrimaryC.init(wlInit)
    if wlFrames then
      GlfwC.swapInterval(0)
      curInterval = 0
    val wlFd = if wlFrames then fluorite.c.WaylandC.displayFd else -1
    // done が届かないまま(隠れて描画されないウィンドウ等)これだけ経ったら要求を捨てて描く
    val wlFrameTimeoutMs = 1000L
    var wlWaitStartMs = 0L
    var wlTimeouts = 0
    var damageSwaps = 0
    // M14 T5: 1 回のループで読むラウンド数の下限と読み取りバッファの大きさ
    val readRounds = 16
    val readBuf = sys.env.get("FLUORITE_READ_BUF").flatMap(_.toIntOption).filter(_ >= 256).getOrElse(65536)
    var fullSwaps = 0

    val (fbW, fbH) = GlfwC.framebufferSize(win)
    val (cols, rows) = Apply.gridSize(cfg, font, fbW, fbH)
    val grid = Apply.newGrid(cfg, cols, rows)
    var renderer = Apply.newRenderer(cfg, font, fbW, fbH)
    val pty = new Pty
    // -e があればそれ、無ければ設定の shell、どちらも無ければ $SHELL
    val command = if opts.command.nonEmpty then opts.command else cfg.shell.map(s => s.program +: s.args).getOrElse(Vector.empty)
    val cwd = Apply.workingDirectory(opts, cfg)
    try pty.open(cols, rows, command, cwd, cfg.env)
    catch
      case e: java.io.IOException =>
        System.err.println(s"fluorite: PTY open failed: ${e.getMessage}")
        renderer.close()
        font.close()
        GlfwC.destroyWindow(win)
        GlfwC.terminate()
        return 1
    // M17: PTY は C 側の読み取りスレッドが読み、1 MiB のリングへ溜める(メインスレッドは drain するだけ)。
    // swap や描画で止まっている間も子の出力を受け取り続ける。FLUORITE_READER=0 か、スレッドが作れなければ従来どおりここで読む
    val reader = !sys.env.get("FLUORITE_READER").contains("0") && fluorite.c.ReaderC.start(pty.masterFd)
    val dataFd = if reader then fluorite.c.ReaderC.notifyFd else pty.masterFd
    var reapedAt = 0L
    // foot の delayed-render: 出力を描く前に、続きが 0.5 ms 以内に来るなら待つ。最初に待ち始めてから 8.3 ms で打ち切って描く。
    // 細切れに届く出力(1 行ずつ書くプログラム等)を 1 フレームにまとめ、途中の状態を描く無駄を減らす。FLUORITE_DELAYED_RENDER=0 で無効。
    // Wayland の frame callback を使う時は合成器がすでにフレームの数を抑えているので使わない(計測で差が無く、待つ分だけ CPU が増えた)
    val delayedRender = reader && !wlFrames && !sys.env.get("FLUORITE_DELAYED_RENDER").contains("0")
    val delayLowerNs = 500000L
    val delayUpperNs = 8300000L
    var delayStartNs = 0L
    var delayedWaits = 0L
    val (bindings, bindingWarnings) = KeyBindings.withConfig(cfg.keyboardBindings)
    bindingWarnings.foreach(w => System.err.println(s"fluorite: warning: $w"))
    def geometryFor(fw: Int): Geometry =
      val (ww, _) = GlfwC.windowSize(win)
      Geometry(font.cellWidth, font.cellHeight, cfg.window.paddingX, cfg.window.paddingY, if ww > 0 then fw.toDouble / ww else 1.0)
    // Grid の応答(DSR / DA / DECRQM ...)も入力も、すべて PTY の書き込みへ。書き込みは待たない(書き切れない分は Pty の送信キューへ)。
    // キューが上限を超えた時だけ、その入力を捨てて一度だけ警告する
    var overflowWarned = false
    def toPty(b: Array[Byte]): Unit =
      if pty.write(b) == Pty.Overflow && !overflowWarned then
        overflowWarned = true
        System.err.println(s"fluorite: warning: the shell is not reading its input; dropped ${b.length} byte(s) (more than ${Pty.MaxPending / (1024 * 1024)} MiB pending)")
    val session = new Session(
      grid,
      toPty,
      new GlfwClipboard(win),
      cfg.terminal.osc52,
      bindings,
      geometryFor(fbW),
      cfg.scrolling.multiplier,
      onResize = (c, r) => pty.resize(c, r),
    )
    renderer.setSelection(session.input.selection)
    renderer.setOverlay(session.input.overlay)
    // ヒントで「開く」を選ぶと xdg-open を起動する
    val envp = sys.env.map { case (k, v) => s"$k=$v" }.toArray
    session.input.opener = url => fluorite.c.PtyC.runDetached(Array("xdg-open", url), envp): Unit

    var pendingFb: Option[(Int, Int)] = None
    val blink = new CursorBlink(cfg.cursor.blinkIntervalMs.toLong)
    var lastCursor = (-1, -1)
    var fontPt = cfg.font.size
    var pendingFont: Option[Int] = None
    def nowMs(): Long = System.nanoTime() / 1000000L
    session.input.onFontSize = Some(d => pendingFont = Some(d))
    GlfwC.onFocus = g =>
      session.input.focusEvent(g)
      blink.reset(nowMs())
    GlfwC.onKey = (key, action, mods) =>
      blink.reset(nowMs())
      session.input.keyEvent(key, action, mods): Unit
    GlfwC.onChar = cp => session.input.charEvent(cp)
    if primaryOn then session.input.primarySel = fluorite.c.PrimaryC.backend
    if imeOn then
      session.input.ime.backend = ImeBridge.backend
      session.input.ime.purpose = cfg.ime.purpose.value
      // 確定文字列や preedit でもカーソルの点滅は戻す
      val commit0 = session.input.ime.onCommit
      session.input.ime.onCommit = t =>
        blink.reset(nowMs())
        commit0(t)
    GlfwC.onMouseButton = (b, a, m) => session.input.mouseButton(b, a, m)
    GlfwC.onCursorPos = (x, y) => session.input.cursorPos(x, y)
    GlfwC.onScroll = (_, dy) => session.input.scroll(dy)
    GlfwC.onFramebufferSize = (w, h) => pendingFb = Some((w, h))

    val buf = new Array[Byte](readBuf)
    // M12: PTY が出力を流し続けている間は、前回の転送から minFrameMs 経つまで読み取りを続けてから描く(= 描画 + 転送の間隔を抑える)。
    // 出力が止まれば(poll がデータ無し)待たずに描くので、静かな時の遅延は増えない
    // M13: 間隔は固定でなく、直近フレームのコスト(描画 + swap)の EMA から決める: clamp(コスト × 2, 下限, 上限)。
    // 下限 8ms、上限 32ms。未処理の出力が多いとき(1 MiB 以上)は下限まで弱める
    val minFrameMs = 8
    val maxFrameMs = 32
    val pacer = new FramePacer(minFrameMs, maxFrameMs)
    var lastPresentMs = 0L
    var bytesSincePresent = 0L
    var frames = 0
    var iterations = 0
    var lastW = 0
    var lastH = 0
    var done = false
    var settleFrames = 0
    var curTitle = Apply.windowTitle(cfg, title, None)
    var smokeResizes = 0
    var smokeClipboard = ""
    var smokeFrames = 0
    var smokeFontChanges = 0
    val smokeM7 = scala.collection.mutable.ArrayBuffer.empty[String]
    try
      while !done && !GlfwC.shouldClose(win) do
        // PTY をタイムアウト付きで待つ(イベント処理とフレームのため最大 16ms)。送信キューがあれば master の書き込み可も待つ(ビット 4)
        var ready = fluorite.c.PtyC.pollIo(dataFd, wlFd, pty.writeWaitFd, if reader && fluorite.c.ReaderC.available > 0 then 0 else 16)
        if (ready & 4) != 0 then pty.flush(): Unit
        if reader && fluorite.c.ReaderC.available > 0 then ready |= 1
        var rounds = 0
        while !done && (ready & 1) != 0 && (rounds < readRounds || nowMs() - lastPresentMs < pacer.intervalMs(bytesSincePresent)) do
          val n = if reader then fluorite.c.ReaderC.drain(buf) else pty.read(buf)
          if n > 0 then
            bytesSincePresent += n
            session.feed(buf, 0, n)
          else if reader then
            if fluorite.c.ReaderC.eof && fluorite.c.ReaderC.available == 0 then done = true // シェルが終了した
          else if n == 0 then done = true // シェルが終了した
          rounds += 1
          ready =
            if done then 0
            else if reader then
              if fluorite.c.ReaderC.available > 0 then 1
              else if delayedRender && bytesSincePresent > 0 && {
                  if delayStartNs == 0L then delayStartNs = System.nanoTime()
                  System.nanoTime() - delayStartNs < delayUpperNs
                } && { delayedWaits += 1; fluorite.c.ReaderC.waitMore(delayLowerNs) } then 1
              else 0
            else pty.poll(-1, 0)
        // 送信キュー(大きな貼り付け・応答の残り)を書ける分だけ送る。書けなければ次のループの poll が書き込み可を待つ
        if !done && pty.pendingBytes > 0 then pty.flush(): Unit
        GlfwC.pollEvents()
        session.input.pumpPrimary()
        session.input.pumpDragScroll()
        val wantTitle = Apply.windowTitle(cfg, title, grid.title)
        if wantTitle != curTitle then
          curTitle = wantTitle
          GlfwC.setTitle(win, wantTitle)
        if imeOn then
          ImeBridge.pump(session.input.ime, () => ImeBridge.sync(session.input, grid))
          if session.input.ime.enabled then ImeBridge.sync(session.input, grid)
        // キー入力などで積んだ分も、すぐ送れる分は送る
        if !done && pty.pendingBytes > 0 then pty.flush(): Unit
        if session.input.quitRequested then done = true
        // フォントサイズの変更(M9): フォントを開き直し、レンダラを作り直し、同じウィンドウの大きさで桁数・行数を求め直す
        pendingFont.foreach { d =>
          pendingFont = None
          val next = Apply.nextFontSize(fontPt, d, cfg.font.size)
          if next != fontPt then
            val cfg2 = cfg.copy(font = cfg.font.copy(size = next))
            Apply.openFont(cfg2).orElse(fluorite.render.Font.openDefault(Apply.pixelSize(next))) match
              case Left(msg) => System.err.println(s"fluorite: warning: $msg")
              case Right(nf) =>
                val (fw, fh) = GlfwC.framebufferSize(win)
                val nr = Apply.newRenderer(cfg2, nf, fw, fh)
                nr.setSelection(session.input.selection)
                nr.setOverlay(session.input.overlay)
                renderer.close()
                font.close()
                renderer = nr
                font = nf
                fontPt = next
                val (c, r) = Apply.gridSize(cfg2, nf, fw, fh)
                if session.resize(c, r) then smokeResizes += 1
                session.input.geometry = geometryFor(fw)
                renderer.invalidate()
                smokeFontChanges += 1
        }
        // リサイズ: FBO を作り直し、桁数・行数を求め直して Grid を再配置し、PTY へ TIOCSWINSZ を送る
        pendingFb.foreach { case (nw, nh) =>
          pendingFb = None
          val fits = nw - 2 * cfg.window.paddingX >= font.cellWidth && nh - 2 * cfg.window.paddingY >= font.cellHeight
          if nw > 0 && nh > 0 && fits then
            val (c, r) = Apply.gridSize(cfg, font, nw, nh)
            renderer.resize(nw, nh)
            if session.resize(c, r) then smokeResizes += 1
            session.input.geometry = geometryFor(nw)
        }
        // カーソルの点滅(スレッドもタイマーも使わず、ループごとの時刻比較で位相を求める)
        val tNow = nowMs()
        val curPos = (grid.cursorX, grid.cursorY)
        if curPos != lastCursor then
          lastCursor = curPos
          blink.reset(tNow)
        blink.update(tNow, grid.cursorBlinking && session.input.focused)
        renderer.cursorOn = blink.visible
        renderer.focused = session.input.focused
        val (w, h) = GlfwC.framebufferSize(win)
        // 同期出力(DEC 2026)の保留中は描画も転送もしない。ESU で、溜まった変更が 1 フレームでまとめて出る
        val tFrame0 = System.nanoTime()
        // Wayland: 前のフレームの done が届くまで描かない(届かないまま wlFrameTimeoutMs 経ったら諦めて描く)
        val frameAllowed =
          if !wlFrames || !fluorite.c.WaylandC.framePending then
            wlWaitStartMs = 0L
            true
          else
            if wlWaitStartMs == 0L then wlWaitStartMs = tNow
            if tNow - wlWaitStartMs >= wlFrameTimeoutMs then
              fluorite.c.WaylandC.abandonFrame()
              wlWaitStartMs = 0L
              wlTimeouts += 1
              true
            else false
        // サイズが変わった直後の 1 フレームは、EGL の surface がまだ古い大きさのバッファのままで、はみ出た所が切れることがある(wl_egl_window_resize は
        // 次の swap で効く)。静止した画面では次のフレームが来ず、そのまま残る(Wayland で窓の端が黒く欠ける)ので、もう 1 度、全面を描いて転送する
        val sizeChanged = w != lastW || h != lastH
        val presented = frameAllowed && renderer.frame(grid, w, h, System.nanoTime() / 1000000L, force = sizeChanged || settleFrames > 0)
        if presented then settleFrames = if sizeChanged then 1 else if settleFrames > 0 then settleFrames - 1 else 0
        if presented then
          if wlFrames then fluorite.c.WaylandC.requestFrame()
          else
            val want = if bytesSincePresent >= pacer.backlogBytes || (if reader then fluorite.c.ReaderC.available > 0 else (pty.poll(-1, 0) & 1) != 0) then 0 else baseInterval // 未処理の出力が残っている / 大量に読んだ = バックログ
            if want != curInterval then
              GlfwC.swapInterval(want)
              curInterval = want
          val nd = renderer.takeDamage()
          if fluorite.c.EglSwapC.available then
            if nd > 0 && w == renderer.width && h == renderer.height then
              fluorite.c.EglSwapC.swap(renderer.damageRects, nd): Unit
              damageSwaps += 1
            else
              fluorite.c.EglSwapC.swap(null, 0): Unit
              fullSwaps += 1
          else
            GlfwC.swapBuffers(win)
            fullSwaps += 1
          pacer.observe((System.nanoTime() - tFrame0) / 1e6)
          bytesSincePresent = 0L
          delayStartNs = 0L
          lastW = w
          lastH = h
          lastPresentMs = tNow
          frames += 1
        iterations += 1
        if maxFrames > 0 then
          // スモークテスト: 実ウィンドウをリサイズして、クリップボードを往復させる
          if iterations == 5 then
            GlfwC.setWindowSize(win, winW + 160, winH + 96)
            GlfwC.setClipboard(win, "fluorite-smoke-clipboard")
          if iterations == 25 then smokeClipboard = GlfwC.clipboard(win)
          // M7: 合成入力でスクロール・検索・vi・ヒントを実ウィンドウの Session に通す(描画は毎フレームのループが行う)
          val in = session.input
          iterations match
            case 30 =>
              session.feed((1 to 120).map(i => s"smoke line $i").mkString("\r\n") + "\r\nsee https://smoke.example/path ok\r\n")
              smokeM7 += s"history=${grid.historySize}"
            case 32 =>
              in.scroll(1.0)
              smokeM7 += s"wheel->offset=${grid.displayOffset}"
            case 34 =>
              in.keyEvent(70, 1, Mods.Control | Mods.Shift)
              in.keyEvent(70, 0, Mods.Control | Mods.Shift)
              "line 7".codePoints().forEach(cp => in.charEvent(cp))
              smokeM7 += s"search matches=${in.search.matches.length} prompt='${in.overlay.bottomLine.getOrElse("")}' offset=${grid.displayOffset}"
            case 38 =>
              in.keyEvent(256, 1, 0)
              in.keyEvent(256, 0, 0)
              in.keyEvent(268, 1, Mods.Control | Mods.Shift) // 先頭へ
              smokeM7 += s"search closed=${!in.search.active} ctrl+shift+home->offset=${grid.displayOffset}"
              in.keyEvent(269, 1, Mods.Control | Mods.Shift) // 末尾へ
            case 40 =>
              in.keyEvent(32, 1, Mods.Control | Mods.Shift)
              in.keyEvent(32, 0, Mods.Control | Mods.Shift)
              in.charEvent('k')
              in.charEvent('k')
              smokeM7 += s"vi active=${in.vi.active} cursor=(${in.vi.x},${in.vi.y}) status='${in.overlay.bottomLine.getOrElse("")}'"
              in.charEvent('i')
            case 44 =>
              in.keyEvent(79, 1, Mods.Control | Mods.Shift)
              in.keyEvent(79, 0, Mods.Control | Mods.Shift)
              smokeM7 += s"hints=${in.hints.hints.map(_.text).mkString(",")}"
              in.charEvent('1')
            case 50 =>
              smokeM7 += s"hint copy -> system clipboard='${GlfwC.clipboard(win)}'"
            case 54 =>
              smokeFrames = frames
              session.feed("\u001b[?2026h\u001b[2J\u001b[Hheld output")
            case 57 =>
              smokeM7 += s"BSU: held=${grid.syncUpdate} presented frames during the hold=${frames - smokeFrames} held frames=${renderer.presentsHeld}"
              session.feed("\u001b[?2026l")
            case 60 =>
              smokeM7 += s"ESU: held=${grid.syncUpdate} presented frames after release=${frames - smokeFrames}"
              session.feed("\u001b[>11u")
              smokeM7 += s"kitty push 11 -> mode=${grid.kbdMode} ctrl+a=${KittyKeys.encode("a", Mods.Control, grid.kbdMode, 1, false, false).map(b => new String(b, "UTF-8").replace("\u001b", "\\e"))}"
              session.feed("\u001b[<u")
              smokeM7 += s"kitty pop -> mode=${grid.kbdMode}"
            case 62 =>
              smokeM7 += s"font before: cell=${font.cellWidth}x${font.cellHeight} grid=${grid.cols}x${grid.rows}"
              in.exec(fluorite.core.Action.IncreaseFontSize)
              in.exec(fluorite.core.Action.IncreaseFontSize)
            case 65 =>
              smokeM7 += s"font +2pt: cell=${font.cellWidth}x${font.cellHeight} grid=${grid.cols}x${grid.rows} changes=$smokeFontChanges bold-face=${font.hasVariant(1)} italic-face=${font.hasVariant(2)}"
              in.exec(fluorite.core.Action.ResetFontSize)
            case 68 =>
              smokeM7 += s"font reset: cell=${font.cellWidth}x${font.cellHeight} grid=${grid.cols}x${grid.rows} changes=$smokeFontChanges"
            case _ => ()
          if iterations >= maxFrames then done = true
        if !done && pty.tryReap() >= 0 && (ready & 1) == 0 then
          if !reader then done = true
          else if fluorite.c.ReaderC.available == 0 then
            // 子は終わった。読み取りスレッドがカーネルに残った出力を拾い終える(EOF)のを少しだけ待つ
            if reapedAt == 0L then reapedAt = nowMs()
            if fluorite.c.ReaderC.eof || nowMs() - reapedAt >= 50 then done = true
    finally
      pty.terminate()
      if reader then fluorite.c.ReaderC.stop()
      pty.close()
      renderer.close()
      font.close()
      GlfwC.destroyWindow(win)
      GlfwC.terminate()
    if maxFrames > 0 then
      if wlFrames then println(s"gui smoke: wayland frame callbacks: requested=${fluorite.c.WaylandC.requests} done=${fluorite.c.WaylandC.dones} timeouts=$wlTimeouts")
      if reader then println(s"gui smoke: pty reader thread: wakeups=${fluorite.c.ReaderC.wakeups} full-waits=${fluorite.c.ReaderC.fullWaits} delayed-render waits=$delayedWaits")
      println(s"gui smoke: egl=${fluorite.c.EglSwapC.available} swap-with-damage=${fluorite.c.EglSwapC.damageSupported} buffer-age=${fluorite.c.EglSwapC.bufferAgeSupported} damage-swaps=$damageSwaps full-swaps=$fullSwaps")
      println(s"gui smoke: $iterations loop iterations, $frames frames presented, window ${fbW}x$fbH (${cols}x$rows cells), resized $smokeResizes time(s) to ${grid.cols}x${grid.rows} cells, clipboard round trip: ${if smokeClipboard == "fluorite-smoke-clipboard" then "ok" else s"got '$smokeClipboard'"}")
      smokeM7.foreach(l => println(s"gui smoke M7/M8: $l"))
    0

/** GLFW 経由のシステムクリップボード(X11 / Wayland)。 */
final class GlfwClipboard(win: Long) extends Clipboard:
  def get(): String = GlfwC.clipboard(win)
  def set(text: String): Unit = GlfwC.setClipboard(win, text)
