import scala.scalanative.build.{GC, MemorySize}
import scala.sys.process.*

ThisBuild / organization := "sh.sunfaded"
ThisBuild / version := "0.1.2"
ThisBuild / scalaVersion := "3.9.0"
ThisBuild / scalacOptions ++= Seq(
  "-Werror",
  "-deprecation",
  "-feature",
  "-unchecked",
)
ThisBuild / licenses := Seq("LGPL-3.0-only" -> uri("https://www.gnu.org/licenses/lgpl-3.0.html"))

// M12: c/ の C++(simdutf をベンダリング + fluorite_utf8.cpp)は C++17 が要る。Scala Native の compileOptions は
// 自前の .c(nativelib)にも掛かるため -std=c++17 を渡せない。そこで nativeLink の前に clang++ で .o にして、リンクに足す。
// PGO(既定は無効。foot の Performance wiki に倣う opt-in): tools/pgo.sh が使う。
//   FLUORITE_PGO=gen           計測用ビルド(clang の IR 段の -fprofile-generate。Scala Native の .ll はフロントエンドを通らないので -fprofile-instr-* では計測されない)
//   FLUORITE_PGO=use:<profdata> 計測結果で最適化したビルド
// 環境変数を読むのは sbt の起動時だけなので、切り替えたら sbt を起動し直す。
val pgoFlags: Seq[String] = sys.env.getOrElse("FLUORITE_PGO", "") match {
  case "" => Nil
  case "gen" => Seq("-fprofile-generate")
  case s if s.startsWith("use:") =>
    Seq(s"-fprofile-use=${file(s.drop(4)).getAbsolutePath}", "-Wno-profile-instr-unprofiled", "-Wno-profile-instr-out-of-date", "-Wno-backend-plugin")
  case s => sys.error(s"FLUORITE_PGO must be empty, 'gen' or 'use:<file.profdata>' (got '$s')")
}
val pgoLinkFlags: Seq[String] = if pgoFlags.contains("-fprofile-generate") then pgoFlags else Nil
// PGO のビルドは c/ の .o を別の場所に置き、既定ビルドの .o と混ざらないようにする
val cppObjDir = if pgoFlags.isEmpty then file("target/c-objs") else file(s"target/c-objs-pgo-${pgoFlags.mkString(" ").hashCode.toHexString}")
val cppSources = Seq(file("c/simdutf/simdutf.cpp") -> "simdutf.o", file("c/fluorite_utf8.cpp") -> "fluorite_utf8.o", file("c/fluorite_egl.cpp") -> "fluorite_egl.o", file("c/fluorite_cells.cpp") -> "fluorite_cells.o", file("c/fluorite_wayland.cpp") -> "fluorite_wayland.o", file("c/fluorite_x11.cpp") -> "fluorite_x11.o", file("c/fluorite_reader.cpp") -> "fluorite_reader.o", file("c/fluorite_cpu.cpp") -> "fluorite_cpu.o")
val cppObjects = taskKey[Unit]("compile c/*.cpp (C++17) into target/c-objs/*.o")

// M25-A: GLFW もソースから同梱し、システムの libglfw に依存しない。Wayland の生成ヘッダが必要なので CMake を使う。
val glfwDir = file("third_party/glfw")
val glfwBuildDir = file("target/glfw-build")
val glfwLibrary = glfwBuildDir / "src" / "libglfw3.a"
val glfwStampFile = glfwBuildDir / ".fluorite-input-sha256"
val glfwBuild = taskKey[File]("build vendored GLFW as a static library")

