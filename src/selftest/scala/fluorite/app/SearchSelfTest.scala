package fluorite.app

import fluorite.c.EglC
import fluorite.core.*
import fluorite.render.{Font, Renderer}

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable.ArrayBuffer

/**
 * M7 のテスト(`--selftest` から実行): 正規表現エンジン、検索、ビューポート(スクロールバック表示)、vi モード、ヒント、
 * 重ね描き(オフスクリーン GL で readPixels)。
 */
object SearchSelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private val E = "\u001b"

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private def yes(label: String, cond: Boolean): Unit =
    if !cond then throw new Fail(s"$label: expected true")

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  private val C = Mods.Control
  private val S = Mods.Shift

  // ------------------------------------------------------------------ 道具

  private def re(p: String, ic: Boolean = false): Regex =
    Regex.compile(p, ic) match
      case Right(r) => r
      case Left(e) => throw new Fail(s"pattern /$p/ did not compile: $e")

  private def cut(t: Array[Int], r: (Int, Int)): String = new String(t, r._1, r._2 - r._1)

  /** 最初の一致の文字列。 */
  private def m(p: String, text: String, ic: Boolean = false): Option[String] =
    val t = Regex.codePoints(text)
    re(p, ic).findAt(t).map(cut(t, _))

  private def all(p: String, text: String): Vector[String] =
    val t = Regex.codePoints(text)
    re(p).findAll(t).map(cut(t, _))

  private def bad(p: String): String =
    Regex.compile(p) match
      case Left(e) => e
      case Right(_) => throw new Fail(s"pattern /$p/ should not compile")

  private def feed(g: Grid, text: String): Unit = new VtParser(g).advance(text.getBytes(UTF_8))

  private def gridWith(cols: Int, rows: Int, text: String, sb: Int = 100): Grid =
    val g = new Grid(cols, rows, sb)
    feed(g, text)
    g

  private def lines(n: Int): String = (0 until n).map(i => s"l$i").mkString("\r\n")

  private def viewText(g: Grid, row: Int): String =
    val sb = new java.lang.StringBuilder
    var x = 0
    while x < g.cols do
      val c = g.viewCellAt(x, row).cp
      if c != 0 then sb.appendCodePoint(c)
      x += 1
    sb.toString

  private final class Rig(cols: Int, rows: Int, sb: Int = 100, geo: Geometry = Geometry(10, 20, 0, 0)):
    val written = new java.io.ByteArrayOutputStream
    val clip = new MemoryClipboard
    val grid = new Grid(cols, rows, sb)
    val s = new Session(grid, b => written.write(b, 0, b.length), clip, Osc52Mode.CopyPaste, KeyBindings.default, geo, 3, () => 0L)
    val input: InputHandler = s.input
    def out: String = new String(written.toByteArray, UTF_8)
    def reset(): Unit = written.reset()
    def feed(t: String): Rig =
      s.feed(t)
      this
    def key(k: Int, mods: Int = 0): Boolean =
      val h = input.keyEvent(k, 1, mods)
      input.keyEvent(k, 0, mods): Unit // 離す(GLFW では押下ごとに離す)
      h
    def chars(t: String): Unit = t.codePoints().forEach(cp => input.charEvent(cp))

  // ------------------------------------------------------------------ 定義

  private def define(): Unit =
    if tests.isEmpty then
      regexTests()
      searchTests()
      incrementalTests()
      viewportTests()
      viTests()
      hintTests()
      glTests()

  // ---- 正規表現

  private def regexTests(): Unit =
    test("regex: literals match anywhere and report the leftmost position") {
      eq("found", m("abc", "xxabcxx"), Some("abc"))
      eq("position", re("abc").findAt(Regex.codePoints("xxabcxx")), Some((2, 5)))
      eq("none", m("abd", "xxabcxx"), None)
    }
    test("regex: dot matches any character except newline") {
      eq("any", m("a.c", "abc"), Some("abc"))
      eq("dash", m("a.c", "a-c"), Some("a-c"))
      eq("not newline", m("a.c", "a\nc"), None)
    }
    test("regex: * + ? quantifiers are greedy") {
      eq("star", m("a*", "aaab"), Some("aaa"))
      eq("plus", m("a+b", "caaab"), Some("aaab"))
      eq("question", m("colou?r", "colour"), Some("colour"))
      eq("question none", m("colou?r", "color"), Some("color"))
      eq("plus needs one", m("a+", "bbb"), None)
    }
    test("regex: lazy quantifiers take the shortest match") {
      eq("lazy star", m("a.*?b", "axxbxxb"), Some("axxb"))
      eq("greedy star", m("a.*b", "axxbxxb"), Some("axxbxxb"))
      eq("lazy plus", m("a.+?b", "aabab"), Some("aab"))
      eq("lazy question", m("ab??", "ab"), Some("a"))
    }
    test("regex: counted repetition {n} {n,} {n,m}") {
      eq("exact", m("a{3}", "aaaa"), Some("aaa"))
      eq("range", m("a{2,3}", "aaaa"), Some("aaa"))
      eq("open", m("a{2,}", "aaaaa"), Some("aaaaa"))
      eq("too few", m("a{3}", "aa"), None)
      eq("zero or one", m("ca{0,1}t", "cat"), Some("cat"))
      eq("group count", m("(ab){2}", "ababab"), Some("abab"))
      eq("lazy range", m("a{1,3}?", "aaa"), Some("a"))
    }
    test("regex: alternation picks the leftmost match, then the first alternative that works") {
      eq("simple", m("cat|dog", "hotdog"), Some("dog"))
      eq("first alternative wins", m("a|ab", "ab"), Some("a"))
      eq("later alternative", m("ab|a", "ab"), Some("ab"))
      eq("three", m("x|y|z", "..z"), Some("z"))
      eq("backtracking-free priority", m("(a|ab)(c|bcd)", "abcd"), Some("abcd"))
    }
    test("regex: groups, non-capturing groups and repetition of groups") {
      eq("plus", m("(ab)+", "xababab!"), Some("ababab"))
      eq("non-capturing", m("(?:ab)+c", "ababc"), Some("ababc"))
      eq("alternation in a group", m("(a|b)*c", "abbac"), Some("abbac"))
      eq("nested", m("((a)(b))+", "abab"), Some("abab"))
    }
    test("regex: ^ and $ anchor the whole text") {
      eq("start", re("^abc").findAt(Regex.codePoints("abcabc")), Some((0, 3)))
      eq("start only", m("^abc", "xabc"), None)
      eq("end", re("abc$").findAt(Regex.codePoints("abcabc")), Some((3, 6)))
      eq("end only", m("abc$", "abcx"), None)
      eq("empty text", re("^$").findAt(Array.emptyIntArray), Some((0, 0)))
      eq("both", m("^a+$", "aaa"), Some("aaa"))
      eq("both fails", m("^a+$", "aab"), None)
    }
    test("regex: word boundaries \\b and \\B") {
      eq("word", m("\\bcat\\b", "a cat sat"), Some("cat"))
      eq("inside a word", m("\\bcat\\b", "concatenate"), None)
      eq("non-boundary", m("\\Bcat", "concat"), Some("cat"))
      eq("at the ends", m("\\bab\\b", "ab"), Some("ab"))
      eq("punctuation is a boundary", m("\\bfoo\\b", "(foo)"), Some("foo"))
    }
    test("regex: \\d \\D \\w \\W \\s \\S") {
      eq("digits", m("\\d+", "ab123cd"), Some("123"))
      eq("non-digits", m("\\D+", "12ab34"), Some("ab"))
      eq("word", m("\\w+", "  foo_1 "), Some("foo_1"))
      eq("non-word", m("\\W+", "ab, cd"), Some(", "))
      eq("space", m("\\s+", "a \t b"), Some(" \t "))
      eq("non-space", m("\\S+", "  ab  "), Some("ab"))
    }
    test("regex: character classes (ranges, negation, escapes inside, literal - and ])") {
      eq("range", m("[a-c]+", "xxabcabd"), Some("abcab"))
      eq("negated", m("[^a-c]+", "xxabc"), Some("xx"))
      eq("builtin inside", m("[\\d.]+", "v1.25x"), Some("1.25"))
      eq("dash first", m("[-a]+", "x-a-"), Some("-a-"))
      eq("dash last", m("[a-]+", "x-a-"), Some("-a-"))
      eq("bracket first", m("[]a]+", "x]a]"), Some("]a]"))
      eq("word class", m("[\\w-]+", "!foo-bar!"), Some("foo-bar"))
      eq("negated builtin", m("[^\\s]+", "  ab "), Some("ab"))
      eq("multiple ranges", m("[a-cx-z]+", "..axb.."), Some("axb"))
    }
    test("regex: escapes for metacharacters and control characters") {
      eq("dot", m("a\\.b", "axb a.b"), Some("a.b"))
      eq("star", m("a\\*", "a*"), Some("a*"))
      eq("backslash", m("a\\\\b", "a\\b"), Some("a\\b"))
      eq("parens", m("\\(x\\)", "(x)"), Some("(x)"))
      eq("tab", m("a\\tb", "a\tb"), Some("a\tb"))
      eq("newline", m("a\\nb", "a\nb"), Some("a\nb"))
      eq("hex", m("\\x41", "xAx"), Some("A"))
      eq("unicode", m("\\u00e9", "café"), Some("é"))
      eq("slash and dash", m("a/b-c", "a/b-c"), Some("a/b-c"))
    }
    test("regex: a brace that is not a repetition is a literal") {
      eq("open brace", m("a{", "a{"), Some("a{"))
      eq("braces", m("{x}", "{x}"), Some("{x}"))
      eq("comma", m("x{,3}", "x{,3}"), Some("x{,3}"))
    }
    test("regex: case-insensitive matching (literals, classes, negated classes)") {
      eq("literal", m("hello", "say HeLLo", ic = true), Some("HeLLo"))
      eq("class", m("[a-z]+", "ABC", ic = true), Some("ABC"))
      eq("sensitive by default", m("hello", "HELLO"), None)
      eq("negated class", m("[^a]", "A", ic = true), None)
      eq("non-ASCII", m("é", "É", ic = true), Some("É"))
    }
    test("regex: smart case (no uppercase in the pattern = ignore case)") {
      eq("lowercase pattern", Regex.smartCase("foo"), true)
      eq("uppercase pattern", Regex.smartCase("Foo"), false)
      eq("escapes are not uppercase letters", Regex.smartCase("\\S+\\d"), true)
      eq("matches any case", Regex.compileSmart("foo").toOption.get.isMatch("xFOOx"), true)
      eq("respects an uppercase letter", Regex.compileSmart("Foo").toOption.get.isMatch("foo"), false)
      eq("and still matches it", Regex.compileSmart("Foo").toOption.get.isMatch("Foo"), true)
    }
    test("regex: positions are code point indices (Unicode and emoji)") {
      eq("japanese", m("日本+", "日本本語"), Some("日本本"))
      eq("emoji index", re("a").findAt(Regex.codePoints("😀a")), Some((1, 2)))
      eq("dot is one code point", m("^.$", "😀"), Some("😀"))
      eq("class with non-ASCII", m("[あ-ん]+", "xxひらがなxx"), Some("ひらがな"))
    }
    test("regex: empty pattern, empty alternatives") {
      eq("empty pattern", re("").findAt(Regex.codePoints("abc")), Some((0, 0)))
      eq("empty alternative", m("a|", "b"), Some(""))
      eq("optional group", m("(|a)b", "ab"), Some("ab"))
      eq("star can match nothing", re("x*").findAt(Regex.codePoints("abc")), Some((0, 0)))
    }
    test("regex: findAll returns non-overlapping matches in order and skips empty ones") {
      eq("numbers", all("\\d+", "1 22 333"), Vector("1", "22", "333"))
      eq("positions", re("\\d+").findAll(Regex.codePoints("1 22 333")), Vector((0, 1), (2, 4), (5, 8)))
      eq("empty skipped", all("a*", "baab"), Vector("aa"))
      eq("non-overlapping", all("aa", "aaaaa"), Vector("aa", "aa"))
      eq("none", all("z", "abc"), Vector())
    }
    test("regex: findAt starts searching at the given offset") {
      val t = Regex.codePoints("ab ab ab")
      eq("from 1", re("ab").findAt(t, 1), Some((3, 5)))
      eq("from 6", re("ab").findAt(t, 6), Some((6, 8)))
      eq("^ does not match after the start", re("^ab").findAt(t, 3), None)
      eq("past the end", re("ab").findAt(t, 20), None)
    }
    test("regex: syntax errors are reported, not thrown") {
      yes("open paren", bad("(").contains("')'"))
      bad(")"): Unit
      bad("[a"): Unit
      bad("*a"): Unit
      bad("a{2,1}"): Unit
      bad("a\\"): Unit
      bad("[z-a]"): Unit
      bad("+"): Unit
      bad("x|*"): Unit
    }
    test("regex: unsupported features are rejected with a message (backreference, lookahead, unknown escape)") {
      yes("backreference", bad("(a)\\1").contains("backreference"))
      yes("lookahead", bad("a(?=b)").contains("unsupported"))
      yes("unknown escape", bad("\\q").contains("unknown escape"))
    }
    test("regex: a pattern that would expand to an enormous program is rejected") {
      yes("too large", bad("(((a{100}){100}){100})").contains("too large"))
    }
    test("regex: isFullMatch needs the whole string to match") {
      eq("yes", re("a+b").isFullMatch("aab"), true)
      eq("no", re("a+").isFullMatch("aab"), false)
      eq("alternation", re("ab|abc").isFullMatch("abc"), true)
    }
    test("regex: nested stars on a long input run in linear time (no catastrophic backtracking)") {
      val n = 20000
      val t0 = System.nanoTime()
      eq("(a*)*b", re("(a*)*b").findAt(Array.fill(n)('a'.toInt)), None)
      eq("(a|aa)+$", re("(a|aa)+$").findAt(Array.fill(n)('a'.toInt) :+ 'b'.toInt), None)
      eq("(x+x+)+y", re("(x+x+)+y").findAt(Array.fill(n)('x'.toInt)), None)
      eq("(a?){30}a{30}", re("(a?){30}a{30}").findAt(Array.fill(30)('a'.toInt)), Some((0, 30)))
      val ms = (System.nanoTime() - t0) / 1000000L
      yes(s"took $ms ms", ms < 8000)
    }
    test("regex: the time grows linearly with the input (4x input is about 4x time, not 16x)") {
      def time(n: Int): Long =
        val t = Array.fill(n)('a'.toInt)
        val r = re("(a*)*b")
        val t0 = System.nanoTime()
        r.findAt(t): Unit
        System.nanoTime() - t0
      time(2000): Unit // 暖機
      val small = math.max(time(10000), 1L)
      val big = time(40000)
      yes(s"ratio ${big.toDouble / small}", big.toDouble / small < 12.0)
    }
    test("regex: a long text with many matches is scanned in one pass") {
      val text = ("foo@bar.com, " * 5000)
      val t = Regex.codePoints(text)
      val t0 = System.nanoTime()
      val found = re("\\w+@\\w+\\.\\w+").findAll(t)
      eq("count", found.length, 5000)
      yes("fast", (System.nanoTime() - t0) / 1000000L < 5000)
    }

  // ---- 検索

  private def searchTests(): Unit =
    def rx(q: String): Regex = Regex.compileSmart(q).toOption.get

    test("search: every match on screen, in order, with its cells") {
      val g = gridWith(20, 3, "foo bar foo")
      eq("matches", Search.findAll(g, rx("foo")), Vector(Match(0, 0, 2, 0), Match(8, 0, 10, 0)))
    }
    test("search: matches on several rows") {
      val g = gridWith(20, 4, "one\r\ntwo one\r\nthree")
      eq("rows", Search.findAll(g, rx("one")), Vector(Match(0, 0, 2, 0), Match(4, 1, 6, 1)))
    }
    test("search: a match can continue across a wrapped line") {
      val g = gridWith(10, 3, "hello world")
      eq("wrapped", Search.findAll(g, rx("world")), Vector(Match(6, 0, 0, 1)))
      eq("across the wrap point", Search.findAll(g, rx("lo world")), Vector(Match(3, 0, 0, 1)))
    }
    test("search: a hard newline ends the line (no match across it)") {
      val g = gridWith(10, 3, "abc\r\ndef")
      eq("none", Search.findAll(g, rx("cd")), Vector())
      eq("each", Search.findAll(g, rx("^d")), Vector(Match(0, 1, 0, 1)))
    }
    test("search: the scrollback is searched too (negative rows)") {
      val g = gridWith(10, 3, "l0\r\nl1\r\nl2\r\nl3\r\nl4\r\nl5")
      eq("history", g.historySize, 3)
      eq("matches", Search.findAll(g, rx("l[13]")), Vector(Match(0, -2, 1, -2), Match(0, 0, 1, 0)))
    }
    test("search: wide characters give a two-cell match") {
      val g = gridWith(20, 3, "日本語")
      eq("cells", Search.findAll(g, rx("本語")), Vector(Match(2, 0, 5, 0)))
    }
    test("search: $ matches at the end of the used cells and spaces inside are matched") {
      val g = gridWith(20, 3, "foo bar")
      eq("end", Search.findAll(g, rx("bar$")), Vector(Match(4, 0, 6, 0)))
      eq("not at the end", Search.findAll(g, rx("foo$")), Vector())
      eq("space", Search.findAll(g, rx("o b")), Vector(Match(2, 0, 4, 0)))
    }
    test("search: smart case, and a capital letter in the query makes it case-sensitive") {
      val g = gridWith(20, 3, "Foo foo FOO")
      eq("insensitive", Search.findAll(g, rx("foo")).length, 3)
      eq("sensitive", Search.findAll(g, rx("Foo")), Vector(Match(0, 0, 2, 0)))
    }
    test("search state: refreshing once per batch of output gives the same matches and index as refreshing after every chunk (M19)") {
      val chunks = (0 until 60).map(i => s"line $i error ${i % 7} foo\r\n" + (if i % 5 == 0 then "x" * 130 + "error tail\r\n" else ""))
      val eager = new Grid(40, 5, 30)
      val lazyG = new Grid(40, 5, 30)
      val pe = new VtParser(eager)
      val pl = new VtParser(lazyG)
      val se = new SearchState
      val sl = new SearchState
      for s <- Seq(se -> eager, sl -> lazyG) do
        s._1.begin(fwd = true, 0, 0)
        s._1.setQuery(s._2, "error")
      for (c, i) <- chunks.zipWithIndex do
        val b = c.getBytes("UTF-8")
        pe.advance(b, 0, b.length)
        se.refresh(eager)
        se.version: Unit // 毎回求め直す
        pl.advance(b, 0, b.length)
        sl.refresh(lazyG) // 4 回に 1 回だけ読む
        if i % 4 == 3 then
          eq(s"matches after chunk $i", sl.matches, se.matches)
          eq(s"count after chunk $i", sl.matches.length, Search.findAll(lazyG, sl.regex.get).length)
      eq("final matches", sl.matches, se.matches)
      eq("matches are the full scan", sl.matches, Search.findAll(lazyG, sl.regex.get))
      for y <- -lazyG.historySize until lazyG.rows; x <- 0 until lazyG.cols do
        if se.kindAt(x, y) != 0 || sl.kindAt(x, y) != 0 then eq(s"kind ($x,$y)", sl.kindAt(x, y) != 0, se.kindAt(x, y) != 0)
    }
    test("hints (M19): the allocation-free scanner gives exactly the results of the old implementation") {
      val texts = Seq(
        "see https://example.com/a(b)c). and (https://x.org/p) or <https://y.org/q>, ok\r\n./src/main.scala: ~/notes.md and /usr/bin/env; also \"/tmp/a b\" =/etc/hosts, x/y",
        "日本語 https://example.com/日本語/path 全角 /ホーム/ファイル.txt と ../up/dir/ file:///tmp/x.txt?q=1&b=2!",
        "https://a.b/c" + "d" * 150 + " /very/long/" + "p" * 120 + " tail https://z.z/z... mailto:a@b.c,",
        "a\r\nb\r\n" + (1 to 40).map(i => s"line $i /path/$i https://h.example/$i").mkString("\r\n"),
        "no links here at all", "", "///// :// http:// / ~ . .. ./ ../",
      )
      for (t, ti) <- texts.zipWithIndex; (cols, rows) <- Seq((20, 4), (40, 6), (80, 24)) do
        val g = gridWith(cols, rows, t, 200)
        for off <- Seq(0, 1, 3) if off <= g.historySize do
          val top = -off
          val bot = rows - 1 - off
          eq(s"text $ti ${cols}x$rows off=$off", Hints.scan(g, top, bot), referenceScan(g, top, bot))
        eq(s"text $ti ${cols}x$rows all", Hints.scan(g, -g.historySize, rows - 1), referenceScan(g, -g.historySize, rows - 1))
    }
    test("hints (M19): refreshing once per batch gives the same candidates; unchanged content does not bump the version") {
      val r = new Rig(40, 5)
      r.input.hints.begin(r.grid)
      val v0 = r.input.hints.version
      r.feed("https://a.org/1\r\nhttps://b.org/2\r\n")
      r.feed("plain\r\nhttps://c.org/3")
      eq("candidates", r.input.hints.hints.map(_.text), referenceScan(r.grid, 0, 4).map(_.text))
      val v1 = r.input.hints.version
      yes("version moved", v1 > v0)
      r.input.onOutput() // 何も変わっていない
      eq("same content, same version", r.input.hints.version, v1)
      r.feed("\r\nhttps://d.org/4")
      eq("changed", r.input.hints.hints.map(_.text), referenceScan(r.grid, 0, 4).map(_.text))
      yes("version moved again", r.input.hints.version > v1)
    }
    test("search state: the first focus is the first match at or after the origin (forward), wrapping to the start") {
      val g = gridWith(20, 3, "foo bar foo")
      val s = new SearchState
      s.begin(fwd = true, 0, 0)
      s.setQuery(g, "foo")
      eq("from the top", s.focus, 0)
      s.begin(fwd = true, 1, 0)
      s.setQuery(g, "foo")
      eq("after the first", s.focus, 1)
      s.begin(fwd = true, 9, 0)
      s.setQuery(g, "foo")
      eq("wrap", s.focus, 0)
    }
    test("search state: backward search starts at the last match at or before the origin") {
      val g = gridWith(20, 3, "foo bar foo")
      val s = new SearchState
      s.begin(fwd = false, 19, 0)
      s.setQuery(g, "foo")
      eq("bottom", s.focus, 1)
      s.begin(fwd = false, 5, 0)
      s.setQuery(g, "foo")
      eq("middle", s.focus, 0)
      s.begin(fwd = false, 8, 0)
      s.setQuery(g, "foo")
      eq("exactly at a match", s.focus, 1)
    }
    test("search state: stepping goes through the matches and wraps around in both directions") {
      val g = gridWith(20, 3, "a1 a2 a3")
      val s = new SearchState
      s.begin(fwd = true, 0, 0)
      s.setQuery(g, "a\\d")
      eq("start", s.focus, 0)
      eq("next", s.step(sameDirection = true).map(_.x0), Some(3))
      eq("next 2", s.step(sameDirection = true).map(_.x0), Some(6))
      eq("wrap forward", s.step(sameDirection = true).map(_.x0), Some(0))
      eq("previous wraps back", s.step(sameDirection = false).map(_.x0), Some(6))
      eq("previous", s.step(sameDirection = false).map(_.x0), Some(3))
    }
    test("search state: in a backward search Enter goes up and the opposite goes down") {
      val g = gridWith(20, 3, "a1 a2 a3")
      val s = new SearchState
      s.begin(fwd = false, 19, 0)
      s.setQuery(g, "a\\d")
      eq("start at the last", s.focus, 2)
      eq("same direction goes up", s.step(sameDirection = true).map(_.x0), Some(3))
      eq("opposite goes down", s.step(sameDirection = false).map(_.x0), Some(6))
    }
    test("search state: typing refines the matches; an empty query clears them") {
      val g = gridWith(20, 3, "foo food fool")
      val s = new SearchState
      s.begin(fwd = true, 0, 0)
      s.setQuery(g, "fo")
      eq("fo", s.matches.length, 3)
      s.setQuery(g, "foo")
      eq("foo", s.matches.length, 3)
      s.setQuery(g, "food")
      eq("food", s.matches.length, 1)
      s.setQuery(g, "")
      eq("empty", (s.matches.length, s.focus), (0, -1))
    }
    test("search state: an invalid regex is reported and finds nothing") {
      val g = gridWith(20, 3, "foo")
      val s = new SearchState
      s.begin(fwd = true, 0, 0)
      s.setQuery(g, "(")
      eq("matches", s.matches.length, 0)
      yes("error", s.error.isDefined)
      yes("prompt shows it", s.prompt.contains("missing"))
      s.setQuery(g, "foo")
      eq("recovers", (s.error, s.matches.length), (None, 1))
    }
    test("search state: highlight ranges (match = 1, focused match = 2) including a match over two rows") {
      val g = gridWith(10, 3, "hello world")
      val s = new SearchState
      s.begin(fwd = true, 0, 0)
      s.setQuery(g, "world")
      eq("first cell", s.kindAt(6, 0), 2)
      eq("last cell of row 0", s.kindAt(9, 0), 2)
      eq("continues on row 1", s.kindAt(0, 1), 2)
      eq("after the match", s.kindAt(1, 1), 0)
      eq("before", s.kindAt(5, 0), 0)
      s.setQuery(g, "l")
      eq("others are 1", (s.kindAt(2, 0), s.kindAt(3, 0), s.kindAt(9, 0)), (2, 1, 1))
    }
    test("search state: the prompt shows the query and the position among the matches") {
      val g = gridWith(20, 3, "foo foo")
      val s = new SearchState
      s.begin(fwd = true, 0, 0)
      s.setQuery(g, "foo")
      eq("forward", s.prompt, "/foo  [1/2]")
      s.begin(fwd = false, 19, 0)
      s.setQuery(g, "zzz")
      eq("backward, no match", s.prompt, "?zzz  [no match]")
    }
    test("search state: refresh after new output keeps the focus on the same match") {
      val g = gridWith(20, 5, "foo\r\nbar")
      val s = new SearchState
      s.begin(fwd = true, 0, 0)
      s.setQuery(g, "ba|oo")
      s.step(sameDirection = true): Unit
      eq("focused bar", s.focused, Some(Match(0, 1, 1, 1)))
      feed(g, "\r\nbaz")
      s.refresh(g)
      eq("still bar", s.focused, Some(Match(0, 1, 1, 1)))
      eq("a new match appeared", s.matches.length, 3)
    }
    test("search: the input handler opens the prompt, searches as you type, moves the view to the match and closes on Esc") {
      val r = new Rig(10, 3)
      r.feed(lines(10))
      eq("bottom", r.grid.displayOffset, 0)
      r.key(70, C | S): Unit // Ctrl+Shift+F
      yes("active", r.input.search.active)
      r.chars("l2")
      eq("query", r.input.search.query, "l2")
      yes("found", r.input.search.focused.isDefined)
      yes(s"view moved to show history row ${r.input.search.focused.get.y0}", r.grid.displayOffset > 0)
      eq("overlay prompt", r.input.overlay.bottomLine, Some("/l2  [1/1]"))
      eq("nothing sent to the app", r.out, "")
      r.key(256): Unit // Esc
      eq("closed", r.input.search.active, false)
      eq("prompt gone", r.input.overlay.bottomLine, None)
    }
    test("search: Enter goes to the next match, Shift+Enter to the previous one, Backspace edits the query") {
      val r = new Rig(20, 6)
      r.feed("a1\r\na2\r\na3")
      r.key(70, C | S): Unit
      r.chars("a")
      eq("one char", r.input.search.matches.length, 3)
      r.chars("2")
      eq("narrowed", r.input.search.matches.length, 1)
      r.key(259): Unit // Backspace
      eq("edited", r.input.search.query, "a")
      eq("first", r.input.search.focus, 0)
      r.key(257): Unit // Enter
      eq("second", r.input.search.focus, 1)
      r.key(257): Unit
      eq("third", r.input.search.focus, 2)
      r.key(257): Unit
      eq("wrapped", r.input.search.focus, 0)
      r.key(257, S): Unit // Shift+Enter
      eq("previous wraps", r.input.search.focus, 2)
      r.key(85, C): Unit // Ctrl+U clears the query
      eq("cleared", r.input.search.query, "")
    }
    test("search: backward search opens with Ctrl+Shift+B and starts from the bottom of the view") {
      val r = new Rig(10, 3)
      r.feed("l1\r\nl2\r\nl1x")
      r.key(66, C | S): Unit
      r.chars("l1")
      eq("last match first", r.input.search.focused, Some(Match(0, 2, 1, 2)))
      r.key(257): Unit
      eq("then up", r.input.search.focused, Some(Match(0, 0, 1, 0)))
    }
    test("search: new output while searching updates the matches") {
      val r = new Rig(20, 4)
      r.feed("foo")
      r.key(70, C | S): Unit
      r.chars("foo")
      eq("one", r.input.search.matches.length, 1)
      r.feed("\r\nfoo again")
      eq("two", r.input.search.matches.length, 2)
    }
    test("search: matches kept across output (only new rows are searched) equal a full search after every chunk") {
      // 折り返した長い行・履歴の上限を超えるスクロール(先頭が切れた論理行)・行頭の全角(直前の行の印を変える)・
      // 履歴の消去(CSI 3 J)・代替画面・リサイズを混ぜて流し、出力ごとの一致が毎回の全探索と同じであることを確かめる。
      // 行頭に掛かる ^ と、行をまたぐ最長一致は、先頭が切れた論理行で結果が変わるので別に試す
      for q <- Vector("ab", "^[ab]", "b[a-z ]*z") do
        val r = new Rig(12, 4, sb = 30)
        r.key(70, C | S): Unit
        r.chars(q)
        val rnd = new scala.util.Random(7)
        val parts = Vector("ab", "xab", "a", "b", "\r\n", "\r\n", "\r\n", "abababababababab", "bxxxxxxxxxxxxxxxxxxxxxxxz", "日本ab", "あ",
          "zz ab zz ", "\u001b[3J", "\u001b[?1049h", "\u001b[?1049l", "\u001b[2J", "\u001b[5;1H", "\u001b[1;12H日")
        var i = 0
        var bad = ""
        var maxHist = 0
        while i < 600 && bad.isEmpty do
          val sb = new StringBuilder
          var k = rnd.nextInt(6) + 1
          while k > 0 do
            sb ++= parts(rnd.nextInt(parts.length))
            k -= 1
          r.feed(sb.toString)
          if i == 300 then
            r.grid.resize(9, 5)
            r.input.reset()
          maxHist = math.max(maxHist, r.grid.historySize)
          val full = Search.findAll(r.grid, r.input.search.regex.get)
          if r.input.search.matches != full then bad = s"chunk $i: ${r.input.search.matches} vs $full"
          i += 1
        eq(s"$q: all chunks agree", bad, "")
        eq(s"$q: history reached its limit", maxHist, 30)
    }
    test("search: the highlight index equals the matches after every chunk, and the version moves only when they change") {
      // M18: kindAt は行ごとの区間の配列を二分探索で引き、出力で一致(とフォーカス)が変わらなければ version を上げない。
      // 毎回、全セルの種類を一致の一覧から素直に求めた値と比べ、version が「一致かフォーカスが変わった時だけ」動くことを確かめる
      for q <- Vector("ab", "b[a-z ]*z", "a") do
        val r = new Rig(12, 4, sb = 30)
        r.key(70, C | S): Unit
        r.chars(q)
        val s = r.input.search
        val rnd = new scala.util.Random(11)
        val parts = Vector("ab", "xab", "a", "b", "\r\n", "\r\n", "abababababababab", "bxxxxxxxxxxxxxxxxxxxxxxxz", "日本ab", "あ",
          "zz ab zz ", "\u001b[3J", "\u001b[2J", "\u001b[5;1H", "\u001b[1;12H日", "\u001b[H", "\u001b[2;3H", "\u001b[m")
        def naive(x: Int, y: Int): Int =
          var k = 0
          var i = 0
          while i < s.matches.length do
            if s.matches(i).contains(x, y) then k = math.max(k, if i == s.focus then 2 else 1)
            i += 1
          k
        var i = 0
        var bad = ""
        var unchanged = 0
        while i < 400 && bad.isEmpty do
          val before = (s.matches, s.focus, s.version)
          if rnd.nextInt(5) == 0 then
            // 次の一致へ(こちらは今まで通り毎回 version を上げる)
            s.step(sameDirection = rnd.nextBoolean()): Unit
            if s.matches.nonEmpty && s.version == before._3 then bad = s"step $i: step did not move the version"
          else
            val sb = new StringBuilder
            var k = rnd.nextInt(4) + 1
            while k > 0 do
              sb ++= parts(rnd.nextInt(parts.length))
              k -= 1
            r.feed(sb.toString)
            val same = s.matches == before._1 && s.focus == before._2
            if same then unchanged += 1
            if same && s.version != before._3 then bad = s"step $i: the version moved but the matches and focus did not change"
            if !same && s.version == before._3 then bad = s"step $i: the matches or focus changed but the version did not"
          var y = -r.grid.historySize
          while y < r.grid.rows && bad.isEmpty do
            var x = 0
            while x <= r.grid.cols + 1 && bad.isEmpty do
              if s.kindAt(x, y) != naive(x, y) then bad = s"step $i: kindAt($x, $y) = ${s.kindAt(x, y)} but the matches say ${naive(x, y)}"
              x += 1
            y += 1
          i += 1
        eq(s"$q: all steps agree", bad, "")
        yes(s"$q: some output left the matches alone", unchanged > 0)
      // 出力で一致が変わらない時(カーソル移動だけ)は version が動かない
      val r = new Rig(20, 4)
      r.key(70, C | S): Unit
      r.chars("foo")
      r.feed("\r\nfoo bar foo")
      val v = r.input.search.version
      r.feed("\u001b[H\u001b[3;5H")
      eq("cursor moves only", r.input.search.version, v)
      r.feed("\r\nfoo")
      yes("a new match moves it", r.input.search.version > v)
    }

  private def incrementalTests(): Unit =
    test("search update: after random output, RIS, scroll regions, cursor moves, alt screen and resizes, refresh equals a full search") {
      val queries = Vector("a", "ab", "b c", "^a", "x$", "a.*b", "c ?c")
      var seed = 1
      while seed <= 40 do
        val rnd = new scala.util.Random(seed)
        val g = new Grid(12, 4, 25)
        val p = new VtParser(g)
        val q = queries(seed % queries.length)
        val st = new SearchState
        st.begin(true, 0, 0)
        st.setQuery(g, q)
        val re = Regex.compileSmart(q).toOption.get
        var step = 0
        while step < 150 do
          val r = rnd.nextInt(100)
          if r < 70 then
            val n = 1 + rnd.nextInt(40)
            val sb = new java.lang.StringBuilder
            for _ <- 0 until n do sb.append("aabbcx  \r\n漢"(rnd.nextInt(11)))
            p.advance(sb.toString.getBytes(UTF_8))
          else if r < 74 then p.advance(s"$E[3J".getBytes(UTF_8))
          else if r < 78 then p.advance(s"$E[2J$E[H".getBytes(UTF_8))
          else if r < 82 then p.advance(s"$E[${1 + rnd.nextInt(4)};${1 + rnd.nextInt(12)}H".getBytes(UTF_8))
          else if r < 85 then p.advance((if rnd.nextBoolean() then s"$E[?1049h" else s"$E[?1049l").getBytes(UTF_8))
          else if r < 88 then p.advance((if rnd.nextBoolean() then s"$E[2;3r" else s"$E[r").getBytes(UTF_8))
          else if r < 90 then p.advance(s"${E}c".getBytes(UTF_8))
          else if r < 93 then g.resize(8 + rnd.nextInt(8), 3 + rnd.nextInt(3))
          else p.advance(("\n" * (1 + rnd.nextInt(30))).getBytes(UTF_8))
          st.refresh(g)
          eq(s"seed $seed step $step /$q/: same as findAll", st.matches, Search.findAll(g, re))
          step += 1
        seed += 1
    }

  // ---- ビューポート

  private def viewportTests(): Unit =
    test("viewport: starts at the bottom and shows the screen") {
      val g = gridWith(10, 3, lines(10))
      eq("offset", g.displayOffset, 0)
      eq("history", g.historySize, 7)
      eq("rows", (viewText(g, 0), viewText(g, 1), viewText(g, 2)), ("l7", "l8", "l9"))
    }
    test("viewport: scrolling up shows older lines") {
      val g = gridWith(10, 3, lines(10))
      g.scrollDisplay(2)
      eq("offset", g.displayOffset, 2)
      eq("rows", (viewText(g, 0), viewText(g, 1), viewText(g, 2)), ("l5", "l6", "l7"))
      g.scrollDisplay(-1)
      eq("down one", (g.displayOffset, viewText(g, 0)), (1, "l6"))
    }
    test("viewport: the offset is clamped to the history size and to zero") {
      val g = gridWith(10, 3, lines(10))
      g.scrollDisplay(100)
      eq("top", g.displayOffset, 7)
      eq("oldest line at the top", viewText(g, 0), "l0")
      g.scrollDisplay(-100)
      eq("bottom", g.displayOffset, 0)
      g.scrollDisplayToTop()
      eq("to top", g.displayOffset, 7)
      g.scrollDisplayToBottom()
      eq("to bottom", g.displayOffset, 0)
    }
    test("viewport: scrolled up, new output does not move the view (the offset grows with the history)") {
      val g = gridWith(10, 3, lines(10))
      g.scrollDisplay(2)
      feed(g, "\r\nl10")
      eq("offset follows the history", g.displayOffset, 3)
      eq("same text on screen", (viewText(g, 0), viewText(g, 1), viewText(g, 2)), ("l5", "l6", "l7"))
      feed(g, "\r\nl11\r\nl12")
      eq("still the same", viewText(g, 0), "l5")
    }
    test("viewport: at the bottom the view follows new output") {
      val g = gridWith(10, 3, lines(10))
      feed(g, "\r\nl10")
      eq("offset", g.displayOffset, 0)
      eq("last row", viewText(g, 2), "l10")
    }
    test("viewport: once the history is full the offset stays within it") {
      val g = gridWith(10, 3, lines(10), sb = 5)
      g.scrollDisplay(100)
      eq("top", g.displayOffset, 5)
      feed(g, "\r\nl10\r\nl11\r\nl12")
      yes("capped", g.displayOffset <= g.historySize)
      eq("at the oldest kept line", g.displayOffset, 5)
    }
    test("viewport: the alternate screen has no scrollback, so the offset is 0 there") {
      val g = gridWith(10, 3, lines(10))
      g.scrollDisplay(3)
      feed(g, s"$E[?1049h")
      eq("alt", g.displayOffset, 0)
      g.scrollDisplay(5)
      eq("cannot scroll", g.displayOffset, 0)
    }
    test("viewport: clearing the scrollback (ED 3) and resizing go back to the bottom") {
      val g = gridWith(10, 3, lines(10))
      g.scrollDisplay(4)
      feed(g, s"$E[3J")
      eq("ED 3", (g.historySize, g.displayOffset), (0, 0))
      val h = gridWith(10, 3, lines(10))
      h.scrollDisplay(4)
      h.resize(8, 3)
      eq("resize", h.displayOffset, 0)
    }
    test("viewport: scrollToRow brings a hidden row into view and leaves a visible row alone") {
      val g = gridWith(10, 3, lines(10))
      g.scrollToRow(-5)
      yes(s"row visible at ${-5 + g.displayOffset}", -5 + g.displayOffset >= 0 && -5 + g.displayOffset < 3)
      val off = g.displayOffset
      g.scrollToRow(-5)
      eq("unchanged", g.displayOffset, off)
      g.scrollToRow(1)
      eq("bottom row", g.displayOffset, 0)
    }
    test("viewport: the cursor moves with the content (not drawn when scrolled out of view)") {
      val g = gridWith(10, 3, lines(10))
      g.scrollDisplay(2)
      eq("view cell below the cursor row", viewText(g, 2), "l7")
      eq("cursor row in view", g.cursorY + g.displayOffset, 4)
    }
    test("viewport: the mouse wheel scrolls the history by the multiplier (3 lines a notch) on the main screen") {
      val r = new Rig(10, 3)
      r.feed(lines(10))
      r.input.scroll(1.0)
      eq("up", r.grid.displayOffset, 3)
      r.input.scroll(2.0)
      eq("up more", r.grid.displayOffset, 7) // 履歴は 7 行でそこまで
      r.input.scroll(-1.0)
      eq("down", r.grid.displayOffset, 4)
      eq("nothing sent", r.out, "")
    }
    test("viewport: the wheel does not scroll the view while the app has mouse reporting or on the alternate screen") {
      val r = new Rig(10, 3)
      r.feed(lines(10) + s"$E[?1000h$E[?1006h")
      r.input.scroll(1.0)
      eq("reporting", r.grid.displayOffset, 0)
      yes("reported", r.out.nonEmpty)
      val a = new Rig(10, 3)
      a.feed(lines(10) + s"$E[?1049h")
      a.input.scroll(1.0)
      eq("alt screen", a.grid.displayOffset, 0)
      eq("nothing sent on the alternate screen", a.out, "")
    }
    test("viewport: Shift+PageUp / Shift+PageDown scroll a page, Ctrl+Shift+Home / End jump, Ctrl+Shift+Up / Down move a line") {
      val r = new Rig(10, 3)
      r.feed(lines(20))
      r.key(266, S): Unit
      eq("page up", r.grid.displayOffset, 3)
      r.key(266, S): Unit
      eq("page up again", r.grid.displayOffset, 6)
      r.key(267, S): Unit
      eq("page down", r.grid.displayOffset, 3)
      r.key(268, C | S): Unit
      eq("top", r.grid.displayOffset, r.grid.historySize)
      r.key(269, C | S): Unit
      eq("bottom", r.grid.displayOffset, 0)
      r.key(265, C | S): Unit
      eq("line up", r.grid.displayOffset, 1)
      r.key(264, C | S): Unit
      eq("line down", r.grid.displayOffset, 0)
      eq("nothing sent", r.out, "")
    }
    test("viewport: on the alternate screen Shift+PageUp is sent to the app instead") {
      val r = new Rig(10, 3)
      r.feed(s"$E[?1049h")
      r.key(266, S): Unit
      eq("sent", r.out, s"$E[5;2~")
    }
    test("viewport: typing (or pasting) goes back to the bottom first") {
      val r = new Rig(10, 3)
      r.feed(lines(10))
      r.input.scroll(1.0)
      eq("scrolled", r.grid.displayOffset, 3)
      r.input.charEvent('x')
      eq("typed", (r.grid.displayOffset, r.out), (0, "x"))
      r.input.scroll(1.0)
      r.input.paste("p")
      eq("pasted", r.grid.displayOffset, 0)
      r.input.scroll(1.0)
      r.key(265): Unit // Up
      eq("special key", r.grid.displayOffset, 0)
    }
    test("viewport: a bound key such as Ctrl+Shift+C does not scroll back to the bottom") {
      val r = new Rig(10, 3)
      r.feed(lines(10))
      r.input.scroll(1.0)
      r.key(67, C | S): Unit
      eq("still scrolled", r.grid.displayOffset, 3)
    }
    test("viewport: a selection made while scrolled up selects the history text under the pointer") {
      val r = new Rig(10, 3)
      r.feed(lines(10))
      r.input.scroll(1.0) // 表示の 0 行目 = l4
      r.input.cursorPos(5, 5)
      r.input.mouseButton(0, 1, 0)
      r.input.cursorPos(15, 5)
      r.input.mouseButton(0, 0, 0)
      eq("text", r.input.selection.text(r.grid), Some("l4"))
    }
    test("viewport: a selection stays on its text when the view scrolls") {
      val r = new Rig(10, 3)
      r.feed(lines(10))
      r.input.selection.start(SelectionKind.Lines, 0, 0L + r.grid.scrollEpoch) // l7
      r.input.scroll(1.0)
      eq("same text", r.input.selection.text(r.grid), Some("l7"))
      eq("its row in the view", r.input.selection.rowSpan(r.grid).map(x => x._1 + r.grid.displayOffset), Some(3))
    }

  // ---- vi モード

  private val viText = "foo bar-baz qux\r\n  indented\r\n\r\nend"

  /** vi モードに入った Rig(カーソルは (0, 0) へ)。 */
  private def viRig(text: String = viText, cols: Int = 20, rows: Int = 5, sb: Int = 100): Rig =
    val r = new Rig(cols, rows, sb)
    r.feed(text)
    r.key(32, C | S): Unit // Ctrl+Shift+Space
    r.input.vi.moveTo(0, 0)
    r

  private def at(r: Rig): (Int, Int) = (r.input.vi.x, r.input.vi.y)

  private def viCase(name: String, start: (Int, Int), keys: String, expect: (Int, Int)): Unit =
    test(s"vi: $name") {
      val r = viRig()
      r.input.vi.moveTo(start._1, start._2)
      r.chars(keys)
      eq(s"'$keys' from $start", at(r), expect)
    }

  private def viTests(): Unit =
    test("vi: Ctrl+Shift+Space enters vi mode at the terminal cursor and again leaves it") {
      val r = new Rig(20, 5)
      r.feed(viText)
      r.key(32, C | S): Unit
      eq("active", r.input.vi.active, true)
      eq("at the cursor", at(r), (3, 3))
      eq("status", r.input.overlay.bottomLine.exists(_.startsWith("-- VI --")), true)
      eq("cursor overlay", r.input.overlay.viCursor, Some((3, 3)))
      r.key(32, C | S): Unit
      eq("inactive", r.input.vi.active, false)
      eq("no status", r.input.overlay.bottomLine, None)
    }
    test("vi: i and Esc leave vi mode and return to the bottom of the screen") {
      val r = viRig(lines(20), rows = 4)
      r.input.scroll(2.0)
      r.chars("i")
      eq("i", r.input.vi.active, false)
      eq("bottom", r.grid.displayOffset, 0)
      r.key(32, C | S): Unit
      r.key(256): Unit
      eq("esc", r.input.vi.active, false)
    }
    test("vi: keys in vi mode are commands and are not sent to the app") {
      val r = viRig()
      r.chars("jjl")
      r.key(265): Unit // Up
      r.key(37 + 0): Unit // 無関係なキー(%)
      eq("nothing sent", r.out, "")
    }
    viCase("l and h move one column, stopping at the edges", (0, 0), "hlll", (3, 0))
    viCase("l stops at the last column", (18, 0), "lll", (19, 0))
    viCase("j and k move one row, stopping at the edges", (0, 1), "jjjjjjkk", (0, 2))
    viCase("a count repeats the motion (3l, 2j)", (0, 0), "3l2j", (3, 2))
    viCase("a big count is clamped", (0, 0), "99l", (19, 0))
    viCase("0 goes to the first column, $ to the last used one", (5, 0), "$", (14, 0))
    viCase("0 after a count digit is part of the count (10l)", (0, 0), "10l", (10, 0))
    viCase("0 alone goes to column 0", (9, 0), "0", (0, 0))
    viCase("^ goes to the first non-blank", (0, 1), "^", (2, 1))
    viCase("$ on an indented line", (0, 1), "$", (9, 1))
    viCase("$ on an empty line stays at column 0", (0, 2), "$", (0, 2))
    viCase("w moves to the start of the next word, punctuation counts as a word", (0, 0), "w", (4, 0))
    viCase("w over punctuation: bar - baz", (4, 0), "ww", (8, 0))
    viCase("w crosses to the next line", (12, 0), "w", (2, 1))
    viCase("W skips punctuation-joined words", (0, 0), "WW", (12, 0))
    viCase("3w", (0, 0), "3w", (8, 0))
    viCase("b moves back to the start of the word", (12, 0), "b", (8, 0))
    viCase("b over punctuation and back to the start", (12, 0), "bbbb", (0, 0))
    viCase("b at the start of the buffer stays", (0, 0), "b", (0, 0))
    viCase("B moves back by WORDs", (12, 0), "B", (4, 0))
    viCase("e moves to the end of the word", (0, 0), "e", (2, 0))
    viCase("e through punctuation", (0, 0), "eeee", (10, 0))
    viCase("E moves to the end of the WORD", (0, 0), "EE", (10, 0))
    viCase("H M L jump to the top, middle and bottom of the view", (3, 3), "H", (3, 0))
    viCase("M", (3, 0), "M", (3, 2))
    viCase("L", (3, 0), "L", (3, 4))
    viCase("} jumps to the next blank line and { back", (0, 0), "}", (0, 2))
    viCase("{ jumps to the previous blank line", (0, 3), "{", (0, 2))
    viCase("gg goes to the top and G to the bottom", (5, 3), "gg", (0, 0))
    viCase("G", (5, 0), "G", (0, 4))
    viCase("g followed by another key does nothing", (5, 0), "gx", (5, 0))
    test("vi: gg and G scroll the view to the top of the history and back") {
      val r = viRig(lines(30), rows = 4)
      eq("start", at(r), (0, 0))
      r.input.vi.moveTo(3, 3)
      r.chars("gg")
      eq("top row", at(r), (0, -26))
      eq("view at the top", r.grid.displayOffset, 26)
      r.chars("G")
      eq("bottom row", at(r), (0, 3))
      eq("view at the bottom", r.grid.displayOffset, 0)
    }
    test("vi: moving past the top of the view scrolls it one line at a time") {
      val r = viRig(lines(30), rows = 4)
      r.input.vi.moveTo(0, 0)
      r.chars("kkk")
      eq("cursor", at(r), (0, -3))
      eq("view", r.grid.displayOffset, 3)
      r.chars("jjj")
      eq("back down", at(r), (0, 0))
    }
    test("vi: Ctrl+u / Ctrl+d move half a page and Ctrl+b / Ctrl+f a page, cursor and view together") {
      val r = viRig(lines(30), rows = 4)
      r.input.vi.moveTo(0, 3)
      r.key(85, C): Unit // Ctrl+u
      eq("half up", (at(r)._2, r.grid.displayOffset), (1, 2))
      r.key(68, C): Unit // Ctrl+d
      eq("half down", (at(r)._2, r.grid.displayOffset), (3, 0))
      r.key(66, C): Unit // Ctrl+b
      eq("page up", (at(r)._2, r.grid.displayOffset), (0, 3))
      r.key(70, C): Unit // Ctrl+f
      eq("page down", (at(r)._2, r.grid.displayOffset), (3, 0))
    }
    test("vi: v starts a selection that grows with the cursor, y copies it and ends the selection") {
      val r = viRig()
      r.chars("vll")
      eq("selection", r.input.selection.text(r.grid), Some("foo"))
      eq("status", r.input.vi.status.startsWith("-- VISUAL --"), true)
      r.chars("y")
      eq("clipboard", r.clip.content, "foo")
      eq("selection gone", r.input.selection.active, false)
      eq("still in vi", r.input.vi.active, true)
    }
    test("vi: the selection can be extended backwards past its start") {
      val r = viRig()
      r.input.vi.moveTo(6, 0)
      r.chars("vhhh")
      eq("backwards", r.input.selection.text(r.grid), Some(" bar"))
    }
    test("vi: V selects whole lines") {
      val r = viRig()
      r.chars("Vj")
      eq("two lines", r.input.selection.text(r.grid), Some("foo bar-baz qux\n  indented"))
      r.chars("y")
      eq("copied", r.clip.content, "foo bar-baz qux\n  indented")
    }
    test("vi: Ctrl+v selects a block") {
      val r = viRig()
      r.input.vi.moveTo(4, 0)
      r.key(86, C): Unit
      r.chars("lj")
      eq("block", r.input.selection.text(r.grid), Some("ba\nde"))
      eq("status", r.input.vi.status.startsWith("-- VISUAL BLOCK --"), true)
    }
    test("vi: pressing v again cancels the selection; Esc cancels it first and only then leaves vi mode") {
      val r = viRig()
      r.chars("vl")
      r.chars("v")
      eq("toggled off", r.input.selection.active, false)
      r.chars("vl")
      r.key(256): Unit
      eq("esc cancels the selection", (r.input.selection.active, r.input.vi.active), (false, true))
      r.key(256): Unit
      eq("second esc leaves", r.input.vi.active, false)
    }
    test("vi: y without a selection does nothing") {
      val r = viRig()
      r.clip.content = "keep"
      r.chars("y")
      eq("clipboard", r.clip.content, "keep")
    }
    test("vi: / searches from the vi cursor, Enter moves to the next match, Esc returns to vi, n and N repeat it") {
      val r = viRig("baz one baz\r\nxx")
      r.chars("/")
      eq("search open", (r.input.search.active, r.input.search.forward), (true, true))
      r.chars("baz")
      eq("first match", at(r), (0, 0))
      r.key(257): Unit
      eq("next match", at(r), (8, 0))
      r.key(256): Unit
      eq("closed", (r.input.search.active, r.input.vi.active), (false, true))
      r.chars("n")
      eq("n wraps to the first", at(r), (0, 0))
      r.chars("N")
      eq("N goes back to the last", at(r), (8, 0))
    }
    test("vi: ? searches backwards from the vi cursor and n keeps that direction") {
      val r = viRig("baz one baz one baz")
      r.input.vi.moveTo(12, 0)
      r.chars("?")
      r.chars("baz")
      eq("previous match", at(r), (8, 0))
      r.key(256): Unit
      r.chars("n")
      eq("n goes up", at(r), (0, 0))
      r.chars("N")
      eq("N goes down", at(r), (8, 0))
    }
    test("vi: a search match in the scrollback moves the cursor there and scrolls the view") {
      val r = viRig(lines(30), rows = 4)
      r.chars("/l3")
      r.key(256): Unit
      r.chars("gg")
      r.chars("n")
      yes(s"cursor ${at(r)} in the history", at(r)._2 < 0)
      val vr = at(r)._2 + r.grid.displayOffset
      yes(s"cursor visible at view row $vr", vr >= 0 && vr < 4)
    }
    test("vi: the cursor stays on its text when output scrolls the screen") {
      val r = new Rig(20, 3)
      r.feed("a\r\nb")
      r.key(32, C | S): Unit
      eq("at b", at(r), (1, 1))
      r.feed("\r\nc\r\nd")
      eq("moved up with the text", at(r), (1, 0))
    }
    test("vi: a binding with mode = Vi takes precedence over the built-in keys") {
      val r = viRig()
      r.input.bindings = KeyBindings.withConfig(Vector(KeyBinding("x", "Control", "Vi", None, Some("typed"))))._1
      r.key(88, C): Unit // Ctrl+X
      eq("sent", r.out, "typed")
      val n = new Rig(20, 5)
      n.input.bindings = r.input.bindings
      n.key(88, C): Unit
      eq("not in normal mode (Ctrl+X goes through as a control character)", n.out, "\u0018")
    }
    test("vi: the vi cursor is drawn by the overlay and the real cursor is hidden") {
      val r = viRig()
      r.input.vi.moveTo(5, 1)
      eq("overlay", r.input.overlay.viCursor, Some((5, 1)))
      r.key(32, C | S): Unit
      eq("none after leaving", r.input.overlay.viCursor, None)
    }
    test("vi: mouse selection and Copy still work in vi mode") {
      val r = viRig()
      r.input.cursorPos(5, 5)
      r.input.mouseButton(0, 1, 0)
      r.input.cursorPos(25, 5)
      r.input.mouseButton(0, 0, 0)
      r.key(67, C | S): Unit
      eq("copied", r.clip.content, "foo")
    }

  // ---- ヒント

  private def scanAll(g: Grid): Vector[Hint] = Hints.scan(g, -g.historySize, g.rows - 1)

  /** M19 より前の Hints.scan(論理行を配列に写し、タプルと文字列で作る版)。新しい実装と同じ結果になることの基準。 */
  private def referenceScan(g: Grid, yTop: Int, yBottom: Int): Vector[Hint] =
    val urlRe = Regex.compile(Hints.UrlPattern).toOption.get
    val pathRe = Regex.compile(Hints.PathPattern).toOption.get
    final case class L(text: Array[Int], xs: Array[Int], ys: Array[Int], widths: Array[Int])
    val lines = Vector.newBuilder[L]
    val sc = new Search.LineScratch
    Search.forEachLine(g, yTop, yBottom, sc, new Search.LineVisitor:
      def line(l: Search.LineScratch): Boolean =
        lines += L(l.text.take(l.n), l.xs.take(l.n), l.ys.take(l.n), l.ws.take(l.n))
        true
    )
    val found = scala.collection.mutable.ArrayBuffer.empty[(String, String, Match)]
    for l <- lines.result() if l.text.nonEmpty && l.ys.last >= yTop && l.ys.head <= yBottom do
      def add(kind: String, re: Regex, trim: String => String): Unit =
        for (s, e) <- re.findAll(l.text) do
          val raw0 = new String(l.text, s, e - s)
          val lead = if kind == "path" && raw0.nonEmpty && raw0(0) != '/' && raw0(0) != '~' && raw0(0) != '.' then 1 else 0
          val t = trim(raw0.drop(lead))
          if t.nonEmpty then
            val s2 = s + lead
            val newEnd = s2 + t.codePointCount(0, t.length)
            val last = newEnd - 1
            val m = Match(l.xs(s2), l.ys(s2), l.xs(last) + l.widths(last) - 1, l.ys(last))
            if m.y1 >= yTop && m.y0 <= yBottom then found += ((kind, t, m))
      add("url", urlRe, Hints.trimUrl)
      val urls = found.filter(_._1 == "url").map(_._3)
      val before = found.length
      add("path", pathRe, s => s.reverse.dropWhile(c => ".,;:".indexOf(c) >= 0).reverse)
      var k = found.length - 1
      while k >= before do
        val m = found(k)._3
        if urls.exists(u => u.contains(m.x0, m.y0) || u.contains(m.x1, m.y1)) then found.remove(k)
        k -= 1
    val sorted = found.toVector.sortBy(h => (-h._3.y0, h._3.x0))
    sorted.take(Hints.Labels.length).zipWithIndex.map { case ((kind, t, m), i) => Hint(kind, t, m, Hints.Labels(i)) }

  private def hintTests(): Unit =
    test("hints: a URL is found and the trailing punctuation and unbalanced bracket are cut") {
      val g = gridWith(60, 3, "see (https://example.com/a).")
      val h = scanAll(g)
      eq("count", h.length, 1)
      eq("text", h.head.text, "https://example.com/a")
      eq("cells", h.head.m, Match(5, 0, 25, 0))
    }
    test("hints: a URL with balanced parentheses keeps them") {
      val g = gridWith(60, 3, "https://en.wikipedia.org/wiki/Foo_(bar), ok")
      eq("text", scanAll(g).map(_.text), Vector("https://en.wikipedia.org/wiki/Foo_(bar)"))
    }
    test("hints: other schemes (ftp, ssh, file, mailto)") {
      val g = gridWith(80, 3, "ftp://h/x ssh://u@h mailto:a@b.c file:///tmp/x")
      eq("texts", scanAll(g).map(_.text).toSet, Set("ftp://h/x", "ssh://u@h", "mailto:a@b.c", "file:///tmp/x"))
    }
    test("hints: absolute, home, ./ and ../ paths") {
      val g = gridWith(80, 4, "open /usr/local/bin/x now\r\nedit ~/src/app.scala\r\nrun ./rel/path or ../up/x")
      eq("paths", scanAll(g).map(_.text).toSet, Set("/usr/local/bin/x", "~/src/app.scala", "./rel/path", "../up/x"))
    }
    test("hints: a path inside a URL is not a second candidate; words with a slash are not paths") {
      val g = gridWith(60, 3, "https://a.org/x/y and either/or")
      eq("only the URL", scanAll(g).map(_.text), Vector("https://a.org/x/y"))
    }
    test("hints: a quoted or bracketed path is found without the quote") {
      val g = gridWith(60, 3, "cat \"/etc/hosts\" and (/var/log/syslog)")
      eq("paths", scanAll(g).map(_.text).toSet, Set("/etc/hosts", "/var/log/syslog"))
    }
    test("hints: labels start at 1 for the bottom-most candidate and go up, left to right within a row") {
      val g = gridWith(60, 4, "https://top.example/a\r\nhttps://mid.example/b https://mid.example/c\r\nhttps://bottom.example/d")
      val h = scanAll(g)
      eq("labels", h.map(x => (x.label, x.text)), Vector(
        ('1', "https://bottom.example/d"),
        ('2', "https://mid.example/b"),
        ('3', "https://mid.example/c"),
        ('4', "https://top.example/a"),
      ))
    }
    test("hints: a URL that wraps over two rows is one candidate spanning both") {
      val g = gridWith(20, 3, "https://example.com/very/long/path")
      val h = scanAll(g)
      eq("one", h.length, 1)
      eq("text", h.head.text, "https://example.com/very/long/path")
      eq("span", (h.head.m.y0, h.head.m.y1, h.head.m.x1), (0, 1, 13))
    }
    test("hints: only the visible rows are scanned (scrolled-out URLs are not offered until scrolled into view)") {
      val g = gridWith(40, 3, "https://hidden.example/x\r\na\r\nb\r\nc\r\nd")
      val s = new HintState
      s.begin(g)
      eq("not visible", s.hints.length, 0)
      g.scrollDisplayToTop()
      s.begin(g)
      eq("visible after scrolling", s.hints.map(_.text), Vector("https://hidden.example/x"))
    }
    test("hints: at most 35 candidates get labels") {
      val g = gridWith(30, 40, (1 to 40).map(i => s"http://h$i.org").mkString("\r\n"), sb = 0)
      eq("limit", scanAll(g).length, Hints.Labels.length)
      eq("label alphabet", Hints.Labels.take(10), "123456789a")
    }
    test("hints: no candidates gives an explanatory prompt") {
      val r = new Rig(40, 3)
      r.feed("nothing here")
      r.input.exec(Action.StartHint)
      eq("active", r.input.hints.active, true)
      yes("prompt", r.input.overlay.bottomLine.exists(_.contains("nothing found")))
    }
    test("hints: Ctrl+Shift+O enters hint mode; the overlay lists the candidates and labels their first cells") {
      val r = new Rig(60, 4)
      r.feed("go to https://a.org/x now")
      r.key(79, C | S): Unit
      eq("active", r.input.hints.active, true)
      yes("list", r.input.overlay.bottomLine.exists(l => l.contains("[1] https://a.org/x")))
      eq("label at the start", r.input.overlay.label(6, 0), '1'.toInt)
      eq("no label elsewhere", r.input.overlay.label(7, 0), 0)
      eq("match highlight (hint candidates are kind 3, distinct from search matches)", (r.input.overlay.matchKind(6, 0), r.input.overlay.matchKind(20, 0), r.input.overlay.matchKind(30, 0)), (Overlay.HintMatch, Overlay.HintMatch, 0))
      eq("nothing sent", r.out, "")
    }
    test("hints: pressing a label copies the candidate to the clipboard and leaves hint mode") {
      val r = new Rig(60, 4)
      r.feed("go to https://a.org/x now")
      r.input.exec(Action.StartHint)
      r.chars("1")
      eq("clipboard", r.clip.content, "https://a.org/x")
      eq("closed", r.input.hints.active, false)
      eq("primary too", r.input.primary, "https://a.org/x")
      eq("nothing typed into the app", r.out, "")
    }
    test("hints: an unknown label key is ignored and Esc closes the mode without reaching the app") {
      val r = new Rig(60, 4)
      r.feed("https://a.org/x")
      r.input.exec(Action.StartHint)
      r.chars("z")
      eq("still active", r.input.hints.active, true)
      r.key(256): Unit
      eq("closed", r.input.hints.active, false)
      eq("clipboard untouched", r.clip.content, "")
      eq("nothing sent", r.out, "")
    }
    test("hints: Ctrl + label opens the candidate instead of copying it") {
      val r = new Rig(60, 4)
      val opened = ArrayBuffer.empty[String]
      r.input.opener = u => opened += u
      r.feed("a https://a.org/x b /tmp/f")
      r.input.exec(Action.StartHint)
      r.key(49, C): Unit // Ctrl+1(同じ行は左から: URL)
      eq("opened", opened.toVector, Vector("https://a.org/x"))
      eq("clipboard untouched", r.clip.content, "")
      eq("closed", r.input.hints.active, false)
    }
    test("hints: a click on a candidate copies it, Ctrl+click opens it, a click elsewhere does nothing") {
      val r = new Rig(60, 4)
      val opened = ArrayBuffer.empty[String]
      r.input.opener = u => opened += u
      r.feed("go to https://a.org/x now")
      r.input.exec(Action.StartHint)
      r.input.cursorPos(25, 5) // 列 2: 候補の外
      r.input.mouseButton(0, 1, 0)
      eq("still active", r.input.hints.active, true)
      eq("no clipboard", r.clip.content, "")
      r.input.cursorPos(105, 5) // 列 10: 候補の中
      r.input.mouseButton(0, 1, C)
      eq("opened", opened.toVector, Vector("https://a.org/x"))
      r.input.exec(Action.StartHint)
      r.input.mouseButton(0, 1, 0)
      eq("copied", r.clip.content, "https://a.org/x")
      eq("selection untouched", r.input.selection.active, false)
    }
    test("hints: new output refreshes the candidates") {
      val r = new Rig(40, 4)
      r.feed("https://a.org/1")
      r.input.exec(Action.StartHint)
      eq("one", r.input.hints.hints.length, 1)
      r.feed("\r\nhttps://b.org/2")
      eq("two", r.input.hints.hints.map(_.text), Vector("https://b.org/2", "https://a.org/1"))
    }
    test("hints: labelAt / matchAt equal the candidates after every chunk, and the version moves only when they change") {
      // M18: labelAt / matchAt は候補の配列を while で回し、出力で候補が変わらなければ version を上げない。
      // 毎回、見えている全セルの値を候補の一覧から素直に求めた値と比べ、出力の後の version が「候補が変わった時だけ」動くことを確かめる
      val r = new Rig(30, 5, sb = 20)
      r.input.exec(Action.StartHint)
      val h = r.input.hints
      val rnd = new scala.util.Random(5)
      val parts = Vector("https://a.org/x ", "/tmp/f ", "word ", "\r\n", "\r\n", "https://example.com/a/very/long/path/that/wraps ",
        "~/x ", "\u001b[H", "\u001b[3;4H", "\u001b[2J", "\u001b[m", "日本 ", "(./a/b) ")
      var i = 0
      var bad = ""
      var unchanged = 0
      while i < 300 && bad.isEmpty do
        val before = (h.hints, h.version)
        val sb = new StringBuilder
        var k = rnd.nextInt(3) + 1
        while k > 0 do
          sb ++= parts(rnd.nextInt(parts.length))
          k -= 1
        r.feed(sb.toString)
        val same = h.hints == before._1
        if same then unchanged += 1
        if same && h.version != before._2 then bad = s"chunk $i: the version moved but the candidates did not change"
        if !same && h.version == before._2 then bad = s"chunk $i: the candidates changed but the version did not"
        var y = 0
        while y < r.grid.rows && bad.isEmpty do
          var x = 0
          while x < r.grid.cols && bad.isEmpty do
            val label = h.hints.find(c => c.m.x0 == x && c.m.y0 == y).map(_.label.toInt).getOrElse(0)
            val hit = if h.hints.exists(_.m.contains(x, y)) then 1 else 0
            if h.labelAt(x, y) != label || h.matchAt(x, y) != hit then
              bad = s"chunk $i: cell ($x, $y) gives (${h.labelAt(x, y)}, ${h.matchAt(x, y)}) but the candidates say ($label, $hit)"
            x += 1
          y += 1
        i += 1
      eq("all chunks agree", bad, "")
      yes("some output left the candidates alone", unchanged > 0)
      yes("still active", h.active)
      // 閉じて開き直すと、候補が同じでも version は上がる(今まで通り)
      val v = h.version
      h.close()
      h.begin(r.grid)
      yes("reopening moves it", h.version > v + 1)
    }
    test("hints: the binding name Hint in the config starts hint mode, and the vi / search actions parse too") {
      val k = Config.parse(
        "[[keyboard.bindings]]\nkey = \"U\"\nmods = \"Control\"\naction = \"Hint\"\n[[keyboard.bindings]]\nkey = \"V\"\nmods = \"Alt\"\naction = \"ToggleViMode\"\n[[keyboard.bindings]]\nkey = \"S\"\nmods = \"Alt\"\naction = \"SearchBackward\"\n"
      ).toOption.get.config.keyboardBindings
      val kb = KeyBindings.withConfig(k)._1
      eq("hint", kb.lookup("u", C, 0), Some(Action.StartHint))
      eq("vi", kb.lookup("v", Mods.Alt, 0), Some(Action.ToggleViMode))
      eq("search", kb.lookup("s", Mods.Alt, 0), Some(Action.SearchBackward))
      val d = KeyBindings.default
      eq("defaults", (d.lookup("f", C | S, 0), d.lookup("b", C | S, 0), d.lookup("space", C | S, 0), d.lookup("o", C | S, 0)),
        (Some(Action.SearchForward), Some(Action.SearchBackward), Some(Action.ToggleViMode), Some(Action.StartHint)))
    }
    test("hints: runDetached starts a program without waiting for it (and it really runs)") {
      val dir = java.nio.file.Files.createTempDirectory("fluorite-m7")
      val f = dir.resolve("ran.txt")
      try
        val envp = sys.env.map { case (k, v) => s"$k=$v" }.toArray
        eq("started", fluorite.c.PtyC.runDetached(Array("sh", "-c", s"sleep 0.2; echo done > ${f.toString}"), envp), true)
        // 呼び出しは sleep を待たずに戻っているので、この時点ではまだ無い
        val deadline = System.nanoTime() / 1000000L + 5000
        while !java.nio.file.Files.exists(f) && System.nanoTime() / 1000000L < deadline do Thread.sleep(20)
        yes("file written by the detached program", java.nio.file.Files.exists(f))
        eq("an empty command is refused", fluorite.c.PtyC.runDetached(Array.empty[String], envp), false)
      finally
        java.nio.file.Files.deleteIfExists(f): Unit
        java.nio.file.Files.deleteIfExists(dir): Unit
    }

  // ---- 描画(オフスクリーン GL)

  private var fontPath = ""

  private def glTests(): Unit =
    final class Shot(cols: Int, rows: Int, text: String):
      val font: Font = Font.open(fontPath, 16).toOption.get
      val rig = new Rig(cols, rows, 50, Geometry(font.cellWidth, font.cellHeight, 0, 0))
      rig.feed(s"$E[?25l" + text)
      val width: Int = cols * font.cellWidth + 4
      val height: Int = rows * font.cellHeight + 4
      val r = new Renderer(font, width, height)
      r.setSelection(rig.input.selection)
      r.setOverlay(rig.input.overlay)
      private var pix = new Array[Byte](0)
      def cw: Int = font.cellWidth
      def ch: Int = font.cellHeight
      def draw(): Shot =
        r.render(rig.grid): Unit
        pix = r.readPixels()
        this
      def px(x: Int, y: Int): Int =
        val o = (y * width + x) * 4
        ((pix(o) & 0xff) << 16) | ((pix(o + 1) & 0xff) << 8) | (pix(o + 2) & 0xff)
      /** セル (col, row) の左上のピクセル(グリフに触れにくい)。 */
      def corner(col: Int, row: Int): Int = px(col * cw, row * ch)
      def close(): Unit =
        r.close()
        font.close()

    def withShot(cols: Int, rows: Int, text: String)(body: Shot => Unit): Unit =
      val s = new Shot(cols, rows, text)
      try body(s)
      finally s.close()

    test("render: the view offset shows the history (a coloured cell in the scrollback appears when scrolled up)") {
      withShot(5, 2, s"$E[44mX$E[0m\r\nb\r\nc") { s =>
        s.draw()
        eq("bottom shows b / c", s.corner(0, 0), 0x181818)
        s.rig.grid.scrollDisplay(1)
        s.draw()
        eq("history row in view", s.corner(0, 0), Grid.defaultPalette(4))
        s.rig.grid.scrollDisplay(-1)
        s.draw()
        eq("back", s.corner(0, 0), 0x181818)
      }
    }
    test("render: a selection is drawn on the row where its text is in the scrolled view") {
      withShot(5, 3, "a\r\nb\r\nc\r\nd\r\ne") { s =>
        s.rig.input.selection.start(SelectionKind.Lines, 0, -1L + s.rig.grid.scrollEpoch) // 履歴の最新行
        s.draw()
        eq("not visible at the bottom", s.corner(4, 0), 0x181818)
        s.rig.grid.scrollDisplay(1)
        s.draw()
        eq("visible on row 0 when scrolled", s.corner(4, 0), 0xd8d8d8)
        eq("not on row 1", s.corner(4, 1), 0x181818)
      }
    }
    test("render: search matches are highlighted, the focused match differently, and the prompt fills the bottom row") {
      withShot(20, 3, "foo bar foo") { s =>
        s.rig.input.exec(Action.SearchForward)
        s.rig.chars("o b")
        s.draw()
        eq("focused match (the space cell): alacritty colors.search.focused_match bg", s.corner(3, 0), 0xf4bf75)
        eq("outside", s.corner(7, 0), 0x181818)
        eq("prompt row", s.px(s.cw * 18, 2 * s.ch), 0xd8d8d8)
        s.rig.input.search.setQuery(s.rig.grid, "o")
        s.rig.input.search.step(sameDirection = true): Unit
        s.draw()
        eq("other matches use colors.search.matches bg", s.corner(1, 0), 0xac4242)
        s.rig.key(256): Unit
        s.draw()
        eq("highlight gone", s.corner(1, 0), 0x181818)
        eq("prompt gone", s.px(s.cw * 18, 2 * s.ch), 0x181818)
      }
    }
    test("render: the vi cursor is an inverted cell and moves with the commands") {
      withShot(20, 4, "ab") { s =>
        s.rig.key(32, C | S): Unit
        s.draw()
        eq("on the cursor cell", s.corner(2, 0), 0xd8d8d8)
        eq("next to it", s.corner(3, 0), 0x181818)
        s.rig.chars("l")
        s.draw()
        eq("moved", (s.corner(2, 0), s.corner(3, 0)), (0x181818, 0xd8d8d8))
      }
    }
    test("render: a vi selection is drawn in the selection colors") {
      withShot(20, 4, "abcdef") { s =>
        s.rig.key(32, C | S): Unit
        s.rig.input.vi.moveTo(1, 0)
        s.rig.chars("vll")
        s.draw()
        eq("selected blank-free cell edge", s.corner(5, 0), 0x181818)
        eq("inside the selection", s.corner(2, 0), 0xd8d8d8)
      }
    }
    test("render: hint labels and candidate highlights are drawn; closing the mode restores the screen") {
      withShot(40, 3, "see https://a.org/x ok") { s =>
        s.rig.input.exec(Action.StartHint)
        s.draw()
        eq("label cell", s.corner(4, 0), 0x90a959)
        eq("candidate body", s.corner(8, 0), 0xf4bf75)
        eq("text outside", s.corner(30, 0), 0x181818)
        s.rig.key(256): Unit
        s.draw()
        eq("restored", (s.corner(4, 0), s.corner(8, 0)), (0x181818, 0x181818))
      }
    }
    test("render: changing only the overlay redraws (the overlay version triggers a repaint)") {
      withShot(20, 3, "foo") { s =>
        s.draw()
        s.rig.input.exec(Action.SearchForward)
        s.draw()
        yes("redrew rows", s.r.lastDirtyRows > 0)
        eq("prompt visible", s.px(s.cw * 10, 2 * s.ch), 0xd8d8d8)
      }
    }

  // ------------------------------------------------------------------ 実行

  /** 全テストを実行し、PASS/FAIL を out に流す。全部通れば true。 */
  def run(out: String => Unit): Boolean =
    define()
    sys.env.get("FLUORITE_TEST_FONT").filter(_.nonEmpty).orElse(Font.resolve("monospace")) match
      case None =>
        out("FAIL: M7 search: no test font (set FLUORITE_TEST_FONT or install a monospace font for fontconfig)")
        return false
      case Some(p) => fontPath = p
    val egl = EglC.open()
    if egl.nonEmpty then out(s"FAIL: M7 search: offscreen EGL/GL 3.3 context unavailable: $egl")
    var failed = if egl.isEmpty then 0 else 1
    var ran = 0
    try
      for (name, body) <- tests do
        if egl.nonEmpty && name.startsWith("render:") then ()
        else
          ran += 1
          try body()
          catch
            case f: Fail =>
              failed += 1
              out(s"FAIL: M7 $name: ${f.getMessage}")
            case e: Throwable =>
              failed += 1
              out(s"FAIL: M7 $name: unexpected ${e.getClass.getName}: ${e.getMessage} @ ${e.getStackTrace.take(5).mkString(" < ")}")
    finally EglC.close()
    if failed == 0 then
      out(s"PASS: M7 search: ${tests.size} cases")
      true
    else
      out(s"FAIL: M7 search: $failed failure(s), $ran of ${tests.size} cases run")
      false
