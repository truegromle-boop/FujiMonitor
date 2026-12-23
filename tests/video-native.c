// Freestanding test host for check-video-native.py. The only sockets are two
// byte queues. All PTP requests are checked *after* wire serialization.
#include <limits.h>
#include <stddef.h>
#include <stdint.h>
typedef _Atomic(int) atomic_int;

static int failure, commands, closes, aborts, unwanted, now;
#define CHECK(x) do { if (!(x) && !failure) failure = __LINE__; } while (0)
#define JNI(name) Java_com_fujimonitor_app_Native_##name
#define JNIEXPORT
#define JNICALL
typedef int jint, jboolean, pthread_mutex_t, ssize_t;
typedef int64_t jlong;
typedef void *jclass, *jstring;
typedef jint *jintArray;
typedef int8_t jbyte, *jbyteArray;
static jbyte jpeg[1024 * 1024];
static int capacity = sizeof jpeg, copied, copy_error, copy_delay, output_len = 7;
typedef const struct Jni {
    int (*GetArrayLength)(void *, void *);
    void (*SetIntArrayRegion)(void *, jintArray, int, int, const jint *);
    void (*SetByteArrayRegion)(void *, jbyteArray, int, int, const jbyte *);
    int (*ExceptionCheck)(void *);
} *JNIEnv;
static int array_len(void *env, void *a) { return a == jpeg ? capacity : output_len; }
static void set_array(void *env, jintArray a, int pos, int n, const jint *src) {
    CHECK(pos == 0 && n == 7);
    for (int i = 0; i < 7; ++i) a[i] = src[i];
}
static void set_bytes(void *env, jbyteArray a, int pos, int n, const jbyte *src) {
    CHECK(a == jpeg && pos == copied && n > 0 && pos + n <= capacity);
    if (failure || copy_error) return;
    now += copy_delay;
    for (int i = 0; i < n; ++i) a[pos+i] = src[i];
    copied += n;
}
static int exception(void *env) { return copy_error; }
static const struct Jni table = {array_len, set_array, set_bytes, exception};
static JNIEnv env = &table;

void *memcpy(void *dest, const void *src, size_t n) {
    for (size_t i = 0; i < n; i++) ((uint8_t *)dest)[i] = ((const uint8_t *)src)[i];
    return dest;
}
void *memset(void *dest, int c, size_t n) {
    for (size_t i = 0; i < n; i++) ((uint8_t *)dest)[i] = c;
    return dest;
}
static int strcmp(const char *a, const char *b) {
    while (*a && *a == *b) { a++; b++; }
    return *a - *b;
}
#define realloc(p, n) NULL
#define native_log(...) ((void)0)
#define PTHREAD_MUTEX_INITIALIZER 0
static void pthread_mutex_lock(int *m) { CHECK(!*m); *m = 1; }
static int pthread_mutex_trylock(int *m) { if (*m) return 1; *m = 1; return 0; }
static void pthread_mutex_unlock(int *m) { CHECK(*m); *m = 0; }
#define ptp_mutex_lock(r) pthread_mutex_lock((r)->mutex)
#define ptp_mutex_unlock(r) pthread_mutex_unlock((r)->mutex)

enum {
    PTP_IP = 1, PTP_IP_USB = 2, FUJI_FEATURE_WIRELESS_COMM = 3, FUJI_REMOTE_ACCESS = 6,
    FUJI_MODE_REMOTE_IMG_VIEW = 11, PTP_DPC_FUJI_EnableCorrectFileSize_D227 = 0xd227,
    PTP_PACKET_TYPE_COMMAND = 1, PTP_PACKET_TYPE_DATA = 2, PTP_PACKET_TYPE_RESPONSE = 3,
    PTP_OC_DeleteObject = 0x100b, PTP_OC_GetDevicePropValue = 0x1015,
    PTP_OC_SetDevicePropValue = 0x1016, PTP_OC_GetPartialObject = 0x101b,
    PTP_DPC_FUJI_CameraState_DF00 = 0xdf00, PTP_DPC_FUJI_FocusMeteringMode = 0xd17c,
    PTP_DPC_FUJI_EventsList_D212 = 0xd212, PTP_RC_OK = 0x2001, PTP_CHECK_CODE = -8,
    PTP_IO_ERR = -5, PTP_CANCELLED = -9, PTP_CLOSED = -11, PTP_OUT_OF_MEM = -4,
    SETTINGS_PAYLOAD_MAX = 65536, NETWORK_UNSPECIFIED = 0, SHUT_RDWR = 2,
    POLLIN = 1, POLLOUT = 4, EINTR = 4, EAGAIN = 11, MSG_DONTWAIT = 1, MSG_NOSIGNAL = 2,
    COMMAND = 10, VIDEO = 11, BASE_TID = 0x01234567
};
struct PtpBulkContainer { uint32_t length; uint16_t type, code; uint32_t transaction, params[5]; };
static struct Camera {
    int camera_state, transport, opened_liveview_sockets, remote_version, remote_image_view_version, num_objects;
    void *settings_reply;
} camera;
static struct PtpRuntime {
    struct Camera *priv;
    uint8_t *data;
    unsigned data_length, data_filled_length;
    int transaction, connection_type, operation_kill_switch, io_kill_switch, *mutex;
} runtime, *g_rt;
static int g_op_lock, g_rt_lock, ptp_lock, g_gallery_active, g_gallery_size_enabled, g_frames_ready;
static int g_gallery_count = -1, live_calls, stuck_mode;
static struct { size_t len; } g_descriptors, g_events;
#define cache_settings_reply (&camera)
#define log_rt_state(...) ((void)0)
static int g_movie_recording, g_movie_start_trans_id, g_connecting, g_setup_fd, g_network_handle;
static atomic_int g_last_read_error, g_liveview_requested, g_abort_requested, g_cmd_in_flight;
static const char *g_cam_name;
static int64_t setup_deadline;
static uint8_t scratch[SETTINGS_PAYLOAD_MAX + 32];
static int64_t monotonic_ms(void) { return now; }
static int ptpip_cmd_fd(struct PtpRuntime *r) { return COMMAND; }
static int ptpip_video_fd(struct PtpRuntime *r) { return VIDEO; }
static void ptpip_abort(struct PtpRuntime *r) { aborts++; }
static void destroy_rt(struct PtpRuntime *r) { closes++; }
static struct PtpRuntime *detach_rt(void) { struct PtpRuntime *r = g_rt; g_rt = NULL; return r; }
static void reset_rt_state(void) { g_abort_requested = g_last_read_error = g_liveview_requested = g_frames_ready = 0; }
static int monitor_connect(JNIEnv *e, jclass cls, jstring name, jlong h) {
    camera = (struct Camera){11, FUJI_FEATURE_WIRELESS_COMM, 1, 0x20003, 5, 12, NULL};
    runtime = (struct PtpRuntime){&camera, scratch, sizeof scratch, 0, BASE_TID, PTP_IP_USB, 0, 0, &ptp_lock};
    g_rt = &runtime; g_cam_name = "X-A5";
    return 0;
}
static int fuji_config_liveview(struct PtpRuntime *r) {
    CHECK(g_op_lock && !ptp_lock && !g_gallery_active && !g_gallery_size_enabled && g_gallery_count == -1);
    CHECK(g_liveview_requested && !g_abort_requested && !r->operation_kill_switch && !r->io_kill_switch);
    CHECK(!live_calls && camera.camera_state == 11 && camera.opened_liveview_sockets);
    live_calls++;
    if (!stuck_mode) camera.camera_state = 6;
    return 0;
}
// Any fallback to monitor shutdown commands or a non-USB packet is a failure.
#define ptpip_bulk_packet(...) (++unwanted)
#define shutdown(...) (++unwanted)
#define ptp_send(...) (++unwanted)
#define ptp_report_error(...) (++unwanted)
#define fuji_end_liveview(...) (++unwanted)
#define gallery_shutdown(...) (++unwanted)
#define ptp_get_return_code(r) 0
#define app_check_thread_cancel(r) 0
#define ptpip_device_close(r) ((void)0)
#define fuji_ptp_close(r) destroy_rt(r)

