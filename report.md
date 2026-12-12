# v0.1 検収レポート(対象 35fd031)

環境: llvmpipe は Xvfb、実 GPU は AMD Radeon 860M(radeonsi)+ niri(Wayland)。

## 1〜2. ビルド・静的検査・パリティ
| 項目 | 結果 |
|---|---|
| `rm -rf target/out` からのビルド | 警告・エラー 0 |
| `check.mjs` | ALL OK |
| `--selftest`(nix の外、3 回連続) | 3 回とも exit 0、PASS 9 / FAIL 0 |
| parity テキスト 8 件 | 全 PASS |
| `--save-dumps` 2 回の比較 | 8 バッテリとも byte-identical |

## 3. ベンチと e2e
`--bench`(MiB/s): pure LF 70.9 / ascii 194.3 / sgr 222.3 / wide 129.8 / cursor 96.4 / unicode 110.9 / mean 137.4

e2e(alacritty 0.17.0 比、`--perf` 3 回の中央値)
| workload | llvmpipe | 実 GPU Wayland(範囲) |
|---|---|---|
| plain | 0.94 | 3.85(1.55〜4.54) |
| colored + wide | 1.17 | 3.89(2.11〜4.13) |
| fullscreen | 1.06 | 3.78(2.38〜3.99) |
| vim-like SGR | 1.09 | 4.41(3.27〜4.81) |
| vim-like SGR(BSU/ESU) | 0.88 | 2.27(2.25〜2.31) |

`--perf` の終了コード 1 は画面比較の既存 FAIL 4 件による(baseline と同じ)。Wayland 計測は parity.mjs の環境変数を差し替えた一時コピーで実施(削除済み)。

### Wayland が遅い原因
swap interval 1 だと Wayland の `eglSwapBuffers` が vsync(約 16ms)でブロックし、スレッドを作らない fluorite はその間 PTY を読めない。16 MiB の `cat`: swap 429ms / 40 フレーム、feed 145ms、render 36ms、wall 約 0.8s(alacritty 0.22〜0.27s)。一時的に interval 0 にすると 0.43〜0.45s(約半分)、それでも alacritty の約 2 倍。実験用の変更は戻してある。対応案: swap interval の env 化 / 既定 0 の検討。

## 4. Wayland + radeonsi の smoke
- `--smoke` 全行 OK、exit 0。frame stats は p50 16ms / p99 17ms(vsync 張り付き)。外れ値の smoke では p99 100ms。
- 部分更新負荷での swap: 既定 damage 付き 20 / 全面 12(62%)、`FLUORITE_SWAP_DAMAGE=0` は 0 / 33、`FLUORITE_NATIVE_CONTEXT=1` は 0 / 32(`egl=false`)。
- Mesa の Wayland EGL は EXT 版と KHR 版の両方を公開。shim は KHR を先に取るので実際に使われるのは KHR 版。
- `FLUORITE_NATIVE_CONTEXT=1` は Wayland でも `egl=false` になり damage 付き swap が使われない(原因未調査)。
- 未実施: Wayland 上の見た目のピクセル比較(`niri msg action screenshot-window` はクリップボードを書き換えるため不使用)。

## 5. 画面差分 4 件(目視)
レイアウト・文字・色・背景は一致。グリフ以外の差異が 3 件:
- カーソル: ls-colors / wide-chars で alacritty は中空(非フォーカス)、fluorite は塗りつぶし。Xvfb で WM 無しの影響の可能性、未切り分け。
- 下線の位置: ls-colors の `underline` で 1〜2px ずれ。
- vi-search-keys: alacritty は 1 行目に `[2/30]` 風の枠(検索マッチ数表示と思われる)を出すが、fluorite には無い(オーバーレイは最下行のみ)。
- long-scroll はグリフ差のみ(fluorite のほうが細い)。

## 6. 安定性(Wayland、実 GPU)
16 MiB の cat を含む負荷を 5 回: すべて exit 0、wall 2〜3s、peak RSS 273 MiB。クラッシュ無し(coredump 回収は不要)。60 秒連続負荷でも RSS 273 MiB で頭打ち。Boehm 初期ヒープ 128 MiB は反映(`Grow heap to 131072 KiB`)。上限 1 GiB は設定の存在と RSS の頭打ちしか確認していない。

## その他
- `--smoke` で無限 `cat` を流すと、M7 の検索・vi の操作中に feed が極端に遅くなる(33 MB で約 15s)。Xvfb / Wayland 共通、原因未調査。
