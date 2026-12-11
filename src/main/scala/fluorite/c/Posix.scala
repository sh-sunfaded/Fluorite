package fluorite.c

import scala.scalanative.unsafe.*

/** POSIX の Cブリッジ。unsafe はこのパッケージに閉じ込める。M1 以降で拡充(posix_openpt 等)。 */
@extern
object Posix:
  def write(fd: CInt, buf: CVoidPtr, count: CSize): CInt = extern
  def read(fd: CInt, buf: CVoidPtr, count: CSize): CInt = extern
  def close(fd: CInt): CInt = extern
  def getpid(): CInt = extern
