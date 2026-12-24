package com.wifiaudio.receiver

import android.Manifest
import android.content.BroadcastReceiver
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

/**
 * WiFiAudio 接收端
 *
 * 连接发射端并播放收到的 PCM 音频，播放引擎在 PlayerService 中。界面可以在设置里选择 Miuix 或 Material 3 Expressive 两种风格。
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
            App(prefs)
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

@Composable
private fun App(prefs: SharedPreferences) {
    val context = LocalContext.current
    var uiStyle by remember { mutableStateOf(prefs.getString("ui_style", "miuix") ?: "miuix") }
    var themeMode by remember {
        mutableStateOf(
            prefs.getString("theme_mode", null)
                ?: if (prefs.getBoolean("night_mode", false)) "dark" else "system",
        )
    }
    val onStyleChange: (String) -> Unit = { value ->
        uiStyle = value
        prefs.edit().putString("ui_style", value).apply()
    }
    val onThemeChange: (String) -> Unit = { value ->
        themeMode = value
        prefs.edit().putString("theme_mode", value).apply()
    }
    if (uiStyle == "m3e") {
        M3eReceiverApp(context, prefs, themeMode, uiStyle, onThemeChange, onStyleChange)
    } else {
        MiuixReceiverApp(context, prefs, themeMode, uiStyle, onThemeChange, onStyleChange)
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

/** 连接状态分类，用来决定状态栏颜色 */
enum class LinkState { Idle, Connecting, Playing, Error }

val AppState.linkState: LinkState
    get() = when (state) {
        "playing" -> LinkState.Playing
        "connecting" -> LinkState.Connecting
        "error" -> LinkState.Error
        else -> LinkState.Idle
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
    var recordEnabled by mutableStateOf(false)
    var recordMinutes by mutableStateOf(5)
    var recordCustomMode by mutableStateOf(false)
    var recordCustomText by mutableStateOf("5")
    var micEnabled by mutableStateOf(false)
}

internal val RECORD_PRESETS = listOf(1, 5, 15, 30, 60)

internal fun loadFormFromPrefs(prefs: SharedPreferences) {
    FormState.ip = prefs.getString("last_ip", "") ?: ""
    FormState.port = prefs.getString("last_port", "47800") ?: "47800"
    FormState.transportIdx = prefs.getInt("last_transport", 0).coerceIn(0, 1)
    FormState.outputIdx = prefs.getInt("last_output", 0)
    FormState.decodeIdx = prefs.getInt("last_decode", 0)
    FormState.bufferIdx = prefs.getInt("last_buffer", 0)
    FormState.customMs = prefs.getString("last_custom_ms", "") ?: ""
    FormState.volume = prefs.getInt("last_volume", 100)
    FormState.autoReconnect = prefs.getBoolean("last_reconnect", false)
    FormState.recordEnabled = prefs.getBoolean("record_enabled", false)
    val savedMinutes = prefs.getInt("record_minutes", 5).coerceIn(1, 360)
    FormState.recordMinutes = savedMinutes
    FormState.recordCustomMode = prefs.getBoolean("record_custom", false) || savedMinutes !in RECORD_PRESETS
    FormState.recordCustomText = savedMinutes.toString()
    FormState.micEnabled = prefs.getBoolean("mic_enabled", false)
}

/** 把表单保存的地址、端口和选项写回 SharedPreferences */
internal fun saveFormToPrefs(prefs: SharedPreferences) {
    prefs.edit()
        .putString("last_ip", FormState.ip.trim())
        .putString("last_port", FormState.port)
        .putInt("last_transport", FormState.transportIdx)
        .putInt("last_output", FormState.outputIdx)
        .putInt("last_decode", FormState.decodeIdx)
        .putInt("last_buffer", FormState.bufferIdx)
        .putString("last_custom_ms", FormState.customMs)
        .putInt("last_volume", FormState.volume)
        .putBoolean("last_reconnect", FormState.autoReconnect)
        .putBoolean("mic_enabled", FormState.micEnabled)
        .apply()
}

/** 发起连接；返回 false 表示地址为空，没有发起 */
internal fun connectReceiver(context: Context, prefs: SharedPreferences): Boolean {
    val raw = FormState.ip.trim()
    if (raw.isBlank()) return false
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
    saveFormToPrefs(prefs)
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
    intent.putExtra(PlayerService.EXTRA_RECORD, if (FormState.recordEnabled) "1" else "0")
    intent.putExtra(PlayerService.EXTRA_RECORD_MINUTES, FormState.recordMinutes)
    intent.putExtra(PlayerService.EXTRA_MIC, if (FormState.micEnabled) "1" else "0")
    intent.putExtra(PlayerService.EXTRA_DECODE_MODE, "auto")
    intent.putExtra(PlayerService.EXTRA_DECODER_NAME, "")
    context.startForegroundService(intent)
    AppState.onPlayerState("connecting", "正在连接 $host:$port")
    return true
}

