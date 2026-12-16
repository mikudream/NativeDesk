package io.mikudream.nativedesk;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** ExtBridge-style task action bubble anchored above a Dock task icon (focus, split, freeform, close). */
final class DockTaskBubble extends LinearLayout {
    static final class TaskInfo {
        final String handle, pkg, label;
        final Drawable icon;
        final int taskId, windowMode;
        final boolean focused, inSplit;

        TaskInfo(String handle, String pkg, String label, Drawable icon,
                 int taskId, int windowMode, boolean focused, boolean inSplit) {
            this.handle = handle;
            this.pkg = pkg;
            this.label = label;
            this.icon = icon;
            this.taskId = taskId;
            this.windowMode = windowMode;
            this.focused = focused;
            this.inSplit = inSplit;
        }
    }

    interface ActionCallback {
        void onAssignSplit(int slot, TaskInfo task);
        void onMutated();
    }

    private final Display target;
    private final TaskInfo task;
    private final Runnable close;
    private final ActionCallback callback;
    private final View pointer;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean confirmingClose;
    private TextView closeBtn;

    DockTaskBubble(Context ctx, Display target, TaskInfo task, Runnable close, ActionCallback callback) {
        super(ctx);
        this.target = target;
        this.task = task;
        this.close = close;
        this.callback = callback;
        setOrientation(VERTICAL);
        setGravity(Gravity.LEFT);
        setClipChildren(false);
        setClipToPadding(false);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setPadding(dp(8), dp(8), dp(8), dp(8));
        card.setElevation(dp(16));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xF20F172A);
        cardBg.setCornerRadius(dp(16));
        cardBg.setStroke(1, 0x55FFFFFF);
        card.setBackground(cardBg);

