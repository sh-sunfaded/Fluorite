# 開発 (ビルド・検証・内部構成)

[README](../README.md) へ戻る。

## 概要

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

常駐 sbt サーバは起動時の環境を保持する。`flake.nix` を変更した後や取り込んだ後は、先に `nix develop path:. -c sbt shutdown` をする。古いサーバが残っていると `FLUORITE_RPATH` が読まれず、ビルドは成功しても Wayland で起動できないバイナリになる。`bash tools/check-runpath.sh <バイナリ>` が exit 0 なら、`RUNPATH` は足りている。

`path:` を使わない場合の代替手順(nix shell + 環境変数。常駐 sbt サーバは起動時の環境を保持するため、まず `sbt shutdown` すること):

```bash
nix shell nixpkgs#sbt nixpkgs#jdk nixpkgs#clang nixpkgs#boehmgc nixpkgs#boehmgc.dev nixpkgs#nodejs -c bash -c '
  export CPATH="$(nix eval --raw nixpkgs#boehmgc.dev.outPath)/include${CPATH:+:$CPATH}"
  export LIBRARY_PATH="$(nix eval --raw nixpkgs#boehmgc.outPath)/lib${LIBRARY_PATH:+:$LIBRARY_PATH}"
  sbt nativeLink
'
```

成果物: `target/out/native*/scala-3.9.0/fluorite/fluorite-out`(build.sbt で withBaseName 済み)

M12 から `c/`(simdutf をベンダリングした一括 UTF-8 デコーダ)を C++17 でビルドする。`nativeLink` の前に sbt が `clang++` で `target/c-objs/*.o` を作ってリンクするので、devShell の clang(clang++ を含む)が要る。`c/` を書き換えたら `sbt shutdown` してからビルドし直すこと。

M4 以降はレンダリング用に libGL / GLFW / FreeType / fontconfig も devShell に追加する。

PGO(プロファイルに基づく最適化)のビルドは opt-in。`nix develop path:. -c bash tools/pgo.sh` で `--bench` のプロファイルを取り、`target/pgo/fluorite-pgo` を作る。clang と同じメジャー版の `llvm-profdata` が要る(devShell には入れていないので、PATH か `LLVM_PROFDATA` で渡す)。既定のビルドは変わらない。

## GC の既定値と環境変数

Boehm GC の初期ヒープ 128 MiB・上限 1 GiB はビルドに埋め込んである(`build.sbt` の `GarbageCollectorConfig`。M12)。環境変数があればそちらが優先で、起動前に設定すれば変えられる。

```bash
export GC_INITIAL_HEAP_SIZE=64M      # 起動時に確保するヒープ(拡張のたびの GC を減らす)
export GC_MAXIMUM_HEAP_SIZE=1G       # ヒープの上限(暴走の保険)
export GC_FREE_SPACE_DIVISOR=3       # 既定 3。小さくすると回収の頻度が減る代わりにメモリが増える
export GC_MARKERS=1                  # マーキングのスレッドを増やさない(スレッドを作らない方針に合わせる)
```

M12 で `GC_FREE_SPACE_DIVISOR`(1 / 2 / 6)と `GC_MARKERS=1` を `--bench` で A/B したが、ばらつきの範囲内で有意な差は出なかった(DIVISOR=1 はメモリが約 90 MiB 増えるだけ)。そのため既定のままでよい。ヒープ設定を変えた時は `rm -rf target/out` してから再ビルドすること(Scala Native が GC の設定を埋め込んだ古い成果物を使い回すことがある)。

## 描画の間引き(M12)

PTY が出力を流し続けている間は、描画 + 転送の間隔を抑える(読み取りとパースは止めない)。間隔は直近フレームのコスト(描画 + swap)の EMA × 2 を 8ms(下限)〜 32ms(上限)で挟んだ値。未処理の出力が 1 MiB 以上たまっているときは下限まで弱める。出力が止まれば待たずに描く。EGL コンテキストで `EGL_*_swap_buffers_with_damage` があれば、変わった行だけを `eglSwapBuffersWithDamage` に渡す(`FLUORITE_NATIVE_CONTEXT=1` で GLX など既定のコンテキスト)。

値は M10 の `--bench` と `tools/parity.mjs --perf` で確かめること。

## 動作確認

```bash
./target/out/native*/scala-3.9.0/fluorite-selftest/fluorite-selftest   # nix develop path:. -c sbt selftest/nativeLink で作る。リリースの fluorite-out にはテストを入れない(`--selftest` は無効)。 M2(VT パーサ)+ M1(PTY)とも PASS なら exit 0
./target/out/native*/scala-3.9.0/fluorite/fluorite-out             # 通常モード: PTY 上のシェルを中継
nix develop path:. -c node tools/check.mjs                           # 静的チェック: ALL OK
```

selftest ビルドは M2 → … → M8 → M9 → M1 の順に実行し、全部 PASS のときだけ exit 0 で終わる(どれかが落ちても残りは実行する)。

- M2: VT パーサのゴールデンテスト。vte 0.15 のテストスイートからの移植、alacritty のエスケープ一覧
  (https://alacritty.org/misc-alacritty-escapes.html)の全エントリの照合、状態遷移の追加ケース。
  各ケースを一括 / 1 バイトずつ / あらゆる 2 分割で流し、結果が同一であることも確認する
- M3〜M8: グリッド / 描画 / 設定 / 入力 / 検索・vi・ヒント / DCS・同期出力・kitty の各テスト
- M9: `--dump` の決定論性、フォーカス報告、フォントサイズ変更、太字・斜体の face、カーソル点滅、`[env]` の子プロセスへの反映、OSC 8 のクリック
- M1: PTY 上でシェルを起動し、`echo FLUORITE_M1_OK` の出力を master から読めること

## 内部構成

- `fluorite.c` — @extern の C ブリッジ層(posix/termios、GL、GLFW、FreeType、fontconfig)。unsafe はここに閉じ込める
- `fluorite.core` — VT パーサ、グリッド、PTY、設定、入力解釈(純 Scala)
  - `Vt.scala` — VT パーサ(vte 0.15 相当の状態機械)と、パース結果を受け取る `TermHandler`(M3 で Grid が実装)
  - `VtSelfTest.scala` — M2 のゴールデンテスト(selftest ビルドで実行)
- `fluorite.render` — GL レンダラ、グリフアトラス、シェーダ
- `fluorite.app` — ウィンドウ管理、イベントループ、CLI

## マイルストーン

M0 ビルド骨格 ✅ → M1 PTY+シェル起動 ✅ → M2 VT パーサ ✅ → M3 グリッド ✅ → M4 GL レンダラ+フォント ✅ → M5 設定/キーバインド ✅ → M6 入力/マウス/クリップボード ✅ → M7 検索/ヒント/vi モード ✅ → M8 同期出力/kitty kbd(sixel は M11 で削除) ✅ → M9 総合パリティ検収 ✅ → M20 IME(Wayland) ✅ → M21 PRIMARY 選択・描画の一致・窓のタイトル ✅ → M22 背景の透過 ✅ → ドラッグ中の自動スクロール ✅

リリース: v0.1.0(タグ v0.1.0)→ v0.1.1(タグ v0.1.1、窓の identity・タイトル・黒帯の修正)→ v0.1.2(タグ v0.1.2、背景の透過とドラッグ中の自動スクロール)
