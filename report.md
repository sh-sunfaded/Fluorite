# M11 report

## 回帰条件
- selftest: exit selftest exit=0 (PASS lines: 9, FAIL lines: 0)
- check.mjs: ALL OK
- parity テキスト: parity exit=0(sixel バッテリは削除したので 8 件)
- dumps(ベースライン比。`images: live=N placed=M bell=K` 行は sixel 削除で `bell=K` になったため正規化して比較):
```
same  alt-screen.dump
same  cursor-and-edit.dump
same  kitty-sync.dump
same  long-scroll.dump
same  ls-colors.dump
same  resize.dump
same  vi-search-keys.dump
same  wide-chars.dump
gone  sixel.dump (battery removed)
```

## --bench(MiB/s、ベースライン → M11 後)
| case | before | after | ratio |
|---|---|---|---|
| pure LF scroll (x CR LF) | 15.4 | 75.3 | 4.89x |
| ascii lines (scrolling) | 202.7 | 199.2 | 0.98x |
| sgr colors (scrolling) | 165.2 | 161.3 | 0.98x |
| wide chars (scrolling) | 127.6 | 115.0 | 0.90x |
| cursor movement | 73.3 | 89.4 | 1.22x |
| dense unicode / emoji | 108.8 | 107.8 | 0.99x |
| print ascii (no scroll) | 357.4 | 346.4 | 0.97x |
| print wide (no scroll) | 154.8 | 134.6 | 0.87x |
| LF (scroll) | 5.7 | 105.1 | 18.44x |
| CR LF + short text | 17.6 | 74.0 | 4.20x |
| SGR single (31m) | 233.4 | 248.2 | 1.06x |
| SGR reset (0m) | 214.0 | 221.3 | 1.03x |
| SGR multi (1;38;2;..;48;5;..) | 171.8 | 162.6 | 0.95x |
| CUP (10;20H) | 150.7 | 119.1 | 0.79x |
| CUF / CUU (C, A) | 128.0 | 122.8 | 0.96x |
| EL (K) | 11.8 | 19.8 | 1.68x |
| OSC title | 17.5 | 16.1 | 0.92x |

(純 LF の before は、ベースラインのバイナリに bench ケースだけ足して 3 回測った値。)

## release-fast と release-full(M11 Phase 2 後)
bench 平均 126 → 131〜139 MiB/s(約 +4〜10%)。パーサ単体は print で約 2 倍だが、Grid 込みでは差が小さい。最終バイナリは release-fast。

## End-to-end (`cat` of a 16 MiB file inside the terminal under Xvfb with llvmpipe; wall time from spawn to exit, includes start-up; median of 3):

| workload | alacritty 0.17.0 | fluorite | ratio (fluorite / alacritty) |
|---|---|---|---|
| plain scrolling text | 0.22 s (exit 0) | 0.27 s (exit 0) | 1.26 |
| colored + wide text | 0.19 s (exit 0) | 0.26 s (exit 0) | 1.40 |
| fullscreen scroll (A-Z x 80, vtebench scrolling_fullscreen) | 0.23 s (exit 0) | 0.25 s (exit 0) | 1.09 |
| vim-like SGR frames (medium_cells) | 0.14 s (exit 0) | 0.60 s (exit 0) | 4.16 |
| vim-like SGR frames in BSU/ESU (2026) | 0.14 s (exit 0) | 0.19 s (exit 0) | 1.40 |

Frame pacing (`FLUORITE_FRAME_STATS=1 fluorite --smoke` with the vim-like SGR stream looping in the PTY; software GL, so absolute numbers are pessimistic):

vim-like SGR frames:

```
frame stats: PTY read -> swapBuffers latency, 67 sample(s), p50=3ms p99=100ms max=100ms
    2 ms      33 ########################
    3 ms       9 ######
    4 ms       2 #
    7 ms       1 #
    9 ms       1 #
   19 ms       1 #
   32 ms       1 #
   34 ms       5 ###
   35 ms       4 ##
   37 ms       2 #
   38 ms       1 #
   42 ms       1 #
   43 ms       1 #
   45 ms       1 #
   48 ms       1 #
   50 ms       1 #
   59 ms       1 #
  100+ms       1 #
```

same, in BSU/ESU:

```
frame stats: PTY read -> swapBuffers latency, 4 sample(s), p50=100ms p99=100ms max=100ms
  100+ms       4 ##################################################
```


