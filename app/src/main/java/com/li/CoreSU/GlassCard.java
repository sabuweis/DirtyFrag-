package com.li.CoreSU;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Liquid-glass container, copied value-for-value from SukiSU Nova's Material shell:
 *
 * <ul>
 *   <li>corner radius {@code HeroShape = RoundedCornerShape(28.dp)} (HomeMaterial.kt:99)</li>
 *   <li>container alpha {@code LocalCardBackgroundAlpha = 0.6f} (Theme.kt:174), applied through
 *       {@code backgroundAwareColor()} (Theme.kt:194)</li>
 *   <li>border {@code outline.copy(alpha = 0.28f)} (HomeStatusImmersiveMaterial.kt:71)</li>
 * </ul>
 *
 * <p>The page behind the pane is refracted by {@link LensRefraction}, which carries the AGSL lens
 * shader SukiSU vendors under {@code ui/component/liquid/}. Devices that cannot run it get the
 * plain blurred slice instead.
 */
public class GlassCard extends FrameLayout {

    /** Card corner radius: HeroShape = RoundedCornerShape(28.dp). */
    private static final float CORNER_DP = 28f;

    /**
     * Refraction band and displacement depth. Copied from FloatingBottomBar.kt:388-389, the only
     * lens() call site in SukiSU: {@code refractionHeight = 24.dp}, {@code refractionAmount = 24.dp}.
     * Its chromaticAberration is left at the Lens.kt:17 default of 0f and depthEffect at false.
     */
    private static final float REFRACTION_DP = 24f;

    /** outline @ 28% - the border the immersive status card uses. */
    private static final int RIM = 0x47000000;

    private final Paint glass = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final RectF padRect = new RectF();
    private final Path clip = new Path();
    private final int[] loc = new int[2];

    private float radiusPx;
    private float dens;
    private BlurSource cached;

    public GlassCard(Context c) { this(c, null); }

    public GlassCard(Context c, AttributeSet a) { this(c, a, 0); }

    public GlassCard(Context c, AttributeSet a, int defStyle) {
        super(c, a, defStyle);
        setWillNotDraw(false);
        setClipToPadding(false);
        dens = getResources().getDisplayMetrics().density;
        radiusPx = CORNER_DP * dens;

        scrim.setColor(Palette.WHITE);

        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, dens));
        rim.setColor(RIM);
    }

    public void setGlassRadius(float px) {
        radiusPx = px;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        BlurSource source = cached != null ? cached : (cached = findSource());
        final float r = radiusPx;

        dst.set(0, 0, w, h);
        clip.reset();
        clip.addRoundRect(dst, r, r, Path.Direction.CW);

        Bitmap soft = source != null ? source.softBackdrop() : null;
        boolean liquid = Palette.glassEnabled(getContext());
        if (liquid && soft != null && !soft.isRecycled()) {
            final float scale = source.softScale();
            final float pad = REFRACTION_DP * dens;
            getLocationInWindow(loc);
            View rootView = getRootView();
            if (rootView != null) {
                int[] rootLoc = new int[2];
                rootView.getLocationInWindow(rootLoc);
                loc[0] -= rootLoc[0];
                loc[1] -= rootLoc[1];
            }

            canvas.save();
            canvas.clipPath(clip);
            if (!LensRefraction.draw(canvas, soft, scale, loc[0], loc[1], w, h, r, pad, pad,
                    false, 0f)) {
                int bx = Math.round((loc[0] - pad) * scale);
                int by = Math.round((loc[1] - pad) * scale);
                src.set(bx, by, Math.round((loc[0] + w + pad) * scale),
                        Math.round((loc[1] + h + pad) * scale));
                src.intersect(0, 0, soft.getWidth(), soft.getHeight());
                padRect.set(-pad, -pad, w + pad, h + pad);
                if (!src.isEmpty()) canvas.drawBitmap(soft, src, padRect, glass);
            }
            canvas.restore();
        }

        // Container: surfaceBright at LocalCardBackgroundAlpha.
        canvas.save();
        canvas.clipPath(clip);
        // SukiSU thins the surface tint to 0.5 the moment a backdrop sits
        // behind it (BottomBarMaterial.kt:137); 0.87 is the no-backdrop value.
        // Without that drop the blur is buried under white and the card reads
        // as a plain translucent panel.
        float tintAlpha = Palette.cardAlpha(getContext());
        if (liquid) tintAlpha = Math.min(tintAlpha, 0.5f);
        scrim.setAlpha((int) (255 * tintAlpha));
        canvas.drawRect(0, 0, w, h, scrim);
        canvas.restore();

        // Border: outline @ 28%.
        canvas.drawRoundRect(dst, r, r, rim);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        cached = findSource();
    }

    /** Nearest ancestor backdrop; falls back to the activity's {@code backdrop}. */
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
