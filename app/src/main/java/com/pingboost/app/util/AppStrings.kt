package com.pingboost.app.util

enum class AppLang(val code: String, val label: String) {
    MS("ms", "Bahasa Melayu"),
    EN("en", "English"),
    ZH("zh", "中文 (Mandarin)");

    companion object {
        fun fromCode(code: String?): AppLang = entries.find { it.code == code } ?: MS
    }
}

data class UiStrings(
    val tabHome: String, val tabRegions: String, val tabMonitor: String, val tabVps: String, val tabSettings: String,
    val myGames: String, val optimize: String, val stop: String, val standby: String,
    val activeWg: String, val activeDns: String, val fullTunnel: String, val deviceMonitor: String,
    val ramMemory: String, val livePing: String, val measuring: String, val gameRegions: String,
    val optTitle: String, val liveLatency: String, val customDns: String, val vpsTitle: String,
    val vpsDesc: String, val wgStatus: String, val connected: String, val disconnected: String,
    val connectVps: String, val disconnect: String, val wgConfigLabel: String, val settingsTitle: String,
    val languageLabel: String, val updateTitle: String, val currentVersion: String, val checkUpdate: String,
    val checking: String, val downloadInstall: String, val downloading: String, val upToDate: String,
    val updateFound: String, val splitTitle: String, val splitDesc: String,
    val overlayTitle: String, val overlayDesc: String
)

fun getStrings(lang: AppLang): UiStrings = when (lang) {
    AppLang.MS -> UiStrings(
        "Utama", "Wilayah", "Pantau", "VPS/WG", "Tetapan",
        "Permainan Saya", "Optimum", "Henti", "SEDIA",
        "WireGuard VPS Aktif", "Laluan DNS Aktif", "Penghalaan VPS", "Pemantau Peranti",
        "Memori RAM", "Ping Semasa", "Mengukur...", "Wilayah Pelayan",
        "Pengoptimuman & Prestasi", "Kependaman Langsung", "Tetapan DNS Tersuai", "Terowong VPS WireGuard",
        "Tampal konfigurasi .conf WireGuard daripada VPS anda.", "Status WireGuard", "BERSAMBUNG (VPS)", "TERPUTUS",
        "Sambung VPS", "Putuskan", "Konfigurasi WireGuard (.conf)", "Tetapan & Kemaskini",
        "Bahasa Aplikasi", "Kemaskini Aplikasi", "Versi Semasa", "Semak Kemaskini",
        "Menyemak...", "Muat Turun & Pasang", "Memuat turun...", "Aplikasi anda sudah menggunakan versi terkini.",
        "Versi baharu tersedia:", "Split Tunneling (Game Sahaja)", "Hanya trafik permainan bertanda melalui VPS WireGuard.",
        "Floating Ping Overlay", "Papar gelembung ping & jitter di atas skrin permainan."
    )
    AppLang.EN -> UiStrings(
        "Home", "Regions", "Monitor", "VPS/WG", "Settings",
        "My Games", "Optimize", "Stop", "STANDBY",
        "Active WireGuard VPS", "Active DNS Route", "VPS Tunnel Routing", "Device Monitor",
        "RAM Memory", "Live Ping", "Measuring...", "Game Regions",
        "Optimization & Performance", "Live Latency", "Custom DNS Settings", "VPS WireGuard Tunnel",
        "Paste your WireGuard .conf configuration from your VPS.", "WireGuard Status", "CONNECTED (VPS)", "DISCONNECTED",
        "Connect VPS", "Disconnect", "WireGuard Config (.conf)", "Settings & Updates",
        "App Language", "App Update", "Current Version", "Check for Updates",
        "Checking...", "Download & Install", "Downloading...", "Your app is already up to date.",

        var useExcludeMode by rememberSaveable { mutableStateOf(true) }
        var excludeChrome by rememberSaveable { mutableStateOf(true) }
        val activeSplitMode = if (useExcludeMode) SplitTunnelMode.EXCLUDE_SELECTED else SplitTunnelMode.INCLUDE_SELECTED
        val activePackages = remember(selectedPackages, useExcludeMode, excludeChrome) {
            if (useExcludeMode) {
                buildSet {
                    if (excludeChrome) add("com.android.chrome")
                    addAll(selectedPackages)
                }
            } else {
                selectedPackages
            }
        }

        "New version available:", "Split Tunneling (Games Only)", "Route only selected games through WireGuard VPS.",
        "Floating Ping Overlay", "Show live ping & jitter bubble over your games."
    )
            Row(modifier = Modifier.padding(top = 6.dp)) {
                Text(
                    text = if (useExcludeMode) "Mod: Exclude (Bypass WARP)" else "Mod: Include (Game Sahaja)",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Row(modifier = Modifier.padding(top = 4.dp)) {
                androidx.compose.material3.FilterChip(
                    selected = useExcludeMode,
                    onClick = { useExcludeMode = true },
                    label = { Text("Exclude Mode") }
                )
                androidx.compose.material3.FilterChip(
                    selected = !useExcludeMode,
                    onClick = { useExcludeMode = false },
                    label = { Text("Include Mode") },
                    modifier = Modifier.padding(start = 8.dp)
                )
                androidx.compose.material3.FilterChip(
                    selected = excludeChrome,
                    onClick = { excludeChrome = !excludeChrome },
                    label = { Text("Bypass Chrome") },
                    modifier = Modifier.padding(start = 8.dp)
                )
            }

    AppLang.ZH -> UiStrings(
        "主页", "地区", "监控", "VPS/WG", "设置",
        "我的游戏", "加速", "停止", "待机",
        "WireGuard VPS 已连接", "DNS 加速已开启", "VPS 隧道路由", "设备监控",
        "运行内存", "实时延迟", "测速中...", "游戏节点地区",
        "优化与性能", "实时延迟曲线", "自定义 DNS 设置", "VPS WireGuard 隧道",
        "粘贴来自您 VPS 服务器的 WireGuard .conf 配置。", "WireGuard 状态", "已连接 (VPS)", "未连接",
        "连接 VPS", "断开连接", "WireGuard 配置 (.conf)", "设置与更新",
        "应用语言", "应用更新", "当前版本", "检查更新",
        "正在检查...", "下载并安装", "正在下载...", "当前已是最新版本。",
        "发现新版本：", "分应用代理 (仅游戏)", "仅将勾选的游戏流量通过 WireGuard VPS 路由。",
        "悬浮延迟窗口", "在游戏画面上方实时显示延迟和抖动。"
    )
}
