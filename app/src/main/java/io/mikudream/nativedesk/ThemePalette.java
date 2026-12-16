package io.mikudream.nativedesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** App UI theme preferences, 6+1 external dashboard themes, 14 preset cards & AppWidget ratio settings. */
final class ThemePalette {
    static final String PREFS = "dock";
    static final String PREF_UI_THEME = "ui_theme_mode"; // 0=system, 1=light, 2=dark
    static final String PREF_DASHBOARD_THEME = "dash_theme";
    static final String PREF_DASHBOARD_CUSTOM_BG = "dash_custom_bg";
    static final String PREF_DASHBOARD_CARDS = "dash_cards";
    static final String PREF_DASHBOARD_SIDE = "dash_side"; // 0=right, 1=left
    static final String PREF_DASHBOARD_OPEN = "dash_open";
    static final String PREF_WIDGET_ID = "dash_widget_id";
    static final String PREF_WIDGET_RATIO = "dash_widget_ratio";

    static final String DEFAULT_CARDS = "clock,battery,wifi,bt,audio,media,perf,netspeed,storage,pomodoro,memo,quickctrl,screendim";

    static final String[] THEME_KEYS = {"night", "oled", "frost", "cyber", "emerald", "amber", "custom"};
    static final String[] THEME_TITLES = {"极夜深蓝", "OLED纯黑", "晨雾浅白", "赛博紫青", "翡翠墨绿", "暖暮琥珀", "自定义颜色"};

    static final String[] CARD_KEYS = {
            "clock", "battery", "wifi", "bt", "audio", "media", "calendar",
            "perf", "netspeed", "storage", "pomodoro", "memo", "quickctrl", "screendim"
    };
    static final String[] CARD_TITLES = {
            "大数字时钟", "电池温压详情", "Wi-Fi 与信号", "蓝牙与外设",
            "音频通道与音量", "媒体播放与切歌", "日历与近期日程", "内存与系统负载",
            "实时网速监控", "存储与亮度信息", "专注番茄钟", "快捷桌面便签",
            "快捷控制按钮", "手机黑屏与极暗"
    };
    static final String[] WIDGET_RATIO_LABELS = {"自动原比例", "方形 1:1", "竖屏 3:4", "宽屏 16:9", "铺满槽位"};

    static final class DashboardTheme {
        final String id, name;
        final int bgColor, headerBgColor, cardBgColor, cardStrokeColor, widgetBgColor;
        final int pillBgColor, accentBtnColor, titleColor, subColor, accentColor;
        final boolean lightMode;

        DashboardTheme(String id, String name, int bgColor, int headerBgColor, int cardBgColor,
                       int cardStrokeColor, int widgetBgColor, int pillBgColor, int accentBtnColor,
                       int titleColor, int subColor, int accentColor, boolean lightMode) {
            this.id = id; this.name = name; this.bgColor = bgColor; this.headerBgColor = headerBgColor;
            this.cardBgColor = cardBgColor; this.cardStrokeColor = cardStrokeColor; this.widgetBgColor = widgetBgColor;
            this.pillBgColor = pillBgColor; this.accentBtnColor = accentBtnColor; this.titleColor = titleColor;
            this.subColor = subColor; this.accentColor = accentColor; this.lightMode = lightMode;
        }
    }

    private ThemePalette() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static int getUiThemeMode(Context ctx) {
        int m = prefs(ctx).getInt(PREF_UI_THEME, 0);
        return (m >= 0 && m <= 2) ? m : 0;
    }

