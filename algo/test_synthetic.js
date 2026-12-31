// 完整模式过滤规则合成场景测试：node algo/test_synthetic.js
'use strict';
const { PalmFilter } = require('./palm_filter');

function frames(list) {
  // list 为帧序列：[{t, pts:[[id,slot,maj,x,y], ...]}]
  return list.map(o => ({
    t: o.t,
    pts: o.pts.map(a => ({ id: a[0], slot: a[1], maj: a[2], x: a[3], y: a[4] })),
  }));
}

function run(cf, list, opts) {
  const f = new PalmFilter(opts);
  const res = frames(list).map(fr => ({ t: fr.t, r: f.process(fr) }));
  return res;
}

let pass = 0, fail = 0;
function check(name, cond, info) {
  if (cond) { pass++; console.log('PASS ' + name); }
  else { fail++; console.log('FAIL ' + name + (info ? ' :: ' + info : '')); }
}

function emitted(res, k, id) {
  return res[k].r.out.some(p => p.id === id);
}

// 用例 1：缓慢/不规则落掌。掌突尺寸触点（maj=9，为 s2a..s2g 实测中最早出现的真实
// 手掌突起）先落屏，主掌点一帧后在附近落下；该掌突触点全程不得被放行。
{
  const list = [
    { t: 1.000, pts: [[10, 0, 9, 150000, 200000]] },
    { t: 1.007, pts: [[10, 0, 9, 150000, 200000], [11, 0, 80, 160000, 205000]] },
    { t: 1.014, pts: [[10, 0, 10, 150000, 200000], [11, 0, 120, 160000, 205000]] },
    { t: 1.021, pts: [[10, 0, 10, 150000, 200000], [11, 0, 130, 160000, 205000]] },
  ];
  const res = run(null, list);
  const leaked = list.some((_, k) => emitted(res, k, 10));
  check('protrusion-first not emitted', !leaked);
  check('palm main never emitted', !res.some(x => emitted(res, list.indexOf(x) < 0 ? 0 : 0, 11)) &&
    res.every((_, k) => !emitted(res, k, 11)));
}

// 用例 2：已有手掌在屏，笔落下：笔从首帧起立即放行（无暂扣延迟）。
{
  const list = [];
  for (let k = 0; k < 12; k++) list.push({ t: 2 + k * 0.007, pts: [[20, 0, 120, 50000, 220000]] });
  for (let k = 0; k < 8; k++) {
    list[4 + k].pts.push([21, 1, 5, 100000, 100000]);
  }
  const res = run(null, list);
  const penFirst = emitted(res, 4, 21);
  const allPen = [4,5,6,7,8,9,10,11].every(k => emitted(res, k, 21));
  check('pen-down immediate with palm present', penFirst && allPen);
  check('sticky pen locked after 4 frames', res[8].r.decisions.find(d => d.id === 21).sticky === true);
}

// 用例 3：书写过程。笔快速大幅移动；一旦锁定为笔，即使贴近手掌区域也不得被丢弃
// （不依赖距离与速度）。
{
  const list = [];
  for (let k = 0; k < 20; k++) list.push({ t: 3 + k * 0.007, pts: [[30, 0, 130, 40000, 240000]] });
  // 笔从远处起笔、快速移动（步长合理 <= 20000），随后贴近手掌区域
  const xs = [150000, 132000, 115000, 100000, 90000, 60000, 50000, 45000];
  xs.forEach((x, k) => {
    list[4 + k].pts.push([31, 1, 5, x, 240000]);
  });
  const res = run(null, list);
  const all = xs.map((_, k) => emitted(res, 4 + k, 31)).every(Boolean);
  check('sticky pen survives large jumps and passing palm', all);
}