def treeSha256(dir: File): String = {
  val digest = java.security.MessageDigest.getInstance("SHA-256")
  (dir ** "*").get().filter(_.isFile).sortBy(_.getPath).foreach { f =>
    val relative = f.getAbsolutePath.stripPrefix(dir.getAbsolutePath + java.io.File.separator)
    digest.update(relative.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    digest.update(0.toByte)
    digest.update(IO.readBytes(f))
    digest.update(0.toByte)
  }
  digest.digest().map(b => f"${b & 0xff}%02x").mkString
}
// cppStamp と同じく、ベンダソースを変更した後は sbt を起動し直してリンク設定へ反映する
val glfwStamp = treeSha256(glfwDir)

// c/ の中身が変わったら SN にも「リンク設定が変わった」と分かるよう、内容のハッシュをリンクオプションに載せる(sbt を起動し直した時に反映)
val cppStamp = (file("c") ** "*").get().filter(_.isFile).sortBy(_.getPath).map(f => f.getPath + f.length + f.lastModified).mkString.hashCode

// 静的 GLFW の dlopen 用。未設定(Nix 以外)なら何も足さない。読むのは sbt の起動時だけ
val rpathFlags: Seq[String] =
  sys.env.getOrElse("FLUORITE_RPATH", "").split(':').toSeq.filter(_.nonEmpty).map(dir => s"-Wl,-rpath,$dir")

// リリースと selftest ビルドで共通の Scala Native 設定
def fluoriteNative(baseName: String): scala.scalanative.build.NativeConfig => scala.scalanative.build.NativeConfig = { c =>
      // GC: Boehm 固定。Immix/Commix はマルチスレッド既知問題あり(#4826 等)。
      // Boehm はシステムの libgc(bdwgc)を必要とするため、devShell(flake.nix)で include/lib を供給する
      // M4: EGL / GL / FreeType / fontconfig。GLFW は third_party/glfw を CMake で静的リンクする
      // M10: release-fast(LLVM 最適化あり、LTO なし)。debug より 3〜8 倍速い(逐次report の M10 を参照)
      // M12: GC の既定値をビルドに埋め込む(環境変数 GC_INITIAL_HEAP_SIZE / GC_MAXIMUM_HEAP_SIZE があればそちらが優先)
      c.withGC(GC.boehm)
       .withGarbageCollectorConfig(_.withInitialHeapSize(MemorySize.mb(128)).withMaxHeapSize(MemorySize.gb(1)))
       .withMode(scala.scalanative.build.Mode.releaseFast)
       .withBaseName(baseName)
       // M23: simd_sn(src/main/scala/simd + src/main/resources/scala-native/simd をベンダリング)のため、AVX2+FMA をバイナリ全体の必須要件にする。
       // compileOptions は resources の C と Scala の .ll の両方に掛かる。-ffp-contract=off は C のコンパイル(clang のフロントエンド)だけに効き、
       // Scala Native が出す .ll の float 演算には効かない(.ll は最初から fma への縮約を許さない形で出る)。-DNDEBUG は nativelib の C の assert も消す。
       // 非対応 CPU は起動時に c/fluorite_cpu.cpp の constructor が cpuid で検出して exit 2 する。
       .withCompileOptions(c.compileOptions ++ Seq("-mavx2", "-mfma", "-ffp-contract=off", "-DNDEBUG") ++ pgoFlags)
       .withLinkingOptions(c.linkingOptions ++ Seq("-mavx2", "-mfma") ++ pgoLinkFlags ++ cppSources.map { case (_, o) => (cppObjDir / o).getAbsolutePath } ++ Seq("-lstdc++", glfwLibrary.getAbsolutePath, "-ldl", "-lm", "-lrt", "-lpthread", "-lEGL", "-lGL", "-lfreetype", "-lfontconfig", s"-DFLUORITE_CPP_STAMP=$cppStamp", s"-DFLUORITE_GLFW_STAMP=$glfwStamp") ++ rpathFlags)
}

lazy val root = (project in file("."))
  .enablePlugins(ScalaNativePlugin)
  .settings(
    name := "fluorite",
    description := "GPU-accelerated terminal emulator (alacritty parity) written in Scala Native",
    glfwBuild := Def.uncached {
      val log = streams.value.log
      if !glfwDir.isDirectory then sys.error(s"vendored GLFW is missing: ${glfwDir.getAbsolutePath}")
      val stampMatches = glfwStampFile.exists && IO.read(glfwStampFile).trim == glfwStamp
      if !glfwLibrary.exists || !stampMatches then
        IO.createDirectory(glfwBuildDir)
        val cmake = sys.env.getOrElse("CMAKE", "cmake")
        val cc = sys.env.getOrElse("CC", "clang")
        val configure = Seq(
          cmake,
          "-S", glfwDir.getAbsolutePath,
          "-B", glfwBuildDir.getAbsolutePath,
          s"-DCMAKE_C_COMPILER=$cc",
          "-DCMAKE_BUILD_TYPE=Release",
          "-DBUILD_SHARED_LIBS=OFF",
          "-DGLFW_LIBRARY_TYPE=STATIC",
          "-DGLFW_BUILD_EXAMPLES=OFF",
          "-DGLFW_BUILD_TESTS=OFF",
          "-DGLFW_BUILD_DOCS=OFF",
          "-DGLFW_INSTALL=OFF",
          "-DGLFW_BUILD_WAYLAND=ON",
          "-DGLFW_BUILD_X11=ON",
        )
        log.info("configuring vendored GLFW (static, Wayland + X11)")
        val configureCode = Process(configure).!
        if configureCode != 0 then sys.error(s"cmake configure failed ($configureCode): ${configure.mkString(" ")}")
        val build = Seq(
          cmake, "--build", glfwBuildDir.getAbsolutePath,
          "--target", "glfw",
          "--parallel", sys.env.getOrElse("FLUORITE_GLFW_JOBS", "2"),
        )
        log.info("building vendored GLFW")
        val buildCode = Process(build).!
        if buildCode != 0 then sys.error(s"cmake build failed ($buildCode): ${build.mkString(" ")}")
        IO.write(glfwStampFile, glfwStamp + "\n")
      if !glfwLibrary.exists then sys.error(s"vendored GLFW library was not produced: ${glfwLibrary.getAbsolutePath}")
      glfwLibrary
    },
    cppObjects := Def.uncached {
      val log = streams.value.log
      IO.createDirectory(cppObjDir)
      val cxx = sys.env.getOrElse("CXX", "clang++")
      cppSources.foreach { case (src, objName) =>
        val obj = cppObjDir / objName
        val headers = (file("c") ** "*.h").get() ++ (file("c") * "*.cpp").get()
        val newest = (src +: headers).map(_.lastModified).max
        if !obj.exists || obj.lastModified < newest then
          log.info(s"compiling $src (C++17)")
          val cmd = Seq(cxx, "-std=c++17", "-O2", "-fno-exceptions", "-fno-rtti", "-fno-threadsafe-statics", "-fPIC", "-Ic") ++ pgoFlags ++ Seq("-c", src.getPath, "-o", obj.getPath)
          val code = Process(cmd).!
          if code != 0 then sys.error(s"$cxx failed ($code): ${cmd.mkString(" ")}")
      }
    },
    Compile / nativeLink := (Compile / nativeLink).dependsOn(cppObjects, glfwBuild).value,
    nativeConfig ~= fluoriteNative("fluorite-out"),
  )

// M15: テスト(src/selftest)はリリースバイナリに入れない。`sbt selftest/nativeLink` で別バイナリ(fluorite-selftest)を作る。
//   起動は引数なし: target/selftest/.../fluorite-selftest(m11-verify.sh が探す)
lazy val selftest = (project in file("selftest-build"))
  .enablePlugins(ScalaNativePlugin)
  .dependsOn(root)
  .settings(
    name := "fluorite-selftest",
    Compile / unmanagedSourceDirectories := Seq((ThisBuild / baseDirectory).value / "src" / "selftest" / "scala"),
    Compile / mainClass := Some("fluorite.app.SelfTestMain"),
    Compile / nativeLink := (Compile / nativeLink).dependsOn(root / cppObjects, root / glfwBuild).value,
    nativeConfig ~= fluoriteNative("fluorite-selftest"),
  )
