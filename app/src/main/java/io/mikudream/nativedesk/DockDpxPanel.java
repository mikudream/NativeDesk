package io.mikudream.nativedesk;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import static io.mikudream.nativedesk.HyperUi.dp;

/** External overlay panel bridging the built-in DPX 2.0 zero-injection scripts onto the desktop Dock. */
final class DockDpxPanel extends LinearLayout {
    private static final int TITLE = 0xFFF8FAFC, SUB = 0xFFCBD5E1;

    private final Display expected;
    private final Runnable onClose;
    private final TextView headerStatus, linkInfoView, holdBadge;
    private final TextView refreshBtn, selfCheckBtn, outputView;
    private final DpxModeListView modeListView;

    private DpxProtocol.Snapshot currentSnap;
    private boolean opBusy;
    private String lastMsg = "准备就绪；内置 DPX 2.0 零注入引擎（仅需 Root 授权，切换时会有约 1 秒软 HPD 重连）。";

    DockDpxPanel(Context externalWindowContext, Runnable onClose) {
        super(externalWindowContext);
        DpxBridge.init(externalWindowContext);
        Context ctx = externalWindowContext;
        this.expected = ctx.getDisplay();
        this.onClose = onClose;
        if (!ctx.isUiContext() || !NativeOutput.isDesktop(ctx, expected)) {
            throw new IllegalArgumentException("Confirmed external window context required");
        }

        setOrientation(VERTICAL);
        GradientDrawable rootBg = new GradientDrawable();
        rootBg.setColor(HyperUi.FLYOUT_BG);
        rootBg.setCornerRadius(dp(ctx, 18));
        rootBg.setStroke(1, HyperUi.FLYOUT_STROKE);
        setBackground(rootBg);
        int pad = dp(ctx, 12);
        setPadding(pad, pad, pad, pad);

        // Header bar
        LinearLayout bar = new LinearLayout(ctx);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = makeLabel(ctx, "外屏高刷 · DPX", 16.5f, TITLE, true);
        HyperUi.setStartIcon(title, HyperUi.ICON_RATIO, HyperUi.HYPER_BLUE_TEXT, 16f, 6f);
        bar.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        refreshBtn = makePill(ctx, "刷新", HyperUi.CHIP_INACTIVE, TITLE);
        refreshBtn.setOnClickListener(v -> reload());
        LayoutParams rLp = new LayoutParams(-2, -2);
        rLp.rightMargin = dp(ctx, 6);
        bar.addView(refreshBtn, rLp);

        TextView closeBtn = makePill(ctx, "关闭", HyperUi.CHIP_INACTIVE, TITLE);
        closeBtn.setOnClickListener(v -> onClose.run());
        bar.addView(closeBtn);
        addView(bar);

        ScrollView scroll = new ScrollView(ctx);
        LayoutParams scLp = new LayoutParams(-1, 0, 1f);
        scLp.topMargin = dp(ctx, 8);
        addView(scroll, scLp);

        LinearLayout cards = new LinearLayout(ctx);
        cards.setOrientation(VERTICAL);
        scroll.addView(cards);

        // 1. Link & Hold Status Card
        LinearLayout statusCard = makeCard(ctx);
        LinearLayout stTop = new LinearLayout(ctx);
        stTop.setGravity(Gravity.CENTER_VERTICAL);
        headerStatus = makeLabel(ctx, "正在读取 DPX 模块状态…", 13.5f, TITLE, true);
        stTop.addView(headerStatus, new LayoutParams(0, -2, 1f));
        holdBadge = makeLabel(ctx, "检测中", 11f, Color.WHITE, true);
        holdBadge.setPadding(dp(ctx, 8), dp(ctx, 3), dp(ctx, 8), dp(ctx, 3));
        stTop.addView(holdBadge);
        statusCard.addView(stTop);

        linkInfoView = makeLabel(ctx, "", 12f, SUB, false);
        linkInfoView.setPadding(0, dp(ctx, 5), 0, 0);
        linkInfoView.setLineSpacing(dp(ctx, 2), 1f);
        statusCard.addView(linkInfoView);
        cards.addView(statusCard, cardLp(ctx, false));

        // 2. Mode Selection Card
        LinearLayout modesCard = makeCard(ctx);
        modesCard.addView(makeLabel(ctx, "EDID 可用分辨率 / 刷新率 / 位深", 13.5f, TITLE, true));

        modeListView = new DpxModeListView(ctx, 4, DpxModeListView.Palette.externalDark(), this::onModeSelected);
        LayoutParams mlLp = new LayoutParams(-1, -2);
        mlLp.topMargin = dp(ctx, 8);
        modesCard.addView(modeListView, mlLp);
        cards.addView(modesCard, cardLp(ctx, true));

        // 4. Diagnostics & Output Card
        LinearLayout logCard = makeCard(ctx);
        LinearLayout logTop = new LinearLayout(ctx);
        logTop.setGravity(Gravity.CENTER_VERTICAL);
        logTop.addView(makeLabel(ctx, "执行日志与自检", 13.5f, TITLE, true), new LayoutParams(0, -2, 1f));
        selfCheckBtn = makePill(ctx, "运行自检", HyperUi.CHIP_INACTIVE, TITLE);
        selfCheckBtn.setOnClickListener(v -> {
            if (!active() || opBusy) return;
            setBusy(true, "正在执行 dpxctl.sh selfcheck…");
            DpxBridge.selfCheck(res -> {
                if (!isAttachedToWindow()) return;
                setBusy(false, res.output.isEmpty() ? ("exit=" + res.exitCode) : res.output);
            });
        });
        logTop.addView(selfCheckBtn);
        logCard.addView(logTop);

        outputView = makeLabel(ctx, lastMsg, 11.5f, SUB, false);
        outputView.setTypeface(Typeface.MONOSPACE);
        outputView.setPadding(0, dp(ctx, 6), 0, 0);
        logCard.addView(outputView);
        cards.addView(logCard, cardLp(ctx, true));
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        reload();
    }

