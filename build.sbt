import scala.scalanative.build.GC

ThisBuild / organization := "sh.sunfaded"
ThisBuild / version := "0.1.0-SNAPSHOT"
ThisBuild / scalaVersion := "3.9.0"
ThisBuild / scalacOptions ++= Seq(
  "-Werror",
  "-deprecation",
  "-feature",
  "-unchecked",
)
ThisBuild / licenses := Seq("LGPL-3.0-only" -> uri("https://www.gnu.org/licenses/lgpl-3.0.html"))

lazy val root = (project in file("."))
  .enablePlugins(ScalaNativePlugin)
  .settings(
    name := "fluorite",
    description := "GPU-accelerated terminal emulator (alacritty parity) written in Scala Native",
    nativeConfig ~= { c =>
      // GC: Boehm 固定。Immix/Commix はマルチスレッド既知問題あり(#4826 等)。
      // Boehm はシステムの libgc(bdwgc)を必要とするため、devShell(flake.nix)で include/lib を供給する
      // M4: GLFW / EGL / GL / FreeType / fontconfig。lib の場所は devShell の LIBRARY_PATH で通る
      c.withGC(GC.boehm)
       .withBaseName("fluorite-out")
       .withLinkingOptions(c.linkingOptions ++ Seq("-lglfw", "-lEGL", "-lGL", "-lfreetype", "-lfontconfig"))
    },
  )
