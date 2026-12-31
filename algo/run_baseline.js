// 离线回归基线脚本（Node 内置模块，无外部依赖）。
// 用法：node algo/run_baseline.js [--update | --assert]
// 环境变量：HP_DATATEMP（可选外部数据目录）、PF_OUT（C 构建目录，默认 algo/build）。
'use strict';
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { spawnSync } = require('child_process');

const ROOT = path.resolve(__dirname, '..');
const OUT_DIR = process.env.PF_OUT || path.join(__dirname, 'build');
const BASELINE_PATH = path.join(__dirname, 'baseline.json');
const DATATEMP = process.env.HP_DATATEMP || '';
const { evaluate, LABELS, EDGE_OPTS } = require('./replay');

const LABELED = new Set(Object.keys(LABELS));
const S2 = ['a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'];
const REPO_DATASETS = [
  'palmdata/r45_palmret0_ev.txt',
  'palmdata/r46_after_reboot_confirm_ev.txt',
  ...S2.map(x => `palmdata/s2${x}_in.txt`),
];
const EXT_DATASETS = [
  'stroke_1217/raw.evrec',
  'stroke_1217_postfix/raw.evrec',
  'stroke_1218_edge_single/raw.evrec',
  'stroke_1218_edge_knuckle/raw.evrec',
  'stroke_1218_edge_thumb2/raw.evrec',
];
const EDGE_EXT_DATASETS = EXT_DATASETS.filter(r => r.includes('stroke_1218_edge_'));

function exeName(name) {
  return process.platform === 'win32' ? name + '.exe' : name;
}

function run(cmd, args, env) {
  return spawnSync(cmd, args, {
    cwd: ROOT, encoding: 'utf8', timeout: 180000, maxBuffer: 128 * 1024 * 1024,
    env: env || process.env,
  });
}

// 运行 C 主机工具：优先用 WASI 版本（跨平台、不依赖原生 exe），否则回退原生可执行文件。
function runCTool(name, args, env) {
  const wasm = path.join(OUT_DIR, name + '.wasm');
  if (fs.existsSync(wasm)) {
    return run(process.execPath, ['--no-warnings', path.join(__dirname, 'wasi_run.js'), wasm, ...args], env);
  }
  const bin = path.join(OUT_DIR, exeName(name));
  if (fs.existsSync(bin)) return run(bin, args, env);
  return null;
}

function sha256(text) {
  return crypto.createHash('sha256').update(text).digest('hex').slice(0, 16);
}

// 从 JS 回放统计中提取稳定指标；trackSignature 用于发现逐轨迹行为变化。
function metricsFromEval(ev) {
  const s = ev.stats;
  const totals = { active: 0, emitted: 0, withheld: 0, dropped: 0 };
  const reasons = {};
  const trackLines = [];
  for (const lab of ['pen', 'palm', 'finger', 'unknown']) {
    const b = s.byLabel[lab];
    totals.active += b.active;
    totals.emitted += b.emitted;
    totals.withheld += b.withheld;
    totals.dropped += b.dropped;
  }
  for (const tr of s.tracks.values()) {
    const rs = Object.entries(tr.reasons).sort().map(([k, v]) => `${k}:${v}`).join(',');
    trackLines.push(`${tr.id}|${tr.label}|${tr.frames}|${tr.emitted}|${tr.withheld}|${tr.dropped}|${rs}`);
  }
  for (const tr of s.tracks.values()) {
    for (const [k, v] of Object.entries(tr.reasons)) reasons[k] = (reasons[k] || 0) + v;
  }
  trackLines.sort();
  const base = ev.file;
  const m = {
    frames: s.frames,
    framesWithTouch: s.framesWithTouch,
    totals,
    reasons,
    trackCount: s.tracks.size,
    trackSignature: sha256(trackLines.join('\n')),
    labeled: LABELED.has(base),
  };
  if (m.labeled) {
    const b = s.byLabel;
    m.pen = { active: b.pen.active, emitted: b.pen.emitted, withheld: b.pen.withheld, dropped: b.pen.dropped };
    m.palm = { active: b.palm.active, emitted: b.palm.emitted, withheld: b.palm.withheld, dropped: b.palm.dropped };
    m.finger = { active: b.finger.active, emitted: b.finger.emitted, withheld: b.finger.withheld, dropped: b.finger.dropped };
    m.leakedPalmFrames = s.leakedPalmFrames;
    m.missedPenFrames = s.missedPenFrames;
    // 幽灵数：原因码 ghost 的丢弃点数。
    m.ghostDrops = reasons.ghost || 0;
  }
  return m;
}

