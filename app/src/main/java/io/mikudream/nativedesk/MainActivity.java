package io.mikudream.nativedesk;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.widget.*;

/** Setup and recovery UI only. Never creates, enables or projects a display. */
public final class MainActivity extends Activity implements DisplayManager.DisplayListener {
    private DisplayManager dm;
    private TextView status;
    private LinearLayout screens;
    private int generation;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int dp(int v) { return Math.round(getResources().getDisplayMetrics().density * v); }
    private TextView label(LinearLayout layout, String s, int size) {
        TextView v = new TextView(this); v.setText(s); v.setTextSize(size); v.setPadding(0,dp(8),0,dp(8)); layout.addView(v); return v;
    }
    private Button action(LinearLayout layout, String s, Runnable click) {
        Button b = new Button(this); b.setText(s); b.setOnClickListener(v -> click.run()); layout.addView(b); return b;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state); dm = getSystemService(DisplayManager.class);
        ScrollView scroll = new ScrollView(this); LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL); column.setPadding(dp(24),dp(32),dp(24),dp(28)); scroll.addView(column); setContentView(scroll);
        label(column,"NativeDesk · 原生扩展桌面",26);
        label(column,"在 LSPosed 启用 NativeDesk，作用域选择「系统框架」和「系统界面」，然后重启。不要同时启用其他外屏解锁模块或运行 ExtBridge 投射服务。",16);
        label(column,"连接支持 DP 的 USB-C 显示器，在系统连接窗口选择「电脑」。桌面只在物理扩展屏打开，Dock 需要悬浮窗权限。",16);
        action(column,"设置 Dock 悬浮窗权限",() -> { try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName()))); } catch(RuntimeException e){ Toast.makeText(this,"请在系统设置中授予悬浮窗权限",Toast.LENGTH_LONG).show(); } });
        action(column,"允许 Dock 通知",() -> { if(checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},1); });
        status = label(column,"",16); screens = new LinearLayout(this); screens.setOrientation(LinearLayout.VERTICAL); column.addView(screens);
        action(column,"刷新显示状态",this::refresh);
    }
    private void refresh() {
        if (screens == null || dm == null) return;
        screens.removeAllViews(); final int gen=++generation;
        String overlay="\nDock 悬浮窗：" + (Settings.canDrawOverlays(this)?"已允许":"未允许");
        status.setText("等待系统确认物理扩展屏。请确认模块作用域、已重启且选择了电脑模式。" + overlay);
        for (Display d: dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            NativeOutput.confirm(this,d,ok->{
                if(!ok || generation!=gen || isDestroyed() || isFinishing())return;
                action(screens,"打开桌面 · " + d.getName() + " (#" + d.getDisplayId() + ")",() -> NativeOutput.confirm(this,d,ready->{ if(!ready || !DesktopActivity.open(this,d)) Toast.makeText(this,"外屏已断开或系统拒绝启动",Toast.LENGTH_SHORT).show(); }));
                status.setText("已识别系统扩展屏："+screens.getChildCount()+overlay);
            });
        }
    }
    @Override public void onResume(){ super.onResume(); dm.registerDisplayListener(this,main); refresh(); }
    @Override public void onPause(){ dm.unregisterDisplayListener(this); super.onPause(); }
    public void onDisplayAdded(int id){refresh();} public void onDisplayChanged(int id){refresh();} public void onDisplayRemoved(int id){refresh();}
}
