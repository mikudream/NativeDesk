package io.mikudream.nativedesk;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/** Physical-display Control Center with real SystemUI toggles, dashboard/split controls, and audio slider. */
final class ExbDockPanel extends LinearLayout {
    interface HostActions {
        void openPanel(DockService.Panel panel);
        void toggleDashboard();
        boolean isDashboardOpen();
        void toggleQuickSplit();
        boolean isSplitActive();
        void switchInputDisplay();
        boolean isInputOnExternal();
        void requestModeSwitch(int mode);
    }

    private final Display target;
    private final HandsetPanelControl.Session blackout;
    private final HostActions host;
    private final Runnable close;
    private final SharedPreferences prefs;
    private final AudioManager audio;
    private final BatteryManager battery;

    private final QuickTile tileWifi, tileBt, tileTouchpad, tileAirplane, tileTools, tilePowerSave;
    private final SeekBar volume;
    private final ImageView volIcon;
    private final TextView pin, cursorChip, inputChip, splitChip, dashChip, blackoutBtn, modeChip, batteryText;
    private final LinearLayout modeSubRow;
    private final MiniBatteryView batteryView;
    private boolean dragging;

    ExbDockPanel(Context ctx, Display display, HandsetPanelControl.Session blackout,
                 HostActions host, Runnable close) {
        super(ctx);
        this.target = display;
        this.blackout = blackout;
        this.host = host;
        this.close = close;
        this.prefs = ctx.getSharedPreferences("dock", Context.MODE_PRIVATE);
        this.audio = ctx.getSystemService(AudioManager.class);
        this.battery = ctx.getSystemService(BatteryManager.class);

        setOrientation(VERTICAL);
        setBackground(surface(HyperUi.FLYOUT_BG, 22));
        setClipToOutline(true);

        ScrollView scroll = new ScrollView(ctx);
        addView(scroll, new LayoutParams(-1, 0, 1));

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(VERTICAL);
        body.setPadding(d(14), d(12), d(14), d(10));
        scroll.addView(body);

        // 3x2 Quick Tiles Grid (real toggles via SystemUI + settings arrow)
        LinearLayout row1 = new LinearLayout(ctx);
        row1.setOrientation(HORIZONTAL);
        LayoutParams r1Lp = new LayoutParams(-1, -2);
        r1Lp.bottomMargin = d(8);

        tileWifi = new QuickTile(ctx, HyperUi.ICON_NET, "Wi-Fi", true,
                () -> execToggle(SystemBridgeClient.SYS_WIFI, "Wi-Fi"),
                () -> settings(Settings.ACTION_WIFI_SETTINGS));
        tileBt = new QuickTile(ctx, HyperUi.ICON_SETTINGS, "蓝牙", true,
                () -> execToggle(SystemBridgeClient.SYS_BT, "蓝牙"),
                () -> settings(Settings.ACTION_BLUETOOTH_SETTINGS));
        tileTouchpad = new QuickTile(ctx, HyperUi.ICON_TOUCHPAD, "虚拟触摸板", false,
                () -> { if (active()) { NativeDesktopBackend.openTouchpad(ctx, target.getDisplayId()); close.run(); } }, null);
        tileTouchpad.setActive(true, "虚拟触摸板");
        addTile(row1, tileWifi.root, true);
        addTile(row1, tileBt.root, true);
        addTile(row1, tileTouchpad.root, false);
        body.addView(row1, r1Lp);

        LinearLayout row2 = new LinearLayout(ctx);
        row2.setOrientation(HORIZONTAL);
        LayoutParams r2Lp = new LayoutParams(-1, -2);
        r2Lp.bottomMargin = d(12);

        tileAirplane = new QuickTile(ctx, HyperUi.ICON_SWAP, "飞行模式", true,
                () -> execToggle(SystemBridgeClient.SYS_AIRPLANE, "飞行模式"),
                () -> settings(Settings.ACTION_AIRPLANE_MODE_SETTINGS));
        tileTools = new QuickTile(ctx, HyperUi.ICON_MEMO, "桌面工具", false,
                () -> host.openPanel(DockService.Panel.TOOLS), null);
        tilePowerSave = new QuickTile(ctx, HyperUi.ICON_MOON, "节能模式", true,
                () -> execToggle(SystemBridgeClient.SYS_POWER_SAVE, "节能模式"),
                () -> settings(Settings.ACTION_BATTERY_SAVER_SETTINGS));
        addTile(row2, tileAirplane.root, true);
        addTile(row2, tileTools.root, true);
        addTile(row2, tilePowerSave.root, false);
        body.addView(row2, r2Lp);

        // Volume Slider row
        LinearLayout sound = new LinearLayout(ctx);
        sound.setOrientation(HORIZONTAL);
        sound.setGravity(Gravity.CENTER_VERTICAL);
        sound.setPadding(d(2), d(2), d(2), d(4));

        volIcon = new ImageView(ctx);
        volIcon.setImageDrawable(HyperUi.icon(ctx, HyperUi.ICON_MEDIA, Color.WHITE, 16f));
        volIcon.setPadding(d(6), d(6), d(6), d(6));
        volIcon.setFocusable(true);
        volIcon.setOnClickListener(v -> {
            if (active() && audio != null) {
                try { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0); sample(); }
                catch (RuntimeException denied) { unavailable(); }
            }
        });
        sound.addView(volIcon, new LayoutParams(d(28), d(28)));

