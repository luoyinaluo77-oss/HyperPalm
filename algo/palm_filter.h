/*
 * palm_filter.h - 完整模式（full）防误触过滤状态机接口。
 *
 * 纯 C99 实现，无 I/O 与动态内存分配；行为与 algo/palm_filter.js 对齐。
 * 结合手掌权重场、冷启动暂扣与笔迹锁定过滤掌压误触，并预留可选外部仲裁钩子。
 */
#ifndef PALM_FILTER_H
#define PALM_FILTER_H

#include <stdint.h>
#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

#define PF_MAX_POINTS 16
#define PF_MAX_TRACKS 16
#define PF_MAX_ZONES  128

/* 单个多点触控槽位的原始输入，坐标与 maj 使用输入设备原始量纲。 */
typedef struct {
    int32_t id;     /* ABS_MT_TRACKING_ID */
    int32_t slot;   /* ABS_MT_SLOT */
    int32_t x;      /* ABS_MT_POSITION_X */
    int32_t y;      /* ABS_MT_POSITION_Y */
    int32_t maj;    /* ABS_MT_TOUCH_MAJOR */
} pf_point;

typedef enum {
    PF_VERDICT_KEEP = 0,
    PF_VERDICT_DROP = 1,
} pf_verdict;

/* 判定原因码，仅用于日志与离线分析。 */
typedef enum {
    PF_REASON_NONE = 0,
    PF_REASON_NO_PALM,        /* 非掌模式直接放行 */
    PF_REASON_PEN,            /* 掌模式下判为笔候选并放行 */
    PF_REASON_PALM_AREA,      /* maj > t_pen_max，按掌面积丢弃 */
    PF_REASON_PALM_FRINGE,    /* 落入权重场边缘区 */
    PF_REASON_PALM_CORE,      /* 落入权重场核心区 */
    PF_REASON_PALM_PRECURSOR, /* 暂扣轨迹被后续掌证据追认为掌前驱 */
    PF_REASON_PENDING,        /* 冷启动暂扣观察中 */
    PF_REASON_PEN_EXCLUSIVE,  /* 主笔独占模式下被抑制的非主笔候选 */
    PF_REASON_ARBITER,        /* 由外部仲裁回调改写 */
    PF_REASON_CASUAL_PALM,    /* casual 模式：确认掌点 */
    PF_REASON_CASUAL_GUARD,   /* casual 模式：掌保护区内触点 */
    PF_REASON_EDGE_GESTURE,   /* 边缘单指系统手势，整条轨迹放行 */
    PF_REASON_GHOST,          /* 已输出轨迹远距离跳变复活，整条丢弃 */
    PF_REASON_EDGE_REST,      /* 未通过位移确认的边缘搭边触点 */
    PF_REASON_CASUAL_HOLD,    /* casual 模式：歧义带首帧暂扣观察 */
} pf_reason;

/* 单点判定特征快照，供日志与外部仲裁使用。 */
typedef struct {
    int32_t palm_mode;
    int32_t field_active;
    int32_t palm_main_maj;          /* 本帧活跃点中的最大 maj */
    int32_t maj_ratio_permille;     /* 当前 maj 占 palm_main_maj 的千分比 */
    int32_t palm_weight;            /* 当前位置采样到的掌权重（0..weight_max） */
    int32_t track_age_frames;
    int32_t emitted_frames;
    int32_t maj_ema;
    int32_t sticky;
    int32_t edge_gesture;
    int32_t ghost;
} pf_features;

/* 可选外部仲裁回调：返回 -1 弃权、0 丢弃、1 保留。
 * 强掌面积丢弃与 ghost 轨迹不会进入此回调。 */
typedef int (*pf_arbiter_fn)(const pf_point *pt, const pf_features *feat,
                            pf_verdict provisional, void *user_data);