/** 把录制开关与分段时长写入 prefs；如果正在连接，同时通知播放服务立即生效 */
internal fun applyRecordSettings(context: Context, prefs: SharedPreferences) {
    prefs.edit()
        .putBoolean("record_enabled", FormState.recordEnabled)
        .putInt("record_minutes", FormState.recordMinutes)
        .putBoolean("record_custom", FormState.recordCustomMode)
        .apply()
    if (AppState.connected) {
        val intent = Intent(context, PlayerService::class.java)
            .setAction(PlayerService.ACTION_SET_RECORDING)
            .putExtra(PlayerService.EXTRA_RECORD, if (FormState.recordEnabled) "1" else "0")
            .putExtra(PlayerService.EXTRA_RECORD_MINUTES, FormState.recordMinutes)
        context.startService(intent)
    }
}

/** Android 8/9 写公共目录需要存储权限，Android 10+ 用 MediaStore 不需要 */
internal fun needsLegacyStoragePermission(context: Context): Boolean {
    return Build.VERSION.SDK_INT < 29 &&
        context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
}

/** 保存麦克风转发开关；正在连接时同时通知播放服务立即生效 */
internal fun applyMicSettings(context: Context, prefs: SharedPreferences) {
    prefs.edit().putBoolean("mic_enabled", FormState.micEnabled).apply()
    if (AppState.connected) {
        val intent = Intent(context, PlayerService::class.java)
            .setAction(PlayerService.ACTION_SET_MIC)
            .putExtra(PlayerService.EXTRA_MIC, if (FormState.micEnabled) "1" else "0")
        context.startService(intent)
    }
}

/** 麦克风转发需要录音权限（Android 6+ 运行时申请） */
internal fun needsMicPermission(context: Context): Boolean {
    return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
}

internal fun disconnectReceiver(context: Context) {
    val intent = Intent(context, PlayerService::class.java).setAction(PlayerService.ACTION_STOP)
    context.startService(intent)
    AppState.onPlayerState("stopped", "已断开连接")
}

internal fun playTestTone(context: Context) {
    val intent = Intent(context, PlayerService::class.java).setAction(PlayerService.ACTION_TEST_TONE)
    context.startService(intent)
}

internal data class SenderAddr(val host: String, val port: Int)

/** 监听发射端的局域网发现广播（UDP 47802），返回发现的发射端列表 */
internal suspend fun scanSenders(timeoutMs: Long): List<SenderAddr> = withContext(Dispatchers.IO) {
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

internal fun loadPresets(prefs: SharedPreferences): List<JSONObject> {
    return try {
        val arr = JSONArray(prefs.getString("presets", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it) }
    } catch (_: Throwable) {
        emptyList()
    }
}

internal fun savePresets(prefs: SharedPreferences, list: List<JSONObject>) {
    val arr = JSONArray()
    list.forEach { arr.put(it) }
    prefs.edit().putString("presets", arr.toString()).apply()
}

/** 把预设里的连接参数填进表单 */
internal fun applyPresetToForm(preset: JSONObject, prefs: SharedPreferences) {
    FormState.ip = preset.optString("ip")
    FormState.port = preset.optString("port", "47800")
    FormState.transportIdx = preset.optInt("transport")
    FormState.outputIdx = preset.optInt("output")
    FormState.decodeIdx = preset.optInt("decode")
    FormState.bufferIdx = preset.optInt("buffer")
    saveFormToPrefs(prefs)
}

/** 用当前表单生成一个预设对象 */
internal fun buildPreset(name: String): JSONObject {
    return JSONObject().apply {
        put("name", name)
        put("ip", FormState.ip)
        put("port", FormState.port)
        put("transport", FormState.transportIdx)
        put("output", FormState.outputIdx)
        put("decode", FormState.decodeIdx)
        put("buffer", FormState.bufferIdx)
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
internal suspend fun checkUpdate(ctx: Context): String {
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

/** 打开 GitHub 最新 Release 页面 */
internal fun openLatestRelease(context: Context) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/SingGoPlay/wifiaudio/releases/latest")))
    }
}
