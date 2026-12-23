// Read-only diagnostic: reuse AutoTest PTP session, add only 0x9028 ReadMemory.
#include "../autotest/af_bridge.c"

JNIEXPORT jint JNICALL
Java_com_fujimonitor_app_Native_readMemory(JNIEnv *env, jclass cls, jint address, jint length,
                                           jbyteArray out) {
    (void)cls;
    if (length <= 0 || length > 4096 || out == NULL || (*env)->GetArrayLength(env, out) < length)
        return -4001;
    if (pthread_mutex_trylock(&g_op_lock)) return PREVIEW_BUSY;

    struct PtpRuntime *r = g_rt;
    int rc = -1;
    if (r == NULL || r->mutex == NULL) goto done;

    int64_t deadline = monotonic_ms() + 3000;
    struct timespec wait;
    clock_gettime(CLOCK_REALTIME, &wait);
    wait.tv_nsec += 250000000L;
    if (wait.tv_nsec >= 1000000000L) { wait.tv_sec++; wait.tv_nsec -= 1000000000L; }
    if (pthread_mutex_timedlock(r->mutex, &wait)) { rc = PREVIEW_BUSY; goto done; }

    rc = setting_session_precheck(r, "readMemory");
    if (rc) goto unlock;
    if (g_cmd_in_flight) { rc = PREVIEW_BUSY; goto unlock; }
    if (!g_liveview_requested || !g_frames_ready || !r->priv || !r->data ||
        r->connection_type != PTP_IP_USB || r->priv->transport != FUJI_FEATURE_WIRELESS_COMM ||
        r->priv->camera_state != FUJI_REMOTE_ACCESS || !r->priv->opened_liveview_sockets ||
        ptpip_cmd_fd(r) <= 0 || g_abort_requested) {
        rc = GAL_SESSION;
        goto unlock;
    }
    if (r->transaction < 0 || r->transaction > INT_MAX - 2) { rc = GAL_LIMIT; goto unlock; }

    struct Gallery io = { .r = r, .fd = ptpip_cmd_fd(r), .deadline = deadline,
                          .generation = &g_preview_token, .token = g_preview_token };
    struct PtpCommand cmd = {0};
    cmd.code = 0x9028;
    cmd.param_length = 2;
    cmd.params[0] = (uint32_t)address;
    cmd.params[1] = (uint32_t)length;
    g_cmd_in_flight = 1;
    rc = gallery_cmd(&io, cmd, (unsigned)length, 0);
    g_cmd_in_flight = 0;
    if (rc == 0 && io.length == (unsigned)length && !g_abort_requested) {
        (*env)->SetByteArrayRegion(env, out, 0, (jsize)length, (const jbyte *)r->data);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); rc = PTP_OUT_OF_MEM; }
    } else if (rc == 0) {
        rc = -4005;
    }
    if (rc > 0) rc = -rc;
    if (r->operation_kill_switch && !g_abort_requested)
        Java_com_fujimonitor_app_Native_nativeAbort(env, cls);

unlock:
    ptp_mutex_unlock(r);
done:
    pthread_mutex_unlock(&g_op_lock);
    native_log("readMemory 0x%08X len=%d rc=%d", (unsigned)address, (int)length, rc);
    return rc;
}
