#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <pthread.h>
#include <linux/input.h>
#include <sys/ioctl.h>

static int ev_fd = -1;
static int max_x = 1079, max_y = 2399;
static int min_x = 0, min_y = 0;
static volatile int stop_flag = 0;
static volatile int busy_worker = 0;

static void emit(int fd, int type, int code, int val) {
    struct input_event ie;
    memset(&ie, 0, sizeof(ie));
    ie.type = type;
    ie.code = code;
    ie.value = val;
    write(fd, &ie, sizeof(ie));
}

static int find_touchscreen() {
    char path[64];
    for (int i = 0; i < 32; i++) {
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDWR);
        if (fd < 0) continue;
        unsigned long absbits[(ABS_MAX / 8) + 2];
        memset(absbits, 0, sizeof(absbits));
        if (ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(absbits)), absbits) >= 0) {
            if ((absbits[ABS_MT_POSITION_X / 8] & (1UL << (ABS_MT_POSITION_X % 8))) &&
                (absbits[ABS_MT_POSITION_Y / 8] & (1UL << (ABS_MT_POSITION_Y % 8)))) {
                struct input_absinfo xi, yi;
                if (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_X), &xi) >= 0 &&
                    ioctl(fd, EVIOCGABS(ABS_MT_POSITION_Y), &yi) >= 0) {
                    if (xi.maximum > 100 && yi.maximum > 100) {
                        ev_fd = fd;
                        min_x = xi.minimum; max_x = xi.maximum;
                        min_y = yi.minimum; max_y = yi.maximum;
                        fprintf(stderr, "READY %s %d %d\n", path, max_x, max_y);
                        fflush(stderr);
                        return fd;
                    }
                }
            }
        }
        close(fd);
    }
    fprintf(stderr, "ERROR_NO_TOUCHSCREEN\n");
    fflush(stderr);
    return -1;
}

static void map_coords(int sx, int sy, int rot, int *rx, int *ry) {
    if (max_x < max_y) {
        if (rot == 0) { *rx = sx; *ry = sy; }
        else if (rot == 1) { *rx = max_x - sy; *ry = sx; }
        else if (rot == 2) { *rx = max_x - sx; *ry = max_y - sy; }
        else if (rot == 3) { *rx = sy; *ry = max_y - sx; }
        else { *rx = max_x - sy; *ry = sx; }
    } else {
        if (rot == 0 || rot == 2) { *rx = sx; *ry = sy; }
        else { *rx = max_x - sy; *ry = sx; }
    }
    if (*rx < min_x) *rx = min_x;
    if (*rx > max_x) *rx = max_x;
    if (*ry < min_y) *ry = min_y;
    if (*ry > max_y) *ry = max_y;
}

static void slot_down(int slot, int sx, int sy, int rot, int tid) {
    int rx, ry; map_coords(sx, sy, rot, &rx, &ry);
    emit(ev_fd, EV_ABS, ABS_MT_SLOT, slot);
    emit(ev_fd, EV_ABS, ABS_MT_TRACKING_ID, tid);
    emit(ev_fd, EV_ABS, ABS_MT_POSITION_X, rx);
    emit(ev_fd, EV_ABS, ABS_MT_POSITION_Y, ry);
    emit(ev_fd, EV_KEY, BTN_TOUCH, 1);
    emit(ev_fd, EV_SYN, SYN_REPORT, 0);
}

static void slot_move(int slot, int sx, int sy, int rot) {
    int rx, ry; map_coords(sx, sy, rot, &rx, &ry);
    emit(ev_fd, EV_ABS, ABS_MT_SLOT, slot);
    emit(ev_fd, EV_ABS, ABS_MT_POSITION_X, rx);
    emit(ev_fd, EV_ABS, ABS_MT_POSITION_Y, ry);
    emit(ev_fd, EV_SYN, SYN_REPORT, 0);
}

