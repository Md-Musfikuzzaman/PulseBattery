package com.nahinzaman.pulsebattery.fps

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.nahinzaman.pulsebattery.MainActivity
import com.nahinzaman.pulsebattery.R
import com.nahinzaman.pulsebattery.data.RootAccessStatus
import com.nahinzaman.pulsebattery.data.ShizukuHardwareBridge
import com.nahinzaman.pulsebattery.data.ShizukuStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

class FloatingFpsOverlayService : Service() {

    companion object {
        const val CHANNEL_ID = "pulse_fps_overlay_channel"
        const val NOTIFICATION_ID = 2509
        const val ACTION_START_OVERLAY = "com.nahinzaman.pulsebattery.action.START_FPS_OVERLAY"
        const val ACTION_STOP_OVERLAY = "com.nahinzaman.pulsebattery.action.STOP_FPS_OVERLAY"
        const val ACTION_START_ANALYZING = "com.nahinzaman.pulsebattery.action.START_ANALYZING"
        const val ACTION_PAUSE_ANALYZING = "com.nahinzaman.pulsebattery.action.PAUSE_ANALYZING"
        const val ACTION_RESUME_ANALYZING = "com.nahinzaman.pulsebattery.action.RESUME_ANALYZING"
        const val ACTION_STOP_ANALYZING = "com.nahinzaman.pulsebattery.action.STOP_ANALYZING"
        const val ACTION_SAVE_ANALYZING = "com.nahinzaman.pulsebattery.action.SAVE_ANALYZING"
        const val EXTRA_RECORD_SESSION = "extra_record_session"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sampleJob: Job? = null

    private lateinit var windowManager: WindowManager
    private lateinit var batteryManager: BatteryManager
    private lateinit var fpsReader: TrueGameFpsReader
    private val systemLoadReader = SystemLoadReader()

    private var overlayRoot: LinearLayout? = null
    private var pillBgDrawable: GradientDrawable? = null
    private var gameFpsTextView: TextView? = null
    private var phoneHzAndTempTextView: TextView? = null
    private var timerLabelView: TextView? = null
    private var expandArrowBtnView: TextView? = null
    private var startResumeBtnView: TextView? = null
    private var pauseBtnView: TextView? = null
    private var stopBtnView: TextView? = null
    private var saveBtnView: TextView? = null
    private var discardBtnView: TextView? = null
    private var closeBtnView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isCompactMiniMode = false
    private var isHudExpanded = false
    private var savedBannerUntilMs = 0L
    private var hasEnteredTargetApp = false
    private var exitedTargetTicks = 0
    private var lastObservedRecSec = -1
    private var lastNotifStateKey: String? = null

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                val st = GameAnalysisStore.state.value
                if (st.isCurrentlyRecording && st.recordingDurationSec >= 3) {
                    GameAnalysisStore.stopRecordingAnalysis(applicationContext)
                    updateRecIndicatorVisibility()
                    refreshNotification()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        GameAnalysisStore.ensureInitialized(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        batteryManager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        fpsReader = TrueGameFpsReader(applicationContext)
        createNotificationChannel()
        runCatching {
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_OVERLAY || !GameAnalysisStore.canDrawOverlays(applicationContext)) {
            GameAnalysisStore.stopFloatingFpsOverlay(applicationContext)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_START_ANALYZING -> {
                GameAnalysisStore.startRecordingAnalysis(applicationContext)
                hasEnteredTargetApp = false
                exitedTargetTicks = 0
                lastObservedRecSec = -1
                updateRecIndicatorVisibility()
                refreshNotification()
                return START_STICKY
            }
            ACTION_PAUSE_ANALYZING -> {
                GameAnalysisStore.pauseRecordingAnalysis(applicationContext)
                updateRecIndicatorVisibility()
                refreshNotification()
                return START_STICKY
            }
            ACTION_RESUME_ANALYZING -> {
                GameAnalysisStore.resumeRecordingAnalysis(applicationContext)
                updateRecIndicatorVisibility()
                refreshNotification()
                return START_STICKY
            }
            ACTION_STOP_ANALYZING -> {
                GameAnalysisStore.stopRecordingKeepUnsaved(applicationContext)
                updateRecIndicatorVisibility()
                refreshNotification()
                return START_STICKY
            }
            ACTION_SAVE_ANALYZING -> {
                val saved = GameAnalysisStore.saveRecordingAnalysis(applicationContext)
                if (saved) {
                    savedBannerUntilMs = android.os.SystemClock.elapsedRealtime() + 2200L
                    Toast.makeText(applicationContext, "Game FPS analysis saved!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(applicationContext, "Record at least 1s before saving", Toast.LENGTH_SHORT).show()
                }
                updateRecIndicatorVisibility()
                refreshNotification()
                return START_STICKY
            }
        }

        if (intent?.getBooleanExtra(EXTRA_RECORD_SESSION, false) == true) {
            hasEnteredTargetApp = false
            exitedTargetTicks = 0
            lastObservedRecSec = -1
        }

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }

        if (overlayRoot == null) {
            attachFloatingHudView()
            fpsReader.start()
        }
        updateRecIndicatorVisibility()
        startSamplingLoop()
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        sampleJob?.cancel()
        fpsReader.stop()
        detachFloatingHudView()
        GameAnalysisStore.finalizeActiveSessionIfAny(applicationContext)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFloatingHudView() {
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        fun makeMicroBtn(
            symbol: String,
            textColorHex: String,
            bgColorHex: String,
            onClick: () -> Unit
        ): TextView {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(7).toFloat()
                setColor(Color.parseColor(bgColorHex))
            }
            return TextView(this).apply {
                text = symbol
                setTextColor(Color.parseColor(textColorHex))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = bg
                setPadding(dp(5), dp(1), dp(5), dp(1))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(3)
                }
                setOnClickListener { onClick() }
            }
        }

        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#CC090D16"))
            setStroke((density * 0.8f).toInt().coerceAtLeast(1), Color.parseColor("#4410B981"))
        }

        // Strictly ONE ultra-compact horizontal row so it never obstructs gameplay or other apps
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg
            setPadding(dp(6), dp(2), dp(5), dp(2))
        }

