package com.sukisu.nova.ui.component.dialog

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sukisu.nova.dirtyfrag.DirtyFragController
import com.sukisu.nova.dirtyfrag.DirtyFragSettings
import java.io.File

/**
 * Shows the dfroot run log. The payload reports line-by-line through
 * [com.li.CoreSU.IReporter], so this is the only place a failed run can be
 * triaged: the kernel write logs its own reasons.
 *
 * The `advanced_log` preference decides how much of that is shown, matching the
 * original app: off means the status line alone, on means every reported line.
 * Plain status is the default because the full log is long and mostly progress
 * noise when the run succeeds.
 */
@Composable
fun DirtyFragLogDialog(
    open: Boolean,
    onDismissRequest: () -> Unit,
) {
    if (!open) return

    // Always show the full trace. ADVANCED_LOG never got a settings toggle, so
    // gating on it left every run showing a single "timeout" line - which is
    // nothing to debug a failed chain with.
    val advancedLog = true
    val context = LocalContext.current

    val liveLog by DirtyFragController.log.collectAsStateWithLifecycle()
    // After a kernel panic the in-memory trace is gone. Fall back to the file the
    // run wrote as it went, so a crash still leaves something to read.
    val log = remember(liveLog, open) {
        if (liveLog.isNotEmpty()) {
            liveLog
        } else {
            runCatching {
                val de = context.applicationContext.createDeviceProtectedStorageContext()
                // Newest first: the run that just happened, then the one before it,
                // which is what a reboot-inducing run leaves behind.
                listOf(DirtyFragController.LOG_FILE, DirtyFragController.PREV_LOG_FILE)
                    .asSequence()
                    .map { File(de.filesDir, it) }
                    .firstOrNull { it.exists() && it.length() > 0L }
                    ?.readLines()
                    .orEmpty()
            }.getOrDefault(emptyList())
        }
    }
    val phase by DirtyFragController.phase.collectAsStateWithLifecycle()
    val outcome by DirtyFragController.outcome.collectAsStateWithLifecycle()

    val listState = rememberLazyListState()
    LaunchedEffect(log.size) {
        if (advancedLog && log.isNotEmpty()) listState.animateScrollToItem(log.lastIndex)
    }

    Dialog(onDismissRequest = onDismissRequest) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "提权",
                    style = MaterialTheme.typography.titleMedium,
                )

                if (advancedLog) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 380.dp),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        items(log) { line ->
                            Text(
                                text = line.ifEmpty { " " },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                } else {
                    // Simple status: the last thing the payload said is the only
                    // line that carries information when nothing went wrong.
                    val last = log.lastOrNull { it.isNotBlank() }
                    Text(
                        text = last ?: "尚无输出",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "开启设置里的「显示完整日志」可查看全部输出。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = when (phase) {
                        DirtyFragController.Phase.Running -> "运行中…"
                        DirtyFragController.Phase.Success -> "完成，已取得临时 root"
                        DirtyFragController.Phase.Refused -> outcome?.message ?: "被拒绝"
                        DirtyFragController.Phase.Failed -> outcome?.message ?: "失败"
                        DirtyFragController.Phase.Idle -> "等待开始"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = when (phase) {
                        DirtyFragController.Phase.Success -> MaterialTheme.colorScheme.primary
                        DirtyFragController.Phase.Refused,
                        DirtyFragController.Phase.Failed -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    // Compose Text is not selectable, so the whole trace has to be
                    // copyable in one tap or a failed run cannot be reported at all.
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(
                                ClipData.newPlainText("dfroot log", log.joinToString("\n"))
                            )
                        },
                    ) {
                        Text("复制日志")
                    }
                    TextButton(onClick = onDismissRequest) {
                        Text("关闭")
                    }
                }
            }
        }
    }
}
