package io.mikudream.nativedesk;

import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.util.function.Consumer;

/** Physical-display adaptation of BridgeService.buildWin11PanelOverlay (ExtBridge ee4eca4).
 * Privileged radio toggles become links to Android Settings, not switches with invented state.
 * No input target, output-mode or window-policy mutation belongs to this overlay. */
final class ExbDockPanel extends LinearLayout {
    private final Display target;
    private final Runnable close;
    private final SharedPreferences prefs;
    private final AudioManager audio;
    private final BatteryManager battery;
    private final SeekBar volume;
    private final TextView mute, pin, batteryText;
    private boolean dragging;

    ExbDockPanel(Context ctx, Display display, Consumer<DockService.Panel> open, Runnable close) {
        super(ctx); target=display; this.close=close; prefs=ctx.getSharedPreferences("dock",Context.MODE_PRIVATE);
        audio=ctx.getSystemService(AudioManager.class); battery=ctx.getSystemService(BatteryManager.class);
        setOrientation(VERTICAL); setBackground(surface(HyperUi.FLYOUT_BG,22)); setClipToOutline(true);
        ScrollView scroll=new ScrollView(ctx); addView(scroll,new LayoutParams(-1,0,1));
        LinearLayout body=new LinearLayout(ctx); body.setOrientation(VERTICAL); body.setPadding(d(14),d(12),d(14),d(8)); scroll.addView(body);
        TextView title=label("控制中心",17); title.getPaint().setFakeBoldText(true); body.addView(title);
        LinearLayout radios=row(body);
        chip(radios,"Wi-Fi 设置",()->settings(Settings.ACTION_WIFI_SETTINGS));
        chip(radios,"蓝牙设置",()->settings(Settings.ACTION_BLUETOOTH_SETTINGS));
        TextView input=chip(radios,"原生输入",null); input.setContentDescription("键鼠由 Android 路由，不支持手动切换");
        LinearLayout quick=row(body);
        chip(quick,"飞行设置",()->settings(Settings.ACTION_AIRPLANE_MODE_SETTINGS));
        chip(quick,"桌面工具",()->open.accept(DockService.Panel.TOOLS));
        chip(quick,"节能设置",()->settings(Settings.ACTION_BATTERY_SAVER_SETTINGS));

        LinearLayout sound=row(body);
        mute=label("静音",12); mute.setGravity(Gravity.CENTER); mute.setPadding(d(6),d(9),d(6),d(9)); sound.addView(mute);
        mute.setOnClickListener(v->{if(active() && audio!=null)try{audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_TOGGLE_MUTE,0); sample();}catch(RuntimeException denied){unavailable();}});
        volume=new SeekBar(ctx); volume.setContentDescription("设备媒体音量"); sound.addView(volume,new LayoutParams(0,-2,1));
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){dragging=true;}
            public void onStopTrackingTouch(SeekBar s){dragging=false; sample();}
            public void onProgressChanged(SeekBar s,int value,boolean user){if(user && active() && audio!=null)try{audio.setStreamVolume(AudioManager.STREAM_MUSIC,value,0);}catch(RuntimeException denied){unavailable();}}
        });
        TextView more=label("音效设置",12); more.setPadding(d(6),d(9),d(6),d(9)); more.setOnClickListener(v->{if(active())settings(Settings.ACTION_SOUND_SETTINGS);}); sound.addView(more);
        LinearLayout policy=row(body);
        chip(policy,"原生桌面 · #"+display.getDisplayId(),null);
        pin=chip(policy,"",()->{prefs.edit().putBoolean("autohide",!prefs.getBoolean("autohide",false)).apply(); sample();});
        HyperUi.setStartIcon(pin,HyperUi.ICON_PIN,Color.WHITE,13,4);
        LinearLayout actions=row(body);
        chip(actions,"运行任务",()->open.accept(DockService.Panel.TASKS));
        chip(actions,"声音与媒体",()->open.accept(DockService.Panel.MEDIA));
        chip(actions,"通知",()->open.accept(DockService.Panel.NOTIFICATIONS));
        chip(actions,"左右分屏",()->open.accept(DockService.Panel.SPLIT));
        TextView note=label("分屏仅平铺此外屏已运行的窗口；输出和键鼠路由由系统管理。",11); note.setTextColor(0xffcbd5e1); body.addView(note);
        LinearLayout footer=new LinearLayout(ctx); footer.setGravity(Gravity.CENTER_VERTICAL); footer.setPadding(d(12),d(4),d(12),d(4)); footer.setBackgroundColor(0x38000000); addView(footer);
        batteryText=label("电池 —",12); footer.addView(batteryText,new LayoutParams(0,-2,1));
        chip(footer,"系统设置",()->settings(Settings.ACTION_SETTINGS)); chip(footer,"关闭",close);
    }
    private int d(int n){return HyperUi.dp(getContext(),n);}
    private GradientDrawable surface(int color,int radius){GradientDrawable bg=new GradientDrawable(); bg.setColor(color); bg.setCornerRadius(d(radius)); bg.setStroke(1,HyperUi.FLYOUT_STROKE); return bg;}
    private TextView label(String text,int size){TextView v=new TextView(getContext()); v.setText(text); v.setTextColor(Color.WHITE); v.setTextSize(size); return v;}
    private LinearLayout row(LinearLayout body){LinearLayout r=new LinearLayout(getContext()); r.setGravity(Gravity.CENTER_VERTICAL); LayoutParams p=new LayoutParams(-1,-2); p.topMargin=d(8); body.addView(r,p); return r;}
    private TextView chip(LinearLayout row,String text,Runnable action){TextView t=label(text,12); t.setGravity(Gravity.CENTER); t.setMinHeight(d(36)); t.setBackground(surface(HyperUi.TILE_INACTIVE,10)); LayoutParams p=new LayoutParams(0,-2,1); p.setMarginEnd(d(3)); row.addView(t,p);
        if(action!=null){t.setFocusable(true); t.setOnClickListener(v->{if(active())action.run();});}else t.setTextColor(0xffb7bfcb); return t;}
    private boolean active(){Display mounted=getDisplay(); return isAttachedToWindow() && mounted!=null && mounted.getDisplayId()==target.getDisplayId() && DesktopActivity.valid(getContext(),target);}
    private void unavailable(){Toast.makeText(getContext(),"系统未提供此操作",Toast.LENGTH_SHORT).show();}
    private void settings(String action){
        try{Context ctx=getContext(); Intent i=new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ResolveInfo r=ctx.getPackageManager().resolveActivity(i,android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            if(r==null || r.activityInfo==null || !r.activityInfo.exported || (r.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM)==0){unavailable();return;}
            i.setClassName(r.activityInfo.packageName,r.activityInfo.name);
            android.app.ActivityManager am=ctx.getSystemService(android.app.ActivityManager.class);
            if(!active())return;
            if(am==null || !am.isActivityStartAllowedOnDisplay(ctx,target.getDisplayId(),i)){unavailable();return;}
            ctx.startActivity(i,ActivityOptions.makeBasic().setLaunchDisplayId(target.getDisplayId()).toBundle()); close.run();
        }catch(RuntimeException denied){unavailable();}
    }
    private void sample(){if(!active())return;
        boolean hide=prefs.getBoolean("autohide",false); pin.setText(hide?"Dock 自动隐藏":"Dock 固定显示"); HyperUi.styleHyperChip(pin,hide);
        int pct=battery==null?-1:battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY); batteryText.setText(pct>=0 && pct<=100?"电池 "+pct+"%":"电池 —");
        try{boolean can=audio!=null && !audio.isVolumeFixed(); volume.setEnabled(can); mute.setEnabled(can); if(audio!=null){int stream=AudioManager.STREAM_MUSIC; if(!dragging){volume.setMax(audio.getStreamMaxVolume(stream)); volume.setMin(audio.getStreamMinVolume(stream)); volume.setProgress(audio.getStreamVolume(stream));} mute.setText(audio.isStreamMute(stream)?"取消静音":"静音");}}catch(RuntimeException denied){volume.setEnabled(false); mute.setEnabled(false);}
    }
    private final Runnable tick=new Runnable(){public void run(){if(isAttachedToWindow()){sample(); postDelayed(this,2000);}}};
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();tick.run();}
    @Override protected void onDetachedFromWindow(){removeCallbacks(tick); dragging=false; super.onDetachedFromWindow();}
}
