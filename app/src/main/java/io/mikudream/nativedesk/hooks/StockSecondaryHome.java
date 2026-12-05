/* Adapted from HyperDesktopUnlock v1.12.14 SecondaryHomeHooks (38cc394).
 * Copyright (c) 2026 Maurizio Laschi (the-marox). SPDX-License-Identifier: MIT
 */
package io.mikudream.nativedesk.hooks;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import java.util.List;
import android.os.UserHandle;
import android.view.Display;
import java.lang.reflect.Method;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** Prevent new Xiaomi secondary HOME tasks only; never remove a task or replace the phone HOME. */
final class StockSecondaryHome {
    private static final ComponentName DESK = new ComponentName("io.mikudream.nativedesk", "io.mikudream.nativedesk.DesktopActivity");
    static void install(LoadPackageParam lp) {
        if (!"android".equals(lp.packageName) || !"android".equals(lp.processName)) return;
        Class<?> controller = XposedHelpers.findClassIfExists("com.android.server.wm.ActivityStartController", lp.classLoader);
        Class<?> areaType = XposedHelpers.findClassIfExists("com.android.server.wm.TaskDisplayArea", lp.classLoader);
        Class<?> local = XposedHelpers.findClass("com.android.server.LocalServices", lp.classLoader);
        Class<?> pmType = XposedHelpers.findClass("android.content.pm.PackageManagerInternal", lp.classLoader);
        Class<?> umType = XposedHelpers.findClass("com.android.server.pm.UserManagerInternal", lp.classLoader);
        int count = 0;
        if (controller != null && areaType != null) for (Method m : controller.getDeclaredMethods()) {
            if (!"startHomeActivity".equals(m.getName()) || m.getReturnType() != void.class) continue;
            Class<?>[] a = m.getParameterTypes();
            // AOSP four-argument variant and the verified OS4.0.6 five-argument variant only.
            if ((a.length != 4 && !(a.length == 5 && a[4] == boolean.class)) || a[0] != Intent.class
                    || a[1] != ActivityInfo.class || a[2] != String.class || a[3] != areaType) continue;
            if (NativeDeskHooks.hook(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    ActivityInfo home = (ActivityInfo)p.args[1];
                    if (home == null || home.applicationInfo == null || !"com.miui.home".equals(home.packageName)
                            || !"com.miui.home.launcher.SecondaryDisplayLauncher".equals(home.name)) return;
                    try {
                        Object area = p.args[3];
                        int id = (Integer)XposedHelpers.callMethod(area, "getDisplayId");
                        if (id <= Display.DEFAULT_DISPLAY) return;
                        Object dc = XposedHelpers.callMethod(area, "getDisplayContent");
                        Object service = XposedHelpers.getObjectField(p.thisObject, "mService");
                        Object root = XposedHelpers.getObjectField(service, "mRootWindowContainer");
                        int user = XposedHelpers.getIntField(root, "mCurrentUser");
                        if (dc == null || dc != XposedHelpers.callMethod(root, "getDisplayContent", id) || user < 0
                                || user != (Integer)XposedHelpers.callStaticMethod(UserHandle.class, "getUserId", home.applicationInfo.uid)) return;
                        Object info = XposedHelpers.callMethod(dc, "getDisplayInfo");
                        if (XposedHelpers.getIntField(info, "displayId") != id || XposedHelpers.getIntField(info, "type") != 2
                                || XposedHelpers.getIntField(info, "state") != Display.STATE_ON
                                || (XposedHelpers.getIntField(info, "flags") & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) != Display.FLAG_PRESENTATION) return;
                        String uid = (String)XposedHelpers.getObjectField(info, "uniqueId");
                        // OS4.0.6 DMS propagates !mMirrorBuiltInDisplay to this logical display capability.
                        // Read WM's effective per-display snapshot. Never call a settings provider with WM locked.
                        if (uid == null || !uid.startsWith("local:") || !XposedHelpers.getBooleanField(info, "canHostTasks")) return;
                        Object phone = XposedHelpers.callMethod(root, "getDisplayContent", Display.DEFAULT_DISPLAY);
                        if (phone == null || (Boolean)XposedHelpers.callMethod(phone, "isKeyguardLocked")
                                || (Boolean)XposedHelpers.callMethod(dc, "isKeyguardLocked")) return;
                        Object um = XposedHelpers.callStaticMethod(local, "getService", umType);
                        if (!(Boolean)XposedHelpers.callMethod(um, "isUserUnlocked", user)) return;
                        Intent original = (Intent)p.args[0];
                        if (original == null || !Intent.ACTION_MAIN.equals(original.getAction()) || original.getSelector() != null
                                || !new ComponentName(home.packageName, home.name).equals(original.getComponent())) return;
                        // PackageManagerInternal queries the in-process snapshot, not a provider/remote PM.
                        Intent match = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_SECONDARY_HOME).setPackage(DESK.getPackageName());
                        Object pm = XposedHelpers.callStaticMethod(local, "getService", pmType);
                        List<?> candidates = (List<?>)XposedHelpers.callMethod(pm, "queryIntentActivities", match, null,
                                (long)PackageManager.MATCH_DEFAULT_ONLY, android.os.Process.SYSTEM_UID, user);
                        if (candidates == null || candidates.size() != 1 || !(candidates.get(0) instanceof ResolveInfo)) return;
                        ActivityInfo replacement = ((ResolveInfo)candidates.get(0)).activityInfo;
                        if (replacement == null || replacement.applicationInfo == null || !replacement.exported || !replacement.enabled
                                || !replacement.applicationInfo.enabled || replacement.permission != null
                                || (replacement.applicationInfo.flags & ApplicationInfo.FLAG_SUSPENDED) != 0
                                || !DESK.getPackageName().equals(replacement.packageName) || !DESK.getClassName().equals(replacement.name)
                                || user != (Integer)XposedHelpers.callStaticMethod(UserHandle.class, "getUserId", replacement.applicationInfo.uid)) return;
                        Intent launch = new Intent(original).setPackage(DESK.getPackageName()).setComponent(DESK);
                        launch.removeCategory(Intent.CATEGORY_HOME);
                        launch.addCategory(Intent.CATEGORY_SECONDARY_HOME);
                        NativeDeskHooks.log("stock secondary home redirected: display=" + id + " user=" + user);
                        p.args[0] = launch;
                        p.args[1] = replacement; // Keep Android's original HOME task creation, display, and lifecycle.
                    } catch (Throwable unknownRom) { /* Missing/ambiguous state: run the original method. */ }
                }
            })) count++;
        }
        NativeDeskHooks.log("stock secondary home launch guards: " + count);
    }

    private StockSecondaryHome() {}
}
