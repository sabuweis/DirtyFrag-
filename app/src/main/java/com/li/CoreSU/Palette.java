package com.li.CoreSU;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Single source of truth for the light "sakura glass" palette plus the three
 * user-facing appearance knobs (accent, backdrop style, glass strength).
 *
 * Everything is stored in the device-protected {@code dfroot} preferences - the
 * same file the exploit side already uses - so the look survives a reinstall of
 * the UI layer and is readable before the user unlocks the device.
 */
public final class Palette {

    private Palette() {}

    // ---- ink ---------------------------------------------------------------
    public static final int INK        = 0xFF1B1A1C;
    public static final int SUB        = 0xFF6F6A70;
    public static final int FAINT      = 0xFF9A949A;
    public static final int WHITE      = 0xFFFFFFFF;
    public static final int TRACK_OFF  = 0xFFE9E4E7;
    public static final int DIVIDER    = 0x14000000;
    public static final int HAIRLINE   = 0x59FFFFFF;

    // ---- state -------------------------------------------------------------
    public static final int OK         = 0xFF2FA36B;
    public static final int WARN       = 0xFFE3A008;
    public static final int DANGER     = 0xFFE0453F;

    // ---- sakura ------------------------------------------------------------
    public static final int SAKURA       = 0xFFFF9CA8;
    public static final int SAKURA_DEEP  = 0xFFE8506F;
    public static final int SAKURA_CONT  = 0xFFFFE3E8;
    public static final int SAKURA_LIT   = 0xFFF6D2DA;
    public static final int BG_BASE      = 0xFFFDF9FB;

    /** Accent presets offered in settings. Index 0 is the default. */
    public static final int[] ACCENTS      = {0xFFFF8FA3, 0xFFE8506F, 0xFFA25AF6, 0xFF068AFF};
    public static final int[] ACCENTS_DEEP = {0xFFE8506F, 0xFFB92F4C, 0xFF7A34D6, 0xFF0468C4};
    public static final String[] ACCENT_NAMES = {"软樱", "浓樱", "薰衣草", "天蓝"};

    /** Backdrop styles: soft light blobs, flat paper, (2 = user pick, unused). */

    /**
     * Glass strengths: white scrim alpha over the refracted backdrop. The middle step is SukiSU's
     * LocalCardBackgroundAlpha = 0.6f (Theme.kt:174), the value its Material cards use by default.
     */
    /** SukiSU ImageStorage: CARD_ALPHA_MIN / CARD_ALPHA_MAX / DEFAULT_CARD_ALPHA. */
    public static final int CARD_ALPHA_MIN = 10;
    public static final int CARD_ALPHA_MAX = 91;
    public static final int CARD_ALPHA_DEFAULT = 60;
    
    private static final String P = "dfroot";

    private static SharedPreferences sp(Context c) {
        Context base = c.getApplicationContext();
        return base.getSharedPreferences(P, Context.MODE_PRIVATE);
    }

    // ---- accent ------------------------------------------------------------
    public static int accentIndex(Context c) {
        return clamp(sp(c).getInt("ui_accent", 0), 0, ACCENTS.length - 1);
    }

    public static void setAccentIndex(Context c, int i) {
        sp(c).edit().putInt("ui_accent", clamp(i, 0, ACCENTS.length - 1)).apply();
    }

    public static int accent(Context c) {
        return ACCENTS[accentIndex(c)];
    }

    public static int accentDeep(Context c) {
        return ACCENTS_DEEP[accentIndex(c)];
    }

    // ---- bottom bar --------------------------------------------------------
    /** settings_floating_bottom_bar. Theme.kt defaults LocalEnableFloatingBottomBar
     *  to false, so the plain docked bar is the original default. */
    public static boolean floatingBar(Context c) {
        return sp(c).getBoolean("ui_bar_floating", false);
    }

    public static void setFloatingBar(Context c, boolean on) {
        sp(c).edit().putBoolean("ui_bar_floating", on).apply();
    }

    // ---- glass -------------------------------------------------------------
    /** settings_enable_glass: the liquid glass switch on the floating bar. Off
     *  falls back to the opaque 0.87 tint, exactly like SukiSU's BlurExt. */
    public static boolean glassEnabled(Context c) {
        return sp(c).getBoolean("ui_glass_on", true);
    }

    public static void setGlassEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean("ui_glass_on", on).apply();
    }

    /** settings_card_background_alpha, stored as a percent (10..91, default 60). */
    public static int cardAlphaPercent(Context c) {
        return clamp(sp(c).getInt("ui_card_alpha", CARD_ALPHA_DEFAULT),
                CARD_ALPHA_MIN, CARD_ALPHA_MAX);
    }

    public static void setCardAlphaPercent(Context c, int v) {
        sp(c).edit().putInt("ui_card_alpha", clamp(v, CARD_ALPHA_MIN, CARD_ALPHA_MAX)).apply();
    }

    public static float cardAlpha(Context c) {
        return cardAlphaPercent(c) / 100f;
    }

    // ---- colour maths ------------------------------------------------------
    public static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    public static int mix(int a, int b, float t) {
        if (t <= 0f) return a;
        if (t >= 1f) return b;
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF, aa = (a >>> 24);
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF, ba = (b >>> 24);
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bl = (int) (ab + (bb - ab) * t);
        int al = (int) (aa + (ba - aa) * t);
        return (al << 24) | (r << 16) | (g << 8) | bl;
    }

    public static int withAlpha(int color, float alpha) {
        int a = (int) (255f * Math.max(0f, Math.min(1f, alpha)));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    /** Blend towards white - used for washed-out disabled ink. */
    public static int lighten(int color, float amount) {
        return mix(color, WHITE, amount);
    }
}
