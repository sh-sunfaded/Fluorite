package fluorite.app

import fluorite.c.Posix
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/** エントリポイント。M0 ではバージョン表示のみ。イベントループは M1 以降。 */
object Main:
  private val banner = "fluorite 0.1.0-SNAPSHOT (M0 skeleton)\n"

  def main(args: Array[String]): Unit =
    Zone { implicit z =>
      val buf = alloc[Byte](banner.length)
      for i <- banner.indices do buf(i) = banner(i).toByte
      val _ = Posix.write(1, buf, banner.length.toUSize)
    }
