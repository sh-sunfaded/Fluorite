#!/usr/bin/env bash
# 静的 GLFW が dlopen する soname が、バイナリの RUNPATH だけで見つかるかを調べる (Nix ビルド用)
set -euo pipefail
BIN="${1:?usage: check-runpath.sh BINARY}"
runpath=$(readelf -d "$BIN" | sed -n 's/.*(RUNPATH).*\[\(.*\)\]/\1/p')
IFS=: read -ra dirs <<<"$runpath"
missing=0
for so in libwayland-client.so.0 libwayland-cursor.so.0 libwayland-egl.so.1 libxkbcommon.so.0 libdecor-0.so.0 \
          libX11.so.6 libX11-xcb.so.1 libXcursor.so.1 libXext.so.6 libXi.so.6 libXinerama.so.1 libXrandr.so.2 \
          libXrender.so.1 libXxf86vm.so.1; do
  found=0
  for d in "${dirs[@]}"; do if [ -e "$d/$so" ]; then found=1; break; fi; done
  if [ "$found" = 1 ]; then echo "OK      $so"; else echo "MISSING $so"; missing=1; fi
done
exit "$missing"
