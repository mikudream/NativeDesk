package io.mikudream.nativedesk.hooks;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.SurfaceControl;
import java.lang.reflect.Method;
import java.util.HashMap;
import de.robv.android.xposed.XposedHelpers;
import static de.robv.android.xposed.XposedHelpers.callMethod;
import static de.robv.android.xposed.XposedHelpers.getIntField;
import static de.robv.android.xposed.XposedHelpers.getObjectField;

/** Private WM broker using native MULTI_WINDOW (6) to bypass MIUI Freeform 0.7x scaling on external displays. */
final class TiledPair {
    private static final int FULL = 1, FREE = 5, MULTI = 6;
    private final Object atm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HashMap<Integer, Session> sessions = new HashMap<>();

    TiledPair(Object atm) { this.atm = atm; }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Unsupported external task state");
    }
    private static Rect copy(Rect r) { return r == null ? null : new Rect(r); }
    private static Rect bounds(Object task, String getter) { return copy((Rect) callMethod(task, getter)); }
    private static int mode(Object task) { return (Integer) callMethod(task, "getWindowingMode"); }
    private static boolean flag(Object task, String method) { return Boolean.TRUE.equals(callMethod(task, method)); }
    private static int clampRatio(int ratioPct) { return Math.max(25, Math.min(75, ratioPct)); }

    private static final class Slot {
        final DesktopQuery.Selection s;
        final Rect original, lastNonFullscreen;
        final int overrideMode;
        boolean dirty;
        Rect desired;

        Slot(DesktopQuery.Selection s) {
            this.s = s;
            Object t = s.task.get();
            require(t != null && flag(t, "isRootTask") && flag(t, "isLeafTask") && flag(t, "isResizeable")
                    && callMethod(t, "getParent") == callMethod(t, "getTaskDisplayArea"));
            int curMode = mode(t);
            require(curMode == FULL || curMode == FREE || curMode == MULTI);
            Class<?> ai = android.content.pm.ActivityInfo.class;
            require(Boolean.TRUE.equals(XposedHelpers.callStaticMethod(ai, "isResizeableMode", getIntField(t, "mResizeMode"))));
            overrideMode = (Integer) callMethod(t, "getRequestedOverrideWindowingMode");
            require(overrideMode == 0 || overrideMode == FULL || overrideMode == FREE || overrideMode == MULTI);
            original = bounds(t, "getRequestedOverrideBounds");
            lastNonFullscreen = copy((Rect) getObjectField(t, "mLastNonFullscreenBounds"));
        }
    }

    private static final class Session {
        final Slot[] slots;
        final int user, id, attached;
        final Rect display;
        int ratioPct;
        boolean pending = true;

        Session(Object root, Object dc, DesktopQuery.Selection l, DesktopQuery.Selection r, int ratioPct) {
            slots = new Slot[]{new Slot(l), new Slot(r)};
            user = l.user; id = l.id;
            this.ratioPct = clampRatio(ratioPct);
            attached = XposedHelpers.getStaticIntField(root.getClass(), "MATCH_ATTACHED_TASK_ONLY");
            display = displayRect(dc);
            require(display.width() >= 2 && display.height() >= 2);
        }

        static Rect displayRect(Object dc) {
            Object info = callMethod(dc, "getDisplayInfo");
            return new Rect(0, 0, getIntField(info, "logicalWidth"), getIntField(info, "logicalHeight"));
        }

        boolean scope(Object root, Object dc) {
            return dc != null && dc == slots[0].s.display.get() && dc == callMethod(root, "getDisplayContent", id)
                    && getIntField(root, "mCurrentUser") == user && DesktopQuery.external(dc, id);
        }

        Object attachedTask(Object root, Object dc, Slot slot) {
            Object t = slot.s.task.get();
            if (t == null || callMethod(root, "anyTaskForId", slot.s.taskId, attached) != t
                    || callMethod(t, "getDisplayContent") != dc || getIntField(t, "mUserId") != user
                    || !Integer.valueOf(1).equals(callMethod(t, "getActivityType"))
                    || !flag(t, "isRootTask") || !flag(t, "isLeafTask")) return null;
            return t;
        }

        Object live(Object root, Object dc, Slot slot) {
            require(scope(root, dc) && display.equals(displayRect(dc)));
            Object t = attachedTask(root, dc, slot);
            Object a = DesktopQuery.liveActivity(t, dc, user);
            require(t != null && a != null && a == slot.s.activity.get() && flag(t, "isTopActivityFocusable"));
            return t;
        }
    }

    boolean active(Object root, Object dc, int user, int id) {
        sessions.entrySet().removeIf(e -> {
            Object old = e.getValue().slots[0].s.display.get();
            return old == null || old != callMethod(root, "getDisplayContent", e.getKey());
        });
        Session p = sessions.get(id);
        if (p == null) return false;
        if (dc != p.slots[0].s.display.get()) { sessions.remove(id); return false; }
        if (p.user != user) return false;
        if (!p.pending && p.attachedTask(root, dc, p.slots[0]) == null && p.attachedTask(root, dc, p.slots[1]) == null) {
            sessions.remove(id); return false;
        }
        return true;
    }

    Bundle stateBundle(Object root, Object dc, int user, int id) {
        Bundle b = new Bundle();
        boolean on = active(root, dc, user, id);
        Session p = on ? sessions.get(id) : null;
        if (p == null || p.pending) {
            b.putBoolean("active", false);
            return b;
        }
        b.putBoolean("active", true);
        b.putBoolean("portrait", p.display.height() > p.display.width());
        b.putInt("ratioPct", p.ratioPct);
        b.putInt("slot0TaskId", p.slots[0].s.taskId);
        b.putInt("slot1TaskId", p.slots[1].s.taskId);
        b.putString("slot0Pkg", taskPkg(p.slots[0]));
        b.putString("slot1Pkg", taskPkg(p.slots[1]));
        return b;
    }

    private static String taskPkg(Slot slot) {
        Object a = slot.s.activity.get();
        if (a == null) return "";
        try {
            ComponentName cn = (ComponentName) getObjectField(a, "mActivityComponent");
            return cn == null ? "" : cn.getPackageName();
        } catch (Throwable ignored) { return ""; }
    }

    boolean updateRatio(Object root, Object dc, int user, int id, int ratioPct) {
        if (!active(root, dc, user, id)) return false;
        Session p = sessions.get(id);
        if (p == null || p.pending) return false;
        p.ratioPct = clampRatio(ratioPct);
        try {
            applyPairGeometry(root, dc, p);
            scheduleSurfaceSync(root, dc, p);
            return true;
        } catch (Throwable rejected) { return false; }
    }

    boolean swap(Object root, Object dc, int user, int id) {
        if (!active(root, dc, user, id)) return false;
        Session p = sessions.get(id);
        if (p == null || p.pending) return false;
        Slot tmp = p.slots[0];
        p.slots[0] = p.slots[1];
        p.slots[1] = tmp;
        try {
            applyPairGeometry(root, dc, p);
            scheduleSurfaceSync(root, dc, p);
            return true;
        } catch (Throwable rejected) { return false; }
    }

    boolean exit(Object root, Object dc, int user, int id) {
        if (!active(root, dc, user, id)) return false;
        Session p = sessions.get(id);
        if (p == null || p.pending) return false;
        boolean restored = restore(root, dc, p);
        if (!restored) handler.post(() -> report("exit", false));
        return restored;
    }

    private void ensureMultiWindow(Object t) {
        int m = mode(t);
        if (m == FREE) {
            try { callMethod(t, "setAlwaysOnTop", false); } catch (Throwable ignored) {}
            callMethod(t, "setWindowingMode", FULL);
        }
        if (mode(t) != MULTI) {
            try { callMethod(t, "setAlwaysOnTop", false); } catch (Throwable ignored) {}
            callMethod(t, "setWindowingMode", MULTI);
        }
        require(mode(t) == MULTI);
    }

    private void applyTaskBounds(Object t, int taskId, Rect target) {
        Rect r = new Rect(target);
        boolean resized = false;
        long ident = Binder.clearCallingIdentity();
        try {
            callMethod(atm, "resizeTask", taskId, r, 0);
            resized = true;
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
        if (!resized || !r.equals(bounds(t, "getBounds"))) {
            callMethod(t, "setBounds", new Class<?>[]{Rect.class}, r);
        }
        syncTaskSurface(t, r, false);
    }

    private static void applySurfaceTx(Object tx, SurfaceControl sc, int x, int y, int w, int h) {
        if (tx == null || sc == null) return;
        try {
            if (tx instanceof SurfaceControl.Transaction) {
                ((SurfaceControl.Transaction) tx).setPosition(sc, x, y);
            } else {
                callMethod(tx, "setPosition", sc, (float) x, (float) y);
            }
        } catch (Throwable ignored) {}
        try {
            callMethod(tx, "setWindowCrop", sc, w, h);
        } catch (Throwable fallback) {
            try {
                Rect crop = (w <= 0 || h <= 0) ? new Rect() : new Rect(0, 0, w, h);
                callMethod(tx, "setWindowCrop", sc, crop);
            } catch (Throwable ignored) {}
        }
    }

    private static void syncTaskSurface(Object t, Rect target, boolean resetCrop) {
        if (t == null || target == null) return;
        try {
            SurfaceControl sc = (SurfaceControl) callMethod(t, "getSurfaceControl");
            if (sc == null || !sc.isValid()) return;
            int x = resetCrop ? 0 : target.left;
            int y = resetCrop ? 0 : target.top;
            int w = resetCrop ? 0 : Math.max(1, target.width());
            int h = resetCrop ? 0 : Math.max(1, target.height());
            try {
                Object pendingTx = callMethod(t, "getPendingTransaction");
                applySurfaceTx(pendingTx, sc, x, y, w, h);
            } catch (Throwable ignored) {}
            try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                applySurfaceTx(tx, sc, x, y, w, h);
                tx.apply();
            }
        } catch (Throwable ignored) {}
    }

    private void scheduleSurfaceSync(Object root, Object dc, Session p) {
        handler.postDelayed(() -> {
            Object lock = XposedHelpers.getObjectField(atm, "mGlobalLock");
            if (lock == null) return;
            synchronized (lock) {
                if (sessions.get(p.id) != p || p.pending) return;
                try {
                    if (!p.scope(root, dc)) return;
                    for (Slot slot : p.slots) {
                        Object t = p.attachedTask(root, dc, slot);
                        if (t != null && slot.desired != null && mode(t) == MULTI) {
                            syncTaskSurface(t, slot.desired, false);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }, 250L);
    }

    private static Rect computeSlotRect(Rect disp, int ratioPct, int slotIndex) {
        boolean port = disp.height() > disp.width();
        if (!port) {
            int splitX = Math.max(1, Math.min(disp.width() - 1, Math.round(disp.width() * (ratioPct / 100f))));
            int x = slotIndex == 0 ? 0 : splitX;
            int w = TileGeometry.logicalExtent(slotIndex == 0 ? splitX : disp.width() - splitX, 1.0f);
            int h = TileGeometry.logicalExtent(disp.height(), 1.0f);
            return new Rect(x, 0, Math.addExact(x, w), h);
        } else {
            int splitY = Math.max(1, Math.min(disp.height() - 1, Math.round(disp.height() * (ratioPct / 100f))));
            int y = slotIndex == 0 ? 0 : splitY;
            int w = TileGeometry.logicalExtent(disp.width(), 1.0f);
            int h = TileGeometry.logicalExtent(slotIndex == 0 ? splitY : disp.height() - splitY, 1.0f);
            return new Rect(0, y, w, Math.addExact(y, h));
        }
    }

    private void applyPairGeometry(Object root, Object dc, Session p) throws Exception {
        Class<?> activityRecord = XposedHelpers.findClass("com.android.server.wm.ActivityRecord", dc.getClass().getClassLoader());
        Method ensureVisible = XposedHelpers.findMethodExact(dc.getClass(), "ensureActivitiesVisible", activityRecord, boolean.class);
        for (int j = 0; j < 2; j++) {
            Slot slot = p.slots[j];
            Object t = p.live(root, dc, slot);
            ensureMultiWindow(t);
            slot.desired = computeSlotRect(p.display, p.ratioPct, j);
            applyTaskBounds(t, slot.s.taskId, slot.desired);
            Object area = callMethod(t, "getTaskDisplayArea");
            require(area != null && callMethod(t, "getParent") == area && callMethod(area, "getDisplayContent") == dc);
            callMethod(area, "positionChildAt", Integer.MAX_VALUE, t, false);
            callMethod(t, "resumeTopActivityUncheckedLocked");
        }
        ensureVisible.invoke(dc, new Object[]{null, Boolean.TRUE});
        for (Slot slot : p.slots) {
            Object t = p.attachedTask(root, dc, slot);
            if (t != null && slot.desired != null) syncTaskSurface(t, slot.desired, false);
        }
    }

    void begin(BroadcastReceiver receiver, Context userContext, Object root, Object dc, Object lock,
               DesktopQuery.Selection l, DesktopQuery.Selection r, int ratioPct) {
        if (active(root, dc, l.user, l.id) || sessions.containsKey(l.id)) return;
        Class<?> activityRecord = XposedHelpers.findClass("com.android.server.wm.ActivityRecord", dc.getClass().getClassLoader());
        Method ensureVisible = XposedHelpers.findMethodExact(dc.getClass(), "ensureActivitiesVisible", activityRecord, boolean.class);
        Session p = new Session(root, dc, l, r, ratioPct);
        BroadcastReceiver.PendingResult result = receiver.goAsync();
        sessions.put(l.id, p);
        long deadline = SystemClock.uptimeMillis() + 3000;
        Runnable check = new Runnable() {
            boolean positioned;
            String phase = "position";
            @Override public void run() {
                boolean ok = false;
                try {
                    KeyguardManager kg = userContext.getSystemService(KeyguardManager.class);
                    require(kg != null && !kg.isDeviceLocked() && Settings.Secure.getInt(userContext.getContentResolver(), "mirror_built_in_display", -1) == 0);
                    synchronized (lock) {
                        require(sessions.get(p.id) == p && SystemClock.uptimeMillis() < deadline);
                        Rect[] targets = new Rect[2];
                        for (int j = 0; j < 2; j++) {
                            Slot slot = p.slots[j];
                            Object t = p.live(root, dc, slot);
                            require(mode(t) == MULTI);
                            targets[j] = computeSlotRect(p.display, p.ratioPct, j);
                        }
                        if (!positioned) {
                            for (int j = 0; j < 2; j++) {
                                Slot slot = p.slots[j];
                                Object t = p.live(root, dc, slot);
                                slot.desired = targets[j];
                                applyTaskBounds(t, slot.s.taskId, slot.desired);
                                Object area = callMethod(t, "getTaskDisplayArea");
                                require(area != null && callMethod(t, "getParent") == area && callMethod(area, "getDisplayContent") == dc);
                                callMethod(area, "positionChildAt", Integer.MAX_VALUE, t, false);
                                phase = "resume slot " + j;
                                callMethod(t, "resumeTopActivityUncheckedLocked");
                            }
                            phase = "recompute external visibility";
                            ensureVisible.invoke(dc, new Object[]{null, Boolean.TRUE});
                            for (int j = 0; j < 2; j++) {
                                Object t = p.attachedTask(root, dc, p.slots[j]);
                                if (t != null && p.slots[j].desired != null) syncTaskSurface(t, p.slots[j].desired, false);
                            }
                            positioned = true;
                            phase = "await visibility";
                            require(handler.postDelayed(this, 200));
                            return;
                        }
                        for (int j = 0; j < 2; j++) {
                            Slot slot = p.slots[j];
                            Object t = p.live(root, dc, slot);
                            phase = "bounds slot " + j;
                            Rect actual = bounds(t, "getBounds");
                            require(slot.desired.equals(targets[j]) && actual != null && slot.desired.equals(actual));
                            phase = "visibility slot " + j;
                            if (!flag(t, "isVisibleRequested") || !flag(slot.s.activity.get(), "isVisibleRequested")) {
                                ensureVisible.invoke(dc, new Object[]{null, Boolean.TRUE});
                                require(handler.postDelayed(this, 160));
                                return;
                            }
                            syncTaskSurface(t, slot.desired, false);
                        }
                        p.pending = false;
                        ok = true;
                        scheduleSurfaceSync(root, dc, p);
                    }
                } catch (Throwable rejected) {
                    boolean restored;
                    synchronized (lock) { p.pending = false; restored = restore(root, dc, p); }
                    report(phase + " (" + rejected.getClass().getSimpleName() + ")", restored);
                } finally {
                    if (!p.pending) finish(result, ok);
                }
            }
        };
        try {
            for (Slot slot : p.slots) {
                Object t = p.live(root, dc, slot);
                slot.dirty = true;
                ensureMultiWindow(t);
            }
            require(handler.postDelayed(check, 60));
        } catch (Throwable rejected) {
            p.pending = false;
            try { boolean restored = restore(root, dc, p); handler.post(() -> report("start", restored)); }
            finally { handler.post(() -> finish(result, false)); }
        }
    }

    void logPreflightFailure() {
        handler.post(() -> report("preflight", true));
    }

    private static void report(String phase, boolean restored) {
        NativeDeskHooks.log("tile refused at " + phase + "; rollback " + (restored ? "verified" : "not verified"));
    }

    private static void finish(BroadcastReceiver.PendingResult result, boolean success) {
        try { result.setResultCode(success ? Activity.RESULT_OK : Activity.RESULT_CANCELED); }
        finally { result.finish(); }
    }

    private boolean restore(Object root, Object dc, Session p) {
        boolean all = true;
        Rect fullRect = new Rect(0, 0, p.display.width(), p.display.height());
        for (int j = 1; j >= 0; j--) {
            Slot slot = p.slots[j];
            if (!slot.dirty) continue;
            try {
                require(p.scope(root, dc));
                Object t = p.attachedTask(root, dc, slot);
                if (t == null) { slot.dirty = false; all = false; continue; }
                int m = mode(t);
                if (m == MULTI || m == FREE) {
                    applyTaskBounds(t, slot.s.taskId, fullRect);
                    syncTaskSurface(t, fullRect, true);
                }
                int targetOverride = (slot.overrideMode == FREE || slot.overrideMode == MULTI) ? FULL : slot.overrideMode;
                if ((Integer) callMethod(t, "getRequestedOverrideWindowingMode") != targetOverride || mode(t) != FULL) {
                    callMethod(t, "setWindowingMode", targetOverride);
                }
                require(p.attachedTask(root, dc, slot) == t && mode(t) == FULL);
                if (slot.original != null && !slot.original.equals(bounds(t, "getRequestedOverrideBounds"))) {
                    callMethod(t, "setBounds", new Class<?>[]{Rect.class}, new Rect(slot.original));
                }
                XposedHelpers.setObjectField(t, "mLastNonFullscreenBounds", copy(slot.lastNonFullscreen));
                require(mode(t) == FULL);
                slot.dirty = false;
            } catch (Throwable unsupported) { all = false; }
        }
        if (!p.slots[0].dirty && !p.slots[1].dirty && sessions.get(p.id) == p) sessions.remove(p.id);
        return all;
    }
}