        volume = new SeekBar(ctx);
        volume.setContentDescription("设备媒体音量");
        if (volume.getProgressDrawable() != null) volume.getProgressDrawable().setColorFilter(HyperUi.HYPER_BLUE, PorterDuff.Mode.SRC_IN);
        if (volume.getThumb() != null) volume.getThumb().setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            public void onStopTrackingTouch(SeekBar s) { dragging = false; sample(); }
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (user && active() && audio != null) {
                    try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0); }
                    catch (RuntimeException denied) { unavailable(); }
                }
            }
        });
        LayoutParams skLp = new LayoutParams(0, -2, 1);
        skLp.leftMargin = d(4); skLp.rightMargin = d(4);
        sound.addView(volume, skLp);

        TextView more = label("音效", 11.5f);
        more.setTextColor(0xFFCBD5E1);
        more.setPadding(d(6), d(6), d(6), d(6));
        HyperUi.setStartIcon(more, HyperUi.ICON_SLIDERS, 0xFFCBD5E1, 13f, 4f);
        more.setOnClickListener(v -> { if (active()) settings(Settings.ACTION_SOUND_SETTINGS); });
        sound.addView(more);
        body.addView(sound);

        // Row A: Split + Dashboard + Input Target
        LinearLayout modeRow = row(body);
        splitChip = chip(modeRow, "一键分屏", () -> { close.run(); host.toggleQuickSplit(); });
        dashChip = chip(modeRow, "信息仪表盘", () -> { host.toggleDashboard(); sample(); });
        inputChip = chip(modeRow, "键鼠: 外接", () -> { host.switchInputDisplay(); sample(); });

        // Row B: Dock autohide + Cursor
        LinearLayout policy = row(body);
        pin = chip(policy, "", () -> {
            prefs.edit().putBoolean("autohide", !prefs.getBoolean("autohide", false)).apply();
            sample();
        });
        cursorChip = chip(policy, "", () -> {
            boolean cur = prefs.getBoolean(DockService.PREF_SHOW_CURSOR, true);
            prefs.edit().putBoolean(DockService.PREF_SHOW_CURSOR, !cur).apply();
            sample();
        });

        // Row C: Running tasks + Media + DPX High Refresh
        LinearLayout actions = row(body);
        TextView tasksChip = chip(actions, "运行任务", () -> host.openPanel(DockService.Panel.TASKS));
        HyperUi.setStartIcon(tasksChip, HyperUi.ICON_WINDOW, 0xFFD8DEE9, 13, 4);
        TextView mediaChip = chip(actions, "声音与媒体", () -> host.openPanel(DockService.Panel.MEDIA));
        HyperUi.setStartIcon(mediaChip, HyperUi.ICON_MEDIA, 0xFFD8DEE9, 13, 4);
        TextView dpxChip = chip(actions, "高刷显示", () -> host.openPanel(DockService.Panel.DPX));
        HyperUi.setStartIcon(dpxChip, HyperUi.ICON_RATIO, 0xFFD8DEE9, 13, 4);

        // Row D: Handset Blackout + Display Mode Switch
        LinearLayout blkRow = row(body);
        blackoutBtn = chip(blkRow, "手机黑屏", () -> {
            if (blackout != null && blackout.available()) {
                boolean show = !blackout.showing();
                if (!blackout.setShowing(show)) unavailable();
                sample();
            } else {
                unavailable();
            }
        });
        modeChip = chip(blkRow, "桌面 / 镜像", null);
        modeSubRow = row(body);
        modeSubRow.setVisibility(GONE);
        chip(modeSubRow, "切至镜像模式", () -> { close.run(); host.requestModeSwitch(2); });
        chip(modeSubRow, "重选连接模式", () -> { close.run(); host.requestModeSwitch(0); });
        modeChip.setFocusable(true);
        modeChip.setOnClickListener(v -> {
            if (!active()) return;
            modeSubRow.setVisibility(modeSubRow.getVisibility() == VISIBLE ? GONE : VISIBLE);
            sample();
        });

        // Footer bar
        LinearLayout footer = new LinearLayout(ctx);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(d(14), d(9), d(12), d(10));
        footer.setBackgroundColor(0x38000000);
        addView(footer);

        batteryView = new MiniBatteryView(ctx);
        LayoutParams bvLp = new LayoutParams(d(21), d(12));
        bvLp.rightMargin = d(6);
        footer.addView(batteryView, bvLp);

        batteryText = label("—", 12f);
        footer.addView(batteryText, new LayoutParams(0, -2, 1));

        TextView btnMain = footerChip("控制台", HyperUi.ICON_SLIDERS, () -> {
            if (active()) { NativeDesktopBackend.openHandsetMain(ctx); close.run(); }
        });
        LayoutParams bmLp = new LayoutParams(-2, -2);
        bmLp.rightMargin = d(6);
        footer.addView(btnMain, bmLp);

        TextView btnSet = footerChip("设置", HyperUi.ICON_SETTINGS, () -> settings(Settings.ACTION_SETTINGS));
        LayoutParams bsLp = new LayoutParams(-2, -2);
        bsLp.rightMargin = d(6);
        footer.addView(btnSet, bsLp);

        footer.addView(footerChip("关闭", HyperUi.ICON_CLOSE, close));
    }

    private void execToggle(int type, String label) {
        if (!active()) return;
        SystemBridgeClient.execSysAction(getContext(), type, -1, target.getDisplayId(), (ok, enabled) -> {
            if (!ok) Toast.makeText(getContext(), label + "切换失败，请确认系统界面模块已重启", Toast.LENGTH_SHORT).show();
            if (isAttachedToWindow()) sample();
        });
    }

    private int d(int n) { return HyperUi.dp(getContext(), n); }
    private GradientDrawable surface(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color); bg.setCornerRadius(d(radius)); bg.setStroke(1, HyperUi.FLYOUT_STROKE);
        return bg;
    }
    private TextView label(String text, float sp) {
        TextView v = new TextView(getContext());
        v.setText(text); v.setTextColor(Color.WHITE); v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return v;
    }
    private LinearLayout row(LinearLayout body) {
        LinearLayout r = new LinearLayout(getContext());
        r.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams p = new LayoutParams(-1, -2); p.topMargin = d(7);
        body.addView(r, p);
        return r;
    }
    private void addTile(LinearLayout row, View tile, boolean marginRight) {
        LayoutParams lp = new LayoutParams(0, -2, 1f);
        if (marginRight) lp.rightMargin = d(8);
        row.addView(tile, lp);
    }
    private TextView chip(LinearLayout row, String text, Runnable action) {
        TextView t = label(text, 11f);
        t.setGravity(Gravity.CENTER); t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END);
        t.setMinHeight(d(34)); t.setPadding(d(7), d(6), d(7), d(6));
        HyperUi.styleHyperChip(t, false);
        LayoutParams p = new LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) p.setMarginStart(d(5));
        row.addView(t, p);
        if (action != null) { t.setFocusable(true); t.setOnClickListener(v -> { if (active()) action.run(); }); }
        return t;
    }
    private TextView footerChip(String text, int iconKind, Runnable action) {
        TextView tv = label(text, 11.5f);
        tv.setGravity(Gravity.CENTER_VERTICAL); tv.setPadding(d(10), d(5), d(10), d(5));
        HyperUi.styleHyperChip(tv, false);
        HyperUi.setStartIcon(tv, iconKind, 0xFFD8DEE9, 12.5f, 4f);
        tv.setFocusable(true); tv.setOnClickListener(v -> action.run());
        return tv;
    }

    private boolean active() {
        Display mounted = getDisplay();
        return isAttachedToWindow() && mounted != null && mounted.getDisplayId() == target.getDisplayId()
                && DesktopActivity.valid(getContext(), target);
    }

    private void unavailable() { Toast.makeText(getContext(), "系统未提供此操作", Toast.LENGTH_SHORT).show(); }

    private void settings(String action) {
        try {
            Context ctx = getContext();
            Intent i = new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ResolveInfo r = ctx.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            if (r == null || r.activityInfo == null || !r.activityInfo.exported
                    || (r.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
                unavailable(); return;
            }
            i.setClassName(r.activityInfo.packageName, r.activityInfo.name);
            ActivityManager am = ctx.getSystemService(ActivityManager.class);
            if (!active()) return;
            if (am == null || !am.isActivityStartAllowedOnDisplay(ctx, target.getDisplayId(), i)) { unavailable(); return; }
            ctx.startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(target.getDisplayId()).toBundle());
            close.run();
        } catch (RuntimeException denied) { unavailable(); }
    }

    private void sample() {
        if (!active()) return;
        SystemBridgeClient.queryTelemetry(getContext(), t -> {
            if (!isAttachedToWindow() || !t.valid) return;
            tileWifi.setActive(t.wifiEnabled, t.wifiEnabled ? (t.wifiSsid.isEmpty() ? "Wi-Fi 已开" : t.wifiSsid) : "Wi-Fi 已关");
            tileBt.setActive(t.btEnabled, t.btEnabled ? (t.btName.isEmpty() ? "蓝牙已开" : t.btName) : "蓝牙已关");
            tileAirplane.setActive(t.airplaneOn, t.airplaneOn ? "飞行已开" : "飞行模式");
            tilePowerSave.setActive(t.powerSaveOn, t.powerSaveOn ? "省电已开" : "节能模式");
        });

        boolean spOn = host.isSplitActive();
        splitChip.setText(spOn ? "退出分屏" : "一键分屏");
        HyperUi.styleHyperChip(splitChip, spOn);
        HyperUi.setStartIcon(splitChip, HyperUi.ICON_SPLIT, spOn ? Color.WHITE : 0xFFD8DEE9, 12.5f, 4);

        boolean dashOn = host.isDashboardOpen();
        dashChip.setText(dashOn ? "仪表盘: 开" : "信息仪表盘");
        HyperUi.styleHyperChip(dashChip, dashOn);
        HyperUi.setStartIcon(dashChip, HyperUi.ICON_SIDEBAR, dashOn ? Color.WHITE : 0xFFD8DEE9, 12.5f, 4);

        boolean extIn = host.isInputOnExternal();
        inputChip.setText(extIn ? "焦点: 外屏" : "焦点: 手机");
        HyperUi.styleHyperChip(inputChip, extIn);
        HyperUi.setStartIcon(inputChip, HyperUi.ICON_SWAP, extIn ? Color.WHITE : 0xFFD8DEE9, 12.5f, 4);

        boolean hide = prefs.getBoolean("autohide", false);
        pin.setText(hide ? "Dock 自动隐藏" : "Dock 固定显示");
        HyperUi.styleHyperChip(pin, hide);
        HyperUi.setStartIcon(pin, HyperUi.ICON_PIN, hide ? Color.WHITE : 0xFFD8DEE9, 13, 4);

        boolean cur = prefs.getBoolean(DockService.PREF_SHOW_CURSOR, true);
        cursorChip.setText(cur ? "光标: 开" : "光标: 关");
        HyperUi.styleHyperChip(cursorChip, cur);
        HyperUi.setStartIcon(cursorChip, HyperUi.ICON_TOUCHPAD, cur ? Color.WHITE : 0xFFD8DEE9, 13, 4);

        boolean blk = blackout != null && blackout.showing();
        blackoutBtn.setText(blk ? "主屏已黑屏 · 恢复" : "手机黑屏");
        HyperUi.styleHyperChip(blackoutBtn, blk);
        HyperUi.setStartIcon(blackoutBtn, HyperUi.ICON_MOON, blk ? Color.WHITE : 0xFFD8DEE9, 13, 4);

        boolean modeExpanded = modeSubRow.getVisibility() == VISIBLE;
        HyperUi.styleHyperChip(modeChip, modeExpanded);
        HyperUi.setStartIcon(modeChip, HyperUi.ICON_SWAP, modeExpanded ? Color.WHITE : 0xFFD8DEE9, 13, 4);

        int pct = battery == null ? -1 : battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        boolean charging = battery != null && battery.isCharging();
        batteryView.setVisibility(pct >= 0 && pct <= 100 ? VISIBLE : GONE);
        if (pct >= 0 && pct <= 100) batteryView.setBattery(pct, charging);
        batteryText.setText(pct >= 0 && pct <= 100 ? (pct + "%" + (charging ? " · 充电" : "")) : "—");
        batteryText.setTextColor(charging ? HyperUi.HYPER_GREEN : 0xFFE2E8F0);

        try {
            boolean can = audio != null && !audio.isVolumeFixed();
            volume.setEnabled(can);
            if (audio != null) {
                int stream = AudioManager.STREAM_MUSIC;
                boolean muted = audio.isStreamMute(stream) || audio.getStreamVolume(stream) == 0;
                volIcon.setImageDrawable(HyperUi.icon(getContext(), muted ? HyperUi.ICON_VOLUME_MUTE : HyperUi.ICON_MEDIA, Color.WHITE, 16f));
                if (!dragging) {
                    volume.setMax(audio.getStreamMaxVolume(stream));
                    volume.setMin(audio.getStreamMinVolume(stream));
                    volume.setProgress(audio.getStreamVolume(stream));
                }
            }
        } catch (RuntimeException denied) { volume.setEnabled(false); }
    }

    private final Runnable tick = new Runnable() {
        public void run() { if (isAttachedToWindow()) { sample(); postDelayed(this, 2000); } }
    };
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); tick.run(); }
    @Override protected void onDetachedFromWindow() { removeCallbacks(tick); dragging = false; super.onDetachedFromWindow(); }

    private final class QuickTile {
        final LinearLayout root, box;
        final ImageView icon;
        final View splitSep;
        final TextView arrow, label;
        boolean stateInitialized, isOn;
        final GradientDrawable bg = new GradientDrawable();

        QuickTile(Context ctx, int iconKind, String initLabel, boolean hasArrow, Runnable onToggle, Runnable onMore) {
            root = new LinearLayout(ctx); root.setOrientation(VERTICAL); root.setGravity(Gravity.CENTER_HORIZONTAL);
            box = new LinearLayout(ctx); box.setOrientation(HORIZONTAL); box.setGravity(Gravity.CENTER_VERTICAL);
            LayoutParams boxLp = new LayoutParams(-1, d(42)); boxLp.bottomMargin = d(4); root.addView(box, boxLp);

            LinearLayout leftWrap = new LinearLayout(ctx); leftWrap.setGravity(Gravity.CENTER); leftWrap.setFocusable(true);
            leftWrap.setOnClickListener(v -> { if (onToggle != null) onToggle.run(); });
            icon = new ImageView(ctx); icon.setImageDrawable(HyperUi.icon(ctx, iconKind, Color.WHITE, 17f));
            leftWrap.addView(icon, new LayoutParams(d(18), d(18)));
            box.addView(leftWrap, new LayoutParams(0, -1, 1f));

            if (hasArrow) {
                splitSep = new View(ctx); splitSep.setBackgroundColor(0x28FFFFFF);
                box.addView(splitSep, new LayoutParams(1, -1));
                arrow = new TextView(ctx); arrow.setText("›"); arrow.setTextColor(Color.WHITE);
                arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); arrow.setGravity(Gravity.CENTER); arrow.setFocusable(true);
                arrow.setOnClickListener(v -> { if (onMore != null) onMore.run(); });
                box.addView(arrow, new LayoutParams(d(30), -1));
            } else { splitSep = null; arrow = null; }

            label = new TextView(ctx); label.setText(initLabel); label.setTextColor(0xFFE2E8F0);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); label.setGravity(Gravity.CENTER);
            label.setSingleLine(true); label.setEllipsize(TextUtils.TruncateAt.END);
            root.addView(label, new LayoutParams(-1, -2));
            setActive(false, initLabel);
        }

        void setActive(boolean on, String caption) {
            if (caption != null) label.setText(caption);
            if (stateInitialized && on == isOn) return;
            isOn = on; stateInitialized = true;
            bg.setColor(on ? HyperUi.HYPER_BLUE : HyperUi.TILE_INACTIVE);
            bg.setCornerRadius(d(14)); bg.setStroke(1, on ? 0x48FFFFFF : 0x1AFFFFFF);
            box.setBackground(bg);
            icon.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            if (splitSep != null) splitSep.setBackgroundColor(on ? 0x38FFFFFF : 0x22FFFFFF);
        }
    }
}
