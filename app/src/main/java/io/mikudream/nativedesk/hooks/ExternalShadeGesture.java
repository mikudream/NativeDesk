package io.mikudream.nativedesk.hooks;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Point;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.Display;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import java.lang.reflect.Method;
import java.util.WeakHashMap;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** SystemUI main-thread state only. No shared preferences, input injection or base View hook. */
final class ExternalShadeGesture {
    private static final String APP = "io.mikudream.nativedesk", UI = "com.android.systemui";
    private static final String SESSION = APP + ".GESTURE_SESSION";
    private enum Target {
        BLOCK(null), NOTIFICATIONS(APP + ".OPEN_EXTERNAL_NOTIFICATIONS"), CONTROL(APP + ".OPEN_EXTERNAL_CONTROL");
        final String action;
        Target(String action) { this.action = action; }
    }
    private static final ComponentName LISTENER = new ComponentName(APP, APP + ".ExternalNotifications");
    private static final long LEASE_MS = 8000;
    private static final class Claim {
        final int user, display;
        final boolean notifications, control, blockPullDown;
        long expires;
        Context userContext; // Main thread only; keep the user-scoped context for this lease.
        Claim(int user, int display, boolean notifications, boolean control, boolean blockPullDown) {
            this.user = user; this.display = display;
            this.notifications = notifications; this.control = control; this.blockPullDown = blockPullDown;
        }
        boolean allows(Target target) {
            if (blockPullDown || target == Target.BLOCK) return blockPullDown && target == Target.BLOCK;
            return target == Target.CONTROL ? control : notifications;
        }
    }
    private static final class Pull {
        final Claim owner;
        final int device;
        final long down;
        final float start, distance;
        boolean decided;
        final Target target;
        Pull(Claim owner, Target target, MotionEvent event, float distance) {
            this.owner = owner; this.target = target; device = event.getDeviceId(); down = event.getDownTime();
            start = event.getRawY(); this.distance = distance;
        }
    }
    private Claim claim;
    private final WeakHashMap<View, Pull> pulls = new WeakHashMap<>();
    private Context ui;

