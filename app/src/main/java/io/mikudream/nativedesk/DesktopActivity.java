package io.mikudream.nativedesk;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.icu.text.Transliterator;
import android.os.Build;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** External-only app drawer. SystemUI/WindowManager retain ownership of navigation and windows. */
public final class DesktopActivity extends Activity implements DisplayManager.DisplayListener {
    private DisplayManager displays;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<App> apps = new ArrayList<>(), shown = new ArrayList<>();
    private EditText search;
    private FrameLayout mRoot;
    private GridView mGrid;
    private ImageView mWallpaperView;
    private TextView mTvEmpty, mBtnClear;
    private int wallpaperGeneration;

    private AppsAdapter adapter;
    private int target = -1;
    private boolean resumed, confirmationPending, needsReload, dockRequested;
    private int ownershipGeneration;
    private int loadGeneration;

    static boolean valid(Context ctx, Display d) {
        return d != null && d.getDisplayId() > Display.DEFAULT_DISPLAY && d.isValid() && NativeOutput.isDesktop(ctx, d);
    }
    /** Open from a foreground activity or from a user-clicked overlay; never retry on display zero. */
    public static boolean open(Context ctx, Display d) {
        if (!valid(ctx, d)) return false;
        try {
            Intent i = new Intent(ctx, DesktopActivity.class).setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_SECONDARY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ctx.startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(d.getDisplayId()).toBundle());
            return true;
        } catch (RuntimeException rejected) { return false; }
    }

    static boolean launchApp(Context ctx, Display d, ComponentName component) {
        if (component == null || !valid(ctx, d)) return false;
        try {
            // Require a current, launchable app entry. No HOME intent, task manipulation, or forced window mode.
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(component.getPackageName());
            boolean available = false;
            for (ResolveInfo r : ctx.getPackageManager().queryIntentActivities(i, 0)) {
                ActivityInfo a = r.activityInfo;
                if (a != null && a.exported && component.getClassName().equals(a.name)) { available = true; break; }
            }
            if (!available || !valid(ctx, d)) return false;
            i.setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(d.getDisplayId()).toBundle());
            DockService.remember(ctx, component);
            return true;
        } catch (RuntimeException rejected) { return false; }
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Display d = getDisplay();
        if (d == null || d.getDisplayId() <= 0 || !d.isValid()) { finish(); return; }
        target = d.getDisplayId();
        displays = getSystemService(DisplayManager.class);
        // onResume requests SystemUI confirmation before rendering anything.
        displays.registerDisplayListener(this, main);
    }
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (search == null || !onTarget()) return super.onKeyDown(keyCode, event);
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && search.length() > 0) {
            clearSearch();
            return true;
        }
        if (search != null && !search.hasFocus()) {
            boolean isSlash = (keyCode == KeyEvent.KEYCODE_SLASH);
            boolean isCtrlF = (keyCode == KeyEvent.KEYCODE_F && event != null && event.isCtrlPressed());
            int ch = event != null ? event.getUnicodeChar() : 0;
            if (isSlash || isCtrlF) {
                search.requestFocus();
                return true;
            }
            if (ch >= 0x20 && !Character.isISOControl(ch) && (ch < 0xE000)) {
                search.requestFocus();
                search.append(String.valueOf((char) ch));
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void buildUi() {
        mRoot = new FrameLayout(this);
        mRoot.setFocusable(true);
        mRoot.setFocusableInTouchMode(true);
        mRoot.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0B1120, 0xFF16213E, 0xFF0F172A}));

        // Layer 1: Original device wallpaper with GPU frosted-glass blur
        mWallpaperView = new ImageView(this);
        mWallpaperView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mWallpaperView.setScaleX(1.08f);
        mWallpaperView.setScaleY(1.08f);
        if (Build.VERSION.SDK_INT >= 31) {
            mWallpaperView.setRenderEffect(RenderEffect.createBlurEffect(28f, 28f, Shader.TileMode.CLAMP));
        }
        mRoot.addView(mWallpaperView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Layer 2: Soft frosted dark scrim so icons & text remain high contrast on bright wallpapers
        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x480A101D, 0x5E0B1120, 0x78070B14}));
        mRoot.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Layer 3: Foreground desktop layout
        LinearLayout mContent = new LinearLayout(this);
        mContent.setOrientation(LinearLayout.VERTICAL);
        mContent.setPadding(dp(26), dp(14), dp(26), dp(62));
        mContent.setFocusable(true);
        mContent.setFocusableInTouchMode(true);

        // Top Bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(4), 0, dp(4), dp(12));

        TextView mTitleView = new TextView(this);
        mTitleView.setText("NativeDesk 桌面");
        mTitleView.setTextColor(Color.WHITE);
        mTitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f);
        mTitleView.getPaint().setFakeBoldText(true);
        mTitleView.setShadowLayer(dpF(4f), 0f, dpF(1.5f), 0xAA000000);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.rightMargin = dp(12);
        top.addView(mTitleView, tLp);

        // Frosted glass Search box container (HyperOS capsule)
        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(12), dp(4), dp(10), dp(4));
        GradientDrawable sbBg = new GradientDrawable();
        sbBg.setColor(0x72161922);
        sbBg.setCornerRadius(dpF(18f));
        sbBg.setStroke(1, 0x38FFFFFF);
        searchBox.setBackground(sbBg);

        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageDrawable(HyperUi.icon(this, HyperUi.ICON_SEARCH, 0xFFCBD5E1, 14f));
        LinearLayout.LayoutParams siLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        siLp.rightMargin = dp(7);
        searchBox.addView(searchIcon, siLp);

        search = new EditText(this);
        search.setHint("搜索应用 / 拼音首字母 / 包名 (回车启动)");
        search.setHintTextColor(0xFFAAB8CC);
        search.setTextColor(Color.WHITE);
        search.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        search.setSingleLine(true);
        search.setBackgroundColor(Color.TRANSPARENT);
        search.setPadding(dp(2), dp(3), dp(6), dp(3));
        search.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                filter();
            }
        });
        search.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_UP)) {
                if (!shown.isEmpty()) {
                    launchApp(shown.get(0));
                }
                return true;
            }
            return false;
        });
        searchBox.addView(search, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mBtnClear = new TextView(this);
        mBtnClear.setText("清空");
        mBtnClear.setTextColor(0xFFCBD5E1);
        mBtnClear.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        mBtnClear.setPadding(dp(8), dp(2), dp(8), dp(2));
        mBtnClear.setVisibility(View.GONE);
        mBtnClear.setOnClickListener(v -> clearSearch());
        searchBox.addView(mBtnClear);

        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sbLp.rightMargin = dp(12);
        top.addView(searchBox, sbLp);

        TextView mBtnWpRefresh = new TextView(this);
        mBtnWpRefresh.setText("选择壁纸");
        mBtnWpRefresh.setTextColor(0xFFE2E8F0);
        mBtnWpRefresh.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        mBtnWpRefresh.setGravity(Gravity.CENTER_VERTICAL);
        mBtnWpRefresh.setPadding(dp(11), dp(5), dp(11), dp(5));
        HyperUi.setStartIcon(mBtnWpRefresh, HyperUi.ICON_WALLPAPER, 0xFFE2E8F0, 13f, 5f);
        GradientDrawable wpBg = new GradientDrawable();
        wpBg.setColor(0x66161922);
        wpBg.setCornerRadius(dpF(16f));
        wpBg.setStroke(1, 0x38FFFFFF);
        mBtnWpRefresh.setBackground(wpBg);
        mBtnWpRefresh.setOnClickListener(v -> chooseWallpaper());
        LinearLayout.LayoutParams wpLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wpLp.rightMargin = dp(10);
        top.addView(mBtnWpRefresh, wpLp);

        TextView mHeaderInfo = new TextView(this);
        mHeaderInfo.setTextColor(0xFFE0F2FE);
        mHeaderInfo.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        mHeaderInfo.setPadding(dp(11), dp(5), dp(11), dp(5));
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setColor(0x55121A2A);
        chipBg.setCornerRadius(dpF(15f));
        chipBg.setStroke(1, 0x3AFFFFFF);
        mHeaderInfo.setBackground(chipBg);
        top.addView(mHeaderInfo);

        mContent.addView(top);

        mTvEmpty = new TextView(this);
        mTvEmpty.setText("未找到匹配的应用，可尝试输入中文、拼音首字母或英文包名");
        mTvEmpty.setTextColor(0xFFE2E8F0);
        mTvEmpty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        mTvEmpty.setShadowLayer(dpF(3f), 0f, dpF(1.2f), 0xCC000000);
        mTvEmpty.setGravity(Gravity.CENTER);
        mTvEmpty.setVisibility(View.GONE);
        mContent.addView(mTvEmpty, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mGrid = new GridView(this);
        mGrid.setColumnWidth(dp(145));
        mGrid.setNumColumns(GridView.AUTO_FIT);
        mGrid.setVerticalSpacing(dp(12));
        mGrid.setHorizontalSpacing(dp(8));
        mGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        mGrid.setSelector(new ColorDrawable(Color.TRANSPARENT));
        mGrid.setClipToPadding(false);
        adapter = new AppsAdapter();
        mGrid.setAdapter(adapter);
        mGrid.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < shown.size()) {
                launchApp(shown.get(position));
            }
        });
        mContent.addView(mGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mRoot.addView(mContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mHeaderInfo.setText("Display #" + target);
        setContentView(mRoot);
        mContent.requestFocus();
        loadWallpaper();
    }
    @Override protected void onResume() {
        super.onResume();
        resumed = true; needsReload = true; dockRequested = false;
        if (mRoot != null) mRoot.setVisibility(View.INVISIBLE);
        checkOwnership();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) maybeShowDock();
    }
    private void maybeShowDock() {
        if (!dockRequested && resumed && !confirmationPending && hasWindowFocus() && mRoot != null
                && mRoot.getVisibility() == View.VISIBLE && onTarget()) {
            dockRequested = true;
            DockService.show(this, target);
        }
    }
    private final Runnable ownershipCheck = this::checkOwnership;
    private void checkOwnership() {
        if (!resumed || isFinishing() || isDestroyed()) return;
        Display d = getDisplay();
        if (target <= 0 || d == null || !d.isValid() || d.getDisplayId() != target) { finish(); return; }
        if (confirmationPending) return;
        if (mRoot != null && !valid(this, d)) mRoot.setVisibility(View.INVISIBLE);
        confirmationPending = true;
        final int generation = ++ownershipGeneration;
        NativeOutput.confirm(this, d, ok -> {
            if (generation != ownershipGeneration || !resumed || isFinishing() || isDestroyed()) return;
            confirmationPending = false;
            if (!Boolean.TRUE.equals(ok) || !onTarget()) { finish(); return; }
            if (mRoot == null) buildUi();
            mRoot.setVisibility(View.VISIBLE);
            if (needsReload) { needsReload = false; reload(); }
            maybeShowDock();
            main.removeCallbacks(ownershipCheck); main.postDelayed(ownershipCheck, 3000);
        });
    }
    @Override protected void onPause() {
        resumed = false; ++ownershipGeneration; confirmationPending = false;
        main.removeCallbacks(ownershipCheck); super.onPause();
    }
    @Override protected void onDestroy() {
        if (displays != null) displays.unregisterDisplayListener(this);
        main.removeCallbacksAndMessages(null); super.onDestroy();
    }
    // Newer Android versions restrict reading the user's live/system wallpaper. Keep the original
    // ExtBridge blurred image + scrim, but source it from a user-selected document or the public
    // built-in wallpaper, without privileged permissions or a remote screenshot service.
    private static final int PICK_WALLPAPER = 120;
    private static final String WALL_URI = "wall_uri";
    private void chooseWallpaper() {
        if (!onTarget()) return;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(pick, PICK_WALLPAPER, ActivityOptions.makeBasic().setLaunchDisplayId(target).toBundle()); }
        catch (RuntimeException unavailable) { Toast.makeText(this, "无法打开图片选择器", Toast.LENGTH_SHORT).show(); }
    }
    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != PICK_WALLPAPER || result != RESULT_OK || data == null || data.getData() == null || !onTarget()) return;
        android.net.Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) return;
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException denied) { Toast.makeText(this, "无法保存此图片的读取权限", Toast.LENGTH_SHORT).show(); return; }
        String prior = getSharedPreferences("desktop", MODE_PRIVATE).getString(WALL_URI, "");
        getSharedPreferences("desktop", MODE_PRIVATE).edit().putString(WALL_URI, uri.toString()).apply();
        if (!prior.isEmpty() && !prior.equals(uri.toString())) try {
            getContentResolver().releasePersistableUriPermission(android.net.Uri.parse(prior), Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {}
        loadWallpaper();
    }
    private void loadWallpaper() {
        final int generation = ++wallpaperGeneration;
        String raw = getSharedPreferences("desktop", MODE_PRIVATE).getString(WALL_URI, "");
        new Thread(() -> {
            Drawable image = null;
            if (!raw.isEmpty()) try {
                android.graphics.ImageDecoder.Source src = android.graphics.ImageDecoder.createSource(getContentResolver(), android.net.Uri.parse(raw));
                android.graphics.Bitmap bitmap = android.graphics.ImageDecoder.decodeBitmap(src, (decoder, info, source) -> {
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                    float scale = Math.min(1f, 1920f / Math.max(w, h));
                    decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
                });
                image = new android.graphics.drawable.BitmapDrawable(getResources(), bitmap);
            } catch (java.io.IOException | RuntimeException ignored) {}
            if (image == null) try {
                image = android.app.WallpaperManager.getInstance(this).getBuiltInDrawable(960, 540, true, .5f, .5f);
            } catch (RuntimeException ignored) { /* Gradient backdrop stays visible. */ }
            final Drawable ready = image;
            main.post(() -> { if (generation == wallpaperGeneration && !isFinishing() && !isDestroyed()) mWallpaperView.setImageDrawable(ready); });
        }, "DesktopWallpaper").start();
    }
    private float dpF(float v) { return v * getResources().getDisplayMetrics().density; }
    private void clearSearch() { search.setText(""); mRoot.requestFocus(); }
    private void launchApp(App app) {
        if (!launchApp(this, getDisplay(), app.name)) Toast.makeText(this, "无法在外屏打开该应用", Toast.LENGTH_SHORT).show();
    }
    private boolean onTarget() {
        Display d = getDisplay(); return target > 0 && d != null && d.getDisplayId() == target && valid(this, d);
    }
    @Override public void onDisplayAdded(int id) {}
    @Override public void onDisplayChanged(int id) { if (id == target) checkOwnership(); }
    @Override public void onDisplayRemoved(int id) { if (id == target) finish(); }

    private void reload() {
        final int generation = ++loadGeneration;
        new Thread(() -> {
            PackageManager pm = getPackageManager();
            List<ResolveInfo> ris = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
            Collections.sort(ris, new ResolveInfo.DisplayNameComparator(pm));
            ArrayList<App> loaded = new ArrayList<>(); HashSet<ComponentName> seen = new HashSet<>();
            Transliterator hanLatin = null;
            try { hanLatin = Transliterator.getInstance("Han-Latin; NFD; [:Nonspacing Mark:] Remove; NFC"); } catch (RuntimeException ignored) {}
            for (ResolveInfo r : ris) {
                ActivityInfo a = r.activityInfo;
                if (a == null || !a.exported || getPackageName().equals(a.packageName)) continue;
                ComponentName name = new ComponentName(a.packageName, a.name);
                if (!seen.add(name)) continue;
                String label = String.valueOf(r.loadLabel(pm));
                loaded.add(new App(name, label, r.loadIcon(pm), buildSearchBlob(label, a.packageName, hanLatin)));
            }
            main.post(() -> {
                if (generation != loadGeneration || isFinishing() || isDestroyed()) return;
                apps.clear(); apps.addAll(loaded); filter();
            });
        }, "NativeDeskApps").start();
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
            } catch (Throwable ignored) {}
        }
        return sb.toString();
    }

    private void filter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT); shown.clear();
        for (App app : apps) if (app.key.contains(q)) shown.add(app);
        mBtnClear.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
        boolean empty = !q.isEmpty() && shown.isEmpty();
        mTvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        mGrid.setVisibility(empty ? View.GONE : View.VISIBLE);
        adapter.notifyDataSetChanged();
    }
    private int dp(int px) { return Math.round(getResources().getDisplayMetrics().density * px); }
    private static final class App {
        final ComponentName name; final String label, key; final Drawable icon;
        App(ComponentName n, String l, Drawable i, String k) { name=n; label=l; icon=i; key=k; }
    }
    private final class AppsAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public App getItem(int i) { return shown.get(i); }
        public long getItemId(int i) { return i; }
        public View getView(int pos, View recycled, ViewGroup parent) {
            LinearLayout card = recycled instanceof LinearLayout ? (LinearLayout)recycled : null;
            if (card == null) {
                card = new LinearLayout(DesktopActivity.this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setGravity(Gravity.CENTER);
                card.setPadding(dp(6), dp(8), dp(6), dp(8));

                GradientDrawable hoverBg = new GradientDrawable();
                hoverBg.setColor(0x36FFFFFF);
                hoverBg.setCornerRadius(dpF(14f));
                StateListDrawable sld = new StateListDrawable();
                sld.addState(new int[]{android.R.attr.state_pressed}, hoverBg);
                sld.addState(new int[]{android.R.attr.state_hovered}, hoverBg);
                sld.addState(new int[]{android.R.attr.state_focused}, hoverBg);
                sld.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
                card.setBackground(sld);

                ImageView iv = new ImageView(DesktopActivity.this);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(54), dp(54));
                ivLp.bottomMargin = dp(6);
                card.addView(iv, ivLp);

                TextView tv = new TextView(DesktopActivity.this);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                tv.setShadowLayer(dpF(4f), 0f, dpF(1.5f), 0xE6000000);
                tv.setGravity(Gravity.CENTER);
                tv.setMaxLines(2);
                tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                card.addView(tv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            }
            App app = getItem(pos);
            ((ImageView)card.getChildAt(0)).setImageDrawable(app.icon);
            ((TextView)card.getChildAt(1)).setText(app.label);
            return card;
        }
    }
}
