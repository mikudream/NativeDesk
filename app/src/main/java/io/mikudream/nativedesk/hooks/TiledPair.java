package io.mikudream.nativedesk.hooks;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceControl;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import de.robv.android.xposed.XposedHelpers;
import static de.robv.android.xposed.XposedHelpers.callMethod;
import static de.robv.android.xposed.XposedHelpers.getIntField;

/** Slot-based native MULTI_WINDOW (6) split-screen controller for external displays using WCT + ATM.resizeTask. */
final class TiledPair {
    private static final String APP = "io.mikudream.nativedesk";
    private static final String DESKTOP_CLS = APP + ".DesktopActivity";
    private static final int FULL = 1, FREE = 5, MULTI = 6;
    private static final int RESIZE_MODE_RESIZEABLE = 2;
    private static final int SPLIT_GAP_PX = 6;

    private final Object atm;
    private final Object lock;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HashMap<Integer, Session> sessions = new HashMap<>();

    TiledPair(Object atm) {
        this.atm = atm;
        this.lock = XposedHelpers.getObjectField(atm, "mGlobalLock");
    }

    private static final class Session {
        final int user, displayId;
        int ratioPct = 50;
        int slot0TaskId = -1, slot1TaskId = -1;
        String slot0Pkg = "", slot1Pkg = "";
        boolean portrait;
        String lastError = "";
        int generation;

        Session(int user, int displayId) {
            this.user = user;
            this.displayId = displayId;
        }

        int emptySlot() {
            boolean has0 = slot0Pkg != null && !slot0Pkg.isEmpty();
            boolean has1 = slot1Pkg != null && !slot1Pkg.isEmpty();
            if (has0 && !has1) return 1;
            if (!has0 && has1) return 0;
            return -1;
        }
    }

    private static int clampRatio(int ratioPct) {
        return Math.max(25, Math.min(75, ratioPct));
    }

    static Rect computeSlotRect(Rect disp, int ratioPct, int slotIndex) {
        int clamped = clampRatio(ratioPct);
        boolean port = disp.height() > disp.width();
        int halfGap = SPLIT_GAP_PX / 2;
        if (!port) {
            int splitX = Math.max(200, Math.min(disp.width() - 200, Math.round(disp.width() * (clamped / 100f))));
            int left = slotIndex == 0 ? 0 : Math.min(disp.width() - 100, splitX + halfGap);
            int right = slotIndex == 0 ? Math.max(100, splitX - halfGap) : disp.width();
            int w = TileGeometry.logicalExtent(Math.max(1, right - left), 1.0f);
            int h = TileGeometry.logicalExtent(Math.max(1, disp.height()), 1.0f);
            return new Rect(left, 0, Math.addExact(left, w), h);
        } else {
            int splitY = Math.max(200, Math.min(disp.height() - 200, Math.round(disp.height() * (clamped / 100f))));
            int top = slotIndex == 0 ? 0 : Math.min(disp.height() - 100, splitY + halfGap);
            int bottom = slotIndex == 0 ? Math.max(100, splitY - halfGap) : disp.height();
            int w = TileGeometry.logicalExtent(Math.max(1, disp.width()), 1.0f);
            int h = TileGeometry.logicalExtent(Math.max(1, bottom - top), 1.0f);
            return new Rect(0, top, w, Math.addExact(top, h));
        }
    }

