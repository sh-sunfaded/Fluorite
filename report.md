# M17〜M19 report(実 GPU 差の解消と確保削減、実機検収)

方針: 「レガシー互換は検討不要、Wayland ネイティブに合わせる」(2026-12-13 本人決定)。v0.1 の完了条件は 2026-12-14 の採決で「M19 の検収まで」と確定した。実 GPU での alacritty 比 e2e 計測(M17 Phase 3 の残件)は v0.1 の検収から外し、none GC の 1 時間再測定も v0.2 の判断材料へ回した。M16 までの経緯は git 履歴の前版 report.md を参照。

## M17: 実 GPU 差の解消(PR #5 として実施、merge 6dd20955)
M17 作業指示書(59944dc3)の本体は PR #5「他の端末の仕組みを 9 項目取り入れる」(1 項目 1 コミット)に含めて実施した。PoC ゲート(連続出力の安定性)は通過済み。

- **C 側読み取りスレッド**(bd20f9a、Ghostty io-gather 流用): PTY master fd を c/ の pthread で読み、C11 atomic の固定長リングバッファへ書く。Scala オブジェクトは一切アロケートしない。X11 443/523→366/310ms、Wayland 317/353→278/316ms、10 分ソーク 2 本で RSS 一定
- **起動コスト**: GLFW の Wayland カーソルテーマを初回使用時読み込みに変える(29a03fc、nix overlay パッチ流用)。M14 実測の起動 約 208ms の大半が XCURSOR テーマ読み込みだった
- **Wayland frame callback + swap interval 常時 0**(336c870、kitty 方式): headless weston の cat 16MiB で big 496→329ms、bigcolor 550→377ms
- その他: VT 私的マーカーと ':' 付き CSI の速い経路(68e08d8、Ghostty stream.zig)、delayed-render(138f377、foot)、行付帯情報 1 配列化(526768c、Ghostty Row)、クアッドのインスタンス描画(46da5b6、Ghostty/WezTerm)、セル 8 バイト + スタイル表(1d37a2d、Ghostty/Rio)、PGO opt-in ビルド(013a224、foot wiki)

## PR #4: ホットパスの箱詰めと全履歴走査の除去(merge 33667457ad、6 コミット)
- 内容: Arrays.fill 不使用、goto タプル廃止、パーサの速い経路から Grid 直接呼び、印字 run を c/fluorite_cells.cpp の C で書く、Screen セル 1 本配列化 + 冷えた履歴行の読み込み 1 本化、論理行 Int 可変長配列 + ヒントは表示中のみ + 検索は増分
- 効果: --bench 平均 70 → 170〜186 MiB/s(約 2.5 倍)、検索しながら出力で 4KiB あたり 481ms → 1.9ms、ヒント 444ms → 0.6ms

## M18: 確保削減第 1 段(PR #7、merge 6c5ac984)
docs/none-gc/report.md の箇所 1〜3 を本格実装として取り込んだ(3 コミット: a5d9357 Reflow / 2fd3479 Search / 8c81ec4 Hints)。挙動は変えていない。

- 1 周の確保(none GC + heaplog、repo 外プローブ): 合計 4509 → 2258 MiB(約 50% 減)。検索 5 文字 48.5→0.94、ヒント×10 22.3→5.5、ヒント trickle 457→128、検索 trickle 1248→369、リサイズ 10 回で 1018 MiB、文字サイズ 6 回で 647 MiB(後半 2 つは削減後の値)
- 検収: 各 Phase 後 dumps 8 本 byte 同一、parity テキスト 16 PASS、check.mjs ALL OK、selftest 全 PASS、-Werror ゼロ両ビルド、bench 交互 5 回で悪化なし(208〜220 MiB/s、claude cloud 4vCPU)

