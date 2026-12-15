package com.forex.assistant.model

data class VpsProfile(
    val id: String,
    val name: String,
    val url: String,
    val apiKey: String,
    val hmacSecret: String
)

data class SignalConfig(
    val symbol: String = "XAUUSDc",
    val superTrendTf: String = "M15",
    val shortTrendTf: String = "M5",
    val atrPeriod: Int = 10,
    val atrMultiplier: Double = 3.0,
    val fastEma: Int = 9,
    val slowEma: Int = 21,
    val adxPeriod: Int = 14,
    val minAdx: Double = 20.0,
    val confirmClosedBar: Boolean = true,
    val minConsecutiveBars: Int = 2
)

data class SignalStatus(
    val symbol: String = "XAUUSDc",
    val superTrend: String = "SIDEWAY",
    val shortTrend: String = "SIDEWAY",
    val recommendation: String = "STOP_TRADING",
    val reason: String = "Đang chờ dữ liệu chỉ báo từ VPS...",
    val adx: Double = 0.0,
    val atr: Double = 0.0,
    val source: String = "BRIDGE_CALC",
    val updatedAt: Long = 0L,
    val config: SignalConfig = SignalConfig()
)

data class BotStatus(
    val botEnabled: Boolean = true,
    val scheduleEnabled: Boolean = false,
    val startTime: String = "08:00",
    val stopTime: String = "22:30",
    val autoPauseOnSideway: Boolean = false,
    val effectiveActive: Boolean = true,
    val statusReason: String = "Đang bật thủ công",
    val recommendation: String = "STOP_TRADING"
)
