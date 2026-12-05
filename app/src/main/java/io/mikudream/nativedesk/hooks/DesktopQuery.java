package io.mikudream.nativedesk.hooks;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.Display;
import java.lang.reflect.Method;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** Read-only foreground-user desktop attestation. A hidden Secure setting isn't app-readable. */
final class DesktopQuery {
    private static final String UI = "com.android.systemui";
    private static final String APP = "io.mikudream.nativedesk";
    private static final String ACTION = APP + ".QUERY_DESKTOP";
    private static final String PERMISSION = APP + ".permission.QUERY_DESKTOP";
    static void install(LoadPackageParam lp) throws RuntimeException {
        Class<?> cls = XposedHelpers.findClassIfExists("com.android.systemui.SystemUIApplication", lp.classLoader);
        if (cls == null) return;
        Method onCreate;
        try { onCreate = cls.getDeclaredMethod("onCreate"); } catch (NoSuchMethodException absent) { return; }
        NativeDeskHooks.hook(onCreate, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable()) return;
                NativeDeskHooks.safe("register desktop query", () -> {
                    Context ui = (Context)p.thisObject;
                    BroadcastReceiver receiver = new BroadcastReceiver() {
                        @Override public void onReceive(Context c, Intent i) {
                            if (!isOrderedBroadcast()) return;
                            setResultCode(Activity.RESULT_CANCELED);
                            try {
                                if (i == null || !ACTION.equals(i.getAction()) || !UI.equals(i.getPackage())) return;
                                int id = i.getIntExtra("displayId", -1);
                                if (id <= 0) return;
                                int current = (Integer)XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser");
                                int sender = (Integer)XposedHelpers.callMethod(this, "getSendingUserId");
                                if (current != sender) return;
                                Object user = XposedHelpers.callStaticMethod(UserHandle.class, "of", current);
                                Context uc = (Context)XposedHelpers.callMethod(c, "createContextAsUser", user, 0);
                                DisplayManager dm = uc.getSystemService(DisplayManager.class);
                                Display d = dm == null ? null : dm.getDisplay(id);
                                if (d != null && d.isValid() && d.getDisplayId() == id && d.getState() == Display.STATE_ON
                                        && (Integer)XposedHelpers.callMethod(d, "getType") == 2
                                        && (d.getFlags() & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) == Display.FLAG_PRESENTATION
                                        && Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1) == 0)
                                    setResultCode(Activity.RESULT_OK);
                            } catch (Throwable unavailable) { /* fail closed */ }
                        }
                    };
                    // SystemUI commonly runs as user 0 even for a secondary foreground user.
                    Object all = XposedHelpers.getStaticObjectField(UserHandle.class, "ALL");
                    XposedHelpers.callMethod(ui, "registerReceiverAsUser", receiver, all, new IntentFilter(ACTION),
                            PERMISSION, null, Context.RECEIVER_EXPORTED);
                    NativeDeskHooks.log("desktop query receiver registered");
                });
            }
        });
    }
}
