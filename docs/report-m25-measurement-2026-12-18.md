# M25 計測報告: 起動・RSS・idle の帰属(案D 第1段)

作業指示書: [M25-作業指示書.md](../M25-作業指示書.md)(§0〜§9)
測定日: 2026-12-19(ファイル名は指示書の指定に従い `2026-12-18` とする)
基準: main @ 942d4518(PR #26 マージ済み。head `57424062` を確認)
公開データ: [m25-results/](m25-results/)(パス・ユーザー名・ホスト名を除いた集計のみ)

この報告は**計測だけ**を扱う。Fluorite の実装は変更していない(`git diff -- src c build.sbt flake.nix flake.lock nix project` は空)。

---

## 0. 要約

| 区分 | 内容 |
|---|---|
| 測ったこと | 起動 20 回マトリクス(M1〜M4, C1, F1)、G1〜G4 の 16 MiB cat + 300 s idle、I1 の idle tick、C2/F2 の open 計数と I2 の poll 計数(LD_PRELOAD による代替) |
| 測れなかったこと | M5(OS 再起動、許可なし)、strace・perf による計数(ツール未導入、sudo 不使用)、nix による再現ビルド(nix 不在)。詳細は §10 |
| 主な結果 | cat で anon が約 +64 MiB 増え、その後 idle 中に約 0.3 MB/s で伸びて、128 MiB 閾値の GC #2 で止まる(再現 4/4)。idle の main thread は約 64 回/秒の起床、CPU は約 4 ms/s。GLFW パッチ版は中央値で約 9 ms 短いが範囲が重なり、kuraokami 対照では約 1 ms の揺れ。カーソルテーマの open は 487 → 231 件(3 回とも同じ値) |
| 判断ゲート | §9。16 ms 主ループの書き換えは、起床回数は支持するが CPU の主因は未確立。RSS 削減策としての主張は支持されない。GLFW 遅延読込は方向のみ、効果は未確定。フォント全走査の復活はしない。スクロールバック圧縮は保留 |

---

## 1. P0 共通条件

### P0-1 Fluorite とビルド、読み込まれたライブラリ

| 項目 | 値 |
|---|---|
| コミット | `942d4518e26318adce7bdad31c4a0d7a744d11ee16884f41ed65b392ae7e1ba0`(main 先端、作業開始時点) |
| ビルド方法 | `sbt nativeLink`(nix は本機に無いため不使用)。`-lglfw` 解決のため、`libglfw.so.3` へのシンボリックリンクを置いた一時ディレクトリを `LIBRARY_PATH` に渡した |
| バイナリ SHA-256 | `7e38e2b4d9a2031342397590799f62f7bc9f98cb2d9a7c66631d744716a7bb63`(全 A/B の全回で同一のバイナリを使用) |
| `ldd` の解決先 | `libglfw.so.3` → `/lib64/libglfw.so.3`(Fedora `glfw-3.4-8`)、`libEGL.so.1`/`libGL.so.1` → `/lib64`、`libfreetype.so.6`、`libfontconfig.so.1`、`libgc.so.1`(bdw-gc 8.2.6) |
| `/proc/<pid>/maps` で確認 | 6 本のマトリクスの Fluorite 全 120 回で `libglfw.so.3.4` を確認。読み取りは終了直前の unmap を避けるため、全回の読み取りの和を取った |
| GLFW の版と由来 | (a) 既定のシステム版: Fedora パッケージ 3.4-8。SHA-256 prefix `9db209a3b9bf`。**パッチ適用状態: 不明**。パッケージ内の変更の有無を確かめておらず、`nm -D` では内部シンボルが隠れていて判定できない。未適用だったとは断定しない。(b) C1 用の自ビルド: upstream 3.4.0(`7b6aead`)から `libglfw.so.3.4` を作成。未パッチ版の SHA prefix `6f8d84656ac3`、パッチ版の SHA prefix `661160f966e4`。`nix/glfw-lazy-cursor.patch` は `git apply --check` で衝突なく適用した |
| v3〜v5 のローカル GLFW | リポジトリ外にある端末比較用の GLFW ソースは upstream の clean な 3.4.0 で、`git status` は空。ただし v3〜v5 の測定時に実際に読み込まれた GLFW の記録は本環境に無いため、**適用状態は「不明」のまま**。未適用だったとは扱わない |

### P0-2 ホストの状態

| 項目 | 値 |
|---|---|
| CPU | AMD Ryzen 5 5600X(6C/12T) |
| 周波数制御 | `amd-pstate-epp`、全 12 コアとも `powersave`。Dec 16 の端末比較報告の `performance` とは異なる。v5 の powersave を既定とみなさず、本計測では実値をそのまま記録 |
| カーネル / OS | `7.3.9-300.fc45.x86_64`、Fedora Linux 45(Dec 16 の端末比較は `7.3.8`) |
| セッション / コンポジタ | KDE Plasma、Wayland(`kwin_wayland`、XWayland あり) |
| GPU / Mesa | AMD Radeon RX 5500 XT(radeonsi, navi14)、Mesa 26.3.2 |
| 関連する環境変数 | `GC_*`、`FONTCONFIG_FILE`、`LD_LIBRARY_PATH`、`MESA_*`、`XCURSOR_*` はいずれも未設定(測定ごとに明示指定) |
| 同時に動いているアプリ | 未列挙。デスクトップ常駐アプリは停止させていない |
| モニタ | 記録していない |

### P0-3 キャッシュ状態の命名

| 名前 | 定義と検証 |
|---|---|
| M1 warm | 同じ条件で 1 回起動してから測る(全測定の既定) |
| M2 file-cold | フォント・fontconfig キャッシュ・両バイナリ・`ldd` のライブラリに `posix_fadvise(DONTNEED)`。**部分的にしか効いていない**(§4) |
| M3 shader cold | `MESA_SHADER_CACHE_DIR` を空の一時ディレクトリにする。変数名は Mesa 公式文書で確認(https://docs.mesa3d.org/envvars.html、"latest"、`MESA_SHADER_CACHE_DIR` は `$MESA_SHADER_CACHE_DIR/mesa_shader_cache` に保存)。`MESA_SHADER_CACHE_SHOW_STATS=true` で hit/miss を確認 |
| M4 fontconfig cache cold | `XDG_CACHE_HOME` を空の一時ディレクトリにする。既存キャッシュは削除していない。キャッシュは一時ディレクトリに再生成されることを確認。v4 の T3 と同じ操作かは、本リポジトリに T3 の定義が無いため**確認していない**。システム側の `/var/cache/fontconfig` は読まれたままなので、「完全な OS 起動直後の cold」ではない |
| M5 full cold | **未実施**(§10) |
| M6 | `/proc/<pid>/io` の `rchar`/`read_bytes` を各回で取得(`read_bytes` は全回 0) |

### P0-4 比較対象の kuraokami

| 項目 | 値 |
|---|---|
| バイナリ SHA-256 | `ea82d83d34882c80d4aa3ce5de29dbed16d904489a7fee45219b40fe557cc405` |
| リポジトリ HEAD | `1f03b6c`。端末比較報告の `b59f2d2` とは異なる。ビルド時期が違う可能性があり、この SHA で測ったことを明記する |
| GLFW | リンクしていない(`/proc` に `libglfw` なし) |

---

## 2. 命令と測定方法

- 起動時間の端点: `<fluorite-out> -e true`(窓を開き、子が終わると閉じる)。`kuraokami -e true` も同じ端点。Python の `subprocess` で起動から終了までの wall time を取り、`/proc/<pid>/maps`・`/proc/<pid>/io` を約 2 ms 間隔で読んだ。
- 20 回マトリクス: 条件 A/B を交互に入れ替え、各スロットで Fluorite と kuraokami を同じ条件で起動。実行順もスロットごとに交互。A と B は各 10 回。全測定値・中央値・範囲・順序は `startup-matrix-runs.csv` にある。
- G の共通シナリオ: `fluorite-out -e sh -c 'sleep 3; date > start; cat 01-ascii-lf.bin; date > end; sleep 300'`。入力は `payloads/01-ascii-lf.bin`(16 MiB、`MD5SUMS` と一致を確認)。cat は 3.19〜3.35 s(約 0.15 s で完了)。サンプリングは 1 秒ごと(`/proc/<pid>/status`、`smaps_rollup`、各スレッドの `stat` と `status` の ctxt)。GC ログは `GC_PRINT_STATS=1` と `GC_LOG_FILE=<raw>/gc.log` を組で使い、50 ms ごとに増分を読んで時刻を付けた。`SCALANATIVE_GC_LOG_LEVEL` は使っていない。
- 計数(C2/F2/I2): strace が無いため、`LD_PRELOAD` の小さな共有ライブラリで `open`/`openat`/`fopen`(64 ビット系を含む)と `poll`/`ppoll`/`epoll_wait` を、スレッド名付きで記録した。**strace の代替であり、同じ機器ではない**。計数の回は時間の測定に使っていない。
- GC の環境変数の意味は bdwgc の公式文書(https://github.com/bdwgc/bdwgc/blob/master/docs/environment.md、master 版)で確認。`GC_INITIAL_HEAP_SIZE` は k/M/G の接尾辞を受ける。`GC_FREE_SPACE_DIVISOR` は「大きいほど領域が減り GC の頻度が増える」と記載されるが、既定値は文書に無い。既定 3 は本リポジトリの `docs/development.md` の記載による。

使用した主な命令(要点のみ。パスは `<repo>`/`<raw>` と略す):

```text
sbt nativeLink                       # LIBRARY_PATH に libglfw.so の symlink を追加
<fluorite-out> --smoke               # 動作確認(GUI スモーク OK)
<fluorite-out> -e true               # 起動端点
LD_LIBRARY_PATH=<glfw>/build/src     # C1 の GLFW 差し替え
FONTCONFIG_FILE=<minimal.conf>       # F1 の最小設定
GC_PRINT_STATS=1 GC_LOG_FILE=<raw>/gc.log    # G1
GC_FREE_SPACE_DIVISOR=1              # G3
GC_INITIAL_HEAP_SIZE=32M             # G4
LD_PRELOAD=<m25trace.so> M25_TRACE_LOG=<raw>/...  # C2/F2/I2 の計数(別回)
```

---

## 3. 起動の 20 回マトリクス(中央値・範囲は秒、A/B は各 10 回)

| 比較 | 条件 | Fluorite 中央値 (範囲) | kuraokami 中央値 (範囲) | Fluorite/kuraokami |
|---|---|---|---|---|
| M1 | warm(20 回) | 0.2732 (0.2594–0.2809) | 0.0653 (0.0605–0.0714) | 4.18 |
| M2 | A: warm | 0.2721 (0.2644–0.2795) | 0.0642 (0.0602–0.0666) | 4.24 |
| M2 | B: file-cold(部分的) | 0.3162 (0.3084–0.3215) | 0.1076 (0.1057–0.1138) | 2.94 |
| M3 | A: shader warm | 0.2731 (0.2674–0.2802) | 0.0662 (0.0603–0.0703) | 4.13 |
| M3 | B: shader cold | 0.2711 (0.2602–0.2804) | 0.0679 (0.0644–0.0710) | 3.99 |
| M4 | A: fontconfig warm | 0.2754 (0.2613–0.2812) | 0.0641 (0.0604–0.0694) | 4.30 |
| M4 | B: fontconfig cold | 0.2704 (0.2604–0.2820) | 0.0670 (0.0584–0.0692) | 4.04 |
| C1 | A: GLFW 未パッチ | 0.2636 (0.2589–0.2770) | 0.0653 (0.0628–0.0691) | 4.04 |
| C1 | B: GLFW パッチ | 0.2545 (0.2498–0.2698) | 0.0662 (0.0606–0.0693) | 3.84 |
| F1 | A: 既定 fontconfig | 0.2661 (0.2608–0.2794) | 0.0649 (0.0630–0.0684) | 4.10 |
| F1 | B: 最小 fontconfig | 0.2698 (0.2500–0.2770) | 0.0621 (0.0610–0.0669) | 4.35 |

各 A/B の全測定値は `m25-results/startup-matrix-runs.csv` にある。M1 の kuraokami は `glfw_variant` が `none` で正しい(GLFW 非リンク)。

---

## 4. M: cold の分離

- **M1 warm**: 上表。
- **M2 file-cold(部分的)**: 対象 267 ファイル(両バイナリ、`ldd` のライブラリ、フォント、fontconfig キャッシュ)に `DONTNEED` を発行し、`mincore` で常駐ページを数えた。`fincore` は `cachestat` の権限不足(`Operation not permitted`)で使えなかった。結果: 常駐ページ 37,958 → 35,192 で、**216 / 267 ファイルが捨てられなかった**。共有されているライブラリ(libc、libGL、libEGL など)とデスクトップが使うフォントが残るためと見られる。つまりこれは「完全な cold」ではない。両アプリとも約 44 ms 遅くなったが、kuraokami も同程度に遅くなっており、Fluorite 固有の効果とは見なせない。
- **M3 shader cold**: 効いている(warm 側は hit 11 / miss 0、cold 側は hit 4 / miss 7 の実行を確認)。壁時計の差は無い(0.2731 対 0.2711)。
- **M4 fontconfig cold**: 効いている(一時 `XDG_CACHE_HOME` の下に `fontconfig/` が再生成された)。壁時計の差は無い(0.2754 対 0.2704)。
- **M5 full cold**: 未実施(§10)。

---

## 5. C: GLFW とカーソル

- **C1 (GLFW の A/B)**: 同じ Fluorite バイナリ。`LD_LIBRARY_PATH` で自ビルドの未パッチ版とパッチ版を交互に差し替えた。各回で `maps` を確認し、A の 10 回は未パッチ版、B の 10 回はパッチ版が載っていた。中央値の差は **−9.1 ms(−3.5%)**。範囲は重なる(A 0.2589–0.2770、B 0.2498–0.2698)。対照として kuraokami(GLFW 非リンク)は +0.9 ms しか動かなかった。**方向は一致するが、n=10 では効果を確定できない**。
- **C2 (カーソルテーマの open)**: 計数は LD_PRELOAD による(strace の代替)。`/cursors/` を含むパスの open は、**未パッチ 487 件(一意 180)、パッチ 231 件(一意 116)**。3 回とも同じ値。全件が主スレッド `fluorite-out`。当初の計数では `/cursors/` を含まない GTK のアイコンテーマ(`icon-theme.cache`、`window-*-symbolic.svg` など)も「カーソル」として数えていたが、これは誤りだったので破棄した(§11)。
- 仮説「パッチ済みで開く回数が 0 件になる」は**支持されなかった**。パッチ版でも 231 件開く。測定値は仮説に合わせて書き換えていない。
- XCURSOR_PATH / XCURSOR_SIZE の追加条件は実施していない(C1/C2 と混ぜない方針のため、別回の作業とする)。

---

## 6. F: fontconfig と FreeType

- **F1 (設定の A/B)**: 既定の設定と最小設定(`<dir>` を `google-noto`、`google-noto-sans-mono-cjk-vf-fonts`、`google-noto-color-emoji-fonts` の 3 つに限り、`monospace` を Noto Sans Mono に別名)。中央値の差は **+3.7 ms**、範囲は重なる。kuraokami は −2.8 ms。**明確な差は無い**。
  - 解決されたフォントの比較(`fc-match`):
    - 通常・太字・ja(`NotoSansMonoCJK-VF.ttc`)・文字コード U+3042 は両設定で同じ。
    - **斜体・太字斜体は両設定とも `NotoSansMono-Regular.ttf` になる**。斜体の面がこの機器に無いため。環境の事実として記録する。
    - **絵文字(U+1F600): 既定は `DejaVuSans.ttf`、最小設定は `Noto-COLRv1.ttf` になる。表示の変化があるため、起動時間だけで採用判断しない。**
- **F2 (スレッド別の open)**: 既定設定では、フォント関連の open が `fluorite-out` に 8 件、`bwrap`(LD_PRELOAD を継承した子孫プロセス)に 5 件。最小設定では `fluorite-out` に 8 件のみ。`bwrap` の起動元と目的は**未確認**。v4 の「別スレッド 419 件」は、この回の計数では再現されなかった(対応する記録が無く、比較できない)。
- **F3 (フォントファイルの open)**: 既定 8 件・一意 6 ファイル(AdwaitaMono、DejaVuSansMono 系、NotoSans 系など)、最小 8 件・一意 5 ファイル。設計上の約 7 ファイルは期待値であり、本計測の値とは別に扱う。`/proc/maps` の数(1〜6)は FreeType が `mmap` しない場合を取り逃すため、F3 の代理にしない。

---

## 7. G: GC とメモリ(16 MiB cat + 300 s idle)

| 条件 | 回 | cat 前 RSS (KB) | 終端 RSS (KB) | 匿名 (KB) | GC の時刻(cat 後、s) | RSS の停止 (s) |
|---|---|---|---|---|---|---|
| 既定(128 MiB) | run1 | 120,024 | 256,088 | 168,004 | #2 at 271.3 | 272.0 |
| 既定(128 MiB) | run2 | 119,584 | 255,708 | 167,616 | #2 at 263.4 | 264.0 |
| `GC_FREE_SPACE_DIVISOR=1` | run1 | 120,380 | 256,460 | 168,012 | #2 at 257.1 | 258.0 |
| `GC_FREE_SPACE_DIVISOR=1` | run2 | 120,144 | 256,188 | 168,008 | #2 at 261.8 | 262.0 |
| `GC_INITIAL_HEAP_SIZE=32M` | run1 | 120,048 | 152,256 | 64,160 | 81.4, 163.1, 244.9(周期的) | (平坦) |
| `GC_INITIAL_HEAP_SIZE=32M` | run2 | 120,116 | 152,304 | 64,152 | 79.0, 161.5, 244.1(周期的) | (平坦) |

- **cat の効果**: cat の窓(3.2〜3.35 s)の直後に、RSS が約 **+64 MB**(匿名 約 32 → 96 MB)増える。cat の入力 16 MiB の約 4 倍。増えた原因がスクロールバックかどうかは**未確認**。
- **cat 後の伸び**: 既定設定では、idle 中に約 0.3 MB/s で RSS が伸び続け、GC #2 の直後(0.2〜1 s 以内)に止まる。既定と divisor=1 の 4 回すべてで同じ関係が見られた。GC #2 は、初期ヒープ 128 MiB を割り当て量が超えた時に起きた(ログ上 133,754,624 バイト)。これは `GC_INITIAL_HEAP_SIZE` の閾値に対応する。
- **G2(RSS の内訳)**: `smaps_rollup` は読めた。終端では匿名 168 MB、ファイル由来は約 88 MB。`VmHWM` は終端の RSS と一致。
- **G3(divisor = 1)**: 2 回とも終端 RSS は 256 MB で、既定と変わらない。GC #2 は 257〜262 s で、既定の 264〜272 s とあまり違わない。**この窓では GC が 2 回しか起きないため、divisor は効いていない**。G1 で「RSS の停止と GC の周期」が見られたので G3 を実施したが、結果は「RSS の高さを変えない」。
- **G4(initial heap = 32 MiB)**: ログで `Grow heap to 32768 KiB` を確認し、環境変数が効いていることを確かめた。cat 直後に約 +31 MB 増えた後は平坦(終端 152 MB、匿名 64 MB)。GC は約 82 s ごとに起き、1 回あたり約 23 MB を解放した。起動時間は G4 の項目ではないので測っていない。
- **参考値の比較**: v5 の「cat 後約 124 s」に対し、本環境の RSS 停止は 264〜272 s。値が違うのは、カーネル、GPU/Mesa、GLFW の版などの環境差とみられる。同じ機械内で比べた値ではないので、値の差を効果とは扱わない。

---

## 8. I: idle

| 項目 | 結果 |
|---|---|
| I1 起動直後 60 s(5〜65 s、cat なし) | main thread `fluorite-out`: 63.7 回/秒(自発的な文脈切替)、CPU 3.67 ms/s。他のスレッドはほぼ 0(`blocking-1` 2 回/秒) |
| I1 cat 後 60 s(cat 終了 +5〜+65 s) | 既定(run2): 63.6 回/秒、4.0 ms/s。32M: 63.7 回/秒、3.5 ms/s。div=1: 63.7 回/秒、3.8 ms/s。GC マーカーの CPU は各窓で 0 |
| I2 poll 系の呼び出し(60 s、起動直後、LD_PRELOAD) | `fluorite-out` 7,782 回(約 130 回/秒)、`gdbus` 446 回。strace は使えず、LD_PRELOAD は libc の入口のみを数える。計数時のオーバーヘッドも含まれる。起床 63.7 回/秒に対して約 2 倍なので、1 回の周期に複数の poll 系が対応する可能性がある(未確認) |
| I3 | `perf` は未導入で、sudo も使わない。代理として `/proc` の自発的な文脈切替の回数(63.7/秒)を記録。`perf stat` の値とは同じではない |
| I4 | 点滅は既定で `Off`(`Config.scala` の既定値)。子プロセスが点滅の制御列を出すかは確認していない(計測の入力に含めていない)。窓のフォーカスは記録していない(未測定) |
| I5 | GC の時刻と idle の tick は、tick が連続的に起きるので、対応を検定する形になっていない。GC は割り当て量の閾値で起き(既定は 128 MiB、32M では約 82 s ごと)、tick とは独立。I5 から言えるのは「idle 中の割り当てが GC の周期を決める」までで、tick との対応は測れていない |

---

## 9. 判断ゲート(指示書 §8)

1. **16 ms 主ループの書き換え**: 起床回数は 63.7 回/秒で、16 ms 周期(62.5 回/秒)と整合する。ただし、CPU は約 4 ms/s(約 0.4%)と小さく、その中の作業の帰属は `perf` 無しでは未確認。**起床は支持するが、CPU の主因は未確立**。別ブランチで検討する根拠としては不十分。
2. **RSS 削減策としての主張**: **支持されない**。G1 では RSS の停止と GC #2 が一致したが、I5 は tick と GC の対応を示せていない。RSS 効果は主張しない。
3. **GLFW 遅延読込**: C1/C2 の同一バイナリの A/B で、中央値 −9.1 ms、カーソル関連の open が 487 → 231 件。方向は一致するが、n=10 で範囲が重なるので、効果は確定していない。v4 の 15.6 ms は使っていない。次に進めるなら、n を増やすかどうかの判断が必要。
4. **フォント全走査**: 無いという判定を変えない。F1 に明確な差は無い。全走査の遅延化は復活させない。
5. **スクロールバック圧縮**: 保留のまま。cat で匿名メモリが約 64 MB 増えたが、その大部分がスクロールバックであることは示されていない。
6. **案D 第2段の計装**: 本報告の後、別ブランチ・別作業指示書で行う。

---

## 10. 測れなかったこと(理由つき)

| 項目 | 理由 |
|---|---|
| M5 完全な cold(OS 再起動直後) | 再起動には本人の明示的な許可が必要。許可を得ていないので未実施 |
| C2/F2/I2 の strace 計数 | `strace` が未導入。sudo も使わない。代わりに LD_PRELOAD で計数(別の計器)。libc の内部呼び出しや、直接の syscall は取り逃す可能性がある |
| I2 の syscall 計数 | 同上 |
| I3 `perf stat` | `perf` が未導入で、権限も無い。代理として `/proc` の文脈切替を記録 |
| G/cold の fincore | `fincore` は `cachestat` の権限不足で失敗。代わりに `mincore` で常駐ページを数えた |
| nix による再現ビルド | nix が無い。`sbt nativeLink` とシステムのライブラリで作成。nix 版とは同一ではない |
| C1 の追加条件(XCURSOR_PATH/SIZE) | 今回は実施せず(C1/C2 と混ぜない方針) |
| I4 窓のフォーカス | フォーカスを取るための仕組みが無い |
| 斜体フォント | 本機にこのモノスペースの斜体面が無く、表示の差は測れない |
| v3〜v5 の比較 | 本環境に v3〜v5 の生データが無く、同じ機械での比較はできない。数値の参照だけに留める |
| 「bwrap」の起動元 | 未確認 |
| Mesa の版との対応 | 公式文書は "latest" 版を参照。本機の Mesa 26.3.2 との版の対応は確認していない |

---

## 11. 測定中に直した誤り(記録として残す)

- **GLFW の読み取り**: 当初は `/proc/<pid>/maps` の最後の読み取りだけを使ったため、終了間際に unmap された GLFW を取り逃し、約 15% の回で GLFW が記録されなかった。全回の読み取りの和に直し、全 40 回で確認した。それ以前の全マトリクスは捨てて再測定した。
- **cat run1 の生データ**: 「run1」という名前を cat と idle の両方に使い、idle の測定が cat の生データを上書きした。idle の結果は `G-idle-run1` に移し、cat run1 は同じ条件で再測定した。上書き前の一回目の値(GC #2 at 243.7 s)は再現できないため、報告には使っていない。
- **C2 の計数**: 最初の LD_PRELOAD は `fopen64`/`openat64` を傍受していなかった。その結果 34 件という誤った値が出た。さらに、「cursor」の判定に `/icons/` を含めていたため、GTK のアイコンテーマ 34 件を数えていた。どちらも修正し、`/cursors/` だけの値(487 対 231)を採用した。

---

## 12. 公開データ

`docs/m25-results/`:

- `startup-matrix-runs.csv`: 20 回マトリクスの全測定値(マトリクス、スロット、条件、アプリ、順序、wall、終了コード、GLFW の由来、SHA-256 の先頭 12 桁、読み込まれたフォント数、`read_bytes`)
- `startup-matrix-summary.csv`: 中央値・範囲・比
- `m2-residency-after-fadvise.csv`: M2 の常駐ページ
- `g-rss-per-second.csv`: G の 1 秒ごとの RSS と匿名メモリ(パスなし)
- `g-summary.csv`: G の要約
- `counts-c2-f2-i2.csv`: C2/F2/I2 の計数
