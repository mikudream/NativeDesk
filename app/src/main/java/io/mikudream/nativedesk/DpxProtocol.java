package io.mikudream.nativedesk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Pure-JDK parser and argument validator for the Root DPX module (/data/adb/modules/dpx). */
final class DpxProtocol {
    private DpxProtocol() {}

    static final class ResolutionGroup {
        final int width;
        final int height;
        final int bpp;
        final List<ModeItem> modes;
        final boolean hasCurrent;
        final boolean hasUsable;
        final boolean isLowRes;

        ResolutionGroup(int width, int height, int bpp, List<ModeItem> modes,
                        boolean hasCurrent, boolean hasUsable, boolean isLowRes) {
            this.width = width;
            this.height = height;
            this.bpp = bpp;
            this.modes = modes;
            this.hasCurrent = hasCurrent;
            this.hasUsable = hasUsable;
            this.isLowRes = isLowRes;
        }

        String resolutionLabel() {
            return width + " × " + height;
        }

        String tag() {
            return resolutionTag(width, height);
        }
    }

    static final class BitDepthSection {
        final int bpp;
        final int usableCount;
        final int totalCount;
        final boolean hasCurrent;
        final List<ResolutionGroup> primaryGroups;
        final List<ResolutionGroup> legacyGroups;

        BitDepthSection(int bpp, int usableCount, int totalCount, boolean hasCurrent,
                        List<ResolutionGroup> primaryGroups, List<ResolutionGroup> legacyGroups) {
            this.bpp = bpp;
            this.usableCount = usableCount;
            this.totalCount = totalCount;
            this.hasCurrent = hasCurrent;
            this.primaryGroups = primaryGroups;
            this.legacyGroups = legacyGroups;
        }

        int bitDepth() {
            return bpp == 30 ? 10 : 8;
        }

        String title() {
            return bitDepth() + "-bit (" + bpp + "bpp)";
        }
    }

    static final class ModeItem {
        final int width;
        final int height;
        final int hz;
        final int pclkKhz;
        final int bpp;
        final boolean inBudget;
        final boolean isCurrent;

        ModeItem(int width, int height, int hz, int pclkKhz, int bpp, boolean inBudget, boolean isCurrent) {
            this.width = width;
            this.height = height;
            this.hz = hz;
            this.pclkKhz = pclkKhz;
            this.bpp = bpp;
            this.inBudget = inBudget;
            this.isCurrent = isCurrent;
        }

        int bitDepth() {
            return bpp == 30 ? 10 : 8;
        }

        String modeKey() {
            return width + "x" + height + "@" + hz + "Hz/" + bpp;
        }

        String shortLabel() {
            return width + "×" + height + " @ " + hz + "Hz · " + bitDepth() + "bit";
        }
    }

    static final class PaceState {
        String state = "unknown";
        boolean ready;
        boolean owned;
        boolean hasAutoPref;
        boolean autoPrefOn;
        boolean autoPaused;
    }

    static final class Snapshot {
        boolean rootAvailable;
        boolean moduleInstalled;
        boolean connected;
        boolean holdOn;
        String moduleVersion = "";
        String error = "";
        String holdTarget = "";
        String currentMode = "";
        String pref = "resolution";
        String limitSummary = "";
        String diagRaw = "";
        int currentBpp;
        int lanes;
        int linkRateMbps;
        int bandwidthMbps;
        int cap24Mhz;
        int cap30Mhz;
        final List<ModeItem> modes = new ArrayList<>();
        final PaceState pace = new PaceState();
    }

    static boolean isValidModeArgs(int w, int h, int hz, int bpp) {
        return w > 0 && w <= 99999 && h > 0 && h <= 99999 && hz > 0 && hz <= 1000 && (bpp == 24 || bpp == 30);
    }

    /** Format live DRM stream mode (resolution, optional dpi, actual Hz, bit depth) for display headers. */
    static String formatDisplayReadout(Snapshot snap, int dpi) {
        if (snap == null || !snap.rootAvailable || !snap.moduleInstalled || !snap.connected
                || snap.currentMode == null || snap.currentMode.isEmpty()) {
            return null;
        }
        String raw = snap.currentMode.trim();
        int at = raw.indexOf('@');
        String res = (at > 0 ? raw.substring(0, at) : raw).trim().replace('x', '×').replace('X', '×');
        if (res.isEmpty()) return null;
        String rate = (at > 0 && at + 1 < raw.length()) ? raw.substring(at + 1).trim() : "";
        String bit = snap.currentBpp == 30 ? "10bit" : (snap.currentBpp == 24 ? "8bit" : "");
        StringBuilder sb = new StringBuilder(res);
        if (dpi > 0) sb.append(" · ").append(dpi).append("dpi");
        if (!rate.isEmpty()) sb.append(" · ").append(rate);
        if (!bit.isEmpty()) sb.append(" · ").append(bit);
        return sb.toString();
    }

