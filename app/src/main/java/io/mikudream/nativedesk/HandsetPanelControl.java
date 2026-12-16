package io.mikudream.nativedesk;

import android.content.Context;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import java.util.HashSet;

/** Main-thread, process-local views of the current Dock mount. Never starts a service or saves state. */
final class HandsetPanelControl {
    interface Session {
        int displayId();
        boolean available();
        boolean showing();
        boolean setShowing(boolean show);
    }

    private static Session current;
    private static final HashSet<HandsetPanelControl> observers = new HashSet<>();
    private static final HashSet<Runnable> listeners = new HashSet<>();
    static Session currentSession() { return current; }
    static void addListener(Runnable r) { if (r != null) listeners.add(r); }
    static void removeListener(Runnable r) { if (r != null) listeners.remove(r); }
    static void publish(Session session) { current = session; changed(); }
    static void withdraw(Session session) { if (current == session) { current = null; changed(); } }
    static void changed() {
        for (HandsetPanelControl c : observers) c.render();
        for (Runnable r : new java.util.ArrayList<>(listeners)) r.run();
    }

    private final Context context;
    private final TextView button, detail;
    private final int preferredDisplay;
    private boolean active, shown;
    private Session rendered;

    HandsetPanelControl(Context context, TextView button, TextView detail, int displayId) {
        this.context = context;
        this.button = button;
        this.detail = detail;
        preferredDisplay = displayId;
        button.setOnClickListener(v -> click());
        button.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) { render(); }
            public void onViewDetachedFromWindow(View v) { render(); }
        });
        render();
    }
    void start() { active = true; observers.add(this); render(); }
    void stop() { active = false; observers.remove(this); render(); }

    private void render() {
        Session s = active && button.isAttachedToWindow() ? current : null;
        if (s != null && preferredDisplay > 0 && preferredDisplay != s.displayId()) s = null;
        rendered = s;
        shown = s != null && s.showing();
        boolean ready = s != null && s.available();
        String action = shown ? "恢复" : "黑屏";
        String status = !ready ? "请解锁手机，并在物理扩展屏上打开 Dock"
                : shown ? "已显示黑色遮罩；双击手机屏幕或点按 Dock 的恢复按钮即可移除"
                        : "手机未遮黑；黑屏不会关闭屏幕电源";
        button.setText(detail == null ? action : "手机屏幕：" + action);
        button.setEnabled(ready);
        button.setContentDescription("手机屏幕：" + action + " · " + status);
        button.setTooltipText(status);
        if (detail != null) detail.setText(status);
    }
    private void click() {
        Session s = rendered;
        if (active && button.isAttachedToWindow() && s != null && s == current
                && s.available() && s.showing() == shown && !s.setShowing(!shown)) {
            Toast.makeText(context, "手机遮罩操作未成功，请检查悬浮窗权限和外屏连接", Toast.LENGTH_SHORT).show();
        }
        changed();
    }
}
