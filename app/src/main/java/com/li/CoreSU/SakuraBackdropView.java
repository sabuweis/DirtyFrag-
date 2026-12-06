package com.li.CoreSU;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * The page backdrop: a light wash of accent-tinted blobs plus a faint grain.
 *
 * <p>It also owns the <em>blurred</em> copy of itself ({@link #softBackdrop()}):
 * the blobs are drawn once into a 1/6-size bitmap and box-blurred, so
 * {@link GlassCard} can sample "what is behind me" and fake a real gaussian
 * frost without RenderEffect (which can only blur a view's own content) and
 * without PixelCopy (which is per-frame and misaligns while scrolling).
 */
public class SakuraBackdropView extends View implements BlurSource {

    private static final float SOFT_SCALE = 0.18f;

    /**
     * Vibrancy.kt:12-16 - colorControls(brightness = 0f, contrast = 1f, saturation = 1.5f), the
     * colour pass SukiSU runs on every backdrop before the glass sits on top of it.
     */
    private static final float VIBRANCY_SATURATION = 1.5f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grain = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Bitmap soft;
    private int softAccent = -1;
    private Bitmap noise;

    public SakuraBackdropView(Context c) { this(c, null); }

    public SakuraBackdropView(Context c, AttributeSet a) { this(c, a, 0); }

    public SakuraBackdropView(Context c, AttributeSet a, int defStyle) {
        super(c, a, defStyle);
        setWillNotDraw(false);
        grain.setShader(null);
    }

    // ---- BlurSource --------------------------------------------------------

    @Override
    public Bitmap softBackdrop() {
        int accent = Palette.accent(getContext());
        if (soft == null || accent != softAccent) buildSoft(accent);
        return soft;
    }

    @Override
    public float softScale() {
        return SOFT_SCALE;
    }

    /** Called when the palette changes so the frozen copy is rebuilt on demand. */
    public void onPaletteChanged() {
        soft = null;
        softAccent = -1;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        soft = null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paintScene(canvas, 1f);
        paintGrain(canvas);
    }

    // ---- scene -------------------------------------------------------------

    /** Draws the gradient + blobs. {@code scale} == 1 for the screen, the shrink
     *  factor when filling the low-resolution blur buffer. */
    private void paintScene(Canvas canvas, float scale) {
        final float w = getWidth() * scale;
        final float h = getHeight() * scale;
        if (w <= 0 || h <= 0) return;

        Context ctx = getContext();
        int accent = Palette.accent(ctx);

        int top = Palette.mix(Palette.BG_BASE, accent, 0.06f);
        int bottom = Palette.mix(Palette.BG_BASE, Palette.SAKURA_CONT, 0.55f);

        fill.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                new int[]{top, Palette.BG_BASE, bottom},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, fill);
        fill.setShader(null);

        blob(canvas, w * 0.86f, h * 0.06f, w * 1.05f, Palette.withAlpha(accent, 0.34f));
        blob(canvas, w * 0.10f, h * 0.20f, w * 0.85f, Palette.withAlpha(0xFFA25AF6, 0.13f));
        blob(canvas, w * 0.92f, h * 0.62f, w * 0.95f, Palette.withAlpha(0xFFF65A06, 0.10f));
        blob(canvas, w * 0.04f, h * 0.95f, w * 1.00f, Palette.withAlpha(accent, 0.22f));

        // Diagonal sheen - keeps the very top of the page from going flat.
        fill.setShader(new LinearGradient(0, 0, w, h * 0.5f,
                new int[]{0x33FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, fill);
        fill.setShader(null);
    }

    private void blob(Canvas canvas, float cx, float cy, float r, int color) {
        fill.setShader(new RadialGradient(cx, cy, Math.max(1f, r),
                new int[]{color, Palette.withAlpha(color, 0f)},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, Math.max(1f, r), fill);
        fill.setShader(null);
    }

    /** ~2% grain: without it the flat gradients band on AMOLED panels. */
    private void paintGrain(Canvas canvas) {
        if (noise == null) noise = makeNoise();
        if (grain.getShader() == null) {
            grain.setShader(new android.graphics.BitmapShader(noise,
                    Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        }
        canvas.drawRect(0, 0, getWidth(), getHeight(), grain);
    }

    private static Bitmap makeNoise() {
        final int n = 64;
        int[] px = new int[n * n];
        java.util.Random rnd = new java.util.Random(0xC0FFEE);
        for (int i = 0; i < px.length; i++) {
            int v = rnd.nextInt(255);
            int a = 6 + rnd.nextInt(7);
            px[i] = (a << 24) | (v << 16) | (v << 8) | v;
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
    }

    // ---- low-frequency copy ------------------------------------------------

    private void buildSoft(int accent) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        int bw = Math.max(16, Math.round(w * SOFT_SCALE));
        int bh = Math.max(16, Math.round(h * SOFT_SCALE));
        Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.scale(SOFT_SCALE, SOFT_SCALE);
        paintScene(c, SOFT_SCALE);
        // SukiSU's pill blurs at PillProgressiveBlurRadius = 22f
        // (FloatingBottomBar.kt:126). At SOFT_SCALE 0.18 that is ~11px in the
        // buffer; two box passes of radius 5 land on the same sigma. The old
        // radius-2 pair only reached ~10dp and read as a smear, not glass.
        boxBlur(bmp, 5);
        boxBlur(bmp, 5);
        applyVibrancy(bmp);

        Bitmap old = soft;
        soft = bmp;
        softAccent = accent;
        if (old != null && !old.isRecycled()) old.recycle();
    }

    /**
     * Saturation pass matching {@code colorControls(saturation = 1.5f)}. The bitmap is copied first:
     * drawing a bitmap onto the canvas that owns its own pixels is undefined on hardware layers.
     */
    private static void applyVibrancy(Bitmap bmp) {
        Bitmap copy = bmp.copy(Bitmap.Config.ARGB_8888, false);
        if (copy == null) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(VIBRANCY_SATURATION);
        p.setColorFilter(new ColorMatrixColorFilter(cm));
        new Canvas(bmp).drawBitmap(copy, 0f, 0f, p);
        copy.recycle();
    }

    /** In-place separable box blur; cheap because the buffer is 1/30 of screen. */
    static void boxBlur(Bitmap bmp, int radius) {
        final int w = bmp.getWidth(), h = bmp.getHeight();
        final int n = w * h;
        int[] src = new int[n];
        int[] dst = new int[n];
        bmp.getPixels(src, 0, w, 0, 0, w, h);

        int div = radius * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int r = 0, g = 0, b = 0, a = 0;
            for (int i = -radius; i <= radius; i++) {
                int p = src[row + Math.min(w - 1, Math.max(0, i))];
                a += (p >>> 24); r += (p >> 16) & 0xFF; g += (p >> 8) & 0xFF; b += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                dst[row + x] = ((a / div) << 24) | ((r / div) << 16) | ((g / div) << 8) | (b / div);
                int out = src[row + Math.min(w - 1, Math.max(0, x - radius))];
                int in = src[row + Math.min(w - 1, Math.max(0, x + radius + 1))];
                a += ((in >>> 24) - (out >>> 24));
                r += (((in >> 16) & 0xFF) - ((out >> 16) & 0xFF));
                g += (((in >> 8) & 0xFF) - ((out >> 8) & 0xFF));
                b += ((in & 0xFF) - (out & 0xFF));
            }
        }
        java.util.Arrays.fill(src, 0);
        for (int x = 0; x < w; x++) {
            int r = 0, g = 0, b = 0, a = 0;
            for (int i = -radius; i <= radius; i++) {
                int p = dst[Math.min(h - 1, Math.max(0, i)) * w + x];
                a += (p >>> 24); r += (p >> 16) & 0xFF; g += (p >> 8) & 0xFF; b += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                src[y * w + x] = ((a / div) << 24) | ((r / div) << 16) | ((g / div) << 8) | (b / div);
                int out = dst[Math.min(h - 1, Math.max(0, y - radius)) * w + x];
                int in = dst[Math.min(h - 1, Math.max(0, y + radius + 1)) * w + x];
                a += ((in >>> 24) - (out >>> 24));
                r += (((in >> 16) & 0xFF) - ((out >> 16) & 0xFF));
                g += (((in >> 8) & 0xFF) - ((out >> 8) & 0xFF));
                b += ((in & 0xFF) - (out & 0xFF));
            }
        }
        bmp.setPixels(src, 0, w, 0, 0, w, h);
    }
}