    static int budgetMhzForBpp(Snapshot snap, int bpp) {
        if (snap == null) return 0;
        return bpp == 30 ? snap.cap30Mhz : snap.cap24Mhz;
    }

    static String resolutionTag(int width, int height) {
        if (width == 3840 && height == 2160) return "4K UHD";
        if (width == 3440 && height == 1440) return "UWQHD";
        if (width == 2560 && height == 1440) return "2K QHD";
        if (width == 2560 && height == 1080) return "UW-FHD";
        if (width == 1920 && height == 1080) return "1080P";
        if (width == 1280 && height == 720) return "720P";
        if (width > 0 && height > 0) {
            int g = gcd(width, height);
            int rw = width / g;
            int rh = height / g;
            if (rw == 8 && rh == 5) return "16:10";
            if (rw <= 21 && rh <= 21) return rw + ":" + rh;
        }
        return "";
    }

    /** Group EDID modes by bit depth (8-bit first, then 10-bit), descending pixels, descending Hz. */
    static List<BitDepthSection> groupModesByBitDepth(List<ModeItem> modes) {
        if (modes == null || modes.isEmpty()) return Collections.emptyList();
        TreeMap<Integer, Map<Long, TreeMap<Integer, ModeItem>>> byBpp = new TreeMap<>();
        for (ModeItem m : modes) {
            if (m == null) continue;
            Map<Long, TreeMap<Integer, ModeItem>> byRes = byBpp.computeIfAbsent(m.bpp, k -> new LinkedHashMap<>());
            long resKey = (((long) m.width) << 32) | (m.height & 0xFFFFFFFFL);
            TreeMap<Integer, ModeItem> byHz = byRes.computeIfAbsent(resKey, k -> new TreeMap<>(Collections.reverseOrder()));
            ModeItem prev = byHz.get(m.hz);
            if (prev == null || (!prev.isCurrent && m.isCurrent)
                    || (prev.isCurrent == m.isCurrent && !prev.inBudget && m.inBudget)) {
                byHz.put(m.hz, m);
            }
        }
        List<BitDepthSection> sections = new ArrayList<>();
        for (Map.Entry<Integer, Map<Long, TreeMap<Integer, ModeItem>>> secEntry : byBpp.entrySet()) {
            int bpp = secEntry.getKey();
            int usableCount = 0;
            int totalCount = 0;
            boolean secCurrent = false;
            List<ResolutionGroup> allGroups = new ArrayList<>();
            for (TreeMap<Integer, ModeItem> hzMap : secEntry.getValue().values()) {
                List<ModeItem> itemList = new ArrayList<>(hzMap.values());
                if (itemList.isEmpty()) continue;
                ModeItem sample = itemList.get(0);
                boolean grpCurrent = false;
                boolean grpUsable = false;
                for (ModeItem mi : itemList) {
                    totalCount++;
                    if (mi.inBudget) {
                        usableCount++;
                        grpUsable = true;
                    }
                    if (mi.isCurrent) {
                        grpCurrent = true;
                        secCurrent = true;
                    }
                }
                boolean lowRes = sample.width < 1280 || sample.height < 720;
                allGroups.add(new ResolutionGroup(sample.width, sample.height, bpp,
                        Collections.unmodifiableList(itemList), grpCurrent, grpUsable, lowRes));
            }
            allGroups.sort((a, b) -> {
                int px = Long.compare((long) b.width * b.height, (long) a.width * a.height);
                return px != 0 ? px : Integer.compare(b.width, a.width);
            });
            List<ResolutionGroup> primary = new ArrayList<>();
            List<ResolutionGroup> legacy = new ArrayList<>();
            for (ResolutionGroup g : allGroups) {
                if (!g.isLowRes || g.hasCurrent) primary.add(g);
                else legacy.add(g);
            }
            if (primary.isEmpty() && !legacy.isEmpty()) {
                primary.addAll(legacy);
                legacy.clear();
            }
            sections.add(new BitDepthSection(bpp, usableCount, totalCount, secCurrent,
                    Collections.unmodifiableList(primary), Collections.unmodifiableList(legacy)));
        }
        return Collections.unmodifiableList(sections);
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int t = a % b;
            a = b;
            b = t;
        }
        return Math.max(1, a);
    }

    static String parseModuleVersion(String propText) {
        if (propText == null || propText.isEmpty()) return "";
        String version = "";
        String code = "";
        for (String line : propText.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("version=")) {
                version = trimmed.substring("version=".length()).trim();
            } else if (trimmed.startsWith("versionCode=")) {
                code = trimmed.substring("versionCode=".length()).trim();
            }
        }
        if (version.isEmpty()) return code;
        return code.isEmpty() ? version : (version + " (" + code + ")");
    }

    static void parseModes(String stdout, Snapshot out) {
        if (stdout == null || out == null) return;
        for (String raw : stdout.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#ERROR ")) {
                out.error = line.substring("#ERROR ".length()).trim();
                out.connected = false;
                continue;
            }
            String[] p = line.split("\\s+");
            if ("#LINK".equals(p[0]) && p.length >= 8) {
                out.lanes = safeInt(p[1], 0);
                out.linkRateMbps = safeInt(p[2], 0);
                out.bandwidthMbps = safeInt(p[3], 0);
                out.cap24Mhz = safeInt(p[4], 0);
                out.cap30Mhz = safeInt(p[5], 0);
                out.currentBpp = safeInt(p[6], out.currentBpp);
                out.pref = p[7];
                out.connected = true;
            } else if ("#CURRENT".equals(p[0]) && p.length >= 3) {
                out.currentMode = p[1];
                out.currentBpp = safeInt(p[2], out.currentBpp);
                out.connected = true;
            } else if ("#HOLD".equals(p[0]) && p.length >= 2) {
                out.holdOn = "on".equals(p[1]);
            } else if ("#MODE".equals(p[0]) && p.length >= 8) {
                int w = safeInt(p[1], 0);
                int h = safeInt(p[2], 0);
                int hz = safeInt(p[3], 0);
                int pclk = safeInt(p[4], 0);
                int bpp = safeInt(p[5], 24);
                boolean ok = "1".equals(p[6]);
                boolean cur = "1".equals(p[7]);
                if (isValidModeArgs(w, h, hz, bpp)) {
                    out.modes.add(new ModeItem(w, h, hz, pclk, bpp, ok, cur));
                    out.connected = true;
                }
            }
        }
    }

    static void parsePace(String stdout, PaceState out) {
        if (stdout == null || out == null) return;
        for (String raw : stdout.split("\\r?\\n")) {
            String line = raw.trim();
            if (!line.startsWith("#PACE120 ")) continue;
            String[] p = line.split("\\s+");
            if (p.length >= 4) {
                out.state = p[1];
                out.ready = "1".equals(p[2]);
                out.owned = "1".equals(p[3]);
                if (p.length >= 6) {
                    out.hasAutoPref = true;
                    out.autoPrefOn = "1".equals(p[4]);
                    out.autoPaused = "1".equals(p[5]);
                } else {
                    out.hasAutoPref = false;
                    out.autoPrefOn = false;
                    out.autoPaused = false;
                }
                return;
            }
        }
    }

    static void parseDiag(String stdout, Snapshot out) {
        if (stdout == null || out == null) return;
        String trimmed = stdout.trim();
        out.diagRaw = trimmed;
        for (String raw : trimmed.split("\\r?\\n")) {
            String line = raw.trim();
            if (!line.startsWith("#LIMIT ")) continue;
            String[] p = line.split("\\s+");
            if (p.length >= 3) {
                int khz = safeInt(p[2], 0);
                out.limitSummary = p[1] + (khz > 0 ? (" · " + (khz / 1000) + " MHz") : "");
            } else {
                out.limitSummary = line.substring("#LIMIT ".length()).trim();
            }
        }
    }

    static Snapshot parseCombinedProbe(int exitCode, String combinedStdout) {
        Snapshot out = new Snapshot();
        if (combinedStdout == null || !combinedStdout.contains("===DPX_BEGIN===")) {
            out.rootAvailable = false;
            out.error = exitCode == 0 ? "probe_invalid" : "no_root";
            return out;
        }
        out.rootAvailable = true;
        if (combinedStdout.contains("===DPX_MISSING===")) {
            out.moduleInstalled = false;
            out.error = "module_missing";
            return out;
        }
        out.moduleInstalled = true;
        out.moduleVersion = parseModuleVersion(section(combinedStdout, "===DPX_PROP===", "===DPX_HOLD==="));
        String hold = section(combinedStdout, "===DPX_HOLD===", "===DPX_MODES===").trim();
        if (!hold.isEmpty()) {
            out.holdTarget = hold;
            out.holdOn = true;
        }
        parseModes(section(combinedStdout, "===DPX_MODES===", "===DPX_PACE==="), out);
        parsePace(section(combinedStdout, "===DPX_PACE===", "===DPX_DIAG==="), out.pace);
        parseDiag(section(combinedStdout, "===DPX_DIAG===", "===DPX_END==="), out);
        return out;
    }

    private static String section(String text, String startMarker, String endMarker) {
        int s = text.indexOf(startMarker);
        if (s < 0) return "";
        s += startMarker.length();
        int e = text.indexOf(endMarker, s);
        if (e < 0) return text.substring(s);
        return text.substring(s, e);
    }

    private static int safeInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
