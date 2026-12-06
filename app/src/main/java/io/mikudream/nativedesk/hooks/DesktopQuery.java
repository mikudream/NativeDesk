package io.mikudream.nativedesk.hooks;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.content.ComponentName;
import android.os.Bundle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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
    private static final int WAIT_FOR_RESULT = 1; // InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_RESULT

    private static boolean sendBack(Context context, int displayId) {
        if (displayId <= Display.DEFAULT_DISPLAY) return false;
        InputManager input = context.getSystemService(InputManager.class);
        if (input == null) return false;
        long start = SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(start, start, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK,
                0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM,
                InputDevice.SOURCE_KEYBOARD);
        KeyEvent up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP);
        // Prepare and verify BOTH routes before sending anything. Never retry without a display.
        for (KeyEvent event : new KeyEvent[] {down, up}) {
            XposedHelpers.callMethod(event, "setDisplayId", displayId);
            if (!Integer.valueOf(displayId).equals(XposedHelpers.callMethod(event, "getDisplayId"))) return false;
        }
        if (!Boolean.TRUE.equals(XposedHelpers.callMethod(input, "injectInputEvent", down, WAIT_FOR_RESULT))) return false;
        return Boolean.TRUE.equals(XposedHelpers.callMethod(input, "injectInputEvent", up, WAIT_FOR_RESULT));
    }

    private static final String LIST = APP + ".LIST_EXTERNAL_TASKS", FOCUS = APP + ".FOCUS_EXTERNAL_TASK";
    private static final String CLOSE = APP + ".CLOSE_EXTERNAL_TASK";
    private static final int LIMIT = 32;

    // Main-thread receiver, one bounded snapshot; handles are random, short-lived and one-shot.
    // Weak references avoid pinning obsolete tasks, processes or display hierarchies in system_server.
    private static final class Selection {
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
                    Object all = XposedHelpers.getStaticObjectField(UserHandle.class, "ALL");
                    XposedHelpers.callMethod(system, "registerReceiverAsUser", new TaskBroker(atm), all,
                            filter, PERMISSION, null, Context.RECEIVER_EXPORTED);
                    registered = true;
                });
            }
        });
    }

    private static final class TaskBroker extends BroadcastReceiver {
        final Object atm;
        final HashMap<String,Selection> panelChoices = new HashMap<>(), dockChoices = new HashMap<>();
        TaskBroker(Object atm) { this.atm = atm; }

        @Override public void onReceive(Context c, Intent i) {
            if (!isOrderedBroadcast()) return;
            setResult(Activity.RESULT_CANCELED, null, null);
            try {
                boolean list = LIST.equals(i.getAction());
                String client=i.getStringExtra("client");
                if(client!=null && !"dock".equals(client))return;
                HashMap<String,Selection> choices=client==null?panelChoices:dockChoices;
                boolean close = CLOSE.equals(i.getAction());
                if ((!list && !close && !FOCUS.equals(i.getAction())) || !"android".equals(i.getPackage())) return;
                int id = i.getIntExtra("displayId", -1);
                long age = SystemClock.elapsedRealtime() - i.getLongExtra("issued", -10_000);
                if (id <= Display.DEFAULT_DISPLAY || age < 0 || age > 3500) return;
                int user = (Integer) XposedHelpers.callMethod(this, "getSendingUserId");
                if (user < 0 || user != (Integer) XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser")) return;
                Context uc = (Context) XposedHelpers.callMethod(c, "createContextAsUser", XposedHelpers.callStaticMethod(UserHandle.class,"of",user), 0);
                android.app.KeyguardManager keyguard = uc.getSystemService(android.app.KeyguardManager.class);
                if (keyguard == null || keyguard.isDeviceLocked() || Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1) != 0) return;
                // getTasks may consult profile/permission services. Never enter those calls holding the WM lock.
                List<?> running = list ? (List<?>) XposedHelpers.callMethod(atm, "getTasks", LIMIT, false, false, id) : null;
                Object lock = XposedHelpers.getObjectField(atm, "mGlobalLock");
                if (lock == null) return;
                synchronized (lock) {
                    Object root = XposedHelpers.getObjectField(atm, "mRootWindowContainer");
                    if (user != XposedHelpers.getIntField(root, "mCurrentUser")) return;
                    Object dc = XposedHelpers.callMethod(root, "getDisplayContent", id);
                    if (dc == null) return;
                    Object info = XposedHelpers.callMethod(dc, "getDisplayInfo");
                    if (XposedHelpers.getIntField(info,"displayId") != id || XposedHelpers.getIntField(info,"type") != 2
                            || XposedHelpers.getIntField(info,"state") != Display.STATE_ON
                            || (XposedHelpers.getIntField(info,"flags") & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) != Display.FLAG_PRESENTATION) return;
                    int attached = XposedHelpers.getStaticIntField(root.getClass(), "MATCH_ATTACHED_TASK_ONLY");
                    if (list) {
                        choices.clear();
                        ArrayList<String> handles = new ArrayList<>(), packages = new ArrayList<>();
                        for (Object row : running) {
                            if (handles.size() >= LIMIT) break;
                            if (XposedHelpers.getIntField(row,"userId") != user || XposedHelpers.getIntField(row,"displayId") != id) continue;
                            int tid = XposedHelpers.getIntField(row,"taskId");
                            Object t = XposedHelpers.callMethod(root,"anyTaskForId",tid,attached);
                            Object a = liveActivity(t,dc,user);
                            if (a == null) continue;
                            ComponentName component = (ComponentName) XposedHelpers.getObjectField(a,"mActivityComponent");
                            if (component == null || APP.equals(component.getPackageName())) continue;
                            String h = UUID.randomUUID().toString();
                            choices.put(h,new Selection(t,a,dc,user,id,tid)); handles.add(h); packages.add(component.getPackageName());
                        }
                        Bundle out = new Bundle(); out.putStringArrayList("handles",handles); out.putStringArrayList("packages",packages);
                        setResult(Activity.RESULT_OK,null,out);
                    } else {
                        Selection choice = choices.remove(i.getStringExtra("handle"));
                        if (choice == null || choice.user != user || choice.id != id || choice.display.get() != dc
                                || SystemClock.elapsedRealtime() >= choice.until) return;
                        Object t = XposedHelpers.callMethod(root,"anyTaskForId",choice.taskId,attached);
                        if (t == null || choice.task.get() != t) return;
                        Object a = liveActivity(t,dc,user);
                        if (a == null || choice.activity.get() != a) return;
                        if (close) {
                            if (closeSelected(root, attached, choice.taskId, t, dc, user)) setResultCode(Activity.RESULT_OK);
                            return;
                        }
                        if (!Boolean.TRUE.equals(XposedHelpers.callMethod(t,"isTopActivityFocusable"))) return;
                        // Reentrant under the same global task/display lock. No launch, reparent, recents or fallback.
                        XposedHelpers.callMethod(atm,"setFocusedTask",choice.taskId,a);
                        // Acknowledges the scoped request, not completion of an asynchronous transition.
                        setResultCode(Activity.RESULT_OK);
                    }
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

        private static Object liveActivity(Object t, Object dc, int user) {
            if (t == null || XposedHelpers.getIntField(t,"mUserId") != user || XposedHelpers.callMethod(t,"getDisplayContent") != dc
                    || !Boolean.TRUE.equals(XposedHelpers.callMethod(t,"isLeafTask")) || !Integer.valueOf(1).equals(XposedHelpers.callMethod(t,"getActivityType"))) return null;
            Object a = XposedHelpers.callMethod(t,"topRunningActivityLocked");
            return a != null && XposedHelpers.getIntField(a,"mUserId") == user && Boolean.TRUE.equals(XposedHelpers.callMethod(a,"attachedToProcess")) ? a : null;
        }
    }

    private static boolean physicalMonitor(Display d) {
        return d!=null && d.isValid() && d.getDisplayId()>0 && (Integer)XposedHelpers.callMethod(d,"getType")==2
                && (d.getFlags() & Display.FLAG_PRIVATE)==0 && XposedHelpers.callMethod(d,"getUniqueId") instanceof String uid && uid.startsWith("local:");
    }
    // In mirror/pending mode the ROM can omit the output from CATEGORY_PRESENTATION.
    // Enumerate public physical connectors only, never iterate disconnected preference records.
    private static Bundle monitorList(DisplayManager dm) {
        Display[] displays;
        try { displays=dm.getDisplays((String)XposedHelpers.getStaticObjectField(DisplayManager.class,"DISPLAY_CATEGORY_ALL_INCLUDING_DISABLED")); }
        catch(Throwable noHiddenCategory){displays=dm.getDisplays();}
        ArrayList<Integer> ids=new ArrayList<>(), prefs=new ArrayList<>(); ArrayList<String> keys=new ArrayList<>(), names=new ArrayList<>();
        for(Display d:displays){
            if(!physicalMonitor(d))continue;
            String uid=(String)XposedHelpers.callMethod(d,"getUniqueId"); if(keys.contains(uid))continue;
            int pref=(Integer)XposedHelpers.callMethod(dm,"getExternalDisplayConnectionPreference",uid);
            if(pref<0||pref>2)continue;
            ids.add(d.getDisplayId());keys.add(uid);names.add(d.getName());prefs.add(pref);
        }
        Bundle b=new Bundle(); b.putIntArray("displayIds",ids.stream().mapToInt(Integer::intValue).toArray());
        b.putIntArray("preferences",prefs.stream().mapToInt(Integer::intValue).toArray());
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
                                boolean back = BACK.equals(i.getAction());
                                boolean list = (APP+".LIST_MODE_MONITORS").equals(i.getAction());
                                if (!list && !query && !reset && !back && !ACTION.equals(i.getAction())) return;
                                int id = i.getIntExtra("displayId", -1);
                                if (!list && id <= 0) return;
                                int current = (Integer)XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser");
                                int sender = (Integer)XposedHelpers.callMethod(this, "getSendingUserId");
                                if (current != sender) return;
                                Object user = XposedHelpers.callStaticMethod(UserHandle.class, "of", current);
                                Context uc = (Context)XposedHelpers.callMethod(c, "createContextAsUser", user, 0);
                                DisplayManager dm = uc.getSystemService(DisplayManager.class);
                                if(dm==null)return;
                                if(list || reset){
                                    long age=SystemClock.elapsedRealtime()-i.getLongExtra("issued",-10000);
                                    android.app.KeyguardManager kg=uc.getSystemService(android.app.KeyguardManager.class);
                                    if(age<0 || age>5000 || kg==null || kg.isDeviceLocked() || kg.isKeyguardLocked())return;
                                }
                                if(list){setResult(Activity.RESULT_OK,null,monitorList(dm));return;}
                                Display d=dm.getDisplay(id);
                                if(!physicalMonitor(d) || d.getDisplayId()!=id) return;
                                if(!query && !reset && (d.getFlags() & Display.FLAG_PRESENTATION)==0)return;
                                if (query || reset) {
                                    String uid=(String)XposedHelpers.callMethod(d,"getUniqueId");
                                    if(uid==null || uid.isEmpty()) return;
                                    int pref=(Integer)XposedHelpers.callMethod(dm,"getExternalDisplayConnectionPreference",uid);
                                    if (pref<0 || pref>2) return;
                                    if (reset) {
                                        if (!uid.equals(i.getStringExtra("uniqueId"))) return;
                                        if (pref!=0) XposedHelpers.callMethod(dm,"setExternalDisplayConnectionPreference",uid,0);
                                        pref=(Integer)XposedHelpers.callMethod(dm,"getExternalDisplayConnectionPreference",uid);
                                        if (pref!=0) return;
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
                    filter.addAction(APP+".QUERY_MONITOR"); filter.addAction(APP+".RESET_MONITOR"); filter.addAction(APP+".LIST_MODE_MONITORS");
                    filter.addAction(BACK);
                    XposedHelpers.callMethod(ui, "registerReceiverAsUser", receiver, all, filter,
                            PERMISSION, null, Context.RECEIVER_EXPORTED);
                    NativeDeskHooks.log("desktop query receiver registered");
                });
            }
        });
    }
}
