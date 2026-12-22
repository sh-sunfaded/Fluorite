#!/usr/bin/env bash
# PGO(プロファイルに基づく最適化)で fluorite をビルドする。opt-in で、既定のビルドは変えない。
# foot の Performance wiki に倣い、パーサとグリッドを --bench で動かしたプロファイルを使う。
#
#   nix develop path:. -c bash tools/pgo.sh
#
# 出力: target/pgo/fluorite-pgo(と比較用の target/pgo/bench-*.txt)
# 必要: clang と同じメジャー版の llvm-profdata。PATH にないときは LLVM_PROFDATA で場所を渡す。
# 作業は target/pgo/work にソースを写して行うので、いつもの target/ の中間ファイルには触れない。
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$PWD; OUT=$ROOT/target/pgo; WORK=$OUT/work
PROFDATA=${LLVM_PROFDATA:-llvm-profdata}
command -v "$PROFDATA" >/dev/null || { echo "llvm-profdata が見つからない(LLVM_PROFDATA で指定する)" >&2; exit 2; }
cv=$(clang --version | sed -n 's/.*clang version \([0-9]*\).*/\1/p' | head -1)
pv=$("$PROFDATA" --version | sed -n 's/.*LLVM version \([0-9]*\).*/\1/p' | head -1)
[ "$cv" = "$pv" ] || { echo "clang $cv と llvm-profdata $pv のメジャー版が違う" >&2; exit 2; }

rm -rf "$WORK" "$OUT/raw"; mkdir -p "$WORK" "$OUT/raw"
for f in build.sbt project c src selftest-build third_party; do if [ -e "$f" ]; then cp -r "$f" "$WORK/"; fi; done
rm -rf "$WORK/project/target" "$WORK/project/project"
BIN=target/out/native0.5/scala-3.9.0/fluorite/fluorite-out
# c/ の .cpp も同じプロファイルで最適化するため、PGO のビルドでは clang++ で揃える(-fprofile-generate / -fprofile-use は clang の IR 段の形式で揃える)
export CXX=clang++
# sbt はサーバに残ると環境変数を引き継がないので、段ごとに止める
stop() { (cd "$WORK" && sbt -batch shutdown >/dev/null 2>&1) || true; }
trap stop EXIT

echo "== 1/3 計測用ビルド"
(cd "$WORK" && FLUORITE_PGO=gen sbt -batch nativeLink); stop
echo "== 2/3 プロファイルを取る(--bench を 3 回)"
for i in 1 2 3; do LLVM_PROFILE_FILE="$OUT/raw/bench-$i-%p.profraw" "$WORK/$BIN" --bench >/dev/null; done
"$PROFDATA" merge -o "$OUT/fluorite.profdata" "$OUT"/raw/*.profraw
echo "== 3/3 最適化ビルド"
(cd "$WORK" && rm -rf target/out && FLUORITE_PGO="use:$OUT/fluorite.profdata" sbt -batch nativeLink); stop
cp "$WORK/$BIN" "$OUT/fluorite-pgo"
"$OUT/fluorite-pgo" --bench | tee "$OUT/bench-pgo.txt"
echo "done: $OUT/fluorite-pgo"
