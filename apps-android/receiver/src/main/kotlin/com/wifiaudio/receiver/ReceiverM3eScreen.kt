@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.wifiaudio.receiver

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Material 3 Expressive 风格的接收端界面 */
@Composable
internal fun M3eReceiverApp(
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
        M3eReceiverScreen(context, prefs, dark, themeMode, uiStyle, onThemeChange, onStyleChange)
    }
}

@Composable
private fun M3eReceiverScreen(
    context: Context,
    prefs: SharedPreferences,
    dark: Boolean,
    themeMode: String,
    uiStyle: String,
    onThemeChange: (String) -> Unit,
    onStyleChange: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    var updateTag by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var nearbyText by remember { mutableStateOf("") }
    var showPresetDialog by remember { mutableStateOf(false) }
    var presetNameError by remember { mutableStateOf("") }
    var presetName by remember { mutableStateOf("") }
    var presetIndex by remember { mutableIntStateOf(0) }
    val presets = remember { mutableStateOf(loadPresets(prefs)) }

    fun notify(message: String) {
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    fun setRecordEnabled(on: Boolean) {
        FormState.recordEnabled = on
        applyRecordSettings(context, prefs)
    }

    val recordPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            setRecordEnabled(true)
            notify("已开启录制")
        } else {
            notify("没有存储权限，无法保存到公共目录")
        }
    }

    fun toggleRecord(on: Boolean) {
        if (on && needsLegacyStoragePermission(context)) {
            recordPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            setRecordEnabled(on)
            notify(if (on) "已开启录制" else "已关闭录制")
        }
    }

    fun setMicEnabled(on: Boolean) {
        FormState.micEnabled = on
        applyMicSettings(context, prefs)
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            setMicEnabled(true)
            notify("已开启麦克风转发")
        } else {
            notify("没有麦克风权限，无法转发")
        }
    }

    fun toggleMic(on: Boolean) {
        if (on && needsMicPermission(context)) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            setMicEnabled(on)
            notify(if (on) "已开启麦克风转发" else "已关闭麦克风转发")
        }
    }

    LaunchedEffect(Unit) {
        updateTag = checkUpdate(context)
    }

    fun startScan() {
        if (scanning) return
        scanning = true
        nearbyText = ""
        scope.launch {
            val found = scanSenders(4500)
            scanning = false
            when {
                found.isEmpty() -> notify("没有找到发射端，请确认两台设备连接在同一个 WiFi")
                found.size == 1 -> {
                    FormState.ip = found[0].host
                    FormState.port = found[0].port.toString()
                    nearbyText = "${found[0].host}:${found[0].port}"
                    notify("已找到发射端 ${found[0].host}")
                }
                else -> {
                    nearbyText = found.joinToString("  ") { "${it.host}:${it.port}" }
                    notify("找到 ${found.size} 个发射端，请手动填写地址")
                }
            }
        }
    }

    val link = AppState.linkState
    val stateLabel = when (link) {
        LinkState.Playing -> "正在播放"
        LinkState.Connecting -> "正在连接"
        LinkState.Error -> "连接失败"
        LinkState.Idle -> "未连接"
    }
    val stateColor = when (link) {
        LinkState.Playing -> M3eGreen(dark)
        LinkState.Error -> MaterialTheme.colorScheme.error
        LinkState.Connecting -> MaterialTheme.colorScheme.primary
        LinkState.Idle -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val presetNames = presets.value.map { it.optString("name", "未命名") }
    val themeIndex = when (themeMode) {
        "light" -> 1
        "dark" -> 2
        else -> 0
    }
    val styleIndex = if (uiStyle == "m3e") 1 else 0

    Scaffold(
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text("WiFiAudio 接收端") },
                subtitle = { Text("连接发射端播放声音") },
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
            if (updateTag.isNotEmpty()) {
                item(key = "update") {
                    SectionTitle("版本更新")
                    M3eCard {
                        M3eActionRow(
                            title = "发现新版本 $updateTag",
                            summary = "点击前往 GitHub 下载",
                            onClick = { openLatestRelease(context) },
                        )
                    }
                }
            }

            item(key = "status") {
                SectionTitle("实时状态")
                M3eCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(stateColor),
                            )
                            Text(
                                text = stateLabel,
                                color = stateColor,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                            Spacer(Modifier.weight(1f))
                            if (AppState.output.isNotEmpty()) {
                                Text(
                                    text = AppState.output,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            text = AppState.statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (link == LinkState.Playing || AppState.connected) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                M3eStatCell("采样率", if (AppState.rate > 0) "${AppState.rate / 1000} kHz" else "—", Modifier.weight(1f))
                                M3eStatCell("码率", if (AppState.kbps > 0) "${AppState.kbps} kbps" else "—", Modifier.weight(1f))
                            }
                            Row(modifier = Modifier.fillMaxWidth()) {
                                M3eStatCell("缓冲", "${AppState.audioMs} ms", Modifier.weight(1f))
                                M3eStatCell("延迟", "${AppState.latencyMs} ms", Modifier.weight(1f))
                            }
                            Row(modifier = Modifier.fillMaxWidth()) {
                                M3eStatCell("抖动", if (AppState.jitterMs > 0) "${AppState.jitterMs} ms" else "—", Modifier.weight(1f))
                                M3eStatCell("目标缓冲", if (AppState.targetMs > 0) "${AppState.targetMs} ms" else "—", Modifier.weight(1f))
                            }
                            Row(modifier = Modifier.fillMaxWidth()) {
                                M3eStatCell("跳帧", AppState.dropped.toString(), Modifier.weight(1f))
                                M3eStatCell("下溢", AppState.underrun.toString(), Modifier.weight(1f))
                            }
                            Text(
                                text = buildString {
                                    append("协议 ").append(AppState.transport)
                                    append(" · 已接收 ")
                                    append(
                                        if (AppState.rxKb >= 1024) "${AppState.rxKb / 1024} MB"
                                        else "${AppState.rxKb} KB",
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "connect") {
                SectionTitle("连接")
                M3eCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                    ) {
                        androidx.compose.material3.Button(
                            onClick = {
                                if (AppState.connected) {
                                    disconnectReceiver(context)
                                } else if (!connectReceiver(context, prefs)) {
                                    notify("请先填写发射端地址")
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = if (AppState.connected) {
                                androidx.compose.material3.ButtonDefaults.buttonColors()
                            } else {
                                androidx.compose.material3.ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                )
                            },
                        ) {
                            Text(if (AppState.connected) "断开连接" else "连接")
                        }
                    }
                    M3eActionRow(
                        title = "搜索发射端",
                        summary = when {
                            scanning -> "正在搜索同一网络下的发射端"
                            nearbyText.isNotEmpty() -> nearbyText
                            else -> "搜索同一 WiFi 下的发射端并自动填入地址"
                        },
                        onClick = { startScan() },
                    )
                }
            }

            item(key = "address") {
                M3eCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = FormState.ip,
                            onValueChange = { FormState.ip = it },
                            label = { Text("发射端地址") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = FormState.port,
                            onValueChange = { FormState.port = it },
                            label = { Text("端口") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    M3eDropdownRow(
                        title = "输出",
                        summary = if (FormState.outputIdx == 1) "AAudio 低延迟输出" else "AudioTrack 输出",
                        options = listOf("AudioTrack", "AAudio 低延迟"),
                        selected = FormState.outputIdx,
                        onSelect = { FormState.outputIdx = it },
                    )
                    M3eDropdownRow(
                        title = "缓冲",
                        summary = when (FormState.bufferIdx) {
                            1 -> "低延迟优先"
                            2 -> "稳定优先"
                            3 -> {
                                val ms = FormState.customMs.trim().toIntOrNull()
                                if (ms != null) "自定义 $ms 毫秒" else "填写自定义缓冲毫秒数"
                            }
                            else -> "跟随发射端的模式自动选择"
                        },
                        options = listOf("自动", "低延迟", "高音质", "自定义"),
                        selected = FormState.bufferIdx,
                        onSelect = { FormState.bufferIdx = it },
                    )
                    if (FormState.bufferIdx == 3) {
                        OutlinedTextField(
                            value = FormState.customMs,
                            onValueChange = { FormState.customMs = it },
                            label = { Text("缓冲毫秒数，范围 20 到 500") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    M3eSwitchRow(
                        title = "自动重连",
                        summary = "连接意外断开后每 3 秒重试一次",
                        checked = FormState.autoReconnect,
                        onCheckedChange = { FormState.autoReconnect = it },
                    )
                }
            }

            item(key = "preset") {
                SectionTitle("连接预设")
                M3eCard {
                    M3eDropdownRow(
                        title = "选择预设",
                        summary = if (presetNames.isEmpty()) "还没有保存的预设" else "选中后填入连接配置",
                        options = presetNames.ifEmpty { listOf("还没有保存的预设") },
                        selected = presetIndex.coerceIn(0, maxOf(0, presetNames.size - 1)),
                        enabled = presetNames.isNotEmpty(),
                        onSelect = { index ->
                            presetIndex = index
                            presets.value.getOrNull(index)?.let { applyPresetToForm(it, prefs) }
                        },
                    )
                    M3eActionRow(
                        title = "保存当前配置为预设",
                        summary = "把地址和上面的选项保存下来",
                        onClick = {
                            presetName = ""
                            presetNameError = ""
                            showPresetDialog = true
                        },
                    )
                }
            }

            item(key = "record") {
                SectionTitle("录制")
                M3eCard {
                    M3eSwitchRow(
                        title = "录制音频",
                        summary = when {
                            !FormState.recordEnabled -> "把收到的 PCM 数据保存为 WAV 文件"
                            AppState.connected -> "正在录制，关闭开关或断开连接时保存当前文件"
                            else -> "连接后开始录制"
                        },
                        checked = FormState.recordEnabled,
                        onCheckedChange = { on -> toggleRecord(on) },
                    )
                    M3eDropdownRow(
                        title = "分段时长",
                        summary = "每 ${FormState.recordMinutes} 分钟保存一个文件",
                        options = listOf("1 分钟", "5 分钟", "15 分钟", "30 分钟", "60 分钟", "自定义"),
                        selected = if (FormState.recordCustomMode) 5
                        else RECORD_PRESETS.indexOf(FormState.recordMinutes).coerceAtLeast(0),
                        onSelect = { idx ->
                            if (idx < RECORD_PRESETS.size) {
                                FormState.recordCustomMode = false
                                FormState.recordMinutes = RECORD_PRESETS[idx]
                                FormState.recordCustomText = FormState.recordMinutes.toString()
                            } else {
                                FormState.recordCustomMode = true
                                FormState.recordCustomText = FormState.recordMinutes.toString()
                            }
                            applyRecordSettings(context, prefs)
                        },
                    )
                    if (FormState.recordCustomMode) {
                        OutlinedTextField(
                            value = FormState.recordCustomText,
                            onValueChange = { text ->
                                FormState.recordCustomText = text
                                val m = text.trim().toIntOrNull()
                                if (m != null && m in 1..360 && m != FormState.recordMinutes) {
                                    FormState.recordMinutes = m
                                    applyRecordSettings(context, prefs)
                                }
                            },
                            label = { Text("自定义分钟数，范围 1 到 360") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    Text(
                        text = "文件保存到 Music/WiFiAudio，文件名包含开始录制的时间",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    )
                }
            }

            item(key = "mic") {
                SectionTitle("麦克风")
                M3eCard {
                    M3eSwitchRow(
                        title = "麦克风转发",
                        summary = when {
                            !FormState.micEnabled -> "使用发射端自己的麦克风"
                            AppState.connected -> "本机麦克风的声音正在送往发射端"
                            else -> "连接后开始转发"
                        },
                        checked = FormState.micEnabled,
                        onCheckedChange = { on -> toggleMic(on) },
                    )
                    Text(
                        text = "开启后发射端 App 录音会使用本机麦克风，发射端硬件麦克风不再使用；在发射端安装并启用 WiFiAudio 虚拟麦克风模块后生效",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    )
                }
            }

            item(key = "tool") {
                SectionTitle("诊断")
                M3eCard {
                    M3eActionRow(
                        title = "播放测试音",
                        summary = "播放 1 秒 1 kHz 正弦波，检查本机扬声器",
                        onClick = {
                            playTestTone(context)
                            notify("正在播放测试音")
                        },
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
                SectionTitle("运行日志")
                M3eCard {
                    Text(
                        text = if (AppState.logs.isEmpty()) "连接后这里会显示运行日志"
                        else AppState.logs.takeLast(10).joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }

    if (showPresetDialog) {
        AlertDialog(
            onDismissRequest = { showPresetDialog = false },
            title = { Text("保存预设") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = presetName,
                        onValueChange = { presetName = it },
                        label = { Text("预设名称") },
                        singleLine = true,
                    )
                    if (presetNameError.isNotEmpty()) {
                        Text(
                            text = presetNameError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = presetName.trim()
                        if (name.isEmpty()) {
                            presetNameError = "请填写预设名称"
                        } else {
                            val list = presets.value.toMutableList()
                            list.add(buildPreset(name))
                            presets.value = list
                            savePresets(prefs, list)
                            presetIndex = list.size - 1
                            presetNameError = ""
                            showPresetDialog = false
                            notify("已保存预设 $name")
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showPresetDialog = false }) { Text("取消") }
            },
        )
    }
}

/** M3 颜色角色里没有成功色，这里补一个绿色 */
private fun M3eGreen(dark: Boolean): Color = if (dark) Color(0xFF4CAF50) else Color(0xFF2E7D32)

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
private fun M3eStatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            textAlign = TextAlign.Start,
        )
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
