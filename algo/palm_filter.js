/*
 * palm_filter.js - 完整模式（full）防误触过滤状态机 JS 参考实现。
 *
 * 与 algo/palm_filter.c 行为等价，用于离线回放、合成测试与交叉校验。
 */

'use strict';

const DEFAULTS = {
  T_PALM_HARD: 20,
  T_PALM_LOW: 16,
  T_PEN_MAX: 10,
  T_TAP_MAX: 8,             // 冷启动时大于此值才进入暂扣

  // 权重区半径：clamp(ZONE_R_MIN + ZONE_R_PER_MAJ * maj, ZONE_R_MIN, ZONE_R_MAX)
  ZONE_R_MIN: 26000,
  ZONE_R_PER_MAJ: 160,
  ZONE_R_MAX: 65000,

  WEIGHT_MAX: 1000,
  WEIGHT_DECAY_MS: 300,     // 线性衰减：每帧 w -= ceil(w * dt / WEIGHT_DECAY_MS)
  WEIGHT_ADD_BASE: 200,
  WEIGHT_ADD_PER_MAJ: 2,
  WEIGHT_ADD_MAX: 500,
  W_FRINGE: 100,
  W_CORE: 500,

  PALM_HOLD_MS: 400,
  STICKY_PEN_FRAMES: 5,     // 连续低权重放行达此帧数后晋升 sticky
  PENDING_FRAMES: 2,
  EXCLUSIVE_PEN: 1,
  PEN_STICKY_MAX_MAJ: 19,   // 须小于 T_PALM_HARD
  MAX_PEN_STEP: 12000,
  MAX_PEN_JUMP: 20000,

  PRIMARY_CREDIT: 25,              // 连续放行信任折扣上限，0 表示关闭
  PRIMARY_CREDIT_MIN_STREAK: 2,

  HANDOFF_CONFIRM_STEPS: 2,
  STICKY_REVOKE_FRAMES: 3,         // 0 表示不撤销

  // 边缘系统手势快路径（0=关闭，由上层按屏幕能力配置）
  EDGE_BAND: 0,
  EDGE_MAX_MAJ: 19,
  EDGE_X_MAX: 0,
  EDGE_Y_MAX: 0,
  EDGE_CONFIRM_DIST: 1000,
  EDGE_CONFIRM_FRAMES: 4,
  EDGE_PEN_RECENT_MS: 2000,
};

function clampInt(v, lo, hi) {
  if (v < lo) return lo;
  if (v > hi) return hi;
  return v;
}

class PalmFilter {
  constructor(opts) {
    this.cfg = Object.assign({}, DEFAULTS, opts || {});
    this.tracks = new Map();
    this.zones = new Map();
    this.nextDetachedZoneId = -1;
    this.palmMode = false;
    this.lastStrongMs = -Infinity;
    this.prevMs = null;
    this.lastPenEmitMs = null;
  }

  zoneRadius(maj) {
    const c = this.cfg;
    return clampInt(c.ZONE_R_MIN + c.ZONE_R_PER_MAJ * maj, c.ZONE_R_MIN, c.ZONE_R_MAX);
  }

  edgeEligible(p, pts) {
    const c = this.cfg;
    if (c.EDGE_BAND <= 0 || c.EDGE_X_MAX <= 0 || c.EDGE_Y_MAX <= 0) return false;
    if (p.maj > c.EDGE_MAX_MAJ) return false;
    const b = c.EDGE_BAND;
    if (!(p.x <= b || p.x >= c.EDGE_X_MAX - b || p.y <= b || p.y >= c.EDGE_Y_MAX - b)) return false;
    // 同帧不能存在其他非掌小触点（允许大掌点并存）
    for (const q of pts) {
      if (q === p) continue;
      if (q.maj <= c.EDGE_MAX_MAJ) return false;
    }
    return true;
  }

