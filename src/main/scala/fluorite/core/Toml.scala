package fluorite.core

import scala.collection.mutable

/** TOML の値。 */
sealed trait TomlValue

final case class TomlString(v: String) extends TomlValue
final case class TomlInteger(v: Long) extends TomlValue
final case class TomlFloat(v: Double) extends TomlValue
final case class TomlBool(v: Boolean) extends TomlValue

/** 日付・時刻は中身を解釈せず、元の文字列だけ保持する(alacritty.toml では使われない)。 */
final case class TomlDate(raw: String) extends TomlValue

/** 配列。`[[name]]` で作られたもの(テーブルの配列)は fromHeader = true。 */
final class TomlArray(val items: mutable.ArrayBuffer[TomlValue], var fromHeader: Boolean = false) extends TomlValue

/** テーブル(キーの挿入順を保つ)。インラインテーブルは frozen = true で、後から書き足せない。 */
final class TomlTable extends TomlValue:
  val map: mutable.LinkedHashMap[String, TomlValue] = mutable.LinkedHashMap.empty
  var frozen: Boolean = false

  def get(key: String): Option[TomlValue] = map.get(key)
  def keys: Vector[String] = map.keys.toVector
  def contains(key: String): Boolean = map.contains(key)

  /** 「a.b.c」のようにたどる。途中がテーブルでなければ None。 */
  def path(parts: String*): Option[TomlValue] =
    var cur: Option[TomlValue] = Some(this)
    for p <- parts do
      cur = cur match
        case Some(t: TomlTable) => t.get(p)
        case _ => None
    cur

/** 行番号(1 起点)付きのエラー。 */
final case class TomlError(line: Int, message: String):
  override def toString: String = s"line $line: $message"

