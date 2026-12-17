package io.mikudream.nativedesk;

/** Host-side regression check for DPX module output parsing and argument guards; no Android stubs needed. */
public final class DpxBridgeCheck {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        // 1. Valid vs invalid mode arguments
        check(DpxProtocol.isValidModeArgs(2560, 1440, 120, 24), "valid 1440p120 8bit");
        check(DpxProtocol.isValidModeArgs(3840, 2160, 60, 30), "valid 4k60 10bit");
        check(!DpxProtocol.isValidModeArgs(0, 1440, 120, 24), "zero width rejected");
        check(!DpxProtocol.isValidModeArgs(2560, 1440, 1001, 24), "hz > 1000 rejected");
        check(!DpxProtocol.isValidModeArgs(2560, 1440, 120, 18), "unsupported bpp rejected");

        // 2. Full RC8 combined probe
        String rc8 = ""
                + "===DPX_BEGIN===\n"
                + "===DPX_PROP===\n"
                + "id=dpx\n"
                + "version=v2.1-rc8\n"
                + "versionCode=28\n"
                + "===DPX_HOLD===\n"
                + "2560 1440 120 24\n"
                + "===DPX_MODES===\n"
                + "#LINK 4 5400 21600 900 720 24 resolution\n"
                + "#CURRENT 2560x1440@120Hz 24\n"
                + "#HOLD on\n"
                + "#MODE 2560 1440 120 483840 24 1 1\n"
                + "#MODE 2560 1440 144 590000 30 0 0\n"
                + "===DPX_PACE===\n"
                + "#PACE120 on 0 1 1 0\n"
                + "===DPX_DIAG===\n"
                + "#LIMIT 扩展坞HDMI假设 600000\n"
                + "===DPX_END===\n";
        DpxProtocol.Snapshot s = DpxProtocol.parseCombinedProbe(0, rc8);
        check(s.rootAvailable && s.moduleInstalled && s.connected && s.holdOn, "rc8 flags");
        check("v2.1-rc8 (28)".equals(s.moduleVersion), "rc8 version: " + s.moduleVersion);
        check("2560 1440 120 24".equals(s.holdTarget), "hold target");
        check(s.lanes == 4 && s.linkRateMbps == 5400 && s.cap24Mhz == 900 && s.cap30Mhz == 720, "link budget");
        check(s.modes.size() == 2 && s.modes.get(0).isCurrent && s.modes.get(0).inBudget, "first mode");
        check(!s.modes.get(1).inBudget && s.modes.get(1).bitDepth() == 10, "second over-budget 10bit mode");
        check("on".equals(s.pace.state) && s.pace.owned && s.pace.hasAutoPref && s.pace.autoPrefOn && !s.pace.autoPaused, "rc8 5-field pace");
        check(s.limitSummary.contains("600 MHz"), "limit summary: " + s.limitSummary);
        check("2560×1440 · 149dpi · 120Hz · 8bit".equals(DpxProtocol.formatDisplayReadout(s, 149)),
                "readout with dpi: " + DpxProtocol.formatDisplayReadout(s, 149));
        check("2560×1440 · 120Hz · 8bit".equals(DpxProtocol.formatDisplayReadout(s, 0)),
                "readout without dpi: " + DpxProtocol.formatDisplayReadout(s, 0));

        // 3. RC6 3-field pace compatibility
        DpxProtocol.PaceState rc6Pace = new DpxProtocol.PaceState();
        DpxProtocol.parsePace("#PACE120 auto 1 0\n", rc6Pace);
        check("auto".equals(rc6Pace.state) && rc6Pace.ready && !rc6Pace.owned && !rc6Pace.hasAutoPref, "rc6 3-field pace");

        // 4. Disconnected monitor & missing module & no root
        String disconnected = ""
                + "===DPX_BEGIN===\n===DPX_PROP===\nversion=1.0\n===DPX_HOLD===\n===DPX_MODES===\n#ERROR no_display\n"
                + "===DPX_PACE===\n#PACE120 auto 0 0 0 0\n===DPX_DIAG===\n#ERROR no_display\n===DPX_END===\n";
        DpxProtocol.Snapshot disc = DpxProtocol.parseCombinedProbe(0, disconnected);
        check(disc.rootAvailable && disc.moduleInstalled && !disc.connected && "no_display".equals(disc.error), "disconnected state");
        check(DpxProtocol.formatDisplayReadout(disc, 149) == null, "disconnected readout null");

        DpxProtocol.Snapshot missing = DpxProtocol.parseCombinedProbe(0, "===DPX_BEGIN===\n===DPX_MISSING===\n");
        check(missing.rootAvailable && !missing.moduleInstalled && "module_missing".equals(missing.error), "missing module");

