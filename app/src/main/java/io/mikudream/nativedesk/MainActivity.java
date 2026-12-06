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
    private TextView status, pickerStatus;
    private Button pickerButton;
    private android.app.AlertDialog pickerDialog;
    private int pickerGeneration;
    private Runnable pickerTimeout;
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
        pickerButton = action(column,"重新选择桌面 / 镜像模式",this::listModeMonitors);
        pickerStatus = label(column,"请先连接物理外屏，再点按上方按钮。",14);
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
            NativeOutput.confirm(this,d,ok->{
                if(!ok || generation!=gen || isDestroyed() || isFinishing())return;
                action(screens,"打开桌面 · " + d.getName() + " (#" + d.getDisplayId() + ")",() -> NativeOutput.confirm(this,d,ready->{ if(!ready || !DesktopActivity.open(this,d)) Toast.makeText(this,"外屏已断开或系统拒绝启动",Toast.LENGTH_SHORT).show(); }));
                status.setText("已识别系统扩展屏 · "+d.getName()+overlay);
            });
        }
    }
    private static Intent modeRequest(String op) {
        return new Intent("io.mikudream.nativedesk."+op).setPackage("com.android.systemui")
                .putExtra("issued",android.os.SystemClock.elapsedRealtime());
    }
    private interface ModeReply { void received(int code, String result, Bundle extras); }
    private boolean pickerActive(int token) {
        return resumed && !isFinishing() && !isDestroyed() && token==pickerGeneration;
    }
    private void endPicker(String message) {
        ++pickerGeneration;
        if (pickerTimeout!=null) { main.removeCallbacks(pickerTimeout); pickerTimeout=null; }
        if (pickerDialog!=null) { pickerDialog.dismiss(); pickerDialog=null; }
        pickerButton.setEnabled(true);
        pickerStatus.setText(message);
    }
    private void sendModeRequest(Intent request,String pending,ModeReply reply) {
        int token=++pickerGeneration;
        pickerButton.setEnabled(false); pickerStatus.setText(pending);
        pickerTimeout=()->{ if(pickerActive(token)) endPicker("系统未及时回应，无法确认结果。请检查外屏与系统窗口后重试。"); };
        main.postDelayed(pickerTimeout,6000);
        try { sendOrderedBroadcast(request,null,new android.content.BroadcastReceiver(){
            @Override public void onReceive(android.content.Context c,Intent ignored) {
                if(!pickerActive(token)) return;
                main.removeCallbacks(pickerTimeout); pickerTimeout=null;
                try { reply.received(getResultCode(),getResultData(),getResultExtras(false)); }
                catch(RuntimeException invalid){ endPicker("无法读取系统回应，请重试。"); }
            }
        },main,RESULT_CANCELED,null,null); }
        catch(RuntimeException unavailable){ endPicker("无法联系系统界面。请检查 LSPosed 作用域并重试。"); }
    }
    private void showPickerDialog(android.app.AlertDialog.Builder builder) {
        final int token=pickerGeneration;
        pickerDialog=builder.setNegativeButton("取消",(dlg,which)->{ if(pickerActive(token)) endPicker("已取消。"); })
                .setOnCancelListener(dlg->{ if(pickerActive(token)) endPicker("已取消。"); }).show();
    }
    private void listModeMonitors() {
        if (!resumed || !pickerButton.isEnabled()) return;
        sendModeRequest(modeRequest("LIST_MODE_MONITORS"),"正在查询已连接的物理外屏…",(code,result,b)->{
            if(code!=RESULT_OK || b==null){ endPicker("无法查询物理外屏。请检查系统界面模块是否已启用并重启。"); return; }
            int[] ids=b.getIntArray("displayIds"), prefs=b.getIntArray("preferences");
            String[] uids=b.getStringArray("uniqueIds"), names=b.getStringArray("names");
            if(ids==null || prefs==null || uids==null || names==null || ids.length!=prefs.length || ids.length!=uids.length || ids.length!=names.length){ endPicker("系统外屏列表格式无效，请重试。"); return; }
            if(ids.length==0){ endPicker("未发现已连接的物理外屏。请先连接显示器，再点按「重新选择桌面 / 镜像模式」。"); return; }
            String[] choices=new String[ids.length];
            for(int n=0;n<ids.length;n++) {
                if(ids[n]<=0 || uids[n]==null || uids[n].isEmpty()){ endPicker("系统未提供可核对的显示器标识，请重试。"); return; }
                String pref=prefs[n]==1?"已记住电脑":prefs[n]==2?"已记住镜像":prefs[n]==0?"每次询问":"偏好未知";
                choices[n]=(names[n]==null || names[n].isEmpty()?"外屏":names[n])+" (#"+ids[n]+") · "+pref;
            }
            pickerStatus.setText("请选择要重新询问的物理显示器。");
            final int token=pickerGeneration;
            showPickerDialog(new android.app.AlertDialog.Builder(this).setTitle("选择物理显示器")
                    .setItems(choices,(dlg,n)->{ if(pickerActive(token)) reopenMode(ids[n],uids[n],choices[n]); }));
        });
    }
    private void reopenMode(int id,String uid,String display) {
        sendModeRequest(modeRequest("REOPEN_MODE_PICKER").putExtra("displayId",id).putExtra("uniqueId",uid),
                "正在请求系统连接窗口…",(code,result,b)->{
            if(code==RESULT_OK){ endPicker("已显示系统模式选择窗口。请在该窗口选择桌面或镜像。"); return; }
            if(!"unsupported".equals(result) && !"no_pending".equals(result)){ endPicker("未能确认系统窗口已显示。请检查显示器连接后重试。"); return; }
            final int token=pickerGeneration;
            pickerStatus.setText("当前无法直接打开系统连接窗口。");
            showPickerDialog(new android.app.AlertDialog.Builder(this).setTitle("改为下次连接时询问？")
                    .setMessage("系统无法直接重新显示选择窗口。是否仅清除「"+display+"」的连接选择？不会切换当前模式；之后需要拔插此显示器。")
                    .setPositiveButton("清除并在重连时询问",(dlg,which)->{ if(pickerActive(token)) resetMode(id,uid); }));
        });
    }
    private void resetMode(int id,String uid) {
        sendModeRequest(modeRequest("RESET_MONITOR").putExtra("displayId",id).putExtra("uniqueId",uid),
                "正在核对显示器偏好…",(code,result,b)->{
            boolean ok=code==RESULT_OK && "0".equals(result) && b!=null && uid.equals(b.getString("uniqueId"));
            endPicker(ok?"已确认此显示器设为每次询问。请解锁手机，拔插此显示器后选择桌面或镜像。":"未能确认此显示器的偏好已清除，请重新查询。");
        });
    }
    private boolean resumed;
    private final Runnable refreshDisplays = this::refresh;
    private void scheduleDisplayRefresh(int id) {
        // The list contains secondary displays only. Coalesce bursts during hotplug/mode changes.
        if (!resumed || id <= Display.DEFAULT_DISPLAY) return;
        if (!main.hasCallbacks(refreshDisplays)) main.postDelayed(refreshDisplays, 100);
    }
    @Override public void onResume(){ super.onResume(); resumed=true; dm.registerDisplayListener(this,main); refresh(); if(panel!=null)panel.start(); }
    @Override public void onPause(){ resumed=false; if(!pickerButton.isEnabled()) endPicker("请检查系统连接窗口。需要重试时，请重新选择显示器。"); ++generation; main.removeCallbacks(refreshDisplays); if(panel!=null)panel.stop(); dm.unregisterDisplayListener(this); super.onPause(); }
    public void onDisplayAdded(int id){scheduleDisplayRefresh(id);} public void onDisplayChanged(int id){scheduleDisplayRefresh(id);} public void onDisplayRemoved(int id){scheduleDisplayRefresh(id);}
}
