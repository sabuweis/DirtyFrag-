package com.sukisu.nova.dirtyfrag

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.io.File

/**
 * Finds SU-manager candidates and orders them for ksud resolution.
 *
 * Ported from LSPrivilege's `ManagerScanner` — the design DirtyFrag itself says
 * its picker was rebuilt after. Unlike the older approach of listing only apps
 * that already carry `libksud.so`, every user-installed app is returned and
 * flagged with [Candidate.hasKsud], so the picker can show a manager that is
 * installed but incompatible instead of hiding it as if it were absent.
 */
object SuManagerScanner {

    const val PREF_NAME = "dfroot"
    const val PREF_SU_MANAGER = "su_manager"

    /**
     * Built-in KernelSU-family managers, priority order.
     *
     * The exploit runs `ksud late-load`, so only a manager shipping `libksud.so`
     * can actually be used. APatch is deliberately absent: it ships `libapd.so`
     * and a different daemon protocol, so listing it here would only produce a
     * permanent "incompatible" entry that can never become usable.
     */
    val BUILTIN = listOf(
        "me.weishu.kernelsu.pr",
        "me.weishu.kernelsu",
        "com.sukisu.ultra.pr",
        "com.sukisu.ultra",
        "com.resukisu.resukisu",
        "org.bakasu.bakasu",
        "com.kowx712.supermanager",
    )

    private const val DAEMON_LIB = "libksud.so"

    data class Candidate(
        val packageName: String,
        val label: String,
        val hasKsud: Boolean,
        val builtin: Boolean,
    )

    /** Returns the manager daemon binary in [nativeLibDir], or null. */
    fun findDaemonBinary(nativeLibDir: String?): File? =
        nativeLibDir?.takeIf { it.isNotBlank() }?.let { dir ->
            File(dir, DAEMON_LIB).takeIf(File::isFile)
        }

    /**
     * All user-installed apps, compatible first.
     *
     * Relies on `QUERY_ALL_PACKAGES`; if that permission is ever dropped the
     * result degrades to this app alone, so the picker must handle "no
     * candidates" as a normal state rather than an error.
     */
    @Suppress("DEPRECATION")
    fun scan(pm: PackageManager, selfPackage: String): List<Candidate> =
        pm.getInstalledPackages(0)
            .asSequence()
            .mapNotNull { pi -> pi.applicationInfo?.let { pi to it } }
            .filter { (pi, _) -> pi.packageName != selfPackage }
            .filter { (_, ai) -> (ai.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { (pi, ai) ->
                Candidate(
                    packageName = pi.packageName,
                    label = ai.loadLabel(pm).toString(),
                    hasKsud = findDaemonBinary(ai.nativeLibraryDir) != null,
                    builtin = pi.packageName in BUILTIN,
                )
            }
            .sortedWith(sortComparator())
            .toList()

    /**
     * Pure sort, extracted so it stays testable without a real PackageManager:
     * built-in managers shipping ksud first, then anything else with ksud, then
     * by label.
     */
    fun sortComparator() = compareByDescending<Candidate> { it.builtin && it.hasKsud }
        .thenByDescending { it.hasKsud }
        .thenBy { it.label.lowercase() }

    /**
     * The payload this APK ships itself.
     *
     * [scan] deliberately drops our own package because the original design
     * assumed the daemon always came from a separately installed manager. But
     * SukiSU Nova's `libksud.so` lives in *our* `nativeLibraryDir`, and that is
     * exactly what lets the "not installed" card work with no external SU app
     * present. So we have to surface ourselves as a first-class candidate.
     */
    fun selfCandidate(context: Context): Candidate {
        val ai = context.applicationInfo
        val hasKsud = findDaemonBinary(ai.nativeLibraryDir) != null
        return Candidate(
            packageName = context.packageName,
            label = "本应用内置（SukiSU Nova）",
            hasKsud = hasKsud,
            builtin = true,
        )
    }

    fun scan(context: Context): List<Candidate> =
        (listOf(selfCandidate(context)) + scan(context.packageManager, context.packageName))
            .sortedWith(sortComparator())

    private fun deContext(context: Context): Context =
        context.applicationContext.createDeviceProtectedStorageContext()

    /** Selected manager, or null when nothing (usable) is stored. */
    fun saved(context: Context): String? =
        deContext(context).getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(PREF_SU_MANAGER, null)

    /**
     * Persists the choice into the device-protected store `bootstrap.c` reads.
     * Passing null clears it, which makes the payload refuse to run.
     */
    fun save(context: Context, packageName: String?) {
        val sp = deContext(context).getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (packageName == null) {
            sp.edit().remove(PREF_SU_MANAGER).apply()
        } else {
            sp.edit().putString(PREF_SU_MANAGER, packageName).apply()
        }
    }

    /**
     * Restores the stored external choice only if that app is still installed,
     * still user installed, and still ships libksud.so; otherwise the stale key
     * is dropped so the picker can ask again.
     *
     * Note: this deliberately does *not* fall back to our own bundle. Whether we
     * run on the built-in payload or on an external manager is decided by
     * [DirtyFragSettings.USE_BUILTIN_PAYLOAD], not by whether this lookup finds
     * something - otherwise switching to "external" could never stick.
     */
    fun restore(context: Context): Candidate? {
        val stored = saved(context) ?: return null
        val match = scan(context).firstOrNull { it.packageName == stored && it.hasKsud }
        if (match == null) save(context, null)
        return match
    }

    /** Label for the settings row subtitle. */
    fun displayName(context: Context, packageName: String?): String {
        if (packageName == null) return "未选择 - 将使用本应用内置载荷"
        val candidate = scan(context).firstOrNull { it.packageName == packageName }
        if (candidate == null) return "$packageName（已卸载）"
        if (!candidate.hasKsud) return "${candidate.label}（缺少 libksud.so）"
        return "${candidate.label}  ($packageName)"
    }
}
