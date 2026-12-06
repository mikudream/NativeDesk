package io.mikudream.nativedesk;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.MotionEvent;
import android.view.animation.OvershootInterpolator;
import android.util.TypedValue;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Only a small user-authorized app shortcut strip on a confirmed external desktop. */
public final class DockService extends Service implements DisplayManager.DisplayListener, SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String STORE="dock", DISPLAY="physical_display", STOP="io.mikudream.nativedesk.STOP_DOCK", CHANNEL="external_dock";
    private static final int NOTIFICATION=1;
    private final Handler main=new Handler(Looper.getMainLooper());
    private int id=-1, generation;
    private boolean pending;
    private WindowManager wm;
    private LinearLayout strip;
    private android.widget.HorizontalScrollView dockWindow;
    private DisplayManager dm;
    private boolean mounted;
    private View panel;
    private Panel panelType;
    private DockStatusTray tray;
    private HandsetPanelControl handset;
    private BlackoutSession blackout;

    /** One capability per mounted strip; a stale click cannot address a replacement display or user. */
    private final class BlackoutSession implements HandsetPanelControl.Session {
        private final int external = id;
        private final HandsetBlackoutWindow window = new HandsetBlackoutWindow(DockService.this,
                this::available, HandsetPanelControl::changed);
        @Override public int displayId() { return external; }
        @Override public boolean available() {
            if (this != blackout || external != id || !mounted || strip == null || !strip.isAttachedToWindow()) return false;
            try {
                Display phone = dm.getDisplay(Display.DEFAULT_DISPLAY);
                android.os.UserManager user = getSystemService(android.os.UserManager.class);
                android.os.PowerManager power = getSystemService(android.os.PowerManager.class);
                android.app.KeyguardManager lock = getSystemService(android.app.KeyguardManager.class);
                return user != null && user.isUserForeground() && user.isUserUnlocked()
                        && power != null && power.isInteractive() && lock != null && !lock.isKeyguardLocked()
                        && !lock.isDeviceLocked() && phone != null && phone.isValid() && phone.getState() == Display.STATE_ON
                        && Settings.canDrawOverlays(DockService.this) && DesktopActivity.valid(DockService.this, target());
            } catch (RuntimeException unavailable) { return false; }
        }
        @Override public boolean showing() { return window.isShowing(); }
        @Override public boolean setShowing(boolean show) {
            if (!available()) return false;
            if (show) return window.show(external);
            window.close(); return !window.isShowing();
        }
    }
    private void updateBlackout(boolean clear) {
        if (blackout != null && blackout.showing() && (clear || !blackout.available())) blackout.window.close();
        HandsetPanelControl.changed();
    }
    private final android.content.BroadcastReceiver handsetLifecycle = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            updateBlackout(Intent.ACTION_SCREEN_OFF.equals(action) || Intent.ACTION_USER_BACKGROUND.equals(action));
        }
    };
    private boolean trayPressed;
    private final Runnable dismissControl = () -> { if(panelType==Panel.CONTROL && !trayPressed) closePanel(); };
    static final String HIDE_STATUS_BAR="hide_external_status_bar";
    static SharedPreferences dockPreferences(Context ctx) {
        SharedPreferences prefs=ctx.getSharedPreferences(STORE,MODE_PRIVATE);
        if(prefs.contains("recent")) prefs.edit().remove("recent").apply();
        String previous="hide_external_icons";
        if(prefs.contains(previous)) {
            SharedPreferences.Editor edit=prefs.edit();
            if(!prefs.contains(HIDE_STATUS_BAR)) edit.putBoolean(HIDE_STATUS_BAR,prefs.getBoolean(previous,true));
            edit.remove(previous).apply();
        }
        return prefs;
    }
    private void statusBarSession(boolean hide) {
        if(id<=Display.DEFAULT_DISPLAY || !mounted)return;
        // SystemUI's dynamically registered receiver requires QUERY_DESKTOP from the sender.
        sendBroadcast(new Intent("io.mikudream.nativedesk.STATUS_BAR_SESSION").setPackage("com.android.systemui")
                .putExtra("displayId",id).putExtra("hideStatusBar",hide));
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
    @Override public void onCreate() {
        super.onCreate(); dm=getSystemService(DisplayManager.class);
        dm.registerDisplayListener(this, main);
        android.content.IntentFilter lifecycle = new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF);
        lifecycle.addAction(Intent.ACTION_SCREEN_ON); lifecycle.addAction(Intent.ACTION_USER_PRESENT);
        lifecycle.addAction(Intent.ACTION_USER_BACKGROUND); lifecycle.addAction(Intent.ACTION_USER_FOREGROUND);
        registerReceiver(handsetLifecycle, lifecycle, Context.RECEIVER_NOT_EXPORTED);
        dockPreferences(this).registerOnSharedPreferenceChangeListener(this);
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"外屏 Dock",NotificationManager.IMPORTANCE_LOW));
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (intent==null || STOP.equals(intent.getAction())) { stopDock(); return START_NOT_STICKY; }
        int next=intent.getIntExtra(DISPLAY,-1);
        try {
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,DockService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Notification note=new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
                    .setContentTitle("NativeDesk · 外屏 Dock").setContentText("外屏任务显示在 Display #"+next)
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
            if (refresh()) {
                statusBarSession(dockPreferences(this).getBoolean(HIDE_STATUS_BAR,true));
                // Reuse the Dock's existing physical-output audit; no handset IPC or renewal.
                updateBlackout(false);
                main.removeCallbacks(audit); main.postDelayed(audit,3000);
            }
        });
    }
    private Display target() { return id>0 ? dm.getDisplay(id) : null; }
    private boolean refresh() {
        Display d=target();
        if (!DesktopActivity.valid(this,d) || !Settings.canDrawOverlays(this)) { stopDock(); return false; }
        if (mounted && strip!=null && strip.isAttachedToWindow()) return true;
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
            addHome(ctx);
            addBack(ctx);
            TextView apps=makeDockBtn(ctx,"应用",0x22FFFFFF,Color.WHITE);
            HyperUi.setStartIcon(apps,HyperUi.ICON_SEARCH,Color.WHITE,13,4);
            attachTactilePress(apps,0.9f); apps.setOnClickListener(v->openPanel(ctx,Panel.APPS)); strip.addView(apps);
            TextView handsetButton=makeDockBtn(ctx,"手机屏幕",0x22FFFFFF,Color.WHITE);
            attachTactilePress(handsetButton,0.9f);
            strip.addView(handsetButton);
            handset=new HandsetPanelControl(ctx,handsetButton,null,id);
            divider(ctx);
            // Scroll long task lists independently so the tray remains reachable.
            android.widget.HorizontalScrollView taskViewport=new android.widget.HorizontalScrollView(ctx){
                @Override protected void onMeasure(int width,int height){
                    int available=getResources().getDisplayMetrics().widthPixels/3;
                    super.onMeasure(MeasureSpec.makeMeasureSpec(Math.max(1,available),MeasureSpec.AT_MOST),height);
                }
            };
            taskViewport.setHorizontalScrollBarEnabled(false);
            taskViewport.addView(new DockRunningApps(ctx,d),WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.WRAP_CONTENT);
            strip.addView(taskViewport);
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
            dockWindow.addView(strip); wm.addView(dockWindow,lp); mounted=true;
            blackout = new BlackoutSession();
            HandsetPanelControl.publish(blackout);
            strip.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                public void onViewAttachedToWindow(View v) { if (v == strip) updateBlackout(false); }
                public void onViewDetachedFromWindow(View v) { if (v == strip) updateBlackout(true); }
            });
            handset.start();
            return true;
        } catch (RuntimeException rejectedOrRemoved) { stopDock(); return false; }
    }
    private void divider(Context ctx) {
        View bar=new View(ctx); bar.setBackgroundColor(HyperUi.DOCK_STROKE);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(ctx,1),dp(ctx,20));
        lp.setMargins(dp(ctx,4),0,dp(ctx,4),0); strip.addView(bar,lp);
    }
    private void addHome(Context ctx) {
        TextView b=makeDockBtn(ctx,"桌面",0x2AFFFFFF,Color.WHITE);
        HyperUi.setStartIcon(b, HyperUi.ICON_APPS, Color.WHITE, 12.5f, 4f);
        attachTactilePress(b, 0.90f);
        b.setOnClickListener(v->{
            Display d=target(); if (!DesktopActivity.valid(this,d)) { stopDock(); return; }
            closePanel();
            boolean opened=DesktopActivity.open(ctx,d);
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
    enum Panel { CONTROL("控制中心"),APPS("应用"),TASKS("任务"),TOOLS("工具"),MEDIA("声音与媒体"); final String label; Panel(String label){this.label=label;} }
    private void openPanel(Context ctx, Panel type){
        boolean apps=type==Panel.APPS, acceptsKeyboard=apps || type==Panel.TOOLS;
        Display display=target(); if(wm==null || strip==null || !DesktopActivity.valid(this,display))return;
        closePanel(); compact(false); main.removeCallbacks(collapse);
        try {
            panel=switch(type){
                case CONTROL -> new ExbDockPanel(ctx,display,t->openPanel(ctx,t),this::closePanel);
                case APPS -> new DockAppsPanel(ctx,display,this::closePanel);
                case TASKS -> new ExternalTasks(ctx,display,this::closePanel);
                case TOOLS -> new DeskToolsPanel(ctx,this::closePanel);
                case MEDIA -> new DockMediaPanel(ctx,this::closePanel);
            };
            android.graphics.Rect bounds=wm.getCurrentWindowMetrics().getBounds();
            WindowManager.LayoutParams lp=new WindowManager.LayoutParams(Math.min(dp(ctx,apps?640:410),bounds.width()),Math.min(dp(ctx,apps?540:420),Math.max(dp(ctx,100),bounds.height()-dp(ctx,80))),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    (acceptsKeyboard?WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL:WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) | WindowManager.LayoutParams.FLAG_SECURE,PixelFormat.TRANSLUCENT);
            if(acceptsKeyboard) lp.softInputMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
            lp.gravity=Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL;
            lp.y=dp(ctx,66); lp.setTitle("NativeDesk "+type.name().toLowerCase(java.util.Locale.ROOT));
            if(type==Panel.CONTROL) {
                // Align the card's right edge with the tray, clamped inside the external display.
                lp.width=Math.min(bounds.width(),dp(ctx,354));
                lp.height=Math.min(lp.height,dp(ctx,338));
                int[] pos=new int[2]; tray.getLocationOnScreen(pos);
                lp.gravity=Gravity.BOTTOM|Gravity.LEFT;
                lp.x=Math.max(0,Math.min(bounds.width()-lp.width,pos[0]+tray.getWidth()-bounds.left-lp.width));
                lp.y=Math.max(dp(ctx,8),bounds.bottom-pos[1]+dp(ctx,8));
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
    private void detach() {
        BlackoutSession old = blackout;
        blackout = null;
        if (old != null) { HandsetPanelControl.withdraw(old); old.window.close(); }
        if(handset!=null){handset.stop(); handset=null;} statusBarSession(false); closePanel(); pointerInside=false; trayPressed=false; tray=null; dockGrip=null; main.removeCallbacks(collapse); if (wm!=null && dockWindow!=null) try {wm.removeViewImmediate(dockWindow);} catch(RuntimeException ignored){} dockWindow=null; strip=null; wm=null; mounted=false; }
    private void stopDock() { ++generation; pending=false; main.removeCallbacks(audit); detach(); id=-1; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
    @Override public void onDisplayChanged(int changed) {
        if (changed == Display.DEFAULT_DISPLAY) updateBlackout(false);
        if (changed == id && id > 0) { updateBlackout(false); checkOwnership(); }
    }
    @Override public void onDisplayRemoved(int removed) { if(removed==id) stopDock(); else updateBlackout(true); }
    @Override public void onDisplayAdded(int added) { updateBlackout(true); }
    @Override public void onSharedPreferenceChanged(SharedPreferences prefs,String key) { if(id>0){ if("autohide".equals(key)){ compact(false);scheduleCollapse(); } if(HIDE_STATUS_BAR.equals(key)){ if(!prefs.getBoolean(HIDE_STATUS_BAR,true)) statusBarSession(false); else checkOwnership(); } } }
    @Override public IBinder onBind(Intent i) {return null;}
    @Override public void onDestroy() {++generation; pending=false; detach(); id=-1; main.removeCallbacksAndMessages(null); dm.unregisterDisplayListener(this); unregisterReceiver(handsetLifecycle); getSharedPreferences(STORE,MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(this); stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy();}
}
