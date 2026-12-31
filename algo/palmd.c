/*
 * palmd.c - 用户态触控过滤守护进程。
 *
 * 独占抓取物理触摸屏（EVIOCGRAB），按当前 profile（full / casual）过滤多点
 * 触控帧后，经 /dev/uinput 注入虚拟 MT-B 设备并透传唤醒键（KEY_WAKEUP / KEY_POWER）。
 * 进程退出或崩溃时内核自动释放 EVIOCGRAB，输入链路回退到原始设备。
 * 运行期支持 SIGUSR1/SIGUSR2 切换 profile、SIGHUP 重载 algo.conf。
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <stdarg.h>
#include <string.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <signal.h>
#include <time.h>
#include <dirent.h>
#include <ctype.h>
#include <sys/stat.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <poll.h>
#include <linux/input.h>
#include <linux/uinput.h>
#ifdef __linux__
#include <sys/prctl.h>
#endif

#include "palm_filter.h"
#include "palm_filter_casual.h"

#define MAX_SLOTS 16
#define PROFILE_FULL   0
#define PROFILE_CASUAL 1

/* 可选参数覆盖文件，缺失时使用内置默认值。 */
#define ALGO_CONF_PATH "/data/adb/hyperpad_touch/algo.conf"
#define DEFAULT_EDGE_BAND 8000
#define DEFAULT_EDGE_MAX_MAJ 19
/* casual 模式独立边缘参数，不读取 algo.conf。 */
#define DEFAULT_CASUAL_EDGE_BAND 8000
#define DEFAULT_CASUAL_EDGE_MAX_MAJ 19

typedef struct {
    int fd;
    int id;
    int x, y, maj, pressure;
} in_slot_state;

typedef struct {
    int active;
    int id;
    int x, y, maj;
} out_slot_state;

typedef struct {
    int id;
    int last_verdict;   /* -1 无，0 保留，1 丢弃（日志去重） */
    int last_reason;
    int last_emitted;   /* -1 无，0 未输出，1 已输出 */
} log_track;

static volatile sig_atomic_t g_stop = 0;
/* 信号只置标志，实际切换/重载延迟到无活跃触点的帧间执行。 */
static volatile sig_atomic_t g_mode_request = -1;
static volatile sig_atomic_t g_reload_request = 0;
static void on_signal(int s)
{
    if (s == SIGUSR1) g_mode_request = PROFILE_FULL;
    else if (s == SIGUSR2) g_mode_request = PROFILE_CASUAL;
    else if (s == SIGHUP) g_reload_request = 1;
    else g_stop = 1;
}

static const char *profile_name(int profile)
{
    return profile == PROFILE_CASUAL ? "casual" : "full";
}

/* 仅透传息屏唤醒相关按键；BTN_TOUCH 等由过滤输出统一合成。 */
static int is_wake_key(int code)
{
    return code == KEY_WAKEUP || code == KEY_POWER;
}

static uint64_t now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)ts.tv_nsec / 1000000ULL;
}

static uint64_t now_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}


static char *trim_ws(char *s)
{
    while (*s == ' ' || *s == '\t') s++;
    char *e = s + strlen(s);
    while (e > s && (e[-1] == ' ' || e[-1] == '\t' || e[-1] == '\r' || e[-1] == '\n')) e--;
    *e = '\0';
    return s;
}

/* 载入内置默认值并应用 algo.conf 覆盖，所有字段做范围钳制。
 * edge_x_max / edge_y_max 由设备能力填充，不从配置文件读取。 */
static void load_base_config(pf_config *cfg)
{
    pf_config_default(cfg);
    cfg->edge_band = DEFAULT_EDGE_BAND;
    cfg->edge_max_maj = DEFAULT_EDGE_MAX_MAJ;

    FILE *fp = fopen(ALGO_CONF_PATH, "r");
    if (!fp) return;
    char line[256];
    int lineno = 0;
    while (fgets(line, sizeof(line), fp)) {
        lineno++;
        char *hash = strchr(line, '#');
        if (hash) *hash = '\0';
        char *eq = strchr(line, '=');
        if (!eq) continue;
        *eq = '\0';
        char *key = trim_ws(line);
        char *val = trim_ws(eq + 1);
        if (*key == '\0' || *val == '\0') continue;
        char *end = NULL;
        long long v = strtoll(val, &end, 10);
        if (end == val || (end && *end != '\0')) {
            fprintf(stderr, "palmd: algo.conf:%d ignore invalid value for %s\n", lineno, key);
            continue;
        }
        int matched = 1;
#define KV_I(field, lo, hi) \
        if (strcmp(key, #field) == 0) { \
            if (v < (lo)) v = (lo); \
            if (v > (hi)) v = (hi); \
            cfg->field = (int32_t)v; \
        } else
#define KV_I64(field, lo, hi) \
        if (strcmp(key, #field) == 0) { \
            if (v < (lo)) v = (lo); \
            if (v > (hi)) v = (hi); \
            cfg->field = (int64_t)v; \
        } else
        KV_I(t_palm_hard, 1, 255)
        KV_I(t_palm_low, 1, 255)
        KV_I(t_pen_max, 0, 255)
        KV_I(t_tap_max, 0, 255)
        KV_I(zone_r_min, 1000, 200000)
        KV_I(zone_r_per_maj, 0, 2000)
        KV_I(zone_r_max, 1000, 500000)
        KV_I(weight_max, 1, 100000)
        KV_I64(weight_decay_ms, 1, 60000)
        KV_I(weight_add_base, 0, 100000)
        KV_I(weight_add_per_maj, 0, 10000)
        KV_I(weight_add_max, 0, 100000)
        KV_I(w_fringe, 0, 100000)
        KV_I(w_core, 0, 100000)
        KV_I64(palm_hold_ms, 0, 10000)
        KV_I(sticky_pen_frames, 1, 1000)
        KV_I(pending_frames, 0, 100)
        KV_I(exclusive_pen, 0, 1)
        KV_I(pen_sticky_max_maj, 0, 255)
        KV_I(max_pen_step, 0, 10000000)
        KV_I(max_pen_jump, 0, 10000000)
        KV_I(primary_credit, 0, 100000)
        KV_I(primary_credit_min_streak, 0, 1000)
        KV_I(handoff_confirm_steps, 1, 100)
        KV_I(sticky_revoke_frames, 0, 1000)
        KV_I(edge_band, 0, 100000)
        KV_I(edge_max_maj, 0, 255)
        KV_I(edge_confirm_dist, 0, 100000)
        KV_I(edge_confirm_frames, 1, 100)
        KV_I(edge_pen_recent_ms, 0, 5000)
        { matched = 0; }
#undef KV_I
#undef KV_I64
        if (!matched) continue;
        if (cfg->zone_r_max < cfg->zone_r_min) cfg->zone_r_max = cfg->zone_r_min;
        if (cfg->w_core < cfg->w_fringe) cfg->w_core = cfg->w_fringe;
    }
    fclose(fp);
}

static int find_input_device(char *out, size_t outsz, const char *forced)
{
    if (forced) {
        snprintf(out, outsz, "%s", forced);
        return 0;
    }
    for (int i = 0; i < 64; i++) {
        char path[64];
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        char name[256] = {0};
        if (ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name) >= 0 &&
            strstr(name, "NVTCapacitiveTouchScreen")) {
            close(fd);
            snprintf(out, outsz, "%s", path);
            return 0;
        }
        close(fd);
    }
    snprintf(out, outsz, "%s", "/dev/input/event10");
    return 0;
}

typedef struct {
    struct input_absinfo x;
    struct input_absinfo y;
    struct input_absinfo maj;
    struct input_absinfo slot;
    struct input_absinfo trid;
    struct input_absinfo pres;
} abs_caps;

static void query_abs_caps(int fd, abs_caps *c)
{
    struct input_absinfo ai;
    memset(c, 0, sizeof(*c));
    c->x.maximum = 213599;
    c->y.maximum = 319999;
    c->maj.maximum = 255;
    c->slot.maximum = 9;
    c->trid.maximum = 65535;
    c->pres.maximum = 1;
    if (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_X), &ai) == 0 && ai.maximum > 0) c->x = ai;
    if (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_Y), &ai) == 0 && ai.maximum > 0) c->y = ai;
    if (ioctl(fd, EVIOCGABS(ABS_MT_TOUCH_MAJOR), &ai) == 0 && ai.maximum > 0) c->maj = ai;
    if (ioctl(fd, EVIOCGABS(ABS_MT_SLOT), &ai) == 0 && ai.maximum > 0) c->slot = ai;
    if (ioctl(fd, EVIOCGABS(ABS_MT_TRACKING_ID), &ai) == 0 && ai.maximum > 0) c->trid = ai;
    if (ioctl(fd, EVIOCGABS(ABS_MT_PRESSURE), &ai) == 0 && ai.maximum > 0) c->pres = ai;
    c->x.fuzz = c->x.flat = 0;
    c->y.fuzz = c->y.flat = 0;
    c->maj.fuzz = c->maj.flat = 0;
    c->slot.fuzz = c->slot.flat = 0;
    c->trid.fuzz = c->trid.flat = 0;
    c->pres.fuzz = c->pres.flat = 0;
}

