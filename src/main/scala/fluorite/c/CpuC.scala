package fluorite.c

import scala.scalanative.unsafe.*

@extern
private[c] object CpuX:
  def fluorite_cpu_has_avx2_fma(): CInt = extern

/**
 * M23: CPU の機能の検査(c/fluorite_cpu.cpp)。AVX2+FMA は、バイナリ全体の必須要件(simd_sn のベンダリング)。
 * 非対応の CPU は、起動時に C 側の constructor が検出して exit 2 する(ここまで来ない)。
 */
object CpuC:
  /** AVX2 と FMA の両方があるか。 */
  def hasAvx2Fma: Boolean = CpuX.fluorite_cpu_has_avx2_fma() != 0
