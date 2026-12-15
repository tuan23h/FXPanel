package com.forex.assistant.model

enum class NewsImpact {
    HIGH, MEDIUM, LOW
}

data class NewsItem(
    val id: String,
    val title: String,
    val source: String,
    val currency: String,
    val impact: NewsImpact,
    val timestampMillis: Long,
    val timeLabel: String,
    val summary: String = "",
    val forecast: String = "",
    val previous: String = "",
    val url: String = "",
    val isCalendarEvent: Boolean = false
)
