#!/usr/bin/env bash
# local-check.sh: devhost(実 GPU + Wayland)でのローカル検収(深掘り版)
#
# PR #7(M18: Reflow・Search・Hints の確保削減)を取り込んだ main を実機で深く調べる一巡。
# グラフィカルセッションの端末(通常モード)から実行すること。selftest は nix develop の外で実行する。
#
#   bash local-check.sh [OUTDIR] [RSS監視秒] [--base COMMIT]
#
#   OUTDIR       既定 local-out。同じ OUTDIR を使うと前回の結果は上書きされる。
#   RSS監視秒    既定 180。
#   --base COMMIT  M18 前などの commit(例: 57405d7c)を指定すると git worktree に別ビルドして
#                bench と RSS 監視の A/B 比較まで回す(RSS 監視は 2 周になる)。
#
#   [1/4] ビルド(release + selftest、nix develop path: 経由)
#   [2/4] 回帰ゲート(m11-verify.sh: selftest / check / parity + dumps / bench / Xvfb perf)
#   [3/4] 実 GPU 定量(要 Wayland セッション):
#         - 実行環境の記録(commit / kernel / GPU / WAYLAND_DISPLAY)
#         - --version × 20(p50 / p90 / max)
#         - --bench × 5(平均 / 最小 / 最大。GNU time があれば各回の最大 RSS も)
#         - 起動スモーク(3 秒生きていること)
#         - tools/parity.mjs --perf の e2e 測定(alacritty が PATH にある時のみ。Xvfb + ソフトウェア GL。
#           実 GPU Wayland の alacritty 比(M17 Phase 3)は含まないので注意)
#         - RSS / PSS 監視(1 秒刻み → OUTDIR/rss.csv)。手動負荷をかけると M18 の効果が伸び方に出る。
#           終わりに伸び率(MiB/分)と GC の山の目安(4 MiB 超の波の回数)を集計する
#   [4/4] A/B 比較(--base 指定時):
#         - base を worktree に展開してビルドし、bench を main と交互に 5 回ずつ
#         - RSS / PSS 監視を base でもう 1 周(毎回同じ手順の負荷をかけること)
#         - 伸び率の比較を OUTDIR/local-summary.md に書き足す
#
#   結果: OUTDIR/local-summary.md に要約、OUTDIR/rss.csv に全サンプル、OUTDIR/m11/ にゲート詳細。
set -u
cd "$(dirname "$0")"
OUT="${1:-local-out}"
RSS_SECONDS="${2:-180}"
BASE_COMMIT=""
if [ "${3:-}" = "--base" ] && [ -n "${4:-}" ]; then BASE_COMMIT="$4"; fi
mkdir -p "$OUT"

FPID=""
cleanup() { [ -n "${FPID:-}" ] && kill "$FPID" 2>/dev/null; }
trap cleanup EXIT

run_node() {
  if command -v node >/dev/null 2>&1; then node "$@"; else nix develop path:. -c node "$@"; fi
}
rss_of() { awk '/^VmRSS/{print $2}' "/proc/$1/status" 2>/dev/null; }
pss_of() { awk '/^Pss:/{print $2}' "/proc/$1/smaps_rollup" 2>/dev/null; }
hwm_of() { awk '/^VmHWM/{print $2}' "/proc/$1/status" 2>/dev/null; }

bench_value() {  # bench 出力の mean 行から数値を取り出す(bench: mean 400.5 MiB/s)
  awk '/^bench:/ && /mean/ { for(i=1;i<=NF;i++) if($i ~ /^[0-9]+(\.[0-9]+)?$/) { print $i; exit } }' "$1"
}

value_stats() {  # FILE LABEL UNIT: 平均 / 最小 / 最大
  sort -n "$1" | awk -v label="$2" -v unit="$3" '
    { s+=$1; if(NR==1){mn=$1; mx=$1} if($1<mn)mn=$1; if($1>mx)mx=$1 }
    END {
      if(NR==0) { printf "%s: (値を抽出できなかった。生出力を確認して)\n", label }
      else { printf "%s: avg %.1f / min %.1f / max %.1f %s\n", label, s/NR, mn, mx, unit }
    }'
}

ver_stats() {  # FILE N: p50 / p90 / max
  sort -n "$1" | awk -v n="$2" '
    { v[NR]=$1 }
    END { printf "p50 %d / p90 %d / max %d ms\n", v[int((n+1)/2)], v[int(n*0.9+0.5)], v[n] }'
}

