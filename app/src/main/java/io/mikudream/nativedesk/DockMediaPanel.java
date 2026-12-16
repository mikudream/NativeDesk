package io.mikudream.nativedesk;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import static io.mikudream.nativedesk.HyperUi.dp;

/** Adapted directly from duppjuzo/ExtBridge @ ee4eca4,
 * helper/src/com/extbridge/helper/BridgeService.java: buildMirAudioCard, buildMirMediaCard,
 * makeMirrorCard, makeMirPillBtn, makeMirLabel, adjustMirVolume and sendMirMediaKey.
 * NativeDesk owns the external overlay; Android owns stream volume and media-key routing.
 * Also queries SystemBridge telemetry via MediaSessionManager and AudioDeviceInfo without NotificationListenerService.
 */
public final class DockMediaPanel extends LinearLayout {
    private static final int TITLE = 0xFFF8FAFC, SUB = 0xFFCBD5E1;
    private final AudioManager mAm;
    private final Display expected;
    private TextView mMirAudioRoute, mMirAudioSub, mMirMediaBadge, mMirMediaTitle, mMirMediaSub, muteButton;
    private ProgressBar mMirVolProg;
    private LinearLayout volumeButtons, mediaButtons;
    private long errorUntil, lastTelemetryMs;
    private String actionError;
    private SystemBridgeClient.Telemetry lastTelemetry;

