package com.wifiaudio.manager

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.ButtonDefaults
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

/**
 * WiFiAudio 管理器
 *
 * 通过 RootShell 读写发射端配置并启停服务，界面使用 Miuix 组件库。
 */
class MainActivity : ComponentActivity() {

    private lateinit var prefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("wifiaudio_manager_prefs", MODE_PRIVATE)
        setContent {
            App(prefs)
        }
    }
}

@Composable
private fun App(prefs: SharedPreferences) {
    val themeMode = remember {
        mutableStateOf(prefs.getString("theme_mode", "system") ?: "system")
    }
    val controller = remember(themeMode.value) {
        when (themeMode.value) {
            "light" -> ThemeController(ColorSchemeMode.Light)
            "dark" -> ThemeController(ColorSchemeMode.Dark)
            else -> ThemeController(ColorSchemeMode.System)
        }
    }
    MiuixTheme(controller = controller) {
        MainScreen(prefs, themeMode)
    }
}

/** 发射端状态快照 */
private data class SenderStatus(
    val running: Boolean = false,
    val ip: String = "",
    val codec: String = "",
    val rateKHz: Int = 0,
    val bitrate: String = "",
    val modeLabel: String = "",
    val transport: String = "",
    val tcpPort: Int = 0,
    val udpPort: Int = 0,
    val httpPort: Int = 0,
    val clients: Int = 0,
    val drops: Long = 0,
    val lastError: String = "",
)

private fun parseStatus(json: String): SenderStatus {
    return try {
        val st = JSONObject(json)
        val mode = when (st.optString("mode", "")) {
            "turbo" -> "极致低延迟"
            "hifi" -> "极致高音质"
            "balanced" -> "均衡"
            else -> st.optString("mode", "")
        }
        val rate = st.optInt("sampleRate", 0)
        val bitrateValue = st.optLong("bitrate", 0)
        val bitrate = when {
            bitrateValue >= 1_000_000 -> String.format("%.1f Mbps", bitrateValue / 1_000_000.0)
            bitrateValue > 0 -> (bitrateValue / 1000).toString() + " kbps"
            else -> ""
        }
        SenderStatus(
            running = st.optBoolean("running", false),
            ip = st.optString("ip", ""),
            codec = st.optString("codec", ""),
            rateKHz = rate / 1000,
            bitrate = bitrate,
            modeLabel = mode,
            transport = st.optString("transport", "").uppercase(),
            tcpPort = st.optInt("tcpPort", 0),
            udpPort = st.optInt("udpPort", 0),
            httpPort = st.optInt("httpPort", 0),
            clients = st.optInt("clients", 0),
            drops = st.optLong("mixerDrops", 0),
            lastError = st.optString("lastError", ""),
        )
    } catch (_: Throwable) {
        SenderStatus()
    }
}

