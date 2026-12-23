// FujiMonitor - experimental Wi-Fi liveview bridge for Fujifilm X-A5.
// Uses the open-source libfuji + libpict (camlib) protocol code.
//
// Threading contract (enforced by the Java side):
//  - connect() / startLiveview() / disconnect() are called from one worker thread.
//  - readFrame() is called from a dedicated reader thread, and that thread is
//    joined BEFORE disconnect() is called.
//  - capture() / movie() run on a separate command thread while readFrame() is
//    looping. The main app reads the dedicated video socket without r->data.
#include <jni.h>
#include <android/log.h>
#include <android/multinetwork.h>
#include <errno.h>
#include <limits.h>
#include <poll.h>
#include <stdatomic.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <time.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/select.h>
#include <sys/time.h>
#include <unistd.h>

#include <libpict.h>
#include "fuji.h"

#define TAG "FujiMonitorNative"
#define LOG_BUF_SIZE (96 * 1024)

extern int ptpip_video_fd(struct PtpRuntime *r);
extern int ptpip_cmd_fd(struct PtpRuntime *r);
extern void ptpip_abort(struct PtpRuntime *r);
extern void fuji_ptp_close(struct PtpRuntime *r);
extern int fuji_capture(struct PtpRuntime *r);

struct PtpRuntime *g_rt = NULL;
static pthread_mutex_t g_op_lock = PTHREAD_MUTEX_INITIALIZER;
#define SETTINGS_PAYLOAD_MAX (64 * 1024)
// Owned by g_op_lock. Never retain pointers into the shared PTP buffer.
struct SettingsPayload {
	size_t len;
	uint8_t bytes[SETTINGS_PAYLOAD_MAX];
};
static struct SettingsPayload g_descriptors, g_events;
static void cache_settings_reply(struct PtpRuntime *r, uint16_t code);
// Guards publication, setup socket and frame-reader pins. Never held over I/O.
// nativeAbort() takes this lock without g_op_lock, so g_rt must always be
// cleared under g_rt_lock *before* a runtime is destroyed/freed.
static pthread_mutex_t g_rt_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_readers_idle = PTHREAD_COND_INITIALIZER;
static unsigned g_readers;
static int g_frames_ready;
static int g_connecting, g_setup_fd = -1;
static pthread_mutex_t g_log_lock = PTHREAD_MUTEX_INITIALIZER;
// 1 while a PTP command (capture/movie/focusPoint/shutdown stop) is blocked
// in the send path. Java polls isCommandInFlight() to decide whether
// disconnect() can wait or must rely on nativeAbort().
static atomic_int g_cmd_in_flight = 0;
static char g_log_buf[LOG_BUF_SIZE];
static size_t g_log_len = 0;
static char g_cam_name[128] = "";
static atomic_int g_last_read_error = 0;
static volatile int g_last_io_error = 0;
// Wi-Fi network handle (android.net.Network.getNetworkHandle()) to which every
// socket created by libpict is explicitly bound.
static net_handle_t g_network_handle = NETWORK_UNSPECIFIED;

// Session flags.
// g_abort_requested: nativeAbort() shut down the sockets; disconnect must not
// send any more PTP commands and should just close everything.
static atomic_int g_abort_requested = 0;
#ifndef FUJI_AUTOTEST
static atomic_int g_monitor_stop;
#endif
// fuji_setup already starts AND ends an OpenCapture, leaving both sockets open.
// Only an explicit startLiveview owns a subsequent capture. Never mix sessions.
static atomic_int g_liveview_requested = 0;
static int g_gallery_active, g_gallery_size_enabled, g_gallery_count = -1;
static void gallery_shutdown(struct PtpRuntime *r);
// Movie recording state for the vendor opcodes 0x9020 / 0x9021.
// TerminateMovieCapture needs the transaction id of InitiateMovieCapture as its
// parameter (InvalidParameter 0x201D was returned when no parameter was sent).
static volatile int g_movie_recording = 0;
static volatile uint32_t g_movie_start_trans_id = 0;

static void native_log(const char *fmt, ...) {
	char msg[1024];
	va_list args;
	va_start(args, fmt);
	vsnprintf(msg, sizeof(msg), fmt, args);
	va_end(args);

	__android_log_print(ANDROID_LOG_INFO, TAG, "%s", msg);

	// Strip trailing newlines so the log view stays tidy.
	size_t n = strlen(msg);
	while (n > 0 && (msg[n - 1] == '\n' || msg[n - 1] == '\r')) msg[--n] = 0;

	struct timeval tv;
	gettimeofday(&tv, NULL);
	char line[1200];
	int len = snprintf(line, sizeof(line), "[%ld.%03ld] %s\n",
		(long)tv.tv_sec, (long)(tv.tv_usec / 1000), msg);
	if (len <= 0) return;

	pthread_mutex_lock(&g_log_lock);
	if (g_log_len + (size_t)len >= sizeof(g_log_buf) - 1) {
		// Drop the oldest ~25% of the log.
		size_t drop = sizeof(g_log_buf) / 4;
		size_t i = drop;
		while (i < g_log_len && g_log_buf[i] != '\n') i++;
		if (i < g_log_len) i++;
		if (i > g_log_len) i = g_log_len;
		memmove(g_log_buf, g_log_buf + i, g_log_len - i);
		g_log_len -= i;
	}
	if ((size_t)len > sizeof(g_log_buf) - 1) len = sizeof(g_log_buf) - 1;
	memcpy(g_log_buf + g_log_len, line, (size_t)len);
	g_log_len += (size_t)len;
	g_log_buf[g_log_len] = 0;
	pthread_mutex_unlock(&g_log_lock);
}

// ---------------------------------------------------------------------------
// Logging hooks required by libpict (compiled without log.c) and libfuji app.h
// ---------------------------------------------------------------------------

void ptp_verbose_log(struct PtpRuntime *r, const char *fmt, ...) {
	(void)r;
	char msg[900];
	va_list args;
	va_start(args, fmt);
	vsnprintf(msg, sizeof(msg), fmt, args);
	va_end(args);
	size_t n = strlen(msg);
	while (n > 0 && (msg[n - 1] == '\n' || msg[n - 1] == '\r')) msg[--n] = 0;
	if (n == 0) return;
	__android_log_print(ANDROID_LOG_DEBUG, TAG, "%s", msg);

	// Keep verbose protocol lines in the in-app log as well; they are the most
	// useful thing to send back if X-A5 behaves differently from tested models.
	pthread_mutex_lock(&g_log_lock);
	if (g_log_len + n + 8 < sizeof(g_log_buf) - 1) {
		g_log_buf[g_log_len++] = 'V';
		g_log_buf[g_log_len++] = ' ';
		memcpy(g_log_buf + g_log_len, msg, n);
		g_log_len += n;
		g_log_buf[g_log_len++] = '\n';
		g_log_buf[g_log_len] = 0;
	}
	pthread_mutex_unlock(&g_log_lock);
}

void ptp_error_log(struct PtpRuntime *r, const char *fmt, ...) {
	(void)r;
	char msg[900];
	va_list args;
	va_start(args, fmt);
	vsnprintf(msg, sizeof(msg), fmt, args);
	va_end(args);
	size_t n = strlen(msg);
	while (n > 0 && (msg[n - 1] == '\n' || msg[n - 1] == '\r')) msg[--n] = 0;
	native_log("libpict error: %s", msg);
}

void ptp_panic(const char *fmt, ...) {
	char msg[900];
	va_list args;
	va_start(args, fmt);
	vsnprintf(msg, sizeof(msg), fmt, args);
	va_end(args);
	native_log("libpict PANIC: %s", msg);
	abort();
}

void plat_dbg(char *fmt, ...) {
	char msg[900];
	va_list args;
	va_start(args, fmt);
	vsnprintf(msg, sizeof(msg), fmt, args);
	va_end(args);
	native_log("dbg: %s", msg);
}

void app_print(struct PtpRuntime *r, char *fmt, ...) {
	(void)r;
	char msg[900];
	va_list args;
	va_start(args, fmt);
	vsnprintf(msg, sizeof(msg), fmt, args);
	va_end(args);
	native_log("cam: %s", msg);
}

void app_send_cam_name(struct PtpRuntime *r, const char *name) {
	(void)r;
	if (name == NULL) return;
	pthread_mutex_lock(&g_rt_lock);
	strncpy(g_cam_name, name, sizeof(g_cam_name) - 1);
	g_cam_name[sizeof(g_cam_name) - 1] = 0;
	pthread_mutex_unlock(&g_rt_lock);
	native_log("camera identifies as: %s", g_cam_name);
}

void app_update_storage_info(struct PtpRuntime *r) { (void)r; }

