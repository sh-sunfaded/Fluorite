package simd

/** simd_sn: Scala Native から @extern 経由で SIMD を楽に使うための DSL ライブラリ。
  * v0.1 は 2a (DSL表層 + @extern C wrapper + sn-bindgen) のみ。2b (NIR拡張) は後続。
  */
object SimdSn {
  val version: String = "0.1.0"
}
