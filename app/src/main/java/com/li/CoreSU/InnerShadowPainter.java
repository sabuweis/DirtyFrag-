package com.li.CoreSU;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;

import java.util.Arrays;

/**
 * The inner shadow from SukiSU Nova's {@code ui/component/liquid/InnerShadow.kt}
 * (160 lines, adapted there from Kyant0/AndroidLiquidGlass).
 *
 * <p>{@code InnerShadowNode.ContentDrawScope.draw()} records one offscreen layer and
 * composites it back with a blur, in this exact order (InnerShadow.kt:99-146):
 *
 * <ol>
 *   <li>clip to the shape's outline</li>
 *   <li>fill that outline with the shadow colour - {@code drawOutline(outline, paint)}</li>
 *   <li>translate by the shadow offset and punch the same outline out again with
 *       {@code ShadowMaskPaint}, which is {@code BlendMode.Clear} (InnerShadow.kt:157).
 *       What survives is a rim of shadow colour hugging the edge opposite the
 *       offset.</li>
 *   <li>blur the whole layer by {@code radius} ({@code BlurEffect(radius, radius,
 *       TileMode.Decal)})</li>
 *   <li>draw the layer back, clipped to the same outline, at the shadow's
 *       {@code alpha}</li>
 * </ol>
 *
 * <p>{@link InnerShadow} defaults matter here: {@code offset = DpOffset(0.dp, radius)},
 * so an un-offset shadow falls straight down by its own radius. That is what gives the
 * pill its light-from-the-top look.
 *
 * <p>Compose renders the layer with a GPU {@code BlurEffect}; on the View side the same
 * software box-blur used by {@link SakuraBackdropView} stands in. Three passes of a
 * separable box blur approximate the same gaussian, so the visible result matches even
 * though the pipeline differs.
 */
final class InnerShadowPainter {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint blit = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Bitmap layer;
    private Canvas layerCanvas;
    /** Scratch buffers, kept across frames: the pill redraws every press frame. */
    private int[] px = new int[0];
    private int[] row = new int[0];

    InnerShadowPainter() {
        fill.setStyle(Paint.Style.FILL);
        clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
    }

    /**
     * Mirrors {@code InnerShadowNode.draw()}. Everything is in the host view's own
     * coordinates: the shape is a rounded rect spanning {@code (0,0)-(w,h)}.
     *
     * @param radius blur radius in px, {@code shadow.radius.toPx()} - on the pill this
     *               is {@code 8.dp * pressProgress} (FloatingBottomBar.kt:509)
     * @param offsetX/offsetY {@code shadow.offset}, defaulting to {@code (0, radius)}
     * @param color  the shadow colour, {@code Color.Black.copy(alpha = 0.15f)}
     * @param alpha  layer alpha, {@code pressProgress} on the pill
     */
    void draw(Canvas canvas, Path clip, float w, float h, float corner,
              float radius, float offsetX, float offsetY, int color, float alpha) {
        if (canvas == null || clip == null || w <= 0f || h <= 0f) return;
        if (alpha <= 0.002f) return;

        final int iw = Math.max(1, Math.round(w));
        final int ih = Math.max(1, Math.round(h));
        if (layer == null || layer.getWidth() < iw || layer.getHeight() < ih) {
            recycle();
            layer = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888);
            layerCanvas = new Canvas(layer);
        }

        // Step 1-3: fill the clipped shape, then clear the offset copy out of it.
        layer.eraseColor(0);
        layerCanvas.save();
        layerCanvas.clipPath(clip);
        fill.setColor(color);
        layerCanvas.drawRoundRect(0f, 0f, w, h, corner, corner, fill);
        layerCanvas.translate(offsetX, offsetY);
        layerCanvas.drawRoundRect(0f, 0f, w, h, corner, corner, clear);
        layerCanvas.restore();

        // Step 4: BlurEffect(radius, radius, TileMode.Decal). Decal keeps the edges
        // transparent instead of smearing the last row outward, which is why the blur
        // is applied to a transparent-background buffer.
        if (radius >= 0.5f) blur(layer, iw, ih, Math.round(radius));

        // Step 5: composite back, clipped to the same outline, at the shadow alpha.
        blit.setAlpha(Math.max(0, Math.min(255, Math.round(255f * alpha))));
        canvas.save();
        canvas.clipPath(clip);
        canvas.drawBitmap(layer, 0f, 0f, blit);
        canvas.restore();
    }

    void recycle() {
        if (layer != null && !layer.isRecycled()) layer.recycle();
        layer = null;
        layerCanvas = null;
    }

    /** Three separable box passes, the usual cheap stand-in for a gaussian. */
    private void blur(Bitmap bmp, int w, int h, int radius) {
        if (radius < 1) return;
        final int r = Math.max(1, radius / 2);
        if (row.length < Math.max(w, h)) row = new int[Math.max(w, h)];
        for (int pass = 0; pass < 3; pass++) {
            if (px.length < w * h) px = new int[w * h];
            bmp.getPixels(px, 0, w, 0, 0, w, h);
            // horizontal
            for (int y = 0; y < h; y++) {
                final int base = y * w;
                for (int x = 0; x < w; x++) row[x] = px[base + x];
                boxLine(row, w, r);
                for (int x = 0; x < w; x++) px[base + x] = row[x];
            }
            // vertical
            for (int x = 0; x < w; x++) {
                for (int y = 0; y < h; y++) row[y] = px[y * w + x];
                boxLine(row, h, r);
                for (int y = 0; y < h; y++) px[y * w + x] = row[y];
            }
            bmp.setPixels(px, 0, w, 0, 0, w, h);
        }
    }

    /**
     * One in-place sliding-window box blur over a packed ARGB line. The running sum is
     * trimmed per channel so alpha 0 stays transparent - a plain average of premultiplied
     * pixels would drag colour into the empty area.
     */
    private static void boxLine(int[] line, int n, int radius) {
        if (n <= 1) return;
        final int[] src = Arrays.copyOf(line, n);
        final int div = radius * 2 + 1;
        int sa = 0, sr = 0, sg = 0, sb = 0;
        for (int i = -radius; i <= radius; i++) {
            final int p = src[Math.min(n - 1, Math.max(0, i))];
            sa += (p >>> 24) & 0xFF;
            sr += (p >> 16) & 0xFF;
            sg += (p >> 8) & 0xFF;
            sb += p & 0xFF;
        }
        final int[] out = new int[n];
        for (int x = 0; x < n; x++) {
            out[x] = ((sa / div) << 24) | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
            final int add = src[Math.min(n - 1, x + radius + 1)];
            final int sub = src[Math.max(0, x - radius)];
            sa += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
            sr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
            sg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
            sb += (add & 0xFF) - (sub & 0xFF);
        }
        System.arraycopy(out, 0, line, 0, n);
    }
}
