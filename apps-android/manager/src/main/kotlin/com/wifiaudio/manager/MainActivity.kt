package com.wifiaudio.manager

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * WiFiAudio 管理器
 *
 * 通过 RootShell 读写发射端配置并启停服务。界面可以在设置里选择 Miuix 或 Material 3 Expressive 两种风格。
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
    val context = LocalContext.current
    var uiStyle by remember { mutableStateOf(prefs.getString("ui_style", "miuix") ?: "miuix") }
    var themeMode by remember { mutableStateOf(prefs.getString("theme_mode", "system") ?: "system") }
    val onStyleChange: (String) -> Unit = { value ->
        uiStyle = value
        prefs.edit().putString("ui_style", value).apply()
    }
    val onThemeChange: (String) -> Unit = { value ->
        themeMode = value
        prefs.edit().putString("theme_mode", value).apply()
    }
    if (uiStyle == "m3e") {
        M3eManagerApp(context, prefs, themeMode, uiStyle, onThemeChange, onStyleChange)
    } else {
        MiuixManagerApp(context, prefs, themeMode, uiStyle, onThemeChange, onStyleChange)
    }
}

/** 发射端状态快照 */
internal data class SenderStatus(
    val running: Boolean = false,
    val ip: String = "",
    val sampleRate: Int = 0,
    val bitrateLabel: String = "",
    val modeLabel: String = "",
    val transport: String = "",
    val tcpPort: Int = 0,
    val udpPort: Int = 0,
    val httpPort: Int = 0,
    val clients: Int = 0,
    val drops: Long = 0,
    val lastError: String = "",
)

internal fun parseStatus(json: String): SenderStatus {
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
            sampleRate = rate,
            bitrateLabel = bitrate,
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

/** 一次性提示消息，id 用于让重复文字也能触发新的提示 */
internal data class UiMessage(val id: Long, val text: String)

/** 页面共享的数据与操作，两种界面共用 */
internal class ManagerModel(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var messageId = 0L
    private var started = false

    var config by mutableStateOf(loadConfig())
        private set
    var status by mutableStateOf(SenderStatus())
        private set
    var logText by mutableStateOf("")
        private set
    var updateTag by mutableStateOf("")
        private set
    var message by mutableStateOf<UiMessage?>(null)
        private set

    fun notify(text: String) {
        messageId += 1
        message = UiMessage(messageId, text)
    }

    fun consumeMessage(id: Long) {
        if (message?.id == id) message = null
    }

    fun start() {
        if (started) return
        started = true
        scope.launch {
            if (!withContext(Dispatchers.IO) { RootShell.hasRoot() }) {
                notify("未检测到 Root，请先安装 KernelSU、Magisk 或 APatch")
            }
            while (isActive) {
                refresh()
                delay(3000)
            }
        }
        scope.launch {
            updateTag = checkUpdate(context)
        }
    }

    private suspend fun refresh() {
        // 状态和日志合并成一次 su 调用，减少每 3 秒起两次 su 进程的开销
        val (rawStatus, log) = withContext(Dispatchers.IO) {
            val arr = runCatching { RootShell.readStatusAndLog() }.getOrNull()
            val s = arr?.getOrNull(0)
            val l = arr?.getOrNull(1)?.split("\n")?.takeLast(12)?.joinToString("\n") ?: ""
            s to l
        }
        if (rawStatus != null) status = parseStatus(rawStatus)
        logText = log
    }

    fun updateConfig(change: (JSONObject) -> Unit) {
        val next = JSONObject(config.toString())
        change(next)
        config = next
        scope.launch {
            val ok = withContext(Dispatchers.IO) { RootShell.writeConfig(next.toString()) }
            if (!ok) notify("保存失败，请检查 Root 权限")
        }
    }

    fun setEnabled(on: Boolean) {
        updateConfig { it.put("enabled", if (on) 1 else 0) }
        scope.launch {
            withContext(Dispatchers.IO) { RootShell.service(if (on) "start" else "stop") }
            notify(if (on) "正在开启发射服务" else "已停止发射服务")
            delay(if (on) 1200L else 300L)
            refresh()
        }
    }

    fun restartService() {
        scope.launch {
            withContext(Dispatchers.IO) { RootShell.service("restart") }
            notify("发射服务已重启")
            delay(800)
            refresh()
        }
    }

    fun close() {
        scope.cancel()
    }
}

internal fun loadConfig(): JSONObject {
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
