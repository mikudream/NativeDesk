/* Adapted from HyperDesktop Unlock v1.12.14 ConnectDialogHooks and LauncherHooks.
 * Copyright (c) 2026 Maurizio Laschi (the-marox). SPDX-License-Identifier: MIT
 */
package io.mikudream.nativedesk.hooks;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.Display;
import android.view.View;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import android.app.AndroidAppHelper;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** All state here lives in SystemUI only. Android delivers physical user input normally. */
final class ComputerChoice {
    private static final String MIRROR = "mirror_built_in_display";
    private static final String PACKAGE = "io.mikudream.nativedesk";
    private static final String VM = "com.android.systemui.display.ui.viewmodel.ConnectingDisplayViewModel";
    private static final HashMap<Integer, Launch> pending = new HashMap<>(); // main thread only

    static void installDialog(LoadPackageParam lp) {
        Class<?> cls = XposedHelpers.findClassIfExists("com.android.systemui.display.ui.view.ExternalDisplayConnectionDialogDelegate", lp.classLoader);
        if (cls == null) { NativeDeskHooks.log("connection dialog unavailable"); return; }
        for (Method m : cls.getDeclaredMethods()) if ("onCreate".equals(m.getName())) {
            NativeDeskHooks.hook(m, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    for (Object arg : p.args) if (arg instanceof Dialog) {
                        NativeDeskHooks.safe("Computer button layout", () -> reveal((Dialog)arg, p.thisObject));
                        return;
                    }
                }
            });
        }
    }

    private static void reveal(Dialog dialog, Object delegate) {
        Context ctx = dialog.getContext();
        int id = ctx.getResources().getIdentifier("start_desktop_mode", "id", "com.android.systemui");
        View button = id == 0 ? null : dialog.findViewById(id);
        if (button == null) try { button = (View) XposedHelpers.getObjectField(delegate, "desktopButton"); }
        catch (Throwable missing) { return; }
        if (button == null || (button.isShown() && button.hasOnClickListeners())) return;
        for (String field : new String[]{"onStartDesktopClickListener", "onStartDesktop"}) {
            Object listener;
            try { listener = XposedHelpers.getObjectField(delegate, field); } catch (Throwable missing) { continue; }
            if (!(listener instanceof View.OnClickListener)) continue;
            button.setOnClickListener((View.OnClickListener)listener); // Original checkbox/remember-choice flow.
            button.setEnabled(true);
            button.setFocusable(true);
            for (View v = button; v != null; v = v.getParent() instanceof View ? (View)v.getParent() : null)
                v.setVisibility(View.VISIBLE);
            return;
        }
        NativeDeskHooks.log("Computer button has no native listener; leaving it untouched");
    }

    static void installChoice(LoadPackageParam lp) {
        Class<?> cls = XposedHelpers.findClassIfExists(VM, lp.classLoader);
        int installed = 0;
        // Kotlin may expose a static access$... wrapper or a mangled instance method. Prefer
        // the implementation to avoid hooking both sides of the same suspend call.
        if (cls != null) for (boolean wrapper : new boolean[]{false, true}) {
          if (installed > 0) break;
          for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().contains("applyConnectionChoice") || Modifier.isStatic(m.getModifiers()) != wrapper) continue;
            Class<?>[] params = m.getParameterTypes();
            int receiver = -1, mirrorArg = -1;
            boolean ambiguous = false, fieldId = false;
            for (int i = 0; i < params.length; i++) {
                if (params[i] == boolean.class) { if (mirrorArg >= 0) ambiguous = true; mirrorArg = i; }
                // Do not depend on an unobfuscated interface name; require a unique getId():int.
                if (params[i] != cls) try {
                    if (params[i].getMethod("getId").getReturnType() == int.class) {
                        if (receiver >= 0) ambiguous = true;
                        receiver = i;
                    }
                } catch (NoSuchMethodException absent) {
                    // R8 on OS4.0.6.0.XPMCNXM inlines getId() into this known pending-display class.
                    if (!params[i].getName().equals("com.android.systemui.display.domain.interactor.ConnectedDisplayInteractorImpl$toInteractorPendingDisplay$1")) continue;
                    try {
                        java.lang.reflect.Field id = params[i].getDeclaredField("id");
                        if (id.getType() != int.class || Modifier.isStatic(id.getModifiers())) continue;
                        if (receiver >= 0) ambiguous = true;
                        receiver = i; fieldId = true;
                    } catch (NoSuchFieldException missing) { /* unsupported ROM */ }
                }
            }
            if (ambiguous || receiver < 0 || mirrorArg < 0) continue;
            final int targetArg = receiver, choiceArg = mirrorArg;
            final boolean readField = fieldId;
            if (NativeDeskHooks.hook(m, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    NativeDeskHooks.safe("connection choice", () -> {
                        // R8's synthetic coroutine re-entry may no longer carry the pending
                        // object; only the original call identifies the display unambiguously.
                        if (p.args[targetArg] == null || !(p.args[choiceArg] instanceof Boolean)) return;
                        int id = readField ? XposedHelpers.getIntField(p.args[targetArg], "id")
                                : (Integer) XposedHelpers.callMethod(p.args[targetArg], "getId");
                        NativeDeskHooks.log("connection choice: display=" + id + " mirror=" + p.args[choiceArg]);
                        if (id <= Display.DEFAULT_DISPLAY) return;
                        boolean mirror = (Boolean)p.args[choiceArg];
                        Handler h = new Handler(Looper.getMainLooper());
                        h.post(() -> NativeDeskHooks.safe("schedule desktop", () -> onChoice(h, id, mirror)));
                    });
                }
            })) installed++;
          }
        }
        NativeDeskHooks.log("native connection choice hooks: " + installed);
    }

    private static void onChoice(Handler h, int id, boolean mirror) {
        Launch previous = pending.get(id);
        if (!mirror && previous != null) return; // Coroutine re-entry, same pending connection.
        if (previous != null) { h.removeCallbacks(previous); pending.remove(id); }
        if (mirror) return;
        Context systemUi = AndroidAppHelper.currentApplication();
        if (systemUi == null) return;
        int user = currentUser();
        // Always use the actual foreground user's Secure namespace and activity launch.
        Object handle = XposedHelpers.callStaticMethod(UserHandle.class, "of", user);
        Context ctx = (Context) XposedHelpers.callMethod(systemUi, "createContextAsUser", handle, 0);
        if (ctx == null) return;
        // HyperOS 4 houji sometimes omits the SystemUI write after an explicit Computer choice.
        // Exactly one key and only here; never rewrite it later if the user changes back to Mirror.
        if (Settings.Secure.getInt(ctx.getContentResolver(), MIRROR, -1) == 1)
            Settings.Secure.putInt(ctx.getContentResolver(), MIRROR, 0);
        Launch next = new Launch(h, ctx, user, handle, id);
        pending.put(id, next);
        h.postDelayed(next, 750);
    }

    private static int currentUser() {
        return (Integer)XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser");
    }

    private static final class Launch implements Runnable {
        final Handler h; final Context ctx; final int user, id; final Object handle;
        final long deadline = SystemClock.uptimeMillis() + 12000;
        Launch(Handler h, Context ctx, int user, Object handle, int id) {
            this.h = h; this.ctx = ctx; this.user = user; this.handle = handle; this.id = id;
        }
        @Override public void run() {
            if (pending.get(id) != this) return;
            boolean retry = false;
            try {
                if (currentUser() != user || Settings.Secure.getInt(ctx.getContentResolver(), MIRROR, -1) != 0) return;
                DisplayManager dm = ctx.getSystemService(DisplayManager.class);
                Display d = dm == null ? null : dm.getDisplay(id);
                if (d == null || !d.isValid() || d.getState() != Display.STATE_ON) {
                    if (SystemClock.uptimeMillis() < deadline) retry = h.postDelayed(this, 400);
                    return;
                }
                if (d.getDisplayId() <= 0 || (Integer) XposedHelpers.callMethod(d, "getType") != 2
                        || (d.getFlags() & (Display.FLAG_PRESENTATION | Display.FLAG_PRIVATE)) != Display.FLAG_PRESENTATION) return;
                Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_SECONDARY_HOME)
                        .setClassName(PACKAGE, PACKAGE + ".DesktopActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ActivityOptions opts = ActivityOptions.makeBasic();
                opts.setLaunchDisplayId(id);
                XposedHelpers.callMethod(ctx, "startActivityAsUser", intent, opts.toBundle(), handle);
                NativeDeskHooks.log("requested secondary home on external display " + id);
            } catch (Throwable t) { NativeDeskHooks.log("secondary home not started: " + t); }
            finally { if (!retry && pending.get(id) == this) pending.remove(id); }
        }
    }
}
