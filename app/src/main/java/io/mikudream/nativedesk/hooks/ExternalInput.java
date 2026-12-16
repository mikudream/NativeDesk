package io.mikudream.nativedesk.hooks;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.HashMap;
import de.robv.android.xposed.XposedHelpers;

/** SystemUI-hosted external pointer, scroll, key and text injection scoped to verified physical outputs. */
final class ExternalInput extends BroadcastReceiver implements DisplayManager.DisplayListener {
    private static final String UI = "com.android.systemui";
    private static final String APP = "io.mikudream.nativedesk";
    private static final String PERM = APP + ".permission.QUERY_DESKTOP";
    private static final String MOUSE = APP + ".INJECT_MOUSE";
    private static final String KEY = APP + ".INJECT_KEY";
    private static final String TEXT = APP + ".INJECT_TEXT";
    private static final String INFO = APP + ".QUERY_EXTERNAL_DISPLAY_INFO";
    private static final int MODE_ASYNC = 0;
    private static final int MODE_WAIT_FOR_RESULT = 1;

    static final int MOUSE_MOVE_REL = 0;
    static final int MOUSE_LEFT_CLICK = 1;
    static final int MOUSE_RIGHT_CLICK = 2;
    static final int MOUSE_LEFT_DOWN = 3;
    static final int MOUSE_LEFT_UP = 4;
    static final int MOUSE_SCROLL = 5;
    static final int MOUSE_MOVE_ABS = 7;

    private static final class CursorState {
        int width, height;
        float x, y;
        int buttons;
        long downTime;
    }

    private final DisplayManager dm;
    private final InputManager im;
    private final HashMap<Integer, CursorState> cursors = new HashMap<>();

    private ExternalInput(DisplayManager dm, InputManager im) {
        this.dm = dm;
        this.im = im;
    }

    static void register(Context ui) {
        DisplayManager dm = ui.getSystemService(DisplayManager.class);
        InputManager im = ui.getSystemService(InputManager.class);
        if (dm == null || im == null) return;
        ExternalInput instance = new ExternalInput(dm, im);
        Handler main = new Handler(Looper.getMainLooper());
        dm.registerDisplayListener(instance, main);
        IntentFilter filter = new IntentFilter(MOUSE);
        filter.addAction(KEY);
        filter.addAction(TEXT);
        filter.addAction(INFO);
        Object all = XposedHelpers.getStaticObjectField(UserHandle.class, "ALL");
        XposedHelpers.callMethod(ui, "registerReceiverAsUser", instance, all, filter,
                PERM, main, Context.RECEIVER_EXPORTED);
        NativeDeskHooks.log("external input receiver registered");
    }

    @Override public void onDisplayAdded(int id) { cursors.remove(id); }
    @Override public void onDisplayRemoved(int id) { cursors.remove(id); }
    @Override public void onDisplayChanged(int id) {}

    @Override public void onReceive(Context c, Intent i) {
        if (!isOrderedBroadcast()) return;
        setResult(Activity.RESULT_CANCELED, null, null);
        try {
            if (i == null || !UI.equals(i.getPackage())) return;
            String action = i.getAction();
            if (!MOUSE.equals(action) && !KEY.equals(action) && !TEXT.equals(action) && !INFO.equals(action)) return;
            int id = i.getIntExtra("displayId", -1);
            long age = SystemClock.elapsedRealtime() - i.getLongExtra("issued", -10_000L);
            if (id <= Display.DEFAULT_DISPLAY || age < 0 || age > 3500L) return;
            int current = (Integer) XposedHelpers.callStaticMethod(ActivityManager.class, "getCurrentUser");
            int sender = (Integer) XposedHelpers.callMethod(this, "getSendingUserId");
            if (current < 0 || sender != current) return;
            Object user = XposedHelpers.callStaticMethod(UserHandle.class, "of", current);
            Context uc = (Context) XposedHelpers.callMethod(c, "createContextAsUser", user, 0);
            KeyguardManager kg = uc.getSystemService(KeyguardManager.class);
            if (kg == null || kg.isDeviceLocked() || kg.isKeyguardLocked()) return;
            if (Settings.Secure.getInt(uc.getContentResolver(), "mirror_built_in_display", -1) != 0) return;
            Display d = dm.getDisplay(id);
            if (!DesktopQuery.isActiveExternalMonitor(d) || d.getDisplayId() != id) return;

            if (INFO.equals(action)) {
                CursorState st = ensureCursor(d, id);
                setResult(Activity.RESULT_OK, null, stateBundle(st));
                return;
            }
            if (MOUSE.equals(action)) {
                CursorState st = ensureCursor(d, id);
                int type = i.getIntExtra("type", -1);
                float a1 = i.getFloatExtra("a1", 0f);
                float a2 = i.getFloatExtra("a2", 0f);
                if (!Float.isFinite(a1) || !Float.isFinite(a2)) return;
                boolean ok = handleMouse(id, st, type, a1, a2);
                setResult(ok ? Activity.RESULT_OK : Activity.RESULT_CANCELED,
                        ok ? null : "inject_denied", stateBundle(st));
                return;
            }
            if (KEY.equals(action)) {
                int keyCode = i.getIntExtra("keyCode", 0);
                int metaState = i.getIntExtra("metaState", 0);
                if (keyCode <= 0) return;
                if (sendKey(im, id, keyCode, metaState)) setResultCode(Activity.RESULT_OK);
                else setResultData("inject_denied");
                return;
            }
            if (TEXT.equals(action)) {
                String text = i.getStringExtra("text");
                if (text == null || text.isEmpty() || text.length() > 256) return;
                if (sendAscii(id, text)) setResultCode(Activity.RESULT_OK);
                else setResultData("inject_denied");
            }
        } catch (Throwable unavailable) { /* fail closed */ }
    }

