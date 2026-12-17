package io.mikudream.nativedesk;

/** Host-side regression check for DockService short-disconnect rebind state machine. */
public final class DockRebindCheck {
    private static void check(boolean expected, String scenario) {
        if (!expected) throw new AssertionError(scenario);
    }

    public static void main(String[] args) {
        DockRebindState s = new DockRebindState();
        check(!s.isActive(), "initially inactive");
        check(!s.shouldRetryOnConfirmFailure(1000L), "inactive should not retry");
        check(s.remainingMs(1000L) == 0L, "inactive remaining is 0");

        s.beginWindow(2, 1000L);
        check(s.isActive(), "active after beginWindow");
        check(s.lostDisplayId() == 2, "lost id recorded");
        check(s.remainingMs(1000L) == 8000L, "full 8000ms remaining");
        check(!s.isExpired(8999L), "not expired before deadline");
        check(s.shouldRetryOnConfirmFailure(8999L), "retries before deadline");

        // Second bounce must not extend deadline past 9000L.
        s.beginWindow(3, 5000L);
        check(s.lostDisplayId() == 3, "lost id updated");
        check(s.remainingMs(5000L) == 4000L, "deadline preserved on second bounce");
        check(!s.shouldRetryOnConfirmFailure(9000L), "no retry at deadline");
        check(s.isExpired(9000L), "expired at deadline");
        check(s.remainingMs(9500L) == 0L, "remaining clamped to 0");

        s.onConfirmed();
        check(!s.isActive(), "inactive after confirm");
        check(s.lostDisplayId() == -1, "lost id cleared after confirm");

        s.beginWindow(4, 2000L);
        s.reset();
        check(!s.isActive(), "reset clears window immediately");
        check(!s.isExpired(20000L), "inactive window is never expired");

        System.out.println("PASS: rebind grace window, bounce deadline cap, confirm clear, explicit reset");
    }
}
