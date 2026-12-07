package com.sukisu.nova.dirtyfrag

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.li.CoreSU.BootReceiver

/**
 * Every preference the DirtyFrag payload reads, in one place.
 *
 * All of these live in the **device-protected** store, because `bootstrap.c`
 * opens `/data/user_de/0/<package>/shared_prefs/dfroot.xml` directly while the
 * kernel helper runs during direct boot, before credential storage is unlocked.
 * Writing them through a normal context would put them in `/data/user/0/...`
 * where the payload never looks.
 *
 * Two keys have non-obvious semantics:
 *  - [DISABLE_MODULES] is inverted relative to its UI. `bootstrap.c` treats a
 *    present `disable_modules=true` as "skip module mounting", so the switch is
 *    expressed as [setModulesEnabled] and the key is *removed* when enabled
 *    rather than written as false.
 *  - [SOFT_REBOOT] is a mirror of [AUTO_SOFT_REBOOT], written immediately before
 *    a run. The exploit binary used to take this as a flag; since upstream 3.2
 *    the kernel module execs `bootstrap`, which reads it from this file.
 */
object DirtyFragSettings {

    const val PREF_NAME = "dfroot"

    const val SU_MANAGER = "su_manager"

    /**
     * true = run on the payload this APK ships (SukiSU Nova's libksud.so in our
     * own nativeLibraryDir); false = run on an externally installed manager's.
     *
     * Explicit switch rather than "su_manager empty means self", because the
     * latter cannot express "external but not chosen yet" - clearing the key
     * would silently mean "use self" again.
     */
    const val USE_BUILTIN_PAYLOAD = "use_builtin_payload"
    const val AUTO_SOFT_REBOOT = "auto_soft_reboot"
    const val SOFT_REBOOT = "soft_reboot"
    const val DISABLE_MODULES = "disable_modules"
    const val ADVANCED_LOG = "advanced_log"
    const val VR_DISARM = "vr_disarm"
    const val VR_AUTO = "vr_auto"
    const val VR_OFF = "vr_off"

    data class Snapshot(
        val autoSoftReboot: Boolean,
        val modulesEnabled: Boolean,
        val advancedLog: Boolean,
        val vrDisarm: Boolean,
        val vrAuto: Boolean,
        val autorunEnabled: Boolean,
        val useBuiltinPayload: Boolean,
    )

    private fun deContext(context: Context): Context =
        context.applicationContext.createDeviceProtectedStorageContext()

    private fun prefs(context: Context) =
        deContext(context).getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun bootComponent(context: Context) =
        ComponentName(context.applicationContext, BootReceiver::class.java)

    fun snapshot(context: Context): Snapshot {
        val sp = prefs(context)
        return Snapshot(
            autoSoftReboot = sp.getBoolean(AUTO_SOFT_REBOOT, false),
            modulesEnabled = !sp.getBoolean(DISABLE_MODULES, false),
            advancedLog = sp.getBoolean(ADVANCED_LOG, true),
            vrDisarm = sp.getBoolean(VR_DISARM, false),
            vrAuto = sp.getBoolean(VR_AUTO, true),
            autorunEnabled = isAutorunEnabled(context),
            useBuiltinPayload = sp.getBoolean(USE_BUILTIN_PAYLOAD, true),
        )
    }

    fun setUseBuiltinPayload(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(USE_BUILTIN_PAYLOAD, enabled).apply()
    }

    fun setAutoSoftReboot(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(AUTO_SOFT_REBOOT, enabled).apply()
    }

    /** Mirrors [AUTO_SOFT_REBOOT] into the key `bootstrap.c` actually reads. */
    fun mirrorSoftReboot(context: Context) {
        val enabled = prefs(context).getBoolean(AUTO_SOFT_REBOOT, false)
        prefs(context).edit().putBoolean(SOFT_REBOOT, enabled).apply()
    }

    fun setAdvancedLog(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(ADVANCED_LOG, enabled).apply()
    }

    fun setVrDisarm(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(VR_DISARM, enabled).apply()
    }

    fun setVrAuto(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(VR_AUTO, enabled).apply()
    }

    // ---- KernelSU modules ---------------------------------------------------

    /** `bootstrap.c` disables modules only when `disable_modules` is present and true. */
    fun areModulesEnabled(context: Context): Boolean =
        !prefs(context).getBoolean(DISABLE_MODULES, false)

    fun setModulesEnabled(context: Context, enabled: Boolean) {
        val edit = prefs(context).edit()
        if (enabled) {
            edit.remove(DISABLE_MODULES)
        } else {
            edit.putBoolean(DISABLE_MODULES, true)
        }
        edit.apply()
    }

    // ---- Autorun ------------------------------------------------------------

    /**
     * Autorun is the receiver's enabled state, not a preference, so a failed run
     * can switch it off from `BootReceiver` without needing the UI.
     */
    fun isAutorunEnabled(context: Context): Boolean {
        val pm = context.applicationContext.packageManager
        return when (pm.getComponentEnabledSetting(bootComponent(context))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            else -> false // manifest default is "disabled" until the user opts in
        }
    }

    fun setAutorunEnabled(context: Context, enabled: Boolean) {
        val pm = context.applicationContext.packageManager
        pm.setComponentEnabledSetting(
            bootComponent(context),
            if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            },
            PackageManager.DONT_KILL_APP,
        )
    }
}
