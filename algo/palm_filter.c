/*
 * palm_filter.c - 完整模式（full）防误触过滤状态机实现。
 *
 * 纯 C99 固定数组与整数运算，无动态内存分配；与 algo/palm_filter.js 行为等价。
 */
#include "palm_filter.h"
#include <string.h>

void pf_config_default(pf_config *cfg)
{
    memset(cfg, 0, sizeof(*cfg));
    cfg->t_palm_hard = 20;
    cfg->t_palm_low = 16;
    cfg->t_pen_max = 10;
    cfg->t_tap_max = 8;
    cfg->zone_r_min = 26000;
    cfg->zone_r_per_maj = 160;
    cfg->zone_r_max = 65000;
    cfg->weight_max = 1000;
    cfg->weight_decay_ms = 300;
    cfg->weight_add_base = 200;
    cfg->weight_add_per_maj = 2;
    cfg->weight_add_max = 500;
    cfg->w_fringe = 100;
    cfg->w_core = 500;
    cfg->palm_hold_ms = 400;
    cfg->sticky_pen_frames = 5;
    cfg->pending_frames = 2;
    cfg->exclusive_pen = 1;
    cfg->pen_sticky_max_maj = 19;
    cfg->max_pen_step = 12000;
    cfg->max_pen_jump = 20000;
    cfg->primary_credit = 25;
    cfg->primary_credit_min_streak = 2;
    cfg->handoff_confirm_steps = 2;
    cfg->sticky_revoke_frames = 3;
    cfg->edge_band = 0;
    cfg->edge_max_maj = 19;
    cfg->edge_x_max = 0;
    cfg->edge_y_max = 0;
    cfg->edge_confirm_dist = 1000;
    cfg->edge_confirm_frames = 4;
    cfg->edge_pen_recent_ms = 2000;
    cfg->arbiter = NULL;
    cfg->arbiter_user_data = NULL;
}

void pf_init(pf_ctx *ctx, const pf_config *cfg)
{
    memset(ctx, 0, sizeof(*ctx));
    if (cfg) ctx->cfg = *cfg;
    else pf_config_default(&ctx->cfg);
    ctx->last_strong_ms = 0;
    ctx->has_strong = 0;
    ctx->palm_mode = 0;
    ctx->prev_ms = 0;
    ctx->has_prev = 0;
    ctx->last_pen_emit_ms = 0;
    ctx->has_pen_emit = 0;
}

static pf_track *find_track(pf_ctx *ctx, int32_t id)
{
    for (int i = 0; i < ctx->n_tracks; i++)
        if (ctx->tracks[i].id == id) return &ctx->tracks[i];
    return NULL;
}

static pf_track *alloc_track(pf_ctx *ctx, int32_t id)
{
    if (ctx->n_tracks >= PF_MAX_TRACKS) return NULL;
    pf_track *tr = &ctx->tracks[ctx->n_tracks++];
    memset(tr, 0, sizeof(*tr));
    tr->id = id;
    return tr;
}

static void prune_tracks(pf_ctx *ctx)
{
    int w = 0;
    for (int i = 0; i < ctx->n_tracks; i++) {
        if (ctx->tracks[i].seen) {
            if (w != i) ctx->tracks[w] = ctx->tracks[i];
            w++;
        }
    }
    ctx->n_tracks = w;
}

/* 权重区上限 120，超出时淘汰权重最低项（与 JS 实现一致）。 */
static void evict_zones(pf_ctx *ctx)
{
    while (ctx->n_zones > 120) {
        int best = 0;
        for (int i = 1; i < ctx->n_zones; i++)
            if (ctx->zones[i].w < ctx->zones[best].w) best = i;
        ctx->zones[best] = ctx->zones[ctx->n_zones - 1];
        ctx->n_zones--;
    }
}

static pf_zone *upsert_zone(pf_ctx *ctx, int32_t id)
{
    for (int i = 0; i < ctx->n_zones; i++)
        if (ctx->zones[i].id == id) return &ctx->zones[i];
    if (ctx->n_zones >= PF_MAX_ZONES) {
        int best = 0;
        for (int i = 1; i < ctx->n_zones; i++)
            if (ctx->zones[i].w < ctx->zones[best].w) best = i;
        ctx->zones[best].id = id;
        ctx->zones[best].w = 0;
        return &ctx->zones[best];
    }
    pf_zone *z = &ctx->zones[ctx->n_zones++];
    memset(z, 0, sizeof(*z));
    z->id = id;
    return z;
}

