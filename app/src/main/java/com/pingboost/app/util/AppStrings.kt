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
    val tabHome: String,
    val tabRegions: String,
    val tabMonitor: String,
    val tabVps: String,
    val tabSettings: String,
    val myGames: String,
    val optimize: String,
    val stop: String,
    val standby: String,
    val activeWg: String,
    val activeDns: String,
    val fullTunnel: String,
    val deviceMonitor: String,
    val ramMemory: String,
    val livePing: String,
    val measuring: String,
    val gameRegions: String,
    val optTitle: String,
    val liveLatency: String,
    val customDns: String,
    val vpsTitle: String,
    val vpsDesc: String,
    val wgStatus: String,
    val connected: String,
    val disconnected: String,
    val connectVps: String,
    val disconnect: String,
    val wgConfigLabel: String,
    val settingsTitle: String,
    val languageLabel: String,
    val updateTitle: String,
    val currentVersion: String,
    val checkUpdate: String,
    val checking: String,
    val downloadInstall: String,
    val downloading: String,
    val upToDate: String,
    val updateFound: String
)

fun getStrings(lang: AppLang): UiStrings = when (lang) {
    AppLang.MS -> UiStrings(
        tabHome = "Utama", tabRegions = "Wilayah", tabMonitor = "Pantau", tabVps = "VPS/WG", tabSettings = "Tetapan",
        myGames = "Permainan Saya", optimize = "Optimum", stop = "Henti", standby = "SEDIA",
        activeWg = "WireGuard VPS Aktif", activeDns = "Laluan DNS Aktif", fullTunnel = "Penghalaan Penuh VPS",
        deviceMonitor = "Pemantau Peranti", ramMemory = "Memori RAM", livePing = "Ping Semasa", measuring = "Mengukur...",
        gameRegions = "Wilayah Pelayan", optTitle = "Pengoptimuman & Prestasi", liveLatency = "Kependaman Langsung",
        customDns = "Tetapan DNS Tersuai", vpsTitle = "Terowong VPS WireGuard",
        vpsDesc = "Tampal konfigurasi .conf WireGuard daripada pelayan VPS anda untuk penghalaan trafik penuh.",
        wgStatus = "Status WireGuard", connected = "BERSAMBUNG (VPS)", disconnected = "TERPUTUS",
        connectVps = "Sambung VPS", disconnect = "Putuskan", wgConfigLabel = "Konfigurasi WireGuard (.conf)",
        settingsTitle = "Tetapan & Kemaskini", languageLabel = "Bahasa Aplikasi", updateTitle = "Kemaskini Aplikasi",
        currentVersion = "Versi Semasa", checkUpdate = "Semak Kemaskini", checking = "Menyemak...",
        downloadInstall = "Muat Turun & Pasang", downloading = "Memuat turun...",
        upToDate = "Aplikasi anda sudah menggunakan versi terkini.", updateFound = "Versi baharu tersedia:"
    )
    AppLang.EN -> UiStrings(
        tabHome = "Home", tabRegions = "Regions", tabMonitor = "Monitor", tabVps = "VPS/WG", tabSettings = "Settings",
        myGames = "My Games", optimize = "Optimize", stop = "Stop", standby = "STANDBY",
        activeWg = "Active WireGuard VPS", activeDns = "Active DNS Route", fullTunnel = "Full Tunnel Routing",
        deviceMonitor = "Device Monitor", ramMemory = "RAM Memory", livePing = "Live Ping", measuring = "Measuring...",
        gameRegions = "Game Regions", optTitle = "Optimization & Performance", liveLatency = "Live Latency",
        customDns = "Custom DNS Settings", vpsTitle = "VPS WireGuard Tunnel",
        vpsDesc = "Paste your WireGuard .conf configuration from your VPS server for full traffic routing.",
        wgStatus = "WireGuard Status", connected = "CONNECTED (VPS)", disconnected = "DISCONNECTED",
        connectVps = "Connect VPS", disconnect = "Disconnect", wgConfigLabel = "WireGuard Config (.conf)",
        settingsTitle = "Settings & Updates", languageLabel = "App Language", updateTitle = "App Update",
        currentVersion = "Current Version", checkUpdate = "Check for Updates", checking = "Checking...",
        downloadInstall = "Download & Install", downloading = "Downloading...",
        upToDate = "Your app is already up to date.", updateFound = "New version available:"
    )
    AppLang.ZH -> UiStrings(
        tabHome = "主页", tabRegions = "地区", tabMonitor = "监控", tabVps = "VPS/WG", tabSettings = "设置",
        myGames = "我的游戏", optimize = "加速", stop = "停止", standby = "待机",
        activeWg = "WireGuard VPS 已连接", activeDns = "DNS 加速已开启", fullTunnel = "VPS 全局路由",
        deviceMonitor = "设备监控", ramMemory = "运行内存", livePing = "实时延迟", measuring = "测速中...",
        gameRegions = "游戏节点地区", optTitle = "优化与性能", liveLatency = "实时延迟曲线",
        customDns = "自定义 DNS 设置", vpsTitle = "VPS WireGuard 隧道",
        vpsDesc = "粘贴来自您 VPS 服务器的 WireGuard .conf 配置以启用全流量路由。",
        wgStatus = "WireGuard 状态", connected = "已连接 (VPS)", disconnected = "未连接",
        connectVps = "连接 VPS", disconnect = "断开连接", wgConfigLabel = "WireGuard 配置 (.conf)",
        settingsTitle = "设置与更新", languageLabel = "应用语言", updateTitle = "应用更新",
        currentVersion = "当前版本", checkUpdate = "检查更新", checking = "正在检查...",
        downloadInstall = "下载并安装", downloading = "正在下载...",
        upToDate = "当前已是最新版本。", updateFound = "发现新版本："
    )
}
