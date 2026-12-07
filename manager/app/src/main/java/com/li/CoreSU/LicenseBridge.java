package com.li.CoreSU;

import android.content.Context;

/**
 * Public seam for the manager UI.
 *
 * <p>{@link LicenseGate#grant} and {@link LicenseGate#reset} are package-private
 * on purpose: authorization state may only be written by the code that owns the
 * card-key rules. The Compose settings screen lives in another package, so it
 * goes through here instead of reaching into those methods.
 */
public final class LicenseBridge {

    private LicenseBridge() {}

    public static LicenseGate.V verify(Context ctx, String cardKey) {
        return LicenseGate.verify(ctx, cardKey);
    }

    /** Call only after {@link #verify} returned OK. */
    public static void grantAfterVerify(long expireMs, long ntscNow) {
        LicenseGate.grant(expireMs, ntscNow);
    }

    public static boolean isGranted() {
        return LicenseGate.isGranted();
    }

    public static long expireMs() {
        return LicenseGate.expireMs();
    }

    public static void reset() {
        LicenseGate.reset();
    }

    public static void initStorage(Context ctx) {
        LicenseCache.init(ctx);
    }

    public static LicenseCache.Entry readCache() {
        return LicenseCache.read();
    }

    public static boolean writeCache(String cardKey, long activateMs) {
        return LicenseCache.write(cardKey, activateMs);
    }

    public static void clearCache() {
        LicenseCache.clear();
    }

    public static long fetchNetworkTime() {
        return NtscTimeClient.fetch();
    }

    /** Card key that survives a data wipe; re-applied before authorizing. */
    public static String readExternalCardKey(Context ctx) {
        ExternalCache.Entry entry = ExternalCache.read(ctx);
        return entry == null ? null : entry.cardKey;
    }

    public static void writeExternalCardKey(Context ctx, String cardKey, long activateMs) {
        ExternalCache.write(ctx, cardKey, activateMs);
    }

    public static void clearExternalCache(Context ctx) {
        ExternalCache.clear(ctx);
    }

    /**
     * Card-key check against a caller-supplied network time. Kept separate from
     * {@link LicenseGate#verify} because the caller needs to know whether the
     * failure was expiry (clear the cache) or an unreadable clock (retry later).
     */
    public static CardKeyManager.V verifyWithTime(Context ctx, String cardKey, long ntscNow) {
        return CardKeyManager.verify(ctx, cardKey, ntscNow);
    }

    public static boolean cardKeyIsOk(CardKeyManager.R result) {
        return result == CardKeyManager.R.OK;
    }

    public static boolean cardKeyIsExpired(CardKeyManager.R result) {
        return result == CardKeyManager.R.EXPIRED;
    }
}
