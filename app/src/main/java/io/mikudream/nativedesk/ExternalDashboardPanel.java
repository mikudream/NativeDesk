package io.mikudream.nativedesk;

import android.app.ActivityManager;
import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.SizeF;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Docked external info dashboard with 6+1 themes, AppWidgetHost, and all 14 ExtBridge preset cards. */
final class ExternalDashboardPanel extends LinearLayout {
    static final int WIDGET_HOST_ID = 0x4E445747;
    private static final long POMODORO_PERIOD = 25 * 60 * 1000L;
    private static final String PROCESS_BOOT = "process:" + UUID.randomUUID();

    private final Display target;
    private final HandsetPanelControl.Session blackout;
    private final Runnable onClose, onRelayout;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final SharedPreferences toolPrefs;
    private final String boot;

    private ThemePalette.DashboardTheme theme;
    private LinearLayout cardsCol, widgetContainer;
    private AppWidgetHost widgetHost;
    private AppWidgetManager widgetMgr;
    private boolean widgetListening;

    // Live metric views
    private MiniBatteryView battIcon;
    private TextView battMain, battSub, wifiMain, wifiSub, btMain, btSub;
    private TextView audioRoute, audioSub, mediaTitle, mediaSub, calBody;
    private TextView perfMain, perfSub, netMain, netSub, storageMain, storageSub;
    private TextView pomoCountdown, pomoToggle, dimStatusBtn;
    private ProgressBar volProg, perfProg, storageProg;

    private long lastNetMs, lastRxBytes = -1, lastTxBytes = -1;
    private double rxRate, txRate, rxTotalMb;
    private boolean receivingBattery;
    private int battPct = 100;
    private boolean battCharging;
    private String battDetail = "";

