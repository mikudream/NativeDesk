package io.mikudream.nativedesk;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Phone-side virtual multi-touch trackpad & remote keyboard/IME bridge for a confirmed external desktop. */
public final class TouchpadActivity extends Activity implements DisplayManager.DisplayListener {
    static final String EXTRA_DISPLAY_ID = "display_id";
    private static final String UI = "com.android.systemui";
    private static final String APP = "io.mikudream.nativedesk";
    private static final float[] SPEEDS = {1.0f, 1.6f, 2.3f, 3.2f};
    private static final String PREF_SPEED = "touchpad_speed_idx";

    private static final int MOUSE_MOVE_REL = 0;
    private static final int MOUSE_LEFT_CLICK = 1;
    private static final int MOUSE_RIGHT_CLICK = 2;
    private static final int MOUSE_LEFT_DOWN = 3;
    private static final int MOUSE_LEFT_UP = 4;
    private static final int MOUSE_SCROLL = 5;
    private static final int MOUSE_MOVE_ABS = 7;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();
    private final Object moveLock = new Object();

    private DisplayManager dm;
    private int targetId = Display.INVALID_DISPLAY;
    private int virtW = 1920, virtH = 1080, curX = 960, curY = 540;
    private int speedIdx = 1;
    private float pendingDx, pendingDy;
    private boolean moveInFlight, destroyed, remotePrimaryHeld, dragLocked, imeVisible, useCtrlV, oneHandPortrait;
    private boolean injectDeniedWarned;

    private TextView coordView, warningView, speedBtn, imeToggleBtn, oneHandBtn, dragBtn, pasteModeBtn, handsetBtn, inputFocusBtn;
    private View thumbShelf, imePanel;
    private EditText imeInput;
    private NativeTrackpadView trackpad;
    private HandsetPanelControl handsetControl;
    private boolean inputOnExternal = true;

    private boolean isNight() {
        return ThemePalette.isDark(this);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private boolean ensureOnDisplay0() {
        Display d = getDisplay();
        if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) {
            Intent i = new Intent(this, TouchpadActivity.class)
                    .putExtra(EXTRA_DISPLAY_ID, targetId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle());
            finishAndRemoveTask();
            return true;
        }
        return false;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        targetId = getIntent().getIntExtra(EXTRA_DISPLAY_ID, Display.INVALID_DISPLAY);
        if (ensureOnDisplay0()) return;
        dm = getSystemService(DisplayManager.class);
        SharedPreferences prefs = DockService.dockPreferences(this);
        speedIdx = Math.max(0, Math.min(SPEEDS.length - 1, prefs.getInt(PREF_SPEED, 1)));
        buildUi();
        resolveTargetDisplay();
    }

    @Override protected void onResume() {
        super.onResume();
        if (dm != null) dm.registerDisplayListener(this, main);
        if (handsetControl != null) handsetControl.start();
        resolveTargetDisplay();
    }

    @Override protected void onPause() {
        releaseHeldMouseIfNeeded();
        if (handsetControl != null) handsetControl.stop();
        if (dm != null) dm.unregisterDisplayListener(this);
        super.onPause();
    }

    @Override protected void onStop() {
        releaseHeldMouseIfNeeded();
        super.onStop();
    }

    @Override protected void onDestroy() {
        releaseHeldMouseIfNeeded();
        destroyed = true;
        DockService.hideCursor();
        main.removeCallbacksAndMessages(null);
        ioExec.shutdown();
        super.onDestroy();
    }

    @Override public void onDisplayAdded(int id) { resolveTargetDisplay(); }
    @Override public void onDisplayChanged(int id) { if (id == targetId || targetId <= 0) resolveTargetDisplay(); }
    @Override public void onDisplayRemoved(int id) {
        if (id == targetId) {
            releaseHeldMouseIfNeeded();
            DockService.hideCursor();
            targetId = Display.INVALID_DISPLAY;
            updateHeader();
        }
    }

    private void resolveTargetDisplay() {
        if (dm == null) return;
        Display candidate = targetId > 0 ? dm.getDisplay(targetId) : null;
        if (candidate == null || !candidate.isValid()) {
            Display[] pres = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
            candidate = pres.length > 0 ? pres[0] : null;
        }
        if (candidate == null) {
            targetId = Display.INVALID_DISPLAY;
            updateHeader();
            return;
        }
        final Display d = candidate;
        NativeOutput.confirm(this, d, ok -> {
            if (destroyed || isFinishing()) return;
            if (!Boolean.TRUE.equals(ok)) {
                targetId = Display.INVALID_DISPLAY;
                updateHeader();
                return;
            }
            targetId = d.getDisplayId();
            queryDisplayInfo(targetId);
        });
    }

