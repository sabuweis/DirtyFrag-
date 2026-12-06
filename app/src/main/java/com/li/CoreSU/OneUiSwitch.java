package com.li.CoreSU;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * OneUI-style switch drawn from scratch: 46x28dp pill, constant-size 21dp
 * thumb (3.5dp margin) in both states, 160ms slide + color fade.
 */
public class OneUiSwitch extends View {

    // Geometry (dp)
    private static final float TRACK_W = 46f, TRACK_H = 28f;
    private static final float THUMB_D = 21f, MARGIN = 3.5f;

    // Colors come from Palette so the switch follows the accent picker.
    private int onTrack, offTrack, onThumb, offThumb;

    private static final long ANIM_MS = 160;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final RectF thumbRect = new RectF();

    private boolean checked = false;
    private boolean enabledState = true;
    private float progress = 0f; // 0 = off, 1 = on

    private OnCheckedChangeListener listener;

    public interface OnCheckedChangeListener {
        void onCheckedChanged(OneUiSwitch view, boolean checked);
    }

    public OneUiSwitch(Context context) { this(context, null); }

    public OneUiSwitch(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClickable(true);
        setFocusable(true);
        readPalette();
    }

    private void readPalette() {
        onTrack = Palette.accent(getContext());
        offTrack = 0xFFE1DCE0;
        onThumb = 0xFFFFFFFF;
        offThumb = 0xFFFFFFFF;
    }

    /** Re-reads Palette after the accent / theme changes. */
    public void refreshColors() {
        readPalette();
        invalidate();
    }

    public void setChecked(boolean checked) {
        if (this.checked == checked) return;
        this.checked = checked;
        animateTo(checked ? 1f : 0f);
        invalidate();
    }

    public boolean isChecked() { return checked; }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        enabledState = enabled;
        invalidate();
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener l) {
        listener = l;
    }

    private void animateTo(float target) {
        animate().cancel();
        ValueAnimator a = ValueAnimator.ofFloat(progress, target);
        a.setDuration(ANIM_MS);
        a.setInterpolator(new DecelerateInterpolator());
        a.addUpdateListener(anim -> {
            progress = (float) anim.getAnimatedValue();
            invalidate();
        });
        a.start();
    }

    @Override
    public boolean performClick() {
        if (!enabledState) return false;
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        boolean next = !checked;
        setChecked(next);
        if (listener != null) listener.onCheckedChanged(this, next);
        return super.performClick();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = (int) (TRACK_W * getResources().getDisplayMetrics().density);
        int h = (int) (TRACK_H * getResources().getDisplayMetrics().density);
        setMeasuredDimension(resolveSize(w, wSpec), resolveSize(h, hSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density;
        float w = getWidth(), h = getHeight();

        // Track colors fade between states; disabled renders the OFF look.
        boolean on = checked;
        trackPaint.setColor(on ? onTrack : offTrack);
        thumbPaint.setColor(on ? onThumb : offThumb);
        int a = enabledState ? 255 : 110;
        trackPaint.setAlpha(a);
        thumbPaint.setAlpha(enabledState ? 255 : 170);

        trackRect.set(0, 0, w, h);
        canvas.drawRoundRect(trackRect, h / 2f, h / 2f, trackPaint);

        float ty = MARGIN * d;
        float txTravel = w - (THUMB_D + 2 * MARGIN) * d;
        float tx = ty + txTravel * progress;
        thumbRect.set(tx, ty, tx + THUMB_D * d, ty + THUMB_D * d);
        // 1dp contact shadow under the thumb: reads as a physical knob.
        shadowPaint.setColor(0x1F000000);
        canvas.drawRoundRect(new RectF(tx, ty + d, tx + THUMB_D * d,
                ty + THUMB_D * d + d), THUMB_D * d / 2f, THUMB_D * d / 2f, shadowPaint);
        canvas.drawRoundRect(thumbRect, THUMB_D * d / 2f, THUMB_D * d / 2f, thumbPaint);
    }
}