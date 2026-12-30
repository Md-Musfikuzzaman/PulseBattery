package com.nahinzaman.pulsebattery.data

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.roundToInt

fun roundHealthPercent(value: Double): Float {
    if (value.isNaN() || value.isInfinite()) return 100f
    val clamped = value.coerceIn(1.0, 100.0)
    return ((clamped * 100.0).roundToInt() / 100.0).toFloat()
}

fun formatBatteryHealthPercent(percent: Float): String {
    val safe = percent.coerceIn(0f, 100f)
    return String.format(Locale.US, "%.2f%%", safe)
}

enum class ThemeMode {
    SYSTEM,
    DARK,
    LIGHT
}

enum class AppColorPalette(
    val displayName: String,
    val subtitle: String
) {
    SYSTEM_WALLPAPER("System / Wallpaper", "Adapts to wallpaper & Material You"),
    EMERALD_OCEAN("Emerald & Cyan", "Mint green & sky blue"),
    CRIMSON_PEARL("Red & White", "Classic crimson & crisp pearl"),
    ROYAL_GOLD("Black & Gold", "Warm gold & obsidian slate"),
    COBALT_ICE("Blue & Silver", "Sapphire blue & cool silver"),
    AMETHYST_MIST("Purple & Lilac", "Royal violet & soft lavender"),
    SUNSET_CORAL("Coral & Peach", "Warm sunset orange & amber"),
    FOREST_SAGE("Forest & Sage", "Deep pine green & soft sage"),
    ROSE_BLUSH("Rose & Ivory", "Classic rose pink & ivory"),
    TEAL_SLATE("Teal & Graphite", "Precision teal & steel blue"),
    MONOCHROME_CLASSIC("Classic B&W", "Pure minimal black & white")
}

enum class CurrentUnitMode {
    AUTO,
    MICROAMPS,
    MILLIAMPS
}

enum class CellConfigMode {
    AUTO,
    SINGLE_CELL,
    DUAL_CELL_SERIES
}

enum class ShizukuStatus {
    NOT_INSTALLED,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    READY
}

enum class RootAccessStatus {
    NOT_DETECTED,
    AVAILABLE,
    GRANTED,
    DENIED
}

enum class OemChargerProfile {
    SAMSUNG_PPS_45W,
    SAMSUNG_PPS_25W,
    OPLUS_SUPERVOOC,
    XIAOMI_HYPERCHARGE,
    PIXEL_PD_PPS,
    MOTOROLA_TURBOPOWER,
    QC_FAST_CHARGE,
    GENERIC_PD
}

enum class HealthDataSource(
    val label: String,
    val isDirectBmsVerified: Boolean
) {
    SHIZUKU_BMS("Hardware BMS (Shizuku Direct)", true),
    ANDROID_HAL("Hardware BMS (Android HAL)", true),
    SAMSUNG_SYSDUMP("Samsung BMS (Verified SysDump)", true),
    ROOT_BMS("Hardware BMS (Root Shell)", true),
    SYSFS_KERNEL("Hardware Fuel Gauge (Kernel Sysfs)", true),
    COULOMB_COUNTER("Fuel Gauge Capacity SOH", true),
    LIVE_FUEL_GAUGE("Live Fuel Gauge SOH (Thermal-Calibrated)", false),
    CYCLE_CALIBRATED("Cycle-Calibrated SOH", false),
    SYSTEM_STATUS("OS Health Status", false)
}

enum class ChargerVerdict {
    UNPLUGGED,
    ORIGINAL_SAFE,
    STANDARD_SAFE,
    UNSUPPORTED_OR_WEAK,
    UNAUTHORIZED_UNSAFE
}

