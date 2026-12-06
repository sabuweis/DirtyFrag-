package com.li.CoreSU;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.style.ReplacementSpan;

/**
 * Rounded pill around the version digits in the page title ("CoreSU 1.11").
 *
 * <p>Deliberately static now: the upstream "grows into a lime Update available
 * pill" behaviour belonged to the GitHub release check, which this build does
 * not do. What is left is the visual: a soft accent container with the digits
 * in accent ink.
 */
public class VersionPillSpan extends ReplacementSpan {

    private final float scale;      // version text size relative to the title
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private int bgColor = Palette.SAKURA_CONT;
    private int fgColor = Palette.SAKURA_DEEP;
    private float progress;         // kept for API compatibility, unused

    public VersionPillSpan(float scale) {
        this.scale = scale;
    }

    /** Recolour from the accent picker. */
    public void setColors(int bg, int fg) {
        bgColor = bg;
        fgColor = fg;
    }

    public void setProgress(float p) {
        progress = Math.max(0f, Math.min(1f, p));
    }

    @Override
    public int getSize(Paint paint, CharSequence text, int start, int end,
                       Paint.FontMetricsInt fm) {
        textPaint.set(paint);
        textPaint.setTextSize(paint.getTextSize() * scale);
        float padX = paint.getTextSize() * 0.26f;
        return (int) (textPaint.measureText(text, start, end) + 2 * padX);
    }

    @Override
    public void draw(Canvas canvas, CharSequence text, int start, int end,
                     float x, int top, int bottom, int baseline, Paint paint) {
        textPaint.set(paint);
        textPaint.setTextSize(paint.getTextSize() * scale);

        float padX = paint.getTextSize() * 0.26f;
        float capSmall = textPaint.getTextSize() * 0.7f;
        float padY = capSmall * 0.42f;
        float pillH = capSmall + 2 * padY;

        float capHeight = paint.getTextSize() * 0.7f;
        float lineCenter = baseline - capHeight * 0.85f;
        float pillTop = lineCenter - pillH / 2f;
        float pillW = textPaint.measureText(text, start, end) + 2 * padX;

        bgPaint.setColor(bgColor);
        rect.set(x, pillTop, x + pillW, pillTop + pillH);
        canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, bgPaint);

        textPaint.setColor(fgColor);
        canvas.drawText(text, start, end, x + padX, lineCenter + capSmall / 2f, textPaint);
    }
}