    public DockMediaPanel(Context externalWindowContext, Runnable onClose) {
        super(externalWindowContext);
        Context ctx = externalWindowContext;
        expected = ctx.getDisplay();
        if (!ctx.isUiContext() || !NativeOutput.isDesktop(ctx, expected))
            throw new IllegalArgumentException("Confirmed external window context required");
        mAm = ctx.getSystemService(AudioManager.class);
        boolean compact = ctx.getResources().getConfiguration().screenWidthDp < 600;
        setOrientation(VERTICAL);
        setBackgroundColor(HyperUi.FLYOUT_BG);
        int pad = dp(ctx, compact ? 8 : 12);
        setPadding(pad, pad, pad, pad);
        LinearLayout bar = new LinearLayout(ctx);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(makeMirLabel(ctx, "声音与媒体", 17f, TITLE, true), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView close = makeMirPillBtn(ctx, "关闭", HyperUi.CHIP_INACTIVE, TITLE, compact);
        // Removal is safe even after display confirmation expires.
        close.setOnClickListener(v -> onClose.run());
        bar.addView(close);
        addView(bar);
        ScrollView scroll = new ScrollView(ctx);
        LinearLayout cards = new LinearLayout(ctx);
        cards.setOrientation(VERTICAL);
        LayoutParams top = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        top.topMargin = dp(ctx, 6);
        cards.addView(buildMirAudioCard(ctx, compact), top);
        cards.addView(buildMirMediaCard(ctx, compact), new LayoutParams(top));
        scroll.addView(cards);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout makeMirrorCard(Context ctx, boolean compact) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(HyperUi.TILE_INACTIVE);
        bg.setCornerRadius(dp(ctx, compact ? 11 : 14));
        bg.setStroke(1, HyperUi.FLYOUT_STROKE);
        card.setBackground(bg);
        int ph = dp(ctx, compact ? 9 : 13);
        int pv = dp(ctx, compact ? 8 : 11);
        card.setPadding(ph, pv, ph, pv);
        return card;
    }

    private TextView makeMirPillBtn(Context ctx, String text, int bgColor, int fgColor, boolean compact) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextColor(fgColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 11.5f : 12.5f);
        btn.getPaint().setFakeBoldText(true);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setMinHeight(dp(ctx, compact ? 36 : 44));
        btn.setFocusable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(ctx, 8));
        bg.setStroke(1, HyperUi.FLYOUT_STROKE);
        btn.setBackground(bg);
        btn.setPadding(dp(ctx, compact ? 7 : 10), dp(ctx, compact ? 4 : 6), dp(ctx, compact ? 7 : 10), dp(ctx, compact ? 4 : 6));
        return btn;
    }

    private TextView makeMirLabel(Context ctx, String text, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.getPaint().setFakeBoldText(true);
        return tv;
    }

    private LinearLayout buildMirAudioCard(Context ctx, boolean compact) {
        LinearLayout audCard = makeMirrorCard(ctx, compact);
        LinearLayout audRow = new LinearLayout(ctx);
        audRow.setOrientation(LinearLayout.HORIZONTAL);
        audRow.setGravity(Gravity.CENTER_VERTICAL);

        mMirAudioRoute = makeMirLabel(ctx, "媒体音量", compact ? 13.5f : 15f, TITLE, true);
        HyperUi.setStartIcon(mMirAudioRoute, HyperUi.ICON_SLIDERS, HyperUi.HYPER_BLUE_TEXT, 16f, 5f);
        mMirAudioRoute.setMaxLines(2);
        mMirAudioRoute.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        arLp.leftMargin = dp(ctx, 7);
        audRow.addView(mMirAudioRoute, arLp);
        audCard.addView(audRow);

        mMirAudioSub = makeMirLabel(ctx, "媒体音量", compact ? 11.5f : 12.5f, SUB, false);
        mMirAudioSub.setPadding(0, dp(ctx, 4), 0, dp(ctx, 4));
        audCard.addView(mMirAudioSub);

        mMirVolProg = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        mMirVolProg.setMax(100);
        mMirVolProg.setProgress(0);
        try {
            mMirVolProg.getProgressDrawable().setColorFilter(HyperUi.HYPER_BLUE_TEXT, PorterDuff.Mode.SRC_IN);
        } catch (RuntimeException ignored) {}
        audCard.addView(mMirVolProg, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 6)));

        LinearLayout ctrlRow = volumeButtons = new LinearLayout(ctx);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow.setPadding(0, dp(ctx, 6), 0, 0);
        TextView btnVolDown = makeMirPillBtn(ctx, "音量 -", HyperUi.CHIP_INACTIVE, TITLE, compact);
        btnVolDown.setOnClickListener(v -> adjustMirVolume(AudioManager.ADJUST_LOWER));
        TextView btnMute = muteButton = makeMirPillBtn(ctx, "静音", HyperUi.CHIP_INACTIVE, TITLE, compact);
        btnMute.setOnClickListener(v -> adjustMirVolume(AudioManager.ADJUST_TOGGLE_MUTE));
        TextView btnVolUp = makeMirPillBtn(ctx, "音量 +", HyperUi.CHIP_INACTIVE, TITLE, compact);
        btnVolUp.setOnClickListener(v -> adjustMirVolume(AudioManager.ADJUST_RAISE));
        LinearLayout.LayoutParams bLp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bLp1.rightMargin = dp(ctx, 4);
        LinearLayout.LayoutParams bLp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bLp2.rightMargin = dp(ctx, 4);
        ctrlRow.addView(btnVolDown, bLp1);
        ctrlRow.addView(btnMute, bLp2);
        ctrlRow.addView(btnVolUp, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        audCard.addView(ctrlRow);
        return audCard;
    }

    private LinearLayout buildMirMediaCard(Context ctx, boolean compact) {
        LinearLayout mediaCard = makeMirrorCard(ctx, compact);
        mMirMediaBadge = makeMirLabel(ctx, "媒体播放", compact ? 12f : 13.5f,
                0xFFA78BFA, true);
        HyperUi.setStartIcon(mMirMediaBadge, HyperUi.ICON_MEDIA,
                0xFFA78BFA, 13f, 5f);
        mediaCard.addView(mMirMediaBadge);

        mMirMediaTitle = makeMirLabel(ctx, "当前暂无播放媒体", compact ? 13.5f : 15f, TITLE, true);
        mMirMediaTitle.setMaxLines(2);
        mMirMediaTitle.setEllipsize(TextUtils.TruncateAt.END);
        mMirMediaTitle.setPadding(0, dp(ctx, 3), 0, 0);
        mediaCard.addView(mMirMediaTitle);

        mMirMediaSub = makeMirLabel(ctx, "", compact ? 11.5f : 12.5f, SUB, false);
        mMirMediaSub.setMaxLines(2);
        mMirMediaSub.setEllipsize(TextUtils.TruncateAt.END);
        mMirMediaSub.setPadding(0, dp(ctx, 2), 0, 0);
        mediaCard.addView(mMirMediaSub);

        LinearLayout mediaBtns = mediaButtons = new LinearLayout(ctx);
        mediaBtns.setOrientation(LinearLayout.HORIZONTAL);
        mediaBtns.setPadding(0, dp(ctx, 6), 0, 0);
        TextView btnPrev = makeMirPillBtn(ctx, "上一曲", HyperUi.CHIP_INACTIVE, TITLE, compact);
        btnPrev.setOnClickListener(v -> sendMirMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS));
        TextView btnPlay = makeMirPillBtn(ctx, "播放/暂停", HyperUi.HYPER_BLUE, 0xFFF8FAFC, compact);
        btnPlay.setOnClickListener(v -> sendMirMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        TextView btnNext = makeMirPillBtn(ctx, "下一曲", HyperUi.CHIP_INACTIVE, TITLE, compact);
        btnNext.setOnClickListener(v -> sendMirMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT));
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p1.rightMargin = dp(ctx, 4);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.25f);
        p2.rightMargin = dp(ctx, 4);
        mediaBtns.addView(btnPrev, p1);
        mediaBtns.addView(btnPlay, p2);
        mediaBtns.addView(btnNext, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        mediaCard.addView(mediaBtns);
        return mediaCard;
    }

    private boolean external() {
        Display actual = getDisplay();
        return isAttachedToWindow() && actual != null && expected.getDisplayId() == actual.getDisplayId()
                && NativeOutput.isDesktop(getContext(), actual);
    }

    private void adjustMirVolume(int dir) {
        if (mAm == null || !external()) { refresh(); return; }
        try {
            if (!mAm.isVolumeFixed()) mAm.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0);
        } catch (RuntimeException denied) { reportError("系统未允许调整音量"); }
        refresh();
    }

    private void sendMirMediaKey(int keyCode) {
        if (mAm == null || !external()) { refresh(); return; }
        try {
            mAm.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
            mAm.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
        } catch (RuntimeException denied) { reportError("系统未允许发送播放按键"); }
        refresh();
    }

    private void reportError(String message) {
        actionError = message;
        errorUntil = SystemClock.uptimeMillis() + 3000;
    }

    private static void enableRow(LinearLayout row, boolean enabled) {
        row.setAlpha(enabled ? 1f : .5f);
        for (int i = 0; i < row.getChildCount(); i++) row.getChildAt(i).setEnabled(enabled);
    }

    private void refresh() {
        boolean available = external() && mAm != null;
        boolean volumeOk = false, mediaOk = false;
        if (available) {
            try {
                int stream = AudioManager.STREAM_MUSIC;
                int level = mAm.getStreamVolume(stream), max = mAm.getStreamMaxVolume(stream);
                int min = mAm.getStreamMinVolume(stream);
                boolean muted = mAm.isStreamMute(stream), fixed = mAm.isVolumeFixed();
                mMirAudioSub.setText("当前 " + level + " / " + max + (muted ? " · 已静音" : "") + (fixed ? " · 固定音量，不可调节" : ""));
                muteButton.setText(muted ? "取消静音" : "静音");
                mMirVolProg.setMax(Math.max(1, max - min));
                mMirVolProg.setProgress(Math.max(0, level - min));
                volumeOk = true;
                enableRow(volumeButtons, !fixed);
            } catch (RuntimeException ignored) { /* Report unavailable below. */ }
            try {
                long now = SystemClock.uptimeMillis();
                if (now - lastTelemetryMs >= 1400L) {
                    lastTelemetryMs = now;
                    SystemBridgeClient.queryTelemetry(getContext(), t -> {
                        if (!isAttachedToWindow()) return;
                        lastTelemetry = t;
                        applyTelemetry(available);
                    });
                }
                applyTelemetry(available);
                mediaOk = true;
            } catch (RuntimeException ignored) { /* Report unavailable below. */ }
        }
        if (!volumeOk) {
            mMirAudioRoute.setText("媒体音量");
            mMirAudioSub.setText(available ? "无法读取媒体音量" : "外屏或音频服务不可用");
            mMirVolProg.setProgress(0);
            enableRow(volumeButtons, false);
        }
        mMirVolProg.setVisibility(volumeOk ? VISIBLE : INVISIBLE);
        if (!mediaOk) {
            mMirMediaTitle.setText("播放状态不可用");
            mMirMediaSub.setText(available ? "无法读取媒体活动" : "外屏或音频服务不可用");
        } else if (SystemClock.uptimeMillis() < errorUntil) {
            mMirMediaSub.setText(actionError);
        }
        enableRow(mediaButtons, mediaOk);
    }

    private void applyTelemetry(boolean available) {
        if (!available || !isAttachedToWindow()) return;
        SystemBridgeClient.Telemetry t = lastTelemetry;
        if (t != null && t.valid && !t.audioRoute.isEmpty()) {
            mMirAudioRoute.setText("输出: " + t.audioRoute);
        } else {
            mMirAudioRoute.setText("媒体音量");
        }
        if (t != null && t.valid && (!t.mediaTitle.isEmpty() || !t.mediaAppLabel.isEmpty())) {
            boolean playing = t.mediaState == PlaybackState.STATE_PLAYING;
            mMirMediaBadge.setText(playing ? "正在播放" : "已暂停");
            mMirMediaTitle.setText(t.mediaTitle.isEmpty() ? t.mediaAppLabel : t.mediaTitle);
            StringBuilder sub = new StringBuilder();
            if (!t.mediaArtist.isEmpty()) sub.append(t.mediaArtist);
            if (!t.mediaAppLabel.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(t.mediaAppLabel);
            }
            if (sub.length() == 0) sub.append(playing ? "媒体会话控制" : "已连接媒体会话");
            mMirMediaSub.setText(sub.toString());
        } else {
            boolean active = mAm != null && mAm.isMusicActive();
            mMirMediaBadge.setText("媒体播放");
            mMirMediaTitle.setText(active ? "检测到媒体音频活动" : "未检测到正在播放的应用");
            mMirMediaSub.setText(active ? "播放按键由系统分发" : "可尝试恢复播放；如无响应，请先打开播放器。");
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow()) return;
            refresh();
            postDelayed(this, 1000);
        }
    };
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); tick.run(); }
    @Override protected void onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow(); }
}
