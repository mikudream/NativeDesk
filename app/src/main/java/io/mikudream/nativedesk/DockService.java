package io.mikudream.nativedesk;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/** External Dock, stage transition compositor, dashboard sidebar, split divider & cursor overlay. */
public final class DockService extends Service implements DisplayManager.DisplayListener, SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String STORE = "dock", DISPLAY = "physical_display", STOP = "io.mikudream.nativedesk.STOP_DOCK", CHANNEL = "external_dock";
    static final String HIDE_STATUS_BAR = "hide_external_status_bar";
    static final String PREF_SHOW_CURSOR = "show_cursor";
    static final String PREF_BLACKOUT_MIN_BRIGHTNESS = "blackout_min_brightness";
    private static final int NOTIFICATION = 1;
    private static final long AUTO_HIDE_DELAY_MS = 2800L, CURSOR_IDLE_HIDE_MS = 7000L;
    private static final int[] SPLIT_PRESET_PCTS = {30, 40, 50, 60, 70};

    private static DockService activeInstance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private int id = -1, generation;
    private boolean pending;
    private Context extCtx;
    private WindowManager wm;
    private LinearLayout strip;
    private HorizontalScrollView dockWindow;
    private FrameLayout edgeTrigger;
    private WindowManager.LayoutParams dockLp, edgeLp;
    private DisplayManager dm;
    private boolean mounted, dockHidden, imeVisible, pointerInside, trayPressed, inputOnExternal = true;
    private View panel;
    private Panel panelType;
    private DockTaskBubble bubble;
    private DockRunningApps runningApps;
    private DockStatusTray tray;
    private BlackoutSession blackout;

    private StageTransitionView stageView;
    private ExternalDashboardPanel dashboardPanel;
    private WindowManager.LayoutParams dashboardLp;
    private boolean dashboardOpen;

    private FrameLayout splitDividerRoot;
    private TextView splitDividerPill;
    private WindowManager.LayoutParams splitDividerLp;
    private LinearLayout splitMenuRoot;
    private WindowManager.LayoutParams splitMenuLp;
    private TextView splitSwapBtn;
    private final TextView[] splitRatioBtns = new TextView[SPLIT_PRESET_PCTS.length];
    private boolean splitMenuOpen, splitDragging;
    private SystemBridgeClient.SplitState splitState = new SystemBridgeClient.SplitState();

    private CursorView cursorView;
    private WindowManager.LayoutParams cursorLp;
    private boolean cursorVisible;
    private final Runnable hideCursorTask = () -> setCursorVisible(false);

    private final DockRebindState rebindState = new DockRebindState();
    private final Runnable rebindTimeout = this::onRebindTimeout;
    private final Runnable rebindRetry = this::attemptRebindScan;

    private final class BlackoutSession implements HandsetPanelControl.Session {
        private final int external = id;
        private final HandsetBlackoutWindow window = new HandsetBlackoutWindow(DockService.this,
                this::available, HandsetPanelControl::changed);
        @Override public int displayId() { return external; }
        @Override public boolean available() {
            if (this != blackout || external != id || !mounted || strip == null || !strip.isAttachedToWindow()) return false;
            try {
                Display phone = dm.getDisplay(Display.DEFAULT_DISPLAY);
                android.os.UserManager user = getSystemService(android.os.UserManager.class);
                android.os.PowerManager power = getSystemService(android.os.PowerManager.class);
                android.app.KeyguardManager lock = getSystemService(android.app.KeyguardManager.class);
                return user != null && user.isUserForeground() && user.isUserUnlocked()
                        && power != null && power.isInteractive() && lock != null && !lock.isKeyguardLocked()
                        && !lock.isDeviceLocked() && phone != null && phone.isValid() && phone.getState() == Display.STATE_ON
                        && Settings.canDrawOverlays(DockService.this) && DesktopActivity.valid(DockService.this, target());
            } catch (RuntimeException unavailable) { return false; }
        }
        @Override public boolean showing() { return window.isShowing(); }
        @Override public boolean setShowing(boolean show) {
            if (!available()) return false;
            if (show) return window.show(external);
            window.close(); return !window.isShowing();
        }
    }

    private void updateBlackout(boolean clear) {
        if (blackout != null && blackout.showing() && (clear || !blackout.available())) blackout.window.close();
        HandsetPanelControl.changed();
    }

    private final BroadcastReceiver handsetLifecycle = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            updateBlackout(Intent.ACTION_SCREEN_OFF.equals(action) || Intent.ACTION_USER_BACKGROUND.equals(action));
        }
    };

    private final Runnable dismissControl = () -> { if (panelType == Panel.CONTROL && !trayPressed) closePanel(); };
    private final Runnable dismissBubble = this::closeBubble;

    static SharedPreferences dockPreferences(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(STORE, MODE_PRIVATE);
        if (prefs.contains("recent")) prefs.edit().remove("recent").apply();
        String previous = "hide_external_icons";
        if (prefs.contains(previous)) {
            SharedPreferences.Editor edit = prefs.edit();
            if (!prefs.contains(HIDE_STATUS_BAR)) edit.putBoolean(HIDE_STATUS_BAR, prefs.getBoolean(previous, true));
            edit.remove(previous).apply();
        }
        return prefs;
    }

    private void statusBarSession(boolean hide) {
        if (id <= Display.DEFAULT_DISPLAY || !mounted) return;
        sendBroadcast(new Intent("io.mikudream.nativedesk.STATUS_BAR_SESSION").setPackage("com.android.systemui")
                .putExtra("displayId", id).putExtra("hideStatusBar", hide));
    }

    private final Runnable collapse = () -> { if (!pointerInside && panel == null && bubble == null && !splitMenuOpen) applyDockHiddenAnimated(true); };

    private void scheduleCollapse() {
        main.removeCallbacks(collapse);
        boolean autoHide = getSharedPreferences(STORE, MODE_PRIVATE).getBoolean("autohide", false);
        if (!autoHide && !imeVisible) {
            if (dockHidden) applyDockHiddenAnimated(false);
            return;
        }
        if (pointerInside || panel != null || bubble != null || splitMenuOpen) return;
        if (imeVisible) {
            if (!dockHidden) applyDockHiddenAnimated(true);
            return;
        }
        if (!dockHidden) main.postDelayed(collapse, AUTO_HIDE_DELAY_MS);
    }

    private void wakeDockFromEdge() {
        if (dockHidden) applyDockHiddenAnimated(false);
        scheduleCollapse();
    }

    private void applyDockHiddenAnimated(boolean hidden) {
        main.removeCallbacks(collapse);
        if (dockWindow == null || extCtx == null) return;
        if (hidden == dockHidden && ((hidden && dockWindow.getVisibility() != View.VISIBLE)
                || (!hidden && dockWindow.getVisibility() == View.VISIBLE))) {
            if (edgeTrigger != null) edgeTrigger.setVisibility(hidden ? View.VISIBLE : View.GONE);
            return;
        }
        dockHidden = hidden;
        dockWindow.animate().cancel();
        if (hidden) {
            closePanel(); closeBubble(); setSplitMenuOpen(false);
            if (edgeTrigger != null) edgeTrigger.setVisibility(View.VISIBLE);
            dockWindow.animate().translationY(dp(extCtx, 72)).alpha(0f).setDuration(200L)
                    .setInterpolator(new AccelerateInterpolator(1.3f))
                    .withEndAction(() -> {
                        if (dockHidden && dockWindow != null) {
                            dockWindow.setVisibility(View.GONE);
                            dockWindow.setTranslationY(0f);
                            dockWindow.setAlpha(1f);
                        }
                        bringOverlayZOrder();
                    }).start();
        } else {
            if (edgeTrigger != null) edgeTrigger.setVisibility(View.GONE);
            dockWindow.setVisibility(View.VISIBLE);
            dockWindow.setTranslationY(dp(extCtx, 64));
            dockWindow.setAlpha(0f);
            dockWindow.animate().translationY(0f).alpha(1f).setDuration(200L)
                    .setInterpolator(new DecelerateInterpolator(1.5f))
                    .withEndAction(this::bringOverlayZOrder).start();
        }
    }

    static int activeDisplayId() {
        DockService svc = activeInstance;
        return (svc != null && svc.mounted) ? svc.id : Display.INVALID_DISPLAY;
    }

    static boolean isSplitActiveStatic() {
        DockService svc = activeInstance;
        return svc != null && svc.mounted && svc.splitState.active;
    }

    static int getEmptySplitSlotStatic() {
        DockService svc = activeInstance;
        if (svc == null || !svc.mounted || !svc.splitState.active) return -1;
        boolean has0 = svc.splitState.slot0Pkg != null && !svc.splitState.slot0Pkg.isEmpty();
        boolean has1 = svc.splitState.slot1Pkg != null && !svc.splitState.slot1Pkg.isEmpty();
        if (has0 && !has1) return 1;
        if (!has0 && has1) return 0;
        return -1;
    }

    static boolean isDashboardOpenStatic() {
        DockService svc = activeInstance;
        return svc != null && svc.mounted && svc.dashboardOpen;
    }

    static void toggleBlackoutFromUi(Context ctx) {
        DockService svc = activeInstance;
        if (svc == null || svc.blackout == null || !svc.blackout.available()) {
            Toast.makeText(ctx.getApplicationContext(), "请解锁手机并激活外屏 Dock 后再操作黑屏", Toast.LENGTH_SHORT).show();
            return;
        }
        svc.blackout.setShowing(!svc.blackout.showing());
        HandsetPanelControl.changed();
    }

    static void toggleDashboardFromUi(Context ctx) {
        DockService svc = activeInstance;
        if (svc == null || !svc.mounted) {
            boolean cur = ThemePalette.prefs(ctx).getBoolean(ThemePalette.PREF_DASHBOARD_OPEN, false);
            ThemePalette.prefs(ctx).edit().putBoolean(ThemePalette.PREF_DASHBOARD_OPEN, !cur).apply();
            return;
        }
        svc.main.post(svc::toggleDashboard);
    }

    static void refreshDashboardFromUi(Context ctx) {
        DockService svc = activeInstance;
        if (svc != null && svc.mounted) svc.main.post(() -> {
            if (svc.dashboardPanel != null) svc.dashboardPanel.rebuild();
            svc.repositionDashboard();
        });
    }

    static void exitSplitFromUi(Context ctx) {
        DockService svc = activeInstance;
        if (svc != null && svc.mounted) svc.main.post(svc::performExitSplit);
    }

    static void toggleDockFromUi(Context ctx) {
        DockService svc = activeInstance;
        if (svc == null || !svc.mounted) {
            DisplayManager dm = ctx.getSystemService(DisplayManager.class);
            if (dm == null) return;
            for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
                NativeOutput.confirm(ctx, d, ok -> {
                    if (Boolean.TRUE.equals(ok)) DockService.show(ctx, d.getDisplayId());
                });
                break;
            }
            return;
        }
        svc.main.post(() -> {
            if (svc.dockHidden) svc.wakeDockFromEdge();
            else svc.applyDockHiddenAnimated(true);
        });
    }

    static void toggleSplitFromUi(Context ctx) {
        DockService svc = activeInstance;
        if (svc != null && svc.mounted) svc.main.post(svc::toggleQuickSplit);
    }

    static void updateSplitRatioFromUi(Context ctx, int ratioPct) {
        DockService svc = activeInstance;
        if (svc != null && svc.mounted) svc.main.post(() -> svc.performSplitRatio(Math.max(25, Math.min(75, ratioPct))));
    }

    static void swapSplitFromUi(Context ctx) {
        DockService svc = activeInstance;
        if (svc != null && svc.mounted) svc.main.post(svc::performSplitSwap);
    }

    static void switchInputFromUi(Context ctx) {
        DockService svc = activeInstance;
        if (svc != null && svc.mounted) svc.main.post(svc::toggleInputDisplay);
    }

    static void stopFromUi(Context ctx) {
        DockService svc = activeInstance;
        if (svc != null) svc.main.post(svc::stopDock);
    }

    static void assignSplitFromUi(Context ctx, int slot, ComponentName component) {
        DockService svc = activeInstance;
        if (svc == null || !svc.mounted || component == null) return;
        int ratio = svc.splitState.active && svc.splitState.ratioPct >= 25 && svc.splitState.ratioPct <= 75
                ? svc.splitState.ratioPct : 50;
        SystemBridgeClient.assignSplitSlot(svc, svc.id, slot, component.getPackageName(),
                component.getClassName(), -1, ratio, ok -> {
                    if (!Boolean.TRUE.equals(ok)) {
                        Toast.makeText(svc, "无法将应用放入分屏槽位", Toast.LENGTH_SHORT).show();
                    }
                    svc.syncSplitStateFromServer();
                });
    }

    static void updateCursor(int displayId, float x, float y, boolean pressing) {
        DockService svc = activeInstance;
        if (svc == null || svc.id != displayId) return;
        if (Looper.myLooper() == Looper.getMainLooper()) svc.moveCursorOnExt(x, y, pressing);
        else svc.main.post(() -> { if (svc == activeInstance && svc.id == displayId) svc.moveCursorOnExt(x, y, pressing); });
    }

    static void hideCursor() {
        DockService svc = activeInstance;
        if (svc == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) svc.setCursorVisible(false);
        else svc.main.post(() -> svc.setCursorVisible(false));
    }

    static void show(Context ctx, int displayId) {
        if (!Settings.canDrawOverlays(ctx) || displayId <= Display.DEFAULT_DISPLAY) return;
        try { ctx.startForegroundService(new Intent(ctx, DockService.class).putExtra(DISPLAY, displayId)); }
        catch (RuntimeException ignored) {}
    }

    @Override public void onCreate() {
        super.onCreate();
        activeInstance = this;
        DpxBridge.init(this);
        dm = getSystemService(DisplayManager.class);
        dm.registerDisplayListener(this, main);
        android.content.IntentFilter lifecycle = new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF);
        lifecycle.addAction(Intent.ACTION_SCREEN_ON); lifecycle.addAction(Intent.ACTION_USER_PRESENT);
        lifecycle.addAction(Intent.ACTION_USER_BACKGROUND); lifecycle.addAction(Intent.ACTION_USER_FOREGROUND);
        registerReceiver(handsetLifecycle, lifecycle, Context.RECEIVER_NOT_EXPORTED);
        dockPreferences(this).registerOnSharedPreferenceChangeListener(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "外屏 Dock", NotificationManager.IMPORTANCE_LOW));
    }

    private PendingIntent internalAction(int code, String action) {
        Intent i = new Intent(this, ControlReceiver.Internal.class).setAction(action);
        return PendingIntent.getBroadcast(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildNotification(String text) {
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, DockService.class).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("NativeDesk · 外屏 Dock")
                .setContentText(text)
                .setOngoing(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "触摸板", internalAction(10, ControlReceiver.ACTION_OPEN_TOUCHPAD)).build())
                .addAction(new Notification.Action.Builder(null, "黑屏", internalAction(11, ControlReceiver.ACTION_TOGGLE_BLACKOUT)).build())
                .addAction(new Notification.Action.Builder(null, "关闭 Dock", stop).build())
                .build();
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIFICATION, buildNotification(text));
        } catch (RuntimeException ignored) {}
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) { stopDock(); return START_NOT_STICKY; }
        int next = intent.getIntExtra(DISPLAY, -1);
        rebindState.reset();
        main.removeCallbacks(rebindTimeout);
        main.removeCallbacks(rebindRetry);
        try {
            startForeground(NOTIFICATION, buildNotification("已激活物理扩展屏 Display #" + next));
        } catch (RuntimeException denied) { stopDock(); return START_NOT_STICKY; }
        if (id != next) { ++generation; pending = false; detach(); }
        id = next; checkOwnership();
        return START_NOT_STICKY;
    }

    private Display findFallbackExternal(int excludeId) {
        if (dm == null) return null;
        for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d != null && d.isValid() && d.getDisplayId() > Display.DEFAULT_DISPLAY
                    && d.getDisplayId() != excludeId && DesktopActivity.valid(this, d)) {
                return d;
            }
        }
        for (Display d : dm.getDisplays()) {
            if (d != null && d.isValid() && d.getDisplayId() > Display.DEFAULT_DISPLAY
                    && d.getDisplayId() != excludeId && DesktopActivity.valid(this, d)) {
                return d;
            }
        }
        return null;
    }

    private void beginRebindWindow(int lostId) {
        if (!Settings.canDrawOverlays(this)) { stopDock(); return; }
        main.removeCallbacks(audit);
        main.removeCallbacks(rebindRetry);
        ++generation; pending = false; detach();
        Display alt = findFallbackExternal(lostId);
        if (alt != null) {
            rebindToDisplay(alt.getDisplayId());
            return;
        }
        id = -1;
        long now = SystemClock.uptimeMillis();
        rebindState.beginWindow(lostId, now);
        if (rebindState.isExpired(now)) { stopDock(); return; }
        updateNotification("外屏已断开，等待短断重连…");
        main.removeCallbacks(rebindTimeout);
        main.postDelayed(rebindTimeout, Math.max(200L, rebindState.remainingMs(now)));
        main.postDelayed(rebindRetry, DockRebindState.REBIND_RETRY_MS);
    }

    private void rebindToDisplay(int nextId) {
        if (nextId <= Display.DEFAULT_DISPLAY || !Settings.canDrawOverlays(this)) { stopDock(); return; }
        main.removeCallbacks(rebindRetry);
        if (id != nextId) {
            ++generation; pending = false; detach();
            id = nextId;
        }
        updateNotification("正在重连物理扩展屏 Display #" + nextId);
        checkOwnership();
    }

    private void attemptRebindScan() {
        if (!rebindState.isActive()) return;
        long now = SystemClock.uptimeMillis();
        if (rebindState.isExpired(now)) { onRebindTimeout(); return; }
        Display cand = id > 0 ? target() : null;
        if (cand == null || !cand.isValid() || !DesktopActivity.valid(this, cand)) {
            cand = findFallbackExternal(-1);
        }
        if (cand != null) {
            rebindToDisplay(cand.getDisplayId());
        } else {
            main.removeCallbacks(rebindRetry);
            main.postDelayed(rebindRetry, DockRebindState.REBIND_RETRY_MS);
        }
    }

    private void onRebindTimeout() {
        if (!rebindState.isActive()) return;
        Display cand = findFallbackExternal(-1);
        if (cand != null && mounted && id == cand.getDisplayId()) {
            rebindState.onConfirmed();
            return;
        }
        stopDock();
    }

    private final Runnable audit = this::checkOwnership;
    private void checkOwnership() {
        if (!Settings.canDrawOverlays(this)) { stopDock(); return; }
        Display d = target();
        if (d == null || !d.isValid() || d.getState() != Display.STATE_ON) {
            if (rebindState.isExpired(SystemClock.uptimeMillis())) stopDock();
            else beginRebindWindow(id);
            return;
        }
        if (strip != null && !DesktopActivity.valid(this, d)) detach();
        if (pending) return;
        pending = true;
        final int request = ++generation;
        NativeOutput.confirm(this, d, ok -> {
            if (request != generation || id != d.getDisplayId()) return;
            pending = false;
            if (!Boolean.TRUE.equals(ok)) {
                long now = SystemClock.uptimeMillis();
                if (rebindState.shouldRetryOnConfirmFailure(now)) {
                    Display cur = target();
                    if (cur == null || !cur.isValid()) beginRebindWindow(id);
                    else {
                        main.removeCallbacks(rebindRetry);
                        main.postDelayed(rebindRetry, DockRebindState.REBIND_RETRY_MS);
                    }
                    return;
                }
                Display alt = findFallbackExternal(id);
                if (alt != null) { rebindToDisplay(alt.getDisplayId()); return; }
                stopDock();
                return;
            }
            if (rebindState.isActive()) {
                rebindState.onConfirmed();
                main.removeCallbacks(rebindTimeout);
                main.removeCallbacks(rebindRetry);
                updateNotification("已激活物理扩展屏 Display #" + id);
                DpxBridge.refreshSnapshotIfStale(0L);
            }
            if (refresh()) {
                statusBarSession(dockPreferences(this).getBoolean(HIDE_STATUS_BAR, true));
                updateBlackout(false);
                main.removeCallbacks(audit); main.postDelayed(audit, 3000);
            }
        });
    }

    private Display target() { return id > 0 ? dm.getDisplay(id) : null; }

    private boolean refresh() {
        if (!Settings.canDrawOverlays(this)) { stopDock(); return false; }
        Display d = target();
        if (!DesktopActivity.valid(this, d)) {
            if (rebindState.isExpired(SystemClock.uptimeMillis())) stopDock();
            else beginRebindWindow(id);
            return false;
        }
        if (mounted && strip != null && strip.isAttachedToWindow()) return true;
        detach();
        try {
            Context ctx = createDisplayContext(d).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
            extCtx = ctx;
            wm = ctx.getSystemService(WindowManager.class);
            strip = new LinearLayout(ctx) {
                @Override public boolean dispatchHoverEvent(MotionEvent event) {
                    pointerInside = event.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT;
                    if (pointerInside) wakeDockFromEdge(); else scheduleCollapse();
                    return super.dispatchHoverEvent(event);
                }
                @Override public boolean dispatchTouchEvent(MotionEvent event) { scheduleCollapse(); return super.dispatchTouchEvent(event); }
            };
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setGravity(Gravity.CENTER_VERTICAL);
            strip.setBaselineAligned(false);
            strip.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5));
            strip.setElevation(dp(ctx, 10));
            GradientDrawable dockBg = new GradientDrawable();
            dockBg.setColor(HyperUi.DOCK_BG);
            dockBg.setCornerRadius(dp(ctx, 22));
            dockBg.setStroke(1, HyperUi.DOCK_STROKE);
            strip.setBackground(dockBg);

            addHome(ctx);
            addBack(ctx);
            TextView apps = makeDockBtn(ctx, "应用", 0x22FFFFFF, Color.WHITE);
            HyperUi.setStartIcon(apps, HyperUi.ICON_SEARCH, Color.WHITE, 13, 4);
            attachTactilePress(apps, 0.9f); apps.setOnClickListener(v -> openPanel(ctx, Panel.APPS)); strip.addView(apps);

            TextView dashBtn = makeDockBtn(ctx, "看板", 0x22FFFFFF, Color.WHITE);
            HyperUi.setStartIcon(dashBtn, HyperUi.ICON_SIDEBAR, Color.WHITE, 12.5f, 4);
            attachTactilePress(dashBtn, 0.9f); dashBtn.setOnClickListener(v -> toggleDashboard()); strip.addView(dashBtn);

            divider(ctx);

            HorizontalScrollView taskViewport = new HorizontalScrollView(ctx) {
                @Override protected void onMeasure(int width, int height) {
                    int available = getResources().getDisplayMetrics().widthPixels / 3;
                    super.onMeasure(MeasureSpec.makeMeasureSpec(Math.max(1, available), MeasureSpec.AT_MOST), height);
                }
            };
            taskViewport.setHorizontalScrollBarEnabled(false);
            runningApps = new DockRunningApps(ctx, d, new DockRunningApps.Listener() {
                @Override public void onMinimizeTask(View anchor, DockTaskBubble.TaskInfo task) {
                    closePanel(); closeBubble();
                    playMinimizeAndGoHome(anchor, task);
                }
                @Override public void onRestoreTask(View anchor, DockTaskBubble.TaskInfo task, Runnable focusAction) {
                    closePanel(); closeBubble();
                    playRestoreAndFocus(anchor, task, focusAction);
                }
                @Override public void onOpenBubble(View anchor, DockTaskBubble.TaskInfo task) {
                    showTaskBubble(ctx, anchor, task);
                }
                @Override public void onSnapshotUpdated(List<DockTaskBubble.TaskInfo> tasks, SystemBridgeClient.SplitState ss) {
                    splitState = ss != null ? ss : new SystemBridgeClient.SplitState();
                    updateSplitOverlays();
                }
            });
            taskViewport.addView(runningApps, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT);
            strip.addView(taskViewport);
            divider(ctx);

            tray = new DockStatusTray(ctx);
            tray.setContentDescription("手机状态，打开或关闭控制中心");
            tray.setFocusable(true);
            tray.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> { trayPressed = true; main.removeCallbacks(dismissControl); }
                    case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> trayPressed = false;
                }
                return false;
            });
            tray.setOnClickListener(v -> { if (panelType == Panel.CONTROL) closePanel(); else openPanel(ctx, Panel.CONTROL); });
            strip.addView(tray);

            dockLp = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
            dockLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL; dockLp.y = dp(ctx, 8);
            dockLp.setTitle("NativeDesk shortcuts");

            dockWindow = new HorizontalScrollView(ctx); dockWindow.setHorizontalScrollBarEnabled(false);
            dockWindow.addView(strip);
            attachExtImeInsetsWatcher(dockWindow);

            blackout = new BlackoutSession();
            HandsetPanelControl.publish(blackout);

            buildStageOverlay(ctx);
            buildDashboardOverlay(ctx);
            buildSplitOverlays(ctx);
            wm.addView(dockWindow, dockLp);
            mounted = true;
            dockHidden = false;
            buildEdgeTrigger(ctx);
            buildCursorOverlay(ctx);

            strip.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                public void onViewAttachedToWindow(View v) { if (v == strip) updateBlackout(false); }
                public void onViewDetachedFromWindow(View v) { if (v == strip) updateBlackout(true); }
            });
            if (ThemePalette.prefs(this).getBoolean(ThemePalette.PREF_DASHBOARD_OPEN, false)) {
                setDashboardOpen(true);
            }
            scheduleCollapse();
            return true;
        } catch (RuntimeException rejectedOrRemoved) { stopDock(); return false; }
    }

    private void buildStageOverlay(Context ctx) {
        stageView = new StageTransitionView(ctx);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, -1,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.setTitle("NativeDesk stage");
        wm.addView(stageView, lp);
    }

    private void buildDashboardOverlay(Context ctx) {
        dashboardPanel = new ExternalDashboardPanel(ctx, target(), blackout, this::repositionDashboard, () -> setDashboardOpen(false));
        dashboardPanel.setVisibility(View.GONE);
        dashboardLp = new WindowManager.LayoutParams(dp(ctx, 300), WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        dashboardLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        dashboardLp.setTitle("NativeDesk dashboard");
        repositionDashboard();
        wm.addView(dashboardPanel, dashboardLp);
    }

    private void repositionDashboard() {
        if (wm == null || dashboardPanel == null || dashboardLp == null || extCtx == null) return;
        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        int side = ThemePalette.getDashboardSide(this);
        dashboardLp.gravity = (side == 1 ? Gravity.LEFT : Gravity.RIGHT) | Gravity.TOP;
        dashboardLp.width = Math.min(dp(extCtx, 306), Math.max(dp(extCtx, 220), bounds.width() / 3));
        dashboardLp.height = Math.max(dp(extCtx, 200), bounds.height() - dp(extCtx, 74));
        dashboardLp.x = dp(extCtx, 10);
        dashboardLp.y = dp(extCtx, 10);
        try { wm.updateViewLayout(dashboardPanel, dashboardLp); } catch (RuntimeException ignored) {}
    }

    private void toggleDashboard() { setDashboardOpen(!dashboardOpen); }

    private void setDashboardOpen(boolean open) {
        dashboardOpen = open;
        ThemePalette.prefs(this).edit().putBoolean(ThemePalette.PREF_DASHBOARD_OPEN, open).apply();
        if (dashboardPanel != null) {
            if (open) { repositionDashboard(); dashboardPanel.setVisibility(View.VISIBLE); }
            else dashboardPanel.setVisibility(View.GONE);
        }
        bringOverlayZOrder();
    }

    private void buildSplitOverlays(Context ctx) {
        splitDividerRoot = new FrameLayout(ctx);
        splitDividerRoot.setVisibility(View.GONE);
        splitDividerPill = new TextView(ctx);
        splitDividerPill.setTextColor(0xFFF8FAFC);
        splitDividerPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        splitDividerPill.getPaint().setFakeBoldText(true);
        splitDividerPill.setGravity(Gravity.CENTER);
        splitDividerPill.setElevation(dp(ctx, 12));
        GradientDrawable divBg = new GradientDrawable();
        divBg.setColor(0xE00F172A); divBg.setCornerRadius(dp(ctx, 12)); divBg.setStroke(dp(ctx, 1), 0x8838BDF8);
        splitDividerPill.setBackground(divBg);
        splitDividerRoot.addView(splitDividerPill, new FrameLayout.LayoutParams(-1, -1));

        final float[] dragState = new float[5];
        final int touchSlop = dp(ctx, 6);
        splitDividerRoot.setOnTouchListener((v, ev) -> {
            if (wm == null) return false;
            Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            boolean port = bounds.height() > bounds.width();
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                splitDragging = true;
                dragState[0] = ev.getRawX(); dragState[1] = ev.getRawY();
                int rPct = splitState.ratioPct > 0 ? splitState.ratioPct : 50;
                dragState[2] = Math.max(0.25f, Math.min(0.75f, rPct / 100f));
                dragState[3] = dragState[2]; dragState[4] = 0f;
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                float dx = ev.getRawX() - dragState[0], dy = ev.getRawY() - dragState[1];
                if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) dragState[4] = 1f;
                int axis = Math.max(400, port ? bounds.height() : bounds.width());
                float r = Math.max(0.25f, Math.min(0.75f, dragState[2] + (port ? dy : dx) / (float) axis));
                dragState[3] = r;
                positionSplitDivider(r, port, bounds);
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                splitDragging = false;
                if (dragState[4] < 0.5f && act == MotionEvent.ACTION_UP) {
                    setSplitMenuOpen(!splitMenuOpen);
                } else {
                    int pct = Math.max(25, Math.min(75, Math.round(dragState[3] * 100f)));
                    performSplitRatio(pct);
                }
                return true;
            }
            return false;
        });

        splitDividerLp = new WindowManager.LayoutParams(dp(ctx, 24), dp(ctx, 76),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        splitDividerLp.gravity = Gravity.TOP | Gravity.LEFT;
        splitDividerLp.setTitle("NativeDesk split divider");
        wm.addView(splitDividerRoot, splitDividerLp);

        // Split control popover
        splitMenuRoot = new LinearLayout(ctx);
        splitMenuRoot.setOrientation(LinearLayout.VERTICAL);
        splitMenuRoot.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        splitMenuRoot.setElevation(dp(ctx, 16));
        splitMenuRoot.setVisibility(View.GONE);
        GradientDrawable menuBg = new GradientDrawable();
        menuBg.setColor(HyperUi.FLYOUT_BG); menuBg.setCornerRadius(dp(ctx, 20)); menuBg.setStroke(1, HyperUi.FLYOUT_STROKE);
        splitMenuRoot.setBackground(menuBg);

        TextView mTitle = new TextView(ctx);
        mTitle.setText("分屏比例与控制"); mTitle.setTextColor(0xFFF1F5F9); mTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        mTitle.getPaint().setFakeBoldText(true);
        HyperUi.setStartIcon(mTitle, HyperUi.ICON_SPLIT, HyperUi.HYPER_BLUE, 13.5f, 5f);
        LinearLayout.LayoutParams mtLp = new LinearLayout.LayoutParams(-2, -2); mtLp.bottomMargin = dp(ctx, 8);
        splitMenuRoot.addView(mTitle, mtLp);

        LinearLayout ratiosRow = new LinearLayout(ctx);
        for (int i = 0; i < SPLIT_PRESET_PCTS.length; i++) {
            final int pct = SPLIT_PRESET_PCTS[i];
            TextView b = makeDockBtn(ctx, (pct / 10) + ":" + ((100 - pct) / 10), HyperUi.CHIP_INACTIVE, 0xFFD8DEE9);
            b.setGravity(Gravity.CENTER);
            b.setOnClickListener(v -> { setSplitMenuOpen(false); performSplitRatio(pct); });
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i < SPLIT_PRESET_PCTS.length - 1) bp.rightMargin = dp(ctx, 4);
            ratiosRow.addView(b, bp);
            splitRatioBtns[i] = b;
        }
        splitMenuRoot.addView(ratiosRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout actRow = new LinearLayout(ctx);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(-1, -2); arLp.topMargin = dp(ctx, 8);
        splitSwapBtn = makeDockBtn(ctx, "互换位置", HyperUi.CHIP_INACTIVE, Color.WHITE);
        splitSwapBtn.setGravity(Gravity.CENTER);
        HyperUi.setStartIcon(splitSwapBtn, HyperUi.ICON_SWAP, 0xFFE2E8F0, 12.5f, 4f);
        splitSwapBtn.setOnClickListener(v -> { setSplitMenuOpen(false); performSplitSwap(); });
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(0, -2, 1f); swLp.rightMargin = dp(ctx, 6);
        actRow.addView(splitSwapBtn, swLp);

        TextView exitBtn = makeDockBtn(ctx, "退出分屏", 0x36EF4444, 0xFFFCA5A5);
        exitBtn.setGravity(Gravity.CENTER);
        HyperUi.setStartIcon(exitBtn, HyperUi.ICON_CLOSE, 0xFFFCA5A5, 12.5f, 4f);
        exitBtn.setOnClickListener(v -> { setSplitMenuOpen(false); performExitSplit(); });
        actRow.addView(exitBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        splitMenuRoot.addView(actRow, arLp);

        splitMenuLp = new WindowManager.LayoutParams(dp(ctx, 296), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        splitMenuLp.gravity = Gravity.TOP | Gravity.LEFT;
        splitMenuLp.setTitle("NativeDesk split menu");
        splitMenuRoot.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_OUTSIDE && splitMenuOpen) setSplitMenuOpen(false);
            return false;
        });
        wm.addView(splitMenuRoot, splitMenuLp);
    }

    private void positionSplitDivider(float ratio, boolean port, Rect bounds) {
        if (wm == null || splitDividerRoot == null || splitDividerLp == null || extCtx == null) return;
        int sw = Math.max(400, bounds.width()), sh = Math.max(400, bounds.height());
        if (port) {
            splitDividerLp.width = dp(extCtx, 76); splitDividerLp.height = dp(extCtx, 24);
            splitDividerLp.x = Math.max(0, sw / 2 - splitDividerLp.width / 2);
            splitDividerLp.y = Math.max(dp(extCtx, 8), Math.min(sh - dp(extCtx, 80), Math.round(sh * ratio) - splitDividerLp.height / 2));
            splitDividerPill.setText("═");
        } else {
            splitDividerLp.width = dp(extCtx, 24); splitDividerLp.height = dp(extCtx, 76);
            splitDividerLp.x = Math.max(dp(extCtx, 8), Math.min(sw - splitDividerLp.width - dp(extCtx, 8), Math.round(sw * ratio) - splitDividerLp.width / 2));
            splitDividerLp.y = Math.max(dp(extCtx, 8), Math.round(sh * 0.48f) - splitDividerLp.height / 2);
            splitDividerPill.setText("‖");
        }
        try { wm.updateViewLayout(splitDividerRoot, splitDividerLp); } catch (RuntimeException ignored) {}
    }

    private void updateSplitOverlays() {
        if (wm == null || splitDividerRoot == null || extCtx == null) return;
        if (!splitState.active) {
            splitDividerRoot.setVisibility(View.GONE);
            setSplitMenuOpen(false);
            return;
        }
        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        boolean port = bounds.height() > bounds.width();
        splitDividerRoot.setVisibility(View.VISIBLE);
        if (!splitDragging) positionSplitDivider(Math.max(0.25f, Math.min(0.75f, splitState.ratioPct / 100f)), port, bounds);
        if (splitSwapBtn != null) splitSwapBtn.setText(port ? "上下互换" : "左右互换");
        for (int i = 0; i < SPLIT_PRESET_PCTS.length; i++) {
            if (splitRatioBtns[i] != null) HyperUi.styleHyperChip(splitRatioBtns[i], Math.abs(splitState.ratioPct - SPLIT_PRESET_PCTS[i]) <= 2);
        }
    }

    private void setSplitMenuOpen(boolean open) {
        if (open && !splitState.active) open = false;
        splitMenuOpen = open;
        if (splitMenuRoot == null || splitMenuLp == null || wm == null || extCtx == null) return;
        if (open) {
            Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            int mw = dp(extCtx, 296), mh = dp(extCtx, 132);
            splitMenuLp.x = Math.max(dp(extCtx, 12), Math.min(bounds.width() - mw - dp(extCtx, 12), splitDividerLp.x - mw / 2 + splitDividerLp.width / 2));
            splitMenuLp.y = Math.max(dp(extCtx, 12), Math.min(bounds.height() - mh - dp(extCtx, 74), splitDividerLp.y + splitDividerLp.height + dp(extCtx, 10)));
            try { wm.updateViewLayout(splitMenuRoot, splitMenuLp); } catch (RuntimeException ignored) {}
            splitMenuRoot.setVisibility(View.VISIBLE);
            main.removeCallbacks(collapse);
        } else {
            splitMenuRoot.setVisibility(View.GONE);
            scheduleCollapse();
        }
        bringOverlayZOrder();
    }

    private void applySplitState(SystemBridgeClient.SplitState ss) {
        splitState = ss != null ? ss : new SystemBridgeClient.SplitState();
        updateSplitOverlays();
    }

    private void syncSplitStateFromServer() {
        if (!mounted || id <= 0) return;
        SystemBridgeClient.getSplitState(this, id, st -> {
            if (!mounted) return;
            applySplitState(st);
        });
        if (runningApps != null) runningApps.refreshNow();
    }

    private void toggleQuickSplit() {
        if (splitState.active) { performExitSplit(); return; }
        List<DockTaskBubble.TaskInfo> tasks = runningApps != null ? runningApps.snapshotTasks() : null;
        if (tasks != null && tasks.size() >= 2) {
            startSplitPair(tasks.get(0), tasks.get(1), 50);
            return;
        }
        if (tasks != null && tasks.size() == 1) {
            assignSplitSlot(0, tasks.get(0));
            return;
        }
        if (!mounted || id <= 0) return;
        Intent i = new Intent("io.mikudream.nativedesk.LIST_EXTERNAL_TASKS")
                .setPackage("android").putExtra("client", "dock").putExtra("displayId", id)
                .putExtra("issued", SystemClock.elapsedRealtime());
        sendOrderedBroadcast(i, null, new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent ignored) {
                if (!mounted) return;
                if (getResultCode() != Activity.RESULT_OK) {
                    Toast.makeText(DockService.this, "请先在外屏打开至少一个应用再启用分屏", Toast.LENGTH_SHORT).show();
                    return;
                }
                Bundle b = getResultExtras(false);
                ArrayList<String> handles = b != null ? b.getStringArrayList("handles") : null;
                ArrayList<String> pkgs = b != null ? b.getStringArrayList("packages") : null;
                ArrayList<Integer> tids = b != null ? b.getIntegerArrayList("taskIds") : null;
                if (handles == null || handles.isEmpty()) {
                    Toast.makeText(DockService.this, "请先在外屏打开至少一个应用再启用分屏", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (handles.size() >= 2) {
                    SystemBridgeClient.tilePair(DockService.this, id, handles.get(0), handles.get(1), 50, ok -> {
                        if (!ok) Toast.makeText(DockService.this, "当前窗口不支持分屏（可能不可调整大小）", Toast.LENGTH_SHORT).show();
                        syncSplitStateFromServer();
                    });
                } else if (pkgs != null && !pkgs.isEmpty()) {
                    int tid = (tids != null && !tids.isEmpty() && tids.get(0) != null) ? tids.get(0) : -1;
                    SystemBridgeClient.assignSplitSlot(DockService.this, id, 0, pkgs.get(0), null, tid, 50, ok -> {
                        if (!ok) Toast.makeText(DockService.this, "当前窗口不支持分屏", Toast.LENGTH_SHORT).show();
                        syncSplitStateFromServer();
                    });
                }
            }
        }, main, Activity.RESULT_CANCELED, null, null);
    }

    private void assignSplitSlot(int slot, DockTaskBubble.TaskInfo chosen) {
        if (!mounted || id <= 0 || chosen == null) return;
        if (splitState.active) {
            if ((slot == 0 && chosen.taskId == splitState.slot1TaskId) || (slot == 1 && chosen.taskId == splitState.slot0TaskId)) {
                performSplitSwap();
                return;
            }
        }
        int ratio = splitState.active && splitState.ratioPct >= 25 && splitState.ratioPct <= 75
                ? splitState.ratioPct : 50;
        SystemBridgeClient.assignSplitSlot(this, id, slot, chosen.pkg, null, chosen.taskId, ratio, ok -> {
            if (!Boolean.TRUE.equals(ok)) {
                Toast.makeText(this, "当前窗口不支持分屏平铺", Toast.LENGTH_SHORT).show();
            }
            syncSplitStateFromServer();
        });
    }

    private void startSplitPair(DockTaskBubble.TaskInfo s0, DockTaskBubble.TaskInfo s1, int ratioPct) {
        if (wm == null || extCtx == null) return;
        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        boolean port = bounds.height() > bounds.width();
        int sw = Math.max(400, bounds.width()), sh = Math.max(400, bounds.height());
        Rect full = new Rect(0, 0, sw, sh);
        Rect r0 = port ? new Rect(0, 0, sw, Math.round(sh * (ratioPct / 100f))) : new Rect(0, 0, Math.round(sw * (ratioPct / 100f)), sh);
        Rect r1 = port ? new Rect(0, r0.bottom, sw, sh) : new Rect(r0.right, 0, sw, sh);
        StageTransitionView.CardSpec c0 = new StageTransitionView.CardSpec().setRects(full, r0);
        c0.icon = s0.icon; c0.label = s0.label; c0.startCornerPx = dp(extCtx, 6); c0.endCornerPx = dp(extCtx, 10);
        StageTransitionView.CardSpec c1 = new StageTransitionView.CardSpec().setRects(full, r1);
        c1.icon = s1.icon; c1.label = s1.label; c1.startCornerPx = dp(extCtx, 6); c1.endCornerPx = dp(extCtx, 10);

        final int tok = stageView != null ? stageView.getActiveToken() + 1 : 0;
        if (stageView != null) stageView.playSplitTransition(c0, c1, port, 260L, false, null);
        SystemBridgeClient.tilePair(this, id, s0.handle, s1.handle, ratioPct, ok -> {
            if (stageView != null) stageView.notifyBackendReady(tok);
            if (!ok) Toast.makeText(this, "当前窗口不支持分屏（可能不可调整大小）", Toast.LENGTH_SHORT).show();
            syncSplitStateFromServer();
        });
    }

    private void performSplitRatio(int pct) {
        if (wm == null || extCtx == null) return;
        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        boolean port = bounds.height() > bounds.width();
        positionSplitDivider(pct / 100f, port, bounds);
        SystemBridgeClient.updateSplitRatio(this, id, pct, ok -> syncSplitStateFromServer());
    }

    private void performSplitSwap() {
        if (wm == null || extCtx == null || !splitState.active) return;
        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        boolean port = bounds.height() > bounds.width();
        int sw = Math.max(400, bounds.width()), sh = Math.max(400, bounds.height());
        float r = Math.max(0.25f, Math.min(0.75f, splitState.ratioPct / 100f));
        Rect r0 = port ? new Rect(0, 0, sw, Math.round(sh * r)) : new Rect(0, 0, Math.round(sw * r), sh);
        Rect r1 = port ? new Rect(0, r0.bottom, sw, sh) : new Rect(r0.right, 0, sw, sh);
        StageTransitionView.CardSpec c0 = new StageTransitionView.CardSpec().setRects(r0, r1);
        c0.mode = StageTransitionView.MODE_SWAP_OVER; c0.startCornerPx = dp(extCtx, 10); c0.endCornerPx = dp(extCtx, 10);
        StageTransitionView.CardSpec c1 = new StageTransitionView.CardSpec().setRects(r1, r0);
        c1.mode = StageTransitionView.MODE_SWAP_UNDER; c1.startCornerPx = dp(extCtx, 10); c1.endCornerPx = dp(extCtx, 10);
        final int tok = stageView != null ? stageView.getActiveToken() + 1 : 0;
        if (stageView != null) stageView.playSplitTransition(c0, c1, port, 280L, true, null);
        SystemBridgeClient.swapSplitPair(this, id, ok -> {
            if (stageView != null) stageView.notifyBackendReady(tok);
            syncSplitStateFromServer();
        });
    }

    private void performExitSplit() {
        if (!splitState.active) return;
        if (wm != null && extCtx != null && stageView != null) {
            Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            boolean port = bounds.height() > bounds.width();
            int sw = Math.max(400, bounds.width()), sh = Math.max(400, bounds.height());
            float r = Math.max(0.25f, Math.min(0.75f, splitState.ratioPct / 100f));
            Rect r0 = port ? new Rect(0, 0, sw, Math.round(sh * r)) : new Rect(0, 0, Math.round(sw * r), sh);
            Rect r1 = port ? new Rect(0, r0.bottom, sw, sh) : new Rect(r0.right, 0, sw, sh);
            StageTransitionView.CardSpec exp = new StageTransitionView.CardSpec().setRects(r0, new Rect(0, 0, sw, sh));
            StageTransitionView.CardSpec rec = new StageTransitionView.CardSpec().setRects(r1, r1);
            final int tok = stageView.getActiveToken() + 1;
            stageView.playSplitExit(exp, rec, null);
            SystemBridgeClient.exitSplitPair(this, id, ok -> {
                stageView.notifyBackendReady(tok);
                if (ok) applySplitState(new SystemBridgeClient.SplitState());
                syncSplitStateFromServer();
            });
        } else {
            SystemBridgeClient.exitSplitPair(this, id, ok -> {
                if (ok) applySplitState(new SystemBridgeClient.SplitState());
                syncSplitStateFromServer();
            });
        }
    }

    private RectF iconScreenRect(View anchor) {
        if (wm == null || anchor == null || extCtx == null) return new RectF(0, 0, 80, 80);
        Rect b = wm.getCurrentWindowMetrics().getBounds();
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        float l = loc[0] - b.left, t = loc[1] - b.top;
        return new RectF(l, t, l + Math.max(32, anchor.getWidth()), t + Math.max(32, anchor.getHeight()));
    }

    private void playMinimizeAndGoHome(View anchor, DockTaskBubble.TaskInfo task) {
        if (stageView == null || wm == null) { DesktopActivity.open(this, target()); return; }
        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        RectF start = new RectF(0, 0, bounds.width(), bounds.height());
        RectF end = iconScreenRect(anchor);
        SystemBridgeClient.getTaskSnapshot(this, id, task.handle, snap -> {
            StageTransitionView.CardSpec card = new StageTransitionView.CardSpec().setRects(start, end);
            card.icon = task.icon; card.label = task.label;
            if (snap != null && snap.bitmap != null) { card.snapshot = snap.bitmap; card.ownSnapshot = true; }
            stageView.playMinimizeToDock(card, () -> DesktopActivity.open(this, target()), null);
        });
    }

    private void playRestoreAndFocus(View anchor, DockTaskBubble.TaskInfo task, Runnable focusAction) {
        if (stageView == null || wm == null) { focusAction.run(); return; }
        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        RectF start = iconScreenRect(anchor);
        RectF end = new RectF(0, 0, bounds.width(), bounds.height());
        SystemBridgeClient.getTaskSnapshot(this, id, task.handle, snap -> {
            StageTransitionView.CardSpec card = new StageTransitionView.CardSpec().setRects(start, end);
            card.icon = task.icon; card.label = task.label;
            if (snap != null) {
                if (snap.bitmap != null) { card.snapshot = snap.bitmap; card.ownSnapshot = true; }
                if (snap.bounds != null && !snap.bounds.isEmpty()) end.set(snap.bounds);
                card.setRects(start, end);
            }
            final int tok = stageView.getActiveToken() + 1;
            stageView.playRestoreFromDock(card, task.inSplit, null);
            focusAction.run();
            main.postDelayed(() -> stageView.notifyBackendReady(tok), 140L);
        });
    }

    private void toggleInputDisplay() {
        int next = inputOnExternal ? Display.DEFAULT_DISPLAY : id;
        SystemBridgeClient.switchInputDisplay(this, id, next, res -> {
            if (res >= 0) {
                inputOnExternal = (res != Display.DEFAULT_DISPLAY);
                Toast.makeText(this, inputOnExternal ? "键鼠焦点已切至外接屏" : "键鼠焦点已切至手机屏", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void buildEdgeTrigger(Context ctx) {
        edgeTrigger = new FrameLayout(ctx);
        edgeTrigger.setClickable(true); edgeTrigger.setFocusable(false);
        View pill = new View(ctx);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0x88FFFFFF); pillBg.setCornerRadius(dp(ctx, 2)); pillBg.setStroke(1, 0x44000000);
        pill.setBackground(pillBg);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(ctx, 108), dp(ctx, 4), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        plp.bottomMargin = dp(ctx, 4);
        edgeTrigger.addView(pill, plp);
        edgeTrigger.setOnHoverListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_HOVER_ENTER || act == MotionEvent.ACTION_HOVER_MOVE) wakeDockFromEdge();
            return false;
        });
        edgeTrigger.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) { wakeDockFromEdge(); return true; }
            return false;
        });
        edgeLp = new WindowManager.LayoutParams(dp(ctx, 220), dp(ctx, 16), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
        edgeLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        edgeLp.setTitle("NativeDesk dock trigger");
        edgeTrigger.setVisibility(View.GONE);
        attachExtImeInsetsWatcher(edgeTrigger);
        wm.addView(edgeTrigger, edgeLp);
    }

    private void buildCursorOverlay(Context ctx) {
        cursorView = new CursorView(ctx);
        cursorView.setElevation(dp(ctx, 48));
        cursorLp = new WindowManager.LayoutParams(44, 44, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        cursorLp.gravity = Gravity.TOP | Gravity.LEFT;
        cursorLp.setTitle("NativeDesk cursor");
        cursorView.setVisibility(View.GONE);
        cursorVisible = false;
        wm.addView(cursorView, cursorLp);
    }

    private void bringOverlayZOrder() {
        if (wm == null) return;
        if (cursorView != null && cursorLp != null && cursorVisible) {
            try { wm.removeViewImmediate(cursorView); wm.addView(cursorView, cursorLp); }
            catch (RuntimeException ignored) {}
        }
    }

    private void moveCursorOnExt(float x, float y, boolean pressing) {
        if (!mounted || wm == null || cursorView == null || cursorLp == null || extCtx == null) return;
        if (!dockPreferences(this).getBoolean(PREF_SHOW_CURSOR, true)) { setCursorVisible(false); return; }
        try {
            if (!cursorVisible) { cursorVisible = true; cursorView.setVisibility(View.VISIBLE); }
            cursorView.setPressing(pressing);
            cursorLp.x = Math.round(x) - 6; cursorLp.y = Math.round(y) - 4;
            wm.updateViewLayout(cursorView, cursorLp);
            main.removeCallbacks(hideCursorTask);
            main.postDelayed(hideCursorTask, CURSOR_IDLE_HIDE_MS);

            Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            int surfW = bounds.width(), surfH = bounds.height();
            boolean autoHide = dockPreferences(this).getBoolean("autohide", false);
            if (autoHide && surfH > 0) {
                int edgeZone = dp(extCtx, 18), dockZone = dp(extCtx, 82);
                if (dockHidden && y >= (surfH - edgeZone) && Math.abs(x - surfW * 0.5f) <= dp(extCtx, 190)) wakeDockFromEdge();
                else if (!dockHidden && y >= (surfH - dockZone)) scheduleCollapse();
            }
        } catch (RuntimeException ignored) {}
    }

    private void setCursorVisible(boolean vis) {
        cursorVisible = vis;
        main.removeCallbacks(hideCursorTask);
        if (cursorView != null) cursorView.setVisibility(vis ? View.VISIBLE : View.GONE);
    }

    private void attachExtImeInsetsWatcher(View view) {
        if (view == null) return;
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (insets != null) {
                boolean nowIme = insets.isVisible(WindowInsets.Type.ime()) && insets.getInsets(WindowInsets.Type.ime()).bottom > 0;
                if (nowIme != imeVisible) { imeVisible = nowIme; main.post(this::scheduleCollapse); }
            }
            return insets;
        });
    }

    private void showTaskBubble(Context ctx, View anchor, DockTaskBubble.TaskInfo task) {
        Display d = target();
        if (wm == null || strip == null || !DesktopActivity.valid(this, d)) return;
        closePanel(); closeBubble(); setSplitMenuOpen(false); wakeDockFromEdge(); main.removeCallbacks(collapse);
        try {
            bubble = new DockTaskBubble(ctx, d, task, this::closeBubble, new DockTaskBubble.ActionCallback() {
                @Override public void onAssignSplit(int slot, DockTaskBubble.TaskInfo chosen) { assignSplitSlot(slot, chosen); }
                @Override public void onMutated() { if (runningApps != null) runningApps.refreshNow(); }
            });
            Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            int surfW = Math.max(400, bounds.width()), surfH = Math.max(400, bounds.height());
            bubble.measure(View.MeasureSpec.makeMeasureSpec(surfW, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(surfH, View.MeasureSpec.AT_MOST));
            int bw = Math.max(dp(ctx, 232), bubble.getMeasuredWidth()), bh = Math.max(dp(ctx, 160), bubble.getMeasuredHeight());

            int[] anchorPos = new int[2], stripPos = new int[2];
            anchor.getLocationOnScreen(anchorPos); strip.getLocationOnScreen(stripPos);
            int anchorCx = anchorPos[0] - bounds.left + anchor.getWidth() / 2;
            int dockTop = Math.max(dp(ctx, 60), stripPos[1] - bounds.top);

            int margin = dp(ctx, 12);
            int x = Math.max(margin, Math.min(surfW - bw - margin, anchorCx - bw / 2));
            int y = Math.max(margin, dockTop - bh - dp(ctx, 4));
            int triW = dp(ctx, 18);
            bubble.alignPointer(Math.max(dp(ctx, 16), Math.min(bw - triW - dp(ctx, 16), (anchorCx - x) - triW / 2)));

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_SECURE,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT; lp.x = x; lp.y = y;
            lp.setTitle("NativeDesk task bubble");
            bubble.setOnTouchListener((v, ev) -> {
                if (ev.getActionMasked() == MotionEvent.ACTION_OUTSIDE) { main.removeCallbacks(dismissBubble); main.postDelayed(dismissBubble, 80); }
                return false;
            });
            wm.addView(bubble, lp);
            bringOverlayZOrder();
        } catch (RuntimeException unavailable) { closeBubble(); }
    }

    private void closeBubble() {
        main.removeCallbacks(dismissBubble);
        DockTaskBubble old = bubble; bubble = null;
        if (old != null && wm != null) try { wm.removeViewImmediate(old); } catch (RuntimeException ignored) {}
        scheduleCollapse();
    }

    private void divider(Context ctx) {
        View bar = new View(ctx); bar.setBackgroundColor(HyperUi.DOCK_STROKE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ctx, 1), dp(ctx, 20));
        lp.setMargins(dp(ctx, 4), 0, dp(ctx, 4), 0); strip.addView(bar, lp);
    }

    private void addHome(Context ctx) {
        TextView b = makeDockBtn(ctx, "桌面", 0x2AFFFFFF, Color.WHITE);
        HyperUi.setStartIcon(b, HyperUi.ICON_APPS, Color.WHITE, 12.5f, 4f);
        attachTactilePress(b, 0.90f);
        b.setOnClickListener(v -> {
            Display d = target(); if (!DesktopActivity.valid(this, d)) { stopDock(); return; }
            closePanel(); closeBubble(); setSplitMenuOpen(false);
            if (!DesktopActivity.open(ctx, d)) Toast.makeText(ctx, "无法在外屏启动", Toast.LENGTH_SHORT).show();
        });
        strip.addView(b);
    }

    private void addBack(Context ctx) {
        TextView b = makeDockBtn(ctx, "返回", 0x22FFFFFF, Color.WHITE);
        HyperUi.setStartIcon(b, HyperUi.ICON_CHEVRON_LEFT, Color.WHITE, 12.5f, 4f);
        b.setContentDescription("外屏应用返回上一级"); attachTactilePress(b, 0.9f);
        b.setOnClickListener(v -> {
            Display d = target(); if (!DesktopActivity.valid(this, d)) { stopDock(); return; }
            Intent i = new Intent("io.mikudream.nativedesk.BACK_EXTERNAL").setPackage("com.android.systemui").putExtra("displayId", d.getDisplayId());
            b.setEnabled(false);
            try {
                sendOrderedBroadcast(i, null, new BroadcastReceiver() {
                    @Override public void onReceive(Context c, Intent ignored) {
                        b.setEnabled(true);
                        if (b.isAttachedToWindow() && getResultCode() != Activity.RESULT_OK)
                            Toast.makeText(ctx, "外屏未接收返回键，请确认已重启加载新版模块", Toast.LENGTH_SHORT).show();
                    }
                }, main, Activity.RESULT_CANCELED, null, null);
            } catch (RuntimeException unavailable) { b.setEnabled(true); Toast.makeText(ctx, "无法向外屏发送返回键", Toast.LENGTH_SHORT).show(); }
        });
        strip.addView(b);
    }

    private static void attachTactilePress(View v, float pressedScale) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            if (ev == null) return false;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                view.animate().cancel(); view.animate().scaleX(pressedScale).scaleY(pressedScale).setDuration(80L).start();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                view.animate().cancel(); view.animate().scaleX(1f).scaleY(1f).setDuration(165L).setInterpolator(new OvershootInterpolator(1.8f)).start();
            }
            return false;
        });
    }

    private static TextView makeDockBtn(Context ctx, String txt, int color, int textColor) {
        TextView tv = new TextView(ctx); tv.setText(txt); tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f); tv.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5));
        tv.setSingleLine(true);
        GradientDrawable bg = new GradientDrawable(); bg.setColor(color); bg.setCornerRadius(dp(ctx, 13)); tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2); lp.setMargins(dp(ctx, 3), 0, dp(ctx, 3), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static int dp(Context ctx, int n) { return Math.round(ctx.getResources().getDisplayMetrics().density * n); }
    enum Panel { CONTROL("控制中心"), APPS("应用"), TASKS("任务"), TOOLS("工具"), MEDIA("声音与媒体"), DPX("高刷显示"); final String label; Panel(String label) { this.label = label; } }

    private void openPanel(Context ctx, Panel type) {
        boolean apps = type == Panel.APPS, acceptsKeyboard = apps || type == Panel.TOOLS;
        Display display = target(); if (wm == null || strip == null || !DesktopActivity.valid(this, display)) return;
        closePanel(); closeBubble(); setSplitMenuOpen(false); wakeDockFromEdge(); main.removeCallbacks(collapse);
        try {
            panel = switch (type) {
                case CONTROL -> new ExbDockPanel(ctx, display, blackout, new ExbDockPanel.HostActions() {
                    @Override public void openPanel(Panel p) { DockService.this.openPanel(ctx, p); }
                    @Override public void toggleDashboard() { DockService.this.toggleDashboard(); }
                    @Override public boolean isDashboardOpen() { return dashboardOpen; }
                    @Override public void toggleQuickSplit() { DockService.this.toggleQuickSplit(); }
                    @Override public boolean isSplitActive() { return splitState.active; }
                    @Override public void switchInputDisplay() { DockService.this.toggleInputDisplay(); }
                    @Override public boolean isInputOnExternal() { return inputOnExternal; }
                    @Override public void requestModeSwitch(int mode) { DockService.this.requestModeSwitchFromPanel(mode); }
                }, this::closePanel);
                case APPS -> new DockAppsPanel(ctx, display, this::closePanel);
                case TASKS -> new ExternalTasks(ctx, display, this::closePanel);
                case TOOLS -> new DeskToolsPanel(ctx, this::closePanel);
                case MEDIA -> new DockMediaPanel(ctx, this::closePanel);
                case DPX -> new DockDpxPanel(ctx, this::closePanel);
            };
            Rect bounds = wm.getCurrentWindowMetrics().getBounds();
            boolean dpxPanel = type == Panel.DPX;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    Math.min(dp(ctx, apps ? 640 : (dpxPanel ? 480 : 410)), bounds.width()),
                    Math.min(dp(ctx, apps ? 540 : (dpxPanel ? 580 : 420)), Math.max(dp(ctx, 100), bounds.height() - dp(ctx, 80))),
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    (acceptsKeyboard ? WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL : WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) | WindowManager.LayoutParams.FLAG_SECURE,
                    PixelFormat.TRANSLUCENT);
            if (acceptsKeyboard) lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = dp(ctx, 66); lp.setTitle("NativeDesk " + type.name().toLowerCase(java.util.Locale.ROOT));
            if (type == Panel.CONTROL) {
                lp.width = Math.min(bounds.width(), dp(ctx, 354));
                lp.height = Math.min(lp.height, dp(ctx, 430));
                int[] pos = new int[2]; tray.getLocationOnScreen(pos);
                lp.gravity = Gravity.BOTTOM | Gravity.LEFT;
                lp.x = Math.max(0, Math.min(bounds.width() - lp.width, pos[0] + tray.getWidth() - bounds.left - lp.width));
                lp.y = Math.max(dp(ctx, 8), bounds.bottom - pos[1] + dp(ctx, 8));
                lp.height = Math.min(lp.height, Math.max(1, bounds.height() - lp.y));
                lp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
                panel.setOnTouchListener((v, e) -> {
                    if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE && !trayPressed) { main.removeCallbacks(dismissControl); main.postDelayed(dismissControl, 100); }
                    return false;
                });
            }
            wm.addView(panel, lp); panelType = type;
            if (type == Panel.CONTROL) tray.setBackgroundTintList(android.content.res.ColorStateList.valueOf(HyperUi.HYPER_BLUE));
            bringOverlayZOrder();
        } catch (RuntimeException unavailable) { closePanel(); }
    }

    private void closePanel() {
        main.removeCallbacks(dismissControl); panelType = null;
        if (tray != null) tray.setBackgroundTintList(null);
        View old = panel; panel = null;
        if (old != null && wm != null) try { wm.removeViewImmediate(old); } catch (RuntimeException ignored) {}
        scheduleCollapse();
    }

    private void openHandsetModePicker() {
        try {
            Intent i = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_OPEN_MODE_PICKER, true);
            android.app.ActivityOptions opts = android.app.ActivityOptions.makeBasic();
            opts.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
            startActivity(i, opts.toBundle());
        } catch (RuntimeException ignored) {
            Toast.makeText(this, "请在手机端 NativeDesk 点击「切换桌面 / 镜像模式」", Toast.LENGTH_SHORT).show();
        }
    }

    private void requestModeSwitchFromPanel(int mode) {
        final int targetId = id;
        if (targetId <= Display.DEFAULT_DISPLAY) return;
        Intent listReq = new Intent("io.mikudream.nativedesk.LIST_MODE_MONITORS")
                .setPackage("com.android.systemui")
                .putExtra("issued", SystemClock.elapsedRealtime());
        try {
            sendOrderedBroadcast(listReq, null, new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent ignored) {
                    Bundle extras = getResultExtras(false);
                    String matchedUid = null;
                    if (getResultCode() == Activity.RESULT_OK && extras != null) {
                        int[] ids = extras.getIntArray("displayIds");
                        String[] uids = extras.getStringArray("uniqueIds");
                        if (ids != null && uids != null && ids.length == uids.length) {
                            for (int n = 0; n < ids.length; n++) {
                                if (ids[n] == targetId && uids[n] != null && !uids[n].isEmpty()) {
                                    matchedUid = uids[n];
                                    break;
                                }
                            }
                            if (matchedUid == null && ids.length == 1 && uids[0] != null && !uids[0].isEmpty()) {
                                matchedUid = uids[0];
                            }
                        }
                    }
                    if (matchedUid == null) {
                        if (mode == 2) {
                            Toast.makeText(DockService.this, "正在通过 Root 切换至镜像模式…", Toast.LENGTH_SHORT).show();
                            DpxBridge.setMirrorSettingFallback(true, true, res ->
                                    Toast.makeText(DockService.this,
                                            res.ok ? "已触发切换镜像模式" : "切换镜像模式未成功，请解锁手机后重试",
                                            Toast.LENGTH_SHORT).show());
                        } else {
                            openHandsetModePicker();
                        }
                        return;
                    }
                    final String uid = matchedUid;
                    if (mode == 0) {
                        Intent resetReq = new Intent("io.mikudream.nativedesk.RESET_MONITOR")
                                .setPackage("com.android.systemui")
                                .putExtra("displayId", targetId)
                                .putExtra("uniqueId", uid)
                                .putExtra("issued", SystemClock.elapsedRealtime());
                        sendOrderedBroadcast(resetReq, null, new BroadcastReceiver() {
                            @Override public void onReceive(Context c2, Intent i2) {
                                if (getResultCode() == Activity.RESULT_OK && "0".equals(getResultData())) {
                                    Toast.makeText(DockService.this, "正在触发软重插以重选桌面/镜像…", Toast.LENGTH_SHORT).show();
                                    DpxBridge.softReplug(res -> {
                                        if (!res.ok) openHandsetModePicker();
                                    });
                                } else {
                                    openHandsetModePicker();
                                }
                            }
                        }, main, Activity.RESULT_CANCELED, null, null);
                    } else if (mode == 2) {
                        Intent setReq = new Intent("io.mikudream.nativedesk.SET_MONITOR_MODE")
                                .setPackage("com.android.systemui")
                                .putExtra("displayId", targetId)
                                .putExtra("uniqueId", uid)
                                .putExtra("mode", 2)
                                .putExtra("remember", true)
                                .putExtra("issued", SystemClock.elapsedRealtime());
                        sendOrderedBroadcast(setReq, null, new BroadcastReceiver() {
                            @Override public void onReceive(Context c2, Intent i2) {
                                if (getResultCode() == Activity.RESULT_OK) {
                                    main.postDelayed(() -> {
                                        Display cur = target();
                                        NativeOutput.confirm(DockService.this, cur, ok -> {
                                            if (Boolean.TRUE.equals(ok)) {
                                                Toast.makeText(DockService.this, "正在软重插以切换至镜像模式…", Toast.LENGTH_SHORT).show();
                                                DpxBridge.softReplug(res -> {
                                                    if (!res.ok) {
                                                        Toast.makeText(DockService.this, "已设为镜像偏好，请拔插一次显示器生效", Toast.LENGTH_SHORT).show();
                                                    }
                                                });
                                            }
                                        });
                                    }, 800L);
                                } else {
                                    Toast.makeText(DockService.this, "正在切换至镜像模式…", Toast.LENGTH_SHORT).show();
                                    DpxBridge.setMirrorSettingFallback(true, true, res ->
                                            Toast.makeText(DockService.this,
                                                    res.ok ? "已触发切换镜像模式" : "切换失败，请更新模块并重启后重试",
                                                    Toast.LENGTH_SHORT).show());
                                }
                            }
                        }, main, Activity.RESULT_CANCELED, null, null);
                    }
                }
            }, main, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException unavailable) {
            if (mode == 2) DpxBridge.setMirrorSettingFallback(true, true, null);
            else openHandsetModePicker();
        }
    }

    private void detach() {
        BlackoutSession old = blackout; blackout = null;
        if (old != null) { HandsetPanelControl.withdraw(old); old.window.close(); }
        statusBarSession(false); closePanel(); closeBubble(); setSplitMenuOpen(false);
        pointerInside = false; trayPressed = false; dockHidden = false; imeVisible = false; dashboardOpen = false;
        runningApps = null; tray = null; splitSwapBtn = null; splitDividerPill = null;
        main.removeCallbacks(collapse); main.removeCallbacks(hideCursorTask);
        if (wm != null && cursorView != null) try { wm.removeViewImmediate(cursorView); } catch (RuntimeException ignored) {}
        cursorView = null; cursorLp = null; cursorVisible = false;
        if (wm != null && splitMenuRoot != null) try { wm.removeViewImmediate(splitMenuRoot); } catch (RuntimeException ignored) {}
        splitMenuRoot = null; splitMenuLp = null;
        if (wm != null && splitDividerRoot != null) try { wm.removeViewImmediate(splitDividerRoot); } catch (RuntimeException ignored) {}
        splitDividerRoot = null; splitDividerLp = null;
        if (wm != null && dashboardPanel != null) try { wm.removeViewImmediate(dashboardPanel); } catch (RuntimeException ignored) {}
        dashboardPanel = null; dashboardLp = null;
        if (wm != null && stageView != null) try { stageView.cancelActiveAnimation(); wm.removeViewImmediate(stageView); } catch (RuntimeException ignored) {}
        stageView = null;
        if (wm != null && edgeTrigger != null) try { wm.removeViewImmediate(edgeTrigger); } catch (RuntimeException ignored) {}
        edgeTrigger = null; edgeLp = null;
        if (wm != null && dockWindow != null) try { wm.removeViewImmediate(dockWindow); } catch (RuntimeException ignored) {}
        dockWindow = null; dockLp = null; strip = null; wm = null; extCtx = null; mounted = false;
    }

    private void stopDock() {
        rebindState.reset();
        main.removeCallbacks(rebindTimeout);
        main.removeCallbacks(rebindRetry);
        ++generation; pending = false; main.removeCallbacks(audit); detach(); id = -1;
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf();
    }

    @Override public void onDisplayChanged(int changed) {
        if (changed == Display.DEFAULT_DISPLAY) updateBlackout(false);
        if (changed == id && id > 0) { updateBlackout(false); checkOwnership(); repositionDashboard(); }
        else if (rebindState.isActive() && changed > Display.DEFAULT_DISPLAY) attemptRebindScan();
    }
    @Override public void onDisplayRemoved(int removed) {
        if (removed == id && id > 0) beginRebindWindow(removed);
        else updateBlackout(true);
    }
    @Override public void onDisplayAdded(int added) {
        updateBlackout(true);
        if (added > Display.DEFAULT_DISPLAY && (rebindState.isActive() || id <= 0 || !mounted)) {
            attemptRebindScan();
        }
    }
    @Override public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (id > 0) {
            if ("autohide".equals(key)) scheduleCollapse();
            if (PREF_SHOW_CURSOR.equals(key) && !prefs.getBoolean(PREF_SHOW_CURSOR, true)) setCursorVisible(false);
            if (HIDE_STATUS_BAR.equals(key)) { if (!prefs.getBoolean(HIDE_STATUS_BAR, true)) statusBarSession(false); else checkOwnership(); }
            if (ThemePalette.PREF_DASHBOARD_THEME.equals(key) || ThemePalette.PREF_DASHBOARD_CUSTOM_BG.equals(key)
                    || ThemePalette.PREF_DASHBOARD_CARDS.equals(key) || ThemePalette.PREF_WIDGET_ID.equals(key)
                    || ThemePalette.PREF_WIDGET_RATIO.equals(key)) {
                if (dashboardPanel != null) dashboardPanel.rebuild();
            }
            if (ThemePalette.PREF_DASHBOARD_SIDE.equals(key)) repositionDashboard();
        }
    }
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public void onDestroy() {
        if (activeInstance == this) activeInstance = null;
        rebindState.reset();
        main.removeCallbacks(rebindTimeout);
        main.removeCallbacks(rebindRetry);
        ++generation; pending = false; detach(); id = -1; main.removeCallbacksAndMessages(null);
        dm.unregisterDisplayListener(this); unregisterReceiver(handsetLifecycle);
        getSharedPreferences(STORE, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(this);
        stopForeground(STOP_FOREGROUND_REMOVE); super.onDestroy();
    }

    private static final class CursorView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private boolean pressing;

        CursorView(Context ctx) {
            super(ctx);
            fill.setColor(0xFF0F172A); fill.setStyle(Paint.Style.FILL);
            stroke.setColor(Color.WHITE); stroke.setStyle(Paint.Style.STROKE); stroke.setStrokeWidth(2.6f); stroke.setStrokeJoin(Paint.Join.ROUND);
            ring.setColor(0x9938BDF8); ring.setStyle(Paint.Style.STROKE); ring.setStrokeWidth(2.5f);
            arrow.moveTo(6f, 4f); arrow.lineTo(6f, 34f); arrow.lineTo(13.5f, 26.5f);
            arrow.lineTo(19f, 38f); arrow.lineTo(23.5f, 36f); arrow.lineTo(18f, 24.5f); arrow.lineTo(28f, 24.5f); arrow.close();
        }
        void setPressing(boolean p) { if (pressing != p) { pressing = p; invalidate(); } }
        @Override protected void onDraw(Canvas canvas) {
            if (pressing) canvas.drawCircle(6f, 6f, 10f, ring);
            canvas.drawPath(arrow, fill); canvas.drawPath(arrow, stroke);
        }
    }
}
