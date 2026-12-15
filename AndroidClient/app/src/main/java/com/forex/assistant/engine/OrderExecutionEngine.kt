package com.forex.assistant.engine

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import com.forex.assistant.model.BotStatus
import com.forex.assistant.model.OrderScope
import com.forex.assistant.model.OrderType
import com.forex.assistant.model.SignalConfig
import com.forex.assistant.model.SignalStatus
import com.forex.assistant.model.TradeOrder
import com.forex.assistant.model.VpsProfile
import com.forex.assistant.util.NetworkUtils
import com.forex.assistant.util.NotificationHelper
import com.forex.assistant.util.SecureStorage
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class EngineMode {
    MT5_REAL, SIMULATION
}

enum class VpsConnectionState {
    CONNECTED, CONNECTING, DISCONNECTED, DISABLED
}

data class ExecutionResult(
    val success: Boolean,
    val message: String,
    val closedCount: Int = 0,
    val totalProfit: Double = 0.0
)

data class MT5AccountInfo(
    val login: Long = 0,
    val server: String = "",
    val balance: Double = 0.0,
    val equity: Double = 0.0,
    val margin: Double = 0.0,
    val freeMargin: Double = 0.0,
    val profit: Double = 0.0,
    val currency: String = "USC",
    val leverage: Int = 0,
    val isConnected: Boolean = false
)

class OrderExecutionEngine private constructor(private val context: Context) {

