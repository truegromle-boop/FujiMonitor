// Freestanding host for check-monitor-reader.py. One fresh instance per case.
#include <stddef.h>
#include <stdint.h>
#include <limits.h>

enum Scenario {
    EMPTY, FRAGMENTS, MIN_FRAME, MAX_FRAME, HEADER_GAP, PAYLOAD_GAP,
    EOF_FIRST, EOF_HEADER, EOF_PAYLOAD, SIZE_ZERO, SIZE_SHORT, SIZE_OVER, SIZE_WRAP,
    HEADER_TIMEOUT, SHARED_TIMEOUT, POLL_INTR, RECV_INTR, EMPTY_INTR,
    STOP_BEFORE, ABORT_BEFORE, STOP_HEADER, ABORT_PAYLOAD, STOP_IDLE,
    ALLOC_FAIL, COPY_FAIL, COPY_TIMEOUT, COPY_STOP, NEAR_DEADLINE, RECV_AGAIN,
    POLL_FAIL, HANGUP, RECV_FAIL, STOP_ON_READY, TOTAL
};
enum { VIDEO = 11, HEADER = 18, LIMIT = 32 * 1024 * 1024, NEVER = 1000000,
       POLLIN = 1, POLLERR = 8, POLLHUP = 16, POLLNVAL = 32, EINTR = 4, EAGAIN = 11,
       EWOULDBLOCK = EAGAIN, EIO = 5, MSG_DONTWAIT = 64, PTP_IO_ERR = -5, PTP_CANCELLED = -9,
       PTP_CLOSED = -11, PTP_OUT_OF_MEM = -4 };
typedef _Atomic(int) atomic_int;
typedef int jsize, jint, ssize_t;
typedef int8_t jbyte, *jbyteArray;
static atomic_int g_abort_requested, g_monitor_stop, g_last_read_error;
static int scenario, failure, now, errno, first_at, split_at, resume_at, cancel_at;
static int pos, eof_at, stall_at, fragment, interrupted, polls, reads, allocated, copied, exception;
static uint32_t total;
#define CHECK(x) do { if (!(x) && !failure) failure = __LINE__; } while (0)
#define native_log(...) ((void)0)
static int64_t monotonic_ms(void) { return now; }
struct pollfd { int fd; short events, revents; };

// Model an occupied command channel. Deliberately provide no mutex functions:
// even a short lock/unlock around the copy must fail to compile.
static uint8_t command[65536];
static struct PtpRuntime { uint8_t *data; int data_length, transaction; } runtime, *g_rt;

static int poll(struct pollfd *p, int n, int ms) {
    CHECK(n == 1 && p->fd == VIDEO && p->events == POLLIN);
    CHECK(ms > 0 && ms <= 100 && !g_abort_requested && !g_monitor_stop);
    ++polls;
    p->revents = 0;
    if (scenario == POLL_FAIL) { errno = EIO; return -1; }
    if (scenario == HANGUP) { p->revents = POLLHUP; return 1; }
    if (!interrupted && ((scenario == POLL_INTR && pos > 0) || scenario == EMPTY_INTR)) {
        interrupted = 1;
        now += ms / 2;
        errno = EINTR;
        return -1;
    }
    int ready = pos >= stall_at ? NEVER : pos >= split_at ? resume_at : first_at;
    if (now + ms < ready) {
        now += ms;
        if (cancel_at && now >= cancel_at) {
            if (scenario == ABORT_PAYLOAD) g_abort_requested = 1;
            else g_monitor_stop = 1;
        }
        return 0;
    }
    if (now < ready) now = ready;
    if (scenario == STOP_ON_READY && pos >= HEADER) g_monitor_stop = 1;
    p->revents = POLLIN;
    return 1;
}

// Generate bytes on demand, including a deliberately non-JPEG payload. The
// wire length encoding is independent of the production ptp_read_u32 helper.
static uint8_t payload(int i) { return (uint8_t)(17 + 19 * i + (i >> 8)); }
static int recv(int fd, void *dst, unsigned n, int flags) {
    CHECK(fd == VIDEO && n && (flags & MSG_DONTWAIT) && polls > 0);
    CHECK(!g_abort_requested && !g_monitor_stop && now >= first_at);
    ++reads;
    if (scenario == RECV_FAIL && pos >= HEADER) { errno = EIO; return -1; }
    if ((scenario == RECV_INTR || scenario == RECV_AGAIN) && pos >= HEADER && !interrupted) {
        interrupted = 1;
        errno = scenario == RECV_INTR ? EINTR : EAGAIN;
        return -1;
    }
    if (pos == eof_at) return 0;
    if (pos >= stall_at || (pos >= split_at && now < resume_at)) { errno = EAGAIN; return -1; }
    if (n > fragment) n = fragment;
    if (now < resume_at && n > split_at - pos) n = split_at - pos;
    if (n > eof_at - pos) n = eof_at - pos;
    if (n > stall_at - pos) n = stall_at - pos;
    for (unsigned i = 0; i < n; ++i, ++pos) {
        ((uint8_t *)dst)[i] = pos < 4 ? (uint8_t)(total >> (8 * pos)) :
                              pos < HEADER ? 0xa5 : payload(pos - HEADER);
    }
    return (int)n;
}

