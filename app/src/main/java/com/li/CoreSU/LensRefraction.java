package com.li.CoreSU;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;

/**
 * The refractive lens from SukiSU Nova's {@code ui/component/liquid/Lens.kt}, kept in its own class
 * so that {@link GlassCard} never references {@link RuntimeShader} directly: on API 32 the verifier
 * would reject that field and crash the view before any shader could be skipped.
 *
 * <p>Both shader bodies are copied verbatim ({@code ROUNDED_RECT_REFRACTION_SHADER} and
 * {@code ROUNDED_RECT_REFRACTION_WITH_DISPERSION_SHADER}), including the {@code ROUNDED_RECT_SDF}
 * prelude and the {@code circleMap} displacement curve. {@code Lens.kt:28} picks the dispersion
 * variant only when {@code chromaticAberration > 0f}, so the two are kept apart here as well.
 *
 * <p>The sampling padding follows {@code Lens.kt:22-24}: {@code padding = max(padding,
 * refractionAmount)}, and the uniforms are offset by it ({@code Lens.kt:52}). Without that the
 * refracted coordinates would fall outside the source bitmap and smear at the edges.
 */
@android.annotation.TargetApi(33)
final class LensRefraction {

    private static final String SDF = String.join("\n",
            "float radiusAt(float2 coord, float4 radii) {",
            "    if (coord.x >= 0.0) {",
            "        if (coord.y <= 0.0) return radii.y;",
            "        else return radii.z;",
            "    } else {",
            "        if (coord.y <= 0.0) return radii.x;",
            "        else return radii.w;",
            "    }",
            "}",
            "float sdRoundedRect(float2 coord, float2 halfSize, float radius) {",
            "    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));",
            "    float outside = length(max(cornerCoord, 0.0)) - radius;",
            "    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);",
            "    return outside + inside;",
            "}",
            "float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {",
            "    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));",
            "    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {",
            "        return sign(coord) * normalize(max(cornerCoord, 0.0));",
            "    } else {",
            "        float gradX = step(cornerCoord.y, cornerCoord.x);",
            "        return sign(coord) * float2(gradX, 1.0 - gradX);",
            "    }",
            "}");

    private static final String HEAD = String.join("\n",
            "uniform shader content;",
            "",
            "uniform float2 size;",
            "uniform float2 offset;",
            "uniform float4 cornerRadii;",
            "uniform float refractionHeight;",
            "uniform float refractionAmount;",
            "uniform float depthEffect;");

    private static final String BODY = String.join("\n",
            SDF,
            "",
            "float circleMap(float x) {",
            "    return 1.0 - sqrt(1.0 - x * x);",
            "}",
            "",
            "half4 main(float2 coord) {",
            "    float2 halfSize = size * 0.5;",
            "    float2 centeredCoord = (coord + offset) - halfSize;",
            "    float radius = radiusAt(centeredCoord, cornerRadii);",
            "",
            "    float sd = sdRoundedRect(centeredCoord, halfSize, radius);",
            "    if (-sd >= refractionHeight) {",
            "        return content.eval(coord);",
            "    }",
            "    sd = min(sd, 0.0);",
            "",
            "    float d = circleMap(1.0 - -sd / refractionHeight) * refractionAmount;",
            "    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));",
            "    float2 grad = normalize(gradSdRoundedRect(centeredCoord, halfSize, gradRadius)"
                    + " + depthEffect * normalize(centeredCoord));",
            "",
            "    float2 refractedCoord = coord + d * grad;");

    /** ROUNDED_RECT_REFRACTION_SHADER - the default path, chromaticAberration == 0f. */
    private static final String SHADER_PLAIN = String.join("\n", HEAD, "", BODY,
            "    return content.eval(refractedCoord);",
            "}");