    private Rect getExternalDisplayRect(int displayId, int user) {
        if (lock == null || displayId <= 0) return null;
        synchronized (lock) {
            try {
                Object root = XposedHelpers.getObjectField(atm, "mRootWindowContainer");
                if (root == null || getIntField(root, "mCurrentUser") != user) return null;
                Object dc = callMethod(root, "getDisplayContent", displayId);
                if (!DesktopQuery.external(dc, displayId)) return null;
                Object info = callMethod(dc, "getDisplayInfo");
                int w = getIntField(info, "logicalWidth");
                int h = getIntField(info, "logicalHeight");
                return (w >= 400 && h >= 400) ? new Rect(0, 0, w, h) : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static int readIntField(Object obj, String field, int fallback) {
        if (obj == null) return fallback;
        try {
            Field f = obj.getClass().getField(field);
            return f.getInt(obj);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String extractTaskPkg(Object info) {
        if (info == null) return "";
        try {
            Object top = info.getClass().getField("topActivity").get(info);
            if (top instanceof ComponentName) return ((ComponentName) top).getPackageName();
        } catch (Throwable ignored) {}
        try {
            Object base = info.getClass().getField("baseActivity").get(info);
            if (base instanceof ComponentName) return ((ComponentName) base).getPackageName();
        } catch (Throwable ignored) {}
        try {
            Object ri = info.getClass().getField("realActivity").get(info);
            if (ri instanceof ComponentName) return ((ComponentName) ri).getPackageName();
        } catch (Throwable ignored) {}
        return "";
    }

    private static String extractTopCls(Object info) {
        if (info == null) return "";
        try {
            Object top = info.getClass().getField("topActivity").get(info);
            if (top instanceof ComponentName) return ((ComponentName) top).getClassName();
        } catch (Throwable ignored) {}
        try {
            Object base = info.getClass().getField("baseActivity").get(info);
            if (base instanceof ComponentName) return ((ComponentName) base).getClassName();
        } catch (Throwable ignored) {}
        return "";
    }

    private int findTaskIdForPkg(int displayId, String pkg, boolean excludeDesktop) {
        if (displayId <= 0 || pkg == null || pkg.isEmpty()) return -1;
        long ident = Binder.clearCallingIdentity();
        try {
            List<?> running = (List<?>) callMethod(atm, "getTasks", 32, false, false, displayId);
            if (running != null) {
                for (Object t : running) {
                    if (t == null || readIntField(t, "displayId", -1) != displayId) continue;
                    String p = extractTaskPkg(t);
                    if (!pkg.equals(p)) continue;
                    if (excludeDesktop && DESKTOP_CLS.equals(extractTopCls(t))) continue;
                    int tid = readIntField(t, "taskId", readIntField(t, "id", -1));
                    if (tid > 0) return tid;
                }
            }
            List<?> infos = findAllRootTaskInfosOnDisplay(displayId);
            if (infos != null) {
                for (Object info : infos) {
                    if (info == null || !pkg.equals(extractTaskPkg(info))) continue;
                    if (excludeDesktop && DESKTOP_CLS.equals(extractTopCls(info))) continue;
                    int tid = readIntField(info, "taskId", -1);
                    if (tid > 0) return tid;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
        return -1;
    }

    private int findDesktopTaskId(int displayId) {
        if (displayId <= 0) return -1;
        long ident = Binder.clearCallingIdentity();
        try {
            List<?> infos = findAllRootTaskInfosOnDisplay(displayId);
            if (infos != null) {
                for (Object info : infos) {
                    if (info != null && APP.equals(extractTaskPkg(info)) && DESKTOP_CLS.equals(extractTopCls(info))) {
                        int tid = readIntField(info, "taskId", -1);
                        if (tid > 0) return tid;
                    }
                }
            }
            List<?> running = (List<?>) callMethod(atm, "getTasks", 32, false, false, displayId);
            if (running != null) {
                for (Object t : running) {
                    if (t != null && readIntField(t, "displayId", -1) == displayId
                            && APP.equals(extractTaskPkg(t)) && DESKTOP_CLS.equals(extractTopCls(t))) {
                        int tid = readIntField(t, "taskId", readIntField(t, "id", -1));
                        if (tid > 0) return tid;
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
        return -1;
    }

    private List<?> findAllRootTaskInfosOnDisplay(int displayId) {
        long ident = Binder.clearCallingIdentity();
        try {
            return (List<?>) callMethod(atm, "getAllRootTaskInfosOnDisplay", displayId);
        } catch (Throwable ignored) {
            return null;
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private Object findRootTaskInfo(int displayId, int taskId) {
        if (taskId <= 0) return null;
        List<?> infos = findAllRootTaskInfosOnDisplay(displayId);
        if (infos != null) {
            for (Object info : infos) {
                if (info != null && readIntField(info, "taskId", -1) == taskId) return info;
            }
        }
        return null;
    }

    private static int readInfoWindowingMode(Object info) {
        if (info == null) return 0;
        try {
            Object cfg = info.getClass().getField("configuration").get(info);
            if (cfg != null) {
                Object wc = cfg.getClass().getField("windowConfiguration").get(cfg);
                if (wc != null) return (Integer) callMethod(wc, "getWindowingMode");
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    private static Rect readInfoBounds(Object info) {
        if (info == null) return null;
        try {
            Object cfg = info.getClass().getField("configuration").get(info);
            if (cfg != null) {
                Object wc = cfg.getClass().getField("windowConfiguration").get(cfg);
                if (wc != null) {
                    Object b = callMethod(wc, "getBounds");
                    if (b instanceof Rect) return new Rect((Rect) b);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private boolean applyWctForTask(int displayId, int taskId, Boolean alwaysOnTop, int windowingMode, Rect bounds) {
        if (taskId <= 0) return false;
        Object info = findRootTaskInfo(displayId, taskId);
        if (info == null) return false;
        long ident = Binder.clearCallingIdentity();
        try {
            Object tok = info.getClass().getField("token").get(info);
            if (tok == null) return false;
            Object wo = callMethod(atm, "getWindowOrganizerController");
            if (wo == null) return false;
            Class<?> wctCls = Class.forName("android.window.WindowContainerTransaction");
            Class<?> tokCls = Class.forName("android.window.WindowContainerToken");
            Object wct = wctCls.getConstructor().newInstance();
            if (alwaysOnTop != null) {
                wctCls.getMethod("setAlwaysOnTop", tokCls, boolean.class).invoke(wct, tok, alwaysOnTop);
            }
            if (windowingMode >= 0) {
                wctCls.getMethod("setWindowingMode", tokCls, int.class).invoke(wct, tok, windowingMode);
            }
            if (bounds != null) {
                wctCls.getMethod("setBounds", tokCls, Rect.class).invoke(wct, tok, bounds);
            }
            wo.getClass().getMethod("applyTransaction", wctCls).invoke(wo, wct);
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private void invokeSetTaskResizeable(int taskId, int mode) {
        long ident = Binder.clearCallingIdentity();
        try {
            callMethod(atm, "setTaskResizeable", taskId, mode);
        } catch (Throwable fallback) {
            if (lock != null) {
                synchronized (lock) {
                    try {
                        Object root = XposedHelpers.getObjectField(atm, "mRootWindowContainer");
                        int attached = XposedHelpers.getStaticIntField(root.getClass(), "MATCH_ATTACHED_TASK_ONLY");
                        Object t = callMethod(root, "anyTaskForId", taskId, attached);
                        if (t != null) XposedHelpers.setIntField(t, "mResizeMode", mode);
                    } catch (Throwable ignored) {}
                }
            }
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private void invokeResizeTask(int taskId, Rect bounds) {
        if (taskId <= 0 || bounds == null) return;
        long ident = Binder.clearCallingIdentity();
        try {
            callMethod(atm, "resizeTask", taskId, new Rect(bounds), 0);
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private void resizeTaskBoundsOnly(int displayId, int taskId, Rect bounds, boolean forceSyncIfEqual) {
        if (taskId <= 0 || bounds == null) return;
        if (forceSyncIfEqual) {
            Object info = findRootTaskInfo(displayId, taskId);
            Rect cur = readInfoBounds(info);
            if (cur != null && cur.equals(bounds)) {
                Rect nudge = new Rect(bounds);
                if (nudge.left >= 2) nudge.left -= 2;
                else if (nudge.width() > 64) nudge.right -= 2;
                else nudge.bottom = Math.max(nudge.top + 64, nudge.bottom - 2);
                invokeResizeTask(taskId, nudge);
            }
        }
        invokeResizeTask(taskId, bounds);
        if (lock != null) {
            synchronized (lock) {
                try {
                    Object root = XposedHelpers.getObjectField(atm, "mRootWindowContainer");
                    int attached = XposedHelpers.getStaticIntField(root.getClass(), "MATCH_ATTACHED_TASK_ONLY");
                    Object t = callMethod(root, "anyTaskForId", taskId, attached);
                    if (t != null) {
                        Rect cur = (Rect) callMethod(t, "getBounds");
                        if (cur == null || !cur.equals(bounds)) {
                            callMethod(t, "setBounds", new Class<?>[]{Rect.class}, new Rect(bounds));
                        }
                        syncTaskSurface(t, bounds, false);
                    }
                } catch (Throwable ignored) {}
            }
        }
    }

    private boolean ensureTaskMultiWindow(int displayId, int taskId, Rect bounds, boolean forceSyncIfEqual) {
        if (taskId <= 0 || bounds == null) return false;
        invokeSetTaskResizeable(taskId, RESIZE_MODE_RESIZEABLE);
        Object info = findRootTaskInfo(displayId, taskId);
        if (info == null) return false;
        int curMode = readInfoWindowingMode(info);
        if (curMode == FREE) {
            if (!applyWctForTask(displayId, taskId, Boolean.FALSE, FULL, null)) {
                forceWindowModeFallback(taskId, FULL);
            }
        }
        if (!applyWctForTask(displayId, taskId, Boolean.FALSE, MULTI, null)) {
            forceWindowModeFallback(taskId, MULTI);
        }
        resizeTaskBoundsOnly(displayId, taskId, bounds, forceSyncIfEqual);
        Object after = findRootTaskInfo(displayId, taskId);
        return after != null && readInfoWindowingMode(after) == MULTI;
    }

    private void forceWindowModeFallback(int taskId, int mode) {
        if (lock == null) return;
        synchronized (lock) {
            try {
                Object root = XposedHelpers.getObjectField(atm, "mRootWindowContainer");
                int attached = XposedHelpers.getStaticIntField(root.getClass(), "MATCH_ATTACHED_TASK_ONLY");
                Object t = callMethod(root, "anyTaskForId", taskId, attached);
                if (t != null) {
                    try { callMethod(t, "setAlwaysOnTop", false); } catch (Throwable ignored) {}
                    callMethod(t, "setWindowingMode", mode);
                }
            } catch (Throwable ignored) {}
        }
    }

    private void bringSplitTaskFront(int displayId, int taskId, Rect bounds) {
        if (taskId <= 0 || displayId <= 0) return;
        long ident = Binder.clearCallingIdentity();
        try {
            ActivityOptions opts = ActivityOptions.makeBasic();
            opts.setLaunchDisplayId(displayId);
            if (bounds != null) opts.setLaunchBounds(bounds);
            try { ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(opts, MULTI); }
            catch (Throwable ignored) {}
            callMethod(atm, "startActivityFromRecents", taskId, opts.toBundle());
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private void restoreTaskFullscreen(int displayId, int taskId, Rect fullRect) {
        if (taskId <= 0) return;
        Object info = findRootTaskInfo(displayId, taskId);
        if (info == null) return;
        int mode = readInfoWindowingMode(info);
        if (mode == MULTI || mode == FREE) {
            if (fullRect != null && !fullRect.isEmpty()) {
                resizeTaskBoundsOnly(displayId, taskId, fullRect, true);
            }
            if (!applyWctForTask(displayId, taskId, Boolean.FALSE, FULL, new Rect())) {
                forceWindowModeFallback(taskId, FULL);
            }
            if (lock != null) {
                synchronized (lock) {
                    try {
                        Object root = XposedHelpers.getObjectField(atm, "mRootWindowContainer");
                        int attached = XposedHelpers.getStaticIntField(root.getClass(), "MATCH_ATTACHED_TASK_ONLY");
                        Object t = callMethod(root, "anyTaskForId", taskId, attached);
                        if (t != null && fullRect != null) syncTaskSurface(t, fullRect, true);
                    } catch (Throwable ignored) {}
                }
            }
        }
    }

    private void syncDesktopLauncher(Session s, Rect disp, boolean bringFront) {
        int emptySlot = s.emptySlot();
        int lTid = findDesktopTaskId(s.displayId);
        if (emptySlot >= 0) {
            Rect bounds = computeSlotRect(disp, s.ratioPct, emptySlot);
            if (lTid > 0) {
                ensureTaskMultiWindow(s.displayId, lTid, bounds, bringFront);
                if (bringFront) {
                    bringSplitTaskFront(s.displayId, lTid, bounds);
                    ensureTaskMultiWindow(s.displayId, lTid, bounds, true);
                }
            }
        } else if (lTid > 0) {
            Object info = findRootTaskInfo(s.displayId, lTid);
            if (info != null && readInfoWindowingMode(info) != FULL) {
                restoreTaskFullscreen(s.displayId, lTid, disp);
            }
        }
    }

    private void launchSlotActivity(Context uc, int displayId, String pkg, String cls, Rect bounds) {
        if (uc == null || pkg == null || pkg.isEmpty()) return;
        long ident = Binder.clearCallingIdentity();
        try {
            PackageManager pm = uc.getPackageManager();
            Intent intent = null;
            if (cls != null && !cls.isEmpty()) {
                Intent probe = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg);
                ComponentName targetCn = new ComponentName(pkg, cls);
                for (ResolveInfo ri : pm.queryIntentActivities(probe, 0)) {
                    ActivityInfo ai = ri.activityInfo;
                    if (ai != null && ai.exported && ai.enabled && targetCn.equals(new ComponentName(ai.packageName, ai.name))) {
                        intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(targetCn);
                        break;
                    }
                }
            }
            if (intent == null) {
                intent = pm.getLaunchIntentForPackage(pkg);
            }
            if (intent == null) return;
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            ActivityOptions opts = ActivityOptions.makeBasic();
            opts.setLaunchDisplayId(displayId);
            opts.setLaunchBounds(bounds);
            try { ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(opts, MULTI); }
            catch (Throwable ignored) {}
            uc.startActivity(intent, opts.toBundle());
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private void ensureExternalVisible(int displayId) {
        if (lock == null) return;
        synchronized (lock) {
            try {
                Object root = XposedHelpers.getObjectField(atm, "mRootWindowContainer");
                Object dc = callMethod(root, "getDisplayContent", displayId);
                if (!DesktopQuery.external(dc, displayId)) return;
                Class<?> activityRecord = XposedHelpers.findClass("com.android.server.wm.ActivityRecord", dc.getClass().getClassLoader());
                Method ensureVisible = XposedHelpers.findMethodExact(dc.getClass(), "ensureActivitiesVisible", activityRecord, boolean.class);
                ensureVisible.invoke(dc, new Object[]{null, Boolean.TRUE});
            } catch (Throwable ignored) {}
        }
    }

    private void scheduleSettlePasses(Session s, int slot, String expectedPkg, boolean bringFront) {
        final int gen = s.generation;
        final long[] delays = {220L, 600L, 1200L, 1850L};
        for (int i = 0; i < delays.length; i++) {
            final boolean isFinal = (i == delays.length - 1);
            handler.postDelayed(() -> settleSlotAsync(s, gen, slot, expectedPkg, bringFront && isFinal), delays[i]);
        }
    }

    private void settleSlotAsync(Session s, int gen, int slot, String expectedPkg, boolean forceBring) {
        if (sessions.get(s.displayId) != s || s.generation != gen) return;
        Rect disp = getExternalDisplayRect(s.displayId, s.user);
        if (disp == null) {
            sessions.remove(s.displayId);
            return;
        }
        if (slot < 0) {
            reapplyBothSlots(s, disp, false);
            return;
        }
        String curPkg = slot == 0 ? s.slot0Pkg : s.slot1Pkg;
        if (!expectedPkg.equals(curPkg)) return;
        int curTid = slot == 0 ? s.slot0TaskId : s.slot1TaskId;
        boolean justFound = curTid <= 0;
        int resolved = !justFound && findRootTaskInfo(s.displayId, curTid) != null
                ? curTid : findTaskIdForPkg(s.displayId, curPkg, true);
        if (resolved <= 0) return;
        if (slot == 0) s.slot0TaskId = resolved;
        else s.slot1TaskId = resolved;
        Rect target = computeSlotRect(disp, s.ratioPct, slot);
        ensureTaskMultiWindow(s.displayId, resolved, target, justFound || forceBring);
        if (forceBring) bringSplitTaskFront(s.displayId, resolved, target);
        int emptySlot = s.emptySlot();
        if (emptySlot >= 0) syncDesktopLauncher(s, disp, false);
        ensureExternalVisible(s.displayId);
    }

    private boolean reapplyBothSlots(Session s, Rect disp, boolean bringFront) {
        s.portrait = disp.height() > disp.width();
        syncDesktopLauncher(s, disp, bringFront);
        boolean ok0 = true, ok1 = true;
        if (s.slot0Pkg != null && !s.slot0Pkg.isEmpty()) {
            int tid0 = s.slot0TaskId > 0 && findRootTaskInfo(s.displayId, s.slot0TaskId) != null
                    ? s.slot0TaskId : findTaskIdForPkg(s.displayId, s.slot0Pkg, true);
            if (tid0 > 0) {
                s.slot0TaskId = tid0;
                Rect r0 = computeSlotRect(disp, s.ratioPct, 0);
                ok0 = ensureTaskMultiWindow(s.displayId, tid0, r0, bringFront);
                if (bringFront) bringSplitTaskFront(s.displayId, tid0, r0);
            } else {
                ok0 = false;
            }
        }
        if (s.slot1Pkg != null && !s.slot1Pkg.isEmpty()) {
            int tid1 = s.slot1TaskId > 0 && findRootTaskInfo(s.displayId, s.slot1TaskId) != null
                    ? s.slot1TaskId : findTaskIdForPkg(s.displayId, s.slot1Pkg, true);
            if (tid1 > 0) {
                s.slot1TaskId = tid1;
                Rect r1 = computeSlotRect(disp, s.ratioPct, 1);
                ok1 = ensureTaskMultiWindow(s.displayId, tid1, r1, bringFront);
                if (bringFront) bringSplitTaskFront(s.displayId, tid1, r1);
            } else {
                ok1 = false;
            }
        }
        ensureExternalVisible(s.displayId);
        return ok0 && ok1;
    }

    boolean active(int user, int displayId) {
        Session s = sessions.get(displayId);
        if (s == null) return false;
        Rect disp = getExternalDisplayRect(displayId, user);
        if (disp == null || s.user != user) {
            sessions.remove(displayId);
            return false;
        }
        boolean alive0 = s.slot0TaskId > 0 && findRootTaskInfo(displayId, s.slot0TaskId) != null;
        boolean alive1 = s.slot1TaskId > 0 && findRootTaskInfo(displayId, s.slot1TaskId) != null;
        if (!alive0 && !alive1 && s.slot0Pkg.isEmpty() && s.slot1Pkg.isEmpty()) {
            sessions.remove(displayId);
            return false;
        }
        return true;
    }

    Bundle stateBundle(int user, int displayId) {
        Bundle b = new Bundle();
        if (!active(user, displayId)) {
            b.putBoolean("active", false);
            return b;
        }
        Session s = sessions.get(displayId);
        b.putBoolean("active", true);
        b.putBoolean("portrait", s.portrait);
        b.putInt("ratioPct", s.ratioPct);
        b.putInt("slot0TaskId", s.slot0TaskId);
        b.putInt("slot1TaskId", s.slot1TaskId);
        b.putString("slot0Pkg", s.slot0Pkg);
        b.putString("slot1Pkg", s.slot1Pkg);
        b.putString("lastError", s.lastError);
        return b;
    }

    boolean tilePair(int displayId, int user, int taskId0, String pkg0, int taskId1, String pkg1, int ratioPct) {
        Rect disp = getExternalDisplayRect(displayId, user);
        if (disp == null || pkg0 == null || pkg0.isEmpty() || pkg1 == null || pkg1.isEmpty() || taskId0 == taskId1) {
            return false;
        }
        Session s = sessions.get(displayId);
        if (s == null || s.user != user) {
            s = new Session(user, displayId);
            sessions.put(displayId, s);
        }
        s.generation++;
        s.ratioPct = clampRatio(ratioPct);
        s.portrait = disp.height() > disp.width();
        s.slot0TaskId = taskId0;
        s.slot0Pkg = pkg0;
        s.slot1TaskId = taskId1;
        s.slot1Pkg = pkg1;
        s.lastError = "";

        boolean ok = reapplyBothSlots(s, disp, true);
        if (!ok) {
            s.lastError = "tilePair failed on task resize/mode";
            NativeDeskHooks.log("TiledPair tilePair incomplete: " + pkg0 + "#" + taskId0 + " + " + pkg1 + "#" + taskId1);
            exit(displayId, user);
            return false;
        }
        scheduleSettlePasses(s, -1, "", false);
        return true;
    }

    boolean assignSlot(Context uc, int displayId, int user, int slot, int knownTaskId, String pkg, String cls, int ratioPct) {
        if ((slot != 0 && slot != 1) || pkg == null || pkg.isEmpty() || APP.equals(pkg)) return false;
        Rect disp = getExternalDisplayRect(displayId, user);
        if (disp == null) return false;

        Session s = sessions.get(displayId);
        if (s == null || s.user != user) {
            s = new Session(user, displayId);
            s.ratioPct = clampRatio(ratioPct);
            sessions.put(displayId, s);
        } else if (ratioPct >= 25 && ratioPct <= 75) {
            s.ratioPct = clampRatio(ratioPct);
        }
        s.generation++;
        s.portrait = disp.height() > disp.width();
        s.lastError = "";

        int tid = knownTaskId > 0 && findRootTaskInfo(displayId, knownTaskId) != null
                ? knownTaskId : findTaskIdForPkg(displayId, pkg, true);

        int prevReplacedTid = slot == 0 ? s.slot0TaskId : s.slot1TaskId;
        String prevReplacedPkg = slot == 0 ? s.slot0Pkg : s.slot1Pkg;
        if (prevReplacedTid > 0 && prevReplacedTid != tid && !pkg.equals(prevReplacedPkg)) {
            restoreTaskFullscreen(displayId, prevReplacedTid, disp);
        }

        if (slot == 0) {
            s.slot0Pkg = pkg;
            s.slot0TaskId = tid;
            if (pkg.equals(s.slot1Pkg)) {
                s.slot1Pkg = "";
                s.slot1TaskId = -1;
            }
        } else {
            s.slot1Pkg = pkg;
            s.slot1TaskId = tid;
            if (pkg.equals(s.slot0Pkg)) {
                s.slot0Pkg = "";
                s.slot0TaskId = -1;
            }
        }

        syncDesktopLauncher(s, disp, true);

        // Apply/bring the partner slot first if occupied
        int otherSlot = slot == 0 ? 1 : 0;
        String otherPkg = otherSlot == 0 ? s.slot0Pkg : s.slot1Pkg;
        int otherTid = otherSlot == 0 ? s.slot0TaskId : s.slot1TaskId;
        if (otherPkg != null && !otherPkg.isEmpty()) {
            if (otherTid <= 0 || findRootTaskInfo(displayId, otherTid) == null) {
                otherTid = findTaskIdForPkg(displayId, otherPkg, true);
                if (otherSlot == 0) s.slot0TaskId = otherTid;
                else s.slot1TaskId = otherTid;
            }
            if (otherTid > 0) {
                Rect rOther = computeSlotRect(disp, s.ratioPct, otherSlot);
                ensureTaskMultiWindow(displayId, otherTid, rOther, true);
                bringSplitTaskFront(displayId, otherTid, rOther);
            }
        }

        Rect rTarget = computeSlotRect(disp, s.ratioPct, slot);
        if (tid > 0) {
            ensureTaskMultiWindow(displayId, tid, rTarget, true);
            bringSplitTaskFront(displayId, tid, rTarget);
            ensureTaskMultiWindow(displayId, tid, rTarget, true);
        } else {
            launchSlotActivity(uc, displayId, pkg, cls, rTarget);
        }
        ensureExternalVisible(displayId);
        scheduleSettlePasses(s, slot, pkg, true);
        return true;
    }

    boolean updateRatio(int displayId, int user, int ratioPct) {
        if (!active(user, displayId)) return false;
        Rect disp = getExternalDisplayRect(displayId, user);
        if (disp == null) return false;
        Session s = sessions.get(displayId);
        s.generation++;
        s.ratioPct = clampRatio(ratioPct);
        boolean ok = reapplyBothSlots(s, disp, false);
        scheduleSettlePasses(s, -1, "", false);
        return ok;
    }

    boolean swap(int displayId, int user) {
        if (!active(user, displayId)) return false;
        Rect disp = getExternalDisplayRect(displayId, user);
        if (disp == null) return false;
        Session s = sessions.get(displayId);
        s.generation++;
        int tmpTid = s.slot0TaskId;
        String tmpPkg = s.slot0Pkg;
        s.slot0TaskId = s.slot1TaskId;
        s.slot0Pkg = s.slot1Pkg;
        s.slot1TaskId = tmpTid;
        s.slot1Pkg = tmpPkg;
        return reapplyBothSlots(s, disp, true);
    }

    boolean exit(int displayId, int user) {
        Session s = sessions.remove(displayId);
        if (s == null) return false;
        s.generation++;
        Rect disp = getExternalDisplayRect(displayId, user);
        int lTid = findDesktopTaskId(displayId);
        if (lTid > 0) restoreTaskFullscreen(displayId, lTid, disp);
        if (s.slot1TaskId > 0) restoreTaskFullscreen(displayId, s.slot1TaskId, disp);
        if (s.slot0TaskId > 0) restoreTaskFullscreen(displayId, s.slot0TaskId, disp);
        ensureExternalVisible(displayId);
        return true;
    }

    void detachTask(int displayId, int user, int taskId) {
        Session s = sessions.get(displayId);
        if (s == null || s.user != user || taskId <= 0) return;
        boolean hit0 = s.slot0TaskId == taskId;
        boolean hit1 = s.slot1TaskId == taskId;
        if (!hit0 && !hit1) return;
        s.generation++;
        if (hit0) {
            s.slot0TaskId = -1;
            s.slot0Pkg = "";
        }
        if (hit1) {
            s.slot1TaskId = -1;
            s.slot1Pkg = "";
        }
        Rect disp = getExternalDisplayRect(displayId, user);
        if (s.slot0Pkg.isEmpty() && s.slot1Pkg.isEmpty()) {
            exit(displayId, user);
            return;
        }
        if (disp != null) {
            syncDesktopLauncher(s, disp, true);
            reapplyBothSlots(s, disp, true);
        }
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
}