# RSS / PSS 監視: watch_rss BIN LABEL DIR SECONDS
watch_rss() {
  bin="$1"; label="$2"; dir="$3"; secs="$4"
  mkdir -p "$dir"
  echo "-- RSS / PSS 監視($label、${secs} 秒、1 秒刻み → $dir/rss.csv)"
  echo "   毎回同じ手順の負荷をかける:"
  echo "   (1) 端末の中で while :; do seq 1 200; done を実行して出力を流す"
  echo "   (2) 検索(Ctrl+Shift+F)を開いて 5 文字打ち、開いたまま 30 秒置く"
  echo "   (3) ヒント(Ctrl+Shift+U)を開く"
  echo "   (4) リサイズ(ドラッグ)を 5 回 / Ctrl+= Ctrl+- Ctrl+0 を 3 回ずつ"
  echo "   (出力を止める時は Ctrl+C)"
  "$bin" >/dev/null 2>&1 &
  FPID=$!
  sleep 2
  csv="$dir/rss.csv"
  echo "elapsed_s,rss_kB,pss_kB" >"$csv"
  start=$(date +%s)
  while :; do
    sleep 1
    t=$(( $(date +%s) - start ))
    [ "$t" -ge "$secs" ] && break
    kill -0 "$FPID" 2>/dev/null || { echo "  process exited at +${t}s"; break; }
    r=$(rss_of "$FPID"); p=$(pss_of "$FPID")
    echo "${t},${r:-0},${p:-0}" >>"$csv"
    if [ $(( t % 10 )) -eq 0 ]; then echo "  +${t}s rss=${r:-?} kB pss=${p:-?} kB"; fi
  done
  hwm=$(hwm_of "$FPID")
  kill "$FPID" 2>/dev/null; wait "$FPID" 2>/dev/null; FPID=""
  awk -F, -v label="$label" -v hwm="${hwm:-?}" -v gfile="$dir/growth.txt" '
    NR>1 { n++; t[n]=$1; rss[n]=$2; pss[n]=$3; if(n==1||$2>mx) mx=$2 }
    END {
      if (n<10) { print label ": サンプル不足(" n " 件)"; printf "?" > gfile; exit }
      f=0; l=0
      for(i=1;i<=10;i++) f+=rss[i]
      for(i=n-9;i<=n;i++) l+=rss[i]
      fa=f/10; la=l/10
      st=0; sr=0; stt=0; str=0
      for(i=1;i<=n;i++){ st+=t[i]; sr+=rss[i]; stt+=t[i]*t[i]; str+=t[i]*rss[i] }
      slope=(n*str-st*sr)/(n*stt-st*st)
      grow=slope*60/1024
      climbs=0; last=0
      for(i=2;i<=n;i++){
        d=rss[i]-rss[i-1]
        if(d>4096) nd=1; else if(d<-4096) nd=-1; else nd=0
        if(nd!=0){ if(nd==1 && last!=1) climbs++; last=nd }
      }
      printf "%s: 開始 %.0f kB / 終了 %.0f kB / 最大 %.0f kB / HWM %s kB\n", label, fa, la, mx, hwm
      printf "%s: 伸び率 %.2f MiB/分(回帰斜め率) / GC の山の目安 %d 回 / PSS 最終 %.0f kB\n", label, grow, climbs, pss[n]
      if(grow<5) v="OK(Boehm が回収している)"
      else if(grow<50) v="やや増(要経過観察)"
      else v="要確認(増え続けている)"
      printf "%s: 判定 %s\n", label, v
      printf "%.2f", grow > gfile
    }' "$csv" | tee "$dir/summary.txt"
}