static int read_slot_axis(int fd, int slotmax, uint32_t code, int32_t *out)
{
    if (slotmax < 0) slotmax = 0;
    if (slotmax >= MAX_SLOTS) slotmax = MAX_SLOTS - 1;
    struct {
        uint32_t code;
        int32_t values[MAX_SLOTS];
    } req;
    memset(&req, 0, sizeof(req));
    req.code = code;
    size_t len = sizeof(req.code) + (size_t)(slotmax + 1) * sizeof(int32_t);
    if (ioctl(fd, EVIOCGMTSLOTS(len), &req) < 0) return -1;
    for (int i = 0; i <= slotmax; i++) out[i] = req.values[i];
    return 0;
}

static void sync_in_slots(int fd, int slotmax, in_slot_state *slots, int *cur_slot)
{
    if (slotmax < 0) slotmax = 0;
    if (slotmax >= MAX_SLOTS) slotmax = MAX_SLOTS - 1;
    int32_t vals[MAX_SLOTS];
    if (read_slot_axis(fd, slotmax, ABS_MT_TRACKING_ID, vals) == 0) {
        for (int i = 0; i <= slotmax; i++) slots[i].id = vals[i];
    }
    if (read_slot_axis(fd, slotmax, ABS_MT_POSITION_X, vals) == 0) {
        for (int i = 0; i <= slotmax; i++) slots[i].x = vals[i];
    }
    if (read_slot_axis(fd, slotmax, ABS_MT_POSITION_Y, vals) == 0) {
        for (int i = 0; i <= slotmax; i++) slots[i].y = vals[i];
    }
    if (read_slot_axis(fd, slotmax, ABS_MT_TOUCH_MAJOR, vals) == 0) {
        for (int i = 0; i <= slotmax; i++) slots[i].maj = vals[i];
    }
    struct input_absinfo ai;
    if (cur_slot && ioctl(fd, EVIOCGABS(ABS_MT_SLOT), &ai) == 0 &&
        ai.value >= 0 && ai.value < MAX_SLOTS) {
        *cur_slot = ai.value;
    }
}

static int64_t ev_time_ms(const struct input_event *ev, int mono_ts)
{
    if (mono_ts && (ev->time.tv_sec != 0 || ev->time.tv_usec != 0)) {
        return (int64_t)ev->time.tv_sec * 1000LL + (int64_t)ev->time.tv_usec / 1000LL;
    }
    return (int64_t)now_ms();
}

/* 原始 MT 槽位空闲检测：避免在触点按压中途 grab/release 导致 InputReader 残留 DOWN。 */
static int read_slot_ids(int fd, int slotmax, int32_t *out)
{
    if (slotmax < 0) slotmax = 0;
    if (slotmax >= MAX_SLOTS) slotmax = MAX_SLOTS - 1;
    struct {
        uint32_t code;
        int32_t values[MAX_SLOTS];
    } req;
    memset(&req, 0, sizeof(req));
    req.code = ABS_MT_TRACKING_ID;
    size_t len = sizeof(req.code) + (size_t)(slotmax + 1) * sizeof(int32_t);
    if (ioctl(fd, EVIOCGMTSLOTS(len), &req) < 0) return -1;
    for (int i = 0; i <= slotmax; i++) out[i] = req.values[i];
    return 0;
}

static int raw_mt_active(int fd, int slotmax)
{
    if (slotmax < 0) slotmax = 0;
    if (slotmax >= MAX_SLOTS) slotmax = MAX_SLOTS - 1;
    int32_t ids[MAX_SLOTS];
    if (read_slot_ids(fd, slotmax, ids) < 0) return -1;
    for (int i = 0; i <= slotmax; i++) {
        if (ids[i] >= 0) return 1;
    }
    return 0;
}

/* 仅用于向已 O_RDWR 打开的 event fd 补发释放事件。 */
static int ev_emit(int fd, uint16_t type, uint16_t code, int32_t value)
{
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = type;
    ev.code = code;
    ev.value = value;
    return write(fd, &ev, sizeof(ev)) == (ssize_t)sizeof(ev) ? 0 : -1;
}

/* 清理内核残留槽位：HAL 在按压中重启可能漏发 UP，导致 EVIOCGMTSLOTS 持续报忙。
 * 调用方须已持有 EVIOCGRAB 或确认当前无真实按压。 */
static void release_stale_slots_fd(int fd, int slotmax)
{
    if (slotmax < 0) slotmax = 0;
    if (slotmax >= MAX_SLOTS) slotmax = MAX_SLOTS - 1;
    int32_t ids[MAX_SLOTS];
    for (int i = 0; i < MAX_SLOTS; i++) ids[i] = -1;
    if (read_slot_ids(fd, slotmax, ids) < 0) return;
    int any = 0;
    for (int i = 0; i <= slotmax; i++) {
        if (ids[i] < 0) continue;
        ev_emit(fd, EV_ABS, ABS_MT_SLOT, i);
        ev_emit(fd, EV_ABS, ABS_MT_TRACKING_ID, -1);
        ev_emit(fd, EV_SYN, SYN_REPORT, 0);
        any = 1;
    }
    if (any) {
        ev_emit(fd, EV_KEY, BTN_TOUCH, 0);
        ev_emit(fd, EV_KEY, BTN_TOOL_FINGER, 0);
        ev_emit(fd, EV_SYN, SYN_REPORT, 0);
    }
}

/* 释放 EVIOCGRAB 前将物理设备所有槽位 ABS_MT_PRESSURE 归零：
 * grab 期间驱动将内核压力置 1 且抬手不归零，InputReader 缓存仍为 0；
 * 若不归零，释放 grab 后内核对后续 PRESSURE=1 去重会导致 InputReader 永久判 HOVER。 */