    private void queryDisplayInfo(int id) {
        if (id <= 0) return;
        Intent req = new Intent(APP + ".QUERY_EXTERNAL_DISPLAY_INFO").setPackage(UI)
                .putExtra("displayId", id).putExtra("issued", SystemClock.elapsedRealtime());
        try {
            sendOrderedBroadcast(req, null, new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent ignored) {
                    if (destroyed || getResultCode() != RESULT_OK) return;
                    Bundle b = getResultExtras(false);
                    if (b == null) return;
                    virtW = Math.max(1, b.getInt("width", virtW));
                    virtH = Math.max(1, b.getInt("height", virtH));
                    curX = b.getInt("cursorX", virtW / 2);
                    curY = b.getInt("cursorY", virtH / 2);
                    updateHeader();
                }
            }, main, RESULT_CANCELED, null, null);
        } catch (RuntimeException ignored) {}
    }

    private void buildUi() {
        boolean dark = isNight();
        int bgColor = dark ? 0xFF0E1116 : 0xFFF4F6FA;
        int cardColor = dark ? 0xFF1A1E26 : 0xFFFFFFFF;
        int strokeColor = dark ? 0x22FFFFFF : 0x18000000;
        int textColor = dark ? 0xFFF8FAFC : 0xFF111827;
        int subColor = dark ? 0xFF94A3B8 : 0xFF64748B;
        int chipColor = dark ? 0xFF252A34 : 0xFFE9EEF5;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bgColor);
        root.setFitsSystemWindows(true);
        root.setPadding(dp(12), dp(8), dp(12), dp(10));

        // 1. Top capsule header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(10), dp(12), dp(10));
        header.setBackground(roundBox(cardColor, strokeColor, 16));

        TextView back = pill("退出", chipColor, textColor, HyperUi.ICON_CHEVRON_LEFT, () -> finish());
        header.addView(back);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(10), 0, dp(8), 0);
        TextView title = new TextView(this);
        title.setText("虚拟触摸板");
        title.setTextColor(textColor);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        title.getPaint().setFakeBoldText(true);
        titleCol.addView(title);

        coordView = new TextView(this);
        coordView.setTextColor(subColor);
        coordView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        coordView.setTypeface(Typeface.MONOSPACE);
        coordView.setSingleLine(true);
        coordView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(coordView);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        inputFocusBtn = pill("外接", chipColor, textColor, 0, this::toggleInputDisplay);
        LinearLayout.LayoutParams ifLp = new LinearLayout.LayoutParams(-2, -2);
        ifLp.rightMargin = dp(6);
        header.addView(inputFocusBtn, ifLp);

        TextView desktopBtn = pill("桌面", chipColor, textColor, HyperUi.ICON_DEX, () -> {
            Display d = targetId > 0 && dm != null ? dm.getDisplay(targetId) : null;
            if (d != null) DesktopActivity.open(this, d);
        });
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-2, -2);
        dLp.rightMargin = dp(6);
        header.addView(desktopBtn, dLp);

        imeToggleBtn = pill("键盘", chipColor, textColor, HyperUi.ICON_KEYBOARD, this::toggleImePanel);
        header.addView(imeToggleBtn);
        root.addView(header);

        // Warning banner if injection fails
        warningView = new TextView(this);
        warningView.setText("外接屏输入被系统拦截，请确认 LSPosed 已在「系统界面」启用并重启。");
        warningView.setTextColor(HyperUi.HYPER_RED);
        warningView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        warningView.setPadding(dp(12), dp(8), dp(12), dp(8));
        warningView.setBackground(roundBox(0x22FF453A, 0x44FF453A, 12));
        warningView.setVisibility(View.GONE);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(-1, -2);
        wLp.topMargin = dp(8);
        root.addView(warningView, wLp);

        // Optional one-hand portrait thumb shelf
        LinearLayout shelf = new LinearLayout(this);
        shelf.setOrientation(LinearLayout.VERTICAL);
        shelf.setGravity(Gravity.CENTER);
        shelf.setPadding(dp(16), dp(16), dp(16), dp(16));
        shelf.setBackground(roundBox(chipColor, strokeColor, 18));
        TextView shelfTitle = new TextView(this);
        shelfTitle.setText("单手拇指热区模式");
        shelfTitle.setTextColor(textColor);
        shelfTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        shelfTitle.getPaint().setFakeBoldText(true);
        shelfTitle.setGravity(Gravity.CENTER);
        shelf.addView(shelfTitle);
        TextView shelfSub = new TextView(this);
        shelfSub.setText("触控板已下移至底部 · 点此恢复全屏大触控板");
        shelfSub.setTextColor(subColor);
        shelfSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        shelfSub.setGravity(Gravity.CENTER);
        shelf.addView(shelfSub);
        shelf.setOnClickListener(v -> toggleOneHand());
        shelf.setVisibility(View.GONE);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, 0, 0.62f);
        sLp.topMargin = dp(8);
        thumbShelf = shelf;
        root.addView(shelf, sLp);

        // 2. Main trackpad canvas
        FrameLayout padBox = new FrameLayout(this);
        trackpad = new NativeTrackpadView(this);
        trackpad.applyThemeColors(cardColor, strokeColor, HyperUi.HYPER_BLUE, dark);
        padBox.addView(trackpad, new FrameLayout.LayoutParams(-1, -1));

        TextView hint = new TextView(this);
        hint.setText("单指移动 · 轻触左键 · 双指轻触右键 · 右侧滑轨/双指滚轮");
        hint.setTextColor(subColor);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        hLp.leftMargin = dp(14); hLp.bottomMargin = dp(10);
        padBox.addView(hint, hLp);

        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        pLp.topMargin = dp(8);
        root.addView(padBox, pLp);

        // 3. Tactile Left / Drag / Right buttons
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bRowLp = new LinearLayout.LayoutParams(-1, -2);
        bRowLp.topMargin = dp(8);

        Button leftBtn = tactileButton("左键点击", cardColor, strokeColor, textColor, () -> {
            if (dragLocked) { dragLocked = false; updateDragBtn(); sendMouseSync(MOUSE_LEFT_UP, 0f, 0f); }
            else sendMouseSync(MOUSE_LEFT_CLICK, 0f, 0f);
        });
        dragBtn = tactileButton("拖拽", cardColor, strokeColor, textColor, this::toggleDragLock);
        Button rightBtn = tactileButton("右键", cardColor, strokeColor, textColor, () -> sendMouseSync(MOUSE_RIGHT_CLICK, 1f, 0f));

        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, dp(46), 1.6f); l1.rightMargin = dp(8);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, dp(46), 1.1f); l2.rightMargin = dp(8);
        LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(0, dp(46), 1.6f);
        btnRow.addView(leftBtn, l1); btnRow.addView(dragBtn, l2); btnRow.addView(rightBtn, l3);
        root.addView(btnRow, bRowLp);

        // 4. Bottom Action Strip
        HorizontalScrollView stripScroll = new HorizontalScrollView(this);
        stripScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);

        addStripItem(strip, pill("返回", chipColor, textColor, HyperUi.ICON_CHEVRON_LEFT, () -> sendKeyAsync(KeyEvent.KEYCODE_BACK, 0)));
        speedBtn = pill(SPEEDS[speedIdx] + "x 速度", chipColor, textColor, 0, () -> {
            speedIdx = (speedIdx + 1) % SPEEDS.length;
            DockService.dockPreferences(this).edit().putInt(PREF_SPEED, speedIdx).apply();
            speedBtn.setText(SPEEDS[speedIdx] + "x 速度");
        });
        addStripItem(strip, speedBtn);
        oneHandBtn = pill("单手", chipColor, textColor, HyperUi.ICON_FULLSCREEN, this::toggleOneHand);
        addStripItem(strip, oneHandBtn);
        handsetBtn = pill("手机黑屏", chipColor, textColor, HyperUi.ICON_MOON, () -> {});
        addStripItem(strip, handsetBtn);
        handsetControl = new HandsetPanelControl(this, handsetBtn, null, -1);
        addStripItem(strip, pill("指针居中", chipColor, textColor, HyperUi.ICON_ZOOM, () ->
                sendMouseSync(MOUSE_MOVE_ABS, virtW * 0.5f, virtH * 0.5f)));

        stripScroll.addView(strip);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = dp(8);
        root.addView(stripScroll, stLp);

        // 5. Collapsible Remote IME & Shortcut Keys Panel
        LinearLayout ime = new LinearLayout(this);
        ime.setOrientation(LinearLayout.VERTICAL);
        ime.setPadding(dp(12), dp(10), dp(12), dp(10));
        ime.setBackground(roundBox(cardColor, strokeColor, 16));
        ime.setVisibility(View.GONE);

        HorizontalScrollView keyScroll = new HorizontalScrollView(this);
        keyScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout keysRow = new LinearLayout(this);
        keysRow.setOrientation(LinearLayout.HORIZONTAL);
        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        Object[][] shortcuts = {
                {"Enter", KeyEvent.KEYCODE_ENTER, 0},
                {"退格", KeyEvent.KEYCODE_DEL, 0},
                {"空格", KeyEvent.KEYCODE_SPACE, 0},
                {"Esc", KeyEvent.KEYCODE_ESCAPE, 0},
                {"Tab", KeyEvent.KEYCODE_TAB, 0},
                {"Ctrl+A", KeyEvent.KEYCODE_A, ctrl},
                {"Ctrl+C", KeyEvent.KEYCODE_C, ctrl},
                {"Ctrl+V", KeyEvent.KEYCODE_V, ctrl},
                {"↑", KeyEvent.KEYCODE_DPAD_UP, 0},
                {"↓", KeyEvent.KEYCODE_DPAD_DOWN, 0},
                {"←", KeyEvent.KEYCODE_DPAD_LEFT, 0},
                {"→", KeyEvent.KEYCODE_DPAD_RIGHT, 0},
                {"Home", KeyEvent.KEYCODE_HOME, 0}
        };
        for (Object[] k : shortcuts) {
            final int kc = (Integer) k[1], meta = (Integer) k[2];
            TextView keyChip = pill((String) k[0], chipColor, textColor, 0, () -> sendKeyAsync(kc, meta));
            addStripItem(keysRow, keyChip);
        }
        keyScroll.addView(keysRow);
        ime.addView(keyScroll);

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams irLp = new LinearLayout.LayoutParams(-1, -2);
        irLp.topMargin = dp(8);

        imeInput = new EditText(this);
        imeInput.setHint("输入中英文直达外接屏…");
        imeInput.setHintTextColor(subColor);
        imeInput.setTextColor(textColor);
        imeInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        imeInput.setSingleLine(true);
        imeInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        imeInput.setBackground(roundBox(chipColor, strokeColor, 10));
        imeInput.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        imeInput.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                commitImeText();
                return true;
            }
            return false;
        });
        inputRow.addView(imeInput, new LinearLayout.LayoutParams(0, -2, 1f));

        pasteModeBtn = pill("PASTE", chipColor, textColor, 0, () -> {
            useCtrlV = !useCtrlV;
            pasteModeBtn.setText(useCtrlV ? "Ctrl+V" : "PASTE");
        });
        LinearLayout.LayoutParams pmLp = new LinearLayout.LayoutParams(-2, -2);
        pmLp.leftMargin = dp(6);
        inputRow.addView(pasteModeBtn, pmLp);

        TextView sendBtn = pill("发送", HyperUi.HYPER_BLUE, Color.WHITE, 0, this::commitImeText);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(-2, -2);
        sbLp.leftMargin = dp(6);
        inputRow.addView(sendBtn, sbLp);

        ime.addView(inputRow, irLp);
        LinearLayout.LayoutParams imeLp = new LinearLayout.LayoutParams(-1, -2);
        imeLp.topMargin = dp(8);
        imePanel = ime;
        root.addView(ime, imeLp);

        setContentView(root);
        updateOneHandVisibility();
        updateHeader();
    }

    private void addStripItem(LinearLayout strip, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(8);
        strip.addView(v, lp);
    }

    private GradientDrawable roundBox(int color, int stroke, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        gd.setStroke(Math.max(1, dp(1)), stroke);
        return gd;
    }

    private TextView pill(String text, int bg, int fg, int iconKind, Runnable onClick) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.getPaint().setFakeBoldText(true);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setPadding(dp(11), dp(7), dp(11), dp(7));
        tv.setBackground(roundBox(bg, 0x18FFFFFF, 12));
        if (iconKind > 0) HyperUi.setStartIcon(tv, iconKind, fg, 13.5f, 4f);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private Button tactileButton(String text, int bg, int stroke, int fg, Runnable onClick) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        b.setAllCaps(false);
        b.setBackground(roundBox(bg, stroke, 14));
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private void updateHeader() {
        if (coordView == null) return;
        if (targetId <= 0) {
            coordView.setText("未检测到已激活的物理扩展桌面");
        } else {
            coordView.setText("Display #" + targetId + " · (" + curX + ", " + curY + ") · " + virtW + "×" + virtH);
        }
    }

    private void toggleInputDisplay() {
        if (targetId <= 0) {
            Toast.makeText(this, "未检测到已激活的物理扩展桌面", Toast.LENGTH_SHORT).show();
            return;
        }
        int nextDisplay = inputOnExternal ? Display.DEFAULT_DISPLAY : targetId;
        SystemBridgeClient.switchInputDisplay(this, targetId, nextDisplay, focused -> {
            if (destroyed || inputFocusBtn == null) return;
            inputOnExternal = focused > 0;
            boolean dark = isNight();
            inputFocusBtn.setText(inputOnExternal ? "外接" : "本机");
            inputFocusBtn.setBackground(roundBox(inputOnExternal ? (dark ? 0xFF252A34 : 0xFFE9EEF5) : HyperUi.HYPER_AMBER,
                    0x18FFFFFF, 12));
            inputFocusBtn.setTextColor(inputOnExternal ? (dark ? 0xFFF8FAFC : 0xFF111827) : Color.WHITE);
            Toast.makeText(this, inputOnExternal ? "输入焦点：外接显示器" : "输入焦点：手机本机", Toast.LENGTH_SHORT).show();
        });
    }

    private void toggleImePanel() {
        imeVisible = !imeVisible;
        imePanel.setVisibility(imeVisible ? View.VISIBLE : View.GONE);
        imeToggleBtn.setBackground(roundBox(imeVisible ? HyperUi.HYPER_BLUE : (isNight() ? 0xFF252A34 : 0xFFE9EEF5), 0x18FFFFFF, 12));
        imeToggleBtn.setTextColor(imeVisible ? Color.WHITE : (isNight() ? 0xFFF8FAFC : 0xFF111827));
        updateOneHandVisibility();
        if (imeVisible) {
            imeInput.requestFocus();
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(imeInput, InputMethodManager.SHOW_IMPLICIT);
        } else {
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
        }
    }

    private void toggleOneHand() {
        oneHandPortrait = !oneHandPortrait;
        updateOneHandVisibility();
    }

    private void updateOneHandVisibility() {
        boolean portrait = getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
        if (thumbShelf != null) thumbShelf.setVisibility(portrait && oneHandPortrait && !imeVisible ? View.VISIBLE : View.GONE);
        if (oneHandBtn != null) oneHandBtn.setVisibility(portrait ? View.VISIBLE : View.GONE);
    }

    private void toggleDragLock() {
        dragLocked = !dragLocked;
        updateDragBtn();
        sendMouseSync(dragLocked ? MOUSE_LEFT_DOWN : MOUSE_LEFT_UP, 0f, 0f);
    }

    private void updateDragBtn() {
        if (dragBtn == null) return;
        boolean dark = isNight();
        dragBtn.setText(dragLocked ? "拖拽锁定" : "拖拽");
        dragBtn.setBackground(roundBox(dragLocked ? HyperUi.HYPER_AMBER : (dark ? 0xFF1A1E26 : 0xFFFFFFFF),
                dragLocked ? HyperUi.HYPER_AMBER : (dark ? 0x22FFFFFF : 0x18000000), 14));
        dragBtn.setTextColor(dragLocked ? Color.WHITE : (dark ? 0xFFF8FAFC : 0xFF111827));
    }

    private void releaseHeldMouseIfNeeded() {
        if (trackpad != null) trackpad.resetTouchGestureState();
        boolean wasHeld = remotePrimaryHeld || dragLocked;
        remotePrimaryHeld = false;
        if (dragLocked) { dragLocked = false; updateDragBtn(); }
        if (wasHeld && targetId > 0) {
            synchronized (moveLock) { pendingDx = 0f; pendingDy = 0f; }
            DockService.updateCursor(targetId, curX, curY, false);
            try { ioExec.execute(() -> dispatchMouseBlocking(targetId, MOUSE_LEFT_UP, 0f, 0f)); }
            catch (RuntimeException ignored) {}
        }
    }

    private void commitImeText() {
        String txt = imeInput.getText() == null ? "" : imeInput.getText().toString();
        if (txt.isEmpty()) {
            sendKeyAsync(KeyEvent.KEYCODE_ENTER, 0);
            return;
        }
        boolean ascii = true;
        for (int i = 0; i < txt.length(); i++) {
            char c = txt.charAt(i);
            if (c < 0x20 || c > 0x7E) { ascii = false; break; }
        }
        if (ascii) {
            sendTextAsync(txt);
        } else {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("nativedesk", txt));
            main.postDelayed(() -> {
                if (useCtrlV) sendKeyAsync(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);
                else sendKeyAsync(KeyEvent.KEYCODE_PASTE, 0);
            }, 40L);
        }
        imeInput.setText("");
    }

    private void sendKeyAsync(int keyCode, int metaState) {
        final int id = targetId;
        if (id <= 0) return;
        ioExec.execute(() -> {
            Intent req = new Intent(APP + ".INJECT_KEY").setPackage(UI)
                    .putExtra("displayId", id).putExtra("issued", SystemClock.elapsedRealtime())
                    .putExtra("keyCode", keyCode).putExtra("metaState", metaState);
            sendOrderedBroadcast(req, null, new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent ignored) {
                    if (!destroyed && getResultCode() != RESULT_OK && "inject_denied".equals(getResultData())) showInjectDenied();
                }
            }, main, RESULT_CANCELED, null, null);
        });
    }

    private void sendTextAsync(String text) {
        final int id = targetId;
        if (id <= 0 || text.isEmpty()) return;
        ioExec.execute(() -> {
            Intent req = new Intent(APP + ".INJECT_TEXT").setPackage(UI)
                    .putExtra("displayId", id).putExtra("issued", SystemClock.elapsedRealtime())
                    .putExtra("text", text);
            sendOrderedBroadcast(req, null, new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent ignored) {
                    if (!destroyed && getResultCode() != RESULT_OK && "inject_denied".equals(getResultData())) showInjectDenied();
                }
            }, main, RESULT_CANCELED, null, null);
        });
    }

    private void showInjectDenied() {
        if (warningView != null) warningView.setVisibility(View.VISIBLE);
        if (!injectDeniedWarned) {
            injectDeniedWarned = true;
            Toast.makeText(this, "外接屏输入被拦截，请检查 LSPosed 作用域", Toast.LENGTH_LONG).show();
        }
    }

    private void sendMouseSync(int type, float a1, float a2) {
        if (destroyed || targetId <= 0 || ioExec.isShutdown()) return;
        if (type == MOUSE_LEFT_DOWN) remotePrimaryHeld = true;
        else if (type == MOUSE_LEFT_UP || type == MOUSE_LEFT_CLICK) remotePrimaryHeld = false;

        if (type == MOUSE_MOVE_REL) {
            boolean launch = false;
            synchronized (moveLock) {
                pendingDx += a1;
                pendingDy += a2;
                if (!moveInFlight) { moveInFlight = true; launch = true; }
            }
            if (!launch) return;
            try {
                ioExec.execute(() -> {
                    try {
                        while (!destroyed && !ioExec.isShutdown()) {
                            float dx, dy;
                            synchronized (moveLock) {
                                dx = pendingDx; dy = pendingDy;
                                pendingDx = 0f; pendingDy = 0f;
                                if (Math.abs(dx) < 0.01f && Math.abs(dy) < 0.01f) { moveInFlight = false; return; }
                            }
                            int id = targetId;
                            if (id > 0) dispatchMouseBlocking(id, MOUSE_MOVE_REL, dx, dy);
                        }
                    } finally {
                        synchronized (moveLock) { moveInFlight = false; }
                    }
                });
            } catch (RuntimeException rejected) {
                synchronized (moveLock) { pendingDx = 0f; pendingDy = 0f; moveInFlight = false; }
            }
            return;
        }
        final int id = targetId;
        try {
            ioExec.execute(() -> { if (!destroyed && id > 0) dispatchMouseBlocking(id, type, a1, a2); });
        } catch (RuntimeException ignored) {}
    }

    private void dispatchMouseBlocking(int id, int type, float a1, float a2) {
        Intent req = new Intent(APP + ".INJECT_MOUSE").setPackage(UI)
                .putExtra("displayId", id).putExtra("issued", SystemClock.elapsedRealtime())
                .putExtra("type", type).putExtra("a1", a1).putExtra("a2", a2);
        CountDownLatch done = new CountDownLatch(1);
        try {
            sendOrderedBroadcast(req, null, new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent ignored) {
                    try {
                        if (destroyed) return;
                        if (getResultCode() != RESULT_OK && "inject_denied".equals(getResultData())) showInjectDenied();
                        Bundle b = getResultExtras(false);
                        if (b == null) return;
                        curX = b.getInt("cursorX", curX);
                        curY = b.getInt("cursorY", curY);
                        virtW = Math.max(1, b.getInt("width", virtW));
                        virtH = Math.max(1, b.getInt("height", virtH));
                        boolean pressing = dragLocked || type == MOUSE_LEFT_DOWN || b.getBoolean("pressing", false);
                        DockService.updateCursor(id, curX, curY, pressing);
                        updateHeader();
                    } finally {
                        done.countDown();
                    }
                }
            }, main, RESULT_CANCELED, null, null);
            done.await(150, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) {}
    }

    /** Multi-touch trackpad canvas ported from ExtBridge TouchpadActivity.kt (ee4eca4). */
    private final class NativeTrackpadView extends View {
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint railPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint railTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final GradientDrawable bg = new GradientDrawable();

        private int mode; // 0=idle, 1=1finger, 2=2finger, 3=drag1finger, 4=rightEdgeScroll
        private long downTime, twoFingerDownTime, lastTapUpTime;
        private boolean twoFingerScrolled;
        private float downX, downY, lastX, lastY, last2X, last2Y, totalMove, scrollAccumV, scrollAccumH;
        private float touchVisX = -1f, touchVisY = -1f;

        NativeTrackpadView(Context ctx) {
            super(ctx);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(dpF(1.8f));
            railTickPaint.setStrokeWidth(dpF(1.2f));
            setBackground(bg);
        }

        private float dpF(float v) { return v * getResources().getDisplayMetrics().density; }

        void applyThemeColors(int surfaceArgb, int strokeArgb, int accentArgb, boolean isDark) {
            bg.setColor(surfaceArgb);
            bg.setCornerRadius(dpF(18f));
            bg.setStroke(Math.max(1, Math.round(dpF(1f))), strokeArgb);
            int rgb = accentArgb & 0x00FFFFFF;
            dotPaint.setColor((isDark ? 0x26000000 : 0x22000000) | rgb);
            ringPaint.setColor(0xBB000000 | rgb);
            railPaint.setColor((isDark ? 0x16000000 : 0x12000000) | rgb);
            railTickPaint.setColor(0x44000000 | rgb);
            invalidate();
        }

        void resetTouchGestureState() {
            mode = 0; touchVisX = -1f; touchVisY = -1f; invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            int railW = Math.round(dpF(26f));
            int step = Math.max(22, Math.round(dpF(28f)));
            for (int y = step; y < h - step / 2; y += step) {
                for (int x = step; x < w - railW - 8; x += step) {
                    canvas.drawCircle(x, y, dpF(1.15f), dotPaint);
                }
            }
            float railLeft = Math.max(0, w - railW);
            canvas.drawRoundRect(railLeft, dpF(12f), w - dpF(4f), h - dpF(12f), dpF(8f), dpF(8f), railPaint);
            for (float ty = dpF(26f); ty < h - dpF(26f); ty += dpF(15f)) {
                canvas.drawLine(railLeft + dpF(6f), ty, w - dpF(10f), ty, railTickPaint);
            }
            if (touchVisX >= 0f && touchVisY >= 0f) canvas.drawCircle(touchVisX, touchVisY, dpF(20f), ringPaint);
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked(), cnt = ev.getPointerCount();
            long now = ev.getEventTime();
            float density = Math.max(1f, getResources().getDisplayMetrics().density);
            float tapSlop = dpF(8f), twoFingerTapSlop = dpF(20f), scrollStepV = dpF(16f), scrollStepH = dpF(20f);
            float accelCap = dpF(18f), distFloor = dpF(0.2f), railW = dpF(26f);

            switch (action) {
                case MotionEvent.ACTION_DOWN -> {
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    downTime = now;
                    downX = ev.getX(); downY = ev.getY();
                    lastX = downX; lastY = downY;
                    totalMove = 0f; scrollAccumV = 0f; scrollAccumH = 0f;
                    touchVisX = downX; touchVisY = downY;
                    if (!dragLocked && (now - lastTapUpTime) < 240L) {
                        sendMouseSync(MOUSE_LEFT_DOWN, 0f, 0f);
                        mode = 3;
                    } else if (downX >= getWidth() - railW && getWidth() > railW * 3f) {
                        mode = 4;
                    } else {
                        mode = 1;
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_POINTER_DOWN -> {
                    if (cnt == 2) {
                        if (mode == 3) sendMouseSync(MOUSE_LEFT_UP, 0f, 0f);
                        mode = 2;
                        twoFingerDownTime = now;
                        twoFingerScrolled = false;
                        last2X = (ev.getX(0) + ev.getX(1)) * 0.5f;
                        last2Y = (ev.getY(0) + ev.getY(1)) * 0.5f;
                        scrollAccumV = 0f; scrollAccumH = 0f; totalMove = 0f;
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE -> {
                    touchVisX = ev.getX(0); touchVisY = ev.getY(0); invalidate();
                    if (mode == 1 || mode == 3) {
                        float dx = ev.getX(0) - lastX, dy = ev.getY(0) - lastY;
                        lastX = ev.getX(0); lastY = ev.getY(0);
                        float dist = (float) Math.hypot(dx, dy);
                        totalMove += dist;
                        if (dist > distFloor) {
                            float padW = Math.max(320f, getWidth() - railW);
                            float portraitGain = Math.max(1.0f, Math.min(2.1f, (virtW / padW) * 0.65f));
                            float dpiNorm = 2.0f / density;
                            float accel = SPEEDS[speedIdx] * dpiNorm * portraitGain * (1.0f + Math.min(dist, accelCap) * (0.045f / density));
                            sendMouseSync(MOUSE_MOVE_REL, dx * accel, dy * accel);
                        }
                    } else if (mode == 4) {
                        float dx = ev.getX(0) - lastX, dy = ev.getY(0) - lastY;
                        lastX = ev.getX(0); lastY = ev.getY(0);
                        totalMove += (float) Math.hypot(dx, dy);
                        scrollAccumV += dy / scrollStepV;
                        if (Math.abs(scrollAccumV) >= 0.25f) {
                            sendMouseSync(MOUSE_SCROLL, 0f, scrollAccumV);
                            scrollAccumV = 0f;
                        }
                    } else if (mode == 2 && cnt >= 2) {
                        float cx = (ev.getX(0) + ev.getX(1)) * 0.5f, cy = (ev.getY(0) + ev.getY(1)) * 0.5f;
                        float dx = cx - last2X, dy = cy - last2Y;
                        last2X = cx; last2Y = cy;
                        totalMove += (float) Math.hypot(dx, dy);
                        scrollAccumV += dy / scrollStepV; scrollAccumH += dx / scrollStepH;
                        if (Math.abs(scrollAccumV) >= 0.30f || Math.abs(scrollAccumH) >= 0.30f) {
                            twoFingerScrolled = true;
                            sendMouseSync(MOUSE_SCROLL, -scrollAccumH, scrollAccumV);
                            scrollAccumV = 0f; scrollAccumH = 0f;
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP -> {
                    if (mode == 2 && !twoFingerScrolled && (now - twoFingerDownTime) < 360L && totalMove < twoFingerTapSlop) {
                        sendMouseSync(MOUSE_RIGHT_CLICK, 1f, 0f);
                        mode = 0;
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP -> {
                    touchVisX = -1f; touchVisY = -1f; invalidate();
                    if (mode == 3) {
                        sendMouseSync(MOUSE_LEFT_UP, 0f, 0f);
                    } else if ((mode == 1 || mode == 4) && (now - downTime) < 270L && totalMove < tapSlop) {
                        if (dragLocked) { dragLocked = false; updateDragBtn(); sendMouseSync(MOUSE_LEFT_UP, 0f, 0f); }
                        else { sendMouseSync(MOUSE_LEFT_CLICK, 0f, 0f); lastTapUpTime = now; }
                    }
                    mode = 0;
                    return true;
                }
                case MotionEvent.ACTION_CANCEL -> {
                    touchVisX = -1f; touchVisY = -1f;
                    if (mode == 3) sendMouseSync(MOUSE_LEFT_UP, 0f, 0f);
                    mode = 0; invalidate();
                    return true;
                }
            }
            return super.onTouchEvent(ev);
        }
    }
}
