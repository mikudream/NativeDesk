package io.mikudream.nativedesk.hooks;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import java.util.HashMap;
import de.robv.android.xposed.XposedHelpers;
import static de.robv.android.xposed.XposedHelpers.callMethod;
import static de.robv.android.xposed.XposedHelpers.getIntField;
import static de.robv.android.xposed.XposedHelpers.getObjectField;

/** Private WM broker, not a hook on general resize or focus. All Session operations require mGlobalLock. */
final class TiledPair {
    private static final int FULL = 1, FREE = 5;
    private final Object atm;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HashMap<Integer, Session> sessions = new HashMap<>();
    TiledPair(Object atm) { this.atm = atm; }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Unsupported external task state");
    }
    private static Rect copy(Rect r) { return r == null ? null : new Rect(r); }
    private static Rect bounds(Object task,String getter) { return copy((Rect)callMethod(task,getter)); }
    private static int mode(Object task) { return (Integer)callMethod(task,"getWindowingMode"); }
    private static boolean flag(Object task,String method) { return Boolean.TRUE.equals(callMethod(task,method)); }

    // Weak selections mean forgotten/unplugged displays do not pin WMS trees. There is one pair per display.
    private static final class Slot {
        final DesktopQuery.Selection s;
        final Rect original, lastNonFullscreen;
        final int overrideMode;
        boolean dirty, enteredFreeform;
        Rect desired;
        Slot(DesktopQuery.Selection s) {
            this.s = s;
            Object t = s.task.get();
            require(t != null && flag(t,"isRootTask") && flag(t,"isLeafTask") && flag(t,"isResizeable")
                    && mode(t) == FULL && callMethod(t,"getParent") == callMethod(t,"getTaskDisplayArea"));
            // Reject force-resize/PiP-only tasks even when framework-wide resize policy is enabled.
            Class<?> ai = android.content.pm.ActivityInfo.class;
            require(Boolean.TRUE.equals(XposedHelpers.callStaticMethod(ai,"isResizeableMode",getIntField(t,"mResizeMode"))));
            overrideMode = (Integer)callMethod(t,"getRequestedOverrideWindowingMode");
            require(overrideMode == 0 || overrideMode == FULL);
            original = bounds(t,"getRequestedOverrideBounds");
            lastNonFullscreen = copy((Rect)getObjectField(t,"mLastNonFullscreenBounds"));
        }
    }

    private static final class Session {
        final Slot[] slots;
        final int user,id,attached;
        final Rect display;
        boolean pending = true;
        Session(Object root,Object dc,DesktopQuery.Selection l,DesktopQuery.Selection r) {
            slots = new Slot[]{new Slot(l),new Slot(r)};
            user = l.user; id = l.id;
            attached = XposedHelpers.getStaticIntField(root.getClass(),"MATCH_ATTACHED_TASK_ONLY");
            display = displayRect(dc);
            require(display.width() >= 2 && display.height() > 0);
        }
        static Rect displayRect(Object dc) {
            Object info = callMethod(dc,"getDisplayInfo");
            return new Rect(0,0,getIntField(info,"logicalWidth"),getIntField(info,"logicalHeight"));
        }
        boolean scope(Object root,Object dc) {
            return dc != null && dc == slots[0].s.display.get() && dc == callMethod(root,"getDisplayContent",id)
                    && getIntField(root,"mCurrentUser") == user && DesktopQuery.external(dc,id);
        }
        Object attachedTask(Object root,Object dc,Slot slot) {
            Object t = slot.s.task.get();
            if (t == null || callMethod(root,"anyTaskForId",slot.s.taskId,attached) != t
                    || callMethod(t,"getDisplayContent") != dc || getIntField(t,"mUserId") != user
                    || !Integer.valueOf(1).equals(callMethod(t,"getActivityType"))
                    || !flag(t,"isRootTask") || !flag(t,"isLeafTask")) return null;
            return t;
        }
        Object live(Object root,Object dc,Slot slot) {
            require(scope(root,dc) && display.equals(displayRect(dc)));
            Object t = attachedTask(root,dc,slot);
            Object a = DesktopQuery.liveActivity(t,dc,user);
            require(t != null && a != null && a == slot.s.activity.get() && flag(t,"isTopActivityFocusable"));
            return t;
        }
    }

    boolean active(Object root,Object dc,int user,int id) {
        // Discard dead display leases by object identity, not by numeric id alone. No task writes.
        sessions.entrySet().removeIf(e -> {
            Object old = e.getValue().slots[0].s.display.get();
            return old == null || old != callMethod(root,"getDisplayContent",e.getKey());
        });
        Session p = sessions.get(id);
        if (p == null) return false;
        // Same integer id is NOT sufficient when a display is removed/re-added.
        if (dc != p.slots[0].s.display.get()) { sessions.remove(id); return false; }
        if (p.user != user) return false;
        if (!p.pending && p.attachedTask(root,dc,p.slots[0]) == null && p.attachedTask(root,dc,p.slots[1]) == null) {
            sessions.remove(id); return false;
        }
        return true;
    }
    void logPreflightFailure() {
        handler.post(() -> NativeDeskHooks.log("tile refused at preflight; no window writes"));
    }

    boolean exit(Object root,Object dc,int user,int id) {
        if (!active(root,dc,user,id)) return false;
        Session p = sessions.get(id);
        if (p.pending) return false;
        boolean restored = restore(root,dc,p);
        if (!restored) handler.post(() -> report("exit",false));
        return restored;
    }

    void begin(BroadcastReceiver receiver, Context userContext,Object root,Object dc,Object lock,
               DesktopQuery.Selection l,DesktopQuery.Selection r) {
        if (active(root,dc,l.user,l.id) || sessions.containsKey(l.id)) return;
        Object oem = getObjectField(atm,"mMiuiFreeFormManagerService");
        require(oem != null && "com.android.server.wm.MiuiFreeFormManagerService".equals(oem.getClass().getName()));
        XposedHelpers.findMethodExact(oem.getClass(),"getMiuiFreeFormActivityStackForMiuiFB",int.class);
        // myron: DisplayContent.ensureActivitiesVisible(ActivityRecord, boolean). Resolve the
        // exact signature before writes: a bare null in XposedHelpers.callMethod picks the
        // overload taking a null Class<?>[] instead of passing a null ActivityRecord.
        Class<?> activityRecord = XposedHelpers.findClass("com.android.server.wm.ActivityRecord", dc.getClass().getClassLoader());
        java.lang.reflect.Method ensureVisible = XposedHelpers.findMethodExact(dc.getClass(),"ensureActivitiesVisible",activityRecord,boolean.class);
        Session p = new Session(root,dc,l,r); // both original snapshots before either mode write
        BroadcastReceiver.PendingResult result = receiver.goAsync();
        sessions.put(l.id,p);
        long deadline = SystemClock.uptimeMillis() + 3000;
        Runnable check = new Runnable() {
            boolean positioned;
            String phase="position";
            @Override public void run() {
                boolean ok = false;
                try {
                    // Keyguard/settings can cross binder; never ask them from inside the WM lock.
                    KeyguardManager kg = userContext.getSystemService(KeyguardManager.class);
                    require(kg != null && !kg.isDeviceLocked() && Settings.Secure.getInt(userContext.getContentResolver(),"mirror_built_in_display",-1) == 0);
                    synchronized (lock) {
                        require(sessions.get(p.id) == p && SystemClock.uptimeMillis() < deadline);
                        Rect[] targets = new Rect[2];
                        for (int j=0;j<2;j++) {
                            Slot slot = p.slots[j]; Object t = p.live(root,dc,slot);
                            require(mode(t) == FREE);
                            // myron miui-services.jar: ConcurrentHashMap lookup and a stack-local float getter.
                            // getFreeformScale(id) alone returns 1 when no stack exists, which is not evidence.
                            Object stack = callMethod(oem,"getMiuiFreeFormActivityStackForMiuiFB",slot.s.taskId);
                            if (stack == null && !positioned) { require(handler.postDelayed(this,80)); return; }
                            require(stack != null && getObjectField(stack,"mTask") == t && flag(stack,"isInFreeFormMode"));
                            float scale = (Float)callMethod(stack,"getFreeFormScale");
                            int half = p.display.width()/2, x = j == 0 ? 0 : half;
                            int width = TileGeometry.logicalExtent(j == 0 ? half : p.display.width()-half,scale);
                            int height = TileGeometry.logicalExtent(p.display.height(),scale);
                            targets[j] = new Rect(x,0,Math.addExact(x,width),height);
                        }
                        if (!positioned) {
                            for (int j=0;j<2;j++) {
                                Slot slot = p.slots[j]; Object t = p.live(root,dc,slot);
                                slot.desired = targets[j];
                                callMethod(t,"setBounds",new Class<?>[]{Rect.class},new Rect(slot.desired));
                                // Raise only this root within its own external TDA, not its display/parents.
                                Object area = callMethod(t,"getTaskDisplayArea");
                                require(area != null && callMethod(t,"getParent") == area && callMethod(area,"getDisplayContent") == dc);
                                callMethod(area,"positionChildAt",Integer.MAX_VALUE,t,false);
                                // A TDA reorder alone leaves a formerly covered activity stopped on HyperOS.
                                // Resume each validated existing external root while it is the top one.
                                phase="resume slot " + j;
                                callMethod(t,"resumeTopActivityUncheckedLocked");
                            }
                            phase="recompute external visibility";
                            ensureVisible.invoke(dc,new Object[]{null,Boolean.TRUE});
                            positioned = true; phase="await visibility"; require(handler.postDelayed(this,200)); return;
                        }
                        for (int j=0;j<2;j++) {
                            Slot slot = p.slots[j]; Object t = p.live(root,dc,slot);
                            phase="bounds slot " + j;
                            require(slot.desired.equals(targets[j]) && slot.desired.equals(bounds(t,"getBounds"))
                                    && slot.desired.equals(bounds(t,"getRequestedOverrideBounds")));
                            phase="visibility slot " + j;
                            if (!flag(t,"isVisibleRequested") || !flag(slot.s.activity.get(),"isVisibleRequested")) {
                                // Reconcile only this DisplayContent. Never force a visibility flag or
                                // declare success for an occluded task. Bound retries before rollback.
                                ensureVisible.invoke(dc,new Object[]{null,Boolean.TRUE});
                                require(handler.postDelayed(this,160)); return;
                            }
                        }
                        p.pending = false; ok = true;
                    }
                } catch (Throwable rejected) {
                    boolean restored;
                    synchronized (lock) { p.pending = false; restored = restore(root,dc,p); }
                    report(phase + " (" + rejected.getClass().getSimpleName() + ")",restored);
                } finally {
                    if (!p.pending) finish(result,ok);
                }
            }
        };
        try {
            for (Slot slot:p.slots) {
                Object t = p.live(root,dc,slot); require(mode(t) == FULL);
                slot.dirty = true;
                callMethod(t,"setWindowingMode",FREE);
                require(mode(t) == FREE);
                slot.enteredFreeform = true;
            }
            require(handler.postDelayed(check,80));
        } catch (Throwable rejected) {
            p.pending = false;
            try { boolean restored = restore(root,dc,p); handler.post(() -> report("start",restored)); }
            finally { handler.post(() -> finish(result,false)); }
        }
    }

    private static void report(String phase,boolean restored) {
        NativeDeskHooks.log("tile refused at " + phase + "; rollback " + (restored ? "verified" : "not verified"));
    }

    private static void finish(BroadcastReceiver.PendingResult result,boolean success) {
        try { result.setResultCode(success ? Activity.RESULT_OK : Activity.RESULT_CANCELED); }
        finally { result.finish(); }
    }

    // Reverse order, independently re-resolve each slot immediately before undo. Never search recents,
    // move displays, or act on a task now on the phone. Keep failed in-scope slots for explicit EXIT retry.
    private boolean restore(Object root,Object dc,Session p) {
        boolean all = true;
        for (int j=1;j>=0;j--) {
            Slot slot = p.slots[j]; if (!slot.dirty) continue;
            try {
                require(p.scope(root,dc));
                Object t = p.attachedTask(root,dc,slot);
                if (t == null) { slot.dirty = false; all = false; continue; }
                int m = mode(t);
                // Another owner took the task to a different mode. Release this slot without undoing that action.
                if (m != FREE && (slot.enteredFreeform || m != FULL)) {
                    all = false; slot.dirty = false; continue;
                }
                if ((Integer)callMethod(t,"getRequestedOverrideWindowingMode") != slot.overrideMode || m != FULL) {
                    callMethod(t,"setWindowingMode",slot.overrideMode);
                    if (mode(t) == FULL) slot.enteredFreeform = false; // continue our own partial undo on retry
                }
                require(p.attachedTask(root,dc,slot) == t && mode(t) == FULL);
                if (!slot.original.equals(bounds(t,"getRequestedOverrideBounds")))
                    callMethod(t,"setBounds",new Class<?>[]{Rect.class},new Rect(slot.original));
                // Fullscreen transitions retain last freeform bounds; restore that future launch hint too.
                XposedHelpers.setObjectField(t,"mLastNonFullscreenBounds",copy(slot.lastNonFullscreen));
                require(mode(t) == FULL && (Integer)callMethod(t,"getRequestedOverrideWindowingMode") == slot.overrideMode
                        && slot.original.equals(bounds(t,"getRequestedOverrideBounds")));
                slot.dirty = false;
            } catch (Throwable unsupported) { all = false; }
        }
        if (!p.slots[0].dirty && !p.slots[1].dirty && sessions.get(p.id) == p) sessions.remove(p.id);
        return all;
    }
}
