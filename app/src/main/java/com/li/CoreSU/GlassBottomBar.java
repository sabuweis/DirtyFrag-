package com.li.CoreSU;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Liquid-glass tab bar: one capsule that holds a sliding thumb plus two labelled
 * tabs. The thumb eases between slots instead of cross-fading, which is the
 * small detail that makes the bar feel built rather than assembled.
 */
public class GlassBottomBar extends FrameLayout {

    /**
     * FloatingBottomBar.kt:387-389 - the pill refracts its backdrop with
     * {@code refractionHeight = 24.dp, refractionAmount = 24.dp}, chromaticAberration at the
     * Lens.kt:17 default of 0f.
     */
    private static final float REFRACTION_DP = 24f;

    private final Path clipPath = new Path();
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final Paint slice = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final int[] loc = new int[2];
    private BlurSource cached;
    /** 0 resting .. 1 held, the pressProgress of FloatingBottomBar's pill. */
    private float pressProgress;
    private android.animation.ValueAnimator pressAnim;
    private final Paint pressInk = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** InnerShadow.kt on the pill; recycled with the view. */
    private final InnerShadowPainter innerShadow = new InnerShadowPainter();

    public interface OnTabSelected {
        void onTabSelected(int index);
    }

    private static final int TAB_HOME = 0;
    private static final int TAB_SETTINGS = 1;

    private final Paint capsule = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private View thumb;
    private final LinearLayout[] tabs = new LinearLayout[2];
    private final ImageView[] icons = new ImageView[2];
    private final TextView[] labels = new TextView[2];
    private int selected = TAB_HOME;
    private float slot = 0f;
    private ValueAnimator anim;
    private OnTabSelected listener;
    private boolean floating = true;

    public GlassBottomBar(Context c) { this(c, null); }

    public GlassBottomBar(Context c, AttributeSet a) { this(c, a, 0); }

