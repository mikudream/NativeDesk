package io.mikudream.nativedesk;

/**
 * Pure-Java grace-window state machine for transient external display disconnects
 * (e.g. DPX soft HPD reconnect or output switching) without leaving zombie services.
 */
final class DockRebindState {
    static final long REBIND_GRACE_MS = 8_000L;
    static final long REBIND_RETRY_MS = 600L;

    private boolean active;
    private long deadlineMs;
    private int lostDisplayId = -1;

    void beginWindow(int lostId, long nowMs) {
        if (!active) {
            active = true;
            deadlineMs = nowMs + REBIND_GRACE_MS;
        }
        lostDisplayId = lostId;
    }

    boolean isActive() {
        return active;
    }

    int lostDisplayId() {
        return lostDisplayId;
    }

    boolean isExpired(long nowMs) {
        return active && nowMs >= deadlineMs;
    }

    long remainingMs(long nowMs) {
        return active ? Math.max(0L, deadlineMs - nowMs) : 0L;
    }

    boolean shouldRetryOnConfirmFailure(long nowMs) {
        return active && nowMs < deadlineMs;
    }

    void onConfirmed() {
        active = false;
        deadlineMs = 0L;
        lostDisplayId = -1;
    }

    void reset() {
        onConfirmed();
    }
}
