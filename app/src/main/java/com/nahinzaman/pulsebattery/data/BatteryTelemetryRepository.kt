package com.nahinzaman.pulsebattery.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class BatteryTelemetryRepository(context: Context) {

    private val appContext = context.applicationContext
    private val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val prefs = appContext.getSharedPreferences("pulse_battery_prefs", Context.MODE_PRIVATE)
    private val chargerAnalyzer = ChargerSafetyAnalyzer()

    private val _snapshot = MutableStateFlow(BatterySnapshot())
    val snapshot: StateFlow<BatterySnapshot> = _snapshot.asStateFlow()

    private val _themeMode = MutableStateFlow(loadThemeMode())
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _colorPalette = MutableStateFlow(loadColorPalette())
    val colorPalette: StateFlow<AppColorPalette> = _colorPalette.asStateFlow()

    private val _currentUnitMode = MutableStateFlow(loadCurrentUnitMode())
    val currentUnitMode: StateFlow<CurrentUnitMode> = _currentUnitMode.asStateFlow()

    private val _cellConfigMode = MutableStateFlow(loadCellConfigMode())
    val cellConfigMode: StateFlow<CellConfigMode> = _cellConfigMode.asStateFlow()

    private val _chargerInspectorEnabled = MutableStateFlow(prefs.getBoolean("charger_inspector_enabled", true))
    val chargerInspectorEnabled: StateFlow<Boolean> = _chargerInspectorEnabled.asStateFlow()

    private var emaWatts: Float = 0f
    private var hasEmaSeed: Boolean = false
    private var chargingWarmupTicks: Int = 0
    private val recentInstantWatts = ArrayDeque<Float>(3)
    private var lastChargingState: Boolean = false
    private var peakChargingWatts: Float = 0f
    private var rawInstantPeakWatts: Float = 0f
    private val wattsHistoryDeque = ArrayDeque<Float>(36)

    private var smoothedLiveFuelGaugeFullMah: Float = -1f
    private var lastLiveFullPersistMs: Long = 0L
    private var lastCommittedChargeDelta: Int = 0
    private var liveGaugeSampleCount: Int = 0

    @Volatile
    private var cachedPrivilegedBms: ParsedBmsMetrics = ParsedBmsMetrics()

    @Volatile
    private var cachedPrivilegeSource: HealthDataSource? = null

    @Volatile
    private var cachedDirectSysfs: ParsedBmsMetrics = ParsedBmsMetrics()

    @Volatile
    private var lastHadBatteryStatsPerm: Boolean = false

    @Volatile
    private var lastBmsDiagnosticSummary: String = ""

    private val chargerProbeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var chargerProbeJob: Job? = null

    @Volatile
    private var liveUsbProtocolHint: String? = null

    @Volatile
    private var lastPluggedType: Int = 0

    // Cached real-time device manufacture / activation date fallback from SystemProperties / Setup Wizard
    private val cachedSystemMfgPair: Pair<Long, String>? by lazy { resolveSystemManufactureDate() }
    private val cachedSystemActivationPair: Pair<Long, String>? by lazy { resolveSystemActivationDate() }

    private var chargeSessionStartLevel: Int = -1
    private var chargeSessionStartCounterUah: Long = -1L
    private var lastKnownLevelForCycles: Int = -1

    private var stickyBatteryIntent: Intent? = null
    private var receiverRegistered = false
    private var powerEventReceiverRegistered = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                stickyBatteryIntent = intent
                handleIncrementalCycleAndCoulombTracking(intent)
                refreshLiveTelemetry()
            }
        }
    }

    private val powerEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> {
                    appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
                        stickyBatteryIntent = it
                    }
                    refreshLiveTelemetry()
                }
            }
        }
    }

    init {
        // Purge any stale dummy 0, sentinel (99999 / 999.99), or timestamp (17777...) cycles cached earlier
        if (prefs.contains("verified_bms_cycles")) {
            val saved = prefs.getFloat("verified_bms_cycles", -1f)
            if (!BmsDumpAndSysfsParser.isValidCycleValue(saved)) {
                prefs.edit().remove("verified_bms_cycles").apply()
            }
        }
        registerBatteryReceiver()
        val customMah = getCustomDesignCapacityMah()
        val spec = DeviceBatteryDatabase.resolveDeviceSpec(appContext, customMah)
        val savedLiveFull = prefs.getFloat("smoothed_live_full_mah_f", -1f)
        if (savedLiveFull in (spec.ratedMah * 0.40f)..(spec.ratedMah * 1.15f)) {
            smoothedLiveFuelGaugeFullMah = savedLiveFull
            liveGaugeSampleCount = prefs.getInt("live_gauge_sample_count", 1)
        }
        cachedDirectSysfs = BmsDumpAndSysfsParser.readDirectSysfsMetrics(spec.ratedMah)
        refreshLiveTelemetry()
    }

    fun registerBatteryReceiver() {
        if (!receiverRegistered) {
            stickyBatteryIntent = appContext.registerReceiver(
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
            stickyBatteryIntent?.let { handleIncrementalCycleAndCoulombTracking(it) }
            receiverRegistered = true
        }
        if (!powerEventReceiverRegistered) {
            val powerFilter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            appContext.registerReceiver(powerEventReceiver, powerFilter)
            powerEventReceiverRegistered = true
        }
    }

    fun unregisterBatteryReceiver() {
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(batteryReceiver) }
            receiverRegistered = false
        }
        if (powerEventReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(powerEventReceiver) }
            powerEventReceiverRegistered = false
        }
    }

    private fun handlePlugTransitionIfNeeded(plugged: Int) {
        if (plugged == lastPluggedType) return
        lastPluggedType = plugged
        liveUsbProtocolHint = null
        peakChargingWatts = 0f
        rawInstantPeakWatts = 0f
        hasEmaSeed = false
        chargingWarmupTicks = 0
        recentInstantWatts.clear()
        chargerProbeJob?.cancel()

        if (plugged != 0) {
            chargerProbeJob = chargerProbeScope.launch {
                val deltaDelaysMs = longArrayOf(0L, 300L, 450L, 650L, 800L, 800L)
                for (waitMs in deltaDelaysMs) {
                    if (waitMs > 0L) delay(waitMs)
                    if (lastPluggedType == 0) break
                    ShizukuHardwareBridge.queryLiveChargerProtocol(appContext)?.let { hint ->
                        liveUsbProtocolHint = hint
                    }
                    appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
                        stickyBatteryIntent = it
                    }
                    refreshLiveTelemetry()
                    val upperHint = liveUsbProtocolHint?.uppercase(java.util.Locale.US) ?: ""
                    val ppsOrOemSeen = upperHint.contains("PD_PPS") ||
                        upperHint.contains("USB_PD_PPS") ||
                        upperHint.contains("PROGRAMMABLE_SUPPLY") ||
                        upperHint.contains("VOOCCHG_ING=1") ||
                        upperHint.contains("DIRECT_CHARGING_STATUS=1") ||
                        upperHint.contains("SEC-DIRECT-CHARGER/ONLINE=1") ||
                        upperHint.contains("HV_CHARGER_STATUS=2") ||
                        upperHint.contains("HV_CHARGER_STATUS=3") ||
                        upperHint.contains("HV_CHARGER_STATUS=4") ||
                        upperHint.contains("/ONLINE=33") ||
                        upperHint.contains("/ONLINE=35")
                    val brandSeen = upperHint.contains("04E8") ||
                        upperHint.contains("22B8") ||
                        upperHint.contains("ID_HEADER=") ||
                        upperHint.contains("USBPD_IDS=")
                    if (ppsOrOemSeen && (waitMs >= 450L || brandSeen)) break
                }
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString("theme_mode", mode.name).apply()
        _themeMode.value = mode
    }

    fun setColorPalette(palette: AppColorPalette) {
        prefs.edit().putString("app_color_palette", palette.name).apply()
        _colorPalette.value = palette
    }

    fun setCurrentUnitMode(mode: CurrentUnitMode) {
        prefs.edit().putString("current_unit_mode", mode.name).apply()
        _currentUnitMode.value = mode
        hasEmaSeed = false
        recentInstantWatts.clear()
        refreshLiveTelemetry()
    }

    fun setCellConfigMode(mode: CellConfigMode) {
        prefs.edit().putString("cell_config_mode", mode.name).apply()
        _cellConfigMode.value = mode
        hasEmaSeed = false
        recentInstantWatts.clear()
        clearCapacityCalibrationCache()
        refreshLiveTelemetry()
    }

    fun setChargerInspectorEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("charger_inspector_enabled", enabled).apply()
        _chargerInspectorEnabled.value = enabled
        refreshLiveTelemetry()
    }

    fun getCustomDesignCapacityMah(): Int? {
        val v = prefs.getInt("custom_design_mah", -1)
        return if (v in 1000..30000) v else null
    }

    fun setCustomDesignCapacityMah(mah: Int?) {
        if (mah == null || mah !in 1000..30000) {
            prefs.edit().remove("custom_design_mah").apply()
        } else {
            prefs.edit().putInt("custom_design_mah", mah).apply()
        }
        clearCapacityCalibrationCache()
        refreshLiveTelemetry()
    }

    private fun clearCapacityCalibrationCache() {
        smoothedLiveFuelGaugeFullMah = -1f
        lastLiveFullPersistMs = 0L
        lastCommittedChargeDelta = 0
        liveGaugeSampleCount = 0
        prefs.edit()
            .remove("smoothed_live_full_mah_f")
            .remove("live_gauge_sample_count")
            .remove("coulomb_measured_full_mah_f")
            .remove("coulomb_measured_full_mah")
            .remove("coulomb_best_delta_pct")
            .remove("coulomb_full_locked")
            .remove("boundary_calibrated_full_mah_f")
            .remove("boundary_calibrated_full_mah")
            .remove("boundary_sample_count")
            .apply()
    }

    private fun normalizeHalSoh(raw: Long?): Float? {
        if (raw == null) return null
        return when {
            raw in 1L..110L -> roundHealthPercent(raw.toDouble())
            raw in 150L..1100L -> roundHealthPercent(raw / 10.0)
            raw in 1500L..11000L -> roundHealthPercent(raw / 100.0)
            else -> null
        }
    }

    private fun computeThermalCapacityFactor(tempC: Float): Float {
        return when {
            tempC < 22f -> 1f + ((22f - tempC).coerceAtMost(20f) * 0.004f)
            tempC > 35f -> 1f - ((tempC - 35f).coerceAtMost(13f) * 0.0012f)
            else -> 1f
        }
    }

    private fun getCycleFadeRatePercent(spec: DeviceSpec): Float {
        val name = spec.marketingName
        return when {
            name.contains("S25", ignoreCase = true) -> 0.010f
            name.contains("S24", ignoreCase = true) -> 0.014f
            spec.expectedChargerProfile == OemChargerProfile.OPLUS_SUPERVOOC -> 0.0125f
            else -> 0.018f
        }
    }

    suspend fun requestRootAndScan(): Boolean = withContext(Dispatchers.IO) {
        val granted = ShizukuHardwareBridge.requestRootAccess(appContext.packageName)
        runDeepHardwareScan()
        granted
    }

    suspend fun runDeepHardwareScan() = withContext(Dispatchers.IO) {
        val spec = DeviceBatteryDatabase.resolveDeviceSpec(appContext, getCustomDesignCapacityMah())
        cachedDirectSysfs = BmsDumpAndSysfsParser.readDirectSysfsMetrics(spec.ratedMah)

        val preRegistrar = queryUnprivilegedBatteryRegistrar(spec.ratedMah)
        if (preRegistrar.healthPercent != null ||
            preRegistrar.manufacturingDateEpochSec != null ||
            preRegistrar.firstUsageDateEpochSec != null
        ) {
            cachedDirectSysfs = BmsDumpAndSysfsParser.mergeMetrics(preRegistrar, cachedDirectSysfs)
        }

        val shizukuStatus = ShizukuHardwareBridge.getStatus(appContext)
        var accumulatedPriv = ParsedBmsMetrics()
        var bestPrivSource: HealthDataSource? = null

        if (shizukuStatus == ShizukuStatus.READY) {
            val shizukuMetrics = ShizukuHardwareBridge.queryPrivilegedBms(appContext, spec.ratedMah)
            accumulatedPriv = BmsDumpAndSysfsParser.mergeMetrics(accumulatedPriv, shizukuMetrics)
            if (shizukuMetrics.healthPercent != null ||
                BmsDumpAndSysfsParser.isValidCycleValue(shizukuMetrics.cycleCount) ||
                shizukuMetrics.manufacturingDateEpochSec != null ||
                shizukuMetrics.firstUsageDateEpochSec != null
            ) {
                bestPrivSource = HealthDataSource.SHIZUKU_BMS
            }
        }

        // Refresh sticky ACTION_BATTERY_CHANGED broadcast immediately AFTER pm grant BATTERY_STATS!
        val freshStickyIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (freshStickyIntent != null) {
            stickyBatteryIntent = freshStickyIntent
        }

        // Re-query BatteryManager / Registrar after BATTERY_STATS grant may have unlocked properties
        val postRegistrar = queryUnprivilegedBatteryRegistrar(spec.ratedMah)
        if (postRegistrar.healthPercent != null ||
            postRegistrar.manufacturingDateEpochSec != null ||
            postRegistrar.firstUsageDateEpochSec != null
        ) {
            cachedDirectSysfs = BmsDumpAndSysfsParser.mergeMetrics(postRegistrar, cachedDirectSysfs)
            if (bestPrivSource == null && postRegistrar.healthPercent != null) {
                bestPrivSource = HealthDataSource.ANDROID_HAL
            }
        }

        if (accumulatedPriv.cycleCount == null || accumulatedPriv.healthPercent == null) {
            val directDump = ShizukuHardwareBridge.dumpBatteryServiceDirectIfPermitted(spec.ratedMah)
            if (directDump.healthPercent != null ||
                BmsDumpAndSysfsParser.isValidCycleValue(directDump.cycleCount)
            ) {
                accumulatedPriv = BmsDumpAndSysfsParser.mergeMetrics(accumulatedPriv, directDump)
                if (bestPrivSource == null) bestPrivSource = HealthDataSource.ANDROID_HAL
            }
        }

        if (accumulatedPriv.cycleCount == null ||
            accumulatedPriv.healthPercent == null ||
            accumulatedPriv.manufacturingDateEpochSec == null ||
            accumulatedPriv.firstUsageDateEpochSec == null
        ) {
            val rootMetrics = ShizukuHardwareBridge.queryViaRootIfAvailable(spec.ratedMah, appContext.packageName)
            if (rootMetrics.healthPercent != null ||
                BmsDumpAndSysfsParser.isValidCycleValue(rootMetrics.cycleCount) ||
                rootMetrics.manufacturingDateEpochSec != null ||
                rootMetrics.firstUsageDateEpochSec != null
            ) {
                accumulatedPriv = BmsDumpAndSysfsParser.mergeMetrics(accumulatedPriv, rootMetrics)
                if (bestPrivSource == null) bestPrivSource = HealthDataSource.ROOT_BMS
            }
        }

        if (accumulatedPriv.healthPercent != null ||
            BmsDumpAndSysfsParser.isValidCycleValue(accumulatedPriv.cycleCount) ||
            accumulatedPriv.manufacturingDateEpochSec != null ||
            accumulatedPriv.firstUsageDateEpochSec != null
        ) {
            cachedPrivilegedBms = accumulatedPriv
            cachedPrivilegeSource = bestPrivSource ?: HealthDataSource.SHIZUKU_BMS
            persistVerifiedBmsBaseline(accumulatedPriv, cachedPrivilegeSource!!)
        }

        val hasPermNow = ContextCompat.checkSelfPermission(
            appContext,
            "android.permission.BATTERY_STATS"
        ) == PackageManager.PERMISSION_GRANTED
        val intentCycles = freshStickyIntent?.let { extractCycleCountFromIntent(it) }
        val resolvedCycle = accumulatedPriv.cycleCount ?: intentCycles ?: cachedDirectSysfs.cycleCount
        val diagPrefix = when {
            accumulatedPriv.diagnosticNote.isNotBlank() &&
                accumulatedPriv.diagnosticNote != "STICKY_EXPLICIT_ZERO" -> accumulatedPriv.diagnosticNote
            shizukuStatus == ShizukuStatus.READY -> "Shizuku Connected • BATTERY_STATS ${if (hasPermNow) "Granted" else "Locked"}"
            hasPermNow -> "BATTERY_STATS Granted (No Shizuku needed)"
            else -> "BATTERY_STATS Locked (${shizukuStatus.name.lowercase().replace('_', ' ')})"
        }
        val cycleFoundDesc = when {
            resolvedCycle != null -> "Cycles verified (${String.format(Locale.US, "%.1f", resolvedCycle)})"
            accumulatedPriv.diagnosticNote == "STICKY_EXPLICIT_ZERO" -> "HAL reported 0 cycles"
            else -> "Cycle register not yet exposed"
        }
        lastBmsDiagnosticSummary = "$diagPrefix • $cycleFoundDesc"

        refreshLiveTelemetry()
    }

    private fun queryUnprivilegedBatteryRegistrar(defaultRatedMah: Int): ParsedBmsMetrics {
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java)
                .invoke(null, "batteryproperties") as? IBinder ?: return ParsedBmsMetrics()
            val stubClass = Class.forName("android.os.IBatteryPropertiesRegistrar\$Stub")
            val registrar = stubClass.getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: return ParsedBmsMetrics()
            val propClass = Class.forName("android.os.BatteryProperty")
            val getLong = propClass.getMethod("getLong")
            val getProp = registrar.javaClass.getMethod("getProperty", Int::class.javaPrimitiveType, propClass)

            fun read(id: Int): Long? = runCatching {
                val p = propClass.getDeclaredConstructor().newInstance()
                val res = getProp.invoke(registrar, id, p) as? Int ?: -1
                if (res == 0) (getLong.invoke(p) as? Long)?.takeIf { it != Long.MIN_VALUE && it != Int.MIN_VALUE.toLong() } else null
            }.getOrNull()

            val soh = normalizeHalSoh(read(ShizukuHardwareBridge.PROP_STATE_OF_HEALTH))
            val mfg = read(ShizukuHardwareBridge.PROP_MANUFACTURING_DATE)?.takeIf { it in 1_500_000_000L..2_200_000_000L }
            val first = read(ShizukuHardwareBridge.PROP_FIRST_USAGE_DATE)?.takeIf { it in 1_500_000_000L..2_200_000_000L }
            ParsedBmsMetrics(
                healthPercent = soh,
                designCapacityMah = defaultRatedMah,
                manufacturingDateEpochSec = mfg,
                firstUsageDateEpochSec = first,
                manufacturingDateSource = if (mfg != null) "Direct HAL Chip" else "",
                firstUsageDateSource = if (first != null) "Direct HAL Activation" else "",
                sourceDetail = if (soh != null) "Direct HAL Registrar" else ""
            )
        }.getOrDefault(ParsedBmsMetrics())
    }

    suspend fun importSamsungSysDumpOrBugreport(uri: Uri): Result<ParsedBmsMetrics> = withContext(Dispatchers.IO) {
        runCatching {
            val spec = DeviceBatteryDatabase.resolveDeviceSpec(appContext, getCustomDesignCapacityMah())
            val parsed = BmsDumpAndSysfsParser.parseSysDumpUri(appContext, uri, spec.ratedMah)
            if (parsed.healthPercent == null && !BmsDumpAndSysfsParser.isValidCycleValue(parsed.cycleCount)) {
                throw IllegalArgumentException("No BMS health (BSOH/ASOC) or cycle count found in selected log file.")
            }
            val now = System.currentTimeMillis()
            prefs.edit().putLong("sysdump_timestamp_ms", now).apply()
            persistVerifiedBmsBaseline(parsed, HealthDataSource.SAMSUNG_SYSDUMP, resetIncrementalCycles = true)
            refreshLiveTelemetry()
            parsed
        }
    }

    private fun persistVerifiedBmsBaseline(
        metrics: ParsedBmsMetrics,
        source: HealthDataSource,
        resetIncrementalCycles: Boolean = false
    ) {
        val editor = prefs.edit()
        metrics.healthPercent?.let { newPct ->
            val existing = prefs.getFloat("verified_bms_health_pct", -1f).takeIf { it in 1f..100f }
            val existingIsDec = existing != null && abs(existing - kotlin.math.round(existing)) >= 0.005f
            val newIsCoarse = abs(newPct - kotlin.math.round(newPct)) < 0.005f
            val keepExistingDecimal = existingIsDec && newIsCoarse &&
                existing!! >= newPct - 0.50f && existing < newPct + 1.00f
            if (!keepExistingDecimal) {
                editor.putFloat("verified_bms_health_pct", newPct)
                editor.putString("verified_bms_source", source.name)
                editor.putString("verified_bms_detail", metrics.sourceDetail)
            }
        }
        metrics.cycleCount?.takeIf { BmsDumpAndSysfsParser.isValidCycleValue(it) }?.let {
            editor.putFloat("verified_bms_cycles", it)
            if (resetIncrementalCycles) {
                editor.putFloat("incremental_charged_pct_since_verify", 0f)
            }
        }
        metrics.fullChargeMah?.let { editor.putInt("verified_full_mah", it) }
        metrics.fullChargeMahFloat?.let { editor.putFloat("verified_full_mah_f", it) }
        metrics.manufacturingDateEpochSec?.let {
            editor.putLong("verified_mfg_sec", it)
            if (metrics.manufacturingDateSource.isNotBlank()) {
                editor.putString("verified_mfg_src", metrics.manufacturingDateSource)
            }
        }
        metrics.firstUsageDateEpochSec?.let {
            editor.putLong("verified_first_use_sec", it)
            if (metrics.firstUsageDateSource.isNotBlank()) {
                editor.putString("verified_first_use_src", metrics.firstUsageDateSource)
            }
        }
        editor.apply()
    }

    private fun handleIncrementalCycleAndCoulombTracking(intent: Intent) {
        val spec = DeviceBatteryDatabase.resolveDeviceSpec(appContext, getCustomDesignCapacityMah())
        val isDualCell = when (_cellConfigMode.value) {
            CellConfigMode.SINGLE_CELL -> false
            CellConfigMode.DUAL_CELL_SERIES -> true
            CellConfigMode.AUTO -> spec.isDualCellSeries
        }

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val levelFloat = if (level >= 0) (level * 100f) / scale else -1f
        val pct = if (level >= 0) levelFloat.roundToInt() else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250) / 10f
        val isChargingOrFull = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL || plugged != 0

        val chargeCounterUah = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val currentCounterMah = if (chargeCounterUah > 100_000L) {
            val base = chargeCounterUah / 1000f
            val cellAdjusted = if (isDualCell && base < spec.ratedMah * 0.62f) base * 2f else base
            cellAdjusted * computeThermalCapacityFactor(tempC)
        } else null

        val minValidF = spec.ratedMah * 0.40f
        val maxValidF = spec.ratedMah * 1.14f

        if (pct in 1..100) {
            if (lastKnownLevelForCycles in 1..100 && pct != lastKnownLevelForCycles) {
                val delta = pct - lastKnownLevelForCycles
                if (delta in 1..25) {
                    val prev = prefs.getFloat("incremental_charged_pct_since_verify", 0f)
                    prefs.edit().putFloat("incremental_charged_pct_since_verify", prev + delta.toFloat()).apply()
                }
                if (abs(delta) == 1 && pct >= 20 && currentCounterMah != null) {
                    val boundarySoc = if (scale > 100) {
                        levelFloat
                    } else if (delta > 0) {
                        pct.toFloat()
                    } else {
                        (pct + 1).toFloat()
                    }
                    val exactFullMahF = (currentCounterMah / boundarySoc) * 100f
                    if (exactFullMahF in minValidF..maxValidF) {
                        val legacyBoundary = prefs.getInt("boundary_calibrated_full_mah", -1)
                            .takeIf { it > 0 }?.toFloat() ?: -1f
                        val prevBoundary = prefs.getFloat("boundary_calibrated_full_mah_f", legacyBoundary)
                        val sampleCount = prefs.getInt("boundary_sample_count", if (prevBoundary > 0f) 1 else 0)
                        val withinOutlierBand = prevBoundary !in minValidF..maxValidF ||
                            sampleCount < 3 ||
                            (abs(exactFullMahF - prevBoundary) / prevBoundary) <= 0.12f
                        if (withinOutlierBand) {
                            val blended = if (prevBoundary in minValidF..maxValidF) {
                                val oldW = if (sampleCount < 3) 0.50f else 0.78f
                                (prevBoundary * oldW) + (exactFullMahF * (1f - oldW))
                            } else exactFullMahF
                            prefs.edit()
                                .putFloat("boundary_calibrated_full_mah_f", blended)
                                .putInt("boundary_calibrated_full_mah", blended.roundToInt())
                                .putInt("boundary_sample_count", (sampleCount + 1).coerceAtMost(500))
                                .apply()
                        }
                    }
                }
            }
            lastKnownLevelForCycles = pct
        }

        if (currentCounterMah != null && pct in 1..100) {
            fun blendCoulombSession(newFullMahF: Float, newWeight: Float) {
                if (newFullMahF !in minValidF..maxValidF) return
                val legacyCoulomb = prefs.getInt("coulomb_measured_full_mah", -1)
                    .takeIf { it > 0 }?.toFloat() ?: -1f
                val prev = prefs.getFloat("coulomb_measured_full_mah_f", legacyCoulomb)
                val updated = if (prev in minValidF..maxValidF) {
                    (prev * (1f - newWeight)) + (newFullMahF * newWeight)
                } else newFullMahF
                prefs.edit()
                    .putFloat("coulomb_measured_full_mah_f", updated)
                    .putInt("coulomb_measured_full_mah", updated.roundToInt())
                    .apply()
            }

            if (status == BatteryManager.BATTERY_STATUS_FULL && pct == 100 && lastCommittedChargeDelta != 999) {
                blendCoulombSession(currentCounterMah, newWeight = 0.65f)
                prefs.edit().putBoolean("coulomb_full_locked", true).putInt("coulomb_best_delta_pct", 100).apply()
                lastCommittedChargeDelta = 999
            }

            val effectiveCounterUah = (currentCounterMah * 1000f).toLong()
            if (isChargingOrFull) {
                if (chargeSessionStartLevel < 0 || chargeSessionStartCounterUah <= 0L || pct < chargeSessionStartLevel) {
                    chargeSessionStartLevel = pct
                    chargeSessionStartCounterUah = effectiveCounterUah
                    lastCommittedChargeDelta = 0
                } else {
                    val deltaLevel = pct - chargeSessionStartLevel
                    val deltaMah = (effectiveCounterUah - chargeSessionStartCounterUah) / 1000f
                    val shouldCommit = deltaLevel >= 25 &&
                        deltaMah > 300f &&
                        lastCommittedChargeDelta != 999 &&
                        deltaLevel >= lastCommittedChargeDelta + 5
                    if (shouldCommit) {
                        val extrapolatedFullMahF = (deltaMah / deltaLevel.toFloat()) * 100f
                        val sessionWeight = when {
                            deltaLevel >= 70 -> 0.52f
                            deltaLevel >= 40 -> 0.36f
                            else -> 0.24f
                        }
                        blendCoulombSession(extrapolatedFullMahF, newWeight = sessionWeight)
                        val prevBest = prefs.getInt("coulomb_best_delta_pct", 0)
                        if (deltaLevel > prevBest) {
                            prefs.edit().putInt("coulomb_best_delta_pct", deltaLevel).apply()
                        }
                        lastCommittedChargeDelta = deltaLevel
                    }
                }
            } else {
                chargeSessionStartLevel = -1
                chargeSessionStartCounterUah = -1L
                lastCommittedChargeDelta = 0
            }
        }
    }

    fun refreshLiveTelemetry() {
        val hasBatteryStatsPerm = ContextCompat.checkSelfPermission(
            appContext,
            "android.permission.BATTERY_STATS"
        ) == PackageManager.PERMISSION_GRANTED
        if (hasBatteryStatsPerm && !lastHadBatteryStatsPerm) {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
                stickyBatteryIntent = it
            }
        }
        lastHadBatteryStatsPerm = hasBatteryStatsPerm

        // Always pull the freshest sticky battery intent so voltage, temperature, and charger flags never lag
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.also { stickyBatteryIntent = it }
            ?: stickyBatteryIntent
            ?: return

        val spec = DeviceBatteryDatabase.resolveDeviceSpec(appContext, getCustomDesignCapacityMah())
        val isSamsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

        val levelRaw = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
        val scaleRaw = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val levelPctFloat = ((levelRaw * 100f) / scaleRaw).coerceIn(0f, 100f)
        val levelPct = levelPctFloat.roundToInt().coerceIn(0, 100)

        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        handlePlugTransitionIfNeeded(plugged)
        val isFull = status == BatteryManager.BATTERY_STATUS_FULL ||
            (plugged != 0 && levelPct == 100 && status != BatteryManager.BATTERY_STATUS_CHARGING)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || (plugged != 0 && !isFull)

        // High-precision Voltage: prefer readable kernel voltage_now (uV -> V) when available, else EXTRA_VOLTAGE
        val directSysfsUv = readDirectVoltageMicrovolts()
        val rawVoltage = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val rawVoltageVolts = when {
            directSysfsUv != null && directSysfsUv > 2_000_000L -> directSysfsUv / 1_000_000f
            rawVoltage > 100 -> rawVoltage / 1000f
            rawVoltage > 0 -> rawVoltage.toFloat()
            else -> 0f
        }

        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250)
        val tempC = tempTenths / 10f
        val tech = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY)?.takeIf { it.isNotBlank() } ?: "Li-ion"

        // Read high-precision direct kernel current_now when readable, else BatteryManager with ADC-glitch guard
        val directSysfsCurrent = readDirectCurrentRaw()
        val rawCurrentNow = directSysfsCurrent
            ?: batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                .takeIf { it != Long.MIN_VALUE && it != Int.MIN_VALUE.toLong() && it != 0L }
        val rawCurrentAvg = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
            .takeIf { it != Long.MIN_VALUE && it != Int.MIN_VALUE.toLong() && it != 0L }
        val rawCurrent = when {
            rawCurrentNow != null && rawCurrentAvg != null && isCharging && chargingWarmupTicks >= 4 -> {
                // Guard against single-sample PMIC ADC glitch (>3.5x sudden spike above average)
                val absNow = abs(rawCurrentNow).toDouble()
                val absAvg = abs(rawCurrentAvg).toDouble().coerceAtLeast(1.0)
                if (absNow > absAvg * 3.5 && absAvg > 500.0) rawCurrentAvg else rawCurrentNow
            }
            rawCurrentNow != null -> rawCurrentNow
            else -> rawCurrentAvg ?: 0L
        }

        val (currentMaSigned, unitLabel) = normalizeCurrentToMa(
            rawCurrent = rawCurrent,
            isCharging = isCharging,
            isFull = isFull,
            plugged = plugged,
            isScreenOn = powerManager.isInteractive
        )

        val isDualCellActive = when (_cellConfigMode.value) {
            CellConfigMode.SINGLE_CELL -> false
            CellConfigMode.DUAL_CELL_SERIES -> true
            CellConfigMode.AUTO -> spec.isDualCellSeries
        }

        val effectiveVoltage = if (isDualCellActive && rawVoltageVolts in 2.8f..5.3f) {
            rawVoltageVolts * 2f
        } else {
            rawVoltageVolts
        }

        val instantWatts = abs(effectiveVoltage * (currentMaSigned / 1000f)).coerceIn(0f, 260f)

        if (isCharging != lastChargingState) {
            hasEmaSeed = false
            chargingWarmupTicks = 0
            recentInstantWatts.clear()
            if (!isCharging) {
                peakChargingWatts = 0f
                rawInstantPeakWatts = 0f
            }
            lastChargingState = isCharging
        }

        // Median-of-3 spike rejection + fast initial ramp (alpha=0.55f for 4 ticks, then smooth 0.36f)
        if (recentInstantWatts.size >= 3) recentInstantWatts.removeFirst()
        recentInstantWatts.addLast(instantWatts)
        val filteredWatts = if (recentInstantWatts.size == 3) {
            recentInstantWatts.sorted()[1]
        } else {
            instantWatts
        }

        val emaAlpha = if (isCharging && chargingWarmupTicks < 4) 0.55f else 0.36f
        if (isCharging) chargingWarmupTicks++

        emaWatts = if (!hasEmaSeed) {
            hasEmaSeed = true
            filteredWatts
        } else {
            (emaAlpha * filteredWatts) + ((1f - emaAlpha) * emaWatts)
        }

        if (isCharging && emaWatts > peakChargingWatts) {
            peakChargingWatts = emaWatts
        }
        if (isCharging && instantWatts > rawInstantPeakWatts) {
            rawInstantPeakWatts = instantWatts
        }

        synchronized(wattsHistoryDeque) {
            if (wattsHistoryDeque.size >= 36) wattsHistoryDeque.removeFirst()
            wattsHistoryDeque.addLast(emaWatts)
        }

        val activeChargerAnalysis = chargerAnalyzer.analyze(
            intent = intent,
            plugged = plugged,
            isCharging = isCharging,
            isFull = isFull,
            levelPct = levelPct,
            cellVoltageV = effectiveVoltage,
            currentMaSigned = currentMaSigned,
            wattsLive = emaWatts,
            wattsPeak = maxOf(peakChargingWatts, rawInstantPeakWatts),
            tempC = tempC,
            isSamsung = isSamsung,
            isDualCell = isDualCellActive,
            expectedProfile = spec.expectedChargerProfile,
            deviceBrandName = DeviceBatteryDatabase.resolveDeviceBrandName(),
            deviceDisplayName = spec.marketingName,
            deviceMaxChargingWattsSpec = spec.maxChargingWatts,
            usbSysfsHint = liveUsbProtocolHint
        )

        val chargerLabel = resolveChargerLabel(
            plugged = plugged,
            isCharging = isCharging,
            isFull = isFull,
            watts = emaWatts,
            protocolType = activeChargerAnalysis.protocolType
        )

        val chargeCounterUah = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val remainingMahFloat: Float? = if (chargeCounterUah > 50_000L) {
            val rawMahF = chargeCounterUah / 1000f
            if (isDualCellActive && rawMahF < (spec.ratedMah * 0.62f)) rawMahF * 2f else rawMahF
        } else null
        val remainingMah = remainingMahFloat?.roundToInt()

        val minSocForLiveEst = if (smoothedLiveFuelGaugeFullMah < 0f) 10 else 25
        val liveExtrapolatedFullMahFloat: Float? = if (remainingMahFloat != null && levelPct >= minSocForLiveEst) {
            val thermalFactor = computeThermalCapacityFactor(tempC)
            // Use native sub-1% scale if exposed, else midpoint quantization correction
            val effectiveSoc = when {
                levelPct >= 100 -> 100f
                scaleRaw > 100 -> levelPctFloat
                isCharging -> levelPct + 0.25f
                else -> levelPct + 0.50f
            }
            val rawEstFull = ((remainingMahFloat * thermalFactor) / effectiveSoc) * 100f
            val minValid = spec.ratedMah * 0.40f
            val maxValid = spec.ratedMah * 1.15f
            if (rawEstFull in minValid..maxValid) {
                // SOC²-weighted smoothing so high-SOC samples dominate over noisy low-SOC extrapolations
                val socReliability = ((effectiveSoc / 100f) * (effectiveSoc / 100f)).coerceIn(0.08f, 1f)
                val baseAlpha = if (isCharging && abs(currentMaSigned) > 1500f) 0.08f else 0.16f
                val smoothAlpha = (baseAlpha * socReliability).coerceIn(0.015f, 0.16f)
                smoothedLiveFuelGaugeFullMah = if (smoothedLiveFuelGaugeFullMah < 0f) {
                    rawEstFull
                } else {
                    (smoothAlpha * rawEstFull) + ((1f - smoothAlpha) * smoothedLiveFuelGaugeFullMah)
                }
                liveGaugeSampleCount = (liveGaugeSampleCount + 1).coerceAtMost(200)
                val nowElapsed = android.os.SystemClock.elapsedRealtime()
                if (nowElapsed - lastLiveFullPersistMs >= 15_000L) {
                    lastLiveFullPersistMs = nowElapsed
                    prefs.edit()
                        .putFloat("smoothed_live_full_mah_f", smoothedLiveFuelGaugeFullMah)
                        .putInt("live_gauge_sample_count", liveGaugeSampleCount)
                        .apply()
                }
                smoothedLiveFuelGaugeFullMah
            } else smoothedLiveFuelGaugeFullMah.takeIf { it in minValid..maxValid }
        } else if (smoothedLiveFuelGaugeFullMah > 0f) {
            smoothedLiveFuelGaugeFullMah
        } else null
        val liveExtrapolatedFullMah: Int? = liveExtrapolatedFullMahFloat?.roundToInt()

        val directHalSoh = normalizeHalSoh(
            runCatching {
                batteryManager.getIntProperty(ShizukuHardwareBridge.PROP_STATE_OF_HEALTH)
            }.getOrNull()?.toLong()
        )

        val directHalMfgSec = runCatching {
            batteryManager.getLongProperty(ShizukuHardwareBridge.PROP_MANUFACTURING_DATE)
        }.getOrNull()?.takeIf { it in 1_500_000_000L..2_200_000_000L }

        val directHalFirstUseSec = runCatching {
            batteryManager.getLongProperty(ShizukuHardwareBridge.PROP_FIRST_USAGE_DATE)
        }.getOrNull()?.takeIf { it in 1_500_000_000L..2_200_000_000L }

        val directHalPolicy = runCatching {
            batteryManager.getIntProperty(ShizukuHardwareBridge.PROP_CHARGING_POLICY)
        }.getOrNull()?.takeIf { it in 1..10 }

        // Direct BatteryManager cycle property check (ONLY explicit *CYCLE* constants, never USAGE)
        val directBmCycle: Float? = if (hasBatteryStatsPerm) {
            runCatching {
                var found: Float? = null
                for (field in BatteryManager::class.java.fields) {
                    val name = field.name
                    if (name.startsWith("BATTERY_PROPERTY_") && name.contains("CYCLE", ignoreCase = true)) {
                        val propId = field.getInt(null)
                        val v = runCatching { batteryManager.getIntProperty(propId) }.getOrNull()?.toFloat()
                        if (BmsDumpAndSysfsParser.isValidCycleValue(v)) {
                            found = v
                            break
                        }
                    }
                }
                found
            }.getOrNull()
        } else null

        // Hardware Cycle Count resolution with strict sentinel protection
        val intentCycles = extractCycleCountFromIntent(intent)?.takeIf { BmsDumpAndSysfsParser.isValidCycleValue(it) }
        val intentBmsSoh = extractOemHealthFromIntent(intent)
        val savedVerifiedCycles = prefs.getFloat("verified_bms_cycles", -1f)
            .takeIf { BmsDumpAndSysfsParser.isValidCycleValue(it) }
        val incrementalCycles = prefs.getFloat("incremental_charged_pct_since_verify", 0f) / 100f

        val privCycles = cachedPrivilegedBms.cycleCount?.takeIf { BmsDumpAndSysfsParser.isValidCycleValue(it) }
        val sysfsCycles = cachedDirectSysfs.cycleCount?.takeIf { BmsDumpAndSysfsParser.isValidCycleValue(it) }

        val hardwareCyclesPair: Pair<Float, String>? = when {
            privCycles != null ->
                privCycles to "Hardware BMS (${cachedPrivilegeSource?.label ?: "Shizuku Direct"})"
            intentCycles != null ->
                intentCycles to "Android HAL (EXTRA_CYCLE_COUNT)"
            directBmCycle != null ->
                directBmCycle to "Android BatteryManager Cycle"
            sysfsCycles != null ->
                sysfsCycles to "Kernel Fuel Gauge (sysfs)"
            savedVerifiedCycles != null ->
                (savedVerifiedCycles + incrementalCycles) to "Verified BMS + Live Tracker"
            else -> null
        }

        val savedVerifiedHealth = prefs.getFloat("verified_bms_health_pct", -1f).takeIf { it in 1f..100f }
        val savedVerifiedIsDecimal = savedVerifiedHealth != null &&
            abs(savedVerifiedHealth - kotlin.math.round(savedVerifiedHealth)) >= 0.005f
        val sysfsIsDecimal = cachedDirectSysfs.healthPercent != null &&
            abs(cachedDirectSysfs.healthPercent!! - kotlin.math.round(cachedDirectSysfs.healthPercent!!)) >= 0.005f
        val savedVerifiedSource = prefs.getString("verified_bms_source", null)?.let {
            runCatching { HealthDataSource.valueOf(it) }.getOrNull()
        }
        val savedVerifiedDetail = prefs.getString("verified_bms_detail", "") ?: ""
        val legacyCoulombMah = prefs.getInt("coulomb_measured_full_mah", -1).takeIf { it in 1000..30000 }?.toFloat() ?: -1f
        val coulombFullMahFloat = prefs.getFloat("coulomb_measured_full_mah_f", legacyCoulombMah).takeIf { it in 1000f..30000f }
        val legacyBoundaryMah = prefs.getInt("boundary_calibrated_full_mah", -1).takeIf { it in 1000..30000 }?.toFloat() ?: -1f
        val boundaryFullMahFloat = prefs.getFloat("boundary_calibrated_full_mah_f", legacyBoundaryMah).takeIf { it in 1000f..30000f }
        val coulombFullMah = coulombFullMahFloat?.roundToInt()
        val boundaryFullMah = boundaryFullMahFloat?.roundToInt()
        val savedVerifiedFullMahFloat = prefs.getFloat(
            "verified_full_mah_f",
            prefs.getInt("verified_full_mah", -1).takeIf { it > 1000 }?.toFloat() ?: -1f
        ).takeIf { it > 1000f }
        val healthIntCode = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
        val hwCycles = hardwareCyclesPair?.first
        val cycleFadeRate = getCycleFadeRatePercent(spec)

        // Helper: compute ratio against rated capacity (or typical capacity ONLY when full > rated on typical-referenced gauges)
        fun capacityToHealthPct(fullMahF: Float, explicitHwDesignF: Float?, isHwDesign: Boolean): Float? {
            if (fullMahF <= 1000f) return null
            if (explicitHwDesignF != null && explicitHwDesignF > 1000f && isHwDesign) {
                val r = (fullMahF.toDouble() / explicitHwDesignF.toDouble()) * 100.0
                return if (r in 20.0..112.0) roundHealthPercent(r) else null
            }
            if (spec.ratedMah <= 1000) return null
            val denomMah = if (
                fullMahF > spec.ratedMah * 1.005f &&
                spec.typicalMah > spec.ratedMah &&
                fullMahF <= spec.typicalMah * 1.02f
            ) {
                spec.typicalMah.toDouble()
            } else {
                spec.ratedMah.toDouble()
            }
            val r = (fullMahF.toDouble() / denomMah) * 100.0
            return if (r in 20.0..112.0) roundHealthPercent(r) else null
        }

        val coulombFullLocked = prefs.getBoolean("coulomb_full_locked", false)
        val coulombBestDelta = prefs.getInt("coulomb_best_delta_pct", 0)
        val boundarySamples = prefs.getInt("boundary_sample_count", if (boundaryFullMahFloat != null) 1 else 0)
        val coulombProgress = when {
            coulombFullLocked -> 100
            coulombBestDelta > 0 -> (68 + ((coulombBestDelta - 25).coerceAtLeast(0) * 0.48f).toInt()).coerceIn(68, 96)
            coulombFullMahFloat != null -> 78
            else -> 0
        }
        val boundaryProgress = if (boundaryFullMahFloat != null) {
            (42 + (boundarySamples * 6)).coerceIn(48, 100)
        } else 0
        val liveGaugeProgress = if (liveExtrapolatedFullMahFloat != null) {
            (40 + liveGaugeSampleCount.coerceAtMost(30)).coerceIn(42, 72)
        } else 0

        // Returns (healthPct, calibrationProgress 0..100, calibrationLabel, source, detail)
        data class ResolvedHealth(
            val pct: Float,
            val calProgress: Int,
            val calLabel: String,
            val source: HealthDataSource,
            val detail: String
        )

        // Refine a coarse whole-integer BMS SOH (e.g., 99 from Samsung floor() or Android API 14/15)
        // using REAL hardware/calibrated capacity or device cycle-wear physics within [raw - 0.50, raw + 1.00).
        // Progress bar transparently shows calibration completeness until reaching 100%.
        fun refineCoarseIntegerHealth(
            rawPct: Float,
            source: HealthDataSource,
            detail: String,
            hwFullF: Float?,
            hwDesignF: Float?,
            isHwDesign: Boolean
        ): ResolvedHealth {
            val rounded = roundHealthPercent(rawPct.toDouble())
            val isCoarseInt = abs(rounded - kotlin.math.round(rounded)) < 0.005f
            if (!isCoarseInt) {
                return ResolvedHealth(rounded, 100, "Verified Exact • $detail", source, detail)
            }

            fun fitsCoarseBand(candidate: Float): Boolean {
                val inAsymWindow = candidate >= (rounded - 0.50f) && candidate < (rounded + 1.00f)
                val notFakeHundred = candidate < 99.99f || rounded >= 99.95f
                return inAsymWindow && notFakeHundred && abs(candidate - kotlin.math.round(candidate)) >= 0.005f
            }

            // 1. Matched hardware charge_full / charge_full_design pair (100% locked)
            if (hwFullF != null && hwDesignF != null && isHwDesign) {
                val ratioPct = capacityToHealthPct(hwFullF, hwDesignF, true)
                if (ratioPct != null && fitsCoarseBand(ratioPct)) {
                    val d = "$detail • FCC ${String.format(Locale.US, "%.0f", hwFullF)}/${hwDesignF.roundToInt()}"
                    return ResolvedHealth(ratioPct, 100, "Accuracy Calibrated • Hardware FCC", source, d)
                }
            }

            // 2. Hardware nominal full capacity (e.g., Samsung fg_fullcapnom / fg_fullcaprep) vs rated/typical
            if (hwFullF != null) {
                val ratioPct = capacityToHealthPct(hwFullF, null, false)
                if (ratioPct != null && fitsCoarseBand(ratioPct)) {
                    val d = "$detail • Nominal ${String.format(Locale.US, "%.0f", hwFullF)} mAh"
                    return ResolvedHealth(ratioPct, 90, "Calibrating precision • Nominal capacity", source, d)
                }
            }

            // 3. Calibrated multi-session coulomb measurement
            if (coulombFullMahFloat != null) {
                val ratioPct = capacityToHealthPct(coulombFullMahFloat, null, false)
                if (ratioPct != null && fitsCoarseBand(ratioPct)) {
                    val lbl = if (coulombProgress >= 100) "Accuracy Calibrated • Full Coulomb"
                        else "Calibrating • Charge to 100% to lock"
                    return ResolvedHealth(ratioPct, coulombProgress, lbl, source, "$detail • Coulomb")
                }
            }

            // 4. Multi-sample 1%-step boundary calibration
            if (boundaryFullMahFloat != null) {
                val ratioPct = capacityToHealthPct(boundaryFullMahFloat, null, false)
                if (ratioPct != null && fitsCoarseBand(ratioPct)) {
                    val lbl = if (boundaryProgress >= 100) "Accuracy Calibrated • Boundary Lock"
                        else "Calibrating • $boundarySamples/10 steps measured"
                    return ResolvedHealth(ratioPct, boundaryProgress, lbl, source, "$detail • 1%-Step")
                }
            }

            // 5. High-SOC live fuel gauge (only when BMS floored below 100%, e.g., 99)
            if (rounded < 99.95f && levelPct >= 25 && liveExtrapolatedFullMahFloat != null) {
                val ratioPct = capacityToHealthPct(liveExtrapolatedFullMahFloat, null, false)
                if (ratioPct != null && fitsCoarseBand(ratioPct)) {
                    return ResolvedHealth(
                        ratioPct,
                        liveGaugeProgress,
                        "Calibrating • Charge +25% for 100% lock",
                        source,
                        "$detail • Live Gauge"
                    )
                }
            }

            // 6. Real device cycle-wear physics estimate inside the hardware integer band
            //    (e.g., S25 Ultra 49 cycles -> 100 - 49*0.010 = 99.51% inside Samsung's floored 99 band!)
            if (rounded < 99.95f && hwCycles != null && hwCycles > 0f) {
                val wearPct = roundHealthPercent(100.0 - (hwCycles.toDouble() * cycleFadeRate))
                if (fitsCoarseBand(wearPct)) {
                    return ResolvedHealth(
                        wearPct,
                        55,
                        "Calibrating • Use or charge +25% to refine",
                        source,
                        "$detail • ${hwCycles.toInt()} cycles"
                    )
                }
            }

            // Still waiting for calibration samples (keep clean decimal, progress shows real status)
            val fallbackProgress = if (rounded >= 99.95f) 100 else 30.coerceAtLeast(liveGaugeProgress.coerceAtMost(45))
            val fallbackLabel = if (rounded >= 99.95f) "Accuracy Verified • $detail"
                else "Calibrating • Charge +25% for exact lock"
            return ResolvedHealth(rounded, fallbackProgress, fallbackLabel, source, detail)
        }

        val resolvedHealthObj: ResolvedHealth = when {
            cachedPrivilegedBms.healthPercent != null -> {
                val privIsDecimal = abs(cachedPrivilegedBms.healthPercent!! - kotlin.math.round(cachedPrivilegedBms.healthPercent!!)) >= 0.005f
                if (!privIsDecimal && savedVerifiedIsDecimal &&
                    savedVerifiedHealth!! >= cachedPrivilegedBms.healthPercent!! - 0.50f &&
                    savedVerifiedHealth < cachedPrivilegedBms.healthPercent!! + 1.00f
                ) {
                    ResolvedHealth(
                        savedVerifiedHealth,
                        100,
                        "Verified Exact • $savedVerifiedDetail",
                        savedVerifiedSource ?: HealthDataSource.SHIZUKU_BMS,
                        savedVerifiedDetail
                    )
                } else {
                    refineCoarseIntegerHealth(
                        rawPct = cachedPrivilegedBms.healthPercent!!,
                        source = cachedPrivilegeSource ?: HealthDataSource.SHIZUKU_BMS,
                        detail = cachedPrivilegedBms.sourceDetail,
                        hwFullF = cachedPrivilegedBms.fullChargeMahFloat ?: cachedDirectSysfs.fullChargeMahFloat ?: savedVerifiedFullMahFloat,
                        hwDesignF = cachedPrivilegedBms.designCapacityMahFloat ?: cachedDirectSysfs.designCapacityMahFloat,
                        isHwDesign = cachedPrivilegedBms.isDesignCapacityHardware || cachedDirectSysfs.isDesignCapacityHardware
                    )
                }
            }
            // Do NOT let a coarse integer BatteryManager.getIntProperty(10) overwrite a verified decimal BMS reading!
            savedVerifiedIsDecimal && savedVerifiedSource != null -> ResolvedHealth(
                savedVerifiedHealth!!,
                100,
                "Verified Exact • $savedVerifiedDetail",
                savedVerifiedSource,
                savedVerifiedDetail
            )
            sysfsIsDecimal -> ResolvedHealth(
                cachedDirectSysfs.healthPercent!!,
                100,
                "Verified Exact • ${cachedDirectSysfs.sourceDetail}",
                HealthDataSource.SYSFS_KERNEL,
                cachedDirectSysfs.sourceDetail
            )
            directHalSoh != null -> refineCoarseIntegerHealth(
                rawPct = directHalSoh,
                source = HealthDataSource.ANDROID_HAL,
                detail = "BatteryManager STATE_OF_HEALTH",
                hwFullF = cachedDirectSysfs.fullChargeMahFloat ?: savedVerifiedFullMahFloat,
                hwDesignF = cachedDirectSysfs.designCapacityMahFloat,
                isHwDesign = cachedDirectSysfs.isDesignCapacityHardware
            )
            intentBmsSoh != null -> refineCoarseIntegerHealth(
                rawPct = intentBmsSoh,
                source = HealthDataSource.ANDROID_HAL,
                detail = "OEM Battery Broadcast BMS",
                hwFullF = cachedDirectSysfs.fullChargeMahFloat ?: savedVerifiedFullMahFloat,
                hwDesignF = cachedDirectSysfs.designCapacityMahFloat,
                isHwDesign = cachedDirectSysfs.isDesignCapacityHardware
            )
            cachedDirectSysfs.healthPercent != null -> refineCoarseIntegerHealth(
                rawPct = cachedDirectSysfs.healthPercent!!,
                source = HealthDataSource.SYSFS_KERNEL,
                detail = cachedDirectSysfs.sourceDetail,
                hwFullF = cachedDirectSysfs.fullChargeMahFloat ?: savedVerifiedFullMahFloat,
                hwDesignF = cachedDirectSysfs.designCapacityMahFloat,
                isHwDesign = cachedDirectSysfs.isDesignCapacityHardware
            )
            savedVerifiedHealth != null && savedVerifiedSource != null -> refineCoarseIntegerHealth(
                rawPct = savedVerifiedHealth,
                source = savedVerifiedSource,
                detail = savedVerifiedDetail,
                hwFullF = savedVerifiedFullMahFloat,
                hwDesignF = cachedDirectSysfs.designCapacityMahFloat,
                isHwDesign = cachedDirectSysfs.isDesignCapacityHardware
            )
            coulombFullMahFloat != null -> {
                val pct = roundHealthPercent((coulombFullMahFloat.toDouble() / spec.ratedMah.toDouble()) * 100.0)
                    .coerceIn(20f, 100f)
                val lbl = if (coulombProgress >= 100) "Accuracy Calibrated • Full Coulomb"
                    else "Calibrating • Charge to 100% to lock"
                ResolvedHealth(
                    pct,
                    coulombProgress,
                    lbl,
                    HealthDataSource.COULOMB_COUNTER,
                    "Full Charge ${String.format(Locale.US, "%.1f", coulombFullMahFloat)} / ${spec.ratedMah} mAh"
                )
            }
            boundaryFullMahFloat != null -> {
                val pct = roundHealthPercent((boundaryFullMahFloat.toDouble() / spec.ratedMah.toDouble()) * 100.0)
                    .coerceIn(20f, 100f)
                val lbl = if (boundaryProgress >= 100) "Accuracy Calibrated • Boundary Lock"
                    else "Calibrating • $boundarySamples/10 steps measured"
                ResolvedHealth(
                    pct,
                    boundaryProgress,
                    lbl,
                    HealthDataSource.LIVE_FUEL_GAUGE,
                    "1%-Step Calibrated (${String.format(Locale.US, "%.1f", boundaryFullMahFloat)} mAh)"
                )
            }
            liveExtrapolatedFullMahFloat != null -> {
                val rawFuelPct = roundHealthPercent((liveExtrapolatedFullMahFloat.toDouble() / spec.ratedMah.toDouble()) * 100.0)
                    .coerceIn(20f, 100f)
                if (rawFuelPct >= 99.7f && hwCycles != null && hwCycles > 60f) {
                    val cyclePct = roundHealthPercent(100.0 - (hwCycles.toDouble() * cycleFadeRate)).coerceIn(50f, 99.5f)
                    ResolvedHealth(
                        cyclePct,
                        58,
                        "Calibrating • Charge +25% to refine",
                        HealthDataSource.CYCLE_CALIBRATED,
                        "Calibrated from ${String.format(Locale.US, "%.1f", hwCycles)} cycles"
                    )
                } else {
                    ResolvedHealth(
                        rawFuelPct,
                        liveGaugeProgress,
                        "Calibrating • Charge +25% to reach 100%",
                        HealthDataSource.LIVE_FUEL_GAUGE,
                        "Live Fuel Gauge (${String.format(Locale.US, "%.1f", liveExtrapolatedFullMahFloat)} mAh)"
                    )
                }
            }
            hwCycles != null -> {
                val cyclePct = roundHealthPercent(100.0 - (hwCycles.toDouble() * cycleFadeRate)).coerceIn(50f, 100f)
                ResolvedHealth(
                    cyclePct,
                    55,
                    "Calibrating • Charge +25% to refine",
                    HealthDataSource.CYCLE_CALIBRATED,
                    "Derived from ${String.format(Locale.US, "%.1f", hwCycles)} cycles"
                )
            }
            else -> {
                val fallbackPct = when (healthIntCode) {
                    BatteryManager.BATTERY_HEALTH_GOOD -> 100f
                    BatteryManager.BATTERY_HEALTH_DEAD -> 74f
                    else -> 92f
                }
                ResolvedHealth(
                    fallbackPct,
                    20,
                    "Calibrating • Reading battery usage",
                    HealthDataSource.SYSTEM_STATUS,
                    "OS Health Status"
                )
            }
        }

        val resolvedHealthPct = resolvedHealthObj.pct
        val resolvedCalProgress = resolvedHealthObj.calProgress
        val resolvedCalLabel = resolvedHealthObj.calLabel
        val resolvedHealthSource = resolvedHealthObj.source
        val resolvedHealthDetail = resolvedHealthObj.detail

        val rawBmsEvidence = buildList {
            cachedPrivilegedBms.healthPercent?.let {
                add("BMS=${String.format(Locale.US, if (it % 1f == 0f) "%.0f" else "%.2f", it)}%")
            }
            directHalSoh?.let {
                add("HAL=${String.format(Locale.US, if (it % 1f == 0f) "%.0f" else "%.2f", it)}%")
            }
            cachedDirectSysfs.healthPercent?.let {
                add("Sysfs=${String.format(Locale.US, if (it % 1f == 0f) "%.0f" else "%.2f", it)}%")
            }
            val anyHwFull = cachedPrivilegedBms.fullChargeMahFloat ?: cachedDirectSysfs.fullChargeMahFloat ?: savedVerifiedFullMahFloat
            anyHwFull?.let { add("FCC=${String.format(Locale.US, "%.0f", it)}mAh") }
            coulombFullMahFloat?.let { add("Coul=${String.format(Locale.US, "%.0f", it)}mAh") }
            liveExtrapolatedFullMahFloat?.let { add("Live=${String.format(Locale.US, "%.0f", it)}mAh") }
            add("Rated=${spec.ratedMah}")
        }.joinToString(" • ")

        val isExplicitZeroHw = hardwareCyclesPair == null && (
            cachedPrivilegedBms.diagnosticNote == "STICKY_EXPLICIT_ZERO" ||
                (hasBatteryStatsPerm &&
                    intent.extras?.containsKey("android.os.extra.CYCLE_COUNT") == true &&
                    intent.getIntExtra("android.os.extra.CYCLE_COUNT", -1) == 0)
            )

        val (finalCycles, isExactCycleHw, finalCycleLabel) = when {
            hardwareCyclesPair != null ->
                Triple(hardwareCyclesPair.first, true, hardwareCyclesPair.second)
            isExplicitZeroHw ->
                Triple(0f, true, "Hardware BMS Confirmed (0 Cycles)")
            else -> {
                val capacityFadePct = (100f - resolvedHealthPct).coerceAtLeast(0f)
                val estimatedWearCycles = if (capacityFadePct < 0.35f) {
                    incrementalCycles
                } else {
                    (capacityFadePct * 48f) + incrementalCycles
                }
                val label = when {
                    capacityFadePct < 0.35f && incrementalCycles < 0.1f && isSamsung && !hasBatteryStatsPerm ->
                        "OS Restricted • Connect Shizuku"
                    capacityFadePct < 0.35f && incrementalCycles < 0.1f ->
                        "Locked by OS • Connect Shizuku"
                    else ->
                        "Wear Model (Verify Shizuku for Exact)"
                }
                Triple(estimatedWearCycles, false, label)
            }
        }

        val estimatedFullMah = cachedPrivilegedBms.fullChargeMah
            ?: cachedDirectSysfs.fullChargeMah
            ?: prefs.getInt("verified_full_mah", -1).takeIf { it > 1000 }
            ?: coulombFullMah
            ?: boundaryFullMah
            ?: liveExtrapolatedFullMah
            ?: ((resolvedHealthPct / 100f) * spec.ratedMah).roundToInt()

        val chargerReport = if (_chargerInspectorEnabled.value) {
            activeChargerAnalysis
        } else {
            ChargerSafetyReport()
        }

        val healthStatusText = mapHealthStatusText(healthIntCode, resolvedHealthPct)
        val shizukuStatus = ShizukuHardwareBridge.getStatus(appContext)
        val needsUnlock = !resolvedHealthSource.isDirectBmsVerified || !isExactCycleHw

        // Real-Time Manufacture Date & Activation Date Resolution (NO fake ROM Build.TIME fallback!)
        val savedMfgSec = prefs.getLong("verified_mfg_sec", -1L).takeIf { it in 1_500_000_000L..2_200_000_000L }
        val savedMfgSrc = prefs.getString("verified_mfg_src", "") ?: ""
        val (mfgEpoch, mfgSource) = when {
            cachedPrivilegedBms.manufacturingDateEpochSec != null ->
                cachedPrivilegedBms.manufacturingDateEpochSec!! to cachedPrivilegedBms.manufacturingDateSource.ifBlank { "Hardware BMS" }
            directHalMfgSec != null ->
                directHalMfgSec to "Android HAL Chip"
            cachedDirectSysfs.manufacturingDateEpochSec != null ->
                cachedDirectSysfs.manufacturingDateEpochSec!! to cachedDirectSysfs.manufacturingDateSource.ifBlank { "Factory EFS" }
            savedMfgSec != null ->
                savedMfgSec to savedMfgSrc.ifBlank { "Verified BMS" }
            cachedSystemMfgPair != null ->
                cachedSystemMfgPair!!
            else ->
                null to ""
        }

        val savedFirstUseSec = prefs.getLong("verified_first_use_sec", -1L).takeIf { it in 1_500_000_000L..2_200_000_000L }
        val savedFirstUseSrc = prefs.getString("verified_first_use_src", "") ?: ""
        val (firstUseEpoch, firstUseSource) = when {
            cachedPrivilegedBms.firstUsageDateEpochSec != null ->
                cachedPrivilegedBms.firstUsageDateEpochSec!! to cachedPrivilegedBms.firstUsageDateSource.ifBlank { "BMS First Use" }
            directHalFirstUseSec != null ->
                directHalFirstUseSec to "Android HAL Activation"
            cachedDirectSysfs.firstUsageDateEpochSec != null ->
                cachedDirectSysfs.firstUsageDateEpochSec!! to cachedDirectSysfs.firstUsageDateSource.ifBlank { "Factory EFS" }
            savedFirstUseSec != null ->
                savedFirstUseSec to savedFirstUseSrc.ifBlank { "Verified BMS" }
            cachedSystemActivationPair != null ->
                cachedSystemActivationPair!!
            else -> null to ""
        }

        val lastSysDump = prefs.getLong("sysdump_timestamp_ms", -1L).takeIf { it > 0L }
        val diagSummary = lastBmsDiagnosticSummary.ifBlank {
            when {
                isExactCycleHw -> "Verified via $finalCycleLabel"
                shizukuStatus == ShizukuStatus.READY -> "Shizuku Ready • Tap Sync to pull BMS registers"
                hasBatteryStatsPerm -> "BATTERY_STATS Granted • Tap Sync to refresh"
                else -> "OS hides S25 Ultra BMS registers • Connect Shizuku or *#9900# log"
            }
        }

        _snapshot.value = BatterySnapshot(
            levelPercent = levelPct,
            isCharging = isCharging,
            isFull = isFull,
            chargerLabel = chargerLabel,
            wattsLive = emaWatts,
            wattsPeakSession = peakChargingWatts,
            wattsHistory = synchronized(wattsHistoryDeque) { wattsHistoryDeque.toList() },
            voltageVolts = effectiveVoltage,
            currentMa = currentMaSigned,
            temperatureCelsius = tempC,
            healthPercent = resolvedHealthPct,
            healthCalibrationProgress = resolvedCalProgress,
            healthCalibrationLabel = resolvedCalLabel,
            healthStatusText = healthStatusText,
            healthSource = resolvedHealthSource,
            healthSourceDetail = resolvedHealthDetail,
            rawBmsHealthEvidence = rawBmsEvidence,
            cycleCount = finalCycles,
            isCycleExactHardware = isExactCycleHw,
            cycleSourceLabel = finalCycleLabel,
            ratedCapacityMah = spec.ratedMah,
            typicalCapacityMah = spec.typicalMah,
            estimatedFullCapacityMah = estimatedFullMah,
            remainingChargeMah = remainingMah,
            technology = tech,
            manufacturingDateEpochSec = mfgEpoch,
            firstUsageDateEpochSec = firstUseEpoch,
            manufacturingDateSource = mfgSource,
            activationDateSource = firstUseSource,
            chargingPolicy = cachedPrivilegedBms.chargingPolicy ?: directHalPolicy,
            deviceDisplayName = spec.marketingName,
            rawModelCode = Build.MODEL ?: "",
            isSamsungDevice = isSamsung,
            isDualCellActive = isDualCellActive,
            detectedCurrentUnitLabel = unitLabel,
            shizukuStatus = shizukuStatus,
            hasBatteryStatsPermission = hasBatteryStatsPerm,
            isRestrictedNeedsUnlock = needsUnlock,
            lastSysDumpTimestampMs = lastSysDump,
            isChargerInspectorEnabled = _chargerInspectorEnabled.value,
            chargerSafety = chargerReport,
            bmsDiagnosticSummary = diagSummary,
            isCycleHardwareConfirmedZero = isExplicitZeroHw,
            rootStatus = ShizukuHardwareBridge.getRootStatus()
        )
    }

    private fun readSystemProperty(key: String): String? {
        return runCatching {
            val spClass = Class.forName("android.os.SystemProperties")
            val getMethod = spClass.getMethod("get", String::class.java)
            (getMethod.invoke(null, key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun resolveSystemManufactureDate(): Pair<Long, String>? {
        val mfgPropKeys = listOf(
            "ril.rfcal_date" to "Samsung RF Cal",
            "ro.ril.rfcal_date" to "Samsung RF Cal",
            "persist.ril.rfcal_date" to "Samsung RF Cal",
            "ro.boot.rfcal_date" to "Hardware RF Cal",
            "ro.vendor.oplus.manufacture_date" to "OnePlus Hardware",
            "ro.oplus.manufacture_date" to "OnePlus Hardware",
            "persist.vendor.oplus.battery.mfg_date" to "OnePlus BMS",
            "ro.boot.pcb_date" to "Factory PCB Date",
            "ro.vendor.oplus.pcb_date" to "Factory PCB Date",
            "ro.boot.mfg_date" to "Factory Hardware",
            "ro.boot.manufacture_date" to "Factory Hardware"
        )
        for ((k, label) in mfgPropKeys) {
            val raw = readSystemProperty(k)
            val epoch = BmsDumpAndSysfsParser.parseFlexibleDateToEpochSec(raw)
            if (epoch != null) return epoch to label
        }
        return null
    }

    private fun resolveSystemActivationDate(): Pair<Long, String>? {
        val bootKeys = listOf(
            "persist.sys.first_boot_time",
            "ro.runtime.firstboot",
            "persist.vendor.oplus.first_boot_time"
        )
        for (k in bootKeys) {
            val raw = readSystemProperty(k)
            val epoch = BmsDumpAndSysfsParser.parseFlexibleDateToEpochSec(raw)
            if (epoch != null) return epoch to "System First Boot"
        }

        // Works WITHOUT Shizuku or Root on any ROM (including Global-converted OnePlus 13):
        // find earliest user-installed or updated system app install timestamp != firmware Build.TIME
        val buildSec = Build.TIME / 1000L
        val nowSec = System.currentTimeMillis() / 1000L
        val pm = appContext.packageManager
        var earliestAppSec: Long? = null

        val installed = runCatching { pm.getInstalledPackages(0) }.getOrDefault(emptyList())
        for (pkgInfo in installed) {
            val appFlags = pkgInfo.applicationInfo?.flags ?: 0
            val isUserApp = (appFlags and ApplicationInfo.FLAG_SYSTEM) == 0
            val isUpdatedSystem = (appFlags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (!isUserApp && !isUpdatedSystem) continue

            val firstInstallSec = pkgInfo.firstInstallTime / 1000L
            if (firstInstallSec !in 1_577_836_800L..(nowSec + 86_400L)) continue
            if (abs(firstInstallSec - buildSec) <= 3_600L) continue

            if (earliestAppSec == null || firstInstallSec < earliestAppSec) {
                earliestAppSec = firstInstallSec
            }
        }
        return earliestAppSec?.let { it to "Device First Setup" }
    }

    private fun readDirectVoltageMicrovolts(): Long? {
        val paths = listOf(
            "/sys/class/power_supply/battery/voltage_now",
            "/sys/class/power_supply/bms/voltage_now"
        )
        for (p in paths) {
            val uv = runCatching {
                val f = File(p)
                if (f.exists() && f.canRead()) f.readText().trim().toLongOrNull() else null
            }.getOrNull()
            if (uv != null && uv > 2_000_000L) return uv
        }
        return null
    }

    private fun readDirectCurrentRaw(): Long? {
        val paths = listOf(
            "/sys/class/power_supply/battery/current_now",
            "/sys/class/power_supply/bms/current_now"
        )
        for (p in paths) {
            val raw = runCatching {
                val f = File(p)
                if (f.exists() && f.canRead()) f.readText().trim().toLongOrNull() else null
            }.getOrNull()
            if (raw != null && raw != 0L) return raw
        }
        return null
    }

    private fun normalizeCurrentToMa(
        rawCurrent: Long,
        isCharging: Boolean,
        isFull: Boolean,
        plugged: Int,
        isScreenOn: Boolean
    ): Pair<Float, String> {
        if (rawCurrent == 0L) return 0f to "Auto"
        val absRaw = abs(rawCurrent)

        val unitMode = _currentUnitMode.value
        val useMicroAmps: Boolean = when (unitMode) {
            CurrentUnitMode.MICROAMPS -> true
            CurrentUnitMode.MILLIAMPS -> false
            CurrentUnitMode.AUTO -> {
                if (absRaw >= 15_000L) {
                    if (prefs.getString("learned_current_unit", null) != "UA") {
                        prefs.edit().putString("learned_current_unit", "UA").apply()
                    }
                    true
                } else {
                    val learned = prefs.getString("learned_current_unit", null)
                    if (learned == "UA") {
                        true
                    } else {
                        if (isScreenOn && plugged == 0 && absRaw in 40L..4_500L && learned != "MA") {
                            prefs.edit().putString("learned_current_unit", "MA").apply()
                        }
                        false
                    }
                }
            }
        }

        val magnitudeMa = if (useMicroAmps) absRaw / 1000f else absRaw.toFloat()
        val signedMa = when {
            isFull && magnitudeMa < 65f -> 0f
            isCharging -> magnitudeMa
            plugged == 0 -> -magnitudeMa
            else -> if (rawCurrent >= 0) magnitudeMa else -magnitudeMa
        }
        val label = when (unitMode) {
            CurrentUnitMode.MICROAMPS -> "μA (Manual)"
            CurrentUnitMode.MILLIAMPS -> "mA (Manual)"
            CurrentUnitMode.AUTO -> if (useMicroAmps) "Auto (μA)" else "Auto (mA)"
        }
        return signedMa to label
    }

    private fun readBundleNumericExtra(extras: Bundle, key: String): Float? {
        if (!extras.containsKey(key)) return null
        val intVal = extras.getInt(key, Int.MIN_VALUE)
        if (intVal != Int.MIN_VALUE) return intVal.toFloat()
        val longVal = extras.getLong(key, Long.MIN_VALUE)
        if (longVal != Long.MIN_VALUE) return longVal.toFloat()
        val doubleVal = extras.getDouble(key, Double.NaN)
        if (!doubleVal.isNaN()) return doubleVal.toFloat()
        val floatVal = extras.getFloat(key, Float.NaN)
        if (!floatVal.isNaN()) return floatVal
        val strVal = extras.getString(key)
        return strVal?.toFloatOrNull()
    }

    private fun extractCycleCountFromIntent(intent: Intent): Float? {
        val std = intent.getIntExtra("android.os.extra.CYCLE_COUNT", -1)
        if (std > 0 && BmsDumpAndSysfsParser.isValidCycleValue(std.toFloat())) return std.toFloat()

        val extras = intent.extras ?: return null
        val candidateKeys = listOf("cycle_count", "battery_cycle", "mCycleCount", "sec_cycle_count")
        for (key in candidateKeys) {
            val num = readBundleNumericExtra(extras, key)
            if (BmsDumpAndSysfsParser.isValidCycleValue(num)) return num
        }
        return null
    }

    private fun extractOemHealthFromIntent(intent: Intent): Float? {
        val extras = intent.extras ?: return null
        val candidateKeys = listOf(
            "bsoh",
            "mSavedBatteryBsoh",
            "asoc",
            "mSavedBatteryAsoc",
            "state_of_health",
            "battery_soh"
        )
        for (key in candidateKeys) {
            val num = readBundleNumericExtra(extras, key)?.toDouble() ?: continue
            val norm = when {
                num in 15.0..110.0 -> roundHealthPercent(num)
                num in 150.0..1100.0 -> roundHealthPercent(num / 10.0)
                num in 1500.0..11000.0 -> roundHealthPercent(num / 100.0)
                else -> null
            }
            if (norm != null) return norm
        }
        return null
    }

    private fun resolveChargerLabel(
        plugged: Int,
        isCharging: Boolean,
        isFull: Boolean,
        watts: Float,
        protocolType: String
    ): String {
        if (isFull && plugged != 0) return "Fully Charged"
        if (!isCharging && plugged == 0) return "Discharging"

        return when (plugged) {
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> {
                if (protocolType.contains("Fast", ignoreCase = true) || watts >= 11f) {
                    "Fast Wireless Charging"
                } else {
                    "Wireless Charging"
                }
            }
            BatteryManager.BATTERY_PLUGGED_USB -> {
                if (protocolType.contains("PD", ignoreCase = true) &&
                    !protocolType.contains("Non-PD", ignoreCase = true)
                ) {
                    "USB-PD Fast Charging"
                } else {
                    "USB Port Charging"
                }
            }
            BatteryManager.BATTERY_PLUGGED_AC -> {
                when {
                    protocolType.contains("Negotiating Handshake", ignoreCase = true) -> "Detecting Charger..."
                    protocolType.contains("Super Fast 2.0", ignoreCase = true) -> "Super Fast Charging 2.0"
                    protocolType.contains("Super Fast", ignoreCase = true) -> "Super Fast Charging"
                    protocolType.contains("SUPERVOOC", ignoreCase = true) -> "SUPERVOOC Fast Charging"
                    protocolType.contains("HyperCharge", ignoreCase = true) -> "HyperCharge Fast Charging"
                    protocolType.contains("AFC", ignoreCase = true) ||
                        protocolType.contains("Quick Charge", ignoreCase = true) -> "Fast Charging (Non-PD)"
                    protocolType.contains("USB-PD", ignoreCase = true) &&
                        !protocolType.contains("Non-PD", ignoreCase = true) -> "USB-PD Fast Charging"
                    protocolType.contains("Non-PD Standard", ignoreCase = true) -> "Standard AC Charging"
                    else -> if (watts >= 18f) "Fast Charging" else "AC Charging"
                }
            }
            else -> if (isCharging) "Charging" else "Connected"
        }
    }

    private fun mapHealthStatusText(healthCode: Int, healthPercent: Float): String {
        if (healthCode == BatteryManager.BATTERY_HEALTH_OVERHEAT) return "Overheat"
        if (healthCode == BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE) return "Over Voltage"
        if (healthCode == BatteryManager.BATTERY_HEALTH_COLD) return "Cold"

        return when {
            healthPercent >= 95f -> "Excellent"
            healthPercent >= 87f -> "Good"
            healthPercent >= 80f -> "Fair"
            else -> "Service Recommended"
        }
    }

    private fun loadThemeMode(): ThemeMode {
        val raw = prefs.getString("theme_mode", ThemeMode.DARK.name) ?: ThemeMode.DARK.name
        return runCatching { ThemeMode.valueOf(raw) }.getOrDefault(ThemeMode.DARK)
    }

    private fun loadColorPalette(): AppColorPalette {
        val raw = prefs.getString("app_color_palette", AppColorPalette.EMERALD_OCEAN.name)
            ?: AppColorPalette.EMERALD_OCEAN.name
        return runCatching { AppColorPalette.valueOf(raw) }.getOrDefault(AppColorPalette.EMERALD_OCEAN)
    }

    private fun loadCurrentUnitMode(): CurrentUnitMode {
        val raw = prefs.getString("current_unit_mode", CurrentUnitMode.AUTO.name) ?: CurrentUnitMode.AUTO.name
        return runCatching { CurrentUnitMode.valueOf(raw) }.getOrDefault(CurrentUnitMode.AUTO)
    }

    private fun loadCellConfigMode(): CellConfigMode {
        val raw = prefs.getString("cell_config_mode", CellConfigMode.AUTO.name) ?: CellConfigMode.AUTO.name
        return runCatching { CellConfigMode.valueOf(raw) }.getOrDefault(CellConfigMode.AUTO)
    }
}