struct pollfd { int fd, events, revents; };
static int errno;
static int poll(struct pollfd *, int, int);
static int send(int, const void *, unsigned, int);
static int recv(int, void *, unsigned, int);
#include "extracted.h"

enum Scenario {
    HANDOFF_EMPTY, HANDOFF_REFUSED, HANDOFF_TIMEOUT, HANDOFF_BROKEN, HANDOFF_STATE,
    HANDOFF_STUCK, AF_GET_ONLY, AF_NOT_MOVED, AF_SET_REFUSED, AF_RESTORE_REFUSED,
    AF_WRONG_RETURN, AF_CANCEL, AF_CANCEL_PREFLIGHT,
    NORMAL, FULL_REPEAT, REPEAT_REFUSED, REPEAT_KILL, REPEAT_ERROR, CANCEL_DONE,
    START_MODEL, START_VERSION, START_STATE, START_GALLERY, START_LIMIT, START_TIMEOUT,
    START_WRONG_TID, CANCEL_START, CANCEL_START_ACK, DISCONNECT_REC,
    STOP_TIMEOUT, STOP_REFUSED, STOP_WRONG_TID, STOP_EARLY, STOP_ARMED, STOP_MOVED,
    CANCEL_STOP, CANCEL_STOP_ACK, FRAME_CUT, FRAME_BAD, FRAME_SOI, FRAME_SMALL, FRAME_BIG,
    FRAME_NULL, FRAME_EXCEPTION, FRAME_MAX, FRAME_AFTER_MOVE, FRAME_AFTER_READ,
    CANCEL_READ, CANCEL_READ_ACK, SHORT_OUT, REFUSED, EMPTY_DATA, NO_DATA, MALFORMED,
    DUPLICATE, BAD_POINT, OTHER_POINT, REC_AF_C, REC_NO_500A, BAD_D245, BAD_D209, MISSING, BAD_STATE,
    ALL_FIELDS, CUT_DATA, WRONG_TID, READ_TIMEOUT, NO_FRAME, STALE_FRAME, STALE_READ,
    SLOW_READ, EDGE_TIME, MOVE_VIDEO, MOVE_STATE, CANCEL_MOVE, CANCEL_MOVE_ACK,
    MOVE_REFUSED, MOVE_TIMEOUT, MOVE_WRONG_TID, MOVE_TRUNCATED, ABORT_MOVE,
    POST_REFUSED, POST_TIMEOUT, POST_WRONG_TID, POST_MALFORMED, POST_MISMATCH, POST_POINT_ONLY,
    CANCEL_POST, CANCEL_POST_ACK, CANCEL_RESTORE, CANCEL_PREFLIGHT, CANCEL_RESTORE_ACK,
    ALREADY_BACK, NO_ACK_TARGET, OTHER_RESTORE, RESTORE_FOCUS, RESTORE_EXPOSURE,
    RESTORE_BUSY, RESTORE_D245, RESTORE_REFUSED, RESTORE_WRONG_TID, RESTORE_TIMEOUT,
    RESTORE_GET_REFUSED, RESTORE_GET_CUT, RESTORE_VIDEO, VERIFY_CHANGED, VERIFY_WRONG_TID,
    CANCEL_VERIFY, VERIFY_TIMEOUT, MOVE_BUSY, RESTORE_BUSY_CHANNEL, FRAME_EMPTY_STALE,
    FRAME_COPY_SLOW, CANCEL_FRAME, STOP_ZERO_TID, START_MAX_TID, MOVE_ACK_PARAMS,
    MOVE_BAD_HEADER, MOVE_BAD_CODE, MOVE_VENDOR_REFUSED,
    FRAME_HEADER_GAP, FRAME_PAYLOAD_GAP, FRAME_START_CUT, FRAME_START_CAP,
    FRAME_CANCEL_WAIT, FRAME_ARMED_CUT, FRAME_MOVED_CUT, TOTAL
};
static int scenario;
enum { ORIGINAL = 0x10090503, TARGET = 0x10090a04, OTHER = 0x10090101 };
static unsigned pending_prop, point = ORIGINAL, recording_tid;
static int starts, stops, rec_gets, rec_sets, after_gets, after_sets, af_sets, af_gets, resets;
static struct Queue { uint8_t bytes[sizeof jpeg + 18]; unsigned pos, len; } response, video;
static unsigned split_at;
static int resume_at, cancel_at, video_poll_cost;
static uint8_t tx[32];
static unsigned used;
static uint32_t base_tid = BASE_TID;
static int on_air;
// Independent on-wire alphabet: G/A/B still GET/SET/return; S/R/M/T REC
// start/GET/SET/stop; V/U post-STOP GET/return; D gallery handoff.
static char trace[80];
static void wire(char op) {
    CHECK(commands < sizeof trace - 1);
    trace[commands++] = op;
}

