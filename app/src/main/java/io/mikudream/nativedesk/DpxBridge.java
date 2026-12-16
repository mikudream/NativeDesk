package io.mikudream.nativedesk;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Root su bridge calling /data/adb/modules/dpx scripts cleanly via dpxctl's flock control.lock. */
final class DpxBridge {
    private static final String MOD = "/data/adb/modules/dpx";
    private static final String CTL = MOD + "/bin/dpxctl.sh";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final CopyOnWriteArrayList<Consumer<DpxProtocol.Snapshot>> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile DpxProtocol.Snapshot lastSnapshot;
    private static volatile long lastProbeRequestedAtMs = -60_000L;

    static final class ActionResult {
        final boolean ok;
        final int exitCode;
        final String output;

        ActionResult(boolean ok, int exitCode, String output) {
            this.ok = ok;
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
        }
    }

    private DpxBridge() {}

    static boolean isBusy() {
        return BUSY.get();
    }

    static DpxProtocol.Snapshot cachedSnapshot() {
        return lastSnapshot;
    }

    static void addSnapshotListener(Consumer<DpxProtocol.Snapshot> listener) {
        if (listener != null) LISTENERS.addIfAbsent(listener);
    }

    static void removeSnapshotListener(Consumer<DpxProtocol.Snapshot> listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    static void refreshSnapshotIfStale(long minIntervalMs) {
        if (BUSY.get()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastProbeRequestedAtMs < minIntervalMs) return;
        querySnapshot(null);
    }

    static void querySnapshot(Consumer<DpxProtocol.Snapshot> cb) {
        lastProbeRequestedAtMs = SystemClock.elapsedRealtime();
        String cmd = "echo ===DPX_BEGIN===; "
                + "if [ ! -f '" + CTL + "' ]; then echo ===DPX_MISSING===; exit 0; fi; "
                + "echo ===DPX_PROP===; cat '" + MOD + "/module.prop' 2>/dev/null; "
                + "echo ===DPX_HOLD===; cat '" + MOD + "/hold' 2>/dev/null; "
                + "echo ===DPX_MODES===; sh '" + MOD + "/bin/modes.sh' 2>&1; "
                + "echo ===DPX_PACE===; sh '" + MOD + "/bin/pace120.sh' ui-state 2>&1; "
                + "echo ===DPX_DIAG===; sh '" + MOD + "/bin/diag.sh' 2>&1; "
                + "echo ===DPX_END===";
        EXEC.execute(() -> {
            ActionResult res = execSu(cmd, 10);
            DpxProtocol.Snapshot snap = DpxProtocol.parseCombinedProbe(res.exitCode, res.output);
            if (!snap.rootAvailable && !res.output.isEmpty() && snap.diagRaw.isEmpty()) {
                snap.diagRaw = res.output;
            }
            lastSnapshot = snap;
            MAIN.post(() -> {
                if (cb != null) cb.accept(snap);
                for (Consumer<DpxProtocol.Snapshot> l : LISTENERS) {
                    l.accept(snap);
                }
            });
        });
    }

    static void applyMode(int w, int h, int hz, int bpp, Consumer<ActionResult> cb) {
        if (!DpxProtocol.isValidModeArgs(w, h, hz, bpp)) {
            if (cb != null) MAIN.post(() -> cb.accept(new ActionResult(false, 2, "✗ 参数无效")));
            return;
        }
        runExclusive("sh '" + CTL + "' apply " + w + " " + h + " " + hz + " " + bpp, 28, cb);
    }

    static void selfCheck(Consumer<ActionResult> cb) {
        EXEC.execute(() -> {
            ActionResult res = execSu("sh '" + CTL + "' selfcheck", 12);
            if (cb != null) MAIN.post(() -> cb.accept(res));
        });
    }

    private static void runExclusive(String shellCmd, int timeoutSeconds, Consumer<ActionResult> cb) {
        if (!BUSY.compareAndSet(false, true)) {
            if (cb != null) MAIN.post(() -> cb.accept(new ActionResult(false, 75, "操作进行中，请稍候")));
            return;
        }
        EXEC.execute(() -> {
            ActionResult res;
            try {
                res = execSu(shellCmd, timeoutSeconds);
            } finally {
                BUSY.set(false);
            }
            ActionResult finalRes = res;
            MAIN.post(() -> {
                if (cb != null) cb.accept(finalRes);
                refreshSnapshotIfStale(1500L);
            });
        });
    }

    private static ActionResult execSu(String shellCmd, int timeoutSeconds) {
        Process proc = null;
        try {
            proc = new ProcessBuilder("su", "-c", shellCmd)
                    .redirectErrorStream(true)
                    .start();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            InputStream in = proc.getInputStream();
            Thread reader = new Thread(() -> {
                byte[] chunk = new byte[2048];
                int n;
                try {
                    while ((n = in.read(chunk)) != -1) {
                        buf.write(chunk, 0, n);
                    }
                } catch (IOException ignored) {}
            }, "NativeDeskDpxRead");
            reader.start();
            boolean finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                reader.join(500);
                return new ActionResult(false, 124, "执行超时（" + timeoutSeconds + "s）\n" + buf.toString(StandardCharsets.UTF_8));
            }
            reader.join(1000);
            int code = proc.exitValue();
            String text = buf.toString(StandardCharsets.UTF_8).trim();
            return new ActionResult(code == 0, code, text);
        } catch (IOException e) {
            return new ActionResult(false, 127, "无法执行 su（请确认设备已 Root 并授权 NativeDesk）：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (proc != null) proc.destroyForcibly();
            return new ActionResult(false, 130, "命令已中断");
        }
    }
}
