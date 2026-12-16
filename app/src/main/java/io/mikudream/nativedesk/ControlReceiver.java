package io.mikudream.nativedesk;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Process;
import android.view.Display;
import android.widget.Toast;

/** Quick automation & notification PendingIntent receiver (signature-permission & UID gated). */
public class ControlReceiver extends BroadcastReceiver {
    private static final String APP = "io.mikudream.nativedesk";
    static final String ACTION_OPEN_DESKTOP = APP + ".ACTION_OPEN_DESKTOP";
    static final String ACTION_TOGGLE_BLACKOUT = APP + ".ACTION_TOGGLE_BLACKOUT";
    static final String ACTION_OPEN_TOUCHPAD = APP + ".ACTION_OPEN_TOUCHPAD";
    static final String ACTION_TOGGLE_DOCK = APP + ".ACTION_TOGGLE_DOCK";
    static final String ACTION_TOGGLE_DASHBOARD = APP + ".ACTION_TOGGLE_DASHBOARD";
    static final String ACTION_TOGGLE_SPLIT = APP + ".ACTION_TOGGLE_SPLIT";
    static final String ACTION_SPLIT_RATIO = APP + ".ACTION_SPLIT_RATIO";
    static final String ACTION_SWAP_SPLIT = APP + ".ACTION_SWAP_SPLIT";
    static final String ACTION_EXIT_SPLIT = APP + ".ACTION_EXIT_SPLIT";
    static final String ACTION_STOP_DOCK = APP + ".ACTION_STOP_DOCK";
    static final String ACTION_SWITCH_INPUT = APP + ".ACTION_SWITCH_INPUT";
    static final String ACTION_LAUNCH_APP = APP + ".ACTION_LAUNCH_APP";

    /** Non-exported receiver used strictly for Notification PendingIntents. */
    public static final class Internal extends ControlReceiver {}

    private boolean trustedSender() {
        if (this instanceof Internal) return true;
        int uid = getSentFromUid();
        return uid == Process.INVALID_UID || uid == 0 || uid == 1000 || uid == 2000 || uid == Process.myUid();
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || intent.getAction() == null) return;
        if (!trustedSender()) return;
        String act = intent.getAction();
        Context app = context.getApplicationContext();

        switch (act) {
            case ACTION_TOGGLE_BLACKOUT -> DockService.toggleBlackoutFromUi(app);
            case ACTION_TOGGLE_DOCK -> DockService.toggleDockFromUi(app);
            case ACTION_TOGGLE_DASHBOARD -> DockService.toggleDashboardFromUi(app);
            case ACTION_TOGGLE_SPLIT -> DockService.toggleSplitFromUi(app);
            case ACTION_SPLIT_RATIO -> DockService.updateSplitRatioFromUi(app, intent.getIntExtra("ratio", 50));
            case ACTION_SWAP_SPLIT -> DockService.swapSplitFromUi(app);
            case ACTION_EXIT_SPLIT -> DockService.exitSplitFromUi(app);
            case ACTION_SWITCH_INPUT -> DockService.switchInputFromUi(app);
            case ACTION_STOP_DOCK -> DockService.stopFromUi(app);
            case ACTION_OPEN_TOUCHPAD -> {
                int id = DockService.activeDisplayId();
                if (id > Display.DEFAULT_DISPLAY) NativeDesktopBackend.openTouchpad(app, id);
                else Toast.makeText(app, "请先连接物理扩展屏并激活桌面", Toast.LENGTH_SHORT).show();
            }
            case ACTION_OPEN_DESKTOP -> {
                DisplayManager dm = app.getSystemService(DisplayManager.class);
                if (dm == null) return;
                Display[] pres = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
                if (pres.length == 0) return;
                final PendingResult pending = goAsync();
                NativeOutput.confirm(app, pres[0], ok -> {
                    try {
                        if (Boolean.TRUE.equals(ok)) DesktopActivity.open(app, pres[0]);
                    } finally {
                        pending.finish();
                    }
                });
            }
            case ACTION_LAUNCH_APP -> {
                String pkg = intent.getStringExtra("pkg");
                if (pkg == null || pkg.isEmpty()) return;
                int mode = intent.getIntExtra("mode", -1);
                Intent launch = app.getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch == null || launch.getComponent() == null) return;
                DisplayManager dm = app.getSystemService(DisplayManager.class);
                if (dm == null) return;
                int activeId = DockService.activeDisplayId();
                Display target = activeId > Display.DEFAULT_DISPLAY ? dm.getDisplay(activeId) : null;
                if (target == null) {
                    Display[] pres = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
                    if (pres.length > 0) target = pres[0];
                }
                if (target == null) return;
                final Display ext = target;
                final ComponentName comp = launch.getComponent();
                if (activeId > Display.DEFAULT_DISPLAY && ext.getDisplayId() == activeId && NativeOutput.isDesktop(app, ext)) {
                    DesktopActivity.launchApp(app, ext, comp, mode);
                    return;
                }
                final PendingResult pending = goAsync();
                NativeOutput.confirm(app, ext, ok -> {
                    try {
                        if (Boolean.TRUE.equals(ok)) DesktopActivity.launchApp(app, ext, comp, mode);
                    } finally {
                        pending.finish();
                    }
                });
            }
        }
    }
}
