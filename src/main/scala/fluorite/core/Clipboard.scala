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
 * OSC 52 の橋渡し(M6)。Grid が記録した「設定」(clipboardStore)を実クリップボードへ反映する。
 * M16: write のみ(OnlyCopy 相当)。read(query)には応答しない(クリップボードの内容を端末側へ漏らさない)。
 * PTY の出力を Grid へ流した後に process() を呼ぶ。コピーの許可は Osc52Mode.allowsCopy に従う。
 */
final class ClipboardBridge(g: Grid, clip: Clipboard, var mode: Osc52Mode = Osc52Mode.CopyPaste):
  def process(): Unit =
    g.clipboardStore.foreach { case (_, b64) =>
      g.clipboardStore = None
      if mode.allowsCopy then
        // 空のデータはクリップボードを空にする。base64 として読めなければ無視する
        decode(b64).foreach(clip.set)
    }

  private def decode(b64: String): Option[String] =
    try Some(new String(java.util.Base64.getDecoder.decode(b64), java.nio.charset.StandardCharsets.UTF_8))
    catch case _: IllegalArgumentException => None
