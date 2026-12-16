package fluorite.core

/**
 * 端末の内容の上に重ねて描くもの(M7): 検索のマッチ、ヒントのラベル、vi カーソル、最下行のステータス / 入力欄。
 * 座標はすべて Grid の座標(履歴は y < 0)。version は内容が変わるたびに増え、レンダラはこれで再描画を判断する。
 */
trait Overlay:
  def version: Long

  /** 何かを重ねているか(M12: false の間、レンダラは行ごとの描画キャッシュを使える)。既定は安全側の true。 */
  def active: Boolean = true

  /** 最下行へ重ねる 1 行(検索の入力欄・vi のステータス・ヒントの一覧)。無ければ None。 */
  def bottomLine: Option[String]

  /** マッチの種類: 0 = なし、1 = 検索のマッチ、2 = フォーカス中の検索マッチ、3 = ヒントの候補(Overlay.HintMatch)。 */
  def matchKind(x: Int, y: Int): Int

  /** そのセルに重ねるヒントのラベル文字(コードポイント)。無ければ 0。 */
  def label(x: Int, y: Int): Int

  /** vi モードのカーソル位置。 */
  def viCursor: Option[(Int, Int)]

  /** IME の preedit(M20): 未確定文字列のコードポイント。空なら無し。呼び出し側は書き換えない。 */
  def preedit: Array[Int] = Overlay.NoPreedit
  /** preedit のうち強調する範囲 [from, to)(コードポイントの添字)。無ければ from = to = -1。 */
  def preeditFrom: Int = -1
  def preeditTo: Int = -1
  /** preedit を置くセル(表示の座標。桁と行)。 */
  def preeditCol: Int = 0
  def preeditRow: Int = 0

object Overlay:
  /** matchKind の値: ヒントの候補(検索のマッチとは色を分ける。M21)。 */
  val HintMatch = 3

  val NoPreedit: Array[Int] = new Array[Int](0)

  /** 何も重ねない。 */
  val none: Overlay = new Overlay:
    def version: Long = 0L
    override def active: Boolean = false
    def bottomLine: Option[String] = None
    def matchKind(x: Int, y: Int): Int = 0
    def label(x: Int, y: Int): Int = 0
    def viCursor: Option[(Int, Int)] = None
