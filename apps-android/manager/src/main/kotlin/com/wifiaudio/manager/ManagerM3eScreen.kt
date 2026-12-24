@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.wifiaudio.manager

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Material 3 Expressive 风格的管理器界面 */
@Composable
internal fun M3eManagerApp(
    context: Context,
    prefs: SharedPreferences,
    themeMode: String,
    uiStyle: String,
    onThemeChange: (String) -> Unit,
    onStyleChange: (String) -> Unit,
) {
    val dark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val scheme = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) darkColorScheme() else expressiveLightColorScheme()
    }
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
    ) {
        M3eManagerScreen(context, themeMode, uiStyle, onThemeChange, onStyleChange)
    }
}

@Composable
private fun M3eManagerScreen(
    context: Context,
    themeMode: String,
    uiStyle: String,
    onThemeChange: (String) -> Unit,
    onStyleChange: (String) -> Unit,
) {
    val model = remember { ManagerModel(context) }
    DisposableEffect(Unit) {
        model.start()
        onDispose { model.close() }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    var showPortDialog by remember { mutableStateOf(false) }
    var portError by remember { mutableStateOf("") }
    var tcpText by remember { mutableStateOf("47800") }
    var httpText by remember { mutableStateOf("47801") }

    LaunchedEffect(model.message) {
        val msg = model.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.text)
        model.consumeMessage(msg.id)
    }

    val config = model.config
    val status = model.status
    val enabled = config.optString("enabled") == "1"
    val modeIndex = when (config.optString("mode", "balanced")) {
        "turbo", "game" -> 1
        "hifi", "music_stable", "stable" -> 2
        else -> 0
    }
    val modeSummary = when (modeIndex) {
        1 -> "强制 UDP，小包发送，延迟最低"
        2 -> "强制 TCP，加大缓冲，优先稳定"
        else -> "按传输协议发送，适合日常使用"
    }
    val transportUdp = config.optString("transport") == "udp"
    val transportSummary = if (modeIndex == 0) {
        if (transportUdp) "UDP，延迟较低" else "TCP，连接稳定"
    } else {
        "仅均衡模式下生效"
    }
    val rateIndex = when (config.optString("pcm_rate", "auto")) {
        "48000" -> 1
        "96000" -> 2
        "192000" -> 3
        else -> 0
    }
    val themeIndex = when (themeMode) {
        "light" -> 1
        "dark" -> 2
        else -> 0
    }
    val styleIndex = if (uiStyle == "m3e") 1 else 0

    Scaffold(
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text("WiFiAudio 管理器") },
                subtitle = { Text("发射端设置") },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val layoutDirection = LocalLayoutDirection.current
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(layoutDirection),
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(layoutDirection),
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (model.updateTag.isNotEmpty()) {
                item(key = "update") {
                    SectionTitle("版本更新")
                    M3eCard {
                        M3eActionRow(
                            title = "发现新版本 ${model.updateTag}",
                            summary = "点击前往 GitHub 下载",
                            onClick = { openLatestRelease(context) },
                        )
                    }
                }
            }

            item(key = "status") {
                SectionTitle("发射状态")
                M3eCard {
                    M3eSwitchRow(
                        title = "启用广播",
                        summary = if (status.running) "正在广播系统音频" else "关闭后不占用资源",
                        checked = enabled,
                        onCheckedChange = { on -> model.setEnabled(on) },
                    )
                    if (status.running) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "运行中",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (status.ip.isNotEmpty()) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = status.ip,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            M3eInfoRow("采样率", if (status.sampleRate > 0) "${status.sampleRate / 1000} kHz" else "未知")
                            M3eInfoRow("码率", status.bitrateLabel.ifEmpty { "未知" })
                            M3eInfoRow(
                                "模式",
                                listOf(status.modeLabel, status.transport)
                                    .filter { it.isNotEmpty() }
                                    .joinToString(" · ")
                                    .ifEmpty { "未知" },
                            )
                            M3eInfoRow(
                                "端口",
                                "TCP ${status.tcpPort}   UDP ${status.udpPort}   HTTP ${status.httpPort}",
                            )
                            M3eInfoRow("已连接收端", "${status.clients} 台")
                            M3eInfoRow("分发丢帧", status.drops.toString())
                            if (status.ip.isNotEmpty() && status.httpPort > 0) {
                                M3eInfoRow(
                                    label = "HTTP 串流",
                                    value = "http://${status.ip}:${status.httpPort}/stream",
                                    valueColor = MaterialTheme.colorScheme.primary,
                                )
                            }
                            if (status.lastError.isNotEmpty()) {
                                M3eInfoRow("最近错误", status.lastError, valueColor = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            item(key = "mode") {
                SectionTitle("播放模式")
                M3eCard {
                    M3eDropdownRow(
                        title = "模式",
                        summary = modeSummary,
                        options = listOf("均衡", "极致低延迟", "极致高音质"),
                        selected = modeIndex,
                        onSelect = { index ->
                            model.updateConfig { it.put("mode", listOf("balanced", "turbo", "hifi")[index]) }
                        },
                    )
                    M3eDropdownRow(
                        title = "传输协议",
                        summary = transportSummary,
                        options = listOf("TCP", "UDP"),
                        selected = if (transportUdp) 1 else 0,
                        enabled = modeIndex == 0,
                        onSelect = { index ->
                            model.updateConfig { it.put("transport", if (index == 1) "udp" else "tcp") }
                        },
                    )
                    M3eActionRow(
                        title = "端口设置",
                        summary = "TCP ${config.optString("tcp_port", "47800")}，HTTP ${config.optString("http_port", "47801")}",
                        onClick = {
                            tcpText = config.optString("tcp_port", "47800")
                            httpText = config.optString("http_port", "47801")
                            portError = ""
                            showPortDialog = true
                        },
                    )
                }
            }

            item(key = "audio") {
                SectionTitle("音频")
                M3eCard {
                    M3eDropdownRow(
                        title = "采样率",
                        summary = if (rateIndex == 0) "跟随设备输出能力" else "固定输出采样率",
                        options = listOf("自动", "48 kHz", "96 kHz", "192 kHz"),
                        selected = rateIndex,
                        onSelect = { index ->
                            model.updateConfig {
                                it.put("pcm_rate", arrayOf("auto", "48000", "96000", "192000")[index])
                            }
                        },
                    )
                    M3eSwitchRow(
                        title = "本地外放",
                        summary = "关闭后手机不出声，只把声音发送到接收端",
                        checked = config.optString("local_render") == "1",
                        onCheckedChange = { on -> model.updateConfig { it.put("local_render", if (on) 1 else 0) } },
                    )
                    M3eSwitchRow(
                        title = "通话捕获",
                        summary = "尽量把通话中的声音也发送出去",
                        checked = config.optString("capture_call") == "1",
                        onCheckedChange = { on -> model.updateConfig { it.put("capture_call", if (on) 1 else 0) } },
                    )
                }
            }

            item(key = "service") {
                SectionTitle("服务")
                M3eCard {
                    M3eActionRow(
                        title = "重启发射服务",
                        summary = if (status.running) "修改设置后重启可立即生效" else "服务当前没有运行",
                        onClick = { model.restartService() },
                    )
                }
            }

            item(key = "mic") {
                SectionTitle("虚拟麦克风")
                M3eCard {
                    Text(
                        text = "本应用同时是一个 LSPosed 模块，可把其他 App 的麦克风输入替换成接收端经 WiFi 回传的声音。\n\n" +
                            "1. 在 LSPosed 里启用「WiFiAudio 管理器」，作用域勾选要使用麦克风的 App\n" +
                            "2. 重新打开这些 App\n" +
                            "3. 接收端连接发射端后打开「麦克风 → 麦克风转发」\n" +
                            "4. 接收端关闭转发或断线后，自动回退到本机麦克风\n\n" +
                            "只对走 AudioRecord 的 App 生效，运营商电话无法替换。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            item(key = "appearance") {
                SectionTitle("外观")
                M3eCard {
                    M3eDropdownRow(
                        title = "主题",
                        summary = "选择界面的深浅色",
                        options = listOf("跟随系统", "浅色", "深色"),
                        selected = themeIndex,
                        onSelect = { index ->
                            onThemeChange(
                                when (index) {
                                    1 -> "light"
                                    2 -> "dark"
                                    else -> "system"
                                },
                            )
                        },
                    )
                    M3eDropdownRow(
                        title = "界面风格",
                        summary = if (styleIndex == 1) "Material 3 Expressive，谷歌原生风格" else "Miuix，小米系统风格",
                        options = listOf("Miuix", "Material 3 Expressive"),
                        selected = styleIndex,
                        onSelect = { index -> onStyleChange(if (index == 1) "m3e" else "miuix") },
                    )
                }
            }

            item(key = "log") {
                SectionTitle("服务日志")
                M3eCard {
                    Text(
                        text = model.logText.ifBlank { "服务运行后这里会显示最近的日志" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }

    if (showPortDialog) {
        AlertDialog(
            onDismissRequest = { showPortDialog = false },
            title = { Text("端口设置") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = tcpText,
                        onValueChange = { tcpText = it },
                        label = { Text("TCP 端口") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    OutlinedTextField(
                        value = httpText,
                        onValueChange = { httpText = it },
                        label = { Text("HTTP 端口") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    if (portError.isNotEmpty()) {
                        Text(
                            text = portError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val tcp = tcpText.trim().toIntOrNull()
                        val http = httpText.trim().toIntOrNull()
                        if (tcp == null || tcp !in 1024..65535) {
                            portError = "TCP 端口需要是 1024 到 65535 之间的数字"
                        } else if (http == null || http !in 1024..65535) {
                            portError = "HTTP 端口需要是 1024 到 65535 之间的数字"
                        } else if (tcp == http) {
                            portError = "两个端口不能相同"
                        } else {
                            portError = ""
                            model.updateConfig {
                                it.put("tcp_port", tcp)
                                it.put("http_port", http)
                            }
                            model.notify("端口已保存，重启服务后生效")
                            showPortDialog = false
                        }
                    },
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showPortDialog = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 0.dp),
    )
}

@Composable
private fun M3eCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
private fun M3eSwitchRow(
    title: String,
    summary: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun M3eActionRow(
    title: String,
    summary: String?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            text = "›",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun M3eDropdownRow(
    title: String,
    summary: String?,
    options: List<String>,
    selected: Int,
    enabled: Boolean = true,
    onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) { expanded = true }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                )
                if (!summary.isNullOrEmpty()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = options.getOrElse(selected) { "" } + " ▾",
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        expanded = false
                        onSelect(index)
                    },
                )
            }
        }
    }
}

@Composable
private fun M3eInfoRow(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = valueColor.takeIf { it != androidx.compose.ui.graphics.Color.Unspecified }
                ?: MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
            textAlign = TextAlign.End,
        )
    }
}