static void slot_up(int slot) {
    emit(ev_fd, EV_ABS, ABS_MT_SLOT, slot);
    emit(ev_fd, EV_ABS, ABS_MT_TRACKING_ID, -1);
    emit(ev_fd, EV_SYN, SYN_REPORT, 0);
}

struct worker_args {
    int fire_x, fire_y;
    int cam_x, cam_y;
    int dy;
    int speed;
    int dur_ms;
    int rot;
};

static void* worker_fn(void* arg) {
    struct worker_args* a = (struct worker_args*)arg;
    int fire_slot = 8;
    int cam_slot = 9;

    if (a->fire_x > 0) {
        slot_down(fire_slot, a->fire_x, a->fire_y, a->rot, 8100);
    }
    usleep(15000);
    slot_down(cam_slot, a->cam_x, a->cam_y, a->rot, 9100);

    int elapsed = 0;
    int step_ms = 8;
    while (!stop_flag) {
        float cy_f;
        if (a->dur_ms > 0) {
            if (elapsed >= a->dur_ms) break;
            float frac = (float)elapsed / (float)a->dur_ms;
            cy_f = a->cam_y + (float)a->dy * frac;
        } else {
            float add = (float)a->speed * ((float)elapsed / 1000.0f);
            if (add > a->dy) add = a->dy;
            cy_f = a->cam_y + add;
        }
        slot_move(cam_slot, a->cam_x, (int)cy_f, a->rot);
        usleep(step_ms * 1000);
        elapsed += step_ms;
    }

    slot_up(cam_slot);
    if (a->fire_x > 0) {
        usleep(15000);
        slot_up(fire_slot);
    }
    free(a);
    busy_worker = 0;
    return NULL;
}

int main() {
    setvbuf(stdout, NULL, _IONBF, 0);
    setvbuf(stderr, NULL, _IONBF, 0);
    if (find_touchscreen() < 0) return 1;

    char line[512];
    while (fgets(line, sizeof(line), stdin)) {
        if (strncmp(line, "STOP", 4) == 0) {
            stop_flag = 1;
            if (ev_fd >= 0) {
                slot_up(8);
                slot_up(9);
            }
            printf("STOPPED\n");
            continue;
        }
        if (strncmp(line, "INFO", 4) == 0) {
            printf("INFO %d %d\n", max_x, max_y);
            continue;
        }
        if (strncmp(line, "CONT", 4) == 0) {
            int fx=0, fy=0, cx=0, cy=0, dy=500, spd=120, rot=1;
            sscanf(line, "CONT %d %d %d %d %d %d %d", &fx, &fy, &cx, &cy, &dy, &spd, &rot);
            if (!busy_worker) {
                busy_worker = 1;
                stop_flag = 0;
                struct worker_args* a = calloc(1, sizeof(struct worker_args));
                a->fire_x = fx; a->fire_y = fy;
                a->cam_x = cx; a->cam_y = cy;
                a->dy = dy; a->speed = spd; a->dur_ms = 0; a->rot = rot;
                pthread_t th;
                pthread_create(&th, NULL, worker_fn, a);
                pthread_detach(th);
                printf("STARTED\n");
            }
            continue;
        }
        if (strncmp(line, "SWEEP", 5) == 0) {
            int fx=0, fy=0, cx=0, cy=0, dy=400, dur=2000, rot=1;
            sscanf(line, "SWEEP %d %d %d %d %d %d %d", &fx, &fy, &cx, &cy, &dy, &dur, &rot);
            if (!busy_worker) {
                busy_worker = 1;
                stop_flag = 0;
                struct worker_args* a = calloc(1, sizeof(struct worker_args));
                a->fire_x = fx; a->fire_y = fy;
                a->cam_x = cx; a->cam_y = cy;
                a->dy = dy; a->speed = 100; a->dur_ms = dur; a->rot = rot;
                pthread_t th;
                pthread_create(&th, NULL, worker_fn, a);
                pthread_detach(th);
                printf("STARTED\n");
            }
            continue;
        }
    }
    return 0;
}
