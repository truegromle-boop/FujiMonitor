// Autotest only. Share the session and locks, not a second copy of the runtime.
#define Java_com_fujimonitor_app_Native_startLiveview monitor_start_liveview
#define Java_com_fujimonitor_app_Native_connect monitor_connect
#define Java_com_fujimonitor_app_Native_disconnect monitor_disconnect
#define FUJI_AUTOTEST 1
#include "../app/src/main/cpp/native-lib.c"
#undef Java_com_fujimonitor_app_Native_connect
#undef Java_com_fujimonitor_app_Native_disconnect
#undef Java_com_fujimonitor_app_Native_startLiveview

// Keep lifecycle + arming atomic across the monitor's internal lock releases.
// All phase/epoch changes are under g_op_lock. Only the worker which opened
// this Live View may issue test commands, even if a runtime address is reused.
static pthread_mutex_t lifecycle = PTHREAD_MUTEX_INITIALIZER;
static uint64_t epoch;
static _Thread_local uint64_t worker_epoch;
static atomic_int movie_cancelled;
static enum { AF_CLOSED, AF_FIRST, AF_RESTORE, AF_VERIFY, AF_CONFIRMED } af_phase;
static jint af_original, af_target;
static enum { TEST_OFF, TEST_READY, TEST_AF, MOVIE_READY, REC_BEFORE, REC_ARMED,
              REC_MOVED, REC_READ, STOP_ONLY, MOVIE_STOPPED, RESTORE_VERIFY,
              MOVIE_FAILED, MOVIE_DONE } phase;
static uint32_t movie_tid;
static int64_t movie_snapshot_ms, movie_frame_ms, movie_started_ms;
static int movie_set_ack, movie_target_seen;
static int movie_attempted; // Sticky for the entire connection, including repeats.

static void begin_suite(void) {
	phase = TEST_READY;
	af_phase = AF_FIRST;
	af_original = af_target = 0;
	movie_tid = 0;
	movie_snapshot_ms = movie_frame_ms = movie_started_ms = -1;
	movie_set_ack = movie_target_seen = 0;
}

