package com.li.CoreSU;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.PathEffect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/**
 * Backdrop decoration for the home status card, transcribed from SukiSU Nova's
 * {@code HomeMaterial.kt}.
 *
 * <p>Not installed - {@code drawDashedBorder()} (HomeMaterial.kt:481): a 2dp dashed round rect,
 * dash [8dp, 6dp], corner radius 28dp minus half the stroke, in the theme outline colour.
 *
 * <p>Working - {@code drawStatusRings()} (HomeMaterial.kt:467): four concentric circles centred
 * 36dp in from the right edge and 32dp down, 2dp strokes at 112dp and 56dp, a dashed 84dp ring
 * with dash [4dp, 8dp], and a solid 18dp dot, all at 18% of the content colour.
 *
 * <p>Children lay out on top, so the title, meta line and pill are ordinary views.
 */
public class HeroStatusView extends FrameLayout {

    private static final float CORNER_DP = 28f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float dens;

    private boolean working;
    private int tint = Palette.SUB;

    public HeroStatusView(Context c) { this(c, null); }

    public HeroStatusView(Context c, AttributeSet a) { this(c, a, 0); }

    public HeroStatusView(Context c, AttributeSet a, int defStyle) {
        super(c, a, defStyle);
        setWillNotDraw(false);
        dens = getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        ring.setStyle(Paint.Style.STROKE);
    }

    /** Working card: filled with the accent, ringed. Not installed: dashed outline only. */
    public void setWorking(boolean working) {
        this.working = working;
        invalidate();
    }

    public void setTint(int color) {
        tint = color;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        final float stroke = 2f * dens;
        final float radius = CORNER_DP * dens - stroke / 2f;
        rect.set(stroke / 2f, stroke / 2f, w - stroke / 2f, h - stroke / 2f);

        if (!working) {
            line.setStrokeWidth(stroke);
            line.setColor(tint);
            line.setPathEffect(new DashPathEffect(new float[]{8f * dens, 6f * dens}, 0f));
            canvas.drawRoundRect(rect, radius, radius, line);
            line.setPathEffect(null);
            return;
        }

        // Working: solid accent panel with the concentric status rings.
        fill.setColor(tint);
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, CORNER_DP * dens, CORNER_DP * dens, fill);

        final float cx = w - 36f * dens;
        final float cy = 32f * dens;
        final int ringColor = (Palette.WHITE & 0x00FFFFFF) | 0x2E000000; // 18% of the content colour
        ring.setStrokeWidth(stroke);
        ring.setColor(ringColor);
        canvas.drawCircle(cx, cy, 112f * dens, ring);
        ring.setPathEffect(new DashPathEffect(new float[]{4f * dens, 8f * dens}, 0f));
        canvas.drawCircle(cx, cy, 84f * dens, ring);
        ring.setPathEffect(null);
        canvas.drawCircle(cx, cy, 56f * dens, ring);
        fill.setColor(ringColor);
        canvas.drawCircle(cx, cy, 18f * dens, fill);
        ring.setPathEffect((PathEffect) null);
        ring.setColor(Color.TRANSPARENT);
    }
}
