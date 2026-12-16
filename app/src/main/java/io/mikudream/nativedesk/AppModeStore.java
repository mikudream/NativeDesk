package io.mikudream.nativedesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Point;
import android.graphics.Rect;
import android.view.Display;
import java.util.HashMap;
import java.util.Map;

/** Per-app launch windowing & PlatformCompat preferences for the external desktop. */
final class AppModeStore {
    static final int MODE_DEFAULT = 0;
    static final int MODE_LAND_FULL = 1;
    static final int MODE_PORT_COMPAT = 2;
    static final int MODE_FREEFORM = 3;

    private static final String PREFS = "app_modes";

    private AppModeStore() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static int getMode(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return MODE_DEFAULT;
        int m = prefs(ctx).getInt(pkg, MODE_DEFAULT);
        return (m >= MODE_DEFAULT && m <= MODE_FREEFORM) ? m : MODE_DEFAULT;
    }

    static void setMode(Context ctx, String pkg, int mode) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return;
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (mode <= MODE_DEFAULT || mode > MODE_FREEFORM) ed.remove(pkg);
        else ed.putInt(pkg, mode);
        ed.apply();
        SystemBridgeClient.setAppCompat(ctx, pkg, mode);
    }

    static Map<String, Integer> getAllModes(Context ctx) {
        HashMap<String, Integer> out = new HashMap<>();
        if (ctx == null) return out;
        for (Map.Entry<String, ?> e : prefs(ctx).getAll().entrySet()) {
            if (e.getValue() instanceof Integer v && v > MODE_DEFAULT && v <= MODE_FREEFORM) {
                out.put(e.getKey(), v);
            }
        }
        return out;
    }

    static void resetAll(Context ctx) {
        if (ctx == null) return;
        prefs(ctx).edit().clear().apply();
        SystemBridgeClient.resetAllAppCompat(ctx);
    }

    static String label(int mode) {
        return switch (mode) {
            case MODE_LAND_FULL -> "强制横屏全屏";
            case MODE_PORT_COMPAT -> "竖屏居中兼容";
            case MODE_FREEFORM -> "自由小窗";
            default -> "跟随系统默认";
        };
    }

    static String badge(int mode) {
        return switch (mode) {
            case MODE_LAND_FULL -> "全屏";
            case MODE_PORT_COMPAT -> "竖屏";
            case MODE_FREEFORM -> "小窗";
            default -> "";
        };
    }

    static Rect calcFreeformBounds(Display display) {
        Point size = new Point();
        if (display != null) display.getRealSize(size);
        int sw = Math.max(600, size.x);
        int sh = Math.max(600, size.y);
        boolean port = sh > sw;
        int w = Math.max(540, Math.min(sw - 120, Math.round(sw * (port ? 0.78f : 0.48f))));
        int h = Math.max(500, Math.min(sh - 120, Math.round(sh * (port ? 0.62f : 0.82f))));
        int left = (sw - w) / 2;
        int top = Math.max(24, (sh - h) / 2 - 16);
        return new Rect(left, top, left + w, top + h);
    }
}
