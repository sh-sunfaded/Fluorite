# 逐次レポート: nativeLink 失敗の調査と復旧

日付: 2026-12-11 / 対象: `~/IdeaProjects/Fluorite`

## 結果サマリ

| 項目 | 結果 |
|---|---|
| `sbt nativeLink` | 成功(`[success]`、リンク: `pthread, dl, m, gc`) |
| バナー確認 | `fluorite 0.1.0-SNAPSHOT (M0 skeleton) pid=946839`(exit 0) |
| `node tools/check.mjs` | `ALL OK`(exit 0) |
| リポジトリのファイル変更 | なし(本レポートの追加のみ) |

## 時系列

### 1. 指示どおり `nixpkgs#libgc` で nativeLink を実行 → 失敗
```
error: flake 'flake:nixpkgs' does not provide attribute 'packages.x86_64-linux.libgc' ...
```
- 原因: nixpkgs に `libgc` という属性は無い。パッケージ名は **`boehmgc`**(ヘッダは `boehmgc.dev` 出力)。
- README(コミット 7a8c058)の `nixpkgs#libgc` も同じ誤り。

### 2. `boehmgc` + `boehmgc.dev` に変更し、`CPATH` / `LIBRARY_PATH` を export → 同じ `gc/gc.h not found`
- 単体で clang に `CPATH` を与えると `gc/gc.h` は解決できることを確認(ヘッダ自体は存在)。
- `sbt --no-server` でも結果は同じ。

### 3. 原因特定: 既存の sbt サーバを再利用していた
- 今セッション開始前(21:47)から sbt サーバ(pid 846642)が常駐。
- `sbt` 呼び出しはこのサーバに接続するため、こちらで設定した環境変数が反映されない(同プロセスの environ に `CPATH` 無しを確認)。
- 自分が起動したプロセスではないため、kill はしていない。

### 4. 回避: セッション限定の `set` でパスを渡す → 成功
```
sbt "set Compile / nativeConfig ~= (c => c.withCompileOptions(c.compileOptions ++ Seq(\"-I$INC\")).withLinkingOptions(c.linkingOptions ++ Seq(\"-L$LIB\", \"-Wl,-rpath,$LIB\")))" ";nativeLink"
```
- `INC` = `boehmgc.dev` の `include`、`LIB` = `boehmgc` の `lib`。
- 最初の試行は `set` と `nativeLink` を1引数にしたため構文エラー → 引数を分けて解決。

### 5. 検証
- 指定の `./target/scala-3.9.0/fluorite-out` は存在しない。実際の出力先は
  `target/out/native0.5/scala-3.9.0/fluorite/fluorite`。
- 実行結果: `fluorite 0.1.0-SNAPSHOT (M0 skeleton) pid=946839`、exit 0。
- `nix shell nixpkgs#nodejs -c node tools/check.mjs` → `ALL OK`。

## 未対応(要判断)

> M2 時点の状況: 1・2 は README 修正済み(成果物は `fluorite-out`、`build.sbt` の `withBaseName` で出力)、3 は `flake.nix` の devShell が追加され、`nix develop path:. -c ...` で解決済み、4 は M1 の `sbt shutdown` で停止済み。

1. README の `nixpkgs#libgc` を `nixpkgs#boehmgc nixpkgs#boehmgc.dev` に修正。
2. README の出力パス記載を実際のパスに合わせるか、`build.sbt` で `target/scala-3.9.0/fluorite-out` に出力する。
3. パスの恒久化(`build.sbt` か `flake.nix` の devShell)。既存 sbt サーバが古い環境を保持する問題の回避にもなる。
4. 常駐 sbt サーバ(pid 846642)は未停止。必要ならユーザー側で `sbt shutdown` 等を実行。

---

# M1 実装(PTY + シェル起動)

## 結果サマリ

| 項目 | 結果 |
|---|---|
| `--selftest` | `PASS: saw FLUORITE_M1_OK (captured 171 bytes)`、exit 0(3回連続) |
| 通常モード(パイプ) | `echo hi \| fluorite` で hi がシェルに届く / `echo FLUORITE_PIPE_OK` の実行出力を確認 |
| 通常モード(実 tty) | Python pty 経由で raw モード・入出力・`exit` 終了(コード 0)を確認 |
| ビルド | `-Werror` のまま警告ゼロ |
| `node tools/check.mjs` | `ALL OK` |
| 後始末 | 子プロセスの残りなし |
| unsafe の範囲 | `fluorite.c` 以外に `scalanative` import / `@extern` / スレッド生成なし |
| git | 変更は作業ツリーのみ。コミット・push なし |

## 変更ファイル
- `fluorite/c/Posix.scala`: extern 追加(posix_openpt, grantpt, unlockpt, ptsname_r, fork, setsid, execve, waitpid, kill, _exit, open, dup2, ioctl, poll, isatty, tcgetattr, tcsetattr, cfmakeraw)。read/write の戻り値を `CSSize` に変更
- `fluorite/c/PtyC.scala`(新規): 安全なラッパ。公開 API は Int/String/Array[Byte] のみ
- `fluorite/core/Pty.scala`: 本実装(open/read/write/poll/resize/tryReap/waitExit/terminate/close)
- `fluorite/app/Main.scala`: `--selftest` と簡易中継ループ(単スレッド・poll)

