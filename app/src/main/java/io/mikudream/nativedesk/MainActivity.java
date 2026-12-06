package io.mikudream.nativedesk;

import android.app.Activity;
import android.content.Intent;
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
    private HandsetPanelControl panel;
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
        android.content.SharedPreferences dock=DockService.dockPreferences(this);
        for(String[] opt:new String[][]{{DockService.HIDE_STATUS_BAR,"隐藏物理扩展桌面的系统状态栏"},{"autohide","Dock 闲置 3 秒后收起（悬停或点按展开）"}}){
            CheckBox box=new CheckBox(this); box.setText(opt[1]); box.setChecked(dock.getBoolean(opt[0],DockService.HIDE_STATUS_BAR.equals(opt[0])));
            box.setOnCheckedChangeListener((v,checked)->dock.edit().putBoolean(opt[0],checked).apply()); column.addView(box);
        }
        Button panelButton = new Button(this); column.addView(panelButton);
        TextView panelStatus = label(column,"",14);
        panel = new HandsetPanelControl(this,panelButton,panelStatus,-1);
        label(column,"黑屏只用黑色遮罩覆盖手机应用画面，不会关闭屏幕电源或改变锁屏时间。系统栏、键盘等仍可能显示。双击黑色区域或点按外屏 Dock 的「恢复」即可移除；锁屏后仍需正常解锁。",14);
        status = label(column,"",16); screens = new LinearLayout(this); screens.setOrientation(LinearLayout.VERTICAL); column.addView(screens);
        action(column,"刷新显示状态",this::refresh);
    }
    private void refresh() {
        if (screens == null || dm == null) return;
        screens.removeAllViews(); final int gen=++generation;
        String overlay="\nDock 悬浮窗：" + (Settings.canDrawOverlays(this)?"已允许":"未允许");
        status.setText("等待系统确认物理扩展屏。请确认模块作用域、已重启且选择了电脑模式。" + overlay);
        for (Display d: dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            monitorPreference(d, null, (pref, uniqueId) -> {
                if (generation != gen || isDestroyed() || isFinishing() || pref < 1 || uniqueId == null) return;
                action(screens,d.getName()+" · 已记住"+(pref==2?"镜像":"电脑")+" · 下次重新询问", () ->
                    new android.app.AlertDialog.Builder(this).setTitle("下次连接时重新询问？")
                    .setMessage("仅清除「"+d.getName()+"」的连接选择，不切换当前模式，也不会更改其他显示器。")
                    .setNegativeButton("取消",null).setPositiveButton("重新询问",(dialog,which) -> monitorPreference(d,uniqueId,(updated,id)->{
                        if(isDestroyed() || isFinishing())return;
                        Toast.makeText(this,updated==0?"已清除选择。请解锁手机，拔插显示器并选择电脑。":"未能确认更改，请刷新后重试。",Toast.LENGTH_LONG).show(); refresh();
                    })).show());
            });
            NativeOutput.confirm(this,d,ok->{
                if(!ok || generation!=gen || isDestroyed() || isFinishing())return;
                action(screens,"打开桌面 · " + d.getName() + " (#" + d.getDisplayId() + ")",() -> NativeOutput.confirm(this,d,ready->{ if(!ready || !DesktopActivity.open(this,d)) Toast.makeText(this,"外屏已断开或系统拒绝启动",Toast.LENGTH_SHORT).show(); }));
                status.setText("已识别系统扩展屏 · "+d.getName()+overlay);
            });
        }
    }
    private void monitorPreference(Display d, String expectedId, java.util.function.BiConsumer<Integer,String> done) {
        Intent request=new Intent("io.mikudream.nativedesk."+(expectedId==null?"QUERY_MONITOR":"RESET_MONITOR"))
                .setPackage("com.android.systemui").putExtra("displayId", d.getDisplayId());
        if(expectedId!=null) request.putExtra("uniqueId",expectedId);
        try { sendOrderedBroadcast(request,null,new android.content.BroadcastReceiver(){
            @Override public void onReceive(android.content.Context c, Intent ignored){
                Bundle data=getResultExtras(false); String id=data==null?null:data.getString("uniqueId"); int pref=-1;
                if(getResultCode()==RESULT_OK && id!=null && (expectedId==null || expectedId.equals(id))) {
                    String value=getResultData(); if("0".equals(value)||"1".equals(value)||"2".equals(value)) pref=Integer.parseInt(value);
                }
                done.accept(pref,id);
            }
        },main,RESULT_CANCELED,null,null); } catch(RuntimeException unavailable){ done.accept(-1,null); }
    }
    private boolean resumed;
    private final Runnable refreshDisplays = this::refresh;
    private void scheduleDisplayRefresh(int id) {
        // The list contains secondary displays only. Coalesce bursts during hotplug/mode changes.
        if (!resumed || id <= Display.DEFAULT_DISPLAY) return;
        if (!main.hasCallbacks(refreshDisplays)) main.postDelayed(refreshDisplays, 100);
    }
    @Override public void onResume(){ super.onResume(); resumed=true; dm.registerDisplayListener(this,main); refresh(); if(panel!=null)panel.start(); }
    @Override public void onPause(){ resumed=false; ++generation; main.removeCallbacks(refreshDisplays); if(panel!=null)panel.stop(); dm.unregisterDisplayListener(this); super.onPause(); }
    public void onDisplayAdded(int id){scheduleDisplayRefresh(id);} public void onDisplayChanged(int id){scheduleDisplayRefresh(id);} public void onDisplayRemoved(int id){scheduleDisplayRefresh(id);}
}
