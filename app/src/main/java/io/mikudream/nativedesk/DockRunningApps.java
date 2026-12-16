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
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** Live external windows with focus highlight, stage animation hooks, and task bubble menu. */
public final class DockRunningApps extends LinearLayout {
    interface Listener {
        void onMinimizeTask(View anchor, DockTaskBubble.TaskInfo task);
        void onRestoreTask(View anchor, DockTaskBubble.TaskInfo task, Runnable focusAction);
        void onOpenBubble(View anchor, DockTaskBubble.TaskInfo task);
        void onSnapshotUpdated(List<DockTaskBubble.TaskInfo> tasks, SystemBridgeClient.SplitState splitState);
    }

    private static final String ACTION = "io.mikudream.nativedesk.";
    private static final long REFRESH_MS = 3500, TIMEOUT_MS = 3500;
    private final Display target;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable poll = () -> request(null);
    private final Runnable timeout = this::failed;
    private final ArrayList<DockTaskBubble.TaskInfo> latestTasks = new ArrayList<>();
    private SystemBridgeClient.SplitState latestSplit = new SystemBridgeClient.SplitState();
    private boolean visible, pending;
    private int generation;
    private long lastBubbleOpenMs;

    public DockRunningApps(Context ctx, Display display) {
        this(ctx, display, null);
    }

    DockRunningApps(Context ctx, Display display, Listener listener) {
        super(ctx);
        target = display;
        this.listener = listener;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setBaselineAligned(false);
    }

    List<DockTaskBubble.TaskInfo> snapshotTasks() { return new ArrayList<>(latestTasks); }
    SystemBridgeClient.SplitState snapshotSplit() { return latestSplit; }

