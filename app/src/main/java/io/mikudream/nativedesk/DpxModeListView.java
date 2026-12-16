package io.mikudream.nativedesk;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import static io.mikudream.nativedesk.HyperUi.dp;

/** Grouped, bit-depth-sorted resolution & refresh-rate picker used in both DockDpxPanel and MainActivity. */
final class DpxModeListView extends LinearLayout {

    static final class Palette {
        final int cardBg, cardActiveBg, cardStroke, cardActiveStroke;
        final int tabBarBg, tabActiveBg, tabActiveText, tabInactiveText;
        final int chipBg, chipStroke, chipOverBg;
        final int title, sub, tagBg, tagText, accentBlueText;

        Palette(int cardBg, int cardActiveBg, int cardStroke, int cardActiveStroke,
                int tabBarBg, int tabActiveBg, int tabActiveText, int tabInactiveText,
                int chipBg, int chipStroke, int chipOverBg,
                int title, int sub, int tagBg, int tagText, int accentBlueText) {
            this.cardBg = cardBg;
            this.cardActiveBg = cardActiveBg;
            this.cardStroke = cardStroke;
            this.cardActiveStroke = cardActiveStroke;
            this.tabBarBg = tabBarBg;
            this.tabActiveBg = tabActiveBg;
            this.tabActiveText = tabActiveText;
            this.tabInactiveText = tabInactiveText;
            this.chipBg = chipBg;
            this.chipStroke = chipStroke;
            this.chipOverBg = chipOverBg;
            this.title = title;
            this.sub = sub;
            this.tagBg = tagBg;
            this.tagText = tagText;
            this.accentBlueText = accentBlueText;
        }

        static Palette externalDark() {
            return new Palette(
                    0xB821252E, 0x33163256, HyperUi.FLYOUT_STROKE, HyperUi.CHIP_ACTIVE_STROKE,
                    0xFF151820, HyperUi.HYPER_BLUE, Color.WHITE, 0xFF94A3B8,
                    0xFF2B303C, 0x26FFFFFF, 0x661C2029,
                    0xFFF8FAFC, 0xFFCBD5E1, 0x26FFFFFF, 0xFFCBD5E1, HyperUi.HYPER_BLUE_TEXT);
        }

        static Palette fromTheme(boolean dark, int cardColor, int tileColor, int strokeColor, int titleColor, int subColor) {
            if (dark) {
                return new Palette(
                        0xFF262A34, 0x33163256, 0x20FFFFFF, HyperUi.CHIP_ACTIVE_STROKE,
                        0xFF14171E, HyperUi.HYPER_BLUE, Color.WHITE, subColor,
                        0xFF323746, 0x22FFFFFF, 0x661C2029,
                        titleColor, subColor, 0x24FFFFFF, subColor, HyperUi.HYPER_BLUE_TEXT);
            }
            return new Palette(
                    0xFFF5F7FA, 0xFFEEF6FF, 0x160F172A, 0x990D84FF,
                    0xFFF1F5F9, HyperUi.HYPER_BLUE, Color.WHITE, subColor,
                    0xFFFFFFFF, 0x220F172A, 0xFFE8EEF5,
                    titleColor, subColor, 0xFFE2E8F0, subColor, HyperUi.HYPER_BLUE);
        }
    }

    private static final int TAB_ALL = -1;

    private final int columns;
    private final Palette pal;
    private final Consumer<DpxProtocol.ModeItem> onSelect;
    private final Map<Integer, Boolean> expandedLegacyByBpp = new HashMap<>();

    private DpxProtocol.Snapshot snapshot;
    private int selectedTabBpp = TAB_ALL;
    private boolean userPickedTab;
    private boolean interactive = true;

    DpxModeListView(Context ctx, int columns, Palette palette, Consumer<DpxProtocol.ModeItem> onSelect) {
        super(ctx);
        this.columns = Math.max(2, columns);
        this.pal = palette;
        this.onSelect = onSelect;
        setOrientation(VERTICAL);
    }

