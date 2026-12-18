#!/usr/bin/env bash
# tools/device-check-m24.sh: devhost 実機試験の自動化スクリプト (手順書: docs/device-check-m24.md、PR #21 ブランチ)
#
# M24 (PR #22) マージ後の devhost (HP OmniBook 5 / Ryzen AI 7 350 = AVX2+FMA対応、NixOS、niri/Wayland + fcitx5 + meltypeSKK) で
# 自動化できる節だけを回し、結果を OUTDIR/device-check-summary.md に機械記入する。
# 目視・対話が要る項目 (回帰の目視、IME、PRIMARY の GTK/XWayland 向き、ヒントの目視) は
# 「未確認」のまま残す (決め打ちしない)。
#
# 使い方 (グラフィカルセッションの端末から):
#   bash tools/device-check-m24.sh [OUTDIR] [options]
#     OUTDIR            既定 device-check-out
#     --bin PATH        対象バイナリ (既定 target/out/native0.5/scala-3.9.0/fluorite/fluorite-out)
#     --base-bin PATH   A/B 比較相手のバイナリ (任意。--bench を交互に5回ずつ回す)
#     --selftest PATH   selftest バイナリ (任意。指定時のみ実行)
#     --v3 DIR          v3 マトリクスの terminal-compare ディレクトリ (test_research の hikaku_terminal ブランチ)。存在確認と記録のみ
#     --run-v3          --v3 指定時に scripts-v3/bench_wall_v3.sh も実行する (資材側のパスはハードコードなので要確認)
#
# 出力: OUTDIR/device-check-summary.md (report-device-m24-2026-12-18.md の下書き)、
#       OUTDIR/env.txt, version.txt, selftest.txt, bench-*.txt, x11-primary.txt, v3-run.txt
set -u
cd "$(dirname "$0")/.."

OUT="device-check-out"
BIN="target/out/native0.5/scala-3.9.0/fluorite/fluorite-out"
BASE_BIN=""
SELFTEST=""
V3=""
RUN_V3=0
while [ $# -gt 0 ]; do
  case "$1" in
    --bin) BIN="$2"; shift 2;;
    --base-bin) BASE_BIN="$2"; shift 2;;
    --selftest) SELFTEST="$2"; shift 2;;
    --v3) V3="$2"; shift 2;;
    --run-v3) RUN_V3=1; shift;;
    *) OUT="$1"; shift;;
  esac
done
mkdir -p "$OUT"
SUMMARY="$OUT/device-check-summary.md"

median() { sort -n "$1" | awk '{ v[NR]=$1 } END { if (NR==0) { print "?"; exit } if (NR%2) print v[(NR+1)/2]; else printf "%.1f\n", (v[NR/2]+v[NR/2+1])/2 }'; }
bench_mean() { awk '/^bench:/ && /mean/ { for(i=1;i<=NF;i++) if($i ~ /^[0-9]+(\.[0-9]+)?$/) { print $i; exit } }' "$1"; }

{
  echo "# device-check-m24 実機試験サマリ (自動記入分)"
  echo
  echo "- 実施日: $(date -Iseconds)"
  echo "- ホスト: $(uname -srm)"
  echo "- WAYLAND_DISPLAY=${WAYLAND_DISPLAY:-未設定} DISPLAY=${DISPLAY:-未設定}"
  echo "- git HEAD: $(git rev-parse HEAD 2>/dev/null || echo 不明)"
  echo "- BIN: $BIN (sha256 $(sha256sum "$BIN" 2>/dev/null | cut -d' ' -f1), $(stat -c%s "$BIN" 2>/dev/null || echo ?) B)"
  [ -n "$BASE_BIN" ] && echo "- BASE_BIN: $BASE_BIN (sha256 $(sha256sum "$BASE_BIN" 2>/dev/null | cut -d' ' -f1))"
  echo
  echo "## §0 環境"
  grep -m1 '^flags' /proc/cpuinfo | tr ' ' '\n' | grep -x -e avx2 -e fma | sort -u | sed 's/^/- cpuinfo: /' >> "$SUMMARY"
  echo "-備考: 実機の定量比較は local-check.sh も併用可"
} > "$SUMMARY"

