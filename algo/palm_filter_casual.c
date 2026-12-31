#include "palm_filter_casual.h"
#include <string.h>

/* 轨迹状态：观察 -> 手指/手掌；进入 PALM 后整条轨迹保持，不再回退。 */
#define CASUAL_STATE_NONE   0
#define CASUAL_STATE_HOLD   1
#define CASUAL_STATE_FINGER 2
#define CASUAL_STATE_PALM   3

#define CASUAL_PT_EDGE (-1)

void pf_casual_config_default(pf_casual_config *cfg)
{
    memset(cfg, 0, sizeof(*cfg));
    /* palm_maj 高于指肚/拇指常见峰值，避免日常操作误拒；
     * 介于 hold_maj 与 palm_maj 之间的歧义带暂扣观察数帧，拦截缓慢爬升的手掌。 */
    cfg->hold_maj = 16;
    cfg->palm_maj = 46;
    cfg->hold_frames = 3;
    cfg->guard_ms = 300;
    cfg->guard_r_min = 26000;
    cfg->guard_r_per_maj = 160;
    cfg->guard_r_max = 65000;
    cfg->guard_pct = 40;
    cfg->edge_band = 0;
    cfg->edge_max_maj = 19;
    cfg->edge_x_max = 0;
    cfg->edge_y_max = 0;
}

void pf_casual_init(pf_casual_ctx *ctx, const pf_casual_config *cfg)
{
    memset(ctx, 0, sizeof(*ctx));
    if (cfg) ctx->cfg = *cfg;
    else pf_casual_config_default(&ctx->cfg);
}

/* 保护区半径按基础公式缩放至 guard_pct%，覆盖掌缘碎片同时减少误伤邻指。 */
static int32_t casual_guard_radius(const pf_casual_config *cfg, int32_t maj)
{
    int64_t r = (int64_t)cfg->guard_r_min + (int64_t)cfg->guard_r_per_maj * maj;
    if (r < cfg->guard_r_min) r = cfg->guard_r_min;
    if (r > cfg->guard_r_max) r = cfg->guard_r_max;
    int32_t pct = cfg->guard_pct;
    if (pct < 1) pct = 1;
    if (pct > 100) pct = 100;
    r = r * pct / 100;
    return (int32_t)r;
}

static int64_t casual_guard_ms(const pf_casual_config *cfg)
{
    return cfg->guard_ms > 0 ? cfg->guard_ms : 300;
}

static void casual_prune_zones(pf_casual_ctx *ctx, int64_t t_ms)
{
    int64_t life = casual_guard_ms(&ctx->cfg);
    int w = 0;
    for (int i = 0; i < ctx->n_zones; i++) {
        if (t_ms - ctx->zones[i].last_ms <= life) {
            if (w != i) ctx->zones[w] = ctx->zones[i];
            w++;
        }
    }
    ctx->n_zones = w;
}

/* 按轨迹 id 查找或新建保护区，满容量时淘汰最久未刷新项。 */
static pf_casual_zone *casual_upsert_zone(pf_casual_ctx *ctx, int32_t id)
{
    for (int i = 0; i < ctx->n_zones; i++)
        if (ctx->zones[i].id == id) return &ctx->zones[i];
    if (ctx->n_zones >= PF_MAX_ZONES) {
        int best = 0;
        for (int i = 1; i < ctx->n_zones; i++)
            if (ctx->zones[i].last_ms < ctx->zones[best].last_ms) best = i;
        ctx->zones[best].id = id;
        ctx->zones[best].last_ms = 0;
        return &ctx->zones[best];
    }
    pf_casual_zone *z = &ctx->zones[ctx->n_zones++];
    memset(z, 0, sizeof(*z));
    z->id = id;
    return z;
}

static int casual_is_edge_id(const pf_casual_ctx *ctx, int32_t id)
{
    for (int i = 0; i < ctx->n_edge_ids; i++)
        if (ctx->edge_ids[i] == id) return 1;
    return 0;
}

static void casual_remove_edge_id(pf_casual_ctx *ctx, int32_t id)
{
    int w = 0;
    for (int i = 0; i < ctx->n_edge_ids; i++) {
        if (ctx->edge_ids[i] != id) ctx->edge_ids[w++] = ctx->edge_ids[i];
    }
    ctx->n_edge_ids = w;
}

