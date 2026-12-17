package com.wifiaudio.manager

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.platform.LocalContext

/**
 * WiFiAudio 管理器 v4.0 —— Kotlin + Compose + miuix 重构
 * root 层（RootShell）保持 Java 原样。
 */
class MainActivity : ComponentActivity() {

    private var uiScope = mutableStateOf(false)
    private lateinit var prefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("wifiaudio_manager_prefs", MODE_PRIVATE)
        setContent {
            App(this, prefs)
        }
        checkRootAndNotify()
    }

    /** 冷启动检测 Root：无 Root 时弹窗提示（可点「不再提醒」关闭后续弹窗） */
    private fun checkRootAndNotify() {
        if (prefs.getBoolean("root_reminded", false)) return
        // 后台线程检测，避免阻塞 UI
        kotlin.concurrent.thread {
            val ok = RootShell.hasRoot()
            runOnUiThread {
                if (!ok && !isFinishing) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("需要 Root 权限")
                        .setMessage("WiFiAudio 管理器需要 Root 权限才能配置发送端。\n\n未检测到 Root 环境，请安装 KernelSU、Magisk 或 APatch 后重试。")
                        .setPositiveButton("不再提醒") { _, _ ->
                            prefs.edit().putBoolean("root_reminded", true).apply()
                        }
                        .setNegativeButton("知道了", null)
                        .show()
                }
            }
        }
    }
}

@Composable
fun App(activity: ComponentActivity, prefs: SharedPreferences) {
    // 主题模式三态：system（默认，跟随系统）/ light / dark
    val themeMode = remember { mutableStateOf(prefs.getString("theme_mode", null) ?: "system") }
    val dark = when (themeMode.value) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()   // 系统切换深浅色时自动重组
    }
    // Material 3 Expressive + Monet 动态取色（API 31+）；三态：system / light / dark
    val ctx = LocalContext.current
    val dynamic = Build.VERSION.SDK_INT >= 31
    val scheme = when (themeMode.value) {
        "dark" -> if (dynamic) dynamicDarkColorScheme(ctx) else darkColorScheme()
        "light" -> if (dynamic) dynamicLightColorScheme(ctx) else lightColorScheme()
        else -> if (dark) (if (dynamic) dynamicDarkColorScheme(ctx) else darkColorScheme())
                else (if (dynamic) dynamicLightColorScheme(ctx) else lightColorScheme())
    }
    MaterialTheme(colorScheme = scheme) {
        MainScreen(activity, prefs, themeMode, dark)
    }
}

