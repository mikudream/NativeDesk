/* Adapted from HyperDesktop Unlock v1.12.14 DesktopModeHooks.
 * Copyright (c) 2026 Maurizio Laschi (the-marox). SPDX-License-Identifier: MIT
 */
package io.mikudream.nativedesk.hooks;

import android.view.Display;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import dalvik.system.DexFile;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** Only the desktop support gates: never disable enforceDeviceRestrictions in system_server. */
final class DesktopGates {
    private static final String[] CLASSES = {
        "com.android.wm.shell.desktopmode.DesktopModeStatus", "com.android.wm.shell.shared.desktopmode.DesktopModeStatus",
        "com.android.wm.shell.shared.desktopmode.DesktopState", "com.android.wm.shell.desktopmode.DesktopState",
        "com.android.window.flags.DesktopModeStatus", "android.window.DesktopModeFlags"
    };
    private static final List<String> SUPPORT = Arrays.asList("isDesktopModeSupported", "canEnterDesktopMode",
            "isDesktopModeForcedEnabled", "canShowDesktopModeDevOption", "canShowDesktopExperienceDevOption");
    private static final List<String> OVERRIDE = Arrays.asList("getToggleOverride", "getRawToggleOverride", "getToggleOverrideFromSystem");

    static void install(LoadPackageParam lp, boolean server) {
        Set<Class<?>> classes = new HashSet<>();
        List<Class<?>> interfaces = new ArrayList<>();
        for (String name : CLASSES) {
            Class<?> c = XposedHelpers.findClassIfExists(name, lp.classLoader);
            if (c != null) { classes.add(c); if (c.isInterface()) interfaces.add(c); }
        }
        // HyperOS 4 stable moves SystemUI's DesktopState behind a Kotlin interface. Hook only
        // its concrete WMShell implementations (not unrelated classes with similar method names).
        if (!server && !interfaces.isEmpty() && lp.appInfo != null && lp.appInfo.sourceDir != null) {
            DexFile dex = null;
            try {
                dex = new DexFile(lp.appInfo.sourceDir);
                for (Enumeration<String> e = dex.entries(); e.hasMoreElements();) {
                    String name = e.nextElement();
                    if (!(name.startsWith("com.android.wm.shell.") && name.contains("Desktop"))) continue;
                    try {
                        Class<?> c = Class.forName(name, false, lp.classLoader);
                        if (!Modifier.isAbstract(c.getModifiers())) for (Class<?> base : interfaces) {
                            if (base.isAssignableFrom(c)) { classes.add(c); break; }
                        }
                    } catch (Throwable notAvailable) { /* Optional platform dependency. */ }
                }
            } catch (Throwable t) { NativeDeskHooks.log("cannot inspect SystemUI gate implementations: " + t); }
            finally { if (dex != null) try { dex.close(); } catch (Throwable ignored) {} }
        }
        for (Class<?> c : classes) NativeDeskHooks.safe(c.getName(), () -> installClass(c, true));
        if (server) {
            Class<?> helper = XposedHelpers.findClassIfExists("com.android.server.wm.DesktopModeHelper", lp.classLoader);
            if (helper != null) installClass(helper, false);
        }
    }

    private static void installClass(Class<?> c, boolean allowGlobal) {
        int count = 0;
        for (Method m : c.getDeclaredMethods()) {
            if (Modifier.isAbstract(m.getModifiers()) || m.isBridge()) continue;
            String name = m.getName();
            if (m.getReturnType() == boolean.class && name.contains("Desktop") && name.endsWith("OnDisplay")) {
                int index = displayParameter(m);
                if (index < 0) continue;
                if (NativeDeskHooks.hook(m, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        Object arg = p.args[index];
                        int id = arg instanceof Display ? ((Display)arg).getDisplayId() : arg instanceof Integer ? (Integer)arg : -1;
                        if (id > Display.DEFAULT_DISPLAY) p.setResult(Boolean.TRUE);
                    }
                })) count++;
            } else if (allowGlobal && m.getReturnType() == boolean.class && SUPPORT.contains(name)) {
                if (force(m, Boolean.TRUE)) count++;
            } else if (allowGlobal && OVERRIDE.contains(name) && m.getReturnType().isEnum()) {
                for (Object value : m.getReturnType().getEnumConstants()) {
                    if ("OVERRIDE_ON".equals(((Enum<?>)value).name()) && force(m, value)) count++;
                }
            }
        }
        NativeDeskHooks.log(c.getName() + ": " + count + " desktop gates");
    }

    private static int displayParameter(Method m) {
        int id = -1;
        Class<?>[] types = m.getParameterTypes();
        for (int i = 0; i < types.length; i++) if (types[i] == Display.class) return i;
        for (int i = 0; i < types.length; i++) if (types[i] == int.class) {
            if (id != -1) return -1; // ambiguous display argument; leave the system decision alone
            id = i;
        }
        return id;
    }

    private static boolean force(Method m, Object value) {
        return NativeDeskHooks.hook(m, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) { p.setResult(value); }
        });
    }
}
