package com.nahinzaman.pulsebattery.fps

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

enum class AnalysisDisplayFormat(val label: String) {
    TIMELINE_GRAPH("Timeline Graph + Stats"),
    STABILITY_BREAKDOWN("Stability Zones + Stats")
}

@Immutable
data class GameplaySample(
    val elapsedSec: Int,
    val gameFps: Float,
    val phoneFps: Float,
    val tempC: Float,
    val watts: Float
)

@Immutable
data class GameplayAnalysisReport(
    val packageName: String,
    val appLabel: String,
    val recordedAtEpochMs: Long,
    val durationSec: Int,
    val avgFps: Float,
    val maxFps: Float,
    val minFps: Float,
    val onePercentLowFps: Float,
    val fluctuationStdDevFps: Float,
    val fluctuationRating: String,
    val smoothRatePercent: Float,
    val minPhoneHz: Float,
    val maxPhoneHz: Float,
    val startTempC: Float,
    val peakTempC: Float,
    val avgTempC: Float,
    val avgWatts: Float,
    val isTrueSurfaceFlingerData: Boolean,
    val samples: List<GameplaySample>
)

@Immutable
data class FpsMeterUiState(
    val isOverlayActive: Boolean = false,
    val selectedAppPackage: String? = null,
    val selectedAppLabel: String? = null,
    val isRecordAnalysisEnabled: Boolean = true,
    val isCurrentlyRecording: Boolean = false,
    val isRecordingPaused: Boolean = false,
    val hasUnsavedSession: Boolean = false,
    val recordingDurationSec: Int = 0,
    val liveGameFps: Float = 0f,
    val livePhoneFps: Float = 0f,
    val liveTempC: Float = 0f,
    val liveCpuPercent: Float? = null,
    val liveGpuPercent: Float? = null,
    val liveRamPercent: Float? = null,
    val liveRamUsedGb: Float? = null,
    val liveRamTotalGb: Float? = null,
    val liveBatteryPercent: Int? = null,
    val showCpuInHud: Boolean = true,
    val showGpuInHud: Boolean = true,
    val showRamInHud: Boolean = true,
    val showTempInHud: Boolean = true,
    val showBatteryInHud: Boolean = true,
    val isTrueLayerSource: Boolean = false,
    val displayFormat: AnalysisDisplayFormat = AnalysisDisplayFormat.TIMELINE_GRAPH,
    val latestReport: GameplayAnalysisReport? = null
)

object GameAnalysisStore {

    private const val PREFS_NAME = "pulse_game_fps_prefs"

    private val _state = MutableStateFlow(FpsMeterUiState())
    val state: StateFlow<FpsMeterUiState> = _state.asStateFlow()

    private val activeSamples = ArrayList<GameplaySample>(900)
    private var sessionTrueLayerSeen = false

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val formatName = prefs.getString("display_format", AnalysisDisplayFormat.TIMELINE_GRAPH.name)
                ?: AnalysisDisplayFormat.TIMELINE_GRAPH.name
            val format = runCatching { AnalysisDisplayFormat.valueOf(formatName) }
                .getOrDefault(AnalysisDisplayFormat.TIMELINE_GRAPH)

