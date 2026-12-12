# M16 report(レガシー要素の除去と無駄の削減)

方針: 「レガシー互換は検討不要、Wayland ネイティブに合わせる」(本人決定)。v0.1 の「alacritty 0.17.0 完全一致」は絶対条件ではなくなった(タグ v0.1.0 は従来どおり保留)。
実施コミット: Phase 1 `04da67a` / Phase 2 `b72d886` / Phase 3 `feee988`(PR #1 でマージ済み)、Phase 4 の検証テストは本ブランチ。

## バイナリサイズ
| バイナリ | before | after |
|---|---|---|
| リリース `fluorite-out`(同一環境で測定) | 7,293,360 B | **7,228,224 B**(−65,136 B、−0.9%) |
| リリース `fluorite-out`(M15 report の値) | 7,237,896 B | 7,228,224 B(−9,672 B) |
| `fluorite-selftest` | 10,710,200 B | 10,694,520 B |

M15 report の 7,237,896 B は nix(NixOS)ビルド、今回は Ubuntu 24.04 + apt の libgc / glfw / freetype でのビルドで、環境差がある。比較は同一環境の before/after(1 行目)を正とする。

## Phase 1: レガシー VT 機能(パースして記録し、意味層では無視)
- DECCOLM(`?3`): 無効化。画面消去・リージョン解除・ホームをしない。DECRQM は 0(not recognized)
- DECSCNM(`?5`)・DECALN(`ESC # 8`): 無視
- 文字セット切替(`ESC ( ) * +` の B / 0)と SI/SO: 無視。`mapCharset`・`Grid.decGraphics`・`Cursor.charsets` / `activeCharset` を削除
- LNM(mode 20): モード自体を除去(`lineFeedNewLine`)。DECRQM は 0
- マウス: 1000 / 1002 / 1003 / 1006 のみ維持。1001・1005・1015・1016・1007・1042 は無視(1042 も残さず無視)。`utf8Mouse`・`alternateScroll`・`urgencyHints`・`MouseReport.wheelAsArrows` を削除
- OSC 52: write のみ。read(`?`)には応答せず記録もしない(`clipboardLoadRequests` / `lastClipboardLoad` と `ClipboardBridge` の応答部分を削除)。config の `Osc52Mode` 列挙はそのまま(OnlyPaste / CopyPaste でも read には応答しない)
- Dump: `lnm=` / `utf8=` / `altScroll=` を除去
- selftest: 該当ケースを「無視されること」を検証する形に更新(LNM・文字セット・DECALN・DECCOLM・DECSCNM・1005/1007/1042・OSC 52 query・RenderSelfTest の罫線テスト)
- `m11-verify.sh`: dumps 比較時に baseline から `lnm=` / `utf8=` / `altScroll=` を取り除いて比べる(M11 の sixel と同じ手当て)

## Phase 2: 死にコード
- 削除: `Vt.state`、`Grid.titleStackDepth`(selftest の自明なアサーション 1 行も削除)、`CursorBlink.nextChange`(テストは「境界でのフェーズ反転」を検証する形に書き換え)
- selftest 側へ移動: `GlC.getString` / `GL_VERSION` / `GL_RENDERER`(`src/selftest/scala/fluorite/c/GlInfo.scala`。`glGetString` の `@extern` も selftest の c ディレクトリ側)、`Apply.resolveFonts` / `ResolvedFonts`(`ConfigSelfTest` のローカルヘルパー)
- 対象外だったもの: `Grid.leaveA`(すでに存在しない)、`MaxScro*`(未使用の定数なし。`MaxScrollingHistory` は使用中)
- 残したもの: `Grid.storageRows`(リング容量のテストが使用)、`Vt.isIdle`(vte の is_idle 適合テストが使用)、`Vt.subCount` / `Vt.sub`(Grid の SGR 処理が使用)

## Phase 3: 計測コードの分離
- 削除: `FrameStats.scala`、`Renderer.timing` と `damageNs` / `buildNs` / `glNs` / `blitNs`
- 除去した env(計測): `FLUORITE_FRAME_STATS` / `SWAP_BENCH` / `NO_PRESENT` / `READ_ROUNDS` / `STARTUP_TRACE` / `DEBUG_EGL` / `SMOKE_DUMP`
- 除去した env(上書き): `FLUORITE_MIN_FRAME_MS` / `MAX_FRAME_MS`(8 / 32 ms 固定)、`SWAP_ADAPT` / `SWAP_INTERVAL` / `SWAP_DAMAGE`(常に 適応あり / interval 1 / damage swap あり)
- 残したもの: swap 適応ロジックと `FramePacer.scala`(M13 / M14 の本番性能修正)、`FLUORITE_READ_BUF`(指示書の対象外)、`FLUORITE_NATIVE_CONTEXT` / `FLUORITE_TEST_FONT`
- `tools/parity.mjs` の `--perf` から frame pacing の節を削除(M11〜M14 の計測は git 履歴を参照)。README の該当記述を更新

## Phase 4: `--working-directory`
- 指示書の前提(「Main から一度も読まれていない」)は M5 時点の実装と合わない。`Main` は `Cli.Options` をそのまま `Gui.run` に渡し、`Gui` が `Pty.open` の cwd に渡している(`Pty.open` は cwd 対応済み)。M5 から配線済みで、コード変更は不要だった
- 実機確認(Xvfb): `--working-directory /tmp/wdtest/sub` で子の `pwd` が `/tmp/wdtest/sub`、config の `general.working_directory` だけなら `/tmp/wdtest`
- 本ブランチで追加: 解決処理を `Apply.workingDirectory(opts, cfg)` に切り出し(Gui が使う)、selftest に「CLI > config > 継承の優先順位」と「解決した cwd で子プロセスが起動する(`pwd`)」を追加(M5 config: 115 → 116 ケース)

## 回帰条件
| 条件 | 結果 |
|---|---|
| 削除対象シーケンス以外の dumps が byte-identical | 成 — 8 件とも baseline と同一(上記の Dump 正規化のみ) |
| parity テキスト全 PASS | 成 — 16 行 PASS(バッテリは削除対象シーケンスを使わない) |
| `check.mjs` ALL OK | 成 |
| `-Werror` 警告ゼロ(release / selftest) | 成 |
| selftest ビルド全 PASS | 成 — PASS 9 / FAIL 0、exit 0 |
| `--smoke`(Xvfb) | 成 — 全ステップ OK |

## 性能
- `--bench` mean: baseline 72.7 MiB/s → Phase 3 後 71.5 / 72.6 / 68.4、最終 73.8 / 71.6 / 72.3 MiB/s(悪化なし、ぶれの範囲)
- 内訳(baseline → Phase 3 後、MiB/s): LF scroll 31.8 → 30.5、ascii 99.8 → 97.8、sgr 120.9 → 118.0、wide 70.8 → 70.3、cursor 48.3 → 47.2、emoji 64.6 → 65.2
- `--perf` / `--visual`: この環境には alacritty と xdotool が無く SKIP(終了コード 0)。e2e の before/after は取れていない。M15 report の e2e 比は nix 環境でのもので、本実行とは比較できない
- 環境: llvmpipe(ソフトウェア GL)、Ubuntu 24.04、sbt 1.11.7(`LANG=C.UTF-8` と `-Dsun.jnu.encoding=UTF-8` が必要)
