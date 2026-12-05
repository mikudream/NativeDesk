package io.mikudream.nativedesk.hooks;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.*;
import android.database.ContentObserver;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.provider.Settings;
import android.util.SparseIntArray;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;
import static de.robv.android.xposed.XposedHelpers.*;

/** myron OS4: requestDisplayPower(id,state) is a one-shot hardware request, NOT a tokenized
 * policy override. Never fight the next platform request, and never manufacture an ON state. */
final class HandsetPanelPower extends BroadcastReceiver implements DisplayManager.DisplayListener {
    private static final String APP = "io.mikudream.nativedesk", ACTION = APP + ".HANDSET_PANEL_POWER";
    private static final String MIRROR = "mirror_built_in_display";
    private static final int PHONE = Display.DEFAULT_DISPLAY, ON = Display.STATE_ON, OFF = Display.STATE_OFF;
    private static final long LEASE = 8000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object dms, lock, mapper;
    private final Class<?> localDevice;
    private final Context context;
    private final Method power;
    private final AtomicLong generation = new AtomicLong();
    // Observational hook on the exact physical device call. Never modify platform arguments or results.
    private final ThreadLocal<Boolean> issuing = new ThreadLocal<>();
    private volatile Object ownedPhone;
    private volatile long ownedSince, ownershipEpoch;
    private long ownGeneration, deadline;
    private Object dockDevice;
    private Context uc;
    private int user = -1, external = -1;
    private final Runnable monitor = this::tick;