// JNI arrays are opaque handles. Verify each region as it arrives instead of
// allocating a second 32 MiB buffer in every WebAssembly instance.
static jbyte handle;
static jbyteArray new_bytes(void *env, jsize n) {
    CHECK(!allocated && n >= 4 && n <= LIMIT - HEADER && n + HEADER == total);
    allocated = n;
    if (scenario == ALLOC_FAIL) { exception = 1; return NULL; }
    return &handle;
}
static void set_bytes(void *env, jbyteArray a, jsize off, jsize n, const jbyte *src) {
    CHECK(!exception && a == &handle && off == copied && n > 0 && n <= allocated - copied);
    if (failure) return;
    if (scenario == COPY_FAIL) { exception = 1; return; }
    for (int i = 0; i < n; ++i) CHECK((uint8_t)src[i] == payload(off + i));
    copied += n;
    if (scenario == COPY_TIMEOUT) now += 8001;
    if (scenario == COPY_STOP) g_monitor_stop = 1;
}
static int pending(void *env) { return exception; }
typedef const struct Jni {
    jbyteArray (*NewByteArray)(void *, jsize);
    void (*SetByteArrayRegion)(void *, jbyteArray, jsize, jsize, const jbyte *);
    int (*ExceptionCheck)(void *);
} *JNIEnv;
static const struct Jni table = {new_bytes, set_bytes, pending};
#include "extracted.h"

int scenarios(void) { return TOTAL; }
int run(int which) {
    scenario = which;
    JNIEnv env = &table;
    runtime = (struct PtpRuntime){command, sizeof command, 12345};
    g_rt = &runtime;
    for (int i = 0; i < sizeof command; ++i) command[i] = (uint8_t)(i ^ 0x5a);
    total = HEADER + 8193;
    fragment = 5;
    split_at = eof_at = stall_at = INT_MAX;
    g_last_read_error = 42; // Neither clean nor a valid failure. Every path must set it.
    switch (scenario) {
    case EMPTY: case EMPTY_INTR: first_at = NEVER; break;
    case MIN_FRAME: total = HEADER + 4; fragment = 1; break;
    case MAX_FRAME: total = LIMIT; fragment = 16381; break;
    case HEADER_GAP: split_at = 3; resume_at = 1800; break;
    case PAYLOAD_GAP: split_at = HEADER + 8191; resume_at = 1800; break;
    case EOF_FIRST: eof_at = 0; break;
    case EOF_HEADER: eof_at = HEADER - 1; break;
    case EOF_PAYLOAD: eof_at = total - 1; break;
    case SIZE_ZERO: total = 0; break;
    case SIZE_SHORT: total = HEADER + 3; break;
    case SIZE_OVER: total = LIMIT + 1; break;
    case SIZE_WRAP: total = UINT32_MAX; break;
    case HEADER_TIMEOUT: first_at = 183; split_at = 2; resume_at = NEVER; break;
    case SHARED_TIMEOUT:
        // A header gap consumes 1800 ms of the same deadline as the payload stall.
        first_at = 183; split_at = 5; resume_at = 1983; stall_at = HEADER + 13; break;
    case NEAR_DEADLINE: first_at = 183; split_at = HEADER + 1; resume_at = 8182; break;
    case STOP_BEFORE: g_monitor_stop = 1; break;
    case ABORT_BEFORE: g_abort_requested = 1; break;
    case STOP_HEADER: split_at = 7; resume_at = NEVER; cancel_at = 631; break;
    case ABORT_PAYLOAD: split_at = HEADER + 7; resume_at = NEVER; cancel_at = 631; break;
    case STOP_IDLE: first_at = NEVER; cancel_at = 31; break;
    }
    jbyteArray result = monitor_frame(&env, VIDEO, 250);
    CHECK(g_rt == &runtime && runtime.data == command && runtime.data_length == sizeof command);
    CHECK(runtime.transaction == 12345);
    for (int i = 0; i < sizeof command; ++i) CHECK(command[i] == (uint8_t)(i ^ 0x5a));
    if (scenario == POLL_INTR || scenario == RECV_INTR || scenario == EMPTY_INTR || scenario == RECV_AGAIN)
        CHECK(interrupted);
    if (scenario == EMPTY || scenario == EMPTY_INTR) {
        CHECK(!result && !g_last_read_error && now == 250 && !reads && !allocated);
    } else if ((scenario >= FRAGMENTS && scenario <= PAYLOAD_GAP) ||
               scenario == POLL_INTR || scenario == RECV_INTR || scenario == RECV_AGAIN || scenario == NEAR_DEADLINE) {
        CHECK(result == &handle && !g_last_read_error && pos == total);
        CHECK(copied == total - HEADER && allocated == copied);
        if (resume_at) CHECK(now == resume_at);
    } else {
        CHECK(!result && g_last_read_error < 0);
        if (scenario >= EOF_FIRST && scenario <= EOF_PAYLOAD) CHECK(pos == eof_at && now == 0);
        if (scenario >= SIZE_ZERO && scenario <= SIZE_WRAP) CHECK(!allocated && pos <= HEADER && pos >= 4);
        if (scenario == HEADER_TIMEOUT || scenario == SHARED_TIMEOUT) CHECK(now == first_at + 8000);
        if (scenario == SHARED_TIMEOUT) CHECK(pos == stall_at);
        if (scenario == STOP_BEFORE || scenario == ABORT_BEFORE) CHECK(!polls && !reads);
        if (cancel_at) CHECK(now >= cancel_at && now - cancel_at <= 100 && (g_monitor_stop || g_abort_requested));
        if (scenario == ALLOC_FAIL || scenario == COPY_FAIL) CHECK(exception);
        if (scenario == COPY_TIMEOUT || scenario == COPY_STOP) CHECK(copied == total - HEADER);
        if (scenario == POLL_FAIL || scenario == HANGUP) CHECK(!reads && !allocated);
        if (scenario == RECV_FAIL || scenario == STOP_ON_READY) CHECK(pos == HEADER);
        if (scenario == STOP_ON_READY) CHECK(g_monitor_stop);
    }
    return failure;
}
