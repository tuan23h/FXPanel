package com.forex.assistant

import android.Manifest
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.forex.assistant.databinding.ActivityMainBinding
import com.forex.assistant.engine.EngineMode
import com.forex.assistant.engine.NewsRepository
import com.forex.assistant.engine.OrderExecutionEngine
import com.forex.assistant.engine.VpsConnectionState
import com.forex.assistant.model.NewsImpact
import com.forex.assistant.model.NewsItem
import com.forex.assistant.model.OrderScope
import com.forex.assistant.model.OrderType
import com.forex.assistant.model.SignalConfig
import com.forex.assistant.ui.NewsAdapter
import com.forex.assistant.util.NetworkUtils
import com.forex.assistant.worker.VpsHealthWorker
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var engine: OrderExecutionEngine
    private lateinit var newsRepository: NewsRepository
    private lateinit var newsAdapter: NewsAdapter

    private var allNewsItems: List<NewsItem> = emptyList()
    private var hasLoadedNewsOnce = false
    private val timeframes = listOf("M1", "M5", "M15", "M30", "H1", "H4", "D1")
    private var selectedStartTime = "08:00"
    private var selectedStopTime = "22:30"
    private var suppressProfileSpinner = false
    private var currentToast: Toast? = null

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        checkOverlayPermission()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        checkNotificationPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        engine = OrderExecutionEngine.getInstance(this)
        newsRepository = NewsRepository(this)

        setupNetworkGate()
        setupNavigation()
        setupPermissionSection()
        setupMasterSwitch()
        setupPreviewPanel()
        setupBotAndSignalsTab()
        setupNewsTab()
        setupSettingsTab()
        setupOrderMonitor()
        ensureBackgroundSyncRunning()
        if (engine.backgroundSyncEnabled) {
            VpsHealthWorker.schedule(this)
        }
    }

    private fun stopAllBackgroundServices() {
        engine.backgroundSyncEnabled = false
        engine.isSseStreamActive = false
        stopService(Intent(this, BackgroundSyncService::class.java))
        stopService(Intent(this, FloatingAssistantService::class.java))
        VpsHealthWorker.cancel(this)
        binding.switchFloatingService.isChecked = false
        binding.switchBackgroundSync.isChecked = false
        Toast.makeText(this, "Đã tắt hoàn toàn mọi dịch vụ chạy ngầm!", Toast.LENGTH_LONG).show()
    }

    private fun ensureBackgroundSyncRunning() {
        if (engine.mode == EngineMode.MT5_REAL &&
            engine.hasConfiguredServer() &&
            engine.backgroundSyncEnabled &&
            !BackgroundSyncService.isRunning
        ) {
            try {
                val intent = Intent(this, BackgroundSyncService::class.java).apply {
                    action = BackgroundSyncService.ACTION_START
                }
                ContextCompat.startForegroundService(this, intent)
            } catch (_: Exception) {}
        }
    }

    override fun onResume() {
        super.onResume()
        updateNetworkGate(NetworkUtils.isNetworkAvailable(this))
        checkOverlayPermission()
        checkNotificationPermission()
        binding.switchFloatingService.isChecked = FloatingAssistantService.isRunning
    }

    // --- 1. NETWORK GATE: Block main UI when phone has no network connection ---
    private fun setupNetworkGate() {
        updateNetworkGate(NetworkUtils.isNetworkAvailable(this))

        binding.btnRetryNetwork.setOnClickListener {
            val online = NetworkUtils.isNetworkAvailable(this)
            updateNetworkGate(online)
            if (!online) {
                Toast.makeText(this, "Điện thoại vẫn chưa có kết nối mạng", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnOpenWifiSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        }

        lifecycleScope.launch {
            NetworkUtils.observeNetworkState(this@MainActivity).collectLatest { isOnline ->
                updateNetworkGate(isOnline)
            }
        }
    }

    private fun updateNetworkGate(isOnline: Boolean) {
        if (isOnline) {
            binding.layoutNoConnection.visibility = View.GONE
            binding.mainContentContainer.visibility = View.VISIBLE
            if (!hasLoadedNewsOnce) {
                loadNews(silent = true)
            }
        } else {
            binding.layoutNoConnection.visibility = View.VISIBLE
            binding.mainContentContainer.visibility = View.GONE
        }
    }

    // --- 2. NAVIGATION ---
    private fun setupNavigation() {
        binding.bottomNavigation.setOnItemSelectedListener { item ->
            binding.tabControl.visibility = View.GONE
            binding.tabBot.visibility = View.GONE
            binding.tabNews.visibility = View.GONE
            binding.tabSettings.visibility = View.GONE

            when (item.itemId) {
                R.id.nav_control -> {
                    binding.tabControl.visibility = View.VISIBLE
                    true
                }
                R.id.nav_bot -> {
                    binding.tabBot.visibility = View.VISIBLE
                    engine.refreshStatusNow()
                    true
                }
                R.id.nav_news -> {
                    binding.tabNews.visibility = View.VISIBLE
                    if (!hasLoadedNewsOnce) loadNews(silent = false)
                    true
                }
                R.id.nav_settings -> {
                    binding.tabSettings.visibility = View.VISIBLE
                    refreshSettingsInputs()
                    true
                }
                else -> false
            }
        }
    }

    // --- 3. PERMISSIONS & MASTER SWITCH ---
    private fun checkOverlayPermission(): Boolean {
        val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
        binding.cardPermissionWarning.visibility = if (hasPermission) View.GONE else View.VISIBLE
        return hasPermission
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            binding.cardNotificationPermission.visibility = if (granted) View.GONE else View.VISIBLE
        } else {
            binding.cardNotificationPermission.visibility = View.GONE
        }
    }

    private fun setupPermissionSection() {
        binding.btnGrantPermission.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                overlayPermissionLauncher.launch(intent)
            }
        }

        binding.btnGrantNotificationPermission.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun setupMasterSwitch() {
        binding.btnGoToSettingsServer.setOnClickListener {
            binding.bottomNavigation.selectedItemId = R.id.nav_settings
        }

        binding.switchFloatingService.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                if (engine.mode == EngineMode.MT5_REAL && !engine.hasConfiguredServer()) {
                    binding.switchFloatingService.isChecked = false
                    Toast.makeText(this, "Vui lòng thêm Server VPS trong Cài đặt trước khi bật!", Toast.LENGTH_LONG).show()
                    binding.bottomNavigation.selectedItemId = R.id.nav_settings
                    return@setOnCheckedChangeListener
                }
                if (!checkOverlayPermission()) {
                    binding.switchFloatingService.isChecked = false
                    Toast.makeText(this, "Vui lòng cấp quyền 'Hiển thị trên các ứng dụng khác' trước", Toast.LENGTH_LONG).show()
                    return@setOnCheckedChangeListener
                }
                val intent = Intent(this, FloatingAssistantService::class.java).apply {
                    action = FloatingAssistantService.ACTION_START
                }
                ContextCompat.startForegroundService(this, intent)
                Toast.makeText(this, "Đã bật Bong bóng Trợ lý nổi!", Toast.LENGTH_SHORT).show()
            } else {
                val intent = Intent(this, FloatingAssistantService::class.java)
                stopService(intent)
                Toast.makeText(this, "Đã tắt Bong bóng Trợ lý nổi", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // --- 4. LIVE PREVIEW PANEL ---
    private fun setupPreviewPanel() {
        val preview = binding.previewPanel
        preview.tvStatusChip.text = "Xem trước trực tiếp"

        preview.btnCloseSell.setOnClickListener { engine.executeCloseSell() }
        preview.btnCloseSellPlus.setOnClickListener { engine.executeCloseSellPlus() }
        preview.btnTpSell.setOnClickListener { engine.executeQuickTpSell() }
        preview.btnSlSell.setOnClickListener { engine.executeQuickSlSell() }

        preview.btnCloseAll.setOnClickListener { engine.executeCloseAll() }
        preview.btnToggleBot.setOnClickListener { engine.toggleBotAsync() }
        preview.btnModifyTp.setOnClickListener { showInAppModifyDialog(isTp = true) }
        preview.btnModifySl.setOnClickListener { showInAppModifyDialog(isTp = false) }

        preview.btnCloseBuy.setOnClickListener { engine.executeCloseBuy() }
        preview.btnCloseBuyPlus.setOnClickListener { engine.executeCloseBuyPlus() }
        preview.btnTpBuy.setOnClickListener { engine.executeQuickTpBuy() }
        preview.btnSlBuy.setOnClickListener { engine.executeQuickSlBuy() }

        binding.btnResetSimulation.setOnClickListener {
            engine.resetSimulationOrders()
            Toast.makeText(this, "Đã làm mới danh sách lệnh mẫu!", Toast.LENGTH_SHORT).show()
        }

        binding.btnStopBackground.setOnClickListener {
            stopAllBackgroundServices()
        }
    }

    // --- 5. BOT SCHEDULER & SUPERTREND / SHORT-TREND SIGNALS ---
    private fun setupBotAndSignalsTab() {
        val tfAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, timeframes).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerStTf.adapter = tfAdapter
        binding.spinnerShortTf.adapter = tfAdapter
        binding.spinnerStTf.setSelection(timeframes.indexOf("M15").coerceAtLeast(0))
        binding.spinnerShortTf.setSelection(timeframes.indexOf("M5").coerceAtLeast(0))

        binding.btnRefreshSignals.setOnClickListener {
            engine.refreshStatusNow()
            Toast.makeText(this, "Đang cập nhật tín hiệu & trạng thái Bot...", Toast.LENGTH_SHORT).show()
        }

        binding.switchBotMaster.setOnClickListener {
            val wantOn = binding.switchBotMaster.isChecked
            lifecycleScope.launch {
                val (_, msg) = engine.toggleBot(wantOn)
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnPickStartTime.setOnClickListener {
            showTimePicker(selectedStartTime) { hhmm ->
                selectedStartTime = hhmm
                binding.btnPickStartTime.text = "Giờ BẬT: $hhmm"
            }
        }

        binding.btnPickStopTime.setOnClickListener {
            showTimePicker(selectedStopTime) { hhmm ->
                selectedStopTime = hhmm
                binding.btnPickStopTime.text = "Giờ TẮT: $hhmm"
            }
        }

        binding.btnSaveBotSchedule.setOnClickListener {
            lifecycleScope.launch {
                val (_, msg) = engine.saveBotSchedule(
                    scheduleEnabled = binding.switchBotSchedule.isChecked,
                    startTime = selectedStartTime,
                    stopTime = selectedStopTime,
                    autoPauseOnSideway = binding.switchAutoPauseSideway.isChecked
                )
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            }
        }

        binding.btnSaveSignalConfig.setOnClickListener {
            val cfg = SignalConfig(
                symbol = binding.etSigSymbol.text?.toString()?.trim().orEmpty().ifBlank { "XAUUSDm" },
                superTrendTf = binding.spinnerStTf.selectedItem?.toString() ?: "M15",
                shortTrendTf = binding.spinnerShortTf.selectedItem?.toString() ?: "M5",
                atrPeriod = binding.etSigAtrPeriod.text?.toString()?.toIntOrNull() ?: 10,
                atrMultiplier = binding.etSigAtrMult.text?.toString()?.toDoubleOrNull() ?: 3.0,
                minAdx = binding.etSigMinAdx.text?.toString()?.toDoubleOrNull() ?: 20.0,
                minConsecutiveBars = binding.etSigMinBars.text?.toString()?.toIntOrNull() ?: 2,
                confirmClosedBar = binding.switchSigClosedBar.isChecked
            )
            lifecycleScope.launch {
                val (_, msg) = engine.saveSignalConfigToMt5(cfg)
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            }
        }

        lifecycleScope.launch {
            engine.signalStatus.collectLatest { sig ->
                binding.tvSignalSymbolSource.text = "${sig.symbol} • Nguồn: ${sig.source}"
                binding.tvSignalMetrics.text = String.format(Locale.US, "ADX: %.1f  •  ATR: %.4f", sig.adx, sig.atr)

                fun applyDirBadge(tv: TextView, dir: String) {
                    when (dir) {
                        "UP" -> {
                            tv.text = "TĂNG ▲"
                            tv.setTextColor(Color.parseColor("#66BB6A"))
                        }
                        "DOWN" -> {
                            tv.text = "GIẢM ▼"
                            tv.setTextColor(Color.parseColor("#EF5350"))
                        }
                        else -> {
                            tv.text = "SIDEWAY ▬"
                            tv.setTextColor(Color.parseColor("#FFA726"))
                        }
                    }
                }
                applyDirBadge(binding.tvSupertrendBadge, sig.superTrend)
                applyDirBadge(binding.tvShortTrendBadge, sig.shortTrend)

                when (sig.recommendation) {
                    "BUY" -> {
                        binding.cardRecommendationBox.setBackgroundColor(Color.parseColor("#14331C"))
                        binding.tvRecommendationTitle.text = "🟢 ĐỀ XUẤT: NÊN GIAO DỊCH BUY"
                        binding.tvRecommendationTitle.setTextColor(Color.parseColor("#66BB6A"))
                    }
                    "SELL" -> {
                        binding.cardRecommendationBox.setBackgroundColor(Color.parseColor("#3A1618"))
                        binding.tvRecommendationTitle.text = "🔴 ĐỀ XUẤT: NÊN GIAO DỊCH SELL"
                        binding.tvRecommendationTitle.setTextColor(Color.parseColor("#EF5350"))
                    }
                    else -> {
                        binding.cardRecommendationBox.setBackgroundColor(Color.parseColor("#332A14"))
                        binding.tvRecommendationTitle.text = "🟡 ĐỀ XUẤT: NGỪNG GIAO DỊCH"
                        binding.tvRecommendationTitle.setTextColor(Color.parseColor("#FFA726"))
                    }
                }
                binding.tvRecommendationReason.text = sig.reason

                // Sync config fields if user isn't currently editing them
                if (!binding.etSigSymbol.hasFocus()) binding.etSigSymbol.setText(sig.config.symbol)
                val stIdx = timeframes.indexOf(sig.config.superTrendTf)
                if (stIdx >= 0) binding.spinnerStTf.setSelection(stIdx)
                val shIdx = timeframes.indexOf(sig.config.shortTrendTf)
                if (shIdx >= 0) binding.spinnerShortTf.setSelection(shIdx)
            }
        }

        lifecycleScope.launch {
            engine.botStatus.collectLatest { st ->
                binding.switchBotMaster.isChecked = st.botEnabled
                binding.switchBotSchedule.isChecked = st.scheduleEnabled
                binding.switchAutoPauseSideway.isChecked = st.autoPauseOnSideway
                selectedStartTime = st.startTime
                selectedStopTime = st.stopTime
                binding.btnPickStartTime.text = "Giờ BẬT: ${st.startTime}"
                binding.btnPickStopTime.text = "Giờ TẮT: ${st.stopTime}"
                binding.tvBotEffectiveStatus.text = st.statusReason
                binding.tvBotEffectiveStatus.setTextColor(
                    Color.parseColor(if (st.effectiveActive) "#66BB6A" else "#EF5350")
                )

                if (st.botEnabled) {
                    binding.previewPanel.btnToggleBot.text = if (st.effectiveActive) "Bot: BẬT" else "Bot: TẠM DỪNG"
                    binding.previewPanel.btnToggleBot.setBackgroundResource(
                        if (st.effectiveActive) R.drawable.bg_btn_close_buy_plus else R.drawable.bg_btn_close_all
                    )
                } else {
                    binding.previewPanel.btnToggleBot.text = "Bot: TẮT"
                    binding.previewPanel.btnToggleBot.setBackgroundResource(R.drawable.bg_btn_close_sell_plus)
                }
            }
        }
    }

    private fun showTimePicker(currentHhMm: String, onPicked: (String) -> Unit) {
        val parts = currentHhMm.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 8
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        TimePickerDialog(this, { _, hour, minute ->
            onPicked(String.format(Locale.US, "%02d:%02d", hour, minute))
        }, h, m, true).show()
    }

    // --- 6. NEWS TAB ---
    private fun setupNewsTab() {
        newsAdapter = NewsAdapter { item ->
            if (item.url.isNotBlank()) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
                } catch (_: Exception) {
                    Toast.makeText(this, "Không thể mở liên kết tin tức", Toast.LENGTH_SHORT).show()
                }
            }
        }
        binding.rvNews.layoutManager = LinearLayoutManager(this)
        binding.rvNews.adapter = newsAdapter

        binding.btnRefreshNews.setOnClickListener { loadNews(silent = false) }
        binding.chipGroupNewsFilter.setOnCheckedStateChangeListener { _, _ -> applyNewsFilter() }
    }

    private fun loadNews(silent: Boolean) {
        if (!NetworkUtils.isNetworkAvailable(this)) return
        if (!silent) {
            binding.progressNews.visibility = View.VISIBLE
            binding.tvNewsEmpty.visibility = View.GONE
        }
        lifecycleScope.launch {
            val result = newsRepository.fetchImportantNews(
                vpsBridgeUrl = if (engine.mode == EngineMode.MT5_REAL) engine.mt5BridgeUrl else null,
                vpsApiKey = engine.vpsApiKey,
                notifyUpcoming = engine.newsAlertsEnabled
            )
            binding.progressNews.visibility = View.GONE
            result.onSuccess { items ->
                hasLoadedNewsOnce = true
                allNewsItems = items
                val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                binding.tvNewsUpdatedAt.text = "Cập nhật lúc $timeStr • ${items.size} tin"
                updateUpcomingNewsBanner(items)
                applyNewsFilter()
            }.onFailure { err ->
                if (!silent) {
                    Toast.makeText(this@MainActivity, err.message ?: "Lỗi tải tin tức", Toast.LENGTH_SHORT).show()
                }
                if (allNewsItems.isEmpty()) {
                    binding.tvNewsEmpty.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun updateUpcomingNewsBanner(items: List<NewsItem>) {
        val now = System.currentTimeMillis()
        val twoHours = 2 * 60 * 60 * 1000L
        val upcoming = items.firstOrNull {
            it.isCalendarEvent &&
                it.impact == NewsImpact.HIGH &&
                it.timestampMillis in now..(now + twoHours)
        }
        if (upcoming != null) {
            val mins = ((upcoming.timestampMillis - now) / 60000L).coerceAtLeast(1)
            binding.cardUpcomingNewsAlert.visibility = View.VISIBLE
            binding.tvUpcomingNewsText.text =
                "🔥 Tin mạnh (${upcoming.currency}) sau ${mins}p: ${upcoming.title} (${upcoming.timeLabel})"
        } else {
            binding.cardUpcomingNewsAlert.visibility = View.GONE
        }
    }

    private fun applyNewsFilter() {
        val filtered = when (binding.chipGroupNewsFilter.checkedChipId) {
            R.id.chip_high -> allNewsItems.filter { it.impact == NewsImpact.HIGH }
            R.id.chip_calendar -> allNewsItems.filter { it.isCalendarEvent }
            R.id.chip_breaking -> allNewsItems.filter { !it.isCalendarEvent }
            R.id.chip_gold_usd -> allNewsItems.filter { it.currency in listOf("XAU", "USD") }
            else -> allNewsItems
        }
        newsAdapter.submitList(filtered)
        binding.tvNewsEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    // --- 7. SETTINGS & MT5 SYNC TAB ---
    private fun updateServerRequiredState() {
        val needServer = engine.mode == EngineMode.MT5_REAL && !engine.hasConfiguredServer()
        binding.cardServerRequired.visibility = if (needServer) View.VISIBLE else View.GONE
    }

    private fun refreshSettingsInputs() {
        updateServerRequiredState()
        val activeProfile = engine.vpsProfiles.value.firstOrNull { it.id == engine.activeProfileId }
        binding.etVpsProfileName.setText(activeProfile?.name ?: "")
        binding.etVpsUrl.setText(engine.mt5BridgeUrl)
        binding.etVpsApiKey.setText(engine.vpsApiKey)
        binding.etVpsHmacSecret.setText(engine.vpsHmacSecret)
        binding.etPollInterval.setText(engine.pollIntervalMs.toString())

        binding.etDefaultSymbol.setText(engine.defaultSymbol)
        binding.switchCentAccount.isChecked = engine.isCentAccount
        binding.etDefaultTpPips.setText(engine.defaultTpPips.toInt().toString())
        binding.switchDefaultSlBe.isChecked = engine.defaultSlBe
        binding.etDefaultSlPips.setText(engine.defaultSlPips.toInt().toString())
        binding.etMt5Deviation.setText(engine.mt5Deviation.toString())
        binding.etMt5Magic.setText(engine.mt5Magic.toString())
        binding.etMt5Comment.setText(engine.mt5Comment)

        val savedOpacity = engine.overlayOpacity
        binding.sliderOpacity.value = savedOpacity.toFloat()
        binding.tvOpacityLabel.text = "Độ trong suốt nền trắng: $savedOpacity%"
        OrderExecutionEngine.applyPanelBackground(binding.previewPanel.glassCard, savedOpacity)

        binding.switchVibration.isChecked = engine.hapticFeedbackEnabled
        binding.switchVpsAlerts.isChecked = engine.vpsAlertsEnabled
        binding.switchTradeNotifications.isChecked = engine.tradeNotificationsEnabled
        binding.switchNewsAlerts.isChecked = engine.newsAlertsEnabled
        binding.switchSignalAlerts.isChecked = engine.signalAlertsEnabled
        binding.switchBackgroundSync.isChecked = engine.backgroundSyncEnabled

        when (engine.mode) {
            EngineMode.MT5_REAL -> binding.rbModeWebhook.isChecked = true
            EngineMode.SIMULATION -> binding.rbModeSimulation.isChecked = true
        }
        binding.btnResetSimulation.visibility =
            if (engine.mode == EngineMode.SIMULATION) View.VISIBLE else View.GONE
    }

    private fun setupSettingsTab() {
        refreshSettingsInputs()

        lifecycleScope.launch {
            engine.vpsProfiles.collectLatest { profiles ->
                val labels = profiles.map { "${it.name} (${it.url})" }
                val adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, labels).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                suppressProfileSpinner = true
                binding.spinnerVpsProfiles.adapter = adapter
                val idx = profiles.indexOfFirst { it.id == engine.activeProfileId }.coerceAtLeast(0)
                binding.spinnerVpsProfiles.setSelection(idx)
                suppressProfileSpinner = false
            }
        }

        binding.spinnerVpsProfiles.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressProfileSpinner) return
                val profile = engine.vpsProfiles.value.getOrNull(position) ?: return
                if (profile.id != engine.activeProfileId) {
                    engine.selectVpsProfile(profile.id)
                    refreshSettingsInputs()
                    Toast.makeText(this@MainActivity, "Đã chuyển sang ${profile.name}", Toast.LENGTH_SHORT).show()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        binding.btnDeleteVpsProfile.setOnClickListener {
            if (engine.deleteVpsProfile(engine.activeProfileId)) {
                refreshSettingsInputs()
                Toast.makeText(this, "Đã xóa hồ sơ VPS", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Phải giữ ít nhất 1 hồ sơ VPS", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnSaveVpsSettings.setOnClickListener {
            val url = binding.etVpsUrl.text?.toString()?.trim().orEmpty()
            if (url.isBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
                Toast.makeText(this, "Vui lòng nhập URL hợp lệ (http:// hoặc https://)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val name = binding.etVpsProfileName.text?.toString()?.trim().orEmpty()
            val apiKey = binding.etVpsApiKey.text?.toString()?.trim().orEmpty()
            val hmacSecret = binding.etVpsHmacSecret.text?.toString()?.trim().orEmpty()
            engine.pollIntervalMs = binding.etPollInterval.text?.toString()?.toLongOrNull() ?: 1500L

            val existing = engine.vpsProfiles.value.firstOrNull { it.name.equals(name, ignoreCase = true) || it.id == engine.activeProfileId }
            val targetId = if (existing != null && existing.name.equals(name, ignoreCase = true)) existing.id else null
            engine.saveVpsProfile(name, url, apiKey, hmacSecret, profileId = targetId)
            ensureBackgroundSyncRunning()
            Toast.makeText(this, "Đã mã hóa & lưu hồ sơ VPS!", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestVps.setOnClickListener {
            val url = binding.etVpsUrl.text?.toString()?.trim().orEmpty()
            if (url.isNotBlank()) engine.mt5BridgeUrl = url
            engine.vpsApiKey = binding.etVpsApiKey.text?.toString()?.trim().orEmpty()
            engine.vpsHmacSecret = binding.etVpsHmacSecret.text?.toString()?.trim().orEmpty()

            lifecycleScope.launch {
                val (_, msg) = engine.testVpsConnection()
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            }
        }

        binding.btnFetchMt5Config.setOnClickListener {
            lifecycleScope.launch {
                val (ok, msg) = engine.fetchConfigFromMt5()
                if (ok) refreshSettingsInputs()
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            }
        }

        binding.btnSyncTradingParams.setOnClickListener {
            engine.defaultSymbol = binding.etDefaultSymbol.text?.toString()?.trim().orEmpty().ifBlank { "XAUUSDc" }
            engine.isCentAccount = binding.switchCentAccount.isChecked
            engine.defaultTpPips = binding.etDefaultTpPips.text?.toString()?.toDoubleOrNull() ?: 30.0
            engine.defaultSlBe = binding.switchDefaultSlBe.isChecked
            engine.defaultSlPips = binding.etDefaultSlPips.text?.toString()?.toDoubleOrNull() ?: 25.0
            engine.mt5Deviation = binding.etMt5Deviation.text?.toString()?.toIntOrNull() ?: 20
            engine.mt5Magic = binding.etMt5Magic.text?.toString()?.toLongOrNull() ?: 100000L
            engine.mt5Comment = binding.etMt5Comment.text?.toString()?.trim().orEmpty()

            if (engine.mode == EngineMode.MT5_REAL) {
                lifecycleScope.launch {
                    val (_, msg) = engine.syncConfigToMt5()
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(this, "Đã lưu thông số mặc định trong ứng dụng!", Toast.LENGTH_SHORT).show()
            }
        }

        binding.rgEngineMode.setOnCheckedChangeListener { _, checkedId ->
            val newMode = when (checkedId) {
                R.id.rb_mode_webhook -> EngineMode.MT5_REAL
                R.id.rb_mode_simulation -> EngineMode.SIMULATION
                else -> EngineMode.MT5_REAL
            }
            engine.mode = newMode
            updateServerRequiredState()
            binding.btnResetSimulation.visibility =
                if (newMode == EngineMode.SIMULATION) View.VISIBLE else View.GONE
            Toast.makeText(this, "Đã chuyển sang: ${newMode.name}", Toast.LENGTH_SHORT).show()
        }

        binding.sliderOpacity.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                val intVal = value.toInt()
                engine.overlayOpacity = intVal
                binding.tvOpacityLabel.text = "Độ trong suốt nền trắng: $intVal%"
                OrderExecutionEngine.applyPanelBackground(binding.previewPanel.glassCard, intVal)
            }
        }

        binding.switchVibration.setOnCheckedChangeListener { _, isChecked ->
            engine.hapticFeedbackEnabled = isChecked
        }
        binding.switchVpsAlerts.setOnCheckedChangeListener { _, isChecked ->
            engine.vpsAlertsEnabled = isChecked
        }
        binding.switchTradeNotifications.setOnCheckedChangeListener { _, isChecked ->
            engine.tradeNotificationsEnabled = isChecked
        }
        binding.switchNewsAlerts.setOnCheckedChangeListener { _, isChecked ->
            engine.newsAlertsEnabled = isChecked
        }
        binding.switchSignalAlerts.setOnCheckedChangeListener { _, isChecked ->
            engine.signalAlertsEnabled = isChecked
        }
        binding.switchBackgroundSync.setOnCheckedChangeListener { _, isChecked ->
            engine.backgroundSyncEnabled = isChecked
            if (isChecked) {
                ensureBackgroundSyncRunning()
                VpsHealthWorker.schedule(this)
            } else {
                stopService(Intent(this, BackgroundSyncService::class.java))
                VpsHealthWorker.cancel(this)
                engine.isSseStreamActive = false
            }
        }

        binding.btnRetryVps.setOnClickListener {
            engine.refreshStatusNow()
            Toast.makeText(this, "Đang kết nối lại VPS...", Toast.LENGTH_SHORT).show()
        }
    }

    // --- 7. ACCOUNT, ORDERS & VPS STATUS MONITOR ---
    private fun setupOrderMonitor() {
        lifecycleScope.launch {
            engine.vpsState.collectLatest { state ->
                updateServerRequiredState()
                when {
                    engine.mode != EngineMode.MT5_REAL -> {
                        binding.bannerVpsDisconnected.visibility = View.GONE
                        binding.tvHeaderVpsBadge.text = "Chế độ: Mô phỏng"
                        binding.tvHeaderVpsBadge.setTextColor(Color.parseColor("#64B5F6"))
                    }
                    !engine.hasConfiguredServer() -> {
                        binding.bannerVpsDisconnected.visibility = View.GONE
                        binding.tvHeaderVpsBadge.text = "● Chưa thêm Server VPS"
                        binding.tvHeaderVpsBadge.setTextColor(Color.parseColor("#FFA726"))
                    }
                    state == VpsConnectionState.CONNECTED -> {
                        binding.bannerVpsDisconnected.visibility = View.GONE
                        binding.tvHeaderVpsBadge.text = "● MT5 VPS: Đã kết nối"
                        binding.tvHeaderVpsBadge.setTextColor(Color.parseColor("#66BB6A"))
                    }
                    state == VpsConnectionState.CONNECTING -> {
                        binding.bannerVpsDisconnected.visibility = View.GONE
                        binding.tvHeaderVpsBadge.text = "● MT5 VPS: Đang kết nối..."
                        binding.tvHeaderVpsBadge.setTextColor(Color.parseColor("#FFA726"))
                    }
                    else -> {
                        binding.bannerVpsDisconnected.visibility = View.VISIBLE
                        binding.tvVpsErrorDetail.text =
                            engine.lastVpsError.value ?: "Không thể kết nối tới ${engine.mt5BridgeUrl}"
                        binding.tvHeaderVpsBadge.text = "● MT5 VPS: MẤT KẾT NỐI!"
                        binding.tvHeaderVpsBadge.setTextColor(Color.parseColor("#EF5350"))
                    }
                }
            }
        }

        lifecycleScope.launch {
            engine.accountInfo.collectLatest { acc ->
                if (engine.mode == EngineMode.MT5_REAL) {
                    if (acc.isConnected) {
                        binding.tvOrdersBuyStat.text = "MT5: ${acc.server} (#${acc.login})"
                        binding.tvOrdersSellStat.text = "Số dư: ${acc.balance} ${acc.currency}"
                        binding.tvEquityMarginStat.text =
                            "Equity: ${acc.equity}  •  Free Margin: ${acc.freeMargin}  •  Lệnh mở: ${engine.orders.value.size}"
                    } else {
                        binding.tvOrdersBuyStat.text = "MT5: Chưa kết nối"
                        binding.tvOrdersSellStat.text = "VPS: ${engine.mt5BridgeUrl}"
                        binding.tvEquityMarginStat.text = "Đang chờ đồng bộ từ MT5 Bridge..."
                    }
                }
            }
        }

        lifecycleScope.launch {
            engine.orders.collectLatest { list ->
                val buyOrders = list.filter { it.type == OrderType.BUY }
                val sellOrders = list.filter { it.type == OrderType.SELL }

                val buyProfit = buyOrders.sumOf { it.profit }
                val sellProfit = sellOrders.sumOf { it.profit }
                val totalProfit = buyProfit + sellProfit

                val sellLots = sellOrders.sumOf { it.volume }
                val buyLots = buyOrders.sumOf { it.volume }
                binding.previewPanel.tvPanelSellLot.text = String.format("Sell: %.2f lot", sellLots)
                binding.previewPanel.tvPanelBuyLot.text = String.format("Buy: %.2f lot", buyLots)
                binding.previewPanel.tvPanelPnl.text = formatPnL(totalProfit)
                binding.previewPanel.tvPanelPnl.setTextColor(
                    Color.parseColor(if (totalProfit >= 0) "#66BB6A" else "#EF5350")
                )

                if (engine.mode != EngineMode.MT5_REAL) {
                    binding.tvOrdersBuyStat.text = "BUY: ${buyOrders.size} lệnh (${formatPnL(buyProfit)})"
                    binding.tvOrdersSellStat.text = "SELL: ${sellOrders.size} lệnh (${formatPnL(sellProfit)})"
                    binding.tvEquityMarginStat.text = "Tổng lệnh mở: ${list.size} (${engine.mode.name})"
                } else if (engine.accountInfo.value.isConnected) {
                    val acc = engine.accountInfo.value
                    binding.tvEquityMarginStat.text =
                        "Equity: ${acc.equity}  •  Free Margin: ${acc.freeMargin}  •  Lệnh mở: ${list.size}"
                }

                binding.tvPnlSummary.text = formatPnL(totalProfit)
                binding.tvPnlSummary.setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (totalProfit >= 0) R.color.btn_close_buy_plus else R.color.btn_close_sell_plus
                    )
                )
            }
        }

        lifecycleScope.launch {
            engine.events.collectLatest { event ->
                // Only show Toast in Activity when FloatingAssistantService is NOT running (prevents double Toast)
                if (!FloatingAssistantService.isRunning) {
                    currentToast?.cancel()
                    val prefix = if (event.success) "⚡ " else "⚠️ "
                    currentToast = Toast.makeText(this@MainActivity, prefix + event.message, Toast.LENGTH_SHORT)
                    currentToast?.show()
                }
            }
        }
    }

    private fun showInAppModifyDialog(isTp: Boolean) {
        val dialog = Dialog(this)
        val dialogView = layoutInflater.inflate(R.layout.dialog_modify_tp_sl, null)
        dialog.setContentView(dialogView)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        val tvTitle = dialogView.findViewById<TextView>(R.id.tv_dialog_title)
        val tvSub = dialogView.findViewById<TextView>(R.id.tv_dialog_subtitle)
        val rbBuy = dialogView.findViewById<RadioButton>(R.id.rb_scope_buy)
        val rbSell = dialogView.findViewById<RadioButton>(R.id.rb_scope_sell)

        val btnP1 = dialogView.findViewById<Button>(R.id.btn_preset_1)
        val btnP2 = dialogView.findViewById<Button>(R.id.btn_preset_2)
        val btnP3 = dialogView.findViewById<Button>(R.id.btn_preset_3)
        val btnP4 = dialogView.findViewById<Button>(R.id.btn_preset_4)
        val etValue = dialogView.findViewById<EditText>(R.id.et_pips_value)

        val btnClear = dialogView.findViewById<Button>(R.id.btn_dialog_clear)
        val btnCancel = dialogView.findViewById<Button>(R.id.btn_dialog_cancel)
        val btnApply = dialogView.findViewById<Button>(R.id.btn_dialog_apply)

        if (isTp) {
            tvTitle.text = "Sửa Take Profit (TP)"
            tvSub.text = "Chọn khoảng pips hoặc nhập giá trị cần chốt lời"
            btnP1.text = "+10p"
            btnP2.text = "+20p"
            btnP3.text = "+30p"
            btnP4.text = "+50p"
        } else {
            tvTitle.text = "Sửa Stop Loss (SL)"
            tvSub.text = "Dời SL về hòa vốn hoặc chọn khoảng dừng lỗ"
            btnP1.text = "BE (Hòa)"
            btnP2.text = "-15p"
            btnP3.text = "-25p"
            btnP4.text = "-40p"
        }

        btnP1.setOnClickListener { etValue.setText(if (isTp) "10" else "BE") }
        btnP2.setOnClickListener { etValue.setText(if (isTp) "20" else "15") }
        btnP3.setOnClickListener { etValue.setText(if (isTp) "30" else "25") }
        btnP4.setOnClickListener { etValue.setText(if (isTp) "50" else "40") }

        btnCancel.setOnClickListener { dialog.dismiss() }

        btnClear.setOnClickListener {
            val scope = if (rbBuy.isChecked) OrderScope.BUY else if (rbSell.isChecked) OrderScope.SELL else OrderScope.ALL
            if (isTp) {
                engine.executeModifyTp(scope, null, isClear = true)
            } else {
                engine.executeModifySl(scope, null, isBe = false, isClear = true)
            }
            dialog.dismiss()
        }

        btnApply.setOnClickListener {
            val scope = if (rbBuy.isChecked) OrderScope.BUY else if (rbSell.isChecked) OrderScope.SELL else OrderScope.ALL
            val input = etValue.text.toString().trim()
            val isBe = input.equals("BE", ignoreCase = true)
            val pips = input.toDoubleOrNull()

            if (isTp) {
                if (pips != null && pips > 0) {
                    engine.executeModifyTp(scope, pips, isClear = false)
                    dialog.dismiss()
                } else {
                    Toast.makeText(this, "Vui lòng nhập số pips hợp lệ", Toast.LENGTH_SHORT).show()
                }
            } else {
                if (isBe || (pips != null && pips > 0)) {
                    engine.executeModifySl(scope, pips, isBe = isBe, isClear = false)
                    dialog.dismiss()
                } else {
                    Toast.makeText(this, "Vui lòng nhập số pips hoặc chọn 'BE'", Toast.LENGTH_SHORT).show()
                }
            }
        }

        dialog.show()
    }

    private fun formatPnL(amount: Double): String {
        val sign = if (amount >= 0) "+" else "-"
        return String.format("%s$%.2f", sign, Math.abs(amount))
    }
}
