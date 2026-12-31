/*
 * pf_replay.c - C 过滤算法离线 evrec 回放评测工具。
 * 输出格式与 algo/replay.js 一致，用于 C/JS 交叉核对。
 * 用法：pf_replay [--edge] [--casual] <evrec-file> [...]
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <stdint.h>
#include "palm_filter.h"
#include "palm_filter_casual.h"

#define MAX_SLOTS 16
#define MAX_TRACK_STATS 128
#define MAX_REASONS 16      /* 覆盖 pf_reason 枚举上限 */

typedef struct { int id, x, y, maj; } slot_state;

typedef struct {
    int id;
    const char *label;
    int frames, emitted, withheld, dropped;
    int reasons[MAX_REASONS];
} track_stat;

typedef struct {
    long active, emitted, withheld, dropped;
} label_stat;

static const char *label_of(const char *base, int id)
{
    if (strstr(base, "r45_palmret0")) {
        if (id == 104) return "pen";
        if (id == 102 || id == 103) return "palm";
        if (id == 100 || id == 101) return "finger";
    } else if (strstr(base, "r46_after_reboot")) {
        if (id == 105 || id == 115) return "pen";
        if (id == 102 || id == 103) return "finger";
        switch (id) {
        case 104: case 106: case 107: case 108: case 109: case 110:
        case 111: case 112: case 113: case 114: case 116: case 117: case 118:
            return "palm";
        default: break;
        }
    }
    return "unknown";
}

static int label_idx(const char *lab)
{
    if (!strcmp(lab, "pen")) return 0;
    if (!strcmp(lab, "palm")) return 1;
    if (!strcmp(lab, "finger")) return 2;
    return 3;
}

static const char *base_name(const char *p)
{
    const char *s = strrchr(p, '/');
    if (!s) s = strrchr(p, '\\');
    return s ? s + 1 : p;
}

static int label_has(const char *lab, const char *name)
{
    return strcmp(lab, name) == 0;
}

