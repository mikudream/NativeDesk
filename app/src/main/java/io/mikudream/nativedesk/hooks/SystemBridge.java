package io.mikudream.nativedesk.hooks;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.app.WallpaperManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.Display;
import java.io.ByteArrayOutputStream;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import de.robv.android.xposed.XposedHelpers;

/** SystemUI-hosted privileged bridge for toggles, telemetry, min-brightness dim, wallpaper & widget bind. */
final class SystemBridge extends BroadcastReceiver implements DisplayManager.DisplayListener {
    private static final String UI = "com.android.systemui";
    private static final String APP = "io.mikudream.nativedesk";
    private static final String PERM = APP + ".permission.QUERY_DESKTOP";
    private static final String SYS_ACTION = APP + ".SYS_ACTION";
    private static final String TELEMETRY = APP + ".QUERY_TELEMETRY";
    private static final String WALLPAPER = APP + ".GET_WALLPAPER";
    private static final String GRANT_WIDGET = APP + ".GRANT_WIDGET_BIND";

    static final int SYS_WIFI = 1;
    static final int SYS_BT = 2;
    static final int SYS_AIRPLANE = 3;
    static final int SYS_POWER_SAVE = 4;
    static final int SYS_SCREEN_DIM = 6;

    private final Context ui;
    private final DisplayManager dm;
    private final Handler main = new Handler(Looper.getMainLooper());

    private boolean dimmed;
    private int dimDisplayId = Display.INVALID_DISPLAY;
    private int savedBrightMode = 0;
    private int savedBrightInt = 800;
    private float savedBrightFloat = -1f;
    private int cachedWpId;
    private byte[] cachedWpBytes;

    private SystemBridge(Context ui, DisplayManager dm) {
        this.ui = ui;
        this.dm = dm;
    }

