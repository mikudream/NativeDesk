package io.mikudream.nativedesk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Display;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;

/** Content only. The dock owns the independent external overlay and its removal. */
public final class NotificationPanel extends LinearLayout {
    private final Display expected;
    private final TextView status;
    private final LinearLayout rows;
    private boolean receiverRegistered, observerRegistered, monitoring, screenOff, showing;

    public NotificationPanel(Context externalWindowContext, Runnable onClose) {
        super(externalWindowContext);
        expected = externalWindowContext.getDisplay();
        if (!externalWindowContext.isUiContext() || !NativeOutput.isDesktop(externalWindowContext, expected))
            throw new IllegalArgumentException("Confirmed external window context required");
        setOrientation(VERTICAL);
        setBackgroundColor(0xff202329);
        int pad = dp(12); setPadding(pad, pad, pad, pad);
        setSaveEnabled(false);
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        setImportantForContentCapture(IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        LinearLayout bar = new LinearLayout(getContext());
        TextView heading = label("通知中心", 17);
        bar.addView(heading, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        TextView close = label("关闭", 15);
        close.setPadding(pad, dp(6), pad, dp(6)); close.setFocusable(true);
        close.setOnClickListener(v -> onClose.run()); bar.addView(close); addView(bar);
        status = label("", 14); addView(status);
        ScrollView scroll = new ScrollView(getContext());
        rows = new LinearLayout(getContext()); rows.setOrientation(VERTICAL); scroll.addView(rows);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private TextView label(String text, int sp) {
        TextView v = new TextView(getContext()); v.setTextColor(Color.WHITE); v.setTextSize(sp);
        v.setText(text); v.setMaxLines(3); v.setEllipsize(TextUtils.TruncateAt.END); v.setSaveEnabled(false); return v;
    }
    private boolean external() {
        Display actual = getDisplay();
        return actual != null && expected.getDisplayId() == actual.getDisplayId() && NativeOutput.isDesktop(getContext(), actual);
    }
    private String blocked() {
        if (!monitoring || !external()) return "通知不可用";
        if (screenOff || !ExternalNotifications.unlocked(getContext())) return "设备已锁定 · 不显示通知";
        if (!ExternalNotifications.available(getContext())) return "通知访问未开启或尚未连接";
        return null;
    }
    private void clear(String message) {
        if (rows.getChildCount() > 0) rows.removeAllViews();
        showing = false; status.setText(message);
    }
    private void render() {
        if (!isAttachedToWindow()) return;
        String reason = blocked();
        if (reason != null) { clear(reason); return; }
        List<ExternalNotifications.Row> items = ExternalNotifications.snapshot(getContext());
        reason = blocked();
        if (reason != null || items == null) { clear(reason != null ? reason : "通知不可用"); return; }
        clear(items.isEmpty() ? "暂无可显示通知" : "");
        for (ExternalNotifications.Row item : items) {
            TextView v = label(item.app + (item.title.isEmpty() ? "" : "\n" + item.title)
                    + (item.text.isEmpty() ? "" : "\n" + item.text), 14);
            v.setPadding(0, dp(6), 0, dp(6)); rows.addView(v);
        }
        showing = true;
    }
    private final Runnable refresh = this::render;
    private final Runnable changed = () -> {
        if (!isAttachedToWindow()) return;
        String reason = blocked();
        removeCallbacks(refresh);
        if (reason != null) clear(reason); else post(refresh);
    };
    // Screen broadcasts cover common transitions; poll as a backstop for keyguard, grant,
    // display confirmation expiry, or a listener that silently becomes unavailable.
    private final Runnable guard = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow()) return;
            String reason = blocked();
            if (reason != null) clear(reason); else if (!showing) render();
            postDelayed(this, 500L);
        }
    };
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            screenOff = Intent.ACTION_SCREEN_OFF.equals(i.getAction()); changed.run();
        }
    };
    private final ContentObserver grants = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { changed.run(); }
    };
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        screenOff = false;
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON); filter.addAction(Intent.ACTION_USER_PRESENT);
            getContext().registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED); receiverRegistered = true;
            getContext().getContentResolver().registerContentObserver(Settings.Secure.getUriFor("enabled_notification_listeners"), false, grants);
            observerRegistered = true;
            monitoring = true;
        } catch (RuntimeException unavailable) { monitoring = false; }
        ExternalNotifications.observe(changed); guard.run();
    }
    @Override protected void onDetachedFromWindow() {
        monitoring = false;
        ExternalNotifications.forget(changed); removeCallbacks(refresh); removeCallbacks(guard);
        if (receiverRegistered) { getContext().unregisterReceiver(screen); receiverRegistered = false; }
        if (observerRegistered) { getContext().getContentResolver().unregisterContentObserver(grants); observerRegistered = false; }
        clear(""); super.onDetachedFromWindow();
    }
}