echo "== §1 AVX2 必須化の正側 (未決9)"
AVX2=なし; FMA=なし
grep -m1 '^flags' /proc/cpuinfo | grep -qw avx2 && AVX2=あり
grep -m1 '^flags' /proc/cpuinfo | grep -qw fma && FMA=あり
echo "- cpuinfo: avx2=$AVX2 fma=$FMA"
{
  echo "## §1 AVX2 必須化の正側 (未決9)"
  echo "- cpuinfo flags: avx2=$AVX2 fma=$FMA"
} >> "$SUMMARY"
if [ -x "$BIN" ]; then
  "$BIN" --version > "$OUT/version.txt" 2>&1
  if grep -q "(requires AVX2+FMA)" "$OUT/version.txt"; then
    echo "- --version に要件表記あり: OK ($(cat "$OUT/version.txt"))"
    echo "- --version: OK ($(cat "$OUT/version.txt"))" >> "$SUMMARY"
  else
    echo "- --version に要件表記なし: NG ($(cat "$OUT/version.txt"))"
    echo "- --version: NG ($(cat "$OUT/version.txt"))" >> "$SUMMARY"
  fi
  if [ -n "${WAYLAND_DISPLAY:-}" ] || [ -n "${DISPLAY:-}" ]; then
    timeout 3 "$BIN" >/dev/null 2>&1; rc=$?
    if [ "$rc" -eq 124 ]; then
      echo "- 起動スモーク: 3秒生存 OK (cpuid検査を通過して起動)"
      echo "- 起動スモーク: OK (3秒生存、cpuid検査通過)" >> "$SUMMARY"
    else
      echo "- 起動スモーク: rc=$rc (即時終了。cpuid負側なら exit 2 の可能性)"
      echo "- 起動スモーク: rc=$rc" >> "$SUMMARY"
    fi
  else
    echo "- グラフィカルセッション未検出のため起動スモークは省略 (手動で通常起動を確認)"
    echo "- 起動スモーク: 省略 (セッション未検出、手動確認へ)" >> "$SUMMARY"
  fi
else
  echo "- BIN が見つからない: $BIN (--bin で指定)"
  echo "- BIN 不明のため §1 は未実施" >> "$SUMMARY"
fi
echo "- 負側 (非AVX2 CPU で exit 2): 非対応機が手元に無いため未実施 (机上確認のみ)" 
echo "- 負側 (非AVX2 CPU): 未実施 (非対応機なし、机上確認のみ)" >> "$SUMMARY"

echo "== §2 回帰確認"
if [ -n "$SELFTEST" ] && [ -x "$SELFTEST" ]; then
  "$SELFTEST" > "$OUT/selftest.txt" 2>&1; rc=$?
  pass=$(grep -c '^PASS' "$OUT/selftest.txt" || true)
  fail=$(grep -c '^FAIL' "$OUT/selftest.txt" || true)
  echo "- selftest: rc=$rc PASS=${pass} FAIL=${fail}"
  {
    echo
    echo "## §2 回帰確認"
    echo "- selftest: rc=$rc PASS=${pass} FAIL=${fail} (詳細は selftest.txt)"
  } >> "$SUMMARY"
else
  echo "- selftest 未指定のため未実施 (--selftest で渡す)"
  {
    echo
    echo "## §2 回帰確認"
    echo "- selftest: 未実施 (--selftest 未指定)"
  } >> "$SUMMARY"
fi
echo "  [手動] niri で描画・スクロール・リサイズを目視 / fcitx5+meltypeSKK で preedit→変換→確定"
{
  echo "- [手動・未確認] 描画/スクロール/リサイズの目視"
  echo "- [手動・未確認] IME preedit→変換→確定 (fcitx5+meltypeSKK)"
} >> "$SUMMARY"

echo "== §3 PRIMARY selection (未決5)"
if command -v Xvfb >/dev/null 2>&1 && [ -f tools/x11-primary-test.sh ]; then
  bash tools/x11-primary-test.sh > "$OUT/x11-primary.txt" 2>&1; rc=$?
  echo "- x11-primary-test (Xvfb): rc=$rc (詳細 $OUT/x11-primary.txt)"
  {
    echo
    echo "## §3 PRIMARY selection (未決5)"
    echo "- X11 側 (Xvfb 自動テスト): rc=$rc (詳細は x11-primary.txt)"
  } >> "$SUMMARY"
else
  echo "- Xvfb または tools/x11-primary-test.sh が無いため X11 側自動テストは未実施"
  {
    echo
    echo "## §3 PRIMARY selection (未決5)"
    echo "- X11 側自動テスト: 未実施 (Xvfb またはテストスクリプトなし)"
  } >> "$SUMMARY"
fi
{
  echo "- [手動・未確認] GTK アプリ (gtk-enable-primary-paste=TRUE 前提) へ中ボタンクリックで貼り付け"
  echo "- [手動・未確認] Wayland アプリから X11 アプリ (XWayland) への PRIMARY の向き"
} >> "$SUMMARY"

