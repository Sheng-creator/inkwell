package com.radium.inkwell.ui.drive

import android.app.Activity
import android.content.IntentSender
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.topBarScroll
import com.radium.inkwell.ui.webdav.syncTimeLabel
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Google Drive 同步设置。与 WebDAV 页的区别只在账号形态：没有服务器地址与密码，
 * 登录走 Google 的系统授权框；同步范围只有 drive.file（本应用自己在 Drive 里建的文件）。
 */
@Composable
fun DriveSyncSettingsScreen(onBack: () -> Unit, viewModel: DriveSyncViewModel) {
    val snackbar = remember { SnackbarHostState() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    CollectMessages(viewModel.messages, snackbar)
    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()

    // 首次授权的系统确认框：ViewModel 备好意图，这里拉起；结果回来走 onConsentResult
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        viewModel.onConsentResult(if (result.resultCode == Activity.RESULT_OK) result.data else null)
    }
    LaunchedEffect(state.consentIntent) {
        val pending = state.consentIntent ?: return@LaunchedEffect
        viewModel.consumeConsent()
        try {
            consentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
        } catch (_: IntentSender.SendIntentException) {
            viewModel.onConsentResult(null)
        }
    }

    AppScaffold(
        modifier = Modifier.topBarScroll(topBarScroll),
        containerColor = pageColor,
        topBar = {
            AppTopBar("Google Drive 同步", topBarScroll, onBack = onBack, containerColor = pageColor)
        },
        snackbarHost = { AppSnackbarHost(snackbar) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                !state.loaded -> Unit
                !state.playServicesAvailable -> {
                    Text(
                        "这台设备上没有可用的 Google Play 服务，Google Drive 同步用不了。" +
                            "书和进度都还在本机；要跨设备同步可以用 WebDAV。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                !state.connected -> {
                    Text(
                        "把书架、阅读进度、书签和笔记同步到你的 Google Drive，两台设备接着读。" +
                            "备份只存在你自己的云盘里（应用专属文件夹，你的其他文件碰不到），" +
                            "两边都改过同一处时，以较新的那次为准。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(2.dp))
                    PrimaryButton(
                        text = if (state.signingIn) "登录中…" else "使用 Google 账号登录",
                        onClick = viewModel::signIn,
                        enabled = !state.busy,
                    )
                }
                else -> {
                    SettingRow(
                        title = "账号",
                        value = state.email,
                        position = SettingGroupPosition.First,
                    )
                    SwitchRow(
                        title = "自动同步",
                        subtitle = "打开应用、退到后台时自动同步一次",
                        checked = state.autoSync,
                        onCheckedChange = viewModel::setAutoSync,
                        position = SettingGroupPosition.Last,
                    )

                    // 同步状态只留行尾小字（与 WebDAV 页同规矩）：失败且比上次成功新才标红，
                    // 否则安安静静写上次同步时间
                    val failed = state.lastSyncError.isNotBlank() &&
                        state.lastSyncErrorAt > state.lastSyncAt
                    when {
                        failed -> Text(
                            "上次同步失败：" + state.lastSyncError,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        state.lastSyncAt > 0 -> Text(
                            "上次同步：" + syncTimeLabel(state.lastSyncAt, System.currentTimeMillis()),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }

                    Spacer(Modifier.height(2.dp))
                    PrimaryButton(
                        text = if (state.syncing) "同步中…" else "立即同步",
                        onClick = viewModel::syncNow,
                        enabled = !state.busy,
                    )
                    Spacer(Modifier.height(2.dp))
                    SettingRow(
                        title = "退出登录",
                        onClick = viewModel::askSignOut,
                        position = SettingGroupPosition.Alone,
                        destructive = true,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            Text(
                "同步内容：书架、阅读进度、书签、笔记、阅读时长、来源、订阅源、净化规则、阅读与应用设置；" +
                    "两边都改过时以较新的为准。书文件本身不同步，换设备要先把书导过去。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            )
        }
    }

    if (state.confirmSignOut) {
        AppAlertDialog(
            onDismissRequest = viewModel::dismissSignOut,
            title = "退出 Google 账号？",
            text = "退出后不再自动同步，Drive 里的备份不会删；重新登录后可以接着同步。",
            confirmText = "退出",
            onConfirm = viewModel::confirmSignOut,
        )
    }
}