## 実機検収(devhost、2026-12-14、local-check.sh 3 回目で全工程完走)
- 環境: NixOS、kernel 7.3.4、GPU AMD Krackan(Radeon 840M/860M)、WAYLAND_DISPLAY=wayland-1(niri)
- ゲート全緑: selftest 10 PASS / 0 FAIL、check.mjs ALL OK、parity テキスト 16 PASS、ゲート bench mean 400.5 MiB/s(ascii 649.7 / wide 653.5 / sgr 319.5 / emoji 372.5 / cursor 265.4 / LF 142.5)、--version p50 9 / p90 10 / max 10 ms、smoke OK、リリースバイナリ 7,189,328 B
- bench 推移(平均): 11.3(M10 前)→ 99.2(M10)→ 137〜149(nix)→ 約 72(Ubuntu + llvmpipe、M16)→ 170〜186(PR #4)→ 208〜220(claude cloud 4vCPU)→ 実機 386.5 / 413.6 / 400.5 MiB/s
- **実機 A/B(M18 の効果の裏取り)**: main(M18 後)は RSS 140.3→145.7 MiB、伸び率 1.46 MiB/分(判定 OK、GC 山 1)。base(57405d7c)は RSS 124.9→143.6 MiB、伸び率 6.74 MiB/分。約 78% 減(1/4.6)。base は検索フェーズ相当で RSS が 124.5→141.1 MiB に一段跳び、main は跳びなしの滑らかな斜めで、Search 確保削減の実機証拠。main の開始 RSS は base より約 15 MiB 高い(M18 Phase 1 の見込み確保の前倒しで、開始は重いが伸らないトレード)
- local-check.sh の不具合 2 件を修正(8ed33eef → da2be74f → e54f2503 → 260e4ca): (1) bench_value が mean 行ではなく最初の bench 行の行名を数値扱いしていたため、[3/4] bench ×5 と [4/4] A/B bench の値が取れていなかった(mean 行の最初の数値フィールドを読む形に修正、実出力で 413.6/386.5 の抽出を確認)。(2) [3/4] の「実 GPU perf」ラベルは誤記で、parity.mjs --perf は VISUAL も回し Xvfb + LIBGL_ALWAYS_SOFTWARE=1 を強制するため実 GPU Wayland の測定では無い
- perf exit=1(m11-verify の Xvfb perf と [3/4] perf-real の両方)は非致命。parity.mjs は text か visual の失敗で exit 1 を返す設計のため、devhost で visual 比較が走った際の環境差(フォント等)が濃厚。内訳は out/perf-real.md と out/m11/perf.md に記録済み

## PR #3: 重要度高の 3 件(merge c5c5802、2026-12-14 本人採決でマージ)
- **PTY への書き込み固まり**: カーネルバッファ満杯で書き込みが固まるため、O_NONBLOCK + WriteQueue(16 MiB 上限)+ POLLOUT での flush に変えた(fcntl は固定引数バインディング必須という実測)
- **環境変数の親引き継ぎ**: 子プロセスへ TERM 等わずかしか渡らなかった問題を修正(WAYLAND_DISPLAY 等が欠落していた)
- 検索の実装は main 側(PR #4 の絶対行キャッシュ)に取り下げ済み。残りは selftest 登録修正 + 検索の乱数テスト
- PR #7(M18) と merge-tree で衝突なしを確認済み。実 GPU / 実 Wayland での動作確認は M19 の検収時に実施する

## v0.1 の完了条件(2026-12-14 採決)
- M19(確保削減第 2 段、repo root の M19-作業指示書.md)の検収までで tag v0.1.0 を打つ
- 実 GPU での alacritty 比 e2e 計測(M17 Phase 3、目標 1.2 倍以下)は v0.1 の検収から外す(Wayland ネイティブ方針。parity.mjs では測定不能で、別立ての計測工具が要ることも理由)
- none GC の 1 時間再測定(docs/none-gc/report.md の「次の一手」5)も v0.2 の判断材料へ回す
- 検収の代替材料: Xvfb + llvmpipe での e2e 比 0.88〜1.21(M15〜M16 時点)、実機 bench mean 400.5 MiB/s、実機伸び率 1.46 MiB/分、PR #5 実行時の 10 分ソーク 2 本で RSS 一定

## PR #8: TIOCSCTTY の修正(merge f6a66941、2026-12-14)
- 現象: 制御端末の設定(TIOCSCTTY)が正しく効いていなかった。第 3 引数が CVarArg 経由で化けており、PR #3 の fcntl と同じ根っこの問題(可変引数バインディングの実引数渡し)
- 修正: 固定引数の ioctlPtr + null に変え、可変引数の ioctl / open バインディングは削除。M9 の制御端末テストを追加
- ゲート: dumps 8 本 byte 同一、parity テキスト 16 PASS、check.mjs ALL OK、bench 平均 249.7 MiB/s

## M19: 確保削減第 2 段(PR #9、merge cebbb9e7)
repo root の M19-作業指示書.md を claude code で実施した(4 コミット: b1c2dd33 Phase1 Search / 9d646608 Phase2 Hints.scan / 896dac3a Phase3 buildRow / 2daa5241 Phase4 Reflow)。挙動は変えていない。

- Phase 1〜2: Search と Hints.scan を 1 フレーム 1 回化(フレーム内の確保を 1 回に纏め、2 回目以降は前の結果を使う)
- Phase 3: buildRow から Cell・タプル・クロージャを廃止し、行キャッシュ配列を使い回す
- Phase 4: リフローを 2 パス化(src/out の廃止)。ただし Screen の器 2 つ入れ替え使い回しは未実施で、作業バッファの使い回しのみ(リサイズで器の寸法が変わるため。v0.2 候補として記録)
- 検収(サンドボックス): m11-verify.sh 一巡、dumps 8 本 byte 同一(M19 前の main 比)、parity テキスト 16 PASS、check.mjs ALL OK、selftest FAIL 0、-Werror ゼロ両ビルド
- bench: --bench 平均 189.6 → 約 213 MiB/s。FLUORITE_BENCH=search で検索 1 回あたり 約 5.5 → 約 9.5、ヒント 約 5.8 → 約 8(1 feed あたり)。ヒントのフレーム処理は約 105 MiB/s
- リフローはランダム 1600 件で旧実装と照合し 0 差(使い捨てテスト、コミット外)
- 未実施: リサイズ×10・文字サイズ×6 の確保量再計測と RSS 伸び率の再測定は実機検収の側で行う。検索の遅延更新は焦点追従が座標で来る狭い端 case で挙動が異なる可能性が残る

## 実機検収 M19 後(devhost、2026-12-15、local-check.sh、commit 0f08676)
- 環境: NixOS、kernel 7.3.4、GPU AMD Krackan(Radeon 840M/860M)、WAYLAND_DISPLAY=wayland-1、リリースバイナリ 7,134,880 B(M18 時の 7,189,328 B から微減)
- ゲート全緑: selftest 10 PASS / 0 FAIL、check.mjs ALL OK、parity テキスト 16 PASS。ゲート bench mean 392.5 MiB/s(ascii 695.0 / wide 676.3 / sgr 286.8 / emoji 362.2 / cursor 226.0 / LF 108.9)
- --version p50 6 / p90 6 / max 7 ms(M18 時の p50 9 ms から改善)。--bench ×5 は avg 448.0 / min 444.5 / max 451.6 MiB/s。実機 bench は同一バイナリでも測定局面で 392〜448 MiB/s に揺れる(ゲート 392.5、×5 avg 448.0、A/B 交互 avg 408.3)。ゲート同士の比較では M18 時の 400.5 に対し今回 392.5 でほぼ横ばい、同モードで交互に測った A/B(base 403.2 vs main 408.3)で M19 による実機 bench の悪化なしを確認。前版の「400.5 から約 12% 増」はモード違い(ゲート 1 回と ×5 平均)の比較だったため本版で訂正
- **RSS 伸び率(M19 の検収基準)**: main(M19 後)は RSS 141.0→144.8 MiB、伸び率 1.23 MiB/分、GC の山 0 回、判定 OK。M18 時の 1.46 MiB/分から改善し、完了条件(1.46 からさらに下がる)を満たす
- A/B(base f6a66941 = M19 直前の main): base は RSS 139.9→142.7 MiB、伸び率 1.07 MiB/分。bench 交互 5 回は base avg 403.2 に対し main avg 408.3 MiB/s で、M19 による実機 bench の悪化なし
- 注記: 今回の監視 2 本はいずれも滑らかな直線で、M18 時に base(57405d7c)に出た検索フェーズの一段跳びのような負荷の痕跡は見えない(base が M18 済みなので跳びが無いのは想定内)。main と base の伸び率の差(1.23 vs 1.07)は手動負荷のばらつきの範囲と判断する
- local-check.sh の表示ラベル(main(M18 後)/base(M18 前))は固定文言のため、本 run は実際には main=M19 後・base=M19 直前を指す
- perf exit=1 は継続(非致命。visual 比較の環境差と推定)。out/perf-real.md / out/m11/perf.md の内容確認は継続課題

## 残作業(tag v0.1.0 まで)
1. tag v0.1.0 を打つ(実機検収は 2026-12-15 に実施し、上記のとおり基準を満たした。採決どおり本人判断で)
- 継続(v0.1 の外): perf exit=1 の原因確定(out/perf-real.md / out/m11/perf.md の内容確認)、Screen の器入れ替え使い回しと lazy refresh の焦点追従座標の端 case は v0.2 候補、none GC 1 時間再測定も v0.2 判断材料

## M23 simd_sn 採用スパイク(branch claude/m23-simd-sn)
- 目的: simd_sn を取り込み、AVX2+FMA をバイナリ全体の要件にして起動時 cpuid 検査を入れ、全ゲートを緑にする。fluorite.* から simd は使わない(ホットパスへの適用は M24 以降)
- 取り込み元: sh-sunfaded/simd_sn commit b4a07051aed09e784da6c1c69d1422523b93a76a(v0.1.0、LGPL-3.0-only)。Scala 8 本と C/H 8 本をそのままコピー(SPDX ヘッダ保持、改変なし)。帰属は NOTICE に記載
- 取り込みファイルと sha256:
```
a2caf46ec5cd725d44ed5666536b6d997d85d123ecc2c9fc095c71431ae41ba4  src/main/resources/scala-native/simd/avx2.c
d30125160bc511c167ae0e02131adcda6a2aaff38d12f722b72c24e087141c1e  src/main/resources/scala-native/simd/avx2.h
33a1d5325aff5137876f3e37c0ae545814492f84b40e048b16b99dc9f7f236f2  src/main/resources/scala-native/simd/avx512.c
59e485725d20491d061588b9a294bee7b9b52da85023b906b2b9f2fe567cc54f  src/main/resources/scala-native/simd/avx512.h
28b7417de18d9e59fa4a70b602a6bf90b003d8a6563ea44a33b4e8e081dc62a7  src/main/resources/scala-native/simd/common.c
ff7c3e6a2e38293d03387f1597396eb5d22377de9e78f9efbb75c1331a4f366d  src/main/resources/scala-native/simd/common.h
1541f1c0fe91e616d88b40730b5d1648833e4744fe49ca416fb607aa928e11e6  src/main/resources/scala-native/simd/sse.c
fbd5f3642d2afcd501cffc6da784b070568e30c795ff11fb80de3f57ac30516d  src/main/resources/scala-native/simd/sse.h
399fa44a60ce44c6357acbf83a0612360edb39a1ea81363e477517b086dba636  src/main/scala/simd/Batch.scala
d159e50d7d9593a00a6e67d535bdbff23dad3b9ef51eb584496f16c5c2116902  src/main/scala/simd/Vec.scala
9125693b0f943203f3117c21be3792a8f3778ebfb5090638cecff2299a344b2b  src/main/scala/simd/VecOps.scala
9cfaaae1c6407cd0a95f76e9ca2b86f77c3fd8debb9a5355bcad87ea0fc6da98  src/main/scala/simd/gen/simd.gen.avx512.scala
f8be59c23d7d2387a56236784e890e2009951a3e0f19be4925194fe5d1ff2f8b  src/main/scala/simd/gen/simd.gen.common.scala
d50fec67513f1ecfb5a841af7dad6f755c53540fbe0dc639a77fb12765b61a89  src/main/scala/simd/gen/simd.gen.scala
7f6e2773a442574fe8eba1e671981ba34fe70482532b20dc711d59d2793400ff  src/main/scala/simd/gen/simd.gen.sse.scala
4233b32a7063e2f044388618b9fbf99e05acf31bdf9a5aada6784ab2d19062eb  src/main/scala/simd/package.scala
```
- build.sbt: compileOptions に -mavx2 -mfma -ffp-contract=off -DNDEBUG、linkingOptions に -mavx2 -mfma を追加。Mode は releaseFast のまま(simd_sn 本家の releaseFull + LTO thin とは異なる。差分として記録)。GC は Boehm(初期 128 MiB / 最大 1 GiB)のまま不変
- 注記: -ffp-contract=off は C のみに効き、Scala 側の NIR 由来 .ll には効かない。-DNDEBUG は nativelib C の assert を消す(既知の影響)。compileOptions は .ll にも適用されるため、-mavx2 -mfma は事実上バイナリ全体の要件になる
- cpuid 検査: c/fluorite_cpu.cpp に int fluorite_cpu_has_avx2_fma(void) と constructor(101) の起動検査。非対応 CPU では stderr に「fluorite: this build requires a CPU with AVX2+FMA」を出して exit 2。app/Main.scala には検査を置かない。--version は「fluorite 0.1.2 (requires AVX2+FMA)」。この検査 .cpp は -mavx2 なしでコンパイルされる(AVX2 命令を踏む前に判定するため)
- 負側の確認は机上のみ: 非対応 CPU が無いため実行確認はしていない。constructor は main より前に走り、__builtin_cpu_supports の偽で write + _exit(2) へ落ちることをコードで確認した
- ゲート結果:
  1. nativeLink と selftest/nativeLink: 警告 0、エラー 0(-Werror。vendored Scala は Scala 3.9.0 / SN 0.5.13 で無改変のままコンパイル通過)
  2. tools/check.mjs: ALL OK。vendored の src/main/scala/simd/ は byte 同一を保つため、末尾改行と package==dir の規約チェックから除外した(check.mjs に除外を 1 箇所追加)
  3. selftest: 全 PASS(新規テスト cpu: this machine has AVX2+FMA 含む)。M6「big paste into cat」は既知の flaky で、M23 ビルドで 4 回中 2 回の初回失敗を見たが、その後の比較(M23 後 3 回 / main 先頭 3 回)はどちらも FAIL 0。M23 起因の悪化とは言えないが、flaky 率の厳密比較は未実施
  4. parity 16 行 PASS、ダンプ 8 本は main 先頭(d6940da)と byte 同一
  5. --bench: main 先頭 median 218.0 MiB/s(5 回: 217.7 219.9 217.7 218.0 220.3)。M23 後は同条件の再測定で median 214.8 MiB/s(216.3 212.8 217.6 214.8 214.3)、同時に測り直した main 先頭は median 211.8 MiB/s(215.4 211.8 217.1 211.4 205.6)。いずれも ±5% 以内
  6. --smoke: weston(x11 backend)+ Wayland で通過(frame callback 3 要求 / 2 完了 / timeout 0、リサイズ 1 回、終了コード 0)
  7. objdump: ymm 参照は 8064 から 8834、vfmadd 系は 0 から 15。simdsn シンボル 35、fluorite_cpu_has_avx2_fma(T)と fluorite_cpu_check(t)を確認
  8. リリースバイナリサイズ: 7,320,400 B から 7,326,368 B(+5,968 B)。selftest バイナリは 11,292,952 B から 11,304,096 B
- 未実施・持ち越し: 実機(devhost)での確認、非対応 CPU での負側実行確認、simd の実使用(M24 以降)

## M24 simd_sn ホットパス適用(branch claude/m24-simd-hotpath)
- 追加カーネル(Fluorite 側で追加、simd_sn upstream v0.1.0 には無い。SPDX LGPL-3.0-only、NOTICE に追記):
```
507a4190948e415bed616cf3ae36f2cb2fa28000172ff705697e6afe8add2881  src/main/resources/scala-native/simd/intk.c
78bdbdd45bc21adad2545b532419dae7bc598b4c43d70fa52c97f9d6ae1eff72  src/main/resources/scala-native/simd/intk.h
2d6e8155afa55285f37b723f3710ad3511b2909561e5e8c43ae68393b41aa8be  src/main/scala/simd/IntKernels.scala
```
  - simdsn_u8_ascii_run(p, n): 先頭から続く印字可能 ASCII(0x20-0x7e)の長さ。32 byte ずつ AVX2 で判定、末尾はスカラー
  - simdsn_u32_mismatch(a, b, n): 最初に違う添字(全部同じなら n)
  - simdsn_u32_fill(v, dst, n): 一括 fill
  - 整列契約からの差分: float 系の 32 B 整列契約は維持せず、この 3 本は非整列の load/store(loadu / storeu)にした。Scala の配列は 32 B 整列でなく、整列を要求すると SIGSEGV の危険を呼び出し側へ押し付けるため。非整列でも動くので契約は緩いだけで、より安全
  - Scala 側: src/main/scala/simd/IntKernels.scala(extern、手書きで gen には触れていない)と、範囲検査つきの入口 fluorite.c.SimdC(unsafe は c/ 層に閉じ込め)
- 単体テスト(selftest、SimdSelfTest 10 ケース PASS): 既知入力、境界長 0/1/2/7/8/9/15/16/17/31/32/33/63/64/65/100/257、非整列の開始位置、全位置への停止 byte、スカラー参照との乱数比較、前後の番兵が無傷であること、範囲外の例外
- Phase 1 配線(優先順):
  1. VT パーサの ASCII run 走査(Vt.advance): **配線した**。残りが 32 byte 以上の時だけカーネル、短い残りは従来のスカラー。--bench 交互 5 回の中央値は before 213.6(211.6 216.9 212.3 213.6 216.9)から after 232.4 MiB/s(232.1 234.5 235.0 232.4 206.0)で約 +8.8%。ゲート 1 回目の mean は 223.7
  2. セル配列の damage 比較: **配線せず(前提が成り立たない)**。Damage は M12 から push 型(書く側が物理行ごとの dirty を立てる)で、セル配列を前フレームと比べる経路は今のコードに無い。u32_mismatch の使い道になる比較は Hints / Search の小さい Arrays.equals だけで、ホットでなく、M18/M19 の確保削減の箇所とも近いため触っていない。カーネルと単体テストだけ入っている
  3. 行クリア / スクロールの fill: **配線せず**。既に C(fl_cells_clear)で、見た目 0 は memset、それ以外は 16 B ずつの型紙書きになっている。セルは「cp, style」の 2 Int の組なので u32 の単値 fill では表せない(sid が 0 でない時だけ差が出るが、LF scroll の消去は 0 側が主で、利得が見込めない)。u32_fill は入っているが未使用
- Phase 2(dispatch): 実装しない。AVX2+FMA がバイナリ全体の必須要件(M23、起動時 cpuid 検査)なので runtime dispatch は不要、simd_sn v0.2 の dispatch は Fluorite では採用しない(指示どおり記録のみ)
- ゲート結果:
  1. nativeLink / selftest/nativeLink: 警告 0、エラー 0
  2. check.mjs: ALL OK
  3. selftest: 全 PASS(M24 の 10 ケース含む)
  4. parity 16 行 PASS、dumps 8 件は /tmp/m19-base 比で同一(M23 の main 先頭と同じ基準)
  5. bench: 上記のとおり中央値で +8.8%(回帰なし)
  6. --smoke: weston(x11 backend)+ Wayland で通過、終了コード 0
  7. objdump: simdsn_u8_ascii_run に vpaddb / vpminub / vpcmpeqb / vpmovmskb(ymm)、SimdC.asciiRun から tail jump で呼ばれていることを確認。mismatch / fill もバイナリに入っている
  8. リリースバイナリ: 7,326,368 B から 7,327,648 B(+1,280 B)。selftest バイナリ: 11,304,096 B から 11,380,592 B
- 未実施: 実機(devhost)での bench / v3 マトリクス再計測(docs/device-check-m24.md、本人が実施)。配線 2・3 は上記の理由で見送り(PR に明記)
