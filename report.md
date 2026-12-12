# M12 report(速度追求)

環境: Xvfb + llvmpipe(e2e)、実 GPU は radeonsi(selftest / bench)。測定のばらつきは約 ±15%。

## 回帰条件
- dumps: 8 バッテリとも baseline と byte-identical
- `--selftest`(nix の外): 全 PASS(最終ビルドで 15 回連続)
- parity テキスト 8 件 PASS / `tools/check.mjs` ALL OK / `-Werror` 警告ゼロ(clean ビルドで確認)
- Xvfb 画面比較のピクセル差統計は baseline と完全に同一(`--perf` の終了コード 1 は baseline から同じ。画面比較 4 件 FAIL のため)

## e2e(alacritty 0.17.0 比)
| workload | baseline | Phase 1 | Phase 2 | 最終 |
|---|---|---|---|---|
| plain scrolling | 1.31 | 1.42 | 1.41 | 1.05 |
| colored + wide | 1.46 | 1.75 | 1.61 | 1.25 |
| fullscreen scroll | 1.06 | 1.46 | 1.49 | 1.09 |
| vim-like SGR | 4.15 | 4.35 | 2.39 | 1.24 |
| vim-like SGR(BSU/ESU) | 1.35 | 1.37 | 1.04 | 0.90 |

## --bench(MiB/s)
| ケース | baseline | 最終 |
|---|---|---|
| pure LF | 71.8 | 72.6 |
| ascii lines | 174.9 | 193.0 |
| sgr colors | 153.3 | 223.7 |
| wide chars | 109.8 | 134.6 |
| cursor movement | 85.4 | 108.4 |
| dense unicode / emoji | 100.1 | 114.9 |
| mean | 115.9 | 141.2 |

micro: SGR multi 154 → 606、SGR single 247 → 520 MiB/s。

## frame pacing(PTY 読み取り → swapBuffers)
| 計測 | baseline | 最終 |
|---|---|---|
| `--smoke` vim-like SGR | p50 2ms / p99 100ms | p50 6ms / p99 41ms |
| 実 `cat` 16 MiB | 間引きなし p50 2ms / p99 3ms(122 フレーム) | p50 7ms / p99 19ms(15 フレーム) |

出力が流れている間だけフレーム間隔を 8ms 以上に抑える(`FLUORITE_MIN_FRAME_MS`、0 で無効)。静かな時の遅延は変わらない。

## フェーズ別
- **Phase 1 push 型 damage**: 物理行ごとの dirty を Screen が記録、隣接 dirty 行は 1 矩形に。e2e には効かず(SGR の主因は描画フレーム数とパーサ)。旧 pull 型を oracle にしたランダムテスト付き。
- **Phase 2 CSI fast-path + 一括 UTF-8**: vim-like SGR を 4.3 → 2.4 倍にしたのはこれ(状態機械を通さない CSI dispatch、SGR 色パラメータのクロージャ割り当て除去)。simdutf v9.5.1 を `c/` にベンダリング、`build.sbt` の `cppObjects` が clang++ -std=c++17 で .o を作ってリンク(SN の compileOptions は nativelib の .c にも掛かるため)。20 万ケースの差分テストで 1 バイトずつ処理と同一。
- **Phase 3 行キャッシュ**: 行内容ハッシュで quad を再利用(カーソル行・選択行・オーバーレイ中は除外、アトラス追い出し/パレット変更で破棄)。llvmpipe では blit/swap が支配的で wall time はほぼ動かず、実 GPU での効果は未計測。
- **Phase 4 GC**: 初期ヒープ 128 MiB / 上限 1 GiB を埋め込み(環境変数が優先)。`GC_FREE_SPACE_DIVISOR`・`GC_MARKERS` は A/B で有意差なし。ヒープ設定を変えたら `rm -rf target/out` が必要。
- **Phase 5 idle swap スキップ**: `Renderer.frame` が既に満たしていた(既存テストあり)ため追加実装なし。

## 指示書外の変更
- 8ms の描画間引き(上記)
- 部分更新の行クリアを scissor+clear からクリア色の矩形に変更。実 GPU(radeonsi)で scissor 付き `glClear` のあと 1px 古い色が残り、damage テストが間欠的に落ちていた(baseline 1/12、途中ビルド約 50% → 修正後 0/30)
- `FLUORITE_FRAME_STATS` に時間の内訳を追加

## 残課題
- vim-like SGR 1.24 倍、colored + wide 1.25 倍。残りは主に llvmpipe の描画コスト。実 GPU での再測定が必要。
