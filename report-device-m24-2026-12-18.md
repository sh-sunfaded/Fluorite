# 実機試験報告 (devhost、M24 後) - 2026-12-18

- 対象機: devhost (HP OmniBook 5 16-ag1xxx / Ryzen AI 7 350 = AVX2+FMA対応、NixOS、niri/Wayland + fcitx5 + meltypeSKK、AMD Radeon 860M / Mesa 26.3.0)
- 実施日: 2026-12-18
- 実施時 main: ee0056bd (PR #21 手順書、PR #23 スクリプトのマージ済み)
- 実行: tools/device-check-m24.sh (手順書 docs/device-check-m24.md) を2回実行 (2回目は --selftest なしで同じ OUTDIR を上書き。詳細は「既知の注意」)
- 使用バイナリ: release `target/out/native0.5/scala-3.9.0/fluorite/fluorite-out` (sha256 c1df8a19f25a7704c7d2c91fb0d21048a9db5dce9255778548bb2843acff1512, 7,273,928 B, releaseFast)

## §1 AVX2 必須化の正側 (未決9) - 確認済み

- /proc/cpuinfo: avx2=あり fma=あり
- `--version` 出力: `fluorite 0.1.2 (requires AVX2+FMA)` に要件表記あり
- 起動スモーク: timeout 3 で3秒生存 (cpuid 検査を通過して通常起動)
- 負側 (非AVX2 CPU で exit 2): 非対応機が手元に無いため未実施 (机上確認のみ)

## §2 回帰確認 - 自動分は緑、目視は未確認

- selftest (1回目実行時に --selftest 指定): rc=0, PASS=14, FAIL=0。M24 simd kernels 10ケースを含む全 PASS、M1 (nix外連携) も実機で OK ("saw FLUORITE_M1_OK")
- [未確認] 描画/スクロール/リサイズの目視 (niri セッション)
- [未確認] IME preedit→変換→確定 (fcitx5+meltypeSKK)

## §3 PRIMARY selection (未決5) - 未実施

- X11 側自動テスト: devhost に Xvfb が無いため未実施 (tools/x11-primary-test.sh はあるが Xvfb が要る)
- [未確認] GTK アプリ (gtk-enable-primary-paste=TRUE 前提) へ中ボタンクリックで貼り付け
- [未確認] Wayland アプリから X11 アプリ (XWayland) への PRIMARY の向き

## §4 実機計測

- `--bench` (devhost 実機、Ryzen AI 7 350):
  - 1回目: 中央値 446.3 MiB/s (値: 432.7 430.9 450.6 446.6 446.3)
  - 2回目: 中央値 444.0 MiB/s (値: 434.0 450.4 444.0 435.6 457.2)
  - 備考: サンドボックス機の記録値 (M24後 232.4 MiB/s) とは別機種のため絶対値は比較対象外。同一機 A/B は --base-bin で可能
- v3 マトリクス再計測: 未実施。devhost に /home/user/hikaku_terminal/terminal-compare と /home/user/term-compare/fluorite が存在しない (v3 資材側のハードコードパス)。資材の場所を確認してから再計測する。kuraokami とのペイロード差 (M23時点で最大約9ms) が縮んだかは未確認

## §5 ヒント表示の目視 (未決6) - 未確認

- devhost に grim が無いためスクリーンショット未取得
- [未確認] ヒント表示を alacritty 0.17.0 と並べて記録 (差は v0.1 では記録上の差異として残す方針)

## 既知の注意・改善点

- tools/device-check-m24.sh は同じ OUTDIR を上書きする (2回目の実行で1回目の selftest 行が消えた。1回目の selftest 結果は実行ログに残っている)。改善案: 既定 OUTDIR に時刻を足すか、上書き前に確認する
- 実行結果の device-check-out/ が test commit (97924439) として main へ直pushされた。この PR で .gitignore に `device-check-out/` を追加済み (以後は git status に出ない)。過去の test commit の除去は本人判断

## 次の一手

1. 未確認4項目 (目視回帰、IME、PRIMARY 2点、ヒント目視) を devhost で手動確認し、この報告書を更新
2. v3 資材のパスを devhost で確認し、bench 側コピーも含めて再計測 (--run-v3)
3. 未決5/6/9 の実機確定が取れ次第、v0.1-追加要件仕様書の未決リストへ反映
