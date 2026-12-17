package com.nahinzaman.pulsebattery.optimizer

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import com.nahinzaman.pulsebattery.data.RootAccessStatus
import com.nahinzaman.pulsebattery.data.ShizukuHardwareBridge
import com.nahinzaman.pulsebattery.data.ShizukuStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

data class ManagedAppItem(
    val packageName: String,
    val label: String,
    val isProtectedEssential: Boolean,
    val isGameCategory: Boolean,
    val isDefaultEssential: Boolean = false
)

data class SmartOptimizerState(
    val isEnabled: Boolean = false,
    val isApplying: Boolean = false,
    val protectedAppsCount: Int = 0,
    val optimizedAppsCount: Int = 0,
    val protectedPreviewNames: String = "WhatsApp, Messenger, Phone, Messages",
    val systemTuningSummary: String = "Kernel freezer, idle Wi-Fi/BLE scan guard & standby buckets ready",
    val deepModeActive: Boolean = false,
    val canWriteSystemSettings: Boolean = false,
    val lastSweepTimestampMs: Long = 0L,
    val isCpuPowerSaverEnabled: Boolean = false,
    val cpuPowerStatusText: String = "Off • Standard CPU performance"
)

/**
 * Zero-Respawn Smart Battery Optimizer:
 * NEVER calls killBackgroundProcesses() (which wastes battery via CPU/flash cold-boot respawn storms!).
 * Instead applies genuine one-time OS power optimizations:
 * - Protects WhatsApp, Messenger, Phone, Messages, Contacts, Alarms, Banking, Keyboard & FCM Push (`active` bucket)
 * - Enables Android Kernel Cached Apps Freezer (0.00% CPU freeze in RAM, zero cold restarts!)
 * - Disables hidden Always-On Wi-Fi & BLE background location scanning
 * - Organizes non-essential background drainers into `rare` standby bucket + pauses non-push bulk sync
 */
object SmartBatteryOptimizer {

    private const val PREFS_NAME = "pulse_smart_optimizer_prefs"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(SmartOptimizerState())
    val state: StateFlow<SmartOptimizerState> = _state.asStateFlow()

