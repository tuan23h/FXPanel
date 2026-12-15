package com.forex.assistant.model

enum class OrderType {
    BUY, SELL
}

enum class OrderScope {
    ALL, BUY, SELL
}

data class TradeOrder(
    val ticket: Long,
    val symbol: String,
    val type: OrderType,
    val volume: Double,
    val openPrice: Double,
    var currentPrice: Double,
    var sl: Double = 0.0,
    var tp: Double = 0.0,
    var profit: Double = 0.0
) {
    fun updateProfit() {
        val diff = if (type == OrderType.BUY) currentPrice - openPrice else openPrice - currentPrice
        // Standard 1 lot in gold/forex estimate:
        val multiplier = if (symbol.contains("XAU") || symbol.contains("GOLD")) 100.0 else 100000.0
        profit = Math.round(diff * volume * multiplier * 100.0) / 100.0
    }
}
