# Fluorite

GPU-accelerated terminal emulator written in Scala 3.9 LTS + Scala Native.

v0.1.0 は alacritty 0.17.0 との機能パリティを目標にした最初のリリース。設計書はプロジェクトの Canvas 側が正本。

## 機能(v0.1.1)

- **端末**: vte 相当の VT パーサ、グリッド(リング、スクロールバック、代替画面、リサイズの折り返し再配置、全角・結合文字)、DEC/xterm の主要なモード、bracketed paste、マウス報告(SGR など)、フォーカス報告(1004)、OSC(タイトル・色・OSC 8 リンク・OSC 52 クリップボードなど)、DECSCUSR、同期出力(2026)、kitty keyboard protocol
- **描画**: GLFW + EGL/OpenGL 3.3、FreeType + fontconfig(フォールバックチェーン、太字・斜体・太字斜体は別ファイルの face で描画)、ダメージトラッキング、カーソルの形と点滅、背景の透過(`[window] opacity`、M22)
- **設定**: alacritty.toml 互換(自前の TOML パーサ。import、`[env]`、colors、font、window、cursor、selection、keyboard/mouse bindings、hints)。`--config-file` で明示も可
- **入力**: alacritty 既定のキーバインド、vi モード、検索(自前の Pike VM 正規表現)、ヒント、選択(単語・行・ブロック・セマンティック)、クリップボード、OSC 8 リンクのクリックで開く、実行時のフォントサイズ変更(Ctrl+= / Ctrl+- / Ctrl+0)
- **検証用**: selftest ビルド(M2〜M9 + M1、`sbt selftest/nativeLink` で別バイナリ `fluorite-selftest`)、`--dump`(画面の決定論的なテキストダンプ)、`--bench`(パーサの処理量)、`tools/parity.mjs`(alacritty との比較ハーネス)

## 配布

単一のネイティブバイナリ `fluorite-out`(`sbt nativeLink` の成果物。Scala/JVM の実行時は不要)。実行時にリンクする共有ライブラリは libc / libGL・EGL / libglfw / libfreetype / libfontconfig / libgc(Boehm)。バイナリを置いて実行するだけで動く(設定ファイルの探索は M5 の実装に従う。`--config-file` で明示も可)。

```bash
nix develop path:. -c sbt nativeLink
install -m755 target/out/native*/scala-3.9.0/fluorite/fluorite-out ~/.local/bin/fluorite
```

## IME の設定(Fluorite 独自)

```toml
[ime]
purpose = "normal"   # "normal"(既定)または "terminal"
```

IME へ知らせる入力欄の種類(`content_purpose`)。`terminal` にすると IME が端末と判断し、meltype のようにプロンプト行で英数をそのまま通す IME では日本語が入らなくなる。通常は既定の `normal` のままにする。

## 未対応・alacritty との違い(v0.1.1)

- **IME 入力(Wayland のみ対応)**: M20 で `zwp_text_input_v3` に対応した。fcitx5 などの preedit をカーソル位置に仮描画(下線、変換中の範囲は反転)し、確定文字列をシェルに送る。検索・ヒント・vi の入力行でも使える。X11 では未対応(確定済みの文字は従来どおり入る)。実機(niri + fcitx5 + meltype)で変換・確定を確認済み(`report-pr12-verification.md`)。`zwp_input_method_v2`(IME 側のプロトコル)は束ねない
- **PRIMARY 選択(対応、M21)**: マウスで選択を確定するとシステムの PRIMARY へ出し、中ボタン / Shift+Insert は他アプリの PRIMARY を貼る(取れない時は内部の primary、それも無ければ CLIPBOARD)。Wayland は `zwp_primary_selection_v1`、X11 は X の PRIMARY(UTF8_STRING / STRING、INCR は未対応)。vi の yank とヒントの Copy は CLIPBOARD のみ。選択だけで CLIPBOARD は書き換えない。OSC 52 の read 応答は無効のまま。実機(niri、foot、XWayland)で確認済み(`report-m21-trackA.md`)。未確認: GTK アプリ(gnome-text-editor)への中ボタン貼り付け(GTK の `gtk-enable-primary-paste` の可能性)、Wayland から X11 アプリへの方向
- **太字の合成(する、M21)**: 太字の face が無いフォント(やフォールバックのグリフ)では、通常の face のグリフを右へ 1px 膨張させて太字にする。alacritty は合成しない(Fluorite 独自)。太字で色だけ明るくする設定は別。実機で alacritty と同じ画素数になることを確認済み(`report-m21-trackB-verify.md`)
- **窓のタイトルと識別子(M21)**: OSC 0 / 2 のタイトルを窓に反映する(制御文字は除く。空のときは `-T` / `[window] title`、既定 `Fluorite` に戻る。alacritty は空をそのままタイトルにする)。`[window] dynamic_title = false` で無効にできる(既定 true)。Wayland の app_id と X11 の WM_CLASS は `Fluorite` に固定で、タイトルを変えても変わらない。alacritty の `Alacritty` を前提にしたウィンドウルールは書き換えが要る
- **背景の透過(`[window] opacity`、M22)**: 0.0〜1.0(既定 1.0。範囲外は警告して丸める)。透けるのは既定背景だけで、SGR で変えた色付き背景・選択範囲・カーソル・文字は不透明のまま(alacritty と同じ)。`colors.transparent_background_colors` は未実装で、読み飛ばす(alacritty との差)。1.0 未満のときだけ透過のフレームバッファを要求する。1.0 では描画結果は従来と同じ
- **OSC 8 のクリック**: 修飾キーなしの左クリックで開く(alacritty は hints の設定に従う)。アプリがマウス報告を要求している時は、アプリに渡す
- **フォントサイズ変更**: ウィンドウの大きさは変えず、桁数と行数を求め直して折り返し再配置する
- **処理量**: M12 までの最適化で、`tools/parity.mjs --perf` の e2e は alacritty の 1.0〜1.2 倍まで詰めた(`node tools/parity.mjs --perf` で測れる)。パーサ + グリッド単体(`--bench`)は alacritty より遅い
- **描画の差**: グリフのラスタライズ(ヒンティング/アンチエイリアス)が alacritty と完全には一致しない。比較結果は `tools/parity-report.md`。非フォーカス時の中空カーソル(`cursor.unfocused_hollow`)、下線の位置、下線・ビームのカーソルの太さ(セル幅 × `cursor.thickness`)、検索マッチの色は M21 で alacritty 0.17.0 の式・既定に合わせた(`report-m21-trackB.md`、実機の検収は `report-m21-trackB-verify.md` と `report-m21-trackB-underline-verify.md`)。ヒントの出し方(alacritty は 1 文字のラベル、Fluorite は URL 全体の着色と候補バー)など、合わせていない差もある
- 画像系(sixel / kitty graphics / OSC 1337)は alacritty 0.17.0 が未対応のため実装しない(DCS は記録して無視)。kitty keyboard の修飾キー単独イベントは未対応
- macOS / Windows / BSD は v0.2 以降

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

