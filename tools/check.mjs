// 静易チェック: brace/paren/bracket の対応、package とディレクトリの一致、ファイル末尾改行、必須ファイルの存在、LICENSE の正本照合。
// コンパイル検証は devhost(NixOS)で別途実施する(このサンドボックスには JVM/clang が無いため)。
import { readFileSync, readdirSync, statSync, existsSync } from "node:fs";
import { createHash } from "node:crypto";
import { join, relative } from "node:path";

const root = new URL("..", import.meta.url).pathname;
let failures = 0;
const fail = (msg) => { failures++; console.error("FAIL: " + msg); };
const ok = (msg) => console.log("ok: " + msg);

// 必須ファイル
const required = [
  "build.sbt", "project/build.properties", "project/plugins.sbt",
  "LICENSE", "README.md", ".gitignore",
  "src/main/scala/fluorite/c/Posix.scala",
  "src/main/scala/fluorite/core/Vt.scala",
  "src/main/scala/fluorite/core/Grid.scala",
  "src/main/scala/fluorite/core/Pty.scala",
  "src/main/scala/fluorite/core/Config.scala",
  "src/main/scala/fluorite/render/Renderer.scala",
  "src/main/scala/fluorite/app/Main.scala",
];
for (const f of required) {
  if (existsSync(join(root, f))) ok("exists " + f);
  else fail("missing " + f);
}

// LICENSE は LGPL-3.0 全文(正本 md5 照合)。短縮 SPDX 形式は不可
const licenseRaw = readFileSync(join(root, "LICENSE"));
const license = licenseRaw.toString("utf8");
const md5 = createHash("md5").update(licenseRaw).digest("hex");
if (license.includes("GNU LESSER GENERAL PUBLIC LICENSE") && license.includes("Version 3, 29 June 2007") && md5 === "3000208d539ec061b899bce1d9ce9404") {
  ok("LICENSE is full LGPL-3.0 text (md5 " + md5 + ")");
} else {
  fail("LICENSE is not the canonical full LGPL-3.0 text (md5 " + md5 + ")");
}

// build.properties は sbt 2.1.2
const bp = readFileSync(join(root, "project/build.properties"), "utf8");
if (bp.includes("sbt.version=2.1.2")) ok("sbt 2.1.2"); else fail("build.properties sbt.version != 2.1.2");

// plugins.sbt は sbt-scala-native 0.5.13
const pl = readFileSync(join(root, "project/plugins.sbt"), "utf8");
if (pl.includes("sbt-scala-native") && pl.includes("0.5.13")) ok("sbt-scala-native 0.5.13"); else fail("plugins.sbt missing sbt-scala-native 0.5.13");

// build.sbt は Scala 3.9.0 + Boehm
const bs = readFileSync(join(root, "build.sbt"), "utf8");
if (bs.includes("3.9.0")) ok("scalaVersion 3.9.0"); else fail("build.sbt missing 3.9.0");
if (bs.includes("GC.boehm")) ok("GC boehm"); else fail("build.sbt missing GC.boehm");

// .scala ファイルを走査
function walk(dir) {
  let out = [];
  for (const e of readdirSync(dir)) {
    const p = join(dir, e);
    if (statSync(p).isDirectory()) out = out.concat(walk(p));
    else if (p.endsWith(".scala")) out.push(p);
  }
  return out;
}

function stripCommentsAndStrings(src) {
  // 雑だが実用十分: 行コメント、ブロックコメント、文字列、生文字列、char リテラルを除去
  let out = "";
  let i = 0;
  const n = src.length;
  while (i < n) {
    if (src.startsWith("//", i)) { while (i < n && src[i] !== "\n") i++; continue; }
    if (src.startsWith("/*", i)) { i += 2; while (i < n && !src.startsWith("*/", i)) i++; i += 2; continue; }
    if (src.startsWith('"""', i)) { i += 3; while (i < n && !src.startsWith('"""', i)) i++; i += 3; continue; }
    if (src[i] === '"') { i++; while (i < n && src[i] !== '"') { if (src[i] === "\\") i++; i++; } i++; out += '""'; continue; }
    if (src[i] === "'") {
      if (i + 2 < n && src[i + 2] === "'") { i += 3; out += "''"; continue; }
      if (i + 3 < n && src[i + 1] === "\\" && src[i + 3] === "'") { i += 4; out += "''"; continue; }
    }
    out += src[i]; i++;
  }
  return out;
}

// 取り込み物 (simd_sn, そのままコピー。NOTICE 参照) は規約チェックの対象外
const vendoredDir = join(root, "src/main/scala/simd") + "/";
for (const f of walk(join(root, "src"))) {
  if (f.startsWith(vendoredDir)) continue;
  const src = readFileSync(f, "utf8");
  const rel = relative(join(root, f.startsWith(join(root, "src/selftest")) ? "src/selftest/scala" : "src/main/scala"), f);
  if (!src.endsWith("\n")) fail(rel + ": no trailing newline");
  // package 宣言とパスの一致
  const m = src.match(/^package\s+([\w.]+)/m);
  const expected = rel.split("/").slice(0, -1).join(".");
  if (!m) fail(rel + ": no package declaration");
  else if (m[1] !== expected) fail(rel + ": package " + m[1] + " != dir " + expected);
  else ok(rel + ": package ok");
  // 対応チェック
  const stripped = stripCommentsAndStrings(src);
  const stack = [];
  const pairs = { ")": "(", "]": "[", "}": "{" };
  let line = 1, bad = null;
  for (const ch of stripped) {
    if (ch === "\n") line++;
    if (ch === "(" || ch === "[" || ch === "{") stack.push({ ch, line });
    else if (ch === ")" || ch === "]" || ch === "}") {
      const top = stack.pop();
      if (!top || top.ch !== pairs[ch]) { bad = "line " + line + ": unmatched " + ch; break; }
    }
  }
  if (bad) fail(rel + ": " + bad);
  else if (stack.length) fail(rel + ": unclosed " + stack[stack.length - 1].ch + " from line " + stack[stack.length - 1].line);
  else ok(rel + ": brackets balanced");
}

if (failures === 0) console.log("ALL OK");
else { console.error(failures + " failure(s)"); process.exit(1); }