// Thread-local budget for synchronous setup or detached monitor shutdown.
// Normal Live View and gallery transfers do not inherit either deadline.
static _Thread_local int64_t setup_deadline;
static int64_t monotonic_ms(void) {
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

// -1 outside budgeted I/O, 0 cancelled or expired, positive ms remaining.
int app_setup_remaining_ms(void) {
	if (g_abort_requested) return 0;
	if (!setup_deadline) return -1;
	int64_t remaining = setup_deadline - monotonic_ms();
	return remaining > 0 ? (int)remaining : 0;
}

int app_check_thread_cancel(struct PtpRuntime *r) {
	(void)r;
	return app_setup_remaining_ms() == 0;
}

void app_report_download_speed(struct PtpRuntime *r, long time, size_t size) {
	(void)r; (void)time; (void)size;
}

int plat_update_object_info(struct PtpRuntime *r, int handle, const struct PtpObjectInfo *oi) {
	(void)r; (void)handle; (void)oi;
	return 0;
}

int app_ptp_download_file(struct PtpRuntime *r, struct PtpObjectInfo *oi, int object_id,
                          unsigned int max_chunk_size, int index) {
	(void)r; (void)oi; (void)object_id; (void)max_chunk_size; (void)index;
	return 0;
}

int app_queue_file_for_download(struct PtpRuntime *r, int object_id) {
	(void)r; (void)object_id;
	return 0;
}

// ---------------------------------------------------------------------------
// Session helpers
// ---------------------------------------------------------------------------

static void log_rt_state(struct PtpRuntime *r, const char *where) {
	if (r == NULL || r->priv == NULL) {
		native_log("state(%s): no runtime", where);
		return;
	}
	struct PtpUserPriv *p = r->priv;
	native_log("state(%s): transport=%d camera_state=%d remote_ver=0x%X remote_view_ver=0x%X liveview_sockets=%d",
		where, (int)p->transport, p->camera_state, p->remote_version,
		p->remote_image_view_version, (int)p->opened_liveview_sockets);
}

// libpict calls this for every socket (command, event, video) before connect().
// Binding each socket to the phone's Wi-Fi network explicitly is what Fudge does;
// it works even when mobile data is the default network and avoids relying on
// the process-wide bindProcessToNetwork() behaviour on MIUI.
static int set_extra_socket_network(struct PtpRuntime *r, int fd) {
	(void)r;
	if (g_network_handle == NETWORK_UNSPECIFIED) return 0;
	int rc = android_setsocknetwork(g_network_handle, fd);
	if (rc != 0) {
		native_log("android_setsocknetwork(fd=%d, handle=0x%llx) failed rc=%d errno=%d",
			fd, (unsigned long long)g_network_handle, rc, errno);
	}
	return rc;
}

// g_op_lock serializes detaches and publication. Unpublish first, then wake
// any straggler without taking the PTP mutex that the reader may hold.
// cond_wait releases g_rt_lock; unpin and nativeAbort never need g_op_lock.
static struct PtpRuntime *detach_rt(void) {
	pthread_mutex_lock(&g_rt_lock);
	struct PtpRuntime *r = g_rt;
	g_rt = NULL;
	g_frames_ready = 0;
	if (r && g_readers) {
		g_abort_requested = 1;
		ptpip_abort(r);
		while (g_readers) pthread_cond_wait(&g_readers_idle, &g_rt_lock);
	}
	pthread_mutex_unlock(&g_rt_lock);
	return r;
}

// Only after detach_rt (or failed setup, which never publishes a reader).
static void destroy_rt(struct PtpRuntime *r) {
	if (r == NULL) return;
	// ptpip_device_close closes command/event/video sockets.
	ptpip_device_close(r);
	fuji_ptp_close(r);
}

// Best-effort graceful disconnect. Must only be called when no readFrame() is
// running (Java joins the reader thread first).
static void shutdown_rt(struct PtpRuntime *r, const char *why) {
	if (r == NULL) return;
	if (g_abort_requested) {
		// A command was interrupted via nativeAbort(); the sockets are already
		// shut down, so do not try to send PTP commands here.
		native_log("abort was requested: closing sockets without protocol goodbye");
		destroy_rt(r);
		return;
	}

	if (g_gallery_active) {
		gallery_shutdown(r);
		destroy_rt(r);
		return;
	}

	// After detach_rt(), nativeAbort cannot reach this runtime anymore. Bound
	// all command reads/writes (including retries and goodbye) together.
	setup_deadline = monotonic_ms() + 4500;
	// If the camera is still recording video, try to stop it properly before
	// ending liveview / closing the session.
	if (g_movie_recording) {
		struct PtpCommand cmd;
		memset(&cmd, 0, sizeof(cmd));
		cmd.code = 0x9021;
		cmd.param_length = 1;
		cmd.params[0] = g_movie_start_trans_id;
		native_log("stopping movie before disconnect (0x9021 param=0x%X)...", g_movie_start_trans_id);
		g_cmd_in_flight = 1;
		int rc = ptp_send(r, &cmd);
		g_cmd_in_flight = 0;
		int ret = (rc == 0) ? 0 : ((rc == PTP_CHECK_CODE) ? (int)ptp_get_return_code(r) : rc);
		native_log("movie stop before disconnect: rc=%d detail=0x%X", rc, ret);
		g_movie_recording = 0;
	}

	if (!app_check_thread_cancel(r) && !r->operation_kill_switch && !r->io_kill_switch &&
	    g_liveview_requested && r->priv != NULL && r->priv->opened_liveview_sockets) {
		native_log("stopping liveview before disconnect...");
		int rc = fuji_end_liveview(r);
		native_log("fuji_end_liveview rc=%d", rc);
	}
	if (!app_check_thread_cancel(r) && r->operation_kill_switch == 0 && r->io_kill_switch == 0) {
		// Sends CloseSession + goodbye and closes all sockets.
		ptp_report_error(r, why, 0);
	}
	if (app_check_thread_cancel(r)) native_log("monitor shutdown interrupted or timed out; closing sockets");
	setup_deadline = 0;
	// Idempotent: makes sure fds are closed even if ptp_report_error was skipped.
	ptpip_device_close(r);
	fuji_ptp_close(r);
}

static void reset_rt_state(void) {
#ifndef FUJI_AUTOTEST
	g_monitor_stop = 0; // detached, no old readers left
#endif
	g_descriptors.len = g_events.len = 0;
	g_liveview_requested = g_gallery_active = g_gallery_size_enabled = 0;
	g_gallery_count = -1;
	pthread_mutex_lock(&g_rt_lock);
	g_cam_name[0] = 0;
	pthread_mutex_unlock(&g_rt_lock);
	g_last_read_error = 0;
	g_last_io_error = 0;
	g_abort_requested = 0;
	g_movie_recording = 0;
	g_movie_start_trans_id = 0;
}

// ---------------------------------------------------------------------------
// JNI API
// ---------------------------------------------------------------------------

JNIEXPORT jstring JNICALL
Java_com_fujimonitor_app_Native_nativeGetLog(JNIEnv *env, jclass cls) {
	(void)cls;
	pthread_mutex_lock(&g_log_lock);
	jstring s = (*env)->NewStringUTF(env, g_log_buf);
	pthread_mutex_unlock(&g_log_lock);
	return s;
}

JNIEXPORT void JNICALL
Java_com_fujimonitor_app_Native_nativeClearLog(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_log_lock);
	g_log_len = 0;
	g_log_buf[0] = 0;
	pthread_mutex_unlock(&g_log_lock);
}