object Toml:
  /** TOML 文書を読む。失敗したら行番号付きのエラー。 */
  def parse(src: String): Either[TomlError, TomlTable] =
    val p = new Parser(src)
    try Right(p.document())
    catch case e: Abort => Left(TomlError(e.line, e.getMessage))

  /** テスト用: 値を Map / Vector / String / Long / Double / Boolean の素朴な構造にする(日付は "date:..." の文字列)。 */
  def toScala(v: TomlValue): Any =
    v match
      case TomlString(s) => s
      case TomlInteger(n) => n
      case TomlFloat(d) => d
      case TomlBool(b) => b
      case TomlDate(r) => "date:" + r
      case a: TomlArray => a.items.toVector.map(toScala)
      case t: TomlTable => t.map.iterator.map((k, x) => k -> toScala(x)).toMap

  private final class Abort(val line: Int, msg: String) extends RuntimeException(msg)

  private final class Parser(s: String):
    private var i = 0
    private var line = 1
    // [x] ヘッダ(または [[x]])で明示的に作ったテーブル。同じテーブルを二度定義するとエラー
    private val explicit = new java.util.IdentityHashMap[TomlTable, Unit]()

    private def err(msg: String): Nothing = throw new Abort(line, msg)
    private def eof: Boolean = i >= s.length
    private def peek: Char = s.charAt(i)
    private def at(k: Int): Char = if i + k < s.length then s.charAt(i + k) else '\u0000'
    private def startsWith(t: String): Boolean = s.startsWith(t, i)

    private def skipWs(): Unit =
      while !eof && (peek == ' ' || peek == '\t') do i += 1

    private def skipComment(): Unit =
      if !eof && peek == '#' then
        while !eof && peek != '\n' do
          if peek == '\r' && at(1) == '\n' then return
          if peek < ' ' && peek != '\t' then err("control character in comment")
          i += 1

    private def newline(): Unit =
      if peek == '\r' && at(1) == '\n' then i += 2
      else i += 1
      line += 1

    private def isNewline: Boolean = !eof && (peek == '\n' || (peek == '\r' && at(1) == '\n'))

    /** 空白・コメント・改行を飛ばす。 */
    private def skipBlank(): Unit =
      var go = true
      while go do
        skipWs()
        skipComment()
        if isNewline then newline() else go = false

    private def endOfLine(): Unit =
      skipWs()
      skipComment()
      if !eof then
        if isNewline then newline()
        else err(s"unexpected '${peek}' after value")

    def document(): TomlTable =
      val root = new TomlTable
      var cur = root
      skipBlank()
      while !eof do
        if peek == '[' then
          if at(1) == '[' then
            i += 2
            skipWs()
            val keys = keyPath()
            skipWs()
            if !startsWith("]]") then err("expected ']]' to close the array-of-tables header")
            i += 2
            cur = openArrayTable(root, keys)
          else
            i += 1
            skipWs()
            val keys = keyPath()
            skipWs()
            if eof || peek != ']' then err("expected ']' to close the table header")
            i += 1
            cur = openTable(root, keys)
          endOfLine()
        else
          val keys = keyPath()
          skipWs()
          if eof || peek != '=' then err("expected '=' after key")
          i += 1
          skipWs()
          val v = value()
          assign(cur, keys, v)
          endOfLine()
        skipBlank()
      root

    // ---- テーブル操作

    private def childTable(t: TomlTable, key: String, implicitOk: Boolean): TomlTable =
      t.get(key) match
        case None =>
          if t.frozen then err(s"cannot add '$key' to an inline table")
          val n = new TomlTable
          t.map(key) = n
          n
        case Some(n: TomlTable) =>
          if n.frozen then err(s"cannot extend the inline table '$key'")
          n
        case Some(a: TomlArray) if a.fromHeader && a.items.nonEmpty =>
          a.items.last.asInstanceOf[TomlTable]
        case Some(_) => err(s"key '$key' is not a table")

    private def openTable(root: TomlTable, keys: Vector[String]): TomlTable =
      var cur = root
      for k <- keys.init do cur = childTable(cur, k, implicitOk = true)
      val last = keys.last
      cur.get(last) match
        case None =>
          if cur.frozen then err(s"cannot add '$last' to an inline table")
          val n = new TomlTable
          cur.map(last) = n
          explicit.put(n, ())
          n
        case Some(n: TomlTable) =>
          if n.frozen || explicit.containsKey(n) then err(s"table '${keys.mkString(".")}' is defined more than once")
          explicit.put(n, ())
          n
        case Some(_) => err(s"key '${keys.mkString(".")}' is already defined as a value")

    private def openArrayTable(root: TomlTable, keys: Vector[String]): TomlTable =
      var cur = root
      for k <- keys.init do cur = childTable(cur, k, implicitOk = true)
      val last = keys.last
      val n = new TomlTable
      cur.get(last) match
        case None =>
          val a = new TomlArray(mutable.ArrayBuffer[TomlValue](n), fromHeader = true)
          cur.map(last) = a
        case Some(a: TomlArray) if a.fromHeader => a.items += n
        case Some(_) => err(s"key '${keys.mkString(".")}' is already defined and is not an array of tables")
      explicit.put(n, ())
      n

    private def assign(cur: TomlTable, keys: Vector[String], v: TomlValue): Unit =
      var t = cur
      for k <- keys.init do t = childTable(t, k, implicitOk = true)
      val last = keys.last
      if t.frozen then err(s"cannot add '$last' to an inline table")
      if t.contains(last) then err(s"duplicate key '${keys.mkString(".")}'")
      t.map(last) = v

    // ---- キー

    private def isBare(c: Char): Boolean =
      (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-'

    private def keyPath(): Vector[String] =
      val out = Vector.newBuilder[String]
      out += key()
      skipWs()
      while !eof && peek == '.' do
        i += 1
        skipWs()
        out += key()
        skipWs()
      out.result()

    private def key(): String =
      if eof then err("expected a key")
      else if peek == '"' then basicString()
      else if peek == '\'' then literalString()
      else
        val st = i
        while !eof && isBare(peek) do i += 1
        if i == st then err(s"expected a key but found '${if eof then "end of file" else peek.toString}'")
        s.substring(st, i)

    // ---- 値

    private def value(): TomlValue =
      if eof then err("expected a value")
      peek match
        case '"' => if startsWith("\"\"\"") then TomlString(multiBasic()) else TomlString(basicString())
        case '\'' => if startsWith("'''") then TomlString(multiLiteral()) else TomlString(literalString())
        case '[' => array()
        case '{' => inlineTable()
        case 't' if startsWith("true") && !isBare(at(4)) => i += 4; TomlBool(true)
        case 'f' if startsWith("false") && !isBare(at(5)) => i += 5; TomlBool(false)
        case c if (c >= '0' && c <= '9') || c == '+' || c == '-' || c == 'i' || c == 'n' => scalar()
        case c => err(s"unexpected '$c' where a value was expected")

    private def array(): TomlValue =
      i += 1
      val a = new TomlArray(mutable.ArrayBuffer.empty[TomlValue])
      skipBlank()
      var done = false
      while !done do
        if eof then err("unterminated array")
        else if peek == ']' then
          i += 1
          done = true
        else
          a.items += value()
          skipBlank()
          if eof then err("unterminated array")
          else if peek == ',' then
            i += 1
            skipBlank()
          else if peek != ']' then err(s"expected ',' or ']' in array but found '$peek'")
      a

    private def inlineTable(): TomlValue =
      i += 1
      val t = new TomlTable
      skipWs()
      if !eof && peek == '}' then
        i += 1
        t.frozen = true
        return t
      var done = false
      while !done do
        skipWs()
        if eof || isNewline then err("unterminated inline table (newlines are not allowed inside)")
        val keys = keyPath()
        skipWs()
        if eof || peek != '=' then err("expected '=' in inline table")
        i += 1
        skipWs()
        assign(t, keys, value())
        skipWs()
        if eof || isNewline then err("unterminated inline table (newlines are not allowed inside)")
        else if peek == ',' then
          i += 1
          skipWs()
          if !eof && peek == '}' then err("trailing comma is not allowed in an inline table")
        else if peek == '}' then
          i += 1
          done = true
        else err(s"expected ',' or '}' in inline table but found '$peek'")
      markFrozen(t)
      t

    private def markFrozen(t: TomlTable): Unit =
      t.frozen = true
      for v <- t.map.values do
        v match
          case n: TomlTable => markFrozen(n)
          case _ => ()

    // ---- 文字列

    private def basicString(): String =
      i += 1
      val sb = new java.lang.StringBuilder
      var done = false
      while !done do
        if eof || isNewline then err("unterminated string")
        val c = peek
        if c == '"' then
          i += 1
          done = true
        else if c == '\\' then
          i += 1
          escape(sb)
        else if c < ' ' && c != '\t' then err("control character in string")
        else
          sb.append(c)
          i += 1
      sb.toString

    private def literalString(): String =
      i += 1
      val st = i
      while !eof && peek != '\'' && !isNewline do i += 1
      if eof || peek != '\'' then err("unterminated literal string")
      val r = s.substring(st, i)
      i += 1
      r

    private def escape(sb: java.lang.StringBuilder): Unit =
      if eof then err("unterminated escape sequence")
      val c = peek
      i += 1
      c match
        case 'b' => sb.append('\b')
        case 't' => sb.append('\t')
        case 'n' => sb.append('\n')
        case 'f' => sb.append('\f')
        case 'r' => sb.append('\r')
        case '"' => sb.append('"')
        case '\\' => sb.append('\\')
        case 'u' => unicode(sb, 4)
        case 'U' => unicode(sb, 8)
        case other => err(s"invalid escape sequence '\\$other'")

    private def unicode(sb: java.lang.StringBuilder, n: Int): Unit =
      if i + n > s.length then err("incomplete unicode escape")
      val hex = s.substring(i, i + n)
      if !hex.forall(ch => Character.digit(ch, 16) >= 0) then err(s"invalid unicode escape '$hex'")
      val cp = java.lang.Long.parseLong(hex, 16)
      if cp > 0x10ffffL || (cp >= 0xd800L && cp <= 0xdfffL) then err(s"invalid unicode scalar value U+${hex}")
      sb.appendCodePoint(cp.toInt)
      i += n

    private def multiBasic(): String =
      i += 3
      if isNewline then newline() // 開始直後の改行は無視
      val sb = new java.lang.StringBuilder
      var done = false
      while !done do
        if eof then err("unterminated multi-line string")
        val c = peek
        if c == '"' && startsWith("\"\"\"") then
          var n = 0
          while !eof && peek == '"' do
            n += 1
            i += 1
          if n > 5 then err("too many quotes in multi-line string")
          for _ <- 0 until n - 3 do sb.append('"')
          done = true
        else if c == '\\' then
          i += 1
          // 行末のバックスラッシュ: 以降の空白と改行を全部落とす
          var j = i
          while j < s.length && (s.charAt(j) == ' ' || s.charAt(j) == '\t') do j += 1
          if j < s.length && (s.charAt(j) == '\n' || (s.charAt(j) == '\r' && j + 1 < s.length && s.charAt(j + 1) == '\n')) then
            i = j
            while !eof && (peek == ' ' || peek == '\t' || isNewline) do
              if isNewline then newline() else i += 1
          else escape(sb)
        else if isNewline then
          if peek == '\r' then sb.append('\r')
          sb.append('\n')
          newline()
        else if c < ' ' && c != '\t' then err("control character in string")
        else
          sb.append(c)
          i += 1
      sb.toString

    private def multiLiteral(): String =
      i += 3
      if isNewline then newline()
      val sb = new java.lang.StringBuilder
      var done = false
      while !done do
        if eof then err("unterminated multi-line literal string")
        if peek == '\'' && startsWith("'''") then
          var n = 0
          while !eof && peek == '\'' do
            n += 1
            i += 1
          if n > 5 then err("too many quotes in multi-line literal string")
          for _ <- 0 until n - 3 do sb.append('\'')
          done = true
        else if isNewline then
          if peek == '\r' then sb.append('\r')
          sb.append('\n')
          newline()
        else
          sb.append(peek)
          i += 1
      sb.toString

    // ---- 数値・日付

    private val IntRe = "^[+-]?(0|[1-9][0-9]*)$".r
    private val FloatRe = "^[+-]?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?$".r
    private val DateRe = "^[0-9]{4}-[0-9]{2}-[0-9]{2}.*".r
    private val TimeRe = "^[0-9]{2}:[0-9]{2}:[0-9]{2}.*".r

    private def scalar(): TomlValue =
      val st = i
      while !eof && !(peek == ',' || peek == ']' || peek == '}' || peek == '#' || peek == '\n' || peek == '\r' || peek == ' ' || peek == '\t') do
        i += 1
      var tok = s.substring(st, i)
      if tok.isEmpty then err("expected a value")
      tok match
        case DateRe() | TimeRe() =>
          // 日付と時刻が空白で区切られる形("1979-05-27 07:32:00")
          if i + 1 < s.length && peek == ' ' && s.charAt(i + 1) >= '0' && s.charAt(i + 1) <= '9' && DateRe.matches(tok) && !tok.contains('T') then
            i += 1
            val st2 = i
            while !eof && !(peek == ',' || peek == ']' || peek == '}' || peek == '#' || peek == '\n' || peek == '\r' || peek == ' ' || peek == '\t') do
              i += 1
            tok = tok + " " + s.substring(st2, i)
          TomlDate(tok)
        case _ => number(tok)

    private def number(tok0: String): TomlValue =
      val sign = if tok0.startsWith("-") then -1 else 1
      val body = if tok0.startsWith("+") || tok0.startsWith("-") then tok0.drop(1) else tok0
      if body == "inf" then TomlFloat(if sign < 0 then Double.NegativeInfinity else Double.PositiveInfinity)
      else if body == "nan" then TomlFloat(Double.NaN)
      else
        if body.startsWith("_") || body.endsWith("_") || body.contains("__") || body.contains("_.") || body.contains("._") then
          err(s"invalid number '$tok0' (misplaced '_')")
        val t = tok0.replace("_", "")
        def radix(prefix: String, r: Int): Option[TomlValue] =
          if tok0.startsWith(prefix) then
            val digits = t.drop(prefix.length)
            if digits.isEmpty || !digits.forall(c => Character.digit(c, r) >= 0) then err(s"invalid number '$tok0'")
            try Some(TomlInteger(java.lang.Long.parseLong(digits, r)))
            catch case _: NumberFormatException => err(s"integer '$tok0' is out of range")
          else None
        radix("0x", 16).orElse(radix("0o", 8)).orElse(radix("0b", 2)).getOrElse {
          if IntRe.matches(t) then
            try TomlInteger(java.lang.Long.parseLong(if t.startsWith("+") then t.drop(1) else t))
            catch case _: NumberFormatException => err(s"integer '$tok0' is out of range")
          else if FloatRe.matches(t) then TomlFloat(java.lang.Double.parseDouble(t))
          else err(s"invalid value '$tok0'")
        }
