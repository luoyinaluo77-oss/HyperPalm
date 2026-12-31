// 离线回放评测脚本（JS 参考实现）。
// 用法：node algo/replay.js [--verbose] [--edge] <evrec-file> [...]

'use strict';
const path = require('path');
const { loadEvrec } = require('./evrec');
const { PalmFilter } = require('./palm_filter');

const EDGE_OPTS = { EDGE_BAND: 8000, EDGE_MAX_MAJ: 19, EDGE_X_MAX: 213599, EDGE_Y_MAX: 319999 };

const LABELS = {
  'r45_palmret0_ev.txt': {
    finger: [100, 101],
    palm: [102, 103],
    pen: [104],
  },
  'r46_after_reboot_confirm_ev.txt': {
    finger: [102, 103],
    palm: [104, 106, 107, 108, 109, 110, 111, 112, 113, 114, 116, 117, 118],
    pen: [105, 115],
  },
};

function labelOf(file, id) {
  const m = LABELS[file];
  if (!m) return 'unknown';
  if (m.pen.includes(id)) return 'pen';
  if (m.palm.includes(id)) return 'palm';
  if (m.finger.includes(id)) return 'finger';
  return 'unknown';
}

function evaluate(file, opts) {
  const base = path.basename(file);
  const frames = loadEvrec(file);
  const filter = new PalmFilter(opts && opts.filterOpts);
  const stats = {
    frames: frames.length,
    framesWithTouch: 0,
    byLabel: {
      pen: { active: 0, emitted: 0, withheld: 0, dropped: 0 },
      palm: { active: 0, emitted: 0, withheld: 0, dropped: 0 },
      finger: { active: 0, emitted: 0, withheld: 0, dropped: 0 },
      unknown: { active: 0, emitted: 0, withheld: 0, dropped: 0 },
    },
    leakedPalmFrames: 0,
    missedPenFrames: 0,
    tracks: new Map(),
  };

  const timeline = [];
  for (const f of frames) {
    const res = filter.process(f);
    if (f.pts.length === 0) continue;
    stats.framesWithTouch++;

    let leakedThisFrame = false;
    let missedPenThisFrame = false;
    for (const d of res.decisions) {
      const lab = labelOf(base, d.id);
      const lb = stats.byLabel[lab];
      lb.active++;
      if (d.emitted) lb.emitted++;
      else if (d.withheld) lb.withheld++;
      else lb.dropped++;

      let tr = stats.tracks.get(d.id);
      if (!tr) { tr = { id: d.id, label: lab, firstT: res.t, frames: 0, emitted: 0, withheld: 0, dropped: 0, reasons: {} }; stats.tracks.set(d.id, tr); }
      tr.frames++;
      tr.lastT = res.t;
      if (d.emitted) tr.emitted++;
      else if (d.withheld) tr.withheld++;
      else { tr.dropped++; tr.reasons[d.reason] = (tr.reasons[d.reason] || 0) + 1; }

      if (lab === 'palm' && d.emitted) leakedThisFrame = true;
      if (lab === 'pen' && !d.emitted) missedPenThisFrame = true;
    }
    if (leakedThisFrame) stats.leakedPalmFrames++;
    if (missedPenThisFrame) stats.missedPenFrames++;

    if (opts && opts.verbose) {
      const key = res.decisions.map(d => {
        const lab = labelOf(base, d.id);
        return `${lab}#${d.id}[s${d.slot} m${d.maj}]${d.emitted ? 'OUT' : (d.withheld ? 'HOLD' : 'DROP:' + d.reason)}`;
      }).join('  ');
      const last = timeline[timeline.length - 1];
      if (!last || last.key !== key || last.palmMode !== res.palmMode) {
        timeline.push({ t: res.t, palmMode: res.palmMode, key });
      }
    }
  }

  return { file: base, stats, timeline };
}

function pct(n, d) { return d ? (100 * n / d).toFixed(2) + '%' : 'n/a'; }

function main() {
  const args = process.argv.slice(2);
  const verbose = args.includes('--verbose');
  const edge = args.includes('--edge');
  const files = args.filter(a => !a.startsWith('--'));
  if (!files.length) {
    console.error('usage: node algo/replay.js [--verbose] [--edge] <evrec-file> [...]');
    process.exit(1);
  }
  let fail = false;
  for (const file of files) {
    const { stats, timeline } = evaluate(file, { verbose, filterOpts: edge ? EDGE_OPTS : undefined });
    console.log('=== ' + path.basename(file) + ' ===');
    console.log(`frames=${stats.frames} framesWithTouch=${stats.framesWithTouch}`);
    for (const lab of ['pen', 'palm', 'finger', 'unknown']) {
      const s = stats.byLabel[lab];
      if (!s.active) continue;
      console.log(`  ${lab.padEnd(6)} active=${String(s.active).padStart(4)} emitted=${String(s.emitted).padStart(4)} withheld=${String(s.withheld).padStart(4)} dropped=${String(s.dropped).padStart(4)}  kept=${pct(s.emitted, s.active)}`);
    }
    console.log(`  palm leaked frames=${stats.leakedPalmFrames}  pen missed frames=${stats.missedPenFrames} (missed = dropped; 1-frame hold is intentional pen-down latency)`);
    console.log(`  pen dropped=${stats.byLabel.pen.dropped}  finger dropped=${stats.byLabel.finger.dropped}  palm emitted=${stats.byLabel.palm.emitted}`);
    console.log('  tracks:');
    for (const tr of stats.tracks.values()) {
      const reasons = Object.entries(tr.reasons).map(([k, v]) => k + ':' + v).join(',');
      console.log(`    #${String(tr.id).padStart(3)} ${tr.label.padEnd(6)} frames=${String(tr.frames).padStart(4)} emitted=${String(tr.emitted).padStart(4)} withheld=${String(tr.withheld).padStart(2)} dropped=${String(tr.dropped).padStart(4)} ${reasons}`);
    }
    if (verbose) {
      console.log('  timeline (changes only):');
      for (const e of timeline) console.log(`    ${e.t.toFixed(3)} palm=${e.palmMode ? 'Y' : 'n'} | ${e.key}`);
    }
    if (stats.byLabel.pen.dropped > 0) fail = true;
    if (stats.leakedPalmFrames > 0) fail = true;
    if (stats.byLabel.finger.dropped > 0) fail = true;
  }
  process.exit(fail ? 2 : 0);
}

if (require.main === module) main();
module.exports = { evaluate, LABELS, EDGE_OPTS };