JNIEXPORT void JNICALL
Java_com_fujimonitor_app_Native_nativeLog(JNIEnv *env, jclass cls, jstring jmsg) {
	(void)cls;
	if (jmsg == NULL) return;
	const char *msg = (*env)->GetStringUTFChars(env, jmsg, NULL);
	if (msg != NULL) {
		// Java already prefixes its lines ("app: ...", "rec: ...").
		native_log("%s", msg);
		(*env)->ReleaseStringUTFChars(env, jmsg, msg);
	}
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_connect(JNIEnv *env, jclass cls, jstring jname, jlong jnetworkHandle) {
	(void)cls;
	char client[27]; // FujiInitPacket.device_name: 26 UTF-16 units + terminator
	strncpy(client, "FujiMonitor", sizeof(client) - 1);
	client[sizeof(client) - 1] = 0;
	if (jname != NULL) {
		const char *n = (*env)->GetStringUTFChars(env, jname, NULL);
		if (n != NULL) {
			strncpy(client, n, sizeof(client) - 1);
			client[sizeof(client) - 1] = 0;
			(*env)->ReleaseStringUTFChars(env, jname, n);
		}
	}

	pthread_mutex_lock(&g_op_lock);

	// Detach any previous runtime under g_rt_lock, then close it outside the
	// lock (shutdown_rt does blocking protocol I/O).
	struct PtpRuntime *old = detach_rt();
	if (old != NULL) {
		native_log("connect: dropping previous session");
		shutdown_rt(old, "reconnect");
	}
	reset_rt_state();
	native_log("=== FujiMonitor connect (client=%s) ===", client);

	struct PtpRuntime *r = fuji_ptp_new(PTP_IP_USB);
	if (r == NULL) {
		pthread_mutex_unlock(&g_op_lock);
		return -2000;
	}
	pthread_mutex_lock(&g_rt_lock);
	// Do not publish r while libpict is still creating its socket backend.
	// nativeAbort can cancel the connect and wake command reads via g_setup_fd.
	g_connecting = 1;
	g_cmd_in_flight = 1;
	g_setup_fd = -1;
	pthread_mutex_unlock(&g_rt_lock);
	setup_deadline = monotonic_ms() + 60000;

	// Wireless communication mode: the camera is a Wi-Fi access point at
	// 192.168.0.1 and accepts PTP commands on TCP 55740.
	r->priv->transport = FUJI_FEATURE_WIRELESS_COMM;
	strncpy(r->priv->ip_address, FUJI_PTP_IP, sizeof(r->priv->ip_address) - 1);
	g_network_handle = (net_handle_t)jnetworkHandle;
	r->set_extra_socket_settings = set_extra_socket_network;

	native_log("TCP connect %s:%d (wifi netHandle=0x%llx) ...", FUJI_PTP_IP, FUJI_CMD_IP_PORT,
		(unsigned long long)g_network_handle);
	int rc = ptpip_connect(r, r->priv->ip_address, FUJI_CMD_IP_PORT, 2);
	if (rc != 0) {
		native_log("ptpip_connect failed rc=%d (TCP %s:%d unreachable through bound Wi-Fi network)",
			rc, FUJI_PTP_IP, FUJI_CMD_IP_PORT);
		rc = -1000;
	} else {
		pthread_mutex_lock(&g_rt_lock);
		g_setup_fd = ptpip_cmd_fd(r);
		pthread_mutex_unlock(&g_rt_lock);
		native_log("TCP connected. Fuji handshake/setup - press OK on camera if it asks to connect...");
		rc = app_check_thread_cancel(r) ? PTP_CANCELLED : fuji_setup(r, client);
		log_rt_state(r, "after fuji_setup");
	}
	pthread_mutex_lock(&g_rt_lock);
	int timed_out = monotonic_ms() >= setup_deadline;
	if (g_abort_requested || timed_out) rc = PTP_CANCELLED;
	setup_deadline = 0;
	g_connecting = 0;
	g_cmd_in_flight = 0;
	g_setup_fd = -1;
	if (!rc) g_rt = r;
	pthread_mutex_unlock(&g_rt_lock);
	if (rc != 0) {
		native_log("connect/setup failed rc=%d deadline=%d abort=%d", rc, timed_out, (int)g_abort_requested);
		// Session state is unknown; just close sockets without PTP chatter.
		destroy_rt(r);
		g_network_handle = NETWORK_UNSPECIFIED;
		g_last_io_error = rc;
		pthread_mutex_unlock(&g_op_lock);
		return rc;
	}

	native_log("Fuji setup complete. camera=%s", g_cam_name[0] ? g_cam_name : "(unknown)");
	pthread_mutex_unlock(&g_op_lock);
	return 0;
}

JNIEXPORT jstring JNICALL
Java_com_fujimonitor_app_Native_getCameraName(JNIEnv *env, jclass cls) {
	(void)cls;
	char name[sizeof(g_cam_name)];
	pthread_mutex_lock(&g_rt_lock);
	memcpy(name, g_cam_name, sizeof(name));
	pthread_mutex_unlock(&g_rt_lock);
	return (*env)->NewStringUTF(env, name);
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_getCameraState(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_rt_lock);
	jint v = (g_rt != NULL && g_rt->priv != NULL) ? g_rt->priv->camera_state : -1;
	pthread_mutex_unlock(&g_rt_lock);
	return v;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_getRemoteVersion(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_rt_lock);
	jint v = (g_rt != NULL && g_rt->priv != NULL) ? g_rt->priv->remote_version : -1;
	pthread_mutex_unlock(&g_rt_lock);
	return v;
}

#ifndef FUJI_AUTOTEST
// Monitor-only video reader. The socket is pinned by g_readers and has one
// consumer. No PTP lock, shared packet buffer or command transport state here.
static int monitor_wait(int fd, int64_t until) {
	for (;;) {
		if (g_abort_requested || g_monitor_stop) return PTP_CANCELLED;
		int64_t left = until - monotonic_ms();
		if (left <= 0) return 0;
		struct pollfd p = { .fd = fd, .events = POLLIN };
		int ready = poll(&p, 1, left > 100 ? 100 : (int)left);
		if (!ready || (ready < 0 && errno == EINTR)) continue;
		if (ready < 0 || !(p.revents & POLLIN)) return PTP_IO_ERR;
		return 1;
	}
}

static int monitor_exact(int fd, uint8_t *dst, unsigned count, int64_t until) {
	while (count) {
		int rc = monitor_wait(fd, until);
		if (rc <= 0) return rc ? rc : -4106;
		if (g_abort_requested || g_monitor_stop) return PTP_CANCELLED;
		int n = (int)recv(fd, dst, count, MSG_DONTWAIT);
		if (n < 0 && (errno == EINTR || errno == EAGAIN)) continue;
		if (n <= 0) return n == 0 ? PTP_CLOSED : PTP_IO_ERR;
		dst += n;
		count -= (unsigned)n;
	}
	return 0;
}

static jbyteArray monitor_frame(JNIEnv *env, int fd, int timeout) {
	int64_t start = monotonic_ms();
	int rc = fd <= 0 ? PTP_CLOSED : monitor_wait(fd, start + (timeout > 0 ? timeout : 1));
	if (rc <= 0) {
		g_last_read_error = rc; // 0: no frame started; safe to poll again.
		return NULL;
	}
	const int64_t ready = monotonic_ms(), until = ready + 8000;
	uint8_t buf[16384];
	uint32_t bytes = 0;
	unsigned copied = 0;
	rc = monitor_exact(fd, buf, 18, until);
	if (rc) goto fail;
	ptp_read_u32(buf, &bytes);
	if (bytes < 22 || bytes > 32u * 1024u * 1024u) { rc = PTP_IO_ERR; goto fail; }
	bytes -= 18;
	jbyteArray frame = (*env)->NewByteArray(env, (jsize)bytes);
	if (!frame) { rc = PTP_OUT_OF_MEM; goto fail; }
	while (copied < bytes) {
		unsigned n = bytes - copied;
		if (n > sizeof(buf)) n = sizeof(buf);
		rc = monitor_exact(fd, buf, n, until);
		if (rc) goto fail;
		(*env)->SetByteArrayRegion(env, frame, (jsize)copied, (jsize)n, (const jbyte *)buf);
		if ((*env)->ExceptionCheck(env)) { rc = PTP_OUT_OF_MEM; goto fail; }
		copied += n;
	}
	if (monotonic_ms() > until) { rc = -4106; goto fail; }
	if (g_monitor_stop || g_abort_requested) { rc = PTP_CANCELLED; goto fail; }
	if (monotonic_ms() - ready >= 250)
		native_log("lv slow frame: waitMs=%lld assembleMs=%lld bytes=%u",
			(long long)(ready-start), (long long)(monotonic_ms()-ready), bytes);
	g_last_read_error = 0;
	return frame;
fail:
	// Never interpret a payload suffix as the next header. The Java worker
	// exits on nonzero error. Leave the command channel alive for STOP.
	g_last_read_error = rc;
	native_log("lv incomplete: rc=%d elapsedMs=%lld copied=%u size=%u", rc,
		(long long)(monotonic_ms()-start), copied, bytes);
	return NULL;
}
// End monitor-only video reader

JNIEXPORT void JNICALL
Java_com_fujimonitor_app_Native_stopFrameReader(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	g_monitor_stop = 1; // does not shut down the command or event sockets
}
#endif

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_startLiveview(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	if (r == NULL || r->priv == NULL) {
		pthread_mutex_unlock(&g_op_lock);
		return -1;
	}
	if (g_gallery_active || g_abort_requested || g_liveview_requested) {
		pthread_mutex_unlock(&g_op_lock);
		return -4100;
	}
	g_liveview_requested = 1;
	native_log("=== startLiveview ===");
	log_rt_state(r, "before liveview");
	// fuji_setup also calls fuji_config_liveview. Observe only this explicit call.
	r->priv->settings_reply = cache_settings_reply;
	int rc = fuji_config_liveview(r);
	r->priv->settings_reply = NULL;
	log_rt_state(r, "after liveview");
	if (rc == 0 && !r->priv->opened_liveview_sockets) {
		native_log("libfuji did not open liveview sockets: camera_state=%d remote_ver=0x%X",
			r->priv->camera_state, r->priv->remote_version);
		rc = -3000;
	}
	if (rc || g_abort_requested) g_descriptors.len = g_events.len = 0;
	native_log("startLiveview rc=%d cached 0x902B=%zu D212=%zu", rc, g_descriptors.len, g_events.len);
	pthread_mutex_lock(&g_rt_lock);
	g_frames_ready = !rc && !g_abort_requested;
	pthread_mutex_unlock(&g_rt_lock);
	pthread_mutex_unlock(&g_op_lock);
	return rc;
}

static jbyteArray read_pinned_frame(JNIEnv *env, struct PtpRuntime *r, jint timeoutMs) {
#ifndef FUJI_AUTOTEST
	return monitor_frame(env, ptpip_video_fd(r), timeoutMs);
#else
	int fd = ptpip_video_fd(r);
	if (fd <= 0) {
		g_last_read_error = PTP_CLOSED;
		return NULL;
	}

	struct pollfd p = { .fd = fd, .events = POLLIN };
	int sel = poll(&p, 1, timeoutMs < 0 ? 0 : timeoutMs);
	if (sel == 0) {
		// No frame arrived within timeout. Not an error by itself.
		g_last_read_error = 0;
		return NULL;
	}
	if (sel < 0) {
		if (errno == EINTR) {
			g_last_read_error = 0;
		} else {
			g_last_read_error = -3;
			native_log("liveview poll() failed errno=%d", errno);
		}
		return NULL;
	}

	// Hold the PTP mutex while reading one complete frame into r->data. This
	// serializes access to r->data with capture()/command calls.
	ptp_mutex_lock(r);
	unsigned int size = 0;
	int rc = ptp_fuji_read_liveview_frame(r, &size);
	jbyteArray arr = NULL;
	if (rc == 0 && size > 0 && size < (32u * 1024u * 1024u)) {
		arr = (*env)->NewByteArray(env, (jsize)size);
		if (arr != NULL) {
			(*env)->SetByteArrayRegion(env, arr, 0, (jsize)size, (const jbyte *)r->data);
		}
	}
	ptp_mutex_unlock(r);

	if (rc < 0) {
		g_last_read_error = rc;
		native_log("liveview frame read failed rc=%d", rc);
	} else if (size == 0) {
		// Blocking read returned EOF: camera closed the stream.
		g_last_read_error = PTP_CLOSED;
	} else {
		g_last_read_error = 0;
	}
	return arr;
#endif
}

JNIEXPORT jbyteArray JNICALL
Java_com_fujimonitor_app_Native_readFrame(JNIEnv *env, jclass cls, jint timeoutMs) {
	(void)cls;
	pthread_mutex_lock(&g_rt_lock);
	struct PtpRuntime *r = g_rt;
	if (!r || !g_frames_ready || g_abort_requested || g_readers) {
		g_last_read_error = PTP_CLOSED;
		pthread_mutex_unlock(&g_rt_lock);
		return NULL;
	}
	++g_readers;
	pthread_mutex_unlock(&g_rt_lock);
	jbyteArray result = read_pinned_frame(env, r, timeoutMs);
	pthread_mutex_lock(&g_rt_lock);
	if (--g_readers == 0) pthread_cond_signal(&g_readers_idle);
	pthread_mutex_unlock(&g_rt_lock);
	return result;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_getLastReadError(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return g_last_read_error;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_capture(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	if (r == NULL || g_gallery_active) {
		pthread_mutex_unlock(&g_op_lock);
		return -1;
	}
	if (g_movie_recording) {
		// The X-A5 does not answer InitiateCapture while recording video, which
		// used to block the command socket for ~40 seconds. Refuse immediately.
		native_log("capture refused: movie recording is active");
		pthread_mutex_unlock(&g_op_lock);
		return -4001;
	}
	native_log("=== capture (photo) ===");
	g_cmd_in_flight = 1;
	int rc = fuji_capture(r);
	g_cmd_in_flight = 0;
	native_log("capture rc=%d", rc);
	if (rc == PTP_CHECK_CODE) {
		native_log("capture return code=0x%X", ptp_get_return_code(r));
	}
	pthread_mutex_unlock(&g_op_lock);
	return rc;
}

// Nonblocking UI cancellation. Never cancel a partially sent transaction or STOP.
static atomic_int g_preview_token;
JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_newPreviewToken(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return ++g_preview_token;
}

// Vendor opcodes 0x9020 (InitiateMovieCapture) / 0x9021 (TerminateMovieCapture).
// X-A5: 0x9020 works with no parameters. 0x9021 rejects a no-parameter request
// with PTP_RC_InvalidParameter (0x201D); like TerminateOpenCapture, it needs the
// transaction id of the matching start command as parameter 0.
JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_movie(JNIEnv *env, jclass cls, jboolean start) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	if (r == NULL || g_gallery_active) {
		pthread_mutex_unlock(&g_op_lock);
		return -1;
	}
	struct PtpCommand cmd;
	memset(&cmd, 0, sizeof(cmd));
	int rc;
	int ret;
	// libpict uses a recursive mutex. Keep the reply intact until decoded.
	g_cmd_in_flight = 1;
	ptp_mutex_lock(r);
	if (start) {
		uint32_t tid = (uint32_t)r->transaction;
		cmd.code = 0x9020;
		cmd.param_length = 0;
		native_log("=== movie START (opcode 0x9020) transId=0x%X ===", tid);
		rc = ptp_send(r, &cmd);
		ret = (rc == 0) ? 0 : ((rc == PTP_CHECK_CODE) ? (int)ptp_get_return_code(r) : rc);
		if (rc == 0) {
			g_movie_recording = 1;
			g_movie_start_trans_id = tid;
		}
		native_log("movie START rc=%d detail=0x%X (saved transId=0x%X, nextTrans=0x%X, filled=%u)",
			rc, ret, tid, (unsigned)r->transaction, (unsigned)r->data_filled_length);
	} else {
		cmd.code = 0x9021;
		cmd.param_length = 1;
		cmd.params[0] = g_movie_start_trans_id;
		native_log("=== movie STOP (opcode 0x9021) startTransId=0x%X recording=%d ===",
			g_movie_start_trans_id, g_movie_recording);
		rc = ptp_send(r, &cmd);
		ret = (rc == 0) ? 0 : ((rc == PTP_CHECK_CODE) ? (int)ptp_get_return_code(r) : rc);
		if (rc == 0) g_movie_recording = 0;
		native_log("movie STOP rc=%d detail=0x%X (recording=%d, nextTrans=0x%X, filled=%u)",
			rc, ret, g_movie_recording, (unsigned)r->transaction, (unsigned)r->data_filled_length);
	}
	ptp_mutex_unlock(r);
	g_cmd_in_flight = 0;
	pthread_mutex_unlock(&g_op_lock);
	return ret;
}

static int preview_focus_once(struct PtpRuntime *r, struct PtpCommand cmd, jint token);

// Touch-AF focus point: Fuji vendor opcode 0x9026 (SetFocusPoint).
// Parameter packing [y, x, 0x02, 0x03] as a little-endian uint32 matches the
// X-T100 implementation in hkr/fuji-cam-wifi-tool. Grid is 13 columns (x 1..13)
// by 7 rows (y 1..7). Confirmed on X-T100; on X-A5 this is preliminary and
// still needs verification on the device. If the camera rejects it, the return
// code is passed back to Java and the app shows an error.
JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_focusPoint(JNIEnv *env, jclass cls, jint x, jint y, jint token) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	if (r == NULL || g_gallery_active) {
		pthread_mutex_unlock(&g_op_lock);
		return -1;
	}
	if (g_abort_requested) {
		native_log("focusPoint skipped: abort requested");
		pthread_mutex_unlock(&g_op_lock);
		return -1;
	}
	if (g_movie_recording) {
		// The X-A5 does not answer SetFocusPoint while recording video; ptp_send
		// would hold g_op_lock for ~40 seconds and stall Live View and movie STOP.
		native_log("focusPoint refused: movie recording is active");
		pthread_mutex_unlock(&g_op_lock);
		return -4003;
	}
	if (x < 1 || x > 13 || y < 1 || y > 7) {
		native_log("focusPoint: invalid coordinates x=%d y=%d (expected x 1..13, y 1..7)", x, y);
		pthread_mutex_unlock(&g_op_lock);
		return -4002;
	}
	struct PtpCommand cmd;
	memset(&cmd, 0, sizeof(cmd));
	cmd.code = 0x9026;
	cmd.param_length = 1;
	cmd.params[0] = ((uint32_t)y & 0xFFu) | (((uint32_t)x & 0xFFu) << 8) |
	                (0x02u << 16) | (0x03u << 24);
	native_log("=== focusPoint 0x9026 x=%d y=%d param=0x%08X ===",
		x, y, (unsigned)cmd.params[0]);
	g_cmd_in_flight = 1;
	ptp_mutex_lock(r);
	int ret = preview_focus_once(r, cmd, token);
	ptp_mutex_unlock(r);
	g_cmd_in_flight = 0;
	native_log("focusPoint result=%d", ret);
	pthread_mutex_unlock(&g_op_lock);
	return (jint)ret;
}

// ---------------------------------------------------------------------------
// v0.3.0 manual settings protocol layer (not wired to UI in v0.2.2).
//
// Safety rules:
//  - every setting command is serialized with g_op_lock;
//  - ptp_mutex_lock(r) is held around the libpict call AND around reading the
//    return code / copying payload. The release monitor video reader is
//    independent; the legacy diagnostic build still shares r->data;
//  - while g_movie_recording is set only movie STOP (0x9021) is allowed. All
//    new get/set/step/capability calls return -4004 (or null) in REC until
//    phase 7 of docs/MANUAL-CONTROLS-RESEARCH.md is verified on the camera;
//  - g_cmd_in_flight covers the blocking ptp_send/ptp_get_prop_value call so
//    Java cleanup can wait or call nativeAbort().
// ---------------------------------------------------------------------------

static long long setting_now_ms(void) {
	struct timeval tv;
	gettimeofday(&tv, NULL);
	return (long long)tv.tv_sec * 1000LL + (long long)(tv.tv_usec / 1000);
}

// Must be called with ptp_mutex_lock(r) held. For Fuji PTP_IP_USB the reply
// starts with a data packet; the response packet follows it in r->data.
static int setting_effective_rc(struct PtpRuntime *r, int rc) {
	if (rc == 0) return 0;
	if (rc == PTP_CHECK_CODE) return (int)ptp_get_return_code(r);
	return rc;
}

// Must be called with ptp_mutex_lock(r) held after a successful send.
static int setting_copy_payload(struct PtpRuntime *r, uint8_t *dst, size_t dst_cap,
                                size_t *out_len) {
	*out_len = 0;
	if (r == NULL || r->data == NULL || dst == NULL) return -4005;
	if (r->connection_type != PTP_IP_USB && r->connection_type != PTP_USB) return -4005;
	if (r->data_filled_length < 12) return -4005;
	struct PtpBulkContainer *bulk = (struct PtpBulkContainer *)r->data;
	if (bulk->type != PTP_PACKET_TYPE_DATA) {
		native_log("setting: reply has no data packet (type=0x%X filled=%u)",
			(unsigned)bulk->type, (unsigned)r->data_filled_length);
		return -4005;
	}
	if (bulk->length < 12 || bulk->length > r->data_filled_length) {
		native_log("setting: bad data packet length=%u filled=%u",
			(unsigned)bulk->length, (unsigned)r->data_filled_length);
		return -4005;
	}
	size_t plen = (size_t)bulk->length - 12;
	if (plen > dst_cap) {
		native_log("setting: payload too large (%u > %u)", (unsigned)plen, (unsigned)dst_cap);
		return -4005;
	}
	if (plen > 0) memcpy(dst, r->data + 12, plen);
	*out_len = plen;
	return 0;
}

// Ignore empty polls and mode-only notifications, not the preceding settings.
static int has_settings_events(const uint8_t *payload, size_t len) {
	if (len < 2) return 0;
	const struct PtpFujiEvents *ev = (const struct PtpFujiEvents *)payload;
	if (ev->length > (len - 2) / sizeof(ev->events[0])) return 0;
	for (unsigned i = 0; i < ev->length; ++i) {
		uint16_t p = ev->events[i].code;
		if ((p >= 0x5003 && p <= 0x501F) || (p >= 0xD001 && p <= 0xD02F) ||
		    p == PTP_DPC_FUJI_LiveViewWhiteBalance || p == PTP_DPC_FUJI_Aperture ||
		    p == PTP_DPC_FUJI_ShutterSpeed || p == PTP_DPC_FUJI_ShutterSpeed2) return 1;
	}
	return 0;
}

// Called synchronously inside startLiveview, under g_op_lock and the PTP mutex.
// ptp_send has already advanced the transaction and returned success.
static void cache_settings_reply(struct PtpRuntime *r, uint16_t code) {
	if (g_abort_requested || r != g_rt || !r->data || r->connection_type != PTP_IP_USB) return;
	size_t filled = r->data_filled_length;
	if (filled < 24 || filled > r->data_length) return;
	const struct PtpBulkContainer *data = (const struct PtpBulkContainer *)r->data;
	if (data->type != PTP_PACKET_TYPE_DATA || data->length < 12 || data->length > filled - 12 ||
	    data->transaction != (uint32_t)r->transaction - 1u) return;
	const struct PtpBulkContainer *resp = (const struct PtpBulkContainer *)(r->data + data->length);
	if (resp->type != PTP_PACKET_TYPE_RESPONSE || resp->code != PTP_RC_OK ||
	    resp->transaction != data->transaction || resp->length != filled - data->length ||
	    resp->length > 32 || resp->length % 4) return;
	size_t len = data->length - 12;
	if (len > SETTINGS_PAYLOAD_MAX) return;
	struct SettingsPayload *dst;
	if (code == PTP_OC_FUJI_GetPropertyDescriptors && data->code == code && len >= 4) {
		// Only check the envelope here; descriptor forms belong to Java.
		uint32_t count;
		memcpy(&count, r->data + 12, sizeof(count));
		if (!count || count > (len - 4) / 9) return;
		dst = &g_descriptors;
	} else if (code == PTP_DPC_FUJI_EventsList_D212 && data->code == PTP_OC_GetDevicePropValue &&
	           has_settings_events(r->data + 12, len)) {
		dst = &g_events;
	} else return;
	memcpy(dst->bytes, r->data + 12, len);
	dst->len = len;
}

JNIEXPORT jbyteArray JNICALL
Java_com_fujimonitor_app_Native_cachedSettingsPayload(JNIEnv *env, jclass cls, jint code) {
	(void)cls;
	jbyteArray result = NULL;
	pthread_mutex_lock(&g_op_lock);
	const struct SettingsPayload *src = NULL;
	if (code == PTP_OC_FUJI_GetPropertyDescriptors) src = &g_descriptors;
	if (code == PTP_DPC_FUJI_EventsList_D212) src = &g_events;
	if (src && src->len && g_rt && !g_abort_requested && !g_gallery_active) {
		result = (*env)->NewByteArray(env, (jsize)src->len);
		if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)src->len, (const jbyte *)src->bytes);
	}
	pthread_mutex_unlock(&g_op_lock);
	return result;
}