    public GlassBottomBar(Context c, AttributeSet a, int defStyle) {
        super(c, a, defStyle);
        setWillNotDraw(false);
        setClipToPadding(false);
        final float d = getResources().getDisplayMetrics().density;
        int pad = Math.round(6 * d);
        setPadding(pad, pad, pad, pad);

        thumb = new View(c);
        thumb.setBackgroundResource(R.drawable.bg_tab_thumb);
        addView(thumb, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout rowRow = new LinearLayout(c);
        rowRow.setOrientation(LinearLayout.HORIZONTAL);
        rowRow.setPadding(pad, 0, pad, 0);
        addView(rowRow, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        int[] iconRes = {R.drawable.ic_home, R.drawable.ic_settings};
        String[] textRes = {"主页", "设置"};
        for (int i = 0; i < 2; i++) {
            LinearLayout item = new LinearLayout(c);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setClickable(true);
            item.setFocusable(true);

            ImageView icon = new ImageView(c);
            icon.setImageResource(iconRes[i]);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    Math.round(20 * d), Math.round(20 * d));
            item.addView(icon, ilp);

            TextView label = new TextView(c);
            label.setText(textRes[i]);
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f);
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = Math.round(3 * d);
            item.addView(label, tlp);

            final int index = i;
            item.setOnClickListener(v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                if (selected != index) select(index, true);
                if (listener != null) listener.onTabSelected(index);
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            rowRow.addView(item, lp);
            tabs[i] = item;
            icons[i] = icon;
            labels[i] = label;
        }

        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f, d));
        edge.setColor(0x40FFFFFF);
        capsule.setColor(0xD9FFFFFF);
        paintTabs();
    }

    public void setOnTabSelectedListener(OnTabSelected l) {
        listener = l;
    }

    public int getSelectedTab() {
        return selected;
    }

    public void select(int index, boolean animate) {
        selected = index == TAB_SETTINGS ? TAB_SETTINGS : TAB_HOME;
        paintTabs();
        if (anim != null) anim.cancel();
        if (!animate) {
            slot = selected;
            positionThumb(slot);
            return;
        }
        anim = ValueAnimator.ofFloat(slot, (float) selected);
        anim.setDuration(260);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        anim.addUpdateListener(a -> {
            slot = (float) a.getAnimatedValue();
            positionThumb(slot);
        });
        anim.start();
    }

    private void positionThumb(float slot) {
        if (thumb == null) return;
        int inner = getWidth() - getPaddingLeft() - getPaddingRight();
        if (inner <= 0) return;
        int slotW = inner / 2;
        LayoutParams lp = (LayoutParams) thumb.getLayoutParams();
        lp.width = slotW;
        lp.leftMargin = getPaddingLeft() + Math.round(slot * slotW);
        lp.topMargin = 0;
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        thumb.setLayoutParams(lp);
    }

    private void paintTabs() {
        for (int i = 0; i < 2; i++) {
            boolean on = i == selected;
            int tint = on ? Palette.accentDeep(getContext()) : Palette.SUB;
            icons[i].setImageTintList(ColorStateList.valueOf(tint));
            labels[i].setTextColor(tint);
            labels[i].setTypeface(null, on ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
            labels[i].setAlpha(on ? 1f : 0.86f);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        positionThumb(slot);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        floating = Palette.floatingBar(getContext());
        final float r = floating ? h / 2f : 0f;
        final float d = getResources().getDisplayMetrics().density;
        rect.set(0, 0, w, h);
        clipPath.reset();
        clipPath.addRoundRect(rect, r, r, Path.Direction.CW);

        BlurSource source = cached != null ? cached : (cached = findSource());
        final float pad = REFRACTION_DP * d;
        boolean refracted = false;
        Bitmap soft = null;
        float scale = 1f;

        canvas.save();
        canvas.clipPath(clipPath);
        soft = source != null ? source.softBackdrop() : null;
        // settings_enable_glass: off keeps the plain 0.87 tint, the same fallback
        // SukiSU's BlurExt documents for a bar without a custom background.
        if (floating && Palette.glassEnabled(getContext()) && soft != null && !soft.isRecycled()) {
            scale = source.softScale();
            getLocationInWindow(loc);
            View rootView = getRootView();
            if (rootView != null) {
                int[] rootLoc = new int[2];
                rootView.getLocationInWindow(rootLoc);
                loc[0] -= rootLoc[0];
                loc[1] -= rootLoc[1];
            }
            refracted = LensRefraction.draw(canvas, soft, scale, loc[0], loc[1], w, h, r,
                    pad, pad, false, 0f);
            if (!refracted) {
                int bx = Math.round((loc[0] - pad) * scale);
                int by = Math.round((loc[1] - pad) * scale);
                srcRect.set(bx, by, Math.round((loc[0] + w + pad) * scale),
                        Math.round((loc[1] + h + pad) * scale));
                srcRect.intersect(0, 0, soft.getWidth(), soft.getHeight());
                dstRect.set(-pad, -pad, w + pad, h + pad);
                if (!srcRect.isEmpty()) {
                    canvas.drawBitmap(soft, srcRect, dstRect, slice);
                    refracted = true;
                }
            }
        }

        // BottomBarMaterial.kt:137 - with the backdrop in place the pill tint drops to 0.5 alpha
        // so the refraction stays readable; without it, OpaqueBarTintAlpha = 0.87f (BlurExt.kt:39).
        // FloatingBottomBar.kt:483-492 - holding the pill grows a second,
        // dispersive lens on top of the resting one: refractionHeight is
        // 10.dp * progress, refractionAmount 14.dp * progress, depthEffect on
        // and chromaticAberration 0.5f. Same shader, same numbers.
        if (refracted && pressProgress > 0.01f && soft != null && !soft.isRecycled()) {
            LensRefraction.draw(canvas, soft, scale, loc[0], loc[1], w, h, r,
                    10f * d * pressProgress, 14f * d * pressProgress, true, 0.5f);
        }

        capsule.setColor(refracted ? 0x80FFFFFF : 0xDEFFFFFF);
        canvas.drawRoundRect(rect, r, r, capsule);
        // FloatingBottomBar.kt:513 - the pressed surface darkens by 3%.
        if (pressProgress > 0.01f) {
            pressInk.setColor(((int) (0x08 * pressProgress) << 24));
            canvas.drawRoundRect(rect, r, r, pressInk);
        }
        canvas.restore();

        // FloatingBottomBar.kt:507-513 - innerShadow(shape = pillShape) { InnerShadow(
        // radius = 8.dp * pressProgress, color = Black at 0.15, alpha = pressProgress) }.
        // InnerShadow's offset defaults to DpOffset(0.dp, radius) (InnerShadow.kt:31), so the
        // rim settles along the top edge - the light-from-above read on a held pill. Drawn
        // after the tint because the modifier sits above drawBackdrop in that chain.
        if (pressProgress > 0.01f) {
            final float shadowRadius = 8f * d * pressProgress;
            innerShadow.draw(canvas, clipPath, w, h, r,
                    shadowRadius, 0f, shadowRadius, 0x26000000, pressProgress);
        }

        edge.setColor(0x2E000000);
        float in = 0.5f * d;
        canvas.drawRoundRect(in, in, w - in, h - in, r - in, r - in, edge);
    }

    /** Drives pressProgress the way the pill's dampedPressAnimation does. */
    private void animatePress(float target) {
        if (pressAnim != null) pressAnim.cancel();
        pressAnim = android.animation.ValueAnimator.ofFloat(pressProgress, target);
        pressAnim.setDuration((long) (target > pressProgress ? 120 : 220));
        pressAnim.setInterpolator(target > pressProgress
                ? new android.view.animation.DecelerateInterpolator()
                : new android.view.animation.AccelerateDecelerateInterpolator());
        pressAnim.addUpdateListener(a -> {
            pressProgress = (float) a.getAnimatedValue();
            invalidate();
        });
        pressAnim.start();
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent e) {
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                animatePress(1f);
                break;
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL:
                animatePress(0f);
                break;
            default:
                break;
        }
        return super.onTouchEvent(e);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        cached = findSource();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (pressAnim != null) pressAnim.cancel();
        innerShadow.recycle();
        super.onDetachedFromWindow();
    }

    private BlurSource findSource() {
        if (getParent() instanceof BlurSource) return (BlurSource) getParent();
        ViewGroup root = (ViewGroup) getRootView();
        if (root != null) {
            View v = root.findViewById(R.id.backdrop);
            if (v instanceof BlurSource) return (BlurSource) v;
        }
        return null;
    }
}
