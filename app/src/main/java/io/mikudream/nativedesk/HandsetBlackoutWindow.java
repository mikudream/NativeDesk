package io.mikudream.nativedesk;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import java.util.function.BooleanSupplier;

/** Service-owned, main-thread-only. This covers app content, not trusted system windows:
 * system bars, IME, keyguard and other higher surfaces can still be visible or receive input. */
final class HandsetBlackoutWindow {
    private static final int PHONE = Display.DEFAULT_DISPLAY;
    private static final int TYPE = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    private final Context app;
    private final BooleanSupplier activeDock;
    private final Runnable onClosed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DisplayManager displays;
    private int external = Display.INVALID_DISPLAY;
    private WindowManager windows;
    private View shade;
    private boolean listening, receiving, shown;

    HandsetBlackoutWindow(Context context, BooleanSupplier activeDock, Runnable onClosed) {
        this.app = context.getApplicationContext();
        this.activeDock = activeDock;
        this.onClosed = onClosed;
        displays = app.getSystemService(DisplayManager.class);
    }

    private boolean eligible(int id) {
        try {
            Display phone = displays == null ? null : displays.getDisplay(PHONE);
            PowerManager power = app.getSystemService(PowerManager.class);
            KeyguardManager lock = app.getSystemService(KeyguardManager.class);
            return id > PHONE && phone != null && phone.isValid() && phone.getDisplayId() == PHONE
                    && phone.getState() == Display.STATE_ON && power != null && power.isInteractive()
                    && lock != null && !lock.isDeviceLocked() && !lock.isKeyguardLocked()
                    && Settings.canDrawOverlays(app) && activeDock.getAsBoolean()
                    && NativeOutput.isDesktop(app, displays.getDisplay(id));
        } catch (RuntimeException unavailable) { return false; }
    }

    private boolean phoneWindow(View view) {
        Display d = view.getDisplay();
        return d != null && d.isValid() && d.getDisplayId() == PHONE;
    }

    private static final long RENEW_MS = 1000;
    private long lastIssued = -1;

    // This non-focusable overlay cannot observe occlusion by an expanded notification shade
    // on all ROMs. SystemUI must independently gate its shade/keyguard and expire the lease
    // if this process dies. View/window visibility is not proof of actual pixel coverage.
    private boolean visibleOnPhone() {
        return shade != null && shade.isAttachedToWindow() && phoneWindow(shade)
                && shade.isShown() && shade.getWindowVisibility() == View.VISIBLE;
    }

    private void sendBars(boolean active, long issued) {
        // The dynamically registered SystemUI receiver requires QUERY_DESKTOP of the sender.
        app.sendBroadcast(new Intent("io.mikudream.nativedesk.HANDSET_BLACKOUT_BARS")
                .setPackage("com.android.systemui").putExtra("displayId", external)
                .putExtra("active", active).putExtra("issuedElapsedRealtime", issued));
    }

    private void renewBars() {
        if (!shown || !visibleOnPhone()) return;
        long now = SystemClock.elapsedRealtime();
        if (lastIssued >= 0 && now - lastIssued < RENEW_MS) return;
        try {
            sendBars(true, now);
            lastIssued = now;
        } catch (RuntimeException unavailable) { /* Receiver lease expires if delivery fails. */ }
    }

