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
    private static final String SESSION = APP + ".GESTURE_SESSION", OPEN = APP + ".OPEN_EXTERNAL_NOTIFICATIONS";
    private static final ComponentName LISTENER = new ComponentName(APP, APP + ".ExternalNotifications");
    private static final long LEASE_MS = 8000;
    private static final class Claim {
        final int user, display;
        long expires;
        Claim(int user, int display) { this.user = user; this.display = display; }
    }
    private static final class Pull {
        final Claim owner;
        final int device;
        final long down;
        final float start, distance;
        boolean decided;
        Pull(Claim owner, MotionEvent event, float distance) {
            this.owner = owner; device = event.getDeviceId(); down = event.getDownTime();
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
                    if (!i.getBooleanExtra("enabled", false)) {
                        if (claim != null && claim.user == sender && claim.display == id) claim = null;
                        return;
                    }
                    long now = SystemClock.elapsedRealtime();
                    if (claim == null || claim.user != sender || claim.display != id || claim.expires <= now)
                        claim = new Claim(sender, id);
                    claim.expires = now + LEASE_MS;
                } catch (Throwable denied) { claim = null; }
            }
        };
        XposedHelpers.callMethod(context, "registerReceiverAsUser", receiver,
                XposedHelpers.getStaticObjectField(UserHandle.class, "ALL"), new IntentFilter(SESSION),
                APP + ".permission.QUERY_DESKTOP", null, Context.RECEIVER_EXPORTED);
        ui = context;
    }

    // Called only at DOWN and once at threshold, not on every MOVE. Hidden APIs fail closed.
    private UserHandle authorize(Claim owner, Display d, MotionEvent e) {
        if (ui == null || owner == null || owner != claim || owner.expires <= SystemClock.elapsedRealtime()
                || d == null || owner.display <= 0 || d.getDisplayId() != owner.display || !d.isValid()
                || d.getState() != Display.STATE_ON
                || (d.getFlags() & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) != Display.FLAG_PRESENTATION)
            return null;
        if (!Integer.valueOf(owner.display).equals(XposedHelpers.callMethod(e, "getDisplayId"))
                || !Integer.valueOf(2).equals(XposedHelpers.callMethod(d, "getType")) // TYPE_EXTERNAL
                || owner.user != currentUser()) return null;
        UserHandle user = (UserHandle)XposedHelpers.callStaticMethod(UserHandle.class, "of", owner.user);
        Context uc = (Context)XposedHelpers.callMethod(ui, "createContextAsUser", user, 0);
        KeyguardManager kg = uc.getSystemService(KeyguardManager.class);
        PowerManager pm = uc.getSystemService(PowerManager.class);
        if (kg == null || pm == null || kg.isDeviceLocked() || kg.isKeyguardLocked() || !pm.isInteractive()
                || Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1) != 0) return null;
        String enabled = Settings.Secure.getString(uc.getContentResolver(), "enabled_notification_listeners");
        if (enabled != null) for (String component : enabled.split(":"))
            if (LISTENER.equals(ComponentName.unflattenFromString(component))) return user;
        return null;
    }

    private boolean handle(View view, MotionEvent e) {
        if (e == null) return false;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pulls.remove(view);
            if (claim == null || !e.isFromSource(InputDevice.SOURCE_MOUSE) || e.getPointerCount() != 1
                    || e.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE || e.getButtonState() != MotionEvent.BUTTON_PRIMARY) return false;
            try {
                Display d = view.getDisplay();
                if (d == null || d.getDisplayId() <= 0 || d.getDisplayId() != claim.display) return false;
                Point size = new Point(); d.getRealSize(size);
                if (!(e.getRawX() >= 0 && e.getRawX() < size.x / 3f) || authorize(claim, d, e) == null) return false;
                pulls.put(view, new Pull(claim, e, 20f * view.getResources().getDisplayMetrics().density));
                return true;
            } catch (Throwable unavailable) { return false; }
        }
        Pull pull = pulls.get(view);
        if (pull == null || e.getDownTime() != pull.down || e.getDeviceId() != pull.device) return false;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) pulls.remove(view);
        if (action == MotionEvent.ACTION_CANCEL) return true;
        if (e.getPointerCount() != 1 || !e.isFromSource(InputDevice.SOURCE_MOUSE)
                || e.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE
                || (action == MotionEvent.ACTION_MOVE && e.getButtonState() != MotionEvent.BUTTON_PRIMARY)) pull.decided = true;
        if (!pull.decided && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)
                && e.getRawY() - pull.start >= pull.distance) {
            pull.decided = true;
            try {
                UserHandle user = authorize(pull.owner, view.getDisplay(), e);
                if (user != null) {
                    // Use the already-validated foreground user's context; NativeDesk itself
                    // never requests cross-user privileges. This branch runs only inside SystemUI.
                    Context targetUser = (Context) XposedHelpers.callMethod(ui,"createContextAsUser",user,0);
                    targetUser.sendBroadcast(new Intent(OPEN).setPackage(APP).putExtra("displayId",pull.owner.display));
                }
            } catch (Throwable unavailable) { /* Already consumed DOWN. Never feed an orphaned UP to SystemUI. */ }
        }
        return true;
    }
}