        val timerTv = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#FB7185"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.MONOSPACE
            paint.isFakeBoldText = true
            setPadding(0, 0, dp(4), 0)
            visibility = View.GONE
        }

        val gameTv = TextView(this).apply {
            text = "--FPS"
            setTextColor(Color.parseColor("#10B981"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.MONOSPACE
            paint.isFakeBoldText = true
        }

        val subTv = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.2f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(4), 0, dp(1), 0)
        }

        val expandArrowBtn = makeMicroBtn("▸", "#38BDF8", "#2438BDF8") {
            isHudExpanded = !isHudExpanded
            if (isHudExpanded) isCompactMiniMode = false
            applyHudScaleState()
            updateRecIndicatorVisibility()
        }

        val startResumeBtn = makeMicroBtn("▶", "#10B981", "#2610B981") {
            val st = GameAnalysisStore.state.value
            if (st.isCurrentlyRecording && st.isRecordingPaused) {
                GameAnalysisStore.resumeRecordingAnalysis(applicationContext)
            } else {
                GameAnalysisStore.startRecordingAnalysis(applicationContext)
                hasEnteredTargetApp = false
                exitedTargetTicks = 0
                lastObservedRecSec = -1
            }
            updateRecIndicatorVisibility()
            refreshNotification()
        }

        val pauseBtn = makeMicroBtn("⏸", "#FBBF24", "#26FBBF24") {
            GameAnalysisStore.pauseRecordingAnalysis(applicationContext)
            updateRecIndicatorVisibility()
            refreshNotification()
        }

        val stopBtn = makeMicroBtn("■", "#FB7185", "#26FB7185") {
            GameAnalysisStore.stopRecordingKeepUnsaved(applicationContext)
            updateRecIndicatorVisibility()
            refreshNotification()
        }

        val saveBtn = makeMicroBtn("✓", "#34D399", "#3010B981") {
            val saved = GameAnalysisStore.saveRecordingAnalysis(applicationContext)
            if (saved) {
                savedBannerUntilMs = android.os.SystemClock.elapsedRealtime() + 2200L
                Toast.makeText(applicationContext, "FPS analysis saved!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(applicationContext, "Record 1s+ first", Toast.LENGTH_SHORT).show()
            }
            updateRecIndicatorVisibility()
            refreshNotification()
        }

        val discardBtn = makeMicroBtn("↺", "#94A3B8", "#2494A3B8") {
            GameAnalysisStore.discardUnsavedSession(applicationContext)
            updateRecIndicatorVisibility()
            refreshNotification()
        }

        val closeTv = TextView(this).apply {
            text = "×"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(4), 0, dp(1), 0)
            setOnClickListener {
                GameAnalysisStore.stopFloatingFpsOverlay(applicationContext)
            }
        }

        root.addView(timerTv)
        root.addView(gameTv)
        root.addView(subTv)
        root.addView(expandArrowBtn)
        root.addView(startResumeBtn)
        root.addView(pauseBtn)
        root.addView(stopBtn)
        root.addView(saveBtn)
        root.addView(discardBtn)
        root.addView(closeTv)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(44)
        }

        // Smooth drag anywhere on screen + short tap toggles ultra-mini / normal single-row HUD
        var initialX = 0
        var initialY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var movedSignificantly = false

        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    movedSignificantly = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (abs(dx) > dp(4) || abs(dy) > dp(4)) {
                        movedSignificantly = true
                    }
                    params.x = (initialX + dx).coerceAtLeast(0)
                    params.y = (initialY + dy).coerceAtLeast(0)
                    runCatching { windowManager.updateViewLayout(root, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!movedSignificantly) {
                        isCompactMiniMode = !isCompactMiniMode
                        subTv.visibility = if (isCompactMiniMode || subTv.text.isEmpty()) View.GONE else View.VISIBLE
                        updateRecIndicatorVisibility()
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(root, params)
            overlayRoot = root
            pillBgDrawable = pillBg
            gameFpsTextView = gameTv
            phoneHzAndTempTextView = subTv
            timerLabelView = timerTv
            expandArrowBtnView = expandArrowBtn
            startResumeBtnView = startResumeBtn
            pauseBtnView = pauseBtn
            stopBtnView = stopBtn
            saveBtnView = saveBtn
            discardBtnView = discardBtn
            closeBtnView = closeTv
            layoutParams = params
            applyHudScaleState()
        }
    }

    private fun applyHudScaleState() {
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val expanded = isHudExpanded

        pillBgDrawable?.cornerRadius = dp(if (expanded) 15 else 12).toFloat()
        overlayRoot?.setPadding(
            dp(if (expanded) 9 else 6),
            dp(if (expanded) 4 else 2),
            dp(if (expanded) 8 else 5),
            dp(if (expanded) 4 else 2)
        )

        timerLabelView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (expanded) 10.8f else 9f)
        gameFpsTextView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (expanded) 12.5f else 10.5f)
        phoneHzAndTempTextView?.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (expanded) 10.8f else 9.2f)
            setPadding(dp(if (expanded) 6 else 4), 0, dp(2), 0)
        }

        val actionBtns = listOfNotNull(
            expandArrowBtnView,
            startResumeBtnView,
            pauseBtnView,
            stopBtnView,
            saveBtnView,
            discardBtnView
        )
        val btnTextSp = if (expanded) 13f else 9.5f
        val btnPadH = dp(if (expanded) 8 else 5)
        val btnPadV = dp(if (expanded) 3 else 1)
        val btnMarginStart = dp(if (expanded) 5 else 3)
        val btnRadius = dp(if (expanded) 9 else 7).toFloat()
        for (btn in actionBtns) {
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, btnTextSp)
            btn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV)
            (btn.background as? GradientDrawable)?.cornerRadius = btnRadius
            (btn.layoutParams as? LinearLayout.LayoutParams)?.marginStart = btnMarginStart
        }

        expandArrowBtnView?.text = if (expanded) "◂" else "▸"

        closeBtnView?.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (expanded) 14f else 11f)
            setPadding(dp(if (expanded) 6 else 4), 0, dp(if (expanded) 2 else 1), 0)
        }

        val root = overlayRoot
        val lp = layoutParams
        if (root != null && lp != null) {
            runCatching { windowManager.updateViewLayout(root, lp) }
        }
    }

    private fun updateRecIndicatorVisibility() {
        val st = GameAnalysisStore.state.value
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        val showSavedFlash = nowElapsed < savedBannerUntilMs

        val mins = st.recordingDurationSec / 60
        val secs = st.recordingDurationSec % 60
        val clockStr = String.format(Locale.US, "%d:%02d", mins, secs)

        expandArrowBtnView?.apply {
            visibility = View.VISIBLE
            text = if (isHudExpanded) "◂" else "▸"
        }

        val showActionIcons = isHudExpanded && !isCompactMiniMode

        when {
            st.isCurrentlyRecording && !st.isRecordingPaused -> {
                timerLabelView?.apply {
                    visibility = View.VISIBLE
                    text = "●$clockStr"
                    setTextColor(Color.parseColor("#FB7185"))
                }
                startResumeBtnView?.visibility = View.GONE
                pauseBtnView?.visibility = if (showActionIcons) View.VISIBLE else View.GONE
                stopBtnView?.visibility = if (showActionIcons) View.VISIBLE else View.GONE
                saveBtnView?.visibility = if (showActionIcons) View.VISIBLE else View.GONE
                discardBtnView?.visibility = View.GONE
            }
            st.isCurrentlyRecording && st.isRecordingPaused -> {
                timerLabelView?.apply {
                    visibility = View.VISIBLE
                    text = "⏸$clockStr"
                    setTextColor(Color.parseColor("#FBBF24"))
                }
                startResumeBtnView?.apply {
                    visibility = if (showActionIcons) View.VISIBLE else View.GONE
                    text = "▶"
                }
                pauseBtnView?.visibility = View.GONE
                stopBtnView?.visibility = if (showActionIcons) View.VISIBLE else View.GONE
                saveBtnView?.visibility = if (showActionIcons) View.VISIBLE else View.GONE
                discardBtnView?.visibility = View.GONE
            }
            st.hasUnsavedSession -> {
                timerLabelView?.apply {
                    visibility = View.VISIBLE
                    text = "◆$clockStr"
                    setTextColor(Color.parseColor("#38BDF8"))
                }
                startResumeBtnView?.apply {
                    visibility = if (showActionIcons) View.VISIBLE else View.GONE
                    text = "▶"
                }
                pauseBtnView?.visibility = View.GONE
                stopBtnView?.visibility = View.GONE
                saveBtnView?.visibility = if (showActionIcons) View.VISIBLE else View.GONE
                discardBtnView?.visibility = if (showActionIcons) View.VISIBLE else View.GONE
            }
            else -> {
                timerLabelView?.apply {
                    if (showSavedFlash) {
                        visibility = View.VISIBLE
                        text = "✓"
                        setTextColor(Color.parseColor("#34D399"))
                    } else {
                        visibility = View.GONE
                    }
                }
                startResumeBtnView?.apply {
                    visibility = if (showActionIcons) View.VISIBLE else View.GONE
                    text = "▶"
                }
                pauseBtnView?.visibility = View.GONE
                stopBtnView?.visibility = View.GONE
                saveBtnView?.visibility = View.GONE
                discardBtnView?.visibility = View.GONE
            }
        }

        val stateKey = "${st.isCurrentlyRecording}_${st.isRecordingPaused}_${st.hasUnsavedSession}"
        if (lastNotifStateKey != stateKey) {
            lastNotifStateKey = stateKey
            refreshNotification()
        }
    }

    private fun detachFloatingHudView() {
        overlayRoot?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        overlayRoot = null
        pillBgDrawable = null
        gameFpsTextView = null
        phoneHzAndTempTextView = null
        timerLabelView = null
        expandArrowBtnView = null
        startResumeBtnView = null
        pauseBtnView = null
        stopBtnView = null
        saveBtnView = null
        discardBtnView = null
        closeBtnView = null
    }

    private fun startSamplingLoop() {
        if (sampleJob?.isActive == true) return
        sampleJob = serviceScope.launch {
            withContext(Dispatchers.IO) {
                fpsReader.enableSurfaceFlingerIfPrivileged()
            }
            while (isActive) {
                val tickStartMs = android.os.SystemClock.elapsedRealtime()
                val hudState = GameAnalysisStore.state.value
                val targetPkg = hudState.selectedAppPackage
                if (hudState.isCurrentlyRecording && hudState.recordingDurationSec < lastObservedRecSec) {
                    hasEnteredTargetApp = false
                    exitedTargetTicks = 0
                }
                lastObservedRecSec = hudState.recordingDurationSec

                val (reading, thermalPowerBat, loadAndFg) = withContext(Dispatchers.IO) {
                    val fps = fpsReader.sampleNextSecond(targetPkg)
                    val tpb = readQuickThermalPowerAndBattery()
                    val load = systemLoadReader.read(
                        context = applicationContext,
                        needCpu = hudState.showCpuInHud,
                        needGpu = hudState.showGpuInHud,
                        needRam = hudState.showRamInHud
                    )
                    val fgPkg = if (hudState.isCurrentlyRecording && !targetPkg.isNullOrBlank()) {
                        detectForegroundPackage()
                    } else null
                    Triple(fps, tpb, load to fgPkg)
                }
                val (tempC, watts, batteryPct) = thermalPowerBat
                val (sysLoad, fgPkg) = loadAndFg

                GameAnalysisStore.onLiveSampleFromService(
                    context = applicationContext,
                    gameFps = reading.gameFps,
                    phoneFps = reading.phoneFps,
                    tempC = tempC,
                    watts = watts,
                    cpuPct = sysLoad.cpuUsagePercent,
                    gpuPct = sysLoad.gpuUsagePercent,
                    ramPct = sysLoad.ramUsagePercent,
                    ramUsedGb = sysLoad.ramUsedGb,
                    ramTotalGb = sysLoad.ramTotalGb,
                    batteryPct = batteryPct,
                    isTrueLayer = reading.isTrueSurfaceFlingerLayer
                )

                // Automatic game-exit detection: stop & save smoothly after 3s outside target app (ignored if manually paused)
                val afterSampleState = GameAnalysisStore.state.value
                if (afterSampleState.isCurrentlyRecording &&
                    !afterSampleState.isRecordingPaused &&
                    !targetPkg.isNullOrBlank() &&
                    fgPkg != null
                ) {
                    if (fgPkg == targetPkg) {
                        hasEnteredTargetApp = true
                        exitedTargetTicks = 0
                    } else if (!isTransientSystemUi(fgPkg)) {
                        if (hasEnteredTargetApp || afterSampleState.recordingDurationSec >= 6) {
                            exitedTargetTicks++
                            if (exitedTargetTicks >= 3) {
                                GameAnalysisStore.stopRecordingAnalysis(applicationContext)
                                hasEnteredTargetApp = false
                                exitedTargetTicks = 0
                                refreshNotification()
                            }
                        }
                    }
                }

                // Color code FPS dynamically (Emerald >= 54, Amber 36..53, Coral < 36)
                val fpsColor = when {
                    reading.gameFps >= 54f -> Color.parseColor("#10B981")
                    reading.gameFps >= 36f -> Color.parseColor("#FBBF24")
                    else -> Color.parseColor("#FB7185")
                }

                gameFpsTextView?.apply {
                    setTextColor(fpsColor)
                    text = String.format(Locale.US, "%.0fFPS", reading.gameFps)
                }

                val latestHud = GameAnalysisStore.state.value
                val details = buildList {
                    if (latestHud.showCpuInHud) {
                        add(sysLoad.cpuUsagePercent?.let { String.format(Locale.US, "C%.0f%%", it) } ?: "C--")
                    }
                    if (latestHud.showGpuInHud) {
                        add(sysLoad.gpuUsagePercent?.let { String.format(Locale.US, "G%.0f%%", it) } ?: "G--")
                    }
                    if (latestHud.showRamInHud) {
                        add(sysLoad.ramUsagePercent?.let { String.format(Locale.US, "R%.0f%%", it) } ?: "R--")
                    }
                    if (latestHud.showTempInHud) {
                        add(String.format(Locale.US, "%.1f°", tempC))
                    }
                    if (latestHud.showBatteryInHud) {
                        add("B$batteryPct%")
                    }
                }.joinToString(" ")

                phoneHzAndTempTextView?.apply {
                    if (isCompactMiniMode || details.isEmpty()) {
                        visibility = View.GONE
                    } else {
                        visibility = View.VISIBLE
                        text = details
                    }
                }
                updateRecIndicatorVisibility()

                val elapsed = android.os.SystemClock.elapsedRealtime() - tickStartMs
                delay((1000L - elapsed).coerceAtLeast(150L))
            }
        }
    }

    private fun readQuickThermalPowerAndBattery(): Triple<Float, Float, Int> {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = (intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100).coerceAtLeast(1)
        val batteryPct = if (level >= 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else 0
        val tempC = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 320) ?: 320) / 10f
        val voltMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 3900) ?: 3900
        val voltV = if (voltMv > 100) voltMv / 1000f else voltMv.toFloat()
        val rawCurr = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val currMa = if (rawCurr == Long.MIN_VALUE || rawCurr == 0L) {
            0f
        } else if (abs(rawCurr) >= 15_000L) {
            abs(rawCurr) / 1000f
        } else {
            abs(rawCurr).toFloat()
        }
        val watts = (voltV * (currMa / 1000f)).coerceIn(0f, 120f)
        return Triple(tempC, watts, batteryPct)
    }

    private fun detectForegroundPackage(): String? {
        if (ShizukuHardwareBridge.getStatus(applicationContext) == ShizukuStatus.READY ||
            ShizukuHardwareBridge.getRootStatus() == RootAccessStatus.GRANTED
        ) {
            val out = ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(
                applicationContext,
                "dumpsys window displays | grep -E 'mCurrentFocus|mFocusedApp' | head -n 4"
            )
            if (!out.isNullOrBlank()) {
                val pkgRegex = Regex("""([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/""")
                for (line in out.lineSequence()) {
                    val m = pkgRegex.find(line)
                    val pkg = m?.groupValues?.getOrNull(1)
                    if (!pkg.isNullOrBlank() && !isTransientSystemUi(pkg)) {
                        return pkg
                    }
                }
            }
        }

        return runCatching {
            val usm = applicationContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return null
            val end = System.currentTimeMillis()
            val start = end - 6_000L
            val events = usm.queryEvents(start, end) ?: return null
            val ev = UsageEvents.Event()
            var latestPkg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                @Suppress("DEPRECATION")
                if (ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    ev.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                ) {
                    latestPkg = ev.packageName
                }
            }
            latestPkg
        }.getOrNull()
    }

    private fun isTransientSystemUi(pkg: String): Boolean {
        return pkg == "com.android.systemui" ||
            pkg.contains("permissioncontroller", ignoreCase = true) ||
            pkg.contains("inputmethod", ignoreCase = true) ||
            pkg == "com.samsung.android.honeyboard"
    }

    private fun refreshNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Floating FPS Meter",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Controls the floating movable on-screen FPS, CPU, GPU & temperature HUD."
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            301,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, FloatingFpsOverlayService::class.java).apply {
            action = ACTION_STOP_OVERLAY
        }
        val stopPending = PendingIntent.getService(
            this,
            302,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun servicePending(actionName: String, reqCode: Int): PendingIntent {
            val i = Intent(this, FloatingFpsOverlayService::class.java).apply { action = actionName }
            return PendingIntent.getService(
                this,
                reqCode,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val state = GameAnalysisStore.state.value
        val targetLabel = state.selectedAppLabel ?: "All Apps"
        val recLabel = when {
            state.isCurrentlyRecording && state.isRecordingPaused -> "Analysis Paused"
            state.isCurrentlyRecording -> "Recording FPS Analysis"
            state.hasUnsavedSession -> "Analysis Stopped (Unsaved)"
            else -> "Live Overlay Only"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_bolt)
            .setContentTitle("Floating FPS Meter Active • $targetLabel")
            .setContentText("$recLabel • Drag pill anywhere on screen")
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)

        when {
            state.isCurrentlyRecording && !state.isRecordingPaused -> {
                builder.addAction(0, "Pause", servicePending(ACTION_PAUSE_ANALYZING, 304))
                builder.addAction(0, "Save", servicePending(ACTION_SAVE_ANALYZING, 305))
            }
            state.isCurrentlyRecording && state.isRecordingPaused -> {
                builder.addAction(0, "Resume", servicePending(ACTION_RESUME_ANALYZING, 306))
                builder.addAction(0, "Save", servicePending(ACTION_SAVE_ANALYZING, 305))
            }
            state.hasUnsavedSession -> {
                builder.addAction(0, "Save", servicePending(ACTION_SAVE_ANALYZING, 305))
                builder.addAction(0, "Start New", servicePending(ACTION_START_ANALYZING, 307))
            }
            else -> {
                builder.addAction(0, "Start Analysis", servicePending(ACTION_START_ANALYZING, 307))
            }
        }
        return builder
            .addAction(0, "Stop Meter", stopPending)
            .build()
    }
}