function collectJsDatasets() {
  const out = {};
  const missing = [];
  for (const rel of REPO_DATASETS) {
    const abs = path.join(ROOT, rel);
    if (!fs.existsSync(abs)) { missing.push(rel); continue; }
    out[rel] = metricsFromEval(evaluate(abs));
  }
  if (DATATEMP) {
    for (const rel of EXT_DATASETS.filter(r => !r.includes('stroke_1218_edge_'))) {
      const abs = path.join(DATATEMP, rel);
      if (!fs.existsSync(abs)) { missing.push(path.join(DATATEMP, rel)); continue; }
      out[`@datatemp/${rel}`] = metricsFromEval(evaluate(abs));
    }
  }
  return { datasets: out, missing };
}

// 边缘数据集按 palmd 设备默认边缘配置（edge_band=8000/max_maj=19）单独回放。
function collectEdgeJsDatasets() {
  const out = {};
  const missing = [];
  if (!DATATEMP) return { datasets: out, missing };
  for (const rel of EDGE_EXT_DATASETS) {
    const abs = path.join(DATATEMP, rel);
    if (!fs.existsSync(abs)) { missing.push(abs); continue; }
    out[`@edge/${rel}`] = metricsFromEval(evaluate(abs, { filterOpts: EDGE_OPTS }));
  }
  return { datasets: out, missing };
}

function runSynthetic() {
  const r = run(process.execPath, [path.join(__dirname, 'test_synthetic.js')]);
  const text = (r.stdout || '') + (r.stderr || '');
  const m = text.match(/(\d+) passed, (\d+) failed/);
  if (!m) return { passed: 0, failed: -1, error: (r.error && r.error.message) || text.slice(-300) };
  return { passed: Number(m[1]), failed: Number(m[2]), exitCode: r.status };
}

function runCasualC() {
  const r = runCTool('test_casual', []);
  if (!r) return { passed: 0, failed: -1, error: 'missing test_casual(.wasm/.exe), run node algo/build.js host wasm' };
  const text = (r.stdout || '') + (r.stderr || '');
  const m = text.match(/casual tests: (\d+) passed, (\d+) failed/);
  if (!m) return { passed: 0, failed: -1, error: (r.error && r.error.message) || text.slice(-300) };
  return { passed: Number(m[1]), failed: Number(m[2]), exitCode: r.status };
}

// 解析 pf_replay 输出为与 JS 可比的指标（只在 r45/r46 上比对）。
function parseCReplay(stdout) {
  const res = { byLabel: {}, frames: null, framesWithTouch: null };
  for (const line of String(stdout).split(/\r?\n/)) {
    let m = line.match(/^frames=(\d+) framesWithTouch=(\d+)/);
    if (m) { res.frames = Number(m[1]); res.framesWithTouch = Number(m[2]); continue; }
    m = line.match(/^\s+(pen|palm|finger|unknown)\s+active=\s*(\d+) emitted=\s*(\d+) withheld=\s*(\d+) dropped=\s*(\d+)/);
    if (m) {
      res.byLabel[m[1]] = {
        active: Number(m[2]), emitted: Number(m[3]), withheld: Number(m[4]), dropped: Number(m[5]),
      };
    }
  }
  return res;
}

function runCReplayConsistency() {
  const out = {};
  // 无参数调用只打印 usage，用于探测工具是否存在且可运行。
  const probe = runCTool('pf_replay', []);
  if (!probe) return { skipped: true, reason: 'missing pf_replay(.wasm/.exe), run node algo/build.js host wasm' };
  for (const rel of REPO_DATASETS.filter(r => LABELED.has(path.basename(r)))) {
    const abs = path.join(ROOT, rel);
    if (!fs.existsSync(abs)) continue;
    const r = runCTool('pf_replay', [rel]);
    out[rel] = { exitCode: r.status, ...parseCReplay(r.stdout || '') };
  }
  return out;
}