## 指示と異なった点・判明事項
1. `nix develop` は使えない(リポジトリに `flake.nix` が無い)。以前通った `nix shell ... boehmgc boehmgc.dev` + `CPATH`/`LIBRARY_PATH` で代替。`sbt shutdown` は実行済み。
2. 成果物名は `fluorite-out` ではなく `fluorite`(`target/out/native0.5/scala-3.9.0/fluorite/fluorite`)。
3. `TIOCSWINSZ` は `0x5414`(指示の `0x5413` は `TIOCGWINSZ`)。C ヘッダで実測。他の定数は指示どおり。
4. `ioctl` の request 型 `CUnsignedLongInt` は `ULong` ではなく `USize` 系のため `.toUSize` を使用。
5. マーカー判定: tty のエコーに `echo FLUORITE_M1_OK` が含まれるため、直前が CR または LF の出現のみをマーカーとみなす(bash は `ESC[?2004l` の後に CR だけでマーカーを出す)。
6. stdin EOF 後の Ctrl-D は 1 回だと実行中コマンドに消費されシェルが終了しない(3秒後 SIGHUP、exit=129)。終了するまで 200ms ごとに再送する方式に変更。以後 0.24 秒で終了。
7. 通常モードのバナーは stderr(stdout は中継専用)。

## 事故の記録
`sbt shutdown` 後に残っていた sbt プロセス(pid 959214)を自分が起動したものと思い込み、cwd を確認する前に kill した。実際は `/home/user/Mikoto` の sbt サーバで、別プロジェクトのものだった。
- 現在は pid 1017086 が `~/Mikoto` のサーバとして動いている(誰かが再起動。自分ではない)。
- 影響: そのサーバに接続していた IDE / 別セッションがあれば切断された可能性がある。データ損失は確認していない。
- 対策: 今後は cwd を確認してから kill する。

## 未対応・次の候補
- `flake.nix`(devShell)の追加。`nix develop` を前提にした手順が使えるようになる。
- README に `--selftest` の説明を追加。
- 通常モードのウィンドウサイズ追従(SIGWINCH / TIOCGWINSZ)は未実装(80x24 固定)。

---

# M2 実装(VT パーサ)

## 結果サマリ

| 項目 | 結果 |
|---|---|
| `--selftest` | M2・M1 とも PASS、exit 0(3回連続) |
| M2 テスト | 304 ケース(vte=34, alacritty-ESC=18, CSI=187, OSC=38, DCS=2, extra=25)、3733 feeds |
| エスケープ一覧の照合 | 73/73 エントリ(テスト内で機械的に確認) |
| `node tools/check.mjs` | `ALL OK` |
| ビルド | `nix develop path:. -c sbt nativeLink` で成功。Scala コードは警告ゼロ |
| ルール | `fluorite.c` 以外に `scalanative` / `@extern` / スレッド生成なし。M1 のコードは無変更 |
| git | `git pull` は Already up to date(177fefd)。変更は作業ツリーのみ。コミット・push なし |

selftest 出力全文:
```
INFO: M2 alacritty escape list: 73/73 entries covered
PASS: M2 vt parser: 304 cases (vte=34, alacritty-ESC=18, alacritty-CSI=187, alacritty-OSC=38, alacritty-DCS=2, extra=25), 3733 feeds (whole / byte-wise / every 2-way split)
PASS: saw FLUORITE_M1_OK (captured 171 bytes)
exit=0
```

## 変更ファイル
- `fluorite/core/Vt.scala`: 本実装。状態機械 `VtParser`、パラメータ列 `Params`(最大 32、サブパラメータ込み、値は 65535 に飽和)、ハンドラ `TermHandler`(全メソッド空実装の trait)
- `fluorite/core/VtSelfTest.scala`(新規): 記録ハンドラ + 304 ケース + エスケープ一覧の照合 + is_idle / advanceUntilTerminated
- `fluorite/app/Main.scala`: `--selftest` を M2 → M1 の順に実行(片方が落ちても残りは実行)。M1 の本体は `ptySelftest` に改名しただけ

