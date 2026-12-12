#!/usr/bin/env node
// alacritty 0.17.0 とのパリティ検収ハーネス(M9)。
//   node tools/parity.mjs                 テキストレベル(--dump の再現性と期待値)だけ
//   node tools/parity.mjs --visual        + Xvfb 上で実 alacritty と fluorite を起動してスクリーンショットをピクセル比較
//   node tools/parity.mjs --perf          + スループット計測(fluorite --bench と、Xvfb 上での端末の実行時間の比較)
//   --out FILE                            結果を Markdown で書く(既定: stdout だけ)
//   --save-dumps DIR                      バッテリの入力とダンプを DIR に保存する(変更前後の比較用)
// 必要なもの: ビルド済みの fluorite-out、(--visual / --perf) nix・alacritty・ImageMagick(import)・xdotool。無ければその項目は SKIP と報告する。
import { spawn, spawnSync, execFileSync } from "node:child_process";
import { readFileSync, writeFileSync, mkdirSync, existsSync, readdirSync, rmSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";

const root = new URL("..", import.meta.url).pathname;
const args = process.argv.slice(2);
const flag = (n) => args.includes(n);
const opt = (n) => { const i = args.indexOf(n); return i >= 0 ? args[i + 1] : undefined; };
const VISUAL = flag("--visual") || flag("--perf");
const PERF = flag("--perf");
const OUT = opt("--out");
// --save-dumps DIR: 各バッテリの入力(<name>.bin)と 80x24 のダンプ(<name>.dump)を DIR に書く(回帰比較用)
const SAVE = opt("--save-dumps");

const E = "\x1b";
const work = join(tmpdir(), `fluorite-parity-${process.pid}`);
mkdirSync(work, { recursive: true });

function findBinary() {
  const base = join(root, "target/out");
  if (!existsSync(base)) return null;
  for (const d of readdirSync(base)) {
    const p = join(base, d, "scala-3.9.0/fluorite/fluorite-out");
    if (existsSync(p)) return p;
  }
  return null;
}
const BIN = findBinary();
if (!BIN) { console.error("fluorite-out not found: run `nix develop path:. -c sbt nativeLink` first"); process.exit(2); }

const lines = [];
const log = (s = "") => { lines.push(s); console.log(s); };

// ------------------------------------------------------------------ バッテリ
const num = (n, f) => Array.from({ length: n }, (_, i) => f(i)).join("\r\n");
const batteries = [
  {
    name: "ls-colors",
    note: "色付きの ls 風の出力(SGR 16 色 / 256 色 / truecolor / 太字 / 下線)",
    bytes: [
      `${E}[1;34mbin${E}[0m  ${E}[1;34mdocs${E}[0m  ${E}[0;32mrun.sh${E}[0m  ${E}[0;36msymlink${E}[0m -> target  ${E}[1;31marchive.tar.gz${E}[0m`,
      `${E}[38;5;208morange${E}[0m ${E}[38;2;120;200;40mtruecolor${E}[0m ${E}[48;5;24;38;5;231mbg-256${E}[0m ${E}[4munderline${E}[0m ${E}[7mreverse${E}[0m ${E}[1;4;33mbold-ul-yellow${E}[0m`,
      `${E}[90mbright black${E}[0m ${E}[91mbright red${E}[0m ${E}[102mbg bright green${E}[0m ${E}[30;47mblack on white${E}[0m`,
      `plain text again`,
    ].join("\r\n") + "\r\n",
    expect: ["s000 | bin  docs  run.sh", "s001 | orange truecolor", "fg=#78c828", "s003 | plain text again"],
    visual: true,
  },
  {
    name: "long-scroll",
    note: "画面を何倍も超える出力(スクロール + 履歴)",
    bytes: num(200, (i) => `line ${String(i + 1).padStart(3, "0")} the quick brown fox jumps over the lazy dog`) + "\r\n",
    expect: ["history=177", "s022 | line 200", "h00177 | line 001"],
    visual: true,
  },
  {
    name: "wide-chars",
    note: "全角(日本語・韓国語)と半角の混在、行末での折り返し",
    bytes: "日本語のテキスト mixed ASCII と全角 한국어도 OK\r\n" + "あ".repeat(45) + "\r\n" + "ｱｲｳ half-width kana\r\n",
    expect: ["s000 | 日本語のテキスト mixed ASCII と全角 한국어도 OK", "s002 | あ"],
    visual: true,
  },
  {
    name: "alt-screen",
    note: "代替画面アプリ(less / vim 相当): 1049 + 画面全体の描画 + スクロール領域",
    bytes: `main screen text\r\n${E}[?1049h${E}[2J${E}[H${E}[7m File: demo.txt ${E}[0m` + num(10, (i) => `${E}[${i + 2};1Hrow ${i}`) + `${E}[24;1H${E}[7m-- END --${E}[0m${E}[5;20r${E}[20;1H\r\nscrolled${E}[r`,
    expect: ["screen: alt", "s000 |  File: demo.txt", "s023 | -- END --", "region=0..23"],
    visual: true,
  },
  {
    name: "cursor-and-edit",
    note: "カーソル移動・消去・挿入/削除(CUP/ED/EL/ICH/DCH/IL/DL/ECH/REP/タブ)",
    bytes: `${E}[2J${E}[Habcdefghij${E}[1;4H${E}[2P${E}[1;4H${E}[3@XYZ${E}[2;1Hline2${E}[3;1Hline3${E}[2;1H${E}[L${E}[M${E}[4;1H${E}[5Xa\tb\tc${E}[5;1Hz${E}[3b`,
    expect: ["s000 | abcXYZ", "s001 | line2"],
    visual: true,
  },
  {
    name: "kitty-sync",
    note: "kitty keyboard / 同期出力の送出(画面には出ない: モードが正しく記録され、描画が崩れないこと)",
    bytes: `${E}[>1u${E}[?2026hsync block${E}[?2026l\r\n${E}[=8;2u${E}[?u${E}[<u\r\nafter\r\n`,
    expect: ["sync: depth=0", "kitty: flags=0 stack=[]", "s000 | sync block"],
    visual: true,
  },
  {
    name: "resize",
    note: "リサイズ(80 桁と 40 桁で同じ長い 1 行を流し、結合した文字列が一致すること)",
    bytes: "0123456789".repeat(16) + "\r\n",
    resize: true,
  },
  {
    name: "vi-search-keys",
    note: "vi モード + 検索のキー列(Ctrl+Shift+Space, k k 0 w / Ctrl+Shift+F)。最下行は fluorite のオーバーレイがあるので比較から除く",
    bytes: num(30, (i) => `row ${i} alpha beta gamma delta`) + "\r\n",
    expect: ["s000 | row 7 alpha"],
    visual: true,
    keys: [["ctrl+shift+space"], ["k"], ["k"], ["0"], ["w"]],
    ignoreLastRow: true,
  },
];

// ------------------------------------------------------------------ テキストレベル
const results = [];
function dumpOf(file, size = "80x24") {
  const r = spawnSync(BIN, ["--dump", file, "--size", size], { encoding: "utf8", maxBuffer: 1 << 28 });
  return { code: r.status, out: r.stdout ?? "", err: r.stderr ?? "" };
}

log("# fluorite parity report");
log();
log(`binary: ${BIN}`);
log(`date: ${new Date().toISOString().slice(0, 10)}`);
log();
log("## text level (`--dump`: reproducibility + expected content)");
log();
log("| battery | result | detail |");
log("|---|---|---|");
for (const b of batteries) {
  const f = join(work, `${b.name}.bin`);
  writeFileSync(f, b.bytes);
  b.file = f;
  const a = dumpOf(f);
  const c = dumpOf(f);
  const problems = [];
  if (a.code !== 0) problems.push(`exit ${a.code}: ${a.err.trim()}`);
  if (a.out !== c.out) problems.push("dump is not reproducible");
  for (const e of b.expect ?? []) if (!a.out.includes(e)) problems.push(`missing "${e}"`);
  if (b.resize) {
    const wide = dumpOf(f, "80x24").out, narrow = dumpOf(f, "40x24").out;
    const join_ = (d) => d.split("\n").filter((l) => /^s\d+ \| /.test(l)).map((l) => l.slice(7)).join("").replace(/\s+$/, "");
    if (join_(wide) !== join_(narrow) || join_(wide).length !== 160) problems.push("text differs between 80 and 40 columns");
  }
  b.dump = a.out;
  if (SAVE) { mkdirSync(SAVE, { recursive: true }); writeFileSync(join(SAVE, `${b.name}.bin`), b.bytes); writeFileSync(join(SAVE, `${b.name}.dump`), a.out); }
  const ok = problems.length === 0;
  results.push({ name: b.name, text: ok });
  log(`| ${b.name} | ${ok ? "PASS" : "FAIL"} | ${ok ? b.note : problems.join("; ")} |`);
}
log();

// ------------------------------------------------------------------ Xvfb 上の比較
function have(cmd) { return spawnSync("sh", ["-c", `command -v ${cmd}`]).status === 0; }
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function startXvfb() {
  const disp = 90 + (process.pid % 9);
  const p = spawn("nix", ["shell", "nixpkgs#xorg-server", "-c", "Xvfb", `:${disp}`, "-screen", "0", "1280x800x24", "+extension", "GLX", "+render", "-noreset"], { stdio: "ignore" });
  for (let i = 0; i < 60; i++) {
    await sleep(500);
    if (existsSync(`/tmp/.X11-unix/X${disp}`)) return { proc: p, display: `:${disp}` };
  }
  p.kill("SIGTERM");
  return null;
}

function parsePpm(buf) {
  // P6\nW H\n255\n
  let pos = 0;
  const tok = () => { while (buf[pos] <= 32) pos++; let s = pos; while (buf[pos] > 32) pos++; return buf.toString("latin1", s, pos); };
  tok(); const w = +tok(), h = +tok(); tok(); pos++;
  return { w, h, data: buf.subarray(pos) };
}

function crop(img, x0, y0, w, h) {
  const out = Buffer.alloc(w * h * 3);
  for (let y = 0; y < h; y++) img.data.copy(out, y * w * 3, ((y0 + y) * img.w + x0) * 3, ((y0 + y) * img.w + x0 + w) * 3);
  return { w, h, data: out };
}

function windowGeometry(env, pid) {
  for (let i = 0; i < 20; i++) {
    const s = spawnSync("xdotool", ["search", "--pid", String(pid)], { env, encoding: "utf8" });
    const ids = (s.stdout || "").trim().split("\n").filter(Boolean);
    for (const id of ids.reverse()) {
      const g = spawnSync("xdotool", ["getwindowgeometry", "--shell", id], { env, encoding: "utf8" });
      const m = Object.fromEntries((g.stdout || "").trim().split("\n").map((l) => l.split("=")));
      if (m.WIDTH && +m.WIDTH > 100) return { id, x: +m.X, y: +m.Y, w: +m.WIDTH, h: +m.HEIGHT };
    }
    spawnSync("sleep", ["0.3"]);
  }
  return null;
}

function shoot(env, file) {
  const r = spawnSync("import", ["-window", "root", `ppm:${file}`], { env });
  return r.status === 0 ? parsePpm(readFileSync(file)) : null;
}

async function runTerminal(kind, b, env, cfgFile) {
  const script = `cat '${b.file}'; sleep 30`;
  const cmd = kind === "alacritty"
    ? ["alacritty", "--config-file", cfgFile, "-e", "sh", "-c", script]
    : [BIN, "--config-file", cfgFile, "-e", "sh", "-c", script];
  const p = spawn(cmd[0], cmd.slice(1), { env, stdio: "ignore", detached: true });
  await sleep(3000);
  const geo = windowGeometry(env, p.pid);
  if (geo && b.keys) {
    spawnSync("xdotool", ["windowfocus", geo.id], { env });
    await sleep(300);
    for (const k of b.keys) { spawnSync("xdotool", ["key", "--window", geo.id, ...k], { env }); await sleep(200); }
    await sleep(600);
  }
  const img = shoot(env, join(work, `${b.name}.${kind}.ppm`));
  try { process.kill(-p.pid, "SIGTERM"); } catch {}
  await sleep(500);
  return { img, geo };
}

function compare(a, f, b, cell) {
  const w = Math.min(a.w, f.w), h = Math.min(a.h, f.h);
  const classes = { cursor: 0, glyph: 0, background: 0 };
  let strict = 0, tolerant = 0, total = w * h;
  const lastRow = b.ignoreLastRow ? Math.floor(h / cell.h) - 1 : -1;
  const cur = (b.dump.match(/cursor: x=(\d+) y=(\d+)/) ?? []).slice(1).map(Number);
  const maxDiffByCell = new Map();
  for (let y = 0; y < h; y++) {
    const row = Math.floor(y / cell.h);
    if (row === lastRow) { total -= w; continue; }
    for (let x = 0; x < w; x++) {
      const i = (y * w + x) * 3;
      const j = (y * w + x) * 3;
      const d = Math.max(Math.abs(a.data[i] - f.data[j]), Math.abs(a.data[i + 1] - f.data[j + 1]), Math.abs(a.data[i + 2] - f.data[j + 2]));
      if (d > 0) strict++;
      if (d > 32) {
        tolerant++;
        const col = Math.floor(x / cell.w);
        const kind = (cur.length === 2 && col === cur[0] && row === cur[1]) ? "cursor" : null;
        const k = kind ?? `${col},${row}`;
        maxDiffByCell.set(k, (maxDiffByCell.get(k) ?? 0) + 1);
        if (kind) classes[kind]++;
        else {
          // 背景(単色)の差か、グリフ内の差か: フォントのセルに両方とも文字の画素があるか
          const bgPix = (img) => [img.data[i], img.data[i + 1], img.data[i + 2]];
          const A = bgPix(a), F = bgPix(f);
          const textLike = (p) => p[0] > 100 || p[1] > 100 || p[2] > 100;
          classes[textLike(A) || textLike(F) ? "glyph" : "background"]++;
        }
      }
    }
  }
  return { w, h, total, strict, tolerant, classes, rate: tolerant / total, strictRate: strict / total };
}

let xvfb = null;
const visualRows = [];
if (VISUAL) {
  const missing = ["nix", "alacritty", "import", "xdotool"].filter((c) => !have(c));
  if (missing.length) {
    log(`## visual comparison: SKIP (missing: ${missing.join(", ")})`);
    log();
  } else {
    xvfb = await startXvfb();
    if (!xvfb) {
      log("## visual comparison: SKIP (Xvfb could not be started)");
      log();
    } else {
      const env = { ...process.env, DISPLAY: xvfb.display, LIBGL_ALWAYS_SOFTWARE: "1", WAYLAND_DISPLAY: "", XDG_SESSION_TYPE: "x11" };
      const cfgFile = join(work, "parity.toml");
      writeFileSync(cfgFile, `[window]\ndimensions = { columns = 80, lines = 24 }\n[cursor.style]\nblinking = "Off"\n[env]\nTERM = "xterm-256color"\n`);
      log(`## visual comparison (Xvfb ${xvfb.display}, software GL; alacritty ${execFileSync("alacritty", ["--version"]).toString().trim()})`);
      log();
      log("Tolerant diff = pixels whose largest channel difference is > 32 (anti-aliasing noise is below that); strict diff = any difference.");
      log();
      log("| battery | result | window (alacritty / fluorite) | tolerant diff | strict diff | classes (tolerant px) |");
      log("|---|---|---|---|---|---|");
      for (const b of batteries.filter((x) => x.visual)) {
        const A = await runTerminal("alacritty", b, env, cfgFile);
        const F = await runTerminal("fluorite", b, env, cfgFile);
        if (!A.img || !F.img || !A.geo || !F.geo) {
          results.push({ name: b.name, visual: false });
          log(`| ${b.name} | FAIL | could not capture (${!A.geo ? "alacritty window" : !F.geo ? "fluorite window" : "screenshot"}) | | | |`);
          continue;
        }
        const w = Math.min(A.geo.w, F.geo.w), h = Math.min(A.geo.h, F.geo.h);
        const ca = crop(A.img, A.geo.x, A.geo.y, w, h), cf = crop(F.img, F.geo.x, F.geo.y, w, h);
        const cell = { w: Math.round(F.geo.w / 80), h: Math.round(F.geo.h / 24) };
        const r = compare(ca, cf, b, cell);
        const geomSame = A.geo.w === F.geo.w && A.geo.h === F.geo.h;
        // 判定: 許容差分が 1% 以下
        const pass = geomSame && r.tolerant / r.total <= 0.01;
        const cls = Object.entries(r.classes).filter(([, v]) => v > 0).map(([k, v]) => `${k}=${v}`).join(", ") || "-";
        results.push({ name: b.name, visual: pass });
        visualRows.push({ b, r, geomSame });
        log(`| ${b.name} | ${pass ? "PASS" : "FAIL"} | ${A.geo.w}x${A.geo.h} / ${F.geo.w}x${F.geo.h} | ${(r.rate * 100).toFixed(3)}% (${r.tolerant}) | ${(r.strictRate * 100).toFixed(3)}% | ${cls} |`);
      }
      log();
    }
  }
}

// ------------------------------------------------------------------ パフォーマンス
if (PERF) {
  log("## performance");
  log();
  const bench = spawnSync(BIN, ["--bench"], { encoding: "utf8" });
  log("`fluorite --bench` (VtParser + Grid only, no rendering, 32 MiB per case):");
  log();
  log("```");
  log((bench.stdout ?? "").trim());
  log("```");
  log();
  if (xvfb) {
    const env = { ...process.env, DISPLAY: xvfb.display, LIBGL_ALWAYS_SOFTWARE: "1", WAYLAND_DISPLAY: "", XDG_SESSION_TYPE: "x11" };
    const cfgFile = join(work, "parity.toml");
    const big = join(work, "big.txt");
    const lineTxt = "The quick brown fox jumps over the lazy dog 0123456789 ABCDEFGHIJKLMNOPQRSTUVWXYZ abcdefghijklm\n";
    writeFileSync(big, lineTxt.repeat(Math.floor((16 << 20) / lineTxt.length)));
    const colorTxt = `${E}[31mred${E}[0m ${E}[1;32mgreen${E}[0m ${E}[38;2;1;2;3mrgb${E}[0m 日本語 plain text of some length\n`;
    const bigColor = join(work, "big-color.txt");
    writeFileSync(bigColor, colorTxt.repeat(Math.floor((16 << 20) / Buffer.byteLength(colorTxt))));
    // vtebench 型の固定ペイロード(16 MiB)。80x24 の端末を想定
    const SIZE = 16 << 20;
    // (a) scrolling_fullscreen: A〜Z を各行フル幅(80 桁)に詰めて LF を繰り返す
    const azLine = Array.from({ length: 80 }, (_, i) => String.fromCharCode(65 + (i % 26))).join("") + "\n";
    const fsFile = join(work, "fullscreen-scroll.txt");
    writeFileSync(fsFile, azLine.repeat(Math.floor(SIZE / azLine.length)));
    // (b) medium_cells 相当: vim セッション風に、画面全体(24 行 x 80 桁)を SGR(256 色の前景・背景、太字、下線)付きの短い run で毎フレーム描き直す
    let seed = 12345;
    const rnd = (n) => { seed = (Math.imul(seed, 1103515245) + 12345) >>> 0; return (seed >>> 8) % n; };
    const words = ["fn", "let", "const", "return", "import", "if", "else", "    ", "{", "}", "=>", "String", "0x1f", "// todo", "x", "y"];
    const frames = [];
    let total = 0;
    while (total < SIZE) {
      let f = `${E}[H`;
      for (let row = 0; row < 24; row++) {
        let col = 0;
        while (col < 80) {
          let w = words[rnd(words.length)];
          if (col + w.length > 80) w = w.slice(0, 80 - col);
          const bold = rnd(4) === 0 ? "1;" : "";
          f += `${E}[${bold}38;5;${rnd(256)};48;5;${rnd(256)}m${w}`;
          col += w.length;
        }
        f += `${E}[0m` + (row < 23 ? "\r\n" : "");
      }
      frames.push(f);
      total += Buffer.byteLength(f);
    }
    const vimFile = join(work, "vim-like-sgr.txt");
    writeFileSync(vimFile, frames.join(""));
    // (c) (b) の各フレームを 2026 同期出力(BSU/ESU)で包んだ版
    const syncFile = join(work, "vim-like-sgr-sync.txt");
    writeFileSync(syncFile, frames.map((f) => `${E}[?2026h${f}${E}[?2026l`).join(""));
    const timeRun = async (kind, file) => {
      const bin = kind === "alacritty" ? "alacritty" : BIN;
      const t0 = process.hrtime.bigint();
      const p = spawn(bin, ["--config-file", cfgFile, "-e", "sh", "-c", `cat '${file}'`], { env, stdio: "ignore", detached: true });
      const code = await new Promise((res) => { const to = setTimeout(() => { try { process.kill(-p.pid, "SIGKILL"); } catch {} res(-1); }, 120000); p.on("exit", (c) => { clearTimeout(to); res(c); }); });
      return { ms: Number(process.hrtime.bigint() - t0) / 1e6, code };
    };
    log("End-to-end (`cat` of a 16 MiB file inside the terminal under Xvfb with llvmpipe; wall time from spawn to exit, includes start-up; median of 3):");
    log();
    log("| workload | alacritty 0.17.0 | fluorite | ratio (fluorite / alacritty) |");
    log("|---|---|---|---|");
    for (const [label, file] of [["plain scrolling text", big], ["colored + wide text", bigColor], ["fullscreen scroll (A-Z x 80, vtebench scrolling_fullscreen)", fsFile], ["vim-like SGR frames (medium_cells)", vimFile], ["vim-like SGR frames in BSU/ESU (2026)", syncFile]]) {
      const med = async (kind) => { const xs = []; for (let i = 0; i < 3; i++) xs.push(await timeRun(kind, file)); xs.sort((a, b) => a.ms - b.ms); return xs[1]; };
      const a = await med("alacritty"), f = await med("fluorite");
      log(`| ${label} | ${(a.ms / 1000).toFixed(2)} s (exit ${a.code}) | ${(f.ms / 1000).toFixed(2)} s (exit ${f.code}) | ${(f.ms / a.ms).toFixed(2)} |`);
    }
    log();
    // frame pacing: --smoke を FLUORITE_FRAME_STATS=1 で走らせ、「PTY 読み取り → swapBuffers」の遅延のヒストグラムを取る
    log("Frame pacing (`FLUORITE_FRAME_STATS=1 fluorite --smoke` with the vim-like SGR stream looping in the PTY; software GL, so absolute numbers are pessimistic):");
    log();
    for (const [label, file] of [["vim-like SGR frames", vimFile], ["same, in BSU/ESU", syncFile]]) {
      const r = spawnSync(BIN, ["--config-file", cfgFile, "--smoke", "-e", "sh", "-c", `while :; do cat '${file}'; done`], { env: { ...env, FLUORITE_FRAME_STATS: "1" }, encoding: "utf8", timeout: 120000 });
      log(`${label}:`);
      log();
      log("```");
      log(((r.stderr ?? "").split("\n").filter((l) => l.startsWith("frame stats") || l.startsWith("  ")).join("\n") || `(no frame stats; exit ${r.status})`).trim());
      log("```");
      log();
    }
  } else {
    log("End-to-end comparison: SKIP (no Xvfb).");
    log();
  }
}

if (xvfb) { xvfb.proc.kill("SIGTERM"); }
rmSync(work, { recursive: true, force: true });

// ------------------------------------------------------------------ まとめ
const summary = batteries.map((b) => {
  const rs = results.filter((r) => r.name === b.name);
  const text = rs.find((r) => "text" in r);
  const vis = rs.find((r) => "visual" in r);
  return { name: b.name, text: text?.text, visual: vis?.visual };
});
log("## summary");
log();
log("| battery | text level | visual |");
log("|---|---|---|");
for (const s of summary) log(`| ${s.name} | ${s.text ? "PASS" : "FAIL"} | ${s.visual === undefined ? "not run" : s.visual ? "PASS" : "FAIL"} |`);
log();
if (OUT) writeFileSync(OUT, lines.join("\n") + "\n");
const failed = summary.some((s) => !s.text || s.visual === false);
process.exit(failed ? 1 : 0);
