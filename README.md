# Fluorite

[English](README.en.md) | 日本語

Linux向けの端末エミュレータです。[Alacritty](https://github.com/alacritty/alacritty) 0.17.0と同じ使い勝手を目指していて、`alacritty.toml` をそのまま読み込めます。Scala 3とScala Nativeで書いた単一のバイナリで、JVMは要りません。

現在はv0.1.2です。X11とWaylandに対応しています。

## 主な機能

- GPU(OpenGL)による描画、背景の透過、フォントの自動補完
- 全角文字、結合文字、Waylandでの日本語入力
- viモード、検索、URLなどのヒント、クリップボード
- Alacrittyの既定のキー割り当て、kitty keyboard protocol

対応していない機能は[Alacrittyとの違い](docs/differences.md)にまとめています。

## インストール

OpenGL 3.3に対応したGPU環境とNixが必要です。

```bash
git clone https://github.com/sh-sunfaded/Fluorite
cd Fluorite
nix develop path:. -c sbt nativeLink
install -Dm755 target/out/native*/scala-3.9.0/fluorite/fluorite-out ~/.local/bin/fluorite
```

このバイナリはNixストアのライブラリを使います。`nix-collect-garbage` の後や、別のマシンにコピーした時は、起動しないことがあります。

## 設定

次の順に探し、最初に見つかったファイルを使います。`--config-file` で指定もできます。

1. `~/.config/fluorite/fluorite.toml`
2. `~/.config/alacritty/alacritty.toml`
3. `~/.alacritty.toml`
4. `/etc/alacritty/alacritty.toml`

未対応の項目は無視し、起動時に警告を出します。変更は再起動すると反映されます。

## よくある質問

**Alacrittyより速いですか?**
いいえ。自作の比較では、全体の処理時間はAlacrittyの1.0〜1.2倍でした。

**見た目が少し違います。**
文字の描き方(ヒンティングとアンチエイリアス)が、完全には一致しません。

**タブや画面分割はありますか?**
ありません。Alacrittyと同じく、ウィンドウマネージャーやtmuxなどに任せる方針です。

## ドキュメント

- [機能の詳細](docs/features.md)
- [設定の詳細](docs/configuration.md)
- [ビルドと開発](docs/development.md)

## ライセンス

[LGPL-3.0-only](LICENSE)
