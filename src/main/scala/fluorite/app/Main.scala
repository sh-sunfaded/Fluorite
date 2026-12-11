package fluorite.app

import fluorite.c.Posix

/** エントリポイント。M0 ではバージョン表示のみ。イベントループは M1 以降。 */
object Main:
  def main(args: Array[String]): Unit =
    // M0: println と extern(getpid) の疎通確認のみ。Zone を使うバッファ操作は M1 で導入する
    println(s"fluorite 0.1.0-SNAPSHOT (M0 skeleton) pid=${Posix.getpid()}")
