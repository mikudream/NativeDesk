package io.mikudream.nativedesk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.icu.text.Transliterator;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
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
import java.util.HashSet;
import java.util.Locale;

/** Dock popup content. Entry loading, search blob and recycled icon cards are adapted from
 * ExtBridge v3.5.6 LauncherActivity (ee4eca4), as in DesktopActivity. No desktop Activity
 * is opened to show the catalog. Host in a bounded, focusable external overlay without
 * FLAG_NOT_FOCUSABLE or FLAG_ALT_FOCUSABLE_IM so both physical keyboards and IMEs work. */
public final class DockAppsPanel extends LinearLayout {
    private final Display expected;
    private final Runnable onClose;
    private final EditText search;
    private final GridView grid;
    private final TextView status;
    private final ArrayList<AppEntry> all = new ArrayList<>(), shown = new ArrayList<>();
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
        setBackgroundColor(HyperUi.FLYOUT_BG);
        setPadding(dp(12), dp(10), dp(12), dp(8));

        LinearLayout bar = new LinearLayout(ctx);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        search = new EditText(ctx);
        search.setSingleLine(true);
        search.setHint("搜索应用 / 拼音首字母 / 包名");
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
        grid.setOnItemClickListener((p, v, i, id) -> launch(i));
        addView(grid, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) { applyFilter(); }
        });
        search.setOnEditorActionListener((v, action, ev) -> {
            if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_SEARCH
                    || action == EditorInfo.IME_ACTION_DONE) { launch(0); return true; }
            return false;
        });
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int key = e.getKeyCode();
        if (search.hasFocus() && (key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) launch(0);
            return true;
        }
        if (key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) {
                if (key == KeyEvent.KEYCODE_ESCAPE && search.length() > 0) search.setText("");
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

    private void launch(int i) {
        if (!onTarget()) { if (isAttachedToWindow()) onClose.run(); return; }
        if (i < 0 || i >= shown.size()) return;
        if (DesktopActivity.launchApp(getContext(), expected, shown.get(i).name)) onClose.run();
        else { status.setText("无法在外屏打开该应用"); status.setVisibility(VISIBLE); }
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

    private static final class AppEntry {
        ComponentName name;
        String label, searchBlob;
        Drawable icon;
    }

    // Static worker never retains the window context/view during slow package manager calls.
    private static final class Load extends Thread {
        private final WeakReference<DockAppsPanel> owner;
        private final Context app;
        Load(DockAppsPanel panel) {
            super("NativeDeskDockApps");
            owner = new WeakReference<>(panel);
            app = panel.getContext().getApplicationContext();
        }
        @Override public void run() {
            ArrayList<AppEntry> loaded = new ArrayList<>();
            String message = null;
            try {
                PackageManager pm = app.getPackageManager();
                Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                ArrayList<ResolveInfo> ris = new ArrayList<>(pm.queryIntentActivities(q, 0));
                ris.sort(new ResolveInfo.DisplayNameComparator(pm));
                Transliterator hanLatin = null;
                try { hanLatin = Transliterator.getInstance("Han-Latin; NFD; [:Nonspacing Mark:] Remove; NFC"); }
                catch (RuntimeException ignored) { /* Label/package matching still works. */ }
                HashSet<ComponentName> seen = new HashSet<>();
                for (ResolveInfo ri : ris) {
                    if (isInterrupted()) return;
                    if (ri.activityInfo == null || !ri.activityInfo.exported) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (app.getPackageName().equals(pkg)) continue;
                    AppEntry e = new AppEntry();
                    e.name = new ComponentName(pkg, ri.activityInfo.name);
                    if (!seen.add(e.name)) continue;
                    try { e.label = String.valueOf(ri.loadLabel(pm)); e.icon = ri.loadIcon(pm); }
                    catch (RuntimeException changed) { continue; }
                    e.searchBlob = buildSearchBlob(e.label, pkg, hanLatin);
                    loaded.add(e);
                }
            } catch (RuntimeException denied) { message = "无法读取应用列表"; }
            if (isInterrupted()) return;
            final String resultMessage = message;
            new Handler(Looper.getMainLooper()).post(() -> {
                DockAppsPanel panel = owner.get();
                if (panel == null || panel.worker != this || !panel.isAttachedToWindow()) return;
                panel.worker = null;
                if (!panel.onTarget()) { panel.onClose.run(); return; }
                panel.catalogMessage = resultMessage;
                panel.all.addAll(loaded);
                panel.applyFilter();
            });
        }
    }

    private static String buildSearchBlob(String label, String pkg, Transliterator hanLatin) {
        StringBuilder sb = new StringBuilder();
        String lbl = label == null ? "" : label.toLowerCase(Locale.ROOT);
        sb.append(lbl).append(' ').append(pkg == null ? "" : pkg.toLowerCase(Locale.ROOT));
        if (hanLatin != null && !lbl.isEmpty()) {
            try {
                String py = hanLatin.transliterate(lbl).toLowerCase(Locale.ROOT);
                sb.append(' ').append(py).append(' ').append(py.replace(" ", ""));
                StringBuilder initials = new StringBuilder();
                for (String tok : py.split("[\\s\\p{Punct}]+")) {
                    if (!tok.isEmpty()) initials.append(tok.charAt(0));
                }
                sb.append(' ').append(initials);
            } catch (RuntimeException ignored) {}
        }
        return sb.toString();
    }

    private void applyFilter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (AppEntry app : all) if (app.searchBlob.contains(q)) shown.add(app);
        status.setText(catalogMessage != null ? catalogMessage : (q.isEmpty() ? "没有可启动的应用" : "未找到匹配的应用"));
        status.setVisibility(shown.isEmpty() || catalogMessage != null ? VISIBLE : GONE);
        adapter.notifyDataSetChanged();
    }

    private int dp(int v) { return HyperUi.dp(getContext(), v); }
    private final class AppAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public AppEntry getItem(int pos) { return shown.get(pos); }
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
            }
            AppEntry e = getItem(pos);
            ((ImageView) card.getChildAt(0)).setImageDrawable(e.icon);
            ((TextView) card.getChildAt(1)).setText(e.label);
            return card;
        }
    }
}
