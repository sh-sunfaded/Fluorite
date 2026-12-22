# Fluorite

[English](README.en.md) | 日本語

GPU-accelerated terminal emulator written in Scala 3.9 LTS + Scala Native.

Fluorite は [alacritty](https://github.com/alacritty/alacritty) 0.17.0 との機能パリティを目標に作られた、Linux (X11 + Wayland) 向けの端末エミュレータです。既存の `alacritty.toml` をそのまま読みます。

## 概要

- **実装言語**: Scala 3.9 LTS + Scala Native 0.5.13。単一のネイティブバイナリで、Scala/JVM の実行時は不要
- **プラットフォーム (v0.1)**: Linux (X11 + Wayland)。macOS / Windows / BSD は v0.2 以降
- **現状**: v0.1.2。alacritty 0.17.0 を基準に、実機での検収を重ねている
- **ライセンス**: LGPL-3.0-only (全文は [LICENSE](LICENSE))

## 機能

機能の詳細は [docs/features.md](docs/features.md)、alacritty との違いと未対応の一覧は [docs/differences.md](docs/differences.md) にあります。

- **端末**: vte 相当の VT パーサ、スクロールバック、代替画面、全角・結合文字、OSC、マウス報告、kitty keyboard protocol
- **描画**: GLFW + EGL/OpenGL 3.3、フォントのフォールバックチェーン、背景の透過 (`[window] opacity`)
- **設定**: `alacritty.toml` 互換 (`--config-file` での明示指定も可)
- **入力**: alacritty 既定のキーバインド、vi モード、検索、ヒント、選択、クリップボード、Wayland の IME

## 導入

単一のネイティブバイナリ `fluorite-out` をビルドして置くと使えます。GLFW は同梱して静的リンクします。実行時にリンクする共有ライブラリは libc / libGL・EGL / libfreetype / libfontconfig / libgc (Boehm) で、Wayland / X11 のライブラリは起動時に読み込みます。

Nix でビルドしたバイナリは Nix store のライブラリを参照します。`nix-collect-garbage` の後や別の機械へ複製した場合は、起動できないことがあります。

```bash
nix develop path:. -c sbt nativeLink
install -m755 target/out/native*/scala-3.9.0/fluorite/fluorite-out ~/.local/bin/fluorite
```

### 必要なもの

- OpenGL 3.3 に対応した EGL 実装
- Linux (X11 または Wayland)

ビルドの詳細 (NixOS の事情、PGO、代替手順) は [docs/development.md](docs/development.md) にあります。

## 設定

Fluorite は alacritty.toml 互換の設定ファイルを読みます (自前の TOML パーサ)。次の位置をこの順に探します。

1. `~/.config/fluorite/fluorite.toml` (`$XDG_CONFIG_HOME`)
2. `~/.config/alacritty/alacritty.toml`
3. `~/.alacritty.toml`
4. `/etc/alacritty/alacritty.toml`

既存の `alacritty.toml` はそのまま読めます。`--config-file` で明示することもできます。未対応のセクション・キーは読み飛ばされ、起動時に `fluorite: warning:` の形式で stderr へ警告が出ます。設定の再読み込み (`live_config_reload`) には対応しないので、変更は再起動で反映します。

設定の詳細 (推奨の構成、`[ime]`) は [docs/configuration.md](docs/configuration.md) にあります。

## ドキュメント

- [doc
s/features.md](docs/features.md) - 機能の詳細
- [docs/configuration.md](docs/configuration.md) - 設定の詳細
- [docs/differences.md](docs/differences.md) - alacritty との違い・未対応
- [docs/development.md](docs/development.md) - ビルド・検証・内部構成・マイルストーン
- [README.en.md](README.en.md) - English README

## FAQ

**_alacritty と見た目が微妙に違うのですが?_**

グリフのラスタライズ (ヒンティング / アンチエイリアス) は alacritty と完全には一致しません。比較結果は `tools/parity-report.md` にあります。それ以外の描画 (下線の位置と太さ、カーソル、検索マッチの色) は alacritty 0.17.0 の式・既定に合わせています。

**_タブやペインの分割はありますか?_**

ありません。ウィンドウマネージャや端末マルチプレクサの仕事とする、alacritty と同じ方針です。

**_どれくらい速いのですか?_**

端末のベンチマークは用途次第です。`tools/parity.mjs --perf` の e2e 測定では alacritty の 1.0〜1.2 倍の時間に詰めてありますが、パーサ + グリッド単体 (`--bench`) は alacritty より遅いです。自分の使い方で測るのが一番確かです。

## ライセンス

LGPL-3.0-only です。全文は [LICENSE](LICENSE) にあります。