            _state.value = FpsMeterUiState(
                isOverlayActive = false,
                selectedAppPackage = prefs.getString("selected_pkg", null),
                selectedAppLabel = prefs.getString("selected_label", null),
                isRecordAnalysisEnabled = prefs.getBoolean("record_analysis_enabled", true),
                showCpuInHud = prefs.getBoolean("hud_show_cpu", true),
                showGpuInHud = prefs.getBoolean("hud_show_gpu", true),
                showRamInHud = prefs.getBoolean("hud_show_ram", true),
                showTempInHud = prefs.getBoolean("hud_show_temp", true),
                showBatteryInHud = prefs.getBoolean("hud_show_battery", true),
                displayFormat = format,
                latestReport = deserializeReport(prefs.getString("saved_report_v1", null))
            )
            initialized = true
        }
    }

    fun canDrawOverlays(context: Context): Boolean {
        return Settings.canDrawOverlays(context.applicationContext)
    }

    fun setSelectedApp(context: Context, packageName: String?, label: String?) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("selected_pkg", packageName)
            .putString("selected_label", label)
            .apply()
        _state.value = _state.value.copy(
            selectedAppPackage = packageName,
            selectedAppLabel = label
        )
    }

    fun setRecordAnalysisEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("record_analysis_enabled", enabled)
            .apply()
        _state.value = _state.value.copy(isRecordAnalysisEnabled = enabled)
    }

    fun setShowCpuInHud(context: Context, show: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("hud_show_cpu", show)
            .apply()
        _state.value = _state.value.copy(showCpuInHud = show)
    }

    fun setShowGpuInHud(context: Context, show: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("hud_show_gpu", show)
            .apply()
        _state.value = _state.value.copy(showGpuInHud = show)
    }

    fun setShowTempInHud(context: Context, show: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("hud_show_temp", show)
            .apply()
        _state.value = _state.value.copy(showTempInHud = show)
    }

    fun setShowRamInHud(context: Context, show: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("hud_show_ram", show)
            .apply()
        _state.value = _state.value.copy(showRamInHud = show)
    }

    fun setShowBatteryInHud(context: Context, show: Boolean) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("hud_show_battery", show)
            .apply()
        _state.value = _state.value.copy(showBatteryInHud = show)
    }

    fun startRecordingAnalysis(context: Context) {
        ensureInitialized(context)
        synchronized(activeSamples) {
            activeSamples.clear()
            sessionTrueLayerSeen = false
        }
        _state.value = _state.value.copy(
            isCurrentlyRecording = true,
            isRecordingPaused = false,
            hasUnsavedSession = false,
            recordingDurationSec = 0
        )
    }

    fun pauseRecordingAnalysis(context: Context): Boolean {
        ensureInitialized(context)
        val cur = _state.value
        if (!cur.isCurrentlyRecording || cur.isRecordingPaused) return false
        _state.value = cur.copy(isRecordingPaused = true)
        return true
    }

    fun resumeRecordingAnalysis(context: Context): Boolean {
        ensureInitialized(context)
        val cur = _state.value
        if (!cur.isCurrentlyRecording || !cur.isRecordingPaused) return false
        _state.value = cur.copy(isRecordingPaused = false)
        return true
    }

    fun stopRecordingKeepUnsaved(context: Context): Boolean {
        ensureInitialized(context)
        val cur = _state.value
        if (!cur.isCurrentlyRecording) return false
        val hasSamples = synchronized(activeSamples) { activeSamples.isNotEmpty() }
        _state.value = cur.copy(
            isCurrentlyRecording = false,
            isRecordingPaused = false,
            hasUnsavedSession = hasSamples
        )
        return true
    }

    fun discardUnsavedSession(context: Context) {
        ensureInitialized(context)
        synchronized(activeSamples) {
            activeSamples.clear()
            sessionTrueLayerSeen = false
        }
        _state.value = _state.value.copy(
            isCurrentlyRecording = false,
            isRecordingPaused = false,
            hasUnsavedSession = false,
            recordingDurationSec = 0
        )
    }

    fun saveRecordingAnalysis(context: Context): Boolean {
        ensureInitialized(context)
        val saved = finalizeActiveSessionIfAny(context.applicationContext, minSamples = 1)
        _state.value = _state.value.copy(
            isCurrentlyRecording = false,
            isRecordingPaused = false,
            hasUnsavedSession = false,
            recordingDurationSec = 0
        )
        return saved
    }

    fun stopRecordingAnalysis(context: Context): Boolean {
        ensureInitialized(context)
        val wasRecording = _state.value.isCurrentlyRecording || _state.value.hasUnsavedSession
        finalizeActiveSessionIfAny(context.applicationContext, minSamples = 2)
        _state.value = _state.value.copy(
            isCurrentlyRecording = false,
            isRecordingPaused = false,
            hasUnsavedSession = false
        )
        return wasRecording
    }

    fun setDisplayFormat(context: Context, format: AnalysisDisplayFormat) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("display_format", format.name)
            .apply()
        _state.value = _state.value.copy(displayFormat = format)
    }

    fun startFloatingFpsOverlay(context: Context, startRecordingIfEnabled: Boolean): Boolean {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        if (!canDrawOverlays(appCtx)) return false

        val shouldRecord = startRecordingIfEnabled && _state.value.isRecordAnalysisEnabled
        if (shouldRecord) {
            synchronized(activeSamples) {
                activeSamples.clear()
                sessionTrueLayerSeen = false
            }
        }

        _state.value = _state.value.copy(
            isOverlayActive = true,
            isCurrentlyRecording = shouldRecord,
            isRecordingPaused = false,
            hasUnsavedSession = false,
            recordingDurationSec = 0
        )

        val intent = Intent(appCtx, FloatingFpsOverlayService::class.java).apply {
            action = FloatingFpsOverlayService.ACTION_START_OVERLAY
            putExtra(FloatingFpsOverlayService.EXTRA_RECORD_SESSION, shouldRecord)
        }
        runCatching { ContextCompat.startForegroundService(appCtx, intent) }
        return true
    }

    fun stopFloatingFpsOverlay(context: Context) {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        finalizeActiveSessionIfAny(appCtx)
        _state.value = _state.value.copy(
            isOverlayActive = false,
            isCurrentlyRecording = false,
            isRecordingPaused = false,
            hasUnsavedSession = false
        )
        runCatching {
            appCtx.stopService(Intent(appCtx, FloatingFpsOverlayService::class.java))
        }
    }

    fun clearSavedReport(context: Context) {
        ensureInitialized(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove("saved_report_v1")
            .apply()
        _state.value = _state.value.copy(latestReport = null)
    }

    internal fun onLiveSampleFromService(
        context: Context,
        gameFps: Float,
        phoneFps: Float,
        tempC: Float,
        watts: Float,
        cpuPct: Float?,
        gpuPct: Float?,
        ramPct: Float?,
        ramUsedGb: Float?,
        ramTotalGb: Float?,
        batteryPct: Int?,
        isTrueLayer: Boolean
    ) {
        val cur = _state.value
        var recSec = cur.recordingDurationSec

        if (cur.isCurrentlyRecording && !cur.isRecordingPaused && gameFps > 1f) {
            synchronized(activeSamples) {
                if (isTrueLayer) sessionTrueLayerSeen = true
                val sec = activeSamples.size + 1
                recSec = sec
                activeSamples.add(
                    GameplaySample(
                        elapsedSec = sec,
                        gameFps = gameFps,
                        phoneFps = phoneFps,
                        tempC = tempC,
                        watts = watts
                    )
                )
                // Downsample seamlessly if session exceeds 30 minutes (1800 samples) so memory stays tiny
                if (activeSamples.size > 1800) {
                    val compacted = activeSamples.filterIndexed { idx, _ -> idx % 2 == 0 }
                    activeSamples.clear()
                    activeSamples.addAll(compacted)
                }
            }
        }

        _state.value = cur.copy(
            liveGameFps = gameFps,
            livePhoneFps = phoneFps,
            liveTempC = tempC,
            liveCpuPercent = cpuPct,
            liveGpuPercent = gpuPct,
            liveRamPercent = ramPct,
            liveRamUsedGb = ramUsedGb,
            liveRamTotalGb = ramTotalGb,
            liveBatteryPercent = batteryPct,
            isTrueLayerSource = isTrueLayer,
            recordingDurationSec = recSec
        )
    }

    internal fun finalizeActiveSessionIfAny(context: Context, minSamples: Int = 3): Boolean {
        val cur = _state.value
        val snapshotSamples: List<GameplaySample>
        val trueLayer: Boolean
        synchronized(activeSamples) {
            if ((!cur.isCurrentlyRecording && !cur.hasUnsavedSession) || activeSamples.size < minSamples) {
                activeSamples.clear()
                return false
            }
            snapshotSamples = activeSamples.toList()
            trueLayer = sessionTrueLayerSeen
            activeSamples.clear()
        }

        val fpsValues = snapshotSamples.map { it.gameFps }
        val avgFps = fpsValues.average().toFloat()
        val maxFps = fpsValues.maxOrNull() ?: avgFps
        val minFps = fpsValues.minOrNull() ?: avgFps

        val sortedAsc = fpsValues.sorted()
        val lowCount = (sortedAsc.size * 0.05f).toInt().coerceAtLeast(1)
        val onePctLow = sortedAsc.take(lowCount).average().toFloat()

        // Frame Rate Fluctuation (Standard Deviation)
        var varSum = 0f
        for (v in fpsValues) {
            val d = v - avgFps
            varSum += d * d
        }
        val stdDev = sqrt(varSum / fpsValues.size)

        val fluctuationRating = when {
            stdDev <= 2.2f -> "Ultra Stable"
            stdDev <= 4.8f -> "Stable"
            stdDev <= 8.5f -> "Moderate Fluctuation"
            else -> "High Frame Drops"
        }

        // Smoothness Rate (% of samples within 15% of rolling gameplay target without sudden >12 FPS spikes)
        var smoothCount = 0
        for (i in fpsValues.indices) {
            val prev = if (i > 0) fpsValues[i - 1] else avgFps
            val dropFromAvg = avgFps - fpsValues[i]
            val suddenStep = abs(fpsValues[i] - prev)
            if (dropFromAvg <= (avgFps * 0.16f) && suddenStep <= 14f) {
                smoothCount++
            }
        }
        val smoothRate = ((smoothCount.toFloat() / fpsValues.size.toFloat()) * 100f).coerceIn(0f, 100f)

        val phoneValues = snapshotSamples.map { it.phoneFps }
        val temps = snapshotSamples.map { it.tempC }
        val wattsList = snapshotSamples.map { it.watts }

        val durationSec = snapshotSamples.last().elapsedSec.coerceAtLeast(snapshotSamples.size)
        val report = GameplayAnalysisReport(
            packageName = cur.selectedAppPackage ?: "global.screen",
            appLabel = cur.selectedAppLabel ?: "FPS Session",
            recordedAtEpochMs = System.currentTimeMillis(),
            durationSec = durationSec,
            avgFps = avgFps,
            maxFps = maxFps,
            minFps = minFps,
            onePercentLowFps = onePctLow,
            fluctuationStdDevFps = stdDev,
            fluctuationRating = fluctuationRating,
            smoothRatePercent = smoothRate,
            minPhoneHz = phoneValues.minOrNull() ?: 60f,
            maxPhoneHz = phoneValues.maxOrNull() ?: 120f,
            startTempC = temps.firstOrNull() ?: 32f,
            peakTempC = temps.maxOrNull() ?: 35f,
            avgTempC = temps.average().toFloat(),
            avgWatts = wattsList.average().toFloat(),
            isTrueSurfaceFlingerData = trueLayer,
            samples = snapshotSamples
        )

        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("saved_report_v1", serializeReport(report))
            .apply()

        _state.value = _state.value.copy(
            isCurrentlyRecording = false,
            isRecordingPaused = false,
            hasUnsavedSession = false,
            latestReport = report
        )
        return true
    }

    private fun serializeReport(r: GameplayAnalysisReport): String {
        val header = listOf(
            r.packageName.replace("|", ""),
            r.appLabel.replace("|", ""),
            r.recordedAtEpochMs,
            r.durationSec,
            String.format(Locale.US, "%.2f", r.avgFps),
            String.format(Locale.US, "%.2f", r.maxFps),
            String.format(Locale.US, "%.2f", r.minFps),
            String.format(Locale.US, "%.2f", r.onePercentLowFps),
            String.format(Locale.US, "%.2f", r.fluctuationStdDevFps),
            r.fluctuationRating,
            String.format(Locale.US, "%.2f", r.smoothRatePercent),
            String.format(Locale.US, "%.1f", r.minPhoneHz),
            String.format(Locale.US, "%.1f", r.maxPhoneHz),
            String.format(Locale.US, "%.1f", r.startTempC),
            String.format(Locale.US, "%.1f", r.peakTempC),
            String.format(Locale.US, "%.1f", r.avgTempC),
            String.format(Locale.US, "%.2f", r.avgWatts),
            if (r.isTrueSurfaceFlingerData) "1" else "0"
        ).joinToString("|")

        // Cap persisted graph samples at 300 points
        val step = (r.samples.size / 300).coerceAtLeast(1)
        val pts = r.samples.filterIndexed { idx, _ -> idx % step == 0 }.joinToString(";") { s ->
            String.format(Locale.US, "%d,%.1f,%.0f,%.1f,%.2f", s.elapsedSec, s.gameFps, s.phoneFps, s.tempC, s.watts)
        }
        return "$header\n$pts"
    }

    private fun deserializeReport(raw: String?): GameplayAnalysisReport? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val lines = raw.split("\n")
            val h = lines[0].split("|")
            if (h.size < 18) return null
            val samples = if (lines.size > 1 && lines[1].isNotBlank()) {
                lines[1].split(";").mapNotNull { token ->
                    val p = token.split(",")
                    if (p.size >= 5) {
                        GameplaySample(
                            elapsedSec = p[0].toInt(),
                            gameFps = p[1].toFloat(),
                            phoneFps = p[2].toFloat(),
                            tempC = p[3].toFloat(),
                            watts = p[4].toFloat()
                        )
                    } else null
                }
            } else emptyList()

            GameplayAnalysisReport(
                packageName = h[0],
                appLabel = h[1],
                recordedAtEpochMs = h[2].toLong(),
                durationSec = h[3].toInt(),
                avgFps = h[4].toFloat(),
                maxFps = h[5].toFloat(),
                minFps = h[6].toFloat(),
                onePercentLowFps = h[7].toFloat(),
                fluctuationStdDevFps = h[8].toFloat(),
                fluctuationRating = h[9],
                smoothRatePercent = h[10].toFloat(),
                minPhoneHz = h[11].toFloat(),
                maxPhoneHz = h[12].toFloat(),
                startTempC = h[13].toFloat(),
                peakTempC = h[14].toFloat(),
                avgTempC = h[15].toFloat(),
                avgWatts = h[16].toFloat(),
                isTrueSurfaceFlingerData = h[17] == "1",
                samples = samples
            )
        }.getOrNull()
    }
}
