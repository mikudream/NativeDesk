/* Adapted from HyperDesktop Unlock v1.12.14 (38cc39452f6b52da358f7b77c2e2a78e58c882fa).
 * Copyright (c) 2026 Maurizio Laschi (the-marox). SPDX-License-Identifier: MIT
 */
package io.mikudream.nativedesk.hooks;

import android.os.Build;
import java.lang.reflect.Method;
import java.util.Locale;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** No daemon, zygote-wide hooks, module context or shared cross-process state. */
public final class NativeDeskHooks implements IXposedHookLoadPackage {
    @Override public void handleLoadPackage(LoadPackageParam lp) {
        if (Build.VERSION.SDK_INT < 37) return;
        String maker = (Build.MANUFACTURER + " " + Build.BRAND).toLowerCase(Locale.ROOT);
        if (!(maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco"))) return;
        boolean server = "android".equals(lp.packageName) && "android".equals(lp.processName);
        boolean ui = "com.android.systemui".equals(lp.packageName) && lp.packageName.equals(lp.processName);
        if (!server && !ui) return;
        safe("desktop gates", () -> DesktopGates.install(lp, server));
        if (server) {
            safe("stock secondary home", () -> StockSecondaryHome.install(lp));
            safe("external tasks", () -> DesktopQuery.installFocusGuard(lp));
            safe("mirror policy", () -> installPolicy(lp));
            safe("mirror settings guard", () -> guardReset(android.provider.Settings.Secure.class, true));
            safe("desktop settings guard", () -> guardReset(android.provider.Settings.Global.class, false));
        }
        if (ui) {
            safe("external status window", () -> ExternalStatusBar.install(lp));
            safe("Computer button", () -> ComputerChoice.installDialog(lp));
            safe("reopen mode picker", () -> ModePrompt.install(lp));
            safe("Computer choice", () -> ComputerChoice.installChoice(lp));
            safe("desktop state query", () -> DesktopQuery.install(lp));
        }
    }

    private static void installPolicy(LoadPackageParam lp) {
        Class<?> policy = XposedHelpers.findClassIfExists("com.android.server.display.SecondaryDisplayPolicy", lp.classLoader);
        if (policy == null) { log("OEM mirror policy absent"); return; }
        int count = 0;
        for (Method m : policy.getDeclaredMethods()) {
            if (!"forceEnableMirrorBuiltInDisplaySettingIfNeeded".equals(m.getName()) && !"enableMirrorBuiltInDisplaySetting".equals(m.getName())) continue;
            Class<?> rt = m.getReturnType();
            if (rt != void.class && rt != int.class && rt != boolean.class) continue;
            final Object neutral = rt == void.class ? null : rt == int.class ? (Object) Integer.valueOf(0) : Boolean.FALSE;
            if (hook(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) { p.setResult(neutral); }
            })) count++;
        }
        // Target only Xiaomi's forced reset. User-initiated SystemUI/Settings writes remain intact.
        log("installed OEM mirror policy hooks: " + count);
    }

    // Adapted from upstream SettingsGuardHooks, narrowed to the OEM policy call stack.
    // SystemUI, Settings, shell and unrelated framework writes keep their original behavior.
    private static void guardReset(Class<?> table, boolean secure) {
        for (Method m : table.getDeclaredMethods()) {
            Class<?>[] args = m.getParameterTypes();
            if (!(m.getName().startsWith("putInt") || m.getName().startsWith("putString"))
                    || m.getReturnType() != boolean.class || args.length < 3
                    || args[0] != android.content.ContentResolver.class || args[1] != String.class) continue;
            hook(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    String key = (String)p.args[1];
                    if (!(secure ? "mirror_built_in_display".equals(key) : "force_desktop_mode_on_external_displays".equals(key)
                            || "enable_freeform_support".equals(key))) return;
                    if (!(secure ? "1" : "0").equals(String.valueOf(p.args[2]))) return;
                    for (StackTraceElement f : Thread.currentThread().getStackTrace()) {
                        if (f.getClassName().startsWith("com.android.server.display.SecondaryDisplayPolicy")) {
                            p.setResult(Boolean.TRUE); return;
                        }
                    }
                }
            });
        }
    }

    static boolean hook(Method m, XC_MethodHook callback) {
        try { XposedBridge.hookMethod(m, callback); return true; }
        catch (Throwable t) { log("skip " + m.getName() + ": " + t); return false; }
    }
    static void safe(String part, Runnable install) {
        try { install.run(); } catch (Throwable t) { log("skip " + part + ": " + t); }
    }
    static void log(String msg) {
        XposedBridge.log("NativeDesk: " + msg);
        try { android.util.Log.i("NativeDesk", msg); } catch (Throwable ignored) {}
    }
}
