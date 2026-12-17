package io.mikudream.nativedesk.hooks;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.Display;
import android.view.KeyEvent;
import android.content.ComponentName;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Bundle;
import android.os.IBinder;
import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** Signature-gated foreground-user desktop attestation and narrowly scoped monitor actions. */
final class DesktopQuery {
    private static final String UI = "com.android.systemui";
    private static final String APP = "io.mikudream.nativedesk";
    private static final String ACTION = APP + ".QUERY_DESKTOP";
    private static final String PERMISSION = APP + ".permission.QUERY_DESKTOP";
    private static final String BACK = APP + ".BACK_EXTERNAL";

    private static boolean sendBack(Context context, int displayId) {
        return ExternalInput.sendKey(context.getSystemService(InputManager.class), displayId, KeyEvent.KEYCODE_BACK, 0);
    }

    private static final String LIST = APP + ".LIST_EXTERNAL_TASKS", FOCUS = APP + ".FOCUS_EXTERNAL_TASK";
    private static final String CLOSE = APP + ".CLOSE_EXTERNAL_TASK";
    private static final String SET_WINDOWING = APP + ".SET_TASK_WINDOWING";
    private static final String FOCUS_DISPLAY = APP + ".FOCUS_EXTERNAL_DISPLAY";
    private static final String TILE_PAIR = APP + ".TILE_EXTERNAL_PAIR";
    private static final String ASSIGN_SPLIT = APP + ".ASSIGN_SPLIT_SLOT";
    private static final String SPLIT_RATIO = APP + ".UPDATE_SPLIT_RATIO";
    private static final String SPLIT_SWAP = APP + ".SWAP_SPLIT_PAIR";
    private static final String EXIT_PAIR = APP + ".EXIT_EXTERNAL_PAIR";
    private static final String SPLIT_STATE = APP + ".GET_SPLIT_STATE";
    private static final String SNAPSHOT = APP + ".GET_TASK_SNAPSHOT";
    private static final String SET_COMPAT = APP + ".SET_APP_COMPAT";
    private static final String RESET_COMPAT = APP + ".RESET_ALL_APP_COMPAT";
    private static final String SWITCH_INPUT = APP + ".SWITCH_INPUT_DISPLAY";
    private static final int LIMIT = 32;

    // Main-thread receiver, one bounded snapshot; handles are random, short-lived and one-shot.
    // Weak references avoid pinning obsolete tasks, processes or display hierarchies in system_server.
    static final class Selection {
        final WeakReference<Object> task, activity, display;
        final int user, id, taskId;
        final long until = SystemClock.elapsedRealtime() + 60_000;
        Selection(Object t, Object a, Object d, int u, int i, int tid) {
            task = new WeakReference<>(t); activity = new WeakReference<>(a); display = new WeakReference<>(d);
            user = u; id = i; taskId = tid;
        }
    }