static int setting_session_precheck(struct PtpRuntime *r, const char *what) {
	if (g_gallery_active) return -4100;
	if (r == NULL) {
		native_log("%s refused: no active session", what);
		return -1;
	}
	if (g_abort_requested) {
		native_log("%s refused: abort requested", what);
		return -1;
	}
	if (g_movie_recording) {
		native_log("%s refused: movie recording is active (phase 7 not verified)", what);
		return -4004;
	}
	if (r->operation_kill_switch || r->io_kill_switch) {
		native_log("%s refused: session is poisoned", what);
		return -4006;
	}
	return 0;
}

// 0x902B GetPropertyDescriptors. Returns the raw payload bytes (parsed in Java
// by CameraSettings.parseCapabilities) or NULL on error (details in the log).
JNIEXPORT jbyteArray JNICALL
Java_com_fujimonitor_app_Native_readCapabilities(JNIEnv *env, jclass cls) {
	(void)cls;
	uint8_t *buf = (uint8_t *)malloc(SETTINGS_PAYLOAD_MAX);
	if (buf == NULL) return NULL;
	size_t payload_len = 0;
	int result = -1;
	int rc = 0;
	int detail = 0;
	long long dur = 0;

	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	int pre = setting_session_precheck(r, "capabilities");
	if (pre != 0) {
		result = pre;
	} else {
		struct PtpCommand cmd;
		memset(&cmd, 0, sizeof(cmd));
		cmd.code = 0x902B;
		cmd.param_length = 0;
		long long t0 = setting_now_ms();
		ptp_mutex_lock(r);
		g_cmd_in_flight = 1;
		rc = ptp_send(r, &cmd);
		g_cmd_in_flight = 0;
		detail = setting_effective_rc(r, rc);
		if (rc == 0) {
			int cp = setting_copy_payload(r, buf, SETTINGS_PAYLOAD_MAX, &payload_len);
			result = (cp == 0) ? 0 : cp;
		} else {
			result = detail;
		}
		ptp_mutex_unlock(r);
		dur = setting_now_ms() - t0;
		if (result == 0) {
			native_log("capabilities 0x902B rc=0 detail=0x0 result=0 len=%u durMs=%lld",
				(unsigned)payload_len, dur);
		} else {
			native_log("capabilities 0x902B rc=%d detail=0x%X result=%d len=%u durMs=%lld",
				rc, (unsigned)detail, result, (unsigned)payload_len, dur);
		}
	}
	pthread_mutex_unlock(&g_op_lock);

	jbyteArray arr = NULL;
	if (result == 0 && payload_len > 0 && payload_len <= SETTINGS_PAYLOAD_MAX) {
		arr = (*env)->NewByteArray(env, (jsize)payload_len);
		if (arr != NULL) {
			(*env)->SetByteArrayRegion(env, arr, 0, (jsize)payload_len, (const jbyte *)buf);
		}
	}
	free(buf);
	return arr;
}