static void reset_phys_pressure_fd(int fd, int slotmax)
{
    if (fd < 0) return;
    if (slotmax < 0) slotmax = 0;
    if (slotmax >= MAX_SLOTS) slotmax = MAX_SLOTS - 1;
    for (int i = 0; i <= slotmax; i++) {
        ev_emit(fd, EV_ABS, ABS_MT_SLOT, i);
        ev_emit(fd, EV_ABS, ABS_MT_PRESSURE, 0);
    }
    ev_emit(fd, EV_ABS, ABS_MT_SLOT, 0);
    ev_emit(fd, EV_SYN, SYN_REPORT, 0);
}

/* 0=空闲，1=超时仍忙，-1=查询失败，-2=收到停止信号；timeout_ms < 0 一直等待。 */
static int wait_raw_idle(int fd, int slotmax, int timeout_ms)
{
    uint64_t deadline = 0;
    if (timeout_ms >= 0) deadline = now_ms() + (uint64_t)timeout_ms;
    for (;;) {
        if (g_stop) return -2;
        int a = raw_mt_active(fd, slotmax);
        if (a == 0) return 0;
        if (a < 0) return -1;
        if (timeout_ms >= 0 && now_ms() >= deadline) return 1;
        usleep(10000);
    }
}

/* 退出阶段使用，忽略已置位的 g_stop。 */
static int wait_raw_idle_exit(int fd, int slotmax, int timeout_ms)
{
    uint64_t deadline = now_ms() + (uint64_t)timeout_ms;
    for (;;) {
        int a = raw_mt_active(fd, slotmax);
        if (a == 0) return 0;
        if (a < 0) return -1;
        if (now_ms() >= deadline) return 1;
        usleep(10000);
    }
}

/* `--wait-idle <ms>` 只读探测模式：0=空闲，1=忙/超时，2=错误。 */
static int run_wait_idle(const char *forced, int timeout_ms)
{
    if (timeout_ms < 0) timeout_ms = 0;
    if (timeout_ms > 60000) timeout_ms = 60000;
    char path[128];
    find_input_device(path, sizeof(path), forced);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        fprintf(stderr, "palmd: wait-idle open %s failed: %s\n", path, strerror(errno));
        return 2;
    }
    struct input_absinfo ai;
    int slotmax = 9;
    if (ioctl(fd, EVIOCGABS(ABS_MT_SLOT), &ai) == 0 && ai.maximum > 0) slotmax = ai.maximum;
    int r = wait_raw_idle(fd, slotmax, timeout_ms);
    if (r == 0) { close(fd); return 0; }
    if (r == -2) { close(fd); return 1; }
    if (r == 1) {
        struct {
            uint32_t code;
            int32_t values[MAX_SLOTS];
        } rq;
        memset(&rq, 0, sizeof(rq));
        rq.code = ABS_MT_TRACKING_ID;
        size_t len = sizeof(rq.code) + (size_t)(slotmax + 1) * sizeof(int32_t);
        if (ioctl(fd, EVIOCGMTSLOTS(len), &rq) == 0) {
            fprintf(stderr, "palmd: wait-idle active slots:");
            for (int i = 0; i <= slotmax; i++) {
                if (rq.values[i] >= 0) fprintf(stderr, " [%d]=%d", i, rq.values[i]);
            }
            fprintf(stderr, "\n");
        }
        close(fd);
        fprintf(stderr, "palmd: wait-idle busy (touch active or timeout %dms)\n", timeout_ms);
        return 1;
    }
    close(fd);
    fprintf(stderr, "palmd: wait-idle query EVIOCGMTSLOTS failed: %s\n", strerror(errno));
    return 2;
}

/* 切换守卫（--guard）：HAL 挂载/重启期间独占抓取物理触摸屏，确保最后一次重启全程无触点。
 * 若执行期间检测到触摸或子命令返回 GUARD_CHILD_BUSY_RC(5)，清理残留槽位并等空闲后重试。
 * 退出码：0=干净成功，4=未拿到空闲/grab（交由调用方重试），2=错误，其余为子命令退出码。 */
static void guard_log(const char *fmt, ...);

