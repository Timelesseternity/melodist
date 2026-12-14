package org.melodist.mobile.ui.settings.sections

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.melodist.data.lastfm.LastFmScrobbler
import org.melodist.mobile.ui.settings.SettingsGroupCard
import org.melodist.mobile.ui.settings.SettingsGroupTitle
import org.melodist.mobile.ui.settings.SettingsSwitchRow

/**
 * Last.fm 收听记录上报设置区。
 */
@Composable
fun SettingsLastFmSection(modifier: Modifier = Modifier) {
    val status by LastFmScrobbler.status.collectAsState()
    var showLogin by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { LastFmScrobbler.refreshStatus() }

    Column(modifier = modifier.fillMaxWidth()) {
        SettingsGroupTitle(title = "LAST.FM")
        SettingsGroupCard {
            Column {
                SettingsSwitchRow(
                    icon = Icons.Rounded.Sync,
                    title = "上报收听记录",
                    subtitle =
                        when {
                            !status.authorized -> "未登录 Last.fm"
                            status.username.isNotBlank() -> "已登录：${status.username}"
                            else -> "已登录"
                        },
                    checked = status.enabled,
                    onCheckedChange = { LastFmScrobbler.setEnabled(it) },
                    enabled = status.authorized,
                )

                LastFmActionRow(
                    title = if (status.authorized) "重新登录" else "登录 Last.fm",
                    onClick = { showLogin = true },
                )

                LastFmActionRow(
                    title = "立即补传",
                    trailing = if (status.pendingCount > 0) "待上报 ${status.pendingCount} 条" else "无积压",
                    enabled = status.authorized,
                    onClick = { LastFmScrobbler.flushQueue() },
                )

                if (status.authorized) {
                    LastFmActionRow(
                        title = "退出登录",
                        onClick = { LastFmScrobbler.logout() },
                    )
                }

                if (status.lastError.isNotBlank()) {
                    Text(
                        text = status.lastError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    )
                }
            }
        }
    }

    if (showLogin) {
        LastFmLoginDialog(onDismiss = { showLogin = false })
    }
}

@Composable
private fun LastFmActionRow(
    title: String,
    trailing: String = "",
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.4f
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
        )
        Spacer(modifier = Modifier.weight(1f))
        if (trailing.isNotBlank()) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
            )
        }
    }
}

@Composable
private fun LastFmLoginDialog(onDismiss: () -> Unit) {
    var apiKey by remember { mutableStateOf("") }
    var apiSecret by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = { if (!loading) onDismiss() },
        title = { Text("登录 Last.fm") },
        text = {
            Column {
                Text(
                    text = "先到 last.fm/api/account/create 申请一组 API Key 与 Shared Secret，再填入 Last.fm 账号密码。凭据只保存在本机。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = apiSecret,
                    onValueChange = { apiSecret = it },
                    label = { Text("Shared Secret") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Last.fm 用户名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled =
                    !loading &&
                        apiKey.isNotBlank() &&
                        apiSecret.isNotBlank() &&
                        username.isNotBlank() &&
                        password.isNotBlank(),
                onClick = {
                    scope.launch {
                        loading = true
                        error = ""
                        val result = LastFmScrobbler.login(apiKey, apiSecret, username, password)
                        loading = false
                        if (result.ok) onDismiss() else error = result.error
                    }
                },
            ) {
                Text(if (loading) "登录中…" else "登录")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !loading) { Text("取消") }
        },
    )
}