## 実装方針
- 基準は vte 0.15 のソース(`lib.rs`)。状態遷移・境界条件を同じにした
  - 状態: Ground / Escape / EscapeIntermediate / CsiEntry・Param・Intermediate・Ignore / DcsEntry・Param・Intermediate・Passthrough・Ignore / OscString / SosPmApcString(SOS・PM・APC は 1 状態で、ST まで読み捨てる)
  - private marker(`<=>?`)は intermediates に入る(例: `CSI ? 1049 h` → `"?"`)
  - OSC は BEL と ESC `\` で終端。`bellTerminated` で区別し、ESC `\` の場合は OSC の後に `escDispatch('\\')` も届く
  - Ground は UTF-8 をデコード。孤立した 0x80〜0x9F と U+0080〜U+009F は `execute`、不正列は U+FFFD。8bit C1 での CSI/OSC/DCS 開始はしない(vte と同じ)
- UTF-8 は 1 バイトずつ処理する自前デコーダ(オーバーロング・サロゲート・範囲外を拒否)。チャンク境界に依存しない

## 指示との違い
1. `print` / `execute` の引数は `Int`。Scala の `Char` は 16bit で U+10000 以上を表せず、`Byte` は C1 が負数になるため
2. OSC のバッファは 1 MiB 上限(vte の std 版は無制限)
3. 成果物名は `fluorite-out`(最新の `build.sbt` が `withBaseName("fluorite-out")`)
4. SOS/PM/APC 専用の通知は無い(vte と同じ。必要になった時点で拡張)
5. ビルドログに `_FORTIFY_SOURCE` の C 警告が出る。nix devShell の hardening フラグによるもので、Scala Native 同梱の C ソースにだけ出る。Scala コードの警告ではない

## 途中の失敗と対処
- 最初に古い `fluorite`(M1 時点の成果物)を実行して M2 の行が出ず混乱した。新しい成果物は `fluorite-out`
- 追加テスト 2 件の期待値が誤っていた(`C0 80`、`ED A0 80`)。vte は孤立した 0x80〜0x9F を `execute` にする。パーサの出力は正しく、期待値を直した

## エスケープ一覧との照合
ページの実エントリ 73 件をテスト内に列挙し、各エントリに対応する dispatch がケースに含まれることを毎回確認する(結果 73/73)。ページと私の一覧の差分は、注記行 `CSI ? 2026 h/l is used instead` のみ。

| 区分 | 件数 | 結果 |
|---|---|---|
| ESC | 14 | 対応済み(`ESC ( ) * +` は文字集合 B と 0) |
| CSI | 44 | 対応済み(`h/l` は一覧の全モード、`m` は 0〜9, 21〜25, 27〜49, 58, 59, 90〜97, 100〜107 を個別に確認) |
| OSC | 14 | 対応済み(BEL 終端と ST 終端の両方) |
| DCS | 1 | 対応済み(`DCS = s` を hook / unhook として通知) |

一覧が「拒否」する項目(OSC 1、`CSI m` 11〜19 / 51〜55、`CSI t` 1〜13, 15, 19〜21, 24、`DCS = s`)は、パーサ層では vte と同様にどれも dispatch する。意味層で無視するのは M3 以降の Grid の仕事で、パーサに意図的非対応は無い。

## 未対応・次の候補
- M3: Grid が `TermHandler` を実装し、dispatch を意味に変換する(拒否項目の無視もここ)
- 通常モードのウィンドウサイズ追従(SIGWINCH / TIOCGWINSZ)は未実装(80x24 固定)

---

# M3: グリッド / スクロールバック(`fluorite.core.Grid`)

## 実装したこと(作業ツリーのみ。コミット・push は未実施)
| ファイル | 内容 |
|---|---|
| `core/Grid.scala`(置換) | M2 の `TermHandler` を実装する意味層。カーソル移動、消去・挿入・削除、スクロールリージョン、モード、SGR、OSC、DSR/DA/DECRQM 応答 |
| `core/Screen.scala`(新規) | セル配列(SoA)+ リングバッファ。`CellFlags` / `Color` / `Cursor` / `Screen` |
| `core/CharWidth.scala`(新規) | コードポイントの表示幅(-1 制御, 0 結合, 1, 2 全角)。範囲表の二分探索 |
| `core/GridSelfTest.scala`(新規) | M3 テスト 221 ケース |
| `app/Main.scala`(最小変更) | `--selftest` を M2 → M3 → M1 の順に実行。片方が落ちても残りは実行 |

- セル: コードポイント(Int)、幅フラグ(Wide / WideSpacer / LeadingSpacer)、fg / bg(既定 / 256 / TrueColor)、属性ビット、下線色、ハイパーリンク id、行末の折り返しフラグ。
- スクロールバック: リング 1 本(画面 + 履歴)。上限は `Grid.DefaultScrollback = 10000` 行。`regTop == 0` のスクロールはリングを進めるだけで行コピーしない。代替画面は履歴なし。
- カーソル: CUP/HVP/VPA/HPA/CHA/CUU/CUD/CUF/CUB/CNL/CPL/HPR/VPR、CR/LF/IND/NEL/RI、HTS/TBC/HT/CHT/CBT、DECSC/DECRC(`ESC 7/8`, `CSI s/u`)。
- モード: DECOM, DECAWM, IRM, LNM, DECTCEM, DECCKM, DECCOLM(桁数は変えず消去とホーム)。1049/47/1047、2004、マウス 1000/1002/1003/1005/1006、1004、1007、1042、2026 は状態を記録するだけ。
- 編集: ED 0-3, EL 0-2, ECH, ICH, DCH, IL, DL, SU, SD, DECSTBM(カーソル拘束込み)。消去セルは現在の bg(BCE)。全角の片割れが残らないよう `sanitizeRow` で整える。
- SGR: 16 / 256 / TrueColor(`;` 形式と `:` 形式)、bold/dim/italic/下線 5 種/blink/inverse/hidden/strike を属性ビットで保持、個別解除と 0 リセット、58/59 の下線色。
- OSC: 0/2 タイトル、4 / 10-12 のパレットと動的色(`?` 問い合わせへ応答)、104/110-112 リセット、7 cwd、8 ハイパーリンク、50 カーソル形状、52 クリップボード(記録)。OSC 1 は無視。
- 応答は `Grid.onReply` に渡す(M1 の PTY 書き込みとはまだ繋いでいない)。DSR 5/6、DA1/DA2、DECRQM、`CSI 18 t`、kitty キーボード問い合わせ。
- `CSI t` の 1-13/15/19-21/24、`CSI m` の 11-19/51-55、`DCS = s`(記録のみ)など alacritty が拒否するものは、意味層では無視。

## テスト結果(実測)
```
INFO: M2 alacritty escape list: 73/73 entries covered
PASS: M2 vt parser: 304 cases (...3733 feeds...)
PASS: M3 grid: 221 cases
PASS: saw FLUORITE_M1_OK (captured 171 bytes)
```
終了コード 0。`node tools/check.mjs` は `ALL OK`。

M3 の 221 ケースの内訳: 出力・折り返し・制御文字、カーソル移動、消去・編集、スクロールリージョン、スクロールバック(1 万行超の出力とリング周回)、全角、SGR、モード・代替画面、応答、OSC、ファズ(ランダムバイト列とランダムなエスケープ列を各種サイズで流し、カーソル範囲・リージョン・履歴上限・全角ペアの不変条件を毎回検査。さらにチャンク分割しても結果が同じことを確認)。

## 制約の確認
- `unsafe` / `scalanative` / `@extern` は `fluorite.c` 内のみ(grep で確認。他はコメント中の語のみ)。
- スレッドは作っていない。Scala の警告は 0(`-Werror`)。ビルドログの `_FORTIFY_SOURCE` は Scala Native 同梱 C ソースへの nix hardening の警告で、Scala コードのものではない。
- M1 / M2 のコードは変更していない(`Main.scala` に M3 の呼び出しを足しただけ)。
- **`git commit` / `git push` は実行していない。** 変更は作業ツリーにある(`M Main.scala`, `M Grid.scala`, 新規 `CharWidth.scala` / `Screen.scala` / `GridSelfTest.scala`)。

## 実装中に直した不具合
- 桁数 1 の端末で全角文字を書くと、スペーサ位置が範囲外になる(ファズが検出)。幅が桁数を超える文字は書かないようにした。
- TBC 0 のテスト期待値が逆だった(停止位置を消すのが正しい)。テスト側を修正。

## alacritty との意図的な違い
1. ED 2 は履歴へ積まず単に消す(xterm 流。alacritty は非空行を履歴へ送る)
2. LNM(モード 20)を実装(alacritty は LF を常に `linefeed` として扱う)
3. DECOM 中の CUU/CUD はリージョン内クランプ(alacritty は二重オフセットの癖がある)
4. 幅 0 の文字(結合文字など)は捨てる(alacritty は前のセルに付加)
5. 47 / 1047 を実装(alacritty は無視)
6. HT はセルにタブ文字を書かない
7. 文字幅表は近似(完全な unicode-width ではない)
8. リサイズ / reflow は未実装

## 未対応・次の候補
- リサイズと reflow、`Grid.onReply` の PTY への接続、幅 0 文字の結合表示、完全な文字幅表

---

# M4: GL レンダラ + フォント

## 実装したこと(作業ツリーのみ。コミット・push は未実施)
| ファイル | 内容 |
|---|---|
| `flake.nix`(変更) | devShell に `libGL` `libglvnd.dev` `mesa` `glfw` `freetype` `fontconfig` `dejavu_fonts` を追加。`LIBRARY_PATH` / `CPATH` / `LD_LIBRARY_PATH` / `__EGL_VENDOR_LIBRARY_DIRS` / `FLUORITE_TEST_FONT` を設定 |
| `build.sbt`(変更) | `linkingOptions` に `-lglfw -lEGL -lGL -lfreetype -lfontconfig` を追加 |
| `c/GlC.scala` | GL 3.3 core の extern(約 55 関数)+ Int/Float/String/Array だけの安全ラッパ |
| `c/EglC.scala` | EGL オフスクリーン(surfaceless → pbuffer の順に試す)。selftest 用 |
| `c/GlfwC.scala` | GLFW(init / window / swap / poll / key・char・error コールバック) |
| `c/FreeTypeC.scala` | FreeType(face のオープン、サイズ設定、グリフのロードとビットマップ取得。x86_64 の構造体レイアウトを直読み) |
| `c/FontconfigC.scala` | fontconfig(`monospace` の解決、近い順のフォールバック一覧) |
| `render/Gl.scala` | `GlC` のファサード + シェーダのビルドと GL エラー確認 |
| `render/Font.scala` | フォント解決、ピクセルサイズ指定、フォールバックチェーン、セル寸法、豆腐(欠落グリフの枠) |
| `render/GlyphAtlas.scala` | R8 アトラス。1 グリフ 1 スロット + パディング。LRU(`LinkedHashMap`)で追い出し。使用中スロットを上書きする前にバッチを描き切る |
| `render/Shader.scala` | 埋め込みシェーダ(背景・グリフ・装飾を 1 本で描く)と頂点バッファ |
| `render/Damage.scala` | ダメージトラッキング(GL 非依存)。セル・カーソル・パレットの差分から dirty 行を求める |
| `render/Renderer.scala`(置換) | FBO に dirty 行だけ描き、`present` でウィンドウへ blit。背景 → グリフ → 装飾の順。カーソル 3 形状、下線 5 種、打ち消し線、dim、inverse、hidden |
| `render/RenderSelfTest.scala` | M4 テスト 83 ケース |
| `app/Gui.scala` | GLFW ウィンドウ(800x600)+ 単スレッドのイベントループ(PTY を最大 16ms poll → VtParser → Grid → Renderer)。ESC で終了。キー入力は Enter / Backspace / Tab / 矢印 / 文字を PTY へ |
| `app/Main.scala`(最小変更) | `--selftest` を M2 → M3 → M4 → M1 の順に実行。引数なしはウィンドウ、`--relay` は旧中継、`--smoke` は 30 ループで終了 |

## テスト結果(実測)
```
PASS: M2 vt parser: 304 cases (...)
PASS: M3 grid: 221 cases
INFO: M4 GL 4.6 (Core Profile) Mesa 26.3.0 / AMD Radeon 860M Graphics (radeonsi ...), font ...DejaVuSansMono.ttf 10x19px
PASS: M4 render: 83 cases
PASS: saw FLUORITE_M1_OK (captured 171 bytes)
```
終了コード 0。`node tools/check.mjs` は `ALL OK`。`FLUORITE_TEST_FONT` を指定した場合も、未指定(fontconfig の monospace)の場合も PASS。

M4 の 83 ケースの内訳:
- フォント 13: fontconfig 解決、セル寸法、グリフのラスタライズ、豆腐、下線位置。
- ダメージ(GL 不要)12: 初回全行 dirty、変化なしは 0 行、1 行変更、カーソル移動で旧行と新行、パレット変更で全行、など。
- 描画 12: 固定文字列 `Hello, Fluorite! 0123456789 全角テスト` の全セルを FreeType の期待ビットマップと照合(許容差 ±2)、背景色、余白、全角が 2 セル分(豆腐が両セルにまたがる)、全角の背景。
- 色 12: 16 色、明るい色、256 色、TrueColor(`;` 形式と `:` 形式)、inverse、dim、BCE、OSC 4/10/11 の反映。
- カーソル 10: ブロック(空セル・グリフ上・全角上)、ビーム、アンダーライン、位置、非表示、移動時の再描画行数。
- 装飾 10: 単線・二重線・点線・破線・波線・打ち消し線・色指定・全角にまたがる下線。
- 差分描画 7: 差分描画の結果が新規の全面描画とピクセル単位で一致すること(多数の編集手順、スクロール、代替画面)。
- アトラス 7: ヒット/ミス、LRU 追い出し(スロット 5)、小さいアトラスと大きいアトラスの出力が一致、隣接セルへのにじみなし。

検証の方法: 期待値は `Font.rasterize` が返す FreeType のビットマップと合成式 `bg + (fg-bg)*cov/255` から、描画経路とは別に計算する。ピクセルは EGL オフスクリーンの FBO を `glReadPixels` して読む(ディスプレイ不要)。

## 制約の確認
- `unsafe` / `scalanative` / `@extern` は `fluorite.c` 内のみ(grep で確認。他はコメント中の語のみ)。
- スレッドは作っていない。GLFW のコールバックも `glfwPollEvents` の中でメインスレッドから呼ばれる。`Pty.scala` の `Thread.sleep` は M1 から既存のもの。
- `-Werror` で Scala の警告は 0。ビルドログの C の警告は Scala Native 同梱 C ソースへの nix の `_FORTIFY_SOURCE` で、Scala コードのものではない。
- M1 / M2 / M3 のコードは変更していない(`Main.scala` の呼び出し追加のみ。`Renderer.scala` は M0 のスケルトンの置換)。
- **`git commit` / `git push` は実行していない。** 変更は作業ツリーにある。

## 実装中に直した不具合
- 要素バッファのオフセット用に作った null ポインタへの加算で NPE になった。整数からポインタを作る形に変更した。
- パレット変更(全行 dirty)のとき、行帯の外の余白(下端)がクリアされなかった。全行 dirty なら全面クリアに変更した。
- テスト側: ブロックカーソルが (0,0) にあるのを忘れた期待値が 4 件あった(カーソルを隠して検証するよう修正)。

## 注意点
- `nix develop` の中で `--selftest` を実行すると、M1 のマーカーテストだけ落ちることがある(devShell の `SHELL` が nix の bash になり、エコーの形が変わるため)。`nix develop` の外で直接実行すると PASS する。M1 のコードは変更していない。
- フォントは DejaVu Sans Mono に CJK が無いため、全角文字は豆腐(枠)で描かれる。システムに CJK フォントがあれば fontconfig のフォールバックチェーンで使われる。テストはフォールバック無しで固定している。
- GUI(`fluorite-out` を引数なしで実行)は Wayland セッションで `--smoke` による起動・描画・終了を確認した(30 ループ、ウィンドウ作成と GL 3.3 core コンテキストの確立まで)。対話操作は未確認。

## 未対応・次の候補
- リサイズ追従(M6)、太字・斜体の実フォント、結合文字、色付き絵文字、カーソルの点滅、IME。

---

# M5: 設定ファイル + CLI

## 実装したこと(作業ツリーのみ。コミット・push は未実施)
| ファイル | 内容 |
|---|---|
| `core/Toml.scala`(新規) | 自前の TOML v1.0 パーサ。基本/リテラル文字列(エスケープ・複数行・行末バックスラッシュ)、整数(`_`・16/8/2 進・符号)、浮動小数(指数・inf・nan)、真偽値、配列(入れ子・複数行・コメント・末尾カンマ)、テーブル、ドット付きキー、インラインテーブル、`[[...]]`、コメント、CRLF。日付・時刻は読み飛ばし。エラーは `TomlError(line, message)` |
| `core/Config.scala`(置換) | alacritty.toml 互換スキーマ。`[font]` `[colors]` `[window]` `[scrolling]` `[cursor]` `[keyboard]`(保持のみ)、`shell` / `env` / `[general]`、`import`(旧形式と `[general]` 内、相対パスは import 元基準、深さ上限 5)。未知キー・型違い・不正な色は警告して無視。既定値は alacritty 0.17.0 |
| `app/Apply.scala`(新規) | Config を各層へ配る。フォントの fontconfig 解決(family + style)、pt → px、パレット組み立て、ウィンドウ/グリッド寸法、`newGrid` / `newRenderer` |
| `app/Cli.scala`(新規) | `-e/--command`、`--config-file`、`-T/--title`、`--working-directory`、`-h`、`-V`、`--selftest` / `--relay` / `--smoke`。`--opt=value` 形式も可 |
| `app/Main.scala`(変更) | CLI を解釈(未知オプション・値の欠落は exit 2)、設定の読み込み、selftest の順序を M2 → M3 → M4 → M5 → M1 に |
| `app/Gui.scala`(変更) | Config / CLI を配線(フォントを先に開いてウィンドウ寸法を決める、title、padding、`-e`、作業ディレクトリ)。追加中心 |
| `core/Grid.scala`(最小変更) | `scrollbackLimit` を公開。OSC の上書きの「下」に基準色(設定)を持たせ、OSC 104 / 110-112 は設定の色へ戻るように。設定のカーソル色・文字色・起動時の形状(RIS と DECSCUSR 0 はそこへ戻る) |
| `render/Renderer.scala`(最小変更) | 引数を追加(padding・カーソルの太さ・太字の明るい色)。既定値は M4 と同じ挙動 |
| `render/Font.scala` / `c/FontconfigC.scala`(最小変更) | family + style での解決 |
| `core/Pty.scala`(最小変更) | `open` に command / cwd を追加(既定は従来どおりシェル)。`/bin/sh -c 'cd "$0"; exec "$@"'` を介して PATH 検索と chdir を行い、fork 後のコードは増やしていない |
| `app/ConfigSelfTest.scala`(新規) | M5 テスト 115 ケース |

## テスト結果(実測、`nix develop` の外で実行)
```
PASS: M2 vt parser: 304 cases (...)
PASS: M3 grid: 221 cases
PASS: M4 render: 83 cases
PASS: M5 config: 115 cases
PASS: saw FLUORITE_M1_OK (captured 171 bytes)
```
終了コード 0。`node tools/check.mjs` は `ALL OK`。

M5 の 115 ケースの内訳:
- TOML 正常系 22: 文字列のエスケープ、複数行文字列、数値、配列、テーブル、ドット付きキー、インラインテーブル、配列内テーブル、コメント、日付、CRLF など。
- TOML エラー 12: 重複キー、未終端の文字列、不正なエスケープ、テーブルの二重定義、`=` の欠落、複数行文字列をまたぐ行番号、不正な数値など。いずれも行番号を検証。
- 設定の既定値 5: alacritty 0.17.0 のフォント、色(16 色 + 前景/背景)、ウィンドウ、スクロール、カーソル。
- 設定のスキーマ 26: 各セクション、clamp、型違い、未知キー、既知だが未使用のセクションは黙って無視、構文エラーのファイル名と行番号。
- import 12: 継承、上書きの順序、相対パス(入れ子)、絶対パス、欠落、構文エラー、循環、配列の置換、実ファイル。
- 実際の alacritty.toml の例 3: Dracula 風テーマ、最小構成、分割構成。
- CLI 7、PTY(`-e`・引数の保持・作業ディレクトリ・存在しない作業ディレクトリ)4。
- 適用(GL 不要)18: history で上限が変わり実際に頭打ちになる、色がパレットに反映され OSC の上書きと解除(設定の色へ戻る)が効く、カーソル形状と RIS / DECSCUSR 0、フォントサイズでセル寸法が変わる、ウィンドウ寸法とグリッド寸法の相互計算。
- 適用(オフスクリーン GL で readPixels)11: 背景色が全面に、パレット色が描画に、padding のオフセット、カーソルの太さ(ビーム幅・アンダーライン高さ)、カーソル色、OSC 4 の上書きと解除の描画。

## 制約の確認
- `unsafe` / `scalanative` / `@extern` は `fluorite.c` 内のみ(grep で確認、該当なし)。
- スレッドは作っていない。
- `-Werror` で Scala の警告は 0。
- M1〜M4 のコードは最小変更。`Pty.open` / `Grid` / `Renderer` / `Font` は引数・公開メンバの追加と、設定による基準色への置き換えのみ。既存の 304 + 221 + 83 ケースと M1 は変更なしで PASS。
- **`git commit` / `git push` は実行していない。** 変更は作業ツリーにある。

## 確認できたこと(実機)
`--smoke` で、設定ファイル(`window.dimensions`、`padding`、`scrolling.history`、`cursor.style`)・`-T`・`--working-directory`・`-e` を同時に与えて起動・描画・終了を確認した。未知キー `window.bogus_key` は警告を出して続行。`--config-file` に存在しないファイルを渡すとエラー(exit 1)、未知オプションは exit 2。

## 判断した点・alacritty との違い
1. `window.dimensions` が 0 のときは 800x600 ピクセル(alacritty のシステム既定とは異なる)。
2. `font.size`(pt)は 96 dpi 前提でピクセルに変換する(例 11.25pt → 15px)。HiDPI のスケール対応は未実装。
3. 太字・斜体・太字斜体のフォントは fontconfig で解決できるが、描画に使うのは normal のみ(実フォントの切り替えは後続)。
4. `import` が配列(`keyboard.bindings` など)にぶつかったときは、追記ではなく置き換え。
5. `import` の読み込み失敗(ファイルなし・構文エラー)は警告で続行。ルートのファイルの構文エラーはエラー。
6. 設定ファイルの探索順は `fluorite/fluorite.toml` → `alacritty/alacritty.toml` → `~/.alacritty.toml` → `/etc/alacritty/alacritty.toml`。
7. `env` は読み込んで保持するが、子プロセスへの適用はまだ。`keyboard.bindings` の適用は M6。
8. 選択色は読み込むだけ(選択機能が無いため)。`opacity` / `decorations` も読み取りのみ。

## 注意点
- `nix develop` の外で `--selftest` を実行すること。devShell 内では M1 のマーカーテストだけ落ちることがある(M4 と同じ)。
- `--smoke` で出る警告以外の対話操作(キー入力、リサイズ)は未確認。

## 未対応・次の候補
- キーバインドの適用(M6)、リサイズ追従(M6)、実際の太字・斜体フォント、`env` の適用、HiDPI。

---

# M6: 入力 / マウス / クリップボード / リサイズ

## 実装したこと(作業ツリーのみ。コミット・push は未実施)
| ファイル | 内容 |
|---|---|
| `core/KeyBindings.scala`(新規) | キー入力 → アクション。`Mods` / `KeyMode`(AppCursor・AppKeypad・AltScreen・Vi・Search のビット。vi と検索は M7 用に構造だけ)、`Action`、`Binding`、`KeyBindings.lookup`(修飾キーは完全一致、モードは on/off、後ろの束縛が優先)。alacritty の既定束縛のうち Linux 向けの最低限(Ctrl+Shift+C/V、Ctrl+Insert、Shift+Insert、フォントサイズ、Shift+PageUp など)をハードコード。設定の `[[keyboard.bindings]]`(`action` / `chars` / `command`、`mode` の `~` 否定)を既定の後ろに足して上書き。`KeyEncoder` は束縛にならなかった特殊キー(矢印・Home/End・F1-F24・Ctrl+文字・Alt 前置・xterm の `1;m` 修飾) を PTY のバイト列にする |
| `core/Selection.scala`(新規) | 選択。アンカーとヘッドを「絶対行」(画面の y + `Grid.scrollEpoch`)で持つのでスクロールに追従する。Simple / Word / Lines / Block。単語境界は alacritty の `semantic_escape_chars`、折り返し行をまたぐ。テキスト抽出は行末の空白を削り、折り返しで続く行は改行なしでつなぎ、最後の行の後ろに改行は付けない。`ClickCounter`(400ms、同じセル・ボタンで 1→2→3→1) |
| `core/MouseReport.scala`(新規) | マウスレポートのエンコード。SGR(1006)`ESC [ < b ; x ; y M/m`、従来形式(32 加算・離す時はボタン 3・223 まで)、UTF-8(1005)。モード 1000/1002/1003 に応じて送るイベントを絞る。座標は 1 始まり。ホイール 64–67。1007(代替画面でホイール → 矢印キー)。`Paste.format`(ブラケットペースト 2004 の囲み、本文の ESC は除去、通常時は改行を CR に) |
| `core/Clipboard.scala`(新規) | `Clipboard` 抽象と `MemoryClipboard`、`ClipboardBridge`(OSC 52 の設定を実クリップボードへ、問い合わせにはクリップボードを base64 で `ESC ] 52 ; c ; … ESC \` として返す。許可は `Osc52Mode`) |
| `core/Reflow.scala`(新規) | 再配置。履歴を含む全行を折り返しフラグで論理行に戻し、新しい幅で折り直す。行末に収まらない全角文字は LeadingSpacer を置いて次の行へ。カーソルは論理行内の位置から再計算(行末の遅延折り返しも保つ)。画面の窓は下端に寄せ、はみ出した上の行は履歴へ(上限あり)、行を増やすと履歴から戻す |
| `core/Grid.scala`(最小変更) | `cols` / `rows` を `def` にして `resize(newCols, newRows)` を追加(メイン画面は再配置、代替画面は左上基準で切り詰め、タブストップは新しい桁を 8 刻み、スクロールリージョンは全画面へ、カーソルをクランプ)。`scrollEpoch` を追加 |
| `core/Screen.scala`(最小変更) | 履歴へ押し出した行数の累計 `scrolled` を追加 |
| `core/Config.scala`(最小変更) | `[terminal] osc52`(Disabled / OnlyCopy / OnlyPaste / CopyPaste)と `[terminal.shell]` を読む |
| `render/Renderer.scala`(最小変更) | `resize(w, h)`(FBO を作り直して全面再描画)、`setSelection`(選択範囲をハイライト描画。選択が変わったら変更前後の範囲の行だけ描き直す)、選択色(`colors.selection`。既定は前景と背景を入れ替え) |
| `c/GlfwC.scala` | クリップボード(`glfwSetClipboardString` / `glfwGetClipboardString`)、マウスボタン・カーソル位置・スクロール・フレームバッファサイズのコールバック、ウィンドウサイズの取得・設定。**extern を足したのはここだけ**(＋下記の `Posix.ioctlPtr`) |
| `app/InputHandler.scala`(新規) | `InputHandler`(GLFW 非依存。キー / 文字 / マウス / スクロール → PTY・選択・クリップボード。レポートモード中は Shift なしだとレポート、Shift ありだと選択。座標変換はパディングと HiDPI 倍率込み)と `Session`(Grid + パーサ + OSC 52 橋渡し + 入力。`grid.onReply` を PTY の書き込みへ接続。`resize` で再配置 → `onResize` で PTY へ通知) |
| `app/Gui.scala` | Session を使って GLFW のコールバックを繋ぐ。フレームバッファサイズ変更 → 桁数・行数を再計算 → `Renderer.resize` → `Session.resize`(Grid 再配置 + `TIOCSWINSZ`)。`GlfwClipboard`。**ESC は PTY へ送る**(M4 では ESC で終了していた) |
| `app/Apply.scala` / `Main.scala` | 選択色をレンダラへ。selftest を M2 → M3 → M4 → M5 → M6 → M1 の順に |
| `app/InputSelfTest.scala`(新規) | M6 テスト 139 ケース |

## 見つけて直した既存の不具合(M1)
`PtyC.setWinsize` は M1 から**一度も正しく動いていなかった**。`ioctl` を可変長引数(`CVarArg*`)経由で呼んでおり、カーネルにはウィンドウサイズではなく無関係な値が渡っていた(子プロセスの `stty size` が `47208 23626` のようなでたらめな値を返す)。M1〜M5 は PTY のサイズを検証していなかったので気付かなかった。同じ C 関数 `ioctl` を `@name("ioctl")` で固定引数として宣言し直した `Posix.ioctlPtr` で呼ぶようにして直した(`stty size` が `10 40` を返すことをテストで確認)。変更は `Posix.scala` と `PtyC.setWinsize` のみ。

## テスト結果(実測、`nix develop` の外で実行)
```
PASS: M2 vt parser: 304 cases (...)
PASS: M3 grid: 221 cases
PASS: M4 render: 83 cases
PASS: M5 config: 115 cases
PASS: M6 input: 139 cases
PASS: saw FLUORITE_M1_OK (captured 171 bytes)
```
終了コード 0。`node tools/check.mjs` は `ALL OK`。

M6 の 139 ケースの内訳(おおよそ):
- キーバインド 16: Ctrl+Shift+C/V・Shift+Insert、修飾キーの完全一致、Caps/NumLock の無視、モード別、設定による上書き・`chars` / `command` / `action`、キー名の正規化、不明な action・修飾・モードの警告、GLFW キーコード → 名前、Grid からのモードビット。
- キーのエンコード 8 + 入力ハンドラ 8: 矢印(通常 / アプリケーションカーソル / 修飾付き)、Home/End/Insert/Delete/PageUp/PageDown、F1–F13、Ctrl+文字、Alt 前置、UTF-8 文字、束縛に取られたキーの文字を二重に送らない、ESC が終了にならない。
- 選択 23: ドラッグ、逆方向、複数行の改行、矩形、ダブルクリックの単語境界(区切り文字・折り返し・全角)、トリプルクリックの行、折り返し行をまたぐ選択、スクロールバック内の選択、スクロールへの追従、履歴から消えた選択、クリック回数、座標変換(パディング・HiDPI・クランプ)。
- マウスレポート 20: SGR / 従来 / UTF-8 のバイト列照合(ボタン番号、修飾 +4/+8/+16、モーション +32、ホイール 64–67、1 始まり座標、223 の上限)、モード 1000/1002/1003 の切り分け、DECSET/DECRST と RIS、レポート中は選択しない・Shift で選択、モーションの重複抑制、ホイール → 矢印キー。
- クリップボード 20: OSC 52 の設定・問い合わせ・往復、不正な base64、許可モード 4 通り、ブラケットペースト(2004 の ON/OFF 追従、ESC の除去)、通常ペーストの CR 変換、Copy / Paste / PasteSelection(Shift+Insert・中ボタン)、設定ファイルの `terminal.osc52`。
- 応答の接続 4: DSR 5n/6n、DA、DECRQM、OSC 色問い合わせ、**実 PTY 上のシェルが DSR の応答を受け取る往復**。
- リサイズ 28: 狭める / 広げるの再配置と往復、カーソル追従と行末の遅延折り返し、改行は結合しない、全角の LeadingSpacer、行を減らす / 増やすと履歴へ出入り、履歴の再配置と上限、リージョンのリセット、カーソルのクランプ、代替画面、タブストップ、同サイズは何もしない、1 桁、色の保持、**乱数によるリサイズ・出力の不変条件 4 シード(各 250 ステップ)**、`Session.resize` の通知、**実 PTY の `TIOCSWINSZ`(子の `stty size`)**、新しい PTY の初期サイズ。
- 描画(オフスクリーン GL、readPixels)8: 選択色(既定 / 設定)、グリフの選択文字色、選択解除で元に戻る、選択の変更で再描画される行数、スクロールした選択、`Renderer.resize`、再配置後の描画。

## 実機 `--smoke` で確認したこと(Wayland)
`FLUORITE_SMOKE_DUMP=1 fluorite-out --smoke -e sh -c 'sleep 0.3; stty size; sleep 1'` の出力:
```
gui smoke: 30 loop iterations, 3 frames presented, window 936x1071 (104x59 cells), resized 1 time(s) to 106x38 cells, clipboard round trip: ok
| 38 106
```
- スモーク中に実ウィンドウを `glfwSetWindowSize` でリサイズし、GLFW のフレームバッファサイズ変更コールバック → 再計算(104x59 → 106x38 セル)→ Grid 再配置 → FBO 作り直し → 再描画まで動いた。
- 子の `stty size` が `38 106` を返した = 実 PTY に新しいサイズが届いた。
- `glfwSetClipboardString` → `glfwGetClipboardString` の往復が Wayland 上で成功。
- スモークのためにリサイズとクリップボード往復を `--smoke` に仕込んだ(通常起動では動かない)。

## 実機で確認できていないこと
実際のキー入力・マウス操作(ドラッグ、ダブル / トリプルクリック、ホイール、Ctrl+Shift+C/V のキー押下)は、この環境から入力イベントを送れないので実ウィンドウでは試していない。これらのロジックは GLFW に依存しない `InputHandler` として selftest で検証した(GLFW のコールバックから値を渡すだけの薄い配線は未検証)。

## 制約の確認
- `unsafe` / `scalanative` / `@extern` は `fluorite.c` 内のみ(grep でコメント以外に該当なし)。
- スレッドは作っていない(単スレッドのまま)。
- `-Werror` で Scala の警告は 0。
- M1〜M5 のテスト(M2 304 / M3 221 / M4 83 / M5 115 / M1)は変更なしで PASS。既存コードへの変更は最小(`Grid.cols/rows` を `def` 化、`Screen.scrolled`、`Renderer` の引数追加、`Config` の `terminal`)。
- **`git commit` / `git push` は実行していない。** 変更は作業ツリーにある。

## 判断した点・alacritty との違い
1. **`terminal.osc52` の既定は CopyPaste**(alacritty は OnlyCopy)。仕様の「OSC 52 問い合わせには応答」に従った。アプリがクリップボードを読めるので、望まなければ `osc52 = "OnlyCopy"` にする。
2. GLFW には PRIMARY selection が無いので、`PasteSelection`(Shift+Insert・中ボタン)は「直近に確定した選択テキスト」を貼り、無ければクリップボードを貼る。選択しただけではシステムの PRIMARY には入らない。
3. 画面のスクロール表示(ビューポート)が未実装のため、`ScrollPageUp` などのスクロール系アクションと、レポートなし・非代替画面でのホイールは何もしない(M7 候補)。`IncreaseFontSize` / `SpawnNewInstance` / `Run`(command)/ `ToggleFullscreen` も束縛は解釈するが実行はしない(`onUnhandledAction` へ渡すだけ)。
4. 選択を作るのは左ボタンのみ。単独クリックは何も選ばない。Ctrl+Alt+ドラッグは矩形選択。右クリックでの選択拡張は未実装。
5. 単語の区切りは alacritty の既定の `semantic_escape_chars`(設定からの変更は未対応)。
6. トリプルクリックのコピーは最後の行に改行を付けない。
7. アプリケーションキーパッド(`ESC =`)では KP_ENTER だけ `ESC O M` にする。テンキーの数字は文字コールバックと二重にならないよう、そのまま文字として送る。
8. リサイズ時にスクロールリージョンは全画面へ戻す(alacritty と同じ)。選択はリサイズで破棄する。メイン画面の行末の空白(完全に既定のセル)は再配置のたびに捨てる。
9. Ctrl+L は既定で束縛しない(シェルに FF を送る)。alacritty の `ClearLogNotice` は対象外。
10. フォーカスイベント(1004)の送信は未実装(Grid は状態を記録している)。

## 未対応・次の候補
ビューポートのスクロールと履歴の表示、vi モード / 検索(M7)、フォーカス報告、フォントサイズの実行時変更、URL(OSC 8)のクリック、PRIMARY selection。
