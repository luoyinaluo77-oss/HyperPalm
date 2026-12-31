/*
 * palm_filter_casual.h - 宽松模式（casual）防误触过滤接口。
 *
 * 面向日常操作、游戏与非书写应用：仅拦截确认大掌点及其邻近保护区，
 * 保留指肚与拇指正常触控。配置与状态机同 full 模式完全隔离，仅共用
 * palm_filter.h 中的输入/结果数据结构与原因码。
 */
#ifndef PALM_FILTER_CASUAL_H
#define PALM_FILTER_CASUAL_H

#include "palm_filter.h"

#ifdef __cplusplus
extern "C" {
#endif

#define PF_CASUAL_MAX_TRACKS 16

/* 宽松模式配置，默认值见 pf_casual_config_default()。 */
typedef struct {
    int32_t hold_maj;        /* 歧义带下限，[hold_maj, palm_maj) 暂扣观察，默认 16 */
    int32_t palm_maj;        /* 判掌下限，默认 46 */
    int32_t hold_frames;     /* 歧义带观察帧数，默认 3 */
    int32_t guard_ms;        /* 保护区存活时长，默认 300ms */
    int32_t guard_r_min;     /* 保护区基础半径下限，默认 26000 */
    int32_t guard_r_per_maj; /* 每单位 maj 半径增量，默认 160 */
    int32_t guard_r_max;     /* 保护区基础半径上限，默认 65000 */
    int32_t guard_pct;       /* 保护区半径缩放百分比，默认 40 */
    int32_t edge_band;       /* 边缘手势带宽，0=关闭 */
    int32_t edge_max_maj;    /* 边缘手势最大 maj，默认 19 */
    int32_t edge_x_max;      /* 输入设备 X 轴最大值 */
    int32_t edge_y_max;      /* 输入设备 Y 轴最大值 */
} pf_casual_config;

/* 手掌保护区，仅由确认掌点投放。 */
typedef struct {
    int32_t id;
    int32_t x, y, maj;
    int64_t last_ms;
} pf_casual_zone;

typedef struct {
    int32_t id;
    int32_t state;
    int32_t frames;
    int32_t seen;
} pf_casual_track;

typedef struct {
    pf_casual_config cfg;
    pf_casual_zone zones[PF_MAX_ZONES];
    int32_t n_zones;
    int32_t edge_ids[PF_MAX_POINTS];
    int32_t n_edge_ids;
    int32_t prev_ids[PF_MAX_POINTS];
    int32_t n_prev_ids;
    pf_casual_track tracks[PF_CASUAL_MAX_TRACKS];
    int32_t n_tracks;
} pf_casual_ctx;

void pf_casual_config_default(pf_casual_config *cfg);
void pf_casual_init(pf_casual_ctx *ctx, const pf_casual_config *cfg);

/* 处理一帧触点，返回 0 表示成功，非 0 表示参数无效。 */
int pf_casual_frame(pf_casual_ctx *ctx, int64_t t_ms,
                    const pf_point *pts, int n_pts, pf_result *res);

#ifdef __cplusplus
}
#endif
#endif /* PALM_FILTER_CASUAL_H */
