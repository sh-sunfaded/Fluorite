package fluorite.core

/** クリップボードの入れ物。実機では GLFW(X11 / Wayland)、テストではメモリ。 */
trait Clipboard:
  def get(): String
  def set(text: String): Unit

/** メモリ上のクリップボード(テスト用)。 */
final class MemoryClipboard extends Clipboard:
  var content = ""
  var sets = 0
  def get(): String = content
  def set(text: String): Unit =
    content = text
    sets += 1

/**
 * OSC 52 の橋渡し(M6)。Grid が記録した「設定」(clipboardStore)を実クリップボードへ反映し、
 * 「問い合わせ」(clipboardLoadRequests)にはクリップボードの内容を base64 で Grid.onReply へ返す。
 * PTY の出力を Grid へ流した後に process() を呼ぶ。許可は Osc52Mode に従う。
 */
final class ClipboardBridge(g: Grid, clip: Clipboard, var mode: Osc52Mode = Osc52Mode.CopyPaste):
  private var seenLoads = g.clipboardLoadRequests

  def process(): Unit =
    g.clipboardStore.foreach { case (_, b64) =>
      g.clipboardStore = None
      if mode.allowsCopy then
        // 空のデータはクリップボードを空にする。base64 として読めなければ無視する
        decode(b64).foreach(clip.set)
    }
    while seenLoads < g.clipboardLoadRequests do
      seenLoads += 1
      if mode.allowsPaste then
        val target = g.lastClipboardLoad.getOrElse('c')
        val data = java.util.Base64.getEncoder.encodeToString(clip.get().getBytes(java.nio.charset.StandardCharsets.UTF_8))
        g.onReply(s"\u001b]52;$target;$data\u001b\\".getBytes(java.nio.charset.StandardCharsets.UTF_8))

  private def decode(b64: String): Option[String] =
    try Some(new String(java.util.Base64.getDecoder.decode(b64), java.nio.charset.StandardCharsets.UTF_8))
    catch case _: IllegalArgumentException => None