@Composable
private fun MainScreen(activity: ComponentActivity, prefs: SharedPreferences,
                       themeMode: MutableState<String>, dark: Boolean) {
    val scope = rememberCoroutineScope()
    // 配置
    var config by remember { mutableStateOf(loadConfig()) }
    // 状态
    var running by remember { mutableStateOf(false) }
    var stIp by remember { mutableStateOf("—") }
    var stCodec by remember { mutableStateOf("—") }
    var stRate by remember { mutableStateOf("—") }
    var stBitrate by remember { mutableStateOf("—") }
    var stMode by remember { mutableStateOf("—") }
    var stPort by remember { mutableStateOf("—") }
    var stHttpUrl by remember { mutableStateOf("—") }
    var stClients by remember { mutableStateOf(0) }
    var stDrops by remember { mutableStateOf(0L) }
    var stErr by remember { mutableStateOf("") }
    var logText by remember { mutableStateOf("") }
    var toast by remember { mutableStateOf("") }
    // 更新检测（页面最顶端横幅）
    var updateTag by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        updateTag = checkUpdate(activity)
    }

    // 修改配置并触发 Compose 重组（JSONObject 内部修改不会自动触发，需重新赋值）
    fun setCfg(key: String, value: Any) {
        try {
            config = JSONObject(config.toString()).apply { put(key, value) }
        } catch (_: Throwable) {
            // 序列化异常保护，避免闪退
        }
    }

    // 读取状态并刷新仪表盘（开关/重启后立即调用，轮询每 3s 也调用）
    fun refreshStatus() {
        val st = runCatching { JSONObject(RootShell.readStatus()) }.getOrNull() ?: return
        running = st.optBoolean("running")
        stIp = st.optString("ip", "—")
        stCodec = st.optString("codec", "—").uppercase()
        val r = st.optInt("sampleRate", 0)
        stRate = if (r > 0) (r / 1000).toString() + " kHz" else "—"
        val b = st.optLong("bitrate", 0)
        stBitrate = if (b >= 1000000) String.format("%.1f Mbps", b / 1000000.0) else if (b > 0) (b / 1000).toString() + " kbps" else "—"
        val mn = when (st.optString("mode", "")) {
            "turbo" -> "⚡ 极致低延迟"
            "hifi" -> "🎵 极致高音质"
            "balanced" -> "⚖ 均衡"
            else -> st.optString("mode", "—")
        }
        stMode = mn + " / " + st.optString("transport", "—").uppercase()
        stPort = "T" + st.optInt("tcpPort", 47800) + " U" + st.optInt("udpPort", 48800) + " H" + st.optInt("httpPort", 47801)
        stClients = st.optInt("clients", 0)
        stDrops = st.optLong("mixerDrops", 0)
        stErr = st.optString("lastError", "")
        stHttpUrl = "http://" + st.optString("ip", "—") + ":" + st.optInt("httpPort", 47801) + "/stream"
    }

    // 状态轮询
    LaunchedEffect(Unit) {
        while (true) {
            refreshStatus()
            logText = RootShell.readFileBase64("/storage/emulated/0/WiFiAudio/capture.log")
                ?.split("\n")?.takeLast(25)?.joinToString("\n") ?: "（无日志，服务未运行）"
            delay(3000)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (dark) Color(0xFF242424) else Color(0xFFF7F7F7))
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        // ===== 更新提示横幅（仪表盘上方） =====
        UpdateBanner(updateTag, activity)

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "🎛️ WiFiAudio 管理器", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(text = "root 直连配置", fontSize = 12.sp, color = Color(0xFF8C93B0))
            }
            Card(onClick = {
                // 主题三态循环：跟随系统 → 浅色 → 深色 → 跟随系统
                val next = when (themeMode.value) { "system" -> "light"; "light" -> "dark"; else -> "system" }
                themeMode.value = next
                prefs.edit().putString("theme_mode", next).apply()
            }, modifier = Modifier.padding(0.dp)) {
                Text(
                    text = when (themeMode.value) { "system" -> "🔄"; "light" -> "☀️"; else -> "🌙" },
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        // ===== 状态卡 =====
        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (running) "● 运行中" else "○ 未运行",
                        color = if (running) Color(0xFF2FA85C) else Color(0xFF8C93B0),
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                    Spacer(Modifier.weight(1f))
                    // 重启服务按钮（Card 自绘，避免 miuix Button 默认内边距截断文字）
                    Card(
                        onClick = { scope.launch { RootShell.service("restart"); toast = "已重启服务" } },
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF3482FF)),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = "↻ 重启服务",
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                // 仪表盘网格 2×4
                Row {
                    ManagerStat("IP", stIp, Modifier.weight(1f).padding(end = 4.dp))
                    ManagerStat("格式", stCodec, Modifier.weight(1f).padding(start = 4.dp))
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    ManagerStat("采样率", stRate, Modifier.weight(1f).padding(end = 4.dp))
                    ManagerStat("比特率", stBitrate, Modifier.weight(1f).padding(start = 4.dp))
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    ManagerStat("模式/传输", stMode, Modifier.weight(1f).padding(end = 4.dp))
                    ManagerStat("端口", stPort, Modifier.weight(1f).padding(start = 4.dp))
                }
                Spacer(Modifier.height(8.dp))
                Row {
                    ManagerStat("连接数", stClients.toString(), Modifier.weight(1f).padding(end = 4.dp))
                    ManagerStat("分发丢帧", stDrops.toString(), Modifier.weight(1f).padding(start = 4.dp))
                }
                if (stHttpUrl != "—" && stHttpUrl.isNotBlank()) {
                    Text(
                        text = "HTTP 串流: $stHttpUrl",
                        fontSize = 11.sp,
                        color = Color(0xFF3482FF),
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                if (stErr.isNotEmpty()) {
                    Text(text = "⚠ $stErr", fontSize = 11.sp, color = Color(0xFFF12522), modifier = Modifier.padding(top = 4.dp))
                }
            }
        }

        // ===== 主开关 =====
        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(text = "⚡ 启用广播", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(text = "默认关闭（最省电）", fontSize = 11.sp, color = Color(0xFF8C93B0))
                }
                Switch(
                    checked = config.optString("enabled") == "1",
                    onCheckedChange = {
                        setCfg("enabled", if (it) 1 else 0)
                        saveConfig(activity, config)
                        // 开关联动服务启停（改配置后立即生效，无需手动重启）
                        scope.launch { RootShell.service(if (it) "start" else "stop") }
                        toast = if (it) "已开启（服务启动中…）" else "已关闭（服务已停止）"
                        refreshStatus()
                    }
                )
            }
        }

        // ===== 音频设置 =====
        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Text(text = "🔊 音频设置", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))

                MiuixDropdown(
                    label = "采样率",
                    options = listOf("自动（跟随设备）", "48 kHz", "96 kHz", "192 kHz"),
                    selected = when (config.optString("pcm_rate", "auto")) { "48000" -> 1; "96000" -> 2; "192000" -> 3; else -> 0 },
                    onSelect = { setCfg("pcm_rate", arrayOf("auto", "48000", "96000", "192000")[it]) },
                    modifier = Modifier.fillMaxWidth()
                )
                MiuixDropdown(
                    label = "本地声音",
                    options = listOf("本地静音（声音只走 WiFi）", "本地照常出声"),
                    selected = if (config.optString("local_render") == "1") 1 else 0,
                    onSelect = { setCfg("local_render", it) },
                    modifier = Modifier.fillMaxWidth()
                )
                MiuixDropdown(
                    label = "蜂窝通话捕获",
                    options = listOf("关闭", "开启（尽力而为）"),
                    selected = if (config.optString("capture_call") == "1") 1 else 0,
                    onSelect = { setCfg("capture_call", it) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // ===== 模式与网络 =====
        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Text(text = "🌐 模式与网络", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                MiuixDropdown(
                    label = "模式",
                    options = listOf("⚖ 均衡（默认）", "⚡ 极致低延迟（UDP 小包）", "🎵 极致高音质（TCP 大缓冲）"),
                    selected = when (config.optString("mode", "balanced")) {
                        "turbo", "game" -> 1
                        "hifi", "music_stable", "stable" -> 2
                        else -> 0
                    },
                    onSelect = { setCfg("mode", listOf("balanced", "turbo", "hifi")[it]) },
                    modifier = Modifier.fillMaxWidth()
                )
                MiuixDropdown(
                    label = "传输协议（仅均衡模式生效）",
                    options = listOf("TCP（稳定）", "UDP（低延迟）"),
                    selected = if (config.optString("transport") == "udp") 1 else 0,
                    onSelect = { setCfg("transport", if (it == 1) "udp" else "tcp") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row {
                    ConfigField("TCP 端口", config.optString("tcp_port", "47800"), Modifier.weight(1f)) { setCfg("tcp_port", it.toIntOrNull() ?: 47800) }
                    Spacer(Modifier.width(8.dp))
                    ConfigField("HTTP 端口", config.optString("http_port", "47801"), Modifier.weight(1f)) { setCfg("http_port", it.toIntOrNull() ?: 47801) }
                }

                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        saveConfig(activity, config)
                        toast = "配置已保存"
                    },
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text("保存配置", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // ===== 日志 =====
        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Text(text = "📄 服务日志", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(text = logText, fontSize = 10.sp, color = Color(0xFF8C93B0), modifier = Modifier.padding(top = 8.dp))
            }
        }

        if (toast.isNotEmpty()) {
            Text(text = toast, fontSize = 12.sp, color = Color(0xFF3482FF), modifier = Modifier.padding(bottom = 8.dp))
        }
    }
}

@Composable
private fun StatusLine(k: String, v: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(text = k, fontSize = 12.sp, color = Color(0xFF8C93B0), modifier = Modifier.width(90.dp))
        Text(text = v, fontSize = 12.sp)
    }
}

@Composable
private fun ManagerStat(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = value, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color(0xFF3482FF), maxLines = 1)
            Text(text = label, fontSize = 11.sp, color = Color(0xFF8C93B0))
        }
    }
}

