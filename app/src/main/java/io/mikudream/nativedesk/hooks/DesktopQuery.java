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
import java.lang.reflect.Method;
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
                                if (!query && !reset && !back && !ACTION.equals(i.getAction())) return;
                                int id = i.getIntExtra("displayId", -1);
                                if (id <= 0) return;
                                int current = (Integer)XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser");
                                int sender = (Integer)XposedHelpers.callMethod(this, "getSendingUserId");
                                if (current != sender) return;
                                Object user = XposedHelpers.callStaticMethod(UserHandle.class, "of", current);
                                Context uc = (Context)XposedHelpers.callMethod(c, "createContextAsUser", user, 0);
                                DisplayManager dm = uc.getSystemService(DisplayManager.class);
                                Display d = dm == null ? null : dm.getDisplay(id);
                                if (d == null || !d.isValid() || d.getDisplayId() != id || (Integer)XposedHelpers.callMethod(d,"getType") != 2
                                        || (d.getFlags() & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) != Display.FLAG_PRESENTATION) return;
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
                    filter.addAction(APP+".QUERY_MONITOR"); filter.addAction(APP+".RESET_MONITOR");
                    filter.addAction(BACK);
                    XposedHelpers.callMethod(ui, "registerReceiverAsUser", receiver, all, filter,
                            PERMISSION, null, Context.RECEIVER_EXPORTED);
                    NativeDeskHooks.log("desktop query receiver registered");
                });
            }
        });
    }
}
