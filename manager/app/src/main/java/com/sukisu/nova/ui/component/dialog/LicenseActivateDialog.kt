package com.sukisu.nova.ui.component.dialog

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import com.sukisu.nova.dirtyfrag.LicenseSession
import kotlinx.coroutines.launch

/**
 * Card-key activation for the exploit card.
 *
 * Mirrors DirtyFrag's LicenseDialogFragment flow: the key is verified against
 * network time, then granted, then cached in both the internal file and the
 * external cache so a data wipe does not lock the user out.
 */
@Composable
fun LicenseActivateDialog(
    open: Boolean,
    onDismissRequest: () -> Unit,
    onActivated: () -> Unit,
) {
    if (!open) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit(ctx: Context) {
        if (busy) return
        val trimmed = key.trim()
        if (trimmed.isEmpty()) {
            error = "请输入卡密"
            return
        }
        busy = true
        error = null
        focusManager.clearFocus()
        scope.launch {
            when (val result = LicenseSession.activate(ctx, trimmed)) {
                is LicenseSession.ActivateResult.Ok -> {
                    busy = false
                    onActivated()
                }

                is LicenseSession.ActivateResult.Fail -> {
                    busy = false
                    error = result.reason
                }
            }
        }
    }

    Dialog(onDismissRequest = { if (!busy) onDismissRequest() }) {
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
                    text = "激活卡密",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "输入卡密后即可在未安装卡片上运行提权。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = key,
                    onValueChange = {
                        key = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !busy,
                    label = { Text("卡密") },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit(context) }),
                )

                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                androidx.compose.foundation.layout.Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onDismissRequest,
                        enabled = !busy,
                    ) {
                        Text("取消")
                    }
                    TextButton(
                        onClick = { submit(context) },
                        enabled = !busy,
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .size(16.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                        Text("激活")
                    }
                }
            }
        }
    }
}