@Composable
private fun ConfigField(label: String, value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    Column(modifier = modifier) {
        Text(text = label, fontSize = 12.sp, color = Color(0xFF8C93B0))
        TextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().height(52.dp)
        )
    }
}

@Composable
private fun MiuixDropdown(label: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = modifier.padding(vertical = 4.dp)) {
        Text(text = label, fontSize = 12.sp, color = Color(0xFF8C93B0))
        Card(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = options.getOrElse(selected) { "" }, fontSize = 14.sp)
                Text(text = "▾", fontSize = 12.sp)
            }
        }
        if (expanded) {
            // 内联展开选项（不用 material3 DropdownMenu，避免主题兼容问题）
            Card(modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    options.forEachIndexed { i, o ->
                        Card(
                            onClick = { expanded = false; onSelect(i) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = o,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                                fontSize = 14.sp,
                                color = if (i == selected) Color(0xFF3482FF) else Color.Unspecified
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun loadConfig(): JSONObject {
    return try {
        JSONObject(RootShell.readConfig() ?: "{}")
    } catch (_: Throwable) {
        JSONObject()
    }
}

private fun saveConfig(activity: ComponentActivity, config: JSONObject) {
    val ok = RootShell.writeConfig(config.toString())
    if (!ok) {
        // 失败提示
    }
}

// ================= 更新检测 =================

/** 比较版本号（支持 v4.13 / 4.7 格式），latest > current 返回 true */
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

/** 检查 GitHub Releases 最新版本；有新版本返回 tag，否则返回空串 */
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

/** 页面顶端的更新提示横幅 */
@Composable
private fun UpdateBanner(tag: String, ctx: Context) {
    if (tag.isEmpty()) return
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = Color(0xFFEAF2FF))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "📦 发现新版本 v$tag，点「去下载」更新",
                modifier = Modifier.weight(1f),
                fontSize = 13.sp,
                color = Color(0xFF3482FF),
                fontWeight = FontWeight.Bold
            )
            Card(
                onClick = {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/SingGoPlay/wifiaudio/releases/latest")))
                    } catch (_: Throwable) {
                    }
                },
                colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = Color(0xFF3482FF))
            ) {
                Text(
                    text = "去下载",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