    // A separate signature-protected receiver inside ATMS, not a hook on ordinary focus calls.
    static void installFocusGuard(LoadPackageParam lp) {
        Class<?> type = XposedHelpers.findClass("com.android.server.wm.ActivityTaskManagerService", lp.classLoader);
        Method ready = XposedHelpers.findMethodExact(type, "onSystemReady");
        NativeDeskHooks.hook(ready, new XC_MethodHook() {
            boolean registered;
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (registered || p.hasThrowable()) return;
                NativeDeskHooks.safe("register external task broker", () -> {
                    Object atm = p.thisObject;
                    Context system = (Context) XposedHelpers.getObjectField(atm, "mContext");
                    IntentFilter filter = new IntentFilter(LIST); filter.addAction(FOCUS); filter.addAction(CLOSE);
                    filter.addAction(SET_WINDOWING); filter.addAction(FOCUS_DISPLAY);
                    filter.addAction(TILE_PAIR); filter.addAction(ASSIGN_SPLIT); filter.addAction(SPLIT_RATIO); filter.addAction(SPLIT_SWAP);
                    filter.addAction(EXIT_PAIR); filter.addAction(SPLIT_STATE);
                    filter.addAction(SNAPSHOT); filter.addAction(SET_COMPAT); filter.addAction(RESET_COMPAT);
                    filter.addAction(SWITCH_INPUT);
                    Object all = XposedHelpers.getStaticObjectField(UserHandle.class, "ALL");
                    XposedHelpers.callMethod(system, "registerReceiverAsUser", new TaskBroker(atm), all,
                            filter, PERMISSION, null, Context.RECEIVER_EXPORTED);
                    registered = true;
                });
            }
        });
    }

    static boolean external(Object dc, int id) {
        if (dc == null) return false;
        Object info = XposedHelpers.callMethod(dc, "getDisplayInfo");
        return XposedHelpers.getIntField(info, "displayId") == id
                && XposedHelpers.getIntField(info, "type") == 2
                && XposedHelpers.getIntField(info, "state") == Display.STATE_ON
                && (XposedHelpers.getIntField(info, "flags") & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) == Display.FLAG_PRESENTATION;
    }

    private static final class TaskBroker extends BroadcastReceiver {
        final Object atm;
        final TiledPair tiled;
        final HashMap<String,Selection> panelChoices = new HashMap<>(), dockChoices = new HashMap<>();
        final HashSet<String> compatPkgs = new HashSet<>();
        TaskBroker(Object atm) { this.atm = atm; this.tiled = new TiledPair(atm); }

        @Override public void onReceive(Context c, Intent i) {
            if (!isOrderedBroadcast()) return;
            setResult(Activity.RESULT_CANCELED, null, null);
            try {
                String act = i.getAction();
                if (!"android".equals(i.getPackage())) return;
                long age = SystemClock.elapsedRealtime() - i.getLongExtra("issued", -10_000);
                if (age < 0 || age > 3500) return;
                int user = (Integer) XposedHelpers.callMethod(this, "getSendingUserId");
                if (user < 0 || user != (Integer) XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser")) return;
                Context uc = (Context) XposedHelpers.callMethod(c, "createContextAsUser", XposedHelpers.callStaticMethod(UserHandle.class,"of",user), 0);
                android.app.KeyguardManager keyguard = uc.getSystemService(android.app.KeyguardManager.class);
                if (keyguard == null || keyguard.isDeviceLocked()) return;

                if (SET_COMPAT.equals(act)) {
                    String pkg = i.getStringExtra("pkg");
                    int mode = i.getIntExtra("mode", 0);
                    if (applyAppCompat(pkg, mode)) setResultCode(Activity.RESULT_OK);
                    return;
                }
                if (RESET_COMPAT.equals(act)) {
                    resetAllAppCompat();
                    setResultCode(Activity.RESULT_OK);
                    return;
                }

                boolean list = LIST.equals(act);
                String client=i.getStringExtra("client");
                if(client!=null && !"dock".equals(client))return;
                HashMap<String,Selection> choices=client==null?panelChoices:dockChoices;
                boolean close = CLOSE.equals(act), setWin = SET_WINDOWING.equals(act), focusDisplay = FOCUS_DISPLAY.equals(act);
                boolean tilePair = TILE_PAIR.equals(act), assignSplit = ASSIGN_SPLIT.equals(act);
                boolean splitRatio = SPLIT_RATIO.equals(act), splitSwap = SPLIT_SWAP.equals(act);
                boolean exitPair = EXIT_PAIR.equals(act), splitState = SPLIT_STATE.equals(act);
                boolean snapshot = SNAPSHOT.equals(act), switchInput = SWITCH_INPUT.equals(act);
                if (!list && !close && !setWin && !focusDisplay && !tilePair && !assignSplit && !splitRatio && !splitSwap
                        && !exitPair && !splitState && !snapshot && !switchInput && !FOCUS.equals(act)) return;

                int id = i.getIntExtra("displayId", -1);
                if (id <= Display.DEFAULT_DISPLAY || Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1) != 0) return;
                // getTasks may consult profile/permission services. Never enter those calls holding the WM lock.
                List<?> running = list ? (List<?>) XposedHelpers.callMethod(atm, "getTasks", LIMIT, false, false, id) : null;
                Object lock = XposedHelpers.getObjectField(atm, "mGlobalLock");
                if (lock == null) return;

                int snapTid = -1;
                Rect snapBounds = null;
                int detachedTid = -1;
                Bundle listOut = null;
                int pairT0 = -1, pairT1 = -1;
                String pairPkg0 = "", pairPkg1 = "";
                boolean doSplitAction = splitState || assignSplit || splitRatio || splitSwap || exitPair || tilePair;
                synchronized (lock) {
                    Object root = XposedHelpers.getObjectField(atm, "mRootWindowContainer");
                    if (user != XposedHelpers.getIntField(root, "mCurrentUser")) return;
                    Object dc = XposedHelpers.callMethod(root, "getDisplayContent", id);
                    if (!external(dc, id)) return;
                    if (focusDisplay) {
                        XposedHelpers.callMethod(atm, "focusTopTask", id);
                        setResultCode(Activity.RESULT_OK);
                        return;
                    }
                    if (switchInput) {
                        int targetDisplay = i.getIntExtra("targetDisplayId", id);
                        if (targetDisplay != Display.DEFAULT_DISPLAY && targetDisplay != id) return;
                        XposedHelpers.callMethod(atm, "focusTopTask", targetDisplay);
                        try {
                            Object wm = XposedHelpers.getObjectField(atm, "mWindowManager");
                            if (wm != null) XposedHelpers.callMethod(wm, "moveDisplayToTop", targetDisplay, "NativeDesk");
                        } catch (Throwable ignored) {}
                        Bundle b = new Bundle();
                        b.putInt("inputDisplayId", targetDisplay);
                        setResult(Activity.RESULT_OK, null, b);
                        return;
                    }
                    if (tilePair) {
                        Selection s0 = choices.get(i.getStringExtra("handle0"));
                        Selection s1 = choices.get(i.getStringExtra("handle1"));
                        if (s0 == null || s1 == null || s0.taskId == s1.taskId) return;
                        long now = SystemClock.elapsedRealtime();
                        if (s0.user != user || s0.id != id || s0.display.get() != dc || now >= s0.until
                                || s1.user != user || s1.id != id || s1.display.get() != dc || now >= s1.until) {
                            return;
                        }
                        ComponentName c0 = s0.activity.get() == null ? null : (ComponentName) XposedHelpers.getObjectField(s0.activity.get(), "mActivityComponent");
                        ComponentName c1 = s1.activity.get() == null ? null : (ComponentName) XposedHelpers.getObjectField(s1.activity.get(), "mActivityComponent");
                        if (c0 == null || c1 == null) return;
                        pairT0 = s0.taskId; pairPkg0 = c0.getPackageName();
                        pairT1 = s1.taskId; pairPkg1 = c1.getPackageName();
                    } else if (!doSplitAction) {
                        int attached = XposedHelpers.getStaticIntField(root.getClass(), "MATCH_ATTACHED_TASK_ONLY");
                        if (list) {
                            choices.clear();
                            Object topActivity = topRunning(dc);
                            int focusedIndex = -1;
                            ArrayList<String> handles = new ArrayList<>(), packages = new ArrayList<>();
                            ArrayList<Integer> windowModes = new ArrayList<>(), taskIds = new ArrayList<>();
                            for (Object row : running) {
                                if (handles.size() >= LIMIT) break;
                                if (XposedHelpers.getIntField(row,"userId") != user || XposedHelpers.getIntField(row,"displayId") != id) continue;
                                int tid = XposedHelpers.getIntField(row,"taskId");
                                Object t = XposedHelpers.callMethod(root,"anyTaskForId",tid,attached);
                                Object a = liveActivity(t,dc,user);
                                if (a == null) continue;
                                ComponentName component = (ComponentName) XposedHelpers.getObjectField(a,"mActivityComponent");
                                if (component == null || APP.equals(component.getPackageName())) continue;
                                if (focusedIndex < 0 && topActivity != null && (topActivity == a || XposedHelpers.callMethod(topActivity, "getTask") == t)) {
                                    focusedIndex = handles.size();
                                }
                                int winMode = 0;
                                try { winMode = (Integer) XposedHelpers.callMethod(t, "getWindowingMode"); } catch (Throwable ignored) {}
                                String h = UUID.randomUUID().toString();
                                choices.put(h,new Selection(t,a,dc,user,id,tid));
                                handles.add(h); packages.add(component.getPackageName()); windowModes.add(winMode); taskIds.add(tid);
                            }
                            listOut = new Bundle(); listOut.putStringArrayList("handles",handles); listOut.putStringArrayList("packages",packages);
                            listOut.putIntegerArrayList("windowModes", windowModes); listOut.putIntegerArrayList("taskIds", taskIds);
                            listOut.putInt("focusedIndex", focusedIndex);
                        } else if (snapshot) {
                            Selection choice = choices.get(i.getStringExtra("handle"));
                            if (choice == null || choice.user != user || choice.id != id || choice.display.get() != dc
                                    || SystemClock.elapsedRealtime() >= choice.until) return;
                            Object t = XposedHelpers.callMethod(root,"anyTaskForId",choice.taskId,attached);
                            if (t == null || choice.task.get() != t) return;
                            Object a = liveActivity(t,dc,user);
                            if (a == null || choice.activity.get() != a) return;
                            snapTid = choice.taskId;
                            try { snapBounds = new Rect((Rect) XposedHelpers.callMethod(t, "getBounds")); } catch (Throwable ignored) {}
                        } else {
                            Selection choice = choices.remove(i.getStringExtra("handle"));
                            if (choice == null || choice.user != user || choice.id != id || choice.display.get() != dc
                                    || SystemClock.elapsedRealtime() >= choice.until) return;
                            Object t = XposedHelpers.callMethod(root,"anyTaskForId",choice.taskId,attached);
                            if (t == null || choice.task.get() != t) return;
                            Object a = liveActivity(t,dc,user);
                            if (a == null || choice.activity.get() != a) return;
                            if (close) {
                                if (closeSelected(root, attached, choice.taskId, t, dc, user)) {
                                    detachedTid = choice.taskId;
                                    setResultCode(Activity.RESULT_OK);
                                }
                            } else if (setWin) {
                                int mode = i.getIntExtra("windowingMode", 1);
                                if ((mode == 1 || mode == 5) && setTaskWindowing(choice.taskId, t, a, dc, mode)) {
                                    detachedTid = choice.taskId;
                                    setResultCode(Activity.RESULT_OK);
                                }
                            } else {
                                if (!Boolean.TRUE.equals(XposedHelpers.callMethod(t,"isTopActivityFocusable"))) return;
                                // Reentrant under the same global task/display lock. No launch, reparent, recents or fallback.
                                XposedHelpers.callMethod(atm,"setFocusedTask",choice.taskId,a);
                                // Acknowledges the scoped request, not completion of an asynchronous transition.
                                setResultCode(Activity.RESULT_OK);
                            }
                        }
                    }
                }
                if (detachedTid > 0) {
                    tiled.detachTask(id, user, detachedTid);
                }
                if (list && listOut != null) {
                    listOut.putBundle("splitState", tiled.stateBundle(user, id));
                    setResult(Activity.RESULT_OK, null, listOut);
                } else if (splitState) {
                    setResult(Activity.RESULT_OK, null, tiled.stateBundle(user, id));
                } else if (tilePair) {
                    if (tiled.tilePair(id, user, pairT0, pairPkg0, pairT1, pairPkg1, i.getIntExtra("ratioPct", 50))) {
                        setResult(Activity.RESULT_OK, null, tiled.stateBundle(user, id));
                    }
                } else if (assignSplit) {
                    int slot = i.getIntExtra("slot", -1);
                    String pkg = i.getStringExtra("pkg");
                    String cls = i.getStringExtra("cls");
                    int tid = i.getIntExtra("taskId", -1);
                    int ratioPct = i.getIntExtra("ratioPct", 50);
                    if (tiled.assignSlot(uc, id, user, slot, tid, pkg, cls, ratioPct)) {
                        setResult(Activity.RESULT_OK, null, tiled.stateBundle(user, id));
                    }
                } else if (splitRatio) {
                    if (tiled.updateRatio(id, user, i.getIntExtra("ratioPct", 50))) {
                        setResult(Activity.RESULT_OK, null, tiled.stateBundle(user, id));
                    }
                } else if (splitSwap) {
                    if (tiled.swap(id, user)) {
                        setResult(Activity.RESULT_OK, null, tiled.stateBundle(user, id));
                    }
                } else if (exitPair) {
                    if (tiled.exit(id, user)) {
                        setResult(Activity.RESULT_OK, null, tiled.stateBundle(user, id));
                    }
                } else if (snapshot && snapTid > 0) {
                    Bundle snapOut = captureTaskSnapshot(atm, snapTid, snapBounds);
                    if (snapOut != null) setResult(Activity.RESULT_OK, null, snapOut);
                }
            } catch (Throwable unsupportedRom) { /* Missing permissions, fields or methods: no alternative task action. */ }
        }
        // Called only while holding mGlobalLock, after revalidating the one-shot LIST selection.
        private boolean closeSelected(Object root, int attached, int tid, Object t, Object dc, int user) throws Exception {
            Object lockTasks = XposedHelpers.callMethod(atm, "getLockTaskController");
            if (!Boolean.FALSE.equals(XposedHelpers.callMethod(lockTasks, "isTaskLocked", t))
                    || XposedHelpers.getBooleanField(t, "mInRemoveTask")
                    || XposedHelpers.getBooleanField(t, "mKillProcessesOnDestroyed")) return false;
            // Removing a task finishes its entire activity stack, not just the selected top activity.
            java.util.function.Predicate<Object> outOfScope = r -> XposedHelpers.getIntField(r, "mUserId") != user
                    || XposedHelpers.callMethod(r, "getTask") != t || XposedHelpers.callMethod(r, "getDisplayContent") != dc;
            if (XposedHelpers.callMethod(t, "getActivity", outOfScope) != null) return false;

            ClassLoader loader = atm.getClass().getClassLoader();
            Class<?> supervisorType = XposedHelpers.findClass("com.android.server.wm.ActivityTaskSupervisor", loader);
            Class<?> taskType = XposedHelpers.findClass("com.android.server.wm.Task", loader);
            Method remove = XposedHelpers.findMethodExact(supervisorType, "removeTask", taskType, boolean.class, boolean.class, String.class);
            if (remove.getReturnType() != void.class) return false;
            Object supervisor = XposedHelpers.getObjectField(atm, "mTaskSupervisor");
            // myron services.jar: killProcess=false, removeFromRecents=true (only this Task).
            remove.invoke(supervisor, t, false, true, "NativeDesk-close-external-task");
            // A deferred transition is not proof of removal. Never issue another mutation to finish it.
            return XposedHelpers.callMethod(root, "anyTaskForId", tid, attached) == null
                    && XposedHelpers.callMethod(t, "getParent") == null;
        }

        private static Object topRunning(Object dc) {
            try {
                Object a = XposedHelpers.callMethod(dc, "topRunningActivity");
                if (a != null) return a;
            } catch (Throwable ignored) {}
            try { return XposedHelpers.getObjectField(dc, "mFocusedApp"); }
            catch (Throwable ignored) { return null; }
        }
        private boolean setTaskWindowing(int tid, Object t, Object a, Object dc, int mode) {
            try {
                Object targetTask = XposedHelpers.callMethod(t, "getRootTask");
                if (targetTask == null) targetTask = t;
                if (mode == 5) {
                    Rect bounds = (Rect) XposedHelpers.callMethod(dc, "getBounds");
                    int sw = Math.max(600, bounds.width());
                    int sh = Math.max(600, bounds.height());
                    boolean port = sh > sw;
                    int w = Math.max(540, Math.min(sw - 120, Math.round(sw * (port ? 0.78f : 0.48f))));
                    int h = Math.max(500, Math.min(sh - 120, Math.round(sh * (port ? 0.62f : 0.82f))));
                    int left = bounds.left + (sw - w) / 2;
                    int top = bounds.top + Math.max(24, (sh - h) / 2 - 16);
                    Rect freeRect = new Rect(left, top, left + w, top + h);
                    XposedHelpers.callMethod(targetTask, "setWindowingMode", 5);
                    try { XposedHelpers.callMethod(targetTask, "setBounds", freeRect); }
                    catch (Throwable fallback) { XposedHelpers.callMethod(atm, "resizeTask", tid, freeRect, 0); }
                } else {
                    try { XposedHelpers.callMethod(targetTask, "setAlwaysOnTop", false); } catch (Throwable ignored) {}
                    XposedHelpers.callMethod(targetTask, "setWindowingMode", 1);
                    try { XposedHelpers.callMethod(targetTask, "setBounds", new Rect()); }
                    catch (Throwable ignored) {
                        try { XposedHelpers.callMethod(targetTask, "setBounds", (Object) null); } catch (Throwable ignored2) {}
                    }
                }
                if (Boolean.TRUE.equals(XposedHelpers.callMethod(t, "isTopActivityFocusable"))) {
                    XposedHelpers.callMethod(atm, "setFocusedTask", tid, a);
                }
                return Integer.valueOf(mode).equals(XposedHelpers.callMethod(targetTask, "getWindowingMode"));
            } catch (Throwable unavailable) { return false; }
        }
        static Object liveActivity(Object t, Object dc, int user) {
            return DesktopQuery.liveActivity(t, dc, user);
        }

        private boolean applyAppCompat(String pkg, int mode) {
            if (pkg == null || pkg.isEmpty() || APP.equals(pkg) || "android".equals(pkg)
                    || "com.android.systemui".equals(pkg) || "com.android.settings".equals(pkg)
                    || "com.miui.home".equals(pkg) || "com.miui.securitycenter".equals(pkg)) return false;
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                IBinder binder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "platform_compat");
                if (binder == null) return false;
                Class<?> stub = Class.forName("com.android.internal.compat.IPlatformCompat$Stub");
                Object compat = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
                if (compat == null) return false;
                if (mode == 0 || mode == 3) {
                    compatPkgs.remove(pkg);
                    compat.getClass().getMethod("clearOverrides", String.class).invoke(compat, pkg);
                    return true;
                }
                long[] enableIds = mode == 1
                        ? new long[]{254631730L, 310816437L, 265464455L, 263259275L, 208648326L, 174042936L}
                        : new long[]{265452344L, 236283604L};
                long[] disableIds = mode == 1
                        ? new long[]{265452344L, 236283604L}
                        : new long[]{254631730L, 310816437L, 265464455L};
                Class<?> ovCls = Class.forName("android.app.compat.PackageOverride");
                Class<?> builderCls = Class.forName("android.app.compat.PackageOverride$Builder");
                HashMap<Long, Object> map = new HashMap<>();
                for (long cid : enableIds) {
                    Object b = builderCls.getConstructor().newInstance();
                    builderCls.getMethod("setEnabled", boolean.class).invoke(b, true);
                    map.put(cid, builderCls.getMethod("build").invoke(b));
                }
                for (long cid : disableIds) {
                    Object b = builderCls.getConstructor().newInstance();
                    builderCls.getMethod("setEnabled", boolean.class).invoke(b, false);
                    map.put(cid, builderCls.getMethod("build").invoke(b));
                }
                Class<?> cfgCls = Class.forName("com.android.internal.compat.CompatibilityOverrideConfig");
                Object cfg = cfgCls.getConstructor(Map.class).newInstance(map);
                try {
                    compat.getClass().getMethod("putOverridesOnReleaseBuilds", cfgCls, String.class).invoke(compat, cfg, pkg);
                } catch (Throwable fallback) {
                    compat.getClass().getMethod("setOverridesForTest", cfgCls, String.class).invoke(compat, cfg, pkg);
                }
                compatPkgs.add(pkg);
                return true;
            } catch (Throwable unavailable) { return false; }
        }

        private void resetAllAppCompat() {
            if (compatPkgs.isEmpty()) return;
            ArrayList<String> list = new ArrayList<>(compatPkgs);
            compatPkgs.clear();
            for (String pkg : list) applyAppCompat(pkg, 0);
        }

        private static Bundle captureTaskSnapshot(Object atm, int tid, Rect bounds) {
            HardwareBuffer hb = null;
            Bitmap hwBmp = null, swBmp = null;
            try {
                Object mgr = null;
                try { mgr = atm.getClass().getMethod("getTaskSnapshotManager").invoke(atm); } catch (Throwable ignored) {}
                Object snap = invokeSnapshot(mgr != null ? mgr : atm, tid);
                if (snap == null && mgr != null) snap = invokeSnapshot(atm, tid);
                if (snap == null) return null;
                hb = (HardwareBuffer) snap.getClass().getMethod("getHardwareBuffer").invoke(snap);
                if (hb == null || hb.isClosed() || hb.getWidth() <= 0 || hb.getHeight() <= 0) return null;
                ColorSpace cs = null;
                try { cs = (ColorSpace) snap.getClass().getMethod("getColorSpace").invoke(snap); } catch (Throwable ignored) {}
                hwBmp = Bitmap.wrapHardwareBuffer(hb, cs != null ? cs : ColorSpace.get(ColorSpace.Named.SRGB));
                if (hwBmp == null) return null;
                swBmp = hwBmp.copy(Bitmap.Config.ARGB_8888, false);
                if (swBmp == null) return null;
                int w = swBmp.getWidth(), h = swBmp.getHeight();
                if (Math.max(w, h) > 480) {
                    float sc = 480f / Math.max(w, h);
                    Bitmap scaled = Bitmap.createScaledBitmap(swBmp, Math.max(1, Math.round(w * sc)), Math.max(1, Math.round(h * sc)), true);
                    if (scaled != swBmp) { swBmp.recycle(); swBmp = scaled; }
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream(24576);
                swBmp.compress(Bitmap.CompressFormat.JPEG, 75, baos);
                Bundle out = new Bundle();
                out.putByteArray("jpeg", baos.toByteArray());
                if (bounds != null) {
                    out.putInt("left", bounds.left); out.putInt("top", bounds.top);
                    out.putInt("right", bounds.right); out.putInt("bottom", bounds.bottom);
                }
                return out;
            } catch (Throwable unavailable) {
                return null;
            } finally {
                if (swBmp != null && !swBmp.isRecycled()) try { swBmp.recycle(); } catch (Throwable ignored) {}
                if (hwBmp != null && !hwBmp.isRecycled()) try { hwBmp.recycle(); } catch (Throwable ignored) {}
                if (hb != null && !hb.isClosed()) try { hb.close(); } catch (Throwable ignored) {}
            }
        }

        private static Object invokeSnapshot(Object target, int tid) {
            if (target == null) return null;
            for (Method m : target.getClass().getMethods()) {
                if (!"getTaskSnapshot".equals(m.getName())) continue;
                Class<?>[] pt = m.getParameterTypes();
                try {
                    if (pt.length == 3 && pt[0] == int.class && pt[1] == long.class && pt[2] == int.class) {
                        Object s = m.invoke(target, tid, 0L, 3);
                        if (s != null) return s;
                    } else if (pt.length == 2 && pt[0] == int.class && pt[1] == boolean.class) {
                        Object s = m.invoke(target, tid, true);
                        if (s != null) return s;
                    } else if (pt.length == 3 && pt[0] == int.class && pt[1] == boolean.class && pt[2] == boolean.class) {
                        Object s = m.invoke(target, tid, true, false);
                        if (s != null) return s;
                    }
                } catch (Throwable ignored) {}
            }
            return null;
        }
    }

    static Object liveActivity(Object t, Object dc, int user) {
        if (t == null || XposedHelpers.getIntField(t,"mUserId") != user || XposedHelpers.callMethod(t,"getDisplayContent") != dc
                || !Boolean.TRUE.equals(XposedHelpers.callMethod(t,"isLeafTask")) || !Integer.valueOf(1).equals(XposedHelpers.callMethod(t,"getActivityType"))) return null;
        Object a = XposedHelpers.callMethod(t,"topRunningActivityLocked");
        return a != null && XposedHelpers.getIntField(a,"mUserId") == user && Boolean.TRUE.equals(XposedHelpers.callMethod(a,"attachedToProcess")) ? a : null;
    }

    private static boolean physicalMonitor(Display d) {
        return d!=null && d.isValid() && d.getDisplayId()>0 && (Integer)XposedHelpers.callMethod(d,"getType")==2
                && (d.getFlags() & Display.FLAG_PRIVATE)==0 && XposedHelpers.callMethod(d,"getUniqueId") instanceof String uid && uid.startsWith("local:");
    }
    static boolean isActiveExternalMonitor(Display d) {
        return physicalMonitor(d) && d.getState() == Display.STATE_ON && (d.getFlags() & Display.FLAG_PRESENTATION) != 0;
    }
    // In mirror/pending mode the ROM can omit the output from CATEGORY_PRESENTATION.
    // Enumerate public physical connectors only, never iterate disconnected preference records.
    private static Bundle monitorList(Context uc, DisplayManager dm) {
        Display[] displays;
        try { displays=dm.getDisplays((String)XposedHelpers.getStaticObjectField(DisplayManager.class,"DISPLAY_CATEGORY_ALL_INCLUDING_DISABLED")); }
        catch(Throwable noHiddenCategory){displays=dm.getDisplays();}
        ArrayList<Integer> ids=new ArrayList<>(), prefs=new ArrayList<>(), states=new ArrayList<>();
        ArrayList<String> keys=new ArrayList<>(), names=new ArrayList<>();
        for(Display d:displays){
            if(!physicalMonitor(d))continue;
            String uid=(String)XposedHelpers.callMethod(d,"getUniqueId"); if(keys.contains(uid))continue;
            int pref=(Integer)XposedHelpers.callMethod(dm,"getExternalDisplayConnectionPreference",uid);
            if(pref<0||pref>2)continue;
            ids.add(d.getDisplayId());keys.add(uid);names.add(d.getName());prefs.add(pref);states.add(d.getState());
        }
        int mirrorSetting = Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1);
        Bundle b=new Bundle(); b.putIntArray("displayIds",ids.stream().mapToInt(Integer::intValue).toArray());
        b.putIntArray("preferences",prefs.stream().mapToInt(Integer::intValue).toArray());
        b.putIntArray("states",states.stream().mapToInt(Integer::intValue).toArray());
        b.putInt("mirrorSetting",mirrorSetting);
        b.putStringArray("names",names.toArray(new String[0])); b.putStringArray("uniqueIds",keys.toArray(new String[0]));return b;
    }

    static void install(LoadPackageParam lp) throws RuntimeException {
        String name = lp.appInfo == null ? null : lp.appInfo.className;
        if (name == null) name = "com.android.systemui.SystemUIApplication";
        Class<?> cls = XposedHelpers.findClassIfExists(name, lp.classLoader);
        if (cls == null) { NativeDeskHooks.log("SystemUI Application missing: " + name); return; }
        Method onCreate;
        try { onCreate = cls.getMethod("onCreate"); } catch (NoSuchMethodException absent) { NativeDeskHooks.log("SystemUI lifecycle missing: " + name); return; }
        final Class<?> appType = cls;
        NativeDeskHooks.hook(onCreate, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || !appType.isInstance(p.thisObject)) return;
                NativeDeskHooks.safe("register desktop query", () -> {
                    Context ui = (Context)p.thisObject;
                    BroadcastReceiver receiver = new BroadcastReceiver() {
                        @Override public void onReceive(Context c, Intent i) {
                            if (!isOrderedBroadcast()) return;
                            setResultCode(Activity.RESULT_CANCELED);
                            try {
                                if (i == null || !UI.equals(i.getPackage())) return;
                                boolean query = (APP + ".QUERY_MONITOR").equals(i.getAction());
                                boolean reset = (APP + ".RESET_MONITOR").equals(i.getAction());
                                boolean setMode = (APP + ".SET_MONITOR_MODE").equals(i.getAction());
                                boolean back = BACK.equals(i.getAction());
                                boolean list = (APP+".LIST_MODE_MONITORS").equals(i.getAction());
                                if (!list && !query && !reset && !setMode && !back && !ACTION.equals(i.getAction())) return;
                                int id = i.getIntExtra("displayId", -1);
                                if (!list && id <= 0) return;
                                int current = (Integer)XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser");
                                int sender = (Integer)XposedHelpers.callMethod(this, "getSendingUserId");
                                if (current != sender) return;
                                Object user = XposedHelpers.callStaticMethod(UserHandle.class, "of", current);
                                Context uc = (Context)XposedHelpers.callMethod(c, "createContextAsUser", user, 0);
                                DisplayManager dm = uc.getSystemService(DisplayManager.class);
                                if(dm==null)return;
                                if(list || reset || setMode){
                                    long age=SystemClock.elapsedRealtime()-i.getLongExtra("issued",-10000);
                                    android.app.KeyguardManager kg=uc.getSystemService(android.app.KeyguardManager.class);
                                    if(age<0 || age>5000 || kg==null || kg.isDeviceLocked() || kg.isKeyguardLocked())return;
                                }
                                if(list){setResult(Activity.RESULT_OK,null,monitorList(uc, dm));return;}
                                Display d=dm.getDisplay(id);
                                if(!physicalMonitor(d) || d.getDisplayId()!=id) return;
                                if(!query && !reset && !setMode && (d.getFlags() & Display.FLAG_PRESENTATION)==0)return;
                                if (query || reset || setMode) {
                                    String uid=(String)XposedHelpers.callMethod(d,"getUniqueId");
                                    if(uid==null || uid.isEmpty()) return;
                                    int pref=(Integer)XposedHelpers.callMethod(dm,"getExternalDisplayConnectionPreference",uid);
                                    if (pref<0 || pref>2) return;
                                    if (reset) {
                                        if (!uid.equals(i.getStringExtra("uniqueId"))) return;
                                        if (pref!=0) XposedHelpers.callMethod(dm,"setExternalDisplayConnectionPreference",uid,0);
                                        pref=(Integer)XposedHelpers.callMethod(dm,"getExternalDisplayConnectionPreference",uid);
                                        if (pref!=0) return;
                                    } else if (setMode) {
                                        if (!uid.equals(i.getStringExtra("uniqueId"))) return;
                                        int mode = i.getIntExtra("mode", -1);
                                        if (mode < 0 || mode > 2) return;
                                        boolean remember = i.getBooleanExtra("remember", true);
                                        int targetPref = (mode == 0 || !remember) ? 0 : mode;
                                        XposedHelpers.callMethod(dm, "setExternalDisplayConnectionPreference", uid, targetPref);
                                        pref = (Integer)XposedHelpers.callMethod(dm, "getExternalDisplayConnectionPreference", uid);
                                        if (pref != targetPref) return;
                                        if (mode == 1) {
                                            Settings.Secure.putInt(uc.getContentResolver(), "mirror_built_in_display", 0);
                                            try { XposedHelpers.callMethod(dm, "enableConnectedDisplay", id); } catch (Throwable ignored) {}
                                            new Handler(Looper.getMainLooper()).postDelayed(() -> NativeDeskHooks.safe("mode desktop launch", () -> {
                                                if ((Integer) XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser") != current) return;
                                                if (Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1) != 0) return;
                                                Display cur = dm.getDisplay(id);
                                                if (!isActiveExternalMonitor(cur)) return;
                                                Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_SECONDARY_HOME)
                                                        .setClassName(APP, APP + ".DesktopActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                                ActivityOptions opts = ActivityOptions.makeBasic();
                                                opts.setLaunchDisplayId(id);
                                                XposedHelpers.callMethod(uc, "startActivityAsUser", home, opts.toBundle(), user);
                                            }), 600L);
                                        } else if (mode == 2) {
                                            Settings.Secure.putInt(uc.getContentResolver(), "mirror_built_in_display", 1);
                                            try { XposedHelpers.callMethod(dm, "enableConnectedDisplay", id); } catch (Throwable ignored) {}
                                        }
                                        android.os.Bundle extras = new android.os.Bundle();
                                        extras.putString("uniqueId", uid);
                                        extras.putInt("preference", pref);
                                        extras.putInt("mirror", Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1));
                                        setResult(Activity.RESULT_OK, Integer.toString(pref), extras);
                                        return;
                                    }
                                    android.os.Bundle extras=new android.os.Bundle(); extras.putString("uniqueId",uid);
                                    setResult(Activity.RESULT_OK,Integer.toString(pref),extras); return;
                                }
                                if (d.getState() != Display.STATE_ON || Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1) != 0) return;
                                if (!back || sendBack(uc, id)) setResultCode(Activity.RESULT_OK);
                            } catch (Throwable unavailable) { /* fail closed */ }
                        }
                    };
                    // SystemUI commonly runs as user 0 even for a secondary foreground user.
                    Object all = XposedHelpers.getStaticObjectField(UserHandle.class, "ALL");
                    IntentFilter filter=new IntentFilter(ACTION);
                    filter.addAction(APP+".QUERY_MONITOR"); filter.addAction(APP+".RESET_MONITOR"); filter.addAction(APP+".SET_MONITOR_MODE"); filter.addAction(APP+".LIST_MODE_MONITORS");
                    filter.addAction(BACK);
                    XposedHelpers.callMethod(ui, "registerReceiverAsUser", receiver, all, filter,
                            PERMISSION, null, Context.RECEIVER_EXPORTED);
                    NativeDeskHooks.log("desktop query receiver registered");
                    NativeDeskHooks.safe("external input receiver", () -> ExternalInput.register(ui));
                    NativeDeskHooks.safe("system bridge receiver", () -> SystemBridge.register(ui));
                });
            }
        });
    }
}
