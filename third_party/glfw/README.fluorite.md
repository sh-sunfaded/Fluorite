# Fluorite に同梱する GLFW

## 出どころ

- Upstream: GLFW 3.4
- Repository: https://github.com/glfw/glfw
- Commit: `7b6aead9fb88b3623e3b3725ebb42670cbe4c579`
- License: zlib。全文は `LICENSE.md` を参照
- 取り込みファイル数: 88

取り込み直後に、88 ファイル全てについて upstream のファイルサイズと Git blob SHA-1 を照合した。現在は、後述する Fluorite パッチを適用した次の 3 ファイルだけが upstream と異なる。

- `src/wl_init.c`
- `src/wl_platform.h`
- `src/wl_window.c`

Fluorite の Linux ビルドに必要な範囲だけを同梱する。ルートの `CMakeLists.txt`、`CONTRIBUTORS.md`、`LICENSE.md`、`README.md`、CMake の設定ファイル、`deps/wayland/` の XML、`include/GLFW/`、`src/` を含む。`docs/`、`examples/`、`tests/`、`.github/`、例題やテストだけが使うその他の `deps/` は含めない。

## Fluorite パッチ

`nix/glfw-lazy-cursor.patch` を適用済みのソースを同梱する。再度パッチを当てないこと。

- Plain SHA-256: `339bf7cf09c66515b2a89336fb456ec4ec532aaaefb76c1304ac0d974e0f2a7c`
- Git blob SHA-256: `e9ffc7ccf37c577dd48b7e2d1da3b26c742443fd7f996994ed907db21138b682`

主な変更は、Wayland のカーソルテーマを `glfwInit` ではなく初回使用時まで遅延させることである。既存の Nix パッチには、これ以外に `wl_seat` が無いコンポジタへの null ガードと、`dataDevice` が無い場合のクリップボードガードも含まれる。A の同梱では、既存パッチとの差を増やさず、これらの hunk もそのまま保持する。

## ビルド

`sbt glfwBuild` が CMake を実行し、`target/glfw-build/src/libglfw3.a` を作る。`nativeLink` は release と selftest の両方でこのタスクに依存する。

- `BUILD_SHARED_LIBS=OFF` と `GLFW_LIBRARY_TYPE=STATIC`
- `GLFW_BUILD_WAYLAND=ON` と `GLFW_BUILD_X11=ON`
- `GLFW_BUILD_EXAMPLES=OFF`、`GLFW_BUILD_TESTS=OFF`、`GLFW_BUILD_DOCS=OFF`、`GLFW_INSTALL=OFF`
- C コンパイラは `CC`、CMake 実行ファイルは `CMAKE` で上書き可能。既定は `clang` と `cmake`
- ビルド並列数は `FLUORITE_GLFW_JOBS` で上書き可能。既定は 2

静的 GLFW のリンクには `dl`、`m`、`rt`、`pthread` を付ける。GLFW 3.4 は Wayland と X11 の多くの関数を実行時に `dlopen` するため、実行時ライブラリは引き続き必要である。GLFW だけをバイナリへ静的に取り込む構成であり、すべてのシステムライブラリを静的化するものではない。

ベンダソースの内容から SHA-256 を計算し、ビルドスタンプとリンクオプションへ載せる。ソース変更後は `sbt shutdown` してから再ビルドすること。

非 Nix 環境で建てる場合は、CMake、C コンパイラ、pkg-config、wayland-scanner、Wayland client/cursor/egl、xkbcommon、X11 と GLFW が要求する拡張ヘッダを用意する。Nix では `flake.nix` の devShell がこれらを供給する。

## 整合性検査

`FLUORITE-MANIFEST.sha256` は、このファイルを含む同梱物全てを対象とし、マニフェスト自身だけを除外する。パスはリポジトリのルートからの相対パスである。リポジトリのルートで次を実行して検査できる。

```sh
sha256sum -c third_party/glfw/FLUORITE-MANIFEST.sha256
node tools/check-glfw-vendor.mjs
```

後者はマニフェストの網羅性、上流コミットとパッチの記録、遅延カーソルの call site、静的ビルド設定、devShell からシステム GLFW を外したことを検査する。これは静的検査であり、コンパイルや実環境での動作の証明ではない。
