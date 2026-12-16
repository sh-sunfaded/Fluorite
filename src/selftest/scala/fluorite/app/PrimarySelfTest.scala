package fluorite.app

import fluorite.core.*

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable.ArrayBuffer

/**
 * M21 Track A のテスト(`--selftest` から実行): PRIMARY selection の配線とフォールバック順(他アプリの PRIMARY → 内部 primary → CLIPBOARD)。
 * Wayland / X11 の C shim そのものは実機・Xvfb(tools/x11-primary-test.sh)で確かめ、ここは Scala 側をモックで確かめる。
 */
object PrimarySelfTest:
  private final class Fail(msg: String) extends RuntimeException(msg)

  private def eq[A](label: String, actual: A, expected: A): Unit =
    if actual != expected then throw new Fail(s"$label: expected <$expected> but got <$actual>")

  private val tests = ArrayBuffer.empty[(String, () => Unit)]
  private def test(name: String)(body: => Unit): Unit = tests += ((name, () => body))

  /** 呼び出しを記録し、受信の結果を台本どおりに返すモック。 */
  private final class Mock extends PrimarySelection:
    var isAvailable = true
    var isOwner = false
    var external = false
    var requestOk = true
    /** request の後、poll が返す状態の列(最後の値を保つ)。 */
    var script: List[Int] = List(PrimarySelection.StateDone)
    var text = ""
    val sets = ArrayBuffer.empty[String]
    var requests = 0
    var acks = 0
    private var state = 0
    private var rest: List[Int] = Nil
    def available = isAvailable
    def set(t: String): Unit =
      sets += t
      isOwner = true
    def owns = isOwner
    def hasExternal = external
    def request(): Boolean =
      requests += 1
      if requestOk then
        state = PrimarySelection.StatePending
        rest = script
      requestOk
    def poll(): Int =
      if state == PrimarySelection.StatePending && rest.nonEmpty then
        state = rest.head
        rest = rest.tail
      state
    def result(): String = text
    def ack(): Unit =
      acks += 1
      state = 0

  private final class Rig:
    val written = new java.io.ByteArrayOutputStream
    val clip = new MemoryClipboard
    val grid = new Grid(40, 6, 100)
    val s = new Session(grid, b => written.write(b, 0, b.length), clip, Osc52Mode.CopyPaste, KeyBindings.default, Geometry(10, 20, 0, 0), 3, () => 0L)
    val input: InputHandler = s.input
    val mock = new Mock
    input.primarySel = mock
    def out: String = new String(written.toByteArray, UTF_8)
    def reset(): Unit = written.reset()
    def feed(t: String): Rig =
      s.feed(t)
      this
    /** 0 列から 5 桁を左ドラッグで選択して放す。 */
    def select(): Unit =
      input.cursorPos(5, 5)
      input.mouseButton(0, 1, 0)
      input.cursorPos(45, 5)
      input.mouseButton(0, 0, 0)
    def middleClick(): Unit =
      input.cursorPos(5, 45)
      input.mouseButton(2, 1, 0)
      input.mouseButton(2, 0, 0)

  private def rig(): Rig = new Rig().feed("hello world")

  private def registerTests(): Unit =
    test("primary: finishing a mouse selection publishes it to the system PRIMARY, and leaves CLIPBOARD alone") {
      val r = rig()
      r.select()
      eq("published", r.mock.sets.toVector, Vector("hello"))
      eq("internal primary", r.input.primary, "hello")
      eq("CLIPBOARD untouched", (r.clip.sets, r.clip.content), (0, ""))
    }
    test("primary: a click without a drag (nothing selected) publishes nothing") {
      val r = rig()
      r.input.cursorPos(5, 5)
      r.input.mouseButton(0, 1, 0)
      r.input.mouseButton(0, 0, 0)
      eq("nothing published", r.mock.sets.size, 0)
    }
    test("primary: the copy action writes CLIPBOARD only, not PRIMARY") {
      val r = rig()
      r.select()
      r.mock.sets.clear()
      r.input.exec(Action.Copy)
      eq("clipboard", r.clip.content, "hello")
      eq("PRIMARY not re-published", r.mock.sets.size, 0)
    }
    test("primary: middle click requests the other app's PRIMARY and pastes it when it arrives (asynchronously)") {
      val r = rig()
      r.mock.external = true
      r.mock.script = List(PrimarySelection.StatePending, PrimarySelection.StateDone)
      r.mock.text = "外部"
      r.middleClick()
      eq("requested", r.mock.requests, 1)
      eq("not pasted yet", r.out, "")
      r.input.pumpPrimary() // 受信中
      eq("still pending", r.out, "")
      r.input.pumpPrimary() // 完了
      eq("pasted", r.out, "外部")
      eq("acked", r.mock.acks, 1)
      r.input.pumpPrimary()
      eq("nothing more", r.out, "外部")
    }
    test("primary: Shift+Insert (PasteSelection) takes the same path as the middle button") {
      val r = rig()
      r.mock.external = true
      r.mock.text = "viaAction"
      r.input.exec(Action.PasteSelection)
      r.input.pumpPrimary()
      eq("pasted", r.out, "viaAction")
    }
    test("primary: while this app owns PRIMARY, the paste uses its own text and does not request from itself") {
      val r = rig()
      r.select() // owns になる
      r.mock.external = true // 外部の offer が見えていても、自分が持ち主の間は使わない
      r.reset()
      r.middleClick()
      eq("own text", r.out, "hello")
      eq("no request", r.mock.requests, 0)
    }
    test("primary: a second middle click while a request is pending does not request again") {
      val r = rig()
      r.mock.external = true
      r.mock.script = List(PrimarySelection.StatePending, PrimarySelection.StatePending, PrimarySelection.StateDone)
      r.mock.text = "once"
      r.middleClick()
      r.middleClick()
      eq("one request", r.mock.requests, 1)
      r.input.pumpPrimary()
      r.input.pumpPrimary()
      r.input.pumpPrimary()
      eq("pasted once", r.out, "once")
    }
    test("primary: fallback to the internal primary when the request cannot be made") {
      val r = rig()
      r.select()
      r.mock.isOwner = false // 他アプリに取られた
      r.mock.external = true
      r.mock.requestOk = false
      r.reset()
      r.middleClick()
      eq("internal primary", r.out, "hello")
    }
    test("primary: fallback to the internal primary when the receive fails or comes back empty") {
      val r = rig()
      r.select()
      r.mock.isOwner = false
      r.mock.external = true
      r.mock.script = List(PrimarySelection.StateFailed)
      r.reset()
      r.middleClick()
      r.input.pumpPrimary()
      eq("failed → internal", r.out, "hello")
      r.reset()
      r.mock.script = List(PrimarySelection.StateDone)
      r.mock.text = ""
      r.middleClick()
      r.input.pumpPrimary()
      eq("empty → internal", r.out, "hello")
    }
    test("primary: fallback to CLIPBOARD when there is no internal primary either") {
      val r = rig()
      r.clip.content = "clip"
      r.mock.external = false
      r.middleClick()
      eq("clipboard", r.out, "clip")
    }
    test("primary: no system PRIMARY (not available): internal primary, then CLIPBOARD, nothing published") {
      val r = rig()
      r.mock.isAvailable = false
      r.clip.content = "clip"
      r.select()
      r.reset()
      r.middleClick()
      eq("internal primary", r.out, "hello")
      eq("never requested", r.mock.requests, 0)
      val r2 = rig()
      r2.mock.isAvailable = false
      r2.clip.content = "clip"
      r2.middleClick()
      eq("clipboard", r2.out, "clip")
      r2.input.pumpPrimary()
      eq("pump is harmless", r2.out, "clip")
    }
    test("primary: with the default (none) backend everything behaves as before M21") {
      val r = rig()
      r.input.primarySel = PrimarySelection.none
      r.select()
      r.reset()
      r.middleClick()
      eq("internal primary", r.out, "hello")
    }
    test("primary: OSC 52 read stays disabled (no reply, PRIMARY untouched)") {
      val r = rig()
      r.mock.sets.clear()
      r.select()
      r.mock.sets.clear()
      r.reset()
      r.feed("\u001b]52;p;?\u0007")
      eq("no reply written", r.out, "")
      eq("PRIMARY untouched", r.mock.sets.size, 0)
    }

  def run(out: String => Unit): Boolean =
    if tests.isEmpty then registerTests()
    var failed = 0
    for (name, body) <- tests do
      try body()
      catch
        case f: Fail =>
          failed += 1
          out(s"FAIL: M21 $name: ${f.getMessage}")
        case e: Throwable =>
          failed += 1
          out(s"FAIL: M21 $name: unexpected ${e.getClass.getName}: ${e.getMessage} @ ${e.getStackTrace.take(5).mkString(" < ")}")
    if failed == 0 then
      out(s"PASS: M21 primary: ${tests.size} cases")
      true
    else
      out(s"FAIL: M21 primary: $failed failure(s) of ${tests.size} cases")
      false
