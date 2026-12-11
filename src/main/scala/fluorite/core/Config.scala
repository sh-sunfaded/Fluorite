package fluorite.core

/**
 * 設定。M5 で alacritty.toml 互換スキーマ + 自前 TOML パーサを実装する。
 * デフォルト値は alacritty と一致させる。
 */
final case class Config(
    scrollback: Int = 10000,
    fontSize: Double = 11.25,
)