static int poll(struct pollfd *p, int n, int ms) {
    CHECK(n == 1 && ms > 0 && g_op_lock && ptp_lock && !g_abort_requested);
    CHECK(p->fd == COMMAND || p->fd == VIDEO);
    if (p->fd == COMMAND) CHECK(g_cmd_in_flight && ms <= 2500);
    else {
        CHECK(!g_cmd_in_flight && ms <= 100 && p->events == POLLIN && !movie_cancelled);
        if (!video.len) CHECK(ms == 100);
        // No EOF: the rest of this same frame becomes readable later.
        if (video.pos == split_at && now < resume_at) {
            if (now + ms < resume_at) { now += ms; return 0; }
            now = resume_at;
        }
    }
    struct Queue *q = p->fd == VIDEO ? &video : &response;
    if (p->events == POLLIN && q->pos == q->len && !(p->fd == COMMAND &&
        (scenario == CUT_DATA || scenario == RESTORE_GET_CUT || scenario == MOVE_TRUNCATED))) {
        now += ms;
        if (p->fd == VIDEO && cancel_at && now >= cancel_at) JNI(cancelMovieTest)(&env, NULL);
        return 0;
    }
    // Charge time for each partial transfer, not just the final stall. The
    // entire operation must share an absolute deadline, not a per-read timer.
    if (p->events == POLLOUT) now++;
    if (p->fd == VIDEO) now += video_poll_cost;
    p->revents = p->events;
    return 1;
}

static int recv(int fd, void *dst, unsigned n, int flags) {
    struct Queue *q = fd == VIDEO ? &video : &response;
    if (n > 5) n = 5;  // Includes fragmented headers and responses.
    if (fd == VIDEO && now < resume_at) {
        CHECK(q->pos < split_at);
        if (n > split_at - q->pos) n = split_at - q->pos;
    }
    if (n > q->len - q->pos) n = q->len - q->pos;
    memcpy(dst, q->bytes + q->pos, n);
    q->pos += n;
    return n; // EOF when DATA was cut short
}

static void header(unsigned type, unsigned code, unsigned tid, unsigned payload) {
    uint8_t *p = response.bytes + response.len;
    ptp_write_u32(p, 12 + payload);
    ptp_write_u16(p + 4, type);
    ptp_write_u16(p + 6, code);
    ptp_write_u32(p + 8, tid);
    response.len += 12;
}

static void reply(unsigned op, unsigned tid) {
    CHECK(response.pos == response.len);
    response.pos = response.len = 0;
    if (op == 0x9020 || op == 0x9021) {
        int start = op == 0x9020;
        if (start && scenario == FRAME_START_CAP) now += 173; // Anchor the cap to ACK, not send.
        if (scenario == (start ? START_TIMEOUT : STOP_TIMEOUT)) return;
        if (scenario == (start ? START_WRONG_TID : STOP_WRONG_TID)) tid++;
        if (scenario == (start ? CANCEL_START_ACK : CANCEL_STOP_ACK)) JNI(cancelMovieTest)(&env, NULL);
        int refused = start ? (scenario == REPEAT_REFUSED && starts == 2) : scenario == STOP_REFUSED;
        header(3, refused ? 0x2019 : 0x2001, tid, 0);
        return;
    }
    CHECK(op == 0x1015);
    if (!on_air) {
        if (scenario == AF_CANCEL_PREFLIGHT && af_gets == 2) JNI(cancelMovieTest)(&env, NULL);
        int restore = after_gets == 1;
        if (restore && scenario == CANCEL_PREFLIGHT) JNI(cancelMovieTest)(&env, NULL);
        if (restore && scenario == RESTORE_GET_REFUSED) { header(3, 0x2019, tid, 0); return; }
        if (after_gets == 2 && scenario == VERIFY_TIMEOUT) return;
        header(2, op, tid, 32);
        uint8_t *p = response.bytes + response.len;
        ptp_write_u16(p, 5);
        ptp_write_u16(p + 2, 0xD17C); ptp_write_u32(p + 4, point);
        ptp_write_u16(p + 8, 0x500A); ptp_write_u32(p + 10, 0x8001);
        ptp_write_u16(p + 14, 0x500E); ptp_write_u32(p + 16, 1);
        ptp_write_u16(p + 20, 0xD245); ptp_write_u32(p + 22, 2);
        ptp_write_u16(p + 26, 0xD209); ptp_write_u32(p + 28, 0);
        if (restore && scenario == RESTORE_FOCUS) ptp_write_u32(p + 10, 0x8002);
        if (restore && scenario == RESTORE_EXPOSURE) ptp_write_u32(p + 16, 2);
        if (restore && scenario == RESTORE_D245) ptp_write_u32(p + 22, 1);
        if (restore && scenario == RESTORE_BUSY) ptp_write_u32(p + 28, 1);
        if (restore && scenario == RESTORE_GET_CUT) { response.len += 2; return; }
        if (restore && scenario == RESTORE_TIMEOUT) now += 1700;
        if (after_gets == 2 && scenario == VERIFY_WRONG_TID) tid++;
        response.len += 32;
        header(3, 0x2001, tid, 0);
        return;
    }
    int post = rec_gets == 2;
    if (scenario == (post ? POST_TIMEOUT : READ_TIMEOUT)) return;
    if (scenario == (post ? CANCEL_POST_ACK : CANCEL_READ_ACK)) JNI(cancelMovieTest)(&env, NULL);
    if (scenario == (post ? POST_REFUSED : REFUSED)) { header(3, 0x2019, tid, 0); return; }
    if (!post && scenario == SLOW_READ) now += 401;
    if (scenario != NO_DATA) {
        unsigned size = scenario == EMPTY_DATA ? 0 : scenario == ALL_FIELDS ? 44 :
                        post && scenario == POST_POINT_ONLY ? 8 : 32;
        header(2, op, tid, size);
        if (size) {
            uint8_t *p = response.bytes + response.len;
            ptp_write_u16(p, scenario == (post ? POST_MALFORMED : MALFORMED) ? 4 : (size - 2) / 6);
            unsigned value = scenario == BAD_POINT ? 0xf1234567 : scenario == OTHER_POINT ? OTHER : point;
            if (post && scenario == POST_MISMATCH) value = ORIGINAL;
            ptp_write_u16(p + 2, 0xD17C); ptp_write_u32(p + 4, value);
            ptp_write_u16(p + 8, scenario == REC_NO_500A ? 0xD200 : 0x500A);
            ptp_write_u32(p + 10, scenario == REC_AF_C ? 0x8002 : 0x8001);
            ptp_write_u16(p + 14, scenario == DUPLICATE ? 0x500A : scenario == BAD_STATE ? 0xdf00 : 0x500E);
            ptp_write_u32(p + 16, 42);
            ptp_write_u16(p + 20, 0xD245); ptp_write_u32(p + 22, scenario == BAD_D245 ? 1 : 2);
            ptp_write_u16(p + 26, scenario == MISSING ? 0xd200 : 0xD209);
            ptp_write_u32(p + 28, scenario == BAD_D209 ? 1 : 0);
            if (scenario == ALL_FIELDS) {
                ptp_write_u16(p + 32, 0xD20C); ptp_write_u32(p + 34, 60);
                ptp_write_u16(p + 38, 0xD246); ptp_write_u32(p + 40, 50);
            }
            if (scenario == CUT_DATA) { response.len += 7; return; }
            response.len += size;
        }
        if (scenario == (post ? POST_WRONG_TID : WRONG_TID)) tid++;
    }
    header(3, 0x2001, tid, 0);
}