  // 计算相对起始边缘的向内位移，沿边或向外为 0
  edgeInward(tr, x, y) {
    const c = this.cfg;
    const b = c.EDGE_BAND;
    if (b <= 0) return 0;
    let best = 0;
    if (tr.edgeStartX <= b) best = Math.max(best, x - tr.edgeStartX);
    if (tr.edgeStartX >= c.EDGE_X_MAX - b) best = Math.max(best, tr.edgeStartX - x);
    if (tr.edgeStartY <= b) best = Math.max(best, y - tr.edgeStartY);
    if (tr.edgeStartY >= c.EDGE_Y_MAX - b) best = Math.max(best, tr.edgeStartY - y);
    return best;
  }

  weightAt(x, y) {
    const c = this.cfg;
    let best = 0;
    for (const z of this.zones.values()) {
      const R = this.zoneRadius(z.maj);
      const R2 = R * R;
      const dx = x - z.x;
      const dy = y - z.y;
      const d2 = dx * dx + dy * dy;
      if (d2 >= R2) continue;
      // 二次衰减，整数除法与 C 版一致
      const contrib = Math.floor((z.w * (R2 - d2)) / R2);
      if (contrib > best) best = contrib;
    }
    return best;
  }

  resetHandoff(tr) {
    tr.handoff = false;
    tr.hoPrevValid = false;
    tr.hoGoodSteps = 0;
  }

  primaryCredit(tr) {
    const c = this.cfg;
    if (c.PRIMARY_CREDIT <= 0 ||
        tr.emittedStreak < c.PRIMARY_CREDIT_MIN_STREAK) return 0;
    return c.PRIMARY_CREDIT;
  }

  // 主笔比较：sticky 优先；非 sticky 按 (w - 信任折扣) 升序，其余字段作确定性决胜
  betterPrimary(a, b) {
    if (b === null) return true;
    if (a.tier !== b.tier) return a.tier < b.tier;
    if (a.effW !== b.effW) return a.effW < b.effW;
    if (a.streak !== b.streak) return a.streak > b.streak;
    if (a.w !== b.w) return a.w < b.w;
    if (a.maj !== b.maj) return a.maj < b.maj;
    return a.id < b.id;
  }

  selectPrimary(pts) {
    const c = this.cfg;
    if (!c.EXCLUSIVE_PEN || !this.palmMode) return null;
    let best = null;
    for (const p of pts) {
      const t0 = this.tracks.get(p.id);
      if (t0.edgeGesture || t0.edgeRejected || t0.ghost) continue;
      const w = this.weightAt(p.x, p.y);
      const stickyOk = t0.sticky && p.maj <= c.PEN_STICKY_MAX_MAJ;
      const penCand = stickyOk || (p.maj <= c.T_PEN_MAX && w < c.W_FRINGE);
      if (!penCand) continue;
      const tier = t0.sticky ? 0 : 1;
      const effW = t0.sticky ? w : w - this.primaryCredit(t0);
      const cand = { id: p.id, tier, effW, streak: t0.emittedStreak, w, maj: p.maj };
      if (this.betterPrimary(cand, best)) best = cand;
    }
    return best ? best.id : null;
  }

  // 交接等待链：连续小步达标后确认放行；已输出轨迹远距离复活则判为 ghost
  applyHandoff(tr, p) {
    const c = this.cfg;
    if (!tr.hoPrevValid) {
      tr.hoPrevValid = true;
      tr.hoPrevX = p.x; tr.hoPrevY = p.y;
      tr.hoGoodSteps = 0;
      return { pending: true, ghost: false };
    }
    const dx = p.x - tr.hoPrevX, dy = p.y - tr.hoPrevY;
    if (dx * dx + dy * dy > c.MAX_PEN_STEP * c.MAX_PEN_STEP) {
      tr.hoPrevX = p.x; tr.hoPrevY = p.y;
      tr.hoGoodSteps = 0;
      return { pending: true, ghost: false };
    }
    tr.hoGoodSteps++;
    tr.hoPrevX = p.x; tr.hoPrevY = p.y;
    if (tr.hoGoodSteps < c.HANDOFF_CONFIRM_STEPS) return { pending: true, ghost: false };
    if (tr.emittedFrames > 0 && tr.lastOutValid) {
      const jx = p.x - tr.lastOutX, jy = p.y - tr.lastOutY;
      if (jx * jx + jy * jy > c.MAX_PEN_JUMP * c.MAX_PEN_JUMP) {
        tr.ghost = true;
        this.resetHandoff(tr);
        return { pending: false, ghost: true };
      }
    }
    this.resetHandoff(tr);
    tr.lastOutValid = false;
    return { pending: false, ghost: false };
  }