static int32_t zone_radius(const pf_config *cfg, int32_t maj)
{
    int64_t r = (int64_t)cfg->zone_r_min + (int64_t)cfg->zone_r_per_maj * maj;
    if (r < cfg->zone_r_min) r = cfg->zone_r_min;
    if (r > cfg->zone_r_max) r = cfg->zone_r_max;
    return (int32_t)r;
}

static int32_t weight_at(const pf_ctx *ctx, int32_t x, int32_t y)
{
    int32_t best = 0;
    for (int i = 0; i < ctx->n_zones; i++) {
        const pf_zone *z = &ctx->zones[i];
        int64_t R = zone_radius(&ctx->cfg, z->maj);
        int64_t R2 = R * R;
        int64_t dx = (int64_t)x - z->x;
        int64_t dy = (int64_t)y - z->y;
        int64_t d2 = dx * dx + dy * dy;
        if (d2 >= R2) continue;
        int64_t contrib = ((int64_t)z->w * (R2 - d2)) / R2;
        if (contrib > best) best = (int32_t)contrib;
    }
    return best;
}

const char *pf_reason_str(pf_reason r)
{
    switch (r) {
    case PF_REASON_NONE: return "none";
    case PF_REASON_NO_PALM: return "no-palm";
    case PF_REASON_PEN: return "pen";
    case PF_REASON_PALM_AREA: return "palm-area";
    case PF_REASON_PALM_FRINGE: return "palm-fringe";
    case PF_REASON_PALM_CORE: return "palm-core";
    case PF_REASON_PALM_PRECURSOR: return "palm-precursor";
    case PF_REASON_PENDING: return "pending";
    case PF_REASON_PEN_EXCLUSIVE: return "pen-exclusive";
    case PF_REASON_ARBITER: return "arbiter";
    case PF_REASON_CASUAL_PALM: return "casual-palm";
    case PF_REASON_CASUAL_GUARD: return "casual-guard";
    case PF_REASON_EDGE_GESTURE: return "edge-gesture";
    case PF_REASON_EDGE_REST: return "edge-rest";
    case PF_REASON_CASUAL_HOLD: return "casual-hold";
    case PF_REASON_GHOST: return "ghost";
    default: return "?";
    }
}

bool pf_edge_candidate_eligible(const pf_config *cfg, const pf_point *p,
                                const pf_point *pts, int n_pts)
{
    if (!cfg || !p || !pts) return false;
    if (cfg->edge_band <= 0 || cfg->edge_x_max <= 0 || cfg->edge_y_max <= 0) return false;
    if (p->maj > cfg->edge_max_maj) return false;
    int32_t b = cfg->edge_band;
    if (!(p->x <= b || p->x >= cfg->edge_x_max - b ||
          p->y <= b || p->y >= cfg->edge_y_max - b)) return false;
    /* 同帧不能存在其他非掌小触点（允许大掌点并存）。 */
    for (int i = 0; i < n_pts; i++) {
        if (&pts[i] == p) continue;
        if (pts[i].maj <= cfg->edge_max_maj) return false;
    }
    return true;
}

static void pf_decay_zones(pf_ctx *ctx, int64_t dt)
{
    const pf_config *cfg = &ctx->cfg;
    for (int i = 0; i < ctx->n_zones; i++) {
        if (dt > 0) {
            int64_t dec = ((int64_t)ctx->zones[i].w * dt + cfg->weight_decay_ms - 1)
                          / cfg->weight_decay_ms;
            if (dec < 1) dec = 1;
            ctx->zones[i].w -= (int32_t)dec;
            if (ctx->zones[i].w < 0) ctx->zones[i].w = 0;
        }
    }
    int w = 0;
    for (int i = 0; i < ctx->n_zones; i++) {
        if (ctx->zones[i].w > 0) {
            if (w != i) ctx->zones[w] = ctx->zones[i];
            w++;
        }
    }
    ctx->n_zones = w;
}

