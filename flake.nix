{
  description = "Fluorite - GPU-accelerated terminal emulator (Scala Native)";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { nixpkgs, ... }:
    let
      pkgs = nixpkgs.legacyPackages.x86_64-linux;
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
        ];
      };
    };
}