    static void install(LoadPackageParam lp) {
        if (!UI.equals(lp.packageName) || !UI.equals(lp.processName)) return;
        try {
            String name = lp.appInfo == null ? null : lp.appInfo.className;
            if (name == null) name = "com.android.systemui.SystemUIApplication";
            Class<?> app = XposedHelpers.findClass(name, lp.classLoader);
            Class<?> bar = XposedHelpers.findClass("com.android.systemui.statusbar.phone.PhoneStatusBarView", lp.classLoader);
            Method dispatch = bar.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
            if (!View.class.isAssignableFrom(bar) || dispatch.getReturnType() != boolean.class) return;
            ExternalShadeGesture gate = new ExternalShadeGesture();
            if (!NativeDeskHooks.hook(app.getMethod("onCreate"), new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!p.hasThrowable() && app.isInstance(p.thisObject) && gate.ui == null)
                        NativeDeskHooks.safe("gesture session receiver", () -> gate.register((Context)p.thisObject));
                }
            })) return;
            NativeDeskHooks.hook(dispatch, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (gate.handle((View)p.thisObject, (MotionEvent)p.args[0])) p.setResult(Boolean.TRUE);
                }
            });
        } catch (Throwable absent) { NativeDeskHooks.log("skip external shade gesture: " + absent); }
    }

    private static int currentUser() {
        return (Integer)XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser");
    }
    private void register(Context context) {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                try {
                    if (i == null || !SESSION.equals(i.getAction()) || !UI.equals(i.getPackage())) return;
                    int id = i.getIntExtra("displayId", -1);
                    int sender = (Integer)XposedHelpers.callMethod(this, "getSendingUserId");
                    if (id <= 0 || sender < 0 || sender != currentUser()) return;
                    // Only a legacy heartbeat with no capability extras implies left-only.
                    boolean legacy = !i.hasExtra("notificationsEnabled") && !i.hasExtra("controlEnabled") && !i.hasExtra("blockPullDown");
                    boolean block = i.getBooleanExtra("blockPullDown", false);
                    boolean notifications = i.getBooleanExtra("notificationsEnabled", legacy);
                    boolean control = i.getBooleanExtra("controlEnabled", false);
                    if (!i.getBooleanExtra("enabled", false) || (!notifications && !control && !block)) {
                        if (claim != null && claim.user == sender && claim.display == id) claim = null;
                        return;
                    }
                    long now = SystemClock.elapsedRealtime();
                    if (claim == null || claim.user != sender || claim.display != id || claim.expires <= now
                            || claim.notifications != notifications || claim.control != control || claim.blockPullDown != block)
                        claim = new Claim(sender, id, notifications, control, block);
                    claim.expires = now + LEASE_MS;
                } catch (Throwable denied) { claim = null; }
            }
        };
        XposedHelpers.callMethod(context, "registerReceiverAsUser", receiver,
                XposedHelpers.getStaticObjectField(UserHandle.class, "ALL"), new IntentFilter(SESSION),
                APP + ".permission.QUERY_DESKTOP", null, Context.RECEIVER_EXPORTED);
        ui = context;
    }

    // Authorize DOWN and recheck at the action threshold; a stale lease cannot open a panel.
    private Context authorize(Claim owner, Target target, Display d, MotionEvent e) {
        if (ui == null || owner == null || owner != claim || !owner.allows(target) || owner.expires <= SystemClock.elapsedRealtime()
                || d == null || owner.display <= 0 || d.getDisplayId() != owner.display || !d.isValid()
                || d.getState() != Display.STATE_ON
                || (d.getFlags() & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) != Display.FLAG_PRESENTATION)
            return null;
        if (!Integer.valueOf(owner.display).equals(XposedHelpers.callMethod(e, "getDisplayId"))
                || !Integer.valueOf(2).equals(XposedHelpers.callMethod(d, "getType")) // TYPE_EXTERNAL
                || owner.user != currentUser()) return null;
        Context uc = owner.userContext;
        if (uc == null) {
            UserHandle user = (UserHandle)XposedHelpers.callStaticMethod(UserHandle.class, "of", owner.user);
            owner.userContext = uc = (Context)XposedHelpers.callMethod(ui, "createContextAsUser", user, 0);
        }
        KeyguardManager kg = uc.getSystemService(KeyguardManager.class);
        PowerManager pm = uc.getSystemService(PowerManager.class);
        if (kg == null || pm == null || kg.isDeviceLocked() || kg.isKeyguardLocked() || !pm.isInteractive()
                || Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1) != 0) return null;
        if (target != Target.NOTIFICATIONS) return uc;
        String enabled = Settings.Secure.getString(uc.getContentResolver(), "enabled_notification_listeners");
        if (enabled != null) for (String component : enabled.split(":"))
            if (LISTENER.equals(ComponentName.unflattenFromString(component))) return uc;
        return null;
    }

    private boolean handle(View view, MotionEvent e) {
        if (e == null) return false;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pulls.remove(view);
            if (claim == null || e.getPointerCount() != 1) return false;
            int tool = e.getToolType(0);
            boolean mouse = e.isFromSource(InputDevice.SOURCE_MOUSE) && tool == MotionEvent.TOOL_TYPE_MOUSE
                    && e.getButtonState() == MotionEvent.BUTTON_PRIMARY;
            boolean contact = (e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) && tool == MotionEvent.TOOL_TYPE_FINGER)
                    || ((e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) || e.isFromSource(InputDevice.SOURCE_STYLUS))
                    && (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER));
            if (!mouse && !(claim.blockPullDown && contact)) return false;
            try {
                Display d = view.getDisplay();
                if (d == null || d.getDisplayId() <= 0 || d.getDisplayId() != claim.display) return false;
                Target target = Target.BLOCK;
                if (!claim.blockPullDown) {
                    Point size = new Point(); d.getRealSize(size);
                    float x = e.getRawX();
                    if (!(x >= 0 && x < size.x)) return false;
                    if (x < size.x / 3f) target = Target.NOTIFICATIONS;
                    else if (x >= 2f * size.x / 3f) target = Target.CONTROL;
                    else return false;
                }
                if (authorize(claim, target, d, e) == null) return false;
                pulls.put(view, new Pull(claim, target, e, 20f * view.getResources().getDisplayMetrics().density));
                return true;
            } catch (Throwable unavailable) { return false; }
        }
        Pull pull = pulls.get(view);
        if (pull == null || e.getDownTime() != pull.down || e.getDeviceId() != pull.device) return false;
        try {
            Display d = view.getDisplay();
            if (d == null || d.getDisplayId() != pull.owner.display
                    || !Integer.valueOf(pull.owner.display).equals(XposedHelpers.callMethod(e, "getDisplayId"))) return false;
        } catch (Throwable unavailable) { return false; }
        // DOWN was reserved. Never hand an orphan MOVE/UP to the system shade if the lease
        // ends; just suppress the action. Do not call privileged services at pointer sample rate.
        if (pull.owner != claim || pull.owner.expires <= SystemClock.elapsedRealtime()) pull.decided = true;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) pulls.remove(view);
        if (pull.target == Target.BLOCK || action == MotionEvent.ACTION_CANCEL) return true;
        if (e.getPointerCount() != 1 || !e.isFromSource(InputDevice.SOURCE_MOUSE)
                || e.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE
                || (action == MotionEvent.ACTION_MOVE && e.getButtonState() != MotionEvent.BUTTON_PRIMARY)) pull.decided = true;
        if (!pull.decided && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)
                && e.getRawY() - pull.start >= pull.distance) {
            pull.decided = true;
            try {
                // NativeDesk never requests cross-user privileges; delivery runs in SystemUI.
                Context targetUser = authorize(pull.owner,pull.target,view.getDisplay(),e);
                if (targetUser != null) targetUser.sendBroadcast(new Intent(pull.target.action).setPackage(APP).putExtra("displayId",pull.owner.display));
            } catch (Throwable unavailable) { /* Already consumed DOWN. Never feed an orphaned UP to SystemUI. */ }
        }
        return true;
    }
}
