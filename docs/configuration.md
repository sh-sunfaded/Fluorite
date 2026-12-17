# 設定の詳細

[README](../README.md) へ戻る。

## 設定ファイルの探索順

1. `~/.config/fluorite/fluorite.toml` (`$XDG_CONFIG_HOME`)
2. `~/.config/alacritty/alacritty.toml`
3. `~/.alacritty.toml`
4. `/etc/alacritty/alacritty.toml`

`--config-file` で明示的に指定することもできる。

## alacritty.toml からの引き継ぎ

既存の `alacritty.toml` はそのまま読める。Fluorite 用の設定を足したいときは、`~/.config/fluorite/fluorite.toml` を新設して既存の設定を import するのが推奨:

```toml
import = ["~/.config/alacritty/alacritty.toml"]

[window]
opacity = 0.85   # 背景の透過 (M22)
```

import した値より、Fluorite 側のファイルに書いた指定が優先される。

## 読み飛ばしと警告

未対応のセクション・キーは読み飛ばされ、起動時に stderr へ `fluorite: warning:` の形式で警告が出る。設定の再読み込み (`general.live_config_reload`) には対応しないので、変更は Fluorite の再起動で反映する。

## IME の設定 (Fluorite 独自)

```toml
[ime]
purpose = "normal"   # "normal"(既定)または "terminal"
```

IME へ知らせる入力欄の種類 (`content_purpose`)。`terminal` にすると IME が端末と判断し、meltype のようにプロンプト行で英数をそのまま通す IME では日本語が入らなくなる。通常は既定の `normal` のままにする。

IME 対応の範囲 (Wayland のみ、preedit の仮描画など) は [differences.md](differences.md) を参照。
