# M25 計測報告: 起動・RSS・idle の帰属(案D 第1段)

作業指示書: [M25-作業指示書.md](../M25-作業指示書.md)(§0〜§9)
測定日: 2026-12-19(ファイル名は指示書の指定に従い `2026-12-18` とする)
基準: main @ 942d4518(PR #26 マージ済み。head `57424062` を確認)
公開データ: [m25-results/](m25-results/)(パス・ユーザー名・ホスト名を除いた集計のみ)

この報告は**計測だけ**を扱う。Fluorite の実装は変更していない(`git diff -- src c build.sbt flake.nix flake.lock nix project` は空)。

この版は PR #27 の検収指摘(CHANGES REQUIRED)への修正版である。指摘ごとの対応は §11 と §12 に書く。

---

## 0. 要約

| 区分 | 内容 |
|---|---|
| 測ったこと | 起動の A/B マトリクス(M1 と C1・F1 は各 `app` × 条件 20 回、M2〜M4 は各 10 回)。16 MiB の cat と 300 s の idle(G1〜G4、同一の時間軸)。idle の起床と CPU(I1)。カーソル・フォント・poll の open/呼び出し計数(LD_PRELOAD による代替)。`read_bytes` と `rchar`(M6) |
| 測れなかったこと | M5(OS 再起動は許可なし)、strace・perf による計数(未導入、sudo 不使用)、nix による再現ビルド(nix 不在)、XCURSOR 条件、I4 のフォーカス、I5 の対応検定、v3〜v5 の生データ。詳細は §10 |
| 主な結果 | cat の窓で RSS が **54〜58 MiB**(anon も同程度)増える。その後 idle 中に約 301 KiB/s で伸び、GC #2 を含むか直後の 1 秒サンプルで増加が止まる(4 回中 4 回)。ただし因果は示していない。初期ヒープ 32 MiB では cat の窓で約 30 MiB 増え、その後は平坦。idle の主スレッドは約 61.4 回/秒の自発的な文脈切替で、CPU は 3.2〜4.1 ms/s。GLFW パッチ版は中央値で **−6.2 ms**(n=20)だが範囲が重なる。kuraokami の対照は +0.4 ms。パッチ版は `rchar` が約 8.05 MB 少ない。カーソルテーマの open は 487 → 231 件(3 回とも同じ値) |
| 判断ゲート | §9。6 つのゲートはすべて閉じたまま。16 ms 書き換えは起床回数と整合するが、起床の帰属が未測定。RSS 削減の主張は支持されない。GLFW 遅延読込は方向のみ。フォント全走査は復活させない。スクロールバック圧縮は保留 |

前版からの主な訂正: 起床の「63.7 回/秒」は主スレッドの値ではなかった(全スレッドの合計は 63.4 回/秒。主スレッドは 61.4 回/秒)。cat の増加「約 64 MB」は再現できず、54〜58 MiB に置き換えた。C1 の中央値差は n=10 の −9.1 ms から n=20 の −6.2 ms に変わった。`read_bytes` が全回 0 という記述は誤りで、M2 の cold 条件では両アプリとも 10 回すべて非零だった。

---

## 1. P0 共通条件

### P0-1 Fluorite とビルド、読み込まれたライブラリ

| 項目 | 値 |
|---|---|
| コミット | `942d4518e26318adce7bdad31c4a0d7a744d11ee16884f41ed65b392ae7e1ba0`(main 先端、作業開始時点) |
| ビルド方法 | `sbt nativeLink`(nix は本機に無いため不使用)。`-lglfw` 解決のため、`libglfw.so.3` へのシンボリックリンクを置いた一時ディレクトリを `LIBRARY_PATH` に渡した |
| バイナリ SHA-256 | `7e38e2b4d9a2031342397590799f62f7bc9f98cb2d9a7c66631d744716a7bb63`。全回で同一であることは、測定の開始時と終了時に同じ値を確認して示した。**行ごとに記録したのは C1 と F1 の追加 20 回分だけ**(`startup-matrix-runs.csv` の `binary_sha256` 列)。それ以外の行は `binary_sha_source` が「not recorded per run」 |
| 読み込まれたライブラリ(`/proc/<pid>/maps` の実パス) | `libgc.so.1.5.3`(`/usr/lib64`)、`libfontconfig.so.1.17.0`、`libfreetype.so.6.20.6`、`libEGL_mesa.so.0.0.0`、`libglfw.so.3.4`(`/usr/lib64`、通常の実行)。確認は `-e true` を 3 回、maps を終了まで読んで行った(`raw/libcheck`)。bdw-gc のパッケージ版番号は未確認 |
| `/proc/<pid>/maps` での GLFW 確認 | Fluorite の全 160 回(M1〜M4 は 80 回、C1 と F1 は各 40 回)で、GLFW の SHA-256 を記録した。読み取りは終了直前の unmap を避けるため、全回の読み取りの和を取った |
| GLFW の版と由来 | (a) 既定: Fedora パッケージ `glfw-3.4-8`、SHA-256 prefix `9db209a3b9bf`。**パッチ適用状態: 不明**。内部シンボルが `nm -D` で隠れるため判定できず、未適用とは断定しない。(b) C1 用の自ビルド: upstream 3.4.0(`7b6aead`)から作成。未パッチ版 SHA-256 `6f8d84656ac3fc5bce83d5ffb4892a712e837f850cbae6a7c9f2970fd35cf73b`。パッチ版 SHA-256 `661160f966e4ace363adb96bdbd5e4d8cd26d1783046ae432b8561830bc07c58`。パッチは `nix/glfw-lazy-cursor.patch` で、`git apply --check` で衝突なく適用できた |
| v3〜v5 のローカル GLFW | 端末比較用の GLFW ソースは upstream の clean な 3.4.0 で、`git status` は空。ただし v3〜v5 の測定時に実際に読み込まれた GLFW の記録は無いため、**適用状態は「不明」のまま**。未適用だったとは扱わない |

### P0-2 ホストの状態

| 項目 | 値 |
|---|---|
| CPU | AMD Ryzen 5 5600X(6C/12T) |
| 周波数制御 | `amd-pstate-epp`、全コア `powersave`。Dec 16 の端末比較報告の `performance` とは異なる。実値をそのまま記録した |
| カーネル / OS | `7.3.9-300.fc45.x86_64`、Fedora Linux 45(Dec 16 の端末比較は `7.3.8`) |
| セッション / コンポジタ | KDE Plasma(Wayland)。`kwin_wayland` 6.8.4、XWayland あり |
| モニタ | DP-1 が接続・有効。現在のモードは 1920x1080@100.00 Hz(`kscreen-doctor -o`)。測定中の変更は無し。測定後に確認した値で、測定中に記録した値ではない |
| GPU / Mesa | AMD Radeon RX 5500 XT(radeonsi, navi14)、Mesa 26.3.2 |
| 同時に動いているアプリ | 測定中には記録していない。測定後の `ps` の一覧では、デスクトップの常駐プロセス(`kwin`、`Xwayland`、`xwaylandvideobridge`、`dbus-broker`、`psimon`、`uresourced` など)と、測定用の端末。デスクトップ常駐アプリは停止させていない |
| 関連する環境変数 | `GC_*`、`FONTCONFIG_FILE`、`LD_LIBRARY_PATH`、`MESA_*`、`XCURSOR_*` は既定では未設定。測定ごとに明示した |

### P0-3 キャッシュ状態の命名

| 名前 | 定義と検証 |
|---|---|
| M1 warm | 同じ条件で 1 回起動してから測る(全測定の既定) |
| M2 file-cold(部分的) | フォント・fontconfig キャッシュ・両バイナリ・`ldd` のライブラリに `posix_fadvise(DONTNEED)`。**部分的にしか効いていない**(§4) |
| M3 shader cold | `MESA_SHADER_CACHE_DIR` を空の一時ディレクトリにする。変数名は Mesa 公式文書で確認(https://docs.mesa3d.org/envvars.html、"latest")。`MESA_SHADER_CACHE_SHOW_STATS=true` で hit/miss を確認 |
| M4 fontconfig cache cold | `XDG_CACHE_HOME` を空の一時ディレクトリにする。既存キャッシュは削除していない。キャッシュは一時ディレクトリに再生成された。`/var/cache/fontconfig` は読まれたままなので、「完全な OS 起動直後の cold」ではない。v4 の T3 との同一性は、本リポジトリに T3 の定義が無いため**確認していない** |
| M5 full cold | **未実施**(§10) |
| M6 | 各回で `/proc/<pid>/io` の `rchar` と `read_bytes` を取得。`rchar` は read 系システムコールで読んだバイト数で、キャッシュからの読みも含む。`read_bytes` はストレージから実際に読んだバイト数。単位はバイト |

### P0-4 比較対象の kuraokami

| 項目 | 値 |
|---|---|
| バイナリ SHA-256 | `ea82d83d34882c80d4aa3ce5de29dbed16d904489a7fee45219b40fe557cc405`(測定の開始時と終了時に確認。C1 と F1 の追加分は行ごとに記録) |
| リポジトリ HEAD | `1f03b6c`。端末比較報告の `b59f2d2` とは異なる。この SHA で測った |
| GLFW | リンクしていない(`/proc/<pid>/maps` に `libglfw` なし) |

---

## 2. 命令と測定方法

- **起動時間の端点**: `<fluorite-out> -e true`(窓を開き、子が終わると閉じる)。`kuraokami -e true` も同じ端点。Python の `subprocess` で起動から終了までの wall time を取り、`/proc/<pid>/maps`・`/proc/<pid>/io` を約 2 ms 間隔で読んだ。
- **マトリクス**: 条件 A/B を交互に入れ替え、各スロットで Fluorite と kuraokami を同じ条件で起動した。実行順もスロットごとに交互。M1 は 20 回、M2〜M4 は A/B 各 10 回、C1 と F1 は A/B 各 20 回(各 `app` で 20 回ずつ)。C1 と F1 の追加の 20 スロット(20〜39)は、既存の 20 スロットとは別ファイル(`runs-ext.csv`)に残した。全測定値・中央値・範囲・順序は `startup-matrix-runs.csv` にある。
- **集計の定義**: 中央値・最小・最大は丸める前の wall time から計算した。比(Fluorite/kuraokami)も丸める前の中央値から計算し、表示の桁は最後に丸めた。差は「B の中央値 − A の中央値」で、ms で示す。
- **G の共通シナリオ**: `fluorite-out -e sh -c 'sleep 3; date > start; cat 01-ascii-lf.bin; date > end; sleep 300'`。入力は `payloads/01-ascii-lf.bin`(16 MiB、`MD5SUMS` と一致を確認)。
- **時間軸 `t_s`(公開データの正規の軸)**: Python が `Popen` を呼ぶ直前に取った時刻からの経過秒。`samples.json` の `t` と `gc-events.csv` の `t_s` はどちらもこの軸。cat の開始・終了もこの軸に換算してある(`cat-start`/`cat-end` の絶対時刻から `t_launch` を引いた)。
- **サンプリング**: 1 秒ごとに `/proc/<pid>/status`、`smaps_rollup`、各スレッドの `stat`(`utime`/`stime`、クロック刻み 10 ms)と `status`(`voluntary_ctxt_switches`)を読んだ。
- **GC の時刻**: `GC_PRINT_STATS=1` と `GC_LOG_FILE=<raw>/gc.log` を組で使い、50 ms ごとに増分を読んで時刻を付けた。`GC #n freed X bytes, heap Y KiB` の行から `gc-events.csv` を作った。GC ログが記録するのは回収後のヒープの大きさ(`heap_after_bytes`)と回収量(`freed_bytes`)だけで、**回収前のヒープ(`heap_before_bytes`)は記録していない**(空欄)。
- **単位**: `/proc` の値は KiB、MiB = KiB / 1024。`gc-events.csv` の `heap_after_bytes` と `freed_bytes` はバイト。
- **cat の窓と前後のサンプル**: cat 窓 = `cat-start` から `cat-end` まで。前 = 窓の開始より前の最後の 1 秒サンプル、後 = 窓の終了より後の最初の 1 秒サンプル。増分は後 − 前。**1 秒の分解能なので、窓の中の増分は含まない**。
- **GC 件数の定義**: 「窓内」は GC 行の時刻が `cat-start` から `cat-end + 0.5 s` の間にあるもの。「窓後」は `cat-end + 0.5 s` より後のもの。「total」は起動時の GC #1(`t_s` 0.051 s、ヒープ 256 KiB)を含む。
- **RSS の傾き**: GC #2 の前は、cat 終了 +5 s から GC #2 −5 s までの 1 次回帰。GC #2 の後は、GC #2 +5 s から終了 −5 s までの 1 次回帰(KiB/s)。
- **計数(C2/F2/F3/I2)**: strace が無いため、`LD_PRELOAD` の小さな共有ライブラリで `open`/`openat`/`fopen`(64 ビット系を含む)と `poll`/`ppoll`/`epoll_wait` を、スレッド名付きで記録した。**strace の代替であり、同じ計器ではない**。計数の回は時間の測定に使っていない。
- **GC の環境変数の意味**: bdwgc の公式文書(https://github.com/bdwgc/bdwgc/blob/master/docs/environment.md、master 版)で確認。`GC_INITIAL_HEAP_SIZE` は k/M/G の接尾辞を受ける。`GC_FREE_SPACE_DIVISOR` は「大きいほど領域が減り GC の頻度が増える」と記載されるが、既定値は文書に無い。既定 3 は本リポジトリの `docs/development.md` の記載による。

使用した主な命令(要点のみ。パスは `<repo>`/`<raw>` と略す):

```text
sbt nativeLink                       # LIBRARY_PATH に libglfw.so の symlink を追加
<fluorite-out> --smoke               # 動作確認
<fluorite-out> -e true               # 起動端点
LD_LIBRARY_PATH=<glfw>/build/src     # C1 の GLFW 差し替え(未パッチ/パッチ)
FONTCONFIG_FILE=<minimal.conf>       # F1 の最小設定
GC_PRINT_STATS=1 GC_LOG_FILE=<raw>/gc.log    # G の GC 記録
GC_FREE_SPACE_DIVISOR=1              # G3
GC_INITIAL_HEAP_SIZE=32M             # G4
LD_PRELOAD=<m25trace.so>             # C2/F2/F3/I2 の計数(別回)
```

**公開データの作り方**(再計算できるように残した):
- `analyze_all.py`: raw の起動 CSV から `startup-matrix-runs.csv`・`startup-matrix-summary.csv`・`m6-io-counters.csv` を作る。
- `derive.py`: raw の `samples.json` と `gc-events.json` から `g-summary.csv`・`gc-events.csv`・`i1-wakeups.csv`・`i5-tick-vs-gc.csv` を作る。
- `verify.py`: 公開値を raw から別の経路で再計算して照合する。結果は全項目一致(`FAILS: none`)。

---

## 3. 起動のマトリクス(中央値・範囲は秒)

| 比較 | 条件 | n | Fluorite 中央値 (範囲) | kuraokami 中央値 (範囲) | 比 (F/K) |
|---|---|---|---|---|---|
| M1 | warm | 20 | 0.2732 (0.2594–0.2809) | 0.0653 (0.0605–0.0714) | 4.184 |
| M2 | A: warm | 10 | 0.2721 (0.2644–0.2795) | 0.0642 (0.0602–0.0666) | 4.241 |
| M2 | B: file-cold(部分的) | 10 | 0.3162 (0.3084–0.3215) | 0.1076 (0.1057–0.1138) | 2.940 |
| M3 | A: shader warm | 10 | 0.2731 (0.2674–0.2802) | 0.0662 (0.0603–0.0703) | 4.125 |
| M3 | B: shader cold | 10 | 0.2711 (0.2602–0.2804) | 0.0679 (0.0644–0.0710) | 3.990 |
| M4 | A: fontconfig warm | 10 | 0.2754 (0.2613–0.2812) | 0.0641 (0.0604–0.0694) | 4.293 |
| M4 | B: fontconfig cold | 10 | 0.2704 (0.2604–0.2820) | 0.0670 (0.0584–0.0692) | 4.036 |
| C1 | A: GLFW 未パッチ | 20 | 0.2644 (0.2589–0.2805) | 0.0655 (0.0602–0.0691) | 4.040 |
| C1 | B: GLFW パッチ | 20 | 0.2581 (0.2490–0.2699) | 0.0659 (0.0606–0.0693) | 3.917 |
| F1 | A: 既定 fontconfig | 20 | 0.2672 (0.2608–0.2794) | 0.0655 (0.0630–0.0690) | 4.083 |
| F1 | B: 最小 fontconfig | 20 | 0.2711 (0.2500–0.2814) | 0.0625 (0.0593–0.0669) | 4.338 |

B − A の中央値差(ms、丸める前の wall から計算):

| 比較 | Fluorite | kuraokami |
|---|---|---|
| M2(B: file-cold) − A | +44.2 | +43.4 |
| M3(B: shader cold) − A | −2.0 | +1.7 |
| M4(B: fontconfig cold) − A | −5.0 | +2.9 |
| C1(B: GLFW パッチ) − A | **−6.2** | +0.4 |
| F1(B: 最小 fontconfig) − A | +3.9 | −3.0 |

各 A/B の全測定値は `m25-results/startup-matrix-runs.csv` にある。M1 の kuraokami は GLFW を読み込まない(`glfw_variant` は `n/a`)。

---

## 4. M: cold の分離

- **M1 warm**: 上表。
- **M2 file-cold(部分的)**: 対象は 267 ファイル(両バイナリ、`ldd` のライブラリ、フォント、fontconfig キャッシュ)。各スロットで、`DONTNEED` の前後に `mincore` で常駐ページを数えた。`fincore` は `cachestat` の権限不足(`Operation not permitted`)で使えなかった。

| アプリ | DONTNEED 前の常駐ページ | DONTNEED 後 | 267 件のうち捨てられなかったファイル |
|---|---|---|---|
| Fluorite | 36,489 | 35,192 | 216 |
| kuraokami | 37,958 | 35,192 | 216 |

  - 測定は各スロット(B の 10 スロット × 2 アプリ = 20 行)で独立に行った。`m2-residency-after-fadvise.csv` の `slot` が 1 行ごとの測定の番号。どのスロットでも同じ値になったのは、同じファイル集合に対して同じ操作を行い、結果が決定的だったため。**値の転記ではない**。
  - 216 件が残ったのは、共有されるライブラリ(libc、libGL、libEGL など)とデスクトップが使うフォントのため。**「完全な cold」ではない**。
  - 両アプリとも遅くなった(Fluorite +44.2 ms、kuraokami +43.4 ms)。kuraokami も同程度なので、Fluorite 固有の効果とは見なせない。
- **M3 shader cold**: 効いている(warm 側は hit 11 / miss 0、cold 側は hit 4 / miss 7 の実行を確認)。壁時計の差は小さい(−2.0 ms、対照 +1.7 ms)。
- **M4 fontconfig cold**: 効いている(一時 `XDG_CACHE_HOME` の下に `fontconfig/` が再生成された)。差は小さい(−5.0 ms、対照 +2.9 ms)。
- **M5 full cold**: 未実施(§10)。

**M6(`read_bytes` と `rchar`、`m6-io-counters.csv`)**:

| matrix | cond | アプリ | n | `read_bytes` が非零の回数 | `read_bytes`(バイト) | `rchar` 中央値(バイト) |
|---|---|---|---|---|---|---|
| M2 | A(warm) | Fluorite | 10 | 0 | 0 | 13,981,007.5 |
| M2 | A(warm) | kuraokami | 10 | 0 | 0 | 906,614 |
| M2 | B(file-cold) | Fluorite | 10 | **10** | 7,360,512(全回同じ) | 13,981,024.5 |
| M2 | B(file-cold) | kuraokami | 10 | **10** | 7,127,040(全回同じ) | 906,614 |
| M1・M3・M4 | 各条件 | 両アプリ | 各 10〜20 | 0 | 0 | 約 13.98 MB(Fluorite)、約 0.90 MB(kuraokami) |

- **M2 B だけで `read_bytes` が非零になった**。DONTNEED で捨てたページを、次の起動でストレージから読み直したため。前版の「`read_bytes` は全回 0」は誤りだった。
- `rchar` の Fluorite と kuraokami の差は約 13.1 MB で一定。M2 の A/B で `rchar` はほぼ同じで、DONTNEED はストレージ読み込み(`read_bytes`)を増やすが、読んだバイト数(`rchar`)は変えない。
- C1 の B 条件だけ `rchar` が小さい(§5)。

---

## 5. C: GLFW とカーソル

- **C1 (GLFW の A/B、n=20 ずつ)**: 同じ Fluorite バイナリ。`LD_LIBRARY_PATH` で自ビルドの未パッチ版とパッチ版を交互に差し替えた。各回で `maps` を確認し、A の 20 回は未パッチ版、B の 20 回はパッチ版が載っていた(`glfw_variant` で確認)。
  - 中央値の差は **−6.2 ms**(Fluorite、B − A)。範囲は重なる(A 0.2589–0.2805、B 0.2490–0.2699)。
  - 対照の kuraokami(GLFW 非リンク)は **+0.4 ms**。
  - `rchar`: Fluorite は A の中央値 13,981,349 バイト、B は 5,928,526 バイト(範囲 5,928,351–5,928,726)。**約 8.05 MB(57.6%)少ない**。kuraokami は A と B で同じ 906,614 バイト。どのファイルの読みが減ったかは未確認(C2 は open 数のみを数えた)。
  - **方向は一貫している**(時間、`rchar`、カーソル関連の open)が、時間の差は範囲の重なりの中にある。効果は確定していない。
- **C2 (カーソルテーマの open)**: 計数は LD_PRELOAD による(strace の代替)。パスに `/cursors/` を含むものだけを数えた。**未パッチ 487 件(一意 180)、パッチ 231 件(一意 116)**。3 回とも同じ値。全件が主スレッド `fluorite-out`。
  - 前版の計数は GTK のアイコン(`icon-theme.cache` など)を「カーソル」として含んでいたため誤りだった(§11)。
- 仮説「パッチ済みで開く回数が 0 件になる」は**支持されなかった**。パッチ版でも 231 件開く。
- XCURSOR_PATH / XCURSOR_SIZE の追加条件は実施していない(C1 と混ぜない方針のため、別回の作業とする)。

---

## 6. F: fontconfig と FreeType

- **F1 (設定の A/B、n=20 ずつ)**: 既定の設定と最小設定(`<dir>` を `google-noto`、`google-noto-sans-mono-cjk-vf-fonts`、`google-noto-color-emoji-fonts` の 3 つに限り、`monospace` を Noto Sans Mono に別名)。
  - 中央値の差は Fluorite で **+3.9 ms**、kuraokami で **−3.0 ms**。範囲は重なる。**明確な差は無い**。
  - 解決されたフォント(`fc-match`、`fc-table` の結果は下の表):

| 問い合わせ | 既定の解決先 | 最小設定の解決先 | 同じか |
|---|---|---|---|
| `monospace` | NotoSansMono-Regular.ttf | NotoSansMono-Regular.ttf | 同じ |
| `monospace:style=Bold` | NotoSansMono-Bold.ttf | NotoSansMono-Bold.ttf | 同じ |
| `monospace:style=Italic` | NotoSansMono-Regular.ttf | NotoSansMono-Regular.ttf | 同じ(斜体の面が無いため Regular に落ちる) |
| `monospace:style=Bold Italic` | NotoSansMono-Regular.ttf | NotoSansMono-Regular.ttf | 同じ(同上) |
| `monospace:lang=ja` | NotoSansMonoCJK-VF.ttc | NotoSansMonoCJK-VF.ttc | 同じ |
| `monospace:charset=3042`(あ) | NotoSansMonoCJK-VF.ttc | NotoSansMonoCJK-VF.ttc | 同じ |
| `monospace:charset=1F600`(絵文字) | DejaVuSans.ttf | Noto-COLRv1.ttf | **異なる** |

  - **絵文字(U+1F600)は解決先が変わる。表示が変わるため、起動時間だけで採用を判断しない**。
- **F2 (スレッド別の open)**: 各回の open を `/proc/<pid>/task/<tid>/comm` 相当のスレッド名で記録した(`f2-opens-by-thread.csv`)。定義を分けて示す。

| 定義 | 既定 (3 回) | 最小 (3 回) |
|---|---|---|
| `fluorite-out` のフォント・fontconfig パスの open | 8 件(一意 6 ファイル) | 8 件(一意 5 ファイル) |
| `bwrap` のフォント・fontconfig パスの open | 3 件 | 1 件 |
| `blocking-1` のフォント・fontconfig パスの open | 0 件 | 0 件 |
| 全 open(`fluorite-out` / `blocking-1` / `bwrap` の合計) | 323 / 223 / 96 | 323 / 223 / 82 |

  - 3 回とも同じ値だった。
  - 前版の「フォント関連 8 件 + bwrap 5 件」は、別の正規表現による数で、再現できなかった。前版の値は使わない。
  - `bwrap` は LD_PRELOAD を継承した子孫プロセス。起動元の確認はしていない(§10)。
  - v4 の「別スレッド 419 件」は、この回の計数では再現されなかった。対応する生データが無いため比較できない(§10)。
- **F3 (フォントファイルの open)**: 定義は「スレッド `fluorite-out` が開いた `.ttf`・`.ttc`・`.otf`・`.pcf` のファイル」。既定は 8 件(一意 6 ファイル)、最小は 8 件(一意 5 ファイル)。**FreeType と fontconfig は同じプロセス内で動くため、どちらが開いたかは分けられない**。FreeType だけの件数としては主張しない。`/proc/maps` の数は、FreeType が `mmap` しない場合を取り逃すため代理にしない。

---

## 7. G: GC とメモリ(16 MiB cat + 300 s idle)

**cat 窓と RSS(`g-summary.csv`、時間軸は `t_s`)**:

| 条件 | run | cat 開始 / 終了 (t_s) | cat 窓の前後の RSS 増分 (MiB) | 同 anon 増分 (MiB) | 終端 RSS (KiB) | GC 件数 窓内 / 窓後 | RSS の増加が最後に見えた 1 秒サンプル(t_s) |
|---|---|---|---|---|---|---|---|
| 既定(128 MiB) | run1 | 3.193 / 3.323 | 54.14 | 54.06 | 256,088 | 0 / 1 | 272.0(GC #2 は 271.322) |
| 既定(128 MiB) | run2 | 3.202 / 3.334 | 56.57 | 56.46 | 255,708 | 0 / 1 | 264.0(GC #2 は 263.353) |
| `GC_FREE_SPACE_DIVISOR=1` | run1 | 3.195 / 3.334 | 58.35 | 58.24 | 256,460 | 0 / 1 | 258.0(GC #2 は 257.090) |
| `GC_FREE_SPACE_DIVISOR=1` | run2 | 3.196 / 3.339 | 56.93 | 56.85 | 256,188 | 0 / 1 | 262.0(GC #2 は 261.803) |
| `GC_INITIAL_HEAP_SIZE=32M` | run1 | 3.194 / 3.341 | 30.49 | 30.36 | 152,256 | 2 / 3 | (平坦) |
| `GC_INITIAL_HEAP_SIZE=32M` | run2 | 3.197 / 3.330 | 30.47 | 30.36 | 152,304 | 2 / 3 | (平坦) |

- **cat の増加**: 既定と divisor=1 の 4 回では、RSS が **54.1〜58.4 MiB**、anon も同程度増えた。32 MiB では約 30.4 MiB。前版の「約 +64 MB(匿名 32 → 96 MB)」は、公開データから再現できないため取り下げる。増加量は、前後の 1 秒サンプルの差である。cat の入力 16 MiB との比は、増えたもの(スクロールバックかどうか)の内訳が未確認のため、解釈しない。
- **cat 後の伸び**: 既定と divisor=1 の 4 回では、GC #2 の前は約 301 KiB/s(≒ 0.29 MiB/s)で伸び、GC #2 の後は 0 KiB/s。**GC #2 の時刻と増加が止まる 1 秒サンプルの関係は、4 回中 4 回で「GC #2 を含むか直後」**(run1: 271.32 → 272.0、run2: 263.35 → 264.0、div1-run1: 257.09 → 258.0、div1-run2: 261.80 → 262.0)。ただし、これは 1 秒分解能の時間関係であり、GC #2 が増加を止めた因果は示していない。cat の終了(3.33 s 付近)とは時間軸が違うので、cat 終了との対応は主張しない。
- **G1 の GC 時刻(`gc-events.csv`)**: 既定の GC #2 は、ヒープ 131,072 KiB(128 MiB)の時点で起きた。`freed_bytes` は 0。
- **G2(RSS の内訳)**: `smaps_rollup` は読めた。終端の RSS 256 MB のうち、匿名は約 168 MB、残りはファイル由来(`VmHWM` は終端の RSS と一致)。
- **G3(divisor = 1)**: 2 回とも終端 RSS は 256 MB で、既定と変わらない。GC の回数は既定と同じく 2 回(起動時 #1 と #2)だけで、divisor の効果を観測する回数の GC が起きていない。**この窓では divisor の効果は測れなかった**。`GC_FREE_SPACE_DIVISOR` が無効だと断定はしない。
- **G4(initial heap = 32 MiB)**: ログで `Grow heap to 32768 KiB` を確認し、環境変数が効いていることを確かめた。GC 件数は 6(起動時 #1、cat 窓内の #2 と #3、窓後の #4〜#6)。

  | run | GC の時刻 t_s(番号) | `freed_bytes` |
  |---|---|---|
  | heap32-run1 | 0.051(#1)、3.232(#2)、3.332(#3)、81.355(#4)、163.107(#5)、244.871(#6) | 0、0、22,819,472、23,560,192、23,290,768、23,296,336 |
  | heap32-run2 | 0.051(#1)、3.231(#2)、3.331(#3)、78.975(#4)、161.542(#5)、244.061(#6) | 0、0、22,819,472、23,820,640、23,513,664、23,524,144 |

  - 窓後の GC は約 80 s ごとに起き、1 回あたり約 23 MB(ヒープ内)を回収した。**ヒープ内で回収した量であり、OS に返った量ではない**。RSS は回収後も 152 MB で平坦なので、返却は観測されていない。
  - 前版の「79.0、161.5、244.1」は #4〜#6 の時刻を指していた(本版の 78.975、161.542、244.061 と一致)。cat 窓内の #2 と #3 を書いていなかったため、本版で補った。
- **参考値の比較**: 前の端末比較(v5)の「cat 後約 124 s」に対し、本環境の RSS の増加の停止は 258〜272 s。値が違うのは、カーネル、GPU/Mesa、GLFW の版などの環境差とみられる。同じ機械内で比べた値ではないので、値の差を効果とは扱わない。

---

## 8. I: idle

| 項目 | 結果 |
|---|---|
| I1 起床(主スレッド `fluorite-out`、`i1-wakeups.csv`) | 窓 60 s。cat なしの idle run は launch +5〜+65 s、cat のある 6 回は cat 終了 +5〜+65 s。**主スレッドの自発的な文脈切替は 61.4〜61.5 回/秒**(7 回すべて)。CPU は 3.2〜4.1 ms/s(7 回) |
| I1 全スレッド | idle run の全スレッド合計は **63.4 回/秒**(`/proc` の `voluntary_ctxt_switches` の差)。前版の「主スレッド 63.7 回/秒」は、全スレッドの値を主スレッドのラベルで書いたもので、本版で訂正する |
| I1 GC マーカーの CPU | GC マーカースレッドの `utime`/`stime` の差は、確認した 4 回(run1、run2、heap32-run1、idle-run1)の窓で 0 ticks(分解能 10 ms)。div1 の 2 回は未確認 |
| I2 poll 系の呼び出し(60 s、起動直後、LD_PRELOAD) | `fluorite-out` 7,782 回(約 130 回/秒)、`gdbus` 446 回、他のスレッドは各 40 未満。LD_PRELOAD は libc の入口だけを数える。計数時のオーバーヘッドも含まれる。起床 61.4 回/秒に対して約 2 倍で、1 回の起床に複数の poll 系が対応する可能性がある(未確認) |
| I3 `perf` | 実際のエラー文: `bash: perf: command not found`。`strace` は `bash: strace: command not found`。sudo は使わなかった。代理として `/proc` の自発的な文脈切替(§8 I1)を記録した。`perf stat` の値とは別物 |
| I4 点滅 | 点滅の既定は `Off`(`src/main/scala/fluorite/core/Config.scala`、`CursorBlinking.Off`、`blinkIntervalMs = 750`)。**測定時の設定ファイルは既定のまま**。子プロセスが点滅の制御列を出すかは未確認(測定の入力 `01-ascii-lf.bin` は ESC を含まない: 0 バイト)。窓のフォーカスは記録していない(未測定) |
| I5 GC と tick の対応(`i5-tick-vs-gc.csv`) | 窓 8〜298 s(cat なしの idle は 5〜85 s)。GC の時刻は 50 ms 精度、tick は 1 s 精度なので、同じ粒度で突き合わせていない。GC 窓 ±1 s の中の主スレッド CPU と、それ以外の CPU を比べた(下表) |

I5 の表(ms/s。GC 窓の秒数は 1 秒単位):

| run | GC 窓の秒数 | GC 窓の CPU 平均 | GC 窓以外の CPU 平均 |
|---|---|---|---|
| div1-run1 | 2 | 10.13 | 3.71 |
| div1-run2 | 2 | 4.94 | 3.79 |
| heap32-run1 | 6 | 5.04 | 3.28 |
| heap32-run2 | 6 | 1.74 | 3.31 |
| run1 | 2 | 4.94 | 3.80 |
| run2 | 2 | 4.95 | 3.89 |
| idle-run1 | 0 | (なし) | 3.70 |

- GC 窓の秒数が 2〜6 秒しかなく、GC 窓の CPU は 6 回中 5 回で高く、1 回で低い。**対応を検定できる数ではなく、「独立」とも「対応あり」とも断定しない**。
- I5 から言えるのは「idle 中の割り当てが GC の周期を決める(既定 128 MiB、32 MiB では約 80 s ごと)」までで、tick との対応は測れていない。

---

## 9. 判断ゲート(指示書 §8)

すべてのゲートは、根拠がそろうまで閉じたままとする。

1. **16 ms 主ループの書き換え**: **閉じたまま**。主スレッドの自発的な文脈切替は 61.4 回/秒で、平均周期は約 16.3 ms。16 ms(62.5 回/秒)と整合的ではある。しかし、起床の帰属(どの処理が起こしているか)は未測定で、CPU は 3.2〜4.1 ms/s(約 0.3〜0.4%)と小さい。**起床が 16 ms 周期であることは示せたが、書き換えの根拠としては不十分**。
2. **RSS 削減策としての主張**: **閉じたまま**。GC #2 と増加の停止は 4 回中 4 回で時間的に重なったが、因果は示していない。cat による増加 54〜58 MiB の内訳は未確認。RSS 削減は主張しない。
3. **GLFW 遅延読込**: **閉じたまま(方向のみ)**。C1 は n=20 で中央値 −6.2 ms、範囲は重なる。kuraokami の対照は +0.4 ms。カーソル関連の open は 487 → 231 件、`rchar` は約 8.05 MB 少ない。方向は揃っているが、効果の確定ではない。
4. **フォント全走査**: **閉じたまま**。F1 の差は +3.9 ms(Fluorite)と −3.0 ms(kuraokami)で、範囲は重なる。絵文字の解決先が変わるため、最小設定の採用判断は保留。全走査の遅延化は復活させない。
5. **スクロールバック圧縮**: **閉じたまま(保留)**。cat で RSS が 54〜58 MiB 増えたが、その内訳(スクロールバックかどうか)は示されていない。
6. **案D 第2段の計装**: 本報告の後、別ブランチ・別作業指示書で行う。

---

## 10. 測れなかったこと(理由つき)

| 項目 | 理由・現状 |
|---|---|
| M5 完全な cold(OS 再起動直後) | 再起動には本人の明示的な許可が必要。許可を得ていないので未実施 |
| M2 の完全な cold | DONTNEED で 216 / 267 件が残った。残りのファイルは捨てられていない。「部分的な cold」としてのみ扱う |
| C2/F2/I2 の strace 計数 | `strace` が未導入。sudo も使わない。代わりに LD_PRELOAD で計数(別の計器)。libc の内部呼び出しや、直接の syscall は取り逃す可能性がある |
| I3 `perf stat` | `perf` が未導入で、権限も無い(エラー文は §8 に記録) |
| `rchar` の 8 MB の内訳 | C1 の B 条件で `rchar` が減った 8.05 MB が、どのファイルの読みか未確認。open 数(C2)とは別に、読んだファイルを記録していない |
| I4 子プロセスの点滅制御列 | 測定入力に ESC を含めていない。子プロセスが点滅の制御列を出すかは未確認 |
| I4 窓のフォーカス | フォーカスを取るための仕組みが無い。記録していない |
| I4 点滅の設定を変えた場合 | 既定(`Off`)のみ。設定を変えていない |
| I5 の対応検定 | GC の時刻は 50 ms 精度、tick は 1 s 精度。同じ粒度で対応を検定できない |
| I1 の窓内の GC の数 | GC 窓の秒数が 2〜6 秒しかなく、統計的な検定ができない |
| F2 の v4「別スレッド 419 件」 | 対応する生データが本環境に無い。同じ条件で再現できなかった |
| F3 の FreeType だけの数 | FreeType と fontconfig が同じプロセスで動き、区別できない |
| `bwrap` の起動元 | 未確認(LD_PRELOAD を継承した子孫プロセス) |
| nix による再現ビルド | nix が無い。`sbt nativeLink` とシステムのライブラリで作成。nix 版とは同一ではない |
| C1 の追加条件(XCURSOR_PATH/SIZE) | 今回は実施せず(C1/C2 と混ぜない方針) |
| 斜体フォント | 本機にこのモノスペースの斜体面が無く、表示の差は測れない |
| v3〜v5 の比較と GLFW の状態 | 本環境に v3〜v5 の生データが無く、同じ機械での比較はできない。v3〜v5 の GLFW の適用状態は「不明」のまま。数値の参照だけに留める |
| Mesa の版との対応 | 公式文書は "latest" 版を参照。本機の Mesa 26.3.2 との版の対応は確認していない |
| G 窓の GC 前の回収量 | GC ログは回収前のヒープを記録していない(`heap_before_bytes` は空欄) |
| 既存コミットの作者 | 頭コミット `21fa0f0` の作者は `Your Name <you@example.com>`(プレースホルダ)のまま。履歴の書き換えは本人の別の承認が必要なため未実施(§13) |

---

## 11. 測定中と検収後に直した誤り(記録として残す)

**検収後の訂正(本版)**:

- **起床の値**: 前版の「主スレッド 63.7 回/秒」は、全スレッドの値を主スレッドのラベルで書いたものだった。`i1-wakeups.csv` から、主スレッドは 61.4 回/秒、全スレッドは 63.4 回/秒と再計算した。
- **cat の増加**: 前版の「約 +64 MB、匿名 32 → 96 MB」は、公開 1 秒 CSV から再現できなかった。前後のサンプルと窓を固定して再計算し、54.1〜58.4 MiB(既定と divisor=1)、30.4 MiB(32 MiB)に置き換えた。
- **時間軸**: 前版は cat 起点と起動起点の値を同じ列で並べていた。本版では、すべて `t_s`(起動起点)に統一した。cat 開始・終了は別列で持つ。
- **GC の時刻**: 前版の heap32-run2 の値(3.3、79.0、161.5、244.1)は、cat 窓内の #2 と #3 を含んでいなかった。`gc-events.csv` で補った。
- **`read_bytes`**: 前版の「全回 0」は誤り。M2 B で両アプリとも 10 回すべて非零(Fluorite 7,360,512、kuraokami 7,127,040 バイト)。
- **C1 の差**: 前版の n=10 の −9.1 ms(kuraokami +0.9 ms)は、n=20 では −6.2 ms(kuraokami +0.4 ms)に変わった。
- **F1 の差**: 前版の +3.7 ms(kuraokami −2.8 ms)は、n=20 では +3.9 ms(kuraokami −3.0 ms)。
- **F2 の数**: 前版の「フォント関連 8 件 + bwrap 5 件」は別の正規表現による数で、再現できなかった。定義を分けて再計算した(本版 §6)。
- **I1 の GC マーカー**: 「0」は、10 ms 分解能の `utime`/`stime` で確認した値として書き直した。
- **Fluorite の回数**: 前版の P0-1 の「全 120 回」と §11 の「全 40 回」は、対象範囲が違っていた。本版では、GLFW を確認した Fluorite の全回数を **160 回**(M1 20、M2 20、M3 20、M4 20、C1 40、F1 40)に統一した。

**測定中に直した誤り(前版から残す記録)**:

- **GLFW の読み取り**: 当初は `/proc/<pid>/maps` の最後の読み取りだけを使ったため、終了間際に unmap された GLFW を取り逃し、約 15% の回で GLFW が記録されなかった。全回の読み取りの和に直し、全回で確認した。それ以前の全マトリクスは捨てて再測定した。
- **cat run1 の生データ**: 「run1」という名前を cat と idle の両方に使い、idle の測定が cat の生データを上書きした。idle の結果は `G-idle-run1` に移し、cat run1 は同じ条件で再測定した。上書き前の一回目の値(GC #2 at 243.7 s)は再現できないため、報告には使っていない。
- **C2 の計数**: 最初の LD_PRELOAD は `fopen64`/`openat64` を傍受していなかった。その結果 34 件という誤った値が出た。さらに、「cursor」の判定に `/icons/` を含めていたため、GTK のアイコンテーマを数えていた。どちらも修正し、`/cursors/` だけの値(487 対 231)を採用した。

---

## 12. 検収指摘への対応

| 検収指摘 | 対応 | 本文・ファイル |
|---|---|---|
| §1 生データの所在 | `raw/` の所在を確認し、`GC` のイベントを `gc-events.csv` に集計した。`/proc` の maps・io・サンプル、I1/I2 の tick 記録も残っている | §2、§8、`gc-events.csv`、`i1-wakeups.csv` |
| §2 C1/F1 の必須回数 | 各 `app` × 条件を 20 回に増やした(slot 20〜39 を `runs-ext.csv` に残した)。`fl_binary_sha256`・`ko_binary_sha256` を各行に記録 | §3、§5、§6、`startup-matrix-runs.csv` |
| §2 XCURSOR | 別条件のため未実施。§10 に理由 | §10 |
| §3 時間軸 | `t_s`(起動起点)に統一。cat の窓は別列。`gc-events.csv` の列と単位を §2 に定義 | §2、§7 |
| §3 GC 件数の定義 | 「窓内」「窓後」「total」の定義を §2 に書き、`g-summary.csv` を `event` から再生成 | §2、§7 |
| §3 heap32-run2 の値 | `gc-events.csv` と本文で一致させた | §7、§11 |
| §3 GC #2 と RSS の関係 | 同じ `t_s` で比べ、4 回中 4 回で「GC #2 を含むか直後」と書いた。因果は主張しない | §7、§9 |
| §3 回収量と RSS | ヒープ内の回収量(freed)と RSS の返却を分けた | §7 |
| §3 divisor | 効果が観測できる GC 回数ではないので、無効とは断定しない | §7 |
| §4 M6 `read_bytes` | 実データに合わせた(M2 B で両アプリ 10 回ずつ非零) | §4、`m6-io-counters.csv` |
| §4 `rchar` | 集計を追加した。C1 B の 8.05 MB の減少も記録した | §4、§5、`m6-io-counters.csv` |
| §4 cat の増加量 | 窓とサンプルを固定して再計算した | §7 |
| §4 比の計算 | 丸める前の中央値から計算し、最後に丸めた | §2、§3 |
| §4 M2 の残存 | 各 `app` の before/after/残存を両方書いた。各スロットは独立測定(同じ値になったのは決定的な結果のため)と説明 | §4 |
| §4 `idle-run1` | `g-summary.csv` に値を入れた。`G-idle-run1` と `idle-run1` の名称は、ディレクトリ名 `G-idle-run1` と `run` 名 `idle-run1` で統一 | §7、`g-summary.csv` |
| §4 P0-1 の 120 と 40 | 160 回に統一 | §1、§11 |
| §5 P0-2 モニタとアプリ | モニタとコンポジタの版を記録。同時に動いているアプリは測定中には記録していない(測定後の一覧) | §1 P0-2 |
| §5 libgc/libfontconfig | `maps` の実パスを記録した | §1 P0-1 |
| §5 F2 のスレッド名 | 定義を分けて記録。419 件は再現できず、§10 に記載 | §6 |
| §5 F3 | 定義を書いた。FreeType だけの数としては主張しない | §6、`counts-c2-f2-i2.csv` |
| §5 I3 | 実際のエラー文を記録 | §8 |
| §5 I4 | 点滅の既定(Off)と、子プロセスの制御列・フォーカスの未測定を分けて記録 | §8、§10 |
| §5 I5 | 同じ `run`・同じ時間軸で比べた。検定できないので断定しない | §8 |
| §5 §10 の未測定一覧 | I4 の子プロセス、I5、F2 の 419 件、F3 を追加 | §10 |
| §6 報告と PR の同期 | 数値・回数を CSV に合わせた。PR 本文は §13 の作者の確認後に更新する | 本文全体、§13 |
| §6 C1/F1 の回数 | 必須回数を満たした。n を増やすかどうかの判断にすり替えていない | §3、§5、§6 |
| §6 maps の確認範囲 | 通常の実行で `maps` が確認したライブラリを、実パスで書いた | §1 P0-1 |
| §7 作者情報 | 既存履歴は書き換えない。新しいコミットは作者が決まるまで作らない | §10、§13 |
| §8 独立検査 | `verify.py`(raw から再計算。全項目一致、`FAILS: none`)。公開ファイル(本文と全 CSV)について、私用パス・ユーザー名・ホスト名・メールアドレス、簡体字の専用字、全角英数、em dash を検査した。該当は無い(作者のプレースホルダ `you@example.com` は §10、§13 のみ) | §2、`m25-results/` |

---

## 13. 未決事項(作者情報)

- 既存の頭コミット `21fa0f0` の作者は `Your Name <you@example.com>`(プレースホルダ)のまま。指示書 §7 に従い、履歴は書き換えていない。
- この修正版のコミットは、本人が指定した作者 `sh-sunfaded`(メールアドレスはこの公開文書には書かない)で作成した。
- マージ判断は、本人の承認と、`21fa0f0` の作者をどう扱うかの決定の後に行う。

---

## 14. 公開データ

`docs/m25-results/`(私用情報を除いた集計のみ。パス・ユーザー名・ホスト名は含まない):

- `startup-matrix-runs.csv`: 起動の全測定値(マトリクス、スロット、条件、アプリ、順序、wall、rc、GLFW の版と SHA-256、読み込まれたフォント数、`read_bytes`、`rchar`、バイナリ SHA-256 の由来)
- `startup-matrix-summary.csv`: 中央値・範囲・比(丸める前の値から計算)
- `m6-io-counters.csv`: `read_bytes` と `rchar` の集計
- `m2-residency-after-fadvise.csv`: M2 の常駐ページ(各スロットの測定、20 行)
- `g-summary.csv`: G の要約(`t_s` 軸、cat 窓の増分、GC 件数、傾き、終端)
- `gc-events.csv`: GC のイベント(`run`、`gc_index`、`time_origin`、`t_s`、`heap_after_bytes`、`freed_bytes`。`heap_before_bytes` は空欄で理由を付けた)
- `g-rss-per-second.csv`: G の 1 秒ごとの RSS と anon(パスなし)
- `i1-wakeups.csv`: I1 の主スレッドの起床と CPU
- `i5-tick-vs-gc.csv`: I5 の GC 窓と非 GC 窓の CPU
- `counts-c2-f2-i2.csv`: C2・F2・F3・I2 の計数(定義つき)
- `f2-opens-by-thread.csv`: F2 のスレッド別 open 数(定義つき)
