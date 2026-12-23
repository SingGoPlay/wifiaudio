package com.wifiaudio.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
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

/**
 * WiFiAudio 接收端
 *
 * 连接发射端并播放收到的 PCM 音频，播放引擎在 PlayerService 中，界面使用 Miuix 组件库。
 */
class MainActivity : ComponentActivity() {

    private lateinit var prefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("wifiaudio_prefs", MODE_PRIVATE)
        loadFormFromPrefs(prefs)

        PlayerService.setStateListener(object : PlayerService.StateListener {
            override fun onState(state: String, msg: String, codec: String, rate: Int, channels: Int) {
                runOnUiThread { AppState.onPlayerState(state, msg) }
            }
        })
        PlayerService.setStatsListener(object : PlayerService.StatsListener {
            override fun onStats(transport: String?, codec: String?, rate: Int, channels: Int, kbps: Int,
                                 audioMs: Int, jitterMs: Int, latencyMs: Int, rxKb: Int, decFrames: Int,
                                 targetMs: Int, dropped: Long, underruns: Long, output: String?,
                                 logs: java.util.ArrayList<String>?) {
                runOnUiThread {
                    AppState.transport = transport ?: "-"
                    AppState.codec = codec ?: "-"
                    AppState.rate = rate
                    AppState.channels = channels
                    AppState.kbps = kbps
                    AppState.audioMs = audioMs
                    AppState.jitterMs = jitterMs
                    AppState.latencyMs = latencyMs
                    AppState.rxKb = rxKb
                    AppState.targetMs = targetMs
                    AppState.dropped = dropped
                    AppState.underrun = underruns
                    AppState.output = output ?: ""
                    AppState.logs = logs?.toList() ?: emptyList()
                }
            }
        })
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        }
        setContent {
            App(this, prefs)
        }
        registerReceivers()
    }

    private fun registerReceivers() {
        val sf = IntentFilter(PlayerService.ACTION_STATE)
        val st = IntentFilter(PlayerService.ACTION_STATS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, sf, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(statsReceiver, st, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(stateReceiver, sf)
            registerReceiver(statsReceiver, st)
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != PlayerService.ACTION_STATE) return
            val state = intent.getStringExtra(PlayerService.EXTRA_STATE) ?: ""
            val msg = intent.getStringExtra(PlayerService.EXTRA_MSG) ?: ""
            AppState.onPlayerState(state, msg)
        }
    }

    private val statsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != PlayerService.ACTION_STATS) return
            AppState.transport = intent.getStringExtra(PlayerService.EXTRA_CUR_TRANSPORT) ?: "-"
            AppState.codec = intent.getStringExtra(PlayerService.EXTRA_CODEC) ?: "-"
            AppState.rate = intent.getIntExtra(PlayerService.EXTRA_RATE, 0)
            AppState.channels = intent.getIntExtra(PlayerService.EXTRA_CHANNELS, 0)
            AppState.kbps = intent.getIntExtra(PlayerService.EXTRA_BITRATE, 0)
            AppState.audioMs = intent.getIntExtra(PlayerService.EXTRA_AUDIO_MS, 0)
            AppState.jitterMs = intent.getIntExtra(PlayerService.EXTRA_JITTER_MS, 0)
            AppState.latencyMs = intent.getIntExtra(PlayerService.EXTRA_LATENCY_MS, 0)
            AppState.rxKb = intent.getIntExtra(PlayerService.EXTRA_RX_KB, 0)
            AppState.targetMs = intent.getIntExtra(PlayerService.EXTRA_TARGET_MS, 0)
            AppState.dropped = intent.getLongExtra(PlayerService.EXTRA_DROPPED, 0)
            AppState.underrun = intent.getLongExtra(PlayerService.EXTRA_UNDERRUN, 0)
            AppState.output = intent.getStringExtra(PlayerService.EXTRA_OUTPUT) ?: ""
            val ls = intent.getStringArrayListExtra(PlayerService.EXTRA_LOG)
            if (ls != null) AppState.logs = ls.toList()
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(stateReceiver) } catch (_: Throwable) {}
        try { unregisterReceiver(statsReceiver) } catch (_: Throwable) {}
        PlayerService.setStateListener(null)
        PlayerService.setStatsListener(null)
        super.onDestroy()
    }
}