// 用例 4：多簇手掌 + 手臂。两个相距较远的掌点；各簇附近的小杂点被抑制，
// 远处笔点仍立即放行。
{
  const list = [];
  for (let k = 0; k < 10; k++) {
    list.push({ t: 4 + k * 0.007, pts: [
      [40, 0, 150, 150000, 150000],
      [41, 1, 90, 60000, 280000],
      [42, 2, 7, 190000, 150000],   // 距第一簇 40000 单位的小触点
      [43, 3, 6, 30000, 50000],     // 远处的笔
    ]});
  }
  const res = run(null, list);
  check('small stray near big cluster suppressed', res.every((_, k) => !emitted(res, k, 42)));
  check('far pen kept immediately', res.every((_, k) => emitted(res, k, 43)));
}

// 用例 5：冷启动暂扣。明确的小触点（笔尖/手指轻点，maj <= T_TAP_MAX=8）自然立即放行；
// 疑似手掌突起尺寸的触点（maj > 8）暂扣 PENDING_FRAMES 帧。
{
  const list = [];
  for (let k = 0; k < 8; k++) list.push({ t: 5 + k * 0.007, pts: [[50, 0, 5, 120000, 120000]] });
  const res = run(null, list);
  check('small pen/finger emitted from frame 0', list.every((_, k) => emitted(res, k, 50)));
  check('small track reason is no-palm',
        res.every((_, k) => res[k].r.decisions.find(d => d.id === 50).reason === 'no-palm'));
}
{
  // 快速两帧手指轻点：两帧全部放行，保持真实点击时长
  const list = [];
  for (let k = 0; k < 2; k++) list.push({ t: 5.5 + k * 0.008, pts: [[51, 0, 6, 120000, 120000]] });
  const res = run(null, list);
  check('quick 2-frame finger tap fully emitted', list.every((_, k) => emitted(res, k, 51)));
}
{
  // 掌突尺寸的冷启动触点（maj=9 > T_TAP_MAX）仍需暂扣 2 帧
  const list = [];
  for (let k = 0; k < 8; k++) list.push({ t: 5.6 + k * 0.007, pts: [[52, 0, 9, 120000, 120000]] });
  const res = run(null, list);
  check('cold maj>T_TAP_MAX withholds first 2 frames', !emitted(res, 0, 52) && !emitted(res, 1, 52));
  check('cold maj>T_TAP_MAX flushes from frame 3 onward', [2,3,4,5,6,7].every(k => emitted(res, k, 52)));
  const dec0 = res[0].r.decisions.find(d => d.id === 52);
  check('withheld reason is pending', dec0.reason === 'pending' && dec0.withheld === true);
}

// 用例 6：先落笔、手掌随后在附近压下（笔已锁定）：笔继续正常输出，主掌点被抑制。
{
  const list = [];
  for (let k = 0; k < 25; k++) {
    const pts = [];
    // 笔在第 0 帧落下，随后轻微移动
    if (k >= 0) pts.push([60, 0, 5, 100000 + k * 200, 100000]);
    // 手掌从第 8 帧起压下（距笔约 35000 单位，处于边缘抑制区）
    if (k >= 8) pts.push([61, 1, 80, 100000, 135000]);
    list.push({ t: 6 + k * 0.007, pts });
  }
  const res = run(null, list);
  // 小尺寸笔（maj=5 <= T_TAP_MAX）从第 0 帧直接放行，无冷启动延迟
  check('pen keeps writing after palm collapses', list.every((_, k) => emitted(res, k, 60)));
  check('palm main never emitted', list.every((_, k) => !emitted(res, k, 61)));
}

// 用例 7：手掌抬起与衰减。手掌结束后权重逐渐衰减，远处的笔被放行。
{
  const list = [];
  for (let k = 0; k < 10; k++) list.push({ t: 7 + k * 0.007, pts: [[70, 0, 120, 60000, 200000]] });
  // 笔在远处（距掌心 50000 单位，需等权重衰减到边缘阈值以下；500ms 后起笔）
  for (let k = 0; k < 6; k++) list.push({ t: 7.5 + k * 0.007, pts: [[71, 0, 5, 110000, 200000]] });
  const res = run(null, list);
  const idx = 10;
  // 完全衰减后新笔冷启动 -> 再次暂扣 2 帧，从 idx+2 起放行
  check('pen far after decay emitted', [idx, idx+1, idx+2, idx+3, idx+4, idx+5].every(k => emitted(res, k, 71)));
}

