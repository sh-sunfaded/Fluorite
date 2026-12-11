import scala.scalanative.build.GC

ThisBuild / organization := "sh.sunfaded"
ThisBuild / version := "0.1.0-SNAPSHOT"
ThisBuild / scalaVersion := "3.9.0"
ThisBuild / scalacOptions ++= Seq(
  "-Xfatal-warnings",
  "-deprecation",
  "-feature",
  "-unchecked",
)
ThisBuild / licenses := Seq("LGPL-3.0-only" -> url("https://www.gnu.org/licenses/lgpl-3.0.html"))

lazy val root = (project in file("."))
  .enablePlugins(ScalaNativePlugin)
  .settings(
    name := "fluorite",
    description := "GPU-accelerated terminal emulator (alacritty parity) written in Scala Native",
    // GC: Boehm 固定。Immix/Commix はマルチスレッド既知問題あり(#4826 等)
    nativeConfig ~= { _.withGC(GC.boehm) },
  )
