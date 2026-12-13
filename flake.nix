{
  description = "Fluorite - GPU-accelerated terminal emulator (Scala Native)";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { nixpkgs, ... }:
    let
      pkgs = nixpkgs.legacyPackages.x86_64-linux;
      # GLFW 3.4 に Fluorite のパッチを当てる(nix/glfw-lazy-cursor.patch):
      # Wayland のカーソルテーマを glfwInit ではなく初回使用時に読む(起動コスト削減)、
      # wl_seat の無いコンポジタ(headless 等)で glfwInit が落ちるのを防ぐ。
      glfw = pkgs.glfw.overrideAttrs (old: {
        patches = (old.patches or [ ]) ++ [ ./nix/glfw-lazy-cursor.patch ];
      });
    in
    {
      devShells.x86_64-linux.default = pkgs.mkShell {
        packages = with pkgs; [
          sbt
          jdk
          clang
          boehmgc      # Boehm GC 本体(lib)
          boehmgc.dev  # gc/gc.h 等のヘッダ(include)
          nodejs       # tools/check.mjs 用
          # M4: GL レンダラ + フォント
          libGL        # libGL / libEGL / libGLX(libglvnd)
          libglvnd.dev
          mesa         # ソフトウェア/ドライバ実装(EGL オフスクリーン検証用)
          glfw         # ウィンドウ + GL コンテキスト
          freetype     # グリフのラスタライズ
          fontconfig   # 等幅フォントの解決
          dejavu_fonts # テスト用フォント(DejaVu Sans Mono)
        ];

        # リンカが -lGL -lEGL -lglfw -lfreetype -lfontconfig を見つけられるようにする
        LIBRARY_PATH = pkgs.lib.makeLibraryPath [ pkgs.libGL glfw pkgs.freetype pkgs.fontconfig.lib pkgs.boehmgc ];
        CPATH = pkgs.lib.makeSearchPathOutput "dev" "include" [ pkgs.boehmgc pkgs.freetype pkgs.fontconfig glfw pkgs.libglvnd ];
        # 実行時: dlopen される libEGL の vendor(mesa)と GL ドライバ、テスト用フォント
        LD_LIBRARY_PATH = pkgs.lib.makeLibraryPath [ pkgs.libGL glfw pkgs.freetype pkgs.fontconfig.lib pkgs.mesa pkgs.wayland pkgs.libxkbcommon pkgs.libx11 pkgs.libxcursor pkgs.libxi pkgs.libxrandr pkgs.libxinerama ];
        __EGL_VENDOR_LIBRARY_DIRS = "${pkgs.mesa}/share/glvnd/egl_vendor.d";
        FLUORITE_TEST_FONT = "${pkgs.dejavu_fonts}/share/fonts/truetype/DejaVuSansMono.ttf";
      };
    };
}