static int send(int fd, const void *src, unsigned n, int flags) {
    CHECK(fd == COMMAND && g_cmd_in_flight && !g_abort_requested);
    if (n > 3) n = 3; // Force partial writes, never silently accept a replay.
    if (used + n > sizeof tx) { CHECK(0); return -1; }
    memcpy(tx + used, src, n);
    used += n;
    if (used < 4) return n;
    uint32_t len, tid, param;
    uint16_t type, op;
    ptp_read_u32(tx, &len);
    if (used < len) return n;
    ptp_read_u16(tx + 4, &type); ptp_read_u16(tx + 6, &op);
    ptp_read_u32(tx + 8, &tid); ptp_read_u32(tx + 12, &param);
    CHECK(used == len && tid == base_tid + commands);
    used = 0;
    if (pending_prop) {
        CHECK(type == 2 && op == 0x1016 && response.pos == response.len);
        response.pos = response.len = 0;
        unsigned prop = pending_prop;
        pending_prop = 0;
        int refused;
        if (prop == 0xD227) {
            CHECK(!live_calls && g_gallery_active && g_gallery_size_enabled && camera.camera_state == 11);
            CHECK(len == 14 && !(param & 0xffff) && !resets);
            resets++; wire('D');
            if (scenario == HANDOFF_TIMEOUT) return n;
            refused = scenario == HANDOFF_REFUSED;
        } else {
            CHECK(prop == 0xD17C && len == 16 && live_calls == 1 && camera.camera_state == 6);
            if (on_air) {
                CHECK(rec_gets == 1 && !rec_sets && param == TARGET && point == ORIGINAL);
                rec_sets++; wire('M');
                refused = scenario == MOVE_REFUSED || scenario == NO_ACK_TARGET || scenario == MOVE_VENDOR_REFUSED;
                if (scenario == MOVE_TIMEOUT) return n;
                if (scenario == MOVE_WRONG_TID) tid++;
                if (scenario == CANCEL_MOVE_ACK) JNI(cancelMovieTest)(&env, NULL);
                if (scenario == ABORT_MOVE) JNI(nativeAbort)(&env, NULL);
            } else if (stops && after_gets == 1) {
                CHECK(!after_sets && rec_sets && param == ORIGINAL && point == TARGET);
                after_sets++; wire('U');
                refused = scenario == RESTORE_REFUSED;
                if (scenario == RESTORE_TIMEOUT) return n;
                if (scenario == RESTORE_WRONG_TID) tid++;
                if (scenario == CANCEL_RESTORE_ACK) JNI(cancelMovieTest)(&env, NULL);
            } else {
                CHECK(param == (af_sets % 2 ? ORIGINAL : TARGET));
                wire(af_sets % 2 ? 'B' : 'A'); af_sets++;
                refused = scenario == AF_SET_REFUSED || (scenario == AF_RESTORE_REFUSED && af_sets == 2);
            }
            if (!refused && scenario != AF_NOT_MOVED && !(scenario == AF_WRONG_RETURN && af_sets == 2)) point = param;
        }
        if (on_air && scenario == MOVE_ACK_PARAMS) {
            header(3, 0x2001, tid, 20);
            response.len += 20;
        } else if (on_air && scenario == MOVE_VENDOR_REFUSED) header(3, 0xa001, tid, 0);
        else if (on_air && scenario == MOVE_BAD_HEADER) header(2, 0x2001, tid, 0);
        else if (on_air && scenario == MOVE_BAD_CODE) header(3, 0xffff, tid, 0);
        else header(3, refused ? 0x2019 : 0x2001, tid, 0);
        if (on_air && scenario == MOVE_TRUNCATED) response.len--;
        return n;
    }
    CHECK(type == 1);
    if (op == 0x1016) {
        if (starts) CHECK(scenario != REC_AF_C && scenario != REC_NO_500A);
        CHECK(len == 16 && (param == 0xD17C || (!on_air && param == 0xD227)));
        pending_prop = param;
        return n;
    }
    if (op == 0x1015) {
        CHECK(live_calls && len == 16 && param == 0xD212);
        if (on_air) {
            CHECK(rec_gets == rec_sets && rec_gets < 2);
            rec_gets++; wire('R');
        } else if (stops && after_gets < 2) {
            after_gets++; wire('V');
        } else {
            af_gets++; wire('G');
        }
    } else if (op == 0x9020) {
        CHECK(!on_air && len == 12 && af_sets == 2 * (starts + 1) && point == ORIGINAL);
        on_air = 1;
        recording_tid = tid;
        rec_sets = rec_gets = after_sets = after_gets = 0;
        starts++; wire('S');
    } else {
        CHECK(on_air && len == 16 && op == 0x9021 && param == recording_tid);
        on_air = 0;
        recording_tid = 0;
        stops++; wire('T');
    }
    reply(op, tid);
    return n;
}

#define START() JNI(testMovieStart)(&env, NULL)
#define STOP() JNI(testMovieStop)(&env, NULL)
#define READ() JNI(testMovieRead)(&env, NULL, out)
#define FRAME() JNI(testMovieFrame)(&env, NULL, jpeg)
#define REC_MOVE() JNI(testMovieMove)(&env, NULL)
#define RESTORE() JNI(restoreAfterMovie)(&env, NULL)
#define CANCEL() JNI(cancelMovieTest)(&env, NULL)
#define PREPARE() JNI(prepareMovieTest)(&env, NULL)
#define REPEAT() JNI(repeatSuite)(&env, NULL)
#define GET_POINT() JNI(afReadPoint)(&env, NULL)
#define MOVE(a, b) JNI(afMovePoint)(&env, NULL, a, b)

static void check_disarm(int expected) {
    CHECK(commands == expected && !pending_prop && !used && !g_cmd_in_flight);
    JNI(disconnect)(&env, NULL);
    JNI(disconnect)(&env, NULL);
    CHECK(!unwanted && aborts == 1 && closes == 1 && !g_rt);
    CHECK(STOP() < 0 && START() < 0 && PREPARE() < 0 && REPEAT() < 0 && RESTORE() < 0 && REC_MOVE() < 0);
    CHECK(commands == expected && !used && !g_op_lock && !ptp_lock && !g_rt_lock && !lifecycle);
}

