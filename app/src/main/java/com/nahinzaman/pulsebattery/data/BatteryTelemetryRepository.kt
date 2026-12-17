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
        smoothedLiveFuelGaugeFullMah = -1f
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
        refreshLiveTelemetry()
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

            val soh = read(ShizukuHardwareBridge.PROP_STATE_OF_HEALTH)?.takeIf { it in 1L..110L }?.toFloat()?.coerceAtMost(100f)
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
        metrics.healthPercent?.let {
            editor.putFloat("verified_bms_health_pct", it)
            editor.putString("verified_bms_source", source.name)
            editor.putString("verified_bms_detail", metrics.sourceDetail)
        }
        metrics.cycleCount?.takeIf { BmsDumpAndSysfsParser.isValidCycleValue(it) }?.let {
            editor.putFloat("verified_bms_cycles", it)
            if (resetIncrementalCycles) {
                editor.putFloat("incremental_charged_pct_since_verify", 0f)
            }
        }
        metrics.fullChargeMah?.let { editor.putInt("verified_full_mah", it) }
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
        val pct = if (level >= 0) ((level * 100f) / scale).roundToInt() else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250) / 10f
        val isChargingOrFull = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL || plugged != 0

        val chargeCounterUah = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val currentCounterMah = if (chargeCounterUah > 100_000L) {
            val base = chargeCounterUah / 1000f
            val cellAdjusted = if (isDualCell && base < spec.ratedMah * 0.62f) base * 2f else base
            val thermalFactor = if (tempC < 20f) 1f + ((20f - tempC).coerceAtMost(18f) * 0.005f) else 1f
            cellAdjusted * thermalFactor
        } else null

        if (pct in 1..100) {
            if (lastKnownLevelForCycles in 1..100 && pct != lastKnownLevelForCycles) {
                val delta = pct - lastKnownLevelForCycles
                if (delta in 1..25) {
                    val prev = prefs.getFloat("incremental_charged_pct_since_verify", 0f)
                    prefs.edit().putFloat("incremental_charged_pct_since_verify", prev + delta.toFloat()).apply()
                }
                if (abs(delta) == 1 && pct >= 18 && currentCounterMah != null) {
                    val boundarySoc = if (delta > 0) pct.toFloat() else (pct + 1).toFloat()
                    val exactFullMah = ((currentCounterMah / boundarySoc) * 100f).roundToInt()
                    val minValid = (spec.ratedMah * 0.40f).toInt()
                    val maxValid = (spec.ratedMah * 1.14f).toInt()
                    if (exactFullMah in minValid..maxValid) {
                        val prevBoundary = prefs.getInt("boundary_calibrated_full_mah", -1)
                        val blended = if (prevBoundary in minValid..maxValid) {
                            ((prevBoundary * 0.65f) + (exactFullMah * 0.35f)).roundToInt()
                        } else exactFullMah
                        prefs.edit().putInt("boundary_calibrated_full_mah", blended).apply()
                    }
                }
            }
            lastKnownLevelForCycles = pct
        }

        if (currentCounterMah != null && pct in 1..100) {
            if (status == BatteryManager.BATTERY_STATUS_FULL && pct == 100) {
                val fullMah = currentCounterMah.roundToInt()
                if (fullMah in (spec.ratedMah * 0.40f).toInt()..(spec.ratedMah * 1.14f).toInt()) {
                    prefs.edit().putInt("coulomb_measured_full_mah", fullMah).apply()
                }
            }

            val effectiveCounterUah = (currentCounterMah * 1000f).toLong()
            if (isChargingOrFull) {
                if (chargeSessionStartLevel < 0 || chargeSessionStartCounterUah <= 0L || pct < chargeSessionStartLevel) {
                    chargeSessionStartLevel = pct
                    chargeSessionStartCounterUah = effectiveCounterUah
                } else {
                    val deltaLevel = pct - chargeSessionStartLevel
                    val deltaMah = (effectiveCounterUah - chargeSessionStartCounterUah) / 1000f
                    if (deltaLevel >= 25 && deltaMah > 300f) {
                        val extrapolatedFullMah = ((deltaMah / deltaLevel.toFloat()) * 100f).roundToInt()
                        if (extrapolatedFullMah in (spec.ratedMah * 0.40f).toInt()..(spec.ratedMah * 1.14f).toInt()) {
                            prefs.edit().putInt("coulomb_measured_full_mah", extrapolatedFullMah).apply()
                        }
                    }
                }
            } else {
                chargeSessionStartLevel = -1
                chargeSessionStartCounterUah = -1L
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
        val levelPct = ((levelRaw * 100f) / scaleRaw).roundToInt().coerceIn(0, 100)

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
        val remainingMah = if (chargeCounterUah > 50_000L) {
            val rawMah = (chargeCounterUah / 1000L).toInt()
            if (isDualCellActive && rawMah < (spec.ratedMah * 0.62f)) rawMah * 2 else rawMah
        } else null

        val minSocForLiveEst = if (smoothedLiveFuelGaugeFullMah < 0f) 10 else 20
        val liveExtrapolatedFullMah: Int? = if (remainingMah != null && levelPct >= minSocForLiveEst) {
            val thermalFactor = if (tempC < 20f) 1f + ((20f - tempC).coerceAtMost(18f) * 0.0045f) else 1f
            // Account for integer SoC quantization bias (midpoint +0.50% discharging vs +0.25% charging)
            val effectiveSoc = when {
                levelPct >= 100 -> 100f
                isCharging -> levelPct + 0.25f
                else -> levelPct + 0.50f
            }
            val rawEstFull = ((remainingMah * thermalFactor) / effectiveSoc) * 100f
            val minValid = spec.ratedMah * 0.40f
            val maxValid = spec.ratedMah * 1.15f
            if (rawEstFull in minValid..maxValid) {
                val smoothAlpha = if (isCharging && abs(currentMaSigned) > 1500f) 0.08f else 0.14f
                smoothedLiveFuelGaugeFullMah = if (smoothedLiveFuelGaugeFullMah < 0f) {
                    rawEstFull
                } else {
                    (smoothAlpha * rawEstFull) + ((1f - smoothAlpha) * smoothedLiveFuelGaugeFullMah)
                }
                smoothedLiveFuelGaugeFullMah.roundToInt()
            } else null
        } else if (smoothedLiveFuelGaugeFullMah > 0f) {
            smoothedLiveFuelGaugeFullMah.roundToInt()
        } else null

        val directHalSoh = runCatching {
            batteryManager.getIntProperty(ShizukuHardwareBridge.PROP_STATE_OF_HEALTH)
        }.getOrNull()?.takeIf { it in 1..110 }?.toFloat()?.coerceAtMost(100f)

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
        val savedVerifiedSource = prefs.getString("verified_bms_source", null)?.let {
            runCatching { HealthDataSource.valueOf(it) }.getOrNull()
        }
        val savedVerifiedDetail = prefs.getString("verified_bms_detail", "") ?: ""
        val coulombFullMah = prefs.getInt("coulomb_measured_full_mah", -1).takeIf { it in 1000..30000 }
        val boundaryFullMah = prefs.getInt("boundary_calibrated_full_mah", -1).takeIf { it in 1000..30000 }
        val healthIntCode = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
        val hwCycles = hardwareCyclesPair?.first

        val (resolvedHealthPct, resolvedHealthSource, resolvedHealthDetail) = when {
            cachedPrivilegedBms.healthPercent != null -> Triple(
                cachedPrivilegedBms.healthPercent!!,
                cachedPrivilegeSource ?: HealthDataSource.SHIZUKU_BMS,
                cachedPrivilegedBms.sourceDetail
            )
            directHalSoh != null -> Triple(
                directHalSoh,
                HealthDataSource.ANDROID_HAL,
                "BatteryManager STATE_OF_HEALTH"
            )
            intentBmsSoh != null -> Triple(
                intentBmsSoh,
                HealthDataSource.ANDROID_HAL,
                "OEM Battery Broadcast BMS"
            )
            cachedDirectSysfs.healthPercent != null -> Triple(
                cachedDirectSysfs.healthPercent!!,
                HealthDataSource.SYSFS_KERNEL,
                cachedDirectSysfs.sourceDetail
            )
            savedVerifiedHealth != null && savedVerifiedSource != null -> Triple(
                savedVerifiedHealth,
                savedVerifiedSource,
                savedVerifiedDetail
            )
            coulombFullMah != null -> {
                val pct = ((coulombFullMah.toFloat() / spec.ratedMah.toFloat()) * 100f).coerceIn(20f, 100f)
                Triple(pct, HealthDataSource.COULOMB_COUNTER, "Full Charge $coulombFullMah / ${spec.ratedMah} mAh")
            }
            boundaryFullMah != null -> {
                val pct = ((boundaryFullMah.toFloat() / spec.ratedMah.toFloat()) * 100f).coerceIn(20f, 100f)
                Triple(pct, HealthDataSource.LIVE_FUEL_GAUGE, "1%-Step Calibrated ($boundaryFullMah mAh)")
            }
            liveExtrapolatedFullMah != null -> {
                val rawFuelPct = ((liveExtrapolatedFullMah.toFloat() / spec.ratedMah.toFloat()) * 100f).coerceIn(20f, 100f)
                if (rawFuelPct >= 99.7f && hwCycles != null && hwCycles > 60f) {
                    val cyclePct = (100f - (hwCycles * 0.018f)).coerceIn(50f, 99.5f)
                    Triple(cyclePct, HealthDataSource.CYCLE_CALIBRATED, "Calibrated from ${hwCycles.toInt()} cycles")
                } else {
                    Triple(rawFuelPct, HealthDataSource.LIVE_FUEL_GAUGE, "Live Fuel Gauge ($liveExtrapolatedFullMah mAh)")
                }
            }
            hwCycles != null -> {
                val cyclePct = (100f - (hwCycles * 0.018f)).coerceIn(50f, 100f)
                Triple(cyclePct, HealthDataSource.CYCLE_CALIBRATED, "Derived from ${hwCycles.toInt()} cycles")
            }
            else -> {
                val fallbackPct = when (healthIntCode) {
                    BatteryManager.BATTERY_HEALTH_GOOD -> 100f
                    BatteryManager.BATTERY_HEALTH_DEAD -> 74f
                    else -> 92f
                }
                Triple(fallbackPct, HealthDataSource.SYSTEM_STATUS, "OS Health Status")
            }
        }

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
            healthStatusText = healthStatusText,
            healthSource = resolvedHealthSource,
            healthSourceDetail = resolvedHealthDetail,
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
            val num = readBundleNumericExtra(extras, key)
            if (num != null && num in 15f..105f) return num.coerceAtMost(100f)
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