static int pf_update_tracks(pf_ctx *ctx, int64_t t_ms,
                            const pf_point *pts, int n_pts)
{
    for (int i = 0; i < ctx->n_tracks; i++) ctx->tracks[i].seen = 0;
    for (int i = 0; i < n_pts; i++) {
        const pf_point *p = &pts[i];
        pf_track *tr = find_track(ctx, p->id);
        if (!tr) {
            tr = alloc_track(ctx, p->id);
            if (!tr) return -1;
            tr->maj_ema = p->maj;
            tr->prev_maj = p->maj;
        } else {
            tr->prev_maj = tr->maj;
        }
        tr->seen = 1;
        tr->frames++;
        tr->last_ms = t_ms;
        tr->x = p->x; tr->y = p->y; tr->maj = p->maj;
        if (tr->frames > 1)
            tr->maj_ema = (tr->maj_ema + p->maj + 1) / 2;
    }
    prune_tracks(ctx);
    return 0;
}

/* 计算相对起始边缘的向内位移；沿边或向外移动为 0，边角点取各方向最大值。 */
static int32_t pf_edge_inward(const pf_config *cfg, const pf_track *tr,
                              int32_t x, int32_t y)
{
    int32_t b = cfg->edge_band;
    if (b <= 0) return 0;
    int32_t best = 0;
    if (tr->edge_start_x <= b) {
        int32_t d = x - tr->edge_start_x;
        if (d > best) best = d;
    }
    if (tr->edge_start_x >= cfg->edge_x_max - b) {
        int32_t d = tr->edge_start_x - x;
        if (d > best) best = d;
    }
    if (tr->edge_start_y <= b) {
        int32_t d = y - tr->edge_start_y;
        if (d > best) best = d;
    }
    if (tr->edge_start_y >= cfg->edge_y_max - b) {
        int32_t d = tr->edge_start_y - y;
        if (d > best) best = d;
    }
    return best;
}

/* 推进边缘手势候选状态：窗口内产生足够向内位移且未膨胀则确认，
 * 否则撤销并标记 edge_rejected，防搭边小拇指/指关节获整条轨迹豁免。 */
static void pf_grant_edge_gestures(pf_ctx *ctx, const pf_point *pts, int n_pts)
{
    const pf_config *cfg = &ctx->cfg;
    for (int i = 0; i < n_pts; i++) {
        pf_track *tr = find_track(ctx, pts[i].id);
        if (!tr) continue;
        if (tr->frames == 1 && !tr->edge_gesture && !tr->edge_rejected &&
            pf_edge_candidate_eligible(cfg, &pts[i], pts, n_pts)) {
            tr->edge_gesture = 1;
            tr->edge_confirmed = 0;
            tr->edge_rejected = 0;
            tr->edge_start_x = pts[i].x;
            tr->edge_start_y = pts[i].y;
            continue;
        }
        if (tr->edge_gesture && !tr->edge_confirmed) {
            if (pts[i].maj > cfg->edge_max_maj) {
                tr->edge_gesture = 0;
                tr->edge_rejected = 1;
                continue;
            }
            if (pf_edge_inward(cfg, tr, pts[i].x, pts[i].y) >= cfg->edge_confirm_dist) {
                tr->edge_confirmed = 1;
            } else if (tr->frames > cfg->edge_confirm_frames) {
                tr->edge_gesture = 0;
                tr->edge_rejected = 1;
            }
        }
    }
}

static void pf_update_palm_mode(pf_ctx *ctx, int64_t t_ms,
                                const pf_point *pts, int n_pts)
{
    const pf_config *cfg = &ctx->cfg;
    for (int i = 0; i < n_pts; i++) {
        if (pts[i].maj >= cfg->t_palm_hard) {
            ctx->last_strong_ms = t_ms;
            ctx->has_strong = 1;
        }
    }
    ctx->palm_mode = (ctx->has_strong &&
                      (t_ms - ctx->last_strong_ms) <= cfg->palm_hold_ms) ? 1 : 0;
}