    void setInteractive(boolean interactive) {
        this.interactive = interactive;
        setAlpha(interactive ? 1f : 0.65f);
    }

    void render(DpxProtocol.Snapshot snap) {
        this.snapshot = snap;
        removeAllViews();
        Context ctx = getContext();
        if (snap == null || snap.modes.isEmpty()) {
            String emptyMsg = (snap != null && snap.connected) ? "未读取到 EDID 模式列表" : "无外屏模式数据";
            addView(makeText(ctx, emptyMsg, 12f, pal.sub, false));
            return;
        }

        List<DpxProtocol.BitDepthSection> sections = DpxProtocol.groupModesByBitDepth(snap.modes);
        if (sections.isEmpty()) {
            addView(makeText(ctx, "无可用显示模式", 12f, pal.sub, false));
            return;
        }

        if (!userPickedTab) {
            selectedTabBpp = defaultTabFor(sections, snap.currentBpp);
        } else if (selectedTabBpp != TAB_ALL && !hasSection(sections, selectedTabBpp)) {
            selectedTabBpp = defaultTabFor(sections, snap.currentBpp);
        }

        addBitDepthTabs(ctx, sections);

        boolean showedAny = false;
        for (DpxProtocol.BitDepthSection sec : sections) {
            if (selectedTabBpp != TAB_ALL && sec.bpp != selectedTabBpp) continue;
            if (showedAny) addSpacer(ctx, 8);
            addSection(ctx, sec, snap);
            showedAny = true;
        }
    }

    private static int defaultTabFor(List<DpxProtocol.BitDepthSection> sections, int currentBpp) {
        for (DpxProtocol.BitDepthSection sec : sections) {
            if (sec.hasCurrent || (currentBpp > 0 && sec.bpp == currentBpp)) return sec.bpp;
        }
        return sections.get(0).bpp;
    }

    private static boolean hasSection(List<DpxProtocol.BitDepthSection> sections, int bpp) {
        for (DpxProtocol.BitDepthSection sec : sections) {
            if (sec.bpp == bpp) return true;
        }
        return false;
    }

    private void addBitDepthTabs(Context ctx, List<DpxProtocol.BitDepthSection> sections) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(HORIZONTAL);
        bar.setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
        bar.setBackground(roundRect(pal.tabBarBg, pal.cardStroke, dp(ctx, 11)));

        for (int i = 0; i < sections.size(); i++) {
            DpxProtocol.BitDepthSection sec = sections.get(i);
            String label = (sec.hasCurrent ? "● " : "") + sec.bitDepth() + "-bit (" + sec.bpp + "bpp)";
            TextView tab = makeTabPill(ctx, label, selectedTabBpp == sec.bpp);
            tab.setOnClickListener(v -> {
                userPickedTab = true;
                selectedTabBpp = sec.bpp;
                render(snapshot);
            });
            LayoutParams lp = new LayoutParams(0, -2, 1f);
            if (i > 0) lp.leftMargin = dp(ctx, 4);
            bar.addView(tab, lp);
        }

        if (sections.size() > 1) {
            TextView allTab = makeTabPill(ctx, "全部位深", selectedTabBpp == TAB_ALL);
            allTab.setOnClickListener(v -> {
                userPickedTab = true;
                selectedTabBpp = TAB_ALL;
                render(snapshot);
            });
            LayoutParams lp = new LayoutParams(0, -2, 0.85f);
            lp.leftMargin = dp(ctx, 4);
            bar.addView(allTab, lp);
        }