/** 播放状态与实时统计（Compose 可观察） */
object AppState {
    var connected by mutableStateOf(false)
    var state by mutableStateOf("idle")
    var statusText by mutableStateOf("还没有连接发射端")

    var transport by mutableStateOf("-")
    var codec by mutableStateOf("-")
    var rate by mutableStateOf(0)
    var channels by mutableStateOf(0)
    var kbps by mutableStateOf(0)
    var audioMs by mutableStateOf(0)
    var jitterMs by mutableStateOf(0)
    var latencyMs by mutableStateOf(0)
    var rxKb by mutableStateOf(0)
    var targetMs by mutableStateOf(0)
    var dropped by mutableStateOf(0L)
    var underrun by mutableStateOf(0L)
    var output by mutableStateOf("")
    var logs by mutableStateOf(emptyList<String>())

    fun onPlayerState(state: String, msg: String) {
        when (state) {
            "playing", "connecting" -> connected = true
            "error", "stopped" -> connected = false
            else -> return
        }
        this.state = state
        statusText = msg
    }
}

/** 连接表单状态 */
object FormState {
    var ip by mutableStateOf("")
    var port by mutableStateOf("47800")
    var transportIdx by mutableStateOf(0)
    var outputIdx by mutableStateOf(0)
    var decodeIdx by mutableStateOf(0)
    var bufferIdx by mutableStateOf(0)
    var customMs by mutableStateOf("")
    var volume by mutableStateOf(100)
    var autoReconnect by mutableStateOf(false)
}

private fun loadFormFromPrefs(prefs: SharedPreferences) {
    FormState.ip = prefs.getString("last_ip", "") ?: ""
    FormState.port = prefs.getString("last_port", "47800") ?: "47800"
    FormState.transportIdx = prefs.getInt("last_transport", 0).coerceIn(0, 1)
    FormState.outputIdx = prefs.getInt("last_output", 0)
    FormState.decodeIdx = prefs.getInt("last_decode", 0)
    FormState.bufferIdx = prefs.getInt("last_buffer", 0)
    FormState.customMs = prefs.getString("last_custom_ms", "") ?: ""
    FormState.volume = prefs.getInt("last_volume", 100)
    FormState.autoReconnect = prefs.getBoolean("last_reconnect", false)
}

@Composable
private fun App(activity: ComponentActivity, prefs: SharedPreferences) {
    val themeMode = remember {
        mutableStateOf(
            prefs.getString("theme_mode", null)
                ?: if (prefs.getBoolean("night_mode", false)) "dark" else "system",
        )
    }
    val controller = remember(themeMode.value) {
        when (themeMode.value) {
            "light" -> ThemeController(ColorSchemeMode.Light)
            "dark" -> ThemeController(ColorSchemeMode.Dark)
            else -> ThemeController(ColorSchemeMode.System)
        }
    }
    MiuixTheme(controller = controller) {
        MainScreen(activity, prefs, themeMode)
    }
}

