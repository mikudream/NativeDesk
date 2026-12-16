package io.mikudream.nativedesk;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Client wrappers for SystemUI and system_server ordered-broadcast brokers. */
final class SystemBridgeClient {
    private static final String UI = "com.android.systemui";
    private static final String SYS = "android";
    private static final String APP = "io.mikudream.nativedesk";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static final int SYS_WIFI = 1;
    static final int SYS_BT = 2;
    static final int SYS_AIRPLANE = 3;
    static final int SYS_POWER_SAVE = 4;
    static final int SYS_SCREEN_DIM = 6;

    static final class Telemetry {
        boolean valid, wifiEnabled, btEnabled, airplaneOn, powerSaveOn, screenDimmed;
        String wifiSsid = "", wifiDetail = "", btName = "", audioRoute = "";
        String mediaPkg = "", mediaAppLabel = "", mediaTitle = "", mediaArtist = "";
        int mediaState;
        String calendarText = "";
    }

    static final class Snapshot {
        final Bitmap bitmap;
        final Rect bounds;
        Snapshot(Bitmap bitmap, Rect bounds) { this.bitmap = bitmap; this.bounds = bounds; }
    }

    static final class SplitState {
        boolean active, portrait;
        int ratioPct = 50, slot0TaskId, slot1TaskId;
        String slot0Pkg = "", slot1Pkg = "", lastError = "";

        static SplitState fromBundle(Bundle b) {
            SplitState s = new SplitState();
            if (b == null) return s;
            s.active = b.getBoolean("active", false);
            s.portrait = b.getBoolean("portrait", false);
            s.ratioPct = b.getInt("ratioPct", 50);
            s.slot0TaskId = b.getInt("slot0TaskId", 0);
            s.slot1TaskId = b.getInt("slot1TaskId", 0);
            s.slot0Pkg = b.getString("slot0Pkg", "");
            s.slot1Pkg = b.getString("slot1Pkg", "");
            s.lastError = b.getString("lastError", "");
            return s;
        }
    }

    private SystemBridgeClient() {}

