package io.mikudream.nativedesk;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.view.Display;

/** Display targets are BORROWED: only the system can own a physical output. The backend
 * launches normal Android activities and never creates, resizes, projects or releases a display. */
final class NativeDesktopBackend {
    private NativeDesktopBackend() {}

    static boolean isActive(Context context, Display target) {
        return target != null && target.getDisplayId() > Display.DEFAULT_DISPLAY && NativeOutput.isDesktop(context, target);
    }

    static boolean openHome(Context context, Display target) {
        Intent home = new Intent(context, DesktopActivity.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_SECONDARY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return start(context, target, home, AppModeStore.MODE_LAND_FULL);
    }

    static boolean launchApp(Context context, Display target, ComponentName component) {
        return launchApp(context, target, component, -1);
    }

    static boolean launchApp(Context context, Display target, ComponentName component, int overrideMode) {
        if (component == null || !isActive(context, target)) return false;
        Intent app = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(component.getPackageName());
        try {
            for (ResolveInfo match : context.getPackageManager().queryIntentActivities(app, 0)) {
                ActivityInfo ai = match.activityInfo;
                if (ai == null || !ai.exported || !ai.enabled || !component.equals(new ComponentName(ai.packageName, ai.name))) continue;
                app.setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                int mode = overrideMode >= AppModeStore.MODE_DEFAULT ? overrideMode : AppModeStore.getMode(context, component.getPackageName());
                if (mode == AppModeStore.MODE_LAND_FULL || mode == AppModeStore.MODE_PORT_COMPAT) {
                    SystemBridgeClient.setAppCompat(context, component.getPackageName(), mode);
                }
                return start(context, target, app, mode);
            }
        } catch (RuntimeException unavailable) { /* app removed, output detached or OS policy rejected */ }
        return false;
    }

    static void openTouchpad(Context context, int displayId) {
        if (context == null || displayId <= Display.DEFAULT_DISPLAY) return;
        try {
            Intent i = new Intent(context, TouchpadActivity.class)
                    .putExtra(TouchpadActivity.EXTRA_DISPLAY_ID, displayId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ActivityOptions opts = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY);
            context.startActivity(i, opts.toBundle());
        } catch (RuntimeException ignored) {}
    }

    static void openHandsetMain(Context context) {
        if (context == null) return;
        try {
            Intent i = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ActivityOptions opts = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY);
            context.startActivity(i, opts.toBundle());
        } catch (RuntimeException ignored) {}
    }

    private static boolean start(Context context, Display target, Intent intent, int mode) {
        if (!isActive(context, target)) return false;
        try {
            ActivityOptions options = ActivityOptions.makeBasic().setLaunchDisplayId(target.getDisplayId());
            applyWindowingMode(options, target, mode);
            context.startActivity(intent, options.toBundle());
            return true;
        } catch (RuntimeException notAllowed) { return false; }
    }

    private static void applyWindowingMode(ActivityOptions options, Display target, int mode) {
        if (mode == AppModeStore.MODE_LAND_FULL || mode == AppModeStore.MODE_PORT_COMPAT) {
            options.setLaunchBounds(null);
            try { ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(options, 1); }
            catch (Throwable ignored) {}
        } else if (mode == AppModeStore.MODE_FREEFORM) {
            options.setLaunchBounds(AppModeStore.calcFreeformBounds(target));
            try { ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(options, 5); }
            catch (Throwable ignored) {}
        }
    }
}
