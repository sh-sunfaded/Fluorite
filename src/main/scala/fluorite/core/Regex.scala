package fluorite.core

/**
 * 自前の正規表現エンジン(M7)。後方参照・先読み・再帰は無い代わりに、Pike VM(Thompson NFA の並列シミュレーション)で
 * 入力長 × プログラム長の線形時間で動く(最悪ケースでも指数的なバックトラッキングは起きない)。
 *
 * 構文: リテラル、`.`(改行以外)、`^` `$`(テキストの先頭・末尾)、`\b` `\B`、`\d \D \w \W \s \S`、`\n \t \r \f \v \e \xHH \uHHHH`、
 * 文字クラス `[a-z_]` `[^...]`(中に `\d \w \s` も可)、グループ `( )` と `(?: )`、選択 `|`、
 * 繰り返し `* + ? {n} {n,} {n,m}` とその最短一致版(末尾に `?`)。位置は Unicode コードポイントの添字。
 * 一致は Perl と同じ「最左・優先順位」で選ぶ。
 */
final class Regex private (private val prog: Array[Regex.Inst], val source: String, val ignoreCase: Boolean):
  import Regex.*

  private val n = prog.length
  private val mark = new Array[Int](n)
  private var gen = 0
  private val stack = new Array[Int](n * 2 + 4)

  private final class Threads:
    val pc = new Array[Int](n)
    val start = new Array[Int](n)
    var len = 0

  // find の作業用のスレッド表(2 つを入れ替えて使う。呼び出しごとに作らない: M19)と、直近の一致
  private val threadsA = new Threads
  private val threadsB = new Threads
  private var mS = -1
  private var mE = -1
  /** 直近の find が見つけた一致の開始 / 終了(コードポイントの添字、終了は含まない)。 */
  def matchStart: Int = mS
  def matchEnd: Int = mE

  private def isWord(c: Int): Boolean = c >= 0 && Regex.isWordChar(c)

  /** pc から ε 遷移で届く命令を優先順位の順に list へ足す(DFS の前順)。 */
  private def addThread(list: Threads, pc0: Int, start: Int, text: Array[Int], len: Int, sp: Int): Unit =
    var top = 0
    stack(top) = pc0
    top += 1
    while top > 0 do
      top -= 1
      val pc = stack(top)
      if mark(pc) != gen then
        mark(pc) = gen
        val in = prog(pc)
        in.op match
          case OpJmp =>
            stack(top) = in.a
            top += 1
          case OpSplit =>
            stack(top) = in.b
            stack(top + 1) = in.a
            top += 2
          case OpAssert =>
            val ok = in.a match
              case 0 => sp == 0
              case 1 => sp == len
              case 2 => isWord(if sp > 0 then text(sp - 1) else -1) != isWord(if sp < len then text(sp) else -1)
              case _ => isWord(if sp > 0 then text(sp - 1) else -1) == isWord(if sp < len then text(sp) else -1)
            if ok then
              stack(top) = pc + 1
              top += 1
          case _ =>
            list.pc(list.len) = pc
            list.start(list.len) = start
            list.len += 1

  private def fold(c: Int): Int = if ignoreCase then Character.toLowerCase(c) else c

  /** from 以降で最初に見つかる一致 [開始, 終了)。 */
  def findAt(text: Array[Int], from: Int = 0): Option[(Int, Int)] =
    if find(text, text.length, from) then Some((mS, mE)) else None

  /**
   * text の先頭 len 個(コードポイント)の中で、from 以降に最初に見つかる一致を探す。見つかれば true で、位置は
   * matchStart / matchEnd。スレッド表も結果も使い回すので確保しない(M19: 検索・ヒントは論理行ごとに何度も呼ぶ)。
   */
  def find(text: Array[Int], len: Int, from: Int): Boolean =
    var clist = threadsA
    var nlist = threadsB
    clist.len = 0
    nlist.len = 0
    var mStart = -1
    var mEnd = -1
    var sp = math.max(from, 0)
    var go = true
    gen += 1
    while go && sp <= len do
      // 前のステップから残ったスレッドは nlist にある(mark は世代ごと)。新しい開始位置のスレッドは最低優先
      if mStart < 0 then addThread(clist, 0, sp, text, len, sp)
      if clist.len == 0 && mStart >= 0 then go = false
      else
        val c = if sp < len then text(sp) else -1
        nlist.len = 0
        gen += 1
        var i = 0
        var cut = false
        while i < clist.len && !cut do
          val pc = clist.pc(i)
          val in = prog(pc)
          in.op match
            case OpMatch =>
              mStart = clist.start(i)
              mEnd = sp
              cut = true
            case OpChar => if c >= 0 && fold(c) == in.a then addThread(nlist, pc + 1, clist.start(i), text, len, sp + 1)
            case OpAny => if c >= 0 && c != '\n' then addThread(nlist, pc + 1, clist.start(i), text, len, sp + 1)
            case _ => if c >= 0 && in.set.contains(c, ignoreCase) then addThread(nlist, pc + 1, clist.start(i), text, len, sp + 1)
          i += 1
        val t = clist
        clist = nlist
        nlist = t
        sp += 1
    mS = mStart
    mE = mEnd
    mStart >= 0

  /** 重ならない一致をすべて、左から順に(空の一致は飛ばす)。 */
  def findAll(text: Array[Int]): Vector[(Int, Int)] =
    val out = Vector.newBuilder[(Int, Int)]
    var from = 0
    var go = true
    while go && from <= text.length do
      findAt(text, from) match
        case Some((s, e)) =>
          if e > s then
            out += ((s, e))
            from = e
          else from = s + 1
        case None => go = false
    out.result()

  /** s のどこかに一致するか。 */
  def isMatch(s: String): Boolean = findAt(codePoints(s)).exists(_ => true)

  /** s 全体が一致するか。 */
  def isFullMatch(s: String): Boolean =
    val t = codePoints(s)
    // 全体一致は ^( ... )$ を別にコンパイルした方が確実だが、ここでは最長側の一致を調べる(優先順位に依らない)
    val full = Regex.compile("^(?:" + source + ")$", ignoreCase)
    full.toOption.exists(_.findAt(t).isDefined)

