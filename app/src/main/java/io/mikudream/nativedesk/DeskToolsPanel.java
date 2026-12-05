package io.mikudream.nativedesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Display;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Locale;
import java.util.UUID;

/** Port of duppjuzo/ExtBridge v3.5.6 (ee4eca4), helper/src/com/extbridge/helper/BridgeService.java:
 * buildMirMemoCard, get/setMirrorMemoText, buildMirPomodoroCard, makeMirrorCard, makeMirPillBtn,
 * and the countdown in refreshMirrorSideViews. The native external popup edits the memo inline;
 * the timer uses a local monotonic deadline instead of ticking in a service. No background alarm.
 */
public final class DeskToolsPanel extends LinearLayout {
    private static final long PERIOD = 25 * 60 * 1000L;
    private static final int TITLE = 0xFFF8FAFC, SUB = 0xFFCBD5E1;
    // If the OS hides BOOT_COUNT, reuse elapsedRealtime only within this process.
    private static final String PROCESS = "process:" + UUID.randomUUID();
    private final SharedPreferences prefs;
    private final Display expected;
    private final boolean compact;
    private final String boot;
    private final TextView countdown, toggle;
    private final Runnable tick = this::renderTimer;

    public DeskToolsPanel(Context externalWindowContext, Runnable onClose) {
        super(externalWindowContext);
        Context ctx = externalWindowContext;
        expected = ctx.getDisplay();
        if (!ctx.isUiContext() || !NativeOutput.isDesktop(ctx, expected))
            throw new IllegalArgumentException("Confirmed external window context required");
        prefs = ctx.getSharedPreferences("desk_tools", Context.MODE_PRIVATE);
        boot = bootIdentity(ctx);
        compact = ctx.getResources().getConfiguration().screenWidthDp < 600;
        setOrientation(VERTICAL);
        setFocusableInTouchMode(true); // Don't open the keyboard until the user chooses the note.
        setBackgroundColor(HyperUi.FLYOUT_BG);
        int p = dp(compact ? 8 : 12);
        setPadding(p, p, p, p);
        LinearLayout bar = new LinearLayout(ctx);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(label("桌面工具", 17, TITLE, true), new LayoutParams(0, -2, 1));
        TextView close = pill("关闭", HyperUi.CHIP_INACTIVE);
        close.setOnClickListener(v -> onClose.run()); // Removal remains safe if confirmation expired.
        bar.addView(close);
        addView(bar);
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout cards = new LinearLayout(ctx);
        cards.setOrientation(VERTICAL);
        scroll.addView(cards);
        addView(scroll, new LayoutParams(-1, -2));
        LayoutParams gap = new LayoutParams(-1, -2);
        gap.topMargin = dp(6);

        LinearLayout memo = card("快捷桌面便签", HyperUi.ICON_MEMO, 0xFF2DD4BF);
        EditText body = new EditText(ctx);
        body.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        body.setGravity(Gravity.TOP | Gravity.START);
        body.setTextSize(compact ? 12f : 13f);
        body.setTextColor(SUB);
        body.setHintTextColor(0xFF94A3B8);
        body.setHint("点击此处编辑便签");
        body.setMinLines(2);
        body.setMaxLines(4);
        body.setPadding(0, dp(4), 0, 0);
        body.setSaveEnabled(false); // SharedPreferences is the sole source of truth (including empty).
        body.setText(prefs.getString("memo", ""));
        body.setFilters(new InputFilter[]{(src, start, end, dest, from, to) ->
                onTarget() ? null : dest.subSequence(from, to), new InputFilter.LengthFilter(8192)});
        body.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                if (onTarget()) prefs.edit().putString("memo", text.toString()).apply();
            }
        });
        memo.addView(body);
        cards.addView(memo, gap);

        LinearLayout focus = card("专注番茄钟", HyperUi.ICON_TIMER, 0xFFF472B6);
        countdown = label("25:00", compact ? 24f : 28f, TITLE, true);
        countdown.setPadding(0, dp(2), 0, dp(4));
        focus.addView(countdown);
        LinearLayout row = new LinearLayout(ctx);
        toggle = pill("开始专注", HyperUi.HYPER_BLUE);
        toggle.setOnClickListener(v -> toggleTimer());
        LayoutParams first = new LayoutParams(0, -2, 1.2f);
        first.rightMargin = dp(5);
        row.addView(toggle, first);
        TextView reset = pill("重置 25m", HyperUi.CHIP_INACTIVE);
        reset.setOnClickListener(v -> {
            if (!onTarget()) return;
            pauseAt(PERIOD);
            renderTimer();
        });
        row.addView(reset, new LayoutParams(0, -2, 1f));
        focus.addView(row);
        cards.addView(focus, new LayoutParams(gap));
    }

    private boolean onTarget() {
        Display actual = getDisplay();
        return isAttachedToWindow() && actual != null && expected.getDisplayId() == actual.getDisplayId()
                && NativeOutput.isDesktop(getContext(), actual);
    }

    private static String bootIdentity(Context ctx) {
        try {
            int b = Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            if (b >= 0) return "boot:" + b;
        } catch (RuntimeException unavailable) { /* No permission request. */ }
        return PROCESS;
    }

    // Running sessions expire on reboot; paused sessions keep their exact remainder. Wall-clock
    // adjustments have no effect. Derive expiry even if the popup was closed for the whole period.
    private long remaining(long now, long deadline) {
        if (deadline > 0) {
            if (!boot.equals(prefs.getString("boot", "")) || deadline <= now || deadline - now > PERIOD) return 0;
            return deadline - now;
        }
        return Math.max(0, Math.min(PERIOD, prefs.getLong("paused", PERIOD)));
    }

    private void pauseAt(long left) {
        prefs.edit().remove("deadline").remove("boot").putLong("paused", left).apply();
    }

    private void toggleTimer() {
        if (!onTarget()) return;
        long now = SystemClock.elapsedRealtime(), deadline = prefs.getLong("deadline", 0);
        long left = remaining(now, deadline);
        if (deadline > 0 && left > 0) pauseAt(left);
        else prefs.edit().putLong("deadline", now + (left > 0 ? left : PERIOD)).putString("boot", boot).apply();
        renderTimer();
    }

    private void renderTimer() {
        removeCallbacks(tick);
        if (!isAttachedToWindow()) return;
        if (!onTarget()) { postDelayed(tick, 1000); return; } // Wait for host reconfirmation.
        long deadline = prefs.getLong("deadline", 0), left = remaining(SystemClock.elapsedRealtime(), deadline);
        long seconds = (left + 999) / 1000;
        countdown.setText(String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60));
        boolean running = deadline > 0 && left > 0;
        toggle.setText(running ? "暂停" : "开始专注");
        if (running) postDelayed(tick, (left - 1) % 1000 + 1);
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); renderTimer(); }
    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick); // Never clear the note or pause/reset the timer on removal.
        super.onDetachedFromWindow();
    }

    private int dp(float value) { return HyperUi.dp(getContext(), value); }
    private TextView label(String text, float sp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(text); t.setTextSize(sp); t.setTextColor(color); t.getPaint().setFakeBoldText(bold);
        return t;
    }
    private GradientDrawable background(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color); bg.setCornerRadius(dp(radius)); bg.setStroke(1, HyperUi.FLYOUT_STROKE);
        return bg;
    }
    private LinearLayout card(String title, int icon, int tint) {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(VERTICAL);
        card.setBackground(background(HyperUi.TILE_INACTIVE, compact ? 11 : 14));
        int h = dp(compact ? 9 : 13), v = dp(compact ? 8 : 11);
        card.setPadding(h, v, h, v);
        TextView hdr = label(title, compact ? 12f : 13.5f, tint, true);
        HyperUi.setStartIcon(hdr, icon, tint, 13f, 5f);
        card.addView(hdr);
        return card;
    }
    private TextView pill(String text, int color) {
        TextView btn = label(text, compact ? 11.5f : 12.5f, TITLE, true);
        btn.setGravity(Gravity.CENTER); btn.setSingleLine(true); btn.setFocusable(true);
        btn.setBackground(background(color, 8));
        int h = dp(compact ? 7 : 10), v = dp(compact ? 4 : 6);
        btn.setPadding(h, v, h, v); btn.setMinHeight(dp(compact ? 36 : 44));
        return btn;
    }
}
