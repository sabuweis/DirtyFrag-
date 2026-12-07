package com.sukisu.nova.ui.component.dialog

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sukisu.nova.dirtyfrag.SuManagerScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.nav.gesture.WindowNavigationEventBridge

/**
 * SU manager picker, rebuilt after LSPrivilege's `LSPrivilegeManagerPickerSheet`
 * — the sheet DirtyFrag says its own picker was modelled on.
 *
 * Candidates are split by [SuManagerScanner.Candidate.hasKsud]: usable managers
 * are listed directly, while installed-but-incompatible ones sit behind a
 * "show all" toggle and are muted. That way a manager the user definitely
 * installed never looks absent just because its build does not carry
 * `libksud.so`.
 *
 * Unlike LSPrivilege there is no working "auto" mode: `bootstrap.c` aborts when
 * `su_manager` is unset, so the first row clears the selection and says so
 * plainly instead of promising a fallback that does not exist.
 */
@Composable
fun SuManagerPickerSheet(
    show: Boolean,
    selected: String?,
    onDismissRequest: () -> Unit,
    onSelect: (String?) -> Unit,
) {
    if (!show) return

    val context = LocalContext.current
    var candidates by remember { mutableStateOf<List<SuManagerScanner.Candidate>?>(null) }

    LaunchedEffect(show) {
        candidates = withContext(Dispatchers.IO) {
            SuManagerScanner.scan(context.packageManager, context.packageName)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        WindowNavigationEventBridge()

        var showAll by remember { mutableStateOf(false) }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 480.dp)
                .navigationBarsPadding()
                .selectableGroup(),
        ) {
            item {
                Column(
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "SU 管理器",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = "提权相当于从所选管理器取 libksud.so 并执行 ksud late-load。\n" +
                            "KernelSU 与 SukiSU 等分支的载荷格式不同，但它们都靠 ksud 驱动，" +
                            "所以选哪一个就用哪一个的载荷。选择“本应用内置”则使用随 APK 打包的 SukiSU Nova 载荷。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SuManagerRow(
                    title = "不指定",
                    subtitle = "清除选择；内置载荷模式下不影响提权",
                    icon = null,
                    selected = selected == null,
                    muted = true,
                ) { onSelect(null) }
            }

            val list = candidates
            if (list == null) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
            } else {
                val usable = list.filter { it.hasKsud }
                val incompatible = list.filterNot { it.hasKsud }

                if (usable.isEmpty() && incompatible.isEmpty()) {
                    item {
                        Text(
                            text = "未找到可用的应用\n请先安装一个管理器，如 KernelSU",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 24.dp),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                items(usable, key = { it.packageName }) { candidate ->
                    SuManagerRow(
                        title = candidate.label,
                        subtitle = candidate.packageName,
                        icon = candidate,
                        selected = selected == candidate.packageName,
                    ) { onSelect(candidate.packageName) }
                }

                if (showAll) {
                    items(incompatible, key = { it.packageName }) { candidate ->
                        SuManagerRow(
                            title = candidate.label,
                            subtitle = "缺少 libksud.so，无法使用",
                            icon = candidate,
                            selected = selected == candidate.packageName,
                            muted = true,
                        ) { onSelect(candidate.packageName) }
                    }
                }

                if (incompatible.isNotEmpty()) {
                    item {
                        TextButton(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, bottom = 4.dp),
                            onClick = { showAll = !showAll },
                        ) {
                            Text(
                                if (showAll) {
                                    "隐藏不兼容的应用（${incompatible.size}）"
                                } else {
                                    "显示全部应用（${incompatible.size} 个不兼容）"
                                }
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.size(16.dp)) }
        }
    }
}

@Composable
private fun SuManagerRow(
    title: String,
    subtitle: String?,
    icon: SuManagerScanner.Candidate?,
    selected: Boolean,
    muted: Boolean = false,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val pm = context.packageManager
    val imageBitmap = remember(icon) {
        icon?.let { candidate ->
            runCatching {
                val drawable = pm.getApplicationIcon(candidate.packageName)
                val width = maxOf(drawable.intrinsicWidth, 1)
                val height = maxOf(drawable.intrinsicHeight, 1)
                android.graphics.Bitmap.createBitmap(
                    width,
                    height,
                    android.graphics.Bitmap.Config.ARGB_8888,
                ).also { bitmap ->
                    drawable.setBounds(0, 0, width, height)
                    drawable.draw(android.graphics.Canvas(bitmap))
                }
            }.getOrNull()
        }?.asImageBitmap()
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (muted) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Rounded.CheckCircleOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
