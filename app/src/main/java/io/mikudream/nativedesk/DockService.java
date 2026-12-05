package io.mikudream.nativedesk;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.MotionEvent;
import android.view.animation.OvershootInterpolator;
import android.util.TypedValue;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.LinkedHashSet;

/** Only a small user-authorized app shortcut strip on a confirmed external desktop. */
public final class DockService extends Service implements DisplayManager.DisplayListener, SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String STORE="dock", RECENT="recent", DISPLAY="physical_display", STOP="io.mikudream.nativedesk.STOP_DOCK", CHANNEL="external_dock";
    private static final int NOTIFICATION=1;
    private final Handler main=new Handler(Looper.getMainLooper());
    private int id=-1, generation;
    private boolean pending;
    private WindowManager wm;
    private LinearLayout strip;
    private DisplayManager dm;
    private String mountedKey;

    static void show(Context ctx, int displayId) {
        if (!Settings.canDrawOverlays(ctx) || displayId <= Display.DEFAULT_DISPLAY) return;
        try { ctx.startForegroundService(new Intent(ctx, DockService.class).putExtra(DISPLAY, displayId)); }
        catch (RuntimeException ignored) { /* app drawer still works without an overlay */ }
    }
    static void remember(Context ctx, ComponentName name) {
        SharedPreferences prefs=ctx.getSharedPreferences(STORE, MODE_PRIVATE);
        LinkedHashSet<String> recent=new LinkedHashSet<>(); recent.add(name.flattenToString());
        for (String entry : prefs.getString(RECENT, "").split("\n")) if (!entry.isEmpty() && recent.size()<4) recent.add(entry);
        prefs.edit().putString(RECENT, TextUtils.join("\n", recent)).apply();
    }
    @Override public void onCreate() {
        super.onCreate(); dm=getSystemService(DisplayManager.class);
        dm.registerDisplayListener(this, main);
        getSharedPreferences(STORE, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(this);
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"外屏 Dock",NotificationManager.IMPORTANCE_LOW));
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (intent==null || STOP.equals(intent.getAction())) { stopDock(); return START_NOT_STICKY; }
        int next=intent.getIntExtra(DISPLAY,-1);
        try {
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,DockService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Notification note=new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
                    .setContentTitle("NativeDesk · 外屏 Dock").setContentText("应用快捷方式显示在 Display #"+next)
                    .setOngoing(true).setOnlyAlertOnce(true).addAction(new Notification.Action.Builder(null,"关闭 Dock",stop).build()).build();
            startForeground(NOTIFICATION,note);
        } catch (RuntimeException denied) { stopDock(); return START_NOT_STICKY; }
        if (id!=next) { ++generation; pending=false; detach(); }
        id=next; checkOwnership();
        return START_NOT_STICKY;
    }
    private final Runnable audit=this::checkOwnership;
    private void checkOwnership() {
        Display d=target();
        if (d==null || !d.isValid() || !Settings.canDrawOverlays(this)) { stopDock(); return; }
        if (strip!=null && !DesktopActivity.valid(this,d)) detach();
        if (pending) return;
        pending=true;
        final int request=++generation;
        NativeOutput.confirm(this,d,ok->{
            if (request!=generation || id!=d.getDisplayId()) return;
            pending=false;
            if (!Boolean.TRUE.equals(ok)) { stopDock(); return; }
            if (refresh()) { main.removeCallbacks(audit); main.postDelayed(audit,3000); }
        });
    }
    private Display target() { return id>0 ? dm.getDisplay(id) : null; }
    private boolean refresh() {
        Display d=target();
        if (!DesktopActivity.valid(this,d) || !Settings.canDrawOverlays(this)) { stopDock(); return false; }
        String recent=getSharedPreferences(STORE,MODE_PRIVATE).getString(RECENT,"");
        String key=id+":"+recent;
        if (key.equals(mountedKey) && strip!=null && strip.isAttachedToWindow()) return true;
        detach();
        try {
            Context ctx=createDisplayContext(d).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null);
            wm=ctx.getSystemService(WindowManager.class); strip=new LinearLayout(ctx);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setGravity(Gravity.CENTER_VERTICAL);
            strip.setBaselineAligned(false);
            strip.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5));
            strip.setElevation(dp(ctx, 10));
            GradientDrawable dockBg = new GradientDrawable();
            dockBg.setColor(HyperUi.DOCK_BG);
            dockBg.setCornerRadius(dp(ctx, 22));
            dockBg.setStroke(1, HyperUi.DOCK_STROKE);
            strip.setBackground(dockBg);
            shortcut(ctx,"返回桌面",null);
            addBack(ctx);
            for (String entry:recent.split("\n")) {
                ComponentName c=ComponentName.unflattenFromString(entry); if(c==null) continue;
                try { ActivityInfo a=ctx.getPackageManager().getActivityInfo(c,0); if(a.enabled && a.exported) shortcut(ctx,a.loadLabel(ctx.getPackageManager()),c); }
                catch(PackageManager.NameNotFoundException removed) { /* stale shortcut */ }
            }
            strip.addView(new DockStatusTray(ctx));
            WindowManager.LayoutParams lp=new WindowManager.LayoutParams(-2,-2,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT);
            lp.gravity=Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL; lp.y=dp(ctx,8);
            lp.setTitle("NativeDesk shortcuts"); wm.addView(strip,lp); mountedKey=key;
            return true;
        } catch (RuntimeException rejectedOrRemoved) { stopDock(); return false; }
    }
    private void shortcut(Context ctx,CharSequence text,ComponentName component) {
        TextView b = makeDockBtn(ctx, text.toString(), component == null ? 0x2AFFFFFF : 0x22FFFFFF, Color.WHITE);
        b.setMaxEms(8); b.setEllipsize(TextUtils.TruncateAt.END);
        if (component == null) HyperUi.setStartIcon(b, HyperUi.ICON_APPS, Color.WHITE, 12.5f, 4f);
        else try {
            android.graphics.drawable.Drawable icon = ctx.getPackageManager().getActivityIcon(component);
            int size = dp(ctx,19); icon.setBounds(0,0,size,size);
            b.setCompoundDrawablesRelative(icon,null,null,null); b.setCompoundDrawablePadding(dp(ctx,4));
        } catch (PackageManager.NameNotFoundException ignored) {}
        attachTactilePress(b, 0.90f);
        b.setOnClickListener(v->{
            Display d=target(); if (!DesktopActivity.valid(this,d)) { stopDock(); return; }
            boolean opened=component==null ? DesktopActivity.open(ctx,d) : DesktopActivity.launchApp(ctx,d,component);
            if (!opened) android.widget.Toast.makeText(ctx,"无法在外屏启动",android.widget.Toast.LENGTH_SHORT).show();
        }); strip.addView(b);
    }
    private void addBack(Context ctx) {
        TextView b=makeDockBtn(ctx,"返回",0x22FFFFFF,Color.WHITE);
        HyperUi.setStartIcon(b, HyperUi.ICON_CHEVRON_LEFT, Color.WHITE, 12.5f, 4f);
        b.setContentDescription("外屏应用返回上一级"); attachTactilePress(b,0.9f);
        b.setOnClickListener(v->{
            Display d=target(); if (!DesktopActivity.valid(this,d)) { stopDock(); return; }
            Intent i=new Intent("io.mikudream.nativedesk.BACK_EXTERNAL").setPackage("com.android.systemui").putExtra("displayId",d.getDisplayId());
            b.setEnabled(false);
            try { sendOrderedBroadcast(i,null,new android.content.BroadcastReceiver(){
                @Override public void onReceive(Context c, Intent ignored){
                    b.setEnabled(true);
                    if (b.isAttachedToWindow() && getResultCode()!=android.app.Activity.RESULT_OK)
                        android.widget.Toast.makeText(ctx,"外屏未接收返回键，请确认已重启加载新版模块",android.widget.Toast.LENGTH_SHORT).show();
                }
            },main,android.app.Activity.RESULT_CANCELED,null,null); }
            catch(RuntimeException unavailable){ b.setEnabled(true); android.widget.Toast.makeText(ctx,"无法向外屏发送返回键",android.widget.Toast.LENGTH_SHORT).show(); }
        }); strip.addView(b);
    }
    private static void attachTactilePress(View v, float pressedScale) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            if (ev == null) return false;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                view.animate().cancel();
                view.animate().scaleX(pressedScale).scaleY(pressedScale).setDuration(80L).start();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel();
                view.animate().scaleX(1f).scaleY(1f).setDuration(165L)
                        .setInterpolator(new OvershootInterpolator(1.8f)).start();
            }
            return false;
        });
    }

    private static TextView makeDockBtn(Context ctx, String txt, int color, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(txt);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tv.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5));
        tv.setSingleLine(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(ctx, 13));
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(ctx, 3), 0, dp(ctx, 3), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static int dp(Context ctx,int n){return Math.round(ctx.getResources().getDisplayMetrics().density*n);}
    private void detach() { if (wm!=null && strip!=null) try {wm.removeViewImmediate(strip);} catch(RuntimeException ignored){} strip=null; wm=null; mountedKey=null; }
    private void stopDock() { ++generation; pending=false; main.removeCallbacks(audit); detach(); id=-1; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
    @Override public void onDisplayChanged(int changed) { if(changed==id && id>0) checkOwnership(); }
    @Override public void onDisplayRemoved(int removed) { if(removed==id) stopDock(); }
    @Override public void onDisplayAdded(int added) {}
    @Override public void onSharedPreferenceChanged(SharedPreferences prefs,String key) { if(RECENT.equals(key) && id>0) checkOwnership(); }
    @Override public IBinder onBind(Intent i) {return null;}
    @Override public void onDestroy() {++generation; id=-1; pending=false; main.removeCallbacksAndMessages(null); detach(); dm.unregisterDisplayListener(this); getSharedPreferences(STORE,MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(this); stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy();}
}
