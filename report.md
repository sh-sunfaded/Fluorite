# M15 report(無駄削減: テストのバイナリ分離と未使用コード除去)

## バイナリサイズ
| バイナリ | before | after |
|---|---|---|
| リリース `fluorite-out` | 10,902,896 B | **7,237,896 B**(−3.67 MB、−33.6%) |
| `fluorite-selftest`(新設) | – | 10,650,696 B |

## Phase 1: テストの分離
- `*SelfTest.scala` 8 本と `EglC.scala` を `src/main` から `src/selftest/scala`(同じパッケージ名)へ移動。selftest 本体は `SelfTestMain` に移し、`Main` から外した。
- `build.sbt` にサブプロジェクト `selftest` を追加。`sbt selftest/nativeLink` で別バイナリ `fluorite-selftest` を作る。素の `sbt nativeLink` はリリースだけ。共通のリンク設定は `fluoriteNative(baseName)` に切り出した。
- リリースバイナリの `--selftest` は「selftest ビルドを使え」と表示して exit 2。
- `m11-verify.sh` は selftest バイナリを探して実行。`check.mjs` は `src/selftest` も検査。README を更新。
- リンク順の修正: `fluorite_egl.cpp` が EGL を直接呼ぶようになり `EglC.scala` が本体から消えたため、`-lEGL` が先にあるとリンクできなかった。C++ のオブジェクトを `-l*` より前に並べ直した。

## Phase 2: 未使用 def
指示書の 6 件のうち、実際に未参照だったのは 2 件のみ。
- 削除: `FrameStats.samples`、`VtParser.state_=`(代入箇所なし)
- 残した: `Apply.resolveFonts`(`ConfigSelfTest` が使用)、`Grid.titleStackDepth` / `Grid.storageRows`(`GridSelfTest` が使用)、`Vt.subCount`(`Grid` 本体が 2 か所で使用)

## Phase 3
simdutf のトリムは見送り(記録のみ)。`c/simdutf` は 3.6 MB、コンパイル後の `simdutf.o` は 894 KB。

## 回帰条件(`m11-verify.sh`、Phase 1 と 2 の後)
- `fluorite-selftest`: PASS 9 / FAIL 0、exit 0
- parity テキスト 8 件: 全 PASS / `check.mjs`: ALL OK
- dumps: baseline と 8 件とも byte-identical
- `-Werror` 警告ゼロ(release と selftest の両ビルド)
- `--perf` の終了コード 1 は画面比較の既存 FAIL(baseline と同じ)

## 性能(llvmpipe)
- `--bench` mean: baseline 148.9、P1 後 139.3、P2 後 121.3 MiB/s。ぶれが大きいため最終バイナリで 4 回測り直すと 137.4〜141.7。M13/M14 の値(137〜149)と同じ帯で悪化なし。
- e2e 比(baseline → 最終): plain 1.12 → 0.93、colored 1.25 → 1.21、fullscreen 1.01 → 1.00、vim-like 1.12 → 1.10、BSU/ESU 0.91 → 0.87。

## 運用上の注意
- clean や新規クローンのあとで selftest を走らせるには `sbt "nativeLink; selftest/nativeLink"` が必要。`m11-verify.sh` は selftest バイナリが無いと止まる。
- `selftest-build/` は `.gitignore` に追加済み。
