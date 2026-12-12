# fluorite parity report

binary: /home/user/IdeaProjects/Fluorite/target/out/native0.5/scala-3.9.0/fluorite/fluorite-out
date: 2026-12-12

## text level (`--dump`: reproducibility + expected content)

| battery | result | detail |
|---|---|---|
| ls-colors | PASS | 色付きの ls 風の出力(SGR 16 色 / 256 色 / truecolor / 太字 / 下線) |
| long-scroll | PASS | 画面を何倍も超える出力(スクロール + 履歴) |
| wide-chars | PASS | 全角(日本語・韓国語)と半角の混在、行末での折り返し |
| alt-screen | PASS | 代替画面アプリ(less / vim 相当): 1049 + 画面全体の描画 + スクロール領域 |
| cursor-and-edit | PASS | カーソル移動・消去・挿入/削除(CUP/ED/EL/ICH/DCH/IL/DL/ECH/REP/タブ) |
| sixel | PASS | sixel 画像(alacritty は未対応のため、画像部分の差は想定内) |
| kitty-sync | PASS | kitty keyboard / 同期出力の送出(画面には出ない: モードが正しく記録され、描画が崩れないこと) |
| resize | PASS | リサイズ(80 桁と 40 桁で同じ長い 1 行を流し、結合した文字列が一致すること) |
| vi-search-keys | PASS | vi モード + 検索のキー列(Ctrl+Shift+Space, k k 0 w / Ctrl+Shift+F)。最下行は fluorite のオーバーレイがあるので比較から除く |

## visual comparison (Xvfb :97, software GL; alacritty alacritty 0.17.0)

Tolerant diff = pixels whose largest channel difference is > 32 (anti-aliasing noise is below that); strict diff = any difference.

| battery | result | window (alacritty / fluorite) | tolerant diff | strict diff | classes (tolerant px) |
|---|---|---|---|---|---|
| ls-colors | FAIL | 720x432 / 720x432 | 1.337% (4158) | 2.880% | cursor=10, glyph=3383, background=765 |
| long-scroll | FAIL | 720x432 / 720x432 | 4.633% (14410) | 9.252% | glyph=11144, background=3266 |
| wide-chars | FAIL | 720x432 / 720x432 | 2.628% (8174) | 4.099% | cursor=9, glyph=6573, background=1592 |
| alt-screen | PASS | 720x432 / 720x432 | 0.635% (1974) | 1.366% | cursor=56, glyph=1500, background=418 |
| cursor-and-edit | PASS | 720x432 / 720x432 | 0.469% (1460) | 0.786% | cursor=12, glyph=1182, background=266 |
| sixel | PASS | 720x432 / 720x432 | 0.699% (2174) | 0.950% | cursor=59, image=1059, glyph=920, background=136 |
| kitty-sync | PASS | 720x432 / 720x432 | 0.332% (1032) | 0.547% | glyph=876, background=156 |
| vi-search-keys | FAIL | 720x432 / 720x432 | 4.606% (13730) | 8.320% | glyph=11004, background=2726 |

## performance

`fluorite --bench` (VtParser + Grid only, no rendering, 32 MiB per case):

```
bench: ascii lines (scrolling)      32 MiB in 2.016 s = 15.9 MiB/s
bench: sgr colors (scrolling)       32 MiB in 7.067 s = 4.5 MiB/s
bench: wide chars (scrolling)       32 MiB in 2.107 s = 15.2 MiB/s
bench: cursor movement              32 MiB in 13.083 s = 2.4 MiB/s
bench: dense unicode / emoji        32 MiB in 2.122 s = 15.1 MiB/s
bench: mean 10.6 MiB/s
```

End-to-end (`cat` of a 16 MiB file inside the terminal under Xvfb with llvmpipe; wall time from spawn to exit, includes start-up; median of 3):

| workload | alacritty 0.17.0 | fluorite | ratio (fluorite / alacritty) |
|---|---|---|---|
| plain scrolling text | 0.40 s (exit 0) | 2.24 s (exit 0) | 5.67 |
| colored + wide text | 0.32 s (exit 0) | 4.04 s (exit 0) | 12.64 |

## summary

| battery | text level | visual |
|---|---|---|
| ls-colors | PASS | FAIL |
| long-scroll | PASS | FAIL |
| wide-chars | PASS | FAIL |
| alt-screen | PASS | PASS |
| cursor-and-edit | PASS | PASS |
| sixel | PASS | PASS |
| kitty-sync | PASS | PASS |
| resize | PASS | not run |
| vi-search-keys | PASS | FAIL |