static void gallery_test(void) {
    struct Gallery g = {0};
    CHECK(!gallery_begin(&g, 0, 1, 15000));
    g_gallery_count = scenario == HANDOFF_EMPTY ? 0 : 12;
    g_gallery_size_enabled = scenario != HANDOFF_EMPTY;
    if (scenario == HANDOFF_BROKEN) runtime.operation_kill_switch = 1;
    if (scenario == HANDOFF_STATE) camera.camera_state = 6;
    if (scenario == HANDOFF_STUCK) stuck_mode = 1;
    CHECK(!gallery_end(&g, "handles", 0, 0));
    int rc = JNI(startLiveview)(&env, NULL);
    if (scenario == HANDOFF_EMPTY || scenario == FULL_REPEAT) {
        CHECK(!rc && live_calls == 1 && !g_gallery_active && !g_gallery_size_enabled);
        CHECK(g_gallery_count == -1 && camera.num_objects == -1 && camera.camera_state == 6);
        CHECK(resets == (scenario == FULL_REPEAT) && commands == resets);
        g = (struct Gallery){0};
        rc = gallery_begin(&g, 0, 1, 15000);
        CHECK(gallery_end(&g, "handles", 0, rc) == GAL_SESSION);
        return;
    }
    if (scenario == HANDOFF_REFUSED) CHECK(rc == 0x2019);
    else if (scenario == HANDOFF_TIMEOUT) CHECK(rc == GAL_TIMEOUT && now == 2500 && runtime.operation_kill_switch);
    else CHECK(rc == GAL_SESSION);
    CHECK(live_calls == (scenario == HANDOFF_STUCK) && aborts == 1 && phase == TEST_OFF);
    CHECK(JNI(startLiveview)(&env, NULL) < 0 && PREPARE() < 0 && START() < 0);
}

static void af_test(void) {
    CHECK(GET_POINT() == ORIGINAL);
    if (scenario == AF_GET_ONLY) return;
    int move = MOVE(ORIGINAL, TARGET);
    if (scenario == AF_CANCEL_PREFLIGHT) {
        CHECK(move == PTP_CANCELLED && !af_sets && af_gets == 2);
        return;
    }
    CHECK(PREPARE() == MOVIE_ORDER && START() == MOVIE_ORDER && REPEAT() == MOVIE_ORDER);
    if (scenario == AF_SET_REFUSED) {
        CHECK(move == -0x2019 && GET_POINT() == ORIGINAL);
        return;
    }
    CHECK(!move);
    if (scenario == AF_NOT_MOVED) {
        CHECK(GET_POINT() == ORIGINAL);
        return;
    }
    CHECK(GET_POINT() == TARGET && PREPARE() == MOVIE_ORDER);
    CHECK(MOVE(TARGET, 0x10090101) == AF_SPENT);
    int back = MOVE(TARGET, ORIGINAL);
    CHECK(PREPARE() == MOVIE_ORDER && MOVE(ORIGINAL, TARGET) == AF_SPENT);
    if (scenario == AF_RESTORE_REFUSED) {
        CHECK(back == -0x2019);
        point = ORIGINAL;
        CHECK(GET_POINT() == ORIGINAL); // A GET cannot turn a failed SET into a confirmed restore.
        return;
    }
    CHECK(!back);
    if (scenario == AF_WRONG_RETURN) {
        CHECK(GET_POINT() == TARGET);
        point = ORIGINAL;
        CHECK(GET_POINT() == ORIGINAL);
        return;
    }
    CHECK(GET_POINT() == ORIGINAL && MOVE(ORIGINAL, TARGET) == AF_SPENT);
    if (scenario == AF_CANCEL) CANCEL();
}

static void queue_frame(unsigned n) {
    copied = video.pos = 0;
    video.len = n + 18;
    ptp_write_u32(video.bytes, video.len);
    uint8_t *data = video.bytes + 18;
    for (unsigned i = 0; i < n; ++i) data[i] = (uint8_t)(i * 19 + 17);
    data[0] = data[n-2] = 0xff; data[1] = 0xd8; data[n-1] = 0xd9;
}

static void good_frame(unsigned n) {
    int before = commands;
    queue_frame(n);
    if (n < sizeof jpeg) jpeg[n] = 42;
    scratch[0] = 43;
    CHECK(FRAME() == n && copied == n && video.pos == video.len);
    for (unsigned i = 0; i < n; ++i) CHECK((uint8_t)jpeg[i] == video.bytes[i+18]);
    CHECK((n == sizeof jpeg || jpeg[n] == 42) && scratch[0] == 43);
    CHECK(commands == before && !used && !pending_prop && !g_cmd_in_flight);
}

static void bad_frame(void) {
    queue_frame(8193);
    int64_t last_frame = movie_frame_ms;
    int at = now, before = commands, err = MOVIE_FRAME, budget = 0;
    if (scenario == FRAME_CUT || scenario == FRAME_ARMED_CUT || scenario == FRAME_MOVED_CUT ||
        scenario == FRAME_START_CUT || scenario == FRAME_START_CAP) {
        video.len = 21;
        video_poll_cost = 1;
        err = GAL_TIMEOUT;
        budget = scenario == FRAME_START_CAP ? 2000 : scenario == FRAME_START_CUT ? 2300 : 500;
    } else if (scenario == FRAME_CANCEL_WAIT) {
        video.len = 21;
        cancel_at = at + 631;
        err = PTP_CANCELLED;
    } else if (scenario == FRAME_COPY_SLOW) { copy_delay = 251; err = GAL_TIMEOUT; }
    else if (scenario == FRAME_SOI) video.bytes[19] = 0;
    else if (scenario == FRAME_BIG) { capacity = 8192; err = MOVIE_OUTPUT; }
    else if (scenario == FRAME_NULL) err = MOVIE_OUTPUT;
    else if (scenario == FRAME_SMALL) ptp_write_u32(video.bytes, 21);
    else if (scenario == FRAME_EXCEPTION) { copy_error = 1; err = MOVIE_OUTPUT; }
    else video.bytes[video.len - 1] = 0;
    int rc = scenario == FRAME_NULL ? JNI(testMovieFrame)(&env, NULL, NULL) : FRAME();
    copy_error = copy_delay = 0;
    CHECK(rc == err && !aborts && !runtime.operation_kill_switch && commands == before);
    CHECK(movie_frame_ms == last_frame && g_last_read_error == err);
    if (budget) CHECK(now - at == budget && video.pos == video.len);
    if (scenario == FRAME_COPY_SLOW) CHECK(now - at == 502);
    if (scenario == FRAME_CANCEL_WAIT)
        CHECK(movie_cancelled && now >= cancel_at && now - cancel_at <= 100 && video.pos == video.len);
    CHECK(phase == STOP_ONLY && FRAME() < 0 && REC_MOVE() < 0);
}

