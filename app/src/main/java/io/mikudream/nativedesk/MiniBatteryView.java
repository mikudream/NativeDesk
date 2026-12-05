/* Extracted from ExtBridge (ee4eca4), BridgeService.MiniBatteryView. Copyright (c) 2026 ExtBridge Contributors, MIT. */
package io.mikudream.nativedesk;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

final class MiniBatteryView extends View {
    private final Paint mP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mRect = new RectF();
    private int mPct = 100;
    private boolean mCharging = false;

    MiniBatteryView(Context ctx) {
        super(ctx);
    }

    void setBattery(int pct, boolean charging) {
        if (mPct != pct || mCharging != charging) {
            mPct = pct;
            mCharging = charging;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float bodyR = w * 0.86f;
        float stroke = Math.max(1.4f, h * 0.11f);
        mP.setStyle(Paint.Style.STROKE);
        mP.setStrokeWidth(stroke);
        mP.setColor(0xFFE2E8F0);
        mRect.set(stroke, stroke, bodyR, h - stroke);
        c.drawRoundRect(mRect, h * 0.18f, h * 0.18f, mP);

        mP.setStyle(Paint.Style.FILL);
        mRect.set(bodyR + stroke * 0.5f, h * 0.30f, w - 1f, h * 0.70f);
        c.drawRoundRect(mRect, 1.5f, 1.5f, mP);

        int fillCol = mCharging ? 0xFF4ADE80 : (mPct <= 20 ? 0xFFF87171 : 0xFFE2E8F0);
        mP.setColor(fillCol);
        float pad = stroke * 1.6f;
        float avail = Math.max(0f, bodyR - pad * 2f);
        mRect.set(pad, pad, pad + avail * (mPct / 100f), h - pad);
        c.drawRoundRect(mRect, h * 0.10f, h * 0.10f, mP);
    }
}