        LayoutParams barLp = new LayoutParams(-1, -2);
        barLp.bottomMargin = dp(ctx, 10);
        addView(bar, barLp);
    }

    private TextView makeTabPill(Context ctx, String text, boolean active) {
        TextView tv = makeText(ctx, text, 11.5f, active ? pal.tabActiveText : pal.tabInactiveText, active);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setPadding(dp(ctx, 8), dp(ctx, 7), dp(ctx, 8), dp(ctx, 7));
        if (active) {
            tv.setBackground(roundRect(pal.tabActiveBg, 0x00000000, dp(ctx, 8)));
        }
        return tv;
    }

    private void addSection(Context ctx, DpxProtocol.BitDepthSection sec, DpxProtocol.Snapshot snap) {
        LinearLayout header = new LinearLayout(ctx);
        header.setGravity(Gravity.CENTER_VERTICAL);

        boolean is10Bit = sec.bitDepth() == 10;
        TextView badge = makeText(ctx, sec.bitDepth() + "-bit", 10.5f, Color.WHITE, true);
        badge.setPadding(dp(ctx, 7), dp(ctx, 2), dp(ctx, 7), dp(ctx, 2));
        badge.setBackground(roundRect(is10Bit ? 0xFF9333EA : HyperUi.HYPER_BLUE, 0x00000000, dp(ctx, 6)));
        header.addView(badge);

        TextView title = makeText(ctx, " " + sec.bpp + "bpp 色彩深度", 12.5f, pal.title, true);
        LayoutParams tLp = new LayoutParams(0, -2, 1f);
        tLp.leftMargin = dp(ctx, 4);
        header.addView(title, tLp);

        int capMhz = DpxProtocol.budgetMhzForBpp(snap, sec.bpp);
        String meta = (capMhz > 0 ? ("上限 " + capMhz + " MHz · ") : "")
                + sec.usableCount + "/" + sec.totalCount + " 可用";
        header.addView(makeText(ctx, meta, 11f, pal.sub, false));

        LayoutParams hLp = new LayoutParams(-1, -2);
        hLp.bottomMargin = dp(ctx, 7);
        addView(header, hLp);

        for (DpxProtocol.ResolutionGroup group : sec.primaryGroups) {
            addResolutionCard(ctx, group);
        }

        if (!sec.legacyGroups.isEmpty()) {
            boolean expanded = Boolean.TRUE.equals(expandedLegacyByBpp.get(sec.bpp));
            if (expanded) {
                for (DpxProtocol.ResolutionGroup group : sec.legacyGroups) {
                    addResolutionCard(ctx, group);
                }
            }
            TextView toggle = makeText(ctx,
                    expanded ? "收起低分辨率 ▴" : ("展开其余 " + sec.legacyGroups.size() + " 组低分辨率（<720p）▾"),
                    11.5f, pal.sub, true);
            toggle.setGravity(Gravity.CENTER);
            toggle.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
            toggle.setBackground(roundRect(pal.cardBg, pal.cardStroke, dp(ctx, 10)));
            toggle.setOnClickListener(v -> {
                expandedLegacyByBpp.put(sec.bpp, !expanded);
                render(snapshot);
            });
            LayoutParams tgLp = new LayoutParams(-1, -2);
            tgLp.topMargin = dp(ctx, 2);
            tgLp.bottomMargin = dp(ctx, 4);
            addView(toggle, tgLp);
        }
    }

    private void addResolutionCard(Context ctx, DpxProtocol.ResolutionGroup group) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setPadding(dp(ctx, 10), dp(ctx, 9), dp(ctx, 10), dp(ctx, 9));
        card.setBackground(roundRect(
                group.hasCurrent ? pal.cardActiveBg : pal.cardBg,
                group.hasCurrent ? pal.cardActiveStroke : pal.cardStroke,
                dp(ctx, 11)));

        LinearLayout top = new LinearLayout(ctx);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView resTv = makeText(ctx, group.resolutionLabel(), 13.5f, pal.title, true);
        top.addView(resTv);

        String tag = group.tag();
        if (!tag.isEmpty()) {
            TextView tagTv = makeText(ctx, tag, 10f, pal.tagText, true);
            tagTv.setPadding(dp(ctx, 6), dp(ctx, 2), dp(ctx, 6), dp(ctx, 2));
            tagTv.setBackground(roundRect(pal.tagBg, 0x00000000, dp(ctx, 5)));
            LayoutParams tagLp = new LayoutParams(-2, -2);
            tagLp.leftMargin = dp(ctx, 7);
            top.addView(tagTv, tagLp);
        }

        View spacer = new View(ctx);
        top.addView(spacer, new LayoutParams(0, 1, 1f));

        TextView rightNote = makeText(ctx,
                group.hasCurrent ? "当前输出" : (group.modes.size() + " 档刷新率"),
                10.5f, group.hasCurrent ? pal.accentBlueText : pal.sub, group.hasCurrent);
        top.addView(rightNote);

        LayoutParams topLp = new LayoutParams(-1, -2);
        topLp.bottomMargin = dp(ctx, 8);
        card.addView(top, topLp);

        int count = group.modes.size();
        for (int i = 0; i < count; i += columns) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(HORIZONTAL);
            for (int c = 0; c < columns; c++) {
                int idx = i + c;
                LayoutParams clp = new LayoutParams(0, -2, 1f);
                if (c > 0) clp.leftMargin = dp(ctx, 6);
                if (idx < count) {
                    row.addView(makeModeChip(ctx, group.modes.get(idx)), clp);
                } else {
                    row.addView(new View(ctx), clp);
                }
            }
            LayoutParams rLp = new LayoutParams(-1, -2);
            if (i + columns < count) rLp.bottomMargin = dp(ctx, 6);
            card.addView(row, rLp);
        }

        LayoutParams cLp = new LayoutParams(-1, -2);
        cLp.bottomMargin = dp(ctx, 7);
        addView(card, cLp);
    }

    private LinearLayout makeModeChip(Context ctx, DpxProtocol.ModeItem m) {
        LinearLayout chip = new LinearLayout(ctx);
        chip.setOrientation(VERTICAL);
        chip.setGravity(Gravity.CENTER);
        chip.setMinimumHeight(dp(ctx, 44));
        chip.setPadding(dp(ctx, 4), dp(ctx, 6), dp(ctx, 4), dp(ctx, 6));

        int bg;
        int stroke;
        int hzColor;
        int subColor;
        if (m.isCurrent) {
            bg = HyperUi.HYPER_BLUE;
            stroke = 0x55FFFFFF;
            hzColor = Color.WHITE;
            subColor = 0xE6FFFFFF;
        } else if (m.inBudget) {
            bg = pal.chipBg;
            stroke = pal.chipStroke;
            hzColor = pal.title;
            subColor = pal.sub;
        } else {
            bg = pal.chipOverBg;
            stroke = pal.chipStroke;
            hzColor = pal.sub;
            subColor = HyperUi.HYPER_RED;
            chip.setAlpha(0.55f);
        }
        chip.setBackground(roundRect(bg, stroke, dp(ctx, 9)));

        TextView hzTv = makeText(ctx, m.hz + "Hz", 13f, hzColor, true);
        hzTv.setSingleLine(true);
        hzTv.setGravity(Gravity.CENTER);
        chip.addView(hzTv);

        String statusText;
        if (m.isCurrent) {
            statusText = "● 当前";
        } else if (!m.inBudget) {
            statusText = "超预算";
        } else if (m.pclkKhz > 0) {
            statusText = Math.round(m.pclkKhz / 1000f) + " MHz";
        } else {
            statusText = "可切换";
        }
        TextView metaTv = makeText(ctx, statusText, 9.5f, subColor, m.isCurrent);
        metaTv.setSingleLine(true);
        metaTv.setGravity(Gravity.CENTER);
        chip.addView(metaTv);

        chip.setOnClickListener(v -> {
            if (!interactive || onSelect == null) return;
            onSelect.accept(m);
        });
        return chip;
    }

    private void addSpacer(Context ctx, int heightDp) {
        addView(new View(ctx), new LayoutParams(-1, dp(ctx, heightDp)));
    }

    private static TextView makeText(Context ctx, String txt, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(txt);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.getPaint().setFakeBoldText(true);
        return tv;
    }

    private static GradientDrawable roundRect(int fillColor, int strokeColor, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusPx);
        if ((strokeColor >>> 24) != 0) gd.setStroke(1, strokeColor);
        return gd;
    }
}