// 用例 8：交接稳定。一条先呈手掌特征（大 maj）、随后变小但连续几帧大幅跳变的轨迹，
// 不得输出这些瞬态点；必须出现一次合理步长（<= MAX_PEN_STEP）的位移后才开始放行。
{
  const list = [];
  for (let k = 0; k < 8; k++) list.push({ t: 8 + k * 0.007, pts: [[80, 0, 120, 50000, 220000]] });
  // id 81：先为掌面大小，再于 A 处变小 -> 跳 30000 到 B -> 跳 30000 到 C -> 在 C 附近稳定
  list[1].pts.push([81, 1, 119, 50000, 220000]);
  list[2].pts.push([81, 1, 5, 100000, 100000]);
  list[3].pts.push([81, 1, 6, 130000, 100000]);
  list[4].pts.push([81, 1, 6, 160000, 100000]);
  list[5].pts.push([81, 1, 6, 163000, 100000]);
  list[6].pts.push([81, 1, 6, 164000, 100000]);
  list[7].pts.push([81, 1, 6, 164500, 100000]);
  const res = run(null, list);
  check('handoff transient points (frames 1..5) not emitted',
        !emitted(res, 1, 81) && !emitted(res, 2, 81) && !emitted(res, 3, 81) &&
        !emitted(res, 4, 81) && !emitted(res, 5, 81));
  check('handoff track emits after two consecutive stable steps',
        emitted(res, 6, 81) && emitted(res, 7, 81));
}

// 用例 9：主笔独占。掌模式下同时出现两条新的小轨迹（其中一条为手掌碎片），
// 仅掌权重更低、maj 更小的笔候选被放行。
{
  const list = [];
  for (let k = 0; k < 6; k++) list.push({ t: 9 + k * 0.007, pts: [[90, 0, 120, 50000, 220000]] });
  for (let k = 0; k < 4; k++) {
    list[1 + k].pts.push([92, 1, 5, 160000, 160000]);  // 笔
    list[1 + k].pts.push([91, 2, 9, 120000, 100000]);  // 手掌碎片
  }
  const res = run(null, list);
  check('primary pen emitted', [1,2,3,4].every(k => emitted(res, k, 92)));
  check('concurrent stray suppressed as pen-exclusive', [1,2,3,4].every(k => !emitted(res, k, 91)));
  const d = res[1].r.decisions.find(x => x.id === 91);
  check('stray drop reason pen-exclusive', d.reason === 'pen-exclusive');
}

// 用例 10：幽灵跳变门控。新的小轨迹若单帧发生不合理大跳（之后在远离上次输出点处
// “稳定”下来），不得把该轨迹继续当作笔输出，否则会形成横跨屏幕的漂移连线。
{
  const list = [];
  for (let k = 0; k < 8; k++) list.push({ t: 10 + k * 0.007, pts: [[100, 0, 120, 50000, 220000]] });
  list[1].pts.push([101, 1, 5, 150000, 100000]); // 首点立即放行
  list[2].pts.push([101, 1, 5, 190000, 140000]); // 约 56000 单位的不合理跳变 -> 不得放行
  list[3].pts.push([101, 1, 5, 193000, 142000]); // 虽步长变小，但距上次输出 > MAX_PEN_JUMP -> 幽灵
  list[4].pts.push([101, 1, 5, 194000, 143000]);
  const res = run(null, list);
  check('ghost first point emitted', emitted(res, 1, 101));
  check('ghost implausible jump not emitted', !emitted(res, 2, 101));
  check('ghost track suppressed after far resume', !emitted(res, 3, 101) && !emitted(res, 4, 101));
  check('ghost track marked with ghost reason',
        res[4].r.decisions.find(d => d.id === 101).reason === 'ghost');
}