    static void register(Context ui) {
        DisplayManager dm = ui.getSystemService(DisplayManager.class);
        if (dm == null) return;
        SystemBridge instance = new SystemBridge(ui, dm);
        Handler main = instance.main;
        dm.registerDisplayListener(instance, main);

        Object all = XposedHelpers.getStaticObjectField(UserHandle.class, "ALL");
        IntentFilter lifecycle = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        lifecycle.addAction("android.intent.action.USER_SWITCHED");
        XposedHelpers.callMethod(ui, "registerReceiverAsUser", new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                instance.restoreBrightness();
            }
        }, all, lifecycle, null, main, Context.RECEIVER_NOT_EXPORTED);

        IntentFilter filter = new IntentFilter(SYS_ACTION);
        filter.addAction(TELEMETRY);
        filter.addAction(WALLPAPER);
        filter.addAction(GRANT_WIDGET);
        XposedHelpers.callMethod(ui, "registerReceiverAsUser", instance, all, filter,
                PERM, main, Context.RECEIVER_EXPORTED);
        NativeDeskHooks.log("system bridge receiver registered");
    }

    @Override public void onDisplayAdded(int id) {}
    @Override public void onDisplayChanged(int id) {}
    @Override public void onDisplayRemoved(int id) {
        if (dimmed && (id == dimDisplayId || id == Display.DEFAULT_DISPLAY)) restoreBrightness();
    }

    @Override public void onReceive(Context c, Intent i) {
        if (!isOrderedBroadcast()) return;
        setResult(Activity.RESULT_CANCELED, null, null);
        try {
            if (i == null || !UI.equals(i.getPackage())) return;
            String action = i.getAction();
            if (!SYS_ACTION.equals(action) && !TELEMETRY.equals(action)
                    && !WALLPAPER.equals(action) && !GRANT_WIDGET.equals(action)) return;
            long age = SystemClock.elapsedRealtime() - i.getLongExtra("issued", -10_000L);
            if (age < 0 || age > 5000L) return;
            int current = (Integer) XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser");
            int sender = (Integer) XposedHelpers.callMethod(this, "getSendingUserId");
            if (current < 0 || sender != current) return;
            Object user = XposedHelpers.callStaticMethod(UserHandle.class, "of", current);
            Context uc = (Context) XposedHelpers.callMethod(c, "createContextAsUser", user, 0);
            KeyguardManager kg = uc.getSystemService(KeyguardManager.class);
            if (kg == null || kg.isDeviceLocked() || kg.isKeyguardLocked()) return;

            if (SYS_ACTION.equals(action)) {
                int type = i.getIntExtra("type", -1);
                int arg = i.getIntExtra("arg", -1);
                int dispId = i.getIntExtra("displayId", Display.INVALID_DISPLAY);
                Bundle out = handleSysAction(uc, type, arg, dispId);
                if (out != null) setResult(Activity.RESULT_OK, null, out);
                return;
            }
            if (TELEMETRY.equals(action)) {
                setResult(Activity.RESULT_OK, null, collectTelemetry(uc));
                return;
            }
            if (WALLPAPER.equals(action)) {
                boolean force = i.getBooleanExtra("force", false);
                Bundle out = loadWallpaper(uc, force);
                if (out != null) setResult(Activity.RESULT_OK, null, out);
                return;
            }
            if (GRANT_WIDGET.equals(action)) {
                if (grantWidgetBind(current)) setResultCode(Activity.RESULT_OK);
            }
        } catch (Throwable unavailable) { /* fail closed */ }
    }

    private Bundle handleSysAction(Context uc, int type, int arg, int dispId) {
        Bundle out = new Bundle();
        switch (type) {
            case SYS_WIFI -> {
                WifiManager wm = uc.getSystemService(WifiManager.class);
                if (wm == null) return null;
                boolean target = arg < 0 ? !wm.isWifiEnabled() : (arg == 1);
                boolean ok = Boolean.TRUE.equals(XposedHelpers.callMethod(wm, "setWifiEnabled", target));
                out.putBoolean("enabled", ok ? target : wm.isWifiEnabled());
                return ok ? out : null;
            }
            case SYS_BT -> {
                BluetoothManager bm = uc.getSystemService(BluetoothManager.class);
                BluetoothAdapter ba = bm == null ? null : bm.getAdapter();
                if (ba == null) return null;
                boolean target = arg < 0 ? !ba.isEnabled() : (arg == 1);
                boolean ok = Boolean.TRUE.equals(XposedHelpers.callMethod(ba, target ? "enable" : "disable"));
                out.putBoolean("enabled", target);
                return ok ? out : null;
            }
            case SYS_AIRPLANE -> {
                ConnectivityManager cm = uc.getSystemService(ConnectivityManager.class);
                boolean cur = Settings.Global.getInt(uc.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) != 0;
                boolean target = arg < 0 ? !cur : (arg == 1);
                if (cm == null) return null;
                XposedHelpers.callMethod(cm, "setAirplaneMode", target);
                out.putBoolean("enabled", target);
                return out;
            }
            case SYS_POWER_SAVE -> {
                PowerManager pm = uc.getSystemService(PowerManager.class);
                boolean cur = pm != null && pm.isPowerSaveMode();
                boolean target = arg < 0 ? !cur : (arg == 1);
                boolean ok = false;
                if (pm != null) {
                    try {
                        Object res = XposedHelpers.callMethod(pm, "setPowerSaveModeEnabled", target);
                        ok = !(res instanceof Boolean) || (Boolean) res;
                    } catch (Throwable ignored) {}
                }
                if (!ok) {
                    ok = Settings.Global.putInt(uc.getContentResolver(), "low_power", target ? 1 : 0);
                }
                out.putBoolean("enabled", target);
                return ok ? out : null;
            }
            case SYS_SCREEN_DIM -> {
                boolean wantDim = arg < 0 ? !dimmed : (arg == 1);
                boolean ok = wantDim ? applyMinBrightness(uc, dispId) : restoreBrightness();
                out.putBoolean("enabled", dimmed);
                return ok ? out : null;
            }
            default -> {
                return null;
            }
        }
    }

    private boolean applyMinBrightness(Context uc, int dispId) {
        try {
            if (!dimmed) {
                savedBrightMode = Settings.System.getInt(uc.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
                savedBrightInt = Settings.System.getInt(uc.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 800);
                try {
                    Object bf = XposedHelpers.callMethod(dm, "getBrightness", Display.DEFAULT_DISPLAY);
                    if (bf instanceof Float f && Float.isFinite(f) && f > 0f) savedBrightFloat = f;
                } catch (Throwable ignored) { savedBrightFloat = -1f; }
            }
            Settings.System.putInt(uc.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
            Settings.System.putInt(uc.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 1);
            try { XposedHelpers.callMethod(dm, "setBrightness", Display.DEFAULT_DISPLAY, 0.002f); }
            catch (Throwable ignored) {}
            dimmed = true;
            dimDisplayId = dispId;
            return true;
        } catch (Throwable denied) {
            return false;
        }
    }

    private boolean restoreBrightness() {
        if (!dimmed) return true;
        dimmed = false;
        dimDisplayId = Display.INVALID_DISPLAY;
        try {
            int current = (Integer) XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser");
            Context uc = ui;
            if (current >= 0) {
                Object user = XposedHelpers.callStaticMethod(UserHandle.class, "of", current);
                uc = (Context) XposedHelpers.callMethod(ui, "createContextAsUser", user, 0);
            }
            int restoreInt = Math.max(20, savedBrightInt > 1 ? savedBrightInt : 800);
            int restoreMode = savedBrightMode == 1 ? 1 : 0;
            Settings.System.putInt(uc.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, restoreInt);
            if (Float.isFinite(savedBrightFloat) && savedBrightFloat > 0.002f && savedBrightFloat <= 1f) {
                try { XposedHelpers.callMethod(dm, "setBrightness", Display.DEFAULT_DISPLAY, savedBrightFloat); }
                catch (Throwable ignored) {}
            }
            Settings.System.putInt(uc.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, restoreMode);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Bundle collectTelemetry(Context uc) {
        Bundle b = new Bundle();
        // 1. Wi-Fi
        boolean wifiEnabled = false;
        String wifiSsid = "", wifiDetail = "";
        try {
            WifiManager wm = uc.getSystemService(WifiManager.class);
            if (wm != null) {
                wifiEnabled = wm.isWifiEnabled();
                if (wifiEnabled) {
                    @SuppressWarnings("deprecation")
                    WifiInfo wi = wm.getConnectionInfo();
                    if (wi != null) {
                        String rawSsid = wi.getSSID();
                        if (rawSsid != null && !"<unknown ssid>".equals(rawSsid)) {
                            wifiSsid = rawSsid.replace("\"", "");
                        }
                        if (wi.getLinkSpeed() > 0) {
                            wifiDetail = wi.getLinkSpeed() + " Mbps · " + wi.getRssi() + " dBm";
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        b.putBoolean("wifiEnabled", wifiEnabled);
        b.putString("wifiSsid", wifiSsid);
        b.putString("wifiDetail", wifiDetail);

        // 2. Bluetooth
        boolean btEnabled = false;
        String btName = "";
        try {
            BluetoothManager bm = uc.getSystemService(BluetoothManager.class);
            BluetoothAdapter ba = bm == null ? null : bm.getAdapter();
            if (ba != null) {
                btEnabled = ba.isEnabled();
                if (btEnabled && bm != null) {
                    List<BluetoothDevice> devs = bm.getConnectedDevices(BluetoothProfile.A2DP);
                    if (devs != null && !devs.isEmpty()) btName = safeBtName(devs.get(0));
                    if (btName.isEmpty()) {
                        devs = bm.getConnectedDevices(BluetoothProfile.HEADSET);
                        if (devs != null && !devs.isEmpty()) btName = safeBtName(devs.get(0));
                    }
                }
            }
        } catch (Throwable ignored) {}
        b.putBoolean("btEnabled", btEnabled);
        b.putString("btName", btName);

        // 3. Airplane / Power Save / Dim
        boolean airOn = Settings.Global.getInt(uc.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) != 0;
        PowerManager pm = uc.getSystemService(PowerManager.class);
        b.putBoolean("airplaneOn", airOn);
        b.putBoolean("powerSaveOn", pm != null && pm.isPowerSaveMode());
        b.putBoolean("screenDimmed", dimmed);

        // 4. Audio output route
        b.putString("audioRoute", detectAudioRoute(uc, btName));

        // 5. MediaSession metadata (SystemUI holds MEDIA_CONTENT_CONTROL)
        fillMediaInfo(uc, b);

        // 6. Calendar upcoming events (next 48h)
        b.putString("calendarText", readCalendarEvents(uc));
        return b;
    }

    private static String safeBtName(BluetoothDevice dev) {
        if (dev == null) return "";
        try {
            String n = dev.getName();
            return n == null ? "" : n;
        } catch (SecurityException ignored) { return ""; }
    }

    private static String detectAudioRoute(Context uc, String btName) {
        try {
            AudioManager am = uc.getSystemService(AudioManager.class);
            if (am == null) return "本机扬声器";
            boolean hasHdmi = false, hasBt = false, hasUsb = false, hasWired = false;
            String extra = "";
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                if (d == null) continue;
                int tp = d.getType();
                if (tp == AudioDeviceInfo.TYPE_HDMI || tp == AudioDeviceInfo.TYPE_HDMI_ARC || tp == AudioDeviceInfo.TYPE_HDMI_EARC || tp == 10 || tp == 11) {
                    hasHdmi = true;
                } else if (tp == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || tp == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || tp == 26 || tp == 27) {
                    hasBt = true;
                    if (extra.isEmpty() && d.getProductName() != null) extra = d.getProductName().toString();
                } else if (tp == AudioDeviceInfo.TYPE_USB_DEVICE || tp == AudioDeviceInfo.TYPE_USB_HEADSET || tp == AudioDeviceInfo.TYPE_USB_ACCESSORY) {
                    hasUsb = true;
                } else if (tp == AudioDeviceInfo.TYPE_WIRED_HEADSET || tp == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) {
                    hasWired = true;
                }
            }
            if (hasBt) {
                String n = !btName.isEmpty() ? btName : extra;
                return n.isEmpty() ? "蓝牙音频设备" : ("蓝牙 · " + n);
            }
            if (hasUsb) return "USB-C 外置声卡";
            if (hasWired) return "有线耳机";
            if (hasHdmi) return "HDMI / DP 外接音频";
        } catch (Throwable ignored) {}
        return "本机扬声器";
    }

    private static void fillMediaInfo(Context uc, Bundle b) {
        String mPkg = "", mTitle = "", mArtist = "", mApp = "";
        int mState = 0;
        try {
            MediaSessionManager msm = uc.getSystemService(MediaSessionManager.class);
            List<MediaController> list = msm == null ? null : msm.getActiveSessions(null);
            if (list != null) {
                int bestScore = -1;
                for (MediaController mc : list) {
                    if (mc == null) continue;
                    String pkg = mc.getPackageName();
                    if (pkg == null || pkg.isEmpty() || "com.android.server.telecom".equals(pkg)) continue;
                    PlaybackState ps = mc.getPlaybackState();
                    int st = ps == null ? 0 : ps.getState();
                    int stateCode = st == PlaybackState.STATE_PLAYING ? 3
                            : (st == PlaybackState.STATE_PAUSED ? 2 : (st == PlaybackState.STATE_STOPPED ? 1 : 0));
                    MediaMetadata mm = mc.getMetadata();
                    String title = mm == null ? null : mm.getString(MediaMetadata.METADATA_KEY_TITLE);
                    String artist = mm == null ? null : mm.getString(MediaMetadata.METADATA_KEY_ARTIST);
                    if (title == null || title.trim().isEmpty()) continue;
                    int score = stateCode == 3 ? 30 : (stateCode == 2 ? 20 : 10);
                    if (score > bestScore) {
                        bestScore = score;
                        mPkg = pkg;
                        mState = stateCode;
                        mTitle = title.trim();
                        mArtist = artist == null ? "" : artist.trim();
                    }
                }
            }
            if (!mPkg.isEmpty()) {
                PackageManager pm = uc.getPackageManager();
                try { mApp = pm.getApplicationLabel(pm.getApplicationInfo(mPkg, 0)).toString(); }
                catch (PackageManager.NameNotFoundException ignored) { mApp = mPkg; }
            }
        } catch (Throwable ignored) {}
        b.putString("mediaPkg", mPkg);
        b.putString("mediaAppLabel", mApp);
        b.putInt("mediaState", mState);
        b.putString("mediaTitle", mTitle);
        b.putString("mediaArtist", mArtist);
    }

    private static String readCalendarEvents(Context uc) {
        try {
            Calendar cal = Calendar.getInstance();
            long now = cal.getTimeInMillis();
            cal.set(Calendar.HOUR_OF_DAY, 0);
            cal.set(Calendar.MINUTE, 0);
            cal.set(Calendar.SECOND, 0);
            long start = cal.getTimeInMillis();
            long end = start + 48L * 3600L * 1000L;
            Uri uri = Uri.parse("content://com.android.calendar/instances/when/" + start + "/" + end);
            StringBuilder sb = new StringBuilder();
            try (Cursor c = uc.getContentResolver().query(uri,
                    new String[]{"title", "begin", "allDay"}, null, null, "begin ASC")) {
                if (c != null) {
                    SimpleDateFormat tf = new SimpleDateFormat("HH:mm", Locale.CHINA);
                    SimpleDateFormat df = new SimpleDateFormat("MM/dd", Locale.CHINA);
                    int count = 0;
                    while (c.moveToNext() && count < 2) {
                        String title = c.getString(0);
                        long begin = c.getLong(1);
                        int allDay = c.getInt(2);
                        if (title == null || title.trim().isEmpty()) continue;
                        if (begin < now - 3600_000L && allDay == 0) continue;
                        if (sb.length() > 0) sb.append('\n');
                        String when = allDay == 1 ? (df.format(new Date(begin)) + " 全天") : tf.format(new Date(begin));
                        sb.append(when).append(' ').append(title.trim());
                        count++;
                    }
                }
            }
            return sb.length() > 0 ? sb.toString() : "近两日暂无日历日程";
        } catch (Throwable unavailable) {
            return "近两日暂无日历日程";
        }
    }

    private Bundle loadWallpaper(Context uc, boolean force) {
        Bitmap bmp = null;
        try {
            WallpaperManager wm = WallpaperManager.getInstance(uc);
            if (wm == null) return null;
            int wpId = wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM);
            if (!force && cachedWpBytes != null && wpId != 0 && wpId == cachedWpId) {
                Bundle hit = new Bundle();
                hit.putInt("wallpaperId", wpId);
                hit.putByteArray("jpeg", cachedWpBytes);
                return hit;
            }
            try (ParcelFileDescriptor pfd = wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)) {
                if (pfd != null) {
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, bounds);
                    int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
                    int sample = 1;
                    while (maxDim / sample > 1200) sample *= 2;
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    bmp = BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, opts);
                }
            } catch (Throwable ignored) {}
            if (bmp == null) {
                Drawable dr = wm.getDrawable();
                if (dr != null) {
                    int dw = Math.max(1, dr.getIntrinsicWidth()), dh = Math.max(1, dr.getIntrinsicHeight());
                    float sc = Math.min(1f, 960f / Math.max(dw, dh));
                    bmp = Bitmap.createBitmap(Math.max(1, Math.round(dw * sc)), Math.max(1, Math.round(dh * sc)), Bitmap.Config.ARGB_8888);
                    Canvas cv = new Canvas(bmp);
                    dr.setBounds(0, 0, bmp.getWidth(), bmp.getHeight());
                    dr.draw(cv);
                }
            }
            if (bmp == null) return null;
            int w = bmp.getWidth(), h = bmp.getHeight();
            if (Math.max(w, h) > 960) {
                float sc = 960f / Math.max(w, h);
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(w * sc)), Math.max(1, Math.round(h * sc)), true);
                if (scaled != bmp) { bmp.recycle(); bmp = scaled; }
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
            bmp.compress(Bitmap.CompressFormat.JPEG, 75, baos);
            cachedWpBytes = baos.toByteArray();
            cachedWpId = wpId;
            Bundle out = new Bundle();
            out.putInt("wallpaperId", wpId);
            out.putByteArray("jpeg", cachedWpBytes);
            return out;
        } catch (Throwable unavailable) {
            return null;
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                try { bmp.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    private static boolean grantWidgetBind(int userId) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder awB = (IBinder) sm.getMethod("getService", String.class).invoke(null, "appwidget");
            if (awB == null) return false;
            Class<?> stub = Class.forName("com.android.internal.appwidget.IAppWidgetService$Stub");
            Object aw = stub.getMethod("asInterface", IBinder.class).invoke(null, awB);
            if (aw == null) return false;
            aw.getClass().getMethod("setBindAppWidgetPermission", String.class, int.class, boolean.class)
                    .invoke(aw, APP, userId, true);
            Object has = aw.getClass().getMethod("hasBindAppWidgetPermission", String.class, int.class)
                    .invoke(aw, APP, userId);
            return Boolean.TRUE.equals(has);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
