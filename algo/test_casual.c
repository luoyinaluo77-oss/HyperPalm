/* 宽松模式（casual）过滤状态机单元测试。 */
#include "palm_filter_casual.h"
#include <stdio.h>
#include <string.h>

static int g_fail = 0, g_pass = 0;
#define CHECK(name, cond) do { \
    if (cond) { g_pass++; } else { g_fail++; printf("FAIL: %s\n", name); } \
} while (0)

static pf_result feed(pf_casual_ctx *ctx, int64_t t, const pf_point *pts, int n)
{
    pf_result res;
    pf_casual_frame(ctx, t, pts, n, &res);
    return res;
}

static int emitted_id(const pf_result *r, int id)
{
    for (int i = 0; i < r->n_out; i++)
        if (r->out[i].id == id) return 1;
    return 0;
}

static int count_out(const pf_result *r) { return r->n_out; }

static const pf_decision *decision_id(const pf_result *r, int id)
{
    for (int i = 0; i < r->n_decisions; i++)
        if (r->decisions[i].pt.id == id) return &r->decisions[i];
    return NULL;
}

int main(void)
{
    pf_casual_config cfg;
    pf_casual_config_default(&cfg);

    /* 用例 1：正常指尖（maj<16）首帧零延迟放行；多指同时触控全部放行。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        pf_point p[3] = {
            { .id = 10, .slot = 0, .x = 100000, .y = 200000, .maj = 6 },
            { .id = 11, .slot = 1, .x = 150000, .y = 220000, .maj = 9 },
            { .id = 12, .slot = 2, .x = 170000, .y = 220000, .maj = 15 },
        };
        pf_result r = feed(&c, 1000, p, 3);
        CHECK("fresh fingertips all emitted on frame 0", count_out(&r) == 3);
        CHECK("fresh finger frame0 emitted id10", emitted_id(&r, 10));
        CHECK("fresh finger frame0 emitted id11", emitted_id(&r, 11));
        CHECK("maj15 below hold threshold emits with zero delay", emitted_id(&r, 12));
        CHECK("fresh finger reason no-palm",
              r.decisions[0].reason == PF_REASON_NO_PALM);
    }

    /* 用例 2：屏幕底边快速上滑（手指 maj=12 < hold_maj，起于边缘）全程放行。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        int ok = 1;
        for (int k = 0; k < 12; k++) {
            pf_point p = { .id = 20, .slot = 0, .x = 100000 + k * 400,
                           .y = 315000 - k * 12000, .maj = 12 };
            pf_result r = feed(&c, 2000 + k * 8, &p, 1);
            if (!emitted_id(&r, 20)) ok = 0;
        }
        CHECK("edge swipe maj12 fast move all emitted (no hold)", ok);
    }

    /* 用例 3：掌面大小触点（maj>=palm_maj）被丢弃，远处手指保留。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        pf_point p[2] = {
            { .id = 30, .slot = 0, .x = 60000, .y = 100000, .maj = 60 },
            { .id = 31, .slot = 1, .x = 180000, .y = 250000, .maj = 7 },
        };
        pf_result r = feed(&c, 3000, p, 2);
        CHECK("large palm dropped", !emitted_id(&r, 30));
        CHECK("far finger kept", emitted_id(&r, 31));
        CHECK("palm reason casual-palm",
              decision_id(&r, 30) && decision_id(&r, 30)->reason == PF_REASON_CASUAL_PALM);
    }

    /* 用例 4：掌点保护区拦截邻近小碎片；同轨迹从掌面缩小仍保持判掌丢弃。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        pf_point p1[2] = {
            { .id = 40, .slot = 0, .x = 80000, .y = 150000, .maj = 80 },
            { .id = 41, .slot = 1, .x = 85000, .y = 152000, .maj = 9 },
        };
        pf_result r = feed(&c, 4000, p1, 2);
        CHECK("nearby fragment dropped on palm frame", !emitted_id(&r, 41));
        CHECK("nearby fragment reason casual-guard",
              decision_id(&r, 41) && decision_id(&r, 41)->reason == PF_REASON_CASUAL_GUARD);

        pf_point p2[1] = {
            { .id = 41, .slot = 1, .x = 85000, .y = 152000, .maj = 9 },
        };
        pf_result r2 = feed(&c, 4016, p2, 1);
        CHECK("nearby fragment still guarded while palm zone fresh",
              !emitted_id(&r2, 41));

        pf_point p3[2] = {
            { .id = 42, .slot = 0, .x = 80000, .y = 150000, .maj = 60 },
            { .id = 43, .slot = 1, .x = 140000, .y = 150000, .maj = 9 },
        };
        pf_result r3 = feed(&c, 4100, p3, 2);
        CHECK("finger 60k units away from palm kept", emitted_id(&r3, 43));

        /* 同一掌点轨迹面积缩小后仍必须继续丢弃（状态 PALM 保持到抬起）。 */
        pf_point p4[1] = {
            { .id = 42, .slot = 0, .x = 80000, .y = 150000, .maj = 8 },
        };
        pf_result r4 = feed(&c, 4116, p4, 1);
        CHECK("same track shrinking from palm stays dropped", !emitted_id(&r4, 42));
    }

    /* 用例 5：保护区过期（默认 300ms）后，邻近手指恢复放行。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        pf_point palm = { .id = 50, .slot = 0, .x = 80000, .y = 150000, .maj = 80 };
        feed(&c, 5000, &palm, 1);
        pf_point p = { .id = 51, .slot = 0, .x = 82000, .y = 150000, .maj = 7 };
        pf_result r = feed(&c, 5400, &p, 1);
        CHECK("guard expired after 300ms, nearby finger emitted", emitted_id(&r, 51));
    }

    /* 用例 6：冷启动 maj=9 的手指触点首帧即输出。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        pf_point p = { .id = 60, .slot = 0, .x = 100000, .y = 310000, .maj = 9 };
        pf_result r = feed(&c, 6000, &p, 1);
        CHECK("cold maj9 emitted frame0 (no pending)", emitted_id(&r, 60));
    }

    /* 用例 7：屏幕边缘系统手势快路径（casual 独立配置）。 */
    {
        pf_casual_config ecfg;
        pf_casual_config_default(&ecfg);
        ecfg.edge_band = 8000;
        ecfg.edge_max_maj = 19;
        ecfg.edge_x_max = 213599;
        ecfg.edge_y_max = 319999;
        pf_casual_ctx c;
        pf_casual_init(&c, &ecfg);
        pf_point p0[1] = {
            { .id = 70, .slot = 0, .x = 100000, .y = 300000, .maj = 80 },
        };
        feed(&c, 7000, p0, 1);
        int all_emitted = 1, reason_ok = 0;
        for (int k = 0; k < 8; k++) {
            pf_point p[2] = {
                { .id = 70, .slot = 0, .x = 100000, .y = 300000, .maj = 80 },
                { .id = 71, .slot = 1, .x = 100000, .y = 318000 - k * 2500, .maj = 18 },
            };
            pf_result r = feed(&c, 7016 + k * 8, p, 2);
            if (!emitted_id(&r, 71)) all_emitted = 0;
            if (k == 0) {
                const pf_decision *d = decision_id(&r, 71);
                if (d && d->reason == PF_REASON_EDGE_GESTURE) reason_ok = 1;
            }
        }
        CHECK("edge gesture (casual) reason edge-gesture", reason_ok);
        CHECK("edge swipe (casual) emitted from frame 0 through palm guard", all_emitted);
    }

    /* 用例 8：手指肚平触（maj 18~29）只前 3 帧暂扣（约 24ms），随后持续放行，不建保护区。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        const int majs[6] = { 18, 24, 28, 22, 25, 26 };
        int all_ok = 1;
        for (int k = 0; k < 6; k++) {
            pf_point p = { .id = 100, .slot = 0, .x = 144480, .y = 251770, .maj = majs[k] };
            pf_result r = feed(&c, 8000 + k * 8, &p, 1);
            const pf_decision *d = decision_id(&r, 100);
            if (k < 3) {
                if (emitted_id(&r, 100) || !d || !d->withheld ||
                    d->reason != PF_REASON_CASUAL_HOLD || r.palm_mode) all_ok = 0;
            } else {
                if (!emitted_id(&r, 100) || r.palm_mode || r.field_active) all_ok = 0;
            }
        }
        CHECK("flat finger pad held 3 frames then kept, no guard", all_ok);
    }

    /* 用例 9：大拇指点击（maj 38~42）与长按/拖动全部放行（仅前 3 帧观察窗）。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        const int tap_majs[7] = { 18, 38, 41, 40, 39, 30, 20 };
        int tap_ok = 1;
        for (int k = 0; k < 7; k++) {
            pf_point p = { .id = 110, .slot = 0, .x = 143630, .y = 233720, .maj = tap_majs[k] };
            pf_result r = feed(&c, 9000 + k * 8, &p, 1);
            if (k < 3) { if (emitted_id(&r, 110)) tap_ok = 0; }
            else if (!emitted_id(&r, 110)) tap_ok = 0;
        }
        int drag_ok = 1;
        for (int k = 0; k < 10; k++) {
            pf_point p = { .id = 111, .slot = 1, .x = 133000 + k * 2000,
                           .y = 171000, .maj = 40 };
            pf_result r = feed(&c, 9200 + k * 8, &p, 1);
            if (k < 3) { if (emitted_id(&r, 111)) drag_ok = 0; }
            else if (!emitted_id(&r, 111)) drag_ok = 0;
        }
        CHECK("thumb click kept after 3-frame observation", tap_ok);
        CHECK("thumb hold/drag kept after 3-frame observation", drag_ok);
    }

    /* 用例 10：被放行的手指肚不配额保护区，不误伤邻近的小触点。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        int no_field = 1;
        for (int k = 0; k < 4; k++) {
            pf_point p = { .id = 120, .slot = 0, .x = 100000, .y = 200000, .maj = 29 };
            pf_result r = feed(&c, 9300 + k * 8, &p, 1);
            if (r.field_active || r.palm_mode) no_field = 0;
        }
        pf_point f2[2] = {
            { .id = 120, .slot = 0, .x = 100000, .y = 200000, .maj = 29 },
            { .id = 121, .slot = 1, .x = 101000, .y = 200000, .maj = 9 },
        };
        pf_result r2 = feed(&c, 9332, f2, 2);
        CHECK("kept flat finger creates no guard field", no_field);
        CHECK("neighbor finger not blocked by kept flat finger",
              emitted_id(&r2, 120) && emitted_id(&r2, 121) && count_out(&r2) == 2);
    }

    /* 用例 11：手掌爬升零泄漏：首帧 maj23 暂扣，第 2 帧 maj64 判掌丢弃并建保护区；
     * 邻近小卫星点被 casual-guard 拦截。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        pf_point f1[1] = { { .id = 130, .slot = 0, .x = 150000, .y = 150000, .maj = 23 } };
        pf_result r1 = feed(&c, 9500, f1, 1);
        pf_point f2[1] = { { .id = 130, .slot = 0, .x = 150000, .y = 150000, .maj = 64 } };
        pf_result r2 = feed(&c, 9508, f2, 1);
        pf_point f3[2] = {
            { .id = 130, .slot = 0, .x = 150000, .y = 150000, .maj = 93 },
            { .id = 131, .slot = 1, .x = 152000, .y = 150500, .maj = 9 },
        };
        pf_result r3 = feed(&c, 9516, f3, 2);
        const pf_decision *d2 = decision_id(&r2, 130);
        const pf_decision *d131 = decision_id(&r3, 131);
        CHECK("palm first low frame withheld, not emitted",
              !emitted_id(&r1, 130) && decision_id(&r1, 130) &&
              decision_id(&r1, 130)->withheld && !r1.palm_mode);
        CHECK("palm second frame >=palm_maj dropped as casual-palm",
              !emitted_id(&r2, 130) && d2 && d2->reason == PF_REASON_CASUAL_PALM &&
              r2.palm_mode && r2.field_active);
        CHECK("palm does not leak any frame", !emitted_id(&r3, 130));
        CHECK("satellite near confirmed palm dropped as casual-guard",
              d131 && d131->reason == PF_REASON_CASUAL_GUARD && !emitted_id(&r3, 131));
    }

    /* 用例 12：判掌后轨迹 maj 回落（离屏尾帧）仍保持判掌丢弃。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        pf_point f1[1] = { { .id = 140, .slot = 0, .x = 150000, .y = 150000, .maj = 70 } };
        pf_result r1 = feed(&c, 9600, f1, 1);
        pf_point f2[1] = { { .id = 140, .slot = 0, .x = 150000, .y = 150000, .maj = 33 } };
        pf_result r2 = feed(&c, 9616, f2, 1);
        const pf_decision *d2 = decision_id(&r2, 140);
        CHECK("palm tail shrinking below threshold stays dropped",
              !emitted_id(&r1, 140) && !emitted_id(&r2, 140) &&
              d2 && d2->reason == PF_REASON_CASUAL_PALM);
    }

    /* 用例 13：两指手势都处于歧义带（maj 20/25）时，前 3 帧一起暂扣、第 4 帧一起放行。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        int held_ok = 1, kept_ok = 1;
        for (int k = 0; k < 6; k++) {
            pf_point p[2] = {
                { .id = 150, .slot = 0, .x = 100000 + k * 1000, .y = 200000, .maj = 20 },
                { .id = 151, .slot = 1, .x = 140000 - k * 1000, .y = 200000, .maj = 25 },
            };
            pf_result r = feed(&c, 9900 + k * 8, p, 2);
            if (k < 3) {
                if (count_out(&r) != 0 || r.n_decisions != 2 ||
                    !r.decisions[0].withheld || !r.decisions[1].withheld) held_ok = 0;
            } else {
                if (!emitted_id(&r, 150) || !emitted_id(&r, 151) || count_out(&r) != 2) kept_ok = 0;
            }
        }
        CHECK("two ambiguous fingers withheld together for 3 frames", held_ok);
        CHECK("two ambiguous fingers both kept after observation", kept_ok);
    }

    /* 用例 14：手掌缓慢爬升（23→30→40→50→80）：观察窗内达标判掌，全程零泄漏。 */
    {
        pf_casual_ctx c;
        pf_casual_init(&c, &cfg);
        const int majs[5] = { 23, 30, 40, 50, 80 };
        int never = 1;
        for (int k = 0; k < 5; k++) {
            pf_point p = { .id = 160, .slot = 0, .x = 150000, .y = 150000, .maj = majs[k] };
            pf_result r = feed(&c, 9950 + k * 8, &p, 1);
            if (emitted_id(&r, 160)) never = 0;
            if (k >= 3) {
                const pf_decision *d = decision_id(&r, 160);
                if (!d || d->reason != PF_REASON_CASUAL_PALM || !r.palm_mode) never = 0;
            }
        }
        CHECK("slow-ramping palm caught with zero leak", never);
    }

    /* 用例 15：边缘起笔随后膨胀至 >= palm_maj，撤销边缘豁免并转入 PALM + 保护区。 */
    {
        pf_casual_config ecfg;
        pf_casual_config_default(&ecfg);
        ecfg.edge_band = 8000;
        ecfg.edge_max_maj = 19;
        ecfg.edge_x_max = 213599;
        ecfg.edge_y_max = 319999;
        pf_casual_ctx c;
        pf_casual_init(&c, &ecfg);
        pf_point f1 = { .id = 170, .slot = 0, .x = 2000, .y = 150000, .maj = 16 };
        pf_result r1 = feed(&c, 10000, &f1, 1);
        pf_point f2 = { .id = 170, .slot = 0, .x = 3000, .y = 150000, .maj = 55 };
        pf_result r2 = feed(&c, 10008, &f2, 1);
        pf_point f3[2] = {
            { .id = 170, .slot = 0, .x = 3000, .y = 150000, .maj = 12 },
            { .id = 171, .slot = 1, .x = 5000, .y = 150000, .maj = 8 },
        };
        pf_result r3 = feed(&c, 10016, f3, 2);
        const pf_decision *d1 = decision_id(&r1, 170);
        const pf_decision *d2 = decision_id(&r2, 170);
        const pf_decision *d3_170 = decision_id(&r3, 170);
        const pf_decision *d3_171 = decision_id(&r3, 171);
        CHECK("edge track initially emitted as edge-gesture",
              emitted_id(&r1, 170) && d1 && d1->reason == PF_REASON_EDGE_GESTURE);
        CHECK("edge track expanding >=palm_maj revoked to casual-palm",
              !emitted_id(&r2, 170) && d2 && d2->reason == PF_REASON_CASUAL_PALM &&
              r2.palm_mode && r2.field_active);
        CHECK("revoked edge palm stays dropped when shrinking and guards neighbor",
              !emitted_id(&r3, 170) && d3_170 && d3_170->reason == PF_REASON_CASUAL_PALM &&
              !emitted_id(&r3, 171) && d3_171 && d3_171->reason == PF_REASON_CASUAL_GUARD);
    }

    printf("casual tests: %d passed, %d failed\n", g_pass, g_fail);
    return g_fail ? 1 : 0;
}