    private final Runnable audit = new Runnable() {
        @Override public void run() {
            if (!shown) return;
            if (!eligible(external) || !visibleOnPhone()) { close(); return; }
            renewBars();
            // First attach may fall between audit ticks; schedule that first renewal on time.
            long untilRenew = lastIssued < 0 ? 500 : lastIssued + RENEW_MS - SystemClock.elapsedRealtime();
            main.postDelayed(this, untilRenew <= 0 ? 500 : Math.min(500, untilRenew));
        }
    };
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { if (id == PHONE || id == external) close(); }
        @Override public void onDisplayRemoved(int id) { if (id == PHONE || id == external) close(); }
        @Override public void onDisplayChanged(int id) {
            if ((id == PHONE || id == external) && !eligible(external)) close();
        }
    };
    private final BroadcastReceiver stop = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { close(); }
    };

    boolean show(int id) {
        if (shown) {
            if (external == id && eligible(id)) return true;
            close();
            return false;
        }
        if (!eligible(id)) return false;
        try {
            external = id;
            Context handset = app.createDisplayContext(displays.getDisplay(PHONE)).createWindowContext(TYPE, null);
            if (handset.getDisplay() == null || handset.getDisplay().getDisplayId() != PHONE) { close(); return false; }
            windows = handset.getSystemService(WindowManager.class);
            Shade view = new Shade(handset);
            shade = view;
            // No key focus, no request to hide system UI, wake, bypass lock or change panel state.
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1, TYPE,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.OPAQUE);
            p.gravity = Gravity.FILL;
            p.setFitInsetsTypes(0);
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            p.setTitle("NativeDesk handset blackout");
            displays.registerDisplayListener(displayListener, main);
            listening = true;
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_USER_BACKGROUND);
            app.registerReceiver(stop, filter, Context.RECEIVER_NOT_EXPORTED);
            receiving = true;
            if (!eligible(id)) { close(); return false; }
            windows.addView(view, p);
            // addView can return before the first traversal/attach. The WindowContext has
            // already targeted display 0; check the actual View display as soon as attached.
            if ((view.isAttachedToWindow() && !phoneWindow(view)) || !eligible(id)) { close(); return false; }
            shown = true;
            if (DockService.dockPreferences(app).getBoolean(DockService.PREF_BLACKOUT_MIN_BRIGHTNESS, true)) {
                SystemBridgeClient.setScreenDim(app, external, true);
            }
            renewBars(); // Synchronous attach; otherwise onAttachedToWindow handles first send.
            main.postDelayed(audit, 500);
            return true;
        } catch (RuntimeException unavailable) { close(); return false; }
    }

    boolean isShowing() { return shown; }

    void close() {
        boolean notify = shown;
        View old = shade;
        WindowManager wm = windows;
        shown = false;
        shade = null;
        windows = null;
        if (external > PHONE) {
            try { sendBars(false, SystemClock.elapsedRealtime()); }
            catch (RuntimeException unavailable) { /* Best effort; SystemUI's lease bounds failure. */ }
            SystemBridgeClient.setScreenDim(app, external, false);
        }
        external = Display.INVALID_DISPLAY;
        lastIssued = -1;
        main.removeCallbacks(audit);
        if (old != null && wm != null) {
            try { wm.removeViewImmediate(old); } catch (IllegalArgumentException alreadyGone) { /* Not added or already removed. */ }
        }
        if (receiving) { receiving = false; app.unregisterReceiver(stop); }
        if (listening) { listening = false; displays.unregisterDisplayListener(displayListener); }
        if (notify) onClosed.run();
    }

    private final class Shade extends View {
        private GestureDetector detector;
        private boolean tracking;
        private int lastDevice = -1;
        private float x, y;
        private final int slop;
        Shade(Context c) {
            super(c);
            setBackgroundColor(Color.BLACK);
            setFocusable(false);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
            detector = newDetector();
        }
        private GestureDetector newDetector() {
            GestureDetector g = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent e) { return true; }
                @Override public boolean onDoubleTap(MotionEvent e) { return true; }
                @Override public boolean onDoubleTapEvent(MotionEvent e) {
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && tracking
                            && e.getEventTime() - e.getDownTime() < ViewConfiguration.getLongPressTimeout()) {
                        // Remove outside input dispatch. Never close a replacement window.
                        main.post(() -> { if (shade == Shade.this) close(); });
                    }
                    return true;
                }
            }, main);
            g.setIsLongpressEnabled(false);
            return g;
        }
        private void cancelGesture(MotionEvent e) {
            MotionEvent cancel = MotionEvent.obtain(e);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            detector.onTouchEvent(cancel);
            cancel.recycle();
            tracking = false;
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            // Display provenance is the attached display-0 input window, not the service context.
            int action = e.getActionMasked();
            InputDevice device = e.getDevice();
            if (!shown || shade != this || !phoneWindow(this) || !e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                    || device == null || device.isVirtual() || device.isExternal()
                    || (device.getAssociatedDisplayId() != Display.INVALID_DISPLAY && device.getAssociatedDisplayId() != PHONE)
                    || e.getPointerCount() != 1
                    || e.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER || action == MotionEvent.ACTION_CANCEL) {
                cancelGesture(e);
                return true;
            }
            if (action == MotionEvent.ACTION_DOWN) {
                if (lastDevice != e.getDeviceId()) cancelGesture(e);
                lastDevice = e.getDeviceId();
                x = e.getX(); y = e.getY(); tracking = true;
            }
            float dx = e.getX() - x, dy = e.getY() - y;
            if (tracking && (dx * dx + dy * dy > slop * slop || lastDevice != e.getDeviceId()
                    || e.getEventTime() - e.getDownTime() >= ViewConfiguration.getLongPressTimeout())) cancelGesture(e);
            if (tracking) detector.onTouchEvent(e);
            if (action == MotionEvent.ACTION_UP) tracking = false;
            return true; // All touch streams are consumed, even ones that cannot dismiss.
        }
        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (shown && shade == this && eligible(external)) renewBars();
        }
        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (shade != this || !shown) return;
            if (visibility == View.VISIBLE && eligible(external)) renewBars();
            else main.post(() -> { if (shade == this) close(); });
        }
        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            main.post(() -> { if (shade == this) close(); });
        }
    }
}