static void pf_add_palm_zones(pf_ctx *ctx, int64_t t_ms,
                              const pf_point *pts, int n_pts)
{
    const pf_config *cfg = &ctx->cfg;
    int64_t move_thr = (int64_t)cfg->zone_r_min / 2;
    int64_t move_thr2 = move_thr * move_thr;
    for (int i = 0; i < n_pts; i++) {
        const pf_point *p = &pts[i];
        if (p->maj < cfg->t_palm_low) continue;
        pf_track *tr = find_track(ctx, p->id);
        if (tr && (tr->edge_gesture || tr->ghost)) continue;
        int32_t add = cfg->weight_add_base + p->maj * cfg->weight_add_per_maj;
        if (add > cfg->weight_add_max) add = cfg->weight_add_max;
        pf_zone *z = upsert_zone(ctx, p->id);
        /* 同 id 已有有效掌区但发生远距离跳变时，保留旧区衰减并另建新区。 */
        if (z->w >= cfg->w_fringe) {
            int64_t dx = (int64_t)p->x - z->x;
            int64_t dy = (int64_t)p->y - z->y;
            if (dx * dx + dy * dy > move_thr2) {
                z->id = -1;
                z = upsert_zone(ctx, p->id);
            }
        }
        z->x = p->x; z->y = p->y; z->maj = p->maj; z->last_ms = t_ms;
        z->w += add;
        if (z->w > cfg->weight_max) z->w = cfg->weight_max;
    }
    evict_zones(ctx);
}

static void pf_handoff_reset(pf_track *tr)
{
    tr->handoff = 0;
    tr->ho_prev_valid = 0;
    tr->ho_good_steps = 0;
}

typedef struct {
    int have;
    int tier;           /* 0=sticky，1=普通候选 */
    int32_t eff_w;
    int32_t streak;
    int32_t w;
    int32_t maj;
    int32_t id;
} pf_primary_cand;

static int pf_primary_better(const pf_primary_cand *a, const pf_primary_cand *b)
{
    if (!b->have) return 1;
    if (a->tier != b->tier) return a->tier < b->tier;
    if (a->eff_w != b->eff_w) return a->eff_w < b->eff_w;
    if (a->streak != b->streak) return a->streak > b->streak;
    if (a->w != b->w) return a->w < b->w;
    if (a->maj != b->maj) return a->maj < b->maj;
    return a->id < b->id;
}

/* 主笔选择：sticky 优先；非 sticky 按 (w - 信任折扣) 升序，防止新碎片抢占稳定笔迹。 */
static int32_t pf_select_primary(pf_ctx *ctx, const pf_point *pts, int n_pts)
{
    const pf_config *cfg = &ctx->cfg;
    if (!cfg->exclusive_pen || !ctx->palm_mode) return -1;
    pf_primary_cand best;
    memset(&best, 0, sizeof(best));
    for (int i = 0; i < n_pts; i++) {
        const pf_point *p = &pts[i];
        const pf_track *t0 = find_track(ctx, p->id);
        if (!t0 || t0->edge_gesture || t0->edge_rejected || t0->ghost) continue;
        int32_t w = weight_at(ctx, p->x, p->y);
        int sticky_ok = (t0->sticky && p->maj <= cfg->pen_sticky_max_maj);
        int pen_cand = sticky_ok ||
                       (p->maj <= cfg->t_pen_max && w < cfg->w_fringe);
        if (!pen_cand) continue;
        int32_t credit = 0;
        if (!t0->sticky && cfg->primary_credit > 0 &&
            t0->emitted_streak >= cfg->primary_credit_min_streak) {
            credit = cfg->primary_credit;
        }
        pf_primary_cand c;
        c.have = 1;
        c.tier = t0->sticky ? 0 : 1;
        c.eff_w = t0->sticky ? w : (w - credit);
        c.streak = t0->emitted_streak;
        c.w = w;
        c.maj = p->maj;
        c.id = p->id;
        if (pf_primary_better(&c, &best)) best = c;
    }
    return best.have ? best.id : -1;
}

/* 交接等待链：连续 handoff_confirm_steps 步 <= max_pen_step 后确认放行；
 * 若已输出过的轨迹确认位置距旧输出点超过 max_pen_jump，则判为 ghost 返回 1。 */
