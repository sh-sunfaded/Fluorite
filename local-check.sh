#!/usr/bin/env bash
# local-check.sh: devhost(実 GPU + Wayland)でのローカル検収
#
# PR #7(M18: Reflow・Search・Hints の確保削減)を取り込んだ main を実機で試すための一巡。
# グラフィカルセッションの端末(通常モード)から実行すること。selftest は nix develop の外で実行する。
#
#   bash local-check.sh [OUTDIR] [RSS監視秒]
#
#   1) release + selftest 両ビルド(nix develop path: 経由)
#   2) m11-verify.sh の回帰ゲート(selftest / check / parity + dumps / bench / Xvfb perf)
#   3) 実 GPU の確認(要 Wayland セッション):
#      - バイナリサイズと起動時間(--version × 10 の平均)
#      - 起動スモーク(プロセスが 3 秒生きていること)
#      - tools/parity.mjs --perf の実 GPU 測定(alacritty が PATH にある時のみ。
#        M17 Phase 3 の「alacritty 比 1.87 倍からの改善」はここで見る)
#      - RSS 監視(既定 180 秒)。その間に手で負荷をかけると M18 の効果が伸び方に出る:
#          リサイズ(ドラッグ)を数回 / Ctrl+= Ctrl+- Ctrl+0
#          検索(Ctrl+Shift+F)を開いたまま出力を流す / ヒント(Ctrl+Shift+U)
#      結果は OUTDIR/local-summary.md にまとまる。
set -u
cd "$(dirname "$0")"
OUT="${1:-local-out}"
RSS_SECONDS="${2:-180}"
mkdir -p "$OUT"

FPID=""
cleanup() { [ -n "${FPID:-}" ] && kill "$FPID" 2>/dev/null; }
trap cleanup EXIT

run_node() {
  if command -v node >/dev/null 2>&1; then node "$@"; else nix develop path:. -c node "$@"; fi
}

echo "== [1/3] ビルド(release + selftest)"
nix develop path:. -c sbt shutdown >/dev/null 2>&1 || true
nix develop path:. -c sbt nativeLink || exit 2
nix develop path:. -c sbt selftest/nativeLink || exit 2
BIN=$(ls target/out/*/scala-3.9.0/fluorite/fluorite-out 2>/dev/null | head -1)
[ -x "$BIN" ] || { echo "release binary not found" >&2; exit 2; }
echo "bin: $BIN ($(stat -c %s "$BIN") bytes)"

echo "== [2/3] 回帰ゲート(m11-verify.sh)"
if bash m11-verify.sh "$OUT/m11"; then
  echo "gate: OK"
else
  echo "gate: m11-verify.sh exit=$? — $OUT/m11/ を確認して"
fi
grep -E '^bench:' "$OUT/m11/bench.txt" 2>/dev/null | tee "$OUT/bench.txt"

echo "== [3/3] 実 GPU の確認"
if [ -z "${WAYLAND_DISPLAY:-}" ] && [ -z "${DISPLAY:-}" ]; then
  echo "WAYLAND_DISPLAY / DISPLAY が空。グラフィカルセッションの端末から実行してください(ここまでで中断)"
  exit 0
fi
SUM="$OUT/local-summary.md"
: >"$SUM"

echo "-- 起動時間(--version × 10)"
total=0
for i in $(seq 10); do
  s=$(date +%s%N); "$BIN" --version >/dev/null 2>&1; e=$(date +%s%N)
  ms=$(( (e - s) / 1000000 )); echo "  run$i: ${ms} ms"; total=$(( total + ms ))
done
avg=$(( total / 10 ))
echo "--version avg: ${avg} ms" | tee -a "$SUM"
echo "binary: $(stat -c %s "$BIN") bytes" | tee -a "$SUM"

echo "-- 起動スモーク"
"$BIN" >/dev/null 2>&1 &
FPID=$!
sleep 3
if kill -0 "$FPID" 2>/dev/null; then
  echo "alive after 3s: OK" | tee -a "$SUM"
else
  echo "alive after 3s: NG(3 秒以内に落ちた)" | tee -a "$SUM"
fi
kill "$FPID" 2>/dev/null; wait "$FPID" 2>/dev/null; FPID=""

if command -v alacritty >/dev/null 2>&1; then
  echo "-- 実 GPU perf(vs alacritty、M17 Phase 3 の再計測)"
  run_node tools/parity.mjs --perf --out "$OUT/perf-real.md" >/dev/null 2>&1
  echo "  perf exit=$? → $OUT/perf-real.md"
  cat "$OUT/perf-real.md" >>"$SUM" 2>/dev/null || true
else
  echo "-- alacritty が PATH にないので実 GPU perf は省略"
fi

echo "-- RSS 監視 ${RSS_SECONDS} 秒"
echo "   この間に手で負荷をかけると M18 の効果が RSS の伸び方に出る:"
echo "   リサイズを数回 / Ctrl+= Ctrl+- Ctrl+0 / 検索(Ctrl+Shift+F)を開いたまま出力を流す / ヒント(Ctrl+Shift+U)"
"$BIN" >/dev/null 2>&1 &
FPID=$!
rss_of() { awk '/^VmRSS/{print $2}' "/proc/$1/status" 2>/dev/null; }
sleep 2
first=$(rss_of "$FPID"); max=$first
n=0
while [ "$n" -lt "$RSS_SECONDS" ]; do
  sleep 5; n=$(( n + 5 ))
  r=$(rss_of "$FPID")
  [ -n "$r" ] || { echo "  process exited at +${n}s"; break; }
  [ "$r" -gt "$max" ] && max=$r
  echo "  +${n}s: ${r} kB (max ${max})"
done
end=$(rss_of "$FPID")
kill "$FPID" 2>/dev/null; wait "$FPID" 2>/dev/null; FPID=""
{
  echo ""
  echo "## RSS(${RSS_SECONDS} 秒、手動負荷)"
  echo "- 開始: ${first:-?} kB / 終了: ${end:-?} kB / 最大: ${max:-?} kB / 伸び: $(( ${end:-0} - ${first:-0} )) kB"
  echo "- 目安: M18 後は操作を挟んでも数百 MiB 単位では増えない(Boehm が回収する)。増え続ける場合は報告を"
} | tee -a "$SUM"

echo "== 完了。結果: $OUT/local-summary.md / ゲート詳細: $OUT/m11/"
