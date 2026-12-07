package com.sukisu.nova.dirtyfrag

import android.content.Context
import com.li.CoreSU.LicenseBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Card-key session handling, mirroring DirtyFrag's `MainActivity.tryAutoFillOrShowGate`
 * and `LicenseDialogFragment` order of operations:
 *
 *  1. a stored key is re-verified against network time before it is trusted,
 *  2. success calls `LicenseGate.grant(expire, ntscNow)` — never a bare flag,
 *     because `isGranted()` refuses when the time base was never set,
 *  3. expiry clears both caches so a dead key is not retried forever.
 *
 * Verification always runs on IO: it performs an HTTPS HEAD to the national
 * time service and is not something to run on the main thread.
 */
object LicenseSession {

    sealed interface ActivateResult {
        data class Ok(val expireMs: Long) : ActivateResult
        data class Fail(val reason: String) : ActivateResult
    }

    /** Re-validates a cached card key. Returns true when the gate is now open. */
    suspend fun restore(context: Context): Boolean = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        LicenseBridge.initStorage(ctx)

        if (LicenseBridge.isGranted()) return@withContext true

        val key = LicenseBridge.readExternalCardKey(ctx)
            ?: LicenseBridge.readCache()?.cardKey
            ?: return@withContext false

        val ntscNow = LicenseBridge.fetchNetworkTime()
        if (ntscNow <= 0) return@withContext false

        val v = LicenseBridge.verifyWithTime(ctx, key, ntscNow)
        if (LicenseBridge.cardKeyIsOk(v.r)) {
            LicenseBridge.grantAfterVerify(v.exp, ntscNow)
            return@withContext LicenseBridge.isGranted()
        }
        if (LicenseBridge.cardKeyIsExpired(v.r)) {
            LicenseBridge.clearCache()
            LicenseBridge.clearExternalCache(ctx)
        }
        false
    }

    /**
     * Activates a freshly typed card key.
     *
     * @param cardKey the 24-character key exactly as the user typed it.
     */
    suspend fun activate(context: Context, cardKey: String): ActivateResult =
        withContext(Dispatchers.IO) {
            val ctx = context.applicationContext
            LicenseBridge.initStorage(ctx)

            val ntscNow = LicenseBridge.fetchNetworkTime()
            if (ntscNow <= 0) {
                return@withContext ActivateResult.Fail("无法获取网络时间，请检查网络后重试")
            }

            val v = LicenseBridge.verifyWithTime(ctx, cardKey, ntscNow)
            when {
                LicenseBridge.cardKeyIsOk(v.r) -> {
                    LicenseBridge.grantAfterVerify(v.exp, ntscNow)
                    val activateMs = System.currentTimeMillis()
                    LicenseBridge.writeCache(cardKey, activateMs)
                    LicenseBridge.writeExternalCardKey(ctx, cardKey, activateMs)
                    ActivateResult.Ok(v.exp)
                }

                LicenseBridge.cardKeyIsExpired(v.r) -> {
                    LicenseBridge.clearCache()
                    LicenseBridge.clearExternalCache(ctx)
                    ActivateResult.Fail("卡密已过期")
                }

                else -> ActivateResult.Fail("卡密无效或格式不对")
            }
        }
}
