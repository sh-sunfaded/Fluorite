# M14 report(実 GPU 低速化: swap interval の識別実測と対応)

環境: 実 GPU は AMD Radeon 860M(radeonsi)+ niri(Wayland)、llvmpipe は Xvfb。計測は 16 MiB の cat の wall(3 回の中央値)、比は fluorite / alacritty 0.17.0。

## 回帰条件(`m11-verify.sh`、各 Phase 後)
`--selftest` 全 PASS / parity テキスト 8 件 PASS / `check.mjs` ALL OK / dumps は baseline と byte-identical / `-Werror` 警告ゼロ。`--perf` の終了コード 1 は画面比較の既存 FAIL で baseline と同じ。

## 結論
- **H1 確証**: Wayland の `eglSwapBuffers` は interval 1 で vsync(16.7ms)にブロックし、単スレッドの PTY 読み取りも止まる。
- **最も効いた対応**: 出力バックログ中だけ swap interval を 0 に落とす適応。Wayland で 3.45 倍 → 1.87 倍。
- **残差(約 2 倍)の主因は起動コスト**: GLFW の Wayland 初期化が約 208ms(X11 は 7ms)。起動を除くとスループットは alacritty と同等。

## 識別実測
| 実測 | 実 GPU Wayland | llvmpipe |
|---|---|---|
| T4 swap 1000 回 interval 1(全面 / damage 付き) | 16.69 / 16.71 ms/swap | 0.142 / 0.142 |
| T4 swap 1000 回 interval 0(全面 / damage 付き) | 0.034 / 0.027 | 0.142 / 0.143 |
| T2 `FLUORITE_NO_PRESENT=1` | 429ms(通常 478ms) | 239ms(通常 248ms) |
| T3 `FLUORITE_SWAP_DAMAGE=0`(適応 on) | 484ms(既定 478ms) | 281ms(既定 248ms) |
| T3 同(適応 off) | 915ms(damage on 899ms) | 232ms / 271ms |
| T5 `FLUORITE_READ_ROUNDS=64` | 439ms | 259ms |
| T5 `FLUORITE_READ_BUF=262144` | 471ms | 262ms |

damage swap は逆効果ではない(H2 廃棄)。ラウンド数・バッファ拡大は効果が薄い(H1 と整合、適応 off で組み合わせても Wayland は約 1000ms のまま)。

## 計測マトリクス(alacritty 比、`big.txt`)
| interval | damage | 適応 | Wayland | llvmpipe |
|---|---|---|---|---|
| 1(既定) | on | on(自動) | 1.87(431ms) | 1.09 |
| 1 | on | off | 3.45(800ms) | 1.29 |
| 1 | off | on | 1.94 | 1.13 |
| 1 | off | off | 3.47 | 1.08 |
| 0 | on | – | 1.90 | 1.09 |
| 0 | off | – | 2.11 | 1.12 |

baseline(変更前)は Wayland 3.06(853ms)、llvmpipe 1.08。色付き 16 MiB は Wayland で適応 on 2.02 / off 5.65。llvmpipe の色付きは適応 on 1.28 / off 3.33 だが、alacritty 側も 302〜400ms とぶれ、この 1 回は信頼できない。

## 実装
- `FLUORITE_SWAP_INTERVAL`(既定 1)、`FLUORITE_SWAP_ADAPT=0` で適応無効。適応は EGL 直叩き経路でも効く(適応中の swap は 5ms)。
- 適応の判定は「前回 present 以降に 1 MiB 以上読んだ」または「swap 直前に PTY がまだ読める」。指示書の 1 MiB だけだと 1 フレームあたり約 350KB でほぼ発動せず、効果が出なかった(901ms)。
- 計測系: `FLUORITE_SWAP_BENCH=1` / `FLUORITE_NO_PRESENT=1` / `FLUORITE_READ_ROUNDS` / `FLUORITE_READ_BUF` / `FLUORITE_STARTUP_TRACE=1` / `FLUORITE_DEBUG_EGL=1`。

## 残差の所見(起動コスト)
`FLUORITE_STARTUP_TRACE=1`: Wayland は glfwInit + フォントが 208ms、ウィンドウ作成 48ms、`echo hi` の合計約 280〜300ms(X11 は 66ms)。大半は GLFW の Wayland が起動時にカーソルテーマ(`XCURSOR_THEME=Cecilia`)を全部読む処理で、存在しないテーマ名にすると 208ms → 48ms。起動を除くと fluorite 約 145ms / alacritty 約 154ms。スレッド禁止の制約下で fluorite 側からは消せないため修正は入れていない。`echo hi` の alacritty は 77ms と 261ms でぶれたので目安。

## Phase 4: `FLUORITE_NATIVE_CONTEXT=1` の `egl=false`
GLFW は context creation API を native にすると、Wayland の実体が EGL でも `glfwGetEGLSurface` を拒否する(GLFW_NO_WINDOW_CONTEXT、0x1000A)。display は取れ surface だけ 0 だった。GLFW から取れないときは `eglGetCurrentDisplay` / `eglGetCurrentSurface` を C shim で使うよう修正。Wayland の native でも `egl=true`、damage swap 18 回(既定と同じ)。X11 の native(GLX)は従来どおり `egl=false`。

## 未確認
- 5 種類の workload を Wayland で `parity.mjs --perf` 形式では再計測していない(16 MiB の cat 2 種類のみ)。
