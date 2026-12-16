#!/usr/bin/env bash
# M21 Phase A3: X11 の PRIMARY(c/fluorite_x11.cpp)を Xvfb 上で検証する。
#   bash tools/x11-primary-test.sh
# 要るもの: Xvfb、libX11 の開発ヘッダ(テストだけが使う。本体はヘッダ無しでビルドする)、clang++ または g++。
set -u
cd "$(dirname "$0")/.."
TMP="$(mktemp -d)"; trap 'kill $XPID 2>/dev/null; rm -rf "$TMP"' EXIT
CXX="${CXX:-clang++}"
$CXX -std=c++17 -Wall -Wextra -Werror -O1 tools/x11-primary-test.cpp c/fluorite_x11.cpp -o "$TMP/t" -lX11 -ldl || exit 2
Xvfb :97 -screen 0 320x200x24 >/dev/null 2>&1 &
XPID=$!
for i in $(seq 1 50); do [ -S /tmp/.X11-unix/X97 ] && break; sleep 0.1; done
DISPLAY=:97 "$TMP/t"
