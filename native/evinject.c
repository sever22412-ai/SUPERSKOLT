/* evinject: виртуальный мультитач (протокол B) через /dev/input/eventX.
 * Управление через stdin (строки):
 *   SCR w h rot | F x y | C x y | SPD pxps | RNG px | YINV 0/1 | FIRE 0/1 | ROT n
 *   CONT | SWEEP | STOP | INFO | PING | QUIT
 * Статус в stdout: READY ... / ERR CODE ... ; подробный лог: /data/local/tmp/superskolt.log
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <poll.h>
#include <time.h>
#include <stdarg.h>
#include <sys/ioctl.h>
#include <linux/input.h>

#define LOGPATH "/data/local/tmp/superskolt.log"
#define LBITS (8 * sizeof(unsigned long))
#define TESTBIT(arr, b) (((arr)[(b) / LBITS] >> ((b) % LBITS)) & 1UL)

static FILE *lg;
static double t0;

static double now_s(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec / 1e9;
}

static void L(const char *fmt, ...) {
    va_list a;
    if (!lg) return;
    fprintf(lg, "[%8.3f] ", now_s() - t0);
    va_start(a, fmt);
    vfprintf(lg, fmt, a);
    va_end(a);
    fputc('\n', lg);
    fflush(lg);
}

static void OUT(const char *fmt, ...) {
    char b[600];
    va_list a;
    va_start(a, fmt);
    vsnprintf(b, sizeof b, fmt, a);
    va_end(a);
    printf("%s\n", b);
    fflush(stdout);
    L("OUT %s", b);
}

/* ---------- устройство ---------- */
typedef struct {
    int minx, maxx, miny, maxy, maxslot;
    int press, major, btn, maxpress, maxmajor, minpress, minmajor;
    char name[128];
} Dev;

static Dev D;
static int fd = -1;
static char devpath[64];
static int pressv = 60, majorv = 6;
static int slotOf[2] = {8, 9};

/* возвращает score (>0 = годится) и заполняет *o */
static int probe(int f, const char *path, Dev *o) {
    unsigned long abs[ABS_MAX / LBITS + 1];
    unsigned long key[KEY_MAX / LBITS + 1];
    unsigned long prop[INPUT_PROP_MAX / LBITS + 1];
    struct input_absinfo ax, ay, as, ai;
    int score = 1;

    memset(o, 0, sizeof *o);
    memset(abs, 0, sizeof abs);
    memset(key, 0, sizeof key);
    memset(prop, 0, sizeof prop);

    if (ioctl(f, EVIOCGNAME(sizeof o->name - 1), o->name) < 0) strcpy(o->name, "?");
    if (ioctl(f, EVIOCGBIT(EV_ABS, sizeof abs), abs) < 0) {
        L("%s (%s): no EV_ABS (%s)", path, o->name, strerror(errno));
        return 0;
    }
    if (!TESTBIT(abs, ABS_MT_POSITION_X) || !TESTBIT(abs, ABS_MT_POSITION_Y) || !TESTBIT(abs, ABS_MT_SLOT)) {
        L("%s (%s): skip, no MT X/Y/SLOT", path, o->name);
        return 0;
    }
    if (ioctl(f, EVIOCGABS(ABS_MT_POSITION_X), &ax) < 0 || ioctl(f, EVIOCGABS(ABS_MT_POSITION_Y), &ay) < 0 ||
        ioctl(f, EVIOCGABS(ABS_MT_SLOT), &as) < 0) {
        L("%s: EVIOCGABS failed: %s", path, strerror(errno));
        return 0;
    }
    L("%s (%s): X %d..%d Y %d..%d slots 0..%d", path, o->name, ax.minimum, ax.maximum, ay.minimum, ay.maximum, as.maximum);
    if (ax.maximum <= 100 || ay.maximum <= 100) {
        L("%s: skip, maximum <= 100", path);
        return 0;
    }
    o->minx = ax.minimum; o->maxx = ax.maximum;
    o->miny = ay.minimum; o->maxy = ay.maximum;
    o->maxslot = as.maximum;

    if (TESTBIT(abs, ABS_MT_PRESSURE) && ioctl(f, EVIOCGABS(ABS_MT_PRESSURE), &ai) >= 0) {
        o->press = 1; o->maxpress = ai.maximum; o->minpress = ai.minimum;
    }
    if (TESTBIT(abs, ABS_MT_TOUCH_MAJOR) && ioctl(f, EVIOCGABS(ABS_MT_TOUCH_MAJOR), &ai) >= 0) {
        o->major = 1; o->maxmajor = ai.maximum; o->minmajor = ai.minimum;
    }
    if (ioctl(f, EVIOCGBIT(EV_KEY, sizeof key), key) >= 0 && TESTBIT(key, BTN_TOUCH)) o->btn = 1;
    if (ioctl(f, EVIOCGPROP(sizeof prop), prop) >= 0 && TESTBIT(prop, INPUT_PROP_DIRECT)) score += 10;
    if (strcasestr(o->name, "touchscreen")) score += 5;
    else if (strcasestr(o->name, "touch")) score += 2;
    if (strcasestr(o->name, "pad") || strcasestr(o->name, "pen") || strcasestr(o->name, "stylus")) score -= 4;
    if (score < 1) score = 1;
    return score;
}