// 边缘数据集 C 回放（--edge）；WASI 下用 /ext 映射外部数据目录。
function runEdgeCReplayConsistency() {
  if (!DATATEMP) return { entries: {}, skipped: true, reason: 'HP_DATATEMP empty' };
  const probe = runCTool('pf_replay', []);
  if (!probe) return { entries: {}, skipped: true, reason: 'missing pf_replay(.wasm/.exe), run node algo/build.js host wasm' };
  const entries = {};
  const wasmMode = fs.existsSync(path.join(OUT_DIR, 'pf_replay.wasm'));
  const env = { ...process.env, HP_WASI_EXTRA: path.resolve(DATATEMP) };
  for (const rel of EDGE_EXT_DATASETS) {
    const abs = path.join(DATATEMP, rel);
    if (!fs.existsSync(abs)) continue;
    const arg = wasmMode ? `/ext/${rel}` : abs;
    const r = runCTool('pf_replay', ['--edge', arg], env);
    entries[`@edge/${rel}`] = { exitCode: r.status, ...parseCReplay(r.stdout || '') };
  }
  return { entries, skipped: false };
}

function collect() {
  const { datasets, missing } = collectJsDatasets();
  const { datasets: edgeDatasets, missing: missingEdge } = collectEdgeJsDatasets();
  return {
    version: 1,
    synthetic: runSynthetic(),
    casualC: runCasualC(),
    datasets,
    edgeDatasets,
    cConsistency: runCReplayConsistency(),
    cEdgeConsistency: runEdgeCReplayConsistency(),
    missingExternal: missing.concat(missingEdge),
  };
}

function fmtRow(name, m) {
  const t = m.totals;
  let s = `${name.padEnd(44)} frames=${String(m.frames).padStart(5)} ` +
    `active=${String(t.active).padStart(4)} emitted=${String(t.emitted).padStart(4)} ` +
    `withheld=${String(t.withheld).padStart(3)} dropped=${String(t.dropped).padStart(4)}`;
  if (m.labeled) {
    s += ` | pen ${m.pen.emitted}/${m.pen.active} palmEmit=${m.palm.emitted} penDrop=${m.pen.dropped} fingerDrop=${m.finger.dropped}`;
  }
  return s;
}

function printSummary(cur) {
  console.log(`synthetic(JS): ${cur.synthetic.passed} passed, ${cur.synthetic.failed} failed`);
  console.log(`casual(C):     ${cur.casualC.passed} passed, ${cur.casualC.failed} failed`);
  for (const [name, m] of Object.entries(cur.datasets)) console.log(fmtRow(name, m));
  for (const [name, m] of Object.entries(cur.edgeDatasets)) console.log(fmtRow('[edge] ' + name, m));
  if (cur.missingExternal.length) console.log('skipped missing: ' + cur.missingExternal.join(', '));
}

function cTotals(c) {
  const t = { active: 0, emitted: 0, withheld: 0, dropped: 0 };
  for (const lab of ['pen', 'palm', 'finger', 'unknown']) {
    const b = c.byLabel[lab];
    if (!b) continue;
    for (const k of Object.keys(t)) t[k] += b[k];
  }
  return t;
}

function printCComparison(cur) {
  let ok = true;
  const maps = [
    { c: cur.cConsistency, js: cur.datasets, edge: false },
    { c: cur.cEdgeConsistency, js: cur.edgeDatasets, edge: true },
  ];
  for (const { c, js, edge } of maps) {
    if (!c || c.skipped) {
      if (!c || !c.reason.includes('HP_DATATEMP')) console.log('C/JS consistency' + (edge ? '[edge]' : '') + ': skipped (' + (c && c.reason) + ')');
      continue;
    }
    const entries = edge ? c.entries : c;
    for (const [key, cc] of Object.entries(entries)) {
      const metric = js[key];
      if (!metric) continue;
      if (metric.frames !== cc.frames || metric.framesWithTouch !== cc.framesWithTouch) {
        console.log(`C/JS diff ${key} frames: js=${metric.frames}/${metric.framesWithTouch} c=${cc.frames}/${cc.framesWithTouch}`);
        ok = false;
      }
      if (edge) {
        const ct = cTotals(cc);
        for (const k of ['active', 'emitted', 'withheld', 'dropped']) {
          if (metric.totals[k] !== ct[k]) {
            console.log(`C/JS diff ${key} ${k}: js=${metric.totals[k]} c=${ct[k]}`);
            ok = false;
          }
        }
        continue;
      }
      for (const lab of ['pen', 'palm', 'finger']) {
        const a = metric[lab], b = cc.byLabel[lab] || { active: 0, emitted: 0, withheld: 0, dropped: 0 };
        for (const k of ['active', 'emitted', 'withheld', 'dropped']) {
          if (a[k] !== b[k]) {
            console.log(`C/JS diff ${key} ${lab}.${k}: js=${a[k]} c=${b[k]}`);
            ok = false;
          }
        }
      }
    }
  }
  console.log('C/JS consistency: ' + (ok ? 'ok' : 'FAILED'));
  return ok;
}

