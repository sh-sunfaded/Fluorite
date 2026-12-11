package fluorite.core

/**
 * kitty keyboard protocol のキーエンコード(M8)。Grid が持つフラグ(`CSI > flags u` などで設定)に従って、キーイベントを
 * `CSI unicode-key-code[:shifted[:base]] ; modifiers[:event-type] [; text] u`(機能キーは従来の終端文字 / `~`)にする。
 *
 * フラグ: 1 曖昧さをなくす / 2 イベントの種類(押す・繰り返し・離す)/ 4 代替キー / 8 全キーをエスケープコードで / 16 関連テキスト。
 *
 * 簡略化: 修飾キー自体(Shift / Ctrl 単独)のイベント、ロック(Caps / Num)の修飾ビット、ベースレイアウトのキーは扱わない
 * (キーコードは US 配列のキー名から決める)。テンキーはフラグ 8 のときだけ専用コード(57399〜)で送る。
 */
object KittyKeys:
  final val Disambiguate = 1
  final val ReportEvents = 2
  final val ReportAlternates = 4
  final val ReportAll = 8
  final val ReportText = 16

  /** イベントの種類。 */
  final val Press = 1
  final val Repeat = 2
  final val Release = 3

  private val Esc = "\u001b"

  /** Shift を押した時の US 配列の文字(記号キー)。 */
  private val shiftedPunct: Map[String, Int] = Map(
    "apostrophe" -> '"'.toInt, "comma" -> '<'.toInt, "minus" -> '_'.toInt, "period" -> '>'.toInt, "slash" -> '?'.toInt,
    "semicolon" -> ':'.toInt, "equals" -> '+'.toInt, "lbracket" -> '{'.toInt, "backslash" -> '|'.toInt,
    "rbracket" -> '}'.toInt, "grave" -> '~'.toInt,
  )
  private val plainPunct: Map[String, Int] = Map(
    "apostrophe" -> '\''.toInt, "comma" -> ','.toInt, "minus" -> '-'.toInt, "period" -> '.'.toInt, "slash" -> '/'.toInt,
    "semicolon" -> ';'.toInt, "equals" -> '='.toInt, "lbracket" -> '['.toInt, "backslash" -> '\\'.toInt,
    "rbracket" -> ']'.toInt, "grave" -> '`'.toInt,
  )
  private val shiftedDigits = ")!@#$%^&*("

  /** 文字キーの (キーコード, Shift を押した時の文字)。文字を出さないキーは None。 */
  def textKey(key: String): Option[(Int, Int)] =
    if key.length == 1 && key(0) >= 'a' && key(0) <= 'z' then Some((key(0).toInt, key(0).toInt - 32))
    else if key.length == 1 && key(0) >= '0' && key(0) <= '9' then Some((key(0).toInt, shiftedDigits(key(0) - '0').toInt))
    else if key == "space" then Some((32, 32))
    else plainPunct.get(key).map(c => (c, shiftedPunct(key)))

  private val numpadCodes: Map[String, Int] =
    (0 to 9).map(i => s"numpad$i" -> (57399 + i)).toMap ++ Map(
      "numpaddecimal" -> 57409, "numpaddivide" -> 57410, "numpadmultiply" -> 57411, "numpadsubtract" -> 57412,
      "numpadadd" -> 57413, "numpadenter" -> 57414,
    )

  private val numpadText: Map[String, Int] =
    (0 to 9).map(i => s"numpad$i" -> ('0' + i)).toMap ++ Map(
      "numpaddecimal" -> '.'.toInt, "numpaddivide" -> '/'.toInt, "numpadmultiply" -> '*'.toInt,
      "numpadsubtract" -> '-'.toInt, "numpadadd" -> '+'.toInt,
    )

  private val fKeys = Vector(15, 17, 18, 19, 20, 21, 23, 24, 25, 26, 28, 29, 31, 32, 33, 34)

  /** 機能キー: (数, 終端)。数が 1 なら `CSI 1 ; mods X` 型、それ以外は `CSI n ; mods ~` 型(終端は '~')。 */
  private def functional(key: String): Option[(Int, Char)] =
    key match
      case "up" => Some((1, 'A'))
      case "down" => Some((1, 'B'))
      case "right" => Some((1, 'C'))
      case "left" => Some((1, 'D'))
      case "home" => Some((1, 'H'))
      case "end" => Some((1, 'F'))
      case "insert" => Some((2, '~'))
      case "delete" => Some((3, '~'))
      case "pageup" => Some((5, '~'))
      case "pagedown" => Some((6, '~'))
      case k if k.length >= 2 && k(0) == 'f' && k.drop(1).forall(_.isDigit) =>
        val n = k.drop(1).toInt
        if n >= 1 && n <= 4 then Some((1, ('P' + n - 1).toChar))
        else if n >= 5 && n <= 4 + fKeys.length then Some((fKeys(n - 5), '~'))
        else None
      case _ => None

  private def bits(m: Int): Int =
    (if (m & Mods.Shift) != 0 then 1 else 0) | (if (m & Mods.Alt) != 0 then 2 else 0) |
      (if (m & Mods.Control) != 0 then 4 else 0) | (if (m & Mods.Super) != 0 then 8 else 0)

  /**
   * キーのバイト列。None なら「このプロトコルでは特別に送らない」(呼び出し側が従来のエンコード / 文字イベントに任せる)。
   * event は Press / Repeat / Release。text は関連テキスト(省略時は Shift から US 配列で求める)。
   */
  def encode(key: String, mods: Int, flags: Int, event: Int, appCursor: Boolean, appKeypad: Boolean, text: Option[String] = None): Option[Array[Byte]] =
    if flags == 0 then None
    else
      val m = mods & Mods.Mask
      val b = bits(m)
      val disamb = (flags & Disambiguate) != 0
      val all = (flags & ReportAll) != 0
      val reportEv = (flags & ReportEvents) != 0 && event != Press
      def ev = if reportEv then s":$event" else ""
      // 修飾 + イベントのフィールド(何も無ければ空)
      def modEv: String = if b == 0 && ev.isEmpty then "" else s";${1 + b}$ev"
      val bytes = (s: String) => Some(s.getBytes(java.nio.charset.StandardCharsets.UTF_8))
      val nonText = (b & (2 | 4 | 8)) != 0 // alt / ctrl / super

      functional(key) match
        case Some((n, fin)) =>
          // 機能キーは従来の形のまま。修飾かイベントがあれば `1;mods:event` を付ける
          if event == Release && (flags & ReportEvents) == 0 then None
          else if b == 0 && !reportEv then None // 従来のエンコード(アプリケーションカーソルなどを含む)
          else if n == 1 then bytes(s"$Esc[1$modEv$fin")
          else bytes(s"$Esc[$n$modEv~")
        case None =>
          val code: Option[Int] = key match
            case "escape" => Some(27)
            case "return" => Some(13)
            case "tab" => Some(9)
            case "back" => Some(127)
            case _ => None
          code match
            case Some(c) =>
              val useU =
                if key == "escape" then disamb || all
                else all || (disamb && nonText)
              if !useU then None
              // Enter / Tab / Backspace の離す操作は、フラグ 8 がなければ報告しない
              else if event == Release && !((flags & ReportEvents) != 0 && (all || key == "escape")) then None
              else bytes(s"$Esc[$c$modEv" + "u")
            case None =>
              if all && numpadCodes.contains(key) then
                val c = numpadCodes(key)
                val t = if (flags & ReportText) != 0 && event != Release && !nonText then numpadText.get(key).map(_.toChar.toString).orElse(text) else None
                bytes(s"$Esc[$c" + textSuffix(modEv, t) + "u")
              else
                textKey(key) match
                  case None => None
                  case Some((code0, shifted)) =>
                    val shift = (m & Mods.Shift) != 0
                    if !(all || (disamb && nonText)) then None
                    else if event == Release && (flags & ReportEvents) == 0 then None
                    else
                      val codeField =
                        if (flags & ReportAlternates) != 0 && shift && shifted != code0 then s"$code0:$shifted" else s"$code0"
                      val t =
                        if (flags & ReportText) != 0 && all && event != Release && !nonText then
                          text.orElse(Some(new String(Character.toChars(if shift then shifted else code0))))
                        else None
                      bytes(s"$Esc[$codeField" + textSuffix(modEv, t) + "u")

  /** `;mods:event` と `;text`(コードポイントを `:` で区切る)。テキストがあれば修飾が空でも `;` を置く。 */
  private def textSuffix(modEv: String, text: Option[String]): String =
    text match
      case None => modEv
      case Some(t) =>
        val cps = t.codePoints().toArray.mkString(":")
        (if modEv.isEmpty then ";" else modEv) + ";" + cps