        DpxProtocol.Snapshot noRoot = DpxProtocol.parseCombinedProbe(1, "Permission denied");
        check(!noRoot.rootAvailable && "no_root".equals(noRoot.error), "no root rejected");

        // 4b. Built-in DPX 2.0 (200) zero-injection combined probe
        String dpx20 = ""
                + "===DPX_BEGIN===\n"
                + "===DPX_PROP===\n"
                + "id=dpx\n"
                + "version=2.0\n"
                + "versionCode=200\n"
                + "===DPX_HOLD===\n"
                + "2560 1440 144 24\n"
                + "===DPX_MODES===\n"
                + "#LINK 4 5400 21600 900 720 24 resolution\n"
                + "#CURRENT 2560x1440@144Hz 24\n"
                + "#HOLD on\n"
                + "#MODE 2560 1440 144 580070 24 1 1\n"
                + "===DPX_PACE===\n"
                + "#PACE120 on 0 1 1 0\n"
                + "===DPX_DIAG===\n"
                + "#LIMIT DP链路(8bit) 900000\n"
                + "===DPX_END===\n";
        DpxProtocol.Snapshot s20 = DpxProtocol.parseCombinedProbe(0, dpx20);
        check(s20.rootAvailable && s20.moduleInstalled && s20.connected && s20.holdOn, "dpx 2.0 flags");
        check("2.0 (200)".equals(s20.moduleVersion), "dpx 2.0 version: " + s20.moduleVersion);
        check("2560×1440 · 149dpi · 144Hz · 8bit".equals(DpxProtocol.formatDisplayReadout(s20, 149)),
                "dpx 2.0 readout: " + DpxProtocol.formatDisplayReadout(s20, 149));

        // 5. Bit-depth grouping, pixel & refresh-rate sorting, resolution tags
        java.util.List<DpxProtocol.ModeItem> unsorted = java.util.Arrays.asList(
                new DpxProtocol.ModeItem(800, 600, 60, 40000, 24, true, false),
                new DpxProtocol.ModeItem(1920, 1080, 60, 148500, 30, true, false),
                new DpxProtocol.ModeItem(2560, 1440, 60, 241500, 24, true, false),
                new DpxProtocol.ModeItem(3840, 2160, 60, 533000, 30, true, false),
                new DpxProtocol.ModeItem(2560, 1440, 144, 580070, 24, true, false),
                new DpxProtocol.ModeItem(2560, 1440, 120, 497760, 24, true, true),
                new DpxProtocol.ModeItem(1920, 1080, 120, 297000, 24, true, false),
                new DpxProtocol.ModeItem(2560, 1440, 144, 580070, 30, false, false)
        );
        java.util.List<DpxProtocol.BitDepthSection> secs = DpxProtocol.groupModesByBitDepth(unsorted);
        check(secs.size() == 2, "expected 2 bit-depth sections: " + secs.size());
        check(secs.get(0).bpp == 24 && secs.get(0).bitDepth() == 8 && secs.get(0).hasCurrent, "8-bit first and active");
        check(secs.get(1).bpp == 30 && secs.get(1).bitDepth() == 10 && !secs.get(1).hasCurrent, "10-bit second");
        check(secs.get(0).primaryGroups.size() == 2 && secs.get(0).legacyGroups.size() == 1, "8-bit primary/legacy split");
        check(secs.get(0).primaryGroups.get(0).width == 2560 && secs.get(0).primaryGroups.get(0).modes.get(0).hz == 144
                && secs.get(0).primaryGroups.get(0).modes.get(1).hz == 120
                && secs.get(0).primaryGroups.get(0).modes.get(2).hz == 60, "2560x1440 Hz descending");
        check(secs.get(1).primaryGroups.size() == 3
                && secs.get(1).primaryGroups.get(0).width == 3840
                && secs.get(1).primaryGroups.get(1).width == 2560
                && secs.get(1).primaryGroups.get(2).width == 1920, "10-bit 4K -> 2K -> 1080P order");
        check("4K UHD".equals(DpxProtocol.resolutionTag(3840, 2160)), "4K tag");
        check("2K QHD".equals(DpxProtocol.resolutionTag(2560, 1440)), "2K tag");
        check("1080P".equals(DpxProtocol.resolutionTag(1920, 1080)), "1080P tag");
        check("16:10".equals(DpxProtocol.resolutionTag(1680, 1050)), "16:10 tag");
        check("4:3".equals(DpxProtocol.resolutionTag(800, 600)), "4:3 tag");

        System.out.println("PASS: DpxProtocol RC6/RC8 parsing, error handling and argument guards verified");
    }
}