// 断言：测试必须全过；标注数据集零泄漏/零误杀且不弱于基线；非标注数据集不出现 emitted 下降或 dropped 上升。
function assertAgainst(base, cur) {
  const problems = [];
  for (const key of ['synthetic', 'casualC']) {
    const b = base[key], c = cur[key];
    if (c.failed !== 0) problems.push(`${key}: failed=${c.failed} ${c.error || ''}`);
    if (b && c.passed < b.passed) problems.push(`${key}: passed ${c.passed} < baseline ${b.passed}`);
  }
  if (cur.cConsistency && cur.cConsistency.skipped) problems.push('C replay skipped: ' + cur.cConsistency.reason);
  for (const group of [cur.datasets, cur.edgeDatasets]) {
    const isEdge = group === cur.edgeDatasets;
    const baseGroup = isEdge ? (base.edgeDatasets || {}) : base.datasets;
    for (const name of Object.keys(group).sort()) {
      const c = group[name];
      const b = baseGroup[name];
      if (!b) { console.log(`note: new dataset ${name} not in baseline`); continue; }
      if (c.frames !== b.frames) problems.push(`${name}: frames ${c.frames} != baseline ${b.frames}`);
      if (c.labeled) {
        if (c.pen.dropped !== 0) problems.push(`${name}: pen dropped=${c.pen.dropped}`);
        if (c.palm.emitted !== 0) problems.push(`${name}: palm emitted=${c.palm.emitted}`);
        if (c.finger.dropped !== 0) problems.push(`${name}: finger dropped=${c.finger.dropped}`);
        if (c.pen.emitted < b.pen.emitted) problems.push(`${name}: pen emitted ${c.pen.emitted} < baseline ${b.pen.emitted}`);
        if (c.leakedPalmFrames > b.leakedPalmFrames) problems.push(`${name}: leakedPalmFrames ${c.leakedPalmFrames} > baseline ${b.leakedPalmFrames}`);
        if (c.missedPenFrames > b.missedPenFrames) problems.push(`${name}: missedPenFrames ${c.missedPenFrames} > baseline ${b.missedPenFrames}`);
      } else {
        if (c.totals.emitted < b.totals.emitted) problems.push(`${name}: emitted ${c.totals.emitted} < baseline ${b.totals.emitted}`);
        if (c.totals.dropped > b.totals.dropped) problems.push(`${name}: dropped ${c.totals.dropped} > baseline ${b.totals.dropped}`);
      }
      if (c.trackSignature !== b.trackSignature) console.log(`note: track signature changed for ${name} (review if intentional)`);
    }
  }
  return problems;
}

function main() {
  const args = new Set(process.argv.slice(2));
  const cur = collect();
  printSummary(cur);
  const cOk = printCComparison(cur);

  if (args.has('--update')) {
    fs.writeFileSync(BASELINE_PATH, JSON.stringify(cur, null, 2) + '\n');
    console.log('baseline written ->', BASELINE_PATH);
  }

  if (args.has('--assert')) {
    if (!fs.existsSync(BASELINE_PATH)) {
      console.error('baseline.json not found; run --update first');
      process.exit(1);
    }
    const base = JSON.parse(fs.readFileSync(BASELINE_PATH, 'utf8'));
    const problems = assertAgainst(base, cur);
    if (!cOk && !problems.some(p => p.includes('C/JS'))) problems.push('C/JS consistency failed');
    if (problems.length) {
      console.error('\nBASELINE ASSERT FAILED:');
      for (const p of problems) console.error('  - ' + p);
      process.exit(1);
    }
    console.log('\nbaseline assert: PASS');
  }
}

main();
