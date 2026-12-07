package com.sukisu.nova.dirtyfrag

import android.content.Context
import android.os.Build
import android.os.Environment
import com.li.CoreSU.ExploitRunner
import com.li.CoreSU.IReporter
import com.li.CoreSU.LicenseGate
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Bridge between the Compose home screen and DirtyFrag's [ExploitRunner].
 *
 * The runner is a blocking Java method that writes progress through an
 * [IReporter], so this holds the output as state and drives the call from IO.
 * The exit codes are the ones [ExploitRunner.run] already documents:
 * 0 success, 2 refused before the payload started, everything else is the
 * dfroot binary's own exit status.
 */
object DirtyFragController {

    enum class Phase { Idle, Running, Success, Failed, Refused }

    /** Trace file in the device-protected store; survives a kernel panic. */
    const val LOG_FILE = "last_run.log"

    /**
     * The run before last. A failed run can reboot the device, and the user can
     * only reopen the dialog by starting another run - which truncates [LOG_FILE].
     * Rotating one generation back keeps the crashed run readable.
     */
    const val PREV_LOG_FILE = "prev_run.log"

    /**
     * DEBUG ONLY. Scratch copy of the trace, written where it can be read without
     * adb or the app itself. Needs MANAGE_EXTERNAL_STORAGE; silently skipped when
     * that is not granted. Delete this constant and its three uses once the
     * payload chain works. >> REMOVE BEFORE SHIPPING <<
     */
    private const val DEBUG_LOG_DIR =
        "/storage/emulated/0/DeepSeekHarness/\u6587\u4ef6/\u9006\u5411\u7b2c\u4e09\u65b9DirtyFrag"
    private const val DEBUG_LOG_FILE = "dirtyfrag-last.log"

    data class RunOutcome(val code: Int, val message: String?)

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private val _phase = MutableStateFlow(Phase.Idle)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val _outcome = MutableStateFlow<RunOutcome?>(null)
    val outcome: StateFlow<RunOutcome?> = _outcome.asStateFlow()

    private var job: Job? = null

    /** Cheap pre-check so the home button can gate before starting a run. */
    fun hasLicense(): Boolean = LicenseGate.isGranted()

    fun isRunning(): Boolean = _phase.value == Phase.Running

    fun clearLog() {
        _log.value = emptyList()
        _outcome.value = null
        if (_phase.value != Phase.Running) _phase.value = Phase.Idle
    }

    /** Write and force the bytes onto the physical device before returning.
     *
     *  A failed run reboots the machine while the exploit sits inside init, so
     *  anything left in the page cache is lost: the file keeps its new length
     *  from the metadata update but its data area reads back as zeros. flush()
     *  only reaches the kernel; fd.sync() is what actually commits it, which is
     *  the difference between a trace we can read after the reboot and an empty
     *  file full of 0x00. */
    private fun hardWrite(file: File?, text: String, append: Boolean) {
        if (file == null) return
        runCatching {
            FileOutputStream(file, append).use { out ->
                out.write(text.toByteArray())
                out.flush()
                out.fd.sync()
            }
        }
    }

