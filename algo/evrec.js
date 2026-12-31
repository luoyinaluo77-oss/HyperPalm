// evrec 解析器：按 SYN_REPORT 将 evrec 文本还原为每帧活跃 MT-B 触点。
// 行格式：<t_sec> <type> <code> <value>（EV_ABS=3，EV_SYN=0）。

'use strict';
const fs = require('fs');

function parseEvrec(text) {
  const frames = [];
  const slots = new Map();
  let curSlot = 0;
  let dirty = false;

  const lines = text.split(/\r?\n/);
  for (const raw of lines) {
    if (!raw || raw[0] === '#') continue;
    const p = raw.trim().split(/\s+/);
    if (p.length < 4) continue;
    const t = parseFloat(p[0]);
    const type = parseInt(p[1], 10);
    const code = parseInt(p[2], 10);
    const value = parseInt(p[3], 10);

    if (type === 3) {
      if (code === 47) {
        curSlot = value;
      } else {
        let s = slots.get(curSlot);
        if (!s) { s = { id: null, x: 0, y: 0, maj: 0, pressure: 0 }; slots.set(curSlot, s); }
        if (code === 57) {
          if (value === -1) {
            s.id = null;
            s.maj = 0;
          } else {
            s.id = value;
          }
        } else if (code === 53) s.x = value;
        else if (code === 54) s.y = value;
        else if (code === 48) s.maj = value;
        else if (code === 58) s.pressure = value;
      }
    } else if (type === 0 && code === 0 && value === 0) {
      const pts = [];
      for (const [slot, s] of slots) {
        if (s.id !== null && s.maj > 0) {
          pts.push({ slot, id: s.id, x: s.x, y: s.y, maj: s.maj, pressure: s.pressure });
        }
      }
      frames.push({ t, pts });
    }
  }
  return frames;
}

function loadEvrec(file) {
  return parseEvrec(fs.readFileSync(file, 'utf8'));
}

module.exports = { parseEvrec, loadEvrec };
