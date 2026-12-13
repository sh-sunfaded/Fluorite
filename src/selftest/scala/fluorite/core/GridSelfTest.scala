package fluorite.core

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable.ArrayBuffer

/**
 * M3 のテスト(`--selftest` から実行)。VtParser → Grid の結合で、端末としての振る舞いを検証する。
 * 期待値は alacritty_terminal のソース(term/mod.rs, vte の ansi.rs)を読んで確認した挙動に合わせている。
 * 外部テストフレームワークは使わない。
 */
object GridSelfTest:
  import CellFlags as F

  private final class Fail(msg: String) extends RuntimeException(msg)

  private val E = "\u001b"

  /** パーサ + Grid + 応答の記録をまとめたテスト用端末。 */
  private final class Term(val cols: Int = 10, val rows: Int = 5, val sb: Int = 100):
    val g = new Grid(cols, rows, sb)
    val parser = new VtParser(g)
    val replies = ArrayBuffer.empty[String]
    g.onReply = b => replies += new String(b, UTF_8)

    def feed(s: String): Term =
      parser.advance(s.getBytes(UTF_8))
      this
    def line(y: Int): String = g.lineText(y)
    def at(x: Int, y: Int): Cell = g.cellAt(x, y)
    def text: Vector[String] = g.screenText
    def pos: (Int, Int) = (g.cursorX, g.cursorY)
    /** 5 行 x 10 桁を A..E で埋める(最終行末で折り返し待ちになるが、スクロールはしない)。 */
    def fill(): Term = feed("AAAAAAAAAA\r\nBBBBBBBBBB\r\nCCCCCCCCCC\r\nDDDDDDDDDD\r\nEEEEEEEEEE")

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  private val blank = Vector.fill(5)("")

  // ------------------------------------------------------------------ 不変条件(ファズ用)

  private def invariants(t: Term): Unit =
    val g = t.g
    g.checkInvariants().foreach(m => throw new Fail(s"storage invariant (occ / tail background): $m"))
    yes(s"cursor x in range (${g.cursorX})", g.cursorX >= 0 && g.cursorX < g.cols)
    yes(s"cursor y in range (${g.cursorY})", g.cursorY >= 0 && g.cursorY < g.rows)
    yes(s"region valid (${g.regTop},${g.regBot})", g.regTop >= 0 && g.regTop < g.regBot + 1 && g.regBot < g.rows)
    yes(s"history within limit (${g.historySize})", g.historySize <= t.sb)
    var y = -g.historySize
    while y < g.rows do
      var x = 0
      while x < g.cols do
        val c = g.cellAt(x, y)
        if (c.flags & F.Wide) != 0 then
          yes(s"wide head has spacer ($x,$y)", x + 1 < g.cols && (g.cellAt(x + 1, y).flags & F.WideSpacer) != 0)
        if (c.flags & F.WideSpacer) != 0 then
          yes(s"spacer has head ($x,$y)", x > 0 && (g.cellAt(x - 1, y).flags & F.Wide) != 0)
        x += 1
      y += 1

  // ------------------------------------------------------------------ テスト定義

  private def define(): Unit =
    if tests.nonEmpty then ()
    else
      printing()
      cursorMotion()
      editing()
      scrollRegion()
      scrollback()
      wideChars()
      sgr()
      modes()
      reports()
      osc()
      fuzz()

  // ---- 文字出力・折り返し・制御文字

  private def printing(): Unit =
    test("print: plain text") {
      val t = new Term().feed("hello")
      eq("line", t.line(0), "hello")
      eq("cursor", t.pos, (5, 0))
    }
    test("print: CR LF") {
      eq("text", new Term().feed("ab\r\ncd").text.take(2), Vector("ab", "cd"))
    }
    test("print: LF keeps column") {
      eq("text", new Term().feed("ab\ncd").text.take(2), Vector("ab", "  cd"))
    }
    test("print: LNM (mode 20) is gone: LF never returns to column 0, DECRQM reports not recognized (M16)") {
      val t = new Term().feed(s"$E[20hab\ncd")
      eq("text", t.text.take(2), Vector("ab", "  cd"))
      t.feed(s"$E[20$$p")
      eq("DECRQM", t.replies.toVector, Vector(s"$E[20;0$$y"))
      eq("reset too", new Term().feed(s"$E[20h$E[20lab\ncd").text.take(2), Vector("ab", "  cd"))
    }
    test("print: BS moves left") {
      eq("line", new Term().feed("abc\bX").line(0), "abX")
    }
    test("print: BS at column 0 stays") {
      eq("cursor", new Term().feed("\b\b").pos, (0, 0))
    }
    test("print: BS clears pending wrap") {
      val t = new Term().feed("abcdefghij")
      yes("pending", t.g.cursorWrapPending)
      t.feed("\b")
      yes("not pending", !t.g.cursorWrapPending)
      eq("x", t.g.cursorX, 8)
    }
    test("print: HT goes to column 8 and leaves a tab character in the blank cell (alacritty put_tab)") {
      val t = new Term().feed("a\tb")
      eq("line", t.line(0), "a\t      b")
      eq("tab cell", t.at(1, 0).cp, '\t'.toInt)
      eq("cells after the tab stay blank", t.at(2, 0).cp, 0)
    }
    test("print: HT does not overwrite text that is already in the cell") {
      val t = new Term().feed("abc\r\t")
      eq("line", t.line(0), "abc")
      eq("x", t.g.cursorX, 8)
    }
    test("print: HT with a wrap pending writes no tab") {
      val t = new Term().feed("abcdefghij\t")
      eq("line", t.line(0), "abcdefghij")
    }
    test("print: copying a tab gives the tab back and skips the blanks up to the next tab stop (alacritty line_to_string)") {
      val t = new Term(20, 3).feed("a\tb\tc")
      eq("copy", Selection.extract(t.g, SelRange(0, 0, 19, 0, block = false)), "a\tb\tc")
    }
    test("print: text written over the blanks after a tab is copied") {
      val t = new Term(20, 3).feed("a\tb\r\u001b[4Cx")
      eq("copy", Selection.extract(t.g, SelRange(0, 0, 19, 0, block = false)), "a\tx   b")
    }
    test("print: HT stops at last column") {
      eq("x", new Term().feed("\t\t\t").g.cursorX, 9)
    }
    test("print: HT with pending wrap wraps instead of moving") {
      val t = new Term().feed("abcdefghij\t")
      eq("pos", t.pos, (0, 1))
    }
    test("wrap: 12 chars in 10 columns") {
      val t = new Term().feed("abcdefghijkl")
      eq("text", t.text.take(2), Vector("abcdefghij", "kl"))
      yes("wrapped flag", t.g.isWrapped(0))
      eq("cursor", t.pos, (2, 1))
    }
    test("wrap: pending wrap state after exactly 10 chars") {
      val t = new Term().feed("abcdefghij")
      eq("cursor", t.pos, (9, 0))
      yes("pending", t.g.cursorWrapPending)
      t.feed("k")
      eq("cursor", t.pos, (1, 1))
    }
    test("wrap: CR clears pending wrap and rewrites the line start") {
      val t = new Term().feed("abcdefghij\rX")
      eq("text", t.text.take(2), Vector("Xbcdefghij", ""))
    }
    test("wrap: DECAWM off overwrites the last column") {
      val t = new Term().feed(s"$E[?7labcdefghijkl")
      eq("text", t.text.take(2), Vector("abcdefghil", ""))
    }
    test("wrap: DECAWM off then on wraps again") {
      val t = new Term().feed(s"$E[?7l$E[?7habcdefghijkl")
      eq("text", t.text.take(2), Vector("abcdefghij", "kl"))
    }
    test("wrap: wrapped flag is not set by an explicit newline") {
      val t = new Term().feed("abc\r\ndef")
      yes("not wrapped", !t.g.isWrapped(0))
    }
    test("wrap: scrolling at the bottom keeps wrapped flag with the line") {
      val t = new Term(10, 2, 10).feed("abcdefghijkl\r\nxyz")
      // 2 行画面: "abcdefghij" は履歴へ、"kl" と "xyz" が画面に残る
      eq("history", t.line(-1), "abcdefghij")
      yes("history wrapped", t.g.isWrapped(-1))
    }
    test("print: BEL is counted, not printed") {
      val t = new Term().feed("a\u0007b")
      eq("count", t.g.bellCount, 1)
      eq("line", t.line(0), "ab")
    }
    test("print: REP repeats the previous character") {
      eq("line", new Term().feed(s"a$E[3b").line(0), "aaaa")
    }
    test("print: REP without a previous character does nothing") {
      eq("line", new Term().feed(s"$E[3b").line(0), "")
    }
    test("print: unknown C0 controls are ignored") {
      eq("line", new Term().feed("a\u0001\u0002b").line(0), "ab")
    }
    test("print: C1 byte (U+0085 as UTF-8) is ignored") {
      eq("line", new Term().feed("a\u0085b").line(0), "ab")
    }
    test("print: charset designation and SO/SI are ignored (M16): DEC special graphics are not selected") {
      eq("ESC ( 0", new Term().feed(s"$E(0lqk$E(Bq").line(0), "lqkq")
      eq("SO/SI", new Term().feed(s"$E)0q\u000eq\u000fq").line(0), "qqq")
      eq("G2", new Term().feed(s"$E*0q").line(0), "q")
    }
    test("print: DECALN is ignored (M16)") {
      val t = new Term().feed(s"ab$E#8")
      eq("text", t.text, Vector("ab") ++ Vector.fill(4)(""))
      eq("cursor", t.pos, (2, 0))
    }

  // ---- カーソル移動

  private def cursorMotion(): Unit =
    test("cursor: CUP row;col") { eq("pos", new Term().feed(s"$E[3;4H").pos, (3, 2)) }
    test("cursor: CUP default is home") { eq("pos", new Term().feed(s"abc$E[H").pos, (0, 0)) }
    test("cursor: CUP clamps to the screen") { eq("pos", new Term().feed(s"$E[99;99H").pos, (9, 4)) }
    test("cursor: CUP with only a row") { eq("pos", new Term().feed(s"$E[4H").pos, (0, 3)) }
    test("cursor: HVP is the same as CUP") { eq("pos", new Term().feed(s"$E[2;3f").pos, (2, 1)) }
    test("cursor: CUP 0 is treated as 1") { eq("pos", new Term().feed(s"$E[0;0H").pos, (0, 0)) }
    test("cursor: CUU/CUD/CUF/CUB") {
      val t = new Term().feed(s"$E[3;5H")
      eq("up", t.feed(s"$E[2A").pos, (4, 0))
      eq("down", t.feed(s"$E[3B").pos, (4, 3))
      eq("fwd", t.feed(s"$E[2C").pos, (6, 3))
      eq("back", t.feed(s"$E[4D").pos, (2, 3))
    }
    test("cursor: movement clamps at screen edges") {
      eq("up", new Term().feed(s"$E[99A").pos, (0, 0))
      eq("down", new Term().feed(s"$E[99B").pos, (0, 4))
      eq("right", new Term().feed(s"$E[99C").pos, (9, 0))
      eq("left", new Term().feed(s"$E[3;3H$E[99D").pos, (0, 2))
    }
    test("cursor: parameter 0 means 1") { eq("pos", new Term().feed(s"$E[3;3H$E[0A").pos, (2, 1)) }
    test("cursor: CNL / CPL") {
      eq("cnl", new Term().feed(s"$E[2;5H$E[2E").pos, (0, 3))
      eq("cpl", new Term().feed(s"$E[4;5H$E[2F").pos, (0, 1))
    }
    test("cursor: CHA / HPA / VPA") {
      eq("cha", new Term().feed(s"$E[2;2H$E[7G").pos, (6, 1))
      eq("hpa", new Term().feed(s"$E[2;2H$E[7`").pos, (6, 1))
      eq("vpa", new Term().feed(s"$E[2;2H$E[4d").pos, (1, 3))
    }
    test("cursor: HPR / VPR") {
      eq("hpr", new Term().feed(s"$E[2;2H$E[3a").pos, (4, 1))
      eq("vpr", new Term().feed(s"$E[2;2H$E[2e").pos, (1, 3))
    }
    test("cursor: movement clears pending wrap") {
      val t = new Term().feed("abcdefghij")
      t.feed(s"$E[2D")
      yes("not pending", !t.g.cursorWrapPending)
    }
    test("cursor: ESC 7 / ESC 8 save and restore position and attributes") {
      val t = new Term().feed(s"$E[2;3H$E[1;31m${E}7$E[H$E[0m${E}8")
      eq("pos", t.pos, (2, 1))
      eq("flags", t.g.currentFlags, F.Bold)
      eq("fg", t.g.currentFg, Color.indexed(1))
    }
    test("cursor: CSI s / CSI u save and restore") {
      eq("pos", new Term().feed(s"$E[3;4H$E[s$E[H$E[u").pos, (3, 2))
    }
    test("cursor: restore without save goes home") {
      eq("pos", new Term().feed(s"$E[3;4H${E}8").pos, (0, 0))
    }
    test("cursor: IND / NEL / RI") {
      eq("ind", new Term().feed(s"ab${E}D").pos, (2, 1))
      eq("nel", new Term().feed(s"ab${E}E").pos, (0, 1))
      eq("ri", new Term().feed(s"$E[3;3H${E}M").pos, (2, 1))
    }
    test("cursor: RI at the top scrolls down") {
      val t = new Term().fill().feed(s"$E[H${E}M")
      eq("text", t.text, Vector("", "AAAAAAAAAA", "BBBBBBBBBB", "CCCCCCCCCC", "DDDDDDDDDD"))
      eq("history", t.g.historySize, 0)
    }
    test("cursor: IND at the bottom scrolls up into history") {
      val t = new Term().fill().feed(s"${E}D")
      eq("text", t.text, Vector("BBBBBBBBBB", "CCCCCCCCCC", "DDDDDDDDDD", "EEEEEEEEEE", ""))
      eq("history", t.g.historySize, 1)
      eq("hist line", t.line(-1), "AAAAAAAAAA")
    }
    test("cursor: tab stops - HTS and TBC") {
      val t = new Term().feed(s"$E[4G${E}H\r\t")
      eq("custom stop", t.g.cursorX, 3)
      val t2 = new Term().feed(s"$E[3g\t")
      eq("all cleared", t2.g.cursorX, 9)
    }
    test("cursor: TBC 0 clears the stop at the cursor") {
      val t = new Term().feed(s"$E[9G$E[g\r\t")
      eq("x", t.g.cursorX, 9) // 8 の停止位置を消した → 最終桁まで行く
      yes("stop 8 was cleared", !t.g.isTabStop(8))
    }
    test("cursor: CHT / CBT") {
      eq("cht", new Term().feed(s"$E[2I").pos, (9, 0))
      eq("cbt", new Term().feed(s"$E[10G$E[Z").pos, (8, 0))
      eq("cbt 2", new Term().feed(s"$E[10G$E[2Z").pos, (0, 0))
    }
    test("cursor: LF below the scroll region moves freely and never scrolls") {
      val t = new Term().fill().feed(s"$E[1;2r$E[4;1H\n")
      eq("pos", t.pos, (0, 4))
      eq("history", t.g.historySize, 0)
    }

  // ---- 編集(消去・挿入・削除・スクロール)

  private def editing(): Unit =
    test("erase: ED 0 clears from the cursor to the end") {
      val t = new Term().fill().feed(s"$E[3;5H$E[J")
      eq("text", t.text, Vector("AAAAAAAAAA", "BBBBBBBBBB", "CCCC", "", ""))
    }
    test("erase: ED 1 clears from the start to the cursor") {
      val t = new Term().fill().feed(s"$E[3;5H$E[1J")
      eq("text", t.text, Vector("", "", "     CCCCC", "DDDDDDDDDD", "EEEEEEEEEE"))
    }
    test("erase: ED 2 clears the whole screen but keeps the cursor") {
      val t = new Term().fill().feed(s"$E[3;5H$E[2J")
      eq("text", t.text, blank)
      eq("pos", t.pos, (4, 2))
    }
    test("erase: ED 2 pushes the screen into the history (alacritty clear_viewport)") {
      val t = new Term().fill().feed(s"$E[2J")
      eq("history", t.g.historySize, 5)
      eq("screen", t.text, blank)
      eq("history keeps the text", t.line(-5), "AAAAAAAAAA")
      eq("cursor stays", t.pos, (9, 4))
    }
    test("erase: ED 2 pushes only up to the last non-empty line") {
      val t = new Term().feed("a\r\nb\r\n\r\n")
      t.feed(s"$E[2J")
      eq("history", t.g.historySize, 2)
      eq("oldest", t.line(-2), "a")
      eq("newest", t.line(-1), "b")
    }
    test("erase: ED 2 on an empty screen pushes nothing") {
      eq("history", new Term().feed(s"$E[2J").g.historySize, 0)
    }
    test("erase: ED 2 counts a colored blank as content but not a bold blank") {
      eq("bg", new Term().feed(s"$E[3;1H$E[41m $E[0m$E[2J").g.historySize, 3)
      eq("bold", new Term().feed(s"$E[3;1H$E[1m $E[0m$E[2J").g.historySize, 0)
    }
    test("erase: ED 2 in the alternate screen does not touch the history") {
      val t = new Term().fill().feed(s"$E[?1049hxyz$E[2J")
      eq("history", t.g.historySize, 0)
      t.feed(s"$E[?1049l")
      eq("main kept", t.line(0), "AAAAAAAAAA")
    }
    test("erase: ED 2 fills the screen with the current background") {
      val t = new Term().fill().feed(s"$E[44m$E[2J")
      eq("bg", t.at(3, 2).bg, Color.indexed(4))
    }
    test("erase: ED 3 clears the scrollback") {
      val t = new Term().fill().feed("\r\n\r\n").feed(s"$E[3J")
      eq("history", t.g.historySize, 0)
    }
    test("erase: EL 0 / 1 / 2") {
      eq("el0", new Term().fill().feed(s"$E[2;4H$E[K").line(1), "BBB")
      eq("el1", new Term().fill().feed(s"$E[2;4H$E[1K").line(1), "    BBBBBB")
      eq("el2", new Term().fill().feed(s"$E[2;4H$E[2K").line(1), "")
    }
    test("erase: EL 0 does nothing while a wrap is pending") {
      val t = new Term().feed(s"abcdefghij$E[K")
      eq("line", t.line(0), "abcdefghij")
    }
    test("erase: erased cells take the current background (BCE)") {
      val t = new Term().fill().feed(s"$E[44m$E[2;1H$E[2K")
      eq("bg", t.at(3, 1).bg, Color.indexed(4))
      eq("cp", t.at(3, 1).cp, 0)
    }
    test("erase: ECH erases without shifting") {
      eq("line", new Term().fill().feed(s"$E[1;3H$E[4X").line(0), "AA    AAAA")
    }
    test("erase: ECH is clamped to the line end") {
      eq("line", new Term().fill().feed(s"$E[1;9H$E[99X").line(0), "AAAAAAAA")
    }
    test("edit: ICH inserts blanks and shifts right") {
      eq("line", new Term().fill().feed(s"$E[1;3H$E[2@").line(0), "AA  AAAAAA")
    }
    test("edit: ICH is clamped to the line end") {
      eq("line", new Term().fill().feed(s"$E[1;9H$E[99@").line(0), "AAAAAAAA")
    }
    test("edit: DCH deletes and shifts left") {
      eq("line", new Term().fill().feed(s"$E[1;3H$E[2P").line(0), "AAAAAAAA")
    }
    test("edit: DCH is clamped to the line end") {
      eq("line", new Term().fill().feed(s"$E[1;4H$E[99P").line(0), "AAA")
    }
    test("edit: ICH/DCH leave the cursor where it was") {
      eq("pos", new Term().fill().feed(s"$E[1;3H$E[2@$E[2P").pos, (2, 0))
    }
    test("edit: IL inserts blank lines at the cursor row") {
      val t = new Term().fill().feed(s"$E[2;1H$E[L")
      eq("text", t.text, Vector("AAAAAAAAAA", "", "BBBBBBBBBB", "CCCCCCCCCC", "DDDDDDDDDD"))
    }
    test("edit: DL deletes lines at the cursor row") {
      val t = new Term().fill().feed(s"$E[2;1H$E[M")
      eq("text", t.text, Vector("AAAAAAAAAA", "CCCCCCCCCC", "DDDDDDDDDD", "EEEEEEEEEE", ""))
    }
    test("edit: IL/DL keep the cursor column (alacritty)") {
      eq("pos", new Term().fill().feed(s"$E[2;4H$E[L").pos, (3, 1))
    }
    test("edit: IL count larger than the region is clamped") {
      val t = new Term().fill().feed(s"$E[2;1H$E[99L")
      eq("text", t.text, Vector("AAAAAAAAAA", "", "", "", ""))
    }
    test("edit: DL count larger than the region is clamped") {
      val t = new Term().fill().feed(s"$E[2;1H$E[99M")
      eq("text", t.text, Vector("AAAAAAAAAA", "", "", "", ""))
    }
    test("edit: DL at row 0 pushes deleted lines into the history (alacritty)") {
      val t = new Term().fill().feed(s"$E[H$E[M")
      eq("hist", t.line(-1), "AAAAAAAAAA")
    }
    test("scroll: SU scrolls up and fills with blanks") {
      val t = new Term().fill().feed(s"$E[2S")
      eq("text", t.text, Vector("CCCCCCCCCC", "DDDDDDDDDD", "EEEEEEEEEE", "", ""))
      eq("history", t.g.historySize, 2)
    }
    test("scroll: SD scrolls down and fills with blanks") {
      val t = new Term().fill().feed(s"$E[2T")
      eq("text", t.text, Vector("", "", "AAAAAAAAAA", "BBBBBBBBBB", "CCCCCCCCCC"))
      eq("history", t.g.historySize, 0)
    }
    test("scroll: SU larger than the screen clears it") {
      eq("text", new Term().fill().feed(s"$E[99S").text, blank)
    }
    test("scroll: scrolled-in lines use the current background") {
      val t = new Term().fill().feed(s"$E[42m$E[S")
      eq("bg", t.at(0, 4).bg, Color.indexed(2))
    }

  // ---- スクロールリージョン

  private def scrollRegion(): Unit =
    test("region: DECSTBM homes the cursor") {
      val t = new Term().feed(s"abc$E[2;4r")
      eq("pos", t.pos, (0, 0))
      eq("region", (t.g.regTop, t.g.regBot), (1, 3))
    }
    test("region: LF at the region bottom scrolls only the region") {
      val t = new Term().fill().feed(s"$E[2;4r$E[4;1H\n")
      eq("text", t.text, Vector("AAAAAAAAAA", "CCCCCCCCCC", "DDDDDDDDDD", "", "EEEEEEEEEE"))
      eq("history", t.g.historySize, 0)
    }
    test("region: region starting at the top feeds the history and restores the rows below it") {
      val t = new Term().fill().feed(s"$E[1;3r$E[3;1H\n")
      eq("text", t.text, Vector("BBBBBBBBBB", "CCCCCCCCCC", "", "DDDDDDDDDD", "EEEEEEEEEE"))
      eq("history", t.g.historySize, 1)
      eq("hist line", t.line(-1), "AAAAAAAAAA")
    }
    test("region: RI at the region top scrolls the region down") {
      val t = new Term().fill().feed(s"$E[2;4r$E[2;1H${E}M")
      // DECSTBM 後は origin 無効なので CUP 2;1 は画面の 2 行目 = リージョンの先頭
      eq("text", t.text, Vector("AAAAAAAAAA", "", "BBBBBBBBBB", "CCCCCCCCCC", "EEEEEEEEEE"))
    }
    test("region: SU / SD work inside the region") {
      val up = new Term().fill().feed(s"$E[2;4r$E[S")
      eq("su", up.text, Vector("AAAAAAAAAA", "CCCCCCCCCC", "DDDDDDDDDD", "", "EEEEEEEEEE"))
      val down = new Term().fill().feed(s"$E[2;4r$E[T")
      eq("sd", down.text, Vector("AAAAAAAAAA", "", "BBBBBBBBBB", "CCCCCCCCCC", "EEEEEEEEEE"))
    }
    test("region: IL / DL are limited to the region") {
      val il = new Term().fill().feed(s"$E[2;4r$E[3;1H$E[L")
      eq("il", il.text, Vector("AAAAAAAAAA", "BBBBBBBBBB", "", "CCCCCCCCCC", "EEEEEEEEEE"))
      val dl = new Term().fill().feed(s"$E[2;4r$E[3;1H$E[M")
      eq("dl", dl.text, Vector("AAAAAAAAAA", "BBBBBBBBBB", "DDDDDDDDDD", "", "EEEEEEEEEE"))
    }
    test("region: IL / DL outside the region do nothing") {
      val t = new Term().fill().feed(s"$E[2;4r$E[1;1H$E[L$E[5;1H$E[M")
      eq("text", t.text, Vector("AAAAAAAAAA", "BBBBBBBBBB", "CCCCCCCCCC", "DDDDDDDDDD", "EEEEEEEEEE"))
    }
    test("region: CSI r with no parameters resets to the full screen") {
      val t = new Term().feed(s"$E[2;4r$E[r")
      eq("region", (t.g.regTop, t.g.regBot), (0, 4))
    }
    test("region: invalid regions are ignored (top >= bottom)") {
      val t = new Term().feed(s"$E[3;3H$E[3;3r$E[4;2r")
      eq("region", (t.g.regTop, t.g.regBot), (0, 4))
      eq("pos unchanged", t.pos, (2, 2))
    }
    test("region: bottom larger than the screen is clamped") {
      val t = new Term().feed(s"$E[2;99r")
      eq("region", (t.g.regTop, t.g.regBot), (1, 4))
    }
    test("region: DECOM makes CUP relative to the region") {
      val t = new Term().feed(s"$E[2;4r$E[?6h")
      eq("home", t.pos, (0, 1))
      eq("cup", t.feed(s"$E[1;1H").pos, (0, 1))
      eq("clamp", t.feed(s"$E[99;1H").pos, (0, 3))
    }
    test("region: DECOM CUD/CUU go through goto and add the region top again (alacritty move_down/move_up)") {
      val t = new Term().feed(s"$E[2;4r$E[?6h")
      eq("home", t.g.cursorY, 1)
      eq("CUD 1 lands two rows lower", t.feed(s"$E[B").g.cursorY, 3)
      eq("down clamps to the region bottom", t.feed(s"$E[99B").g.cursorY, 3)
      eq("up clamps to the screen top, not the region top", t.feed(s"$E[99A").g.cursorY, 0)
    }
    test("region: DECOM CNL/CPL also go through goto") {
      val t = new Term().feed(s"$E[2;4r$E[?6h$E[3C$E[E")
      eq("CNL", t.pos, (0, 3))
      eq("CPL", t.feed(s"$E[3C$E[F").pos, (0, 3))
    }
    test("region: DECOM off restores absolute addressing") {
      val t = new Term().feed(s"$E[2;4r$E[?6h$E[?6l$E[1;1H")
      eq("pos", t.pos, (0, 0))
    }
    test("region: DSR 6 reports the absolute row") {
      val t = new Term().feed(s"$E[2;4r$E[?6h$E[1;1H$E[6n")
      eq("reply", t.replies.toVector, Vector(s"$E[2;1R"))
    }
    test("region: wrapping at the region bottom scrolls the region") {
      val t = new Term().fill().feed(s"$E[2;3r$E[3;1Habcdefghijk")
      eq("text", t.text, Vector("AAAAAAAAAA", "abcdefghij", "k", "DDDDDDDDDD", "EEEEEEEEEE"))
    }
    test("region: scrolling a 1-row remainder clears it") {
      val t = new Term().fill().feed(s"$E[2;3r$E[3;1H\n\n\n")
      eq("text", t.text, Vector("AAAAAAAAAA", "", "", "DDDDDDDDDD", "EEEEEEEEEE"))
    }

  // ---- スクロールバック(リングバッファ)

  private def scrollback(): Unit =
    test("scrollback: output longer than the screen scrolls into history") {
      val t = new Term(8, 5, 20)
      for i <- 0 until 15 do t.feed(s"L$i\r\n")
      eq("history", t.g.historySize, 11)
      eq("-1", t.line(-1), "L10")
      eq("-11", t.line(-11), "L0")
      eq("screen", t.text, Vector("L11", "L12", "L13", "L14", ""))
    }
    test("scrollback: exceeding the limit drops the oldest lines") {
      val t = new Term(8, 5, 20)
      for i <- 0 until 100 do t.feed(s"L$i\r\n")
      eq("history", t.g.historySize, 20)
      eq("-1", t.line(-1), "L95")
      eq("-20", t.line(-20), "L76")
      eq("screen", t.text, Vector("L96", "L97", "L98", "L99", ""))
    }
    test("scrollback: ring wraps correctly after many rotations (limit 50, 1000 lines)") {
      val t = new Term(8, 5, 50)
      for i <- 0 until 1000 do t.feed(s"L$i\r\n")
      eq("history", t.g.historySize, 50)
      eq("-1", t.line(-1), "L995")
      eq("-50", t.line(-50), "L946")
      eq("screen top", t.line(0), "L996")
    }
    test("scrollback: default limit of 10000 lines") {
      val t = new Term(8, 4, Grid.DefaultScrollback)
      for i <- 0 until 10100 do t.feed(s"L$i\r\n")
      eq("history", t.g.historySize, 10000)
      eq("-1", t.line(-1), "L10096")
      eq("-10000", t.line(-10000), "L97")
      eq("screen", t.text, Vector("L10097", "L10098", "L10099", ""))
    }
    test("scrollback: a single very long line wraps without breaking") {
      val t = new Term(10, 4, 30)
      t.feed("x" * 100000)
      invariants(t)
      eq("history", t.g.historySize, 30)
      yes("wrapped", t.g.isWrapped(-1))
    }
    test("scrollback: line count bigger than history + screen") {
      val t = new Term(6, 3, 5)
      t.feed((0 until 5000).map(i => s"n$i").mkString("\r\n"))
      eq("history", t.g.historySize, 5)
      eq("bottom", t.line(2), "n4999")
      eq("-1", t.line(-1), "n4996")
    }
    test("scrollback: colors and attributes travel with scrolled lines") {
      val t = new Term(6, 3, 5).feed(s"$E[1;31mred$E[0m\r\n\r\n\r\n\r\n")
      eq("fg", t.at(0, -2).fg, Color.indexed(1))
      eq("bold", t.at(0, -2).flags & F.Bold, F.Bold)
    }
    test("scrollback: out of range reads are blank") {
      val t = new Term().feed("abc")
      eq("above", t.at(0, -1).cp, 0)
      eq("line", t.line(-5), "")
    }
    test("scrollback: history stays untouched by region scrolling that does not start at the top") {
      val t = new Term().fill().feed(s"$E[2;4r$E[4;1H\n\n\n")
      eq("history", t.g.historySize, 0)
    }
    test("scrollback: RIS clears the history") {
      val t = new Term().fill().feed("\r\n\r\n").feed(s"${E}c")
      eq("history", t.g.historySize, 0)
      eq("text", t.text, blank)
    }
    test("alt screen: has no scrollback") {
      val t = new Term(8, 4, 20).feed(s"$E[?1049h")
      for i <- 0 until 30 do t.feed(s"A$i\r\n")
      eq("history", t.g.historySize, 0)
      t.feed(s"$E[?1049l")
      eq("primary history", t.g.historySize, 0)
    }

  // ---- 全角・絵文字

  private def wideChars(): Unit =
    test("wide: occupies two cells") {
      val t = new Term().feed("あい")
      eq("head", t.at(0, 0).cp, 0x3042)
      eq("head flags", t.at(0, 0).flags & (F.Wide | F.WideSpacer), F.Wide)
      eq("spacer flags", t.at(1, 0).flags & (F.Wide | F.WideSpacer), F.WideSpacer)
      eq("second", t.at(2, 0).cp, 0x3044)
      eq("cursor", t.pos, (4, 0))
      eq("text", t.line(0), "あい")
    }
    test("wide: mixed with narrow characters") {
      val t = new Term().feed("aあb")
      eq("cursor", t.pos, (4, 0))
      eq("text", t.line(0), "aあb")
      eq("b cell", t.at(3, 0).cp, 'b'.toInt)
    }
    test("wide: at the last column wraps with a leading spacer") {
      val t = new Term().feed("123456789あ")
      eq("leading spacer", t.at(9, 0).flags & F.LeadingSpacer, F.LeadingSpacer)
      eq("row 0", t.line(0), "123456789")
      eq("row 1", t.line(1), "あ")
      yes("wrapped", t.g.isWrapped(0))
      eq("cursor", t.pos, (2, 1))
    }
    test("wide: not written when autowrap is off and it does not fit") {
      val t = new Term().feed(s"$E[?7l123456789あ")
      eq("row 0", t.line(0), "123456789")
      eq("row 1", t.line(1), "")
    }
    test("wide: fits exactly at columns 8-9") {
      val t = new Term().feed("12345678あ")
      eq("row 0", t.line(0), "12345678あ")
      yes("pending wrap", t.g.cursorWrapPending)
    }
    test("wide: overwriting the spacer clears the head") {
      val t = new Term().feed(s"あ$E[2Gx")
      eq("text", t.line(0), " x")
      eq("flags", t.at(0, 0).flags & F.Wide, 0)
    }
    test("wide: overwriting the head with a narrow char clears the spacer") {
      val t = new Term().feed("あ\rx")
      eq("text", t.line(0), "x")
      eq("spacer flag", t.at(1, 0).flags & F.WideSpacer, 0)
    }
    test("wide: overwriting a wide char with another wide char") {
      val t = new Term().feed("あ\rい")
      eq("text", t.line(0), "い")
      invariants(t)
    }
    test("wide: ECH through the spacer sanitizes the head") {
      val t = new Term().feed(s"あい$E[2G$E[1X")
      eq("text", t.line(0), "  い")
      invariants(t)
    }
    test("wide: EL 1 through the head leaves no orphan spacer") {
      val t = new Term().feed(s"あい$E[1G$E[1K")
      invariants(t)
      eq("text", t.line(0), "  い")
    }
    test("wide: DCH shifting a spacer to the front is sanitized") {
      val t = new Term().feed(s"あい\r$E[P")
      eq("text", t.line(0), " い")
      invariants(t)
    }
    test("wide: ICH pushing a wide char off the edge is sanitized") {
      val t = new Term().feed(s"12345678あ\r$E[1@")
      invariants(t)
    }
    test("wide: insert mode shifts by two cells") {
      val t = new Term().feed(s"ab\r$E[4hあ")
      eq("text", t.line(0), "あab")
      invariants(t)
    }
    test("wide: emoji are two cells wide") {
      val t = new Term().feed("🎉x")
      eq("cp", t.at(0, 0).cp, 0x1f389)
      eq("flags", t.at(0, 0).flags & F.Wide, F.Wide)
      eq("x cell", t.at(2, 0).cp, 'x'.toInt)
    }
    test("wide: fullwidth Latin letter") {
      val t = new Term().feed("Ａ")
      eq("cursor", t.pos, (2, 0))
    }
    test("wide: combining marks join the previous cell (alacritty push_zerowidth)") {
      val t = new Term().feed("e\u0301x")
      eq("text", t.line(0), "e\u0301x")
      eq("cursor", t.pos, (2, 0))
      eq("cell", (t.at(0, 0).cp, t.at(0, 0).zw), ('e'.toInt, "\u0301"))
      eq("next cell", t.at(1, 0).zw, "")
    }
    test("wide: several zero-width characters stack on one cell") {
      val t = new Term().feed("a\u0301\u0308\u200b")
      eq("zw", t.at(0, 0).zw, "\u0301\u0308\u200b")
    }
    test("wide: a zero-width character after a wide character joins the wide cell, not the spacer") {
      val t = new Term().feed("\u4e2d\u0301")
      eq("head", t.at(0, 0).zw, "\u0301")
      eq("spacer", t.at(1, 0).zw, "")
    }
    test("wide: with a wrap pending a zero-width character joins the last cell") {
      val t = new Term().feed("abcdefghij\u0301")
      eq("last", t.at(9, 0).zw, "\u0301")
      eq("still pending", t.g.cursorWrapPending, true)
    }
    test("wide: a zero-width character at the start of a line joins the first cell") {
      val t = new Term().feed("\u0301")
      eq("first", t.at(0, 0).zw, "\u0301")
      eq("cursor", t.pos, (0, 0))
    }
    test("wide: overwriting a cell drops its zero-width characters") {
      val t = new Term().feed("e\u0301\rx")
      eq("zw", t.at(0, 0).zw, "")
      eq("text", t.line(0), "x")
    }
    test("wide: zero-width characters move with the cell (ICH / DCH / scrolling / reflow)") {
      val t = new Term().feed("e\u0301f\r\u001b[2@")
      eq("ich", t.at(2, 0).zw, "\u0301")
      t.feed("\u001b[2P")
      eq("dch", t.at(0, 0).zw, "\u0301")
      t.feed("\u001b[5;1H\n")
      eq("scrolled into history", t.g.cellAt(0, -1).zw, "\u0301")
      t.g.resize(4, 5)
      yes("kept after reflow", (-t.g.historySize until 5).exists(y => t.g.cellAt(0, y).zw == "\u0301"))
    }
    test("wide: erasing a cell drops its zero-width characters") {
      val t = new Term().feed("e\u0301\u001b[1K")
      eq("zw", t.at(0, 0).zw, "")
    }
    test("wide: a cell keeps at most 32 UTF-16 units of zero-width characters") {
      val t = new Term().feed("a" + "\u0301" * 100)
      eq("len", t.at(0, 0).zw.length, Grid.MaxZeroWidth)
    }
    test("wide: the width table is unicode-width 0.2 (what alacritty uses)") {
      eq("soft hyphen is zero width", CharWidth.of(0xad), 0)
      eq("variation selector 16", CharWidth.of(0xfe0f), 0)
      eq("zero width space", CharWidth.of(0x200b), 0)
      eq("emoji", CharWidth.of(0x1f600), 2)
      eq("width-3 Khmer sign counts as wide", CharWidth.of(0x17d8), 2)
      eq("hangul jamo medial is zero width", CharWidth.of(0x1160), 0)
      eq("C1 control", CharWidth.of(0x85), -1)
      eq("unassigned is narrow", CharWidth.of(0x378), 1)
      eq("plane 2 ideograph", CharWidth.of(0x20000), 2)
      eq("tag character", CharWidth.of(0xe0041), 0)
      eq("out of range", CharWidth.of(0x110000), -1)
    }
    test("wide: width of ordinary characters") {
      eq("ascii", CharWidth.of('a'.toInt), 1)
      eq("cjk", CharWidth.of(0x4e2d), 2)
      eq("hangul", CharWidth.of(0xac00), 2)
      eq("latin accent", CharWidth.of(0xe9), 1)
      eq("combining", CharWidth.of(0x301), 0)
      eq("zwj", CharWidth.of(0x200d), 0)
      eq("control", CharWidth.of(0x1b), -1)
      eq("katakana half", CharWidth.of(0xff71), 1)
    }
    test("wide: a 1-column terminal never writes a wide char") {
      val t = new Term(1, 3, 5).feed("あa")
      invariants(t)
    }
    test("wide: wide chars scroll with their lines") {
      val t = new Term(6, 2, 5).feed("あい\r\n\r\n")
      eq("hist", t.line(-1), "あい")
      invariants(t)
    }

  // ---- SGR

  private def sgr(): Unit =
    def attr(seq: String): Cell = new Term().feed(s"$E[${seq}mx").at(0, 0)
    test("sgr: bold / dim / italic / underline / blink / inverse / hidden / strike") {
      eq("bold", attr("1").flags, F.Bold)
      eq("dim", attr("2").flags, F.Dim)
      eq("italic", attr("3").flags, F.Italic)
      eq("underline", attr("4").flags, F.Underline)
      eq("blink", attr("5").flags, F.Blink)
      eq("blink fast", attr("6").flags, F.Blink)
      eq("inverse", attr("7").flags, F.Inverse)
      eq("hidden", attr("8").flags, F.Hidden)
      eq("strike", attr("9").flags, F.Strike)
    }
    test("sgr: combined parameters") {
      val c = attr("1;3;4;7;9")
      eq("flags", c.flags, F.Bold | F.Italic | F.Underline | F.Inverse | F.Strike)
    }
    test("sgr: 16 colors") {
      eq("fg 31", attr("31").fg, Color.indexed(1))
      eq("fg 37", attr("37").fg, Color.indexed(7))
      eq("bg 44", attr("44").bg, Color.indexed(4))
      eq("fg 90", attr("90").fg, Color.indexed(8))
      eq("fg 97", attr("97").fg, Color.indexed(15))
      eq("bg 100", attr("100").bg, Color.indexed(8))
      eq("bg 107", attr("107").bg, Color.indexed(15))
    }
    test("sgr: 256 colors") {
      eq("fg", attr("38;5;196").fg, Color.indexed(196))
      eq("bg", attr("48;5;7").bg, Color.indexed(7))
      eq("fg 0", attr("38;5;0").fg, Color.indexed(0))
    }
    test("sgr: truecolor with semicolons") {
      eq("fg", attr("38;2;1;2;3").fg, Color.rgb(1, 2, 3))
      eq("bg", attr("48;2;255;128;0").bg, Color.rgb(255, 128, 0))
    }
    test("sgr: truecolor and 256 colors with colons") {
      eq("38:2:r:g:b", attr("38:2:1:2:3").fg, Color.rgb(1, 2, 3))
      eq("38:2::r:g:b", attr("38:2::1:2:3").fg, Color.rgb(1, 2, 3))
      eq("48:2::r:g:b", attr("48:2::9:8:7").bg, Color.rgb(9, 8, 7))
      eq("38:5:n", attr("38:5:9").fg, Color.indexed(9))
    }
    test("sgr: color followed by other attributes in the same sequence") {
      val c = attr("38;5;1;1;48;2;1;2;3")
      eq("fg", c.fg, Color.indexed(1))
      eq("bold", c.flags, F.Bold)
      eq("bg", c.bg, Color.rgb(1, 2, 3))
    }
    test("sgr: default colors 39 / 49") {
      val c = new Term().feed(s"$E[31;41m$E[39;49mx").at(0, 0)
      eq("fg", c.fg, Color.Default)
      eq("bg", c.bg, Color.Default)
    }
    test("sgr: 0 and an empty CSI m reset everything") {
      eq("0", new Term().feed(s"$E[1;31;4m$E[0mx").at(0, 0).flags, 0)
      val c = new Term().feed(s"$E[1;31;44m$E[mx").at(0, 0)
      eq("flags", c.flags, 0)
      eq("fg", c.fg, Color.Default)
      eq("bg", c.bg, Color.Default)
    }
    test("sgr: reset clears the underline color too") {
      eq("ul", new Term().feed(s"$E[58;5;9m$E[0mx").at(0, 0).ul, Color.Default)
    }
    test("sgr: individual resets 22 / 23 / 24 / 25 / 27 / 28 / 29") {
      eq("22", attr("1;2;22").flags, 0)
      eq("23", attr("3;23").flags, 0)
      eq("24", attr("4;24").flags, 0)
      eq("25", attr("5;25").flags, 0)
      eq("27", attr("7;27").flags, 0)
      eq("28", attr("8;28").flags, 0)
      eq("29", attr("9;29").flags, 0)
    }
    test("sgr: 21 cancels bold (alacritty), it is not double underline") {
      eq("21", attr("1;21").flags, 0)
      eq("21 alone", attr("21").flags, 0)
    }
    test("sgr: underline styles via colon sub-parameters") {
      eq("4:0", attr("4;4:0").flags, 0)
      eq("4:1", attr("4:1").flags, F.Underline)
      eq("4:2", attr("4:2").flags, F.DoubleUnderline)
      eq("4:3", attr("4:3").flags, F.Undercurl)
      eq("4:4", attr("4:4").flags, F.DottedUnderline)
      eq("4:5", attr("4:5").flags, F.DashedUnderline)
    }
    test("sgr: switching underline styles replaces the previous one") {
      eq("flags", attr("4;4:3").flags, F.Undercurl)
      eq("cancel", attr("4:3;24").flags, 0)
    }
    test("sgr: underline color 58 / 59") {
      eq("58;5", attr("58;5;9").ul, Color.indexed(9))
      eq("58;2", attr("58;2;1;2;3").ul, Color.rgb(1, 2, 3))
      eq("58:2::", attr("58:2::1:2:3").ul, Color.rgb(1, 2, 3))
      eq("59", attr("58;5;9;59").ul, Color.Default)
    }
    test("sgr: rejected parameters 11-19 and 51-55 change nothing") {
      for n <- (11 to 19) ++ (51 to 55) do
        val c = attr(n.toString)
        eq(s"flags $n", c.flags, 0)
        eq(s"fg $n", c.fg, Color.Default)
        eq(s"bg $n", c.bg, Color.Default)
    }
    test("sgr: malformed extended colors are ignored but consume their arguments") {
      val c = attr("38;5;999;1")
      eq("fg", c.fg, Color.Default)
      eq("bold still applies", c.flags, F.Bold)
      eq("incomplete rgb", attr("38;2;1;2").fg, Color.Default)
    }
    test("sgr: attributes are per cell and survive later changes") {
      val t = new Term().feed(s"$E[1;31ma$E[0mb$E[4;44mc")
      eq("a", (t.at(0, 0).flags, t.at(0, 0).fg), (F.Bold, Color.indexed(1)))
      eq("b", (t.at(1, 0).flags, t.at(1, 0).fg), (0, Color.Default))
      eq("c", (t.at(2, 0).flags, t.at(2, 0).bg), (F.Underline, Color.indexed(4)))
    }
    test("sgr: attributes survive scrolling inside the screen") {
      val t = new Term().feed(s"$E[1;32mtop$E[0m").feed(s"$E[5;1H\n\n")
      eq("fg", t.at(0, 0).fg, Color.Default) // 先頭行は履歴へ出た
      eq("hist fg", t.at(0, -2).fg, Color.indexed(2))
    }
    test("sgr: attributes are saved and restored with the cursor") {
      val t = new Term().feed(s"$E[1;31m${E}7$E[0m${E}8")
      eq("flags", t.g.currentFlags, F.Bold)
      eq("fg", t.g.currentFg, Color.indexed(1))
    }
    test("sgr: erased cells keep only the background") {
      val t = new Term().feed(s"$E[1;31;44m$E[3X")
      eq("flags", t.at(0, 0).flags, 0)
      eq("fg", t.at(0, 0).fg, Color.Default)
      eq("bg", t.at(0, 0).bg, Color.indexed(4))
    }

  // ---- モード

  private def modes(): Unit =
    test("mode: DECTCEM show/hide cursor") {
      val t = new Term()
      yes("default", t.g.showCursor)
      yes("hidden", !t.feed(s"$E[?25l").g.showCursor)
      yes("shown", t.feed(s"$E[?25h").g.showCursor)
    }
    test("mode: DECCKM; DECCOLM is ignored (M16): no clear, no region reset, no home") {
      yes("appCursor", new Term().feed(s"$E[?1h").g.appCursor)
      val t = new Term().fill().feed(s"$E[2;4r$E[3;3H$E[?3h")
      eq("kept", t.text.size, 5)
      yes("not cleared", t.text.exists(_.exists(_ != ' ')))
      eq("region kept", (t.g.regTop, t.g.regBot), (1, 3))
      eq("cursor kept", t.pos, (2, 2))
    }
    test("mode: DECSCNM (?5) is ignored (M16)") {
      val t = new Term().feed(s"$E[?5hab$E[?5$$p")
      eq("text", t.line(0), "ab")
      eq("DECRQM not recognized", t.replies.toVector, Vector(s"$E[?5;0$$y"))
    }
    test("mode: cursor blinking 12") {
      val t = new Term().feed(s"$E[?12h")
      yes("on", t.g.cursorBlinking)
      yes("off", !t.feed(s"$E[?12l").g.cursorBlinking)
    }
    test("mode: bracketed paste 2004") {
      val t = new Term().feed(s"$E[?2004h")
      yes("on", t.g.bracketedPaste)
      yes("off", !t.feed(s"$E[?2004l").g.bracketedPaste)
    }
    test("mode: focus reporting 1004; urgency 1042 and alternate scroll 1007 are ignored (M16)") {
      val t = new Term().feed(s"$E[?1004h$E[?1042h$E[?1007h")
      yes("focus", t.g.focusInOut)
      t.feed(s"$E[?1042$$p$E[?1007$$p")
      eq("not recognized", t.replies.toVector, Vector(s"$E[?1042;0$$y", s"$E[?1007;0$$y"))
      t.feed(s"$E[?1004l")
      yes("off", !t.g.focusInOut)
    }
    test("mode: synchronized update 2026 is recorded") {
      val t = new Term().feed(s"$E[?2026h")
      yes("on", t.g.syncUpdate)
      yes("off", !t.feed(s"$E[?2026l").g.syncUpdate)
    }
    test("mode: mouse modes 1000 / 1002 / 1003 are mutually exclusive") {
      val t = new Term().feed(s"$E[?1000h")
      yes("click", t.g.mouseClick)
      t.feed(s"$E[?1002h")
      yes("drag replaces click", t.g.mouseDrag && !t.g.mouseClick)
      t.feed(s"$E[?1003h")
      yes("motion replaces drag", t.g.mouseMotion && !t.g.mouseDrag)
      t.feed(s"$E[?1003l")
      yes("none", !t.g.mouseMotion && !t.g.mouseDrag && !t.g.mouseClick)
    }
    test("mode: mouse encoding 1006 only; 1005 / 1015 / 1016 are ignored (M16)") {
      val t = new Term().feed(s"$E[?1006h")
      yes("sgr", t.g.sgrMouse)
      t.feed(s"$E[?1005h$E[?1015h$E[?1016h")
      yes("sgr kept", t.g.sgrMouse)
      t.feed(s"$E[?1005$$p$E[?1015$$p$E[?1016$$p$E[?1001$$p")
      eq("not recognized", t.replies.toVector, Vector(s"$E[?1005;0$$y", s"$E[?1015;0$$y", s"$E[?1016;0$$y", s"$E[?1001;0$$y"))
      yes("1001 does not touch the others", { t.feed(s"$E[?1000h$E[?1001h"); t.g.mouseClick })
      t.feed(s"$E[?1006l")
      yes("sgr off", !t.g.sgrMouse)
    }
    test("mode: several modes in one sequence") {
      val t = new Term().feed(s"$E[?1;25;2004h")
      yes("all", t.g.appCursor && t.g.showCursor && t.g.bracketedPaste)
    }
    test("mode: unknown private modes are ignored") {
      val t = new Term().feed(s"$E[?9999h$E[?1h")
      yes("known one applied", t.g.appCursor)
    }
    test("mode: keypad application mode") {
      val t = new Term().feed(s"$E=")
      yes("on", t.g.appKeypad)
      yes("off", !t.feed(s"$E>").g.appKeypad)
    }
    test("mode: IRM inserts instead of overwriting") {
      val t = new Term().feed(s"abc\r$E[4hX")
      eq("line", t.line(0), "Xabc")
      t.feed(s"$E[4lY")
      eq("replace again", t.line(0), "XYbc")
    }
    test("mode: IRM pushes the last cell off the line") {
      val t = new Term().feed(s"abcdefghij\r$E[4hX")
      eq("line", t.line(0), "Xabcdefghi")
    }
    test("alt: 1049 saves the main screen and restores cursor") {
      val t = new Term().feed("main")
      eq("cursor", t.pos, (4, 0))
      t.feed(s"$E[?1049h")
      yes("in alt", t.g.isAltScreen)
      eq("alt blank", t.text, blank)
      t.feed(s"$E[HALT")
      eq("alt text", t.line(0), "ALT")
      t.feed(s"$E[?1049l")
      yes("back", !t.g.isAltScreen)
      eq("main restored", t.line(0), "main")
      eq("cursor restored", t.pos, (4, 0))
    }
    test("alt: the alt screen is cleared again on re-entry") {
      val t = new Term().feed(s"$E[?1049hjunk$E[?1049l$E[?1049h")
      eq("blank", t.text, blank)
    }
    test("alt: the alt screen starts at the main cursor position") {
      val t = new Term().feed(s"ab$E[?1049h")
      eq("pos", t.pos, (2, 0))
    }
    test("alt: attributes set in the alt screen do not leak back") {
      val t = new Term().feed(s"$E[?1049h$E[1;31m$E[?1049l")
      eq("flags", t.g.currentFlags, 0)
    }
    test("alt: entering twice is harmless") {
      val t = new Term().feed(s"main$E[?1049h$E[?1049hx$E[?1049l")
      eq("main", t.line(0), "main")
    }
    test("alt: leaving without entering is harmless") {
      eq("line", new Term().feed(s"abc$E[?1049l").line(0), "abc")
    }
    test("alt: 1049 reset on a fresh alt screen restores the saved cursor (DECSC at entry)") {
      val t = new Term().feed(s"$E[3;4H$E[?1049h$E[1;1H$E[?1049l")
      eq("pos", t.pos, (3, 2))
    }
    test("alt: 47 and 1047 are ignored like other unknown modes (alacritty only has 1049)") {
      val t = new Term().feed(s"main$E[?47hALT")
      yes("47 stays on main", !t.g.isAltScreen)
      t.feed(s"$E[?1047hX")
      yes("1047 stays on main", !t.g.isAltScreen)
      eq("main", t.line(0), "mainALTX")
      t.feed(s"$E[?47$$p$E[?1047$$p")
      eq("DECRQM: not recognized", t.replies.toVector, Vector(s"$E[?47;0$$y", s"$E[?1047;0$$y"))
    }
    test("alt: the main and the alternate screen have their own kitty keyboard stack (alacritty swap_alt)") {
      val t = new Term().feed(s"$E[>1u")
      eq("main", t.g.kbdMode, 1)
      t.feed(s"$E[?1049h")
      eq("alt starts empty", (t.g.kbdMode, t.g.keyboardStack), (0, Vector()))
      t.feed(s"$E[>4u")
      eq("alt push", t.g.kbdMode, 4)
      t.feed(s"$E[?1049l")
      eq("main restored", (t.g.kbdMode, t.g.keyboardStack), (1, Vector(1)))
      t.feed(s"$E[?1049h")
      eq("alt restored", (t.g.kbdMode, t.g.keyboardStack), (4, Vector(4)))
    }
    test("alt: scrolling in the alt screen does not touch the main screen") {
      val t = new Term().fill().feed(s"$E[?1049h")
      for _ <- 0 until 10 do t.feed("x\r\n")
      t.feed(s"$E[?1049l")
      eq("main", t.text, Vector("AAAAAAAAAA", "BBBBBBBBBB", "CCCCCCCCCC", "DDDDDDDDDD", "EEEEEEEEEE"))
    }
    test("alt: DECSC in the alt screen is independent of the main screen") {
      val t = new Term().feed(s"$E[2;2H${E}7$E[?1049h$E[4;4H${E}7$E[?1049l")
      eq("main saved cursor kept", t.feed(s"${E}8").pos, (1, 1))
    }
    test("reset: RIS restores defaults") {
      val t = new Term().fill().feed(s"$E[1;31m$E[2;4r$E[?7l$E[?25l$E[4h${E}c")
      eq("text", t.text, blank)
      eq("region", (t.g.regTop, t.g.regBot), (0, 4))
      yes("autowrap", t.g.autoWrap)
      yes("cursor", t.g.showCursor)
      yes("irm", !t.g.insertMode)
      eq("flags", t.g.currentFlags, 0)
      eq("pos", t.pos, (0, 0))
    }
    test("reset: RIS leaves the alt screen") {
      yes("main", !new Term().feed(s"$E[?1049h${E}c").g.isAltScreen)
    }
    test("reset: RIS resets tab stops") {
      val t = new Term().feed(s"$E[3g${E}c\t")
      eq("x", t.g.cursorX, 8)
    }

  // ---- 応答(DSR / DA / DECRQM / title stack / kitty)

  private def reports(): Unit =
    test("report: DSR 5") {
      eq("reply", new Term().feed(s"$E[5n").replies.toVector, Vector(s"$E[0n"))
    }
    test("report: DSR 6 cursor position") {
      eq("reply", new Term().feed(s"$E[3;4H$E[6n").replies.toVector, Vector(s"$E[3;4R"))
    }
    test("report: unknown DSR is ignored") {
      eq("none", new Term().feed(s"$E[7n").replies.size, 0)
    }
    test("report: primary DA") {
      eq("reply", new Term().feed(s"$E[c").replies.toVector, Vector(s"$E[?6c"))
      eq("0", new Term().feed(s"$E[0c").replies.toVector, Vector(s"$E[?6c"))
    }
    test("report: secondary DA") {
      eq("reply", new Term().feed(s"$E[>c").replies.toVector, Vector(s"$E[>0;${Grid.VersionNumber};1c"))
    }
    test("report: DA with a non-zero parameter is ignored") {
      eq("none", new Term().feed(s"$E[1c").replies.size, 0)
    }
    test("report: ESC Z (DECID)") {
      eq("reply", new Term().feed(s"${E}Z").replies.toVector, Vector(s"$E[?6c"))
    }
    test("report: DECRQM for ANSI modes") {
      eq("reset", new Term().feed(s"$E[4$$p").replies.toVector, Vector(s"$E[4;2$$y"))
      eq("set", new Term().feed(s"$E[4h$E[4$$p").replies.toVector, Vector(s"$E[4;1$$y"))
      eq("unknown", new Term().feed(s"$E[99$$p").replies.toVector, Vector(s"$E[99;0$$y"))
    }
    test("report: DECRQM for private modes") {
      eq("autowrap default set", new Term().feed(s"$E[?7$$p").replies.toVector, Vector(s"$E[?7;1$$y"))
      eq("cursor key reset", new Term().feed(s"$E[?1$$p").replies.toVector, Vector(s"$E[?1;2$$y"))
      eq("cursor key set", new Term().feed(s"$E[?1h$E[?1$$p").replies.toVector, Vector(s"$E[?1;1$$y"))
      eq("alt", new Term().feed(s"$E[?1049h$E[?1049$$p").replies.toVector, Vector(s"$E[?1049;1$$y"))
      eq("sync always reset", new Term().feed(s"$E[?2026h$E[?2026$$p").replies.toVector, Vector(s"$E[?2026;2$$y"))
      eq("DECCOLM not recognized (M16)", new Term().feed(s"$E[?3$$p").replies.toVector, Vector(s"$E[?3;0$$y"))
      eq("unknown", new Term().feed(s"$E[?9999$$p").replies.toVector, Vector(s"$E[?9999;0$$y"))
    }
    test("report: title stack push/pop with CSI 22/23 t") {
      val t = new Term().feed(s"$E]2;one\u0007$E[22t$E]2;two\u0007")
      eq("current", t.g.title, Some("two"))
      t.feed(s"$E[23t")
      eq("popped", t.g.title, Some("one"))
      t.feed(s"$E[23t")
      eq("empty pop keeps title", t.g.title, Some("one"))
    }
    test("report: CSI 22 t with a sub-parameter still pushes") {
      val t = new Term().feed(s"$E]2;a\u0007$E[22;2t$E]2;b\u0007$E[23;2t")
      eq("title", t.g.title, Some("a"))
    }
    test("report: CSI 18 t reports the size in characters") {
      eq("reply", new Term(12, 7, 5).feed(s"$E[18t").replies.toVector, Vector(s"$E[8;7;12t"))
    }
    test("report: rejected CSI t values (1-13, 15, 19-21, 24) are ignored") {
      val t = new Term()
      for n <- (1 to 13) ++ Seq(15) ++ (19 to 21) ++ Seq(24) do t.feed(s"$E[${n}t")
      eq("no replies", t.replies.size, 0)
      eq("text", t.text, blank)
    }
    test("report: CSI 14 t is not answered") {
      eq("none", new Term().feed(s"$E[14t").replies.size, 0)
    }
    test("report: DECSCUSR cursor styles") {
      val t = new Term().feed(s"$E[3 q")
      eq("underline blinking", (t.g.cursorShape, t.g.cursorBlinking), (1, true))
      t.feed(s"$E[6 q")
      eq("beam steady", (t.g.cursorShape, t.g.cursorBlinking), (2, false))
      t.feed(s"$E[2 q")
      eq("block steady", (t.g.cursorShape, t.g.cursorBlinking), (0, false))
      t.feed(s"$E[0 q")
      yes("default", t.g.cursorStyleDefault)
    }
    test("report: kitty keyboard stack push / query / pop") {
      val t = new Term().feed(s"$E[>5u$E[>1u$E[?u")
      eq("stack", t.g.keyboardStack, Vector(5, 1))
      eq("query", t.replies.toVector, Vector(s"$E[?1u"))
      t.feed(s"$E[<u")
      eq("popped", t.g.keyboardStack, Vector(5))
      t.feed(s"$E[<9u")
      eq("popped all", t.g.keyboardStack, Vector())
    }
    test("report: kitty keyboard set with replace / union / difference") {
      val t = new Term().feed(s"$E[=5;1u")
      eq("replace", t.g.kbdMode, 5)
      t.feed(s"$E[=2;2u")
      eq("union", t.g.kbdMode, 7)
      t.feed(s"$E[=1;3u")
      eq("difference", t.g.kbdMode, 6)
    }
    test("report: DCS = s hook/unhook is recorded and prints nothing") {
      val t = new Term().feed(s"${E}P=1s$E\\x")
      eq("hook", t.g.dcsHookCount, 1)
      eq("unhook", t.g.dcsUnhookCount, 1)
      eq("last", t.g.lastDcs, Some(("=", 's')))
      eq("text", t.line(0), "x")
    }
    test("report: DCS body is not printed") {
      eq("text", new Term().feed(s"${E}P1pabc$E\\z").line(0), "z")
    }
    test("report: SOS / PM / APC strings are swallowed") {
      eq("text", new Term().feed(s"a${E}X junk $E\\b$E^pm$E\\c${E}_apc$E\\d").line(0), "abcd")
    }

  // ---- OSC

  private def osc(): Unit =
    test("osc: 0 and 2 set the title") {
      val t = new Term().feed(s"$E]0;hello\u0007")
      eq("0", t.g.title, Some("hello"))
      t.feed(s"$E]2;world$E\\")
      eq("2", t.g.title, Some("world"))
    }
    test("osc: title joins extra parameters with semicolons and trims") {
      eq("title", new Term().feed(s"$E]2;  a;b;c  \u0007").g.title, Some("a;b;c"))
    }
    test("osc: OSC 1 (icon name) is rejected") {
      eq("title", new Term().feed(s"$E]1;icon\u0007").g.title, None)
    }
    test("osc: unknown OSC numbers are ignored") {
      val t = new Term().feed(s"$E]9999;x\u0007ok")
      eq("title", t.g.title, None)
      eq("text", t.line(0), "ok")
    }
    test("osc: an empty OSC is ignored") {
      eq("text", new Term().feed(s"$E]\u0007ok").line(0), "ok")
    }
    test("osc: UTF-8 title") {
      eq("title", new Term().feed(s"$E]2;日本語\u0007").g.title, Some("日本語"))
    }
    test("osc: 8 hyperlink marks the following cells") {
      val t = new Term().feed(s"a$E]8;;http://example.com\u0007bc$E]8;;\u0007d")
      eq("a", t.at(0, 0).link, 0)
      yes("b", t.at(1, 0).link > 0)
      eq("b == c", t.at(1, 0).link, t.at(2, 0).link)
      eq("d", t.at(3, 0).link, 0)
      eq("uri", t.g.hyperlinkAt(1, 0), Some((None, "http://example.com")))
    }
    test("osc: 8 with an id") {
      val t = new Term().feed(s"$E]8;id=abc;http://x.test/a;b\u0007z")
      eq("link", t.g.hyperlinkAt(0, 0), Some((Some("abc"), "http://x.test/a;b")))
    }
    test("osc: 8 reuses the link id for the same id and uri") {
      val t = new Term().feed(s"$E]8;id=q;http://u\u0007a$E]8;;\u0007b$E]8;id=q;http://u\u0007c")
      eq("same", t.at(0, 0).link, t.at(2, 0).link)
    }
    test("osc: 8 with different uris get different ids") {
      val t = new Term().feed(s"$E]8;;http://one\u0007a$E]8;;http://two\u0007b")
      yes("different", t.at(0, 0).link != t.at(1, 0).link)
    }
    test("osc: 8 is saved and restored with the cursor") {
      val t = new Term().feed(s"$E]8;;http://u\u0007${E}7$E]8;;\u0007${E}8a")
      yes("link", t.at(0, 0).link > 0)
    }
    test("osc: 52 stores clipboard data; a query (?) is ignored: write only (M16)") {
      val t = new Term().feed(s"$E]52;c;SGVsbG8=\u0007")
      eq("store", t.g.clipboardStore, Some(('c', "SGVsbG8=")))
      t.g.clipboardStore = None
      t.feed(s"$E]52;p;?\u0007")
      eq("query is not recorded", t.g.clipboardStore, None)
      eq("no reply", t.replies.toVector, Vector.empty[String])
    }
    test("osc: 52 with an empty target defaults to c") {
      eq("store", new Term().feed(s"$E]52;;QQ==\u0007").g.clipboardStore, Some(('c', "QQ==")))
    }
    test("osc: 4 sets a palette color") {
      val t = new Term().feed(s"$E]4;1;rgb:ff/00/80\u0007")
      eq("color", t.g.paletteColor(1), 0xff0080)
      eq("untouched", t.g.paletteColor(2), Grid.defaultPalette(2))
    }
    test("osc: 4 accepts #rgb and #rrggbb forms") {
      val t = new Term().feed(s"$E]4;1;#fff\u0007$E]4;2;#102030\u0007")
      eq("#fff", t.g.paletteColor(1), 0xf0f0f0)
      eq("#rrggbb", t.g.paletteColor(2), 0x102030)
    }
    test("osc: 4 with several index/color pairs") {
      val t = new Term().feed(s"$E]4;1;#ff0000;2;#00ff00\u0007")
      eq("1", t.g.paletteColor(1), 0xff0000)
      eq("2", t.g.paletteColor(2), 0x00ff00)
    }
    test("osc: 4 query answers with the current color") {
      val t = new Term().feed(s"$E]4;1;#102030\u0007$E]4;1;?\u0007")
      eq("reply", t.replies.toVector, Vector(s"$E]4;1;rgb:1010/2020/3030\u0007"))
    }
    test("osc: 4 query terminator follows the request (ST)") {
      val t = new Term().feed(s"$E]4;2;?$E\\")
      eq("reply", t.replies.toVector, Vector(s"$E]4;2;rgb:9090/a9a9/5959$E\\"))
    }
    test("osc: 4 with an even number of parameters is ignored") {
      val t = new Term().feed(s"$E]4;1\u0007")
      eq("color", t.g.paletteColor(1), Grid.defaultPalette(1))
    }
    test("osc: 4 with a bad index is ignored") {
      val t = new Term().feed(s"$E]4;999;#ffffff\u0007")
      eq("replies", t.replies.size, 0)
    }
    test("osc: 104 resets one or all palette colors") {
      val t = new Term().feed(s"$E]4;1;#111111;2;#222222\u0007$E]104;1\u0007")
      eq("1 reset", t.g.paletteColor(1), Grid.defaultPalette(1))
      eq("2 kept", t.g.paletteColor(2), 0x222222)
      t.feed(s"$E]104\u0007")
      eq("all reset", t.g.paletteColor(2), Grid.defaultPalette(2))
    }
    test("osc: 10 / 11 / 12 set dynamic colors") {
      val t = new Term().feed(s"$E]10;#112233\u0007$E]11;#445566\u0007$E]12;#778899\u0007")
      eq("fg", t.g.dynamicColor(0), 0x112233)
      eq("bg", t.g.dynamicColor(1), 0x445566)
      eq("cursor", t.g.dynamicColor(2), 0x778899)
    }
    test("osc: 10 with several parameters sets 10, 11, 12 in order") {
      val t = new Term().feed(s"$E]10;#010101;#020202;#030303\u0007")
      eq("fg", t.g.dynamicColor(0), 0x010101)
      eq("bg", t.g.dynamicColor(1), 0x020202)
      eq("cursor", t.g.dynamicColor(2), 0x030303)
    }
    test("osc: 10 / 11 / 12 queries") {
      val t = new Term().feed(s"$E]10;?\u0007$E]11;?\u0007$E]12;?$E\\")
      eq("replies", t.replies.toVector, Vector(
        s"$E]10;rgb:d8d8/d8d8/d8d8\u0007",
        s"$E]11;rgb:1818/1818/1818\u0007",
        s"$E]12;rgb:d8d8/d8d8/d8d8$E\\",
      ))
    }
    test("osc: 110 / 111 / 112 reset dynamic colors") {
      val t = new Term().feed(s"$E]10;#010101\u0007$E]11;#020202\u0007$E]12;#030303\u0007$E]110\u0007$E]111\u0007$E]112\u0007")
      eq("fg", t.g.dynamicColor(0), Grid.defaultDynamic(0))
      eq("bg", t.g.dynamicColor(1), Grid.defaultDynamic(1))
      eq("cursor", t.g.dynamicColor(2), Grid.defaultDynamic(2))
    }
    test("osc: 13 is not a dynamic color") {
      val t = new Term().feed(s"$E]13;#010101\u0007")
      eq("fg", t.g.dynamicColor(0), Grid.defaultDynamic(0))
    }
    test("osc: 7 stores the working directory (file: URLs only)") {
      val t = new Term().feed(s"$E]7;file://host/tmp\u0007")
      eq("cwd", t.g.cwd, Some("file://host/tmp"))
      t.feed(s"$E]7;http://nope\u0007")
      eq("non-file ignored", t.g.cwd, Some("file://host/tmp"))
      t.feed(s"$E]7;\u0007")
      eq("cleared", t.g.cwd, None)
    }
    test("osc: 50 sets the cursor shape") {
      val t = new Term().feed(s"$E]50;CursorShape=1\u0007")
      eq("beam", t.g.cursorShape, 2)
      t.feed(s"$E]50;CursorShape=2\u0007")
      eq("underline", t.g.cursorShape, 1)
      t.feed(s"$E]50;CursorShape=0\u0007")
      eq("block", t.g.cursorShape, 0)
    }
    test("osc: color parsing helpers") {
      eq("rgb: 1 digit", Grid.xparseColor("rgb:f/0/f"), Some(0xff00ff))
      eq("rgb: 4 digits", Grid.xparseColor("rgb:ffff/0000/8080"), Some(0xff0080))
      eq("rgb: too long", Grid.xparseColor("rgb:fffff/0/0"), None)
      eq("rgb: wrong count", Grid.xparseColor("rgb:ff/ff"), None)
      eq("#: 12 digits", Grid.xparseColor("#ffff00000000"), Some(0xff0000))
      eq("bad", Grid.xparseColor("red"), None)
      eq("parseNumber", (Grid.parseNumber("255"), Grid.parseNumber("256"), Grid.parseNumber("")), (Some(255), None, None))
    }

  // ---- ファズ / 長時間出力

  private def fuzz(): Unit =
    final class Rng(var s: Long):
      def next(n: Int): Int =
        s = s * 6364136223846793005L + 1442695040888963407L
        ((s >>> 33) % n).toInt

    test("fuzz: random bytes never break the invariants (several sizes)") {
      for (cols, rows) <- Seq((1, 1), (2, 1), (1, 3), (2, 2), (5, 3), (80, 24), (13, 7)) do
        val t = new Term(cols, rows, 16)
        val rng = new Rng(cols * 1000L + rows)
        var done = 0
        while done < 60000 do
          val n = 1 + rng.next(64)
          val chunk = new Array[Byte](n)
          var i = 0
          while i < n do
            chunk(i) = rng.next(256).toByte
            i += 1
          t.parser.advance(chunk)
          done += n
          invariants(t)
    }
    test("fuzz: random escape sequences keep every invariant (cursor, region, history, wide pairs)") {
      val frags = Vector(
        s"$E[1;31m", s"$E[0m", s"$E[2J", s"$E[H", s"$E[5;5H", s"$E[3A", s"$E[2B", s"$E[4C", s"$E[2D", s"$E[2;4r",
        s"$E[r", s"$E[2L", s"$E[3M", s"$E[2@", s"$E[3P", s"$E[2X", s"$E[S", s"$E[3T", s"${E}M", s"${E}D", s"${E}E",
        s"${E}7", s"${E}8", s"$E[?1049h", s"$E[?1049l", s"$E[?7l", s"$E[?7h", s"$E[?6h", s"$E[?6l", s"$E[4h", s"$E[4l",
        "あ", "abc", "\r\n", "\t", "\b", "🎉", s"$E[K", s"$E[1J", s"$E[?25l", s"$E[2K", s"$E[1K", s"$E[1J",
        s"$E[9;9H", s"$E[99C", s"$E[99B", s"$E[3I", s"$E[2Z", s"$E[3b", s"$E]2;t\u0007", s"$E]8;;u\u0007", s"$E[38;2;1;2;3m",
        "いうえ", s"$E#8", s"${E}c", s"$E[?47h", s"$E[?47l", s"$E[?1047h", s"$E[?1047l", s"$E[0 q", s"$E[6n",
      )
      for (cols, rows) <- Seq((1, 1), (2, 2), (6, 4), (10, 5), (3, 8)) do
        val t = new Term(cols, rows, 12)
        val rng = new Rng(7L + cols * 31 + rows)
        var i = 0
        while i < 6000 do
          t.feed(frags(rng.next(frags.length)))
          invariants(t)
          i += 1
    }
    test("fuzz: background colors, combining marks, inserts and resizes keep the storage invariants (occ / tail background)") {
      val frags = Vector(
        s"$E[41m", s"$E[44m", s"$E[49m", s"$E[0m", s"$E[48;5;9m", s"$E[48;2;1;2;3m", "\u0301", "e\u0301", s"$E[2J", s"$E[H", s"$E[3J",
        s"$E[2;4r", s"$E[r", s"$E[2L", s"$E[3M", s"$E[2@", s"$E[3P", s"$E[2X", s"$E[S", s"$E[3T", s"${E}M", s"${E}D",
        s"$E[?1049h", s"$E[?1049l", s"$E[4h", s"$E[4l", "あ", "abc", "xyzxyzxyz", "\r\n", "\n", "\n\n\n", "\t", "\b", s"$E[K", s"$E[1K", s"$E[2K",
        s"$E[J", s"$E[1J", s"$E#8", s"${E}c", s"$E[5;5H", s"$E[99C", s"$E[9;9H", s"$E[?7l", s"$E[?7h", s"$E]8;;u\u0007", s"$E[4m",
      )
      for (cols, rows, sb) <- Seq((1, 1, 5), (2, 2, 12), (6, 4, 30), (10, 5, 12), (3, 8, 2500)) do
        val t = new Term(cols, rows, sb)
        val rng = new Rng(11L + cols * 17 + rows)
        var i = 0
        while i < 6000 do
          val r = rng.next(frags.length + 3)
          if r >= frags.length then t.g.resize(1 + rng.next(12), 1 + rng.next(9))
          else t.feed(frags(r))
          if i % 7 == 0 then invariants(t)
          i += 1
        invariants(t)
    }
    test("storage: the ring grows with the history, keeps every line and stays within the limit") {
      val t = new Term(8, 3, 2500)
      eq("starts with the visible rows only", t.g.storageRows, 3)
      var n = 0
      while n < 3000 do
        t.feed(f"\u001b[4${n % 8}m$n%04d\u001b[0m\r\n")
        n += 1
      eq("history is capped", t.g.historySize, 2500)
      eq("storage is capped", t.g.storageRows, 2503)
      // 最新の履歴は 2999 - 3 .. (画面は空行 + 2 行)。履歴の最古は 3000 + 1 - 2503 行目に当たる
      eq("newest history line", t.g.lineText(-1), f"${2997}%04d")
      eq("oldest history line", t.g.lineText(-2500), f"${498}%04d")
      eq("bg survives growth", t.g.cellAt(0, -1).bg, Color.indexed(2997 % 8))
      yes("invariants", t.g.checkInvariants().isEmpty)
    }
    test("storage: scrolling with a colored background and then a default one leaves no stale cells") {
      val t = new Term(6, 3, 50)
      t.feed(s"$E[44mabcdef\r\n$E[0mx\r\n$E[41m\r\n\r\n\r\n$E[0m\r\n\r\n\r\n")
      eq("screen blank", t.text, Vector("", "", ""))
      yes("default background", (0 until 6).forall(x => t.g.cellAt(x, 1).bg == 0 && t.g.cellAt(x, 1).cp == 0))
      yes("invariants", t.g.checkInvariants().isEmpty)
    }
    test("storage: the style table is compacted and every cell keeps its colors and attributes (8-byte cells)") {
      // 1 万色の truecolor を履歴に流して表を何度も片付けさせ、片付けの後も画面・履歴・代替画面のセルが同じ見た目を返すこと
      val t = new Term(8, 4, 20000)
      val sb = new StringBuilder
      var k = 0
      while k < 12000 do
        sb.append(s"$E[38;2;${k & 0xff};${(k >> 8) & 0xff};7;${if k % 3 == 0 then 1 else 22}m")
        sb.append(if k % 5 == 0 then "あ" else "x")
        if k % 4 == 3 then sb.append("\r\n")
        k += 1
      t.feed(sb.toString)
      yes(s"compacted (${t.g.styleCompactions})", t.g.styleCompactions > 0)
      yes(s"table bounded (${t.g.styleCount})", t.g.styleCount < 20000)
      // 最後に書いた行と、ずっと前の履歴の行の見た目
      var y = -t.g.historySize
      var checked = 0
      while y < t.g.rows do
        var x = 0
        while x < t.g.cols do
          val c = t.g.cellAt(x, y)
          if c.cp != 0 then
            yes(s"fg truecolor at ($x,$y)", Color.kind(c.fg) == 2 && (c.fg & 0xff) == 7)
            if c.cp == 'あ'.toInt then yes(s"wide head at ($x,$y)", (c.flags & F.Wide) != 0)
            checked += 1
          x += 1
        y += 1
      yes(s"cells checked ($checked)", checked > 9000)
      val last = 11999
      eq("last cell fg", t.g.cellAt(3, t.g.cursorY - 1).fg, Color.rgb(last & 0xff, (last >> 8) & 0xff, 7))
      eq("last cell bold", t.g.cellAt(3, t.g.cursorY - 1).flags & F.Bold, 0)
      val first = t.g.cellAt(0, -t.g.historySize)
      eq("oldest cell fg", first.fg, Color.rgb(0, 0, 7))
      eq("oldest cell bold", first.flags & F.Bold, F.Bold)
      eq("oldest cell wide", first.flags & F.Wide, F.Wide)
      yes("invariants", t.g.checkInvariants().isEmpty)
    }
    test("fuzz: sequences split at random byte boundaries give the same result as one feed") {
      val frags = Vector(s"$E[1;31m", "あ", "abc", "\r\n", s"$E[2;4r", s"$E[3A", s"$E[?1049h", s"$E[?1049l", s"$E[2L", "🎉")
      val rng = new Rng(99)
      val input = (0 until 400).map(_ => frags(rng.next(frags.length))).mkString
      val bytes = input.getBytes(UTF_8)
      val whole = new Term(9, 5, 30)
      whole.parser.advance(bytes)
      val split = new Term(9, 5, 30)
      var off = 0
      while off < bytes.length do
        val n = math.min(1 + rng.next(7), bytes.length - off)
        split.parser.advance(bytes, off, n)
        off += n
      eq("screen", split.text, whole.text)
      eq("cursor", split.pos, whole.pos)
      eq("history", split.g.historySize, whole.g.historySize)
    }

  // ------------------------------------------------------------------ 実行

  /** 全テストを実行し、PASS/FAIL を `out` に流す。全部通れば true。 */
  def run(out: String => Unit): Boolean =
    define()
    var failed = 0
    for (name, body) <- tests do
      try body()
      catch
        case f: Fail =>
          failed += 1
          out(s"FAIL: M3 $name: ${f.getMessage}")
        case e: Throwable =>
          failed += 1
          out(s"FAIL: M3 $name: unexpected ${e.getClass.getName}: ${e.getMessage}")
    if failed == 0 then
      out(s"PASS: M3 grid: ${tests.size} cases")
      true
    else
      out(s"FAIL: M3 grid: $failed failure(s) in ${tests.size} cases")
      false