    void refreshNow() {
        if (!pending && active()) {
            main.removeCallbacks(poll);
            main.post(poll);
        }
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
        latestTasks.clear();
        removeAllViews();
    }
    private void schedule(long delay) {
        main.removeCallbacks(poll);
        if (active()) main.postDelayed(poll, delay);
    }
    private void failed() { stop(); schedule(REFRESH_MS); }
    private void request(String handle) {
        if (pending) return;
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
            if (focus) { v.stop(); v.schedule(140); return; }
            try { v.render(getResultExtras(false)); v.schedule(REFRESH_MS); }
            catch (RuntimeException malformed) { v.failed(); }
        }
    }
    private void render(Bundle b) {
        ArrayList<String> packages = b == null ? null : b.getStringArrayList("packages");
        ArrayList<String> handles = b == null ? null : b.getStringArrayList("handles");
        ArrayList<Integer> modes = b == null ? null : b.getIntegerArrayList("windowModes");
        ArrayList<Integer> taskIds = b == null ? null : b.getIntegerArrayList("taskIds");
        int focusedIndex = b == null ? -1 : b.getInt("focusedIndex", -1);
        latestSplit = b == null ? new SystemBridgeClient.SplitState()
                : SystemBridgeClient.SplitState.fromBundle(b.getBundle("splitState"));
        if (packages == null || handles == null || packages.size() != handles.size() || handles.size() > 32)
            throw new IllegalArgumentException("invalid snapshot");

        latestTasks.clear();
        int available = getResources().getDisplayMetrics().widthPixels - dp(400);
        int count = Math.min(packages.size(), Math.max(1, Math.min(9, available / dp(44))));
        for (int k = 0; k < packages.size(); k++) {
            String pkg = packages.get(k), handle = handles.get(k);
            if (pkg == null || pkg.isEmpty() || handle == null || handle.isEmpty()) throw new IllegalArgumentException("empty selection");
            int tid = (taskIds != null && k < taskIds.size() && taskIds.get(k) != null) ? taskIds.get(k) : -1;
            int winMode = (modes != null && k < modes.size() && modes.get(k) != null) ? modes.get(k) : 0;
            boolean focused = (k == focusedIndex);
            boolean inSplit = latestSplit.active && tid > 0 && (tid == latestSplit.slot0TaskId || tid == latestSplit.slot1TaskId);
            SlotMeta cached = (k < getChildCount() && pkg.equals(getChildAt(k).getTag()))
                    ? (SlotMeta) getChildAt(k).getTag(R_SLOT_TAG) : null;
            if (k < count) {
                LinearLayout row = (LinearLayout) getChildAt(k);
                if (row == null || !pkg.equals(row.getTag())) {
                    if (row != null) removeViewAt(k);
                    row = makeSlot(pkg, k);
                    LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    lp.leftMargin = dp(2); lp.rightMargin = dp(2); addView(row, k, lp);
                }
                applySlotStyle(row, focused, inSplit);
                SlotMeta meta = (SlotMeta) row.getTag(R_SLOT_TAG);
                DockTaskBubble.TaskInfo info = new DockTaskBubble.TaskInfo(
                        handle, pkg, meta != null ? meta.label : pkg, meta != null ? meta.icon : null,
                        tid, winMode, focused, inSplit);
                latestTasks.add(info);
                final LinearLayout slotView = row;
                final boolean[] secDown = {false};
                Runnable openBubble = () -> {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastBubbleOpenMs < 240L || listener == null) return;
                    lastBubbleOpenMs = now;
                    listener.onOpenBubble(slotView, info);
                };
                row.setOnClickListener(v -> {
                    if (focused && !inSplit) {
                        if (listener != null) listener.onMinimizeTask(slotView, info);
                        else DesktopActivity.open(getContext(), target);
                    } else {
                        if (listener != null) listener.onRestoreTask(slotView, info, () -> request(handle));
                        else request(handle);
                    }
                });
                row.setOnTouchListener((v, ev) -> {
                    if (ev == null) return false;
                    int act = ev.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN && (ev.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0) {
                        secDown[0] = true; openBubble.run(); return true;
                    }
                    if (secDown[0]) {
                        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) secDown[0] = false;
                        return true;
                    }
                    if (act == MotionEvent.ACTION_DOWN) {
                        v.animate().cancel();
                        v.animate().scaleX(0.86f).scaleY(0.86f).setDuration(80L).start();
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        v.animate().cancel();
                        v.animate().scaleX(1f).scaleY(1f).setDuration(165L)
                                .setInterpolator(new OvershootInterpolator(1.8f)).start();
                    }
                    return false;
                });
                row.setOnGenericMotionListener((v, ev) -> {
                    if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS
                            && ev.getActionButton() == MotionEvent.BUTTON_SECONDARY) {
                        openBubble.run(); return true;
                    }
                    return false;
                });
                row.setOnContextClickListener(v -> { openBubble.run(); return true; });
                row.setOnLongClickListener(v -> { openBubble.run(); return true; });
            } else {
                latestTasks.add(new DockTaskBubble.TaskInfo(handle, pkg, cached != null ? cached.label : pkg,
                        cached != null ? cached.icon : null, tid, winMode, focused, inSplit));
            }
        }
        while (getChildCount() > count) removeViewAt(getChildCount() - 1);
        if (listener != null) listener.onSnapshotUpdated(latestTasks, latestSplit);
    }

    private static final int R_SLOT_TAG = 0x7F0A0101;
    private static final class SlotMeta {
        final String label; final Drawable icon;
        SlotMeta(String label, Drawable icon) { this.label = label; this.icon = icon; }
    }

    private void applySlotStyle(LinearLayout slot, boolean focused, boolean inSplit) {
        slot.setBackground(background(focused ? 0x36FFFFFF : (inSplit ? 0x260D84FF : 0x18FFFFFF), 10));
        View dot = slot.getChildAt(1);
        if (dot != null) {
            dot.setBackground(background(focused || inSplit ? 0xFF38BDF8 : 0xFF94A3B8, 2));
            LayoutParams dl = (LayoutParams) dot.getLayoutParams();
            int targetW = dp(focused || inSplit ? 14 : 6);
            if (dl.width != targetW) { dl.width = targetW; dot.setLayoutParams(dl); }
        }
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
        } catch (PackageManager.NameNotFoundException invisible) {}
        LinearLayout slot = new LinearLayout(ctx); slot.setTag(pkg);
        slot.setTag(R_SLOT_TAG, new SlotMeta(label.toString(), icon));
        slot.setOrientation(VERTICAL);
        slot.setGravity(Gravity.CENTER); slot.setPadding(dp(6), dp(3), dp(6), dp(3));
        slot.setBackground(background(0x18FFFFFF, 10)); slot.setFocusable(true);
        slot.setContentDescription("切换到 " + label + " · " + (index + 1)); slot.setTooltipText(label);
        ImageView iv = new ImageView(ctx); iv.setScaleType(ImageView.ScaleType.FIT_CENTER); iv.setImageDrawable(icon);
        slot.addView(iv, new LayoutParams(dp(28), dp(28)));
        View dot = new View(ctx); dot.setBackground(background(0xFF94A3B8, 2));
        LayoutParams dl = new LayoutParams(dp(6), dp(3)); dl.topMargin = dp(2); slot.addView(dot, dl);
        return slot;
    }
}
