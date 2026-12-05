package io.mikudream.nativedesk;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Display;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;

/** Content only. Dock owns the explicitly external overlay window and removes it on detach/hotplug. */
public final class ExternalTasks extends LinearLayout {
    private enum Op {
        LIST("LIST_EXTERNAL_TASKS", "正在读取…"), FOCUS("FOCUS_EXTERNAL_TASK", "正在切换…"),
        TILE("TILE_EXTERNAL_PAIR", "正在平铺…"), EXIT("EXIT_EXTERNAL_PAIR", "正在还原窗口…");
        final String action, progress;
        Op(String suffix, String progress) { this.action="io.mikudream.nativedesk."+suffix; this.progress=progress; }
    }
    private final Display target;
    private final Runnable close;
    private final boolean split;
    private final LinearLayout rows, actions;
    private final TextView status;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int generation;
    private Op pending;
    private String left, right;
    private final ArrayList<Slot> slots = new ArrayList<>();
    private TextView apply;
    private final Runnable timeout = () -> { ++generation; fail("系统未及时确认操作结果。请刷新查看当前状态。"); };
    private final Runnable expiry = () -> expire();
    private void expire() { if (isAttachedToWindow()) { if (split) fail("窗口列表已过期，请刷新后重新选择。"); else close.run(); } }

