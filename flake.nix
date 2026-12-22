{
  description = "Fluorite - GPU-accelerated terminal emulator (Scala Native)";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { nixpkgs, ... }:
    let
      pkgs = nixpkgs.legacyPackages.x86_64-linux;
      # third_party/glfw の CMake ビルドと、実行時の dlopen の両方に使う。
      # GLFW 自体は devShell 内の sbt の glfwBuild が静的リンク用に建てる。
      # libxrender は X11 の透過、libxxf86vm は gamma の後退経路、libdecor は
      # GLFW の既定の Wayland decoration 経路を、システム GLFW と同じく保つために追加する。
      glfwInputs = with pkgs; [
        wayland
        libxkbcommon
        libx11
        libxrandr
        libxinerama
        libxcursor
        libxi
        libxext
        libxrender
        libxxf86vm
        libdecor
        xorgproto
      ];
    in
    {
      devShells.x86_64-linux.default = pkgs.mkShell {
        packages = with pkgs; [
          sbt
          jdk
          clang
          cmake        # third_party/glfw の静的ビルド
          pkg-config   # Wayland / xkbcommon の検出
          wayland-scanner.bin # Wayland プロトコルヘッダの生成
          boehmgc      # Boehm GC 本体(lib)
          boehmgc.dev  # gc/gc.h 等のヘッダ(include)
          nodejs       # tools/check.mjs 用
          # M4: GL レンダラ + フォント
          libGL        # libGL / libEGL / libGLX(libglvnd)
          libglvnd.dev
          mesa         # ソフトウェア/ドライバ実装(EGL オフスクリーン検証用)
          freetype     # グリフのラスタライズ
          fontconfig   # 等幅フォントの解決
          dejavu_fonts # テスト用フォント(DejaVu Sans Mono)
        ] ++ glfwInputs;

        # リンカと CMake が静的 GLFW / GL / EGL / FreeType / fontconfig を見つけられるようにする
        LIBRARY_PATH = pkgs.lib.makeLibraryPath ([ pkgs.libGL pkgs.freetype pkgs.fontconfig.lib pkgs.boehmgc ] ++ glfwInputs);
        CPATH = pkgs.lib.makeSearchPathOutput "dev" "include" ([ pkgs.boehmgc pkgs.freetype pkgs.fontconfig pkgs.libglvnd ] ++ glfwInputs);
        CMAKE_INCLUDE_PATH = pkgs.lib.makeSearchPathOutput "dev" "include" glfwInputs;
        CMAKE_LIBRARY_PATH = pkgs.lib.makeLibraryPath glfwInputs;
        PKG_CONFIG_PATH = pkgs.lib.makeSearchPathOutput "dev" "lib/pkgconfig" glfwInputs;
        # 静的 GLFW が soname で dlopen するライブラリの場所。build.sbt が RUNPATH に入れる
        FLUORITE_RPATH = pkgs.lib.makeLibraryPath glfwInputs;
        # 実行時: dlopen される libEGL の vendor(mesa)、GL ドライバ、Wayland / X11、テスト用フォント
        LD_LIBRARY_PATH = pkgs.lib.makeLibraryPath ([ pkgs.libGL pkgs.freetype pkgs.fontconfig.lib pkgs.mesa ] ++ glfwInputs);
        __EGL_VENDOR_LIBRARY_DIRS = "${pkgs.mesa}/share/glvnd/egl_vendor.d";
        FLUORITE_TEST_FONT = "${pkgs.dejavu_fonts}/share/fonts/truetype/DejaVuSansMono.ttf";
      };
    };
}
