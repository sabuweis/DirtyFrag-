package com.sukisu.nova.ui.screen.home

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.sukisu.nova.R
import com.sukisu.nova.magica.MagicaService
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.component.bottombar.BottomBarDestination
import com.sukisu.nova.ui.component.dialog.rememberConfirmDialog
import com.sukisu.nova.ui.component.dialog.rememberLoadingDialog
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.customText
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.util.rootAvailable
import com.sukisu.nova.dirtyfrag.DirtyFragController
import com.sukisu.nova.ui.component.dialog.DirtyFragLogDialog
import com.sukisu.nova.ui.component.dialog.LicenseActivateDialog
import com.sukisu.nova.dirtyfrag.LicenseSession
import com.sukisu.nova.dirtyfrag.SuManagerScanner
import com.sukisu.nova.ui.viewmodel.HomeViewModel
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import androidx.core.net.toUri

@Composable
fun HomePager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val viewModel = viewModel<HomeViewModel>()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val loadingDialog = rememberLoadingDialog()
    val scope = rememberCoroutineScope()
    val latestIsCurrentPage by rememberUpdatedState(isCurrentPage)

    // The ViewModel starts the first probe; only later foreground resumes need another one.
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume(latestIsCurrentPage)
        onPauseOrDispose { }
    }

    // Switching back to this tab must still refresh counts changed elsewhere; the ViewModel
    // already probed once on creation, so skip the selection that coincides with it.
    val skipInitialSelection = remember { mutableStateOf(isCurrentPage) }
    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) return@LaunchedEffect
        if (skipInitialSelection.value) skipInitialSelection.value = false else viewModel.refresh()
    }

    val resources = LocalResources.current

    LaunchedEffect(uiState.error, isCurrentPage) {
        if (isCurrentPage && uiState.content != null && uiState.error != null) {
            Toast.makeText(
                context,
                "${resources.getString(R.string.operation_failed)}: ${uiState.error}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    val state = uiState.content
    if (state == null) {
        HomeLoadingContent(uiState, bottomInnerPadding, viewModel::refresh)
        return
    }

    // dfroot.ko creates /dev/df once it is loaded. That is the only trace
    // DirtyFrag leaves behind -- it never creates a KernelSU environment, so
    // this is the signal the original app keys its "rooted" state off. Recheck
    // on resume because the payload usually finishes while we are backgrounded.
    var dirtyFragRooted by remember { mutableStateOf(File("/dev/df").exists()) }
    LifecycleResumeEffect(Unit) {
        scope.launch {
            dirtyFragRooted = withContext(Dispatchers.IO) { File("/dev/df").exists() }
        }
        onPauseOrDispose { }
    }

    var pendingCiInstall by rememberSaveable { mutableStateOf(false) }
    var showExploitLog by rememberSaveable { mutableStateOf(false) }
    var showLicenseDialog by rememberSaveable { mutableStateOf(false) }
    // DirtyFrag verifies a stored card key against network time before trusting
    // it; do that once when the home screen first appears.
    LaunchedEffect(Unit) { LicenseSession.restore(context) }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (pendingCiInstall) viewModel.installCiUpdate() else viewModel.installReleaseUpdate()
        }
    }
    val startUpdate: (Boolean) -> Unit = { isCi ->
        scope.launch {
            val hasRoot = withContext(Dispatchers.IO) { rootAvailable() }
            val installsBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            when {
                !hasRoot && installsBlocked -> {
                    Toast.makeText(context, R.string.ci_update_install_permission, Toast.LENGTH_LONG).show()
                    context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        "package:${context.packageName}".toUri()))
                }
                Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED -> {
                    pendingCiInstall = isCi
                    storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
                else -> if (isCi) viewModel.installCiUpdate() else viewModel.installReleaseUpdate()
            }
        }
    }

    val themeStoreTitle = customText(CustomTextKey.PAGE_THEME_STORE)
    val themeStoreConfirmContent = stringResource(R.string.theme_store_open_confirm)
    val themeStoreConfirmDialog = rememberConfirmDialog(
        onConfirm = { navigator.push(Route.ThemeStore()) }
    )
    val actions = HomeActions(
        onInstallClick = { navigator.push(Route.Install()) },
        // Neither page exists any more, and the tiles that drove these are gone
        // with StatsRow, so there is nothing left to navigate to.
        onSuperuserClick = {},
        onModuleClick = {},
        onKpmClick = { navigator.push(Route.Kpm) },
        onOpenUrl = uriHandler::openUri,
        onCiUpdateClick = { startUpdate(true) },
        onReleaseUpdateClick = { startUpdate(false) },
        onOpenVersionSpoof = { navigator.push(Route.VersionSpoof) },
        onOpenAi = { navigator.push(Route.AiAssistant) },
        onOpenThemeStore = {
            themeStoreConfirmDialog.showConfirm(
                title = themeStoreTitle,
                content = themeStoreConfirmContent,
            )
        },
        onOpenManagerClick = {
            val pkg = SuManagerScanner.saved(context)
            val launch = pkg?.let { context.packageManager.getLaunchIntentForPackage(it) }
            if (launch == null) {
                Toast.makeText(context, "请先在设置里选择 SU 管理器", Toast.LENGTH_LONG).show()
            } else {
                context.startActivity(launch)
            }
        },
        onExploitClick = {
            // DEBUG ONLY: the trace is mirrored into a scratch directory that needs
            // all-files access. Ask once, then continue either way - the run falls
            // back to the Android/media copy when the grant is missing.
            // Remove with the rest of the debug logging in DirtyFragController.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                !Environment.isExternalStorageManager()
            ) {
                Toast.makeText(context, "请授予「所有文件访问」以记录提权日志", Toast.LENGTH_LONG).show()
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:${context.packageName}"),
                        )
                    )
                }
            }
            if (!DirtyFragController.hasLicense()) {
                // Gate first: the payload refuses an unlicensed run on its own,
                // so ask for the key here instead of starting a doomed attempt.
                showLicenseDialog = true
            } else if (SuManagerScanner.saved(context) == null) {
                // bootstrap.c aborts when su_manager is unset; send the user to
                // the picker instead of logging a failure they cannot act on.
                Toast.makeText(context, "请先在设置里选择 SU 管理器", Toast.LENGTH_LONG).show()
            } else {
                showExploitLog = true
                DirtyFragController.run(context, scope)
            }
        },
        onJailbreakClick = {
            loadingDialog.showLoading()
            context.startService(Intent(context, MagicaService::class.java))
            // Manager will be force-stopped and restarted by late-load on success.
            // If that doesn't happen within timeout, jailbreak likely failed.
            scope.launch(Dispatchers.IO) {
                delay(30_000.milliseconds)
                withContext(Dispatchers.Main) {
                    loadingDialog.hide()
                    Toast.makeText(context, R.string.jailbreak_timeout, Toast.LENGTH_LONG).show()
                }
            }
        },
    )

    when (LocalUiMode.current) {
        UiMode.Miuix -> HomePagerMiuix(
            state = state.copy(isDirtyFragRooted = dirtyFragRooted),
            actions = actions,
            bottomInnerPadding = bottomInnerPadding,
        )

        UiMode.Material -> HomePagerMaterial(
            state = state.copy(isDirtyFragRooted = dirtyFragRooted),
            actions = actions,
            bottomInnerPadding = bottomInnerPadding,
        )
    }

    DirtyFragLogDialog(
        open = showExploitLog,
        onDismissRequest = { showExploitLog = false },
    )

    LicenseActivateDialog(
        open = showLicenseDialog,
        onDismissRequest = { showLicenseDialog = false },
        onActivated = {
            showLicenseDialog = false
            showExploitLog = true
            DirtyFragController.run(context, scope)
        },
    )
}

@Composable
private fun HomeLoadingContent(
    state: HomeLoadState,
    bottomInnerPadding: Dp,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(bottom = bottomInnerPadding).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (LocalUiMode.current) {
            UiMode.Material -> if (state.isRefreshing) {
                androidx.compose.material3.LoadingIndicator()
            } else {
                androidx.compose.material3.Text(stringResource(R.string.operation_failed))
                state.error?.let { androidx.compose.material3.Text(it) }
                androidx.compose.material3.TextButton(onClick = onRetry) {
                    androidx.compose.material3.Text(stringResource(R.string.network_retry))
                }
            }

            UiMode.Miuix -> if (state.isRefreshing) {
                top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator()
            } else {
                top.yukonga.miuix.kmp.basic.Text(stringResource(R.string.operation_failed))
                state.error?.let { top.yukonga.miuix.kmp.basic.Text(it) }
                top.yukonga.miuix.kmp.basic.TextButton(
                    text = stringResource(R.string.network_retry),
                    onClick = onRetry,
                )
            }
        }
    }
}