// 用例 10b：非掌模式下仍残留手掌权重场时，已锁定笔轨迹不得被衰减中的余场打断。
{
  const list = [];
  // 弱掌点（maj=18 < T_PALM_HARD=20）持续在屏投下权重区但始终不进入掌模式；
  // 笔从场外远处起笔，先连续放行 4 帧锁定，再逐步滑入掌权重区。
  for (let k = 0; k < 22; k++) {
    list.push({ t: 10.5 + k * 0.008, pts: [
      [111, 0, 18, 100000, 100000],
      [112, 1, 5, 160000 - k * 2200, 100000],
    ]});
  }
  const res = run(null, list);
  const inField = res[21].r.decisions.find(d => d.id === 112);
  check('sticky pen not dropped by decaying field in non-palm mode',
        list.every((_, k) => emitted(res, k, 112)) && inField.reason === 'pen');
}

// 用例 11：未达强掌点阈值的掌面爬升：maj 13 -> 16 -> 18 -> 21。前几帧处于暂扣，
// 随后即使在非掌模式下，权重场（>= fringe）也必须抑制它，绝不能当作手指放行。
{
  const list = [
    { t: 11.000, pts: [[110, 0, 13, 90000, 200000]] },
    { t: 11.007, pts: [[110, 0, 13, 90000, 200000]] },
    { t: 11.014, pts: [[110, 0, 16, 90000, 200000]] },
    { t: 11.021, pts: [[110, 0, 18, 90000, 200000]] },
    { t: 11.028, pts: [[110, 0, 22, 90000, 200000]] },
  ];
  const res = run(null, list);
  check('palm ramp never emitted as no-palm finger', list.every((_, k) => !emitted(res, k, 110)));
}