@Composable
private fun MainScreen(
    activity: ComponentActivity,
    prefs: SharedPreferences,
    themeMode: MutableState<String>,
) {
    val context = LocalContext.current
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

    LaunchedEffect(Unit) {
        updateTag = checkUpdate(context)
    }

    fun startConnect() {
        val raw = FormState.ip.trim()
        if (raw.isBlank()) {
            notify("请先填写发射端地址")
            return
        }
        // 支持 host、host:port、http://host:port/path 三种写法
        var host = raw
        if (host.contains("://")) host = host.substringAfter("://")
        val slash = host.indexOf('/')
        if (slash >= 0) host = host.substring(0, slash)
        var portOverride = 0
        val colon = host.lastIndexOf(':')
        if (colon > 0 && !host.substring(0, colon).contains(':')) {
            val h = host.substring(0, colon)
            val p = host.substring(colon + 1).toIntOrNull()
            if (h.isNotEmpty() && p != null && p in 1..65535) {
                host = h
                portOverride = p
            }
        }
        val port = if (portOverride > 0) portOverride else (FormState.port.trim().toIntOrNull() ?: 47800)
        prefs.edit()
            .putString("last_ip", raw)
            .putString("last_port", FormState.port)
            .putInt("last_transport", FormState.transportIdx)
            .putInt("last_output", FormState.outputIdx)
            .putInt("last_decode", FormState.decodeIdx)
            .putInt("last_buffer", FormState.bufferIdx)
            .putString("last_custom_ms", FormState.customMs)
            .putInt("last_volume", FormState.volume)
            .putBoolean("last_reconnect", FormState.autoReconnect)
            .apply()
        val buffer = when (FormState.bufferIdx) {
            1 -> "low"
            2 -> "high"
            3 -> "custom:" + (FormState.customMs.trim().toIntOrNull() ?: 80)
            else -> "auto"
        }
        val intent = Intent(context, PlayerService::class.java).setAction(PlayerService.ACTION_CONNECT)
        intent.putExtra(PlayerService.EXTRA_IP, host)
        intent.putExtra(PlayerService.EXTRA_PORT, port)
        intent.putExtra(PlayerService.EXTRA_TRANSPORT, "auto")
        intent.putExtra(PlayerService.EXTRA_BUFFER, buffer)
        intent.putExtra(PlayerService.EXTRA_AAUDIO, if (FormState.outputIdx == 1) "1" else "0")
        intent.putExtra(PlayerService.EXTRA_VOLUME, FormState.volume)
        intent.putExtra(PlayerService.EXTRA_AUTORECONNECT, if (FormState.autoReconnect) "1" else "0")
        intent.putExtra(PlayerService.EXTRA_DECODE_MODE, "auto")
        intent.putExtra(PlayerService.EXTRA_DECODER_NAME, "")
        context.startForegroundService(intent)
        AppState.onPlayerState("connecting", "正在连接 $host:$port")
    }

    fun stopConnection() {
        val intent = Intent(context, PlayerService::class.java).setAction(PlayerService.ACTION_STOP)
        context.startService(intent)
        AppState.onPlayerState("stopped", "已断开连接")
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

    fun applyPreset(index: Int) {
        val p = presets.value.getOrNull(index) ?: return
        presetIndex = index
        FormState.ip = p.optString("ip")
        FormState.port = p.optString("port", "47800")
        FormState.transportIdx = p.optInt("transport")
        FormState.outputIdx = p.optInt("output")
        FormState.decodeIdx = p.optInt("decode")
        FormState.bufferIdx = p.optInt("buffer")
        prefs.edit()
            .putString("last_ip", FormState.ip)
            .putString("last_port", FormState.port)
            .putInt("last_transport", FormState.transportIdx)
            .putInt("last_output", FormState.outputIdx)
            .putInt("last_decode", FormState.decodeIdx)
            .putInt("last_buffer", FormState.bufferIdx)
            .apply()
    }

    fun savePreset(name: String) {
        val list = presets.value.toMutableList()
        val jo = JSONObject()
        jo.put("name", name)
        jo.put("ip", FormState.ip)
        jo.put("port", FormState.port)
        jo.put("transport", FormState.transportIdx)
        jo.put("output", FormState.outputIdx)
        jo.put("decode", FormState.decodeIdx)
        jo.put("buffer", FormState.bufferIdx)
        list.add(jo)
        presets.value = list
        savePresets(prefs, list)
    }

    val stateLabel = when (AppState.state) {
        "playing" -> "正在播放"
        "connecting" -> "正在连接"
        "error" -> "连接失败"
        "stopped" -> "已断开"
        else -> "未连接"
    }
    val presetNames = presets.value.map { it.optString("name", "未命名") }
    val themeIndex = when (themeMode.value) {
        "light" -> 1
        "dark" -> 2
        else -> 0
    }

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
                            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stateLabel,
                                style = MiuixTheme.textStyles.title4,
                                color = when (AppState.state) {
                                    "playing" -> successColor()
                                    "error" -> MiuixTheme.colorScheme.error
                                    else -> MiuixTheme.colorScheme.onSurface
                                },
                                fontWeight = FontWeight.Medium,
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
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = { if (AppState.connected) stopConnection() else startConnect() },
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

            if (AppState.connected) {
                item(key = "statsTitle") { SmallTitle("实时状态") }
                item(key = "statsCard") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp),
                        insideMargin = PaddingValues(16.dp),
                    ) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            StatCell("采样率", if (AppState.rate > 0) "${AppState.rate / 1000} kHz" else "—", Modifier.weight(1f))
                            StatCell("码率", if (AppState.kbps > 0) "${AppState.kbps} kbps" else "—", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(modifier = Modifier.fillMaxWidth()) {
                            StatCell("缓冲", "${AppState.audioMs} ms", Modifier.weight(1f))
                            StatCell("延迟", "${AppState.latencyMs} ms", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(modifier = Modifier.fillMaxWidth()) {
                            StatCell("抖动", if (AppState.jitterMs > 0) "${AppState.jitterMs} ms" else "—", Modifier.weight(1f))
                            StatCell("目标缓冲", if (AppState.targetMs > 0) "${AppState.targetMs} ms" else "—", Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(modifier = Modifier.fillMaxWidth()) {
                            StatCell("跳帧", AppState.dropped.toString(), Modifier.weight(1f))
                            StatCell("下溢", AppState.underrun.toString(), Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(12.dp))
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
                        onSelectedIndexChange = { applyPreset(it) },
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
                            val intent = Intent(context, PlayerService::class.java)
                                .setAction(PlayerService.ACTION_TEST_TONE)
                            context.startService(intent)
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
                                savePreset(name)
                                presetIndex = presets.value.size - 1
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

/** 语义化的成功状态色（Miuix 颜色角色里没有 success） */
@Composable
private fun successColor(): Color {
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

private data class SenderAddr(val host: String, val port: Int)

/** 监听发射端的局域网发现广播（UDP 47802），返回发现的发射端列表 */
private suspend fun scanSenders(timeoutMs: Long): List<SenderAddr> = withContext(Dispatchers.IO) {
    val found = LinkedHashMap<String, SenderAddr>()
    var socket: DatagramSocket? = null
    try {
        socket = DatagramSocket(null).apply {
            reuseAddress = true
            broadcast = true
            soTimeout = 700
            bind(InetSocketAddress(47802))
        }
        val buffer = ByteArray(256)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
                val text = String(packet.data, packet.offset, packet.length)
                val parts = text.split("|")
                if (parts.size >= 3 && parts[0].trim() == "WFAU-DISCOVER") {
                    val host = parts[1].trim()
                    val port = parts[2].trim().toIntOrNull() ?: 47800
                    if (host.isNotEmpty()) found[host] = SenderAddr(host, port)
                }
            } catch (_: java.net.SocketTimeoutException) {
                // 继续等待，直到时间窗结束
            }
        }
    } catch (_: Throwable) {
    } finally {
        try { socket?.close() } catch (_: Throwable) {}
    }
    found.values.toList()
}

private fun loadPresets(prefs: SharedPreferences): List<JSONObject> {
    return try {
        val arr = JSONArray(prefs.getString("presets", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }
    } catch (_: Throwable) {
        emptyList()
    }
}

private fun savePresets(prefs: SharedPreferences, list: List<JSONObject>) {
    val arr = JSONArray()
    list.forEach { arr.put(it) }
    prefs.edit().putString("presets", arr.toString()).apply()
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