    private CursorState ensureCursor(Display d, int id) {
        Point size = new Point();
        d.getRealSize(size);
        int w = Math.max(1, size.x);
        int h = Math.max(1, size.y);
        CursorState st = cursors.get(id);
        if (st == null) {
            st = new CursorState();
            st.width = w;
            st.height = h;
            st.x = w * 0.5f;
            st.y = h * 0.5f;
            cursors.put(id, st);
        } else if (st.width != w || st.height != h) {
            st.width = w;
            st.height = h;
            st.x = Math.max(0f, Math.min(w - 1f, st.x));
            st.y = Math.max(0f, Math.min(h - 1f, st.y));
        }
        return st;
    }

    private static Bundle stateBundle(CursorState st) {
        Bundle b = new Bundle();
        b.putInt("cursorX", Math.round(st.x));
        b.putInt("cursorY", Math.round(st.y));
        b.putInt("width", st.width);
        b.putInt("height", st.height);
        b.putBoolean("pressing", st.buttons != 0);
        return b;
    }

    private boolean handleMouse(int displayId, CursorState st, int type, float a1, float a2) {
        float maxX = Math.max(0f, st.width - 1f);
        float maxY = Math.max(0f, st.height - 1f);
        long now = SystemClock.uptimeMillis();
        switch (type) {
            case MOUSE_MOVE_REL: {
                st.x = Math.max(0f, Math.min(maxX, st.x + a1));
                st.y = Math.max(0f, Math.min(maxY, st.y + a2));
                int act = st.buttons != 0 ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_HOVER_MOVE;
                return injectMouseMotion(act, now, st, st.buttons, 0, 0f, 0f, displayId, MODE_ASYNC);
            }
            case MOUSE_MOVE_ABS: {
                st.x = Math.max(0f, Math.min(maxX, a1));
                st.y = Math.max(0f, Math.min(maxY, a2));
                int act = st.buttons != 0 ? MotionEvent.ACTION_MOVE : MotionEvent.ACTION_HOVER_MOVE;
                return injectMouseMotion(act, now, st, st.buttons, 0, 0f, 0f, displayId, MODE_ASYNC);
            }
            case MOUSE_LEFT_CLICK: {
                st.downTime = now - 20;
                st.buttons = 0;
                boolean ok = injectMouseMotion(MotionEvent.ACTION_HOVER_MOVE, now - 25, st, 0, 0, 0f, 0f, displayId, MODE_ASYNC);
                ok &= injectMouseMotion(MotionEvent.ACTION_DOWN, now - 20, st, MotionEvent.BUTTON_PRIMARY, 0, 0f, 0f, displayId, MODE_WAIT_FOR_RESULT);
                ok &= injectMouseMotion(MotionEvent.ACTION_BUTTON_PRESS, now - 20, st, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY, 0f, 0f, displayId, MODE_ASYNC);
                ok &= injectMouseMotion(MotionEvent.ACTION_BUTTON_RELEASE, now, st, 0, MotionEvent.BUTTON_PRIMARY, 0f, 0f, displayId, MODE_ASYNC);
                ok &= injectMouseMotion(MotionEvent.ACTION_UP, now, st, 0, 0, 0f, 0f, displayId, MODE_WAIT_FOR_RESULT);
                injectMouseMotion(MotionEvent.ACTION_HOVER_MOVE, now, st, 0, 0, 0f, 0f, displayId, MODE_ASYNC);
                return ok;
            }
            case MOUSE_RIGHT_CLICK: {
                if (a1 <= 0.5f) {
                    return sendKey(im, displayId, KeyEvent.KEYCODE_BACK, 0);
                }
                st.downTime = now - 20;
                boolean ok = injectMouseMotion(MotionEvent.ACTION_HOVER_MOVE, now - 25, st, 0, 0, 0f, 0f, displayId, MODE_ASYNC);
                ok &= injectMouseMotion(MotionEvent.ACTION_DOWN, now - 20, st, MotionEvent.BUTTON_SECONDARY, 0, 0f, 0f, displayId, MODE_WAIT_FOR_RESULT);
                ok &= injectMouseMotion(MotionEvent.ACTION_BUTTON_PRESS, now - 20, st, MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_SECONDARY, 0f, 0f, displayId, MODE_ASYNC);
                ok &= injectMouseMotion(MotionEvent.ACTION_BUTTON_RELEASE, now, st, 0, MotionEvent.BUTTON_SECONDARY, 0f, 0f, displayId, MODE_ASYNC);
                ok &= injectMouseMotion(MotionEvent.ACTION_UP, now, st, 0, 0, 0f, 0f, displayId, MODE_WAIT_FOR_RESULT);
                injectMouseMotion(MotionEvent.ACTION_HOVER_MOVE, now, st, 0, 0, 0f, 0f, displayId, MODE_ASYNC);
                return ok;
            }
            case MOUSE_LEFT_DOWN: {
                st.downTime = now;
                st.buttons = MotionEvent.BUTTON_PRIMARY;
                boolean ok = injectMouseMotion(MotionEvent.ACTION_DOWN, now, st, MotionEvent.BUTTON_PRIMARY, 0, 0f, 0f, displayId, MODE_WAIT_FOR_RESULT);
                ok &= injectMouseMotion(MotionEvent.ACTION_BUTTON_PRESS, now, st, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY, 0f, 0f, displayId, MODE_ASYNC);
                return ok;
            }
            case MOUSE_LEFT_UP: {
                st.buttons = 0;
                boolean ok = injectMouseMotion(MotionEvent.ACTION_BUTTON_RELEASE, now, st, 0, MotionEvent.BUTTON_PRIMARY, 0f, 0f, displayId, MODE_ASYNC);
                ok &= injectMouseMotion(MotionEvent.ACTION_UP, now, st, 0, 0, 0f, 0f, displayId, MODE_WAIT_FOR_RESULT);
                injectMouseMotion(MotionEvent.ACTION_HOVER_MOVE, now + 5, st, 0, 0, 0f, 0f, displayId, MODE_ASYNC);
                return ok;
            }
            case MOUSE_SCROLL: {
                return injectMouseMotion(MotionEvent.ACTION_SCROLL, now, st, st.buttons, 0, a1, a2, displayId, MODE_ASYNC);
            }
            default:
                return false;
        }
    }

