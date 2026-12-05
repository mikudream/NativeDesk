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
    private android.widget.HorizontalScrollView dockWindow;
    private DisplayManager dm;
    private String mountedKey;
    private View panel;
    private Panel panelType;
    private DockStatusTray tray;
    private boolean trayPressed;
    private final Runnable dismissControl = () -> { if(panelType==Panel.CONTROL && !trayPressed) closePanel(); };
    private boolean notificationGesture, controlGesture, iconMask, blockPull;
    private static final String OPEN_CONTROL="io.mikudream.nativedesk.OPEN_EXTERNAL_CONTROL", OPEN_NOTIFICATIONS="io.mikudream.nativedesk.OPEN_EXTERNAL_NOTIFICATIONS";
    private final android.content.BroadcastReceiver fromSystemUi=new android.content.BroadcastReceiver(){
        @Override public void onReceive(Context c, Intent i){
            if(i==null || i.getIntExtra("displayId",-1)!=id || strip==null)return;
            if(OPEN_CONTROL.equals(i.getAction()) && controlGesture) openPanel(strip.getContext(),Panel.CONTROL,true);
            if(OPEN_NOTIFICATIONS.equals(i.getAction()) && notificationGesture) openPanel(strip.getContext(),Panel.NOTIFICATIONS);
        }
    };
    private void claimGesture(boolean enabled){
        if(id<=0)return;
        SharedPreferences prefs=getSharedPreferences(STORE,MODE_PRIVATE);
        boolean block=enabled && prefs.getBoolean("block_external_pulldown",true);
        boolean left=enabled && !block && prefs.getBoolean("notification_drag",false) && getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(new ComponentName(this, ExternalNotifications.class));
        boolean right=enabled && !block && prefs.getBoolean("control_drag",true);
        boolean hide=enabled && prefs.getBoolean("hide_external_icons",true);
        if(!block && !blockPull && !left && !right && !hide && !notificationGesture && !controlGesture && !iconMask)return;
        notificationGesture=left; controlGesture=right; iconMask=hide; blockPull=block;
        sendBroadcast(new Intent("io.mikudream.nativedesk.GESTURE_SESSION").setPackage("com.android.systemui").putExtra("displayId",id)
                .putExtra("enabled",block || left || right).putExtra("blockPullDown",block).putExtra("notificationsEnabled",left).putExtra("controlEnabled",right).putExtra("hideExternalIcons",hide));
    }
    private TextView dockGrip;
    private boolean pointerInside;
    private Runnable collapse = () -> { if(!pointerInside && panel==null) compact(true); };
    private void scheduleCollapse() {
        main.removeCallbacks(collapse);
        if(getSharedPreferences(STORE,MODE_PRIVATE).getBoolean("autohide",false) && !pointerInside && panel==null)
            main.postDelayed(collapse,3000);
    }
    private void compact(boolean hide) {
        if(strip==null || dockGrip==null) return;
        for(int i=0;i<strip.getChildCount();i++){ View v=strip.getChildAt(i); v.setVisibility((v==dockGrip)==hide?View.VISIBLE:View.GONE); }
    }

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
        android.content.IntentFilter panelActions=new android.content.IntentFilter(OPEN_NOTIFICATIONS); panelActions.addAction(OPEN_CONTROL);
        registerReceiver(fromSystemUi,panelActions,"android.permission.STATUS_BAR_SERVICE",main,Context.RECEIVER_EXPORTED);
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
        if (id!=next) { claimGesture(false); ++generation; pending=false; detach(); }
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
            if (refresh()) { claimGesture(true); main.removeCallbacks(audit); main.postDelayed(audit,3000); }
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
            wm=ctx.getSystemService(WindowManager.class); strip=new LinearLayout(ctx){
                @Override public boolean dispatchHoverEvent(MotionEvent event){
                    pointerInside=event.getActionMasked()!=MotionEvent.ACTION_HOVER_EXIT;
                    if(pointerInside) compact(false); scheduleCollapse(); return super.dispatchHoverEvent(event);
                }
                @Override public boolean dispatchTouchEvent(MotionEvent event){scheduleCollapse(); return super.dispatchTouchEvent(event);}
            };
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
            // ee4eca4 buildDockOverlay: home/back, native window controls, tasks, tray.
            // Tiling is a broker operation on existing tasks; it does not toggle SystemUI split.
            shortcut(strip,ctx,"桌面",null);
            addBack(ctx);
            TextView apps=makeDockBtn(ctx,"应用",0x22FFFFFF,Color.WHITE);
            HyperUi.setStartIcon(apps,HyperUi.ICON_SEARCH,Color.WHITE,13,4);
            attachTactilePress(apps,0.9f); apps.setOnClickListener(v->openPanel(ctx,Panel.APPS)); strip.addView(apps);
            TextView split=makeDockBtn(ctx,"分屏",0x22FFFFFF,Color.WHITE);
            split.setContentDescription("在此外屏左右平铺两个运行中的窗口，或退出分屏"); split.setFocusable(true);
            attachTactilePress(split,0.9f); split.setOnClickListener(v->openPanel(ctx,Panel.SPLIT)); strip.addView(split);
            divider(ctx);
            // Scroll long task lists independently so the tray remains reachable.
            android.widget.HorizontalScrollView taskViewport=new android.widget.HorizontalScrollView(ctx){
                @Override protected void onMeasure(int width,int height){
                    int available=getResources().getDisplayMetrics().widthPixels/3;
                    super.onMeasure(MeasureSpec.makeMeasureSpec(Math.max(1,available),MeasureSpec.AT_MOST),height);
                }
            };
            taskViewport.setHorizontalScrollBarEnabled(false);
            LinearLayout tasks=new LinearLayout(ctx); tasks.setGravity(Gravity.CENTER_VERTICAL);
            tasks.addView(new DockRunningApps(ctx,d)); taskViewport.addView(tasks); strip.addView(taskViewport);
            for (String entry:recent.split("\n")) {
                ComponentName c=ComponentName.unflattenFromString(entry); if(c==null) continue;
                try { ActivityInfo a=ctx.getPackageManager().getActivityInfo(c,0); if(a.enabled && a.exported) shortcut(tasks,ctx,a.loadLabel(ctx.getPackageManager()),c); }
                catch(PackageManager.NameNotFoundException removed) { /* stale shortcut */ }
            }
            divider(ctx);
            tray=new DockStatusTray(ctx); tray.setContentDescription("手机状态，打开或关闭控制中心"); tray.setFocusable(true);
            tray.setOnTouchListener((v,e)->{
                switch(e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: trayPressed=true; main.removeCallbacks(dismissControl); break;
                    case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: trayPressed=false; break;
                }
                return false;
            });
            tray.setOnClickListener(v->{ if(panelType==Panel.CONTROL) closePanel(); else openPanel(ctx,Panel.CONTROL); }); strip.addView(tray);
            dockGrip=makeDockBtn(ctx,"▴ Dock",0x22FFFFFF,Color.WHITE); strip.addView(dockGrip); dockGrip.setVisibility(View.GONE);
            dockGrip.setOnClickListener(v->{compact(false);scheduleCollapse();}); scheduleCollapse();
            WindowManager.LayoutParams lp=new WindowManager.LayoutParams(-2,-2,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT);
            lp.gravity=Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL; lp.y=dp(ctx,8);
            lp.setTitle("NativeDesk shortcuts");
            // Keep every control reachable even on narrow external screens with many tasks.
            dockWindow=new android.widget.HorizontalScrollView(ctx); dockWindow.setHorizontalScrollBarEnabled(false);
            dockWindow.addView(strip); wm.addView(dockWindow,lp); mountedKey=key;
            return true;
        } catch (RuntimeException rejectedOrRemoved) { stopDock(); return false; }
    }
    private void divider(Context ctx) {
        View bar=new View(ctx); bar.setBackgroundColor(HyperUi.DOCK_STROKE);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(ctx,1),dp(ctx,20));
        lp.setMargins(dp(ctx,4),0,dp(ctx,4),0); strip.addView(bar,lp);
    }
    private void shortcut(LinearLayout group,Context ctx,CharSequence text,ComponentName component) {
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
            closePanel();
            boolean opened=component==null ? DesktopActivity.open(ctx,d) : DesktopActivity.launchApp(ctx,d,component);
            if (!opened) android.widget.Toast.makeText(ctx,"无法在外屏启动",android.widget.Toast.LENGTH_SHORT).show();
        }); group.addView(b);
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
    enum Panel { CONTROL("控制中心"),APPS("应用"),TASKS("任务"),SPLIT("分屏"),TOOLS("工具"),NOTIFICATIONS("通知"),MEDIA("声音与媒体"); final String label; Panel(String label){this.label=label;} }
    private void openPanel(Context ctx, Panel type){ openPanel(ctx,type,false); }
    private void openPanel(Context ctx, Panel type, boolean fromTop){
        boolean notifications=type==Panel.NOTIFICATIONS, apps=type==Panel.APPS, acceptsKeyboard=apps || type==Panel.TOOLS;
        Display display=target(); if(wm==null || strip==null || !DesktopActivity.valid(this,display))return;
        closePanel(); compact(false); main.removeCallbacks(collapse);
        try {
            panel=switch(type){
                case CONTROL -> new ExbDockPanel(ctx,display,t->openPanel(ctx,t),this::closePanel);
                case APPS -> new DockAppsPanel(ctx,display,this::closePanel);
                case TASKS, SPLIT -> new ExternalTasks(ctx,display,this::closePanel,type==Panel.SPLIT);
                case TOOLS -> new DeskToolsPanel(ctx,this::closePanel);
                case MEDIA -> new DockMediaPanel(ctx,this::closePanel);
                case NOTIFICATIONS -> new NotificationPanel(ctx,this::closePanel);
            };
            android.graphics.Rect bounds=wm.getCurrentWindowMetrics().getBounds();
            WindowManager.LayoutParams lp=new WindowManager.LayoutParams(Math.min(dp(ctx,apps?640:410),bounds.width()),Math.min(dp(ctx,apps?540:420),Math.max(dp(ctx,100),bounds.height()-dp(ctx,80))),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    (acceptsKeyboard?WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL:WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) | WindowManager.LayoutParams.FLAG_SECURE,PixelFormat.TRANSLUCENT);
            if(acceptsKeyboard) lp.softInputMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
            lp.gravity=notifications?Gravity.TOP|Gravity.START:Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL;
            lp.y=dp(ctx,notifications?32:66); lp.setTitle("NativeDesk "+type.name().toLowerCase(java.util.Locale.ROOT));
            if(type==Panel.CONTROL) {
                // Align the card's right edge with the tray, clamped inside the external display.
                lp.width=Math.min(bounds.width(),dp(ctx,354));
                lp.height=Math.min(lp.height,dp(ctx,338));
                int[] pos=new int[2]; tray.getLocationOnScreen(pos);
                lp.gravity=Gravity.BOTTOM|Gravity.LEFT;
                lp.x=Math.max(0,Math.min(bounds.width()-lp.width,pos[0]+tray.getWidth()-bounds.left-lp.width));
                lp.y=Math.max(dp(ctx,8),bounds.bottom-pos[1]+dp(ctx,8));
                if(fromTop){ lp.gravity=Gravity.TOP|Gravity.RIGHT; lp.x=dp(ctx,8); lp.y=dp(ctx,32); }
                lp.height=Math.min(lp.height,Math.max(1,bounds.height()-lp.y));
                lp.flags|=WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
                panel.setOnTouchListener((v,e)->{
                    if(e.getActionMasked()==MotionEvent.ACTION_OUTSIDE && !trayPressed){main.removeCallbacks(dismissControl); main.postDelayed(dismissControl,100);}
                    return false;
                });
            }
            wm.addView(panel,lp); panelType=type;
            if(type==Panel.CONTROL) tray.setBackgroundTintList(android.content.res.ColorStateList.valueOf(HyperUi.HYPER_BLUE));
        } catch(RuntimeException unavailable){closePanel();}
    }
    private void closePanel(){main.removeCallbacks(dismissControl); panelType=null; if(tray!=null)tray.setBackgroundTintList(null); View old=panel; panel=null; if(old!=null && wm!=null)try{wm.removeViewImmediate(old);}catch(RuntimeException ignored){} scheduleCollapse();}
    private void detach() { closePanel(); pointerInside=false; trayPressed=false; tray=null; dockGrip=null; main.removeCallbacks(collapse); if (wm!=null && dockWindow!=null) try {wm.removeViewImmediate(dockWindow);} catch(RuntimeException ignored){} dockWindow=null; strip=null; wm=null; mountedKey=null; }
    private void stopDock() { claimGesture(false); ++generation; pending=false; main.removeCallbacks(audit); detach(); id=-1; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
    @Override public void onDisplayChanged(int changed) { if(changed==id && id>0) checkOwnership(); }
    @Override public void onDisplayRemoved(int removed) { if(removed==id) stopDock(); }
    @Override public void onDisplayAdded(int added) {}
    @Override public void onSharedPreferenceChanged(SharedPreferences prefs,String key) { if(id>0){ if("autohide".equals(key)){ compact(false);scheduleCollapse(); } if(RECENT.equals(key)||"notification_drag".equals(key)||"control_drag".equals(key)||"hide_external_icons".equals(key)||"block_external_pulldown".equals(key))checkOwnership(); } }
    @Override public IBinder onBind(Intent i) {return null;}
    @Override public void onDestroy() {claimGesture(false);unregisterReceiver(fromSystemUi);++generation; id=-1; pending=false; main.removeCallbacksAndMessages(null); detach(); dm.unregisterDisplayListener(this); getSharedPreferences(STORE,MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(this); stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy();}
}
