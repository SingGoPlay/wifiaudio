package com.wifiaudio.receiver

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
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

/** Miuix 风格的接收端界面 */
@Composable
internal fun MiuixReceiverApp(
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
        MiuixReceiverScreen(context, prefs, themeMode, uiStyle, onThemeChange, onStyleChange)
    }
}

@Composable
private fun MiuixReceiverScreen(
    context: Context,
    prefs: SharedPreferences,
    themeMode: String,
    uiStyle: String,
    onThemeChange: (String) -> Unit,
    onStyleChange: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = MiuixScrollBehavior()

    var updateTag by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var nearbyText by remember { mutableStateOf("") }
    var showPresetDialog by remember { mutableStateOf(false) }
    var presetNameError by remember { mutableStateOf("") }
    var presetIndex by remember { mutableIntStateOf(0) }
    val presets = remember { mutableStateOf(loadPresets(prefs)) }

    val ipField = rememberTextFieldState(FormState.ip)
    val portField = rememberTextFieldState(FormState.port)
    val customMsField = rememberTextFieldState(FormState.customMs)
    val presetNameField = rememberTextFieldState("")
    val recordMinField = rememberTextFieldState(FormState.recordCustomText)

    fun notify(message: String) {
        scope.launch {
            snackbarHostState.showSnackbar(message)
        }
    }

    // 输入框与表单状态双向同步
    LaunchedEffect(Unit) {
        snapshotFlow { ipField.text.toString() }.collect { if (FormState.ip != it) FormState.ip = it }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { portField.text.toString() }.collect { if (FormState.port != it) FormState.port = it }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { customMsField.text.toString() }.collect { if (FormState.customMs != it) FormState.customMs = it }
    }
    LaunchedEffect(FormState.ip) {
        if (ipField.text.toString() != FormState.ip) ipField.setTextAndPlaceCursorAtEnd(FormState.ip)
    }
    LaunchedEffect(FormState.port) {
        if (portField.text.toString() != FormState.port) portField.setTextAndPlaceCursorAtEnd(FormState.port)
    }
    LaunchedEffect(FormState.customMs) {
        if (customMsField.text.toString() != FormState.customMs) customMsField.setTextAndPlaceCursorAtEnd(FormState.customMs)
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
        snapshotFlow { recordMinField.text.toString() }.collect { text ->
            if (FormState.recordCustomText != text) {
                FormState.recordCustomText = text
                val m = text.trim().toIntOrNull()
                if (m != null && m in 1..360 && m != FormState.recordMinutes) {
                    FormState.recordMinutes = m
                    applyRecordSettings(context, prefs)
                }
            }
        }
    }
    LaunchedEffect(FormState.recordCustomText) {
        if (recordMinField.text.toString() != FormState.recordCustomText) {
            recordMinField.setTextAndPlaceCursorAtEnd(FormState.recordCustomText)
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
        LinkState.Playing -> MiuixGreen()
        LinkState.Error -> MiuixTheme.colorScheme.error
        LinkState.Connecting -> MiuixTheme.colorScheme.primary
        LinkState.Idle -> MiuixTheme.colorScheme.onSurfaceVariantSummary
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
            TopAppBar(
                title = "WiFiAudio 接收端",
                subtitle = "连接发射端播放声音",
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(state = snackbarHostState) },
    ) { padding ->
        val layoutDirection = LocalLayoutDirection.current
        LazyColumn(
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
                            onClick = { openLatestRelease(context) },
                        )
                    }
                }
            }

            item(key = "statusTitle") { SmallTitle("实时状态") }
            item(key = "statusCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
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
                                style = MiuixTheme.textStyles.title4,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                            Spacer(Modifier.weight(1f))
                            if (AppState.output.isNotEmpty()) {
                                Text(
                                    text = AppState.output,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                        Text(
                            text = AppState.statusText,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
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
                                StatCell("采样率", if (AppState.rate > 0) "${AppState.rate / 1000} kHz" else "—", Modifier.weight(1f))
                                StatCell("码率", if (AppState.kbps > 0) "${AppState.kbps} kbps" else "—", Modifier.weight(1f))
                            }
                            Row(modifier = Modifier.fillMaxWidth()) {
                                StatCell("缓冲", "${AppState.audioMs} ms", Modifier.weight(1f))
                                StatCell("延迟", "${AppState.latencyMs} ms", Modifier.weight(1f))
                            }
                            Row(modifier = Modifier.fillMaxWidth()) {
                                StatCell("抖动", if (AppState.jitterMs > 0) "${AppState.jitterMs} ms" else "—", Modifier.weight(1f))
                                StatCell("目标缓冲", if (AppState.targetMs > 0) "${AppState.targetMs} ms" else "—", Modifier.weight(1f))
                            }
                            Row(modifier = Modifier.fillMaxWidth()) {
                                StatCell("跳帧", AppState.dropped.toString(), Modifier.weight(1f))
                                StatCell("下溢", AppState.underrun.toString(), Modifier.weight(1f))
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
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }

            item(key = "connectTitle") { SmallTitle("连接") }
            item(key = "connectCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                    ) {
                        Button(
                            onClick = {
                                if (AppState.connected) {
                                    disconnectReceiver(context)
                                } else if (!connectReceiver(context, prefs)) {
                                    notify("请先填写发射端地址")
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = if (AppState.connected) {
                                ButtonDefaults.buttonColors()
                            } else {
                                ButtonDefaults.buttonColorsPrimary()
                            },
                        ) {
                            Text(
                                text = if (AppState.connected) "断开连接" else "连接",
                                style = MiuixTheme.textStyles.button,
                            )
                        }
                    }
                    ArrowPreference(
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

            item(key = "addressCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TextField(
                            state = ipField,
                            label = "发射端地址",
                            useLabelAsPlaceholder = true,
                            modifier = Modifier.fillMaxWidth(),
                            lineLimits = TextFieldLineLimits.SingleLine,
                        )
                        TextField(
                            state = portField,
                            label = "端口",
                            useLabelAsPlaceholder = true,
                            modifier = Modifier.fillMaxWidth(),
                            lineLimits = TextFieldLineLimits.SingleLine,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    OverlayDropdownPreference(
                        title = "输出",
                        summary = if (FormState.outputIdx == 1) "AAudio 低延迟输出" else "AudioTrack 输出",
                        items = listOf("AudioTrack", "AAudio 低延迟"),
                        selectedIndex = FormState.outputIdx,
                        onSelectedIndexChange = { FormState.outputIdx = it },
                    )
                    OverlayDropdownPreference(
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
                        items = listOf("自动", "低延迟", "高音质", "自定义"),
                        selectedIndex = FormState.bufferIdx,
                        onSelectedIndexChange = { FormState.bufferIdx = it },
                    )
                    if (FormState.bufferIdx == 3) {
                        TextField(
                            state = customMsField,
                            label = "缓冲毫秒数，范围 20 到 500",
                            useLabelAsPlaceholder = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .padding(bottom = 8.dp),
                            lineLimits = TextFieldLineLimits.SingleLine,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    SwitchPreference(
                        title = "自动重连",
                        summary = "连接意外断开后每 3 秒重试一次",
                        checked = FormState.autoReconnect,
                        onCheckedChange = { FormState.autoReconnect = it },
                    )
                }
            }

            item(key = "presetTitle") { SmallTitle("连接预设") }
            item(key = "presetCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    OverlayDropdownPreference(
                        title = "选择预设",
                        summary = if (presetNames.isEmpty()) "还没有保存的预设" else "选中后填入连接配置",
                        items = presetNames.ifEmpty { listOf("还没有保存的预设") },
                        selectedIndex = presetIndex.coerceIn(0, maxOf(0, presetNames.size - 1)),
                        enabled = presetNames.isNotEmpty(),
                        onSelectedIndexChange = { index ->
                            presetIndex = index
                            presets.value.getOrNull(index)?.let { applyPresetToForm(it, prefs) }
                        },
                    )
                    ArrowPreference(
                        title = "保存当前配置为预设",
                        summary = "把地址和上面的选项保存下来",
                        onClick = {
                            presetNameField.setTextAndPlaceCursorAtEnd("")
                            presetNameError = ""
                            showPresetDialog = true
                        },
                    )
                }
            }

            item(key = "recordTitle") { SmallTitle("录制") }
            item(key = "recordCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    SwitchPreference(
                        title = "录制音频",
                        summary = when {
                            !FormState.recordEnabled -> "把收到的 PCM 数据保存为 WAV 文件"
                            AppState.connected -> "正在录制，关闭开关或断开连接时保存当前文件"
                            else -> "连接后开始录制"
                        },
                        checked = FormState.recordEnabled,
                        onCheckedChange = { on -> toggleRecord(on) },
                    )
                    OverlayDropdownPreference(
                        title = "分段时长",
                        summary = "每 ${FormState.recordMinutes} 分钟保存一个文件",
                        items = listOf("1 分钟", "5 分钟", "15 分钟", "30 分钟", "60 分钟", "自定义"),
                        selectedIndex = if (FormState.recordCustomMode) 5
                        else RECORD_PRESETS.indexOf(FormState.recordMinutes).coerceAtLeast(0),
                        onSelectedIndexChange = { idx ->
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
                        TextField(
                            state = recordMinField,
                            label = "自定义分钟数，范围 1 到 360",
                            useLabelAsPlaceholder = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .padding(bottom = 8.dp),
                            lineLimits = TextFieldLineLimits.SingleLine,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    Text(
                        text = "文件保存到 Music/WiFiAudio，文件名包含开始录制的时间",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    )
                }
            }

            item(key = "micTitle") { SmallTitle("麦克风") }
            item(key = "micCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    SwitchPreference(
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
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    )
                }
            }

            item(key = "toolTitle") { SmallTitle("诊断") }
            item(key = "toolCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    ArrowPreference(
                        title = "播放测试音",
                        summary = "播放 1 秒 1 kHz 正弦波，检查本机扬声器",
                        onClick = {
                            playTestTone(context)
                            notify("正在播放测试音")
                        },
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

            item(key = "logTitle") { SmallTitle("运行日志") }
            item(key = "logCard") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    insideMargin = PaddingValues(16.dp),
                ) {
                    Text(
                        text = if (AppState.logs.isEmpty()) "连接后这里会显示运行日志"
                        else AppState.logs.takeLast(10).joinToString("\n"),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        OverlayDialog(
            show = showPresetDialog,
            title = "保存预设",
            onDismissRequest = { showPresetDialog = false },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextField(
                    state = presetNameField,
                    label = "预设名称",
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.SingleLine,
                )
                if (presetNameError.isNotEmpty()) {
                    Text(
                        text = presetNameError,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.error,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    TextButton(
                        text = "取消",
                        onClick = { showPresetDialog = false },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = "保存",
                        onClick = {
                            val name = presetNameField.text.toString().trim()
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
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** Miuix 颜色角色里没有成功色，这里补一个绿色 */
@Composable
internal fun MiuixGreen(): Color {
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    return if (dark) Color(0xFF4CAF50) else Color(0xFF2E7D32)
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.title4,
            color = MiuixTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