    private boolean active() {
        Display actual = getDisplay();
        return isAttachedToWindow() && actual != null && actual.getDisplayId() == expected.getDisplayId()
                && DesktopActivity.valid(getContext(), expected);
    }

    private void reload() {
        if (!active() || opBusy) return;
        headerStatus.setText("正在查询 DPX 状态…");
        DpxBridge.querySnapshot(snap -> {
            if (!isAttachedToWindow()) return;
            currentSnap = snap;
            render();
        });
    }

    private void runAction(String pendingMsg, java.util.function.Consumer<java.util.function.Consumer<DpxBridge.ActionResult>> invoker) {
        if (!active() || opBusy) return;
        setBusy(true, pendingMsg);
        invoker.accept(res -> {
            if (!isAttachedToWindow()) return;
            String msg = res.output.isEmpty() ? (res.ok ? "操作完成" : ("失败 exit=" + res.exitCode)) : res.output;
            setBusy(false, msg);
            reload();
        });
    }

    private void onModeSelected(DpxProtocol.ModeItem m) {
        if (m == null) return;
        if (!m.inBudget) {
            lastMsg = "✗ " + m.shortLabel() + " 超出当前 DP 链路像素时钟预算";
            outputView.setText(lastMsg);
            return;
        }
        runAction("正在切换至 " + m.shortLabel() + "…",
                cb -> DpxBridge.applyMode(m.width, m.height, m.hz, m.bpp, cb));
    }

    private void setBusy(boolean busy, String msg) {
        opBusy = busy;
        lastMsg = msg;
        outputView.setText(lastMsg);
        updateControlsEnabled();
    }

