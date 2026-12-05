package io.mikudream.nativedesk;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import java.lang.ref.WeakReference;
import java.util.ArrayList;

/** Live external windows, not launch shortcuts. Mount at WRAP_CONTENT: empty content has zero width. */
public final class DockRunningApps extends LinearLayout {
    private static final String ACTION = "io.mikudream.nativedesk.";
    private static final long REFRESH_MS = 4000, TIMEOUT_MS = 3500;
    private final Display target;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable poll = () -> request(null);
    private final Runnable timeout = this::failed;
    private boolean visible, pending;
    private int generation;

    public DockRunningApps(Context ctx, Display display) {
        super(ctx);
        target = display;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setBaselineAligned(false);
    }

    private int dp(int n) { return HyperUi.dp(getContext(), n); }
    private boolean active() { return visible && isAttachedToWindow() && isShown() && getWindowVisibility() == VISIBLE; }
    private boolean external() {
        try {
            Display window = getDisplay(), context = getContext().getDisplay();
            return active() && target != null && target.isValid() && target.getDisplayId() > Display.DEFAULT_DISPLAY
                    && window != null && window.getDisplayId() == target.getDisplayId()
                    && context != null && context.getDisplayId() == target.getDisplayId()
                    && NativeOutput.isDesktop(getContext(), target);
        } catch (RuntimeException removed) { return false; }
    }
    @Override public void onVisibilityAggregated(boolean shown) {
        super.onVisibilityAggregated(shown);
        if (visible == shown) return;
        visible = shown;
        if (shown) main.post(poll); else stop();
    }
    @Override protected void onDetachedFromWindow() {
        visible = false; stop(); super.onDetachedFromWindow();
    }
    private void stop() {
        ++generation; pending = false;
        main.removeCallbacks(poll); main.removeCallbacks(timeout);
        removeAllViews();
    }
    private void schedule(long delay) {
        main.removeCallbacks(poll);
        if (active()) main.postDelayed(poll, delay);
    }
    private void failed() { stop(); schedule(REFRESH_MS); }
    private void request(String handle) {
        if (pending) return; // A LIST rotates handles; never send an older handle while a LIST is in flight.
        main.removeCallbacks(poll);
        if (!external()) { failed(); return; }
        boolean focus = handle != null;
        Intent i = new Intent(ACTION + (focus ? "FOCUS_EXTERNAL_TASK" : "LIST_EXTERNAL_TASKS"))
                .setPackage("android").putExtra("client", "dock").putExtra("displayId", target.getDisplayId())
                .putExtra("issued", SystemClock.elapsedRealtime());
        if (focus) i.putExtra("handle", handle);
        pending = true;
        main.postDelayed(timeout, TIMEOUT_MS);
        try {
            getContext().getApplicationContext().sendOrderedBroadcast(i, null, new Reply(this, ++generation, focus),
                    main, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException denied) { failed(); }
    }
    private static final class Reply extends BroadcastReceiver {
        final WeakReference<DockRunningApps> ref; final int ticket; final boolean focus;
        Reply(DockRunningApps v, int ticket, boolean focus) {
            ref = new WeakReference<>(v); this.ticket = ticket; this.focus = focus;
        }
        @Override public void onReceive(Context c, Intent ignored) {
            DockRunningApps v = ref.get();
            if (v == null || ticket != v.generation) return;
            v.main.removeCallbacks(v.timeout); v.pending = false;
            if (!v.external() || getResultCode() != Activity.RESULT_OK) { v.failed(); return; }
            if (focus) { v.stop(); v.schedule(0); return; }
            try { v.render(getResultExtras(false)); v.schedule(REFRESH_MS); }
            catch (RuntimeException malformed) { v.failed(); }
        }
    }
    private void render(Bundle b) {
        ArrayList<String> packages = b == null ? null : b.getStringArrayList("packages");
        ArrayList<String> handles = b == null ? null : b.getStringArrayList("handles");
        if (packages == null || handles == null || packages.size() != handles.size() || handles.size() > 32)
            throw new IllegalArgumentException("invalid snapshot");
        // Adapt ExtBridge ee4eca4 updateTaskStrip's display-width budget and external-window slot.
        int available = getResources().getDisplayMetrics().widthPixels - dp(418);
        int count = Math.min(packages.size(), Math.max(1, Math.min(9, available / dp(44))));
        for (int k = 0; k < count; k++) {
            String pkg = packages.get(k), handle = handles.get(k);
            if (pkg == null || pkg.isEmpty() || handle == null || handle.isEmpty()) throw new IllegalArgumentException("empty selection");
            LinearLayout row = (LinearLayout) getChildAt(k);
            if (row == null || !pkg.equals(row.getTag())) {
                if (row != null) removeViewAt(k);
                row = makeSlot(pkg, k);
                LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                lp.leftMargin = dp(2); lp.rightMargin = dp(2); addView(row, k, lp);
            }
            row.setOnClickListener(v -> request(handle)); // Same package may have several independent windows.
        }
        while (getChildCount() > count) removeViewAt(getChildCount() - 1);
    }
    private GradientDrawable background(int color, int radius) {
        GradientDrawable bg = new GradientDrawable(); bg.setColor(color); bg.setCornerRadius(dp(radius)); return bg;
    }
    private LinearLayout makeSlot(String pkg, int index) {
        Context ctx = getContext(); PackageManager pm = ctx.getPackageManager();
        Drawable icon = pm.getDefaultActivityIcon(); CharSequence label = pkg;
        try {
            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
            icon = info.loadIcon(pm); label = info.loadLabel(pm);
        } catch (PackageManager.NameNotFoundException invisible) { /* Broker identity remains authoritative. */ }
        LinearLayout slot = new LinearLayout(ctx); slot.setTag(pkg); slot.setOrientation(VERTICAL);
        slot.setGravity(Gravity.CENTER); slot.setPadding(dp(6), dp(3), dp(6), dp(3));
        slot.setBackground(background(0x18FFFFFF, 10)); slot.setFocusable(true);
        slot.setContentDescription("切换到 " + label + " · " + (index + 1)); slot.setTooltipText(label);
        ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.FIT_CENTER); iv.setImageDrawable(icon);
        slot.addView(iv, new LayoutParams(dp(28), dp(28)));
        // No focused-state flag in the protected snapshot: use the upstream onExt dot only.
        View dot = new View(ctx); dot.setBackground(background(0xFF94A3B8, 2));
        LayoutParams dl = new LayoutParams(dp(6), dp(3)); dl.topMargin = dp(2); slot.addView(dot, dl);
        return slot;
    }
}