static int pf_apply_handoff(const pf_config *cfg, pf_track *tr,
                            const pf_point *p, bool *out_pending)
{
    if (!tr->ho_prev_valid) {
        tr->ho_prev_valid = 1;
        tr->ho_prev_x = p->x;
        tr->ho_prev_y = p->y;
        tr->ho_good_steps = 0;
        *out_pending = true;
        return 0;
    }
    int64_t dx = (int64_t)p->x - tr->ho_prev_x;
    int64_t dy = (int64_t)p->y - tr->ho_prev_y;
    int64_t maxs = cfg->max_pen_step;
    if (dx * dx + dy * dy > maxs * maxs) {
        tr->ho_prev_x = p->x;
        tr->ho_prev_y = p->y;
        tr->ho_good_steps = 0;
        *out_pending = true;
        return 0;
    }
    tr->ho_good_steps++;
    tr->ho_prev_x = p->x;
    tr->ho_prev_y = p->y;
    if (tr->ho_good_steps < cfg->handoff_confirm_steps) {
        *out_pending = true;
        return 0;
    }
    if (tr->emitted_frames > 0 && tr->last_out_valid) {
        int64_t jx = (int64_t)p->x - tr->last_out_x;
        int64_t jy = (int64_t)p->y - tr->last_out_y;
        int64_t maxj = cfg->max_pen_jump;
        if (jx * jx + jy * jy > maxj * maxj) {
            tr->ghost = 1;
            pf_handoff_reset(tr);
            *out_pending = false;
            return 1;
        }
    }
    /* 确认稳定后重置旧输出锚点，从当前点重新开始输出。 */
    pf_handoff_reset(tr);
    tr->last_out_valid = 0;
    *out_pending = false;
    return 0;
}

static void pf_fill_features(const pf_ctx *ctx, const pf_track *tr,
                             const pf_point *p, int32_t field_active,
                             int32_t palm_main_maj, int32_t w, pf_features *f)
{
    memset(f, 0, sizeof(*f));
    f->palm_mode = ctx->palm_mode;
    f->field_active = field_active;
    f->palm_main_maj = palm_main_maj;
    f->maj_ratio_permille = palm_main_maj > 0
        ? (int32_t)((int64_t)p->maj * 1000 / palm_main_maj) : 0;
    f->palm_weight = w;
    f->track_age_frames = tr->frames;
    f->emitted_frames = tr->emitted_frames;
    f->maj_ema = tr->maj_ema;
    f->sticky = tr->sticky;
    f->edge_gesture = tr->edge_gesture;
    f->ghost = tr->ghost;
}