    /** ROUNDED_RECT_REFRACTION_WITH_DISPERSION_SHADER - seven-sample spectral split. */
    private static final String SHADER_DISPERSION = String.join("\n", HEAD,
            "uniform float chromaticAberration;", "", BODY,
            "    float dispersionIntensity = chromaticAberration"
                    + " * ((centeredCoord.x * centeredCoord.y) / (halfSize.x * halfSize.y));",
            "    float2 dispersedCoord = d * grad * dispersionIntensity;",
            "",
            "    half4 color = half4(0.0);",
            "    half4 red = content.eval(refractedCoord + dispersedCoord);",
            "    color.r += red.r / 3.5;",
            "    color.a += red.a / 7.0;",
            "    half4 orange = content.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));",
            "    color.r += orange.r / 3.5;",
            "    color.g += orange.g / 7.0;",
            "    color.a += orange.a / 7.0;",
            "    half4 yellow = content.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));",
            "    color.r += yellow.r / 3.5;",
            "    color.g += yellow.g / 3.5;",
            "    color.a += yellow.a / 7.0;",
            "    half4 green = content.eval(refractedCoord);",
            "    color.g += green.g / 3.5;",
            "    color.a += green.a / 7.0;",
            "    half4 cyan = content.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));",
            "    color.g += cyan.g / 3.5;",
            "    color.b += cyan.b / 3.0;",
            "    color.a += cyan.a / 7.0;",
            "    half4 blue = content.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));",
            "    color.b += blue.b / 3.0;",
            "    color.a += blue.a / 7.0;",
            "    half4 purple = content.eval(refractedCoord - dispersedCoord);",
            "    color.r += purple.r / 7.0;",
            "    color.b += purple.b / 3.0;",
            "    color.a += purple.a / 7.0;",
            "    return color;",
            "}");

    private static RuntimeShader plainShader;
    private static RuntimeShader dispersionShader;
    private static final Matrix MATRIX = new Matrix();
    private static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF VIEW = new RectF();
    private static final RectF SRC_F = new RectF();
    private static final Rect SRC_I = new Rect();
    private static boolean broken;

    private LensRefraction() {}

    /** True when this build can run the shader at all. */
    static boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !broken;
    }

    /**
     * Draws the refracted slice of {@code soft} that sits behind the card at ({@code left},
     * {@code top}) with the size {@code w x h}.
     *
     * @param scale     {@code soft} pixels per screen pixel (see {@link BlurSource#softScale()})
     * @param corner    uniform corner radius in pixels - the shape is a rounded rect
     * @param height    refraction band width in pixels ({@code Lens.kt:14})
     * @param amount    displacement depth in pixels ({@code Lens.kt:15})
     * @param depth     {@code depthEffect} ({@code Lens.kt:16})
     * @param chromatic {@code chromaticAberration} ({@code Lens.kt:17}); 0 uses the plain shader
     */
    static boolean draw(Canvas canvas, Bitmap soft, float scale, int left, int top, int w, int h,
                        float corner, float height, float amount, boolean depth, float chromatic) {
        if (!supported() || soft == null || soft.isRecycled()) return false;
        if (height <= 0f || amount <= 0f) return false;
        try {
            RuntimeShader shader;
            if (chromatic > 0f) {
                if (dispersionShader == null) dispersionShader = new RuntimeShader(SHADER_DISPERSION);
                shader = dispersionShader;
            } else {
                if (plainShader == null) plainShader = new RuntimeShader(SHADER_PLAIN);
                shader = plainShader;
            }

            // Lens.kt:22 - the backdrop must be sampled at least refractionAmount beyond the bounds.
            final float pad = amount;
            final float sx = left * scale;
            final float sy = top * scale;
            SRC_I.set(Math.round(sx - pad * scale), Math.round(sy - pad * scale),
                    Math.round(sx + (w + pad) * scale), Math.round(sy + (h + pad) * scale));
            SRC_I.intersect(0, 0, soft.getWidth(), soft.getHeight());
            if (SRC_I.isEmpty()) return false;

            BitmapShader content = new BitmapShader(soft, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            SRC_F.set(SRC_I);
            VIEW.set(-pad, -pad, w + pad, h + pad);
            MATRIX.setRectToRect(SRC_F, VIEW, Matrix.ScaleToFit.FILL);
            content.setLocalMatrix(MATRIX);

            shader.setInputShader("content", content);
            shader.setFloatUniform("size", (float) w, (float) h);
            shader.setFloatUniform("offset", 0f, 0f);
            shader.setFloatUniform("cornerRadii", corner, corner, corner, corner);
            shader.setFloatUniform("refractionHeight", height);
            shader.setFloatUniform("refractionAmount", -amount);
            shader.setFloatUniform("depthEffect", depth ? 1f : 0f);
            if (chromatic > 0f) shader.setFloatUniform("chromaticAberration", chromatic);

            PAINT.setShader(shader);
            canvas.drawRect(0f, 0f, w, h, PAINT);
            PAINT.setShader(null);
            return true;
        } catch (Throwable t) {
            broken = true;
            plainShader = null;
            dispersionShader = null;
            PAINT.setShader(null);
            return false;
        }
    }
}
