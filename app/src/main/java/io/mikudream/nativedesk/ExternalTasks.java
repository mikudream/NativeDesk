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
    private enum Op { LIST_EXTERNAL_TASKS, FOCUS_EXTERNAL_TASK, CLOSE_EXTERNAL_TASK }
    private Op pending;
    private long listIssued;
    private String notice = "";
    private final Runnable timeout = () -> {
        ++generation; // A late result must not dismiss or repaint the refreshed panel.
        if (pending == Op.CLOSE_EXTERNAL_TASK) refresh("关闭请求超时，结果未确认。");
        else unavailable();
    };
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
        TextView done = text("关闭面板",13); done.setOnClickListener(v -> close.run()); header.addView(done);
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
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); refresh(""); }
    @Override protected void onDetachedFromWindow() {
        ++generation; main.removeCallbacks(timeout); main.removeCallbacks(expiry); rows.removeAllViews(); super.onDetachedFromWindow();
    }
    private void unavailable() { rows.removeAllViews(); status.setText(notice + "外屏任务不可用，请重新打开"); }
    private void refresh(String message) { notice = message; request(Op.LIST_EXTERNAL_TASKS,null); }
    private void request(Op op,String handle) {
        int ticket = ++generation; main.removeCallbacks(timeout); main.removeCallbacks(expiry); rows.removeAllViews();
        if (!external()) { unavailable(); return; }
        long issued = SystemClock.elapsedRealtime();
        if (op != Op.LIST_EXTERNAL_TASKS && issued - listIssued >= 55_000) { refresh("列表已过期。"); return; }
        pending = op;
        if (op == Op.LIST_EXTERNAL_TASKS) listIssued = issued; else notice = "";
        status.setText(op == Op.CLOSE_EXTERNAL_TASK ? "正在关闭窗口…" : op == Op.FOCUS_EXTERNAL_TASK ? "正在切换…" : notice + "正在读取…");
        Intent req = new Intent("io.mikudream.nativedesk." + op.name()).setPackage("android")
                .putExtra("displayId",getDisplay().getDisplayId()).putExtra("issued",issued);
        if (handle != null) req.putExtra("handle",handle);
        main.postDelayed(timeout,3500);
        try { getContext().getApplicationContext().sendOrderedBroadcast(req,null,new Reply(this,ticket,op),main,Activity.RESULT_CANCELED,null,null); }
        catch (RuntimeException denied) { main.removeCallbacks(timeout); unavailable(); }
    }
    private static final class Reply extends BroadcastReceiver {
        final WeakReference<ExternalTasks> view; final int ticket; final Op op;
        Reply(ExternalTasks v,int ticket,Op op) { view = new WeakReference<>(v); this.ticket = ticket; this.op = op; }
        @Override public void onReceive(Context context, Intent ignored) {
            ExternalTasks v = view.get();
            if (v == null || v.generation != ticket || !v.isAttachedToWindow()) return;
            v.main.removeCallbacks(v.timeout);
            if (!v.external()) { v.unavailable(); return; }
            boolean ok = getResultCode() == Activity.RESULT_OK;
            if (op == Op.CLOSE_EXTERNAL_TASK) { v.refresh(ok ? "窗口已关闭。" : "未能确认关闭，列表可能已变化。"); return; }
            if (!ok) { if (op == Op.FOCUS_EXTERNAL_TASK) v.refresh("无法切换，列表可能已变化。"); else v.unavailable(); return; }
            if (op == Op.FOCUS_EXTERNAL_TASK) { v.close.run(); return; }
            try { v.render(getResultExtras(false)); } catch (RuntimeException malformed) { v.unavailable(); }
        }
    }
    private void render(Bundle result) {
        ArrayList<String> handles = result == null ? null : result.getStringArrayList("handles");
        ArrayList<String> packages = result == null ? null : result.getStringArrayList("packages");
        if (handles == null || packages == null || handles.size() != packages.size() || handles.size() > 32) { unavailable(); return; }
        main.postDelayed(expiry,Math.max(0L,listIssued + 55_000 - SystemClock.elapsedRealtime()));
        status.setText(notice + (handles.isEmpty() ? "此外屏暂无运行中的应用" : "选择窗口以切换到前台"));
        final int snapshot = generation;
        PackageManager pm = getContext().getPackageManager();
        for (int k = 0; k < packages.size(); k++) {
            String handle = handles.get(k), pkg = packages.get(k), label = pkg;
            if (handle == null || pkg == null) continue;
            try { label = pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString(); } catch (PackageManager.NameNotFoundException invisible) { /* Show package name. */ }
            String title = label + "  ·  " + (k + 1);
            LinearLayout line = new LinearLayout(getContext()); rows.addView(line);
            TextView row = text(title,14); row.setSingleLine(); row.setEllipsize(TextUtils.TruncateAt.END);
            row.setFocusable(true); row.setOnClickListener(v -> { if (generation == snapshot) request(Op.FOCUS_EXTERNAL_TASK,handle); });
            line.addView(row,new LayoutParams(0,-2,1));
            TextView end = text("关闭",13); end.setContentDescription("关闭窗口：" + title); end.setFocusable(true);
            end.setOnClickListener(v -> { if (generation == snapshot) confirmClose(title,handle); }); line.addView(end);
        }
    }
    // Inline confirmation stays on the guarded external overlay; no default-display dialog.
    private void confirmClose(String title,String handle) {
        if (!external()) { unavailable(); return; }
        final int ticket = ++generation;
        rows.removeAllViews(); status.setText("关闭窗口「" + title + "」？未保存的内容可能丢失。");
        LinearLayout actions = new LinearLayout(getContext()); rows.addView(actions);
        TextView cancel = text("取消",14), confirm = text("确认关闭窗口",14);
        cancel.setFocusable(true); confirm.setFocusable(true);
        cancel.setOnClickListener(v -> { if (generation == ticket) refresh(""); });
        confirm.setOnClickListener(v -> { if (generation == ticket) request(Op.CLOSE_EXTERNAL_TASK,handle); });
        actions.addView(cancel); actions.addView(confirm);
    }
}
