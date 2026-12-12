#!/usr/bin/env bash
# M11 検証: bash m11-verify.sh OUTDIR [BASEDIR]
#   OUTDIR に selftest / check / parity(テキスト + dumps)/ bench / perf の結果を保存する。
#   BASEDIR を渡すと dumps を byte 単位で比較し、bench を並べた差分表を OUTDIR/summary.md に出す。
# 注意: selftest(selftest ビルドのバイナリ)は nix develop の外で実行する(中だと M1 のマーカーテストが落ちることがある)。
set -u
cd "$(dirname "$0")"
OUT="${1:?usage: m11-verify.sh OUTDIR [BASEDIR]}"; BASE="${2:-}"
mkdir -p "$OUT"
BIN=$(ls target/out/*/scala-3.9.0/fluorite/fluorite-out 2>/dev/null | head -1)
[ -x "$BIN" ] || { echo "binary not found; run nix develop path:. -c sbt nativeLink" >&2; exit 2; }
# M15: テストはリリースバイナリに入れない。selftest ビルド(sbt selftest/nativeLink)のバイナリで実行する
SBIN=$(ls target/out/*/scala-3.9.0/fluorite-selftest/fluorite-selftest 2>/dev/null | head -1)
[ -x "$SBIN" ] || { echo "selftest binary not found; run nix develop path:. -c sbt selftest/nativeLink" >&2; exit 2; }

echo "== selftest"; "$SBIN" >"$OUT/selftest.txt" 2>&1; echo "selftest exit=$?" | tee "$OUT/selftest.exit"
grep -c '^PASS' "$OUT/selftest.txt" | sed 's/^/PASS lines: /' | tee "$OUT/selftest.count"
grep -c '^FAIL' "$OUT/selftest.txt" | sed 's/^/FAIL lines: /' | tee -a "$OUT/selftest.count"
echo "== check.mjs"; nix develop path:. -c node tools/check.mjs >"$OUT/check.txt" 2>&1; echo "check exit=$?" | tee "$OUT/check.exit"; tail -1 "$OUT/check.txt"
echo "== parity (text + dumps)"; node tools/parity.mjs --save-dumps "$OUT/dumps" --out "$OUT/parity.md" >/dev/null 2>&1; echo "parity exit=$?" | tee "$OUT/parity.exit"
grep -c '| PASS |' "$OUT/parity.md" | sed 's/^/parity PASS rows: /'
echo "== bench"; "$BIN" --bench >"$OUT/bench.txt" 2>&1; grep -E '^bench:' "$OUT/bench.txt"
echo "== perf (Xvfb)"; node tools/parity.mjs --perf --out "$OUT/perf.md" >/dev/null 2>&1; echo "perf exit=$?" | tee "$OUT/perf.exit"

if [ -n "$BASE" ]; then
  echo "== dumps vs $BASE"
  : >"$OUT/dumps.diff"
  for f in "$OUT"/dumps/*.dump; do
    n=$(basename "$f")
    # M16 で LNM / 1005 / 1007 を削除したため、旧ダンプの lnm= / utf8= / altScroll= は取り除いて比べる
    # M11 で sixel を削除したため、旧ダンプの "images: live=N placed=M bell=K" 行は "bell=K" へ正規化して比べる
    if [ -f "$BASE/dumps/$n" ]; then sed -E -e 's/^images: live=[0-9]+ placed=[0-9]+ (bell=)/\1/' -e 's/ (lnm|utf8|altScroll)=(true|false)//g' "$BASE/dumps/$n" >"$OUT/.base.dump"
      cmp -s "$f" "$OUT/.base.dump" && echo "same  $n" || { echo "DIFF  $n"; diff "$OUT/.base.dump" "$f" >>"$OUT/dumps.diff"; }
    else echo "new   $n (no baseline)"; fi
  done | tee "$OUT/dumps.cmp"
  for f in "$BASE"/dumps/*.dump; do [ -f "$OUT/dumps/$(basename "$f")" ] || echo "gone  $(basename "$f") (battery removed)"; done | tee -a "$OUT/dumps.cmp"
fi
