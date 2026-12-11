package fluorite.core

/** VT パーサの状態。M2 で本実装。 */
enum ParserState:
  case Ground, Escape, CsiEntry, CsiParam, CsiIntermediate, Osc, Dcs, Ignore

/**
 * VT パーサ(状態機械)。vte 相当。
 * M2 のゴール: alacritty のサポートエスケープ一覧との全数照合 100%。
 * 現時点は骨格のみで、入力は捨てる。
 */
final class VtParser:
  var state: ParserState = ParserState.Ground

  def feed(bytes: Array[Byte]): Unit =
    // M2: ここで状態機械に振り分ける
    ()

  def reset(): Unit = state = ParserState.Ground
