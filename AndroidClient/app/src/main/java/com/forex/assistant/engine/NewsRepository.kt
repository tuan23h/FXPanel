package com.forex.assistant.engine

import android.content.Context
import android.util.Xml
import com.forex.assistant.model.NewsImpact
import com.forex.assistant.model.NewsItem
import com.forex.assistant.util.NotificationHelper
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class NewsRepository(private val context: Context) {

    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val notifiedEventIds = HashSet<String>()

    private val highImpactKeywords = listOf(
        "fed", "fomc", "powell", "cpi", "inflation", "nfp", "nonfarm", "non-farm",
        "payroll", "interest rate", "rate decision", "gdp", "ecb", "boe", "boj",
        "gold", "xau", "treasury", "pce", "pmi", "unemployment", "retail sales",
        "tariff", "geopolit", "war", "lãi suất", "lạm phát"
    )

    private val currencyKeywords = mapOf(
        "XAU" to listOf("gold", "xau", "xauusd", "bullion", "vàng"),
        "USD" to listOf("usd", "dollar", "fed", "fomc", "powell", "us ", "u.s.", "nfp", "cpi", "treasury"),
        "EUR" to listOf("eur", "euro", "ecb", "lagarde", "eurozone"),
        "GBP" to listOf("gbp", "pound", "sterling", "boe", "bailey", "uk "),
        "JPY" to listOf("jpy", "yen", "boj", "ueda", "japan")
    )

    suspend fun fetchImportantNews(
        vpsBridgeUrl: String? = null,
        vpsApiKey: String = "",
        notifyUpcoming: Boolean = true
    ): Result<List<NewsItem>> = withContext(Dispatchers.IO) {
        val combined = mutableListOf<NewsItem>()

        // 1. Economic Calendar (Faireconomy / ForexFactory public feed)
        val calendarItems = fetchForexFactoryCalendar(vpsBridgeUrl, vpsApiKey)
        combined.addAll(calendarItems)

        // 2. Breaking Forex & Gold News (FXStreet RSS)
        val rssItems = fetchFxStreetRss()
        combined.addAll(rssItems)

        if (combined.isEmpty()) {
            return@withContext Result.failure(Exception("Không thể tải dữ liệu tin tức từ các nguồn"))
        }

        val sorted = combined.sortedWith(
            compareByDescending<NewsItem> { it.impact == NewsImpact.HIGH }
                .thenByDescending { it.timestampMillis }
        )

        if (notifyUpcoming) {
            checkAndNotifyUpcomingHighImpact(sorted)
        }

        Result.success(sorted)
    }

    private fun fetchForexFactoryCalendar(vpsBridgeUrl: String?, vpsApiKey: String): List<NewsItem> {
        val rawJson = tryDirectGet("https://nfs.faireconomy.media/ff_calendar_thisweek.json")
            ?: if (!vpsBridgeUrl.isNullOrBlank()) {
                tryVpsNews(vpsBridgeUrl, vpsApiKey)
            } else {
                null
            }

        if (rawJson.isNullOrBlank()) return emptyList()

        return try {
            val array = if (rawJson.trimStart().startsWith("[")) {
                gson.fromJson(rawJson, JsonArray::class.java)
            } else {
                val obj = gson.fromJson(rawJson, JsonObject::class.java)
                obj.getAsJsonArray("items") ?: JsonArray()
            }

            val outFmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
            val results = mutableListOf<NewsItem>()

            for (i in 0 until array.size()) {
                val el = array.get(i).asJsonObject
                val title = el.get("title")?.asString ?: continue
                val country = el.get("country")?.asString?.uppercase(Locale.US) ?: "ALL"
                val impactStr = el.get("impact")?.asString ?: "Low"
                val dateStr = el.get("date")?.asString ?: ""
                val forecast = el.get("forecast")?.asString ?: ""
                val previous = el.get("previous")?.asString ?: ""

                val impact = when (impactStr.lowercase(Locale.US)) {
                    "high" -> NewsImpact.HIGH
                    "medium" -> NewsImpact.MEDIUM
                    else -> NewsImpact.LOW
                }

                // Focus on High & Medium impact or major currencies (USD, EUR, GBP, JPY, XAU)
                if (impact == NewsImpact.LOW && country !in listOf("USD", "EUR", "GBP", "JPY", "XAU")) {
                    continue
                }

                val ts = parseIsoDate(dateStr)
                val timeLabel = if (ts > 0) outFmt.format(Date(ts)) else dateStr

                results.add(
                    NewsItem(
                        id = "ff_${country}_${title.hashCode()}_$ts",
                        title = title,
                        source = "ForexFactory Calendar",
                        currency = country,
                        impact = impact,
                        timestampMillis = ts,
                        timeLabel = timeLabel,
                        summary = buildCalendarSummary(forecast, previous),
                        forecast = forecast,
                        previous = previous,
                        url = "https://www.forexfactory.com/calendar",
                        isCalendarEvent = true
                    )
                )
            }
            results
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun fetchFxStreetRss(): List<NewsItem> {
        val xmlText = tryDirectGet("https://www.fxstreet.com/rss/news") ?: return emptyList()
        val results = mutableListOf<NewsItem>()
        val outFmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(xmlText))

            var eventType = parser.eventType
            var insideItem = false
            var title = ""
            var link = ""
            var description = ""
            var pubDate = ""

            while (eventType != XmlPullParser.END_DOCUMENT && results.size < 30) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.lowercase(Locale.US)
                        if (tag == "item") {
                            insideItem = true
                            title = ""
                            link = ""
                            description = ""
                            pubDate = ""
                        } else if (insideItem) {
                            when (tag) {
                                "title" -> title = parser.nextText().trim()
                                "link" -> link = parser.nextText().trim()
                                "description" -> description = stripHtml(parser.nextText()).trim()
                                "pubdate" -> pubDate = parser.nextText().trim()
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name.equals("item", ignoreCase = true) && insideItem) {
                            insideItem = false
                            if (title.isNotBlank()) {
                                val ts = parseRssDate(pubDate)
                                val timeLabel = if (ts > 0) outFmt.format(Date(ts)) else pubDate
                                val combinedText = "$title $description".lowercase(Locale.US)
                                val currency = detectCurrency(combinedText)
                                val impact = detectImpact(combinedText)

                                results.add(
                                    NewsItem(
                                        id = "rss_${title.hashCode()}_$ts",
                                        title = title,
                                        source = "FXStreet Breaking",
                                        currency = currency,
                                        impact = impact,
                                        timestampMillis = ts,
                                        timeLabel = timeLabel,
                                        summary = description.take(180),
                                        url = link,
                                        isCalendarEvent = false
                                    )
                                )
                            }
                        }
                    }
                }
                eventType = parser.next()
            }
        } catch (_: Exception) {}

        return results
    }

    private fun tryDirectGet(url: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "ForexAssistantAndroid/2.0")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun tryVpsNews(vpsBridgeUrl: String, vpsApiKey: String): String? {
        return try {
            val url = "${vpsBridgeUrl.trimEnd('/')}/api/news"
            val builder = Request.Builder().url(url).get()
            if (vpsApiKey.isNotBlank()) {
                builder.header("X-API-Key", vpsApiKey)
            }
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun checkAndNotifyUpcomingHighImpact(items: List<NewsItem>) {
        val now = System.currentTimeMillis()
        val windowMs = 30 * 60 * 1000L // 30 minutes ahead
        val upcoming = items.firstOrNull { item ->
            item.isCalendarEvent &&
                item.impact == NewsImpact.HIGH &&
                item.timestampMillis in now..(now + windowMs) &&
                !notifiedEventIds.contains(item.id)
        } ?: return

        notifiedEventIds.add(upcoming.id)
        val minsLeft = ((upcoming.timestampMillis - now) / 60000L).coerceAtLeast(1)
        NotificationHelper.notifyImportantNews(
            context = context,
            currency = upcoming.currency,
            title = upcoming.title,
            timeLabel = "còn ${minsLeft}p (${upcoming.timeLabel})"
        )
    }

    private fun detectCurrency(lowerText: String): String {
        for ((currency, keywords) in currencyKeywords) {
            if (keywords.any { lowerText.contains(it) }) {
                return currency
            }
        }
        return "USD"
    }

    private fun detectImpact(lowerText: String): NewsImpact {
        return if (highImpactKeywords.any { lowerText.contains(it) }) {
            NewsImpact.HIGH
        } else {
            NewsImpact.MEDIUM
        }
    }

    private fun buildCalendarSummary(forecast: String, previous: String): String {
        val parts = mutableListOf<String>()
        if (forecast.isNotBlank()) parts.add("Dự báo: $forecast")
        if (previous.isNotBlank()) parts.add("Kỳ trước: $previous")
        return parts.joinToString("  •  ")
    }

    private fun stripHtml(raw: String): String {
        return raw.replace(Regex("<[^>]*>"), " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
    }

    private fun parseIsoDate(dateStr: String): Long {
        if (dateStr.isBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (p in patterns) {
            try {
                val fmt = SimpleDateFormat(p, Locale.US)
                if (p.endsWith("'Z'")) fmt.timeZone = TimeZone.getTimeZone("UTC")
                val d = fmt.parse(dateStr)
                if (d != null) return d.time
            } catch (_: Exception) {}
        }
        return 0L
    }

    private fun parseRssDate(dateStr: String): Long {
        if (dateStr.isBlank()) return System.currentTimeMillis()
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss z",
            "yyyy-MM-dd'T'HH:mm:ssXXX"
        )
        for (p in patterns) {
            try {
                val d = SimpleDateFormat(p, Locale.US).parse(dateStr)
                if (d != null) return d.time
            } catch (_: Exception) {}
        }
        return System.currentTimeMillis()
    }
}