  process(frame) {
    const c = this.cfg;
    const t = frame.t;
    const tMs = Math.round(t * 1000);
    const dt = this.prevMs === null ? 0 : clampInt(tMs - this.prevMs, 0, 1000);
    this.prevMs = tMs;

    for (const [id, z] of this.zones) {
      if (dt > 0) {
        let dec = Math.floor((z.w * dt + c.WEIGHT_DECAY_MS - 1) / c.WEIGHT_DECAY_MS);
        if (dec < 1) dec = 1;
        z.w = z.w - dec;
        if (z.w < 0) z.w = 0;
      }
      if (z.w <= 0) this.zones.delete(id);
    }

    const activeIds = new Set();
    for (const p of frame.pts) {
      activeIds.add(p.id);
      let tr = this.tracks.get(p.id);
      if (!tr) {
        tr = {
          id: p.id, frames: 0, emittedFrames: 0, emittedStreak: 0,
          palmAreaStreak: 0, sticky: false, precursor: false,
          handoff: false, hoPrevValid: false, hoPrevX: 0, hoPrevY: 0, hoGoodSteps: 0,
          lastOutValid: false, lastOutX: 0, lastOutY: 0,
          x: p.x, y: p.y, maj: p.maj, prevMaj: p.maj, majEma: p.maj, lastMs: tMs,
          edgeGesture: false, edgeConfirmed: false, edgeRejected: false,
          edgeStartX: 0, edgeStartY: 0, ghost: false,
        };
        this.tracks.set(p.id, tr);
      } else {
        tr.prevMaj = tr.maj;
      }
      tr.frames++;
      tr.lastMs = tMs;
      tr.x = p.x; tr.y = p.y; tr.maj = p.maj;
      if (tr.frames > 1) tr.majEma = Math.floor((tr.majEma + p.maj + 1) / 2);
    }

    // 边缘手势候选授予与位移确认
    for (const p of frame.pts) {
      const tr = this.tracks.get(p.id);
      if (!tr) continue;
      if (tr.frames === 1 && !tr.edgeGesture && !tr.edgeRejected && this.edgeEligible(p, frame.pts)) {
        tr.edgeGesture = true;
        tr.edgeConfirmed = false;
        tr.edgeRejected = false;
        tr.edgeStartX = p.x;
        tr.edgeStartY = p.y;
        continue;
      }
      if (tr.edgeGesture && !tr.edgeConfirmed) {
        if (p.maj > c.EDGE_MAX_MAJ) {
          tr.edgeGesture = false;
          tr.edgeRejected = true;
        } else if (this.edgeInward(tr, p.x, p.y) >= c.EDGE_CONFIRM_DIST) {
          tr.edgeConfirmed = true;
        } else if (tr.frames > c.EDGE_CONFIRM_FRAMES) {
          tr.edgeGesture = false;
          tr.edgeRejected = true;
        }
      }
    }

    for (const p of frame.pts) {
      if (p.maj >= c.T_PALM_HARD) this.lastStrongMs = tMs;
    }
    this.palmMode = (tMs - this.lastStrongMs) <= c.PALM_HOLD_MS;

    const moveThr = Math.floor(c.ZONE_R_MIN / 2);
    const moveThr2 = moveThr * moveThr;
    for (const p of frame.pts) {
      if (p.maj < c.T_PALM_LOW) continue;
      const tr = this.tracks.get(p.id);
      if (tr && (tr.edgeGesture || tr.ghost)) continue;
      let add = c.WEIGHT_ADD_BASE + p.maj * c.WEIGHT_ADD_PER_MAJ;
      if (add > c.WEIGHT_ADD_MAX) add = c.WEIGHT_ADD_MAX;
      let z = this.zones.get(p.id);
      if (z && z.w >= c.W_FRINGE) {
        const dx = p.x - z.x, dy = p.y - z.y;
        if (dx * dx + dy * dy > moveThr2) {
          this.zones.delete(p.id);
          const did = this.nextDetachedZoneId--;
          z.id = did;
          this.zones.set(did, z);
          z = null;
        }
      }
      if (!z) {
        z = { id: p.id, x: p.x, y: p.y, maj: p.maj, w: 0, lastMs: tMs };
        this.zones.set(p.id, z);
      }
      z.x = p.x; z.y = p.y; z.maj = p.maj; z.lastMs = tMs;
      z.w = Math.min(c.WEIGHT_MAX, z.w + add);
    }
    // 权重区上限 120，超出时淘汰权重最低项（与 C 实现一致）
    if (this.zones.size > 120) {
      const arr = [...this.zones.values()].sort((a, b) => a.w - b.w);
      while (this.zones.size > 120 && arr.length) {
        const victim = arr.shift();
        if (this.zones.get(victim.id) === victim) this.zones.delete(victim.id);
      }
    }

    let fieldActive = false;
    for (const z of this.zones.values()) {
      if (z.w >= c.W_FRINGE) { fieldActive = true; break; }
    }

    const out = [];
    const decisions = [];
    const primaryId = this.selectPrimary(frame.pts);
    const recentPen = this.lastPenEmitMs !== null &&
      (tMs - this.lastPenEmitMs) <= c.EDGE_PEN_RECENT_MS;
    let penEmittedThisFrame = false;
    for (const p of frame.pts) {
      const tr = this.tracks.get(p.id);
      const w = this.weightAt(p.x, p.y);
      let keep = true;
      let reason = 'no-palm';
      let pending = false;

      if (tr.ghost) {
        keep = false;
        reason = 'ghost';
      } else if (tr.edgeRejected && recentPen) {
        keep = false;
        reason = 'edge-rest';
      } else if (tr.edgeGesture) {
        keep = true;
        reason = 'edge-gesture';
        if (!tr.edgeConfirmed && recentPen) pending = true;
      } else if (this.palmMode) {
        if (tr.sticky && p.maj <= c.PEN_STICKY_MAX_MAJ) {
          keep = true;
          reason = 'pen';
        } else if (p.maj > c.T_PEN_MAX) {
          keep = false;
          reason = 'palm-area';
        } else if (w >= c.W_CORE) {
          keep = false;
          if (tr.emittedFrames === 0 && tr.frames <= c.PENDING_FRAMES) {
            tr.precursor = true;
            reason = 'palm-precursor';
          } else {
            reason = 'palm-core';
          }
        } else if (w >= c.W_FRINGE) {
          keep = false;
          reason = 'palm-fringe';
        } else {
          keep = true;
          reason = 'pen';
        }
        if (keep && c.EXCLUSIVE_PEN && primaryId !== null && p.id !== primaryId) {
          keep = false;
          reason = 'pen-exclusive';
        }
        if (!tr.sticky && !keep &&
            (reason === 'palm-area' || reason === 'palm-core' ||
             reason === 'palm-fringe' || reason === 'palm-precursor')) {
          tr.handoff = true;
          tr.hoPrevValid = false;
          tr.hoGoodSteps = 0;
        }
        if (keep && reason === 'pen' && tr.handoff) {
          const ho = this.applyHandoff(tr, p);
          if (ho.ghost) {
            keep = false;
            pending = false;
            reason = 'ghost';
          } else {
            pending = ho.pending;
          }
        }
        // 已输出非 sticky 轨迹出现大跳时转入交接等待
        if (keep && reason === 'pen' && !pending && !tr.sticky &&
            tr.emittedFrames > 0 && tr.lastOutValid) {
          const dx = p.x - tr.lastOutX, dy = p.y - tr.lastOutY;
          if (dx * dx + dy * dy > c.MAX_PEN_JUMP * c.MAX_PEN_JUMP) {
            tr.handoff = true;
            tr.hoPrevValid = true;
            tr.hoPrevX = p.x; tr.hoPrevY = p.y;
            tr.hoGoodSteps = 0;
            pending = true;
          }
        }
      } else {
        this.resetHandoff(tr);
        if (tr.precursor) {
          keep = false;
          reason = 'palm-precursor';
        } else if (w >= c.W_CORE) {
          keep = false;
          if (tr.emittedFrames === 0 && tr.frames <= c.PENDING_FRAMES) {
            tr.precursor = true;
            reason = 'palm-precursor';
          } else {
            reason = 'palm-core';
          }
        } else if (w >= c.W_FRINGE) {
          keep = false;
          reason = 'palm-fringe';
          if (tr.emittedFrames === 0 && tr.frames <= c.PENDING_FRAMES) {
            tr.precursor = true;
            reason = 'palm-precursor';
          }
        } else if (!fieldActive && tr.emittedFrames === 0 && p.maj > c.T_TAP_MAX &&
                   (tr.frames <= c.PENDING_FRAMES ||
                    (tr.frames <= c.PENDING_FRAMES + 2 &&
                     p.maj >= c.T_PALM_LOW - 1 && p.maj > tr.prevMaj))) {
          keep = true;
          pending = true;
          reason = 'pending';
        } else {
          keep = true;
          reason = 'no-palm';
        }
        // 非掌模式下余场不得打断已锁定笔迹
        if (!keep && !tr.ghost && tr.sticky && p.maj <= c.PEN_STICKY_MAX_MAJ) {
          keep = true;
          reason = 'pen';
        }
      }

      const withheld = keep && pending;
      const emitted = keep && !withheld;
      if (emitted) {
        tr.emittedFrames++;
        tr.emittedStreak++;
        tr.lastOutValid = true; tr.lastOutX = p.x; tr.lastOutY = p.y;
        if (!tr.edgeGesture && !tr.edgeRejected && !tr.ghost && p.maj <= c.T_PEN_MAX) {
          penEmittedThisFrame = true;
        }
      } else {
        tr.emittedStreak = 0;
      }
      if (!tr.sticky && !tr.edgeGesture && !tr.edgeRejected && !tr.ghost && emitted && w < c.W_FRINGE &&
          tr.emittedStreak >= c.STICKY_PEN_FRAMES) {
        tr.sticky = true;
      }
      // sticky 连续因 palm-area 被拒达标时撤销锁定并重进交接等待
      if (tr.sticky && !tr.edgeGesture) {
        if (!keep && reason === 'palm-area' && p.maj > c.PEN_STICKY_MAX_MAJ) {
          tr.palmAreaStreak++;
          if (c.STICKY_REVOKE_FRAMES > 0 && tr.palmAreaStreak >= c.STICKY_REVOKE_FRAMES) {
            tr.sticky = false;
            tr.palmAreaStreak = 0;
            tr.emittedStreak = 0;
            tr.handoff = true;
            tr.hoPrevValid = false;
            tr.hoGoodSteps = 0;
          }
        } else {
          tr.palmAreaStreak = 0;
        }
      }

      decisions.push({
        id: p.id, slot: p.slot, x: p.x, y: p.y, maj: p.maj,
        keep, reason, emitted, withheld,
        weight: w, sticky: tr.sticky, trackFrames: tr.frames,
        emittedFrames: tr.emittedFrames, majEma: tr.majEma,
        edgeGesture: tr.edgeGesture, ghost: tr.ghost,
      });
      if (emitted) out.push({ id: p.id, slot: p.slot, x: p.x, y: p.y, maj: p.maj });
    }

    if (penEmittedThisFrame) this.lastPenEmitMs = tMs;
    return { t, palmMode: this.palmMode, fieldActive, out, decisions };
  }
}

module.exports = { PalmFilter, DEFAULTS };
