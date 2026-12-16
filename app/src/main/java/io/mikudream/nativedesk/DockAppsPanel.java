package io.mikudream.nativedesk;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Dock popup app catalog with shared search, window mode badges, and inline mode options. */
public final class DockAppsPanel extends LinearLayout {
    private final Display expected;
    private final Runnable onClose;
    private final EditText search;
    private final GridView grid;
    private final TextView status;
    private final LinearLayout inlineMenu;
    private final ArrayList<AppSearchHelper.AppEntry> all = new ArrayList<>(), shown = new ArrayList<>();
    private final AppAdapter adapter = new AppAdapter();
    private Load worker;
    private String catalogMessage;

    public DockAppsPanel(Context externalWindowContext, Display display, Runnable onClose) {
        super(externalWindowContext);
        Context ctx = externalWindowContext;
        if (!ctx.isUiContext() || !DesktopActivity.valid(ctx, display) || ctx.getDisplay() == null
                || ctx.getDisplay().getDisplayId() != display.getDisplayId())
            throw new IllegalArgumentException("Confirmed external window context required");
        expected = display;
        this.onClose = java.util.Objects.requireNonNull(onClose);
        setOrientation(VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(HyperUi.FLYOUT_BG);
        bg.setCornerRadius(dp(20));
        bg.setStroke(1, HyperUi.FLYOUT_STROKE);
        setBackground(bg);
        setPadding(dp(12), dp(10), dp(12), dp(8));

        LinearLayout bar = new LinearLayout(ctx);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        search = new EditText(ctx);
        search.setSingleLine(true);
        search.setHint("搜索应用 / 拼音首字母 / 包名 (长按改窗口规则)");
        search.setHintTextColor(0xFFAAB8CC);
        search.setTextColor(Color.WHITE);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        search.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        HyperUi.setStartIcon(search, HyperUi.ICON_SEARCH, 0xFFCBD5E1, 14f, 6f);
        bar.addView(search, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView close = new TextView(ctx);
        close.setText("关闭");
        close.setTextColor(Color.WHITE);
        close.setPadding(dp(12), dp(8), dp(8), dp(8));
        close.setFocusable(true);
        close.setOnClickListener(v -> this.onClose.run());
        bar.addView(close);
        addView(bar);

        inlineMenu = new LinearLayout(ctx);
        inlineMenu.setOrientation(VERTICAL);
        inlineMenu.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable menuBg = new GradientDrawable();
        menuBg.setColor(0xFF232732);
        menuBg.setCornerRadius(dp(14));
        menuBg.setStroke(1, 0x33FFFFFF);
        inlineMenu.setBackground(menuBg);
        inlineMenu.setVisibility(GONE);
        LayoutParams imLp = new LayoutParams(-1, -2);
        imLp.topMargin = dp(6);
        addView(inlineMenu, imLp);

        status = new TextView(ctx);
        status.setTextColor(0xFFE2E8F0);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(8), 0, dp(8));
        addView(status);

        grid = new GridView(ctx);
        grid.setColumnWidth(dp(102));
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setVerticalSpacing(dp(6));
        grid.setHorizontalSpacing(dp(4));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, i, id) -> launch(i, -1));
        grid.setOnItemLongClickListener((p, v, i, id) -> {
            if (i >= 0 && i < shown.size()) { showInlineOptions(shown.get(i)); return true; }
            return false;
        });
        addView(grid, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) { applyFilter(); }
        });
        search.setOnEditorActionListener((v, action, ev) -> {
            if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_SEARCH
                    || action == EditorInfo.IME_ACTION_DONE) { launch(0, -1); return true; }
            return false;
        });
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int key = e.getKeyCode();
        if (search.hasFocus() && (key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) launch(0, -1);
            return true;
        }
        if (key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) {
                if (inlineMenu.getVisibility() == VISIBLE) inlineMenu.setVisibility(GONE);
                else if (key == KeyEvent.KEYCODE_ESCAPE && search.length() > 0) search.setText("");
                else onClose.run();
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && !search.hasFocus()) {
            if (key == KeyEvent.KEYCODE_SLASH || (key == KeyEvent.KEYCODE_F && e.isCtrlPressed())) {
                search.requestFocus(); return true;
            }
            int ch = e.getUnicodeChar();
            if (!e.isCtrlPressed() && !e.isAltPressed() && !e.isMetaPressed() && ch >= 0x20
                    && !Character.isISOControl(ch) && Character.isValidCodePoint(ch)) {
                search.requestFocus(); search.append(new String(Character.toChars(ch))); return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private boolean onTarget() {
        Display actual = getDisplay();
        return isAttachedToWindow() && expected.isValid() && actual != null
                && actual.getDisplayId() == expected.getDisplayId() && DesktopActivity.valid(getContext(), actual);
    }

    private void launch(int i, int overrideMode) {
        if (!onTarget()) { if (isAttachedToWindow()) onClose.run(); return; }
        if (i < 0 || i >= shown.size()) return;
        launchEntry(shown.get(i), overrideMode);
    }

    private void launchEntry(AppSearchHelper.AppEntry entry, int overrideMode) {
        if (!onTarget() || entry == null) return;
        if (DesktopActivity.launchApp(getContext(), expected, entry.component, overrideMode)) onClose.run();
        else { status.setText("无法在外屏打开该应用"); status.setVisibility(VISIBLE); }
    }

    private void showInlineOptions(AppSearchHelper.AppEntry e) {
        if (!onTarget() || e == null) return;
        inlineMenu.removeAllViews();
        inlineMenu.setVisibility(VISIBLE);
        int cur = AppModeStore.getMode(getContext(), e.pkg);

        LinearLayout hdr = new LinearLayout(getContext());
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(getContext());
        title.setText(e.label + " · " + AppModeStore.label(cur));
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        title.getPaint().setFakeBoldText(true);
        hdr.addView(title, new LayoutParams(0, -2, 1f));
        TextView hide = inlineChip("收起", 0x33FFFFFF, () -> inlineMenu.setVisibility(GONE));
        hdr.addView(hide);
        inlineMenu.addView(hdr);

        LinearLayout launchRow = new LinearLayout(getContext());
        LayoutParams lrLp = new LayoutParams(-1, -2); lrLp.topMargin = dp(6);
        launchRow.addView(inlineChip("横屏全屏", HyperUi.HYPER_BLUE, () -> launchEntry(e, AppModeStore.MODE_LAND_FULL)), chipLp());
        launchRow.addView(inlineChip("竖屏兼容", 0xFFD97706, () -> launchEntry(e, AppModeStore.MODE_PORT_COMPAT)), chipLp());
        launchRow.addView(inlineChip("自由小窗", 0xFF7C3AED, () -> launchEntry(e, AppModeStore.MODE_FREEFORM)), lastChipLp());
        inlineMenu.addView(launchRow, lrLp);

        LinearLayout splitRow = new LinearLayout(getContext());
        LayoutParams srLp = new LayoutParams(-1, -2); srLp.topMargin = dp(6);
        splitRow.addView(inlineChip("设为左/上分屏", 0xFF0F766E, () -> {
            DockService.assignSplitFromUi(getContext(), 0, e.component);
            onClose.run();
        }), chipLp());
        splitRow.addView(inlineChip("设为右/下分屏", 0xFF0369A1, () -> {
            DockService.assignSplitFromUi(getContext(), 1, e.component);
            onClose.run();
        }), lastChipLp());
        inlineMenu.addView(splitRow, srLp);

        LinearLayout ruleRow = new LinearLayout(getContext());
        LayoutParams rrLp = new LayoutParams(-1, -2); rrLp.topMargin = dp(6);
        ruleRow.addView(inlineChip("默认", cur == AppModeStore.MODE_DEFAULT ? HyperUi.HYPER_BLUE : HyperUi.CHIP_INACTIVE, () -> saveRule(e, AppModeStore.MODE_DEFAULT)), chipLp());
        ruleRow.addView(inlineChip("全屏", cur == AppModeStore.MODE_LAND_FULL ? HyperUi.HYPER_BLUE : HyperUi.CHIP_INACTIVE, () -> saveRule(e, AppModeStore.MODE_LAND_FULL)), chipLp());
        ruleRow.addView(inlineChip("竖屏", cur == AppModeStore.MODE_PORT_COMPAT ? 0xFFD97706 : HyperUi.CHIP_INACTIVE, () -> saveRule(e, AppModeStore.MODE_PORT_COMPAT)), chipLp());
        ruleRow.addView(inlineChip("小窗", cur == AppModeStore.MODE_FREEFORM ? 0xFF7C3AED : HyperUi.CHIP_INACTIVE, () -> saveRule(e, AppModeStore.MODE_FREEFORM)), lastChipLp());
        inlineMenu.addView(ruleRow, rrLp);
    }

    private void saveRule(AppSearchHelper.AppEntry e, int mode) {
        AppModeStore.setMode(getContext(), e.pkg, mode);
        adapter.notifyDataSetChanged();
        showInlineOptions(e);
    }

    private LayoutParams chipLp() {
        LayoutParams lp = new LayoutParams(0, -2, 1f);
        lp.rightMargin = dp(6);
        return lp;
    }

    private LayoutParams lastChipLp() {
        return new LayoutParams(0, -2, 1f);
    }

    private TextView inlineChip(String text, int bgColor, Runnable onClick) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(6), dp(8), dp(6));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bgColor);
        gd.setCornerRadius(dp(9));
        tv.setBackground(gd);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        catalogMessage = "正在加载应用…";
        applyFilter();
        search.requestFocus();
        worker = new Load(this);
        worker.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (worker != null) { worker.interrupt(); worker = null; }
        all.clear(); shown.clear(); adapter.notifyDataSetChanged();
        super.onDetachedFromWindow();
    }

    private static final class Load extends Thread {
        private final WeakReference<DockAppsPanel> owner;
        private final Context app;
        Load(DockAppsPanel panel) {
            super("NativeDeskDockApps");
            owner = new WeakReference<>(panel);
            app = panel.getContext().getApplicationContext();
        }
        @Override public void run() {
            List<AppSearchHelper.AppEntry> loaded = null;
            String message = null;
            try { loaded = AppSearchHelper.loadLauncherApps(app); }
            catch (RuntimeException denied) { message = "无法读取应用列表"; }
            if (isInterrupted()) return;
            final List<AppSearchHelper.AppEntry> ready = loaded;
            final String resultMessage = message;
            new Handler(Looper.getMainLooper()).post(() -> {
                DockAppsPanel panel = owner.get();
                if (panel == null || panel.worker != this || !panel.isAttachedToWindow()) return;
                panel.worker = null;
                if (!panel.onTarget()) { panel.onClose.run(); return; }
                panel.catalogMessage = resultMessage;
                if (ready != null) panel.all.addAll(ready);
                panel.applyFilter();
            });
        }
    }

    private void applyFilter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (AppSearchHelper.AppEntry app : all) if (app.searchBlob.contains(q)) shown.add(app);
        status.setText(catalogMessage != null ? catalogMessage : (q.isEmpty() ? "没有可启动的应用" : "未找到匹配的应用"));
        status.setVisibility(shown.isEmpty() || catalogMessage != null ? VISIBLE : GONE);
        adapter.notifyDataSetChanged();
    }

    private int dp(int v) { return HyperUi.dp(getContext(), v); }
    private final class AppAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public AppSearchHelper.AppEntry getItem(int pos) { return shown.get(pos); }
        public long getItemId(int pos) { return pos; }
        public View getView(int pos, View recycled, ViewGroup parent) {
            LinearLayout card = recycled instanceof LinearLayout ? (LinearLayout) recycled : null;
            if (card == null) {
                card = new LinearLayout(getContext());
                card.setOrientation(VERTICAL);
                card.setGravity(Gravity.CENTER);
                card.setPadding(dp(6), dp(8), dp(6), dp(8));
                GradientDrawable hoverBg = new GradientDrawable();
                hoverBg.setColor(0x36FFFFFF);
                hoverBg.setCornerRadius(dp(14));
                StateListDrawable sld = new StateListDrawable();
                sld.addState(new int[]{android.R.attr.state_pressed}, hoverBg);
                sld.addState(new int[]{android.R.attr.state_hovered}, hoverBg);
                sld.addState(new int[]{android.R.attr.state_selected}, hoverBg);
                sld.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
                card.setBackground(sld);
                ImageView iv = new ImageView(getContext());
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LayoutParams ivLp = new LayoutParams(dp(44), dp(44));
                ivLp.bottomMargin = dp(6);
                card.addView(iv, ivLp);
                TextView tv = new TextView(getContext());
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                tv.setGravity(Gravity.CENTER);
                tv.setMaxLines(2);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(tv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
                TextView badge = new TextView(getContext());
                badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9f);
                badge.setPadding(dp(5), dp(1), dp(5), dp(1));
                badge.setGravity(Gravity.CENTER);
                LayoutParams bLp = new LayoutParams(-2, -2);
                bLp.topMargin = dp(2);
                card.addView(badge, bLp);
            }
            AppSearchHelper.AppEntry e = getItem(pos);
            ((ImageView) card.getChildAt(0)).setImageDrawable(e.icon);
            ((TextView) card.getChildAt(1)).setText(e.label);
            TextView badge = (TextView) card.getChildAt(2);
            int mode = AppModeStore.getMode(getContext(), e.pkg);
            if (mode > 0) {
                badge.setVisibility(VISIBLE);
                badge.setText(AppModeStore.badge(mode));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(mode == AppModeStore.MODE_LAND_FULL ? 0xCC0284C7
                        : (mode == AppModeStore.MODE_PORT_COMPAT ? 0xCCD97706 : 0xCC7C3AED));
                bg.setCornerRadius(dp(5));
                badge.setBackground(bg);
                badge.setTextColor(Color.WHITE);
            } else {
                badge.setVisibility(GONE);
            }
            card.setOnClickListener(v -> launchEntry(e, -1));
            card.setOnLongClickListener(v -> { showInlineOptions(e); return true; });
            card.setOnContextClickListener(v -> { showInlineOptions(e); return true; });
            return card;
        }
    }
}