static int replay_one(const char *path, int edge_mode, int casual_mode)
{
    FILE *fp = fopen(path, "r");
    if (!fp) { perror(path); return 1; }

    pf_ctx ctx;
    pf_casual_ctx cctx;
    memset(&ctx, 0, sizeof(ctx));
    memset(&cctx, 0, sizeof(cctx));
    if (casual_mode) {
        pf_casual_config ccfg;
        pf_casual_config_default(&ccfg);
        if (edge_mode) {
            ccfg.edge_band = 8000;
            ccfg.edge_max_maj = 19;
            ccfg.edge_x_max = 213599;
            ccfg.edge_y_max = 319999;
        }
        pf_casual_init(&cctx, &ccfg);
    } else if (edge_mode) {
        pf_config edge_cfg;
        pf_config_default(&edge_cfg);
        edge_cfg.edge_band = 8000;
        edge_cfg.edge_max_maj = 19;
        edge_cfg.edge_x_max = 213599;
        edge_cfg.edge_y_max = 319999;
        pf_init(&ctx, &edge_cfg);
    } else {
        pf_init(&ctx, NULL);
    }

    slot_state slots[MAX_SLOTS];
    memset(slots, 0, sizeof(slots));
    for (int i = 0; i < MAX_SLOTS; i++) slots[i].id = -1;
    int cur_slot = 0;

    track_stat tracks[MAX_TRACK_STATS];
    int n_tracks = 0;
    label_stat ls[4];
    memset(ls, 0, sizeof(ls));
    const char *names[4] = { "pen", "palm", "finger", "unknown" };

    long frames = 0, frames_touch = 0, leaked_frames = 0, missed_pen_frames = 0;
    char line[512];
    const char *base = base_name(path);

    while (fgets(line, sizeof(line), fp)) {
        if (line[0] == '#' || line[0] == '\n' || line[0] == '\r') continue;
        double t;
        int type, code, val;
        if (sscanf(line, "%lf %d %d %d", &t, &type, &code, &val) != 4) continue;

        if (type == 3) {
            if (code == 47) {
                cur_slot = val;
            } else {
                if (cur_slot < 0 || cur_slot >= MAX_SLOTS) continue;
                slot_state *s = &slots[cur_slot];
                if (code == 57) {
                    if (val == -1) { s->id = -1; s->maj = 0; }
                    else s->id = val;
                } else if (code == 53) s->x = val;
                else if (code == 54) s->y = val;
                else if (code == 48) s->maj = val;
            }
        } else if (type == 0 && code == 0 && val == 0) {
            pf_point pts[PF_MAX_POINTS];
            int n = 0;
            for (int i = 0; i < MAX_SLOTS; i++) {
                if (slots[i].id >= 0 && slots[i].maj > 0 && n < PF_MAX_POINTS) {
                    pts[n].id = slots[i].id;
                    pts[n].slot = i;
                    pts[n].x = slots[i].x;
                    pts[n].y = slots[i].y;
                    pts[n].maj = slots[i].maj;
                    n++;
                }
            }
            pf_result res;
            int64_t t_ms = (int64_t)llround(t * 1000.0);
            int prc = casual_mode ? pf_casual_frame(&cctx, t_ms, pts, n, &res)
                                  : pf_frame(&ctx, t_ms, pts, n, &res);
            if (prc != 0) {
                fprintf(stderr, "pf_frame failed at t=%.3f n=%d\n", t, n);
                fclose(fp);
                return 1;
            }
            frames++;
            if (n == 0) continue;
            frames_touch++;

            int leaked = 0, missed_pen = 0;
            for (int i = 0; i < res.n_decisions; i++) {
                const pf_decision *d = &res.decisions[i];
                const char *lab = label_of(base, d->pt.id);
                int li = label_idx(lab);
                ls[li].active++;
                if (d->emitted) ls[li].emitted++;
                else if (d->withheld) ls[li].withheld++;
                else ls[li].dropped++;

                track_stat *ts = NULL;
                for (int k = 0; k < n_tracks; k++)
                    if (tracks[k].id == d->pt.id) { ts = &tracks[k]; break; }
                if (!ts && n_tracks < MAX_TRACK_STATS) {
                    ts = &tracks[n_tracks++];
                    memset(ts, 0, sizeof(*ts));
                    ts->id = d->pt.id;
                    ts->label = lab;
                }
                if (ts) {
                    ts->frames++;
                    if (d->emitted) ts->emitted++;
                    else if (d->withheld) ts->withheld++;
                    else {
                        ts->dropped++;
                        if (d->reason >= 0 && d->reason < MAX_REASONS)
                            ts->reasons[d->reason]++;
                    }
                }
                if (label_has(lab, "palm") && d->emitted) leaked = 1;
                if (label_has(lab, "pen") && !d->emitted) missed_pen = 1;
            }
            if (leaked) leaked_frames++;
            if (missed_pen) missed_pen_frames++;
        }
    }
    fclose(fp);

    printf("=== %s ===\n", base);
    printf("frames=%ld framesWithTouch=%ld\n", frames, frames_touch);
    for (int li = 0; li < 4; li++) {
        if (ls[li].active == 0) continue;
        double kept = ls[li].active ? 100.0 * ls[li].emitted / ls[li].active : 0.0;
        printf("  %-6s active=%4ld emitted=%4ld withheld=%4ld dropped=%4ld  kept=%.2f%%\n",
               names[li], ls[li].active, ls[li].emitted, ls[li].withheld,
               ls[li].dropped, kept);
    }
    printf("  palm leaked frames=%ld  pen missed frames=%ld (missed = dropped; 1-frame hold is intentional pen-down latency)\n",
           leaked_frames, missed_pen_frames);
    printf("  pen dropped=%ld  finger dropped=%ld  palm emitted=%ld\n",
           ls[0].dropped, ls[2].dropped, ls[1].emitted);
    printf("  tracks:\n");
    for (int k = 0; k < n_tracks; k++) {
        track_stat *ts = &tracks[k];
        printf("    #%3d %-6s frames=%4d emitted=%4d withheld=%2d dropped=%4d",
               ts->id, ts->label, ts->frames, ts->emitted, ts->withheld, ts->dropped);
        for (int r = 0; r < MAX_REASONS; r++) {
            if (ts->reasons[r])
                printf(" %s:%d", pf_reason_str((pf_reason)r), ts->reasons[r]);
        }
        printf("\n");
    }

    if (ls[0].dropped > 0 || leaked_frames > 0 || ls[2].dropped > 0) return 2;
    return 0;
}

int main(int argc, char **argv)
{
    if (argc < 2) {
        fprintf(stderr, "usage: pf_replay [--edge] [--casual] <evrec-file> [...]\n");
        return 1;
    }
    int rc = 0;
    int edge_mode = 0;
    int casual_mode = 0;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--edge") == 0) { edge_mode = 1; continue; }
        if (strcmp(argv[i], "--casual") == 0) { casual_mode = 1; continue; }
        int r = replay_one(argv[i], edge_mode, casual_mode);
        if (r == 1) return 1;
        if (r == 2) rc = 2;
    }
    return rc;
}