    private static void send(Context ctx, String pkg, String action, Consumer<Intent> fill,
                             BiConsumer<Boolean, Bundle> cb) {
        if (ctx == null) { if (cb != null) cb.accept(false, null); return; }
        Context app = ctx.getApplicationContext();
        Intent i = new Intent(APP + "." + action).setPackage(pkg).putExtra("issued", SystemClock.elapsedRealtime());
        if (fill != null) fill.accept(i);
        try {
            app.sendOrderedBroadcast(i, null, new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent ignored) {
                    if (cb != null) cb.accept(getResultCode() == Activity.RESULT_OK, getResultExtras(false));
                }
            }, MAIN, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException denied) {
            if (cb != null) cb.accept(false, null);
        }
    }

    static void execSysAction(Context ctx, int type, int arg, int displayId, BiConsumer<Boolean, Boolean> cb) {
        send(ctx, UI, "SYS_ACTION", i -> {
            i.putExtra("type", type);
            i.putExtra("arg", arg);
            i.putExtra("displayId", displayId);
        }, (ok, b) -> {
            if (cb != null) cb.accept(ok, b != null && b.getBoolean("enabled", false));
        });
    }

    static void setScreenDim(Context ctx, int displayId, boolean dim) {
        execSysAction(ctx, SYS_SCREEN_DIM, dim ? 1 : 0, displayId, null);
    }

    static void queryTelemetry(Context ctx, Consumer<Telemetry> cb) {
        send(ctx, UI, "QUERY_TELEMETRY", null, (ok, b) -> {
            Telemetry t = new Telemetry();
            if (ok && b != null) {
                t.valid = true;
                t.wifiEnabled = b.getBoolean("wifiEnabled", false);
                t.wifiSsid = b.getString("wifiSsid", "");
                t.wifiDetail = b.getString("wifiDetail", "");
                t.btEnabled = b.getBoolean("btEnabled", false);
                t.btName = b.getString("btName", "");
                t.airplaneOn = b.getBoolean("airplaneOn", false);
                t.powerSaveOn = b.getBoolean("powerSaveOn", false);
                t.screenDimmed = b.getBoolean("screenDimmed", false);
                t.audioRoute = b.getString("audioRoute", "");
                t.mediaPkg = b.getString("mediaPkg", "");
                t.mediaAppLabel = b.getString("mediaAppLabel", "");
                t.mediaState = b.getInt("mediaState", 0);
                t.mediaTitle = b.getString("mediaTitle", "");
                t.mediaArtist = b.getString("mediaArtist", "");
                t.calendarText = b.getString("calendarText", "");
            }
            if (cb != null) cb.accept(t);
        });
    }

    static void getWallpaper(Context ctx, boolean force, Consumer<byte[]> cb) {
        send(ctx, UI, "GET_WALLPAPER", i -> i.putExtra("force", force), (ok, b) -> {
            if (cb != null) cb.accept(ok && b != null ? b.getByteArray("jpeg") : null);
        });
    }

    static void grantWidgetBind(Context ctx, Consumer<Boolean> cb) {
        send(ctx, UI, "GRANT_WIDGET_BIND", null, (ok, b) -> {
            if (cb != null) cb.accept(ok);
        });
    }

    static void setAppCompat(Context ctx, String pkg, int mode) {
        if (pkg == null || pkg.isEmpty()) return;
        send(ctx, SYS, "SET_APP_COMPAT", i -> {
            i.putExtra("pkg", pkg);
            i.putExtra("mode", mode);
        }, null);
    }

    static void resetAllAppCompat(Context ctx) {
        send(ctx, SYS, "RESET_ALL_APP_COMPAT", null, null);
    }

    static void switchInputDisplay(Context ctx, int externalDisplayId, int targetDisplayId, Consumer<Integer> cb) {
        send(ctx, SYS, "SWITCH_INPUT_DISPLAY", i -> {
            i.putExtra("client", "dock");
            i.putExtra("displayId", externalDisplayId);
            i.putExtra("targetDisplayId", targetDisplayId);
        }, (ok, b) -> {
            if (cb != null) cb.accept(ok && b != null ? b.getInt("inputDisplayId", -1) : -1);
        });
    }

    static void getTaskSnapshot(Context ctx, int displayId, String handle, Consumer<Snapshot> cb) {
        send(ctx, SYS, "GET_TASK_SNAPSHOT", i -> {
            i.putExtra("client", "dock");
            i.putExtra("displayId", displayId);
            i.putExtra("handle", handle);
        }, (ok, b) -> {
            if (cb == null) return;
            if (!ok || b == null) { cb.accept(null); return; }
            byte[] jpeg = b.getByteArray("jpeg");
            Bitmap bmp = (jpeg != null && jpeg.length > 0) ? BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length) : null;
            Rect r = new Rect(b.getInt("left", 0), b.getInt("top", 0), b.getInt("right", 0), b.getInt("bottom", 0));
            cb.accept(bmp != null || !r.isEmpty() ? new Snapshot(bmp, r) : null);
        });
    }

    static void tilePair(Context ctx, int displayId, String handle0, String handle1, int ratioPct, Consumer<Boolean> cb) {
        send(ctx, SYS, "TILE_EXTERNAL_PAIR", i -> {
            i.putExtra("client", "dock");
            i.putExtra("displayId", displayId);
            i.putExtra("handle0", handle0);
            i.putExtra("handle1", handle1);
            i.putExtra("ratioPct", ratioPct);
        }, (ok, b) -> { if (cb != null) cb.accept(ok); });
    }

    static void assignSplitSlot(Context ctx, int displayId, int slot, String pkg, String cls, int taskId,
                                int ratioPct, Consumer<Boolean> cb) {
        send(ctx, SYS, "ASSIGN_SPLIT_SLOT", i -> {
            i.putExtra("client", "dock");
            i.putExtra("displayId", displayId);
            i.putExtra("slot", slot);
            i.putExtra("pkg", pkg);
            if (cls != null && !cls.isEmpty()) i.putExtra("cls", cls);
            if (taskId > 0) i.putExtra("taskId", taskId);
            i.putExtra("ratioPct", ratioPct);
        }, (ok, b) -> { if (cb != null) cb.accept(ok); });
    }

    static void updateSplitRatio(Context ctx, int displayId, int ratioPct, Consumer<Boolean> cb) {
        send(ctx, SYS, "UPDATE_SPLIT_RATIO", i -> {
            i.putExtra("client", "dock");
            i.putExtra("displayId", displayId);
            i.putExtra("ratioPct", ratioPct);
        }, (ok, b) -> { if (cb != null) cb.accept(ok); });
    }

    static void swapSplitPair(Context ctx, int displayId, Consumer<Boolean> cb) {
        send(ctx, SYS, "SWAP_SPLIT_PAIR", i -> {
            i.putExtra("client", "dock");
            i.putExtra("displayId", displayId);
        }, (ok, b) -> { if (cb != null) cb.accept(ok); });
    }

    static void exitSplitPair(Context ctx, int displayId, Consumer<Boolean> cb) {
        send(ctx, SYS, "EXIT_EXTERNAL_PAIR", i -> {
            i.putExtra("client", "dock");
            i.putExtra("displayId", displayId);
        }, (ok, b) -> { if (cb != null) cb.accept(ok); });
    }

    static void getSplitState(Context ctx, int displayId, Consumer<SplitState> cb) {
        send(ctx, SYS, "GET_SPLIT_STATE", i -> {
            i.putExtra("client", "dock");
            i.putExtra("displayId", displayId);
        }, (ok, b) -> {
            if (cb != null) cb.accept(ok ? SplitState.fromBundle(b) : new SplitState());
        });
    }
}
