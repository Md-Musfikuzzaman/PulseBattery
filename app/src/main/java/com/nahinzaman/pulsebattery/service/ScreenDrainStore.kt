package com.nahinzaman.pulsebattery.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ScreenDrainStats(
    val isEnabled: Boolean = false,
    val isIgnoringBatteryOptimizations: Boolean = false,
    val isCurrentlyCharging: Boolean = false,
    val isScreenCurrentlyOn: Boolean = true,
    val screenOnDurationMs: Long = 0L,
    val screenOffDurationMs: Long = 0L,
    val lastAnchorElapsedMs: Long = 0L,
    val screenOnDrainPercent: Float = 0f,
    val screenOffDrainPercent: Float = 0f,
    val screenOnDrainMah: Float = 0f,
    val screenOffDrainMah: Float = 0f,
    val sessionStartedEpochMs: Long = System.currentTimeMillis()
) {
    fun liveScreenOnDurationMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long {
        if (!isEnabled || lastAnchorElapsedMs <= 0L || !isScreenCurrentlyOn) return screenOnDurationMs
        val delta = (nowElapsedMs - lastAnchorElapsedMs).coerceAtLeast(0L)
        return screenOnDurationMs + delta
    }

    fun liveScreenOffDurationMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long {
        if (!isEnabled || lastAnchorElapsedMs <= 0L || isScreenCurrentlyOn) return screenOffDurationMs
        val delta = (nowElapsedMs - lastAnchorElapsedMs).coerceAtLeast(0L)
        return screenOffDurationMs + delta
    }

    val screenOnDrainPerHourPct: Float
        get() {
            val hours = liveScreenOnDurationMs() / 3_600_000f
            return if (hours >= 0.02f) screenOnDrainPercent / hours else 0f
        }

    val screenOffDrainPerHourPct: Float
        get() {
            val hours = liveScreenOffDurationMs() / 3_600_000f
            return if (hours >= 0.02f) screenOffDrainPercent / hours else 0f
        }
}

object ScreenDrainStore {

    private const val PREFS_NAME = "pulse_screen_drain_prefs"

    private val _stats = MutableStateFlow(ScreenDrainStats())
    val stats: StateFlow<ScreenDrainStats> = _stats.asStateFlow()