@Composable
private fun MainScreen(prefs: SharedPreferences, themeMode: MutableState<String>) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState: LazyListState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    var config by remember { mutableStateOf(loadConfig()) }
    var status by remember { mutableStateOf(SenderStatus()) }
    var logText by remember { mutableStateOf("") }
    var updateTag by remember { mutableStateOf("") }

    var showPortDialog by remember { mutableStateOf(false) }
    var portError by remember { mutableStateOf("") }
    val tcpField = rememberTextFieldState("47800")
    val httpField = rememberTextFieldState("47801")

    val context = androidx.compose.ui.platform.LocalContext.current

    fun notify(message: String) {
        scope.launch {
            snackbarHostState.showSnackbar(message)
        }
    }

    fun refreshStatus() {
        val raw = runCatching { RootShell.readStatus() }.getOrNull()
        if (raw != null) status = parseStatus(raw)
    }

    /** 修改配置并立即写回发射端配置 */
    fun updateConfig(change: (JSONObject) -> Unit) {
        val next = JSONObject(config.toString())
        change(next)
        config = next
        scope.launch {
            val ok = withContext(Dispatchers.IO) { RootShell.writeConfig(next.toString()) }
            if (!ok) notify("保存失败，请检查 Root 权限")
        }
    }

    fun restartService() {
        scope.launch {
            withContext(Dispatchers.IO) { RootShell.service("restart") }
            notify("发射服务已重启")
            delay(800)
            refreshStatus()
        }
    }

    LaunchedEffect(Unit) {
        updateTag = checkUpdate(context)
    }

    LaunchedEffect(Unit) {
        while (true) {
            withContext(Dispatchers.IO) {
                refreshStatus()
                logText = RootShell.readFileBase64("/storage/emulated/0/WiFiAudio/capture.log")
                    ?.split("\n")?.takeLast(12)?.joinToString("\n")
                    ?: ""
            }
            delay(3000)
        }
    }

    val enabled = config.optString("enabled") == "1"
    val modeValue = config.optString("mode", "balanced")
    val modeIndex = when (modeValue) {
        "turbo", "game" -> 1
        "hifi", "music_stable", "stable" -> 2
        else -> 0
    }
    val selectedModeSummary = when (modeIndex) {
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
    val themeIndex = when (themeMode.value) {
        "light" -> 1
        "dark" -> 2
        else -> 0
    }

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
            if (updateTag.isNotEmpty()) {
                item(key = "updateTitle") { SmallTitle("版本更新") }
                item(key = "update") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        ArrowPreference(
                            title = "发现新版本 $updateTag",
                            summary = "点击前往 GitHub 下载",
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/SingGoPlay/wifiaudio/releases/latest")),
                                    )
                                }
                            },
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
                        onCheckedChange = { on ->
                            updateConfig { it.put("enabled", if (on) 1 else 0) }
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    RootShell.service(if (on) "start" else "stop")
                                }
                                notify(if (on) "正在开启发射服务" else "已停止发射服务")
                                delay(if (on) 1200L else 300L)
                                refreshStatus()
                            }
                        },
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
                                    color = statusColor(),
                                    style = MiuixTheme.textStyles.subtitle,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = buildString {
                                        if (status.ip.isNotEmpty()) append("  ").append(status.ip)
                                    },
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    style = MiuixTheme.textStyles.footnote1,
                                )
                            }
                            InfoRow("采样率", if (status.rateKHz > 0) "${status.rateKHz} kHz" else "未知")
                            InfoRow("码率", status.bitrate.ifEmpty { "未知" })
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
                        summary = selectedModeSummary,
                        items = listOf("均衡", "极致低延迟", "极致高音质"),
                        selectedIndex = modeIndex,
                        onSelectedIndexChange = { index ->
                            updateConfig { it.put("mode", listOf("balanced", "turbo", "hifi")[index]) }
                        },
                    )
                    OverlayDropdownPreference(
                        title = "传输协议",
                        summary = transportSummary,
                        items = listOf("TCP", "UDP"),
                        selectedIndex = if (transportUdp) 1 else 0,
                        enabled = modeIndex == 0,
                        onSelectedIndexChange = { index ->
                            updateConfig { it.put("transport", if (index == 1) "udp" else "tcp") }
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
                            updateConfig { it.put("pcm_rate", arrayOf("auto", "48000", "96000", "192000")[index]) }
                        },
                    )
                    SwitchPreference(
                        title = "本地外放",
                        summary = "关闭后手机不出声，只把声音发送到接收端",
                        checked = config.optString("local_render") == "1",
                        onCheckedChange = { on ->
                            updateConfig { it.put("local_render", if (on) 1 else 0) }
                        },
                    )
                    SwitchPreference(
                        title = "通话捕获",
                        summary = "尽量把通话中的声音也发送出去",
                        checked = config.optString("capture_call") == "1",
                        onCheckedChange = { on ->
                            updateConfig { it.put("capture_call", if (on) 1 else 0) }
                        },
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
                        onClick = { restartService() },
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
                            val value = when (index) {
                                1 -> "light"
                                2 -> "dark"
                                else -> "system"
                            }
                            themeMode.value = value
                            prefs.edit().putString("theme_mode", value).apply()
                        },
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
                        text = logText.ifBlank { "服务运行后这里会显示最近的日志" },
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            if (logText.isBlank() && !status.running) {
                // 未运行时没有日志，占位文案已在上方卡片中说明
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
                                updateConfig {
                                    it.put("tcp_port", tcp)
                                    it.put("http_port", http)
                                }
                                notify("端口已保存，重启服务后生效")
                                showPortDialog = false
                            }
                        },
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** 语义化的成功状态色（Miuix 颜色角色里没有 success） */
@Composable
private fun statusColor(): Color {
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

private fun loadConfig(): JSONObject {
    return try {
        JSONObject(RootShell.readConfig() ?: "{}")
    } catch (_: Throwable) {
        JSONObject()
    }
}

// ================= 更新检测 =================

/** 比较版本号，latest 比 current 新时返回 true */
private fun isNewer(latest: String, current: String): Boolean {
    val l = latest.removePrefix("v").trim().split(".").mapNotNull { it.toIntOrNull() }
    val c = current.trim().split(".").mapNotNull { it.toIntOrNull() }
    for (i in 0 until maxOf(l.size, c.size)) {
        val a = l.getOrElse(i) { 0 }
        val b = c.getOrElse(i) { 0 }
        if (a != b) return a > b
    }
    return false
}

/** 检查 GitHub Releases 最新版本，有新版本返回 tag，否则返回空串 */
private suspend fun checkUpdate(ctx: Context): String {
    val current = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (_: Throwable) {
        ""
    }
    return withContext(Dispatchers.IO) {
        try {
            val conn = java.net.URL("https://api.github.com/repos/SingGoPlay/wifiaudio/releases/latest").openConnection()
            conn.connectTimeout = 6000
            conn.readTimeout = 6000
            val text = conn.getInputStream().bufferedReader().use { it.readText() }
            val tag = JSONObject(text).optString("tag_name", "")
            if (tag.isNotEmpty() && isNewer(tag, current)) tag else ""
        } catch (_: Throwable) {
            ""
        }
    }
}
