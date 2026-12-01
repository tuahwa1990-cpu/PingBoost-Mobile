package com.pingboost.app.model

data class GameItem(val id: String, val name: String, val packageName: String, val genre: String, val recommendedRegion: String)
data class ServerRegion(val id: String, val name: String, val continent: String, val host: String, val port: Int = 443, val isRecommended: Boolean = false)
data class DnsOption(val name: String, val primary: String, val secondary: String)

object AppCatalog {
    val defaultGames = listOf(
        GameItem("mlbb", "Mobile Legends: Bang Bang", "com.mobile.legends", "MOBA", "Asia - Singapore"),
        GameItem("mlbb_mi", "MLBB (MI)", "com.mobilelegends.mi", "MOBA", "Asia - Singapore"),
        GameItem("mlbb_vng", "MLBB VNG", "com.mobile.legends.vng", "MOBA", "Asia - Singapore"),
        GameItem("codm", "Call of Duty: Mobile", "com.garena.game.codm", "FPS", "Asia - Singapore"),
        GameItem("ff", "Free Fire", "com.dts.freefireth", "Battle Royale", "Asia - Kuala Lumpur"),
        GameItem("pubgm", "PUBG Mobile", "com.tencent.ig", "Battle Royale", "Asia - Singapore"),
        GameItem("brawl", "Brawl Stars", "com.supercell.brawlstars", "Action", "World (Auto)"),
    GameItem(id = "g_101", name = "Free Fire MAX", packageName = "com.dts.freefiremax", genre = "Action", recommendedRegion = "SG"),
    GameItem(id = "g_102", name = "Call of Duty Mobile", packageName = "com.activision.callofduty.shooter", genre = "Action", recommendedRegion = "SG"),
    GameItem(id = "g_103", name = "Honor of Kings", packageName = "com.levelinfinite.sgameGlobal", genre = "Action", recommendedRegion = "SG")
    )
    val serverRegions = listOf(
        ServerRegion("world", "World (Auto Route)", "Global", "1.1.1.1", 443, true),
        ServerRegion("sg", "Singapore SG-01", "Asia", "1.1.1.1", 443),
        ServerRegion("my", "Malaysia MY-01", "Asia", "8.8.8.8", 443),
        ServerRegion("jp", "Tokyo JP-02", "Asia", "8.8.4.4", 443),
        ServerRegion("eu", "Frankfurt EU-04", "Europe", "9.9.9.9", 443),
        ServerRegion("us", "US San Jose 05", "North America", "208.67.222.222", 443)
    )
    val dnsOptions = listOf(
        DnsOption("Cloudflare Gaming", "1.1.1.1", "1.0.0.1"),
        DnsOption("Google Public DNS", "8.8.8.8", "8.8.4.4"),
        DnsOption("AdGuard DNS", "94.140.14.14", "94.140.15.15"),
        DnsOption("Quad9 Secure", "9.9.9.9", "149.112.112.112")
    )
}
