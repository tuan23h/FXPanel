package com.forex.assistant

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.app.NotificationCompat
import com.forex.assistant.engine.EngineMode
import com.forex.assistant.engine.OrderExecutionEngine
import com.forex.assistant.engine.VpsConnectionState
import com.forex.assistant.model.OrderScope
import com.forex.assistant.model.OrderType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class FloatingAssistantService : Service() {

    companion object {
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
        var isRunning = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var engine: OrderExecutionEngine
    private val serviceScope = CoroutineScope(Dispatchers.Main + Job())
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var themedContext: Context

    // Views
    private var bubbleView: View? = null
    private var panelView: View? = null
    private var dialogOverlayView: View? = null

    // LayoutParams
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    private var isPanelVisible = false
    private var lastPanelHiddenAtMs = 0L
    private var currentToast: Toast? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        themedContext = ContextThemeWrapper(this, R.style.Theme_ForexAssistant)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        engine = OrderExecutionEngine.getInstance(this)
        isRunning = true

        startForeground(101, createNotification())
        setupBubbleView()
        setupPanelView()
        listenToEngineEvents()
        observeVpsStatus()
        observePanelOrderStats()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun createNotification(): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, notificationIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, FloatingAssistantService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, ForexApp.CHANNEL_ID)
            .setContentTitle("Phím lệnh FX đang hoạt động")
            .setContentText("Bong bóng phím lệnh sẵn sàng (bấm bong bóng để thu/phóng)")
            .setSmallIcon(R.drawable.fx_logo)
            .setContentIntent(pendingIntent)
            .addAction(R.drawable.ic_close, "Tắt dịch vụ", stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun setupBubbleView() {
        val inflater = LayoutInflater.from(themedContext)
        bubbleView = inflater.inflate(R.layout.layout_floating_bubble, null)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 300
        }

        // Messenger-style Drag & Tap-to-Toggle handler for Bubble
        bubbleView?.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isDragging = false

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = bubbleParams.x
                        initialY = bubbleParams.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isDragging = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - initialTouchX
                        val dy = event.rawY - initialTouchY
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                            isDragging = true
                            bubbleParams.x = initialX + dx.toInt()
                            bubbleParams.y = initialY + dy.toInt()
                            try {
                                windowManager.updateViewLayout(bubbleView, bubbleParams)
                            } catch (_: Exception) {}
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!isDragging) {
                            // Avoid instant re-open if ACTION_OUTSIDE just hid the panel on this tap
                            if (isPanelVisible) {
                                hidePanel()
                            } else if (System.currentTimeMillis() - lastPanelHiddenAtMs > 250L) {
                                showPanel()
                            }
                        } else {
                            val screenWidth = resources.displayMetrics.widthPixels
                            bubbleParams.x = if (bubbleParams.x + (bubbleView?.width ?: 0) / 2 < screenWidth / 2) {
                                10
                            } else {
                                screenWidth - (bubbleView?.width ?: 120) - 10
                            }
                            try {
                                windowManager.updateViewLayout(bubbleView, bubbleParams)
                            } catch (_: Exception) {}
                        }
                        return true
                    }
                }
                return false
            }
        })

        try {
            windowManager.addView(bubbleView, bubbleParams)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun setupPanelView() {
        val inflater = LayoutInflater.from(themedContext)
        panelView = inflater.inflate(R.layout.layout_floating_panel, null)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        panelParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            x = 0
            y = 0
        }

        // Tap anywhere outside the panel to minimize it
        panelView?.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                hidePanel()
                true
            } else {
                false
            }
        }

        val glassCard = panelView?.findViewById<LinearLayout>(R.id.glass_card)
        val header = panelView?.findViewById<View>(R.id.header_drag_area)

        glassCard?.let {
            OrderExecutionEngine.applyPanelBackground(it, engine.overlayOpacity)
        }

        // Dragging Panel by header
        header?.setOnTouchListener(object : View.OnTouchListener {
            private var initX = 0
            private var initY = 0
            private var initTouchX = 0f
            private var initTouchY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initX = panelParams.x
                        initY = panelParams.y
                        initTouchX = event.rawX
                        initTouchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - initTouchX
                        val dy = event.rawY - initTouchY
                        panelParams.x = initX + dx.toInt()
                        panelParams.y = initY + dy.toInt()
                        try {
                            windowManager.updateViewLayout(panelView, panelParams)
                        } catch (_: Exception) {}
                        return true
                    }
                }
                return false
            }
        })

        // Bind all 11 action buttons
        bindActionButtons(panelView!!)
    }

    private fun bindActionButtons(view: View) {
        val btnCloseSell = view.findViewById<TextView>(R.id.btn_close_sell)
        val btnCloseSellPlus = view.findViewById<TextView>(R.id.btn_close_sell_plus)
        val btnTpSell = view.findViewById<TextView>(R.id.btn_tp_sell)
        val btnSlSell = view.findViewById<TextView>(R.id.btn_sl_sell)

        val btnCloseAll = view.findViewById<TextView>(R.id.btn_close_all)
        val btnToggleBot = view.findViewById<TextView>(R.id.btn_toggle_bot)
        val btnModifyTp = view.findViewById<TextView>(R.id.btn_modify_tp)
        val btnModifySl = view.findViewById<TextView>(R.id.btn_modify_sl)

        val btnCloseBuy = view.findViewById<TextView>(R.id.btn_close_buy)
        val btnCloseBuyPlus = view.findViewById<TextView>(R.id.btn_close_buy_plus)
        val btnTpBuy = view.findViewById<TextView>(R.id.btn_tp_buy)
        val btnSlBuy = view.findViewById<TextView>(R.id.btn_sl_buy)

        btnCloseSell.setOnClickListener { engine.executeCloseSell() }
        btnCloseSellPlus.setOnClickListener { engine.executeCloseSellPlus() }
        btnTpSell.setOnClickListener { engine.executeQuickTpSell() }
        btnSlSell.setOnClickListener { engine.executeQuickSlSell() }

        btnCloseAll.setOnClickListener { engine.executeCloseAll() }
        btnToggleBot.setOnClickListener { engine.toggleBotAsync() }
        btnModifyTp.setOnClickListener { showModifyDialog(isTp = true) }
        btnModifySl.setOnClickListener { showModifyDialog(isTp = false) }

        btnCloseBuy.setOnClickListener { engine.executeCloseBuy() }
        btnCloseBuyPlus.setOnClickListener { engine.executeCloseBuyPlus() }
        btnTpBuy.setOnClickListener { engine.executeQuickTpBuy() }
        btnSlBuy.setOnClickListener { engine.executeQuickSlBuy() }
    }

    @SuppressLint("InflateParams")
    private fun showModifyDialog(isTp: Boolean) {
        if (dialogOverlayView != null) return

        val inflater = LayoutInflater.from(themedContext)
        val dialogView = inflater.inflate(R.layout.dialog_modify_tp_sl, null)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val dParams = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.9).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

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
            tvSub.text = "Chọn pips hoặc nhập giá trị cần chốt lời"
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

        fun dismissDialog() {
            dialogOverlayView?.let {
                try {
                    windowManager.removeView(it)
                } catch (_: Exception) {}
                dialogOverlayView = null
            }
        }

        btnCancel.setOnClickListener { dismissDialog() }

        btnClear.setOnClickListener {
            val scope = if (rbBuy.isChecked) OrderScope.BUY else if (rbSell.isChecked) OrderScope.SELL else OrderScope.ALL
            if (isTp) {
                engine.executeModifyTp(scope, null, isClear = true)
            } else {
                engine.executeModifySl(scope, null, isBe = false, isClear = true)
            }
            dismissDialog()
        }

        btnApply.setOnClickListener {
            val scope = if (rbBuy.isChecked) OrderScope.BUY else if (rbSell.isChecked) OrderScope.SELL else OrderScope.ALL
            val input = etValue.text.toString().trim()
            val isBe = input.equals("BE", ignoreCase = true)
            val pips = input.toDoubleOrNull()

            if (isTp) {
                if (pips != null && pips > 0) {
                    engine.executeModifyTp(scope, pips, isClear = false)
                    dismissDialog()
                } else {
                    Toast.makeText(this, "Vui lòng nhập số pips hợp lệ", Toast.LENGTH_SHORT).show()
                }
            } else {
                if (isBe || (pips != null && pips > 0)) {
                    engine.executeModifySl(scope, pips, isBe = isBe, isClear = false)
                    dismissDialog()
                } else {
                    Toast.makeText(this, "Vui lòng nhập số pips hoặc chọn 'BE'", Toast.LENGTH_SHORT).show()
                }
            }
        }

        try {
            windowManager.addView(dialogView, dParams)
            dialogOverlayView = dialogView
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun showPanel() {
        if (isPanelVisible) return
        try {
            panelView?.findViewById<LinearLayout>(R.id.glass_card)?.let {
                OrderExecutionEngine.applyPanelBackground(it, engine.overlayOpacity)
            }
            windowManager.addView(panelView, panelParams)
            isPanelVisible = true

            // Keep the bubble ALWAYS visible & on top of the panel (like Messenger Chat Heads)
            bubbleView?.let { bubble ->
                try {
                    windowManager.removeView(bubble)
                    windowManager.addView(bubble, bubbleParams)
                } catch (_: Exception) {}
                bubble.visibility = View.VISIBLE
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun hidePanel() {
        if (!isPanelVisible) return
        try {
            windowManager.removeView(panelView)
            isPanelVisible = false
            lastPanelHiddenAtMs = System.currentTimeMillis()
            bubbleView?.visibility = View.VISIBLE
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun observePanelOrderStats() {
        serviceScope.launch {
            engine.orders.collectLatest { list ->
                val sellOrders = list.filter { it.type == OrderType.SELL }
                val buyOrders = list.filter { it.type == OrderType.BUY }
                val sellLots = sellOrders.sumOf { it.volume }
                val buyLots = buyOrders.sumOf { it.volume }
                val totalPnl = list.sumOf { it.profit }

                val tvSell = panelView?.findViewById<TextView>(R.id.tv_panel_sell_lot)
                val tvBuy = panelView?.findViewById<TextView>(R.id.tv_panel_buy_lot)
                val tvPnl = panelView?.findViewById<TextView>(R.id.tv_panel_pnl)

                tvSell?.text = String.format("Sell: %.2f lot", sellLots)
                tvBuy?.text = String.format("Buy: %.2f lot", buyLots)
                val sign = if (totalPnl >= 0) "+" else "-"
                tvPnl?.text = String.format("%s$%.2f", sign, Math.abs(totalPnl))
                tvPnl?.setTextColor(
                    Color.parseColor(if (totalPnl >= 0) "#66BB6A" else "#EF5350")
                )
            }
        }

        serviceScope.launch {
            engine.botStatus.collectLatest { st ->
                val btnToggleBot = panelView?.findViewById<TextView>(R.id.btn_toggle_bot) ?: return@collectLatest
                if (st.botEnabled) {
                    btnToggleBot.text = if (st.effectiveActive) "Bot: BẬT" else "Bot: TẠM DỪNG"
                    btnToggleBot.setBackgroundResource(
                        if (st.effectiveActive) R.drawable.bg_btn_close_buy_plus else R.drawable.bg_btn_close_all
                    )
                } else {
                    btnToggleBot.text = "Bot: TẮT"
                    btnToggleBot.setBackgroundResource(R.drawable.bg_btn_close_sell_plus)
                }
            }
        }
    }

    private fun observeVpsStatus() {
        serviceScope.launch {
            engine.vpsState.collectLatest { state ->
                val bubbleDot = bubbleView?.findViewById<View>(R.id.bubble_status_dot)
                val panelDot = panelView?.findViewById<View>(R.id.view_vps_dot)
                val statusChip = panelView?.findViewById<TextView>(R.id.tv_status_chip)

                val dotColor = when {
                    engine.mode != EngineMode.MT5_REAL -> Color.parseColor("#2F6DB5")
                    state == VpsConnectionState.CONNECTED -> Color.parseColor("#28A037")
                    state == VpsConnectionState.CONNECTING -> Color.parseColor("#FFA726")
                    else -> Color.parseColor("#E53935")
                }

                val statusText = when {
                    engine.mode == EngineMode.SIMULATION -> "Mô phỏng"
                    !engine.hasConfiguredServer() -> "Chưa cấu hình VPS"
                    state == VpsConnectionState.CONNECTED -> "MT5 VPS: Online"
                    state == VpsConnectionState.CONNECTING -> "MT5 VPS: Đang kết nối..."
                    else -> "⚠️ Mất kết nối VPS!"
                }

                val dotDrawable = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(dotColor)
                    setStroke(2, Color.WHITE)
                }

                bubbleDot?.background = dotDrawable
                panelDot?.background = dotDrawable.constantState?.newDrawable()?.mutate()
                statusChip?.text = statusText
                statusChip?.setTextColor(
                    if (state == VpsConnectionState.DISCONNECTED && engine.mode == EngineMode.MT5_REAL) {
                        Color.parseColor("#C81427")
                    } else {
                        Color.parseColor("#80506070")
                    }
                )
            }
        }
    }

    private fun listenToEngineEvents() {
        serviceScope.launch {
            engine.events.collectLatest { event ->
                mainHandler.post {
                    currentToast?.cancel()
                    val prefix = if (event.success) "⚡ " else "⚠️ "
                    currentToast = Toast.makeText(applicationContext, prefix + event.message, Toast.LENGTH_SHORT)
                    currentToast?.show()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        serviceScope.cancel()
        bubbleView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        if (isPanelVisible) {
            panelView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        }
        dialogOverlayView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
    }
}