// 0x1015 D212 snapshot: u16 count followed by count * (u16 code, u32 value).
// Returns raw payload bytes or NULL on error (details in the log).
JNIEXPORT jbyteArray JNICALL
Java_com_fujimonitor_app_Native_readAllSettings(JNIEnv *env, jclass cls) {
	(void)cls;
	uint8_t *buf = (uint8_t *)malloc(SETTINGS_PAYLOAD_MAX);
	if (buf == NULL) return NULL;
	size_t payload_len = 0;
	int result = -1;
	int rc = 0;
	int detail = 0;
	long long dur = 0;

	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	int pre = setting_session_precheck(r, "settings snapshot");
	if (pre != 0) {
		result = pre;
	} else {
		long long t0 = setting_now_ms();
		ptp_mutex_lock(r);
		g_cmd_in_flight = 1;
		rc = ptp_get_prop_value(r, 0xD212);
		g_cmd_in_flight = 0;
		detail = setting_effective_rc(r, rc);
		if (rc == 0) {
			int cp = setting_copy_payload(r, buf, SETTINGS_PAYLOAD_MAX, &payload_len);
			result = (cp == 0) ? 0 : cp;
		} else {
			result = detail;
		}
		ptp_mutex_unlock(r);
		dur = setting_now_ms() - t0;
		if (result == 0) {
			native_log("settings snapshot 0x1015/0xD212 rc=0 detail=0x0 result=0 len=%u durMs=%lld",
				(unsigned)payload_len, dur);
		} else {
			native_log("settings snapshot 0x1015/0xD212 rc=%d detail=0x%X result=%d len=%u durMs=%lld",
				rc, (unsigned)detail, result, (unsigned)payload_len, dur);
		}
	}
	pthread_mutex_unlock(&g_op_lock);

	jbyteArray arr = NULL;
	if (result == 0 && payload_len > 0 && payload_len <= SETTINGS_PAYLOAD_MAX) {
		arr = (*env)->NewByteArray(env, (jsize)payload_len);
		if (arr != NULL) {
			(*env)->SetByteArrayRegion(env, arr, 0, (jsize)payload_len, (const jbyte *)buf);
		}
	}
	free(buf);
	return arr;
}

// Single 0x1015 GetDevicePropValue. out[0] = raw value bits, out[1] = payload
// length (1/2/4) on success; both are zeroed on failure.
JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_getSetting(JNIEnv *env, jclass cls, jint code, jintArray jout) {
	(void)cls;
	uint32_t value = 0;
	jint out_len = 0;
	int result = -1;
	int rc = 0;
	int detail = 0;
	size_t plen = 0;
	long long dur = 0;

	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	int pre = setting_session_precheck(r, "setting get");
	if (pre != 0) {
		result = pre;
	} else if (code <= 0 || code > 0xFFFF) {
		result = -4005;
		native_log("setting get: invalid code 0x%X", (unsigned)code);
	} else {
		uint8_t small[8];
		memset(small, 0, sizeof(small));
		long long t0 = setting_now_ms();
		ptp_mutex_lock(r);
		g_cmd_in_flight = 1;
		rc = ptp_get_prop_value(r, (int)code);
		g_cmd_in_flight = 0;
		detail = setting_effective_rc(r, rc);
		int cp = -4005;
		if (rc == 0) {
			cp = setting_copy_payload(r, small, sizeof(small), &plen);
		}
		ptp_mutex_unlock(r);
		dur = setting_now_ms() - t0;

		if (rc == 0 && cp == 0) {
			if (plen == 1) {
				value = small[0];
				out_len = 1;
			} else if (plen == 2) {
				value = (uint32_t)small[0] | ((uint32_t)small[1] << 8);
				out_len = 2;
			} else if (plen == 4) {
				value = (uint32_t)small[0] | ((uint32_t)small[1] << 8) |
				        ((uint32_t)small[2] << 16) | ((uint32_t)small[3] << 24);
				out_len = 4;
			} else {
				cp = -4005;
			}
		}
		if (rc == 0 && cp == 0) {
			result = 0;
		} else {
			result = (rc != 0) ? detail : cp;
		}
		if (result == 0) {
			native_log("setting get code=0x%04X rc=0 detail=0x0 result=0 len=%d val=0x%08X durMs=%lld",
				(unsigned)code, (int)out_len, value, dur);
		} else {
			native_log("setting get code=0x%04X rc=%d detail=0x%X result=%d len=%u durMs=%lld",
				(unsigned)code, rc, (unsigned)((rc != 0) ? detail : 0),
				result, (unsigned)plen, dur);
		}
	}
	pthread_mutex_unlock(&g_op_lock);

	if (jout != NULL) {
		jsize alen = (*env)->GetArrayLength(env, jout);
		jint vals[2];
		vals[0] = (jint)value;
		vals[1] = out_len;
		if (alen > 0) (*env)->SetIntArrayRegion(env, jout, 0, (alen < 2) ? alen : 2, vals);
	}
	return (jint)result;
}

// 0x1016 SetDevicePropValue: size=2 uses ptp_set_prop_value16, size=4 uses
// ptp_set_prop_value (4 data bytes). Refused during movie recording (-4004).
JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_setSetting(JNIEnv *env, jclass cls, jint code, jint value, jint size) {
	(void)env; (void)cls;
	int result = -1;
	int rc = 0;
	int detail = 0;
	long long dur = 0;

	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	int pre = setting_session_precheck(r, "setting set");
	if (pre != 0) {
		result = pre;
	} else if (code <= 0 || code > 0xFFFF) {
		result = -4005;
		native_log("setting set: invalid code 0x%X", (unsigned)code);
	} else if (size != 2 && size != 4) {
		result = -4005;
		native_log("setting set: invalid size %d (code=0x%04X)", (int)size, (unsigned)code);
	} else {
		long long t0 = setting_now_ms();
		ptp_mutex_lock(r);
		g_cmd_in_flight = 1;
		if (size == 2) {
			rc = ptp_set_prop_value16(r, (int)code, (uint16_t)value);
		} else {
			rc = ptp_set_prop_value(r, (int)code, (int)value);
		}
		g_cmd_in_flight = 0;
		detail = setting_effective_rc(r, rc);
		ptp_mutex_unlock(r);
		dur = setting_now_ms() - t0;
		result = (rc == 0) ? 0 : detail;
		native_log("setting set code=0x%04X val=0x%08X size=%d rc=%d detail=0x%X result=%d durMs=%lld",
			(unsigned)code, (unsigned)value, (int)size, rc, (unsigned)detail, result, dur);
	}
	pthread_mutex_unlock(&g_op_lock);
	return (jint)result;
}

// Vendor step opcodes: 0x902C shutter, 0x902D aperture, 0x902E exposure bias.
// dir=+1 sends param 1, dir=-1 sends param 0. Refused in REC (-4004).
JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_stepSetting(JNIEnv *env, jclass cls, jint opcode, jint dir) {
	(void)env; (void)cls;
	int result = -1;
	int rc = 0;
	int detail = 0;
	long long dur = 0;

	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	int pre = setting_session_precheck(r, "setting step");
	if (pre != 0) {
		result = pre;
	} else if (opcode != 0x902C && opcode != 0x902D && opcode != 0x902E) {
		result = -4005;
		native_log("setting step: unsupported opcode 0x%X", (unsigned)opcode);
	} else if (dir != 1 && dir != -1) {
		result = -4005;
		native_log("setting step: invalid direction %d", (int)dir);
	} else {
		struct PtpCommand cmd;
		memset(&cmd, 0, sizeof(cmd));
		cmd.code = (uint16_t)opcode;
		cmd.param_length = 1;
		cmd.params[0] = (dir > 0) ? 1u : 0u;
		long long t0 = setting_now_ms();
		ptp_mutex_lock(r);
		g_cmd_in_flight = 1;
		rc = ptp_send(r, &cmd);
		g_cmd_in_flight = 0;
		detail = setting_effective_rc(r, rc);
		ptp_mutex_unlock(r);
		dur = setting_now_ms() - t0;
		result = (rc == 0) ? 0 : detail;
		native_log("setting step op=0x%04X dir=%+d param=%u rc=%d detail=0x%X result=%d durMs=%lld",
			(unsigned)opcode, (int)dir, (unsigned)cmd.params[0], rc, (unsigned)detail, result, dur);
	}
	pthread_mutex_unlock(&g_op_lock);
	return (jint)result;
}

// Unblocks any thread stuck in a socket read (command or liveview) by shutting
// down the fds. Deliberately does NOT take g_op_lock, so it can be called while
// capture()/movie() is blocked in ptp_send().
JNIEXPORT void JNICALL
Java_com_fujimonitor_app_Native_nativeAbort(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	// Take only g_rt_lock: disconnect()/connect() clear g_rt under this lock
	// before destroying the runtime, so r is valid for the duration of
	// ptpip_abort(). Deliberately no g_op_lock (a command thread may hold it
	// while blocked in ptp_send()).
	pthread_mutex_lock(&g_rt_lock);
	struct PtpRuntime *r = g_rt;
	int aborting = g_connecting || r != NULL;
	if (g_connecting) {
		g_abort_requested = 1;
		if (g_setup_fd > 0) shutdown(g_setup_fd, SHUT_RDWR);
	} else if (r != NULL) {
		g_abort_requested = 1;
		ptpip_abort(r);
	}
	pthread_mutex_unlock(&g_rt_lock);
	if (aborting) native_log("=== nativeAbort: cancellation requested ===");
}