    companion object {
        @Volatile
        private var INSTANCE: OrderExecutionEngine? = null

        fun getInstance(context: Context): OrderExecutionEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: OrderExecutionEngine(context.applicationContext).also { INSTANCE = it }
            }
        }

        fun applyPanelBackground(glassCard: View, opacityPercent: Int) {
            val alphaInt = (opacityPercent * 255 / 100).coerceIn(20, 255)
            val density = glassCard.resources.displayMetrics.density

            val bgColor = Color.argb(alphaInt, 235, 238, 242)
            val strokeColor = Color.argb(((alphaInt * 0.85f).toInt()).coerceIn(40, 220), 145, 165, 180)

            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 26f * density
                setColor(bgColor)
                setStroke((2f * density).toInt(), strokeColor)
            }
            glassCard.background = bg
            glassCard.alpha = 1.0f
        }
    }

    private val prefs = context.getSharedPreferences("forex_assistant_prefs", Context.MODE_PRIVATE)
    private val secureStorage = SecureStorage(context)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    // --- Connection & Encrypted Multi-VPS Settings (No hardcoded default server) ---
    var mt5BridgeUrl: String
        get() = prefs.getString("mt5_bridge_url", "") ?: ""
        set(value) = prefs.edit().putString("mt5_bridge_url", value.trim()).apply()

    var vpsApiKey: String
        get() = secureStorage.getString("vps_api_key", "")
        set(value) = secureStorage.putString("vps_api_key", value.trim())

    var vpsHmacSecret: String
        get() = secureStorage.getString("vps_hmac_secret", "")
        set(value) = secureStorage.putString("vps_hmac_secret", value.trim())

    var activeProfileId: String
        get() = prefs.getString("active_vps_profile_id", "") ?: ""
        set(value) = prefs.edit().putString("active_vps_profile_id", value).apply()

    var pollIntervalMs: Long
        get() = prefs.getLong("poll_interval_ms", 5000L).coerceIn(1000L, 60000L)
        set(value) = prefs.edit().putLong("poll_interval_ms", value.coerceIn(1000L, 60000L)).apply()

    var defaultSymbol: String
        get() = prefs.getString("default_symbol", "XAUUSDc") ?: "XAUUSDc"
        set(value) = prefs.edit().putString("default_symbol", value.trim().ifBlank { "XAUUSDc" }).apply()

    var isCentAccount: Boolean
        get() = prefs.getBoolean("is_cent_account", true)
        set(value) = prefs.edit().putBoolean("is_cent_account", value).apply()

    // --- Default Trading Parameters (Synced with MT5) ---
    var defaultTpPips: Double
        get() = prefs.getFloat("default_tp_pips", 30.0f).toDouble()
        set(value) = prefs.edit().putFloat("default_tp_pips", value.toFloat().coerceAtLeast(1f)).apply()

    var defaultSlPips: Double
        get() = prefs.getFloat("default_sl_pips", 25.0f).toDouble()
        set(value) = prefs.edit().putFloat("default_sl_pips", value.toFloat().coerceAtLeast(1f)).apply()

    var defaultSlBe: Boolean
        get() = prefs.getBoolean("default_sl_be", true)
        set(value) = prefs.edit().putBoolean("default_sl_be", value).apply()

    var mt5Deviation: Int
        get() = prefs.getInt("mt5_deviation", 20)
        set(value) = prefs.edit().putInt("mt5_deviation", value.coerceIn(1, 500)).apply()

    var mt5Magic: Long
        get() = prefs.getLong("mt5_magic", 100000L)
        set(value) = prefs.edit().putLong("mt5_magic", value).apply()

    var mt5Comment: String
        get() = prefs.getString("mt5_comment", "ForexAssistant") ?: "ForexAssistant"
        set(value) = prefs.edit().putString("mt5_comment", value.ifBlank { "ForexAssistant" }).apply()

    // --- UI & Notification Preferences ---
    var mode: EngineMode
        get() = try {
            val saved = prefs.getString("engine_mode", EngineMode.MT5_REAL.name)!!
            if (saved == "TELEGRAM") EngineMode.MT5_REAL else EngineMode.valueOf(saved)
        } catch (e: Exception) {
            EngineMode.MT5_REAL
        }
        set(value) {
            prefs.edit().putString("engine_mode", value.name).apply()
            if (value == EngineMode.SIMULATION) {
                _vpsState.value = VpsConnectionState.DISABLED
                resetDisconnectTracking()
                resetSimulationOrders()
            } else {
                _vpsState.value = if (hasConfiguredServer()) VpsConnectionState.CONNECTING else VpsConnectionState.DISABLED
                scope.launch {
                    if (hasConfiguredServer()) fetchRealMT5Status()
                }
            }
        }

    var hapticFeedbackEnabled: Boolean
        get() = prefs.getBoolean("haptic_feedback", true)
        set(value) = prefs.edit().putBoolean("haptic_feedback", value).apply()

    var overlayOpacity: Int
        get() = prefs.getInt("overlay_opacity", 85)
        set(value) = prefs.edit().putInt("overlay_opacity", value).apply()

    var vpsAlertsEnabled: Boolean
        get() = prefs.getBoolean("vps_alerts_enabled", true)
        set(value) = prefs.edit().putBoolean("vps_alerts_enabled", value).apply()

    var tradeNotificationsEnabled: Boolean
        get() = prefs.getBoolean("trade_notifications_enabled", true)
        set(value) = prefs.edit().putBoolean("trade_notifications_enabled", value).apply()

    var newsAlertsEnabled: Boolean
        get() = prefs.getBoolean("news_alerts_enabled", true)
        set(value) = prefs.edit().putBoolean("news_alerts_enabled", value).apply()

    var signalAlertsEnabled: Boolean
        get() = prefs.getBoolean("signal_alerts_enabled", true)
        set(value) = prefs.edit().putBoolean("signal_alerts_enabled", value).apply()

    var backgroundSyncEnabled: Boolean
        get() = prefs.getBoolean("background_sync_enabled", true)
        set(value) = prefs.edit().putBoolean("background_sync_enabled", value).apply()

    @Volatile
    var isSseStreamActive: Boolean = false

    // --- Reactive State Flows ---
    private val _orders = MutableStateFlow<List<TradeOrder>>(emptyList())
    val orders = _orders.asStateFlow()

    private val _accountInfo = MutableStateFlow(MT5AccountInfo())
    val accountInfo = _accountInfo.asStateFlow()

    private val _vpsState = MutableStateFlow(VpsConnectionState.DISABLED)
    val vpsState = _vpsState.asStateFlow()

    private val _lastVpsError = MutableStateFlow<String?>(null)
    val lastVpsError = _lastVpsError.asStateFlow()

    private val _vpsProfiles = MutableStateFlow<List<VpsProfile>>(emptyList())
    val vpsProfiles = _vpsProfiles.asStateFlow()

    private val _signalStatus = MutableStateFlow(SignalStatus())
    val signalStatus = _signalStatus.asStateFlow()

    private val _botStatus = MutableStateFlow(BotStatus())
    val botStatus = _botStatus.asStateFlow()

    private val _events = MutableSharedFlow<ExecutionResult>(extraBufferCapacity = 16)
    val events = _events.asSharedFlow()

    private var pollJob: Job? = null
    private var consecutiveFailures = 0
    private var hasAlertedDisconnect = false
    private var disconnectedSinceMs = 0L
    private var lastDisconnectAlertMs = 0L
    private var lastReadySignalState: String? = null
    private var pollCycleCount = 0

    init {
        loadVpsProfiles()
        _vpsState.value = when {
            mode != EngineMode.MT5_REAL -> VpsConnectionState.DISABLED
            hasConfiguredServer() -> VpsConnectionState.CONNECTING
            else -> VpsConnectionState.DISABLED
        }
        startPollingLoop()
        if (mode == EngineMode.SIMULATION) {
            resetSimulationOrders()
        }
    }

    fun hasConfiguredServer(): Boolean {
        val url = mt5BridgeUrl.trim()
        return url.startsWith("http://") || url.startsWith("https://")
    }

    private fun resetDisconnectTracking() {
        consecutiveFailures = 0
        hasAlertedDisconnect = false
        disconnectedSinceMs = 0L
        lastDisconnectAlertMs = 0L
    }

    // --- Multi-VPS Profile Management (Encrypted) ---
    private fun loadVpsProfiles() {
        val raw = secureStorage.getString("vps_profiles_json", "")
        val list: MutableList<VpsProfile> = if (raw.isNotBlank()) {
            try {
                val type = object : TypeToken<List<VpsProfile>>() {}.type
                gson.fromJson<List<VpsProfile>>(raw, type)?.toMutableList() ?: mutableListOf()
            } catch (_: Exception) {
                mutableListOf()
            }
        } else {
            mutableListOf()
        }

        // Ignore legacy unconfigured placeholder if present
        list.removeAll { it.url.isBlank() || it.url == "http://10.0.2.2:8000" && it.apiKey.isBlank() && it.hmacSecret.isBlank() }
        if (mt5BridgeUrl == "http://10.0.2.2:8000" && vpsApiKey.isBlank() && vpsHmacSecret.isBlank()) {
            mt5BridgeUrl = ""
        }
        _vpsProfiles.value = list
    }

    private fun persistVpsProfiles(list: List<VpsProfile>) {
        secureStorage.putString("vps_profiles_json", gson.toJson(list))
        _vpsProfiles.value = list
    }

    fun saveVpsProfile(name: String, url: String, apiKey: String, hmacSecret: String, profileId: String? = null): VpsProfile {
        val id = profileId ?: UUID.randomUUID().toString().take(8)
        val profile = VpsProfile(
            id = id,
            name = name.ifBlank { "VPS $id" },
            url = url.trim(),
            apiKey = apiKey.trim(),
            hmacSecret = hmacSecret.trim()
        )
        val current = _vpsProfiles.value.toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx >= 0) current[idx] = profile else current.add(profile)
        persistVpsProfiles(current)
        selectVpsProfile(id)
        return profile
    }

    fun selectVpsProfile(id: String) {
        val profile = _vpsProfiles.value.firstOrNull { it.id == id } ?: return
        activeProfileId = profile.id
        mt5BridgeUrl = profile.url
        vpsApiKey = profile.apiKey
        vpsHmacSecret = profile.hmacSecret
        resetDisconnectTracking()
        lastReadySignalState = null
        if (mode == EngineMode.MT5_REAL && hasConfiguredServer()) {
            _vpsState.value = VpsConnectionState.CONNECTING
            refreshStatusNow()
        }
    }

    fun deleteVpsProfile(id: String): Boolean {
        val current = _vpsProfiles.value.toMutableList()
        val removed = current.removeAll { it.id == id }
        if (!removed) return false
        persistVpsProfiles(current)
        if (activeProfileId == id) {
            if (current.isNotEmpty()) {
                selectVpsProfile(current.first().id)
            } else {
                activeProfileId = ""
                mt5BridgeUrl = ""
                vpsApiKey = ""
                vpsHmacSecret = ""
                _vpsState.value = VpsConnectionState.DISABLED
            }
        }
        return true
    }

    // --- HMAC-SHA256 Signed Request Builder ---
    fun buildSignedRequest(method: String, fullUrl: String, rawBody: String = ""): Request.Builder {
        val builder = Request.Builder().url(fullUrl)
        if (vpsApiKey.isNotBlank()) {
            builder.header("X-API-Key", vpsApiKey)
        }
        if (vpsHmacSecret.isNotBlank()) {
            val path = try {
                URI(fullUrl).path.trimEnd('/').ifEmpty { "/" }
            } catch (_: Exception) {
                "/"
            }
            val ts = (System.currentTimeMillis() / 1000L).toString()
            val nonce = SecureStorage.generateNonce()
            val canonical = "$method|$path|$ts|$nonce|$rawBody"
            val sig = SecureStorage.computeHmacSha256(vpsHmacSecret, canonical)
            builder.header("X-Timestamp", ts)
            builder.header("X-Nonce", nonce)
            builder.header("X-Signature", sig)
        }
        return builder
    }

    private fun startPollingLoop() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                if (mode == EngineMode.MT5_REAL && hasConfiguredServer() && !isSseStreamActive) {
                    if (NetworkUtils.isNetworkAvailable(context)) {
                        fetchRealMT5Status()
                        pollCycleCount++
                        if (pollCycleCount % 2 == 1) {
                            fetchSignalsAndBotInternal()
                        }
                    } else {
                        handleVpsFailure("Điện thoại không có kết nối mạng")
                    }
                }
                delay(pollIntervalMs)
            }
        }
    }

    fun refreshStatusNow() {
        scope.launch {
            if (mode == EngineMode.MT5_REAL && hasConfiguredServer()) {
                fetchRealMT5Status()
                fetchSignalsAndBotInternal()
            }
        }
    }

    fun applySyncedStreamPayload(json: JsonObject) {
        val connected = json.get("connected")?.asBoolean ?: false
        if (json.has("account") && !json.get("account").isJsonNull) {
            parseAccountJson(json.getAsJsonObject("account"), connected)
        } else {
            _accountInfo.value = _accountInfo.value.copy(isConnected = connected)
        }
        if (json.has("positions") && json.get("positions").isJsonArray) {
            parsePositionsJson(json.getAsJsonArray("positions"))
        }
        if (json.has("signal") && json.get("signal").isJsonObject) {
            parseSignalJson(json.getAsJsonObject("signal"))
        }
        if (json.has("bot") && json.get("bot").isJsonObject) {
            parseBotJson(json.getAsJsonObject("bot"))
        }
        handleVpsSuccess(_accountInfo.value.server.ifBlank { mt5BridgeUrl })
        evaluateAndNotifyTradingReadiness()
    }

    fun reportStreamFailure(reason: String) {
        handleVpsFailure(reason)
    }

    private fun parseAccountJson(acc: JsonObject, connected: Boolean) {
        _accountInfo.value = MT5AccountInfo(
            login = acc.get("login")?.asLong ?: 0L,
            server = acc.get("server")?.asString ?: "",
            balance = acc.get("balance")?.asDouble ?: 0.0,
            equity = acc.get("equity")?.asDouble ?: 0.0,
            margin = acc.get("margin")?.asDouble ?: 0.0,
            freeMargin = acc.get("free_margin")?.asDouble ?: 0.0,
            profit = acc.get("profit")?.asDouble ?: 0.0,
            currency = acc.get("currency")?.asString ?: "USC",
            leverage = acc.get("leverage")?.asInt ?: 0,
            isConnected = connected
        )
    }

    private fun parsePositionsJson(posArray: com.google.gson.JsonArray) {
        val list = mutableListOf<TradeOrder>()
        for (i in 0 until posArray.size()) {
            val p = posArray.get(i).asJsonObject
            list.add(
                TradeOrder(
                    ticket = p.get("ticket").asLong,
                    symbol = p.get("symbol").asString,
                    type = if (p.get("type").asString == "BUY") OrderType.BUY else OrderType.SELL,
                    volume = p.get("volume").asDouble,
                    openPrice = p.get("open_price").asDouble,
                    currentPrice = p.get("current_price").asDouble,
                    sl = p.get("sl").asDouble,
                    tp = p.get("tp").asDouble,
                    profit = p.get("profit").asDouble
                )
            )
        }
        _orders.value = list
    }

    private fun parseSignalJson(json: JsonObject) {
        val cfgObj = json.getAsJsonObject("config")
        val cfg = if (cfgObj != null) {
            SignalConfig(
                symbol = cfgObj.get("symbol")?.asString ?: "XAUUSDm",
                superTrendTf = cfgObj.get("supertrend_tf")?.asString ?: "M15",
                shortTrendTf = cfgObj.get("short_trend_tf")?.asString ?: "M5",
                atrPeriod = cfgObj.get("atr_period")?.asInt ?: 10,
                atrMultiplier = cfgObj.get("atr_multiplier")?.asDouble ?: 3.0,
                fastEma = cfgObj.get("fast_ema")?.asInt ?: 9,
                slowEma = cfgObj.get("slow_ema")?.asInt ?: 21,
                adxPeriod = cfgObj.get("adx_period")?.asInt ?: 14,
                minAdx = cfgObj.get("min_adx")?.asDouble ?: 20.0,
                confirmClosedBar = cfgObj.get("confirm_closed_bar")?.asBoolean ?: true,
                minConsecutiveBars = cfgObj.get("min_consecutive_bars")?.asInt ?: 2
            )
        } else {
            _signalStatus.value.config
        }

        _signalStatus.value = SignalStatus(
            symbol = json.get("symbol")?.asString ?: cfg.symbol,
            superTrend = json.get("supertrend")?.asString ?: "SIDEWAY",
            shortTrend = json.get("short_trend")?.asString ?: "SIDEWAY",
            recommendation = json.get("recommendation")?.asString ?: "STOP_TRADING",
            reason = json.get("reason")?.asString ?: "",
            adx = json.get("adx")?.asDouble ?: 0.0,
            atr = json.get("atr")?.asDouble ?: 0.0,
            source = json.get("source")?.asString ?: "BRIDGE_CALC",
            updatedAt = json.get("updated_at")?.asLong ?: 0L,
            config = cfg
        )
    }

    private fun parseBotJson(json: JsonObject) {
        _botStatus.value = BotStatus(
            botEnabled = json.get("bot_enabled")?.asBoolean ?: true,
            scheduleEnabled = json.get("schedule_enabled")?.asBoolean ?: false,
            startTime = json.get("start_time")?.asString ?: "08:00",
            stopTime = json.get("stop_time")?.asString ?: "22:30",
            autoPauseOnSideway = json.get("auto_pause_on_sideway")?.asBoolean ?: false,
            effectiveActive = json.get("effective_active")?.asBoolean ?: true,
            statusReason = json.get("status_reason")?.asString ?: "",
            recommendation = json.get("recommendation")?.asString ?: "STOP_TRADING"
        )
    }

    private fun fetchRealMT5Status() {
        try {
            val url = "${mt5BridgeUrl.trimEnd('/')}/api/status"
            val request = buildSignedRequest("GET", url).get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    handleVpsFailure("HTTP ${response.code}")
                    return
                }
                val body = response.body?.string()
                if (body.isNullOrBlank()) {
                    handleVpsFailure("Phản hồi rỗng từ VPS")
                    return
                }

                val json = gson.fromJson(body, JsonObject::class.java)
                val connected = json.get("connected")?.asBoolean ?: false

                if (json.has("account") && !json.get("account").isJsonNull) {
                    val acc = json.getAsJsonObject("account")
                    _accountInfo.value = MT5AccountInfo(
                        login = acc.get("login")?.asLong ?: 0L,
                        server = acc.get("server")?.asString ?: "",
                        balance = acc.get("balance")?.asDouble ?: 0.0,
                        equity = acc.get("equity")?.asDouble ?: 0.0,
                        margin = acc.get("margin")?.asDouble ?: 0.0,
                        freeMargin = acc.get("free_margin")?.asDouble ?: 0.0,
                        profit = acc.get("profit")?.asDouble ?: 0.0,
                        currency = acc.get("currency")?.asString ?: "USC",
                        leverage = acc.get("leverage")?.asInt ?: 0,
                        isConnected = connected
                    )
                } else {
                    _accountInfo.value = _accountInfo.value.copy(isConnected = connected)
                }

                if (json.has("positions") && json.get("positions").isJsonArray) {
                    val posArray = json.getAsJsonArray("positions")
                    val list = mutableListOf<TradeOrder>()
                    for (i in 0 until posArray.size()) {
                        val p = posArray.get(i).asJsonObject
                        list.add(
                            TradeOrder(
                                ticket = p.get("ticket").asLong,
                                symbol = p.get("symbol").asString,
                                type = if (p.get("type").asString == "BUY") OrderType.BUY else OrderType.SELL,
                                volume = p.get("volume").asDouble,
                                openPrice = p.get("open_price").asDouble,
                                currentPrice = p.get("current_price").asDouble,
                                sl = p.get("sl").asDouble,
                                tp = p.get("tp").asDouble,
                                profit = p.get("profit").asDouble
                            )
                        )
                    }
                    _orders.value = list
                }

                handleVpsSuccess(_accountInfo.value.server.ifBlank { mt5BridgeUrl })
            }
        } catch (e: Exception) {
            handleVpsFailure(e.localizedMessage ?: "Lỗi kết nối mạng")
        }
    }

    private fun fetchSignalsAndBotInternal() {
        try {
            val sigUrl = "${mt5BridgeUrl.trimEnd('/')}/api/signals/status"
            httpClient.newCall(buildSignedRequest("GET", sigUrl).get().build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string() ?: return@use
                    val json = gson.fromJson(body, JsonObject::class.java)
                    val cfgObj = json.getAsJsonObject("config")
                    val cfg = if (cfgObj != null) {
                        SignalConfig(
                            symbol = cfgObj.get("symbol")?.asString ?: "XAUUSDm",
                            superTrendTf = cfgObj.get("supertrend_tf")?.asString ?: "M15",
                            shortTrendTf = cfgObj.get("short_trend_tf")?.asString ?: "M5",
                            atrPeriod = cfgObj.get("atr_period")?.asInt ?: 10,
                            atrMultiplier = cfgObj.get("atr_multiplier")?.asDouble ?: 3.0,
                            fastEma = cfgObj.get("fast_ema")?.asInt ?: 9,
                            slowEma = cfgObj.get("slow_ema")?.asInt ?: 21,
                            adxPeriod = cfgObj.get("adx_period")?.asInt ?: 14,
                            minAdx = cfgObj.get("min_adx")?.asDouble ?: 20.0,
                            confirmClosedBar = cfgObj.get("confirm_closed_bar")?.asBoolean ?: true,
                            minConsecutiveBars = cfgObj.get("min_consecutive_bars")?.asInt ?: 2
                        )
                    } else {
                        _signalStatus.value.config
                    }

                    _signalStatus.value = SignalStatus(
                        symbol = json.get("symbol")?.asString ?: cfg.symbol,
                        superTrend = json.get("supertrend")?.asString ?: "SIDEWAY",
                        shortTrend = json.get("short_trend")?.asString ?: "SIDEWAY",
                        recommendation = json.get("recommendation")?.asString ?: "STOP_TRADING",
                        reason = json.get("reason")?.asString ?: "",
                        adx = json.get("adx")?.asDouble ?: 0.0,
                        atr = json.get("atr")?.asDouble ?: 0.0,
                        source = json.get("source")?.asString ?: "BRIDGE_CALC",
                        updatedAt = json.get("updated_at")?.asLong ?: 0L,
                        config = cfg
                    )
                }
            }
        } catch (_: Exception) {}

        try {
            val botUrl = "${mt5BridgeUrl.trimEnd('/')}/api/bot/status"
            httpClient.newCall(buildSignedRequest("GET", botUrl).get().build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string() ?: return@use
                    val json = gson.fromJson(body, JsonObject::class.java)
                    _botStatus.value = BotStatus(
                        botEnabled = json.get("bot_enabled")?.asBoolean ?: true,
                        scheduleEnabled = json.get("schedule_enabled")?.asBoolean ?: false,
                        startTime = json.get("start_time")?.asString ?: "08:00",
                        stopTime = json.get("stop_time")?.asString ?: "22:30",
                        autoPauseOnSideway = json.get("auto_pause_on_sideway")?.asBoolean ?: false,
                        effectiveActive = json.get("effective_active")?.asBoolean ?: true,
                        statusReason = json.get("status_reason")?.asString ?: "",
                        recommendation = json.get("recommendation")?.asString ?: "STOP_TRADING"
                    )
                }
            }
        } catch (_: Exception) {}

        evaluateAndNotifyTradingReadiness()
    }

    private fun evaluateAndNotifyTradingReadiness() {
        val sig = _signalStatus.value
        val bot = _botStatus.value
        val isReady = bot.effectiveActive && (sig.recommendation == "BUY" || sig.recommendation == "SELL")
        val compositeState = if (isReady) sig.recommendation else "STOP"

        if (lastReadySignalState != null && lastReadySignalState != compositeState && signalAlertsEnabled) {
            val openCount = _orders.value.size
            if (isReady) {
                val scheduleText = if (bot.scheduleEnabled) "Hẹn giờ (${bot.startTime}-${bot.stopTime}) OK" else "Đủ điều kiện Trend"
                NotificationHelper.notifySignalRecommendation(
                    context = context,
                    symbol = sig.symbol,
                    recommendation = sig.recommendation,
                    reason = "$scheduleText • ${sig.reason}"
                )
                if (!bot.botEnabled) {
                    NotificationHelper.notifySemiAutoConfirm(
                        context = context,
                        symbol = sig.symbol,
                        suggestStop = false,
                        reason = "$scheduleText • ${sig.reason}",
                        openOrdersCount = openCount
                    )
                }
            } else if (lastReadySignalState in listOf("BUY", "SELL")) {
                NotificationHelper.notifySemiAutoConfirm(
                    context = context,
                    symbol = sig.symbol,
                    suggestStop = true,
                    reason = "${bot.statusReason} • ${sig.reason}",
                    openOrdersCount = openCount
                )
            }
        }
        lastReadySignalState = compositeState
    }

    suspend fun saveSignalConfigToMt5(cfg: SignalConfig): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!hasConfiguredServer()) return@withContext false to "Vui lòng thêm Server VPS trong Cài đặt trước"
        try {
            val url = "${mt5BridgeUrl.trimEnd('/')}/api/signals/config"
            val payload = JsonObject().apply {
                addProperty("symbol", cfg.symbol)
                addProperty("supertrend_tf", cfg.superTrendTf)
                addProperty("short_trend_tf", cfg.shortTrendTf)
                addProperty("atr_period", cfg.atrPeriod)
                addProperty("atr_multiplier", cfg.atrMultiplier)
                addProperty("fast_ema", cfg.fastEma)
                addProperty("slow_ema", cfg.slowEma)
                addProperty("adx_period", cfg.adxPeriod)
                addProperty("min_adx", cfg.minAdx)
                addProperty("confirm_closed_bar", cfg.confirmClosedBar)
                addProperty("min_consecutive_bars", cfg.minConsecutiveBars)
            }
            val bodyStr = gson.toJson(payload)
            val req = buildSignedRequest("POST", url, bodyStr).post(bodyStr.toRequestBody(jsonMediaType)).build()
            httpClient.newCall(req).execute().use { resp ->
                val respBody = resp.body?.string() ?: ""
                if (!resp.isSuccessful) return@withContext false to "HTTP ${resp.code}"
                val json = gson.fromJson(respBody, JsonObject::class.java)
                fetchSignalsAndBotInternal()
                true to "✅ ${json.get("message")?.asString ?: "Đã cập nhật chỉ báo"}"
            }
        } catch (e: Exception) {
            false to "❌ Lỗi đồng bộ chỉ báo: ${e.message}"
        }
    }

    fun toggleBotAsync() {
        triggerHaptic()
        val nextEnabled = !_botStatus.value.botEnabled
        scope.launch {
            val (ok, msg) = toggleBot(nextEnabled)
            _events.emit(ExecutionResult(ok, msg))
        }
    }

    suspend fun toggleBot(enabled: Boolean): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!hasConfiguredServer()) return@withContext false to "Vui lòng thêm Server VPS trong Cài đặt trước"
        try {
            val url = "${mt5BridgeUrl.trimEnd('/')}/api/bot/toggle"
            val payload = JsonObject().apply { addProperty("enabled", enabled) }
            val bodyStr = gson.toJson(payload)
            val req = buildSignedRequest("POST", url, bodyStr).post(bodyStr.toRequestBody(jsonMediaType)).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false to "HTTP ${resp.code}"
                fetchSignalsAndBotInternal()
                true to if (enabled) "✅ Đã BẬT Bot" else "⏸️ Đã TẮT Bot"
            }
        } catch (e: Exception) {
            false to "❌ Lỗi điều khiển Bot: ${e.message}"
        }
    }

    suspend fun saveBotSchedule(
        scheduleEnabled: Boolean,
        startTime: String,
        stopTime: String,
        autoPauseOnSideway: Boolean
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!hasConfiguredServer()) return@withContext false to "Vui lòng thêm Server VPS trong Cài đặt trước"
        try {
            val url = "${mt5BridgeUrl.trimEnd('/')}/api/bot/schedule"
            val payload = JsonObject().apply {
                addProperty("schedule_enabled", scheduleEnabled)
                addProperty("start_time", startTime)
                addProperty("stop_time", stopTime)
                addProperty("auto_pause_on_sideway", autoPauseOnSideway)
            }
            val bodyStr = gson.toJson(payload)
            val req = buildSignedRequest("POST", url, bodyStr).post(bodyStr.toRequestBody(jsonMediaType)).build()
            httpClient.newCall(req).execute().use { resp ->
                val respBody = resp.body?.string() ?: ""
                if (!resp.isSuccessful) return@withContext false to "HTTP ${resp.code}"
                val json = gson.fromJson(respBody, JsonObject::class.java)
                fetchSignalsAndBotInternal()
                true to "✅ ${json.get("message")?.asString ?: "Đã lưu lịch Bot"}"
            }
        } catch (e: Exception) {
            false to "❌ Lỗi lưu lịch Bot: ${e.message}"
        }
    }

    private fun handleVpsSuccess(serverName: String) {
        val wasDisconnected = hasAlertedDisconnect
        resetDisconnectTracking()
        _lastVpsError.value = null
        _vpsState.value = VpsConnectionState.CONNECTED

        if (wasDisconnected && vpsAlertsEnabled) {
            NotificationHelper.notifyVpsReconnected(context, serverName)
        }
    }

    private fun handleVpsFailure(reason: String) {
        consecutiveFailures++
        _accountInfo.value = _accountInfo.value.copy(isConnected = false)
        _lastVpsError.value = reason

        if (consecutiveFailures >= 2) {
            _vpsState.value = VpsConnectionState.DISCONNECTED
            val now = System.currentTimeMillis()
            if (disconnectedSinceMs == 0L) {
                disconnectedSinceMs = now
            }
            val shouldAlertInitial = !hasAlertedDisconnect
            val shouldRepeatReminder = hasAlertedDisconnect && (now - lastDisconnectAlertMs >= 5 * 60 * 1000L)
            if ((shouldAlertInitial || shouldRepeatReminder) && vpsAlertsEnabled) {
                hasAlertedDisconnect = true
                lastDisconnectAlertMs = now
                val offlineMins = (now - disconnectedSinceMs) / 60000L
                NotificationHelper.notifyVpsDisconnected(context, mt5BridgeUrl, reason, offlineMins)
            }
        }
    }

    suspend fun testVpsConnection(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!hasConfiguredServer()) return@withContext false to "Vui lòng nhập URL Server VPS hợp lệ"
        try {
            val url = "${mt5BridgeUrl.trimEnd('/')}/api/health"
            val req = buildSignedRequest("GET", url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    return@withContext false to "HTTP ${resp.code}: Không thể kết nối hoặc sai API Key/HMAC"
                }
                val json = gson.fromJson(body, JsonObject::class.java)
                val mt5Ok = json.get("mt5_connected")?.asBoolean ?: false
                val msg = json.get("message")?.asString ?: "Kết nối VPS thành công"
                if (mt5Ok) {
                    true to "✅ $msg (MT5 sẵn sàng)"
                } else {
                    true to "⚠️ VPS online nhưng MT5 chưa đăng nhập"
                }
            }
        } catch (e: Exception) {
            false to "❌ Lỗi kết nối VPS: ${e.message}"
        }
    }

    suspend fun syncConfigToMt5(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!hasConfiguredServer()) return@withContext false to "Vui lòng thêm Server VPS trong Cài đặt trước"
        try {
            val url = "${mt5BridgeUrl.trimEnd('/')}/api/config"
            val payload = JsonObject().apply {
                addProperty("default_tp_pips", defaultTpPips)
                addProperty("default_sl_pips", defaultSlPips)
                addProperty("default_sl_be", defaultSlBe)
                addProperty("deviation", mt5Deviation)
                addProperty("magic", mt5Magic)
                addProperty("comment", mt5Comment)
            }
            val bodyStr = gson.toJson(payload)
            val req = buildSignedRequest("POST", url, bodyStr).post(bodyStr.toRequestBody(jsonMediaType)).build()
            httpClient.newCall(req).execute().use { resp ->
                val respBody = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    return@withContext false to "Lỗi đồng bộ HTTP ${resp.code}"
                }
                val json = gson.fromJson(respBody, JsonObject::class.java)
                val msg = json.get("message")?.asString ?: "Đã đồng bộ cấu hình lên MT5"
                true to "✅ $msg"
            }
        } catch (e: Exception) {
            false to "❌ Không thể đồng bộ với MT5: ${e.message}"
        }
    }

    suspend fun fetchConfigFromMt5(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!hasConfiguredServer()) return@withContext false to "Vui lòng thêm Server VPS trong Cài đặt trước"
        try {
            val url = "${mt5BridgeUrl.trimEnd('/')}/api/config"
            val req = buildSignedRequest("GET", url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                val respBody = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    return@withContext false to "Lỗi tải cấu hình HTTP ${resp.code}"
                }
                val json = gson.fromJson(respBody, JsonObject::class.java)
                val cfg = json.getAsJsonObject("config") ?: json.getAsJsonObject("data")
                if (cfg != null) {
                    cfg.get("default_tp_pips")?.asDouble?.let { defaultTpPips = it }
                    cfg.get("default_sl_pips")?.asDouble?.let { defaultSlPips = it }
                    cfg.get("default_sl_be")?.asBoolean?.let { defaultSlBe = it }
                    cfg.get("deviation")?.asInt?.let { mt5Deviation = it }
                    cfg.get("magic")?.asLong?.let { mt5Magic = it }
                    cfg.get("comment")?.asString?.let { mt5Comment = it }
                }
                true to "✅ Đã tải & đồng bộ thông số từ MT5"
            }
        } catch (e: Exception) {
            false to "❌ Không thể tải cấu hình từ MT5: ${e.message}"
        }
    }

    fun resetSimulationOrders() {
        val list = mutableListOf<TradeOrder>()
        list.add(TradeOrder(1001, defaultSymbol, OrderType.BUY, 0.10, 2640.50, 2645.20, sl = 2630.0, tp = 2660.0))
        list.add(TradeOrder(1002, defaultSymbol, OrderType.BUY, 0.05, 2642.00, 2645.20, sl = 2635.0, tp = 2655.0))
        list.add(TradeOrder(1003, "EURUSDc", OrderType.BUY, 0.20, 1.0540, 1.0535, sl = 1.0500, tp = 1.0600))
        list.add(TradeOrder(1004, "GBPUSDc", OrderType.SELL, 0.15, 1.2680, 1.2630, sl = 1.2720, tp = 1.2580))
        list.add(TradeOrder(1005, defaultSymbol, OrderType.SELL, 0.05, 2650.00, 2645.20, sl = 2660.0, tp = 2635.0))
        list.add(TradeOrder(1006, "USDJPYc", OrderType.SELL, 0.10, 154.50, 154.80, sl = 155.20, tp = 153.90))

        list.forEach { it.updateProfit() }
        _orders.value = list
    }

    private fun triggerHaptic() {
        if (!hapticFeedbackEnabled) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vibratorManager?.defaultVibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(40)
                }
            }
        } catch (_: Exception) {}
    }

    fun executeCloseAll() {
        triggerHaptic()
        if (mode == EngineMode.MT5_REAL) {
            postToMT5("/api/orders/close_all")
        } else {
            val current = _orders.value
            val count = current.size
            val totalProfit = current.sumOf { it.profit }
            _orders.value = emptyList()
            notifyAction("Đóng Hết Lệnh", "Đã đóng toàn bộ $count lệnh. P/L: ${formatCurrency(totalProfit)}", count, totalProfit)
        }
    }

    fun executeCloseSell() {
        triggerHaptic()
        if (mode == EngineMode.MT5_REAL) {
            postToMT5("/api/orders/close_sell")
        } else {
            val current = _orders.value
            val targets = current.filter { it.type == OrderType.SELL }
            val count = targets.size
            val totalProfit = targets.sumOf { it.profit }
            _orders.value = current.filter { it.type != OrderType.SELL }
            notifyAction("Đóng SELL", "Đã đóng $count lệnh SELL. P/L: ${formatCurrency(totalProfit)}", count, totalProfit)
        }
    }

    fun executeCloseSellPlus() {
        triggerHaptic()
        if (mode == EngineMode.MT5_REAL) {
            postToMT5("/api/orders/close_sell_plus")
        } else {
            val current = _orders.value
            val targets = current.filter { it.type == OrderType.SELL && it.profit > 0 }
            val count = targets.size
            val totalProfit = targets.sumOf { it.profit }
            _orders.value = current.filterNot { it.type == OrderType.SELL && it.profit > 0 }
            val msg = if (count > 0) "Đã chốt lời $count lệnh SELL (+). P/L: +${formatCurrency(totalProfit)}" else "Không có lệnh SELL nào đang có lãi (+)"
            notifyAction("Đóng SELL (+)", msg, count, totalProfit)
        }
    }

    fun executeCloseBuy() {
        triggerHaptic()
        if (mode == EngineMode.MT5_REAL) {
            postToMT5("/api/orders/close_buy")
        } else {
            val current = _orders.value
            val targets = current.filter { it.type == OrderType.BUY }
            val count = targets.size
            val totalProfit = targets.sumOf { it.profit }
            _orders.value = current.filter { it.type != OrderType.BUY }
            notifyAction("Đóng BUY", "Đã đóng $count lệnh BUY. P/L: ${formatCurrency(totalProfit)}", count, totalProfit)
        }
    }

    fun executeCloseBuyPlus() {
        triggerHaptic()
        if (mode == EngineMode.MT5_REAL) {
            postToMT5("/api/orders/close_buy_plus")
        } else {
            val current = _orders.value
            val targets = current.filter { it.type == OrderType.BUY && it.profit > 0 }
            val count = targets.size
            val totalProfit = targets.sumOf { it.profit }
            _orders.value = current.filterNot { it.type == OrderType.BUY && it.profit > 0 }
            val msg = if (count > 0) "Đã chốt lời $count lệnh BUY (+). P/L: +${formatCurrency(totalProfit)}" else "Không có lệnh BUY nào đang có lãi (+)"
            notifyAction("Đóng BUY (+)", msg, count, totalProfit)
        }
    }

    fun executeQuickTpSell(pips: Double = defaultTpPips) {
        triggerHaptic()
        if (mode == EngineMode.MT5_REAL) {
            val payload = JsonObject().apply {
                addProperty("scope", "sell")
                addProperty("pips", pips)
            }
            postToMT5("/api/orders/modify_tp", payload)
        } else {
            val current = _orders.value
            var updated = 0
            current.filter { it.type == OrderType.SELL }.forEach {
                it.tp = it.openPrice - (pips * 0.1)
                updated++
            }
            _orders.value = ArrayList(current)
            notifyAction("TP Sell", "Đã đặt TP cho $updated lệnh SELL (+${pips.toInt()} pips)", updated, 0.0)
        }
    }

    fun executeQuickTpBuy(pips: Double = defaultTpPips) {
        triggerHaptic()
        if (mode == EngineMode.MT5_REAL) {
            val payload = JsonObject().apply {
                addProperty("scope", "buy")
                addProperty("pips", pips)
            }
            postToMT5("/api/orders/modify_tp", payload)
        } else {
            val current = _orders.value
            var updated = 0
            current.filter { it.type == OrderType.BUY }.forEach {
                it.tp = it.openPrice + (pips * 0.1)
                updated++
            }
            _orders.value = ArrayList(current)
            notifyAction("TP Buy", "Đã đặt TP cho $updated lệnh BUY (+${pips.toInt()} pips)", updated, 0.0)
        }
    }

    fun executeQuickSlSell(be: Boolean = defaultSlBe, pips: Double = defaultSlPips) {
        triggerHaptic()
        if (mode == EngineMode.MT5_REAL) {
            val payload = JsonObject().apply {
                addProperty("scope", "sell")
                addProperty("be", be)
                addProperty("pips", pips)
            }
            postToMT5("/api/orders/modify_sl", payload)
        } else {
            val current = _orders.value
            var updated = 0
            current.filter { it.type == OrderType.SELL }.forEach {
                it.sl = if (be) it.openPrice else it.openPrice + (pips * 0.1)
                updated++
            }
            _orders.value = ArrayList(current)
            val text = if (be) "về Hòa vốn (BE)" else "-${pips.toInt()} pips"
            notifyAction("SL Sell", "Đã sửa SL cho $updated lệnh SELL $text", updated, 0.0)
        }
    }

    fun executeQuickSlBuy(be: Boolean = defaultSlBe, pips: Double = defaultSlPips) {
        triggerHaptic()
        if (mode == EngineMode.MT5_REAL) {
            val payload = JsonObject().apply {
                addProperty("scope", "buy")
                addProperty("be", be)
                addProperty("pips", pips)
            }
            postToMT5("/api/orders/modify_sl", payload)
        } else {
            val current = _orders.value
            var updated = 0
            current.filter { it.type == OrderType.BUY }.forEach {
                it.sl = if (be) it.openPrice else it.openPrice - (pips * 0.1)
                updated++
            }
            _orders.value = ArrayList(current)
            val text = if (be) "về Hòa vốn (BE)" else "-${pips.toInt()} pips"
            notifyAction("SL Buy", "Đã sửa SL cho $updated lệnh BUY $text", updated, 0.0)
        }
    }

    fun executeModifyTp(scope: OrderScope, pips: Double?, isClear: Boolean) {
        triggerHaptic()
        val scopeStr = scope.name.lowercase()
        if (mode == EngineMode.MT5_REAL) {
            val payload = JsonObject().apply {
                addProperty("scope", scopeStr)
                addProperty("clear", isClear)
                if (pips != null) addProperty("pips", pips)
            }
            postToMT5("/api/orders/modify_tp", payload)
        } else {
            val current = _orders.value
            val targets = when (scope) {
                OrderScope.ALL -> current
                OrderScope.BUY -> current.filter { it.type == OrderType.BUY }
                OrderScope.SELL -> current.filter { it.type == OrderType.SELL }
            }
            targets.forEach {
                if (isClear) {
                    it.tp = 0.0
                } else if (pips != null) {
                    val step = pips * 0.1
                    it.tp = if (it.type == OrderType.BUY) it.openPrice + step else it.openPrice - step
                }
            }
            _orders.value = ArrayList(current)
            val detail = if (isClear) "Đã xóa bỏ TP cho ${targets.size} lệnh ($scope)"
            else "Đã sửa TP thành +${pips?.toInt() ?: 0} pips cho ${targets.size} lệnh ($scope)"
            notifyAction("Sửa TP", detail, targets.size, 0.0)
        }
    }

    fun executeModifySl(scope: OrderScope, pips: Double?, isBe: Boolean, isClear: Boolean) {
        triggerHaptic()
        val scopeStr = scope.name.lowercase()
        if (mode == EngineMode.MT5_REAL) {
            val payload = JsonObject().apply {
                addProperty("scope", scopeStr)
                addProperty("clear", isClear)
                addProperty("be", isBe)
                if (pips != null) addProperty("pips", pips)
            }
            postToMT5("/api/orders/modify_sl", payload)
        } else {
            val current = _orders.value
            val targets = when (scope) {
                OrderScope.ALL -> current
                OrderScope.BUY -> current.filter { it.type == OrderType.BUY }
                OrderScope.SELL -> current.filter { it.type == OrderType.SELL }
            }
            targets.forEach {
                if (isClear) {
                    it.sl = 0.0
                } else if (isBe) {
                    it.sl = it.openPrice
                } else if (pips != null) {
                    val step = pips * 0.1
                    it.sl = if (it.type == OrderType.BUY) it.openPrice - step else it.openPrice + step
                }
            }
            _orders.value = ArrayList(current)
            val detail = if (isClear) "Đã xóa bỏ SL cho ${targets.size} lệnh ($scope)"
            else if (isBe) "Đã dời SL về Hòa vốn (BE) cho ${targets.size} lệnh ($scope)"
            else "Đã sửa SL thành -${pips?.toInt() ?: 0} pips cho ${targets.size} lệnh ($scope)"
            notifyAction("Sửa SL", detail, targets.size, 0.0)
        }
    }

    private fun postToMT5(endpoint: String, jsonPayload: JsonObject? = null) {
        scope.launch {
            if (!hasConfiguredServer()) {
                _events.emit(ExecutionResult(false, "Chưa cấu hình Server VPS trong Cài đặt!"))
                return@launch
            }
            try {
                val base = mt5BridgeUrl.trimEnd('/')
                val url = "$base$endpoint"
                val bodyStr = if (jsonPayload != null) gson.toJson(jsonPayload) else "{}"
                val request = buildSignedRequest("POST", url, bodyStr)
                    .post(bodyStr.toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string() ?: ""
                    if (!response.isSuccessful) {
                        val msg = "Lỗi VPS HTTP ${response.code}"
                        _events.emit(ExecutionResult(false, msg))
                        handleVpsFailure(msg)
                        return@launch
                    }

                    val json = gson.fromJson(body, JsonObject::class.java)
                    val success = json.get("success")?.asBoolean ?: true
                    val message = json.get("message")?.asString ?: "Thao tác hoàn tất"
                    val closedCount = json.get("closed_count")?.asInt ?: 0
                    val totalProfit = json.get("total_profit")?.asDouble ?: 0.0

                    _events.emit(ExecutionResult(success, message, closedCount, totalProfit))
                    if (tradeNotificationsEnabled) {
                        NotificationHelper.notifyTradeAction(context, "⚡ Thực thi lệnh MT5", message)
                    }
                }

                delay(300)
                fetchRealMT5Status()
            } catch (e: java.io.InterruptedIOException) {
                val msg = "Không có tín hiệu từ server (Quá thời gian phản hồi)"
                _events.emit(ExecutionResult(false, msg))
                handleVpsFailure(msg)
            } catch (e: Exception) {
                val msg = "Không có tín hiệu từ server: ${e.message}"
                _events.emit(ExecutionResult(false, msg))
                handleVpsFailure(e.message ?: "Mất kết nối")
            }
        }
    }

    private fun notifyAction(title: String, message: String, count: Int, profit: Double) {
        scope.launch {
            _events.emit(ExecutionResult(true, message, count, profit))
            if (tradeNotificationsEnabled) {
                NotificationHelper.notifyTradeAction(context, "⚡ $title", message)
            }
        }
    }

    private fun formatCurrency(amount: Double): String {
        return String.format("$%.2f", amount)
    }
}