// 用例 12：屏幕边缘系统手势快路径（完整规则）。
// 用户从屏幕边缘下滑状态栏/上滑回桌面时，首帧触点 maj 通常 > T_TAP_MAX，旧逻辑会
// 被冷启动暂扣或在掌模式下按面积丢弃，导致首帧 DOWN 丢失、手势识别失败。
const EDGE_OPTS = { EDGE_BAND: 8000, EDGE_MAX_MAJ: 19, EDGE_X_MAX: 213599, EDGE_Y_MAX: 319999 };
{
  const list = [];
  for (let k = 0; k < 8; k++) {
    list.push({ t: 12 + k * 0.008, pts: [[120, 0, 12, 100000, 2000 + k * 12000]] });
  }
  // 默认（未开启快路径）：首帧被冷启动暂扣
  const offRes = run(null, list);
  check('edge swipe with edge fast-path disabled withholds frame 0',
        !emitted(offRes, 0, 120));
  // 开启快路径：从首帧起全部立即放行，且原因码为 edge-gesture
  const onRes = run(null, list, EDGE_OPTS);
  check('edge swipe emitted from frame 0 with edge fast-path',
        list.every((_, k) => emitted(onRes, k, 120)));
  check('edge swipe reason is edge-gesture',
        onRes.every((_, k) => onRes[k].r.decisions.find(d => d.id === 120).reason === 'edge-gesture'));
  check('edge swipe never becomes sticky pen',
        onRes.every((_, k) => onRes[k].r.decisions.find(d => d.id === 120).sticky === false));
}
{
  // 掌面仍在屏上（palm_mode 为真）时边缘滑动：maj=12 > T_PEN_MAX，旧逻辑会按 palm-area 丢弃；
  // 快路径应识别孤立边缘轨迹并全程放行，同时不影响掌点抑制。
  const list = [];
  for (let k = 0; k < 10; k++) {
    const pts = [[122, 0, 120, 50000, 150000]];
    if (k >= 1) pts.push([121, 1, 12, 212000 - (k - 1) * 9000, 300000]);
    list.push({ t: 12.5 + k * 0.008, pts });
  }
  const res = run(null, list, EDGE_OPTS);
  check('edge gesture with palm present emitted every frame',
        list.every((_, k) => k === 0 || emitted(res, k, 121)));
  check('edge gesture with palm present gets edge-gesture reason',
        res[3].r.decisions.find(d => d.id === 121).reason === 'edge-gesture');
  check('palm point still suppressed while edge gesture active',
        list.every((_, k) => !emitted(res, k, 122)));
}
{
  // 非候选：掌面大小触点（maj > EDGE_MAX_MAJ）即使孤立且贴边也不授予手势身份。
  const list = [];
  for (let k = 0; k < 6; k++) list.push({ t: 13 + k * 0.008, pts: [[123, 0, 25, 100000, 2000 + k * 4000]] });
  const res = run(null, list, EDGE_OPTS);
  check('palm-sized edge point not treated as edge gesture',
        res.every((_, k) => !emitted(res, k, 123)));
  check('palm-sized edge point reason palm-area',
        res[0].r.decisions.find(d => d.id === 123).reason === 'palm-area');
}
{
  // 非候选：边缘同时出现两个小触点（非单指手势）不授予身份，仍走原冷启动暂扣逻辑。
  const list = [
    { t: 13.5, pts: [[124, 0, 12, 100000, 2000], [125, 1, 12, 100000, 317000]] },
    { t: 13.508, pts: [[124, 0, 12, 100000, 14000], [125, 1, 12, 103000, 305000]] },
    { t: 13.516, pts: [[124, 0, 12, 100000, 26000], [125, 1, 12, 106000, 293000]] },
  ];
  const res = run(null, list, EDGE_OPTS);
  check('two simultaneous edge points are not edge gestures',
        !emitted(res, 0, 124) && !emitted(res, 0, 125) &&
        res[0].r.decisions.every(d => d.reason === 'pending' || d.reason === 'no-palm'));
}
{
  // 边缘手势滑入掌场内部仍保持候选身份（滑动中途不得被掌权重场吞掉）。
  const list = [];
  for (let k = 0; k < 14; k++) {
    const pts = [[127, 0, 120, 50000, 150000]];
    if (k >= 1) pts.push([126, 1, 6, 3000 + (k - 1) * 4000, 150000]);
    list.push({ t: 14 + k * 0.008, pts });
  }
  const res = run(null, list, EDGE_OPTS);
  check('edge gesture persists after entering palm weight field',
        list.every((_, k) => k === 0 || emitted(res, k, 126)));
  check('edge gesture not suppressed inside palm core',
        res[13].r.decisions.find(d => d.id === 126).reason === 'edge-gesture');
}

// 用例 13：主笔仲裁以掌权重 w 为主。掌缘碎片先到并放行 1 帧，10ms 后 w=0 的真笔出现，
// 真笔应从首帧起持续成为主笔；碎片不能被继续放行、也不能晋升 sticky。
{
  const list = [];
  // 先让手掌权重场稳定（maj=80 的掌点持续投放权重）。
  for (let k = 0; k < 10; k++) {
    const pts = [[900, 0, 80, 50000, 220000]];
    if (k >= 4) pts.push([933, 1, 7, 88000, 220000]); // 掌缘碎片：w≈40（<W_FRINGE）
    if (k >= 5) pts.push([934, 2, 3, 150000, 220000]); // 真笔：w=0，比碎片晚 1 帧出现
    list.push({ t: 13 + k * 0.008, pts });
  }
  const res = run(null, list);
  check('near-palm stray emitted only before real pen arrives',
        emitted(res, 4, 933) &&
        !res.slice(5).some((_, i) => emitted(res, 5 + i, 933)));
  check('real pen (w=0) emitted every frame after appearing',
        [5, 6, 7, 8, 9].every(k => emitted(res, k, 934)));
  check('near-palm stray never promoted sticky',
        res.every((_, k) => k < 4 || !res[k].r.decisions.find(d => d.id === 933).sticky));
  const strayD = res[5].r.decisions.find(d => d.id === 933);
  check('near-palm stray loses primary arbitration as pen-exclusive',
        strayD.reason === 'pen-exclusive' && strayD.emitted === false);
}