JNIEXPORT jboolean JNICALL
Java_com_fujimonitor_app_Native_isCommandInFlight(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return g_cmd_in_flight ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_pollEvents(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	if (g_gallery_active || r == NULL || r->priv == NULL) {
		pthread_mutex_unlock(&g_op_lock);
		return -1;
	}
	int rc = fuji_get_events(r);
	if (rc != 0) native_log("fuji_get_events rc=%d", rc);
	pthread_mutex_unlock(&g_op_lock);
	return rc;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_getIso(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_rt_lock);
	jint v = (g_rt != NULL && g_rt->priv != NULL) ? (jint)g_rt->priv->iso : -1;
	pthread_mutex_unlock(&g_rt_lock);
	return v;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_getAperture(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_rt_lock);
	jint v = (g_rt != NULL && g_rt->priv != NULL) ? (jint)g_rt->priv->fnumber : -1;
	pthread_mutex_unlock(&g_rt_lock);
	return v;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_getShutterSpeed(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_rt_lock);
	jint v = (g_rt != NULL && g_rt->priv != NULL) ? (jint)g_rt->priv->shutterspeed : -1;
	pthread_mutex_unlock(&g_rt_lock);
	return v;
}

JNIEXPORT void JNICALL
Java_com_fujimonitor_app_Native_disconnect(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	pthread_mutex_lock(&g_op_lock);
	// Detach g_rt under g_rt_lock first: once it is NULL, nativeAbort() and
	// readFrame() can no longer observe the runtime while shutdown_rt() frees it.
	struct PtpRuntime *r = detach_rt();
	if (r != NULL) {
		native_log("=== disconnect ===");
		shutdown_rt(r, "user disconnect");
	}
	g_network_handle = NETWORK_UNSPECIFIED;
	reset_rt_state();
	pthread_mutex_unlock(&g_op_lock);
}

// X-A5 wireless gallery. fuji_setup already negotiated DF25 and switched to
// state 11. No second fuji_config_image_gallery, OpenCapture or video reader.
enum {
	GAL_SESSION = -4100, GAL_HANDLE = -4101, GAL_PACKET = -4102,
	GAL_CHANGED = -4103, GAL_FILE = -4104, GAL_LIMIT = -4105,
	GAL_TIMEOUT = -4106, GAL_UNSAFE = -4107,
	GAL_MAX_COUNT = 100000, GAL_MAX_FILE = 64 * 1024 * 1024,
	GAL_MAX_THUMB = 2 * 1024 * 1024
};

struct Gallery {
	struct PtpRuntime *r;
	int fd;
	int64_t deadline;
	unsigned length;
	const atomic_int *generation; // NULL for gallery, diagnostics and STOP
	int token;
};

static int64_t gallery_now(void) {
	return monotonic_ms();
}

// Exact byte counts, including fragmented headers. No change to socket flags
// or the normal monitor's timeouts. A partial send only continues its suffix.
static int bounded_io(int fd, void *buf, unsigned n, int sending, int64_t until,
                      const struct Gallery *admission) {
	struct pollfd p = { .fd = fd, .events = sending ? POLLOUT : POLLIN };
	uint8_t *b = buf;
	while (n) {
		if (g_abort_requested) return PTP_CANCELLED;
		int64_t left = until - gallery_now();
		if (left <= 0) return GAL_TIMEOUT;
		int ready = poll(&p, 1, (int)left);
		if (ready < 0 && errno == EINTR) continue;
		if (!ready) return GAL_TIMEOUT;
		if (ready < 0 || !(p.revents & p.events)) return PTP_IO_ERR;
		if (g_abort_requested) return PTP_CANCELLED;
		// Only cancel before the first successful send. Finish an admitted
		// transaction, including the DATA phase, even after a UI pause.
		if (admission && b == (uint8_t *)buf && admission->generation &&
		    *admission->generation != admission->token) return PTP_CANCELLED;
		ssize_t k = sending ? send(fd, b, n, MSG_DONTWAIT | MSG_NOSIGNAL)
		                    : recv(fd, b, n, MSG_DONTWAIT);
		if (k < 0 && (errno == EINTR || errno == EAGAIN)) continue;
		if (k <= 0) return PTP_IO_ERR;
		b += k;
		n -= (unsigned)k;
	}
	return 0;
}

static int gallery_io(int fd, void *buf, unsigned n, int sending, int64_t until) {
	return bounded_io(fd, buf, n, sending, until, NULL);
}

// Use libpict's packet builders and session transaction counter, NOT ptp_send:
// it retries ignored commands (unsafe for DeleteObject), and its USB reader
// can grow the buffer without a limit. Reject stale or malformed transactions
// before parsing payloads. A framing/IO error permanently poisons the stream.
static int bounded_cmd(struct Gallery *g, struct PtpCommand cmd, unsigned cap,
                       uint32_t value, unsigned set_size) {
	struct PtpRuntime *r = g->r;
	if (g_abort_requested || r->operation_kill_switch || r->io_kill_switch) return GAL_SESSION;
	if (cmd.code == PTP_OC_SetDevicePropValue && set_size != 2 && set_size != 4) return GAL_PACKET;
	if (cmd.code == PTP_OC_DeleteObject && (cmd.param_length != 1 || !cmd.params[0] ||
	    cmd.params[0] > INT_MAX || cmd.params[0] > (unsigned)g_gallery_count || g_gallery_count <= 0))
		return GAL_HANDLE;
	if (cap > GAL_MAX_THUMB || cmd.param_length > 3 || r->transaction == INT_MAX) return GAL_LIMIT;
	if (r->data_length < cap + 32) {
		uint8_t *tmp = realloc(r->data, cap + 32);
		if (!tmp) return PTP_OUT_OF_MEM;
		r->data = tmp;
		r->data_length = cap + 32;
	}
	int64_t until = gallery_now() + 10000;
	if (until > g->deadline) until = g->deadline;
	g->length = r->data_filled_length = 0;
	unsigned n = ptp_new_cmd_packet(r, &cmd);
	int rc = bounded_io(g->fd, r->data, n, 1, until, g);
	if (rc == PTP_CANCELLED && !g_abort_requested && g->generation && *g->generation != g->token)
		return rc;
	if (rc) goto broken;
	if (cmd.code == PTP_OC_SetDevicePropValue) {
		uint8_t data[4];
		if (set_size == 4) ptp_write_u32(data, value);
		else ptp_write_u16(data, (uint16_t)value);
		n = ptpusb_new_data_packet(r, &cmd, data, set_size);
		rc = gallery_io(g->fd, r->data, n, 1, until);
		if (rc) goto broken;
	}
	for (int phase = 0; phase < 2; ++phase) {
		uint8_t h[12], params[20];
		uint32_t size, tid;
		uint16_t type, code;
		rc = gallery_io(g->fd, h, sizeof(h), 0, until);
		if (rc) goto broken;
		ptp_read_u32(h, &size);
		ptp_read_u16(h + 4, &type);
		ptp_read_u16(h + 6, &code);
		ptp_read_u32(h + 8, &tid);
		rc = GAL_PACKET;
		if (size < 12 || tid != (uint32_t)r->transaction) {
			native_log("gallery bad header len=%u type=%u code=%04X tid=%u", size, type, code, tid);
			goto broken;
		}
		size -= 12;
		if (type == PTP_PACKET_TYPE_DATA && !phase && cap && code == cmd.code && size <= cap) {
			rc = gallery_io(g->fd, r->data, size, 0, until);
			if (rc) goto broken;
			g->length = size;
			continue;
		}
		if (type != PTP_PACKET_TYPE_RESPONSE || size > sizeof(params) || size % 4 ||
		    code == 0xffff || (code >> 12 != 2 && code >> 12 != 10)) {
			native_log("gallery unexpected container bytes=%u type=%u code=%04X cap=%u", size, type, code, cap);
			goto broken;
		}
		rc = gallery_io(g->fd, params, size, 0, until);
		if (rc) goto broken;
		r->transaction++;
		if (code != PTP_RC_OK) {
			native_log("gallery op=%04X param=%u PTP=0x%04X", cmd.code, cmd.params[0], code);
			return code;
		}
		if (cap && !phase) return GAL_PACKET;
		if (cmd.code == PTP_OC_GetPartialObject && size) {
			uint32_t actual;
			ptp_read_u32(params, &actual);
			if (actual != g->length) return GAL_PACKET;
		}
		return 0;
	}
	rc = GAL_PACKET;
broken:
	r->operation_kill_switch = 1;
	native_log("gallery stream unusable op=%04X tid=%d rc=%d; reconnect required", cmd.code, r->transaction, rc);
	return rc;
}

// Existing gallery and AutoTest callers always use u16 for SET.
static int gallery_cmd(struct Gallery *g, struct PtpCommand cmd, unsigned cap, uint16_t value) {
	return bounded_cmd(g, cmd, cap, value, 2);
}

static int gallery_get(struct Gallery *g, uint16_t op, uint32_t arg, unsigned cap) {
	return gallery_cmd(g, (struct PtpCommand){ .code = op, .param_length = 1, .params = {arg} }, cap, 0);
}

static int gallery_set(struct Gallery *g, uint16_t prop, uint16_t value) {
	return gallery_cmd(g, (struct PtpCommand){ .code = PTP_OC_SetDevicePropValue,
		.param_length = 1, .params = {prop} }, 0, value);
}

static void gallery_shutdown(struct PtpRuntime *r) {
	if (r->operation_kill_switch || r->io_kill_switch || g_abort_requested) return;
	struct Gallery g = { .r = r, .fd = ptpip_cmd_fd(r), .deadline = gallery_now() + 2500 };
	g_cmd_in_flight = 1;
	ptp_mutex_lock(r);
	if (g_gallery_size_enabled) gallery_set(&g, PTP_DPC_FUJI_EnableCorrectFileSize_D227, 0);
	int rc = gallery_cmd(&g, (struct PtpCommand){ .code = PTP_OC_CloseSession }, 0, 0);
	if (!r->operation_kill_switch && !g_abort_requested) {
		uint8_t goodbye[8] = {8, 0, 0, 0, 255, 255, 255, 255};
		gallery_io(g.fd, goodbye, sizeof(goodbye), 1, g.deadline);
	}
	ptp_mutex_unlock(r);
	g_cmd_in_flight = 0;
	native_log("gallery close rc=%d", rc);
}

// Always pair with gallery_end, including failed prechecks.
static int gallery_begin(struct Gallery *g, int handle, int listing, int timeout) {
	pthread_mutex_lock(&g_op_lock);
	struct PtpRuntime *r = g_rt;
	if (!r || !r->priv || !r->data || g_abort_requested || g_movie_recording || g_liveview_requested ||
	    r->operation_kill_switch || r->io_kill_switch || r->connection_type != PTP_IP_USB ||
	    r->priv->transport != FUJI_FEATURE_WIRELESS_COMM || r->priv->camera_state != FUJI_MODE_REMOTE_IMG_VIEW ||
	    r->priv->remote_image_view_version <= 0 || ptpip_cmd_fd(r) <= 0) return GAL_SESSION;
	if (!listing && (handle <= 0 || handle > g_gallery_count)) return GAL_HANDLE;
	g_gallery_active = 1;
	g_cmd_in_flight = 1;
	ptp_mutex_lock(r);
	*g = (struct Gallery){ .r = r, .fd = ptpip_cmd_fd(r), .deadline = gallery_now() + timeout };
	return 0;
}

static int gallery_end(struct Gallery *g, const char *what, int handle, int rc) {
	if (g->r) {
		ptp_mutex_unlock(g->r);
		g_cmd_in_flight = 0;
	}
	// Do not misreport a confirmed deletion as cancelled if abort raced with
	// the final JNI return. Any interrupted receive already failed above.
	if (g_abort_requested && !rc && strcmp(what, "delete")) rc = PTP_CANCELLED;
	if (rc || !strcmp(what, "delete") || !strcmp(what, "download"))
		native_log("gallery %s handle=%d rc=%d", what, handle, rc);
	pthread_mutex_unlock(&g_op_lock);
	return rc;
}

// Like fuji_get_events, but check the packed array before using the count.
// A change in the one-based index space invalidates the displayed list.
static int gallery_events(struct Gallery *g) {
	int rc = gallery_get(g, PTP_OC_GetDevicePropValue, PTP_DPC_FUJI_EventsList_D212, 65536);
	if (rc) return rc;
	const uint8_t *p = g->r->data;
	uint16_t n;
	if (g->length == 0) return 0;
	if (g->length < 2) return GAL_PACKET;
	ptp_read_u16(p, &n);
	if (n > (g->length - 2) / 6) return GAL_PACKET;
	int count = g->r->priv->num_objects;
	for (unsigned i = 0; i < n; ++i) {
		uint16_t prop;
		uint32_t value;
		ptp_read_u16(p + 2 + i * 6, &prop);
		ptp_read_u32(p + 4 + i * 6, &value);
		if (prop == PTP_DPC_FUJI_CameraState_DF00 && value != FUJI_MODE_REMOTE_IMG_VIEW) {
			g->r->operation_kill_switch = 1;
			return GAL_SESSION;
		}
		if (prop == PTP_DPC_FUJI_ObjectCount_D222) {
			if (value > GAL_MAX_COUNT) return GAL_LIMIT;
			count = (int)value;
		}
	}
	g->r->priv->num_objects = count;
	if (g_gallery_count >= 0 && count != g_gallery_count) {
		g_gallery_count = -1;
		return GAL_CHANGED;
	}
	return 0;
}

// Wireless Communication (not USB or XApp) uses one-based object indices
// from D222, not USB GetObjectHandles. Match ptp_fuji_get_object_handles,
// using fuji_to_oh and checking counts before allocation. Never guess a count.
JNIEXPORT jintArray JNICALL
Java_com_fujimonitor_app_Native_galleryHandles(JNIEnv *env, jclass cls) {
	(void)cls;
	struct Gallery g = {0};
	jintArray out = NULL;
	int rc = gallery_begin(&g, 0, 1, 15000);
	if (rc) goto done;
	g_gallery_count = -1;
	struct PtpUserPriv *p = g.r->priv;
	rc = gallery_events(&g);
	if (rc) goto done;
	int count = p->num_objects;
	if (count < 0) {
		rc = gallery_get(&g, PTP_OC_GetDevicePropValue, PTP_DPC_FUJI_ObjectCount_D222, 4);
		if (rc) goto done;
		uint32_t n = 0;
		if (g.length == 4) ptp_read_u32(g.r->data, &n);
		else if (g.length == 2) { uint16_t s; ptp_read_u16(g.r->data, &s); n = s; }
		else { rc = GAL_PACKET; goto done; }
		if (n > GAL_MAX_COUNT) { rc = GAL_LIMIT; goto done; }
		count = p->num_objects = (int)n;
	}
	if (count > GAL_MAX_COUNT || fuji_get_card(g.r)->object_handle_list) { rc = GAL_LIMIT; goto done; }
	out = (*env)->NewIntArray(env, count);
	if (!out) { rc = PTP_OUT_OF_MEM; goto done; }
	jint handles[256];
	for (int i = 0; i < count; i += 256) {
		int n = count - i < 256 ? count - i : 256;
		for (int j = 0; j < n; ++j) handles[j] = fuji_to_oh(g.r, i + j);
		(*env)->SetIntArrayRegion(env, out, i, n, handles);
		if ((*env)->ExceptionCheck(env)) { rc = PTP_OUT_OF_MEM; goto done; }
	}
	g_gallery_count = count;
	native_log("gallery D222 count=%d state=%d", count, p->camera_state);
done:
	return gallery_end(&g, "handles", 0, rc) ? NULL : out;
}

// Keep PTP UTF-16 code units intact. libpict's generic ptp_read_string loses
// non-ASCII characters and has no input end pointer; neither is safe for delete.
struct GalleryInfo {
	uint32_t bytes, storage;
	uint16_t format, protection;
	jchar field[6][255];
	int len[6];
};

static int gallery_string(const uint8_t **cursor, const uint8_t *end, jchar *dst, int *len) {
	const uint8_t *p = *cursor;
	if (p >= end) return GAL_PACKET;
	unsigned n = *p++;
	if ((size_t)(end - p) < n * 2) return GAL_PACKET;
	for (unsigned i = 0; i < n; ++i, p += 2) {
		uint16_t c;
		ptp_read_u16(p, &c);
		if ((c == 0) != (i == n - 1)) return GAL_PACKET;
		dst[i] = c;
	}
	*len = n ? (int)n - 1 : 0;
	*cursor = p;
	return 0;
}

static void gallery_decimal(struct GalleryInfo *oi, int index, uint32_t value) {
	char buf[16];
	int n = snprintf(buf, sizeof(buf), "%u", (unsigned)value);
	for (int i = 0; i < n; ++i) oi->field[index][i] = buf[i];
	oi->len[index] = n;
}

static int gallery_info(struct Gallery *g, int handle, struct GalleryInfo *oi, int reassert_size) {
	// D227=0 may return a 100 KB placeholder. Keep accurate sizes enabled
	// throughout this dedicated session, including the final pre-delete read.
	if (reassert_size || !g_gallery_size_enabled) {
		int rc = gallery_set(g, PTP_DPC_FUJI_EnableCorrectFileSize_D227, 1);
		if (rc) return rc;
		g_gallery_size_enabled = 1;
	}
	int rc = gallery_get(g, PTP_OC_GetObjectInfo, handle, 65536);
	if (rc) return rc;
	if (g->length < 52) return GAL_PACKET;
	const uint8_t *p = g->r->data, *end = p + g->length;
	ptp_read_u32(p, &oi->storage);
	ptp_read_u16(p + 4, &oi->format);
	ptp_read_u16(p + 6, &oi->protection);
	ptp_read_u32(p + 8, &oi->bytes);
	p += 52;
	if (gallery_string(&p, end, oi->field[0], &oi->len[0]) || !oi->len[0] ||
	    gallery_string(&p, end, oi->field[3], &oi->len[3])) return GAL_PACKET;
	gallery_decimal(oi, 1, oi->bytes);
	gallery_decimal(oi, 2, oi->format);
	gallery_decimal(oi, 4, oi->protection);
	gallery_decimal(oi, 5, oi->storage);
	return 0;
}

JNIEXPORT jobjectArray JNICALL
Java_com_fujimonitor_app_Native_galleryInfo(JNIEnv *env, jclass cls, jint handle) {
	(void)cls;
	struct Gallery g = {0};
	struct GalleryInfo oi;
	jobjectArray out = NULL;
	int rc = gallery_begin(&g, handle, 0, 15000);
	if (!rc) rc = gallery_info(&g, handle, &oi, 0);
	if (!rc) {
		jclass string = (*env)->FindClass(env, "java/lang/String");
		if (string) out = (*env)->NewObjectArray(env, 6, string, NULL);
		if (!out) rc = PTP_OUT_OF_MEM;
		for (int i = 0; !rc && i < 6; ++i) {
			jstring s = (*env)->NewString(env, oi.field[i], oi.len[i]);
			if (!s) { rc = PTP_OUT_OF_MEM; break; }
			(*env)->SetObjectArrayElement(env, out, i, s);
			(*env)->DeleteLocalRef(env, s);
			if ((*env)->ExceptionCheck(env)) rc = PTP_OUT_OF_MEM;
		}
	}
	return gallery_end(&g, "info", handle, rc) ? NULL : out;
}

JNIEXPORT jbyteArray JNICALL
Java_com_fujimonitor_app_Native_galleryThumb(JNIEnv *env, jclass cls, jint handle) {
	(void)cls;
	struct Gallery g = {0};
	jbyteArray out = NULL;
	int rc = gallery_begin(&g, handle, 0, 20000);
	// Same prerequisite as fuji_get_thumb on recent remote versions.
	if (!rc && g.r->priv->remote_version > 0x20006)
		rc = gallery_get(&g, PTP_OC_GetObjectInfo, handle, 65536);
	if (!rc) rc = gallery_get(&g, PTP_OC_GetThumb, handle, GAL_MAX_THUMB);
	if (!rc && (g.length < 100 || g.r->data[0] != 0xff || g.r->data[1] != 0xd8)) rc = GAL_PACKET;
	if (!rc) {
		out = (*env)->NewByteArray(env, (jsize)g.length);
		if (out) (*env)->SetByteArrayRegion(env, out, 0, (jsize)g.length, (const jbyte *)g.r->data);
		if (!out || (*env)->ExceptionCheck(env)) rc = PTP_OUT_OF_MEM;
	}
	return gallery_end(&g, "thumb", handle, rc) ? NULL : out;
}

static int gallery_jpeg(const struct GalleryInfo *oi) {
	return oi->format == PTP_OF_JPEG && oi->bytes >= 4 && oi->bytes <= GAL_MAX_FILE;
}

static int gallery_snapshot(JNIEnv *env, jobjectArray expected, struct GalleryInfo *copy);

static int gallery_matches(const struct GalleryInfo *copy, const struct GalleryInfo *oi) {
	for (int i = 0; i < 6; ++i) {
		if (copy->len[i] != oi->len[i] || memcmp(copy->field[i], oi->field[i], oi->len[i] * sizeof(jchar))) {
			native_log("gallery identity mismatch: field %d changed", i);
			return 0;
		}
	}
	return 1;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_galleryDownload(JNIEnv *env, jclass cls, jint handle, jint fd,
		jlong expected, jobjectArray expectedInfo) {
	(void)cls;
	struct Gallery g = {0};
	struct GalleryInfo oi, copy;
	struct stat st;
	int rc = gallery_begin(&g, handle, 0, 180000);
	if (rc) goto done;
	if (!gallery_snapshot(env, expectedInfo, &copy)) { rc = GAL_CHANGED; goto done; }
	// Only an empty, seekable output (MediaStore file), never a pipe/socket
	// which could block forever or a file that already holds user data.
	if (fd < 0 || fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size || lseek(fd, 0, SEEK_CUR) != 0) {
		rc = GAL_FILE; goto done;
	}
	if (expected < 4 || expected > GAL_MAX_FILE) { rc = GAL_LIMIT; goto done; }
	rc = gallery_events(&g);
	if (rc) goto done;
	// Wireless Communication uses D227, not XApp's D226. Reassert accurate
	// sizing and require a fresh identity match before any partial reads.
	rc = gallery_info(&g, handle, &oi, 1);
	if (rc) goto done;
	if (!gallery_jpeg(&oi) || oi.bytes != expected || !gallery_matches(&copy, &oi)) {
		rc = GAL_CHANGED; goto done;
	}
	unsigned offset = 0;
	uint16_t head = 0, tail = 0;
	for (unsigned chunks = 0; offset < oi.bytes; ++chunks) {
		if (chunks >= 1024) { rc = GAL_LIMIT; break; }
		unsigned ask = oi.bytes - offset;
		if (ask > FUJI_MAX_PARTIAL_OBJECT) ask = FUJI_MAX_PARTIAL_OBJECT;
		rc = gallery_cmd(&g, (struct PtpCommand){ .code = PTP_OC_GetPartialObject,
			.param_length = 3, .params = { (uint32_t)handle, offset, ask } }, ask, 0);
		if (rc) break;
		if (!g.length) { rc = GAL_PACKET; break; }
		const uint8_t *buf = g.r->data;
		for (unsigned i = 0; i < g.length && offset + i < 2; ++i) head = (head << 8) | buf[i];
		if (offset + g.length >= 2 && head != 0xffd8) { rc = GAL_PACKET; break; }
		if (g.length >= 2) tail = buf[g.length - 2];
		tail = (tail << 8) | buf[g.length - 1];
		for (unsigned sent = 0; sent < g.length;) {
			if (g_abort_requested) { rc = PTP_CANCELLED; goto done; }
			if (gallery_now() >= g.deadline) { rc = GAL_TIMEOUT; goto done; }
			ssize_t n = write(fd, buf + sent, g.length - sent);
			if (n < 0 && errno == EINTR) continue;
			if (n <= 0) { rc = GAL_FILE; goto done; }
			sent += (unsigned)n;
		}
		offset += g.length;
	}
	if (!rc && (offset != oi.bytes || tail != 0xffd9)) rc = GAL_PACKET;
	if (!rc && (fstat(fd, &st) || st.st_size != expected)) rc = GAL_FILE;
	native_log("gallery bytes=%u expected=%lld", offset, (long long)expected);
done:
	return gallery_end(&g, "download", handle, rc);
}

// Snapshot Java's mutable array before any blocking operations. Compare the
// fresh response against that snapshot without JNI calls in the final gap.
static int gallery_snapshot(JNIEnv *env, jobjectArray expected, struct GalleryInfo *copy) {
	if (!expected || (*env)->GetArrayLength(env, expected) != 6) return 0;
	for (int i = 0; i < 6; ++i) {
		jstring s = (jstring)(*env)->GetObjectArrayElement(env, expected, i);
		if (!s || (*env)->ExceptionCheck(env)) return 0;
		int n = (*env)->GetStringLength(env, s);
		if (n <= 0 || n > 254) return 0;
		copy->len[i] = n;
		(*env)->GetStringRegion(env, s, 0, n, copy->field[i]);
		(*env)->DeleteLocalRef(env, s);
		if ((*env)->ExceptionCheck(env)) return 0;
	}
	return 1;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_galleryDelete(JNIEnv *env, jclass cls, jint handle, jobjectArray expected) {
	(void)cls;
	struct Gallery g = {0};
	struct GalleryInfo oi, copy;
	int rc = gallery_begin(&g, handle, 0, 25000);
	if (rc) goto done;
	if (!gallery_snapshot(env, expected, &copy)) { rc = GAL_CHANGED; goto done; }
	rc = gallery_events(&g);
	if (rc) goto done;
	rc = gallery_info(&g, handle, &oi, 1);
	if (rc) goto done;
	if (!gallery_jpeg(&oi) || oi.protection != 0 || !oi.len[3]) { rc = GAL_UNSAFE; goto done; }
	if (!gallery_matches(&copy, &oi)) { rc = GAL_CHANGED; goto done; }
	if (g_abort_requested || g_movie_recording || g_liveview_requested) { rc = GAL_SESSION; goto done; }
	// Single handle, no format wildcard, no PTP retry, no intervening commands.
	rc = gallery_get(&g, PTP_OC_DeleteObject, (uint32_t)handle, 0);
	if (rc < 0) native_log("gallery delete outcome unknown; refresh after reconnect, do not retry");
	// Wireless indexes may have shifted. Never reuse the old list after an
	// attempt, and never turn a post-delete refresh into a retry.
	g_gallery_count = g.r->priv->num_objects = -1;
done:
	return gallery_end(&g, "delete", handle, rc);
}

// Called with g_op_lock and r->mutex held. No ptp_send retry for 0x9026.
static int preview_focus_once(struct PtpRuntime *r, struct PtpCommand cmd, jint token) {
	if (token != g_preview_token || g_abort_requested) return PTP_CANCELLED;
	if (!g_liveview_requested || !g_frames_ready || r->connection_type != PTP_IP_USB ||
	    ptpip_cmd_fd(r) <= 0 || !r->data || g_movie_recording || g_gallery_active || cmd.code != 0x9026)
		return GAL_SESSION;
	struct Gallery io = { .r = r, .fd = ptpip_cmd_fd(r), .deadline = gallery_now() + 3500,
	                      .generation = &g_preview_token, .token = token };
	int rc = gallery_cmd(&io, cmd, 0, 0);
	if (r->operation_kill_switch && !g_abort_requested)
		Java_com_fujimonitor_app_Native_nativeAbort(NULL, NULL);
	return rc;
}

// One preview command and its D212 readback share a deadline and transaction
// stream. A confirmed write followed by a failed read is NOT a rejected write.
enum { PREVIEW_UNVERIFIED = -4007, PREVIEW_BUSY = -4008 };

static int preview_command(jint code, jint value, jint size, struct PtpCommand *cmd) {
	if (!code || code == 0x902B) return !value && !size;
	cmd->param_length = 1;
	if ((code == 0xD02A && size == 4) ||
	    ((code == 0x5005 || code == 0xD001) && size == 2 && (uint32_t)value <= UINT16_MAX)) {
		cmd->code = PTP_OC_SetDevicePropValue;
		cmd->params[0] = (uint32_t)code;
		return 1;
	}
	if (size || (value != 1 && value != -1)) return 0;
	switch (code) {
	case 0xD240: cmd->code = 0x902C; break;
	case 0x5007:
		// X-A5: 0x902D param 0 raised f/4.0 to f/4.5. Map +1 to a larger f-number, -1 to a smaller one.
		cmd->code = 0x902D;
		cmd->params[0] = value > 0 ? 0u : 1u;
		return 1;
	case 0x5010: cmd->code = 0x902E; break;
	default: return 0;
	}
	cmd->params[0] = value > 0 ? 1u : 0u;
	return 1;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_adjustPreview(JNIEnv *env, jclass cls, jint code, jint value,
                                             jint size, jbyteArray events, jint token) {
	struct PtpCommand cmd = {0};
	if (!preview_command(code, value, size, &cmd) || !events ||
	    (*env)->GetArrayLength(env, events) < SETTINGS_PAYLOAD_MAX) return -4005;
	// The monitor reader never owns the PTP mutex. Keep all command guards.
	if (pthread_mutex_trylock(&g_op_lock)) {
		native_log("preview busy: op_lock code=%04X", (unsigned)code);
		return PREVIEW_BUSY;
	}
	struct PtpRuntime *r = g_rt;
	int rc = -1, ack = 0;
	if (!r || !r->mutex) goto done;
	int64_t deadline = monotonic_ms() + 3000;
	struct timespec wait;
	clock_gettime(CLOCK_REALTIME, &wait);
	wait.tv_nsec += 250000000L;
	if (wait.tv_nsec >= 1000000000L) { wait.tv_sec++; wait.tv_nsec -= 1000000000L; }
	if (pthread_mutex_timedlock(r->mutex, &wait)) {
		native_log("preview busy: ptp_lock code=%04X", (unsigned)code);
		rc = PREVIEW_BUSY; goto done;
	}
	rc = setting_session_precheck(r, "preview");
	if (rc) goto unlock;
	if (g_cmd_in_flight) {
		native_log("preview busy: command code=%04X", (unsigned)code);
		rc = PREVIEW_BUSY; goto unlock;
	}
	if (!g_liveview_requested || !g_frames_ready || g_last_read_error || !r->priv || !r->data ||
	    r->connection_type != PTP_IP_USB || r->priv->transport != FUJI_FEATURE_WIRELESS_COMM ||
	    r->priv->camera_state != FUJI_REMOTE_ACCESS || !r->priv->opened_liveview_sockets ||
	    ptpip_video_fd(r) <= 0 || ptpip_cmd_fd(r) <= 0 || g_abort_requested) {
		rc = GAL_SESSION;
		goto unlock;
	}
	// Reserve capacity and both transaction IDs before making a change.
	if (r->data_length < SETTINGS_PAYLOAD_MAX + 32 || r->transaction < 0 ||
	    r->transaction > INT_MAX - (code ? 2 : 1)) { rc = GAL_LIMIT; goto unlock; }
	if (monotonic_ms() >= deadline) { rc = GAL_TIMEOUT; goto unlock; }
	struct Gallery io = { .r = r, .fd = ptpip_cmd_fd(r), .deadline = deadline,
	                      .generation = &g_preview_token, .token = token };
	if (token != g_preview_token) { rc = PTP_CANCELLED; goto unlock; }
	g_cmd_in_flight = 1;
	if (code == 0x902B) {
		rc = gallery_cmd(&io, (struct PtpCommand){.code = 0x902B}, SETTINGS_PAYLOAD_MAX, 0);
		if (!rc && !g_abort_requested && io.length >= 4) {
			(*env)->SetByteArrayRegion(env, events, 0, (jsize)io.length, (const jbyte *)r->data);
			if ((*env)->ExceptionCheck(env)) rc = PTP_OUT_OF_MEM;
		} else if (!rc) rc = -4005;
		goto finish;
	}
	if (code) {
		rc = bounded_cmd(&io, cmd, 0, (uint32_t)value, (unsigned)size);
		if (rc) goto finish;
		ack = 1;
	}
	rc = gallery_get(&io, PTP_OC_GetDevicePropValue, PTP_DPC_FUJI_EventsList_D212, SETTINGS_PAYLOAD_MAX);
	// A complete OK response without a DATA phase is distinct from broken framing.
	if (rc == GAL_PACKET && !r->operation_kill_switch && !io.length) rc = 0;
	if (!rc && !g_abort_requested) {
		if (io.length) {
			uint16_t count;
			if (io.length < 2) { rc = -4005; goto finish; }
			ptp_read_u16(r->data, &count);
			if (io.length != 2u + 6u * count) { rc = -4005; goto finish; }
			(*env)->SetByteArrayRegion(env, events, 0, (jsize)io.length, (const jbyte *)r->data);
			if ((*env)->ExceptionCheck(env)) rc = PTP_OUT_OF_MEM;
		} else if (!ack) rc = -4005;
	}
finish:
	if (rc > 0) rc = -rc; // PTP refusal, never a byte count
	if (!rc && g_abort_requested) rc = PTP_CANCELLED;
	if (r->operation_kill_switch && !g_abort_requested) {
		// Do not leave the video reader running on a desynchronized session.
		Java_com_fujimonitor_app_Native_nativeAbort(env, cls);
	}
	g_cmd_in_flight = 0;
	native_log("preview code=%04X ack=%d rc=%d bytes=%u abort=%d ms=%lld", (unsigned)code, ack, rc,
	           io.length, (int)g_abort_requested, (long long)(monotonic_ms() - deadline + 3000));
	if (!rc) rc = (int)io.length;
	else if (ack) rc = PREVIEW_UNVERIFIED;
unlock:
	ptp_mutex_unlock(r);
done:
	pthread_mutex_unlock(&g_op_lock);
	return rc;
}
