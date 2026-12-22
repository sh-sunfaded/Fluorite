#!/usr/bin/env node
import crypto from 'node:crypto'
import fs from 'node:fs'
import path from 'node:path'

const root = process.cwd()
const failures = []
const checks = []

function check(condition, message) {
  checks.push(message)
  if (!condition) failures.push(message)
}

function read(relative) {
  return fs.readFileSync(path.join(root, relative), 'utf8')
}

function sha256(relative) {
  return crypto.createHash('sha256').update(fs.readFileSync(path.join(root, relative))).digest('hex')
}

const vendor = 'third_party/glfw'
const manifest = `${vendor}/FLUORITE-MANIFEST.sha256`
const required = [
  `${vendor}/LICENSE.md`,
  `${vendor}/README.fluorite.md`,
  `${vendor}/CMakeLists.txt`,
  `${vendor}/include/GLFW/glfw3.h`,
  `${vendor}/src/wl_init.c`,
  `${vendor}/src/wl_platform.h`,
  `${vendor}/src/wl_window.c`,
  `${vendor}/src/win32_module.c`,
  manifest
]

for (const relative of required) {
  check(fs.existsSync(path.join(root, relative)), `missing ${relative}`)
}

if (fs.existsSync(path.join(root, manifest))) {
  const lines = read(manifest).split('\n').filter(line => line.length > 0)
  check(lines.length === 89, `expected 88 upstream files plus README.fluorite.md, got ${lines.length} manifest entries`)
  const manifested = new Set()
  for (const line of lines) {
    const match = /^([0-9a-f]{64})  (.+)$/.exec(line)
    check(match !== null, `invalid manifest line: ${line}`)
    if (!match) continue
    const [, expected, relative] = match
    const absolute = path.join(root, relative)
    manifested.add(relative)
    check(relative.startsWith(`${vendor}/`), `manifest path escapes vendor: ${relative}`)
    check(fs.existsSync(absolute), `manifest file is missing: ${relative}`)
    if (fs.existsSync(absolute)) {
      check(sha256(relative) === expected, `manifest hash mismatch: ${relative}`)
    }
  }
  const actual = []
  const walk = directory => {
    for (const entry of fs.readdirSync(directory, { withFileTypes: true })) {
      const absolute = path.join(directory, entry.name)
      if (entry.isDirectory()) walk(absolute)
      else actual.push(path.relative(root, absolute))
    }
  }
  walk(path.join(root, vendor))
  for (const relative of actual) {
    if (relative !== manifest) check(manifested.has(relative), `vendor file is not manifested: ${relative}`)
  }
  check(manifested.size === actual.length - 1, 'manifest must cover every vendor file except itself')
}

const expectedPatchSha256 = '339bf7cf09c66515b2a89336fb456ec4ec532aaaefb76c1304ac0d974e0f2a7c'
const expectedPatchedFileSha256 = new Map([
  [`${vendor}/src/wl_init.c`, '31c7ab1c7b0cdd5751fb2c6c135a5154cf6d8a770619bd7f956e71a221fea164'],
  [`${vendor}/src/wl_platform.h`, '754940ce1aab056a3be586cadf444ff44ca33038b4cae3f873d3608f1615714d'],
  [`${vendor}/src/wl_window.c`, '3101445a1998dd3967e973a5838c65d06a075f729570367e0952ea5c58b3f955']
])
for (const [relative, expected] of expectedPatchedFileSha256) {
  check(fs.existsSync(path.join(root, relative)), `missing patched file ${relative}`)
  if (fs.existsSync(path.join(root, relative))) {
    check(sha256(relative) === expected, `patched file differs from the reviewed patch result: ${relative}`)
  }
}
check(fs.existsSync(path.join(root, 'nix/glfw-lazy-cursor.patch')), 'missing nix/glfw-lazy-cursor.patch')
if (fs.existsSync(path.join(root, 'nix/glfw-lazy-cursor.patch'))) {
  check(sha256('nix/glfw-lazy-cursor.patch') === expectedPatchSha256, 'lazy-cursor patch hash mismatch')
}

