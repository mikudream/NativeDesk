package io.mikudream.nativedesk;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.icu.text.Transliterator;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;

/** Frontend rebased from ExtBridge ee4eca4b793311d1f41e10fb0c38b0ba3155e369, helper/src/com/extbridge/helper/LauncherActivity.java. */
public final class DesktopActivity extends Activity implements DisplayManager.DisplayListener {
    private static class AppEntry {
        String label;
        String pkg;
        String cls;
        String searchBlob;
        Drawable icon;
    }

    private final List<AppEntry> mAllApps = new ArrayList<>();
    private final List<AppEntry> mApps = new ArrayList<>();
    private FrameLayout mRoot;
    private ImageView mWallpaperView;
    private LinearLayout mContent;
    private EditText mSearchInput;
    private TextView mBtnClear;
    private TextView mTvEmpty;
    private GridView mGrid;
    private TextView mTitleView;
    private TextView mBtnWpRefresh;
    private HandsetPanelControl panel;
    private TextView mHeaderInfo;
    private AppAdapter mAdapter;
    private String mQuery = "";
    private int mAppliedDensityDpi = 0;
    private boolean mCompactWindow = false;
    private int mLastLayoutW = 0;
    private int mLastLayoutH = 0;
    private boolean mWasStopped = false;
    private DisplayManager displays;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int wallpaperGeneration;
    private int target = -1;
    private boolean resumed, confirmationPending, needsReload, dockRequested;
    private int ownershipGeneration;
    private int loadGeneration;

    private String pendingQuery = "";
    private android.net.Uri pendingWallpaper;

    static boolean valid(Context ctx, Display d) {
        return NativeDesktopBackend.isActive(ctx, d);
    }

    public static boolean open(Context ctx, Display d) {
        return NativeDesktopBackend.openHome(ctx, d);
    }