static int proc_fallback(void) {
    FILE *fp = fopen("/proc/bus/input/devices", "r");
    char line[512], name[128] = "", ev[64] = "";
    int res = -1;
    if (!fp) {
        L("fallback: cannot open /proc/bus/input/devices: %s", strerror(errno));
        return -1;
    }
    for (;;) {
        char *r = fgets(line, sizeof line, fp);
        if (r && line[0] != '\n') {
            if (!strncmp(line, "N: Name=", 8)) snprintf(name, sizeof name, "%s", line + 8);
            else if (!strncmp(line, "H: Handlers=", 12)) {
                char *e = strstr(line, "event");
                if (e) snprintf(ev, sizeof ev, "/dev/input/event%d", atoi(e + 5));
            }
            continue;
        }
        if (ev[0] && strcasestr(name, "touch")) {
            int f = open(ev, O_RDWR | O_CLOEXEC);
            if (f >= 0) {
                Dev t;
                if (probe(f, ev, &t) > 0) {
                    D = t;
                    snprintf(devpath, sizeof devpath, "%s", ev);
                    res = f;
                    break;
                }
                close(f);
            } else {
                L("fallback: open %s: %s", ev, strerror(errno));
            }
        }
        name[0] = 0;
        ev[0] = 0;
        if (!r) break;
    }
    fclose(fp);
    return res;
}

/* >=0 fd; -1 нет тачскрина; -2 нет доступа */
static int pick_device(void) {
    int best = -1, bestscore = 0, eacces = 0, i;
    for (i = 0; i < 64; i++) {
        char p[64];
        Dev t;
        int f, sc;
        snprintf(p, sizeof p, "/dev/input/event%d", i);
        f = open(p, O_RDWR | O_CLOEXEC);
        if (f < 0) {
            if (errno != ENOENT) {
                L("open %s: %s", p, strerror(errno));
                if (errno == EACCES || errno == EPERM) eacces = 1;
            }
            continue;
        }
        sc = probe(f, p, &t);
        if (sc > bestscore) {
            if (best >= 0) close(best);
            best = f;
            bestscore = sc;
            D = t;
            snprintf(devpath, sizeof devpath, "%s", p);
        } else {
            close(f);
        }
    }
    if (best >= 0) return best;
    L("scan found nothing, trying /proc/bus/input/devices");
    best = proc_fallback();
    if (best >= 0) return best;
    return eacces ? -2 : -1;
}

/* ---------- состояние ---------- */
static int scrw = 2400, scrh = 1080, rot = 1, yinv = 0, fire_on = 1;
static int fx, fy, cx, cy;
static double spd = 120.0;
static int rng = 400;
static int mode = 0; /* 0 idle, 1 cont, 2 sweep */
static double yoff = 0, lastt = 0;
static int act[2], tid[2], tidn = 20000;
static int werr = 0, frames = 0;

static struct input_event buf[96];
static int nb;

static void ev(int t, int c, int v) {
    if (nb >= 96) return;
    buf[nb].type = t;
    buf[nb].code = c;
    buf[nb].value = v;
    nb++;
}

static void flush_ev(void) {
    ssize_t n, w;
    if (!nb) return;
    n = (ssize_t)(nb * sizeof(buf[0]));
    w = write(fd, buf, n);
    if (w != n) {
        werr++;
        if (werr < 20) L("write failed %zd/%zd errno=%d (%s)", w, n, errno, strerror(errno));
        if (werr == 1) OUT("ERR WRITE write() -> %s", strerror(errno));
    } else if (frames < 6) {
        L("frame ok: %d events", nb);
    }
    frames++;
    nb = 0;
}