    private final BroadcastReceiver battReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!isAttachedToWindow() || i == null) return;
            int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 0);
            int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            int plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            int temp10 = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
            int voltMv = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
            battCharging = status == BatteryManager.BATTERY_STATUS_CHARGING
                    || (status == BatteryManager.BATTERY_STATUS_FULL && plugged != 0);
            if (level >= 0 && scale > 0) battPct = Math.min(100, Math.round(100f * level / scale));
            String src = (plugged & BatteryManager.BATTERY_PLUGGED_AC) != 0 ? "AC快充"
                    : (plugged & BatteryManager.BATTERY_PLUGGED_USB) != 0 ? "USB供电"
                    : (plugged & BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0 ? "无线充电" : "电池供电";
            if (temp10 > 0) src += String.format(Locale.US, " · %.1f℃", temp10 / 10f);
            if (voltMv > 1000) src += String.format(Locale.US, " · %.2fV", voltMv / 1000f);
            battDetail = src;
            updateBatteryUi();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow()) return;
            refreshLocal();
            refreshTelemetry();
            renderPomodoro();
            main.postDelayed(this, 2000L);
        }
    };

    ExternalDashboardPanel(Context ctx, Display target, HandsetPanelControl.Session blackout,
                           Runnable onRelayout, Runnable onClose) {
        super(ctx);
        this.target = target;
        this.blackout = blackout;
        this.onRelayout = onRelayout;
        this.onClose = onClose;
        this.audio = ctx.getSystemService(AudioManager.class);
        this.toolPrefs = ctx.getSharedPreferences("desk_tools", Context.MODE_PRIVATE);
        this.boot = bootIdentity(ctx);
        this.widgetMgr = AppWidgetManager.getInstance(ctx.getApplicationContext());
        this.widgetHost = new AppWidgetHost(ctx.getApplicationContext(), WIDGET_HOST_ID);
        rebuild();
    }

    void rebuild() {
        removeAllViews();
        battIcon = null; battMain = null; battSub = null; wifiMain = null; wifiSub = null;
        btMain = null; btSub = null; audioRoute = null; audioSub = null; mediaTitle = null; mediaSub = null;
        calBody = null; perfMain = null; perfSub = null; netMain = null; netSub = null;
        storageMain = null; storageSub = null; pomoCountdown = null; pomoToggle = null;
        dimStatusBtn = null; volProg = null; perfProg = null; storageProg = null;

        Context ctx = getContext();
        theme = ThemePalette.resolveActive(ctx);
        setOrientation(VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.bgColor);
        bg.setCornerRadius(dp(18));
        bg.setStroke(1, theme.cardStrokeColor);
        setBackground(bg);
        setClipToOutline(true);

        // Header bar
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(9), dp(10), dp(9));
        header.setBackgroundColor(theme.headerBgColor);

        TextView title = label("信息仪表盘", 14.5f, theme.titleColor, true);
        HyperUi.setStartIcon(title, HyperUi.ICON_SIDEBAR, theme.accentColor, 15f, 6f);
        header.addView(title, new LayoutParams(0, -2, 1f));

        TextView themeBtn = miniPill("换肤", () -> {
            List<String> keys = Arrays.asList(ThemePalette.THEME_KEYS);
            int idx = keys.indexOf(ThemePalette.getDashboardThemeId(ctx));
            ThemePalette.setDashboardThemeId(ctx, keys.get((idx + 1) % keys.size()));
            rebuild();
            refreshLocal();
            refreshTelemetry();
            renderPomodoro();
        });
        LayoutParams tbLp = new LayoutParams(-2, -2); tbLp.rightMargin = dp(5);
        header.addView(themeBtn, tbLp);

        int side = ThemePalette.getDashboardSide(ctx);
        TextView sideBtn = miniPill(side == 1 ? "移至右侧" : "移至左侧", () -> {
            ThemePalette.setDashboardSide(ctx, side == 1 ? 0 : 1);
            if (onRelayout != null) onRelayout.run();
        });
        LayoutParams sbLp = new LayoutParams(-2, -2); sbLp.rightMargin = dp(5);
        header.addView(sideBtn, sbLp);

        header.addView(miniPill("关闭", onClose));
        addView(header);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        cardsCol = new LinearLayout(ctx);
        cardsCol.setOrientation(VERTICAL);
        cardsCol.setPadding(dp(10), dp(8), dp(10), dp(10));
        scroll.addView(cardsCol);
        addView(scroll, new LayoutParams(-1, 0, 1f));

        // Optional bound AppWidget slot
        widgetContainer = new LinearLayout(ctx);
        widgetContainer.setOrientation(VERTICAL);
        buildBoundWidget(ctx);
        if (widgetContainer.getChildCount() > 0) {
            LayoutParams wcLp = new LayoutParams(-1, -2);
            wcLp.bottomMargin = dp(8);
            cardsCol.addView(widgetContainer, wcLp);
        }

        // Preset cards
        for (String key : ThemePalette.getEnabledCards(ctx)) {
            View card = buildCardByKey(ctx, key);
            if (card != null) {
                LayoutParams cp = new LayoutParams(-1, -2);
                cp.bottomMargin = dp(8);
                cardsCol.addView(card, cp);
            }
        }
    }

    private void buildBoundWidget(Context ctx) {
        widgetContainer.removeAllViews();
        int widgetId = ThemePalette.getWidgetId(ctx);
        if (widgetId <= 0 || widgetMgr == null || widgetHost == null) return;
        try {
            AppWidgetProviderInfo info = widgetMgr.getAppWidgetInfo(widgetId);
            if (info == null) return;
            AppWidgetHostView hv = widgetHost.createView(ctx.getApplicationContext(), widgetId, info);
            hv.setAppWidget(widgetId, info);

            int availW = dp(276), availH = dp(240);
            int ratioMode = ThemePalette.getWidgetRatio(ctx);
            float ratio = switch (ratioMode) {
                case 1 -> 1.0f;
                case 2 -> 0.75f;
                case 3 -> 16f / 9f;
                case 4 -> 0f;
                default -> {
                    float r = (Build.VERSION.SDK_INT >= 31 && info.targetCellWidth > 0 && info.targetCellHeight > 0)
                            ? (info.targetCellWidth / (float) info.targetCellHeight)
                            : (info.minWidth > 0 && info.minHeight > 0 ? info.minWidth / (float) info.minHeight : 1.15f);
                    yield Math.max(0.45f, Math.min(2.4f, r));
                }
            };
            int fitW = availW, fitH = availH;
            if (ratio > 0.01f) {
                fitH = Math.round(fitW / ratio);
                if (fitH > availH) { fitH = availH; fitW = Math.round(fitH * ratio); }
                fitW = Math.max(dp(96), Math.min(availW, fitW));
                fitH = Math.max(dp(72), Math.min(availH, fitH));
            }
            float density = Math.max(0.5f, ctx.getResources().getDisplayMetrics().density);
            int dpW = Math.max(60, Math.round(fitW / density)), dpH = Math.max(60, Math.round(fitH / density));
            Bundle opts = new Bundle();
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, dpW);
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, dpW);
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, dpH);
            opts.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, dpH);
            if (Build.VERSION.SDK_INT >= 31) {
                ArrayList<SizeF> sizes = new ArrayList<>();
                sizes.add(new SizeF(dpW, dpH));
                opts.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, sizes);
            }
            try { hv.updateAppWidgetOptions(opts); } catch (Throwable ignored) {}

            FrameLayout box = new FrameLayout(ctx);
            GradientDrawable wBg = new GradientDrawable();
            wBg.setColor(theme.widgetBgColor);
            wBg.setCornerRadius(dp(12));
            wBg.setStroke(1, theme.cardStrokeColor);
            hv.setBackground(wBg);
            hv.setClipToOutline(true);
            hv.setPadding(dp(4), dp(4), dp(4), dp(4));
            box.addView(hv, new FrameLayout.LayoutParams(fitW, fitH, Gravity.CENTER));
            widgetContainer.addView(box, new LayoutParams(-1, -2));
        } catch (Throwable unavailable) { widgetContainer.removeAllViews(); }
    }

    private View buildCardByKey(Context ctx, String key) {
        return switch (key) {
            case "clock" -> buildClockCard(ctx);
            case "battery" -> buildBatteryCard(ctx);
            case "wifi" -> buildWifiCard(ctx);
            case "bt" -> buildBtCard(ctx);
            case "audio" -> buildAudioCard(ctx);
            case "media" -> buildMediaCard(ctx);
            case "calendar" -> buildCalendarCard(ctx);
            case "perf" -> buildPerfCard(ctx);
            case "netspeed" -> buildNetCard(ctx);
            case "storage" -> buildStorageCard(ctx);
            case "pomodoro" -> buildPomodoroCard(ctx);
            case "memo" -> buildMemoCard(ctx);
            case "quickctrl" -> buildQuickCtrlCard(ctx);
            case "screendim" -> buildScreenDimCard(ctx);
            default -> null;
        };
    }

    private LinearLayout buildClockCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        TextClock clk = new TextClock(ctx);
        clk.setFormat24Hour("HH:mm"); clk.setFormat12Hour("HH:mm");
        clk.setTextColor(theme.titleColor); clk.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f);
        clk.getPaint().setFakeBoldText(true);
        card.addView(clk);
        TextClock date = new TextClock(ctx);
        date.setFormat24Hour("M月d日 EEEE"); date.setFormat12Hour("M月d日 EEEE");
        date.setTextColor(theme.subColor); date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        card.addView(date);
        return card;
    }

    private LinearLayout buildBatteryCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        LinearLayout row = new LinearLayout(ctx); row.setGravity(Gravity.CENTER_VERTICAL);
        battIcon = new MiniBatteryView(ctx);
        row.addView(battIcon, new LayoutParams(dp(24), dp(14)));
        battMain = label("100%", 15.5f, theme.lightMode ? 0xFF16A34A : 0xFF4ADE80, true);
        LayoutParams lp = new LayoutParams(-2, -2); lp.leftMargin = dp(7);
        row.addView(battMain, lp);
        card.addView(row);
        battSub = label("电池状态读取中", 11.5f, theme.subColor, false);
        battSub.setPadding(0, dp(3), 0, 0);
        card.addView(battSub);
        return card;
    }

    private LinearLayout buildWifiCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        TextView hdr = label("Wi-Fi 网络", 12.5f, theme.accentColor, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_NET, theme.accentColor, 13f, 5f);
        card.addView(hdr);
        wifiMain = label("检测中", 14f, theme.titleColor, true);
        wifiMain.setSingleLine(); wifiMain.setEllipsize(TextUtils.TruncateAt.END);
        wifiMain.setPadding(0, dp(3), 0, 0);
        card.addView(wifiMain);
        wifiSub = label("—", 11.5f, theme.subColor, false);
        card.addView(wifiSub);
        return card;
    }

    private LinearLayout buildBtCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        TextView hdr = label("蓝牙与外设", 12.5f, theme.lightMode ? 0xFF4F46E5 : 0xFF818CF8, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_SETTINGS, theme.lightMode ? 0xFF4F46E5 : 0xFF818CF8, 13f, 5f);
        card.addView(hdr);
        btMain = label("蓝牙", 14f, theme.titleColor, true);
        btMain.setPadding(0, dp(3), 0, 0);
        card.addView(btMain);
        btSub = label("无已连音频设备", 11.5f, theme.subColor, false);
        btSub.setSingleLine(); btSub.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(btSub);
        return card;
    }

    private LinearLayout buildAudioCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        audioRoute = label("音频通道", 13.5f, theme.titleColor, true);
        HyperUi.setStartIcon(audioRoute, HyperUi.ICON_SLIDERS, theme.accentColor, 14f, 5f);
        card.addView(audioRoute);
        audioSub = label("媒体音量", 11.5f, theme.subColor, false);
        audioSub.setPadding(0, dp(3), 0, dp(4));
        card.addView(audioSub);
        volProg = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        volProg.setMax(100);
        try { volProg.getProgressDrawable().setColorFilter(theme.accentColor, PorterDuff.Mode.SRC_IN); } catch (Throwable ignored) {}
        card.addView(volProg, new LayoutParams(-1, dp(5)));
        LinearLayout row = new LinearLayout(ctx); row.setPadding(0, dp(6), 0, 0);
        row.addView(pillBtn("音量 -", () -> adjustVol(AudioManager.ADJUST_LOWER)), gapLp(true));
        row.addView(pillBtn("静音", () -> adjustVol(AudioManager.ADJUST_TOGGLE_MUTE)), gapLp(true));
        row.addView(pillBtn("音量 +", () -> adjustVol(AudioManager.ADJUST_RAISE)), gapLp(false));
        card.addView(row);
        return card;
    }

    private LinearLayout buildMediaCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        int col = theme.lightMode ? 0xFF7C3AED : 0xFFA78BFA;
        TextView badge = label("媒体播放", 12f, col, true);
        HyperUi.setStartIcon(badge, HyperUi.ICON_MEDIA, col, 13f, 5f);
        card.addView(badge);
        mediaTitle = label("当前暂无播放媒体", 13.5f, theme.titleColor, true);
        mediaTitle.setMaxLines(2); mediaTitle.setEllipsize(TextUtils.TruncateAt.END);
        mediaTitle.setPadding(0, dp(3), 0, 0);
        card.addView(mediaTitle);
        mediaSub = label("点击下方按钮控制播放", 11.5f, theme.subColor, false);
        mediaSub.setSingleLine(); mediaSub.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(mediaSub);
        LinearLayout row = new LinearLayout(ctx); row.setPadding(0, dp(6), 0, 0);
        row.addView(pillBtn("上一曲", () -> mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)), gapLp(true));
        TextView play = pillBtn("播放/暂停", () -> mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        ((GradientDrawable) play.getBackground()).setColor(theme.accentBtnColor);
        play.setTextColor(Color.WHITE);
        row.addView(play, gapLp(true));
        row.addView(pillBtn("下一曲", () -> mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)), gapLp(false));
        card.addView(row);
        return card;
    }

    private LinearLayout buildCalendarCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        int col = theme.lightMode ? 0xFF059669 : 0xFF34D399;
        TextView hdr = label("日程日历", 12.5f, col, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_CALENDAR, col, 13f, 5f);
        card.addView(hdr);
        calBody = label("近两日暂无日历日程", 12f, theme.subColor, false);
        calBody.setMaxLines(3); calBody.setEllipsize(TextUtils.TruncateAt.END);
        calBody.setPadding(0, dp(3), 0, 0);
        card.addView(calBody);
        return card;
    }

    private LinearLayout buildPerfCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        TextView hdr = label("内存与系统负载", 12.5f, theme.accentColor, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_CPU, theme.accentColor, 13f, 5f);
        card.addView(hdr);
        perfMain = label("RAM 检测中…", 14f, theme.titleColor, true);
        perfMain.setPadding(0, dp(3), 0, 0);
        card.addView(perfMain);
        perfSub = label("CPU 核心状态", 11.5f, theme.subColor, false);
        perfSub.setPadding(0, dp(2), 0, dp(4));
        card.addView(perfSub);
        perfProg = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        perfProg.setMax(100);
        try { perfProg.getProgressDrawable().setColorFilter(theme.lightMode ? 0xFF16A34A : 0xFF22C55E, PorterDuff.Mode.SRC_IN); } catch (Throwable ignored) {}
        card.addView(perfProg, new LayoutParams(-1, dp(5)));
        return card;
    }

    private LinearLayout buildNetCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        TextView hdr = label("实时网速监控", 12.5f, theme.accentColor, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_NET, theme.accentColor, 13f, 5f);
        card.addView(hdr);
        netMain = label("↓ 0 B/s · ↑ 0 B/s", 13.5f, theme.titleColor, true);
        netMain.setPadding(0, dp(3), 0, 0);
        card.addView(netMain);
        netSub = label("实时流量统计中", 11.5f, theme.subColor, false);
        card.addView(netSub);
        return card;
    }

    private LinearLayout buildStorageCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        int col = theme.lightMode ? 0xFFD97706 : 0xFFFBBF24;
        TextView hdr = label("存储与屏幕亮度", 12.5f, col, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_STORAGE, col, 13f, 5f);
        card.addView(hdr);
        storageMain = label("存储计算中…", 14f, theme.titleColor, true);
        storageMain.setPadding(0, dp(3), 0, 0);
        card.addView(storageMain);
        storageSub = label("亮度读取中", 11.5f, theme.subColor, false);
        storageSub.setPadding(0, dp(2), 0, dp(4));
        card.addView(storageSub);
        storageProg = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        storageProg.setMax(100);
        try { storageProg.getProgressDrawable().setColorFilter(col, PorterDuff.Mode.SRC_IN); } catch (Throwable ignored) {}
        card.addView(storageProg, new LayoutParams(-1, dp(5)));
        return card;
    }

    private LinearLayout buildPomodoroCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        int col = theme.lightMode ? 0xFFDB2777 : 0xFFF472B6;
        TextView hdr = label("专注番茄钟", 12.5f, col, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_TIMER, col, 13f, 5f);
        card.addView(hdr);
        pomoCountdown = label("25:00", 22f, theme.titleColor, true);
        pomoCountdown.setPadding(0, dp(2), 0, dp(4));
        card.addView(pomoCountdown);
        LinearLayout row = new LinearLayout(ctx);
        pomoToggle = pillBtn("开始专注", () -> {
            long now = SystemClock.elapsedRealtime(), dl = toolPrefs.getLong("deadline", 0);
            long left = remaining(now, dl);
            if (dl > 0 && left > 0) toolPrefs.edit().remove("deadline").remove("boot").putLong("paused", left).apply();
            else toolPrefs.edit().putLong("deadline", now + (left > 0 ? left : POMODORO_PERIOD)).putString("boot", boot).apply();
            renderPomodoro();
        });
        ((GradientDrawable) pomoToggle.getBackground()).setColor(theme.accentBtnColor);
        pomoToggle.setTextColor(Color.WHITE);
        row.addView(pomoToggle, gapLp(true));
        row.addView(pillBtn("重置", () -> {
            toolPrefs.edit().remove("deadline").remove("boot").putLong("paused", POMODORO_PERIOD).apply();
            renderPomodoro();
        }), gapLp(false));
        card.addView(row);
        return card;
    }

    private LinearLayout buildMemoCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        int col = theme.lightMode ? 0xFF0D9488 : 0xFF2DD4BF;
        TextView hdr = label("快捷桌面便签", 12.5f, col, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_MEMO, col, 13f, 5f);
        card.addView(hdr);
        EditText edit = new EditText(ctx);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        edit.setTextColor(theme.titleColor);
        edit.setHintTextColor(theme.subColor);
        edit.setHint("点击输入桌面便签（自动同步）");
        edit.setBackgroundColor(Color.TRANSPARENT);
        edit.setMinLines(2); edit.setMaxLines(4);
        edit.setSaveEnabled(false);
        edit.setText(toolPrefs.getString("memo", ""));
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8192)});
        edit.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { toolPrefs.edit().putString("memo", s.toString()).apply(); }
        });
        card.addView(edit);
        return card;
    }

    private LinearLayout buildQuickCtrlCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        TextView hdr = label("快捷控制", 12.5f, theme.accentColor, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_DEX, theme.accentColor, 13f, 5f);
        card.addView(hdr);
        LinearLayout r1 = new LinearLayout(ctx); r1.setPadding(0, dp(6), 0, 0);
        r1.addView(pillBtn("虚拟触摸板", () -> NativeDesktopBackend.openTouchpad(ctx, target.getDisplayId())), gapLp(true));
        r1.addView(pillBtn("外屏桌面", () -> DesktopActivity.open(ctx, target)), gapLp(false));
        card.addView(r1);
        LinearLayout r2 = new LinearLayout(ctx); r2.setPadding(0, dp(6), 0, 0);
        r2.addView(pillBtn("焦点切外屏", () -> SystemBridgeClient.switchInputDisplay(ctx, target.getDisplayId(), target.getDisplayId(), null)), gapLp(true));
        r2.addView(pillBtn("打开控制台", () -> NativeDesktopBackend.openHandsetMain(ctx)), gapLp(false));
        card.addView(r2);
        return card;
    }

    private LinearLayout buildScreenDimCard(Context ctx) {
        LinearLayout card = makeCard(ctx);
        TextView hdr = label("手机黑屏与极暗省电", 12.5f, theme.accentColor, true);
        HyperUi.setStartIcon(hdr, HyperUi.ICON_MOON, theme.accentColor, 13f, 5f);
        card.addView(hdr);
        dimStatusBtn = pillBtn("一键黑屏（压低主屏亮度）", () -> {
            if (blackout != null && blackout.available()) {
                blackout.setShowing(!blackout.showing());
                updateBlackoutBtn();
            }
        });
        LayoutParams lp = new LayoutParams(-1, -2); lp.topMargin = dp(6);
        card.addView(dimStatusBtn, lp);
        updateBlackoutBtn();
        return card;
    }

    private void updateBlackoutBtn() {
        if (dimStatusBtn == null) return;
        boolean on = blackout != null && blackout.showing();
        dimStatusBtn.setText(on ? "主屏已黑屏极暗 · 点此恢复" : "一键黑屏（压低主屏亮度）");
        ((GradientDrawable) dimStatusBtn.getBackground()).setColor(on ? theme.accentBtnColor : theme.pillBgColor);
        dimStatusBtn.setTextColor(on ? Color.WHITE : theme.titleColor);
    }

    private void adjustVol(int dir) {
        if (audio == null) return;
        try { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0); refreshLocal(); }
        catch (RuntimeException ignored) {}
    }

    private void mediaKey(int keyCode) {
        if (audio == null) return;
        try {
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
            main.postDelayed(this::refreshTelemetry, 350L);
        } catch (RuntimeException ignored) {}
    }

    private void updateBatteryUi() {
        if (battIcon != null) battIcon.setBattery(battPct, battCharging);
        if (battMain != null) battMain.setText((battCharging ? "⚡" : "") + battPct + "%");
        if (battSub != null && !battDetail.isEmpty()) battSub.setText(battDetail);
    }

    private void refreshLocal() {
        updateBatteryUi();
        updateBlackoutBtn();
        Context ctx = getContext();
        if (audio != null && audioSub != null) {
            try {
                int s = AudioManager.STREAM_MUSIC, cur = audio.getStreamVolume(s), max = Math.max(1, audio.getStreamMaxVolume(s));
                boolean muted = cur == 0 || audio.isStreamMute(s);
                audioSub.setText(muted ? "已静音 (0%)" : ("媒体音量 " + Math.round(cur * 100f / max) + "% (" + cur + "/" + max + ")"));
                if (volProg != null) { volProg.setMax(max); volProg.setProgress(cur); }
            } catch (RuntimeException ignored) {}
        }
        if (perfMain != null) {
            try {
                ActivityManager am = ctx.getSystemService(ActivityManager.class);
                if (am != null) {
                    ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    long used = Math.max(0L, mi.totalMem - mi.availMem);
                    int pct = mi.totalMem > 0 ? Math.round(used * 100f / mi.totalMem) : 50;
                    double availGb = mi.availMem / (1024.0 * 1024.0 * 1024.0), totGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0);
                    perfMain.setText(String.format(Locale.US, "可用 %.1f / %.1f GB", availGb, totGb));
                    if (perfSub != null) perfSub.setText("内存占用 " + pct + "% · " + Runtime.getRuntime().availableProcessors() + " 核处理器");
                    if (perfProg != null) perfProg.setProgress(pct);
                }
            } catch (RuntimeException ignored) {}
        }
        if (netMain != null) {
            long now = SystemClock.elapsedRealtime(), rx = TrafficStats.getTotalRxBytes(), tx = TrafficStats.getTotalTxBytes();
            if (rx >= 0 && tx >= 0) {
                if (lastNetMs > 0 && lastRxBytes >= 0 && now > lastNetMs) {
                    double sec = (now - lastNetMs) / 1000.0;
                    rxRate = Math.max(0.0, (rx - lastRxBytes) / sec);
                    txRate = Math.max(0.0, (tx - lastTxBytes) / sec);
                }
                rxTotalMb = rx / (1024.0 * 1024.0);
                lastNetMs = now; lastRxBytes = rx; lastTxBytes = tx;
                netMain.setText("↓ " + formatRate(rxRate) + " · ↑ " + formatRate(txRate));
                if (netSub != null) netSub.setText(String.format(Locale.US, "累计下行 %.1f MB", rxTotalMb));
            }
        }
        if (storageMain != null) {
            try {
                StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
                long total = sf.getTotalBytes(), avail = sf.getAvailableBytes(), used = Math.max(0L, total - avail);
                int pct = total > 0 ? Math.round(used * 100f / total) : 50;
                storageMain.setText(String.format(Locale.US, "可用 %.1f / %.0f GB", avail / (1024.0 * 1024.0 * 1024.0), total / (1024.0 * 1024.0 * 1024.0)));
                int br = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
                if (storageSub != null) storageSub.setText("已用 " + pct + "% · 主屏亮度 " + Math.max(1, Math.min(100, Math.round(br * 100f / 255f))) + "%");
                if (storageProg != null) storageProg.setProgress(pct);
            } catch (RuntimeException ignored) {}
        }
    }

    private void refreshTelemetry() {
        SystemBridgeClient.queryTelemetry(getContext(), t -> {
            if (!isAttachedToWindow() || !t.valid) return;
            if (wifiMain != null) wifiMain.setText(t.wifiEnabled ? (t.wifiSsid.isEmpty() ? "Wi-Fi 已连接" : t.wifiSsid) : "Wi-Fi 已关闭");
            if (wifiSub != null) wifiSub.setText(t.wifiEnabled ? (t.wifiDetail.isEmpty() ? "无线局域网在线" : t.wifiDetail) : "可在控制中心开启");
            if (btMain != null) btMain.setText(t.btEnabled ? "蓝牙已开启" : "蓝牙已关闭");
            if (btSub != null) btSub.setText(t.btEnabled ? (t.btName.isEmpty() ? "暂无已连音频设备" : ("已连：" + t.btName)) : "未开启蓝牙");
            if (audioRoute != null && !t.audioRoute.isEmpty()) audioRoute.setText(t.audioRoute);
            if (mediaTitle != null) {
                mediaTitle.setText(t.mediaTitle.isEmpty() ? "当前暂无播放媒体" : t.mediaTitle);
            }
            if (mediaSub != null) {
                if (!t.mediaTitle.isEmpty()) {
                    String st = t.mediaState == 3 ? "播放中" : (t.mediaState == 2 ? "已暂停" : "");
                    String meta = t.mediaArtist.isEmpty() ? t.mediaAppLabel : (t.mediaArtist + (t.mediaAppLabel.isEmpty() ? "" : " · " + t.mediaAppLabel));
                    mediaSub.setText(st.isEmpty() ? meta : (st + (meta.isEmpty() ? "" : " · " + meta)));
                } else {
                    mediaSub.setText("点按下方按钮发送播放控制");
                }
            }
            if (calBody != null && !t.calendarText.isEmpty()) calBody.setText(t.calendarText);
        });
    }

    private static String formatRate(double bps) {
        if (bps < 1024.0) return String.format(Locale.US, "%.0f B/s", bps);
        if (bps < 1024.0 * 1024.0) return String.format(Locale.US, "%.1f KB/s", bps / 1024.0);
        return String.format(Locale.US, "%.2f MB/s", bps / (1024.0 * 1024.0));
    }

    private static String bootIdentity(Context ctx) {
        try {
            int b = Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            if (b >= 0) return "boot:" + b;
        } catch (RuntimeException ignored) {}
        return PROCESS_BOOT;
    }

    private long remaining(long now, long dl) {
        if (dl > 0) return (!boot.equals(toolPrefs.getString("boot", "")) || dl <= now || dl - now > POMODORO_PERIOD) ? 0 : (dl - now);
        return Math.max(0, Math.min(POMODORO_PERIOD, toolPrefs.getLong("paused", POMODORO_PERIOD)));
    }

    private void renderPomodoro() {
        if (pomoCountdown == null || pomoToggle == null) return;
        long dl = toolPrefs.getLong("deadline", 0), left = remaining(SystemClock.elapsedRealtime(), dl);
        long sec = (left + 999) / 1000;
        pomoCountdown.setText(String.format(Locale.ROOT, "%02d:%02d", sec / 60, sec % 60));
        pomoToggle.setText(dl > 0 && left > 0 ? "暂停" : "开始专注");
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Intent sticky = getContext().registerReceiver(battReceiver,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED);
        receivingBattery = true;
        if (sticky != null) battReceiver.onReceive(getContext(), sticky);
        if (widgetHost != null && ThemePalette.getWidgetId(getContext()) > 0 && !widgetListening) {
            try { widgetHost.startListening(); widgetListening = true; } catch (RuntimeException ignored) {}
        }
        tick.run();
    }

    @Override protected void onDetachedFromWindow() {
        main.removeCallbacks(tick);
        if (receivingBattery) { getContext().unregisterReceiver(battReceiver); receivingBattery = false; }
        if (widgetHost != null && widgetListening) {
            try { widgetHost.stopListening(); } catch (RuntimeException ignored) {}
            widgetListening = false;
        }
        super.onDetachedFromWindow();
    }

    private int dp(float v) { return HyperUi.dp(getContext(), v); }
    private LinearLayout makeCard(Context ctx) {
        LinearLayout c = new LinearLayout(ctx); c.setOrientation(VERTICAL);
        GradientDrawable gd = new GradientDrawable(); gd.setColor(theme.cardBgColor); gd.setCornerRadius(dp(12)); gd.setStroke(1, theme.cardStrokeColor);
        c.setBackground(gd); c.setPadding(dp(11), dp(9), dp(11), dp(9));
        return c;
    }
    private TextView label(String text, float sp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(text); t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); t.setTextColor(color);
        if (bold) t.getPaint().setFakeBoldText(true);
        return t;
    }
    private TextView miniPill(String text, Runnable onClick) {
        TextView t = label(text, 11f, theme.titleColor, true);
        GradientDrawable gd = new GradientDrawable(); gd.setColor(theme.pillBgColor); gd.setCornerRadius(dp(8)); gd.setStroke(1, theme.cardStrokeColor);
        t.setBackground(gd); t.setPadding(dp(8), dp(4), dp(8), dp(4));
        t.setOnClickListener(v -> onClick.run());
        return t;
    }
    private TextView pillBtn(String text, Runnable onClick) {
        TextView t = label(text, 11.5f, theme.titleColor, true);
        t.setGravity(Gravity.CENTER); t.setSingleLine(true); t.setMinHeight(dp(34));
        GradientDrawable gd = new GradientDrawable(); gd.setColor(theme.pillBgColor); gd.setCornerRadius(dp(9)); gd.setStroke(1, theme.cardStrokeColor);
        t.setBackground(gd); t.setPadding(dp(8), dp(5), dp(8), dp(5));
        t.setOnClickListener(v -> onClick.run());
        return t;
    }
    private LayoutParams gapLp(boolean rightMargin) {
        LayoutParams lp = new LayoutParams(0, -2, 1f);
        if (rightMargin) lp.rightMargin = dp(5);
        return lp;
    }
}