    static boolean launchApp(Context ctx, Display d, ComponentName component) {
        return NativeDesktopBackend.launchApp(ctx, d, component);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private float dpF(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Display d = getDisplay();
        if (d == null || d.getDisplayId() <= 0 || !d.isValid()) { finish(); return; }
        target = d.getDisplayId();
        displays = getSystemService(DisplayManager.class);
        // onResume requests SystemUI confirmation before rendering anything.
        displays.registerDisplayListener(this, main);
        mAppliedDensityDpi = getResources().getConfiguration().densityDpi;
        if (saved != null) pendingQuery = saved.getString("desktopQuery", "");
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                        this::handleDesktopBack);
            } catch (Throwable ignored) {}
        }
    }

    private void handleDesktopBack() {
        if (mQuery != null && !mQuery.isEmpty()) {
            clearSearch();
            return;
        }
        if (mSearchInput != null && mSearchInput.hasFocus()) {
            mSearchInput.clearFocus();
            if (mRoot != null) mRoot.requestFocus();
        }
        // Stay on secondary HOME when Back has no remaining search state to clear.
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("desktopQuery", mSearchInput == null ? pendingQuery : mSearchInput.getText().toString());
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
            if (mRoot == null) {
                buildUi();
                mSearchInput.setText(pendingQuery);
                pendingQuery = "";
            }
            mRoot.setVisibility(View.VISIBLE);
            if (panel != null) panel.start();
            if (pendingWallpaper != null) {
                saveWallpaper(pendingWallpaper);
                pendingWallpaper = null;
                needsReload = true;
            }
            if (needsReload) {
                needsReload = false;
                showResumedContent();
                loadAppsAsync();
                loadWallpaper();
            }
            maybeShowDock();
            main.removeCallbacks(ownershipCheck); main.postDelayed(ownershipCheck, 3000);
        });
    }
    @Override protected void onPause() {
        if (panel != null) panel.stop();
        resumed = false; ++ownershipGeneration; confirmationPending = false;
        main.removeCallbacks(ownershipCheck); super.onPause();
    }
    @Override protected void onDestroy() {
        if (displays != null) displays.unregisterDisplayListener(this);
        main.removeCallbacksAndMessages(null); super.onDestroy();
    }

    private void showResumedContent() {
        if (mWasStopped && mContent != null) {
            mWasStopped = false;
            mContent.animate().cancel();
            mContent.setScaleX(0.965f);
            mContent.setScaleY(0.965f);
            mContent.setAlpha(0.84f);
            mContent.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(220L)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f))
                    .start();
        }
        adjustColumns();
        refreshHeader();
    }

    @Override
    protected void onStop() {
        mWasStopped = true;
        if (mContent != null) mContent.animate().cancel();
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        checkOwnership();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (newConfig != null && newConfig.densityDpi != 0 && newConfig.densityDpi != mAppliedDensityDpi) {
            recreate();
            return;
        }
        adjustColumns();
        refreshHeader();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (mSearchInput == null || !onTarget()) return super.onKeyDown(keyCode, event);
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && !mQuery.isEmpty()) {
            clearSearch();
            return true;
        }
        if (mSearchInput != null && !mSearchInput.hasFocus()) {
            boolean isSlash = (keyCode == KeyEvent.KEYCODE_SLASH);
            boolean isCtrlF = (keyCode == KeyEvent.KEYCODE_F && event != null && event.isCtrlPressed());
            int ch = event != null ? event.getUnicodeChar() : 0;
            if (isSlash || isCtrlF) {
                mSearchInput.requestFocus();
                return true;
            }
            if (ch >= 0x20 && !Character.isISOControl(ch) && (ch < 0xE000)) {
                mSearchInput.requestFocus();
                mSearchInput.append(String.valueOf((char) ch));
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
        mContent = new LinearLayout(this);
        mContent.setOrientation(LinearLayout.VERTICAL);
        mContent.setPadding(dp(26), dp(14), dp(26), dp(62));
        mContent.setFocusable(true);
        mContent.setFocusableInTouchMode(true);

        // Top Bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(4), 0, dp(4), dp(12));

        mTitleView = new TextView(this);
        mTitleView.setText("NativeDesk 扩展桌面");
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

        mSearchInput = new EditText(this);
        mSearchInput.setHint("搜索应用 / 拼音首字母 / 包名 (回车启动)");
        mSearchInput.setHintTextColor(0xFFAAB8CC);
        mSearchInput.setTextColor(Color.WHITE);
        mSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        mSearchInput.setSingleLine(true);
        mSearchInput.setBackgroundColor(Color.TRANSPARENT);
        mSearchInput.setPadding(dp(2), dp(3), dp(6), dp(3));
        mSearchInput.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        mSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                applyFilter(s == null ? "" : s.toString());
            }
        });
        mSearchInput.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_UP)) {
                if (!mApps.isEmpty()) {
                    launchApp(mApps.get(0));
                }
                return true;
            }
            return false;
        });
        searchBox.addView(mSearchInput, new LinearLayout.LayoutParams(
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

        mBtnWpRefresh = new TextView(this);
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

        mHeaderInfo = new TextView(this);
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

        // Keep the panel action in its own row; compact mode hides only optional header chips.
        LinearLayout panelRow = new LinearLayout(this);
        panelRow.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.Button panelButton = new android.widget.Button(this);
        panelButton.setTextSize(12);
        panelRow.addView(panelButton);
        TextView panelStatus = new TextView(this);
        panelStatus.setTextColor(0xFFE2E8F0);
        panelStatus.setTextSize(11);
        panelStatus.setPadding(dp(8), 0, 0, 0);
        panelRow.addView(panelStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        panelButton.setTooltipText("系统自动锁屏仍然生效；点亮手机屏幕不会解锁。");
        mContent.addView(panelRow);
        panel = new HandsetPanelControl(this, panelButton, panelStatus, target);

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
        mGrid.setVerticalSpacing(dp(12));
        mGrid.setHorizontalSpacing(dp(8));
        mGrid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        mGrid.setSelector(new ColorDrawable(Color.TRANSPARENT));
        mGrid.setClipToPadding(false);
        mAdapter = new AppAdapter();
        mGrid.setAdapter(mAdapter);
        mGrid.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < mApps.size()) {
                launchApp(mApps.get(position));
            }
        });
        mContent.addView(mGrid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mRoot.addView(mContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mRoot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            int w = r - l;
            int h = b - t;
            if (Math.abs(w - mLastLayoutW) > 6 || Math.abs(h - mLastLayoutH) > 6) {
                mLastLayoutW = w;
                mLastLayoutH = h;
                mRoot.post(() -> {
                    adjustColumns();
                    refreshHeader();
                });
            }
        });
        setContentView(mRoot);
        mContent.requestFocus();
        adjustColumns();
        refreshHeader();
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
        if (req != PICK_WALLPAPER || result != RESULT_OK || data == null || data.getData() == null) return;
        if (!"content".equals(data.getData().getScheme())) return;
        // The picker may outlive the display lease. Don't discard the selection or persist its
        // permission until the returning Activity is confirmed on its original display.
        pendingWallpaper = data.getData();
        checkOwnership();
    }

    private void saveWallpaper(android.net.Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException denied) { Toast.makeText(this, "无法保存此图片的读取权限", Toast.LENGTH_SHORT).show(); return; }
        String prior = getSharedPreferences("desktop", MODE_PRIVATE).getString(WALL_URI, "");
        getSharedPreferences("desktop", MODE_PRIVATE).edit().putString(WALL_URI, uri.toString()).apply();
        if (!prior.isEmpty() && !prior.equals(uri.toString())) try {
            getContentResolver().releasePersistableUriPermission(android.net.Uri.parse(prior), Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {}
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

    private void clearSearch() {
        if (mSearchInput != null) mSearchInput.setText("");
        if (mRoot != null) mRoot.requestFocus();
    }

    private void applyFilter(String raw) {
        mQuery = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (mBtnClear != null) {
            mBtnClear.setVisibility(mQuery.isEmpty() ? View.GONE : View.VISIBLE);
        }
        mApps.clear();
        if (mQuery.isEmpty()) {
            mApps.addAll(mAllApps);
        } else {
            for (AppEntry e : mAllApps) {
                if (e.searchBlob.contains(mQuery)) {
                    mApps.add(e);
                }
            }
        }
        boolean empty = !mQuery.isEmpty() && mApps.isEmpty();
        if (mTvEmpty != null) mTvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (mGrid != null) mGrid.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (mAdapter != null) mAdapter.notifyDataSetChanged();
    }

    private void adjustColumns() {
        if (mGrid == null) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int winW = (mRoot != null && mRoot.getWidth() > 0) ? mRoot.getWidth() : dm.widthPixels;

        boolean compact = winW < 660 * dm.density || isInMultiWindowMode();
        float density = Math.max(0.5f, dm.density);
        float dpW = winW / density - (compact ? 24f : 52f);
        int cols = compact
                ? Math.max(3, Math.min(8, Math.round(dpW / 108f)))
                : Math.max(5, Math.min(14, Math.round(dpW / 165f)));
        mGrid.setNumColumns(cols);
        if (compact != mCompactWindow) {
            mCompactWindow = compact;
            if (mContent != null) {
                mContent.setPadding(
                        dp(compact ? 12 : 26), dp(compact ? 10 : 14),
                        dp(compact ? 12 : 26), dp(compact ? 60 : 62));
            }
            mGrid.setVerticalSpacing(dp(compact ? 8 : 12));
            mGrid.setHorizontalSpacing(dp(compact ? 5 : 8));
            if (mAdapter != null) mAdapter.notifyDataSetChanged();
        }
    }

    private void refreshHeader() {
        if (mHeaderInfo == null) return;
        boolean compact = mCompactWindow;
        if (mTitleView != null) {
            mTitleView.setText(compact ? "NativeDesk" : "NativeDesk 扩展桌面");
            mTitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, compact ? 13f : 15f);
        }
        if (mBtnWpRefresh != null) mBtnWpRefresh.setVisibility(compact ? View.GONE : View.VISIBLE);
        if (mHeaderInfo != null) mHeaderInfo.setVisibility(compact ? View.GONE : View.VISIBLE);
        if (mSearchInput != null) {
            mSearchInput.setHint(compact ? "搜索应用..." : "搜索应用名 / 拼音首字母 / 包名 (回车打开)");
        }
        Display display = getDisplay();
        if (display != null) {
            Display.Mode mode = display.getMode();
            mHeaderInfo.setText(mode.getPhysicalWidth() + "×" + mode.getPhysicalHeight() + " · "
                    + getResources().getConfiguration().densityDpi + "dpi · " + Math.round(display.getRefreshRate()) + "Hz");
        }
    }

    private void loadAppsAsync() {
        final int generation = ++loadGeneration;
        new Thread(() -> {
            PackageManager pm = getPackageManager();
            Intent q = new Intent(Intent.ACTION_MAIN, null);
            q.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(q, 0);
            Collections.sort(ris, new ResolveInfo.DisplayNameComparator(pm));

            Transliterator hanLatin = null;
            try {
                hanLatin = Transliterator.getInstance("Han-Latin; NFD; [:Nonspacing Mark:] Remove; NFC");
            } catch (Throwable ignored) {}

            List<AppEntry> loaded = new ArrayList<>(ris.size());
            for (ResolveInfo ri : ris) {
                if (ri.activityInfo == null || !ri.activityInfo.exported) continue;
                String pkg = ri.activityInfo.packageName;
                String cls = ri.activityInfo.name;
                if (getPackageName().equals(pkg)) continue;
                AppEntry e = new AppEntry();
                e.pkg = pkg;
                e.cls = cls;
                e.label = String.valueOf(ri.loadLabel(pm));
                e.searchBlob = buildSearchBlob(e.label, pkg, hanLatin);
                try { e.icon = ri.loadIcon(pm); } catch (Throwable ignored) {}
                loaded.add(e);
            }
            runOnUiThread(() -> {
                if (generation != loadGeneration || isFinishing() || isDestroyed()) return;
                mAllApps.clear();
                mAllApps.addAll(loaded);
                applyFilter(mQuery);
            });
        }).start();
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

    private void launchApp(AppEntry e) {
        if (e != null && onTarget() && !launchApp(this, getDisplay(), new ComponentName(e.pkg, e.cls))) {
            Toast.makeText(this, "无法在外屏打开该应用", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean onTarget() {
        Display d = getDisplay(); return target > 0 && d != null && d.getDisplayId() == target && valid(this, d);
    }
    @Override public void onDisplayAdded(int id) {}
    @Override public void onDisplayChanged(int id) { if (id == target) checkOwnership(); }
    @Override public void onDisplayRemoved(int id) { if (id == target) finish(); }

    private class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return mApps.size(); }
        @Override public Object getItem(int pos) { return mApps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            LinearLayout card;
            ImageView iv;
            TextView tv;
            if (convertView instanceof LinearLayout) {
                card = (LinearLayout) convertView;
                iv = (ImageView) card.getChildAt(0);
                tv = (TextView) card.getChildAt(1);
            } else {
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

                iv = new ImageView(DesktopActivity.this);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(54), dp(54));
                ivLp.bottomMargin = dp(6);
                card.addView(iv, ivLp);

                tv = new TextView(DesktopActivity.this);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                tv.setShadowLayer(dpF(4f), 0f, dpF(1.5f), 0xE6000000);
                tv.setGravity(Gravity.CENTER);
                tv.setMaxLines(2);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(tv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            }
            AppEntry e = mApps.get(pos);
            boolean compact = mCompactWindow;
            int iconPx = dp(compact ? 40 : 54);
            card.setPadding(dp(compact ? 4 : 6), dp(compact ? 5 : 8), dp(compact ? 4 : 6), dp(compact ? 5 : 8));
            ViewGroup.LayoutParams curIvLp = iv.getLayoutParams();
            if (curIvLp instanceof LinearLayout.LayoutParams && curIvLp.width != iconPx) {
                curIvLp.width = iconPx;
                curIvLp.height = iconPx;
                ((LinearLayout.LayoutParams) curIvLp).bottomMargin = dp(compact ? 4 : 6);
                iv.setLayoutParams(curIvLp);
            }
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, compact ? 10.5f : 11.5f);
            iv.setImageDrawable(e.icon);
            tv.setText(e.label);
            return card;
        }
    }
}
