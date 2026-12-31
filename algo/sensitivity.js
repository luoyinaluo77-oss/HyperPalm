// 阈值敏感性扫描脚本：node algo/sensitivity.js
'use strict';
const path = require('path');
const { evaluate } = require('./replay');

const ROOT = path.join(__dirname, '..');
const FILES = [
  path.join(ROOT, 'palmdata/r45_palmret0_ev.txt'),
  path.join(ROOT, 'palmdata/r46_after_reboot_confirm_ev.txt'),
];

const COMBOS = [
  ['default', {}],
  ['r_min20k', { ZONE_R_MIN: 20000 }],
  ['r_min22k', { ZONE_R_MIN: 22000 }],
  ['r_min32k', { ZONE_R_MIN: 32000 }],
  ['r_max45k', { ZONE_R_MAX: 45000 }],
  ['decay150', { WEIGHT_DECAY_MS: 150 }],
  ['decay600', { WEIGHT_DECAY_MS: 600 }],
  ['fringe60', { W_FRINGE: 60 }],
  ['fringe150', { W_FRINGE: 150 }],
  ['core300', { W_CORE: 300 }],
  ['core700', { W_CORE: 700 }],
  ['pend0', { PENDING_FRAMES: 0 }],
  ['pend1', { PENDING_FRAMES: 1 }],
  ['pend3', { PENDING_FRAMES: 3 }],
  ['sticky2', { STICKY_PEN_FRAMES: 2 }],
  ['sticky8', { STICKY_PEN_FRAMES: 8 }],
];

for (const [name, opts] of COMBOS) {
  let line = name.padEnd(10);
  for (const f of FILES) {
    const { stats: s } = evaluate(f, { filterOpts: opts, verbose: false });
    line += ` | ${path.basename(f).slice(0, 3)} pen ${s.byLabel.pen.emitted}/${s.byLabel.pen.active}` +
      ` palmOut ${s.byLabel.palm.emitted} leakF ${s.leakedPalmFrames}` +
      ` penDrop ${s.byLabel.pen.dropped} fingerDrop ${s.byLabel.finger.dropped}`;
  }
  console.log(line);
}