echo "== [1/4] ビルド(release + selftest)"
nix develop path:. -c sbt shutdown >/dev/null 2>&1 || true
nix develop path:. -c sbt nativeLink || exit 2
nix develop path:. -c sbt selftest/nativeLink || exit 2
BIN=$(ls target/out/*/scala-3.9.0/fluorite/fluorite-out 2>/dev/null | head -1)
[ -x "$BIN" ] || { echo "release binary not found" >&2; exit 2; }
echo "bin: $BIN ($(stat -c %s "$BIN") bytes)"

echo "== [2/4] 回帰ゲート(m11-verify.sh)"
if bash m11-verify.sh "$OUT/m11"; then
  echo "gate: OK"
else
  echo "gate: m11-verify.sh exit=$? — $OUT/m11/ を確認して"
fi
grep -E '^bench:' "$OUT/m11/bench.txt" 2>/dev/null | tee "$OUT/bench.txt"

echo "== [3/4] 実 GPU の確認"
if [ -z "${WAYLAND_DISPLAY:-}" ] && [ -z "${DISPLAY:-}" ]; then
  echo "WAYLAND_DISPLAY / DISPLAY が空。グラフィカルセッションの端末から実行してください(ここまでで中断)"
  exit 0
fi
SUM="$OUT/local-summary.md"
: >"$SUM"

{
  echo "# local-check 実行記録"
  echo "- 日時: $(date '+%Y-%m-%d %H:%M:%S %Z')"
  echo "- commit: $(git rev-parse --short HEAD 2>/dev/null || echo '?')"
  echo "- kernel: $(uname -sr)"
  if command -v lspci >/dev/null 2>&1; then
    gpu=$(lspci 2>/dev/null | grep -iE 'vga|3d|display' | head -2)
    echo "- GPU: $gpu"
  else
    echo "- GPU: (lspci なし)"
  fi
  echo "- WAYLAND_DISPLAY: ${WAYLAND_DISPLAY:-(空)}"
  echo "## 定量"
} | tee -a "$SUM"

echo "-- 起動時間(--version × 20)"
: >"$OUT/version-ms.txt"
for i in $(seq 20); do
  s=$(date +%s%N); "$BIN" --version >/dev/null 2>&1; e=$(date +%s%N)
  echo $(( (e - s) / 1000000 )) >>"$OUT/version-ms.txt"
done
echo "--version: $(ver_stats "$OUT/version-ms.txt" 20)" | tee -a "$SUM"

echo "-- --bench × 5"
: >"$OUT/bench-values.txt"
for i in $(seq 5); do
  if [ -x /usr/bin/time ]; then
    /usr/bin/time -f "%e s / %M kB peak" -o "$OUT/bench-time-$i.txt" "$BIN" --bench >"$OUT/bench-$i.txt" 2>&1
  else
    "$BIN" --bench >"$OUT/bench-$i.txt" 2>&1
  fi
  bench_value "$OUT/bench-$i.txt" >>"$OUT/bench-values.txt"
done
value_stats "$OUT/bench-values.txt" "--bench(5 回)" "MiB/s" | tee -a "$SUM"
[ -x /usr/bin/time ] && paste "$OUT"/bench-time-*.txt | sed 's/^/  /' | tee "$OUT/bench-peaks.txt"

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
  echo "-- e2e perf vs alacritty(Xvfb + ソフトウェア GL。実 GPU Wayland の測定は含まない)"
  run_node tools/parity.mjs --perf --out "$OUT/perf-real.md" >/dev/null 2>&1
  echo "  perf exit=$? → $OUT/perf-real.md(exit=1 は visual 比較の失敗。内訳はこのファイル)"
  cat "$OUT/perf-real.md" >>"$SUM" 2>/dev/null || true
else
  echo "-- alacritty が PATH にないので実 GPU perf は省略" | tee -a "$SUM"
fi

watch_rss "$BIN" "main(M18 後)" "$OUT" "$RSS_SECONDS"
cat "$OUT/summary.txt" >>"$SUM" 2>/dev/null || true

if [ -n "$BASE_COMMIT" ]; then
  echo "== [4/4] A/B 比較(base: $BASE_COMMIT)"
  if ! command -v git >/dev/null 2>&1; then
    echo "git がないので A/B は省略"
  else
    W="$OUT/base-worktree"
    git worktree remove --force "$W" >/dev/null 2>&1 || true
    rm -rf "$W"
    if git worktree add --detach "$W" "$BASE_COMMIT"; then
      echo "-- base のビルド($BASE_COMMIT)"
      if ( cd "$W" && nix develop path:. -c sbt shutdown >/dev/null 2>&1; nix develop path:. -c sbt nativeLink ); then
        BBIN=$(ls "$W"/target/out/*/scala-3.9.0/fluorite/fluorite-out 2>/dev/null | head -1)
        if [ -x "$BBIN" ]; then
          echo "-- bench を main と交互に 5 回ずつ"
          : >"$OUT/ab-base.txt"; : >"$OUT/ab-main.txt"
          for i in $(seq 5); do
            "$BBIN" --bench >"$OUT/ab-base-$i.txt" 2>&1
            bench_value "$OUT/ab-base-$i.txt" >>"$OUT/ab-base.txt"
            "$BIN" --bench >"$OUT/ab-main-$i.txt" 2>&1
            bench_value "$OUT/ab-main-$i.txt" >>"$OUT/ab-main.txt"
          done
          value_stats "$OUT/ab-base.txt" "bench base($BASE_COMMIT)" "MiB/s" | tee -a "$SUM"
          value_stats "$OUT/ab-main.txt" "bench main(M18 後)" "MiB/s" | tee -a "$SUM"
          watch_rss "$BBIN" "base($BASE_COMMIT)" "$OUT/base" "$RSS_SECONDS"
          cat "$OUT/base/summary.txt" >>"$SUM" 2>/dev/null || true
          {
            echo ""
            echo "## A/B(M18 前後の RSS)"
            echo "- main(M18 後): $(cat "$OUT/growth.txt" 2>/dev/null || echo '?') MiB/分"
            echo "- base(M18 前): $(cat "$OUT/base/growth.txt" 2>/dev/null || echo '?') MiB/分"
            echo "- worktree は $W に残してある(要らなければ git worktree remove --force "$W")"
          } | tee -a "$SUM"
        else
          echo "base のバイナリが見つからない(A/B は bench 比較を省略)"
        fi
      else
        echo "base のビルドに失敗(A/B を省略)"
      fi
    else
      echo "worktree を作れないので A/B は省略"
    fi
  fi
else
  echo "== [4/4] A/B 比較は省略(--base COMMIT で回す)"
fi

echo "== 完了。要約: $OUT/local-summary.md / 全サンプル: $OUT/rss.csv / ゲート詳細: $OUT/m11/"