object Regex:
  private[core] final val OpChar = 0
  private[core] final val OpAny = 1
  private[core] final val OpClass = 2
  private[core] final val OpSplit = 3
  private[core] final val OpJmp = 4
  private[core] final val OpAssert = 5
  private[core] final val OpMatch = 6

  /** 命令 1 つ。a / b は分岐先やリテラルのコードポイント。 */
  private[core] final class Inst(val op: Int, var a: Int, var b: Int, val set: CharSet)

  /** 文字クラス。範囲(両端含む)と、\d \w \s の組み込み(否定込み)の和集合。 */
  private[core] final class CharSet(val ranges: Array[Int], val builtins: Array[Int], val negate: Boolean):
    private def raw(c: Int): Boolean =
      var i = 0
      var hit = false
      while !hit && i < ranges.length do
        if c >= ranges(i) && c <= ranges(i + 1) then hit = true
        i += 2
      var j = 0
      while !hit && j < builtins.length do
        hit = builtins(j) match
          case 0 => c >= '0' && c <= '9'
          case 1 => !(c >= '0' && c <= '9')
          case 2 => isWordChar(c)
          case 3 => !isWordChar(c)
          case 4 => isSpace(c)
          case _ => !isSpace(c)
        j += 1
      hit

    def contains(c: Int, ignoreCase: Boolean): Boolean =
      val r = raw(c) || (ignoreCase && (raw(Character.toLowerCase(c)) || raw(Character.toUpperCase(c))))
      r != negate

  def isWordChar(c: Int): Boolean = c == '_' || (c < 128 && Character.isLetterOrDigit(c)) || (c >= 128 && Character.isLetterOrDigit(c))
  def isSpace(c: Int): Boolean = c == ' ' || (c >= 9 && c <= 13) || c == 0xa0 || c == 0x3000

  def codePoints(s: String): Array[Int] = s.codePoints().toArray

  /** パターンに大文字が無ければ大文字小文字を区別しない(スマートケース)。 */
  def smartCase(pattern: String): Boolean =
    val cps = codePoints(pattern)
    var i = 0
    var upper = false
    while i < cps.length do
      if cps(i) == '\\' then i += 1 // エスケープの次(\S など)は数えない
      else if Character.isUpperCase(cps(i)) then upper = true
      i += 1
    !upper

  /** スマートケースでコンパイルする。 */
  def compileSmart(pattern: String): Either[String, Regex] = compile(pattern, smartCase(pattern))

  // ---- 構文木

  private sealed trait Node
  private case object Empty extends Node
  private final case class Lit(cp: Int) extends Node
  private case object AnyChar extends Node
  private final case class Cls(set: CharSet) extends Node
  private final case class Cat(items: Vector[Node]) extends Node
  private final case class Alt(items: Vector[Node]) extends Node
  private final case class Rep(node: Node, min: Int, max: Int, greedy: Boolean) extends Node
  private final case class Asrt(kind: Int) extends Node

  private final class ParseError(val msg: String) extends RuntimeException(msg)

  private final class Parser(val p: Array[Int]):
    var i = 0
    private def more: Boolean = i < p.length
    private def peek: Int = p(i)

    def parseAll(): Node =
      val n = parseAlt()
      if more then fail(s"unmatched ')' at ${i}")
      n

    private def fail(m: String): Nothing = throw new ParseError(m)

    private def parseAlt(): Node =
      val alts = Vector.newBuilder[Node]
      alts += parseCat()
      while more && peek == '|' do
        i += 1
        alts += parseCat()
      val v = alts.result()
      if v.length == 1 then v.head else Alt(v)

    private def parseCat(): Node =
      val items = Vector.newBuilder[Node]
      while more && peek != '|' && peek != ')' do items += parseRepeat()
      val v = items.result()
      if v.isEmpty then Empty else if v.length == 1 then v.head else Cat(v)

    private def parseInt(): Option[Int] =
      val s = i
      var v = 0L
      while more && peek >= '0' && peek <= '9' do
        v = v * 10 + (peek - '0')
        if v > 100000 then fail("repetition count too large")
        i += 1
      if i == s then None else Some(v.toInt)

    private def parseRepeat(): Node =
      var atom = parseAtom()
      var go = true
      while go && more do
        val c = peek
        var bounds: Option[(Int, Int)] = None
        if c == '*' then
          i += 1
          bounds = Some((0, -1))
        else if c == '+' then
          i += 1
          bounds = Some((1, -1))
        else if c == '?' then
          i += 1
          bounds = Some((0, 1))
        else if c == '{' then
          val save = i
          i += 1
          val lo = parseInt()
          var hi: Option[Int] = lo
          var ok = lo.isDefined
          if ok && more && peek == ',' then
            i += 1
            hi = parseInt().orElse(Some(-1))
          if ok && more && peek == '}' then
            i += 1
            val l = lo.get
            val h = hi.get
            if h != -1 && h < l then fail("bad repetition range {n,m}: m < n")
            bounds = Some((l, h))
          else
            ok = false
            i = save
            go = false // `{` が繰り返しでなければ、次のループでリテラルとして読む
        else go = false
        bounds.foreach { case (lo, hi) =>
          atom match
            case Asrt(_) | Empty => fail("nothing to repeat")
            case _ => ()
          val greedy = !(more && peek == '?')
          if !greedy then i += 1
          atom = Rep(atom, lo, hi, greedy)
        }
      atom

    private def parseAtom(): Node =
      val c = peek
      i += 1
      c match
        case '(' =>
          if i + 1 < p.length && p(i) == '?' && p(i + 1) == ':' then i += 2
          else if i < p.length && p(i) == '?' then fail("unsupported group syntax (?...)")
          val inner = parseAlt()
          if !more || peek != ')' then fail("missing ')'")
          i += 1
          inner
        case '[' => parseClass()
        case '.' => AnyChar
        case '^' => Asrt(0)
        case '$' => Asrt(1)
        case '\\' => parseEscape(inClass = false)
        case '*' | '+' | '?' => fail("nothing to repeat")
        case other => Lit(other)

    private def hexDigits(n: Int): Int =
      var v = 0
      var k = 0
      while k < n do
        if !more then fail("bad escape: expected hex digit")
        val d = Character.digit(peek, 16)
        if d < 0 then fail("bad escape: expected hex digit")
        v = v * 16 + d
        i += 1
        k += 1
      v

    private def builtinCls(b: Int): Node = Cls(new CharSet(Array.emptyIntArray, Array(b), negate = false))

    private def parseEscape(inClass: Boolean): Node =
      if !more then fail("trailing backslash")
      val c = peek
      i += 1
      c match
        case 'd' => builtinCls(0)
        case 'D' => builtinCls(1)
        case 'w' => builtinCls(2)
        case 'W' => builtinCls(3)
        case 's' => builtinCls(4)
        case 'S' => builtinCls(5)
        case 'b' => if inClass then Lit(8) else Asrt(2)
        case 'B' => if inClass then fail("\\B in a character class") else Asrt(3)
        case 'n' => Lit('\n')
        case 't' => Lit('\t')
        case 'r' => Lit('\r')
        case 'f' => Lit('\f')
        case 'v' => Lit(0x0b)
        case 'e' => Lit(0x1b)
        case 'x' => Lit(hexDigits(2))
        case 'u' => Lit(hexDigits(4))
        case d if d >= '0' && d <= '9' => fail("backreferences are not supported")
        case other if Character.isLetter(other) => fail(s"unknown escape \\${new String(Character.toChars(other))}")
        case other => Lit(other)

    private def parseClass(): Node =
      var negate = false
      if more && peek == '^' then
        negate = true
        i += 1
      val ranges = scala.collection.mutable.ArrayBuffer.empty[Int]
      val builtins = scala.collection.mutable.ArrayBuffer.empty[Int]
      var first = true
      var closed = false
      while !closed do
        if !more then fail("missing ']'")
        if peek == ']' && !first then
          i += 1
          closed = true
        else
          first = false
          // 1 要素(単独の文字 / 組み込み / a-z の範囲)
          def atomOf(): Either[Int, Int] = // Left = 文字, Right = 組み込み番号
            val c = peek
            i += 1
            if c == '\\' then
              parseEscape(inClass = true) match
                case Lit(cp) => Left(cp)
                case Cls(s) => Right(s.builtins(0))
                case _ => fail("bad escape in a character class")
            else Left(c)
          atomOf() match
            case Right(b) => builtins += b
            case Left(lo) =>
              if more && peek == '-' && i + 1 < p.length && p(i + 1) != ']' then
                i += 1
                atomOf() match
                  case Left(hi) =>
                    if hi < lo then fail("bad character range")
                    ranges += lo
                    ranges += hi
                  case Right(_) => fail("bad character range")
              else
                ranges += lo
                ranges += lo
      Cls(new CharSet(ranges.toArray, builtins.toArray, negate))

  // ---- コンパイル(構文木 → 命令列)

  private val MaxProgram = 20000

  private final class Emitter:
    val out = scala.collection.mutable.ArrayBuffer.empty[Inst]
    def emit(op: Int, a: Int = 0, b: Int = 0, set: CharSet = null): Int =
      if out.length >= MaxProgram then throw new ParseError("pattern is too large")
      out += new Inst(op, a, b, set)
      out.length - 1
    def pc: Int = out.length

    def gen(node: Node, ic: Boolean): Unit =
      node match
        case Empty => ()
        case Lit(cp) => emit(OpChar, if ic then Character.toLowerCase(cp) else cp): Unit
        case AnyChar => emit(OpAny): Unit
        case Cls(s) => emit(OpClass, set = s): Unit
        case Asrt(k) => emit(OpAssert, k): Unit
        case Cat(items) => items.foreach(gen(_, ic))
        case Alt(items) =>
          // split L1, next ; L1: item ; jmp end ; next: ...
          val jumps = scala.collection.mutable.ArrayBuffer.empty[Int]
          var k = 0
          while k < items.length do
            if k < items.length - 1 then
              val sp = emit(OpSplit)
              out(sp).a = pc
              gen(items(k), ic)
              jumps += emit(OpJmp)
              out(sp).b = pc
            else gen(items(k), ic)
            k += 1
          jumps.foreach(j => out(j).a = pc)
        case Rep(n, lo, hi, greedy) =>
          var k = 0
          while k < lo do
            gen(n, ic)
            k += 1
          if hi == -1 then
            // x* : L1: split L2, L3 ; L2: x ; jmp L1 ; L3:
            val sp = emit(OpSplit)
            val body = pc
            gen(n, ic)
            emit(OpJmp, sp): Unit
            val after = pc
            if greedy then
              out(sp).a = body
              out(sp).b = after
            else
              out(sp).a = after
              out(sp).b = body
          else
            // (hi - lo) 個の省略可能なコピーを入れ子に: split → x → split → x ...
            val splits = scala.collection.mutable.ArrayBuffer.empty[Int]
            var m = 0
            while m < hi - lo do
              val sp = emit(OpSplit)
              splits += sp
              val body = pc
              gen(n, ic)
              if greedy then out(sp).a = body else out(sp).b = body
              m += 1
            val after = pc
            splits.foreach { sp =>
              if greedy then out(sp).b = after else out(sp).a = after
            }

  def compile(pattern: String, ignoreCase: Boolean = false): Either[String, Regex] =
    try
      val ast = new Parser(codePoints(pattern)).parseAll()
      val e = new Emitter
      e.gen(ast, ignoreCase)
      e.emit(OpMatch): Unit
      Right(new Regex(e.out.toArray, pattern, ignoreCase))
    catch case err: ParseError => Left(s"${err.msg} in /$pattern/")