// Every exit checks the exact command sequence. Try all JNI entry points
// again after failure, especially STOP following a poisoned transaction.
static int movie_cycle(void) {
    jint out[7] = {99};
    const char *sent = trace + commands;
    const char *expected = "";
    int at = now, rc;
    worker_epoch--; CHECK(START() == MOVIE_ORDER); worker_epoch++;
    if (scenario == START_MODEL) g_cam_name = "other";
    if (scenario == START_VERSION) camera.remote_version++;
    if (scenario == START_STATE) camera.camera_state = 11;
    if (scenario == START_GALLERY) g_gallery_active = 1;
    if (scenario == START_LIMIT) runtime.transaction = INT_MAX - 7;
    if (scenario == START_MAX_TID || scenario == STOP_ZERO_TID) {
        runtime.transaction = scenario == START_MAX_TID ? INT_MAX - 8 : 0;
        base_tid = (uint32_t)runtime.transaction - (uint32_t)commands;
    }
    if (scenario == CANCEL_START) CANCEL();
    rc = START();
    if (scenario >= START_MODEL && scenario <= START_LIMIT) {
        CHECK(rc == (scenario == START_LIMIT ? GAL_LIMIT : MOVIE_SESSION)); goto blocked;
    }
    if (scenario == CANCEL_START) { CHECK(rc == PTP_CANCELLED); goto blocked; }
    expected = "S";
    if (scenario == START_TIMEOUT) { CHECK(rc == GAL_TIMEOUT && now-at == 2500); goto broken; }
    if (scenario == START_WRONG_TID) { CHECK(rc == GAL_PACKET); goto broken; }
    if (scenario == REPEAT_REFUSED && starts == 2) { CHECK(rc == 0x2019 && aborts); goto blocked; }
    CHECK(!rc && START() < 0 && REC_MOVE() < 0 && RESTORE() < 0 && PREPARE() < 0 && REPEAT() < 0);
    CHECK(GET_POINT() < 0 && MOVE(ORIGINAL,TARGET) < 0 && JNI(startLiveview)(&env, NULL) < 0);
    CHECK(!strcmp(sent,"S"));
    if (scenario == DISCONNECT_REC) return 0;
    worker_epoch--; CHECK(READ() < 0 && FRAME() < 0 && STOP() < 0); worker_epoch++;
    expected = "ST";
    if (scenario == STOP_EARLY || scenario == CANCEL_START_ACK) goto stop;
    if (scenario == CANCEL_FRAME) { CANCEL(); CHECK(FRAME() == PTP_CANCELLED); goto stop_only; }
    at = now; CHECK(FRAME() == 0 && now-at == 100);
    // First empty poll consumed 100 ms since ACK. Exercise both sides of 1000 ms.
    if (scenario == FRAME_CUT || scenario == FRAME_COPY_SLOW) now = at + 1001;
    if (scenario == FRAME_START_CAP) now = at + 1000;
    if ((scenario >= FRAME_CUT && scenario <= FRAME_EXCEPTION) || scenario == FRAME_COPY_SLOW ||
        scenario == FRAME_START_CUT || scenario == FRAME_START_CAP || scenario == FRAME_CANCEL_WAIT) {
        bad_frame(); goto stop;
    }
    if (scenario == FRAME_MAX) good_frame(sizeof jpeg);
    if (scenario == FRAME_HEADER_GAP || scenario == FRAME_PAYLOAD_GAP) {
        split_at = scenario == FRAME_HEADER_GAP ? 5 : 18 + 8191;
        resume_at = now + 1800;
        good_frame(8193);
        CHECK(now == resume_at && movie_frame_ms == now && phase == REC_BEFORE);
    } else if (scenario != NO_FRAME) { good_frame(4); good_frame(8193); }
    if (scenario == FRAME_EMPTY_STALE) for (int i = 0; i < 4; i++) CHECK(!FRAME());
    if (scenario == STALE_FRAME) now += 401;
    if (scenario == CANCEL_READ) CANCEL();
    if (scenario == SHORT_OUT) output_len = 6;
    at = now; rc = READ(); output_len = 7;
    CHECK(READ() < 0 && REPEAT() < 0);
    if (rc) CHECK(out[0] == 99);
    if (scenario == CANCEL_READ || scenario == SHORT_OUT) {
        CHECK(rc == (scenario == CANCEL_READ ? PTP_CANCELLED : MOVIE_OUTPUT)); goto stop_only;
    }
    expected = "SR";
    if (scenario == READ_TIMEOUT) { CHECK(rc == GAL_TIMEOUT && now-at == 2500); goto broken; }
    if (scenario == CUT_DATA || scenario == WRONG_TID) {
        CHECK(rc == (scenario == CUT_DATA ? PTP_IO_ERR : GAL_PACKET)); goto broken;
    }
    expected = "SRT";
    if (scenario == REFUSED) { CHECK(rc == 0x2019); goto stop_only; }
    if (scenario == NO_DATA) { CHECK(rc == GAL_PACKET); goto stop_only; }
    if (scenario == BAD_STATE) { CHECK(rc == MOVIE_SESSION); goto stop_only; }
    if (scenario == MALFORMED || scenario == DUPLICATE) { CHECK(rc == MOVIE_EVENTS); goto stop_only; }
    CHECK(!rc);
    if (scenario == EMPTY_DATA) {
        for (int i = 0; i < 7; i++) CHECK(out[i] == -1);
        goto stop_only;
    }
    if (scenario >= BAD_POINT && scenario <= MISSING) {
        if (scenario == BAD_POINT) CHECK((uint32_t)out[2] == 0xf1234567);
        if (scenario == REC_AF_C || scenario == REC_NO_500A) {
            CHECK(out[1] == (scenario == REC_AF_C ? 0x8002 : -1));
            CHECK(out[2] == ORIGINAL && out[3] == 2 && !out[4]);
        }
        if (scenario == MISSING) CHECK(out[4] == -1);
        goto stop_only;
    }
    CHECK(out[0] == (scenario == ALL_FIELDS ? 7 : 5) && out[1] == 0x8001 && out[2] == ORIGINAL);
    CHECK(out[3] == 2 && !out[4] && out[5] == (scenario == ALL_FIELDS ? 50 : -1));
    CHECK(out[6] == (scenario == ALL_FIELDS ? 60 : -1));
    if (scenario == CANCEL_READ_ACK) goto stop_only;
    if (scenario == STOP_ARMED) goto stop;
    if (scenario == FRAME_ARMED_CUT) { bad_frame(); goto stop_only; }
    worker_epoch--; CHECK(REC_MOVE() < 0 && STOP() < 0); worker_epoch++;
    if (scenario == STALE_READ) now += 401;
    if (scenario == STALE_READ || scenario == SLOW_READ) good_frame(64);
    if (scenario == EDGE_TIME) now = at + 400;
    if (scenario == MOVE_VIDEO) g_last_read_error = PTP_IO_ERR;
    if (scenario == MOVE_STATE) camera.camera_state = 11;
    if (scenario == MOVE_BUSY) g_cmd_in_flight = 1;
    if (scenario == CANCEL_MOVE) CANCEL();
    out[2] = OTHER; // Java cannot choose a new target or edit the native guard.
    at = now; rc = REC_MOVE();
    if (scenario == MOVE_BUSY) g_cmd_in_flight = 0;
    CHECK(REC_MOVE() < 0 && RESTORE() < 0 && GET_POINT() < 0 && MOVE(TARGET, ORIGINAL) < 0);
    if ((scenario >= NO_FRAME && scenario <= SLOW_READ) || scenario == FRAME_EMPTY_STALE) {
        CHECK(rc == MOVIE_STALE); goto stop_only;
    }
    if (scenario == MOVE_VIDEO || scenario == MOVE_STATE || scenario == MOVE_BUSY) {
        CHECK(rc == MOVIE_SESSION); goto stop_only;
    }
    if (scenario == CANCEL_MOVE) { CHECK(rc == PTP_CANCELLED); goto stop_only; }
    expected = "SRM";
    if ((scenario >= MOVE_TIMEOUT && scenario <= ABORT_MOVE) || scenario == MOVE_BAD_HEADER || scenario == MOVE_BAD_CODE) {
        CHECK(rc == AF_UNKNOWN);
        if (scenario == MOVE_TIMEOUT) CHECK(now-at == 2500);
        goto broken;
    }
    expected = "SRMT";
    if (scenario == MOVE_VENDOR_REFUSED) { CHECK(rc == -0xa001); goto stop_only; }
    if (scenario == MOVE_REFUSED || scenario == NO_ACK_TARGET) { CHECK(rc == -0x2019); goto stop_only; }
    CHECK(!rc && point == TARGET);
    if (scenario == CANCEL_MOVE_ACK) goto stop_only;
    if (scenario == STOP_MOVED) goto stop;
    if (scenario == FRAME_AFTER_MOVE || scenario == FRAME_MOVED_CUT) { bad_frame(); goto stop_only; }
    good_frame(101);
    if (scenario == CANCEL_POST) CANCEL();
    at = now; rc = READ();
    CHECK(READ() < 0 && REC_MOVE() < 0 && REPEAT() < 0);
    if (scenario == CANCEL_POST) { CHECK(rc == PTP_CANCELLED); goto stop_only; }
    expected = "SRMR";
    if (scenario == POST_TIMEOUT) { CHECK(rc == GAL_TIMEOUT && now-at == 2500); goto broken; }
    if (scenario == POST_WRONG_TID) { CHECK(rc == GAL_PACKET); goto broken; }
    expected = "SRMRT";
    if (scenario == POST_REFUSED) { CHECK(rc == 0x2019); goto stop_only; }
    if (scenario == POST_MALFORMED) { CHECK(rc == MOVIE_EVENTS); goto stop_only; }
    CHECK(!rc);
    if (scenario == POST_MISMATCH) { CHECK(out[2] == ORIGINAL); goto stop_only; }
    CHECK(out[2] == TARGET);
    if (scenario == POST_POINT_ONLY) CHECK(out[0] == 1 && out[1] == -1 && out[4] == -1);
    if (scenario == CANCEL_POST_ACK) goto stop_only;
    if (scenario == FRAME_AFTER_READ) { bad_frame(); goto stop_only; }
    good_frame(8192);
    if (scenario == CANCEL_STOP) CANCEL();
    goto stop;
stop_only:
    CHECK(phase == STOP_ONLY && READ() < 0 && FRAME() < 0 && REC_MOVE() < 0);
stop:
    CHECK(!aborts && !runtime.operation_kill_switch && RESTORE() < 0);
    at = now; rc = STOP();
    CHECK(!strcmp(sent,expected) && STOP() < 0 && START() < 0 && READ() < 0 && REC_MOVE() < 0);
    CHECK(REPEAT() < 0 && PREPARE() < 0 && GET_POINT() < 0 && MOVE(TARGET, ORIGINAL) < 0);
    if (scenario == STOP_TIMEOUT) { CHECK(rc == GAL_TIMEOUT && now-at == 2500); goto broken; }
    if (scenario == STOP_WRONG_TID) { CHECK(rc == GAL_PACKET); goto broken; }
    if (scenario == STOP_REFUSED) { CHECK(rc == 0x2019 && aborts == 1); goto blocked; }
    CHECK(!rc && !aborts && !on_air);
    if (movie_cancelled || g_last_read_error || scenario == MOVE_STATE) goto blocked;
    worker_epoch--; CHECK(RESTORE() < 0); worker_epoch++;
    if (scenario == CANCEL_RESTORE) CANCEL();
    if (scenario == RESTORE_VIDEO) g_last_read_error = PTP_IO_ERR;
    if (scenario == CANCEL_RESTORE || scenario == RESTORE_VIDEO) goto blocked;
    if (scenario == RESTORE_BUSY_CHANNEL) {
        g_cmd_in_flight = 1; CHECK(RESTORE() == MOVIE_SESSION); g_cmd_in_flight = 0;
        goto blocked;
    }
    if (scenario == ALREADY_BACK) point = ORIGINAL;
    if (scenario == NO_ACK_TARGET) point = TARGET;
    if (scenario == OTHER_RESTORE) point = OTHER;
    at = now; rc = RESTORE();
    CHECK(RESTORE() < 0 && REPEAT() < 0 && MOVE(TARGET, ORIGINAL) < 0);
    if (scenario == NO_ACK_TARGET || scenario == OTHER_RESTORE) {
        expected = scenario == NO_ACK_TARGET ? "SRMTV" : "SRMRTV";
        CHECK(rc == AF_CHANGED && !after_sets); goto blocked;
    }
    if (scenario == CANCEL_PREFLIGHT || (scenario >= RESTORE_FOCUS && scenario <= RESTORE_BUSY) ||
        scenario == RESTORE_D245 || scenario == RESTORE_GET_REFUSED || scenario == RESTORE_GET_CUT) {
        expected = "SRMRTV";
        if (scenario == RESTORE_GET_CUT) { CHECK(rc == PTP_IO_ERR); goto broken; }
        CHECK(rc == (scenario == CANCEL_PREFLIGHT ? PTP_CANCELLED : scenario == RESTORE_GET_REFUSED ? -0x2019 : AF_SESSION));
        goto blocked;
    }
    expected = "SRMRTVU";
    if (scenario == RESTORE_REFUSED) { CHECK(rc == -0x2019); goto blocked; }
    if (scenario == RESTORE_TIMEOUT || scenario == RESTORE_WRONG_TID) {
        CHECK(rc == AF_UNKNOWN);
        if (scenario == RESTORE_TIMEOUT) CHECK(now-at == 2500);
        goto broken;
    }
    CHECK(rc == (rec_sets && scenario != MOVE_REFUSED && scenario != MOVE_VENDOR_REFUSED && scenario != ALREADY_BACK));
    CHECK(point == ORIGINAL);
    if (scenario == CANCEL_VERIFY) CANCEL();
    if (scenario == CANCEL_VERIFY || scenario == CANCEL_RESTORE_ACK) goto blocked;
    worker_epoch--; CHECK(GET_POINT() < 0); worker_epoch++;
    if (scenario == VERIFY_CHANGED) point = OTHER;
    now += 1500; at = now; rc = GET_POINT();
    CHECK(GET_POINT() < 0 && MOVE(ORIGINAL, TARGET) < 0 && RESTORE() < 0 && PREPARE() < 0);
    expected = !rec_gets ? "STVV" : !rec_sets ? "SRTVV" : !after_sets ?
        (rec_gets == 1 ? "SRMTVV" : "SRMRTVV") : rec_gets == 1 ? "SRMTVUV" : "SRMRTVUV";
    CHECK(!strcmp(sent,expected));
    if (scenario == VERIFY_TIMEOUT) { CHECK(rc == GAL_TIMEOUT && now-at == 2500); goto broken; }
    if (scenario == VERIFY_WRONG_TID) { CHECK(rc == GAL_PACKET); goto broken; }
    if (scenario == VERIFY_CHANGED) { CHECK(rc == OTHER); goto blocked; }
    CHECK(rc == ORIGINAL);
    if (rec_gets != 2 || scenario == POST_MISMATCH || scenario == POST_MALFORMED || scenario == POST_REFUSED)
        goto blocked;
    CHECK(phase == MOVIE_DONE && live_calls == 1);
    if (scenario == START_MAX_TID) CHECK(runtime.transaction == INT_MAX);
    worker_epoch--; CHECK(REPEAT() == MOVIE_ORDER); worker_epoch++;
    camera.camera_state = 11; CHECK(REPEAT() == MOVIE_SESSION); camera.camera_state = 6;
    if (scenario == REPEAT_KILL) runtime.io_kill_switch = 1;
    if (scenario == REPEAT_ERROR) g_last_read_error = PTP_IO_ERR;
    if (scenario == CANCEL_DONE) CANCEL();
    if (scenario == REPEAT_KILL || scenario == REPEAT_ERROR || scenario == CANCEL_DONE) goto blocked;
    CHECK(!REPEAT() && REPEAT() < 0 && START() < 0 && PREPARE() < 0 && !strcmp(sent,expected));
    return 1;
broken:
    CHECK(runtime.operation_kill_switch && aborts == 1 && g_abort_requested);
blocked:
    CHECK(STOP() < 0 && START() < 0 && PREPARE() < 0 && REPEAT() < 0 && REC_MOVE() < 0);
    CHECK(READ() < 0 && FRAME() < 0 && GET_POINT() < 0 && MOVE(TARGET, ORIGINAL) < 0 && RESTORE() < 0);
    CHECK(!strcmp(sent,expected));
    return 0;
}