    public ExternalTasks(Context ctx, Display display, Runnable onClose) { this(ctx,display,onClose,false); }
    ExternalTasks(Context ctx, Display display, Runnable onClose, boolean split) {
        super(ctx); target=display; close=onClose; this.split=split;
        setOrientation(VERTICAL); setPadding(dp(14),dp(10),dp(14),dp(10));
        GradientDrawable bg = new GradientDrawable(); bg.setColor(HyperUi.FLYOUT_BG);
        bg.setCornerRadius(dp(20)); bg.setStroke(dp(1),HyperUi.FLYOUT_STROKE); setBackground(bg);
        LinearLayout header = new LinearLayout(ctx); addView(header);
        header.addView(text(split ? "外屏左右分屏" : "外屏运行中的应用",16),new LayoutParams(0,-2,1));
        TextView done=text("关闭",13); done.setOnClickListener(v->close.run()); header.addView(done);
        status=text("正在读取…",13); status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE); addView(status);
        actions=new LinearLayout(ctx); addView(actions);
        ScrollView scroll=new ScrollView(ctx); addView(scroll,new LayoutParams(-1,0,1));
        rows=new LinearLayout(ctx); rows.setOrientation(VERTICAL); scroll.addView(rows);
    }
    private int dp(int size) { return HyperUi.dp(getContext(),size); }
    private TextView text(String label,int size) {
        TextView t=new TextView(getContext()); t.setTextColor(Color.WHITE); t.setTextSize(size); t.setText(label);
        t.setPadding(dp(7),dp(8),dp(7),dp(8)); return t;
    }
    private TextView button(LinearLayout parent,String label,Runnable action) {
        TextView t=text(label,13); t.setGravity(Gravity.CENTER); t.setFocusable(true);
        t.setOnClickListener(v->action.run()); HyperUi.styleHyperChip(t,false);
        LayoutParams p=new LayoutParams(-2,-2); p.setMarginEnd(dp(4)); parent.addView(t,p); return t;
    }
    private boolean external() {
        try {
            Display contextDisplay=getContext().getDisplay(), actual=getDisplay();
            return isAttachedToWindow() && target!=null && target.isValid() && target.getDisplayId()>Display.DEFAULT_DISPLAY
                    && actual!=null && actual.getDisplayId()==target.getDisplayId() && contextDisplay!=null
                    && contextDisplay.getDisplayId()==target.getDisplayId() && NativeOutput.isDesktop(getContext(),target);
        } catch (RuntimeException detached) { return false; }
    }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); request(Op.LIST,null); }
    @Override protected void onDetachedFromWindow() {
        ++generation; main.removeCallbacks(timeout); clear(); pending=null; super.onDetachedFromWindow();
    }
    private void clear() {
        main.removeCallbacks(expiry); rows.removeAllViews(); actions.removeAllViews(); slots.clear(); left=right=null; apply=null;
    }
    private void fail(String reason) {
        clear(); pending=null; status.setText(reason);
        if (split && external()) button(actions,"刷新窗口列表",()->request(Op.LIST,null));
    }
    private void request(Op op,String handle) {
        if (pending!=null) return;
        if (!external()) { fail("当前外屏已不可用。"); return; }
        Intent req=new Intent(op.action).setPackage("android").putExtra("displayId",target.getDisplayId())
                .putExtra("issued",SystemClock.elapsedRealtime());
        if (op==Op.FOCUS) req.putExtra("handle",handle);
        if (op==Op.TILE) {
            if (left==null || right==null || left.equals(right)) return;
            req.putExtra("leftHandle",left).putExtra("rightHandle",right);
        }
        int ticket=++generation; pending=op; clear(); status.setText(op.progress);
        // Pair operations include OEM window settling and a verified geometry read-back.
        main.postDelayed(timeout,(op==Op.TILE || op==Op.EXIT) ? 5000 : 3500);
        try { getContext().getApplicationContext().sendOrderedBroadcast(req,null,new Reply(this,ticket,op),main,Activity.RESULT_CANCELED,null,null); }
        catch (RuntimeException denied) { main.removeCallbacks(timeout); fail("无法向系统发送请求，请确认模块已加载。"); }
    }
    private static final class Reply extends BroadcastReceiver {
        final WeakReference<ExternalTasks> view; final int ticket; final Op op;
        Reply(ExternalTasks v,int ticket,Op op) { view=new WeakReference<>(v); this.ticket=ticket; this.op=op; }
        @Override public void onReceive(Context context,Intent ignored) {
            ExternalTasks v=view.get();
            if (v==null || v.generation!=ticket || v.pending!=op || !v.isAttachedToWindow()) return;
            v.main.removeCallbacks(v.timeout); v.pending=null;
            if (!v.external()) { v.fail("当前外屏已不可用。"); return; }
            if (getResultCode()!=Activity.RESULT_OK) {
                v.fail(switch(op) {
                    case TILE -> "系统未确认分屏：窗口可能已变化或不支持平铺。请刷新后重试。";
                    case EXIT -> "系统未确认退出分屏，无法确认窗口已还原。请刷新后重试。";
                    case LIST -> "外屏任务列表不可用，请确认模块已加载。";
                    case FOCUS -> "系统未接受切换请求，请重新打开任务列表。";
                }); return;
            }
            switch(op) {
                case FOCUS -> v.close.run();
                case TILE -> v.showActive("两个外屏窗口已左右平铺。");
                case EXIT -> { v.status.setText("已退出分屏，窗口已还原。"); v.button(v.actions,"重新选择窗口",()->v.request(Op.LIST,null)); }
                case LIST -> { try { v.render(getResultExtras(false)); } catch (RuntimeException malformed) { v.fail("系统返回的外屏任务列表无效。"); } }
            }
        }
    }
    private void showActive(String message) {
        status.setText(message); button(actions,"退出分屏",()->request(Op.EXIT,null));
    }
    private void render(Bundle result) {
        ArrayList<String> handles=result==null?null:result.getStringArrayList("handles");
        ArrayList<String> packages=result==null?null:result.getStringArrayList("packages");
        if (handles==null || packages==null || handles.size()!=packages.size() || handles.size()>32 ||
                new HashSet<>(handles).size()!=handles.size()) { fail("系统返回的外屏任务列表无效。"); return; }
        if (split && !result.containsKey("tiled")) { fail("系统模块未提供分屏功能，请加载新版模块。"); return; }
        if (split && result.getBoolean("tiled")) { showActive("此外屏已有分屏，可还原原窗口布局。"); return; }
        main.postDelayed(expiry,55_000);
        status.setText(split ? (handles.size()<2 ? "分屏需要此外屏上至少两个运行中的窗口。" : "分别指定左侧和右侧窗口，再点「开始分屏」。")
                : handles.isEmpty()?"此外屏暂无运行中的应用":"选择窗口以切换到前台");
        if (split) { apply=button(actions,"开始分屏",()->request(Op.TILE,null)); button(actions,"刷新",()->request(Op.LIST,null)); }
        PackageManager pm=getContext().getPackageManager();
        for (int k=0;k<packages.size();k++) {
            String handle=handles.get(k),pkg=packages.get(k),label=pkg;
            if (TextUtils.isEmpty(handle) || TextUtils.isEmpty(pkg)) { fail("系统返回的窗口标识无效。"); return; }
            try { label=pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString(); } catch (PackageManager.NameNotFoundException invisible) { /* Show package name. */ }
            String name=label+"  ·  "+(k+1);
            TextView row=text(name,14); row.setSingleLine(); row.setEllipsize(TextUtils.TruncateAt.END);
            if (!split) { row.setFocusable(true); row.setOnClickListener(v->request(Op.FOCUS,handle)); rows.addView(row); continue; }
            LinearLayout line=new LinearLayout(getContext()); line.setGravity(Gravity.CENTER_VERTICAL); rows.addView(line);
            line.addView(row,new LayoutParams(0,-2,1));
            TextView l=button(line,"左侧",()->select(handle,true)), r=button(line,"右侧",()->select(handle,false));
            l.setContentDescription(name+" 放在左侧"); r.setContentDescription(name+" 放在右侧"); slots.add(new Slot(handle,l,r));
        }
        if (split) refreshSlots();
    }
    private static final class Slot {
        final String handle; final TextView left,right;
        Slot(String handle,TextView left,TextView right) { this.handle=handle; this.left=left; this.right=right; }
    }
    private void select(String handle,boolean lhs) {
        if (!external()) { fail("当前外屏已不可用。"); return; }
        if (lhs) { left=handle; if (handle.equals(right)) right=null; }
        else { right=handle; if (handle.equals(left)) left=null; }
        refreshSlots();
    }
    private void refreshSlots() {
        for (Slot s:slots) { mark(s.left,s.handle.equals(left)); mark(s.right,s.handle.equals(right)); }
        boolean ready=left!=null && right!=null && !left.equals(right); apply.setEnabled(ready); apply.setAlpha(ready?1f:0.45f);
    }
    private void mark(TextView button,boolean selected) { button.setSelected(selected); HyperUi.styleHyperChip(button,selected); }
}