    static void setUiThemeMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt(PREF_UI_THEME, Math.max(0, Math.min(2, mode))).apply();
    }

    static boolean isDark(Context ctx) {
        int m = getUiThemeMode(ctx);
        if (m == 1) return false;
        if (m == 2) return true;
        return (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    static String getDashboardThemeId(Context ctx) {
        return prefs(ctx).getString(PREF_DASHBOARD_THEME, "night");
    }

    static void setDashboardThemeId(Context ctx, String id) {
        prefs(ctx).edit().putString(PREF_DASHBOARD_THEME, id).apply();
    }

    static int getCustomBg(Context ctx) {
        return prefs(ctx).getInt(PREF_DASHBOARD_CUSTOM_BG, 0xFF0F172A);
    }

    static void setCustomBg(Context ctx, int color) {
        prefs(ctx).edit().putInt(PREF_DASHBOARD_CUSTOM_BG, 0xFF000000 | (color & 0x00FFFFFF)).apply();
    }

    static List<String> getEnabledCards(Context ctx) {
        String raw = prefs(ctx).getString(PREF_DASHBOARD_CARDS, DEFAULT_CARDS);
        ArrayList<String> out = new ArrayList<>();
        List<String> valid = Arrays.asList(CARD_KEYS);
        if (raw != null) {
            for (String s : raw.split(",")) {
                String k = s.trim();
                if (!k.isEmpty() && valid.contains(k) && !out.contains(k)) out.add(k);
            }
        }
        if (out.isEmpty()) {
            for (String s : DEFAULT_CARDS.split(",")) out.add(s);
        }
        return out;
    }

    static void setEnabledCards(Context ctx, List<String> keys) {
        StringBuilder sb = new StringBuilder();
        if (keys != null) {
            for (String k : keys) {
                if (k == null || k.trim().isEmpty()) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(k.trim());
            }
        }
        prefs(ctx).edit().putString(PREF_DASHBOARD_CARDS, sb.length() == 0 ? DEFAULT_CARDS : sb.toString()).apply();
    }

    static int getDashboardSide(Context ctx) {
        return prefs(ctx).getInt(PREF_DASHBOARD_SIDE, 0) == 1 ? 1 : 0;
    }

    static void setDashboardSide(Context ctx, int side) {
        prefs(ctx).edit().putInt(PREF_DASHBOARD_SIDE, side == 1 ? 1 : 0).apply();
    }

    static int getWidgetId(Context ctx) {
        return prefs(ctx).getInt(PREF_WIDGET_ID, -1);
    }

    static void setWidgetId(Context ctx, int id) {
        prefs(ctx).edit().putInt(PREF_WIDGET_ID, id).apply();
    }

    static int getWidgetRatio(Context ctx) {
        int r = prefs(ctx).getInt(PREF_WIDGET_RATIO, 0);
        return Math.max(0, Math.min(WIDGET_RATIO_LABELS.length - 1, r));
    }

    static void setWidgetRatio(Context ctx, int ratio) {
        prefs(ctx).edit().putInt(PREF_WIDGET_RATIO, Math.max(0, Math.min(WIDGET_RATIO_LABELS.length - 1, ratio))).apply();
    }

    static DashboardTheme resolveActive(Context ctx) {
        return resolve(getDashboardThemeId(ctx), getCustomBg(ctx));
    }

    static DashboardTheme resolve(String id, int customBg) {
        if ("oled".equals(id)) {
            return new DashboardTheme("oled", "OLED纯黑",
                    0xFF000000, 0xFF0A0D14, 0xE60D111A, 0x38475569, 0xB3090D14,
                    0xFF181E29, 0xFF1D4ED8, 0xFFFFFFFF, 0xFF94A3B8, 0xFF60A5FA, false);
        }
        if ("frost".equals(id)) {
            return new DashboardTheme("frost", "晨雾浅白",
                    0xFFF1F5F9, 0xFFE2E8F0, 0xF2FFFFFF, 0x3864748B, 0xE6FFFFFF,
                    0xFFE2E8F0, 0xFF2563EB, 0xFF0F172A, 0xFF475569, 0xFF0284C7, true);
        }
        if ("cyber".equals(id)) {
            return new DashboardTheme("cyber", "赛博紫青",
                    0xFF110722, 0xFF190C33, 0xDE1E1038, 0x4CA855F7, 0x99190D30,
                    0xFF2E1065, 0xFF7C3AED, 0xFFFDF4FF, 0xFFD8B4FE, 0xFF22D3EE, false);
        }
        if ("emerald".equals(id)) {
            return new DashboardTheme("emerald", "翡翠墨绿",
                    0xFF031410, 0xFF062019, 0xDE0A241E, 0x4C10B981, 0x99071C17,
                    0xFF134E4A, 0xFF059669, 0xFFECFDF5, 0xFFA7F3D0, 0xFF34D399, false);
        }
        if ("amber".equals(id)) {
            return new DashboardTheme("amber", "暖暮琥珀",
                    0xFF180E06, 0xFF241509, 0xDE29180B, 0x4CF59E0B, 0x99201207,
                    0xFF451A03, 0xFFD97706, 0xFFFFFBEB, 0xFFFDE68A, 0xFFFBBF24, false);
        }
        if ("custom".equals(id)) {
            int opaqueBg = 0xFF000000 | (customBg & 0x00FFFFFF);
            int r = (opaqueBg >> 16) & 0xFF, g = (opaqueBg >> 8) & 0xFF, b = opaqueBg & 0xFF;
            float luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
            if (luma > 0.58f) {
                return new DashboardTheme("custom", "自定义浅色",
                        opaqueBg, blend(opaqueBg, 0xFFCBD5E1, 0.22f), 0xEAFFFFFF, 0x3864748B, 0xDEFFFFFF,
                        0xFFE2E8F0, 0xFF2563EB, 0xFF0F172A, 0xFF475569, 0xFF0284C7, true);
            } else {
                int hdr = blend(opaqueBg, 0xFFFFFFFF, 0.08f);
                int cardRgb = blend(opaqueBg, 0xFFFFFFFF, 0.11f) & 0x00FFFFFF;
                int wRgb = blend(opaqueBg, 0xFFFFFFFF, 0.07f) & 0x00FFFFFF;
                int pill = blend(opaqueBg, 0xFFFFFFFF, 0.18f);
                return new DashboardTheme("custom", "自定义深色",
                        opaqueBg, hdr, 0xDC000000 | cardRgb, 0x44FFFFFF, 0x9E000000 | wRgb,
                        pill, 0xFF2563EB, 0xFFF8FAFC, 0xFFCBD5E1, 0xFF38BDF8, false);
            }
        }
        return new DashboardTheme("night", "极夜深蓝",
                0xFF060A14, 0xFF0D1526, 0xDE0F172A, 0x4294A3B8, 0x990F172A,
                0xFF1E293B, 0xFF312E81, 0xFFF8FAFC, 0xFFCBD5E1, 0xFF38BDF8, false);
    }

    private static int blend(int c1, int c2, float ratio) {
        int r1 = (c1 >> 16) & 0xFF, g1 = (c1 >> 8) & 0xFF, b1 = c1 & 0xFF;
        int r2 = (c2 >> 16) & 0xFF, g2 = (c2 >> 8) & 0xFF, b2 = c2 & 0xFF;
        int r = Math.max(0, Math.min(255, Math.round(r1 + (r2 - r1) * ratio)));
        int g = Math.max(0, Math.min(255, Math.round(g1 + (g2 - g1) * ratio)));
        int b = Math.max(0, Math.min(255, Math.round(b1 + (b2 - b1) * ratio)));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
