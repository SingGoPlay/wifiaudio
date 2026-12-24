package com.wifiaudio.manager

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** Miuix 风格的管理器界面 */
@Composable
internal fun MiuixManagerApp(
    context: Context,
    prefs: SharedPreferences,
    themeMode: String,
    uiStyle: String,
    onThemeChange: (String) -> Unit,
    onStyleChange: (String) -> Unit,
) {
    val controller = remember(themeMode) {
        when (themeMode) {
            "light" -> ThemeController(ColorSchemeMode.Light)
            "dark" -> ThemeController(ColorSchemeMode.Dark)
            else -> ThemeController(ColorSchemeMode.System)
        }
    }
    MiuixTheme(controller = controller) {
        MiuixManagerScreen(context, themeMode, uiStyle, onThemeChange, onStyleChange)
    }
}

@Composable
private fun MiuixManagerScreen(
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
    val listState: LazyListState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    var showPortDialog by remember { mutableStateOf(false) }
    var portError by remember { mutableStateOf("") }
    val tcpField = rememberTextFieldState("47800")
    val httpField = rememberTextFieldState("47801")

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
            TopAppBar(
                title = "WiFiAudio 管理器",
                subtitle = "发射端设置",
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(state = snackbarHostState) },
    ) { padding ->
        val layoutDirection = LocalLayoutDirection.current
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            overscrollEffect = null,
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(layoutDirection),
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(layoutDirection),
                bottom = padding.calculateBottomPadding() + 12.dp,
            ),
        ) {
            if (model.updateTag.isNotEmpty()) {
                item(key = "updateTitle") { SmallTitle("版本更新") }
                item(key = "update") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        ArrowPreference(
                            title = "发现新版本 ${model.updateTag}",
                            summary = "点击前往 GitHub 下载",
                            onClick = { openLatestRelease(context) },
                        )
                    }
                }
            }

            item(key = "statusTitle") { SmallTitle("发射状态") }
            item(key = "statusCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    SwitchPreference(
                        title = "启用广播",
                        summary = if (status.running) "正在广播系统音频" else "关闭后不占用资源",
                        checked = enabled,
                        onCheckedChange = { on -> model.setEnabled(on) },
                    )
                    if (status.running) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "运行中",
                                    color = runningColor(),
                                    style = MiuixTheme.textStyles.subtitle,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (status.ip.isNotEmpty()) {
                                    Text(
                                        text = status.ip,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        style = MiuixTheme.textStyles.footnote1,
                                        modifier = Modifier.padding(start = 8.dp),
                                    )
                                }
                            }
                            InfoRow("采样率", if (status.sampleRate > 0) "${status.sampleRate / 1000} kHz" else "未知")
                            InfoRow("码率", status.bitrateLabel.ifEmpty { "未知" })
                            InfoRow(
                                "模式",
                                listOf(status.modeLabel, status.transport)
                                    .filter { it.isNotEmpty() }
                                    .joinToString(" · ")
                                    .ifEmpty { "未知" },
                            )
                            InfoRow(
                                "端口",
                                "TCP ${status.tcpPort}   UDP ${status.udpPort}   HTTP ${status.httpPort}",
                            )
                            InfoRow("已连接收端", "${status.clients} 台")
                            InfoRow("分发丢帧", status.drops.toString())
                            if (status.ip.isNotEmpty() && status.httpPort > 0) {
                                InfoRow(
                                    label = "HTTP 串流",
                                    value = "http://${status.ip}:${status.httpPort}/stream",
                                    valueColor = MiuixTheme.colorScheme.primary,
                                )
                            }
                            if (status.lastError.isNotEmpty()) {
                                InfoRow("最近错误", status.lastError, valueColor = MiuixTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            item(key = "modeTitle") { SmallTitle("播放模式") }
            item(key = "modeCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    OverlayDropdownPreference(
                        title = "模式",
                        summary = modeSummary,
                        items = listOf("均衡", "极致低延迟", "极致高音质"),
                        selectedIndex = modeIndex,
                        onSelectedIndexChange = { index ->
                            model.updateConfig { it.put("mode", listOf("balanced", "turbo", "hifi")[index]) }
                        },
                    )
                    OverlayDropdownPreference(
                        title = "传输协议",
                        summary = transportSummary,
                        items = listOf("TCP", "UDP"),
                        selectedIndex = if (transportUdp) 1 else 0,
                        enabled = modeIndex == 0,
                        onSelectedIndexChange = { index ->
                            model.updateConfig { it.put("transport", if (index == 1) "udp" else "tcp") }
                        },
                    )
                    ArrowPreference(
                        title = "端口设置",
                        summary = "TCP ${config.optString("tcp_port", "47800")}，HTTP ${config.optString("http_port", "47801")}",
                        onClick = {
                            tcpField.setTextAndPlaceCursorAtEnd(config.optString("tcp_port", "47800"))
                            httpField.setTextAndPlaceCursorAtEnd(config.optString("http_port", "47801"))
                            portError = ""
                            showPortDialog = true
                        },
                    )
                }
            }

            item(key = "audioTitle") { SmallTitle("音频") }
            item(key = "audioCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    OverlayDropdownPreference(
                        title = "采样率",
                        summary = if (rateIndex == 0) "跟随设备输出能力" else "固定输出采样率",
                        items = listOf("自动", "48 kHz", "96 kHz", "192 kHz"),
                        selectedIndex = rateIndex,
                        onSelectedIndexChange = { index ->
                            model.updateConfig {
                                it.put("pcm_rate", arrayOf("auto", "48000", "96000", "192000")[index])
                            }
                        },
                    )
                    SwitchPreference(
                        title = "本地外放",
                        summary = "关闭后手机不出声，只把声音发送到接收端",
                        checked = config.optString("local_render") == "1",
                        onCheckedChange = { on -> model.updateConfig { it.put("local_render", if (on) 1 else 0) } },
                    )
                    SwitchPreference(
                        title = "通话捕获",
                        summary = "尽量把通话中的声音也发送出去",
                        checked = config.optString("capture_call") == "1",
                        onCheckedChange = { on -> model.updateConfig { it.put("capture_call", if (on) 1 else 0) } },
                    )
                }
            }

            item(key = "serviceTitle") { SmallTitle("服务") }
            item(key = "serviceCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    ArrowPreference(
                        title = "重启发射服务",
                        summary = if (status.running) "修改设置后重启可立即生效" else "服务当前没有运行",
                        onClick = { model.restartService() },
                    )
                }
            }

            item(key = "micTitle") { SmallTitle("虚拟麦克风") }
            item(key = "micCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    insideMargin = PaddingValues(16.dp),
                ) {
                    Text(
                        text = "本应用同时是一个 LSPosed 模块，可把其他 App 的麦克风输入替换成接收端经 WiFi 回传的声音。\n\n" +
                            "1. 在 LSPosed 里启用「WiFiAudio 管理器」，作用域勾选要使用麦克风的 App\n" +
                            "2. 重新打开这些 App\n" +
                            "3. 接收端连接发射端后打开「麦克风 → 麦克风转发」\n" +
                            "4. 接收端关闭转发或断线后，自动回退到本机麦克风\n\n" +
                            "只对走 AudioRecord 的 App 生效，运营商电话无法替换。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            item(key = "appearanceTitle") { SmallTitle("外观") }
            item(key = "appearanceCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    OverlayDropdownPreference(
                        title = "主题",
                        summary = "选择界面的深浅色",
                        items = listOf("跟随系统", "浅色", "深色"),
                        selectedIndex = themeIndex,
                        onSelectedIndexChange = { index ->
                            onThemeChange(
                                when (index) {
                                    1 -> "light"
                                    2 -> "dark"
                                    else -> "system"
                                },
                            )
                        },
                    )
                    OverlayDropdownPreference(
                        title = "界面风格",
                        summary = if (styleIndex == 1) "Material 3 Expressive，谷歌原生风格" else "Miuix，小米系统风格",
                        items = listOf("Miuix", "Material 3 Expressive"),
                        selectedIndex = styleIndex,
                        onSelectedIndexChange = { index -> onStyleChange(if (index == 1) "m3e" else "miuix") },
                    )
                }
            }

            item(key = "logTitle") { SmallTitle("服务日志") }
            item(key = "logCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    insideMargin = PaddingValues(16.dp),
                ) {
                    Text(
                        text = model.logText.ifBlank { "服务运行后这里会显示最近的日志" },
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        OverlayDialog(
            show = showPortDialog,
            title = "端口设置",
            onDismissRequest = { showPortDialog = false },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextField(
                    state = tcpField,
                    label = "TCP 端口",
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                TextField(
                    state = httpField,
                    label = "HTTP 端口",
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                if (portError.isNotEmpty()) {
                    Text(
                        text = portError,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.error,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    TextButton(
                        text = "取消",
                        onClick = { showPortDialog = false },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = "确定",
                        onClick = {
                            val tcp = tcpField.text.toString().trim().toIntOrNull()
                            val http = httpField.text.toString().trim().toIntOrNull()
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
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** 语义化的成功状态色（Miuix 颜色角色里没有 success） */
@Composable
internal fun runningColor(): Color {
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    return if (dark) Color(0xFF4CAF50) else Color(0xFF2E7D32)
}

@Composable
private fun InfoRow(label: String, value: String, valueColor: Color = Color.Unspecified) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body2,
            color = valueColor.takeIf { it != Color.Unspecified } ?: MiuixTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}