int scenarios(void) { return TOTAL; }
int sent(void) { return commands; }
int run(int which) {
    scenario = which;
    jint out[7];
    CHECK(!JNI(connect)(&env, NULL, NULL, 1));
    CHECK(PREPARE() < 0 && REPEAT() < 0 && START() < 0);
    if (scenario <= HANDOFF_STUCK || scenario == FULL_REPEAT) {
        gallery_test();
        if (scenario != FULL_REPEAT) {
            if (scenario == HANDOFF_EMPTY) JNI(nativeAbort)(&env, NULL);
            check_disarm(scenario == HANDOFF_EMPTY || scenario == HANDOFF_BROKEN || scenario == HANDOFF_STATE ? 0 : 1);
            return failure;
        }
    } else CHECK(!JNI(startLiveview)(&env, NULL) && !commands);
    int cycles = scenario == FULL_REPEAT || scenario == REPEAT_REFUSED ? 2 : 1;
    for (int i = 1; i <= cycles; ++i) {
        int before = commands;
        CHECK(phase == TEST_READY && af_phase == AF_FIRST && !af_original && !af_target && !movie_tid);
        CHECK(movie_frame_ms < 0 && movie_snapshot_ms < 0 && !movie_set_ack && !movie_target_seen);
        CHECK(START() < 0 && STOP() < 0 && FRAME() < 0 && READ() < 0 && REC_MOVE() < 0 && RESTORE() < 0);
        CHECK(REPEAT() < 0 && PREPARE() < 0 && commands == before);
        af_test();
        if (scenario <= AF_CANCEL_PREFLIGHT) {
            CHECK(PREPARE() < 0 && START() < 0 && REPEAT() < 0 && !starts);
            int sets = scenario == AF_CANCEL_PREFLIGHT || scenario == AF_GET_ONLY ? 0 : scenario <= AF_SET_REFUSED ? 1 : 2;
            CHECK(af_sets == sets);
            JNI(nativeAbort)(&env, NULL);
            check_disarm(af_gets + af_sets);
            return failure;
        }
        CHECK(!strcmp(trace + before,"GGAGGBG"));
        worker_epoch--; CHECK(PREPARE() == MOVIE_ORDER); worker_epoch++;
        CHECK(!PREPARE() && PREPARE() < 0 && GET_POINT() < 0 && MOVE(ORIGINAL, TARGET) < 0);
        int ok = movie_cycle();
        if (i < cycles || scenario == NORMAL || scenario == FULL_REPEAT ||
            scenario == FRAME_HEADER_GAP || scenario == FRAME_PAYLOAD_GAP) CHECK(ok);
    }
    if (scenario == FULL_REPEAT) CHECK(!strcmp(trace,"DGGAGGBGSRMRTVUVGGAGGBGSRMRTVUV"));
    if (scenario == NORMAL) CHECK(!strcmp(trace,"GGAGGBGSRMRTVUV"));
    check_disarm(commands);
    CHECK(READ() < 0 && FRAME() < 0);
    return failure;
}