    private boolean injectMouseMotion(int action, long now, CursorState st, int buttonState,
                                      int actionButton, float hscroll, float vscroll, int displayId, int mode) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;

        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = st.x;
        coords[0].y = st.y;
        coords[0].pressure = buttonState != 0 ? 1.0f : 0.0f;
        coords[0].size = 1.0f;
        if (action == MotionEvent.ACTION_SCROLL) {
            coords[0].setAxisValue(MotionEvent.AXIS_HSCROLL, hscroll);
            coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, vscroll);
        }

        long downTime = (action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_SCROLL)
                ? now : (st.downTime > 0 ? st.downTime : now);
        MotionEvent ev = MotionEvent.obtain(downTime, now, action, 1, props, coords,
                0, buttonState, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        if (actionButton != 0) {
            try { XposedHelpers.callMethod(ev, "setActionButton", actionButton); } catch (Throwable ignored) {}
        }
        try {
            return routeAndInject(im, ev, displayId, mode);
        } finally {
            ev.recycle();
        }
    }

    static boolean sendKey(InputManager im, int displayId, int keyCode, int metaState) {
        if (im == null || displayId <= Display.DEFAULT_DISPLAY || keyCode <= 0) return false;
        long start = SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(start, start, KeyEvent.ACTION_DOWN, keyCode,
                0, metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM,
                InputDevice.SOURCE_KEYBOARD);
        KeyEvent up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP);
        return routeAndInject(im, down, displayId, MODE_WAIT_FOR_RESULT)
                && routeAndInject(im, up, displayId, MODE_WAIT_FOR_RESULT);
    }

    private boolean sendAscii(int displayId, String text) {
        KeyCharacterMap kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        KeyEvent[] events = kcm.getEvents(text.toCharArray());
        if (events == null || events.length == 0) return false;
        for (KeyEvent event : events) {
            if (!routeAndInject(im, event, displayId, MODE_ASYNC)) return false;
        }
        return true;
    }

    private static boolean routeAndInject(InputManager im, InputEvent event, int displayId, int mode) {
        if (event == null || displayId <= Display.DEFAULT_DISPLAY) return false;
        XposedHelpers.callMethod(event, "setDisplayId", displayId);
        if (!Integer.valueOf(displayId).equals(XposedHelpers.callMethod(event, "getDisplayId"))) return false;
        return Boolean.TRUE.equals(XposedHelpers.callMethod(im, "injectInputEvent", event, mode));
    }
}
