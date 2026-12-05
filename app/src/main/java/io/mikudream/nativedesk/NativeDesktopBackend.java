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
        Intent home=new Intent(context, DesktopActivity.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_SECONDARY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return start(context,target,home);
    }
    static boolean launchApp(Context context, Display target, ComponentName component) {
        if (component==null || !isActive(context,target)) return false;
        Intent app=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(component.getPackageName());
        try {
            for(ResolveInfo match:context.getPackageManager().queryIntentActivities(app,0)) {
                ActivityInfo ai=match.activityInfo;
                if(ai==null || !ai.exported || !ai.enabled || !component.equals(new ComponentName(ai.packageName,ai.name)))continue;
                app.setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (!start(context,target,app)) return false;
                DockService.remember(context,component); return true;
            }
        } catch(RuntimeException unavailable) { /* app removed, output detached or OS policy rejected */ }
        return false;
    }
    private static boolean start(Context context, Display target, Intent intent) {
        if(!isActive(context,target))return false;
        try {
            ActivityOptions options=ActivityOptions.makeBasic().setLaunchDisplayId(target.getDisplayId());
            context.startActivity(intent, options.toBundle()); return true;
        } catch(RuntimeException notAllowed) { return false; } // No retry on phone, no force-resize/task migration.
    }
}
