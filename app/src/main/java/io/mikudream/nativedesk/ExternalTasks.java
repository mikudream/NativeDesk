package io.mikudream.nativedesk;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Display;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;

/** Content only. Dock owns the explicitly external overlay window and removes it on detach/hotplug. */
public final class ExternalTasks extends LinearLayout {
    private final Display target;
    private final Runnable close;
    private final LinearLayout rows;
    private final TextView status;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int generation;
    private final Runnable timeout = () -> { ++generation; unavailable(); };
    // The broker expires selections after a minute. Do not retain app names or offer stale clicks.
    private final Runnable expiry = this::expire;
    private void expire() { if (isAttachedToWindow()) close.run(); }

    public ExternalTasks(Context externalWindowContext, Display display, Runnable onClose) {
        super(externalWindowContext);
        target = display; close = onClose;
        setOrientation(VERTICAL); setPadding(dp(14),dp(10),dp(14),dp(10));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(HyperUi.FLYOUT_BG);
        bg.setCornerRadius(dp(20)); bg.setStroke(dp(1),HyperUi.FLYOUT_STROKE); setBackground(bg);
        LinearLayout header = new LinearLayout(getContext()); addView(header);
        TextView title = text("外屏运行中的应用", 16); header.addView(title,new LayoutParams(0,-2,1));
        TextView done = text("关闭",13); done.setOnClickListener(v -> close.run()); header.addView(done);
        status = text("正在读取…", 13); addView(status);
        ScrollView scroll = new ScrollView(getContext()) {
            @Override protected void onMeasure(int width, int height) {
                int cap = Math.min(dp(320), getResources().getDisplayMetrics().heightPixels / 2);
                if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED) cap = Math.min(cap,MeasureSpec.getSize(height));
                super.onMeasure(width,MeasureSpec.makeMeasureSpec(cap,MeasureSpec.AT_MOST));
            }
        };
        addView(scroll); rows = new LinearLayout(getContext()); rows.setOrientation(VERTICAL); scroll.addView(rows);
    }

    private int dp(int size) { return HyperUi.dp(getContext(),size); }
    private TextView text(String label, int size) {
        TextView t = new TextView(getContext()); t.setTextColor(Color.WHITE); t.setTextSize(size); t.setText(label);
        t.setPadding(dp(7),dp(8),dp(7),dp(8)); return t;
    }
    private boolean external() {
        try {
            Display contextDisplay = getContext().getDisplay(), actual = getDisplay();
            return isAttachedToWindow() && target != null && target.isValid() && target.getDisplayId() > Display.DEFAULT_DISPLAY
                    && actual != null && actual.getDisplayId() == target.getDisplayId() && contextDisplay != null
                    && contextDisplay.getDisplayId() == target.getDisplayId() && NativeOutput.isDesktop(getContext(),target);
        } catch (RuntimeException detached) { return false; }
    }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); request(null); }
    @Override protected void onDetachedFromWindow() {
        ++generation; main.removeCallbacks(timeout); main.removeCallbacks(expiry); rows.removeAllViews(); super.onDetachedFromWindow();
    }
    private void unavailable() { rows.removeAllViews(); status.setText("外屏任务不可用，请重新打开"); }
    private void request(String handle) {
        int ticket = ++generation; main.removeCallbacks(timeout); main.removeCallbacks(expiry); rows.removeAllViews();
        if (!external()) { unavailable(); return; }
        boolean focus = handle != null;
        status.setText(focus ? "正在切换…" : "正在读取…");
        Intent req = new Intent("io.mikudream.nativedesk." + (focus ? "FOCUS_EXTERNAL_TASK" : "LIST_EXTERNAL_TASKS"))
                .setPackage("android").putExtra("displayId",target.getDisplayId()).putExtra("issued",SystemClock.elapsedRealtime());
        if (focus) req.putExtra("handle",handle);
        main.postDelayed(timeout,3500);
        try { getContext().getApplicationContext().sendOrderedBroadcast(req,null,new Reply(this,ticket,focus),main,Activity.RESULT_CANCELED,null,null); }
        catch (RuntimeException denied) { main.removeCallbacks(timeout); unavailable(); }
    }
    private static final class Reply extends BroadcastReceiver {
        final WeakReference<ExternalTasks> view; final int ticket; final boolean focus;
        Reply(ExternalTasks v,int ticket,boolean focus) { view = new WeakReference<>(v); this.ticket = ticket; this.focus = focus; }
        @Override public void onReceive(Context context, Intent ignored) {
            ExternalTasks v = view.get();
            if (v == null || v.generation != ticket || !v.isAttachedToWindow()) return;
            v.main.removeCallbacks(v.timeout);
            if (getResultCode() != Activity.RESULT_OK || !v.external()) { v.unavailable(); return; }
            if (focus) { v.close.run(); return; }
            try { v.render(getResultExtras(false)); } catch (RuntimeException malformed) { v.unavailable(); }
        }
    }
    private void render(Bundle result) {
        ArrayList<String> handles = result == null ? null : result.getStringArrayList("handles");
        ArrayList<String> packages = result == null ? null : result.getStringArrayList("packages");
        if (handles == null || packages == null || handles.size() != packages.size() || handles.size() > 32) { unavailable(); return; }
        main.postDelayed(expiry,55_000);
        status.setText(handles.isEmpty() ? "此外屏暂无运行中的应用" : "选择窗口以切换到前台");
        PackageManager pm = getContext().getPackageManager();
        for (int k = 0; k < packages.size(); k++) {
            String handle = handles.get(k), pkg = packages.get(k), label = pkg;
            if (handle == null || pkg == null) continue;
            try { label = pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString(); } catch (PackageManager.NameNotFoundException invisible) { /* Show package name. */ }
            TextView row = text(label + "  ·  " + (k + 1),14); row.setSingleLine(); row.setEllipsize(TextUtils.TruncateAt.END);
            row.setFocusable(true); row.setOnClickListener(v -> request(handle)); rows.addView(row);
        }
    }
}