        // Header: icon + app title + state tag
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(6), dp(3), dp(6), dp(7));

        ImageView iconView = new ImageView(ctx);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (task.icon != null) iconView.setImageDrawable(task.icon);
        LayoutParams icLp = new LayoutParams(dp(20), dp(20));
        icLp.rightMargin = dp(8);
        header.addView(iconView, icLp);

        TextView title = new TextView(ctx);
        title.setText(task.label);
        title.setTextColor(0xFFF8FAFC);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        title.getPaint().setFakeBoldText(true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams ttLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        ttLp.rightMargin = dp(6);
        header.addView(title, ttLp);

        TextView tag = new TextView(ctx);
        tag.setText(task.inSplit ? "分屏" : (task.windowMode == 5 ? "小窗" : (task.focused ? "当前" : "运行中")));
        tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        tag.setTextColor(0xFFBAE6FD);
        tag.setPadding(dp(6), dp(2), dp(6), dp(2));
        GradientDrawable tagBg = new GradientDrawable();
        tagBg.setColor(0x440284C7);
        tagBg.setCornerRadius(dp(8));
        tag.setBackground(tagBg);
        header.addView(tag);
        card.addView(header);

        View sep = new View(ctx);
        sep.setBackgroundColor(0x22FFFFFF);
        LayoutParams sepLp = new LayoutParams(LayoutParams.MATCH_PARENT, 1);
        sepLp.bottomMargin = dp(5);
        card.addView(sep, sepLp);

        // Action 1: Focus or return to desktop
        TextView focusBtn = rowBtn(ctx, task.focused && !task.inSplit ? "回到外屏桌面" : "切换到前台", 0xFFE2E8F0, HyperUi.CHIP_ACTIVE_BG);
        HyperUi.setStartIcon(focusBtn, task.focused && !task.inSplit ? HyperUi.ICON_APPS : HyperUi.ICON_FULLSCREEN, 0xFFE2E8F0, 13f, 5f);
        focusBtn.setOnClickListener(v -> {
            close.run();
            if (task.focused && !task.inSplit) DesktopActivity.open(ctx, target);
            else sendTaskAction("FOCUS_EXTERNAL_TASK", -1, "已切换：" + task.label, "窗口列表已变化");
        });
        card.addView(focusBtn);

        // Action 2: Split Left/Top & Right/Bottom
        Point sz = new Point();
        if (target != null) target.getRealSize(sz);
        boolean port = sz.y > sz.x;
        LinearLayout splitRow = new LinearLayout(ctx);
        splitRow.setOrientation(HORIZONTAL);
        LayoutParams srLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        srLp.topMargin = dp(4);

        TextView split0 = rowBtn(ctx, port ? "放入上屏" : "放入左屏", 0xFFBAE6FD, HyperUi.CHIP_ACTIVE_BG);
        split0.setGravity(Gravity.CENTER);
        HyperUi.setStartIcon(split0, HyperUi.ICON_SPLIT, 0xFFBAE6FD, 12.5f, 4f);
        split0.setOnClickListener(v -> {
            close.run();
            if (callback != null) callback.onAssignSplit(0, task);
        });
        LayoutParams s0Lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        s0Lp.rightMargin = dp(4);
        splitRow.addView(split0, s0Lp);

        TextView split1 = rowBtn(ctx, port ? "放入下屏" : "放入右屏", 0xFFBAE6FD, HyperUi.CHIP_ACTIVE_BG);
        split1.setGravity(Gravity.CENTER);
        HyperUi.setStartIcon(split1, HyperUi.ICON_SPLIT, 0xFFBAE6FD, 12.5f, 4f);
        split1.setOnClickListener(v -> {
            close.run();
            if (callback != null) callback.onAssignSplit(1, task);
        });
        splitRow.addView(split1, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        card.addView(splitRow, srLp);

        // Action 3: Toggle Fullscreen / Freeform windowing mode
        final int targetWinMode = task.windowMode == 5 ? 1 : 5;
        TextView winBtn = rowBtn(ctx, task.windowMode == 5 ? "恢复全屏显示" : "切换为自由小窗", 0xFFE2E8F0, HyperUi.CHIP_ACTIVE_BG);
        HyperUi.setStartIcon(winBtn, HyperUi.ICON_WINDOW, 0xFFE2E8F0, 13f, 5f);
        LayoutParams winLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        winLp.topMargin = dp(4);
        winBtn.setOnClickListener(v -> {
            close.run();
            sendTaskAction("SET_TASK_WINDOWING", targetWinMode,
                    targetWinMode == 5 ? ("已切为小窗：" + task.label) : ("已恢复全屏：" + task.label),
                    "无法更改窗口模式");
        });
        card.addView(winBtn, winLp);

        // Action 4: Close window
        closeBtn = rowBtn(ctx, "关闭窗口", 0xFFFCA5A5, 0x36EF4444);
        HyperUi.setStartIcon(closeBtn, HyperUi.ICON_CLOSE, 0xFFFCA5A5, 12.5f, 5f);
        LayoutParams clLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        clLp.topMargin = dp(4);
        closeBtn.setOnClickListener(v -> {
            if (!confirmingClose) {
                confirmingClose = true;
                closeBtn.setText("确认关闭？（未保存将丢失）");
                return;
            }
            close.run();
            sendTaskAction("CLOSE_EXTERNAL_TASK", -1, "已关闭：" + task.label, "未能关闭窗口，请重试");
        });
        card.addView(closeBtn, clLp);

        addView(card, new LayoutParams(dp(232), LayoutParams.WRAP_CONTENT));

        pointer = new View(ctx) {
            private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();
            {
                fill.setColor(0xF20F172A); fill.setStyle(Paint.Style.FILL);
                stroke.setColor(0x55FFFFFF); stroke.setStyle(Paint.Style.STROKE); stroke.setStrokeWidth(1.5f);
            }
            @Override protected void onDraw(Canvas canvas) {
                float w = getWidth(), h = getHeight();
                path.reset(); path.moveTo(0f, 0f); path.lineTo(w, 0f); path.lineTo(w * 0.5f, h); path.close();
                canvas.drawPath(path, fill);
                canvas.drawLine(0f, 0f, w * 0.5f, h, stroke);
                canvas.drawLine(w, 0f, w * 0.5f, h, stroke);
            }
        };
        addView(pointer, new LayoutParams(dp(18), dp(9)));
    }

    void alignPointer(int xOffset) {
        if (pointer != null) pointer.setTranslationX(xOffset);
    }

    private void sendTaskAction(String op, int windowMode, String okMsg, String failMsg) {
        if (target == null || !target.isValid() || !NativeOutput.isDesktop(getContext(), target)) return;
        Intent i = new Intent("io.mikudream.nativedesk." + op)
                .setPackage("android")
                .putExtra("client", "dock")
                .putExtra("displayId", target.getDisplayId())
                .putExtra("issued", SystemClock.elapsedRealtime())
                .putExtra("handle", task.handle);
        if (windowMode > 0) i.putExtra("windowingMode", windowMode);
        Context app = getContext().getApplicationContext();
        try {
            app.sendOrderedBroadcast(i, null, new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent ignored) {
                    boolean ok = getResultCode() == Activity.RESULT_OK;
                    Toast.makeText(app, ok ? okMsg : failMsg, Toast.LENGTH_SHORT).show();
                    if (callback != null) callback.onMutated();
                }
            }, main, Activity.RESULT_CANCELED, null, null);
        } catch (RuntimeException denied) {
            Toast.makeText(app, failMsg, Toast.LENGTH_SHORT).show();
        }
    }

    private TextView rowBtn(Context ctx, String text, int textColor, int hoverColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text); tv.setTextColor(textColor); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setSingleLine(true); tv.setFocusable(true); tv.setPadding(dp(10), dp(7), dp(10), dp(7));
        GradientDrawable hi = new GradientDrawable(); hi.setColor(hoverColor); hi.setCornerRadius(dp(10));
        GradientDrawable normal = new GradientDrawable(); normal.setColor(0x16FFFFFF); normal.setCornerRadius(dp(10));
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, hi);
        sld.addState(new int[]{android.R.attr.state_hovered}, hi);
        sld.addState(new int[]{android.R.attr.state_focused}, hi);
        sld.addState(new int[]{}, normal);
        tv.setBackground(sld);
        return tv;
    }

    private int dp(int n) { return HyperUi.dp(getContext(), n); }
}
