package io.mikudream.nativedesk.hooks;

import android.app.ActivityManager;
import android.content.*;
import android.database.ContentObserver;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** Overrides the host visibility reported during traversal, never the ROM's View visibility.
 * No icon clipping, gesture interception, immersive flag or server-side inset policy override. */
final class ExternalStatusBar implements DisplayManager.DisplayListener {
    private static final String APP = "io.mikudream.nativedesk", UI = "com.android.systemui";
    private static final String SESSION = APP + ".STATUS_BAR_SESSION", MIRROR = "mirror_built_in_display";
    private static final long LEASE_MS = 8000;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Main thread only. Key is the exact ViewRootImpl, not a display-wide visibility override.
    private final IdentityHashMap<Object, View> bars = new IdentityHashMap<>();
    private final Runnable expire = this::release;
    private DisplayManager displays;
    private Context userContext;
    private int user = -1, display = -1;
    private String physicalId;
    private long expires;

    // Separate protocol: authorizes only two phone hosts; never extends the external status lease.
    private static final String BLACKOUT = APP + ".HANDSET_BLACKOUT_BARS";
    private static final long PHONE_TTL = 4000, AUDIT_MS = 500;
    private enum PhoneWindow {
        STATUS("com.android.systemui.statusbar.window.StatusBarWindowView", WindowManager.LayoutParams.TYPE_STATUS_BAR, "StatusBar"),
        NAV("com.android.systemui.navigationbar.views.NavigationBarFrame", 2019 /* TYPE_NAVIGATION_BAR @hide */, "NavigationBar0"),
        // Read-only sentinel. Never override the shade's host result or traverse it on release.
        SHADE("com.android.systemui.shade.NotificationShadeWindowView", 2040 /* TYPE_NOTIFICATION_SHADE */, "NotificationShade");
        final String cls, title; final int type;
        PhoneWindow(String cls, int type, String title) { this.cls = cls; this.type = type; this.title = title; }
    }
    private final IdentityHashMap<Object, View> phoneBars = new IdentityHashMap<>();
    private View phoneShade;
    private Context phoneUserContext;
    private int phoneSource = -1, phoneUser = -1;
    private String phoneSourceIdentity;
    private long phoneUntil, lastIssued = -1;
    private final Runnable auditPhone = new Runnable() {
        @Override public void run() {
            if (!phoneValid()) { releasePhone(); return; }
            main.postDelayed(this, Math.min(AUDIT_MS, Math.max(0, phoneUntil - SystemClock.elapsedRealtime())));
        }
    };