    /**
     * Runs the payload. No-op while a run is already in flight; the kernel
     * write primitive is not something to fire twice concurrently.
     */
    fun run(context: Context, scope: CoroutineScope) {
        if (isRunning()) return

        // bootstrap.c reads its preferences straight out of the device-protected
        // store (/data/user_de/0/com.li.CoreSU/shared_prefs/dfroot.xml), so the
        // context handed to ExploitRunner must be the DE one or the payload sees
        // an empty su_manager and refuses to start.
        val deContext = context.applicationContext.createDeviceProtectedStorageContext()
        _log.value = emptyList()
        _outcome.value = null
        _phase.value = Phase.Running

        job = scope.launch(Dispatchers.IO) {
            // A failed run can take the whole machine down with it (the shellcode
            // executes inside init), so the trace must reach disk as it is
            // produced - anything only in memory is gone once the device reboots.
            val logFile = File(deContext.filesDir, LOG_FILE)
            // Mirror into Android/media. The private dirs are 0700, so a run that
            // fails could not be inspected by anything except the app itself;
            // getExternalMediaDirs needs no permission and is world-readable.
            val mirrorFile = runCatching {
                context.getExternalMediaDirs()?.firstOrNull()?.let {
                    it.mkdirs()
                    File(it, LOG_FILE)
                }
            }.getOrNull()
            // DEBUG ONLY: third copy in the scratch dir. Needs all-files access.
            val debugFile = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    Environment.isExternalStorageManager()
                ) {
                    File(DEBUG_LOG_DIR).also { it.mkdirs() }.resolve(DEBUG_LOG_FILE)
                } else {
                    null
                }
            }.getOrNull()
            runCatching {
                // Rotate before truncating: the previous run may be the one that
                // rebooted the device, and it is the only evidence of why.
                val prevFile = File(deContext.filesDir, PREV_LOG_FILE)
                if (logFile.exists() && logFile.length() > 0L) {
                    logFile.copyTo(prevFile, overwrite = true)
                }
                // First line is written before anything else can block: if the
                // trace ends here, the run never reached ExploitRunner (licence
                // gate or the time check), which is a completely different
                // failure from the exploit dying inside init.
                val banner = "=== dfroot run start " + System.currentTimeMillis() + " ===\n"
                hardWrite(logFile, banner, append = false)
                hardWrite(mirrorFile, banner, append = false)
                hardWrite(debugFile, banner, append = false)

                // The shellcode records progress under /data/local/tmp because
                // /dev is tmpfs: a kernel panic wipes every /dev/df* marker
                // before this process can read it. These files outlive the
                // reboot, so a post-crash run can still say how far it got.
                runCatching {
                    val survivors = listOf(
                        "/data/local/tmp/dfi_pre" to "insmod: reached execve (clone+attr/exec ok)",
                        "/data/local/tmp/dfi_fail" to "insmod: ERROR - execve failed",
                    )
                    for ((path, desc) in survivors) {
                        val f = File(path)
                        if (f.exists()) {
                            val raw = runCatching { f.readBytes() }.getOrNull()
                            val errnoTxt = if (raw != null && raw.size >= 8) {
                                var v = 0L
                                for (i in 0 until 8) v = v or ((raw[i].toLong() and 0xFF) shl (8 * i))
                                " errno=" + (-v)
                            } else ""
                            reporter.report("prev: " + desc + errnoTxt + "\n")
                            f.delete()
                        }
                    }
                }
            }

            val reporter = IReporter { msg ->
                hardWrite(logFile, msg, append = true)
                hardWrite(mirrorFile, msg, append = true)
                hardWrite(debugFile, msg, append = true)
                // The runner emits fragments without trailing newlines in some
                // paths; split so each reported chunk becomes its own line.
                val parts = msg.split('\n')
                _log.update { current ->
                    val next = current.toMutableList()
                    for ((index, part) in parts.withIndex()) {
                        val isLast = index == parts.lastIndex
                        if (part.isEmpty() && !isLast) continue
                        next.add(part)
                    }
                    next
                }
            }

            val code: Int = try {
                // bootstrap.c reads soft_reboot directly; mirror the persisted
                // auto choice into the key it actually reads.
                DirtyFragSettings.mirrorSoftReboot(deContext)
                ExploitRunner.run(deContext, reporter)
            } catch (t: Throwable) {
                reporter.report("run failed: ${t.javaClass.simpleName}: ${t.message}\n")
                -1
            }

            val message = when (code) {
                0 -> null
                2 -> "payload refused to start"
                -1 -> "unexpected failure"
                else -> "dfroot exited with $code"
            }
            _outcome.value = RunOutcome(code, message)
            _phase.value = when (code) {
                0 -> Phase.Success
                2 -> Phase.Refused
                else -> Phase.Failed
            }
            job = null
        }
    }

    /** Cancels the pending coroutine; the native process keeps its own lifetime. */
    fun cancel() {
        job?.cancel()
        job = null
        if (_phase.value == Phase.Running) _phase.value = Phase.Failed
    }
}