    @Volatile
    private var initialized = false

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
    }

    fun refreshBatteryOptimizationState(context: Context) {
        val ignoring = isIgnoringBatteryOptimizations(context)
        if (_stats.value.isIgnoringBatteryOptimizations != ignoring) {
            _stats.value = _stats.value.copy(isIgnoringBatteryOptimizations = ignoring)
        }
        // Revive cleanly if enabled and Samsung OEM memory policy killed the process while locked
        if (_stats.value.isEnabled && hasNotificationPermission(context)) {
            startServiceInternal(context.applicationContext)
        }
    }

    // Pass autoStartService = false when called from inside ScreenDrainMonitorService
    // to avoid Android 15 re-entrant FGS launch exceptions.
    fun ensureInitialized(context: Context, autoStartService: Boolean = true) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedEnabled = prefs.getBoolean("enabled", false)
            val permitted = hasNotificationPermission(appCtx)
            val actualEnabled = savedEnabled && permitted
            if (savedEnabled && !permitted) {
                prefs.edit().putBoolean("enabled", false).apply()
            }

            val savedAnchor = prefs.getLong("last_anchor_elapsed_ms", 0L)
            val nowElapsed = SystemClock.elapsedRealtime()
            val validAnchor = if (savedAnchor in 1L..nowElapsed) savedAnchor else nowElapsed

            _stats.value = ScreenDrainStats(
                isEnabled = actualEnabled,
                isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations(appCtx),
                isScreenCurrentlyOn = prefs.getBoolean("last_screen_on", true),
                screenOnDurationMs = prefs.getLong("on_duration_ms", 0L),
                screenOffDurationMs = prefs.getLong("off_duration_ms", 0L),
                lastAnchorElapsedMs = if (actualEnabled) validAnchor else 0L,
                screenOnDrainPercent = prefs.getFloat("on_drain_pct", 0f),
                screenOffDrainPercent = prefs.getFloat("off_drain_pct", 0f),
                screenOnDrainMah = prefs.getFloat("on_drain_mah", 0f),
                screenOffDrainMah = prefs.getFloat("off_drain_mah", 0f),
                sessionStartedEpochMs = prefs.getLong("session_start_ms", System.currentTimeMillis())
            )
            initialized = true

            if (actualEnabled && autoStartService) {
                startServiceInternal(appCtx)
            }
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(appCtx).areNotificationsEnabled()
    }

    fun setMonitorEnabled(context: Context, enable: Boolean): Boolean {
        ensureInitialized(context, autoStartService = false)
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        if (enable) {
            if (!hasNotificationPermission(appCtx)) {
                prefs.edit().putBoolean("enabled", false).apply()
                _stats.value = _stats.value.copy(isEnabled = false, lastAnchorElapsedMs = 0L)
                return false
            }
            val now = System.currentTimeMillis()
            val nowElapsed = SystemClock.elapsedRealtime()
            val resetSessionStart = if (_stats.value.screenOnDurationMs == 0L && _stats.value.screenOffDurationMs == 0L) {
                now
            } else {
                _stats.value.sessionStartedEpochMs
            }
            prefs.edit()
                .putBoolean("enabled", true)
                .putLong("session_start_ms", resetSessionStart)
                .putLong("last_anchor_elapsed_ms", nowElapsed)
                .apply()
            _stats.value = _stats.value.copy(
                isEnabled = true,
                isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations(appCtx),
                lastAnchorElapsedMs = nowElapsed,
                sessionStartedEpochMs = resetSessionStart
            )
            startServiceInternal(appCtx)
            return true
        } else {
            prefs.edit().putBoolean("enabled", false).apply()
            _stats.value = _stats.value.copy(isEnabled = false, lastAnchorElapsedMs = 0L)
            stopServiceInternal(appCtx)
            return true
        }
    }

    fun requestFlushIfRunning(context: Context) {
        if (!_stats.value.isEnabled) return
        val appCtx = context.applicationContext
        val intent = Intent(appCtx, ScreenDrainMonitorService::class.java).apply {
            action = ScreenDrainMonitorService.ACTION_FLUSH_NOW
        }
        runCatching { appCtx.startService(intent) }
    }

    fun resetSession(context: Context) {
        ensureInitialized(context, autoStartService = false)
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val current = _stats.value
        val reset = current.copy(
            screenOnDurationMs = 0L,
            screenOffDurationMs = 0L,
            lastAnchorElapsedMs = if (current.isEnabled) nowElapsed else 0L,
            screenOnDrainPercent = 0f,
            screenOffDrainPercent = 0f,
            screenOnDrainMah = 0f,
            screenOffDrainMah = 0f,
            sessionStartedEpochMs = now
        )
        persistSnapshot(appCtx, reset)
        _stats.value = reset

        if (reset.isEnabled) {
            val intent = Intent(appCtx, ScreenDrainMonitorService::class.java).apply {
                action = ScreenDrainMonitorService.ACTION_RESET_ANCHORS
            }
            runCatching { appCtx.startService(intent) }
        }
    }

    internal fun updateStatsFromService(context: Context, updated: ScreenDrainStats, persistToDisk: Boolean) {
        _stats.value = updated
        if (persistToDisk) {
            persistSnapshot(context.applicationContext, updated)
        }
    }

    private fun persistSnapshot(appCtx: Context, s: ScreenDrainStats) {
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", s.isEnabled)
            .putBoolean("last_screen_on", s.isScreenCurrentlyOn)
            .putLong("on_duration_ms", s.screenOnDurationMs)
            .putLong("off_duration_ms", s.screenOffDurationMs)
            .putLong("last_anchor_elapsed_ms", s.lastAnchorElapsedMs)
            .putFloat("on_drain_pct", s.screenOnDrainPercent)
            .putFloat("off_drain_pct", s.screenOffDrainPercent)
            .putFloat("on_drain_mah", s.screenOnDrainMah)
            .putFloat("off_drain_mah", s.screenOffDrainMah)
            .putLong("session_start_ms", s.sessionStartedEpochMs)
            .apply()
    }

    private fun startServiceInternal(appCtx: Context) {
        val intent = Intent(appCtx, ScreenDrainMonitorService::class.java).apply {
            action = ScreenDrainMonitorService.ACTION_START_MONITOR
        }
        runCatching {
            ContextCompat.startForegroundService(appCtx, intent)
        }
    }

    private fun stopServiceInternal(appCtx: Context) {
        val intent = Intent(appCtx, ScreenDrainMonitorService::class.java)
        runCatching {
            appCtx.stopService(intent)
        }
    }
}
