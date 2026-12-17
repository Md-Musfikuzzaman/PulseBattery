package com.nahinzaman.pulsebattery.data

import android.content.Context
import android.os.Build
import java.util.Locale
import kotlin.math.roundToInt

object DeviceBatteryDatabase {

    fun resolveDeviceBrandName(): String {
        val mfg = (Build.MANUFACTURER ?: "").trim()
        val brand = (Build.BRAND ?: "").trim()
        val upper = "${mfg.uppercase(Locale.US)} ${brand.uppercase(Locale.US)}"
        return when {
            upper.contains("SAMSUNG") -> "Samsung"
            upper.contains("ONEPLUS") -> "OnePlus"
            upper.contains("OPPO") -> "OPPO"
            upper.contains("REALME") -> "Realme"
            upper.contains("XIAOMI") -> "Xiaomi"
            upper.contains("REDMI") -> "Redmi"
            upper.contains("POCO") -> "POCO"
            upper.contains("MOTOROLA") -> "Motorola"
            upper.contains("GOOGLE") -> "Google"
            upper.contains("VIVO") -> "Vivo"
            upper.contains("IQOO") -> "iQOO"
            upper.contains("ASUS") -> "ASUS"
            upper.contains("SONY") -> "Sony"
            upper.contains("NOTHING") -> "Nothing"
            upper.contains("HUAWEI") -> "Huawei"
            upper.contains("HONOR") -> "Honor"
            mfg.isNotBlank() -> mfg.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
            else -> "Android"
        }
    }

    fun resolveDeviceSpec(context: Context, customMahOverride: Int? = null): DeviceSpec {
        val model = (Build.MODEL ?: "").trim()
        val device = (Build.DEVICE ?: "").trim()
        val manufacturer = (Build.MANUFACTURER ?: "").trim()
        val upperModel = model.uppercase(Locale.US)
        val upperDevice = device.uppercase(Locale.US)
        val upperMfg = manufacturer.uppercase(Locale.US)

        val matched = matchKnownDevice(upperModel, upperDevice, upperMfg)
        val powerProfileMah = readPowerProfileCapacityMah(context)

        val baseSpec = matched ?: run {
            val fallbackRated = when {
                powerProfileMah != null && powerProfileMah in 1200..25000 -> powerProfileMah
                else -> 5000
            }
            val isOplus = upperMfg.contains("ONEPLUS") || upperMfg.contains("OPPO") || upperMfg.contains("REALME")
            val isXiaomi = upperMfg.contains("XIAOMI") || upperMfg.contains("REDMI") || upperMfg.contains("POCO")
            val isSamsungFallback = upperMfg.contains("SAMSUNG")
            val isPixelFallback = upperMfg.contains("GOOGLE") || upperModel.contains("PIXEL")
            val isMotorola = upperMfg.contains("MOTOROLA")
            val isQcBrand = upperMfg.contains("ASUS") || upperMfg.contains("SONY") ||
                upperMfg.contains("LG") || upperMfg.contains("HMD") || upperMfg.contains("NOKIA")
            val isLikelyDualCell = isOplus && fallbackRated >= 4500
            val fallbackProfile = when {
                isOplus -> OemChargerProfile.OPLUS_SUPERVOOC
                isXiaomi -> OemChargerProfile.XIAOMI_HYPERCHARGE
                isPixelFallback -> OemChargerProfile.PIXEL_PD_PPS
                isSamsungFallback -> OemChargerProfile.SAMSUNG_PPS_45W
                isMotorola -> OemChargerProfile.MOTOROLA_TURBOPOWER
                isQcBrand -> OemChargerProfile.QC_FAST_CHARGE
                else -> OemChargerProfile.GENERIC_PD
            }
            val fallbackMaxWatts = when {
                isLikelyDualCell -> 100
                isMotorola -> 68
                else -> 45
            }
            DeviceSpec(
                marketingName = buildFriendlyDeviceName(manufacturer, model),
                ratedMah = fallbackRated,
                typicalMah = fallbackRated,
                isDualCellSeries = isLikelyDualCell,
                maxChargingWatts = fallbackMaxWatts,
                expectedChargerProfile = fallbackProfile
            )
        }

        return if (customMahOverride != null && customMahOverride in 1000..30000) {
            baseSpec.copy(ratedMah = customMahOverride, typicalMah = customMahOverride)
        } else {
            baseSpec
        }
    }