    static void install(LoadPackageParam lp) {
        if (!UI.equals(lp.packageName) || !UI.equals(lp.processName)) return;
        try {
            Class<?> app = XposedHelpers.findClass(lp.appInfo.className, lp.classLoader);
            Class<?> bar = XposedHelpers.findClass("com.android.systemui.statusbar.window.StatusBarWindowView", lp.classLoader);
            Class<?> host = XposedHelpers.findClass("android.view.ViewRootImpl", lp.classLoader);
            Method attach = bar.getDeclaredMethod("onAttachedToWindow"), detach = bar.getDeclaredMethod("onDetachedFromWindow");
            Method visibility = host.getDeclaredMethod("getHostVisibility"), traverse = host.getDeclaredMethod("performTraversals", long.class);
            if (visibility.getReturnType() != int.class || host.getDeclaredMethod("scheduleTraversals").getReturnType() != void.class
                    || View.class.getDeclaredMethod("getViewRootImpl").getReturnType() != host) return;
            // getHostVisibility is small enough for ART to inline in the ROM's performTraversals.
            // A legacy bridge without caller deoptimization is not a supported target.
            Object deoptimized = XposedHelpers.callStaticMethod(XposedBridge.class, "deoptimizeMethod", traverse);
            if (Boolean.FALSE.equals(deoptimized)) return;
            ExternalStatusBar state = new ExternalStatusBar();
            if (!NativeDeskHooks.hook(detach, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) { state.bars.values().remove((View)p.thisObject); }
            }) || !NativeDeskHooks.hook(attach, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!p.hasThrowable()) NativeDeskHooks.safe("external status window attach", () -> state.attach((View)p.thisObject));
                }
            }) || !NativeDeskHooks.hook(visibility, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || Looper.myLooper() != state.main.getLooper()) return;
                    View root = state.bars.get(p.thisObject);
                    if (state.display > 0 && root != null && state.owns(root)) { p.setResult(View.GONE); return; }
                    if (state.phoneSource > 0) state.phoneVisibility(p);
                }
            })) return;
            NativeDeskHooks.hook(app.getMethod("onCreate"), new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!p.hasThrowable() && app.isInstance(p.thisObject)) NativeDeskHooks.safe("external status window session", () -> state.register((Context)p.thisObject));
                }
            });
        } catch (Throwable unavailable) { NativeDeskHooks.log("external status window unavailable: " + unavailable); }
    }

    private static boolean statusWindow(View v) {
        return v.isAttachedToWindow() && v == v.getRootView() && v.getLayoutParams() instanceof WindowManager.LayoutParams lp
                && lp.type == WindowManager.LayoutParams.TYPE_STATUS_BAR && UI.equals(v.getContext().getPackageName());
    }
    private static String physical(Display d) {
        if (d == null || !d.isValid() || d.getDisplayId() <= Display.DEFAULT_DISPLAY || d.getState() != Display.STATE_ON
                || (d.getFlags() & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) != Display.FLAG_PRESENTATION
                || !Integer.valueOf(2).equals(XposedHelpers.callMethod(d, "getType"))) return null;
        Object id = XposedHelpers.callMethod(d, "getUniqueId"); // Physical local adapter; reject wifi, overlay and virtual.
        return id instanceof String s && s.startsWith("local:") ? s : null;
    }
    private void attach(View v) {
        if (!statusWindow(v) || v.getDisplay() == null || v.getDisplay().getDisplayId() <= 0) return;
        Object host = XposedHelpers.callMethod(v, "getViewRootImpl");
        if (host == null || XposedHelpers.callMethod(host, "getView") != v) return;
        bars.put(host, v);
        // First traversal may already have sampled visibility before dispatching onAttachedToWindow.
        if (v.getDisplay().getDisplayId() == display) main.post(() -> { if (bars.get(host) == v) schedule(host, v); });
    }
    private static int currentUser() { return (Integer)XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser"); }
    private boolean valid() {
        try {
            return display > 0 && SystemClock.elapsedRealtime() < expires && user == currentUser()
                    && physicalId.equals(physical(displays.getDisplay(display)))
                    && Settings.Secure.getInt(userContext.getContentResolver(), MIRROR, -1) == 0;
        } catch (Throwable unavailable) { return false; }
    }
    private boolean owns(View v) {
        try {
            Display d = v.getDisplay();
            return statusWindow(v) && d != null && d.getDisplayId() == display && physicalId.equals(physical(d)) && valid();
        } catch (Throwable unavailable) { return false; }
    }
    private static void schedule(Object host, View view) {
        try { XposedHelpers.callMethod(host, "scheduleTraversals"); }
        catch (Throwable unavailable) { view.requestLayout(); view.invalidate(); }
    }
    private void redraw(int id) {
        if (id <= 0) return;
        bars.forEach((host, v) -> { Display d = v.getDisplay(); if (d != null && d.getDisplayId() == id) schedule(host, v); });
    }
    private void release() {
        int previous = display;
        main.removeCallbacks(expire);
        display = user = -1; physicalId = null; expires = 0; userContext = null;
        // Next WM relayout samples the *current* unmodified ROM result, even if ROM hid the
        // window while we held the lease. Never restore a snapshot or force VISIBLE.
        redraw(previous);
    }
    private static PhoneWindow classify(View v) {
        if (v == null || !v.isAttachedToWindow() || v != v.getRootView() || v.getDisplay() == null
                || v.getDisplay().getDisplayId() != Display.DEFAULT_DISPLAY || !UI.equals(v.getContext().getPackageName())
                || !(v.getLayoutParams() instanceof WindowManager.LayoutParams lp)
                || (lp.packageName != null && !UI.equals(lp.packageName))) return null; // WM may fill owner only on its copy.
        for (PhoneWindow k : PhoneWindow.values()) if (lp.type == k.type && k.cls.equals(v.getClass().getName())
                && k.title.contentEquals(lp.getTitle())) return k;
        return null;
    }
    private boolean phoneValid() {
        try {
            if (phoneSource <= 0 || SystemClock.elapsedRealtime() >= phoneUntil || phoneUser != currentUser()
                    || classify(phoneShade) != PhoneWindow.SHADE || phoneShade.getVisibility() == View.VISIBLE) return false;
            Display d = displays.getDisplay(Display.DEFAULT_DISPLAY);
            PowerManager pm = phoneUserContext.getSystemService(PowerManager.class);
            android.app.KeyguardManager km = phoneUserContext.getSystemService(android.app.KeyguardManager.class);
            return d != null && d.isValid() && d.getState() == Display.STATE_ON && pm != null && pm.isInteractive()
                    && km != null && !km.isKeyguardLocked() && !km.isDeviceLocked()
                    && phoneSourceIdentity.equals(physical(displays.getDisplay(phoneSource)))
                    && Settings.Secure.getInt(phoneUserContext.getContentResolver(), MIRROR, -1) == 0;
        } catch (Throwable unavailable) { return false; }
    }
    private void phoneVisibility(XC_MethodHook.MethodHookParam p) {
        try {
            Object host = p.thisObject;
            if (!(XposedHelpers.callMethod(host, "getView") instanceof View v)) return;
            PhoneWindow k = classify(v);
            if (k == null || XposedHelpers.callMethod(v, "getViewRootImpl") != host) return;
            if (k == PhoneWindow.SHADE) {
                // Also observe the ROM result: app/inherited visibility can differ from View visibility.
                if (v != phoneShade || Integer.valueOf(View.VISIBLE).equals(p.getResult())) releasePhone();
            } else if (phoneValid()) {
                phoneBars.put(host, v); p.setResult(View.GONE);
            } else releasePhone();
        } catch (Throwable unavailable) { releasePhone(); }
    }
    private void discoverPhoneRoots() {
        // SystemUI's own roots only. Enumeration is read-only and happens on lease acquisition,
        // not each frame. New bar roots are checked in their own getHostVisibility callback.
        Object global = XposedHelpers.callStaticMethod(XposedHelpers.findClass("android.view.WindowManagerGlobal", null), "getInstance");
        for (Object item : (Iterable<?>) XposedHelpers.callMethod(global, "getWindowViews")) {
            if (!(item instanceof View v)) continue;
            PhoneWindow k = classify(v);
            if (k == null) continue;
            Object host = XposedHelpers.callMethod(v, "getViewRootImpl");
            if (host == null || XposedHelpers.callMethod(host, "getView") != v) continue;
            if (k == PhoneWindow.SHADE) {
                if (phoneShade != null) throw new IllegalStateException("ambiguous phone shade");
                phoneShade = v;
            } else phoneBars.put(host, v);
        }
    }
    private void redrawPhone() {
        phoneBars.forEach((host, v) -> {
            try {
                PhoneWindow k = classify(v);
                if ((k == PhoneWindow.STATUS || k == PhoneWindow.NAV) && XposedHelpers.callMethod(host, "getView") == v) schedule(host, v);
            } catch (Throwable ignored) { /* Detached/replaced host has nothing to restore. */ }
        });
    }
    private void releasePhone() {
        // Invalidate queued pre-screen-switch/pre-removal and reordered heartbeats as well.
        lastIssued = Math.max(lastIssued, SystemClock.elapsedRealtime());
        main.removeCallbacks(auditPhone);
        phoneSource = phoneUser = -1; phoneUntil = 0; phoneSourceIdentity = null; phoneUserContext = null; phoneShade = null;
        redrawPhone(); phoneBars.clear();
    }
    private void receivePhone(BroadcastReceiver receiver, Context c, Intent i) {
        try {
            if (i == null || !BLACKOUT.equals(i.getAction()) || !UI.equals(i.getPackage())) return;
            int sender = (Integer)XposedHelpers.callMethod(receiver, "getSendingUserId");
            if (sender < 0 || sender != currentUser()) return;
            long now = SystemClock.elapsedRealtime(), issued = i.getLongExtra("issuedElapsedRealtime", -1);
            int id = i.getIntExtra("displayId", -1);
            if (id <= 0 || issued < 0 || issued > now || now - issued >= PHONE_TTL || !i.hasExtra("active")) return;
            boolean active = i.getBooleanExtra("active", false);
            if (issued < lastIssued || (issued == lastIssued && active)) return; // revoke wins ties
            lastIssued = issued;
            if (!active) { if (id == phoneSource && sender == phoneUser) releasePhone(); return; }
            String identity = physical(displays.getDisplay(id));
            if (identity == null) { releasePhone(); return; }
            boolean changed = id != phoneSource || sender != phoneUser || !identity.equals(phoneSourceIdentity) || now >= phoneUntil;
            if (changed) {
                if (phoneSource > 0) { releasePhone(); lastIssued = issued; } // replacement: keep the sender's ordering
                discoverPhoneRoots();
                UserHandle handle = (UserHandle)XposedHelpers.callStaticMethod(UserHandle.class, "of", sender);
                phoneUserContext = (Context)XposedHelpers.callMethod(c, "createContextAsUser", handle, 0);
                phoneSource = id; phoneUser = sender; phoneSourceIdentity = identity;
            }
            phoneUntil = issued + PHONE_TTL; // Never restart a lease at delivery time.
            main.removeCallbacks(auditPhone);
            auditPhone.run();
            if (changed && phoneSource > 0) redrawPhone();
        } catch (Throwable unavailable) { releasePhone(); }
    }
    @Override public void onDisplayRemoved(int id) {
        if (display == id) release();
        if (phoneSource < 0 || id == phoneSource || id == Display.DEFAULT_DISPLAY) releasePhone();
    }
    @Override public void onDisplayAdded(int id) { onDisplayRemoved(id); }
    @Override public void onDisplayChanged(int id) {
        if (display == id && !valid()) release();
        if ((id == phoneSource || id == Display.DEFAULT_DISPLAY) && !phoneValid()) releasePhone();
    }

    private void register(Context context) {
        displays = context.getSystemService(DisplayManager.class);
        displays.registerDisplayListener(this, main);
        // Both observers are registered before accepting any leases, so failure leaves SystemUI untouched.
        XposedHelpers.callMethod(context.getContentResolver(), "registerContentObserver", Settings.Secure.getUriFor(MIRROR), false,
                new ContentObserver(main) { @Override public void onChange(boolean self) {
                    if (display > 0 && !valid()) release();
                    if (phoneSource > 0 && !phoneValid()) releasePhone();
                } }, -1);
        Object all = XposedHelpers.getStaticObjectField(UserHandle.class, "ALL");
        IntentFilter lifecycle = new IntentFilter("android.intent.action.USER_SWITCHED");
        lifecycle.addAction(Intent.ACTION_SCREEN_OFF);
        XposedHelpers.callMethod(context, "registerReceiverAsUser", new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { release(); releasePhone(); }
        }, all, lifecycle, null, main, Context.RECEIVER_NOT_EXPORTED);
        XposedHelpers.callMethod(context, "registerReceiverAsUser", new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                try {
                    if (i == null || !SESSION.equals(i.getAction()) || !UI.equals(i.getPackage())) return;
                    int sender = (Integer)XposedHelpers.callMethod(this, "getSendingUserId");
                    if (sender < 0 || sender != currentUser()) return;
                    int id = i.getIntExtra("displayId", -1);
                    if (id <= 0) return;
                    if (!i.getBooleanExtra("hideStatusBar", false)) { if (display == id && user == sender) release(); return; }
                    String identity = physical(displays.getDisplay(id));
                    UserHandle handle = (UserHandle)XposedHelpers.callStaticMethod(UserHandle.class, "of", sender);
                    Context uc = (Context)XposedHelpers.callMethod(c, "createContextAsUser", handle, 0);
                    if (identity == null || Settings.Secure.getInt(uc.getContentResolver(), MIRROR, -1) != 0) { release(); return; }
                    boolean changed = id != display || sender != user || !identity.equals(physicalId) || SystemClock.elapsedRealtime() >= expires;
                    if (changed) release();
                    user = sender; display = id; physicalId = identity; userContext = uc;
                    expires = SystemClock.elapsedRealtime() + LEASE_MS;
                    main.removeCallbacks(expire); main.postDelayed(expire, LEASE_MS);
                    if (changed) redraw(id);
                } catch (Throwable unavailable) { release(); }
            }
        }, all, new IntentFilter(SESSION), APP + ".permission.QUERY_DESKTOP", main, Context.RECEIVER_EXPORTED);
        XposedHelpers.callMethod(context, "registerReceiverAsUser", new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { receivePhone(this, c, i); }
        }, all, new IntentFilter(BLACKOUT), APP + ".permission.QUERY_DESKTOP", main, Context.RECEIVER_EXPORTED);
    }
}
