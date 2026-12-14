# none GC 調査の測定結果

[report.md](../report.md) の元データ。どれも Xvfb とソフトウェア GL(llvmpipe)の上で、main(6dd2095)に計測の口を足したビルドで取った。実 GPU では測っていない。

| ファイル | 中身 |
| --- | --- |
| none-2cycles-phases.txt | none GC で作業の流れを 2 周、工程ごとの確保量と RSS |
| none-before-fix-phases.txt | none GC、試作前の 1 周 |
| none-after-fix-phases.txt | none GC、3 つの試作を入れた 1 周 |
| allocprof-before-fix.txt | 確保した呼び出し元の集計(試作前、16 KiB ごとの標本) |
| allocprof-after-fix.txt | 同じく試作後 |
| boehm-60min-phases.txt | Boehm で 60 分(28 周)、工程ごとの値 |
| boehm-60min-rss-per-min.csv | 同じく 1 分ごとの RSS(分, 最小 MiB, 最大 MiB) |
| bench-gc.txt | --bench の Boehm / none 比較 |
| startup.txt | --version・--smoke・ウィンドウが出るまでの時間 |
| regress-summary.txt | 試作を入れた Boehm ビルドの回帰チェック |

regress-summary.txt の selftest FAIL 1 件は M1 で、nix の中ではタイムアウトし、nix の外では PASS する(main でも同じ)。
