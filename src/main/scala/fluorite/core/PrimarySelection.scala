package fluorite.core

/**
 * システムの PRIMARY selection への出入口(M21)。実機では Wayland の zwp_primary_selection_v1(c/fluorite_wayland.cpp)または
 * X11 の PRIMARY、テストでは記録だけのモック。貼り付けの取得は非同期(request → 毎フレーム poll)。
 */
trait PrimarySelection:
  /** 使えるか。false なら InputHandler は従来どおり内部 primary → CLIPBOARD で貼る。 */
  def available: Boolean
  /** 選択したテキストを PRIMARY へ出す。 */
  def set(text: String): Unit
  /** 自分が今の PRIMARY の持ち主か(その間の貼り付けは自分のテキストを使い、自分への要求はしない)。 */
  def owns: Boolean
  /** 他アプリの PRIMARY に貼れる文字列があるか。 */
  def hasExternal: Boolean
  /** 他アプリの PRIMARY の文字列を要求する。要求できたら true(結果は poll で受ける)。 */
  def request(): Boolean
  /** 毎フレーム呼ぶ。0 = 何も無い / 1 = 受信中 / 2 = 完了(result で取る) / 3 = 失敗。 */
  def poll(): Int
  /** 完了した受信の文字列。 */
  def result(): String
  /** 完了・失敗を受け取り済みにする。 */
  def ack(): Unit

object PrimarySelection:
  val StateNone = 0
  val StatePending = 1
  val StateDone = 2
  val StateFailed = 3

  /** 何もしない(PRIMARY を使えない環境)。 */
  val none: PrimarySelection = new PrimarySelection:
    def available = false
    def set(text: String): Unit = ()
    def owns = false
    def hasExternal = false
    def request() = false
    def poll() = 0
    def result() = ""
    def ack(): Unit = ()