// 用例 13b：连续放行信任折扣保护带少量掌权重（w≈20）的真笔，不被新出现的 w=0 碎片顶掉。
{
  const list = [];
  for (let k = 0; k < 10; k++) {
    const pts = [[910, 0, 80, 50000, 220000]];
    if (k >= 4) pts.push([935, 1, 5, 88400, 220000]);        // 真笔：w≈20，持续放行
    if (k >= 9) pts.push([936, 2, 4, 160000, 220000]);       // 后出现的 w=0 新碎片
    list.push({ t: 13.5 + k * 0.008, pts });
  }
  const res = run(null, list);
  const penAll = [4,5,6,7,8,9].every(k => emitted(res, k, 935));
  const fragDropped = res[9].r.decisions.find(d => d.id === 936);
  check('trusted pen with small palm weight keeps primary over fresh w=0 stray',
        penAll && fragDropped.emitted === false && fragDropped.reason === 'pen-exclusive');
}

// 用例 14：sticky 晋升要求连续放行 5 帧（默认），且连续 3 帧因 palm-area 被丢弃后撤销。
{
  const list = [];
  for (let k = 0; k < 12; k++) {
    const pts = [[920, 0, 80, 50000, 220000]];
    if (k >= 1) {
      const maj = k >= 8 && k <= 10 ? 25 : 5; // 第 8..10 帧突然变成掌面面积
      pts.push([921, 1, maj, 160000, 220000]);
    }
    list.push({ t: 14.5 + k * 0.008, pts });
  }
  const res = run(null, list);
  const stickyAt = [];
  for (let k = 0; k < list.length; k++) {
    const d = res[k].r.decisions.find(x => x.id === 921);
    if (d && d.sticky) stickyAt.push(k);
  }
  // 轨迹从第 1 帧开始放行：第 5 帧（累计连续 5 帧）首次 sticky。
  check('sticky promotion requires 5 consecutive emitted frames',
        res[4].r.decisions.find(d => d.id === 921).sticky === false &&
        res[5].r.decisions.find(d => d.id === 921).sticky === true &&
        stickyAt.length > 0 && stickyAt[0] === 5);
  // 第 8..10 帧 maj=25 连续 palm-area 丢弃，第 10 帧处理完成时 sticky 被撤销。
  const revokeD = res[10].r.decisions.find(d => d.id === 921);
  check('sticky revoked after 3 consecutive palm-area drops',
        revokeD.reason === 'palm-area' && revokeD.sticky === false && revokeD.ghost === false);
  // 撤销后第 11 帧 maj 回到笔尖大小：自身残留权重场仍会拦截，不能立即输出；
  // 待权重衰减后还需重新经过交接稳定确认。
  const afterD = res[11].r.decisions.find(d => d.id === 921);
  check('revoked sticky cannot emit immediately again',
        afterD.emitted === false && afterD.withheld === false && afterD.sticky === false);
}

// 用例 15：真实跨屏漂移仍被 ghost 兜底拦住（已输出过 -> 远距复活 -> 两步稳定后判幽灵）。
// 自带用例 10 已覆盖已输出轨迹的大跳；此处补充“之前从未输出过、飞行中步长始终很大”
// 的轨迹不会通过两次小步确认，因此不会漏出。
{
  const list = [];
  for (let k = 0; k < 8; k++) list.push({ t: 15 + k * 0.008, pts: [[950, 0, 120, 50000, 220000]] });
  // 轨迹 id951 先呈掌面特征，随后变小并每帧 30k 持续跨屏飞行。
  list[1].pts.push([951, 1, 30, 100000, 100000]);
  const xs = [60000, 30000, 5000, 130000, 160000];
  xs.forEach((x, i) => list[2 + i].pts.push([951, 1, 4, x, 100000]));
  const res = run(null, list);
  check('fast cross-screen flying track never passes two-step handoff',
        res.slice(2).every((_, i) => !emitted(res, 2 + i, 951)));
}

