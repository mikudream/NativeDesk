package io.mikudream.nativedesk;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.widget.TextView;
import android.widget.Toast;

/** App-side client. Only an explicit click may request off or release the broker-owned request. */
public final class HandsetPanelControl {
    private static final String ACTION = "io.mikudream.nativedesk.HANDSET_PANEL_POWER";
    private final Context context;
    private final boolean compact;
    private DisplayManager displays;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { invalidateState(id); }
        @Override public void onDisplayChanged(int id) { invalidateState(id); }
        @Override public void onDisplayRemoved(int id) { invalidateState(id); }
    };
    private final TextView button;
    private final TextView detail;
    private final int preferredDisplay;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean active, busy;
    private int generation, renewal;
    private State state;
    private String status = "手机屏幕状态未确认";
    private boolean clicked;
    private final Runnable timeout = () -> fail("控制服务响应超时，请重试", clicked);

    private static final class State {
        int displayId, panelState;
        boolean owned;
        boolean sameAction(State other) {
            return other != null && displayId == other.displayId && owned == other.owned
                    && panelState == other.panelState;
        }
    }

    public HandsetPanelControl(Activity activity, TextView button, TextView detail, int displayId) {
        this((Context) activity, button, detail, displayId);
    }

    HandsetPanelControl(Context context, TextView button, TextView detail, int displayId) {
        this.context = context;
        compact = detail == null;
        this.button = button;
        this.detail = detail;
        preferredDisplay = displayId;
        render();
        button.setOnClickListener(v -> click());
        button.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(android.view.View view) { if (active && !compact) refresh(); }
            @Override public void onViewDetachedFromWindow(android.view.View view) { stop(); }
        });
    }

    public void start() {
        if (active) return;
        active = true;
        displays = context.getSystemService(DisplayManager.class);
        if (displays != null) displays.registerDisplayListener(displayListener, main);
        render();
        // The persistent dock queries only on demand. Its existing session audit owns RENEW.
        if (!compact) refresh();
    }

    public void stop() {
        active = false;
        busy = false;
        ++generation;
        main.removeCallbacksAndMessages(null);
        state = null;
        status = "手机屏幕状态未确认";
        if (displays != null) displays.unregisterDisplayListener(displayListener);
        displays = null;
        render();
    }

    private void invalidateState(int id) {
        if (!active || (id != Display.DEFAULT_DISPLAY && preferredDisplay > 0 && id != preferredDisplay)) return;
        // Display callbacks only invalidate the snapshot. They must not trigger broker queries.
        ++renewal;
        state = null;
        status = "手机屏幕状态已变化，点按确认";
        if (!busy) render();
    }

    private void render() {
        button.setEnabled(active && !busy);
        String action = "息屏/点亮手机屏幕", shortAction = "手机屏幕";
        if (state != null) {
            if (state.owned) {
                action = "解除手机息屏控制";
                if (state.panelState == Display.STATE_OFF) shortAction = "亮屏";
                else if (compact) action = "手机屏幕状态待确认";
            }
            else if (state.panelState == Display.STATE_ON) { action = "息屏手机屏幕"; shortAction = "息屏"; }
            else action = "手机未处于点亮状态";
            String actual = state.panelState == Display.STATE_ON ? "手机屏幕已点亮"
                    : state.panelState == Display.STATE_OFF ? "手机屏幕已息屏" : "手机屏幕未处于正常点亮状态";
            status = "上次确认：" + actual + (state.owned ? " · 息屏请求已接收" : " · 系统正常控制");
        }
        if (busy) { action = "正在确认手机屏幕"; shortAction = "正在确认"; }
        button.setText(compact ? shortAction : action);
        button.setContentDescription(action + " · " + status);
        button.setTooltipText(action + " · " + status + "。系统自动锁屏仍然生效；点亮不会解锁。");
        if (detail != null) detail.setText(busy ? "正在确认手机屏幕状态" : status);
    }

    private void refresh() {
        if (!active || busy || !button.isAttachedToWindow()) return;
        clicked = false;
        begin();
        final int ticket = generation;
        confirmDisplay(ticket, id -> request("QUERY", id, ticket, result -> {
            state = result;
            finish();
        }));
    }

    private void click() {
        if (!active || busy) return;
        State shown = state;
        clicked = true;
        begin();
        final int ticket = generation;
        confirmDisplay(ticket, id -> request("QUERY", id, ticket, actual -> {
            state = actual;
            if (shown != null && !actual.sameAction(shown)) {
                finish();
                toast("手机屏幕状态已变化，请确认后再次点按");
                return;
            }
            if (!actual.owned && actual.panelState != Display.STATE_ON) {
                finish();
                toast("手机已由系统息屏，请通过手机正常点亮并解锁。系统自动锁定仍然生效。");
                return;
            }
            if (compact && actual.owned && actual.panelState != Display.STATE_OFF) {
                finish();
                toast("尚未确认手机屏幕息屏，请稍后再试");
                return;
            }
            String operation = actual.owned ? "RESET" : "SET";
            request(operation, id, ticket, changed -> {
                // The result includes the actual panel state, never a predicted preference.
                state = changed;
                finish();
                if ("RESET".equals(operation) && changed.panelState != Display.STATE_ON)
                    toast("已解除息屏控制，尚未确认手机屏幕点亮。系统锁定时请通过手机正常解锁。");
            });
        }));
    }

    private void begin() {
        busy = true;
        ++generation;
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 7500);
        render();
    }

    private boolean current(int ticket) {
        return active && busy && generation == ticket && button.isAttachedToWindow();
    }

    private void finish() {
        busy = false;
        main.removeCallbacks(timeout);
        render();
    }

    private void fail(String message, boolean notify) {
        if (!active || !busy) return;
        ++generation;
        state = null;
        status = message;
        finish();
        if (notify) toast(message);
    }

    private void toast(String text) {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show();
    }

    private void confirmDisplay(int ticket, java.util.function.IntConsumer done) {
        DisplayManager dm = context.getSystemService(DisplayManager.class);
        if (dm == null) { fail("无法读取物理扩展屏状态", true); return; }
        Display[] candidates = preferredDisplay > 0 ? new Display[]{dm.getDisplay(preferredDisplay)}
                : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        confirmCandidate(candidates, 0, ticket, done);
    }

    private void confirmCandidate(Display[] candidates, int index, int ticket, java.util.function.IntConsumer done) {
        if (!current(ticket)) return;
        if (index >= candidates.length) { fail("请先连接物理显示器并进入电脑扩展模式", clicked); return; }
        Display display = candidates[index];
        NativeOutput.confirm(context, display, ok -> {
            if (!current(ticket)) return;
            if (Boolean.TRUE.equals(ok)) done.accept(display.getDisplayId());
            else confirmCandidate(candidates, index + 1, ticket, done);
        });
    }

    private void request(String operation, int id, int ticket, java.util.function.Consumer<State> done) {
        if (!current(ticket)) return;
        try {
            context.sendOrderedBroadcast(intent(operation, id), null, identityOptions(), new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent ignored) {
                    if (!current(ticket)) return;
                    Bundle result = getResultExtras(false);
                    State value = brokerState(getResultCode(), result, id);
                    if (value == null) {
                        String error = result == null ? null : result.getString("error");
                        fail(errorMessage(error), clicked);
                        return;
                    }
                    if (value.panelState == Display.STATE_UNKNOWN) {
                        fail("无法确认手机屏幕实际状态，请重试", clicked);
                        return;
                    }
                    done.accept(value);
                }
            }, main, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException denied) { fail("系统拒绝手机屏幕控制请求", true); }
    }

    private static String errorMessage(String error) {
        if (error == null || error.isEmpty()) return "手机屏幕控制不可用，请确认模块已生效";
        switch (error) {
        case "OPEN_DESKTOP": return "请先在外接屏打开桌面并允许 Dock 悬浮窗，再重试";
        case "NO_UNLOCKED_DESKTOP": return "请正常解锁手机，再确认外接桌面仍在运行";
        case "NO_PHYSICAL_DESKTOP": return "未确认物理扩展屏，请检查连接及电脑模式";
        case "OTHER_SESSION": return "此息屏请求属于其他扩展屏会话";
        case "PHONE_NOT_ON": return "手机未处于点亮状态，请正常点亮并解锁后重试";
        case "RESET_FAILED": return "未能确认解除息屏控制，请重试";
        case "OFF_FAILED": return "未能确认手机息屏，请重试";
        default: return "手机屏幕控制失败 · " + error;
        }
    }

    private static Bundle identityOptions() {
        return android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle();
    }

    private static Intent intent(String operation, int displayId) {
        return new Intent(ACTION).setPackage("android").addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra("operation", operation).putExtra("displayId", displayId)
                .putExtra("targetDisplayId", Display.DEFAULT_DISPLAY)
                .putExtra("issued", android.os.SystemClock.elapsedRealtime());
    }

    /** DockService calls only while it owns a freshly confirmed physical extended session.
     * RENEW only refreshes session presence and never requests panel power. */
    void renew() {
        if (!active || !compact || preferredDisplay <= Display.DEFAULT_DISPLAY) return;
        // Maintain the lease even during clicks, but never let a heartbeat overwrite their result.
        final int ticket = ++renewal, clickGeneration = generation;
        final boolean canRender = !busy;
        try {
            context.sendOrderedBroadcast(intent("RENEW", preferredDisplay), null, identityOptions(), new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent ignored) {
                    if (canRender && ticket == renewal && generation == clickGeneration && active && !busy
                            && button.isAttachedToWindow()) {
                        showRenewal(brokerState(getResultCode(), getResultExtras(false), preferredDisplay));
                    }
                }
            }, main, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException unavailable) {
            if (canRender) showRenewal(null);
        }
    }

    private void showRenewal(State snapshot) {
        state = snapshot != null && snapshot.panelState != Display.STATE_UNKNOWN ? snapshot : null;
        if (state == null) status = "手机屏幕状态未确认";
        render();
    }

    private static State brokerState(int code, Bundle result, int id) {
        if (code != Activity.RESULT_OK || result == null || !result.getBoolean("success", false)
                || result.getInt("displayId", -1) != id
                || result.getInt("targetDisplayId", -1) != Display.DEFAULT_DISPLAY
                || !result.containsKey("owned") || !result.containsKey("panelState")) return null;
        State value = new State();
        value.displayId = id;
        value.owned = result.getBoolean("owned");
        value.panelState = result.getInt("panelState", Display.STATE_UNKNOWN);
        return value;
    }
}
