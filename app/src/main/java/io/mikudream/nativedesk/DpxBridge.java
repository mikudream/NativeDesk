package io.mikudream.nativedesk;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Built-in DPX 2.0 zero-injection Root bridge synced to /data/adb/dpx/nativedesk and sharing /data/adb/dpx state. */
final class DpxBridge {
    static final String RUNTIME_DIR = "/data/adb/dpx/nativedesk";
    static final String STATE_DIR = "/data/adb/dpx";
    private static final String CTL = RUNTIME_DIR + "/bin/dpxctl.sh";
    private static final String SYNC_STAMP = RUNTIME_DIR + "/.sync_v200";
    private static final String[] ASSET_FILES = {
            "action.sh",
            "common.sh",
            "module.prop",
            "bin/dpxctl.sh",
            "bin/modes.sh",
            "bin/diag.sh",
            "bin/pace120.sh",
            "bin/holdwatch.sh",
            "bin/worker.sh"
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final Object SYNC_LOCK = new Object();
    private static final CopyOnWriteArrayList<Consumer<DpxProtocol.Snapshot>> LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile Context appContext;
    private static volatile boolean runtimeSynced;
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

    static void init(Context ctx) {
        if (ctx != null && appContext == null) {
            appContext = ctx.getApplicationContext();
        }
    }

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

    private static boolean ensureRuntimeSynced() {
        if (runtimeSynced) return true;
        synchronized (SYNC_LOCK) {
            if (runtimeSynced) return true;
            Context ctx = appContext;
            if (ctx == null) return true;
            File localDir = new File(ctx.getFilesDir(), "dpx");
            if (!extractScripts(ctx, localDir)) return false;
            String localPath = shellQuote(localDir.getAbsolutePath());
            String syncCmd = "mkdir -p '" + RUNTIME_DIR + "/bin' '" + STATE_DIR + "/.runtime' && "
                    + "chmod 700 '" + STATE_DIR + "' '" + STATE_DIR + "/.runtime' && "
                    + "cp -f " + localPath + "/action.sh " + localPath + "/common.sh " + localPath + "/module.prop '" + RUNTIME_DIR + "/' && "
                    + "cp -f " + localPath + "/bin/*.sh '" + RUNTIME_DIR + "/bin/' && "
                    + "chmod 755 '" + RUNTIME_DIR + "'/*.sh '" + RUNTIME_DIR + "/bin/'*.sh && "
                    + "chmod 644 '" + RUNTIME_DIR + "/module.prop' && "
                    + "touch '" + SYNC_STAMP + "'";
            ActionResult syncRes = execSu(syncCmd, 12);
            if (syncRes.exitCode == 0) {
                runtimeSynced = true;
                return true;
            }
            return false;
        }
    }

    private static boolean extractScripts(Context ctx, File targetDir) {
        AssetManager assets = ctx.getAssets();
        byte[] buf = new byte[8192];
        for (String rel : ASSET_FILES) {
            File out = new File(targetDir, rel);
            File parent = out.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
            try (InputStream in = assets.open("dpx/" + rel);
                 FileOutputStream fos = new FileOutputStream(out)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    // Defensively strip CR so Android mksh scripts are strictly LF-only.
                    int w = 0;
                    for (int i = 0; i < n; i++) {
                        if (buf[i] != '\r') buf[w++] = buf[i];
                    }
                    if (w > 0) fos.write(buf, 0, w);
                }
            } catch (IOException e) {
                return false;
            }
        }
        return true;
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    static void querySnapshot(Consumer<DpxProtocol.Snapshot> cb) {
        lastProbeRequestedAtMs = SystemClock.elapsedRealtime();
        String cmd = "echo ===DPX_BEGIN===; "
                + "if [ ! -f '" + CTL + "' ]; then echo ===DPX_MISSING===; exit 0; fi; "
                + "echo ===DPX_PROP===; cat '" + RUNTIME_DIR + "/module.prop' 2>/dev/null; "
                + "echo ===DPX_HOLD===; cat '" + STATE_DIR + "/hold' 2>/dev/null; "
                + "echo ===DPX_MODES===; sh '" + RUNTIME_DIR + "/bin/modes.sh' 2>&1; "
                + "echo ===DPX_PACE===; sh '" + RUNTIME_DIR + "/bin/pace120.sh' ui-state 2>&1; "
                + "echo ===DPX_DIAG===; sh '" + RUNTIME_DIR + "/bin/diag.sh' 2>&1; "
                + "echo ===DPX_END===";
        EXEC.execute(() -> {
            ensureRuntimeSynced();
            ActionResult res = execSu(cmd, 12);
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
        runExclusive("sh '" + CTL + "' apply " + w + " " + h + " " + hz + " " + bpp, 35, cb);
    }

    static void selfCheck(Consumer<ActionResult> cb) {
        EXEC.execute(() -> {
            ensureRuntimeSynced();
            ActionResult res = execSu("sh '" + CTL + "' selfcheck", 12);
            if (cb != null) MAIN.post(() -> cb.accept(res));
        });
    }

    static void softReplug(Consumer<ActionResult> cb) {
        String cmd = ". '" + RUNTIME_DIR + "/common.sh' || exit 3; "
                + "D=$(find_drm_dp); "
                + "if [ -z \"$D\" ] || [ ! -w \"$D/hpd\" ]; then echo '✗ 未找到可写的 drm_dp/hpd 节点，请拔插一次显示器'; exit 3; fi; "
                + "printf '0\\n' > \"$D/hpd\" || { echo '✗ 触发软重插断开失败'; exit 1; }; "
                + "sleep 1; "
                + "printf '1\\n' > \"$D/hpd\" || { echo '✗ 触发软重插恢复失败'; exit 1; }; "
                + "i=0; while [ \"$i\" -lt 16 ]; do "
                + "  if ext_connected; then echo '✓ 已触发软重插，外屏已重新连接'; exit 0; fi; "
                + "  sleep 0.5; i=$((i + 1)); "
                + "done; "
                + "echo '⚠ 已触发软重插，等待外屏重新握手'";
        runExclusive(cmd, 18, cb);
    }

    static void setMirrorSettingFallback(boolean mirror, boolean replug, Consumer<ActionResult> cb) {
        int val = mirror ? 1 : 0;
        StringBuilder sb = new StringBuilder();
        sb.append("settings put secure mirror_built_in_display ").append(val).append(" || exit 1; ");
        if (replug) {
            sb.append("if [ -r '").append(RUNTIME_DIR).append("/common.sh' ]; then ")
                    .append(". '").append(RUNTIME_DIR).append("/common.sh'; ")
                    .append("D=$(find_drm_dp); ")
                    .append("if [ -n \"$D\" ] && [ -w \"$D/hpd\" ]; then ")
                    .append("printf '0\\n' > \"$D/hpd\" && sleep 1 && printf '1\\n' > \"$D/hpd\" && ")
                    .append("{ i=0; while [ \"$i\" -lt 16 ]; do ext_connected && break; sleep 0.5; i=$((i + 1)); done; ")
                    .append("echo '✓ 已写入系统镜像设置并触发软重插'; exit 0; }; ")
                    .append("fi; fi; ");
        }
        sb.append("echo '⚠ 已写入系统镜像设置，若未立即切换请拔插一次显示器'");
        runExclusive(sb.toString(), 18, cb);
    }

    private static void runExclusive(String shellCmd, int timeoutSeconds, Consumer<ActionResult> cb) {
        if (!BUSY.compareAndSet(false, true)) {
            if (cb != null) MAIN.post(() -> cb.accept(new ActionResult(false, 75, "操作进行中，请稍候")));
            return;
        }
        EXEC.execute(() -> {
            ActionResult res;
            try {
                ensureRuntimeSynced();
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