for (const relative of [`${vendor}/src/wl_init.c`, `${vendor}/src/wl_platform.h`, `${vendor}/src/wl_window.c`]) {
  if (!fs.existsSync(path.join(root, relative))) continue
  const text = read(relative)
  check(text.includes('_glfwEnsureCursorThemeWayland'), `lazy cursor entry point is missing in ${relative}`)
}

for (const relative of [`${vendor}/src/wl_init.c`, `${vendor}/src/wl_platform.h`]) {
  if (!fs.existsSync(path.join(root, relative))) continue
  check(read(relative).includes('cursorThemeTried'), `lazy cursor guard is missing in ${relative}`)
}

if (fs.existsSync(path.join(root, `${vendor}/src/wl_window.c`))) {
  const text = read(`${vendor}/src/wl_window.c`)
  const calls = text.split('_glfwEnsureCursorThemeWayland();').length - 1
  check(calls >= 3, `expected at least 3 lazy cursor call sites, got ${calls}`)
}

if (fs.existsSync(path.join(root, `${vendor}/README.fluorite.md`))) {
  const text = read(`${vendor}/README.fluorite.md`)
  check(/[0-9a-f]{40}/.test(text), 'upstream GLFW commit is not recorded')
  check(text.includes(expectedPatchSha256), 'patch SHA-256 is not recorded in vendor README')
}

if (fs.existsSync(path.join(root, 'build.sbt'))) {
  const build = read('build.sbt')
  check(build.includes('third_party/glfw'), 'build.sbt does not use the vendored GLFW')
  check(!build.includes('"-lglfw"'), 'build.sbt still links the system GLFW')
  check(build.includes('libglfw3.a'), 'build.sbt does not link the static vendored GLFW library')
  check(build.includes('glfwBuild'), 'build.sbt has no vendored GLFW build task')
  check(build.includes('dependsOn(cppObjects, glfwBuild)'), 'release nativeLink does not depend on glfwBuild')
  check(build.includes('root / glfwBuild'), 'selftest nativeLink does not depend on glfwBuild')
  check(build.includes('-DGLFW_BUILD_EXAMPLES=OFF'), 'GLFW examples are not disabled')
  check(build.includes('-DGLFW_BUILD_TESTS=OFF'), 'GLFW tests are not disabled')
  check(build.includes('-DGLFW_BUILD_DOCS=OFF'), 'GLFW docs are not disabled')
  check(build.includes('-DGLFW_BUILD_WAYLAND=ON'), 'Wayland support is not enabled')
  check(build.includes('-DGLFW_BUILD_X11=ON'), 'X11 support is not enabled')
  check(build.includes('"-ldl"') && build.includes('"-lrt"') && build.includes('"-lpthread"'), 'static GLFW system libraries are not linked')
}

if (fs.existsSync(path.join(root, 'flake.nix'))) {
  const flake = read('flake.nix')
  check(!flake.includes('pkgs.glfw'), 'flake.nix still overrides or uses system GLFW')
  check(flake.includes('cmake'), 'flake.nix does not provide CMake')
  check(flake.includes('wayland-scanner'), 'flake.nix does not provide wayland-scanner')
  check(flake.includes('pkg-config'), 'flake.nix does not provide pkg-config')
  for (const dependency of ['wayland', 'libxkbcommon', 'libx11', 'libxrandr', 'libxinerama', 'libxcursor', 'libxi', 'libxext', 'libxrender', 'libxxf86vm', 'libdecor', 'xorgproto']) {
    check(flake.includes(dependency), `flake.nix does not provide ${dependency}`)
  }
}

if (failures.length > 0) {
  console.error(`GLFW_VENDOR_CHECK_FAIL ${failures.length}/${checks.length}`)
  for (const failure of failures) console.error(`- ${failure}`)
  process.exit(1)
}

console.log(`GLFW_VENDOR_CHECK_OK ${checks.length}`)
