package io.mikudream.nativedesk;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.PowerManager;
import android.os.Process;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Main-thread bridge. Events invalidate the view; the service never buffers posted payloads. */
public final class ExternalNotifications extends NotificationListenerService {
    private static ExternalNotifications connected;
    private static final Set<Runnable> observers = new LinkedHashSet<>();
    static void observe(Runnable observer) { observers.add(observer); }
    static void forget(Runnable observer) { observers.remove(observer); }
    private static void changed() { for (Runnable r : new ArrayList<>(observers)) r.run(); }

    @Override public void onListenerConnected() { connected = this; changed(); }
    private void disconnect() { if (connected == this) { connected = null; changed(); } }
    @Override public void onListenerDisconnected() { disconnect(); }
    @Override public void onDestroy() { disconnect(); super.onDestroy(); }
    @Override public void onNotificationPosted(StatusBarNotification n) { changed(); }
    @Override public void onNotificationRemoved(StatusBarNotification n) { changed(); }
    @Override public void onNotificationRankingUpdate(RankingMap map) { changed(); }

    static boolean unlocked(Context c) {
        try {
            KeyguardManager k = c.getSystemService(KeyguardManager.class);
            PowerManager p = c.getSystemService(PowerManager.class);
            return k != null && p != null && p.isInteractive() && !k.isKeyguardLocked() && !k.isDeviceLocked();
        } catch (RuntimeException unavailable) { return false; }
    }
    static boolean available(Context c) {
        try {
            NotificationManager m = c.getSystemService(NotificationManager.class);
            return connected != null && m != null && m.isNotificationListenerAccessGranted(new ComponentName(c, ExternalNotifications.class));
        } catch (RuntimeException unavailable) { return false; }
    }

    static final class Row {
        final String app, title, text;
        Row(String app, String title, String text) { this.app = app; this.title = title; this.text = text; }
    }
    private static String plain(CharSequence s, int limit) {
        if (s == null) return "";
        // Do not hand spans, links or app-supplied renderable objects to a TextView.
        StringBuilder out = new StringBuilder(Math.min(s.length(), limit));
        for (int i = 0; i < s.length() && i < limit; i++) {
            char ch = s.charAt(i);
            out.append(Character.isISOControl(ch) || Character.getType(ch) == Character.FORMAT ? ' ' : ch);
        }
        return out.toString().trim();
    }
    /** One pull per refresh. Null means unavailable; do not keep displaying previous rows. */
    static List<Row> snapshot(Context c) {
        if (!unlocked(c) || !available(c)) return null;
        ExternalNotifications service = connected;
        try {
            RankingMap map = service.getCurrentRanking();
            if (map == null) return null;
            String[] keys = map.getOrderedKeys();
            if (keys == null) return null;
            ArrayList<Row> rows = new ArrayList<>();
            if (keys.length == 0) return rows;
            // Limit the IPC payload as well as the number of visible rows.
            StatusBarNotification[] batch = service.getActiveNotifications(java.util.Arrays.copyOf(keys, Math.min(32, keys.length)));
            if (batch == null) return null;
            for (StatusBarNotification entry : batch) {
                if (entry == null || !Process.myUserHandle().equals(entry.getUser())) continue;
                Ranking ranking = new Ranking();
                if (!map.getRanking(entry.getKey(), ranking)) continue;
                NotificationChannel channel = ranking.getChannel();
                Notification n = entry.getNotification();
                if (n == null || channel == null) continue;
                int policy = channel.getLockscreenVisibility();
                if (n.visibility == Notification.VISIBILITY_SECRET || policy == Notification.VISIBILITY_SECRET) continue;
                boolean show = n.visibility == Notification.VISIBILITY_PUBLIC &&
                        (policy == Notification.VISIBILITY_PUBLIC || policy == -1000 /* framework's VISIBILITY_NO_OVERRIDE, not in SDK */);
                String title = show && n.extras != null ? plain(n.extras.getCharSequence(Notification.EXTRA_TITLE), 80) : "";
                String text = !show ? "私人通知 · 内容已隐藏" : n.extras == null ? "" : plain(n.extras.getCharSequence(Notification.EXTRA_TEXT), 180);
                rows.add(new Row(plain(entry.getPackageName(), 100), title, text));
                if (rows.size() == 12) break;
            }
            return connected == service && available(c) && unlocked(c) ? rows : null;
        } catch (RuntimeException unavailable) { return null; }
    }
}