### 描画の間引き(M12)

PTY が出力を流し続けている間は、描画 + 転送の間隔を抑える(読み取りとパースは止めない)。間隔は直近フレームのコスト(描画 + swap)の EMA × 2 を 8ms(下限)〜 32ms(上限)で挟んだ値。未処理の出力が 1 MiB 以上たまっているときは下限まで弱める。出力が止まれば待たずに描く。EGL コンテキストで `EGL_*_swap_buffers_with_damage` があれば、変わった行だけを `eglSwapBuffersWithDamage` に渡す(`FLUORITE_NATIVE_CONTEXT=1` で GLX など既定のコンテキスト)。

値は M10 の `--bench` と `tools/parity.mjs --perf` で確かめること。

## 動作確認

```bash
./target/out/native*/scala-3.9.0/fluorite-selftest/fluorite-selftest   # nix develop path:. -c sbt selftest/nativeLink で作る。リリースの fluorite-out にはテストを入れない(`--selftest` は無効)。 M2(VT パーサ)+ M1(PTY)とも PASS なら exit 0
./target/out/native*/scala-3.9.0/fluorite/fluorite-out             # 通常モード: PTY 上のシェルを中継
nix develop path:. -c node tools/check.mjs                           # 静易チェック: ALL OK
```

selftest ビルドは M2 → … → M8 → M9 → M1 の順に実行し、全部 PASS のときだけ exit 0 で終わる(どれかが落ちても残りは実行する)。

- M2: VT パーサのゴールデンテスト。vte 0.15 のテストスイートからの移植、alacritty のエスケープ一覧
  (https://alacritty.org/misc-alacritty-escapes.html)の全エントリの照合、状態遷移の追加ケース。
  各ケースを一括 / 1 バイトずつ / あらゆる 2 分割で流し、結果が同一であることも確認する
- M3〜M8: グリッド / 描画 / 設定 / 入力 / 検索・vi・ヒント / DCS・同期出力・kitty の各テスト
- M9: `--dump` の決定論性、フォーカス報告、フォントサイズ変更、太字・斜体の face、カーソル点滅、`[env]` の子プロセスへの反映、OSC 8 のクリック
- M1: PTY 上でシェルを起動し、`echo FLUORITE_M1_OK` の出力を master から読めること

## 構成

- `fluorite.c` — @extern の C ブリッジ層(posix/termios、GL、GLFW、FreeType、fontconfig)。unsafe はここに閉じ込める
- `fluorite.core` — VT パーサ、グリッド、PTY、設定、入力解釈(純 Scala)
  - `Vt.scala` — VT パーサ(vte 0.15 相当の状態機械)と、パース結果を受け取る `TermHandler`(M3 で Grid が実装)
  - `VtSelfTest.scala` — M2 のゴールデンテスト(selftest ビルドで実行)
- `fluorite.render` — GL レンダラ、グリフアトラス、シェーダ
- `fluorite.app` — ウィンドウ管理、イベントループ、CLI

## マイルストーン

M0 ビルド骨格 ✅ → M1 PTY+シェル起動 ✅ → M2 VT パーサ ✅ → M3 グリッド ✅ → M4 GL レンダラ+フォント ✅ → M5 設定/キーバインド ✅ → M6 入力/マウス/クリップボード ✅ → M7 検索/ヒント/vi モード ✅ → M8 同期出力/kitty kbd(sixel は M11 で削除) ✅ → M9 総合パリティ検収 ✅ → M20 IME(Wayland) ✅ → M21 PRIMARY 選択・描画の一致・窓のタイトル ✅ → M22 背景の透過 ✅ → v0.1 リリース(タグは未作成)