static void guard_drain_events(int fd, int *dirty)
{
    struct input_event evbuf[64];
    for (;;) {
        ssize_t n = read(fd, evbuf, sizeof(evbuf));
        if (n < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (n == 0) break;
        if (!dirty) continue;
        size_t cnt = (size_t)n / sizeof(struct input_event);
        for (size_t i = 0; i < cnt; i++) {
            struct input_event *ev = &evbuf[i];
            if (ev->type == EV_KEY && ev->code == BTN_TOUCH && ev->value) {
                if (!*dirty) guard_log("touch seen: BTN_TOUCH=%d", ev->value);
                *dirty = 1;
            } else if (ev->type == EV_ABS && ev->code == ABS_MT_TRACKING_ID && ev->value >= 0) {
                if (!*dirty) guard_log("touch seen: TRACKING_ID=%d", ev->value);
                *dirty = 1;
            }
        }
    }
}

/* 仅在 worklog=1 时追加写入 boot.log。 */
static void guard_log(const char *fmt, ...)
{
    FILE *cf = fopen("/data/adb/hyperpad_touch/log.conf", "r");
    if (!cf) return;
    char line[128];
    int on = 0;
    while (fgets(line, sizeof(line), cf)) {
        if (strncmp(line, "worklog=1", 9) == 0) { on = 1; break; }
    }
    fclose(cf);
    if (!on) return;
    FILE *lf = fopen("/data/adb/hyperpad_touch/log/boot.log", "a");
    if (!lf) return;
    /* 静态 musl 无 tzdata，按 GMT+8 格式化以与脚本日志对齐。 */
    time_t now = time(NULL) + 8 * 3600;
    struct tm tmv;
    gmtime_r(&now, &tmv);
    fprintf(lf, "%02d-%02d %02d:%02d:%02d guard: ",
            tmv.tm_mon + 1, tmv.tm_mday, tmv.tm_hour, tmv.tm_min, tmv.tm_sec);
    va_list ap;
    va_start(ap, fmt);
    vfprintf(lf, fmt, ap);
    va_end(ap);
    fputc('\n', lf);
    fclose(lf);
}

/* 阻塞直到原始屏连续空闲 quiet_ms；每 5s 记录一次等待日志。返回 0=空闲，-1=失败。 */
static int guard_wait_idle_block(int fd, int slotmax, int quiet_ms)
{
    uint64_t waited_ms = 0, last_log_ms = 0, idle_ms = 0;
    for (;;) {
        int a = raw_mt_active(fd, slotmax);
        if (a < 0) return -1;
        if (a == 0) {
            idle_ms += 10;
            if (idle_ms >= (uint64_t)quiet_ms) return 0;
        } else {
            idle_ms = 0;
        }
        usleep(10000);
        waited_ms += 10;
        if (waited_ms - last_log_ms >= 5000) {
            last_log_ms = waited_ms;
            guard_log("waiting touch idle (%llums)", (unsigned long long)waited_ms);
        }
    }
}

#define GUARD_QUIET_MS 200
#define GUARD_MAX_ATTEMPTS 8

static int guard_status_to_rc(int status)
{
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    return 1;
}

/* 子命令自查有触摸、未改动系统时返回此码，由守卫内部重试。 */
#define GUARD_CHILD_BUSY_RC 5

static int run_guard(const char *const *cmd, int timeout_ms)
{
    if (!cmd || !cmd[0]) return 2;
    if (timeout_ms < 0) timeout_ms = 0;
    if (timeout_ms > 60000) timeout_ms = 60000;
    char path[128];
    find_input_device(path, sizeof(path), NULL);
    /* O_RDWR 用于必要时向物理设备补发残留槽位释放事件。 */
    int fd = open(path, O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) {
        fprintf(stderr, "palmd: guard open %s failed: %s\n", path, strerror(errno));
        guard_log("open %s failed: %s", path, strerror(errno));
        return 2;
    }
    struct input_absinfo ai;
    int slotmax = 9;
    if (ioctl(fd, EVIOCGABS(ABS_MT_SLOT), &ai) == 0 && ai.maximum > 0) slotmax = ai.maximum;
    int r = wait_raw_idle(fd, slotmax, timeout_ms);
    if (r == 1 || r == -2) {
        fprintf(stderr, "palmd: guard busy (touch active or timeout %dms)\n", timeout_ms);
        guard_log("busy before grab (timeout %dms), defer", timeout_ms);
        close(fd);
        return 4;
    }
    if (r < 0) {
        fprintf(stderr, "palmd: guard EVIOCGMTSLOTS failed: %s\n", strerror(errno));
        guard_log("EVIOCGMTSLOTS failed: %s", strerror(errno));
        close(fd);
        return 2;
    }
    if (ioctl(fd, EVIOCGRAB, (void *)1) < 0) {
        if (errno == EBUSY) {
            /* 已被其他进程独占时拒绝无保护执行，交由上层先释放归属。 */
            fprintf(stderr, "palmd: guard grab busy (held by other owner), defer\n");
            guard_log("grab busy (other owner), defer");
            close(fd);
            return 4;
        }
        fprintf(stderr, "palmd: guard EVIOCGRAB failed: %s\n", strerror(errno));
        guard_log("EVIOCGRAB failed: %s", strerror(errno));
        close(fd);
        return 2;
    }

    guard_log("grabbed, start switch");
    int final_rc = 1;
    int attempt = 0;
    for (;;) {
        attempt++;
        if (guard_wait_idle_block(fd, slotmax, GUARD_QUIET_MS) != 0) {
            final_rc = 2;
            guard_log("attempt #%d idle query failed", attempt);
            break;
        }
        guard_drain_events(fd, NULL); /* 丢弃等待前的缓冲事件 */
        pid_t pid = fork();
        if (pid < 0) {
            final_rc = 2;
            guard_log("attempt #%d fork failed", attempt);
            break;
        }
        if (pid == 0) {
            execvp(cmd[0], (char *const *)cmd);
            _exit(127);
        }
        int status = 0, dirty = 0, done = 0;
        while (!done) {
            int wp = waitpid(pid, &status, WNOHANG);
            if (wp == pid) done = 1;
            else if (wp < 0 && errno != EINTR) { done = 1; status = 1 << 8; }
            guard_drain_events(fd, &dirty);
            if (!done) usleep(10000);
        }
        guard_drain_events(fd, &dirty);
        int act = raw_mt_active(fd, slotmax);
        if (act < 0) {
            final_rc = 2;
            guard_log("attempt #%d slot query failed", attempt);
            break;
        }
        if (act > 0) dirty = 1;
        int rc = guard_status_to_rc(status);
        /* 子命令返回后继续在 grab 保护下静默观察 GUARD_QUIET_MS，
         * 期间出现触摸或活跃槽位同样判脏并重试，避免过早放行。 */
        if (!dirty && rc != GUARD_CHILD_BUSY_RC) {
            int q_ms = 0;
            while (q_ms < GUARD_QUIET_MS) {
                usleep(10000);
                q_ms += 10;
                guard_drain_events(fd, &dirty);
                act = raw_mt_active(fd, slotmax);
                if (act < 0) {
                    final_rc = 2;
                    guard_log("attempt #%d post-quiet slot query failed", attempt);
                    break;
                }
                if (act > 0) dirty = 1;
                if (dirty) break;
            }
            if (act < 0) break;
        }
        if (dirty) {
            /* HAL 按压中重启可能漏发 UP，趁仍持有 grab 清理残留槽位。 */
            release_stale_slots_fd(fd, slotmax);
            guard_drain_events(fd, NULL);
        }
        if (!dirty && rc != GUARD_CHILD_BUSY_RC) {
            final_rc = rc;
            guard_log("attempt #%d clean rc=%d", attempt, rc);
            break;
        }
        if (attempt >= GUARD_MAX_ATTEMPTS) {
            final_rc = 4;
            guard_log("attempt #%d dirty=%d rc=%d, max attempts(%d) reached, abort",
                      attempt, dirty, rc, GUARD_MAX_ATTEMPTS);
            break;
        }
        guard_log("attempt #%d dirty=%d rc=%d, retry after idle", attempt, dirty, rc);
    }
    reset_phys_pressure_fd(fd, slotmax);
    ioctl(fd, EVIOCGRAB, (void *)0);
    close(fd);
    guard_log("released rc=%d attempts=%d", final_rc, attempt);
    return final_rc;
}

static int ui_abs_setup_info(int fd, int code, const struct input_absinfo *ai)
{
    struct uinput_abs_setup a;
    memset(&a, 0, sizeof(a));
    a.code = (uint16_t)code;
    a.absinfo.minimum = ai->minimum;
    a.absinfo.maximum = ai->maximum;
    a.absinfo.resolution = ai->resolution;
    a.absinfo.fuzz = 0;
    a.absinfo.flat = 0;
    return ioctl(fd, UI_ABS_SETUP, &a);
}

static int create_uinput(const char *name, const abs_caps *caps)
{
    int fd = open("/dev/uinput", O_WRONLY | O_CLOEXEC);
    if (fd < 0) return -1;

    ioctl(fd, UI_SET_EVBIT, EV_SYN);
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_EVBIT, EV_ABS);
    ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH);
    ioctl(fd, UI_SET_KEYBIT, BTN_TOOL_FINGER);
    /* 补齐唤醒键能力，确保 EVIOCGRAB 后双击亮屏等手势仍可到达 InputReader。 */
    ioctl(fd, UI_SET_KEYBIT, KEY_WAKEUP);
    ioctl(fd, UI_SET_KEYBIT, KEY_POWER);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_SLOT);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TRACKING_ID);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_X);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_Y);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TOUCH_MAJOR);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_PRESSURE);
    ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);

    ui_abs_setup_info(fd, ABS_MT_POSITION_X, &caps->x);
    ui_abs_setup_info(fd, ABS_MT_POSITION_Y, &caps->y);
    ui_abs_setup_info(fd, ABS_MT_TOUCH_MAJOR, &caps->maj);
    ui_abs_setup_info(fd, ABS_MT_SLOT, &caps->slot);
    ui_abs_setup_info(fd, ABS_MT_TRACKING_ID, &caps->trid);
    ui_abs_setup_info(fd, ABS_MT_PRESSURE, &caps->pres);

    struct uinput_setup us;
    memset(&us, 0, sizeof(us));
    us.id.bustype = BUS_VIRTUAL;
    us.id.vendor = 0x5450;
    us.id.product = 0x4b4f;
    us.id.version = 1;
    snprintf(us.name, sizeof(us.name), "%s", name);
    if (ioctl(fd, UI_DEV_SETUP, &us) < 0) { close(fd); return -1; }
    if (ioctl(fd, UI_DEV_CREATE) < 0) { close(fd); return -1; }
    return fd;
}

/* 单帧 uinput 事件缓冲，帧边界一次性写出以减少系统调用并避免半帧拆分。 */
#define OUT_EV_MAX 256

typedef struct {
    int fd;
    int n;
    int failed;
    struct input_event ev[OUT_EV_MAX];
} out_writer;