@Immutable
data class ChargerSafetyReport(
    val isConnected: Boolean = false,
    val verdict: ChargerVerdict = ChargerVerdict.UNPLUGGED,
    val badgeTitle: String = "No Charger Connected",
    val qualityLabel: String = "Plug in a charger to verify authenticity, PD/PPS protocol & electrical safety",
    val protocolType: String = "Unplugged",
    val negotiatedVoltageV: Float? = null,
    val negotiatedCurrentA: Float? = null,
    val negotiatedMaxWatts: Float? = null,
    val deviceMaxChargingWatts: Int? = null,
    val deviceMaxChargingSource: String = "",
    val deviceSupportedProtocolLabel: String = "",
    val chargerSupportSummary: String = "",
    val powerStabilityPercent: Float = 100f,
    val safetyDetail: String = "Waiting for power source..."
)

@Immutable
data class DeviceSpec(
    val marketingName: String,
    val ratedMah: Int,
    val typicalMah: Int,
    val isDualCellSeries: Boolean = false,
    val maxChargingWatts: Int = 45,
    val expectedChargerProfile: OemChargerProfile = OemChargerProfile.GENERIC_PD
)

data class ParsedBmsMetrics(
    val healthPercent: Float? = null,
    val hasExplicitDecimalHealth: Boolean = false,
    val cycleCount: Float? = null,
    val fullChargeMah: Int? = null,
    val fullChargeMahFloat: Float? = null,
    val designCapacityMah: Int? = null,
    val designCapacityMahFloat: Float? = null,
    val isDesignCapacityHardware: Boolean = false,
    val manufacturingDateEpochSec: Long? = null,
    val firstUsageDateEpochSec: Long? = null,
    val manufacturingDateSource: String = "",
    val firstUsageDateSource: String = "",
    val chargingPolicy: Int? = null,
    val usbProtocolHint: String? = null,
    val sourceDetail: String = "",
    val shizukuUid: Int? = null,
    val diagnosticNote: String = ""
)

@Immutable
data class BatterySnapshot(
    val levelPercent: Int = 0,
    val isCharging: Boolean = false,
    val isFull: Boolean = false,
    val chargerLabel: String = "Discharging",
    val wattsLive: Float = 0f,
    val wattsPeakSession: Float = 0f,
    val wattsHistory: List<Float> = emptyList(),
    val voltageVolts: Float = 0f,
    val currentMa: Float = 0f,
    val temperatureCelsius: Float = 0f,
    val healthPercent: Float = 100f,
    val healthCalibrationProgress: Int = 100,
    val healthCalibrationLabel: String = "Accuracy Calibrated",
    val healthStatusText: String = "Excellent",
    val healthSource: HealthDataSource = HealthDataSource.LIVE_FUEL_GAUGE,
    val healthSourceDetail: String = "",
    val rawBmsHealthEvidence: String = "",
    val cycleCount: Float = 0f,
    val isCycleExactHardware: Boolean = false,
    val cycleSourceLabel: String = "Checking BMS...",
    val ratedCapacityMah: Int = 4855,
    val typicalCapacityMah: Int = 5000,
    val estimatedFullCapacityMah: Int? = null,
    val remainingChargeMah: Int? = null,
    val technology: String = "Li-ion",
    val manufacturingDateEpochSec: Long? = null,
    val firstUsageDateEpochSec: Long? = null,
    val manufacturingDateSource: String = "",
    val activationDateSource: String = "",
    val chargingPolicy: Int? = null,
    val deviceDisplayName: String = "",
    val rawModelCode: String = "",
    val isSamsungDevice: Boolean = false,
    val isDualCellActive: Boolean = false,
    val detectedCurrentUnitLabel: String = "Auto",
    val shizukuStatus: ShizukuStatus = ShizukuStatus.NOT_INSTALLED,
    val hasBatteryStatsPermission: Boolean = false,
    val isRestrictedNeedsUnlock: Boolean = false,
    val lastSysDumpTimestampMs: Long? = null,
    val isChargerInspectorEnabled: Boolean = true,
    val chargerSafety: ChargerSafetyReport = ChargerSafetyReport(),
    val bmsDiagnosticSummary: String = "",
    val isCycleHardwareConfirmedZero: Boolean = false,
    val rootStatus: RootAccessStatus = RootAccessStatus.NOT_DETECTED
)