/* 独立边缘手势判定，与 full 模式解耦，不走位移确认。 */
static int casual_edge_eligible(const pf_casual_config *cfg,
                                const pf_point *p, const pf_point *pts, int n_pts)
{
    if (!cfg || !p || !pts) return 0;
    if (cfg->edge_band <= 0 || cfg->edge_x_max <= 0 || cfg->edge_y_max <= 0) return 0;
    if (p->maj > cfg->edge_max_maj) return 0;
    int32_t b = cfg->edge_band;
    if (!(p->x <= b || p->x >= cfg->edge_x_max - b ||
          p->y <= b || p->y >= cfg->edge_y_max - b)) return 0;
    /* 同帧不能存在其他非掌小触点（允许大掌点并存）。 */
    for (int i = 0; i < n_pts; i++) {
        if (&pts[i] == p) continue;
        if (pts[i].maj <= cfg->edge_max_maj) return 0;
    }
    return 1;
}

static void casual_update_edge_candidates(pf_casual_ctx *ctx,
                                          const pf_point *pts, int n_pts)
{
    int w = 0;
    for (int i = 0; i < ctx->n_edge_ids; i++) {
        int32_t id = ctx->edge_ids[i];
        int alive = 0;
        for (int j = 0; j < n_pts; j++) {
            if (pts[j].id == id) { alive = 1; break; }
        }
        if (alive) ctx->edge_ids[w++] = id;
    }
    ctx->n_edge_ids = w;

    for (int i = 0; i < n_pts; i++) {
        const pf_point *p = &pts[i];
        int seen_before = 0;
        for (int j = 0; j < ctx->n_prev_ids; j++) {
            if (ctx->prev_ids[j] == p->id) { seen_before = 1; break; }
        }
        if (seen_before || casual_is_edge_id(ctx, p->id)) continue;
        if (!casual_edge_eligible(&ctx->cfg, p, pts, n_pts)) continue;
        if (ctx->n_edge_ids < PF_MAX_POINTS) ctx->edge_ids[ctx->n_edge_ids++] = p->id;
    }

    ctx->n_prev_ids = n_pts < PF_MAX_POINTS ? n_pts : PF_MAX_POINTS;
    for (int i = 0; i < ctx->n_prev_ids; i++) ctx->prev_ids[i] = pts[i].id;
}

static void casual_tracks_begin(pf_casual_ctx *ctx)
{
    for (int i = 0; i < ctx->n_tracks; i++) ctx->tracks[i].seen = 0;
}

static pf_casual_track *casual_track_upsert(pf_casual_ctx *ctx, int32_t id)
{
    for (int i = 0; i < ctx->n_tracks; i++)
        if (ctx->tracks[i].id == id) return &ctx->tracks[i];
    if (ctx->n_tracks < PF_CASUAL_MAX_TRACKS) {
        pf_casual_track *tr = &ctx->tracks[ctx->n_tracks++];
        memset(tr, 0, sizeof(*tr));
        tr->id = id;
        return tr;
    }
    /* 满槽时回收本帧未出现的旧轨迹。 */
    for (int i = 0; i < ctx->n_tracks; i++) {
        if (!ctx->tracks[i].seen) {
            memset(&ctx->tracks[i], 0, sizeof(ctx->tracks[i]));
            ctx->tracks[i].id = id;
            return &ctx->tracks[i];
        }
    }
    return NULL;
}

static void casual_tracks_prune(pf_casual_ctx *ctx)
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

static int casual_in_guard(const pf_casual_ctx *ctx, int64_t t_ms,
                           const pf_point *p, int32_t *out_maj)
{
    int64_t life = casual_guard_ms(&ctx->cfg);
    int32_t best = 0;
    for (int i = 0; i < ctx->n_zones; i++) {
        const pf_casual_zone *z = &ctx->zones[i];
        if (t_ms - z->last_ms > life) continue;
        int64_t r = casual_guard_radius(&ctx->cfg, z->maj);
        int64_t dx = (int64_t)p->x - z->x;
        int64_t dy = (int64_t)p->y - z->y;
        if (dx * dx + dy * dy < r * r) {
            if (z->maj > best) best = z->maj;
        }
    }
    if (out_maj) *out_maj = best;
    return best > 0;
}

/* 宽松模式单帧处理：
 * < hold_maj 直接放行；[hold_maj, palm_maj) 暂扣观察 hold_frames 帧；
 * >= palm_maj 判掌并投放保护区，区内非掌触点丢弃；边缘手势单独放行。 */