static int out_flush(out_writer *w)
{
    if (w->n == 0) return w->failed ? -1 : 0;
    size_t total = (size_t)w->n * sizeof(struct input_event);
    size_t off = 0;
    const unsigned char *p = (const unsigned char *)w->ev;
    while (off < total) {
        ssize_t n = write(w->fd, p + off, total - off);
        if (n < 0) {
            if (errno == EINTR) continue;
            fprintf(stderr, "palmd: write uinput failed: %s\n", strerror(errno));
            w->failed = 1;
            w->n = 0;
            return -1;
        }
        if (n == 0) {
            w->failed = 1;
            w->n = 0;
            return -1;
        }
        off += (size_t)n;
    }
    w->n = 0;
    return 0;
}

static int out_emit(out_writer *w, int type, int code, int value)
{
    if (w->failed) return -1;
    if (w->n >= OUT_EV_MAX) {
        if (out_flush(w) != 0) return -1;
    }
    struct input_event *ev = &w->ev[w->n++];
    memset(ev, 0, sizeof(*ev));
    ev->type = (uint16_t)type;
    ev->code = (uint16_t)code;
    ev->value = value;
    return 0;
}

typedef struct {
    pf_ctx pfc;
    pf_casual_ctx casual;
    pf_config cfg;
    pf_casual_config ccfg;
    int profile;
    int bypass;
    int verbose;

    int ui_fd;
    out_writer outw;
    int in_fd;
    int slotmax;

    out_slot_state out[MAX_SLOTS];
    int btn_down;

    log_track logs[512];
    int n_logs;
    int log_next;

    int active_inputs; /* 当前帧活跃触点数，用于延迟 profile 切换与配置重载 */

    uint64_t frames, frames_touch, points_in, points_out, points_drop, points_hold;
    uint64_t proc_sum_ns, proc_max_ns;
    uint64_t palm_mode_entries;
    int last_palm_mode;
} daemon_t;

static const char *verdict_str(int v) { return v ? "DROP" : "KEEP"; }

static void verbose_log(daemon_t *d, int64_t t_ms, const pf_decision *dec, int palm_mode)
{
    if (!d->verbose) return;
    log_track *lt = NULL;
    for (int i = 0; i < d->n_logs; i++)
        if (d->logs[i].id == dec->pt.id) { lt = &d->logs[i]; break; }
    if (!lt) {
        if (d->n_logs < 512) lt = &d->logs[d->n_logs++];
        else { lt = &d->logs[d->log_next++ % 512]; }
        lt->id = dec->pt.id;
        lt->last_verdict = -1;
        lt->last_reason = -1;
        lt->last_emitted = -1;
    }
    int v = (dec->verdict == PF_VERDICT_KEEP) ? 0 : 1;
    int em = dec->emitted ? 1 : 0;
    if (lt->last_verdict == v && lt->last_reason == (int)dec->reason &&
        lt->last_emitted == em) return;
    lt->last_verdict = v;
    lt->last_reason = (int)dec->reason;
    lt->last_emitted = em;
    fprintf(stdout, "[%lld] id=%d s=%d maj=%d (%d,%d) %s/%s palm=%d out=%d hold=%d w=%d st=%d age=%d edge=%d ghost=%d\n",
            (long long)t_ms, dec->pt.id, dec->pt.slot, dec->pt.maj,
            dec->pt.x, dec->pt.y, verdict_str(v), pf_reason_str(dec->reason),
            palm_mode, dec->emitted, dec->withheld,
            dec->feat.palm_weight, dec->feat.sticky, dec->feat.track_age_frames,
            dec->feat.edge_gesture, dec->feat.ghost);
    fflush(stdout);
}

static void release_slot(daemon_t *d, int slot)
{
    if (!d->out[slot].active) return;
    out_emit(&d->outw, EV_ABS, ABS_MT_SLOT, slot);
    out_emit(&d->outw, EV_ABS, ABS_MT_TRACKING_ID, -1);
    d->out[slot].active = 0;
    d->out[slot].id = -1;
}

static void release_all(daemon_t *d)
{
    if (d->outw.fd < 0) return;
    for (int i = 0; i < d->slotmax + 1 && i < MAX_SLOTS; i++) release_slot(d, i);
    if (d->btn_down) {
        out_emit(&d->outw, EV_KEY, BTN_TOUCH, 0);
        out_emit(&d->outw, EV_KEY, BTN_TOOL_FINGER, 0);
        d->btn_down = 0;
    }
    out_emit(&d->outw, EV_SYN, SYN_REPORT, 0);
    out_flush(&d->outw);
}

static int process_frame(daemon_t *d, int64_t t_ms,
                         const pf_point *pts, int n_pts)
{
    uint64_t t0 = now_ns();
    pf_result res;
    memset(&res, 0, sizeof(res));

    if (!d->bypass) {
        int prc;
        if (d->profile == PROFILE_CASUAL) {
            prc = pf_casual_frame(&d->casual, t_ms, pts, n_pts, &res);
        } else {
            prc = pf_frame(&d->pfc, t_ms, pts, n_pts, &res);
        }
        if (prc != 0) {
            fprintf(stderr, "palmd: filter frame failed n=%d profile=%s\n",
                    n_pts, profile_name(d->profile));
            return -1;
        }
    } else {
        res.palm_mode = 0;
        for (int i = 0; i < n_pts; i++) {
            res.out[res.n_out++] = pts[i];
            res.n_decisions++;
            res.decisions[i].pt = pts[i];
        }
    }

    d->frames++;
    if (n_pts > 0) d->frames_touch++;
    d->points_in += (uint64_t)n_pts;
    d->points_out += (uint64_t)res.n_out;
    if (!d->bypass) {
        for (int i = 0; i < res.n_decisions; i++) {
            const pf_decision *dec = &res.decisions[i];
            verbose_log(d, t_ms, dec, res.palm_mode);
            if (dec->emitted) continue;
            if (dec->withheld) d->points_hold++;
            else d->points_drop++;
        }
        if (res.palm_mode && !d->last_palm_mode) d->palm_mode_entries++;
        d->last_palm_mode = res.palm_mode;
    }

    int has_target[MAX_SLOTS];
    pf_point target[MAX_SLOTS];
    memset(has_target, 0, sizeof(has_target));
    memset(target, 0, sizeof(target));
    for (int i = 0; i < res.n_out; i++) {
        int s = res.out[i].slot;
        if (s < 0 || s >= MAX_SLOTS) continue;
        has_target[s] = 1;
        target[s] = res.out[i];
    }

    int wrote = 0;
    int any_target = 0;

    for (int s = 0; s < MAX_SLOTS; s++) {
        if (!d->out[s].active) continue;
        if (!has_target[s] || target[s].id != d->out[s].id) {
            release_slot(d, s);
            wrote = 1;
        }
    }

    for (int s = 0; s < MAX_SLOTS; s++) {
        if (!has_target[s]) continue;
        pf_point *p = &target[s];
        any_target = 1;
        if (!d->out[s].active) {
            out_emit(&d->outw, EV_ABS, ABS_MT_SLOT, s);
            out_emit(&d->outw, EV_ABS, ABS_MT_TRACKING_ID, p->id);
            out_emit(&d->outw, EV_ABS, ABS_MT_POSITION_X, p->x);
            out_emit(&d->outw, EV_ABS, ABS_MT_POSITION_Y, p->y);
            out_emit(&d->outw, EV_ABS, ABS_MT_TOUCH_MAJOR, p->maj);
            out_emit(&d->outw, EV_ABS, ABS_MT_PRESSURE, 1);
            d->out[s].active = 1;
            d->out[s].id = p->id;
            d->out[s].x = p->x; d->out[s].y = p->y; d->out[s].maj = p->maj;
            wrote = 1;
        } else {
            if (d->out[s].x != p->x || d->out[s].y != p->y ||
                d->out[s].maj != p->maj) {
                out_emit(&d->outw, EV_ABS, ABS_MT_SLOT, s);
                if (d->out[s].x != p->x) out_emit(&d->outw, EV_ABS, ABS_MT_POSITION_X, p->x);
                if (d->out[s].y != p->y) out_emit(&d->outw, EV_ABS, ABS_MT_POSITION_Y, p->y);
                if (d->out[s].maj != p->maj) out_emit(&d->outw, EV_ABS, ABS_MT_TOUCH_MAJOR, p->maj);
                d->out[s].x = p->x; d->out[s].y = p->y; d->out[s].maj = p->maj;
                wrote = 1;
            }
        }
    }

    if (any_target != d->btn_down) {
        out_emit(&d->outw, EV_KEY, BTN_TOUCH, any_target ? 1 : 0);
        out_emit(&d->outw, EV_KEY, BTN_TOOL_FINGER, any_target ? 1 : 0);
        d->btn_down = any_target;
        wrote = 1;
    }

    if (wrote) out_emit(&d->outw, EV_SYN, SYN_REPORT, 0);
    if (out_flush(&d->outw) != 0) return -1;

    uint64_t dt = now_ns() - t0;
    d->proc_sum_ns += dt;
    if (dt > d->proc_max_ns) d->proc_max_ns = dt;
    return 0;
}

