# Fluorite

GPU-accelerated terminal emulator written in Scala 3.9 LTS + Scala Native.

v0.1 のゴールは alacritty 0.17.0 との機能パリティ(完全再現)。設計書はプロジェクトの Canvas 側が正本。

- 実装言語: Scala 3.9 LTS + Scala Native 0.5.13
- ビルド: sbt 2.1.2 + sbt-scala-native 0.5.13、GC は Boehm
- 配布: 単一ネイティブバイナリ
- プラットフォーム(v0.1): Linux(X11 + Wayland)優先。macOS/Windows/BSD は v0.2 以降
- ライセンス: LGPL-3.0-only(全文は LICENSE)

## ビルド

開発・検証は NixOS(devhost)で行う。Boehm GC はシステムの libgc(bdwgc)を必要とする。

```bash
# 依存: sbt, jdk, clang, libgc (M4 以降は libGL/GLFW/FreeType/fontconfig も追加)
nix shell nixpkgs#sbt nixpkgs#jdk nixpkgs#clang nixpkgs#libgc -c sbt nativeLink
```

成果物: `target/scala-3.9.0/fluorite-out` (単一ネイティブバイナリ)。実行してバナーが出れば OK。

静易チェック(どこでも動く): `node tools/check.mjs`

## 構成

- `fluorite.c` — @extern の C ブリッジ層(posix/termios、GL、GLFW、FreeType、fontconfig)。unsafe はここに閉じ込める
- `fluorite.core` — VT パーサ、グリッド、PTY、設定、入力解釈(純 Scala)
- `fluorite.render` — GL レンダラ、グリフアトラス、シェーダ
- `fluorite.app` — ウィンドウ管理、イベントループ、CLI

## マイルストーン

M0 ビルド骨格 → M1 PTY+シェル起動 → M2 VT パーサ → M3 グリッド → M4 GL レンダラ+フォント → M5 設定/キーバインド → M6 入力/マウス/クリップボード → M7 検索/ヒント/vi モード → M8 sixel/同期出力/kitty kbd → M9 総合パリティ検収 → v0.1 リリース