int pf_frame(pf_ctx *ctx, int64_t t_ms, const pf_point *pts, int n_pts,
             pf_result *res)
{
    if (n_pts < 0 || n_pts > PF_MAX_POINTS) return -1;
    memset(res, 0, sizeof(*res));
    ctx->frame_seq++;
    const pf_config *cfg = &ctx->cfg;

    int64_t dt = 0;
    if (ctx->has_prev) {
        dt = t_ms - ctx->prev_ms;
        if (dt < 0) dt = 0;
        if (dt > 1000) dt = 1000;
    }
    ctx->prev_ms = t_ms;
    ctx->has_prev = 1;

    pf_decay_zones(ctx, dt);
    if (pf_update_tracks(ctx, t_ms, pts, n_pts) != 0) return -1;
    pf_grant_edge_gestures(ctx, pts, n_pts);
    pf_update_palm_mode(ctx, t_ms, pts, n_pts);
    pf_add_palm_zones(ctx, t_ms, pts, n_pts);

    int field_active = 0;
    for (int i = 0; i < ctx->n_zones; i++) {
        if (ctx->zones[i].w >= cfg->w_fringe) { field_active = 1; break; }
    }
    int32_t palm_main_maj = 0;
    for (int i = 0; i < n_pts; i++)
        if (pts[i].maj > palm_main_maj) palm_main_maj = pts[i].maj;

    res->palm_mode = ctx->palm_mode;
    res->field_active = field_active;
    int32_t primary_id = pf_select_primary(ctx, pts, n_pts);
    bool recent_pen = ctx->has_pen_emit &&
        (t_ms - ctx->last_pen_emit_ms) <= (int64_t)cfg->edge_pen_recent_ms;
    bool pen_emitted_this_frame = false;

    for (int i = 0; i < n_pts; i++) {
        const pf_point *p = &pts[i];
        pf_track *tr = find_track(ctx, p->id);
        if (!tr) return -1;
        pf_decision *d = &res->decisions[res->n_decisions++];
        d->pt = *p;
        int32_t w = weight_at(ctx, p->x, p->y);

        bool keep = true;
        bool pending = false;
        pf_reason reason = PF_REASON_NO_PALM;

        if (tr->ghost) {
            keep = false;
            reason = PF_REASON_GHOST;
        } else if (tr->edge_rejected && recent_pen) {
            keep = false;
            reason = PF_REASON_EDGE_REST;
        } else if (tr->edge_gesture) {
            keep = true;
            reason = PF_REASON_EDGE_GESTURE;
            if (!tr->edge_confirmed && recent_pen) pending = true;
        } else if (ctx->palm_mode) {
            if (tr->sticky && p->maj <= cfg->pen_sticky_max_maj) {
                keep = true;
                reason = PF_REASON_PEN;
            } else if (p->maj > cfg->t_pen_max) {
                keep = false;
                reason = PF_REASON_PALM_AREA;
            } else if (w >= cfg->w_core) {
                keep = false;
                if (tr->emitted_frames == 0 && tr->frames <= cfg->pending_frames) {
                    tr->precursor = 1;
                    reason = PF_REASON_PALM_PRECURSOR;
                } else {
                    reason = PF_REASON_PALM_CORE;
                }
            } else if (w >= cfg->w_fringe) {
                keep = false;
                reason = PF_REASON_PALM_FRINGE;
            } else {
                keep = true;
                reason = PF_REASON_PEN;
            }
            if (keep && cfg->exclusive_pen && primary_id >= 0 && p->id != primary_id) {
                keep = false;
                reason = PF_REASON_PEN_EXCLUSIVE;
            }
            if (!tr->sticky && !keep &&
                (reason == PF_REASON_PALM_AREA || reason == PF_REASON_PALM_CORE ||
                 reason == PF_REASON_PALM_FRINGE || reason == PF_REASON_PALM_PRECURSOR)) {
                /* 曾呈掌特征的非 sticky 轨迹后续转小时须经交接确认（防 tracking-id 复用跳变）。 */
                tr->handoff = 1;
                tr->ho_prev_valid = 0;
                tr->ho_good_steps = 0;
            }
            if (keep && reason == PF_REASON_PEN && tr->handoff) {
                bool ho_pending = false;
                int ghost = pf_apply_handoff(cfg, tr, p, &ho_pending);
                if (ghost) {
                    keep = false;
                    pending = false;
                    reason = PF_REASON_GHOST;
                } else {
                    pending = ho_pending;
                }
            }
            /* 已输出非 sticky 轨迹发生超过 max_pen_jump 的跳变时转入交接等待。 */
            if (keep && reason == PF_REASON_PEN && !pending && !tr->sticky &&
                tr->emitted_frames > 0 && tr->last_out_valid) {
                int64_t dx = (int64_t)p->x - tr->last_out_x;
                int64_t dy = (int64_t)p->y - tr->last_out_y;
                int64_t maxj = cfg->max_pen_jump;
                if (dx * dx + dy * dy > maxj * maxj) {
                    tr->handoff = 1;
                    tr->ho_prev_valid = 1;
                    tr->ho_prev_x = p->x;
                    tr->ho_prev_y = p->y;
                    tr->ho_good_steps = 0;
                    pending = true;
                }
            }
        } else {
            pf_handoff_reset(tr);
            if (tr->precursor) {
                keep = false;
                reason = PF_REASON_PALM_PRECURSOR;
            } else if (w >= cfg->w_core) {
                keep = false;
                if (tr->emitted_frames == 0 && tr->frames <= cfg->pending_frames) {
                    tr->precursor = 1;
                    reason = PF_REASON_PALM_PRECURSOR;
                } else {
                    reason = PF_REASON_PALM_CORE;
                }
            } else if (w >= cfg->w_fringe) {
                keep = false;
                reason = PF_REASON_PALM_FRINGE;
                if (tr->emitted_frames == 0 && tr->frames <= cfg->pending_frames) {
                    tr->precursor = 1;
                    reason = PF_REASON_PALM_PRECURSOR;
                }
            } else if (!field_active && tr->emitted_frames == 0 && p->maj > cfg->t_tap_max &&
                       (tr->frames <= cfg->pending_frames ||
                        (tr->frames <= cfg->pending_frames + 2 &&
                         p->maj >= cfg->t_palm_low - 1 && p->maj > tr->prev_maj))) {
                /* 冷启动暂扣大于 t_tap_max 的新轨迹；贴近 t_palm_low 且持续膨胀时延长观察，抑制缓升落掌。 */
                keep = true;
                pending = true;
                reason = PF_REASON_PENDING;
            } else {
                keep = true;
                reason = PF_REASON_NO_PALM;
            }
            /* 非掌模式下余场不得打断已锁定笔迹。 */
            if (!keep && !tr->ghost && tr->sticky && p->maj <= cfg->pen_sticky_max_maj) {
                keep = true;
                reason = PF_REASON_PEN;
            }
        }

        pf_verdict verdict = keep ? PF_VERDICT_KEEP : PF_VERDICT_DROP;

        /* 强掌面积丢弃与 ghost 永不委托外部仲裁器。 */
        if (cfg->arbiter && reason != PF_REASON_GHOST &&
            !(reason == PF_REASON_PALM_AREA && p->maj >= cfg->t_palm_hard)) {
            pf_features ftmp;
            pf_fill_features(ctx, tr, p, field_active, palm_main_maj, w, &ftmp);
            int a = cfg->arbiter(p, &ftmp, verdict, cfg->arbiter_user_data);
            if (a == 0 || a == 1) {
                verdict = a ? PF_VERDICT_KEEP : PF_VERDICT_DROP;
                reason = PF_REASON_ARBITER;
                keep = (verdict == PF_VERDICT_KEEP);
                pending = false;
            }
        }

        bool withheld = keep && pending;
        bool emitted = keep && !withheld;
        if (emitted) {
            tr->emitted_frames++;
            tr->emitted_streak++;
            tr->last_out_valid = 1;
            tr->last_out_x = p->x;
            tr->last_out_y = p->y;
            if (!tr->edge_gesture && !tr->edge_rejected && !tr->ghost &&
                p->maj <= cfg->t_pen_max) {
                pen_emitted_this_frame = true;
            }
        } else {
            tr->emitted_streak = 0;
        }
        if (!tr->sticky && !tr->edge_gesture && !tr->edge_rejected && !tr->ghost &&
            emitted && w < cfg->w_fringe &&
            tr->emitted_streak >= cfg->sticky_pen_frames) {
            tr->sticky = 1;
        }
        /* sticky 连续因 palm-area 被拒达标时撤销锁定，并重新进入交接等待。 */
        if (tr->sticky && !tr->edge_gesture) {
            if (!keep && reason == PF_REASON_PALM_AREA &&
                p->maj > cfg->pen_sticky_max_maj) {
                tr->palm_area_streak++;
                if (cfg->sticky_revoke_frames > 0 &&
                    tr->palm_area_streak >= cfg->sticky_revoke_frames) {
                    tr->sticky = 0;
                    tr->palm_area_streak = 0;
                    tr->emitted_streak = 0;
                    tr->handoff = 1;
                    tr->ho_prev_valid = 0;
                    tr->ho_good_steps = 0;
                }
            } else {
                tr->palm_area_streak = 0;
            }
        }

        d->verdict = verdict;
        d->reason = reason;
        d->withheld = withheld ? 1 : 0;
        d->emitted = emitted ? 1 : 0;
        pf_fill_features(ctx, tr, p, field_active, palm_main_maj, w, &d->feat);

        if (emitted) res->out[res->n_out++] = *p;
    }

    if (pen_emitted_this_frame) {
        ctx->has_pen_emit = 1;
        ctx->last_pen_emit_ms = t_ms;
    }
    return 0;
}
