# Fluorite

GPU-accelerated terminal emulator written in Scala 3.9 LTS + Scala Native.

v0.1 のゴールは alacritty 0.17.0 との機能パリティ(完全再現)。設計書はプロジェクトの Canvas 側が正本。

- 実装言語: Scala 3.9 LTS + Scala Native 0.5.13
- ビルド: sbt 2.1.2 + sbt-scala-native 0.5.13、GC は Boehm
- 配布: 単一ネイティブバイナリ
- プラットフォーム(v0.1): Linux(X11 + Wayland)優先。macOS/Windows/BSD は v0.2 以降
- ライセンス: LGPL-3.0-only(全文は LICENSE)

## ビルド

<<<<<<< Updated upstream
開発・検証は NixOS(devhost)の devShell で行う(Boehm GC はシステムの boehmgc のヘッダ/ライブラリを必要とするため):

```bash
nix develop -c sbt nativeLink
```

成果物: `target/out/native*/scala-3.9.0/fluorite/fluorite-out`
=======
開発・検証は NixOS(devhost)で行う。Boehm GC はシステムの bdwgc を必要とする。nixpkgs でのパッケージ名は `boehmgc`(ヘッダは `boehmgc.dev` 出力側)で、`libgc` という属性は無い。

```bash
# 依存: sbt, jdk, clang, boehmgc (+ .dev)  (M4 以降は libGL/GLFW/FreeType/fontconfig も追加)
nix shell nixpkgs#sbt nixpkgs#jdk nixpkgs#clang nixpkgs#boehmgc nixpkgs#boehmgc.dev -c bash -c '
INC=$(nix eval --raw nixpkgs#boehmgc.dev.outPath)/include
LIB=$(nix eval --raw nixpkgs#boehmgc.outPath)/lib
sbt "set Compile / nativeConfig ~= (c => c.withCompileOptions(c.compileOptions ++ Seq(\"-I$INC\")).withLinkingOptions(c.linkingOptions ++ Seq(\"-L$LIB\", \"-Wl,-rpath,$LIB\")))" ";nativeLink"'
```

include/lib パスを sbt の `set` で渡しているのは、既に起動済みの sbt サーバがあると `CPATH` / `LIBRARY_PATH` 等の環境変数が反映されず `gc/gc.h not found` になるため。サーバを停止した状態(`sbt shutdown`)から起動するなら、`CPATH` と `LIBRARY_PATH` を export して `sbt nativeLink` でも通る。

成果物: `target/out/native0.5/scala-3.9.0/fluorite/fluorite` (単一ネイティブバイナリ)。実行して `fluorite 0.1.0-SNAPSHOT (M0 skeleton) pid=...` のバナーが出れば OK。
>>>>>>> Stashed changes

devShell(flake.nix)には sbt / jdk / clang / boehmgc / boehmgc.dev / nodejs が入り、
boehmgc の include/lib は NIX_CFLAGS_COMPILE / NIX_LDFLAGS 経由で clang に渡る。

注意: 常駐している sbt サーバは起動時の環境変数を保持するため、環境を変えた後に gc/gc.h not found で失敗したら、まず sbt shutdown を実行してからやり直すこと。

M4 以降はレンダリング用に libGL / GLFW / FreeType / fontconfig も devShell に追加する。

## 動作確認

```bash
./target/out/native*/scala-3.9.0/fluorite/fluorite-out --selftest   # PASS なら M1 OK
./target/out/native*/scala-3.9.0/fluorite/fluorite-out             # 通常モード: PTY 上のシェルを中継
node tools/check.mjs                                                # 静易チェック: ALL OK
```

--selftest は PTY 上でシェルを起動し、`echo FLUORITE_M1_OK` のマーカーを読めたら PASS・exit 0 で終わる。

## 構成

- `fluorite.c` — @extern の C ブリッジ層(posix/termios、GL、GLFW、FreeType、fontconfig)。unsafe はここに閉じ込める
- `fluorite.core` — VT パーサ、グリッド、PTY、設定、入力解釈(純 Scala)
- `fluorite.render` — GL レンダラ、グリフアトラス、シェーダ
- `fluorite.app` — ウィンドウ管理、イベントループ、CLI

## マイルストーン

M0 ビルド骨格 → M1 PTY+シェル起動 → M2 VT パーサ → M3 グリッド → M4 GL レンダラ+フォント → M5 設定/キーバインド → M6 入力/マウス/クリップボード → M7 検索/ヒント/vi モード → M8 sixel/同期出力/kitty kbd → M9 総合パリティ検収 → v0.1 リリース