    static void install(LoadPackageParam lp) {
        if (!"android".equals(lp.packageName) || !"android".equals(lp.processName)) return;
        Class<?> dms = findClass("com.android.server.display.DisplayManagerService", lp.classLoader);
        Class<?> local = findClass("com.android.server.display.LocalDisplayAdapter$LocalDisplayDevice", lp.classLoader);
        Method req = findMethodExact(dms, "requestDisplayPower", int.class, int.class);
        Method deviceReq = findMethodExact(local, "requestDisplayStateLocked", int.class, float.class, float.class,
                findClass("com.android.server.display.DisplayOffloadSessionImpl", lp.classLoader));
        if (req.getReturnType() != boolean.class || deviceReq.getReturnType() != Runnable.class) return;
        NativeDeskHooks.hook(findMethodExact(dms, "onBootPhase", int.class), new XC_MethodHook() {
            boolean registered;
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (registered || p.hasThrowable() || !Integer.valueOf(1000).equals(p.args[0])) return;
                registered = true;
                NativeDeskHooks.safe("panel broker registration", () -> {
                    HandsetPanelPower b = new HandsetPanelPower(p.thisObject, local, req);
                    if (NativeDeskHooks.hook(deviceReq, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam p) {
                            if (p.thisObject == b.ownedPhone && b.issuing.get() == null) b.generation.incrementAndGet();
                        }
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            // Also catch a competing call that entered before acquisition and
                            // finished afterwards. Never reset a request whose ownership is ambiguous.
                            if (p.thisObject == b.ownedPhone && b.issuing.get() == null) b.generation.incrementAndGet();
                        }
                    })) {
                        b.register();
                        NativeDeskHooks.safe("myron handset double tap", () -> b.observeDoubleTap(lp.classLoader));
                    }
                });
            }
        });
    }

    private HandsetPanelPower(Object service, Class<?> local, Method req) {
        dms = service; localDevice = local; power = req;
        context = (Context)callMethod(dms, "getContext"); lock = getObjectField(dms, "mSyncRoot");
        mapper = getObjectField(dms, "mLogicalDisplayMapper");
    }
    private void register() {
        context.getSystemService(DisplayManager.class).registerDisplayListener(this, main);
        callMethod(context.getContentResolver(), "registerContentObserver", Settings.Secure.getUriFor(MIRROR), false,
                new ContentObserver(main) { @Override public void onChange(boolean self) { tick(); } }, -1);
        Object all = getStaticObjectField(UserHandle.class, "ALL");
        IntentFilter lifecycle = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        lifecycle.addAction("android.intent.action.USER_SWITCHED");
        callMethod(context, "registerReceiverAsUser", new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { end(); }
        }, all, lifecycle, null, main, Context.RECEIVER_NOT_EXPORTED);
        callMethod(context, "registerReceiverAsUser", this, all, new IntentFilter(ACTION),
                APP + ".permission.QUERY_DESKTOP", main, Context.RECEIVER_EXPORTED);
    }
    // Verified myron OS4 driver gesture 0x24 emits scan 143 (double tap).
    // Gesture 0x25 emits 354 (single tap). Generic.kl maps 143 to WAKEUP.
    // Observe the exact OEM policy entry and preserve its arguments, result and exceptions.
    private void observeDoubleTap(ClassLoader loader) {
        if (!"myron".equals(Build.DEVICE)
                || !"Redmi/myron/myron:17/CP2A.260605.016/OS4.0.6.0.XPMCNXM:user/release-keys".equals(Build.FINGERPRINT)) return;
        Method entry = findMethodExact(findClass("com.android.server.policy.MiuiPhoneWindowManager", loader),
                "interceptKeyBeforeQueueing", KeyEvent.class, int.class);
        if (entry.getReturnType() != int.class) return;
        NativeDeskHooks.hook(entry, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || ownedPhone == null) return;
                try {
                    KeyEvent e = (KeyEvent)p.args[0];
                    int flags = (Integer)p.args[1];
                    long now = SystemClock.uptimeMillis();
                    if (e == null || e.getAction() != KeyEvent.ACTION_DOWN || e.getRepeatCount() != 0
                            || e.getKeyCode() != KeyEvent.KEYCODE_WAKEUP || e.getScanCode() != 143
                            || e.isCanceled() || (e.getFlags() & KeyEvent.FLAG_FROM_SYSTEM) == 0
                            || (flags & 0x02000000 /* trusted */) == 0 || (flags & 0x01000000 /* injected */) != 0) return;
                    InputDevice input = e.getDevice();
                    if (input == null || input.isVirtual() || input.isExternal()
                            || !"focaltech_ts".equals(input.getName())
                            || !"34598dd11b35e7777dc6e6e4772cf164a517b11e".equals(input.getDescriptor())
                            || !input.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)
                            || !e.isFromSource(InputDevice.SOURCE_KEYBOARD)) return;
                    long epoch = ownershipEpoch;
                    Object phone = ownedPhone;
                    int displayId = (Integer)callMethod(e,"getDisplayId");
                    if ((displayId != PHONE && displayId != Display.INVALID_DISPLAY)
                            || e.getEventTime() < ownedSince || e.getEventTime() > now
                            || now - e.getEventTime() > 1000) return;
                    main.post(() -> releaseFromDoubleTap(phone, epoch));
                } catch (Throwable unavailable) { /* observation fails closed */ }
            }
        });
    }
    private void releaseFromDoubleTap(Object expected, long epoch) {
        try {
            if (expected == null || ownedPhone != expected || ownershipEpoch != epoch
                    || uc == null || SystemClock.elapsedRealtime() >= deadline || !extended(uc,user)) return;
            synchronized (lock) {
                Object phone = device(PHONE,true);
                forgetSuperseded(phone);
                if (ownedPhone != expected || dockDevice == null || dockDevice != device(external,false)
                        || policy() != ON || getIntField(phone,"mState") != OFF
                        || getIntField(phone,"mCommittedState") != OFF) return;
            }
            release();
        } catch (Throwable unavailable) { /* preserve ownership for normal lifecycle cleanup */ }
    }
    private static int currentUser() { return (Integer)callStaticMethod(ActivityManager.class, "getCurrentUser"); }
    private static boolean unlocked(Context c, int u) {
        try {
            KeyguardManager kg = c.getSystemService(KeyguardManager.class);
            return currentUser() == u && c.getSystemService(UserManager.class).isUserUnlocked()
                    && !kg.isKeyguardLocked() && !kg.isDeviceLocked() && c.getSystemService(PowerManager.class).isInteractive();
        } catch (Throwable unknown) { return false; }
    }
    private static boolean extended(Context c, int u) {
        return unlocked(c,u) && Settings.Secure.getInt(c.getContentResolver(), MIRROR, -1) == 0;
    }
    // Caller holds mSyncRoot. Compare primary device objects, not just recyclable logical ids.
    private Object device(int id, boolean handset) {
        if (handset ? id != PHONE : id <= PHONE) return null;
        Object logical = callMethod(mapper, "getDisplayLocked", id);
        if (logical == null) return null;
        Object info = callMethod(logical, "getDisplayInfoLocked");
        Object uid = getObjectField(info, "uniqueId");
        if (getIntField(info,"displayId") != id || getIntField(info,"type") != (handset ? 1 : 2)
                || !(uid instanceof String s && s.startsWith("local:"))) return null;
        if (!handset && (!getBooleanField(info,"canHostTasks") || getIntField(info,"state") != ON ||
                (getIntField(info,"flags") & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) != Display.FLAG_PRESENTATION)) return null;
        Object device = callMethod(logical, "getPrimaryDisplayDeviceLocked");
        return localDevice.isInstance(device) && (handset || getIntField(device,"mCommittedState") == ON) ? device : null;
    }
    private int policy() { return ((SparseIntArray)getObjectField(dms,"mDisplayStates")).get(PHONE, Display.STATE_UNKNOWN); }
    private boolean request(int state) throws ReflectiveOperationException {
        issuing.set(Boolean.TRUE);
        try { return Boolean.TRUE.equals(power.invoke(dms, PHONE, state)); }
        finally { issuing.remove(); }
    }
    private void forgetSuperseded(Object phone) {
        if (ownedPhone != null && (phone != ownedPhone || ownGeneration != generation.get() || getIntField(phone,"mState") != OFF)) ownedPhone = null;
    }
    // UNKNOWN means native DMS reads the current policy under the same lock. A real lock/user
    // change wins even if the policy cache has not yet caught up. Don't illuminate in that gap.
    private boolean release() {
        if (ownedPhone == null) return true;
        boolean safeLight = uc != null && unlocked(uc,user);
        try {
            synchronized (lock) {
                Object phone = device(PHONE,true);
                forgetSuperseded(phone);
                if (ownedPhone == null) return true;
                int state = policy();
                if (state == OFF || state == Display.STATE_UNKNOWN || (!safeLight && state != OFF)) { ownedPhone = null; return true; }
                if (!request(Display.STATE_UNKNOWN)) return false;
                ownedPhone = null;
                return true;
            }
        } catch (Throwable unavailable) { return false; }
    }
    private void end() {
        deadline = 0; main.removeCallbacks(monitor);
        if (!release()) { main.postDelayed(monitor, 1000); return; }
        dockDevice = null; external = user = -1; uc = null;
    }
    private void tick() {
        main.removeCallbacks(monitor);
        if (dockDevice == null) return;
        try {
            boolean valid = SystemClock.elapsedRealtime() < deadline && extended(uc,user);
            synchronized (lock) {
                valid &= dockDevice == device(external,false);
                forgetSuperseded(device(PHONE,true));
            }
            if (valid) { main.postDelayed(monitor, Math.min(2000, Math.max(1, deadline - SystemClock.elapsedRealtime()))); return; }
        } catch (Throwable unavailable) { /* release if still ours */ }
        end();
    }
    @Override public void onDisplayRemoved(int id) { if (id == external || id == PHONE) end(); }
    @Override public void onDisplayAdded(int id) { if (id == external || id == PHONE) end(); }
    @Override public void onDisplayChanged(int id) { if (id == external || id == PHONE) tick(); }

    @Override public void onReceive(Context ignored, Intent i) {
        if (!isOrderedBroadcast()) return;
        setResult(Activity.RESULT_CANCELED, null, null);
        try {
            if (i == null || !ACTION.equals(i.getAction()) || !"android".equals(i.getPackage())) return;
            int u = (Integer)callMethod(this,"getSendingUserId");
            if (u < 0 || u != currentUser()) return;
            Context c = (Context)callMethod(context,"createContextAsUser",callStaticMethod(UserHandle.class,"of",u),0);
            if (getSentFromUid() != c.getPackageManager().getPackageUid(APP,0)) return;
            int id = i.getIntExtra("displayId",-1);
            long now = SystemClock.elapsedRealtime(), issued = i.getLongExtra("issued", -1);
            if (id <= PHONE || i.getIntExtra("targetDisplayId",-1) != PHONE || issued < 0 || issued > now || now-issued > 3500) return;
            String op = i.getStringExtra("operation");
            if (op == null) return;
            tick();
            String error = null;
            if ("RESET".equals(op)) {
                if (ownedPhone != null && (id != external || u != user)) error = "OTHER_SESSION";
                else if (!release()) error = "RESET_FAILED";
            } else if (!extended(c,u)) error = "NO_UNLOCKED_DESKTOP";
            else {
                synchronized (lock) {
                    Object out = device(id,false), phone = device(PHONE,true);
                    forgetSuperseded(phone);
                    if (out == null || phone == null) error = "NO_PHYSICAL_DESKTOP";
                    else if (ownedPhone != null && (out != dockDevice || u != user)) error = "OTHER_SESSION";
                    else switch (op) {
                        case "RENEW":
                            dockDevice = out; uc = c; user = u; external = id; deadline = now + LEASE;
                            main.removeCallbacks(monitor); main.postDelayed(monitor,2000);
                            break;
                        case "QUERY": break;
                        case "SET":
                            if (dockDevice != out || external != id || user != u || now >= deadline) error = "OPEN_DESKTOP";
                            else if (ownedPhone == null) {
                                if (policy() != ON || getIntField(phone,"mState") != ON || getIntField(phone,"mCommittedState") != ON) error = "PHONE_NOT_ON";
                                else {
                                    ownGeneration = generation.get(); ownedSince = SystemClock.uptimeMillis();
                                    ++ownershipEpoch; ownedPhone = phone;
                                    if (!request(OFF)) { ownedPhone = null; error = "OFF_FAILED"; }
                                }
                            }
                            break;
                        default: error = "BAD_OPERATION";
                    }
                }
            }
            Bundle reply = new Bundle(); reply.putBoolean("success", error == null); reply.putString("error",error);
            reply.putInt("displayId",id); reply.putInt("targetDisplayId",PHONE);
            synchronized (lock) {
                Object phone = device(PHONE,true); forgetSuperseded(phone);
                reply.putInt("panelState", phone == null ? Display.STATE_UNKNOWN : getIntField(phone,"mCommittedState"));
                reply.putBoolean("owned", ownedPhone != null && id == external && u == user);
            }
            reply.putLong("leaseRemainingMs", id == external && u == user ? Math.max(0,deadline-SystemClock.elapsedRealtime()) : 0);
            setResult(error == null ? Activity.RESULT_OK : Activity.RESULT_CANCELED, null, reply);
        } catch (Throwable unavailable) { end(); }
    }
}
