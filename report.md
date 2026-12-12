# M13 report(present パスと frame pacing)

環境: Xvfb + llvmpipe。実 GPU(radeonsi)・Wayland は未測定。e2e のばらつきは大きい(同一ビルドで fullscreen 1.08〜1.45)。

## 回帰条件(`m11-verify.sh`、各 Phase 後と最終)
- `--selftest`: exit 0(atlas 2 件・pacer 2 件を追加)
- `check.mjs`: ALL OK / parity テキスト 8 件 PASS / `-Werror` 警告ゼロ
- dumps: baseline と byte-identical(8 件 same)
- `--perf` の終了コード 1 は baseline から同じ(画面比較の既存 FAIL 4 件)

## --bench(MiB/s)
| ケース | baseline | 最終 |
|---|---|---|
| pure LF | 58.8 | 67.5 |
| ascii lines | 158.2 | 186.6 |
| sgr colors | 173.1 | 223.6 |
| wide chars | 116.4 | 128.4 |
| cursor movement | 95.0 | 104.1 |
| dense unicode / emoji | 105.4 | 115.9 |
| mean | 117.8 | 137.7 |

(P1 の verify 実行だけ mean 72.0 だったが、直後の再実行は 135.3 でノイズ。)

## e2e(alacritty 比)
| workload | baseline | P1 | P2 | P3 | 最終 |
|---|---|---|---|---|---|
| plain | 1.11 | 1.04 | 0.91 | 0.87 | 0.94 |
| colored + wide | 1.20 | 1.19 | 1.12 | 1.10 | 1.02 |
| fullscreen | 1.05 | 1.05 | 1.07 | 1.03 | 0.95 |
| vim-like SGR | 1.11 | 1.05 | 1.12 | 1.06 | 1.18 |
| vim-like SGR(BSU/ESU) | 0.93 | 0.89 | 0.87 | 0.88 | 0.93 |

最終の追加 2 回: fullscreen 1.08 / 1.45、vim-like 1.03 / 1.37。0.05〜0.1 程度の差は判断できない。

## frame pacing(`--smoke`、読み取り→swap)
baseline p50 8ms / p99 100ms、P1 7 / 41、P3 6 / 42、最終 8 / 100(p99 は 1 フレームの外れ値)。M12 の 6 / 41 を下回る明確な改善は出ていない。最終の pacer: cost EMA 3.2ms、interval 8ms。

## Phase
- **P1** present を全画面 quad(gl_VertexID の 4 頂点ストリップ)へ。`glBlitFramebuffer` は削除。llvmpipe では差がほぼ出ない。
- **P2** `eglSwapBuffersWithDamage`(KHR 優先、無ければ EXT)を `c/fluorite_egl.cpp` の shim 経由で実行時検出。buffer age は swap 直前に記録。GLFW は EGL コンテキストを先に試す。部分更新の出力で swap の約 2/3 が damage 付き。`FLUORITE_SWAP_DAMAGE=0` / `FLUORITE_NATIVE_CONTEXT=1` で無効化。
- **P3** atlas の eviction をフレーム末尾へ。今のフレームで使ったグリフは対象外。予約 `capacity/4`(上限 256)で足りなければ従来のフレーム内 eviction にフォールバック。小さい atlas と大きい atlas の出力が同一であることをテスト。
- **P4** `FramePacer`: clamp(コスト EMA × 2, `FLUORITE_MIN_FRAME_MS` 既定 8, `FLUORITE_MAX_FRAME_MS` 既定 32)。1 MiB 以上の未処理出力で下限へ。llvmpipe ではコスト約 3ms で下限に張り付き、固定 8ms との差は出ない。

## 未確認
- 実 GPU(radeonsi)での present / swap の効果
- Wayland(EXT 版)での動作
- バックログは FIONREAD でなく読んだバイト数で近似
