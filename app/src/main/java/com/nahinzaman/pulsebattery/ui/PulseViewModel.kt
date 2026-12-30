package com.nahinzaman.pulsebattery.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nahinzaman.pulsebattery.data.AppColorPalette
import com.nahinzaman.pulsebattery.data.BatterySnapshot
import com.nahinzaman.pulsebattery.data.BatteryTelemetryRepository
import com.nahinzaman.pulsebattery.data.CellConfigMode
import com.nahinzaman.pulsebattery.data.CurrentUnitMode
import com.nahinzaman.pulsebattery.data.ShizukuHardwareBridge
import com.nahinzaman.pulsebattery.data.ShizukuStatus
import com.nahinzaman.pulsebattery.data.ThemeMode
import com.nahinzaman.pulsebattery.data.formatBatteryHealthPercent
import com.nahinzaman.pulsebattery.fps.AnalysisDisplayFormat
import com.nahinzaman.pulsebattery.fps.FpsMeterUiState
import com.nahinzaman.pulsebattery.fps.GameAnalysisStore
import com.nahinzaman.pulsebattery.optimizer.ManagedAppItem
import com.nahinzaman.pulsebattery.optimizer.SmartBatteryOptimizer
import com.nahinzaman.pulsebattery.optimizer.SmartOptimizerState
import com.nahinzaman.pulsebattery.service.ScreenDrainStats
import com.nahinzaman.pulsebattery.service.ScreenDrainStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.util.Locale

class PulseViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = BatteryTelemetryRepository(application)

    val snapshot: StateFlow<BatterySnapshot> = repository.snapshot
    val themeMode: StateFlow<ThemeMode> = repository.themeMode
    val colorPalette: StateFlow<AppColorPalette> = repository.colorPalette
    val currentUnitMode: StateFlow<CurrentUnitMode> = repository.currentUnitMode
    val cellConfigMode: StateFlow<CellConfigMode> = repository.cellConfigMode

    val screenDrainStats: StateFlow<ScreenDrainStats>
        get() = ScreenDrainStore.stats

    val optimizerState: StateFlow<SmartOptimizerState>
        get() = SmartBatteryOptimizer.state

    val fpsState: StateFlow<FpsMeterUiState>
        get() = GameAnalysisStore.state

    private val _manageableApps = MutableStateFlow<List<ManagedAppItem>>(emptyList())
    val manageableApps: StateFlow<List<ManagedAppItem>> = _manageableApps.asStateFlow()

    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

    // Foreground-only elapsed clock tick so Screen-On duration ticks smoothly on screen with ZERO background service polling
    private val _uiClockElapsedMs = MutableStateFlow(SystemClock.elapsedRealtime())
    val uiClockElapsedMs: StateFlow<Long> = _uiClockElapsedMs.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _isScanningBms = MutableStateFlow(false)
    val isScanningBms: StateFlow<Boolean> = _isScanningBms.asStateFlow()

    private var pollingJob: Job? = null

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            triggerDeepBmsScan(showFeedback = true)
        } else {
            repository.refreshLiveTelemetry()
            postBanner("Shizuku permission was declined.")
        }
    }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        repository.refreshLiveTelemetry()
        if (repository.snapshot.value.shizukuStatus == ShizukuStatus.READY) {
            triggerDeepBmsScan(showFeedback = false)
        }
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        repository.refreshLiveTelemetry()
    }

    init {
        ScreenDrainStore.ensureInitialized(application)
        SmartBatteryOptimizer.ensureInitialized(application)
        GameAnalysisStore.ensureInitialized(application)
        runCatching {
            Shizuku.addRequestPermissionResultListener(shizukuPermListener)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
            Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
        }
        triggerDeepBmsScan(showFeedback = false)
    }

    fun startForegroundPolling() {
        repository.registerBatteryReceiver()
        SmartBatteryOptimizer.refreshWriteSettingsCapability(getApplication())
        ScreenDrainStore.refreshBatteryOptimizationState(getApplication())
        ScreenDrainStore.requestFlushIfRunning(getApplication())
        repository.refreshLiveTelemetry()
        // Auto-sync privileged BMS immediately when returning to the app if Shizuku is ready
        if (snapshot.value.shizukuStatus == ShizukuStatus.READY &&
            (!snapshot.value.isCycleExactHardware || !snapshot.value.healthSource.isDirectBmsVerified) &&
            !_isScanningBms.value
        ) {
            triggerDeepBmsScan(showFeedback = false)
        }
        if (pollingJob?.isActive == true) return
        pollingJob = viewModelScope.launch {
            while (isActive) {
                repository.refreshLiveTelemetry()
                _uiClockElapsedMs.value = SystemClock.elapsedRealtime()
                // Battery-friendly 1000ms foreground cadence; stops completely in onPause()
                delay(1000L)
            }
        }
    }

    fun stopForegroundPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    fun setThemeMode(mode: ThemeMode) = repository.setThemeMode(mode)

    fun setColorPalette(palette: AppColorPalette) = repository.setColorPalette(palette)

    fun setCurrentUnitMode(mode: CurrentUnitMode) = repository.setCurrentUnitMode(mode)

    fun setCellConfigMode(mode: CellConfigMode) = repository.setCellConfigMode(mode)

    fun setChargerInspectorEnabled(enabled: Boolean) = repository.setChargerInspectorEnabled(enabled)

    fun getCustomDesignCapacityMah(): Int? = repository.getCustomDesignCapacityMah()

    fun setCustomDesignCapacityMah(mah: Int?) {
        repository.setCustomDesignCapacityMah(mah)
        postBanner(if (mah == null) "Reset to factory rated capacity." else "Rated capacity set to $mah mAh.")
    }

    // Smart Battery Optimizer actions
    fun setSmartOptimizerEnabled(enable: Boolean) {
        SmartBatteryOptimizer.setOptimizerEnabled(getApplication(), enable)
        postBanner(
            if (enable) "Smart Battery Optimizer enabled • WhatsApp, Messenger & Phone remain untouched."
            else "Smart Battery Optimizer turned off • Original app states restored."
        )
    }

    fun setCpuPowerSaverEnabled(enable: Boolean) {
        SmartBatteryOptimizer.setCpuPowerSaverEnabled(getApplication(), enable)
        postBanner(
            if (enable) "Safe CPU Power Limiter applying OS Light Performance mode..."
            else "Safe CPU Power Limiter turned off • Standard clocks restored."
        )
    }

    fun refreshInstalledAppsList() {
        if (_isLoadingApps.value) return
        viewModelScope.launch {
            _isLoadingApps.value = true
            _manageableApps.value = SmartBatteryOptimizer.loadManageableApps(getApplication())
            _isLoadingApps.value = false
        }
    }

    fun toggleAppProtection(packageName: String, protect: Boolean) {
        SmartBatteryOptimizer.toggleAppProtection(getApplication(), packageName, protect)
        _manageableApps.value = _manageableApps.value.map { item ->
            if (item.packageName == packageName) item.copy(isProtectedEssential = protect) else item
        }
    }

    fun resetAppProtectionDefaults() {
        SmartBatteryOptimizer.resetAppProtectionDefaults(getApplication())
        viewModelScope.launch {
            _manageableApps.value = SmartBatteryOptimizer.loadManageableApps(getApplication())
            postBanner("Reset to default protected calling & messaging apps.")
        }
    }

    // Game FPS Meter & Gameplay Analysis actions
    fun selectFpsTargetApp(packageName: String?, label: String?) {
        GameAnalysisStore.setSelectedApp(getApplication(), packageName, label)
    }

    fun setFpsRecordAnalysisEnabled(enabled: Boolean) {
        GameAnalysisStore.setRecordAnalysisEnabled(getApplication(), enabled)
    }

    fun setFpsShowCpuInHud(show: Boolean) {
        GameAnalysisStore.setShowCpuInHud(getApplication(), show)
    }

    fun setFpsShowGpuInHud(show: Boolean) {
        GameAnalysisStore.setShowGpuInHud(getApplication(), show)
    }

    fun setFpsShowTempInHud(show: Boolean) {
        GameAnalysisStore.setShowTempInHud(getApplication(), show)
    }

    fun setFpsShowRamInHud(show: Boolean) {
        GameAnalysisStore.setShowRamInHud(getApplication(), show)
    }

    fun setFpsShowBatteryInHud(show: Boolean) {
        GameAnalysisStore.setShowBatteryInHud(getApplication(), show)
    }

    fun startFpsAnalyzing() {
        GameAnalysisStore.startRecordingAnalysis(getApplication())
        postBanner("FPS game analysis recording started.")
    }

    fun pauseFpsAnalyzing() {
        if (GameAnalysisStore.pauseRecordingAnalysis(getApplication())) {
            postBanner("FPS analysis paused.")
        }
    }

    fun resumeFpsAnalyzing() {
        if (GameAnalysisStore.resumeRecordingAnalysis(getApplication())) {
            postBanner("FPS analysis resumed.")
        }
    }

    fun stopFpsAnalyzingKeepUnsaved() {
        if (GameAnalysisStore.stopRecordingKeepUnsaved(getApplication())) {
            postBanner("FPS analysis stopped — tap Save to keep report.")
        }
    }

    fun saveFpsAnalysis() {
        val saved = GameAnalysisStore.saveRecordingAnalysis(getApplication())
        postBanner(
            if (saved) "FPS analysis report saved."
            else "Record at least 1 second before saving."
        )
    }

    fun discardUnsavedFpsAnalysis() {
        GameAnalysisStore.discardUnsavedSession(getApplication())
        postBanner("Unsaved FPS analysis discarded.")
    }

    fun stopFpsAnalyzing() {
        val stopped = GameAnalysisStore.stopRecordingAnalysis(getApplication())
        if (stopped) {
            postBanner("FPS analysis stopped & saved.")
        }
    }

    fun onAppReturnedToForeground() {
        val st = fpsState.value
        if (st.isCurrentlyRecording && st.selectedAppPackage != null && st.recordingDurationSec >= 3) {
            val stopped = GameAnalysisStore.stopRecordingAnalysis(getApplication())
            if (stopped) {
                postBanner("Exited ${st.selectedAppLabel ?: "app"} — FPS analysis stopped & saved.")
            }
        }
    }

    fun setFpsDisplayFormat(format: AnalysisDisplayFormat) {
        GameAnalysisStore.setDisplayFormat(getApplication(), format)
    }

    fun startFpsOverlay(recordIfOptionEnabled: Boolean): Boolean {
        return GameAnalysisStore.startFloatingFpsOverlay(getApplication(), recordIfOptionEnabled)
    }

    fun stopFpsOverlay() {
        GameAnalysisStore.stopFloatingFpsOverlay(getApplication())
    }

    fun clearSavedFpsReport() {
        GameAnalysisStore.clearSavedReport(getApplication())
        postBanner("Gameplay FPS analysis report cleared.")
    }

    fun launchSelectedGameWithFpsMeter(context: Context): Boolean {
        val appCtx = getApplication<Application>()
        if (!GameAnalysisStore.canDrawOverlays(appCtx)) return false

        val pkg = fpsState.value.selectedAppPackage
        if (pkg.isNullOrBlank()) {
            GameAnalysisStore.startFloatingFpsOverlay(appCtx, startRecordingIfEnabled = true)
            postBanner("Floating FPS Meter started. Select a game to launch directly next time.")
            return true
        }

        val launchIntent = appCtx.packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchIntent == null) {
            postBanner("Could not open ${fpsState.value.selectedAppLabel ?: pkg}.")
            return true
        }

        GameAnalysisStore.startFloatingFpsOverlay(appCtx, startRecordingIfEnabled = true)
        runCatching { context.startActivity(launchIntent) }
        return true
    }

    fun requestShizukuOrScan() {
        val status = ShizukuHardwareBridge.getStatus(getApplication())
        repository.refreshLiveTelemetry()
        when (status) {
            ShizukuStatus.READY -> triggerDeepBmsScan(showFeedback = true)
            ShizukuStatus.PERMISSION_REQUIRED -> {
                runCatching {
                    Shizuku.requestPermission(1001)
                }.onFailure {
                    postBanner("Could not request Shizuku permission: ${it.message}")
                }
            }
            ShizukuStatus.NOT_RUNNING -> {
                postBanner("Shizuku is installed but not running. Start Shizuku via Wireless Debugging (no PC needed).")
            }
            ShizukuStatus.NOT_INSTALLED -> {
                postBanner("Install Shizuku from Play Store for wireless on-device BMS & SurfaceFlinger FPS.")
            }
        }
    }

    fun requestRootAndScan() {
        viewModelScope.launch {
            _isScanningBms.value = true
            val granted = repository.requestRootAndScan()
            _isScanningBms.value = false
            val snap = snapshot.value
            val h = formatBatteryHealthPercent(snap.healthPercent)
            val c = formatCycleText(snap.cycleCount)
            if (granted) {
                postBanner("Root BMS synced! Health: $h • Cycles: $c")
            } else {
                postBanner("Root (su) permission not available or declined on this device.")
            }
        }
    }

    fun triggerDeepBmsScan(showFeedback: Boolean) {
        viewModelScope.launch {
            _isScanningBms.value = true
            repository.runDeepHardwareScan()
            _isScanningBms.value = false
            if (showFeedback) {
                val snap = snapshot.value
                val h = formatBatteryHealthPercent(snap.healthPercent)
                val c = formatCycleText(snap.cycleCount)
                if (snap.healthSource.isDirectBmsVerified || snap.isCycleExactHardware) {
                    postBanner("Battery Health: $h (${snap.healthSource.label}) • Cycles: $c")
                } else {
                    postBanner("Live Health: $h • Cycles: $c (Connect Wireless Shizuku for direct BMS registers)")
                }
            }
        }
    }

    fun importSysDumpLog(uri: Uri) {
        viewModelScope.launch {
            _isScanningBms.value = true
            val result = repository.importSamsungSysDumpOrBugreport(uri)
            _isScanningBms.value = false
            result.onSuccess { parsed ->
                val h = parsed.healthPercent?.let { formatBatteryHealthPercent(it) } ?: "—"
                val c = parsed.cycleCount?.let { formatCycleText(it) } ?: "—"
                postBanner("Verified BMS log imported! Health: $h • Cycles: $c")
            }.onFailure { err ->
                postBanner(err.message ?: "Could not parse BMS data from selected file.")
            }
        }
    }

    fun setScreenDrainMonitorEnabled(enable: Boolean): Boolean {
        val ok = ScreenDrainStore.setMonitorEnabled(getApplication(), enable)
        if (!ok && enable) {
            postBanner("Notification permission is required to run Screen & Drain Monitor.")
        }
        return ok
    }

    fun resetScreenDrainSession() {
        ScreenDrainStore.resetSession(getApplication())
        postBanner("Screen On/Off & battery drain session reset.")
    }

    fun postBanner(msg: String) {
        _statusBanner.value = msg
    }

    fun dismissBanner() {
        _statusBanner.value = null
    }

    private fun formatCycleText(cycles: Float): String {
        return if (cycles % 1f == 0f) {
            cycles.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", cycles)
        }
    }

    override fun onCleared() {
        stopForegroundPolling()
        repository.unregisterBatteryReceiver()
        runCatching {
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
            Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
            Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
        }
        super.onCleared()
    }
}