static int clampi(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

/* экранные координаты (в текущей ориентации) -> сырые координаты тачскрина,
 * формулы обратны TouchInputMapper::cookPointerData из Android InputReader */
static void map_xy(int sx, int sy, int *rx, int *ry) {
    double w = scrw > 0 ? scrw : 1, h = scrh > 0 ? scrh : 1;
    double rxr = D.maxx - D.minx, ryr = D.maxy - D.miny;
    double x, y;
    switch (rot) {
    case 1: x = D.maxx - sy * rxr / h; y = D.miny + sx * ryr / w; break;
    case 2: x = D.maxx - sx * rxr / w; y = D.maxy - sy * ryr / h; break;
    case 3: x = D.minx + sy * rxr / h; y = D.maxy - sx * ryr / w; break;
    default: x = D.minx + sx * rxr / w; y = D.miny + sy * ryr / h; break;
    }
    *rx = clampi((int)(x + 0.5), D.minx, D.maxx);
    *ry = clampi((int)(y + 0.5), D.miny, D.maxy);
}

static int anyact(void) { return act[0] || act[1]; }

static void put_xy(int sx, int sy) {
    int rx, ry;
    map_xy(sx, sy, &rx, &ry);
    ev(EV_ABS, ABS_MT_POSITION_X, rx);
    ev(EV_ABS, ABS_MT_POSITION_Y, ry);
    if (D.press) ev(EV_ABS, ABS_MT_PRESSURE, pressv);
    if (D.major) ev(EV_ABS, ABS_MT_TOUCH_MAJOR, majorv);
}

static void down(int i, int sx, int sy) {
    if (act[i]) return;
    ev(EV_ABS, ABS_MT_SLOT, slotOf[i]);
    tid[i] = tidn++;
    if (tidn > 60000) tidn = 20000;
    ev(EV_ABS, ABS_MT_TRACKING_ID, tid[i]);
    put_xy(sx, sy);
    if (D.btn && !anyact()) ev(EV_KEY, BTN_TOUCH, 1);
    act[i] = 1;
    ev(EV_SYN, SYN_REPORT, 0);
    flush_ev();
}

static void move(int i, int sx, int sy) {
    if (!act[i]) return;
    ev(EV_ABS, ABS_MT_SLOT, slotOf[i]);
    put_xy(sx, sy);
    ev(EV_SYN, SYN_REPORT, 0);
    flush_ev();
}

static void up_nf(int i) {
    if (!act[i]) return;
    ev(EV_ABS, ABS_MT_SLOT, slotOf[i]);
    ev(EV_ABS, ABS_MT_TRACKING_ID, -1);
    act[i] = 0;
    if (D.btn && !anyact()) ev(EV_KEY, BTN_TOUCH, 0);
}

static void up(int i) {
    up_nf(i);
    if (nb) {
        ev(EV_SYN, SYN_REPORT, 0);
        flush_ev();
    }
}

static void release_all(void) {
    up_nf(0);
    up_nf(1);
    if (nb) {
        ev(EV_SYN, SYN_REPORT, 0);
        flush_ev();
    }
}

static void stop_all(void) {
    release_all();
    mode = 0;
    yoff = 0;
}

static void start_cont(void) {
    release_all();
    mode = 1;
    yoff = 0;
    lastt = now_s();
    if (fire_on) down(0, fx, fy);
    L("CONT start fire=%d F=%d,%d C=%d,%d spd=%.0f rng=%d yinv=%d rot=%d scr=%dx%d", fire_on, fx, fy, cx, cy, spd, rng, yinv, rot, scrw, scrh);
}

static void start_sweep(void) {
    if (mode == 1) { OUT("INFO busy (CONT active)"); return; }
    release_all();
    mode = 2;
    yoff = 0;
    lastt = now_s();
    L("SWEEP start C=%d,%d rng=%d yinv=%d rot=%d", cx, cy, rng, yinv, rot);
}

static void tick(void) {
    double t = now_s(), dt = t - lastt, v;
    int off, sy;
    lastt = t;
    if (!mode) return;
    if (dt > 0.1) dt = 0.1;
    if (!act[1]) {
        yoff = 0;
        down(1, cx, cy);
        return;
    }
    v = (mode == 2) ? 500.0 : spd;
    yoff += v * dt;
    if (yoff >= rng) {
        up(1);
        if (mode == 2) {
            mode = 0;
            OUT("INFO SWEEP_DONE");
        }
        return;
    }
    off = (int)yoff;
    sy = clampi(cy + (yinv ? -off : off), 0, scrh - 1);
    move(1, cx, sy);
}

static void cmd(char *line) {
    char *tok[8], *p;
    int n = 0;
    for (p = strtok(line, " \t\r\n"); p && n < 8; p = strtok(NULL, " \t\r\n")) tok[n++] = p;
    if (!n) return;
    if (strcmp(tok[0], "PING") != 0) L("CMD %s %s %s %s", tok[0], n > 1 ? tok[1] : "", n > 2 ? tok[2] : "", n > 3 ? tok[3] : "");
    if (!strcmp(tok[0], "CONT")) start_cont();
    else if (!strcmp(tok[0], "SWEEP")) start_sweep();
    else if (!strcmp(tok[0], "STOP")) stop_all();
    else if (!strcmp(tok[0], "F") && n >= 3) { fx = atoi(tok[1]); fy = atoi(tok[2]); }
    else if (!strcmp(tok[0], "C") && n >= 3) { cx = atoi(tok[1]); cy = atoi(tok[2]); }
    else if (!strcmp(tok[0], "SCR") && n >= 4) {
        int w = atoi(tok[1]), h = atoi(tok[2]), r = atoi(tok[3]);
        if (w > 0 && h > 0) {
            if (mode && (w != scrw || h != scrh || r != rot)) stop_all();
            scrw = w; scrh = h; rot = r & 3;
        }
    }
    else if (!strcmp(tok[0], "ROT") && n >= 2) rot = atoi(tok[1]) & 3;
    else if (!strcmp(tok[0], "SPD") && n >= 2) { spd = atof(tok[1]); if (spd < 1) spd = 1; }
    else if (!strcmp(tok[0], "RNG") && n >= 2) { rng = atoi(tok[1]); if (rng < 20) rng = 20; }
    else if (!strcmp(tok[0], "YINV") && n >= 2) yinv = atoi(tok[1]) ? 1 : 0;
    else if (!strcmp(tok[0], "FIRE") && n >= 2) fire_on = atoi(tok[1]) ? 1 : 0;
    else if (!strcmp(tok[0], "INFO"))
        OUT("INFO mode=%d scr=%dx%d rot=%d yinv=%d fire=%d F=%d,%d C=%d,%d spd=%.0f rng=%d dev=%s writeerr=%d",
            mode, scrw, scrh, rot, yinv, fire_on, fx, fy, cx, cy, spd, rng, devpath, werr);
    else if (!strcmp(tok[0], "PING")) OUT("PONG");
    else if (!strcmp(tok[0], "QUIT")) { stop_all(); L("QUIT"); exit(0); }
    else L("unknown command: %s", tok[0]);
}

int main(void) {
    char inb[2048], tmp[512];
    int inl = 0;

    t0 = now_s();
    lg = fopen(LOGPATH, "w");
    setvbuf(stdout, NULL, _IOLBF, 0);
    L("start uid=%d gid=%d pid=%d", (int)getuid(), (int)getgid(), (int)getpid());

    fd = pick_device();
    if (fd == -2) { OUT("ERR EACCES нет доступа к /dev/input/event* (нужна группа input, uid=%d)", (int)getuid()); return 2; }
    if (fd < 0) { OUT("ERR NO_TOUCHSCREEN тачскрин не найден (см. лог)"); return 2; }

    if (D.press) {
        pressv = D.maxpress >= 60 ? 60 : (D.maxpress > 1 ? D.maxpress / 2 : 1);
        if (pressv < D.minpress) pressv = D.minpress;
    }
    if (D.major) {
        majorv = D.maxmajor >= 6 ? 6 : (D.maxmajor > 1 ? D.maxmajor : 1);
        if (majorv < D.minmajor) majorv = D.minmajor;
    }
    if (D.maxslot >= 9) { slotOf[0] = 8; slotOf[1] = 9; }
    else if (D.maxslot >= 1) { slotOf[0] = D.maxslot - 1; slotOf[1] = D.maxslot; }
    else { OUT("ERR NO_SLOTS у тачскрина только один слот"); return 2; }

    L("selected %s (%s) X %d..%d Y %d..%d slots %d,%d press=%d(%d) major=%d(%d) btn=%d",
      devpath, D.name, D.minx, D.maxx, D.miny, D.maxy, slotOf[0], slotOf[1], D.press, pressv, D.major, majorv, D.btn);
    OUT("READY dev=%s max=%dx%d slots=%d,%d press=%d major=%d name=%s",
        devpath, D.maxx, D.maxy, slotOf[0], slotOf[1], D.press, D.major, D.name);

    lastt = now_s();
    for (;;) {
        struct pollfd p = {0, POLLIN, 0};
        int r = poll(&p, 1, mode ? 8 : 250);
        if (r > 0) {
            if (p.revents & POLLIN) {
                ssize_t n = read(0, tmp, sizeof tmp);
                int i;
                if (n <= 0) { L("stdin closed"); break; }
                for (i = 0; i < n; i++) {
                    if (tmp[i] == '\n') {
                        inb[inl] = 0;
                        cmd(inb);
                        inl = 0;
                    } else if (inl < (int)sizeof inb - 1) {
                        inb[inl++] = tmp[i];
                    }
                }
            } else if (p.revents & (POLLHUP | POLLERR | POLLNVAL)) {
                L("stdin hup");
                break;
            }
        }
        tick();
    }
    stop_all();
    L("exit");
    return 0;
}