static void apply_reload_request(daemon_t *d)
{
    if (!g_reload_request) return;
    if (d->active_inputs > 0) return;
    g_reload_request = 0;
    pf_config cfg;
    load_base_config(&cfg);
    cfg.edge_x_max = d->cfg.edge_x_max;
    cfg.edge_y_max = d->cfg.edge_y_max;
    d->cfg = cfg;
    release_all(d);
    pf_init(&d->pfc, &d->cfg);
    pf_casual_init(&d->casual, &d->ccfg);
    fprintf(stdout, "palmd: config reloaded edge_band=%d zone_r=%d..%d fringe=%d core=%d decay=%lld hold=%lld\n",
            d->cfg.edge_band, d->cfg.zone_r_min, d->cfg.zone_r_max,
            d->cfg.w_fringe, d->cfg.w_core,
            (long long)d->cfg.weight_decay_ms, (long long)d->cfg.palm_hold_ms);
    fflush(stdout);
}

static void apply_mode_request(daemon_t *d)
{
    sig_atomic_t req = g_mode_request;
    if (req < 0) return;
    if (req == d->profile) { g_mode_request = -1; return; }
    if (d->active_inputs > 0) return;
    g_mode_request = -1;

    d->profile = (int)req;
    release_all(d);
    pf_init(&d->pfc, &d->cfg);
    pf_casual_init(&d->casual, &d->ccfg);
    fprintf(stdout, "palmd: profile switched to %s\n", profile_name(d->profile));
    fflush(stdout);
}

static void usage(const char *prog)
{
    fprintf(stderr,
        "usage: %s [options]\n"
        "  -i <path>   input device (default: auto find NVTCapacitiveTouchScreen)\n"
        "  -n <name>   virtual uinput device name (default palmd-filtered-touch)\n"
        "  -m <mode>   initial profile: full (default) | casual\n"
        "  -B          bypass filter (forward all input points)\n"
        "  -v          verbose decision log\n"
        "  -r <file>   record raw input events (evrec format) to file\n"
        "  config      optional: " ALGO_CONF_PATH " (key=value; SIGHUP reloads)\n"
        "  -H <n>      T_PALM_HARD (default 20)\n"
        "  -L <n>      T_PALM_LOW (default 16)\n"
        "  -P <n>      T_PEN_MAX (default 10)\n"
        "  -R <n>      ZONE_R_MIN (default 26000)\n"
        "  -M <n>      ZONE_R_MAX (default 65000)\n"
        "  -D <n>      WEIGHT_DECAY_MS (default 300)\n"
        "  -T <n>      PALM_HOLD_MS (default 400)\n"
        "  -W <n>      PENDING_FRAMES (default 2)\n"
        "  -S <n>      STICKY_PEN_FRAMES (default 5)\n"
        "  --wait-idle <ms>  wait until event10 MT slots idle (exit 0/1/2), 不启动过滤\n",
        prog);
}

