package io.mikudream.nativedesk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import java.util.Locale;

/** Read-only phone status for a dock hosted on another display. */
public final class DockStatusTray extends LinearLayout {
    private final TextView network, volume, battery;
    private final TextClock clock, date;
    private final MiniBatteryView batteryIcon;
    private final ConnectivityManager connectivity;
    private final AudioManager audio;
    private boolean receivingBattery;
    private int volumeIcon;

    public DockStatusTray(Context context) {
        super(context);
        connectivity = context.getSystemService(ConnectivityManager.class);
        audio = context.getSystemService(AudioManager.class);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setBaselineAligned(false);
        setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(HyperUi.CHIP_INACTIVE);
        pill.setCornerRadius(dp(14));
        setBackground(pill);

        network = indicator();
        HyperUi.setStartIcon(network, HyperUi.ICON_NET, Color.WHITE, 14, 2);
        volume = indicator();
        batteryIcon = new MiniBatteryView(context);
        LayoutParams iconParams = new LayoutParams(dp(19), dp(10));
        iconParams.setMarginEnd(dp(3)); addView(batteryIcon, iconParams);
        battery = indicator();
        LinearLayout times = new LinearLayout(context);
        times.setOrientation(VERTICAL);
        times.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        clock = new TextClock(context);
        date = new TextClock(context);
        style(clock, 12, Color.WHITE);
        style(date, 10, 0xFFCBD1DC);
        updateFormats();
        times.addView(clock);
        times.addView(date);
        addView(times);
    }

    private int dp(float size) { return HyperUi.dp(getContext(), size); }

    private TextView indicator() {
        TextView view = new TextView(getContext());
        style(view, 11, Color.WHITE);
        view.setText("—");
        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(7));
        addView(view, lp);
        return view;
    }

    private static void style(TextView view, int sp, int color) {
        view.setTextColor(color);
        view.setTextSize(sp);
        view.setSingleLine(true);
        view.setIncludeFontPadding(false);
        view.setGravity(Gravity.CENTER_VERTICAL);
    }

    private void updateFormats() {
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        clock.setFormat12Hour(DateFormat.getBestDateTimePattern(locale, "hm"));
        clock.setFormat24Hour(DateFormat.getBestDateTimePattern(locale, "Hm"));
        String shortDate = DateFormat.getBestDateTimePattern(locale, "Md");
        date.setFormat12Hour(shortDate);
        date.setFormat24Hour(shortDate);
    }

    @Override protected void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        updateFormats();
    }

    private final BroadcastReceiver batteryChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (isAttachedToWindow()) updateBattery(intent);
        }
    };

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Intent sticky = getContext().registerReceiver(batteryChanges,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED);
        receivingBattery = true;
        updateBattery(sticky);
        // onVisibilityAggregated drives network/audio sampling, including the first draw.
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        removeCallbacks(sample);
        if (visible && isAttachedToWindow()) sample.run();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(sample);
        if (receivingBattery) {
            getContext().unregisterReceiver(batteryChanges);
            receivingBattery = false;
        }
        super.onDetachedFromWindow();
    }

    private void updateBattery(Intent intent) {
        int level = intent == null ? -1 : intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent == null ? 0 : intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0);
        int status = intent == null ? -1 : intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        boolean powered = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                (status == BatteryManager.BATTERY_STATUS_FULL && intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
        String pct = percent(level, scale);
        battery.setTextColor(powered ? HyperUi.HYPER_GREEN : Color.WHITE);
        batteryIcon.setVisibility(level>=0 && scale>0 ? VISIBLE : GONE);
        if (level>=0 && scale>0) batteryIcon.setBattery(Math.min(100,Math.round(100f*level/scale)),powered);
        setValue(battery, (powered ? "⚡" : "") + pct, "电池 " + pct + (powered ? " · 充电中" : ""));
    }

    // Android has no public STREAM_MUSIC volume-change broadcast. Sample both services
    // only while visible; a collapsed Dock does not need periodic Binder reads.
    private final Runnable sample = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow()) return;
            String link = activeTransport();
            setValue(network, link, "网络 · " + link);
            refreshVolume();
            postDelayed(this, 3000L);
        }
    };

    private String activeTransport() {
        if (connectivity == null) return "—";
        try {
            Network active = connectivity.getActiveNetwork();
            if (active == null) return "离线";
            NetworkCapabilities caps = connectivity.getNetworkCapabilities(active);
            if (caps == null) return "—";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "VPN";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "有线";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "移动";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) return "蓝牙";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)) return "USB";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_SATELLITE)) return "卫星";
            return "其他";
        } catch (SecurityException denied) { return "—"; }
    }

    private void refreshVolume() {
        String value = "—";
        boolean muted = false;
        if (audio != null) {
            int stream = AudioManager.STREAM_MUSIC;
            int current = audio.getStreamVolume(stream);
            muted = audio.isStreamMute(stream) || current == 0;
            value = muted ? "0%" : percent(current, audio.getStreamMaxVolume(stream));
        }
        int icon = muted ? HyperUi.ICON_VOLUME_MUTE : HyperUi.ICON_MEDIA;
        if (icon != volumeIcon) {
            HyperUi.setStartIcon(volume, icon, Color.WHITE, 14, 2);
            volumeIcon = icon;
        }
        setValue(volume, value, muted ? "媒体音量 · 静音" : "媒体音量 " + value);
    }

    private static String percent(int value, int max) {
        return value < 0 || max <= 0 ? "—" : Math.min(100, Math.round(100f * value / max)) + "%";
    }

    private static void setValue(TextView view, String text, String description) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
        if (!TextUtils.equals(view.getContentDescription(), description)) view.setContentDescription(description);
    }
}