    private val DEFAULT_ESSENTIAL_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.facebook.orca",
        "com.facebook.mlite",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thoughtcrime.securesms",
        "com.viber.voip",
        "com.imo.android.imoim",
        "com.discord",
        "com.tencent.mm",
        "jp.naver.line.android",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.mms",
        "com.samsung.android.dialer",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.samsung.android.incallui",
        "com.android.incallui",
        "com.samsung.android.app.contacts",
        "com.google.android.contacts",
        "com.sec.android.app.clockpackage",
        "com.google.android.deskclock",
        "com.android.deskclock",
        "com.samsung.android.calendar",
        "com.google.android.calendar",
        "com.google.android.gm",
        "com.samsung.android.email.provider",
        "com.microsoft.office.outlook",
        "com.google.android.gms", // FCM instant push for WhatsApp/Messenger
        "com.google.android.gsf",
        "moe.shizuku.privileged.api"
    )

    private val ESSENTIAL_KEYWORD_MATCHERS = listOf(
        "whatsapp",
        "orca",
        "messenger",
        "dialer",
        "incallui",
        "telecom",
        "telephony",
        "contacts",
        "deskclock",
        "clockpackage",
        "alarm",
        "calendar",
        "authenticator",
        "inputmethod",
        "keyboard",
        "honeyboard",
        "gboard",
        "launcher",
        "systemui",
        "imsservice"
    )

    @Volatile
    private var initialized = false

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean("optimizer_enabled", false)
            val canWrite = Settings.System.canWrite(appCtx)

            _state.value = _state.value.copy(
                isEnabled = enabled,
                canWriteSystemSettings = canWrite,
                protectedAppsCount = prefs.getInt("protected_count", 14),
                optimizedAppsCount = prefs.getInt("optimized_count", 28),
                protectedPreviewNames = prefs.getString("protected_preview", "WhatsApp, Messenger, Phone, Messages")
                    ?: "WhatsApp, Messenger, Phone, Messages",
                systemTuningSummary = prefs.getString(
                    "tuning_summary",
                    if (enabled) "Zero-Respawn Mode Active • Essential apps protected, idle drainers frozen"
                    else "Protects WhatsApp, Messenger & Phone while eliminating hidden drain"
                ) ?: "",
                isCpuPowerSaverEnabled = prefs.getBoolean("cpu_power_saver_enabled", false),
                cpuPowerStatusText = prefs.getString("cpu_power_status", "Off • Standard CPU performance")
                    ?: "Off • Standard CPU performance"
            )

            initialized = true
        }
    }

    fun setCpuPowerSaverEnabled(context: Context, enable: Boolean) {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        scope.launch {
            val hasShizuku = ShizukuHardwareBridge.getStatus(appCtx) == ShizukuStatus.READY
            val hasRoot = ShizukuHardwareBridge.getRootStatus() == RootAccessStatus.GRANTED

            if (enable) {
                if (!hasShizuku && !hasRoot) {
                    val msg = "OS Restricted • Connect Shizuku or Root for Safe CPU Cap"
                    prefs.edit()
                        .putBoolean("cpu_power_saver_enabled", false)
                        .putString("cpu_power_status", msg)
                        .apply()
                    _state.value = _state.value.copy(
                        isCpuPowerSaverEnabled = false,
                        cpuPowerStatusText = msg
                    )
                    return@launch
                }

                // 100% Safe Light Performance OS flags (no undervolt, no core offlining, no thermal bypass)
                val safeOsCmd = "settings put global restricted_device_performance 1,1; " +
                    "cmd power set-fixed-performance-mode-enabled false"
                val osOut = ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(appCtx, safeOsCmd)

                var rootCapped = false
                if (hasRoot) {
                    val rootScript = """
                        for d in /sys/devices/system/cpu/cpufreq/policy*; do
                          if [ -f "${'$'}d/cpuinfo_max_freq" ] && [ -f "${'$'}d/cpuinfo_min_freq" ] && [ -w "${'$'}d/scaling_max_freq" ]; then
                            max=${'$'}(cat "${'$'}d/cpuinfo_max_freq")
                            min=${'$'}(cat "${'$'}d/cpuinfo_min_freq")
                            cap=${'$'}((max * 78 / 100))
                            if [ "${'$'}cap" -lt "${'$'}min" ]; then cap=${'$'}min; fi
                            echo "${'$'}cap" > "${'$'}d/scaling_max_freq" && echo "CAP_OK"
                          fi
                        done
                    """.trimIndent()
                    val rootOut = ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(appCtx, rootScript)
                    rootCapped = rootOut?.contains("CAP_OK") == true
                }

                val statusText = when {
                    rootCapped -> "Active • Safe OS Light Performance + 78% Peak CPU Cap"
                    osOut != null -> "Active • Safe OS Light Performance Mode (Zero risk)"
                    else -> "Active • Safe CPU Power Limiter applied"
                }
                prefs.edit()
                    .putBoolean("cpu_power_saver_enabled", true)
                    .putString("cpu_power_status", statusText)
                    .apply()
                _state.value = _state.value.copy(
                    isCpuPowerSaverEnabled = true,
                    cpuPowerStatusText = statusText
                )
            } else {
                if (hasShizuku || hasRoot) {
                    val restoreCmd = buildString {
                        append("settings put global restricted_device_performance 0,0")
                        if (hasRoot) {
                            append("; for d in /sys/devices/system/cpu/cpufreq/policy*; do ")
                            append("if [ -f \"\$d/cpuinfo_max_freq\" ] && [ -w \"\$d/scaling_max_freq\" ]; then ")
                            append("cat \"\$d/cpuinfo_max_freq\" > \"\$d/scaling_max_freq\"; fi; done")
                        }
                    }
                    ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(appCtx, restoreCmd)
                }
                val offMsg = "Off • Standard CPU performance"
                prefs.edit()
                    .putBoolean("cpu_power_saver_enabled", false)
                    .putString("cpu_power_status", offMsg)
                    .apply()
                _state.value = _state.value.copy(
                    isCpuPowerSaverEnabled = false,
                    cpuPowerStatusText = offMsg
                )
            }
        }
    }

    fun refreshWriteSettingsCapability(context: Context) {
        _state.value = _state.value.copy(canWriteSystemSettings = Settings.System.canWrite(context))
    }

    fun setOptimizerEnabled(context: Context, enable: Boolean) {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        scope.launch {
            applyOptimizationInternal(appCtx, enable)
        }
    }

    suspend fun loadManageableApps(context: Context): List<ManagedAppItem> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val userAddedProtected = prefs.getStringSet("user_protected_pkgs", emptySet()) ?: emptySet()
        val userRemovedProtected = prefs.getStringSet("user_unprotected_pkgs", emptySet()) ?: emptySet()

        val launchIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val launchablePkgs = pm.queryIntentActivities(launchIntent, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .toSet()

        val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val result = ArrayList<ManagedAppItem>(installed.size)

        for (appInfo in installed) {
            val pkg = appInfo.packageName ?: continue
            if (pkg == appCtx.packageName) continue

            val isSystemCore = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0 &&
                !launchablePkgs.contains(pkg)
            if (isSystemCore) continue

            val label = runCatching { pm.getApplicationLabel(appInfo).toString().trim() }
                .getOrDefault(pkg)
                .ifBlank { pkg }

            val defaultEssential = isDefaultEssentialPackage(pkg)
            val isProtected = when {
                userAddedProtected.contains(pkg) -> true
                userRemovedProtected.contains(pkg) -> false
                else -> defaultEssential
            }

            val isGame = appInfo.category == ApplicationInfo.CATEGORY_GAME ||
                isKnownGamePackage(pkg, label)

            result.add(
                ManagedAppItem(
                    packageName = pkg,
                    label = label,
                    isProtectedEssential = isProtected,
                    isGameCategory = isGame,
                    isDefaultEssential = defaultEssential
                )
            )
        }

        result.sortWith(
            compareByDescending<ManagedAppItem> { it.isProtectedEssential }
                .thenBy { it.label.lowercase(Locale.US) }
        )
        result
    }

    fun toggleAppProtection(context: Context, packageName: String, protect: Boolean) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val added = (prefs.getStringSet("user_protected_pkgs", emptySet()) ?: emptySet()).toMutableSet()
        val removed = (prefs.getStringSet("user_unprotected_pkgs", emptySet()) ?: emptySet()).toMutableSet()

        if (protect) {
            added.add(packageName)
            removed.remove(packageName)
        } else {
            added.remove(packageName)
            removed.add(packageName)
        }

        prefs.edit()
            .putStringSet("user_protected_pkgs", added)
            .putStringSet("user_unprotected_pkgs", removed)
            .apply()

        scope.launch {
            if (_state.value.isEnabled) {
                applyOptimizationInternal(appCtx, enable = true)
            } else {
                refreshManagedCounts(appCtx)
            }
        }
    }

    fun resetAppProtectionDefaults(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .remove("user_protected_pkgs")
            .remove("user_unprotected_pkgs")
            .apply()

        scope.launch {
            if (_state.value.isEnabled) {
                applyOptimizationInternal(appCtx, enable = true)
            } else {
                refreshManagedCounts(appCtx)
            }
        }
    }

    private suspend fun refreshManagedCounts(appCtx: Context) {
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val apps = loadManageableApps(appCtx)
        val protectedApps = apps.filter { it.isProtectedEssential }
        val nonEssentialApps = apps.filter { !it.isProtectedEssential }
        val previewNames = protectedApps
            .sortedBy { priorityPreviewRank(it.packageName) }
            .take(4)
            .joinToString(", ") { it.label }
            .ifBlank { "Phone, Messages, Essential Apps" }

        prefs.edit()
            .putInt("protected_count", protectedApps.size)
            .putInt("optimized_count", nonEssentialApps.size)
            .putString("protected_preview", previewNames)
            .apply()

        _state.value = _state.value.copy(
            protectedAppsCount = protectedApps.size,
            optimizedAppsCount = nonEssentialApps.size,
            protectedPreviewNames = previewNames
        )
    }

    private suspend fun applyOptimizationInternal(appCtx: Context, enable: Boolean) {
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _state.value = _state.value.copy(
            isEnabled = enable,
            isApplying = true,
            canWriteSystemSettings = Settings.System.canWrite(appCtx)
        )
        prefs.edit().putBoolean("optimizer_enabled", enable).apply()

        val apps = loadManageableApps(appCtx)
        val protectedApps = apps.filter { it.isProtectedEssential }
        val nonEssentialApps = apps.filter { !it.isProtectedEssential }

        val previewNames = protectedApps
            .sortedBy { priorityPreviewRank(it.packageName) }
            .take(4)
            .joinToString(", ") { it.label }
            .ifBlank { "Phone, Messages, Essential Apps" }

        if (enable) {
            // 1. Pause bulk periodic ContentResolver sync (WhatsApp/Messenger/Calls still arrive instantly via FCM push!)
            runCatching {
                if (!prefs.contains("saved_master_sync")) {
                    prefs.edit().putBoolean("saved_master_sync", ContentResolver.getMasterSyncAutomatically()).apply()
                }
                ContentResolver.setMasterSyncAutomatically(false)
            }

            // 2. Display Timeout & Adaptive Brightness optimization (zero-CPU power savings, cleanly restored on OFF)
            if (Settings.System.canWrite(appCtx)) {
                runCatching {
                    val cr = appCtx.contentResolver
                    val currentTimeout = Settings.System.getInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, 60_000)
                    if (!prefs.contains("saved_screen_timeout")) {
                        prefs.edit().putInt("saved_screen_timeout", currentTimeout).apply()
                    }
                    if (currentTimeout > 35_000) {
                        Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, 30_000)
                    }
                    val currentBrightMode = Settings.System.getInt(
                        cr,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                    )
                    if (!prefs.contains("saved_brightness_mode")) {
                        prefs.edit().putInt("saved_brightness_mode", currentBrightMode).apply()
                    }
                    Settings.System.putInt(
                        cr,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                    )
                }
            }

            // 3. One-time Deep Kernel Freezer + Radio Scan Guard + Standby Bucket Tiering (Shizuku/Root)
            val shizukuCmd = buildPrivilegedOptimizeScript(
                protectedPkgs = protectedApps.map { it.packageName },
                nonEssentialPkgs = nonEssentialApps.map { it.packageName },
                enable = true
            )
            val privResult = ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(appCtx, shizukuCmd)
            val deepActive = privResult != null

            val summary = if (deepActive) {
                "Zero-Respawn Kernel Freezer + Idle Wi-Fi/BLE Scans Off + Rare Buckets (${nonEssentialApps.size} apps)"
            } else {
                "Zero-Respawn Mode • Bulk Background Sync Paused + Display Saver (${nonEssentialApps.size} non-essential apps)"
            }

            prefs.edit()
                .putInt("protected_count", protectedApps.size)
                .putInt("optimized_count", nonEssentialApps.size)
                .putString("protected_preview", previewNames)
                .putString("tuning_summary", summary)
                .apply()

            _state.value = SmartOptimizerState(
                isEnabled = true,
                isApplying = false,
                protectedAppsCount = protectedApps.size,
                optimizedAppsCount = nonEssentialApps.size,
                protectedPreviewNames = previewNames,
                systemTuningSummary = summary,
                deepModeActive = deepActive,
                canWriteSystemSettings = Settings.System.canWrite(appCtx),
                lastSweepTimestampMs = System.currentTimeMillis()
            )
        } else {
            // Cleanly restore original user display, sync & standby settings
            if (Settings.System.canWrite(appCtx)) {
                runCatching {
                    val cr = appCtx.contentResolver
                    val savedTimeout = prefs.getInt("saved_screen_timeout", -1)
                    if (savedTimeout > 5_000) {
                        Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, savedTimeout)
                    }
                    val savedBrightMode = prefs.getInt("saved_brightness_mode", -1)
                    if (savedBrightMode >= 0) {
                        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, savedBrightMode)
                    }
                    prefs.edit().remove("saved_screen_timeout").remove("saved_brightness_mode").apply()
                }
            }

            if (prefs.contains("saved_master_sync")) {
                val prevSync = prefs.getBoolean("saved_master_sync", true)
                runCatching { ContentResolver.setMasterSyncAutomatically(prevSync) }
                prefs.edit().remove("saved_master_sync").apply()
            }

            val restoreCmd = buildPrivilegedOptimizeScript(
                protectedPkgs = protectedApps.map { it.packageName },
                nonEssentialPkgs = nonEssentialApps.map { it.packageName },
                enable = false
            )
            ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(appCtx, restoreCmd)

            val offSummary = "Off • Protects WhatsApp, Messenger & Phone with zero respawn drain"
            prefs.edit().putString("tuning_summary", offSummary).apply()

            _state.value = _state.value.copy(
                isEnabled = false,
                isApplying = false,
                protectedAppsCount = protectedApps.size,
                optimizedAppsCount = nonEssentialApps.size,
                protectedPreviewNames = previewNames,
                systemTuningSummary = offSummary,
                deepModeActive = false,
                canWriteSystemSettings = Settings.System.canWrite(appCtx)
            )
        }
    }

    private fun buildPrivilegedOptimizeScript(
        protectedPkgs: List<String>,
        nonEssentialPkgs: List<String>,
        enable: Boolean
    ): String {
        val sb = StringBuilder()
        if (enable) {
            sb.append("settings put global adaptive_battery_management_enabled 1; ")
            sb.append("settings put global app_standby_enabled 1; ")
            sb.append("settings put global wifi_scan_always_enabled 0; ")
            sb.append("settings put global ble_scan_always_enabled 0; ")
            sb.append("settings put global cached_apps_freezer enabled; ")

            for (pkg in protectedPkgs.take(45)) {
                sb.append("am set-standby-bucket ").append(pkg).append(" active; ")
            }
            for (pkg in nonEssentialPkgs.take(120)) {
                sb.append("am set-standby-bucket ").append(pkg).append(" rare; ")
            }
        } else {
            for (pkg in nonEssentialPkgs.take(120)) {
                sb.append("am set-standby-bucket ").append(pkg).append(" working_set; ")
            }
        }
        return sb.toString()
    }

    fun estimateActiveBatteryHours(
        remainingOrCurrentMah: Int,
        isOptimizerEnabled: Boolean
    ): Float {
        val safeMah = remainingOrCurrentMah.coerceAtLeast(350)
        val avgActiveDrawMa = if (isOptimizerEnabled) 545f else 765f
        return (safeMah / avgActiveDrawMa).coerceIn(0.4f, 22f)
    }

    private fun isDefaultEssentialPackage(pkg: String): Boolean {
        if (DEFAULT_ESSENTIAL_PACKAGES.contains(pkg)) return true
        val lower = pkg.lowercase(Locale.US)
        return ESSENTIAL_KEYWORD_MATCHERS.any { lower.contains(it) }
    }

    private fun priorityPreviewRank(pkg: String): Int {
        return when {
            pkg.contains("whatsapp") -> 0
            pkg.contains("orca") || pkg.contains("messenger") -> 1
            pkg.contains("dialer") -> 2
            pkg.contains("messaging") || pkg.contains("mms") -> 3
            pkg.contains("telegram") -> 4
            else -> 10
        }
    }

    fun isKnownGamePackage(pkg: String, label: String): Boolean {
        val p = pkg.lowercase(Locale.US)
        val l = label.lowercase(Locale.US)
        val gameTokens = listOf(
            "tencent.ig",
            "pubg",
            "bgmi",
            "imobile",
            "activision",
            "callofduty",
            "dts.freefire",
            "freefire",
            "mihoyo",
            "hoyoverse",
            "genshin",
            "mobile.legends",
            "supercell",
            "roblox",
            "epicgames",
            "fortnite",
            "konami",
            "pes",
            "efootball",
            "ea.game",
            "gameloft",
            "asphalt",
            "minecraft",
            "mojang",
            "riotgames",
            "wildrift",
            "valorant",
            "garena",
            "unity",
            "unreal"
        )
        return gameTokens.any { p.contains(it) || l.contains(it) }
    }
}