echo "== §4 実機計測 (--bench 交互5回)"
rm -f "$OUT"/bench-*.values
run_bench() { # $1=bin $2=tag
  local i
  for i in 1 2 3 4 5; do
    "$1" --bench > "$OUT/bench-$2-$i.txt" 2>&1
    bench_mean "$OUT/bench-$2-$i.txt" >> "$OUT/bench-$2.values"
  done
  echo "- $2 中央値: $(median "$OUT/bench-$2.values") MiB/s (値: $(tr '\n' ' ' < "$OUT/bench-$2.values"))"
}
[ -x "$BIN" ] && run_bench "$BIN" main
if [ -n "$BASE_BIN" ] && [ -x "$BASE_BIN" ]; then run_bench "$BASE_BIN" base; fi
{
  echo
  echo "## §4 実機計測"
  [ -f "$OUT/bench-main.values" ] && echo "- --bench main 中央値: $(median "$OUT/bench-main.values") MiB/s"
  if [ -f "$OUT/bench-base.values" ]; then
    m=$(median "$OUT/bench-main.values"); b=$(median "$OUT/bench-base.values")
    cmp=$(awk -v m="$m" -v b="$b" 'BEGIN { if (b+0>0) printf "%+.1f%%", (m-b)/b*100; else print "?" }')
    echo "- --bench base 中央値: $b MiB/s"
    echo "- 比較: $cmp (±5%以内なら回帰なし、+なら改善)"
    echo "- 比較: $cmp (±5%以内なら回帰なし)" >> "$SUMMARY"
  else
    echo "- --bench base: 未実施 (--base-bin 未指定。M24 済み main の記録値 232.4 MiB/s と比較)"
  fi
} >> "$SUMMARY"
if [ -n "$V3" ]; then
  if [ -f "$V3/scripts-v3/bench_wall_v3.sh" ]; then
    echo "- v3 マトリクス資材: $V3 に存在 (scripts-v3/bench_wall_v3.sh を確認)"
    echo "- v3 マトリクス資材: $V3 に存在" >> "$SUMMARY"
    if [ "$RUN_V3" -eq 1 ]; then
      echo "  v3 マトリクスを実行する (時間がかかる。資材側のハードコードパスを先に確認)"
      (cd "$V3" && bash scripts-v3/bench_wall_v3.sh > "$OUT/v3-run.txt" 2>&1); rc=$?
      echo "- v3 実行: rc=$rc (詳細 $OUT/v3-run.txt)"
      echo "- v3 マトリクス実行: rc=$rc (詳細は v3-run.txt、results-v3/ を集計して kuraokami との差を見る)" >> "$SUMMARY"
    else
      echo "  v3 は記録のみ (--run-v3 で実行可。または run-v3-claude.md を claude code に渡す)"
      echo "- v3 マトリクス: 資材確認のみ (--run-v3 なし。kuraokami とのペイロード差の再確認は別途)" >> "$SUMMARY"
    fi
  else
    echo "- v3 マトリクス資材が $V3 に見つからない"
    echo "- v3 マトリクス: 資材なし ($V3)" >> "$SUMMARY"
  fi
else
  echo "- v3 マトリクス: --v3 未指定のため未実施 (起動時間ケースは未決8の参考値として v3 で計測)"
  echo "- v3 マトリクス: 未実施 (--v3 未指定。起動時間は未決8の参考値として v3 で計測)" >> "$SUMMARY"
fi

echo "== §5 ヒント表示の目視 (未決6)"
if command -v grim >/dev/null 2>&1; then
  echo "- grim あり。ヒントを開いた状態で例: grim $OUT/hint-fluorite.png"
  echo "- grim: あり (ヒント表示の手動撮影に使用可)" >> "$SUMMARY"
else
  echo "- grim なし。スクリーンショットは別手段で"
  echo "- grim: なし (スクリーンショットは別手段)" >> "$SUMMARY"
fi
echo "- [手動・未確認] ヒントのスクリーンショットを alacritty 0.17.0 と並べて記録" >> "$SUMMARY"

{
  echo
  echo "## §5 ヒント表示 (未決6)"
  echo "- [手動・未確認] ヒント表示のスクリーンショットを alacritty 0.17.0 と並べて記録 (差は v0.1 では記録上の差異として残す方針)"
  echo
  echo "## §6 報告"
  echo "- このファイルが自動記入分。手動項目は「未確認」のまま残した"
  echo "- まとめ先: report-device-m24-2026-12-18.md (専用ブランチ+PR、main 直 push 禁止)"
} >> "$SUMMARY"

echo
echo "== 完了: $SUMMARY に自動記入済み。「未確認」の手動項目を埋めて report-device-m24-2026-12-18.md へ"