// 用例 16：P1-5 边缘候选确认——近期有笔迹输出时，静止搭边（小拇指/指关节）不再获得
// 整条轨迹豁免：先暂扣，确认窗口内无向内位移则判 edge-rejected，后续按 edge-rest 抑制。
{
  const list = [];
  // 先建立笔迹活动（k=0..3），然后抬笔；k=4 起只剩静止贴右边缘的 maj=9 触点。
  for (let k = 0; k < 12; k++) {
    const pts = [];
    if (k <= 3) pts.push([200, 0, 4, 120000 + k * 1000, 150000]);
    if (k >= 4) pts.push([201, 1, 9, 211000, 160000]);
    list.push({ t: 16 + k * 0.008, pts });
  }
  const res = run(null, list, EDGE_OPTS);
  const d201 = k => res[k].r.decisions.find(d => d.id === 201);
  check('static edge companion withheld after pen activity',
        [4, 5, 6, 7].every(k => d201(k) && d201(k).withheld === true &&
                               d201(k).reason === 'edge-gesture' && d201(k).emitted === false));
  check('static edge companion rejected as edge-rest after confirm window',
        [8, 9, 10, 11].every(k => d201(k) && d201(k).emitted === false &&
                                 d201(k).withheld === false && d201(k).reason === 'edge-rest'));
  check('static edge companion never emitted', list.every((_, k) => !emitted(res, k, 201)));
}
// 用例 17：写中真正的边缘手势向内滑动：暂扣等待向内位移达标后确认并全程放行。
{
  const list = [];
  const xs = [212000, 212000, 210800, 209000, 206000]; // 第 3 帧起向内 >= 1200
  for (let k = 0; k < 10; k++) {
    const pts = [];
    if (k <= 3) pts.push([210, 0, 4, 120000 + k * 1000, 150000]);
    if (k >= 4) {
      const i = Math.min(k - 4, xs.length - 1);
      pts.push([211, 1, 9, xs[i], 150000]);
    }
    list.push({ t: 17 + k * 0.008, pts });
  }
  const res = run(null, list, EDGE_OPTS);
  const d211 = k => res[k].r.decisions.find(d => d.id === 211);
  check('inward edge swipe withheld before confirmation',
        [4, 5].every(k => d211(k) && d211(k).withheld === true && d211(k).emitted === false));
  check('inward edge swipe confirmed once inward distance reached',
        [6, 7, 8, 9].every(k => d211(k) && d211(k).emitted === true &&
                               d211(k).reason === 'edge-gesture'));
}
// 用例 18：边缘候选确认期间 maj 持续膨胀超过上限 -> 立即撤销并按 edge-rest 抑制。
{
  const list = [];
  for (let k = 0; k < 8; k++) {
    const pts = [];
    if (k <= 2) pts.push([220, 0, 4, 120000 + k * 1000, 150000]);
    if (k >= 3) {
      const maj = k === 3 ? 9 : (k === 4 ? 25 : 12);
      pts.push([221, 1, maj, 100000, 316000]);
    }
    list.push({ t: 18 + k * 0.008, pts });
  }
  const res = run(null, list, EDGE_OPTS);
  const d221 = k => res[k].r.decisions.find(d => d.id === 221);
  check('edge candidate with enlarging maj rejected',
        d221(4) && d221(4).emitted === false && d221(4).reason === 'edge-rest');
  check('rejected enlarging edge point never emitted later',
        [4, 5, 6, 7].every(k => !emitted(res, k, 221)));
}