int pf_casual_frame(pf_casual_ctx *ctx, int64_t t_ms,
                    const pf_point *pts, int n_pts, pf_result *res)
{
    if (n_pts < 0 || n_pts > PF_MAX_POINTS) return -1;
    memset(res, 0, sizeof(*res));
    const pf_casual_config *cfg = &ctx->cfg;

    casual_prune_zones(ctx, t_ms);
    casual_update_edge_candidates(ctx, pts, n_pts);
    casual_tracks_begin(ctx);

    int32_t states[PF_MAX_POINTS];
    int32_t palm_main_maj = 0;
    int palm_seen = 0;

    /* 更新轨迹状态，仅确认手掌投放/刷新保护区。 */
    for (int i = 0; i < n_pts; i++) {
        const pf_point *p = &pts[i];
        if (casual_is_edge_id(ctx, p->id)) {
            if (p->maj < cfg->palm_maj) {
                states[i] = CASUAL_PT_EDGE;
                continue;
            }
            /* 边缘轨迹膨胀达判掌阈值时撤销豁免，转入正常判掌与保护区投放。 */
            casual_remove_edge_id(ctx, p->id);
        }

        pf_casual_track *tr = casual_track_upsert(ctx, p->id);
        if (!tr) { states[i] = CASUAL_STATE_FINGER; continue; }
        tr->seen = 1;
        tr->frames++;

        int32_t hold_frames = cfg->hold_frames > 0 ? cfg->hold_frames : 1;
        switch (tr->state) {
        case CASUAL_STATE_NONE:
            if (p->maj >= cfg->palm_maj) tr->state = CASUAL_STATE_PALM;
            else if (p->maj >= cfg->hold_maj) tr->state = CASUAL_STATE_HOLD;
            else tr->state = CASUAL_STATE_FINGER;
            break;
        case CASUAL_STATE_HOLD:
            if (p->maj >= cfg->palm_maj) tr->state = CASUAL_STATE_PALM;
            else if (tr->frames > hold_frames) tr->state = CASUAL_STATE_FINGER;
            break;
        case CASUAL_STATE_FINGER:
            if (p->maj >= cfg->palm_maj) tr->state = CASUAL_STATE_PALM;
            break;
        default:
            break;
        }
        states[i] = tr->state;

        if (tr->state == CASUAL_STATE_PALM) {
            palm_seen = 1;
            if (p->maj > palm_main_maj) palm_main_maj = p->maj;
            pf_casual_zone *z = casual_upsert_zone(ctx, p->id);
            z->x = p->x;
            z->y = p->y;
            z->maj = p->maj;
            z->last_ms = t_ms;
        }
    }

    res->palm_mode = palm_seen ? 1 : 0;
    res->field_active = ctx->n_zones > 0 ? 1 : 0;

    for (int i = 0; i < n_pts; i++) {
        const pf_point *p = &pts[i];
        pf_decision *d = &res->decisions[res->n_decisions++];
        d->pt = *p;

        bool keep = true;
        bool withheld = false;
        pf_reason reason = PF_REASON_NO_PALM;
        int32_t guard_maj = 0;
        int32_t st = states[i];

        if (st == CASUAL_PT_EDGE) {
            keep = true;
            reason = PF_REASON_EDGE_GESTURE;
        } else if (st == CASUAL_STATE_PALM) {
            keep = false;
            reason = PF_REASON_CASUAL_PALM;
        } else if (casual_in_guard(ctx, t_ms, p, &guard_maj)) {
            keep = false;
            reason = PF_REASON_CASUAL_GUARD;
        } else if (st == CASUAL_STATE_HOLD) {
            keep = true;
            withheld = true;
            reason = PF_REASON_CASUAL_HOLD;
        } else {
            keep = true;
            reason = PF_REASON_NO_PALM;
        }

        bool emitted = keep && !withheld;
        d->verdict = keep ? PF_VERDICT_KEEP : PF_VERDICT_DROP;
        d->reason = reason;
        d->withheld = withheld ? 1 : 0;
        d->emitted = emitted ? 1 : 0;

        /* 复用 pf_features 字段以便日志格式与 full 模式统一。 */
        pf_features *f = &d->feat;
        memset(f, 0, sizeof(*f));
        f->palm_mode = res->palm_mode;
        f->field_active = res->field_active;
        f->palm_main_maj = palm_main_maj;
        f->palm_weight = guard_maj;
        pf_casual_track *tr = NULL;
        for (int k = 0; k < ctx->n_tracks; k++)
            if (ctx->tracks[k].id == p->id) { tr = &ctx->tracks[k]; break; }
        f->track_age_frames = tr ? tr->frames : 1;
        f->emitted_frames = emitted ? 1 : 0;
        f->edge_gesture = (st == CASUAL_PT_EDGE) ? 1 : 0;

        if (emitted) res->out[res->n_out++] = *p;
    }

    casual_tracks_prune(ctx);
    return 0;
}