    private void render() {
        DpxProtocol.Snapshot s = currentSnap;
        if (s == null) return;
        Context ctx = getContext();

        if (!s.rootAvailable) {
            headerStatus.setText("未获取到 Root (su) 权限");
            setBadge(holdBadge, "需要 Root", 0xFF64748B);
            linkInfoView.setText("请在 KernelSU / Root 管理器中为 NativeDesk 授权超级用户，再点按右上角刷新。");
            modeListView.render(s);
            updateControlsEnabled();
            return;
        }
        if (!s.moduleInstalled) {
            headerStatus.setText("内置 DPX 运行脚本未同步");
            setBadge(holdBadge, "未就绪", 0xFF64748B);
            linkInfoView.setText("内置 DPX 2.0 脚本尚未就绪，请确认 Root 授权后点击右上角刷新重试。");
            modeListView.render(s);
            updateControlsEnabled();
            return;
        }

        String ver = s.moduleVersion.isEmpty() ? "DPX" : ("DPX " + s.moduleVersion);
        if (!s.connected) {
            headerStatus.setText(ver + " · 未检测到外接 DP 流");
            setBadge(holdBadge, s.holdOn ? "残留保持" : "未连接", s.holdOn ? HyperUi.HYPER_AMBER : 0xFF475569);
            linkInfoView.setText("错误代码：" + (s.error.isEmpty() ? "no_display" : s.error));
        } else {
            String cur = s.currentMode.isEmpty() ? "未知" : (s.currentMode + " · " + (s.currentBpp == 30 ? 10 : 8) + "bit");
            headerStatus.setText(ver + " · 当前 " + cur);
            setBadge(holdBadge, s.holdOn ? ("保持中 " + s.holdTarget) : "未保持",
                    s.holdOn ? HyperUi.HYPER_GREEN : 0xFF475569);
            StringBuilder link = new StringBuilder();
            if (s.lanes > 0) {
                link.append("链路：").append(s.lanes).append(" lane × ")
                        .append(s.linkRateMbps).append(" Mbps（上限 ")
                        .append(s.cap24Mhz).append(" / ").append(s.cap30Mhz).append(" MHz）");
            }
            if (!s.limitSummary.isEmpty()) {
                if (link.length() > 0) link.append('\n');
                link.append("像素时钟限制：").append(s.limitSummary);
            }
            linkInfoView.setText(link.toString());
        }

        // Rebuild grouped mode cards sorted by bit depth
        modeListView.render(s);

        outputView.setText(lastMsg);
        updateControlsEnabled();
    }

    private void updateControlsEnabled() {
        boolean readyMod = !opBusy && currentSnap != null && currentSnap.rootAvailable && currentSnap.moduleInstalled;
        refreshBtn.setEnabled(!opBusy);
        selfCheckBtn.setEnabled(readyMod);
        modeListView.setInteractive(!opBusy);
    }

    private static LayoutParams cardLp(Context ctx, boolean topMargin) {
        LayoutParams lp = new LayoutParams(-1, -2);
        if (topMargin) lp.topMargin = dp(ctx, 8);
        return lp;
    }

    private static LinearLayout makeCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(HyperUi.TILE_INACTIVE);
        bg.setCornerRadius(dp(ctx, 13));
        bg.setStroke(1, HyperUi.FLYOUT_STROKE);
        card.setBackground(bg);
        int ph = dp(ctx, 11);
        int pv = dp(ctx, 10);
        card.setPadding(ph, pv, ph, pv);
        return card;
    }

    private static TextView makeLabel(Context ctx, String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) tv.getPaint().setFakeBoldText(true);
        return tv;
    }

    private static TextView makePill(Context ctx, String text, int bgColor, int fgColor) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextColor(fgColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btn.getPaint().setFakeBoldText(true);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setMinHeight(dp(ctx, 36));
        btn.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        stylePill(btn, bgColor, fgColor);
        return btn;
    }

    private static void stylePill(TextView btn, int bgColor, int fgColor) {
        btn.setTextColor(fgColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(btn.getContext(), 9));
        bg.setStroke(1, HyperUi.FLYOUT_STROKE);
        btn.setBackground(bg);
    }

    private static void setBadge(TextView badge, String text, int bgColor) {
        badge.setText(text);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(badge.getContext(), 7));
        badge.setBackground(bg);
    }
}
