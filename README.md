# Fluorite

GPU-accelerated terminal emulator written in Scala 3.9 LTS + Scala Native.

v0.1 のゴールは alacritty 0.17.0 との機能パリティ(完全再現)。設計書はプロジェクトの Canvas 側が正本。

- 実装言語: Scala 3.9 LTS + Scala Native 0.5.13
- ビルド: sbt 2.1.2 + sbt-scala-native 0.5.13、GC は Boehm
- 配布: 単一ネイティブバイナリ
- プラットフォーム(v0.1): Linux(X11 + Wayland)優先。macOS/Windows/BSD は v0.2 以降
- ライセンス: LGPL-3.0-only(全文は LICENSE)

## ビルド

開発・検証は NixOS(devhost)で行う。Boehm GC はシステムの bdwgc を必要とする(nixpkgs での属性名は `boehmgc`、ヘッダは `boehmgc.dev` 出力側。`libgc` という属性は無い)。

このリポジトリは SHA-256 object format の git repo のため、古い libgit2 を積む nix では plain の `nix develop` が `unknown object format 'sha256'` で失敗する。その場合は `path:` フレークで回避する:

```bash
nix develop path:. -c sbt nativeLink
```

`path:` を使わない場合の代替手順(nix shell + 環境変数。常駐 sbt サーバは起動時の環境を保持するため、まず `sbt shutdown` すること):

```bash
nix shell nixpkgs#sbt nixpkgs#jdk nixpkgs#clang nixpkgs#boehmgc nixpkgs#boehmgc.dev nixpkgs#nodejs -c bash -c '
  export CPATH="$(nix eval --raw nixpkgs#boehmgc.dev.outPath)/include${CPATH:+:$CPATH}"
  export LIBRARY_PATH="$(nix eval --raw nixpkgs#boehmgc.outPath)/lib${LIBRARY_PATH:+:$LIBRARY_PATH}"
  sbt nativeLink
'
```

成果物: `target/out/native*/scala-3.9.0/fluorite/fluorite-out`(build.sbt で withBaseName 済み)

M4 以降はレンダリング用に libGL / GLFW / FreeType / fontconfig も devShell に追加する。

## 動作確認

```bash
./target/out/native*/scala-3.9.0/fluorite/fluorite-out --selftest   # M2(VT パーサ)+ M1(PTY)とも PASS なら exit 0
./target/out/native*/scala-3.9.0/fluorite/fluorite-out             # 通常モード: PTY 上のシェルを中継
nix develop path:. -c node tools/check.mjs                           # 静易チェック: ALL OK
```

`--selftest` は次を順に実行し、両方 PASS のときだけ exit 0 で終わる(片方が落ちても残りは実行する)。

- M2: VT パーサのゴールデンテスト。vte 0.15 のテストスイートからの移植、alacritty のエスケープ一覧
  (https://alacritty.org/misc-alacritty-escapes.html)の全エントリの照合、状態遷移の追加ケース。
  各ケースを一括 / 1 バイトずつ / あらゆる 2 分割で流し、結果が同一であることも確認する
- M1: PTY 上でシェルを起動し、`echo FLUORITE_M1_OK` の出力を master から読めること

## 構成

- `fluorite.c` — @extern の C ブリッジ層(posix/termios、GL、GLFW、FreeType、fontconfig)。unsafe はここに閉じ込める
- `fluorite.core` — VT パーサ、グリッド、PTY、設定、入力解釈(純 Scala)
  - `Vt.scala` — VT パーサ(vte 0.15 相当の状態機械)と、パース結果を受け取る `TermHandler`(M3 で Grid が実装)
  - `VtSelfTest.scala` — M2 のゴールデンテスト(`--selftest` から実行)
- `fluorite.render` — GL レンダラ、グリフアトラス、シェーダ
- `fluorite.app` — ウィンドウ管理、イベントループ、CLI

## マイルストーン

M0 ビルド骨格 ✅ → M1 PTY+シェル起動 ✅ → M2 VT パーサ ✅ → M3 グリッド → M4 GL レンダラ+フォント → M5 設定/キーバインド → M6 入力/マウス/クリップボード → M7 検索/ヒント/vi モード → M8 sixel/同期出力/kitty kbd → M9 総合パリティ検収 → v0.1 リリース