// 用例 19：停笔约 900ms 后的边缘搭掌（模拟字间停顿后小鱼际先贴边落下再起笔）：
// 仍在 edge_pen_recent_ms(2000ms) 窗口内，前 4 帧暂扣，未达向内位移后按 edge-rest 拦截。
{
  const list = [];
  for (let k = 0; k < 4; k++) {
    list.push({ t: 19 + k * 0.008, pts: [[230, 0, 4, 86000 + k * 800, 87000]] });
  }
  const palmSeq = [
    [5, 83350, 4060], [5, 83270, 3740], [7, 83220, 3530], [7, 83230, 3560],
    [8, 83250, 4180], [12, 83440, 5400], [14, 83650, 6730], [16, 83990, 8160],
  ];
  palmSeq.forEach(([maj, x, y], i) => {
    list.push({ t: 19.900 + i * 0.008, pts: [[231, 0, maj, x, y]] });
  });
  const res = run(null, list, EDGE_OPTS);
  const d231 = i => res[4 + i].r.decisions.find(d => d.id === 231);
  check('edge palm after ~900ms pen pause withheld then dropped as edge-rest',
        [0, 1, 2, 3].every(i => d231(i).withheld === true && d231(i).emitted === false) &&
        [4, 5, 6, 7].every(i => d231(i).emitted === false && d231(i).reason === 'edge-rest'));
}

// 用例 20：写字间隙（~900ms）正常边缘向内侧滑：暂扣至向内位移 >= 1000 后确认放行；
// 停笔超过 2000ms 后侧滑恢复首帧零延迟放行。
{
  const list = [];
  for (let k = 0; k < 4; k++) {
    list.push({ t: 20 + k * 0.008, pts: [[240, 0, 4, 86000 + k * 800, 87000]] });
  }
  const swipe1 = [
    [10, 100000, 2000], [10, 100000, 3800], [10, 100000, 7200], [10, 100000, 12000],
  ];
  swipe1.forEach(([maj, x, y], i) => {
    list.push({ t: 20.900 + i * 0.008, pts: [[241, 0, maj, x, y]] });
  });
  const swipe2 = [
    [10, 100000, 2000], [10, 100000, 6000], [10, 100000, 12000],
  ];
  swipe2.forEach(([maj, x, y], i) => {
    list.push({ t: 23.200 + i * 0.008, pts: [[242, 0, maj, x, y]] });
  });
  const res = run(null, list, EDGE_OPTS);
  check('inward edge swipe during ~900ms writing pause confirmed on inward move',
        !emitted(res, 4, 241) && [5, 6, 7].every(k => emitted(res, k, 241)));
  check('edge swipe after >2000ms idle emitted from frame 0',
        [8, 9, 10].every(k => emitted(res, k, 242)));
}

// 用例 21：非边缘带缓升落掌（12 -> 14 -> 15 -> 17 -> 20）：第 3 帧 maj=15 仍在膨胀，
// 冷启动 pending 延长观察，避免第 3 帧漏出误点。
{
  const list = [
    { t: 21.000, pts: [[250, 0, 12, 90990, 8300]] },
    { t: 21.008, pts: [[250, 0, 14, 90790, 8480]] },
    { t: 21.016, pts: [[250, 0, 15, 91110, 8830]] },
    { t: 21.024, pts: [[250, 0, 17, 91490, 9280]] },
    { t: 21.032, pts: [[250, 0, 20, 91870, 9760]] },
  ];
  const res = run(null, list, EDGE_OPTS);
  check('slow-ramp palm 12->14->15->17->20 never emitted',
        list.every((_, k) => !emitted(res, k, 250)));
  check('slow-ramp palm frame 3 stays pending before palm-fringe drop',
        res[2].r.decisions[0].reason === 'pending' && res[2].r.decisions[0].withheld === true &&
        res[3].r.decisions[0].reason === 'palm-fringe');
}

console.log(`\n${pass} passed, ${fail} failed`);
process.exit(fail ? 1 : 0);