static void disarm_tests(void) {
	pthread_mutex_lock(&g_op_lock);
	// Both disconnect and reconnect call shutdown_rt. After any START attempt
	// use its sockets-only branch, never automatic STOP, EndLiveview or goodbye.
	if (movie_attempted && g_rt && !g_abort_requested)
		Java_com_fujimonitor_app_Native_nativeAbort(NULL, NULL);
	movie_attempted = 0;
	phase = TEST_OFF;
	af_phase = AF_CLOSED;
	pthread_mutex_unlock(&g_op_lock);
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_connect(JNIEnv *env, jclass cls, jstring name, jlong handle) {
	pthread_mutex_lock(&lifecycle);
	disarm_tests();
	movie_cancelled = 0;
	jint rc = monitor_connect(env, cls, name, handle);
	pthread_mutex_unlock(&lifecycle);
	return rc;
}

JNIEXPORT void JNICALL
Java_com_fujimonitor_app_Native_disconnect(JNIEnv *env, jclass cls) {
	pthread_mutex_lock(&lifecycle);
	disarm_tests();
	monitor_disconnect(env, cls);
	pthread_mutex_unlock(&lifecycle);
}

// g_op_lock held. fuji_setup left the sockets open. Let fuji_config_liveview
// switch DF00/DF01 and negotiate DF24; never fake state 6 or close the session.
static int leave_gallery(void) {
	struct PtpRuntime *r = g_rt;
	if (!r || !r->priv || !r->mutex || g_abort_requested || g_liveview_requested ||
	    phase != TEST_OFF || g_movie_recording || g_cmd_in_flight) return GAL_SESSION;
	if (r->operation_kill_switch || r->io_kill_switch) return GAL_SESSION;
	if (!g_gallery_active) return 0;
	if (!r->data || r->connection_type != PTP_IP_USB || ptpip_cmd_fd(r) <= 0 || ptpip_video_fd(r) <= 0 ||
	    r->priv->transport != FUJI_FEATURE_WIRELESS_COMM ||
	    r->priv->camera_state != FUJI_MODE_REMOTE_IMG_VIEW || !r->priv->opened_liveview_sockets ||
	    r->priv->remote_image_view_version <= 0 || r->priv->remote_version <= 0) return GAL_SESSION;
	int rc = 0;
	if (g_gallery_size_enabled) {
		ptp_mutex_lock(r);
		struct Gallery io = { .r = r, .fd = ptpip_cmd_fd(r), .deadline = gallery_now() + 2500 };
		g_cmd_in_flight = 1;
		rc = gallery_set(&io, PTP_DPC_FUJI_EnableCorrectFileSize_D227, 0);
		g_cmd_in_flight = 0;
		ptp_mutex_unlock(r);
	}
	if (rc) return rc;
	if (g_abort_requested || r->operation_kill_switch || r->io_kill_switch) return GAL_SESSION;
	g_gallery_size_enabled = g_gallery_active = 0;
	g_gallery_count = r->priv->num_objects = -1;
	return 0;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_startLiveview(JNIEnv *env, jclass cls) {
	pthread_mutex_lock(&lifecycle);
	pthread_mutex_lock(&g_op_lock);
	int gallery = g_gallery_active;
	jint rc = leave_gallery();
	pthread_mutex_unlock(&g_op_lock);
	if (!rc) rc = monitor_start_liveview(env, cls);
	pthread_mutex_lock(&g_op_lock);
	// A rejected second invocation must neither re-arm nor forget a pending STOP.
	if (!rc && (g_abort_requested || !g_frames_ready || g_rt->operation_kill_switch ||
	    g_rt->io_kill_switch || g_rt->priv->camera_state != FUJI_REMOTE_ACCESS)) rc = GAL_SESSION;
	if (!rc && phase == TEST_OFF) {
		worker_epoch = ++epoch;
		begin_suite();
	} else if (rc && gallery && phase == TEST_OFF && !g_abort_requested) {
		// No retry of D227 or protocol cleanup on a failed handoff.
		Java_com_fujimonitor_app_Native_nativeAbort(NULL, NULL);
	}
	pthread_mutex_unlock(&g_op_lock);
	pthread_mutex_unlock(&lifecycle);
	return rc;
}

enum {
	AF_SESSION = -4200, AF_INVALID = -4201, AF_ABSENT = -4202,
	AF_CHANGED = -4203, AF_EVENTS = -4204, AF_SPENT = -4205, AF_UNKNOWN = -4206,
	AF_TIMEOUT_MS = 2500
};

static int af_valid(uint32_t point) {
	unsigned x = (point >> 8) & 255, y = point & 255;
	return (point >> 16) == 0x1009 && x >= 1 && x <= 13 && y >= 1 && y <= 7;
}

// g_op_lock owns runtime lifetime and start/stop. Check again under the PTP
// mutex before each transaction, since nativeAbort can interrupt either one.
static int af_ready(struct PtpRuntime *r) {
	return r && r->priv && r->data && g_liveview_requested && g_frames_ready &&
	       !g_gallery_active && !g_movie_recording && !g_abort_requested &&
	       !g_last_read_error && !r->operation_kill_switch && !r->io_kill_switch &&
	       r->connection_type == PTP_IP_USB && r->priv->transport == FUJI_FEATURE_WIRELESS_COMM &&
	       r->priv->camera_state == FUJI_REMOTE_ACCESS /* 6 */ && r->priv->opened_liveview_sockets &&
	       ptpip_video_fd(r) > 0 && ptpip_cmd_fd(r) > 0;
}

// The model comes from the handshake, not from the Wi-Fi SSID. Never use
// this video-dependent check to veto a command-channel STOP.
static int movie_ready(struct PtpRuntime *r) {
	return af_ready(r) && !strcmp(g_cam_name, "X-A5") && r->priv->remote_version == 0x20003;
}

static int af_events(const uint8_t *p, unsigned len) {
	if (!len) return AF_ABSENT;
	if (len < 2) return AF_EVENTS;
	uint16_t count;
	ptp_read_u16(p, &count);
	if (len != 2u + 6u * count) return AF_EVENTS;
	int point = AF_ABSENT;
	unsigned seen = 0;
	for (unsigned i = 0; i < count; ++i) {
		uint16_t code;
		uint32_t value;
		ptp_read_u16(p + 2 + 6 * i, &code);
		ptp_read_u32(p + 4 + 6 * i, &value);
		// DF00 is a mode-change event, absent from a normal X-A5 snapshot.
		// Require the tested still-mode properties and reject conflicting events.
		if ((code == PTP_DPC_FUJI_CameraState_DF00 && value != FUJI_REMOTE_ACCESS) ||
		    (code == 0xD246 && value != 0) || (code == 0xD20C && value != 0)) return AF_SESSION;
		unsigned bit = 0;
		if (code == 0x500E) { if (value != 1) return AF_SESSION; bit = 1; }
		if (code == 0x500A) { if (value != 0x8001) return AF_SESSION; bit = 2; }
		if (code == 0xD245) { if (value != 2) return AF_SESSION; bit = 4; }
		if (code == 0xD209) { if (value != 0) return AF_SESSION; bit = 8; }
		if (seen & bit) return AF_EVENTS;
		seen |= bit;
		if (code == PTP_DPC_FUJI_FocusMeteringMode) {
			if (point != AF_ABSENT || !af_valid(value)) return AF_EVENTS;
			point = (int)value;
		}
	}
	return point == AF_ABSENT || seen == 15 ? point : AF_EVENTS;
}

// gallery_cmd's SET path is u16 only. Send exactly one u32 D17C instead.
// A lost response means the result is unknown, never replay the command.
static int af_write(struct Gallery *io, uint32_t target) {
	struct PtpRuntime *r = io->r;
	if (r->transaction == INT_MAX) return GAL_LIMIT;
	if (monotonic_ms() >= io->deadline) return GAL_TIMEOUT;
	struct PtpCommand cmd = { .code = PTP_OC_SetDevicePropValue, .param_length = 1,
	                          .params = { PTP_DPC_FUJI_FocusMeteringMode } };
	uint8_t data[4], header[12], params[20];
	uint32_t len, tid;
	uint16_t type, code;
	unsigned n = ptp_new_cmd_packet(r, &cmd);
	int rc = gallery_io(io->fd, r->data, n, 1, io->deadline);
	if (rc) goto broken;
	ptp_write_u32(data, target);
	n = ptpusb_new_data_packet(r, &cmd, data, sizeof(data));
	rc = gallery_io(io->fd, r->data, n, 1, io->deadline);
	if (rc) goto broken;
	rc = gallery_io(io->fd, header, sizeof(header), 0, io->deadline);
	if (rc) goto broken;
	ptp_read_u32(header, &len);
	ptp_read_u16(header + 4, &type);
	ptp_read_u16(header + 6, &code);
	ptp_read_u32(header + 8, &tid);
	rc = GAL_PACKET;
	if (len < 12 || len > 32 || len % 4 || type != PTP_PACKET_TYPE_RESPONSE ||
	    tid != (uint32_t)r->transaction || (code >> 12 != 2 && code >> 12 != 10)) goto broken;
	rc = gallery_io(io->fd, params, len - 12, 0, io->deadline);
	if (rc) goto broken;
	r->transaction++;
	return code == PTP_RC_OK ? 0 : -(int)code;
broken:
	r->operation_kill_switch = 1;
	native_log("AF D17C outcome unknown, rc=%d", rc);
	return AF_UNKNOWN;
}

static int af_run(int move, jint expected, jint target) {
	if (move && (!af_valid(expected) || !af_valid(target) || expected == target)) return AF_INVALID;
	int result = AF_SESSION;
	pthread_mutex_lock(&g_op_lock);
	if (worker_epoch != epoch || movie_cancelled || g_cmd_in_flight) goto done;
	// Consume the sole post-STOP verification GET before I/O. It cannot
	// reopen ordinary AF, even on error or if the point changed again.
	int verify = !move && phase == RESTORE_VERIFY;
	if (!verify && phase != TEST_READY && phase != TEST_AF) goto done;
	phase = verify ? MOVIE_FAILED : TEST_AF;
	if (move && af_phase != AF_FIRST &&
	    (af_phase != AF_RESTORE || expected != af_target || target != af_original)) {
		pthread_mutex_unlock(&g_op_lock);
		return AF_SPENT;
	}
	int first = af_phase == AF_FIRST;
	if (move) af_phase = AF_CLOSED;
	struct PtpRuntime *r = g_rt;
	if (!r || !r->mutex) goto done;
	ptp_mutex_lock(r);
	if (!movie_cancelled && (verify ? movie_ready(r) : af_ready(r))) {
		// Only the stack-local I/O context and bounded Get path are reused.
		struct Gallery io = { .r = r, .fd = ptpip_cmd_fd(r), .deadline = monotonic_ms() + AF_TIMEOUT_MS };
		g_cmd_in_flight = 1;
		int rc = gallery_get(&io, PTP_OC_GetDevicePropValue, PTP_DPC_FUJI_EventsList_D212, SETTINGS_PAYLOAD_MAX);
		result = rc ? (rc > 0 ? -rc : rc) : af_events(r->data, io.length);
		if (result > 0 && !af_ready(r)) result = AF_SESSION;
		if (result > 0 && movie_cancelled) result = PTP_CANCELLED;
		if (move && result > 0) {
			result = result == expected ? af_write(&io, target) : AF_CHANGED;
			if (first && !result && !g_abort_requested) {
				af_original = expected;
				af_target = target;
				af_phase = AF_RESTORE;
			} else if (!result && !g_abort_requested) af_phase = AF_VERIFY;
		}
		if (r->operation_kill_switch || result == GAL_PACKET || result == AF_SESSION)
			Java_com_fujimonitor_app_Native_nativeAbort(NULL, NULL);
		if (g_abort_requested && !move && result >= 0) result = PTP_CANCELLED;
		// Only a separate GET after the second acknowledged SET verifies return.
		if (verify && result == af_original && movie_target_seen && !movie_cancelled && movie_ready(r))
			phase = MOVIE_DONE;
		else if (!move && (af_phase == AF_VERIFY || af_phase == AF_CONFIRMED))
			af_phase = result == af_original ? AF_CONFIRMED : AF_CLOSED;
		g_cmd_in_flight = 0;
	}
	ptp_mutex_unlock(r);
done:
	pthread_mutex_unlock(&g_op_lock);
	return result;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_afReadPoint(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return af_run(0, 0, 0);
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_afMovePoint(JNIEnv *env, jclass cls, jint expected, jint target) {
	(void)env; (void)cls;
	return af_run(1, expected, target);
}

// Java obtains explicit owner confirmation before entering each suite.
// Never set g_movie_recording: only this state machine owns the matching STOP.
enum { MOVIE_SESSION = -4300, MOVIE_ORDER = -4301, MOVIE_OUTPUT = -4302,
       MOVIE_EVENTS = -4303, MOVIE_FRAME = -4304, MOVIE_STALE = -4305,
       MOVIE_FRESH_MS = 400, MOVIE_TIMEOUT_MS = 2500 };

static int recording(void) {
	return phase == REC_BEFORE || phase == REC_ARMED || phase == REC_MOVED ||
	       phase == REC_READ || phase == STOP_ONLY;
}

// No wire traffic. MOVIE_DONE requires the target read in REC, STOP ACK and
// final verification outside REC. Cancellation stays latched until connect.
static int suite_transition(int repeat) {
	int rc = MOVIE_ORDER;
	pthread_mutex_lock(&g_op_lock);
	if (worker_epoch != epoch) goto done;
	if (repeat) {
		if (phase != MOVIE_DONE) goto done;
	} else if (phase != TEST_AF || af_phase != AF_CONFIRMED) goto done;
	struct PtpRuntime *r = g_rt;
	rc = MOVIE_SESSION;
	if (!r || !r->mutex || g_cmd_in_flight) goto done;
	ptp_mutex_lock(r);
	if (movie_cancelled) rc = PTP_CANCELLED;
	else if (movie_ready(r)) {
		if (repeat) begin_suite();
		else {
			af_phase = AF_CLOSED;
			phase = MOVIE_READY;
		}
		rc = 0;
	}
	ptp_mutex_unlock(r);
done:
	pthread_mutex_unlock(&g_op_lock);
	return rc;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_prepareMovieTest(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return suite_transition(0);
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_repeatSuite(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return suite_transition(1);
}

static int movie_events(const uint8_t *p, unsigned len, jint out[7]) {
	static const uint16_t fields[] = { 0x500A, 0xD17C, 0xD245, 0xD209, 0xD246, 0xD20C };
	uint16_t count;
	// gallery_cmd already rejected RESPONSE without a preceding DATA packet.
	if (!len) {
		for (int j = 0; j < 7; ++j) out[j] = -1;
		return 0;
	}
	if (len < 2) return MOVIE_EVENTS;
	ptp_read_u16(p, &count);
	if (len != 2u + 6u * count) return MOVIE_EVENTS;
	out[0] = count;
	for (int j = 1; j <= 6; ++j) out[j] = -1;
	unsigned seen = 0;
	for (unsigned i = 0; i < count; ++i) {
		uint16_t code;
		ptp_read_u16(p + 2 + 6 * i, &code);
		if (code == PTP_DPC_FUJI_CameraState_DF00) {
			uint32_t state;
			ptp_read_u32(p + 4 + 6 * i, &state);
			if (state != FUJI_REMOTE_ACCESS) return MOVIE_SESSION;
		}
		for (unsigned j = 0; j < 6; ++j) {
			if (code != fields[j]) continue;
			if (seen & (1u << j)) return MOVIE_EVENTS;
			seen |= 1u << j;
			uint32_t raw;
			ptp_read_u32(p + 4 + 6 * i, &raw);
			out[1 + j] = (jint)raw;
			break;
		}
	}
	return 0;
}

// AF-S only. Use the live REC snapshot, never the cached stills mode.
// AF-C previously lost command synchronization on this camera.
static int movie_preflight(const jint out[7]) {
	return out[1] == 0x8001 && af_valid(out[2]) && out[2] == af_original &&
	       out[3] == 2 && out[4] == 0;
}

// Called once, after an acknowledged STOP. The GET and optional SET share a
// deadline and the same lock; no user-supplied point or cached still snapshot.
static int movie_restore(struct Gallery *io) {
	struct PtpRuntime *r = io->r;
	int rc = gallery_get(io, PTP_OC_GetDevicePropValue, PTP_DPC_FUJI_EventsList_D212, SETTINGS_PAYLOAD_MAX);
	if (rc) return rc > 0 ? -rc : rc;
	int point = af_events(r->data, io->length);
	if (point < 0) return point;
	if (!movie_ready(r)) return MOVIE_SESSION;
	if (movie_cancelled) return PTP_CANCELLED;
	if (point == af_original) return 0;
	if (point != af_target || !movie_set_ack) return AF_CHANGED;
	rc = af_write(io, af_original);
	return rc ? rc : 1;
}

enum MovieOp { START_MOVIE, READ_EVENTS, MOVE_MOVIE, STOP_MOVIE, RESTORE_MOVIE };

static int movie_command(enum MovieOp op, jint *out) {
	int rc = MOVIE_ORDER;
	pthread_mutex_lock(&g_op_lock);
	if (worker_epoch != epoch ||
	    (op == START_MOVIE && phase != MOVIE_READY) ||
	    (op == READ_EVENTS && phase != REC_BEFORE && phase != REC_MOVED) ||
	    (op == MOVE_MOVIE && phase != REC_ARMED) ||
	    (op == STOP_MOVIE && !recording()) ||
	    (op == RESTORE_MOVIE && phase != MOVIE_STOPPED)) goto done;
	int after_move = phase == REC_MOVED;
	// Spend the operation before any fallible work. Only the original STOP
	// remains possible after a rejected read/move on an intact command stream.
	phase = op == READ_EVENTS || op == MOVE_MOVIE ? STOP_ONLY : MOVIE_FAILED;
	if (op == START_MOVIE) movie_attempted = 1;
	if (op == READ_EVENTS && !out) { rc = MOVIE_OUTPUT; goto done; }
	struct PtpRuntime *r = g_rt;
	rc = MOVIE_SESSION;
	if (!r || !r->mutex || g_cmd_in_flight) goto done;
	ptp_mutex_lock(r);
	struct Gallery io = { .r = r, .fd = ptpip_cmd_fd(r), .deadline = monotonic_ms() + MOVIE_TIMEOUT_MS };
	if (g_abort_requested || r->operation_kill_switch || r->io_kill_switch ||
	    !r->data || io.fd <= 0 || !g_liveview_requested || g_gallery_active ||
	    r->connection_type != PTP_IP_USB) goto broken;
	struct PtpCommand cmd = {0};
	unsigned cap = 0;
	if (op != STOP_MOVIE && !movie_ready(r)) goto unlock;
	if (op == STOP_MOVIE) {
		cmd.code = 0x9021;
		cmd.param_length = 1;
		cmd.params[0] = movie_tid;
	} else if (op == READ_EVENTS) {
		cmd.code = PTP_OC_GetDevicePropValue;
		cmd.param_length = 1;
		cmd.params[0] = PTP_DPC_FUJI_EventsList_D212;
		cap = SETTINGS_PAYLOAD_MAX;
	} else if (op == START_MOVIE) {
		// START, GET, SET, GET, STOP, restore GET/SET, verify GET.
		if (r->transaction < 0 || r->transaction > INT_MAX - 8) {
			rc = GAL_LIMIT;
			goto unlock;
		}
		movie_tid = (uint32_t)r->transaction;
		cmd.code = 0x9020;
	} else if (op == MOVE_MOVIE) {
		int64_t now = monotonic_ms();
		if (movie_frame_ms < 0 || now - movie_frame_ms > MOVIE_FRESH_MS ||
		    movie_snapshot_ms < 0 || now - movie_snapshot_ms > MOVIE_FRESH_MS) {
			rc = MOVIE_STALE;
			goto unlock;
		}
	}
	// Last admission check. Once admitted the operation must finish or time out;
	// never tear down the command channel just because the UI was paused.
	if (op != STOP_MOVIE && movie_cancelled) {
		rc = PTP_CANCELLED;
		goto unlock;
	}
	g_cmd_in_flight = 1;
	if (op == MOVE_MOVIE) rc = af_write(&io, af_target);
	else if (op == RESTORE_MOVIE) rc = movie_restore(&io);
	else {
		// Count the full round trip against freshness, not just time spent in Java.
		if (op == READ_EVENTS && !after_move) movie_snapshot_ms = monotonic_ms();
		rc = gallery_cmd(&io, cmd, cap, 0);
	}
	g_cmd_in_flight = 0;
	// gallery_cmd poisons a partial or mismatched transaction. A fully consumed
	// response with missing DATA (GAL_PACKET), unlike a bad header, is in sync.
	if (r->operation_kill_switch || r->io_kill_switch || g_abort_requested) {
		if (rc >= 0 && op != STOP_MOVIE) rc = PTP_CANCELLED;
		goto broken;
	}
	if (op == READ_EVENTS) {
		if (!rc) rc = movie_events(r->data, io.length, out);
		// Keep returning the decoded snapshot for diagnostics, including missing
		// fields. A syntactically valid snapshot alone never authorizes a SET.
		if (!rc && !movie_cancelled) {
			if (after_move && out[2] == af_target) {
				// No more SETs in REC. The verification GET only needs the
				// acknowledged target; an AF operation can still be busy here.
				movie_target_seen = 1;
				phase = REC_READ;
			} else if (!after_move && movie_preflight(out)) phase = REC_ARMED;
		}
	} else if (op == MOVE_MOVIE) {
		if (!rc) {
			movie_set_ack = 1;
			if (!movie_cancelled) phase = REC_MOVED;
		}
	} else if (op == RESTORE_MOVIE) {
		if (rc >= 0 && !movie_cancelled && movie_ready(r)) phase = RESTORE_VERIFY;
	} else if (rc) {
		// Even a definitive STOP refusal does not authorize another command.
		goto broken;
	} else if (op == STOP_MOVIE) {
		if (!movie_cancelled && movie_ready(r)) phase = MOVIE_STOPPED;
	} else {
		movie_started_ms = monotonic_ms();
		phase = movie_cancelled ? STOP_ONLY : REC_BEFORE;
	}
	goto unlock;
broken:
	phase = MOVIE_FAILED;
	if (!g_abort_requested) Java_com_fujimonitor_app_Native_nativeAbort(NULL, NULL);
unlock:
	ptp_mutex_unlock(r);
done:
	pthread_mutex_unlock(&g_op_lock);
	return rc;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_testMovieStart(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return movie_command(START_MOVIE, NULL);
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_testMovieMove(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return movie_command(MOVE_MOVIE, NULL);
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_restoreAfterMovie(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return movie_command(RESTORE_MOVIE, NULL);
}

JNIEXPORT void JNICALL
Java_com_fujimonitor_app_Native_cancelMovieTest(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	movie_cancelled = 1;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_testMovieRead(JNIEnv *env, jclass cls, jintArray output) {
	(void)cls;
	if (!output || (*env)->GetArrayLength(env, output) < 7) return movie_command(READ_EVENTS, NULL);
	jint out[7];
	int rc = movie_command(READ_EVENTS, out);
	if (!rc) (*env)->SetIntArrayRegion(env, output, 0, 7, out);
	return rc;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_testMovieStop(JNIEnv *env, jclass cls) {
	(void)env; (void)cls;
	return movie_command(STOP_MOVIE, NULL);
}

// A frame may straddle the camera's switch to movie output. Wait for its
// remaining bytes, never restart framing at a partial header or payload.
// Short polls allow cancelMovieTest to yield to STOP without closing PTP.
static int movie_read_exact(int fd, uint8_t *dst, unsigned n, int64_t until) {
	struct pollfd p = { .fd = fd, .events = POLLIN };
	while (n) {
		if (movie_cancelled || g_abort_requested) return PTP_CANCELLED;
		int64_t left = until - monotonic_ms();
		if (left <= 0) return GAL_TIMEOUT;
		int ready = poll(&p, 1, left > 100 ? 100 : (int)left);
		if (!ready || (ready < 0 && errno == EINTR)) continue;
		if (ready < 0 || !(p.revents & POLLIN)) return PTP_IO_ERR;
		if (movie_cancelled || g_abort_requested) return PTP_CANCELLED;
		int got = (int)recv(fd, dst, n, MSG_DONTWAIT);
		if (got < 0 && (errno == EINTR || errno == EAGAIN)) continue;
		if (got <= 0) return PTP_IO_ERR;
		dst += got;
		n -= (unsigned)got;
	}
	return 0;
}

// Like ptp_fuji_read_liveview_frame but with one absolute budget, including
// the initial poll. Copy chunks without pinning the heap across network I/O.
// Only a positive return commits bytes to the caller; never touch r->data.
static int movie_frame(JNIEnv *env, jbyteArray jpeg, int fd, int64_t start) {
	if (fd <= 0 || g_abort_requested) return PTP_CLOSED;
	int capacity = jpeg ? (*env)->GetArrayLength(env, jpeg) : 0;
	if (capacity < 4) return MOVIE_OUTPUT;
	struct pollfd p = { .fd = fd, .events = POLLIN };
	for (;;) {
		int64_t left = start + 100 - monotonic_ms();
		if (left <= 0) return 0;
		int ready = poll(&p, 1, (int)left);
		if (ready < 0 && errno == EINTR) continue;
		if (!ready) return 0;
		if (ready < 0 || !(p.revents & POLLIN)) return PTP_IO_ERR;
		break;
	}
	int64_t until = start + 500;
	if (phase == REC_BEFORE && movie_started_ms >= 0 && start >= movie_started_ms &&
	    start - movie_started_ms <= 1000) {
		until = start + 2300;
		if (until > movie_started_ms + 3000) until = movie_started_ms + 3000;
	}
	uint8_t buf[8192];
	int rc = movie_read_exact(fd, buf, 18, until);
	if (rc) return rc;
	uint32_t size;
	ptp_read_u32(buf, &size);
	if (size < 18 + 4 || size > 32u * 1024u * 1024u) return MOVIE_FRAME;
	size -= 18;
	if (size > (unsigned)capacity) return MOVIE_OUTPUT;
	// Leave at least two bytes for the final chunk, even across a boundary.
	int copied = 0;
	while (size) {
		unsigned n = size > sizeof(buf) ? sizeof(buf) - 2 : size;
		rc = movie_read_exact(fd, buf, n, until);
		if (rc) return rc;
		if (!copied && (buf[0] != 0xff || buf[1] != 0xd8)) return MOVIE_FRAME;
		size -= n;
		if (!size && (buf[n - 2] != 0xff || buf[n - 1] != 0xd9)) return MOVIE_FRAME;
		(*env)->SetByteArrayRegion(env, jpeg, copied, (int)n, (const jbyte *)buf);
		if ((*env)->ExceptionCheck(env)) return MOVIE_OUTPUT;
		copied += (int)n;
	}
	return monotonic_ms() > until ? GAL_TIMEOUT : copied;
}

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_testMovieFrame(JNIEnv *env, jclass cls, jbyteArray jpeg) {
	(void)cls;
	int64_t start = monotonic_ms();
	if (pthread_mutex_trylock(&g_op_lock)) return MOVIE_SESSION;
	int rc = MOVIE_ORDER;
	struct PtpRuntime *r = g_rt;
	if (worker_epoch == epoch && recording() && phase != STOP_ONLY) {
		rc = MOVIE_SESSION;
		if (movie_cancelled) rc = PTP_CANCELLED;
		else if (r && r->mutex && !pthread_mutex_trylock(r->mutex)) {
			if (!g_last_read_error) rc = movie_frame(env, jpeg, ptpip_video_fd(r), start);
			ptp_mutex_unlock(r);
		}
		if (rc > 0) movie_frame_ms = monotonic_ms();
		if (rc < 0) {
			g_last_read_error = rc;
			phase = STOP_ONLY;
		}
	}
	pthread_mutex_unlock(&g_op_lock);
	return rc;
}
