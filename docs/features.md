# 機能の詳細

[README](../README.md) へ戻る。alacritty との違い・未対応の一覧は [differences.md](differences.md)。

## 端末

- vte 相当の VT パーサ (vte 0.15 相当の状態機械)
- グリッド: リング、スクロールバック、代替画面、リサイズの折り返し再配置、全角・結合文字
- DEC/xterm の主要なモード、bracketed paste、マウス報告 (SGR など)、フォーカス報告 (1004)
- OSC: タイトル・色・OSC 8 リンク・OSC 52 クリップボードなど、DECSCUSR
- 同期出力 (2026)、kitty keyboard protocol

## 描画

- GLFW + EGL/OpenGL 3.3
- FreeType + fontconfig (フォールバックチェーン、太字・斜体・太字斜体は別ファイルの face で描画)
- ダメージトラッキング、カーソルの形と点滅
- 背景の透過 (`[window] opacity`、M22)

## 設定

- alacritty.toml 互換 (自前の TOML パーサ)。import、`[env]`、colors、font、window、cursor、selection、keyboard/mouse bindings、hints
- `--config-file` で明示も可
- 詳細は [configuration.md](configuration.md)

## 入力

- alacritty 既定のキーバインド、vi モード
- 検索 (自前の Pike VM 正規表現)、ヒント
- 選択 (単語・行・ブロック・セマンティック)、クリップボード、PRIMARY 選択 (M21)
- OSC 8 リンクのクリックで開く
- 実行時のフォントサイズ変更 (Ctrl+= / Ctrl+- / Ctrl+0)
- Wayland の IME (`zwp_text_input_v3`、M20)。詳細は [differences.md](differences.md)