int main(int argc, char **argv)
{
    /* 辅助模式改名并忽略 USR/HUP，防止被 pidof palmd-arm64 误命中。 */
    int is_helper = 0;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--guard") == 0 || strcmp(argv[i], "--wait-idle") == 0 ||
            strncmp(argv[i], "--wait-idle=", 12) == 0) {
            is_helper = 1;
            break;
        }
    }
    if (is_helper) {
        if (argc > 0) argv[0] = (char *)"palmd-helper";
#ifdef __linux__
        prctl(PR_SET_NAME, "palmd-helper", 0, 0, 0);
#endif
        signal(SIGUSR1, SIG_IGN);
        signal(SIGUSR2, SIG_IGN);
        signal(SIGHUP, SIG_IGN);
    }

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--guard") == 0) {
            int t = (i + 1 < argc) ? atoi(argv[i + 1]) : 3000;
            int dash = -1;
            for (int j = i + 2; j < argc; j++) {
                if (strcmp(argv[j], "--") == 0) { dash = j; break; }
            }
            if (dash < 0 || dash + 1 >= argc) {
                fprintf(stderr, "palmd: usage: palmd-arm64 --guard <ms> -- <cmd> [args...]\n");
                return 2;
            }
            return run_guard((const char *const *)&argv[dash + 1], t);
        }
    }
    for (int i = 1; i < argc; i++) {
        int t = -1;
        if (strcmp(argv[i], "--wait-idle") == 0) {
            t = (i + 1 < argc) ? atoi(argv[i + 1]) : 3000;
        } else if (strncmp(argv[i], "--wait-idle=", 12) == 0) {
            t = atoi(argv[i] + 12);
        }
        if (t >= 0) {
            const char *wd = NULL;
            for (int j = 1; j + 1 < argc; j++) {
                if (strcmp(argv[j], "-i") == 0) wd = argv[j + 1];
            }
            return run_wait_idle(wd, t);
        }
    }

    const char *forced_in = NULL;
    const char *ui_name = "palmd-filtered-touch";
    const char *rec_path = NULL;
    const char *mode_name = "full";
    int profile = PROFILE_FULL;
    int bypass = 0, verbose = 0;
    pf_config cfg;
    pf_casual_config ccfg;
    load_base_config(&cfg);
    pf_casual_config_default(&ccfg);

    int opt;
    while ((opt = getopt(argc, argv, "i:n:m:Br:vH:L:P:R:M:D:T:W:S:h")) != -1) {
        switch (opt) {
        case 'i': forced_in = optarg; break;
        case 'n': ui_name = optarg; break;
        case 'm': mode_name = optarg; break;
        case 'B': bypass = 1; break;
        case 'v': verbose = 1; break;
        case 'r': rec_path = optarg; break;
        case 'H': cfg.t_palm_hard = atoi(optarg); break;
        case 'L': cfg.t_palm_low = atoi(optarg); break;
        case 'P': cfg.t_pen_max = atoi(optarg); break;
        case 'R': cfg.zone_r_min = atoi(optarg); break;
        case 'M': cfg.zone_r_max = atoi(optarg); break;
        case 'D': cfg.weight_decay_ms = atoll(optarg); break;
        case 'T': cfg.palm_hold_ms = atoll(optarg); break;
        case 'W': cfg.pending_frames = atoi(optarg); break;
        case 'S': cfg.sticky_pen_frames = atoi(optarg); break;
        case 'h': usage(argv[0]); return 0;
        default: usage(argv[0]); return 2;
        }
    }
    if (strcmp(mode_name, "casual") == 0) profile = PROFILE_CASUAL;
    else if (strcmp(mode_name, "full") == 0 || strcmp(mode_name, "pen") == 0) profile = PROFILE_FULL;
    else {
        fprintf(stderr, "palmd: unknown mode '%s' (use full|casual)\n", mode_name);
        return 2;
    }

    setvbuf(stdout, NULL, _IOLBF, 0);

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = on_signal;
    sigaction(SIGINT, &sa, NULL);
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGUSR1, &sa, NULL);
    sigaction(SIGUSR2, &sa, NULL);
    sigaction(SIGHUP, &sa, NULL);
    signal(SIGPIPE, SIG_IGN);

    char in_path[128];
    find_input_device(in_path, sizeof(in_path), forced_in);

    int tmpfd = open(in_path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (tmpfd < 0) {
        fprintf(stderr, "open input %s failed: %s\n", in_path, strerror(errno));
        return 1;
    }
    abs_caps caps;
    query_abs_caps(tmpfd, &caps);
    int xmax = caps.x.maximum, ymax = caps.y.maximum, majmax = caps.maj.maximum;
    int slotmax = caps.slot.maximum;
    char in_name[256] = {0};
    ioctl(tmpfd, EVIOCGNAME(sizeof(in_name) - 1), in_name);
    close(tmpfd);
    cfg.edge_x_max = xmax;
    cfg.edge_y_max = ymax;
    ccfg.edge_band = DEFAULT_CASUAL_EDGE_BAND;
    ccfg.edge_max_maj = DEFAULT_CASUAL_EDGE_MAX_MAJ;
    ccfg.edge_x_max = xmax;
    ccfg.edge_y_max = ymax;

    fprintf(stdout, "palmd: input=%s name=\"%s\" x=%d y=%d maj=%d slots=%d bypass=%d\n",
            in_path, in_name, xmax, ymax, majmax, slotmax, bypass);

    /* 先等物理屏空闲并 grab，再创建虚拟屏，避免 InputReader 收到半截物理事件。 */
    int in_fd = open(in_path, O_RDWR | O_CLOEXEC);
    if (in_fd < 0) in_fd = open(in_path, O_RDONLY | O_CLOEXEC);
    if (in_fd < 0) {
        fprintf(stderr, "open input %s failed: %s\n", in_path, strerror(errno));
        return 1;
    }
    int clkid = CLOCK_MONOTONIC;
    int mono_ts = (ioctl(in_fd, EVIOCSCLOCKID, &clkid) == 0);

    /* 超时 2s 仍忙按内核残留槽位处理，清理后重试。 */
    int widle = wait_raw_idle(in_fd, slotmax, 2000);
    if (widle == 1) {
        fprintf(stderr, "palmd: raw slots busy >2s, clearing stale slots\n");
        release_stale_slots_fd(in_fd, slotmax);
        usleep(50 * 1000);
        widle = wait_raw_idle(in_fd, slotmax, 1000);
    }
    if (widle == -2) {
        close(in_fd);
        return 0;
    }
    if (widle < 0) {
        fprintf(stderr, "palmd: idle gate query failed (%s), proceed\n", strerror(errno));
    }
    if (ioctl(in_fd, EVIOCGRAB, (void *)1) < 0) {
        fprintf(stderr, "EVIOCGRAB %s failed: %s\n", in_path, strerror(errno));
        close(in_fd);
        return 1;
    }

    int ui_fd = create_uinput(ui_name, &caps);
    if (ui_fd < 0) {
        fprintf(stderr, "create uinput failed: %s\n", strerror(errno));
        reset_phys_pressure_fd(in_fd, slotmax);
        ioctl(in_fd, EVIOCGRAB, (void *)0);
        close(in_fd);
        return 1;
    }
    fprintf(stdout, "palmd: uinput \"%s\" created\n", ui_name);

    /* 等 InputReader 打开新虚拟设备，并丢弃等待期间缓冲的旧事件。 */
    usleep(300 * 1000);
    {
        int fl = fcntl(in_fd, F_GETFL, 0);
        if (fl >= 0) {
            fcntl(in_fd, F_SETFL, fl | O_NONBLOCK);
            struct input_event drain_buf[64];
            while (read(in_fd, drain_buf, sizeof(drain_buf)) > 0) { }
            fcntl(in_fd, F_SETFL, fl);
        }
    }
    fprintf(stdout, "palmd: grabbed %s, filtering active profile=%s (H=%d L=%d P=%d R=%d..%d D=%lld T=%lld W=%d S=%d edge=%d/%d xmax=%d ymax=%d)\n",
            in_path, profile_name(profile),
            cfg.t_palm_hard, cfg.t_palm_low, cfg.t_pen_max,
            cfg.zone_r_min, cfg.zone_r_max, (long long)cfg.weight_decay_ms,
            (long long)cfg.palm_hold_ms, cfg.pending_frames, cfg.sticky_pen_frames,
            cfg.edge_band, cfg.edge_max_maj, cfg.edge_x_max, cfg.edge_y_max);
    fflush(stdout);

    FILE *rec_fp = NULL;
    uint64_t rec_start = now_ms();
    if (rec_path) {
        rec_fp = fopen(rec_path, "w");
        if (!rec_fp) fprintf(stderr, "open rec %s failed: %s\n", rec_path, strerror(errno));
        else { static char recbuf[1 << 16]; setvbuf(rec_fp, recbuf, _IOFBF, sizeof(recbuf)); }
    }

    daemon_t *d = calloc(1, sizeof(daemon_t));
    if (!d) { ioctl(in_fd, EVIOCGRAB, (void *)0); close(in_fd); ioctl(ui_fd, UI_DEV_DESTROY); close(ui_fd); return 1; }
    d->cfg = cfg;
    d->ccfg = ccfg;
    d->profile = profile;
    pf_init(&d->pfc, &d->cfg);
    pf_casual_init(&d->casual, &d->ccfg);
    d->bypass = bypass;
    d->verbose = verbose;
    d->outw.fd = ui_fd;
    d->ui_fd = ui_fd;
    d->in_fd = in_fd;
    d->slotmax = slotmax < MAX_SLOTS ? slotmax : MAX_SLOTS - 1;
    for (int i = 0; i < MAX_SLOTS; i++) { d->out[i].id = -1; }

    in_slot_state slots[MAX_SLOTS];
    memset(slots, 0, sizeof(slots));
    for (int i = 0; i < MAX_SLOTS; i++) slots[i].id = -1;
    int cur_slot = 0;
    sync_in_slots(in_fd, d->slotmax, slots, &cur_slot);

    int lost = 0; /* SYN_DROPPED 后置位，等待下一个 SYN_REPORT 重同步 */

    struct input_event evbuf[64];
    int rc = 0;
    uint64_t stop_ms = 0;
    /* g_stop==1 时等活跃触点抬起再退出（最多 1s 兜底）；g_stop>=2 立即退出。 */
    while (1) {
        if (g_stop >= 2) break;
        if (g_stop == 1) {
            if (stop_ms == 0) stop_ms = now_ms();
            if (d->active_inputs == 0 || now_ms() - stop_ms >= 1000) break;
        }
        apply_mode_request(d);
        apply_reload_request(d);
        struct pollfd pfd;
        memset(&pfd, 0, sizeof(pfd));
        pfd.fd = in_fd;
        pfd.events = POLLIN;
        int pto = (g_stop == 1) ? 100 : 500;
        int pr = poll(&pfd, 1, pto);
        if (pr == 0) {
            /* 空闲时若内核槽位仍 active，清理 HAL 重启遗留的残留槽位。 */
            if (d->active_inputs == 0) {
                int32_t kid[MAX_SLOTS];
                for (int i = 0; i < MAX_SLOTS; i++) kid[i] = -1;
                if (read_slot_ids(in_fd, d->slotmax, kid) == 0) {
                    for (int i = 0; i <= d->slotmax; i++) {
                        if (kid[i] >= 0) {
                            fprintf(stderr, "palmd: clearing stale raw slot %d id=%d\n", i, kid[i]);
                            release_stale_slots_fd(in_fd, d->slotmax);
                            break;
                        }
                    }
                }
            }
            continue;
        }
        if (pr < 0) {
            if (errno == EINTR) continue;
            fprintf(stderr, "poll input failed: %s\n", strerror(errno));
            rc = 1;
            break;
        }
        ssize_t n = read(in_fd, evbuf, sizeof(evbuf));
        if (n < 0) {
            if (errno == EINTR || errno == EAGAIN) continue;
            fprintf(stderr, "read input failed: %s\n", strerror(errno));
            rc = 1;
            break;
        }
        if (n == 0) continue;
        size_t cnt = (size_t)n / sizeof(struct input_event);
        for (size_t i = 0; i < cnt; i++) {
            struct input_event *ev = &evbuf[i];
            if (rec_fp) {
                int64_t ems = ev_time_ms(ev, mono_ts);
                int64_t rel = ems >= (int64_t)rec_start ? (ems - (int64_t)rec_start) : 0;
                double rt = (double)rel / 1000.0;
                fprintf(rec_fp, "%.3f %u %u %d\n", rt, (unsigned)ev->type,
                        (unsigned)ev->code, ev->value);
            }
            /* 内核缓冲溢出后跳过残缺事件，至下个 SYN_REPORT 整体重置再继续。 */
            if (ev->type == EV_SYN && ev->code == SYN_DROPPED) {
                lost = 1;
                if (verbose) {
                    fprintf(stdout, "palmd: SYN_DROPPED, waiting resync\n");
                    fflush(stdout);
                }
                continue;
            }
            if (lost) {
                if (ev->type == EV_SYN && ev->code == SYN_REPORT) {
                    lost = 0;
                    release_all(d);
                    memset(slots, 0, sizeof(slots));
                    for (int s = 0; s < MAX_SLOTS; s++) slots[s].id = -1;
                    cur_slot = 0;
                    sync_in_slots(in_fd, d->slotmax, slots, &cur_slot);
                    d->active_inputs = 0;
                    d->last_palm_mode = 0;
                    memset(d->logs, 0, sizeof(d->logs));
                    d->n_logs = 0;
                    d->log_next = 0;
                    pf_init(&d->pfc, &d->cfg);
                    pf_casual_init(&d->casual, &d->ccfg);
                    if (d->outw.failed) { rc = 1; g_stop = 2; break; }
                    if (verbose) {
                        fprintf(stdout, "palmd: resynced after SYN_DROPPED\n");
                        fflush(stdout);
                    }
                }
                continue;
            }
            if (ev->type == EV_ABS) {
                int code = ev->code, val = ev->value;
                if (code == ABS_MT_SLOT) {
                    if (val >= 0 && val < MAX_SLOTS) cur_slot = val;
                } else if (cur_slot >= 0 && cur_slot < MAX_SLOTS) {
                    in_slot_state *s = &slots[cur_slot];
                    if (code == ABS_MT_TRACKING_ID) {
                        /* MT-B 语义下内核对 TOUCH_MAJOR 去重且抬手未必归零，不清空 s->maj。 */
                        s->id = (val == -1) ? -1 : val;
                    } else if (code == ABS_MT_POSITION_X) s->x = val;
                    else if (code == ABS_MT_POSITION_Y) s->y = val;
                    else if (code == ABS_MT_TOUCH_MAJOR) s->maj = val;
                    else if (code == ABS_MT_PRESSURE) s->pressure = val;
                }
            } else if (ev->type == EV_KEY && is_wake_key(ev->code)) {
                /* 唤醒键立即独立同步；其余按键由过滤输出合成。 */
                out_emit(&d->outw, EV_KEY, ev->code, ev->value);
                out_emit(&d->outw, EV_SYN, SYN_REPORT, 0);
                if (out_flush(&d->outw) != 0) { rc = 1; g_stop = 2; break; }
                if (d->verbose) {
                    fprintf(stdout, "palmd: wake key code=%d value=%d forwarded\n",
                            ev->code, ev->value);
                    fflush(stdout);
                }
            } else if (ev->type == EV_SYN && ev->code == SYN_REPORT) {
                pf_point pts[PF_MAX_POINTS];
                int np = 0;
                for (int s = 0; s < MAX_SLOTS; s++) {
                    if (slots[s].id >= 0 && np < PF_MAX_POINTS) {
                        pts[np].id = slots[s].id;
                        pts[np].slot = s;
                        pts[np].x = slots[s].x;
                        pts[np].y = slots[s].y;
                        pts[np].maj = slots[s].maj > 0 ? slots[s].maj : 1;
                        np++;
                    }
                }
                d->active_inputs = np;
                if (np == 0) {
                    apply_mode_request(d);
                    apply_reload_request(d);
                }
                if (process_frame(d, ev_time_ms(ev, mono_ts), pts, np) != 0) {
                    rc = 1;
                    g_stop = 2;
                }
            }
        }
    }

    fprintf(stdout, "palmd: stopping (signal), releasing...\n");
    release_all(d);
    /* 关闭 in_fd 前确保物理屏空闲，避免把残留槽位留给后续流程。 */
    if (d->in_fd >= 0) {
        int wr = wait_raw_idle_exit(d->in_fd, d->slotmax, 1000);
        if (wr != 0) {
            release_stale_slots_fd(d->in_fd, d->slotmax);
            usleep(20 * 1000);
            wr = wait_raw_idle_exit(d->in_fd, d->slotmax, 500);
            if (wr != 0) fprintf(stderr, "palmd: exit idle wait rc=%d, release anyway\n", wr);
        }
        reset_phys_pressure_fd(d->in_fd, d->slotmax);
        ioctl(d->in_fd, EVIOCGRAB, (void *)0);
    }
    usleep(50 * 1000);

    double avg_us = d->frames ? (double)d->proc_sum_ns / d->frames / 1000.0 : 0.0;
    fprintf(stdout,
        "palmd stats: frames=%llu touch_frames=%llu pts_in=%llu out=%llu drop=%llu hold=%llu "
        "palm_entries=%llu proc_avg_us=%.2f proc_max_us=%.2f\n",
        (unsigned long long)d->frames, (unsigned long long)d->frames_touch,
        (unsigned long long)d->points_in, (unsigned long long)d->points_out,
        (unsigned long long)d->points_drop, (unsigned long long)d->points_hold,
        (unsigned long long)d->palm_mode_entries,
        avg_us, (double)d->proc_max_ns / 1000.0);

    if (rec_fp) { fclose(rec_fp); rec_fp = NULL; }
    ioctl(ui_fd, UI_DEV_DESTROY);
    close(ui_fd);
    close(in_fd);
    free(d);
    return rc;
}