    private fun matchKnownDevice(model: String, device: String, mfg: String): DeviceSpec? {
        return when {
            // Samsung Galaxy S25 Series (One UI 7 / 8+)
            model.startsWith("SM-S938") || device.startsWith("PA3Q") || model.contains("S25 ULTRA") ->
                DeviceSpec("Samsung Galaxy S25 Ultra", ratedMah = 4855, typicalMah = 5000, isDualCellSeries = false, maxChargingWatts = 45, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_45W)
            model.startsWith("SM-S937") || model.contains("S25 EDGE") ->
                DeviceSpec("Samsung Galaxy S25 Edge", ratedMah = 3786, typicalMah = 3900, isDualCellSeries = false, maxChargingWatts = 25, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_25W)
            model.startsWith("SM-S936") || device.startsWith("PA2Q") || model.contains("S25+") ->
                DeviceSpec("Samsung Galaxy S25+", ratedMah = 4755, typicalMah = 4900, isDualCellSeries = false, maxChargingWatts = 45, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_45W)
            model.startsWith("SM-S931") || device.startsWith("PA1Q") || (mfg.contains("SAMSUNG") && model.endsWith("S25")) ->
                DeviceSpec("Samsung Galaxy S25", ratedMah = 3885, typicalMah = 4000, isDualCellSeries = false, maxChargingWatts = 25, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_25W)
            model.startsWith("SM-S731") ->
                DeviceSpec("Samsung Galaxy S25 FE", ratedMah = 4755, typicalMah = 4900, isDualCellSeries = false, maxChargingWatts = 45, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_45W)

            // Samsung Galaxy S24 Series
            model.startsWith("SM-S928") || device.startsWith("E3Q") || model.contains("S24 ULTRA") ->
                DeviceSpec("Samsung Galaxy S24 Ultra", ratedMah = 4855, typicalMah = 5000, isDualCellSeries = false, maxChargingWatts = 45, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_45W)
            model.startsWith("SM-S926") || device.startsWith("E2Q") || model.contains("S24+") ->
                DeviceSpec("Samsung Galaxy S24+", ratedMah = 4755, typicalMah = 4900, isDualCellSeries = false, maxChargingWatts = 45, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_45W)
            model.startsWith("SM-S921") || device.startsWith("E1Q") ->
                DeviceSpec("Samsung Galaxy S24", ratedMah = 3880, typicalMah = 4000, isDualCellSeries = false, maxChargingWatts = 25, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_25W)
            model.startsWith("SM-S721") ->
                DeviceSpec("Samsung Galaxy S24 FE", ratedMah = 4565, typicalMah = 4700, isDualCellSeries = false, maxChargingWatts = 25, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_25W)

            // Samsung Galaxy S23 & S22 Ultra Series
            model.startsWith("SM-S918") || device.startsWith("DM3Q") ->
                DeviceSpec("Samsung Galaxy S23 Ultra", ratedMah = 4855, typicalMah = 5000, isDualCellSeries = false, maxChargingWatts = 45, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_45W)
            model.startsWith("SM-S916") ->
                DeviceSpec("Samsung Galaxy S23+", ratedMah = 4565, typicalMah = 4700, isDualCellSeries = false, maxChargingWatts = 45, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_45W)
            model.startsWith("SM-S911") ->
                DeviceSpec("Samsung Galaxy S23", ratedMah = 3785, typicalMah = 3900, isDualCellSeries = false, maxChargingWatts = 25, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_25W)
            model.startsWith("SM-S711") ->
                DeviceSpec("Samsung Galaxy S23 FE", ratedMah = 4370, typicalMah = 4500, isDualCellSeries = false, maxChargingWatts = 25, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_25W)
            model.startsWith("SM-S908") ->
                DeviceSpec("Samsung Galaxy S22 Ultra", ratedMah = 4855, typicalMah = 5000, isDualCellSeries = false, maxChargingWatts = 45, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_45W)

            // Samsung Galaxy Z Fold / Z Flip / Popular A-Series
            model.startsWith("SM-F956") ->
                DeviceSpec("Samsung Galaxy Z Fold6", ratedMah = 4270, typicalMah = 4400, isDualCellSeries = false, maxChargingWatts = 25, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_25W)
            model.startsWith("SM-F741") ->
                DeviceSpec("Samsung Galaxy Z Flip6", ratedMah = 3887, typicalMah = 4000, isDualCellSeries = false, maxChargingWatts = 25, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_25W)
            model.startsWith("SM-A556") || model.startsWith("SM-A566") ->
                DeviceSpec("Samsung Galaxy A55 / A56", ratedMah = 4905, typicalMah = 5000, isDualCellSeries = false, maxChargingWatts = 45, expectedChargerProfile = OemChargerProfile.SAMSUNG_PPS_45W)

            // OnePlus Flagships (Dual-Cell 2S SuperVOOC Architecture)
            model.contains("ONEPLUS 15") || model.startsWith("PKZ110") || model.startsWith("CPH272") ->
                DeviceSpec("OnePlus 15", ratedMah = 7150, typicalMah = 7300, isDualCellSeries = true, maxChargingWatts = 120, expectedChargerProfile = OemChargerProfile.OPLUS_SUPERVOOC)
            model.contains("ONEPLUS 13") || model.startsWith("PJZ110") || model.startsWith("CPH2653") || model.startsWith("CPH2655") ->
                DeviceSpec("OnePlus 13", ratedMah = 5840, typicalMah = 6000, isDualCellSeries = true, maxChargingWatts = 100, expectedChargerProfile = OemChargerProfile.OPLUS_SUPERVOOC)
            model.contains("ONEPLUS 12") || model.startsWith("PJD110") || model.startsWith("CPH2573") || model.startsWith("CPH2581") ->
                DeviceSpec("OnePlus 12", ratedMah = 5260, typicalMah = 5400, isDualCellSeries = true, maxChargingWatts = 100, expectedChargerProfile = OemChargerProfile.OPLUS_SUPERVOOC)
            model.contains("ONEPLUS 11") || model.startsWith("CPH2449") || model.startsWith("CPH2451") ->
                DeviceSpec("OnePlus 11", ratedMah = 4870, typicalMah = 5000, isDualCellSeries = true, maxChargingWatts = 100, expectedChargerProfile = OemChargerProfile.OPLUS_SUPERVOOC)

            // Google Pixel Flagships
            model.contains("PIXEL 9 PRO XL") ->
                DeviceSpec("Google Pixel 9 Pro XL", ratedMah = 4942, typicalMah = 5060, isDualCellSeries = false, maxChargingWatts = 37, expectedChargerProfile = OemChargerProfile.PIXEL_PD_PPS)
            model.contains("PIXEL 9 PRO") ->
                DeviceSpec("Google Pixel 9 Pro", ratedMah = 4558, typicalMah = 4700, isDualCellSeries = false, maxChargingWatts = 27, expectedChargerProfile = OemChargerProfile.PIXEL_PD_PPS)
            model.contains("PIXEL 9") ->
                DeviceSpec("Google Pixel 9", ratedMah = 4558, typicalMah = 4700, isDualCellSeries = false, maxChargingWatts = 27, expectedChargerProfile = OemChargerProfile.PIXEL_PD_PPS)
            model.contains("PIXEL 8 PRO") ->
                DeviceSpec("Google Pixel 8 Pro", ratedMah = 4950, typicalMah = 5050, isDualCellSeries = false, maxChargingWatts = 30, expectedChargerProfile = OemChargerProfile.PIXEL_PD_PPS)

            else -> null
        }
    }

    fun readPowerProfileCapacityMah(context: Context): Int? {
        return runCatching {
            val powerProfileClass = Class.forName("com.android.internal.os.PowerProfile")
            val instance = powerProfileClass.getConstructor(Context::class.java).newInstance(context)
            val capacity = powerProfileClass.getMethod("getBatteryCapacity").invoke(instance) as? Double
            if (capacity != null && capacity > 500.0) capacity.roundToInt() else null
        }.getOrNull()
    }

    private fun buildFriendlyDeviceName(manufacturer: String, model: String): String {
        if (model.isBlank()) return "Android Smartphone"
        return if (model.startsWith(manufacturer, ignoreCase = true)) {
            model
        } else {
            "${manufacturer.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }} $model".trim()
        }
    }
}