/* 过滤参数配置，默认值见 pf_config_default()。距离类参数均采用原始坐标单位。 */
typedef struct {
    int32_t t_palm_hard;            /* 触发/刷新掌模式的 maj 下限，默认 20 */
    int32_t t_palm_low;             /* 投放权重区的 maj 下限，默认 16 */
    int32_t t_pen_max;              /* 掌模式下普通笔候选的 maj 上限，默认 10 */
    int32_t t_tap_max;              /* 冷启动时超过该值才进入暂扣，默认 8 */

    /* 权重区半径：clamp(zone_r_min + zone_r_per_maj * maj, zone_r_min, zone_r_max) */
    int32_t zone_r_min;             /* 默认 26000 */
    int32_t zone_r_per_maj;         /* 默认 160 */
    int32_t zone_r_max;             /* 默认 65000 */

    /* 手掌权重场 */
    int32_t weight_max;             /* 默认 1000 */
    int64_t weight_decay_ms;        /* 线性衰减时长，默认 300ms */
    int32_t weight_add_base;        /* 默认 200 */
    int32_t weight_add_per_maj;     /* 默认 2 */
    int32_t weight_add_max;         /* 默认 500 */
    int32_t w_fringe;               /* 边缘抑制阈值，默认 100 */
    int32_t w_core;                 /* 核心掌证据阈值，默认 500 */

    int64_t palm_hold_ms;           /* 掌模式保持时长，默认 400ms */
    int32_t sticky_pen_frames;      /* 连续低权重放行达该帧数后晋升 sticky，默认 5 */
    int32_t pending_frames;         /* 冷启动暂扣帧数，默认 2 */
    int32_t exclusive_pen;          /* 1=掌模式下每帧仅放行一条主笔，默认 1 */
    int32_t pen_sticky_max_maj;     /* sticky 轨迹允许的 maj 上限，须小于 t_palm_hard，默认 19 */
    int32_t max_pen_step;           /* 交接确认允许的单帧步长，默认 12000 */
    int32_t max_pen_jump;           /* 已输出轨迹跳变判定阈值，超过则进交接/ghost，默认 20000 */

    /* 主笔仲裁折扣：连续放行达到 min_streak 后，比较权重时减免 primary_credit，防止新碎片抢占。 */
    int32_t primary_credit;             /* 默认 25，0 表示关闭 */
    int32_t primary_credit_min_streak;  /* 默认 2 */

    int32_t handoff_confirm_steps;  /* 交接确认所需连续小步数，默认 2 */
    int32_t sticky_revoke_frames;   /* sticky 连续因 palm-area 丢弃达该帧数后撤销，默认 3，0=不撤销 */

    /* 边缘系统手势快路径：edge_band=0 时关闭（库默认关闭，由上层按屏幕能力配置）。 */
    int32_t edge_band;
    int32_t edge_max_maj;           /* 须小于 t_palm_hard，默认 19 */
    int32_t edge_x_max;             /* 输入设备 X 轴最大值 */
    int32_t edge_y_max;             /* 输入设备 Y 轴最大值 */
    int32_t edge_confirm_dist;      /* 确认手势所需最小向内位移，默认 1000 */
    int32_t edge_confirm_frames;    /* 确认窗口帧数，超时撤销为 edge-rest，默认 4 */
    int32_t edge_pen_recent_ms;     /* 近期笔迹判定窗口，默认 2000ms */

    pf_arbiter_fn arbiter;
    void *arbiter_user_data;
} pf_config;

/* 单条轨迹运行态 */
typedef struct {
    int32_t id;
    int32_t frames;
    int32_t emitted_frames;         /* 累计放行帧数，用于 ghost 判定 */
    int32_t emitted_streak;         /* 连续放行帧数，断帧即清零，用于信任折扣与 sticky 晋升 */
    int32_t palm_area_streak;       /* sticky 连续因 palm-area 被拒帧数 */
    int32_t sticky;
    int32_t precursor;
    int32_t handoff;                /* 由掌转笔或大跳变后的待确认态 */
    int32_t ho_prev_valid;
    int32_t ho_prev_x, ho_prev_y;
    int32_t ho_good_steps;
    int32_t last_out_valid;
    int32_t last_out_x, last_out_y; /* 最近一次放行坐标，用于跳变门控 */
    int64_t last_ms;
    int32_t x, y, maj;
    int32_t prev_maj;
    int32_t maj_ema;
    int32_t edge_gesture;
    int32_t edge_confirmed;
    int32_t edge_rejected;
    int32_t edge_start_x, edge_start_y;
    int32_t ghost;
    int32_t seen;
} pf_track;

typedef struct {
    int32_t id;
    int32_t x, y, maj;
    int32_t w;
    int64_t last_ms;
} pf_zone;

typedef struct {
    pf_config cfg;
    pf_track tracks[PF_MAX_TRACKS];
    int32_t n_tracks;
    pf_zone zones[PF_MAX_ZONES];
    int32_t n_zones;
    int32_t palm_mode;
    int64_t last_strong_ms;
    int32_t has_strong;
    int64_t prev_ms;
    int32_t has_prev;
    int64_t last_pen_emit_ms;       /* 最近一次普通笔/指轨迹放行时间 */
    int32_t has_pen_emit;
    uint64_t frame_seq;
} pf_ctx;

typedef struct {
    pf_point pt;
    pf_verdict verdict;
    pf_reason reason;
    int32_t emitted;
    int32_t withheld;
    pf_features feat;
} pf_decision;

typedef struct {
    int32_t palm_mode;
    int32_t field_active;
    pf_point out[PF_MAX_POINTS];
    int32_t n_out;
    pf_decision decisions[PF_MAX_POINTS];
    int32_t n_decisions;
} pf_result;

void pf_config_default(pf_config *cfg);
void pf_init(pf_ctx *ctx, const pf_config *cfg);

/* 处理一帧触点，返回 0 表示成功，非 0 表示参数无效。 */
int pf_frame(pf_ctx *ctx, int64_t t_ms, const pf_point *pts, int n_pts,
             pf_result *res);

const char *pf_reason_str(pf_reason r);

/* 判断触点是否满足边缘系统手势候选条件（full 与 casual 共用）：
 * 起点落在 edge_band 内、maj <= edge_max_maj，且同帧无其他非掌小触点。 */
bool pf_edge_candidate_eligible(const pf_config *cfg, const pf_point *p,
                                const pf_point *pts, int n_pts);

#ifdef __cplusplus
}
#endif
#endif /* PALM_FILTER_H */
/*个人主页：space.bilibili.com/514990173
*/
