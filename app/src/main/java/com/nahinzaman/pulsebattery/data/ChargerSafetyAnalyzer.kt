package com.nahinzaman.pulsebattery.data

import android.content.Intent
import android.os.BatteryManager
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

class ChargerSafetyAnalyzer {

    private enum class BrandAuthenticity {
        OFFICIAL_PHONE_BRAND,
        OTHER_BRAND_CONFIRMED,
        BRAND_UNVERIFIED
    }

    private data class ProtocolDetection(
        val label: String,
        val isVerifiedPdOrPps: Boolean,
        val isVerifiedOplusVooc: Boolean,
        val isVerifiedHighVoltNonPd: Boolean,
        val matchesDeviceOriginal: Boolean,
        val brandAuthenticity: BrandAuthenticity = BrandAuthenticity.BRAND_UNVERIFIED,
        val detectedChargerBrand: String? = null
    )

    private val recentCurrentSamplesMa = ArrayDeque<Float>(14)
    private val recentVoltageSamplesV = ArrayDeque<Float>(14)
    private var samplesWhilePlugged = 0
    private var pluggedStartMs = 0L
    private var latchedRank = 0
    private var latchedDetection: ProtocolDetection? = null
    private var consecutiveWeakTicks = 0
    private val unplugFlickerTimestamps = ArrayDeque<Long>(8)
    private var lastPluggedType = 0
    private var lastDisconnectMs = 0L

    fun reset() {
        clearSessionSamples()
        pluggedStartMs = 0L
        lastPluggedType = 0
    }

    private fun clearSessionSamples() {
        recentCurrentSamplesMa.clear()
        recentVoltageSamplesV.clear()
        samplesWhilePlugged = 0
        latchedRank = 0
        latchedDetection = null
        consecutiveWeakTicks = 0
    }

    fun analyze(
        intent: Intent,
        plugged: Int,
        isCharging: Boolean,
        isFull: Boolean,
        levelPct: Int,
        cellVoltageV: Float,
        currentMaSigned: Float,
        wattsLive: Float,
        wattsPeak: Float,
        tempC: Float,
        isSamsung: Boolean,
        isDualCell: Boolean,
        expectedProfile: OemChargerProfile,
        deviceBrandName: String,
        deviceDisplayName: String,
        deviceMaxChargingWattsSpec: Int,
        usbSysfsHint: String?
    ): ChargerSafetyReport {
        val nowMs = System.currentTimeMillis()
        val connected = plugged != 0
        val deviceSupportedProto = deviceSupportedProtocolLabel(expectedProfile)

        if (!connected) {
            if (lastPluggedType != 0) {
                lastDisconnectMs = nowMs
                lastPluggedType = 0
                pluggedStartMs = 0L
                clearSessionSamples()
            }
            return ChargerSafetyReport(
                isConnected = false,
                verdict = ChargerVerdict.UNPLUGGED,
                badgeTitle = "No Charger Connected",
                qualityLabel = "Plug in any charger to inspect safety, original quality & protocol",
                protocolType = "Unplugged",
                deviceSupportedProtocolLabel = deviceSupportedProto,
                chargerSupportSummary = "$deviceDisplayName supports $deviceSupportedProto",
                powerStabilityPercent = 100f,
                safetyDetail = "Ready to analyze SUPERVOOC, USB-PD PPS, QC, AFC & Wireless adapters."
            )
        }

        if (plugged != lastPluggedType) {
            // Count ONLY rapid involuntary drops (< 2.5s between drop and reconnect), never normal charger swaps
            if (lastPluggedType == 0 && lastDisconnectMs > 0L && (nowMs - lastDisconnectMs) in 1L..2499L) {
                unplugFlickerTimestamps.addLast(nowMs)
                while (unplugFlickerTimestamps.size > 8) unplugFlickerTimestamps.removeFirst()
            }
            clearSessionSamples()
            pluggedStartMs = nowMs
            lastPluggedType = plugged
        }

        samplesWhilePlugged++
        // Skip first 5s PMIC soft-start ramp-up before computing current ripple/stability
        if (samplesWhilePlugged > 5) {
            if (currentMaSigned > 30f) {
                if (recentCurrentSamplesMa.size >= 14) recentCurrentSamplesMa.removeFirst()
                recentCurrentSamplesMa.addLast(currentMaSigned)
            }
            if (cellVoltageV > 2.5f) {
                if (recentVoltageSamplesV.size >= 14) recentVoltageSamplesV.removeFirst()
                recentVoltageSamplesV.addLast(cellVoltageV)
            }
        }

        // 1. Read hardware negotiated voltage & current from kernel broadcast
        val rawMaxCurr = intent.getIntExtra("max_charging_current", 0)
        val rawMaxVolt = intent.getIntExtra("max_charging_voltage", 0)

        val negotiatedCurrA: Float? = when {
            rawMaxCurr >= 100_000 -> rawMaxCurr / 1_000_000f // uA -> A
            rawMaxCurr in 100..20_000 -> rawMaxCurr / 1_000f // mA -> A
            else -> null
        }
        val negotiatedVoltV: Float? = when {
            rawMaxVolt >= 1_000_000 -> rawMaxVolt / 1_000_000f // uV -> V
            rawMaxVolt in 3_000..25_000 -> rawMaxVolt / 1_000f // mV -> V
            else -> null
        }
        val negotiatedWatts: Float? = if (negotiatedCurrA != null && negotiatedVoltV != null) {
            (negotiatedCurrA * negotiatedVoltV).takeIf { it in 1f..260f }
        } else null

        val effectivePeakW = maxOf(wattsLive, wattsPeak, negotiatedWatts ?: 0f)

        // 2. Detect device-aware hardware-verified Charging Protocol
        val hvCharger = intent.getBooleanExtra("hv_charger", false) ||
            intent.getIntExtra("hv_charger", 0) > 0
        val samsungOnline = intent.getIntExtra("online", -1)
        val intentHvStatus = intent.getIntExtra("hv_charger_status", -1).takeIf { it >= 0 }
        val samsungChargeType = intent.getIntExtra("charge_type", -1)
        val intentMaxChargePowerW = parsePowerWatts(intent.getIntExtra("max_charge_power", 0).toLong())
        val intentPdMaxPowerW = parsePowerWatts(intent.getIntExtra("pd_max_charge_power", 0).toLong())
        val fastChgOplus = intent.getBooleanExtra("fastchg_status", false) ||
            intent.getBooleanExtra("voocchg_ing", false) ||
            intent.getIntExtra("fastchg_status", 0) > 0 ||
            intent.getIntExtra("voocchg_ing", 0) > 0
        val xiaomiQuickType = intent.getIntExtra("quick_charge_type", 0)
        val combinedSysfs = buildString {
            readDirectUsbAndBatterySysfs()?.let { appendLine(it) }
            if (!usbSysfsHint.isNullOrBlank()) appendLine(usbSysfsHint)
        }

        val detection = detectChargingProtocol(
            plugged = plugged,
            effectivePeakW = effectivePeakW,
            wattsPeakDelivered = wattsPeak,
            negotiatedVoltV = negotiatedVoltV,
            negotiatedWatts = negotiatedWatts,
            hvCharger = hvCharger,
            samsungOnline = samsungOnline,
            intentHvStatus = intentHvStatus,
            samsungChargeType = samsungChargeType,
            intentMaxChargePowerW = intentMaxChargePowerW,
            intentPdMaxPowerW = intentPdMaxPowerW,
            fastChgOplus = fastChgOplus,
            xiaomiQuickType = xiaomiQuickType,
            isSamsung = isSamsung,
            isDualCell = isDualCell,
            expectedProfile = expectedProfile,
            deviceBrandName = deviceBrandName,
            sysfsCombined = combinedSysfs
        )

        // Monotonic per-plug session latch: upgrades (e.g. Non-PD -> PD -> Original Quality / Brand Confirmed), never downgrades
        val detectionRank = when {
            detection.matchesDeviceOriginal -> 4
            detection.isVerifiedPdOrPps || detection.isVerifiedOplusVooc -> 3
            detection.isVerifiedHighVoltNonPd -> 2
            else -> 1
        }
        val shouldUpgradeLatch = detectionRank > latchedRank ||
            (detectionRank == latchedRank && (
                latchedDetection == null ||
                    (detection.brandAuthenticity != BrandAuthenticity.BRAND_UNVERIFIED &&
                        latchedDetection?.brandAuthenticity == BrandAuthenticity.BRAND_UNVERIFIED) ||
                    detection.label.length > latchedDetection!!.label.length
                ))
        if (shouldUpgradeLatch) {
            latchedRank = detectionRank
            latchedDetection = detection
        }
        val effectiveDetection = latchedDetection ?: detection

        val (deviceMaxWatts, deviceMaxSource) = computeDeviceMaxChargerWatts(
            plugged = plugged,
            wattsLive = wattsLive,
            wattsPeak = maxOf(wattsLive, wattsPeak),
            negotiatedWatts = negotiatedWatts,
            hvCharger = hvCharger,
            samsungOnline = samsungOnline,
            intentHvStatus = intentHvStatus,
            intentMaxChargePowerW = intentMaxChargePowerW,
            intentPdMaxPowerW = intentPdMaxPowerW,
            isSamsung = isSamsung,
            deviceMaxChargingWattsSpec = deviceMaxChargingWattsSpec,
            detection = effectiveDetection,
            sysfsCombined = combinedSysfs
        )

        // 3. Electrical Safety & Settled Ripple Audit
        val healthCode = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD)
        val samsungMiscEvent = intent.getIntExtra("misc_event", 0)
        val maxSafePackVoltage = if (isDualCell && cellVoltageV > 5.5f) 9.25f else 4.62f

        val isOverVoltage = healthCode == BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE || cellVoltageV > maxSafePackVoltage
        val isOverHeat = healthCode == BatteryManager.BATTERY_HEALTH_OVERHEAT || tempC >= 45.5f
        val isHardwareFailure = healthCode == BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE

        val recentFlickers = unplugFlickerTimestamps.count { (nowMs - it) <= 10_000L }
        val hasConnectionFlapping = recentFlickers >= 5

        // Only real Samsung PMIC hiccup/moisture port protection bits (0x60), never benign attach bits (0x01/0x04)
        val hasSamsungFaultBit = isSamsung && (samsungMiscEvent and 0x60) != 0

        val stabilityPct = computePowerStabilityPercent()

        val isReverseDrainingOnAc = plugged == BatteryManager.BATTERY_PLUGGED_AC &&
            !isFull && levelPct < 82 && samplesWhilePlugged >= 6 && currentMaSigned < -100f
        val isWeakUnsupportedAc = plugged == BatteryManager.BATTERY_PLUGGED_AC &&
            !isFull && levelPct < 75 && samplesWhilePlugged >= 6 && effectivePeakW < 2.0f && !isCharging

        if (!effectiveDetection.isVerifiedPdOrPps &&
            !effectiveDetection.isVerifiedOplusVooc &&
            (isReverseDrainingOnAc || isWeakUnsupportedAc)
        ) {
            consecutiveWeakTicks++
        } else {
            consecutiveWeakTicks = 0
        }

        val expectedOemName = expectedOemLabel(expectedProfile)
        val supportSummary = buildChargerSupportSummary(
            plugged = plugged,
            detection = effectiveDetection,
            expectedProfile = expectedProfile,
            deviceDisplayName = deviceDisplayName
        )
        val displayWatts = if (wattsLive >= 1.5f) wattsLive else effectivePeakW
        val wattSuffix = if (displayWatts >= 1.5f) " • ~${displayWatts.roundToInt()}W" else ""

        return when {
            isOverVoltage || isOverHeat || isHardwareFailure || hasConnectionFlapping || hasSamsungFaultBit -> {
                val reason = when {
                    isOverVoltage -> "Over-voltage detected (${String.format(Locale.US, "%.2fV", cellVoltageV)}). Unplug charger immediately!"
                    isOverHeat -> "Unsafe thermal load (${String.format(Locale.US, "%.1f°C", tempC)}). Unplug and let device cool."
                    hasConnectionFlapping -> "Repeated rapid power drops detected — faulty cable or damaged adapter."
                    hasSamsungFaultBit -> "Samsung PMIC hiccup or moisture port protection triggered."
                    else -> "PMIC reported charging fault — unauthorized or defective charger."
                }
                ChargerSafetyReport(
                    isConnected = true,
                    verdict = ChargerVerdict.UNAUTHORIZED_UNSAFE,
                    badgeTitle = "Unsafe / Unauthorized Charger",
                    qualityLabel = "Electrical fault or unsafe PMIC protection state",
                    protocolType = effectiveDetection.label,
                    negotiatedVoltageV = negotiatedVoltV,
                    negotiatedCurrentA = negotiatedCurrA,
                    negotiatedMaxWatts = negotiatedWatts,
                    deviceMaxChargingWatts = deviceMaxWatts,
                    deviceMaxChargingSource = deviceMaxSource,
                    deviceSupportedProtocolLabel = deviceSupportedProto,
                    chargerSupportSummary = supportSummary,
                    powerStabilityPercent = stabilityPct.coerceAtMost(55f),
                    safetyDetail = reason
                )
            }

            effectiveDetection.matchesDeviceOriginal -> {
                val detectedBrand = effectiveDetection.detectedChargerBrand
                val (originalTitle, qualityText, detailText) = when (effectiveDetection.brandAuthenticity) {
                    BrandAuthenticity.OFFICIAL_PHONE_BRAND -> {
                        val title = if (effectiveDetection.isVerifiedOplusVooc) {
                            "Safe • Original Official $deviceBrandName SUPERVOOC$wattSuffix"
                        } else {
                            "Safe • Original Quality Charger$wattSuffix"
                        }
                        val quality = "Official $deviceBrandName $expectedOemName verified • Safe low-ripple power (${stabilityPct.toInt()}% stability)"
                        val detail = "Official $deviceBrandName hardware ID and ${effectiveDetection.label} handshake match your device requirements (${String.format(Locale.US, "%.1f°C", tempC)})."
                        Triple(title, quality, detail)
                    }
                    BrandAuthenticity.OTHER_BRAND_CONFIRMED -> {
                        val brandNote = if (!detectedBrand.isNullOrBlank() &&
                            !detectedBrand.equals(deviceBrandName, ignoreCase = true)
                        ) {
                            "$detectedBrand • Not Official $deviceBrandName"
                        } else {
                            "Not Official $deviceBrandName"
                        }
                        val title = "Safe • Original Quality Charger ($brandNote)$wattSuffix"
                        val quality = "Matched $expectedOemName protocol • Original quality speed, not an official $deviceBrandName charger (${stabilityPct.toInt()}% stability)"
                        val detail = "${detectedBrand ?: "Other-brand"} adapter supports ${effectiveDetection.label}, delivering safe original-quality speed for $deviceBrandName (${String.format(Locale.US, "%.1f°C", tempC)})."
                        Triple(title, quality, detail)
                    }
                    BrandAuthenticity.BRAND_UNVERIFIED -> {
                        val title = "Safe • Original Quality Charger$wattSuffix"
                        val quality = "Matched $expectedOemName protocol • Safe original-quality power (${stabilityPct.toInt()}% stability)"
                        val detail = "Adapter matches ${effectiveDetection.label} fast-charging protocol with safe regulated power (${String.format(Locale.US, "%.1f°C", tempC)})."
                        Triple(title, quality, detail)
                    }
                }
                ChargerSafetyReport(
                    isConnected = true,
                    verdict = ChargerVerdict.ORIGINAL_SAFE,
                    badgeTitle = originalTitle,
                    qualityLabel = qualityText,
                    protocolType = effectiveDetection.label,
                    negotiatedVoltageV = negotiatedVoltV,
                    negotiatedCurrentA = negotiatedCurrA,
                    negotiatedMaxWatts = negotiatedWatts,
                    deviceMaxChargingWatts = deviceMaxWatts,
                    deviceMaxChargingSource = deviceMaxSource,
                    deviceSupportedProtocolLabel = deviceSupportedProto,
                    chargerSupportSummary = supportSummary,
                    powerStabilityPercent = stabilityPct,
                    safetyDetail = detailText
                )
            }

            plugged != BatteryManager.BATTERY_PLUGGED_USB &&
                plugged != BatteryManager.BATTERY_PLUGGED_WIRELESS &&
                (nowMs - pluggedStartMs) in 0L..2199L -> {
                ChargerSafetyReport(
                    isConnected = true,
                    verdict = ChargerVerdict.STANDARD_SAFE,
                    badgeTitle = "Detecting Charger Protocol...",
                    qualityLabel = "Handshaking with adapter • Checking USB-PD / PPS / OEM ID",
                    protocolType = "Negotiating Handshake...",
                    negotiatedVoltageV = negotiatedVoltV,
                    negotiatedCurrentA = negotiatedCurrA,
                    negotiatedMaxWatts = negotiatedWatts,
                    deviceMaxChargingWatts = null,
                    deviceMaxChargingSource = "",
                    deviceSupportedProtocolLabel = deviceSupportedProto,
                    chargerSupportSummary = "Checking ${shortSupportedProtocol(expectedProfile)} support...",
                    powerStabilityPercent = stabilityPct,
                    safetyDetail = "Reading adapter capabilities and regulating initial current..."
                )
            }

            consecutiveWeakTicks >= 8 -> {
                val reason = if (isReverseDrainingOnAc) {
                    "Adapter output is too weak to charge device (battery is still draining while plugged in)."
                } else {
                    "Unsupported or under-powered third-party charger (< 2.0W output)."
                }
                ChargerSafetyReport(
                    isConnected = true,
                    verdict = ChargerVerdict.UNSUPPORTED_OR_WEAK,
                    badgeTitle = "Unsupported / Weak Third-Party Charger",
                    qualityLabel = "Sub-optimal or uncertified power source",
                    protocolType = effectiveDetection.label,
                    negotiatedVoltageV = negotiatedVoltV,
                    negotiatedCurrentA = negotiatedCurrA,
                    negotiatedMaxWatts = negotiatedWatts,
                    deviceMaxChargingWatts = deviceMaxWatts,
                    deviceMaxChargingSource = deviceMaxSource,
                    deviceSupportedProtocolLabel = deviceSupportedProto,
                    chargerSupportSummary = supportSummary,
                    powerStabilityPercent = stabilityPct,
                    safetyDetail = reason
                )
            }

            else -> {
                val isUsbDataPort = plugged == BatteryManager.BATTERY_PLUGGED_USB
                val badge = when {
                    isUsbDataPort -> "Safe • Standard USB Port$wattSuffix"
                    effectiveDetection.isVerifiedPdOrPps -> "Safe • Third-Party USB-PD Charger (No PPS)$wattSuffix"
                    effectiveDetection.isVerifiedOplusVooc -> "Safe • Third-Party SUPERVOOC / VOOC$wattSuffix"
                    else -> "Safe • Third-Party Charger (Non-PD)$wattSuffix"
                }
                val quality = when {
                    isUsbDataPort -> "Safe USB port power • Standard port output (${stabilityPct.toInt()}% stability)"
                    effectiveDetection.isVerifiedPdOrPps -> "Safe fixed USB-PD • Missing $expectedOemName required for original quality speed (${stabilityPct.toInt()}% stability)"
                    effectiveDetection.isVerifiedHighVoltNonPd -> "Safe high-voltage Non-PD power • Not USB-PD / Not Official $deviceBrandName (${stabilityPct.toInt()}% stability)"
                    else -> "Safe regulated power • Not USB-PD / Not Official $deviceBrandName (${stabilityPct.toInt()}% stability)"
                }
                val detail = when {
                    isUsbDataPort -> "Safe standard USB data port current with clean voltage regulation."
                    effectiveDetection.isVerifiedPdOrPps -> "Fixed USB-PD adapter verified (${effectiveDetection.label}). Safe charging at ${String.format(Locale.US, "%.1f°C", tempC)}, without $expectedOemName programmable profiles."
                    effectiveDetection.isVerifiedHighVoltNonPd -> "Type-A or non-PD fast adapter detected (no USB-PD handshake). Safe to use, but not an official $deviceBrandName charger."
                    !effectiveDetection.isVerifiedOplusVooc ->
                        "Safe standard power detected with no USB-PD or $expectedOemName fast handshake (e.g. Type-A or third-party brick)."
                    else -> "Safe regulated fast power from a compatible certified adapter (${String.format(Locale.US, "%.1f°C", tempC)})."
                }
                ChargerSafetyReport(
                    isConnected = true,
                    verdict = ChargerVerdict.STANDARD_SAFE,
                    badgeTitle = badge,
                    qualityLabel = quality,
                    protocolType = effectiveDetection.label,
                    negotiatedVoltageV = negotiatedVoltV,
                    negotiatedCurrentA = negotiatedCurrA,
                    negotiatedMaxWatts = negotiatedWatts,
                    deviceMaxChargingWatts = deviceMaxWatts,
                    deviceMaxChargingSource = deviceMaxSource,
                    deviceSupportedProtocolLabel = deviceSupportedProto,
                    chargerSupportSummary = supportSummary,
                    powerStabilityPercent = stabilityPct,
                    safetyDetail = detail
                )
            }
        }
    }

    private fun deviceSupportedProtocolLabel(profile: OemChargerProfile): String = when (profile) {
        OemChargerProfile.SAMSUNG_PPS_45W -> "PD 3.0 & PPS (45W Super Fast 2.0)"
        OemChargerProfile.SAMSUNG_PPS_25W -> "PD 3.0 & PPS (25W Super Fast)"
        OemChargerProfile.OPLUS_SUPERVOOC -> "SUPERVOOC / VOOC & USB-PD"
        OemChargerProfile.XIAOMI_HYPERCHARGE -> "HyperCharge / QC 4+ & PD 3.0 PPS"
        OemChargerProfile.PIXEL_PD_PPS -> "PD 3.0 & PPS"
        OemChargerProfile.MOTOROLA_TURBOPOWER -> "TurboPower (PD 3.0 & PPS)"
        OemChargerProfile.QC_FAST_CHARGE -> "QC 3.0 / QC 4.0+ & USB-PD"
        OemChargerProfile.GENERIC_PD -> "USB-PD 3.0 & PPS"
    }

    private fun shortSupportedProtocol(profile: OemChargerProfile): String = when (profile) {
        OemChargerProfile.SAMSUNG_PPS_45W,
        OemChargerProfile.SAMSUNG_PPS_25W,
        OemChargerProfile.PIXEL_PD_PPS,
        OemChargerProfile.MOTOROLA_TURBOPOWER,
        OemChargerProfile.GENERIC_PD -> "PD 3.0 & PPS"
        OemChargerProfile.OPLUS_SUPERVOOC -> "SUPERVOOC / VOOC"
        OemChargerProfile.XIAOMI_HYPERCHARGE -> "HyperCharge / PD 3.0 PPS"
        OemChargerProfile.QC_FAST_CHARGE -> "QC 3.0 / QC 4.0+"
    }

    private fun buildChargerSupportSummary(
        plugged: Int,
        detection: ProtocolDetection,
        expectedProfile: OemChargerProfile,
        deviceDisplayName: String
    ): String {
        val shortTarget = shortSupportedProtocol(expectedProfile)
        return when {
            detection.label.contains("PPS", ignoreCase = true) -> {
                if (expectedProfile == OemChargerProfile.OPLUS_SUPERVOOC) {
                    "This charger is PD 3.0 & PPS supported (VOOC not active)"
                } else {
                    "This charger is PD 3.0 & PPS supported (Matched for $deviceDisplayName)"
                }
            }
            detection.isVerifiedOplusVooc -> {
                if (expectedProfile == OemChargerProfile.OPLUS_SUPERVOOC) {
                    "This charger is VOOC / SUPERVOOC supported (Matched for $deviceDisplayName)"
                } else {
                    "This charger uses VOOC / SUPERVOOC (Not native for $deviceDisplayName)"
                }
            }
            detection.label.contains("HyperCharge", ignoreCase = true) ->
                "This charger is Xiaomi HyperCharge supported (Matched for $deviceDisplayName)"
            detection.label.contains("Quick Charge 4", ignoreCase = true) -> {
                if (expectedProfile == OemChargerProfile.QC_FAST_CHARGE) {
                    "This charger is QC 4.0+ supported (Matched for $deviceDisplayName)"
                } else {
                    "This charger is QC 4.0+ supported ($deviceDisplayName supports $shortTarget)"
                }
            }
            detection.label.contains("Quick Charge 3", ignoreCase = true) -> {
                if (expectedProfile == OemChargerProfile.QC_FAST_CHARGE) {
                    "This charger is QC 3.0 supported (Matched for $deviceDisplayName)"
                } else {
                    "This charger is QC 3.0 supported ($deviceDisplayName supports $shortTarget)"
                }
            }
            detection.isVerifiedPdOrPps -> when (expectedProfile) {
                OemChargerProfile.SAMSUNG_PPS_45W, OemChargerProfile.SAMSUNG_PPS_25W ->
                    "This charger is Fixed USB-PD supported (PPS not detected)"
                OemChargerProfile.OPLUS_SUPERVOOC ->
                    "This charger is USB-PD supported (VOOC not supported)"
                else ->
                    "This charger is USB-PD supported (Matched for $deviceDisplayName)"
            }
            plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS -> {
                if (detection.isVerifiedHighVoltNonPd) {
                    "This charger is Fast Wireless (Qi EPP) supported"
                } else {
                    "This charger is Standard Wireless (Qi 5W) supported"
                }
            }
            detection.label.contains("AFC", ignoreCase = true) ->
                "This charger is Legacy AFC supported ($shortTarget not supported)"
            plugged == BatteryManager.BATTERY_PLUGGED_USB ->
                "Standard USB port ($shortTarget not supported)"
            else ->
                "Non-PD charger ($shortTarget not supported)"
        }
    }

    private fun expectedOemLabel(profile: OemChargerProfile): String = when (profile) {
        OemChargerProfile.SAMSUNG_PPS_45W -> "USB-PD 3.0 PPS (45W)"
        OemChargerProfile.SAMSUNG_PPS_25W -> "USB-PD 3.0 PPS (25W)"
        OemChargerProfile.OPLUS_SUPERVOOC -> "SUPERVOOC / VOOC"
        OemChargerProfile.XIAOMI_HYPERCHARGE -> "Xiaomi HyperCharge"
        OemChargerProfile.PIXEL_PD_PPS -> "Google USB-PD PPS"
        OemChargerProfile.MOTOROLA_TURBOPOWER -> "TurboPower (USB-PD 3.0 PPS)"
        OemChargerProfile.QC_FAST_CHARGE -> "Quick Charge 3.0 / 4.0+"
        OemChargerProfile.GENERIC_PD -> "USB-PD"
    }

    private fun detectChargingProtocol(
        plugged: Int,
        effectivePeakW: Float,
        wattsPeakDelivered: Float,
        negotiatedVoltV: Float?,
        negotiatedWatts: Float?,
        hvCharger: Boolean,
        samsungOnline: Int,
        intentHvStatus: Int?,
        samsungChargeType: Int,
        intentMaxChargePowerW: Float?,
        intentPdMaxPowerW: Float?,
        fastChgOplus: Boolean,
        xiaomiQuickType: Int,
        isSamsung: Boolean,
        isDualCell: Boolean,
        expectedProfile: OemChargerProfile,
        deviceBrandName: String,
        sysfsCombined: String
    ): ProtocolDetection {
        val upper = sysfsCombined.uppercase(Locale.US)

        val pdActiveVal = extractSysfsInt(upper, "PD_ACTIVE")
        val hvStatusVal = extractSysfsInt(upper, "HV_CHARGER_STATUS") ?: intentHvStatus
        val sysfsOnlineVal = extractSysfsInt(upper, "ONLINE")
        val voocChgIng = extractSysfsInt(upper, "VOOCCHG_ING")
        val fastChgType = extractSysfsInt(upper, "FASTCHG_TYPE")
        val directChargingActive = (extractSysfsInt(upper, "DIRECT_CHARGING_STATUS") ?: 0) > 0
        val secDcStatusLine = extractSysfsLine(upper, "SEC_DC_STATUS") ?: extractSysfsLine(upper, "SEC-DIRECT-CHARGER/STATUS")
        val secDirectChargerActive = directChargingActive ||
            (extractSysfsInt(upper, "SEC_DC_ONLINE") ?: extractSysfsInt(upper, "SEC-DIRECT-CHARGER/ONLINE") ?: 0) > 0 ||
            (secDcStatusLine?.contains("CHARGING") == true && !secDcStatusLine.contains("DISCHARGING"))
        val effectiveOnline = if (samsungOnline >= 0) samsungOnline else sysfsOnlineVal

        val typecPowerMode = extractSysfsLine(upper, "POWER_OPERATION_MODE")
            ?: extractSysfsLine(upper, "TYPEC_POWER_MODE")
        val typecPartnerPd = extractSysfsLine(upper, "SUPPORTS_USB_POWER_DELIVERY")
            ?: extractSysfsLine(upper, "TYPEC_PARTNER_PD")
        val pdRevStr = extractSysfsLine(upper, "USB_POWER_DELIVERY_REVISION")
            ?: extractSysfsLine(upper, "TYPEC_PD_REV")
            ?: extractSysfsLine(upper, "TYPEC_PORT_PD_REV")
        val hasPd30PlusRev = pdRevStr != null && (pdRevStr.startsWith("3.") || pdRevStr.startsWith("4."))
        val hasProgrammableSupply = upper.contains("PROGRAMMABLE_SUPPLY") ||
            upper.contains("ADJUSTABLE_VOLTAGE_SUPPLY") ||
            upper.contains("APDO")
        val explicitPd20NoPps = (pdRevStr != null && pdRevStr.startsWith("2.")) ||
            (upper.contains("PDO_CAP=") && !hasProgrammableSupply)

        val idHeaderVal = extractSysfsLine(upper, "ID_HEADER")
            ?: extractSysfsLine(upper, "TYPEC_PARTNER_ID_HEADER")
        val ccicIdsVal = extractSysfsLine(upper, "USBPD_IDS")
            ?: extractSysfsLine(upper, "CCIC_USBPD_IDS")
        val usbTypeFields = listOfNotNull(
            extractSysfsLine(upper, "USB_TYPE"),
            extractSysfsLine(upper, "REAL_TYPE"),
            extractSysfsLine(upper, "USB_RAW_TYPE"),
            extractSysfsLine(upper, "TYPE"),
            extractSysfsLine(upper, "PD_USB_TYPE"),
            extractSysfsLine(upper, "USBPD_TYPE"),
            extractSysfsLine(upper, "CCIC_USBPD_TYPE")
        ).joinToString(" ")

        // Extract USB-IF 16-bit Vendor ID (VID) & match against phone brand's official VIDs
        val vidHex = extractUsbVendorIdHex(idHeaderVal, ccicIdsVal)
        val brandIdentityProbed = (idHeaderVal != null || ccicIdsVal != null)
        val detectedBrandName = vidHex?.let { mapVendorIdToBrand(it) }
        val officialVids = officialVendorIdsForBrand(deviceBrandName)
        val pdBrandAuth = when {
            vidHex != null && vidHex in officialVids -> BrandAuthenticity.OFFICIAL_PHONE_BRAND
            vidHex != null -> BrandAuthenticity.OTHER_BRAND_CONFIRMED
            brandIdentityProbed && isSamsung -> BrandAuthenticity.OTHER_BRAND_CONFIRMED
            else -> BrandAuthenticity.BRAND_UNVERIFIED
        }

        val hasSamsungVendorId = isSamsung && vidHex == "04E8"
        val samsungSuperFastIntent = isSamsung && samsungChargeType >= 4
        val pdMaxPowerW = parsePowerWatts(extractSysfsLong(upper, "PD_MAX_CHARGE_POWER", "BATTERY/PD_MAX_CHARGE_POWER"))
            ?: intentPdMaxPowerW
        val secMaxPowerW = parsePowerWatts(extractSysfsLong(upper, "MAX_CHARGE_POWER", "BATTERY/MAX_CHARGE_POWER"))
            ?: intentMaxChargePowerW

        // Standard Linux Type-C PD mode (world-readable on most Android GKI devices)
        val hasTypecPdSysfs = (typecPowerMode?.contains("USB_POWER_DELIVERY") == true) ||
            (typecPartnerPd == "YES")

        val hasSamsungPpsContract = isSamsung && (
            (pdMaxPowerW != null && pdMaxPowerW >= 22f) ||
                (secMaxPowerW != null && secMaxPowerW >= 22f) ||
                (negotiatedWatts != null && negotiatedWatts >= 22f && hasTypecPdSysfs)
            )

        // Samsung sec_battery hv_charger_status: 2 = Super Fast Charging (25W PPS), 3/4 = SFC 2.0 (45W PPS)
        val hasPdPpsSysfs = usbTypeFields.contains("[PD_PPS]") ||
            usbTypeFields.contains("USB_PD_PPS") ||
            hasProgrammableSupply ||
            pdActiveVal == 2 ||
            hasSamsungVendorId ||
            secDirectChargerActive ||
            samsungSuperFastIntent ||
            hasSamsungPpsContract ||
            (isSamsung && hvStatusVal != null && hvStatusVal >= 2) ||
            (!isSamsung && hvStatusVal in listOf(3, 4)) ||
            (isSamsung && effectiveOnline in listOf(27, 33, 35)) ||
            (hasPd30PlusRev && (hvCharger || effectivePeakW >= 14f || (negotiatedVoltV ?: 0f) >= 8.5f))

        val hasPdFixedSysfs = !hasPdPpsSysfs && (
            hasTypecPdSysfs ||
                usbTypeFields.contains("[PD]") ||
                usbTypeFields.contains("[PD_DR]") ||
                usbTypeFields.contains("USB_PD") ||
                pdActiveVal == 1 ||
                (isSamsung && effectiveOnline == 19)
            )

        // Explicit Non-PD confirmation (only when Type-C PD & PPS/Fixed PD are NOT active)
        val explicitKernelNonPd = !hasTypecPdSysfs && !hasPdPpsSysfs && !hasPdFixedSysfs && (
            (pdActiveVal == 0 && (typecPartnerPd == "NO" || typecPowerMode != null || (isSamsung && hvStatusVal in 0..1))) ||
                usbTypeFields.contains("[DCP]") ||
                usbTypeFields.contains("[SDP]") ||
                usbTypeFields.contains("[CDP]") ||
                usbTypeFields.contains("USB_DCP") ||
                usbTypeFields.contains("USB_HVDCP") ||
                usbTypeFields.contains("[AFC]") ||
                usbTypeFields.contains("[QC") ||
                (isSamsung && hvStatusVal != null && hvStatusVal in 0..1)
            )

        // 1. Oplus SUPERVOOC / VOOC detection (OnePlus 15 / 13 / OPPO / Realme)
        val isOplusFastActive = fastChgOplus ||
            voocChgIng == 1 ||
            (fastChgType != null && fastChgType > 0) ||
            (expectedProfile == OemChargerProfile.OPLUS_SUPERVOOC &&
                isDualCell &&
                wattsPeakDelivered >= 30f &&
                !hasPdPpsSysfs &&
                !hasPdFixedSysfs)

        if (isOplusFastActive) {
            val voocLabel = if (effectivePeakW >= 60f) {
                "SUPERVOOC High-Power Fast Charge"
            } else {
                "SUPERVOOC / VOOC Fast Charge"
            }
            val oplusBrandAuth = if (vidHex != null && vidHex !in officialVids) {
                BrandAuthenticity.OTHER_BRAND_CONFIRMED
            } else {
                BrandAuthenticity.OFFICIAL_PHONE_BRAND
            }
            return ProtocolDetection(
                label = voocLabel,
                isVerifiedPdOrPps = false,
                isVerifiedOplusVooc = true,
                isVerifiedHighVoltNonPd = false,
                matchesDeviceOriginal = expectedProfile == OemChargerProfile.OPLUS_SUPERVOOC,
                brandAuthenticity = oplusBrandAuth,
                detectedChargerBrand = detectedBrandName
            )
        }

        // 2. USB-PD 3.0 PPS (verified by kernel PPS / programmable_supply, >20.5W delivered, OR high-voltage fast USB-PD 3.0+ such as Motorola 125W PPS at ~18W)
        val samsungDeliveredPpsFallback = !explicitKernelNonPd &&
            isSamsung &&
            hvCharger &&
            wattsPeakDelivered >= 20.5f

        val hasHighSpeedPd30OrPps = (hasTypecPdSysfs || hasPdFixedSysfs) &&
            !explicitPd20NoPps &&
            !explicitKernelNonPd &&
            (hvCharger || (negotiatedVoltV ?: 0f) >= 8.5f || effectivePeakW >= 14.5f || wattsPeakDelivered >= 14f)

        if (hasPdPpsSysfs || samsungDeliveredPpsFallback || hasHighSpeedPd30OrPps) {
            val label = when {
                isSamsung && (hvStatusVal in listOf(3, 4) || effectivePeakW >= 28f) ->
                    "USB-PD 3.0 PPS (Super Fast 2.0 • 45W)"
                isSamsung && (hasPdPpsSysfs || samsungDeliveredPpsFallback) ->
                    "USB-PD 3.0 PPS (Super Fast 25W)"
                isSamsung ->
                    "USB-PD 3.0 & PPS Fast Charge"
                else ->
                    "USB-PD 3.0 PPS (Programmable)"
            }
            // High-speed PD 3.0 PPS delivers original-quality speed across Samsung, Motorola, Pixel, Xiaomi & OnePlus (noting non-official brand!)
            val ppsMatchesOriginalQuality = expectedProfile == OemChargerProfile.SAMSUNG_PPS_45W ||
                expectedProfile == OemChargerProfile.SAMSUNG_PPS_25W ||
                expectedProfile == OemChargerProfile.PIXEL_PD_PPS ||
                expectedProfile == OemChargerProfile.MOTOROLA_TURBOPOWER ||
                expectedProfile == OemChargerProfile.XIAOMI_HYPERCHARGE ||
                expectedProfile == OemChargerProfile.QC_FAST_CHARGE ||
                expectedProfile == OemChargerProfile.OPLUS_SUPERVOOC ||
                expectedProfile == OemChargerProfile.GENERIC_PD
            val effectiveBrandAuth = if (expectedProfile == OemChargerProfile.OPLUS_SUPERVOOC) {
                if (vidHex != null && vidHex in officialVids) BrandAuthenticity.OFFICIAL_PHONE_BRAND
                else BrandAuthenticity.OTHER_BRAND_CONFIRMED
            } else {
                pdBrandAuth
            }
            return ProtocolDetection(
                label = label,
                isVerifiedPdOrPps = true,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = false,
                matchesDeviceOriginal = ppsMatchesOriginalQuality,
                brandAuthenticity = effectiveBrandAuth,
                detectedChargerBrand = detectedBrandName
            )
        }

        // 3. USB-PD Fixed (Type-C PD partner/mode, kernel PD flag, or >17.5W delivered HV on Samsung)
        val inferredHighPowerPdFallback = !explicitKernelNonPd &&
            isSamsung &&
            hvCharger &&
            typecPartnerPd != "NO" &&
            !usbTypeFields.contains("[AFC]") &&
            !usbTypeFields.contains("[QC") &&
            (typecPowerMode == null || typecPowerMode == "USB_POWER_DELIVERY") &&
            wattsPeakDelivered >= 17.5f

        if (hasPdFixedSysfs || inferredHighPowerPdFallback) {
            val matches = expectedProfile == OemChargerProfile.GENERIC_PD ||
                expectedProfile == OemChargerProfile.PIXEL_PD_PPS ||
                expectedProfile == OemChargerProfile.QC_FAST_CHARGE
            return ProtocolDetection(
                label = "USB-PD (Power Delivery)",
                isVerifiedPdOrPps = true,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = false,
                matchesDeviceOriginal = matches,
                brandAuthenticity = pdBrandAuth,
                detectedChargerBrand = detectedBrandName
            )
        }

        // 4. Wireless Charging
        if (plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS) {
            val fastWireless = effectivePeakW >= 10.5f || hvCharger || (hvStatusVal ?: -1) >= 1
            return ProtocolDetection(
                label = if (fastWireless) "Qi / WPC Fast Wireless (EPP)" else "Qi Standard Wireless (BPP 5W)",
                isVerifiedPdOrPps = false,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = fastWireless,
                matchesDeviceOriginal = fastWireless,
                brandAuthenticity = BrandAuthenticity.BRAND_UNVERIFIED
            )
        }

        // 5. Xiaomi HyperCharge
        if (xiaomiQuickType >= 3 || (expectedProfile == OemChargerProfile.XIAOMI_HYPERCHARGE && effectivePeakW >= 35f)) {
            val xiaomiAuth = if (vidHex != null && vidHex !in officialVids) {
                BrandAuthenticity.OTHER_BRAND_CONFIRMED
            } else {
                BrandAuthenticity.OFFICIAL_PHONE_BRAND
            }
            return ProtocolDetection(
                label = "Xiaomi HyperCharge / Mi Turbo Charge",
                isVerifiedPdOrPps = false,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = true,
                matchesDeviceOriginal = expectedProfile == OemChargerProfile.XIAOMI_HYPERCHARGE,
                brandAuthenticity = xiaomiAuth,
                detectedChargerBrand = detectedBrandName
            )
        }

        // 6. Non-PD Fast Charge (Quick Charge 3.0 / 4.0+ / QC 2.0 / Samsung AFC)
        if (upper.contains("[QC4") || upper.contains("QC_4")) {
            return ProtocolDetection(
                label = "Quick Charge 4.0+ (QC Fast Charge)",
                isVerifiedPdOrPps = true,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = false,
                matchesDeviceOriginal = expectedProfile == OemChargerProfile.QC_FAST_CHARGE,
                brandAuthenticity = pdBrandAuth,
                detectedChargerBrand = detectedBrandName
            )
        }
        if (upper.contains("[QC3") || upper.contains("QC_3")) {
            return ProtocolDetection(
                label = "Quick Charge 3.0+ (QC Fast Charge)",
                isVerifiedPdOrPps = false,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = true,
                matchesDeviceOriginal = expectedProfile == OemChargerProfile.QC_FAST_CHARGE,
                brandAuthenticity = if (expectedProfile == OemChargerProfile.QC_FAST_CHARGE) pdBrandAuth else BrandAuthenticity.OTHER_BRAND_CONFIRMED,
                detectedChargerBrand = detectedBrandName
            )
        }
        if (upper.contains("[QC2") || upper.contains("QC_2")) {
            return ProtocolDetection(
                label = "Non-PD Quick Charge 2.0 (Third-Party QC)",
                isVerifiedPdOrPps = false,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = true,
                matchesDeviceOriginal = false
            )
        }
        if (usbTypeFields.contains("[AFC]")) {
            return ProtocolDetection(
                label = "Samsung AFC Fast Charge (Non-PD Legacy)",
                isVerifiedPdOrPps = false,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = true,
                matchesDeviceOriginal = false
            )
        }

        val hasHighVoltageNonPd = hvCharger ||
            (hvStatusVal != null && hvStatusVal == 1) ||
            (isSamsung && effectiveOnline in listOf(12, 13, 24)) ||
            (negotiatedVoltV != null && negotiatedVoltV >= 8.5f)

        if (hasHighVoltageNonPd) {
            return ProtocolDetection(
                label = "Non-PD Fast Charge (Third-Party QC / AFC)",
                isVerifiedPdOrPps = false,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = true,
                matchesDeviceOriginal = false
            )
        }

        // 7. Standard Non-PD (e.g. Type-A->C DCP or USB data port)
        if (plugged == BatteryManager.BATTERY_PLUGGED_USB) {
            return ProtocolDetection(
                label = "USB Data Port (Non-PD)",
                isVerifiedPdOrPps = false,
                isVerifiedOplusVooc = false,
                isVerifiedHighVoltNonPd = false,
                matchesDeviceOriginal = false
            )
        }

        return ProtocolDetection(
            label = "Non-PD Standard (USB BC 1.2 / DCP)",
            isVerifiedPdOrPps = false,
            isVerifiedOplusVooc = false,
            isVerifiedHighVoltNonPd = false,
            matchesDeviceOriginal = false
        )
    }

    private fun computeDeviceMaxChargerWatts(
        plugged: Int,
        wattsLive: Float,
        wattsPeak: Float,
        negotiatedWatts: Float?,
        hvCharger: Boolean,
        samsungOnline: Int,
        intentHvStatus: Int?,
        intentMaxChargePowerW: Float?,
        intentPdMaxPowerW: Float?,
        isSamsung: Boolean,
        deviceMaxChargingWattsSpec: Int,
        detection: ProtocolDetection,
        sysfsCombined: String
    ): Pair<Int, String> {
        val deviceCap = deviceMaxChargingWattsSpec.coerceIn(5, 240)
        val measuredFloorW = maxOf(wattsLive, wattsPeak).coerceAtLeast(0f)
        val upper = sysfsCombined.uppercase(Locale.US)

        val hvStatusVal = extractSysfsInt(upper, "HV_CHARGER_STATUS") ?: intentHvStatus
        val sysfsOnlineVal = extractSysfsInt(upper, "ONLINE")
        val effectiveOnline = if (samsungOnline >= 0) samsungOnline else sysfsOnlineVal

        val pdMaxPowerW = parsePowerWatts(extractSysfsLong(upper, "PD_MAX_CHARGE_POWER", "BATTERY/PD_MAX_CHARGE_POWER"))
            ?: intentPdMaxPowerW
        val secMaxPowerW = parsePowerWatts(extractSysfsLong(upper, "MAX_CHARGE_POWER", "BATTERY/MAX_CHARGE_POWER"))
            ?: intentMaxChargePowerW
        val usbPowerMaxW = parsePowerWatts(extractSysfsLong(upper, "USB_POWER_MAX", "USB/POWER_MAX"))

        val usbVoltV = parseVoltageV(extractSysfsLong(upper, "USB_VOLTAGE_MAX", "USB/VOLTAGE_MAX"))
        val usbCurrA = parseCurrentA(extractSysfsLong(upper, "USB_CURRENT_MAX", "USB/CURRENT_MAX"))
            ?: parseCurrentA(extractSysfsLong(upper, "USB_INPUT_CURRENT_LIMIT", "USB/INPUT_CURRENT_LIMIT"))
        val usbSysfsW = if (usbVoltV != null && usbCurrA != null) {
            (usbVoltV * usbCurrA).takeIf { it in 1f..260f }
        } else null

        val dcVoltV = parseVoltageV(extractSysfsLong(upper, "DC_VOLTAGE_MAX", "SEC-DIRECT-CHARGER/VOLTAGE_MAX"))
        val dcCurrA = parseCurrentA(extractSysfsLong(upper, "DC_CURRENT_MAX", "SEC-DIRECT-CHARGER/CURRENT_MAX"))
        val dcSysfsW = if (dcVoltV != null && dcCurrA != null) {
            (dcVoltV * dcCurrA).takeIf { it in 1f..260f }
        } else null

        val wirelessVoltV = parseVoltageV(extractSysfsLong(upper, "WIRELESS_VOLTAGE_MAX", "WIRELESS/VOLTAGE_MAX"))
        val wirelessCurrA = parseCurrentA(extractSysfsLong(upper, "WIRELESS_CURRENT_MAX", "WIRELESS/CURRENT_MAX"))
        val wirelessSysfsW = if (wirelessVoltV != null && wirelessCurrA != null) {
            (wirelessVoltV * wirelessCurrA).takeIf { it in 1f..260f }
        } else null

        val intentNegotiatedW = negotiatedWatts?.takeIf { it in 1f..260f }

        // Case 1: Wireless
        if (plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS) {
            val rawWireless = wirelessSysfsW ?: intentNegotiatedW
            if (rawWireless != null && rawWireless in 2f..50f) {
                return snapCleanWatt(rawWireless, deviceCap, measuredFloorW) to "Negotiated Wireless Contract"
            }
            if (hvCharger || (hvStatusVal != null && hvStatusVal >= 1)) {
                return snapCleanWatt(15f, deviceCap, measuredFloorW) to "Fast Wireless EPP"
            }
            return snapCleanWatt(5f, deviceCap, measuredFloorW) to "Standard Qi BPP"
        }

        // Case 2: USB Data Port
        if (plugged == BatteryManager.BATTERY_PLUGGED_USB) {
            val rawUsb = (usbSysfsW ?: intentNegotiatedW)?.coerceIn(2f, 15f)
            if (rawUsb != null) {
                return rawUsb.coerceAtLeast(measuredFloorW).roundToInt().coerceIn(1, minOf(15, deviceCap)) to "USB Port Current Limit"
            }
            return maxOf(5f, measuredFloorW).roundToInt().coerceIn(1, minOf(15, deviceCap)) to "USB Port Current Limit"
        }

        // Case 3: Samsung AC / USB-C
        if (isSamsung) {
            val kernelPowerW = (pdMaxPowerW ?: secMaxPowerW)?.takeIf { it >= 4f }
            if (kernelPowerW != null) {
                return snapCleanWatt(kernelPowerW, deviceCap, measuredFloorW) to "Samsung PD/PMIC Contract"
            }

            if (hvStatusVal != null) {
                return when {
                    hvStatusVal in listOf(3, 4) || effectiveOnline == 35 -> {
                        val sfc2Target = if (dcSysfsW != null && dcSysfsW in 26f..45f) dcSysfsW else 45f
                        snapCleanWatt(sfc2Target, deviceCap, measuredFloorW) to "Super Fast Charging 2.0 (45W PPS)"
                    }
                    hvStatusVal == 2 || effectiveOnline == 33 -> {
                        snapCleanWatt(25f, deviceCap, measuredFloorW) to "Super Fast Charging (25W PPS)"
                    }
                    hvStatusVal == 1 -> {
                        if (detection.isVerifiedPdOrPps) {
                            val fixedPdW = (usbSysfsW ?: intentNegotiatedW)?.coerceIn(15f, 27f) ?: 15f
                            snapCleanWatt(fixedPdW, deviceCap, measuredFloorW) to "Negotiated USB-PD Contract"
                        } else {
                            snapCleanWatt(15f, deviceCap, measuredFloorW) to "AFC / QC 9V Limit"
                        }
                    }
                    else -> {
                        val stdW = (usbSysfsW ?: intentNegotiatedW)?.coerceIn(4f, 15f) ?: 10f
                        snapCleanWatt(stdW, deviceCap, measuredFloorW) to "Standard 5V Input Limit"
                    }
                }
            }

            if (wattsPeak >= 27.5f) {
                return snapCleanWatt(45f, deviceCap, measuredFloorW) to "Measured SFC 2.0 Tier"
            }
            if (dcSysfsW != null && dcSysfsW >= 20f) {
                return snapCleanWatt(dcSysfsW, deviceCap, measuredFloorW) to "Direct Charger Contract"
            }

            val bestContractW = maxOf(usbSysfsW ?: 0f, intentNegotiatedW ?: 0f)
            if (bestContractW >= 4f) {
                return if (detection.label.contains("PPS", ignoreCase = true) && bestContractW < 20f && wattsPeak >= 19.5f) {
                    snapCleanWatt(25f, deviceCap, measuredFloorW) to "Measured 25W PPS Tier"
                } else {
                    snapCleanWatt(bestContractW, deviceCap, measuredFloorW) to "Negotiated PMIC Contract"
                }
            }

            val protocolFallbackW = when {
                detection.label.contains("PPS", ignoreCase = true) && hvCharger -> 25f
                detection.isVerifiedPdOrPps -> 18f
                detection.isVerifiedHighVoltNonPd -> 15f
                else -> 10f
            }
            return snapCleanWatt(protocolFallbackW, deviceCap, measuredFloorW) to "Protocol Capability"
        }

        // Case 4: Non-Samsung AC / USB-C (OnePlus, OPPO, Realme, Xiaomi, Pixel, Generic)
        val contractW = (usbPowerMaxW ?: pdMaxPowerW ?: secMaxPowerW ?: usbSysfsW ?: intentNegotiatedW)
            ?.takeIf { it >= 3f }
        if (contractW != null) {
            return snapCleanWatt(contractW, deviceCap, measuredFloorW) to "Negotiated Hardware Contract"
        }

        if (wattsPeak >= 4f) {
            val estPeak = maxOf(wattsPeak * 1.06f, wattsPeak)
            return snapCleanWatt(estPeak, deviceCap, measuredFloorW) to "Measured Peak Capability"
        }

        return snapCleanWatt(10f, deviceCap, measuredFloorW) to "Standard AC Input"
    }

    private fun snapCleanWatt(rawW: Float, deviceCap: Int, measuredFloorW: Float): Int {
        val bounded = rawW.coerceAtLeast(measuredFloorW).coerceAtMost(deviceCap.toFloat())
        val snapped = when {
            bounded in 43.8f..45.8f -> 45
            bounded in 24.1f..25.8f -> 25
            bounded in 19.4f..20.6f -> 20
            bounded in 17.4f..18.6f -> 18
            bounded in 14.4f..15.6f -> 15
            bounded in 9.5f..10.5f -> 10
            else -> bounded.roundToInt().coerceAtLeast(1)
        }
        return snapped.coerceAtLeast(measuredFloorW.roundToInt().coerceAtLeast(1)).coerceAtMost(deviceCap)
    }

    private fun extractUsbVendorIdHex(idHeaderVal: String?, ccicIdsVal: String?): String? {
        idHeaderVal?.let { raw ->
            val cleaned = raw.replace("0X", "").trim()
            if (cleaned.length >= 4) {
                val tail4 = cleaned.takeLast(4).uppercase(Locale.US)
                if (tail4.matches(Regex("[0-9A-F]{4}")) && tail4 != "0000" && tail4 != "FFFF") {
                    return tail4
                }
            }
        }
        ccicIdsVal?.let { raw ->
            val m = Regex("""(?:VID[:=\s]+|0X|^|\s)([0-9A-F]{4})(?:[:\s]|$)""").find(raw.uppercase(Locale.US))
            val vid = m?.groupValues?.getOrNull(1)
            if (vid != null && vid != "0000" && vid != "FFFF") return vid
        }
        return null
    }

    private fun officialVendorIdsForBrand(brand: String): Set<String> = when {
        brand.equals("Samsung", ignoreCase = true) -> setOf("04E8")
        brand.equals("Motorola", ignoreCase = true) -> setOf("22B8", "17EF")
        brand.equals("OnePlus", ignoreCase = true) -> setOf("2A70", "22D9")
        brand.equals("OPPO", ignoreCase = true) || brand.equals("Realme", ignoreCase = true) -> setOf("22D9")
        brand.equals("Xiaomi", ignoreCase = true) || brand.equals("Redmi", ignoreCase = true) || brand.equals("POCO", ignoreCase = true) -> setOf("2717")
        brand.equals("Google", ignoreCase = true) -> setOf("18D1")
        brand.equals("Huawei", ignoreCase = true) || brand.equals("Honor", ignoreCase = true) -> setOf("12D1")
        brand.equals("Vivo", ignoreCase = true) || brand.equals("iQOO", ignoreCase = true) -> setOf("2D95")
        brand.equals("Sony", ignoreCase = true) -> setOf("0FCE")
        brand.equals("ASUS", ignoreCase = true) -> setOf("0B05")
        else -> emptySet()
    }

    private fun mapVendorIdToBrand(vidHex: String): String = when (vidHex.uppercase(Locale.US)) {
        "04E8" -> "Samsung"
        "22B8", "17EF" -> "Motorola"
        "2A70" -> "OnePlus"
        "22D9" -> "OPPO / Realme"
        "2717" -> "Xiaomi"
        "18D1" -> "Google"
        "05AC" -> "Apple"
        "291A" -> "Anker"
        "2B89" -> "UGREEN"
        "3513" -> "Baseus"
        "12D1" -> "Huawei"
        "2D95" -> "Vivo / iQOO"
        "0FCE" -> "Sony"
        "0B05" -> "ASUS"
        "05C6" -> "Qualcomm"
        else -> "Other Brand"
    }

    private fun extractSysfsInt(upperText: String, key: String): Int? {
        val m = Regex("""(?:^|[\/\s])$key\s*=\s*(-?\d+)""").find(upperText)
        return m?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun extractSysfsLong(upperText: String, vararg keys: String): Long? {
        for (key in keys) {
            val m = Regex("""(?:^|[\/\s])${Regex.escape(key)}\s*=\s*(-?\d+)""", RegexOption.MULTILINE).find(upperText)
            val parsed = m?.groupValues?.getOrNull(1)?.toLongOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun parsePowerWatts(raw: Long?): Float? {
        if (raw == null || raw <= 0L) return null
        val w = when {
            raw >= 1_000_000L -> raw / 1_000_000f // uW -> W
            raw in 1_000L..999_999L -> raw / 1_000f // mW -> W
            raw in 1L..260L -> raw.toFloat() // W
            else -> return null
        }
        return w.takeIf { it in 1f..260f }
    }

    private fun parseVoltageV(raw: Long?): Float? {
        if (raw == null || raw <= 0L) return null
        return when {
            raw >= 1_000_000L -> raw / 1_000_000f // uV -> V
            raw in 3_000L..25_000L -> raw / 1_000f // mV -> V
            else -> null
        }
    }

    private fun parseCurrentA(raw: Long?): Float? {
        if (raw == null || raw <= 0L) return null
        return when {
            raw >= 100_000L -> raw / 1_000_000f // uA -> A
            raw in 100L..20_000L -> raw / 1_000f // mA -> A
            else -> null
        }
    }

    private fun extractSysfsLine(upperText: String, key: String): String? {
        val m = Regex("""(?:^|/)$key\s*=\s*([^\r\n]+)""", RegexOption.MULTILINE).find(upperText)
        return m?.groupValues?.getOrNull(1)?.trim()
    }

    private fun computePowerStabilityPercent(): Float {
        val currentStab = if (recentCurrentSamplesMa.size >= 5) {
            val sorted = recentCurrentSamplesMa.sorted()
            val trimmed = sorted.subList(1, sorted.size - 1)
            val mean = trimmed.average().toFloat()
            if (mean < 120f) {
                96f
            } else {
                var varianceSum = 0f
                for (s in trimmed) {
                    val diff = s - mean
                    varianceSum += diff * diff
                }
                val stdDev = sqrt(varianceSum / trimmed.size)
                val cv = (stdDev / abs(mean)).coerceIn(0f, 1f)
                (100f - (cv * 70f)).coerceIn(72f, 99.5f)
            }
        } else 98f

        val voltageStab = if (recentVoltageSamplesV.size >= 5) {
            val sortedV = recentVoltageSamplesV.sorted()
            val trimmedV = sortedV.subList(1, sortedV.size - 1)
            val meanV = trimmedV.average().toFloat().coerceAtLeast(3f)
            var varV = 0f
            for (v in trimmedV) {
                val d = v - meanV
                varV += d * d
            }
            val stdV = sqrt(varV / trimmedV.size)
            val cvV = (stdV / meanV).coerceIn(0f, 0.25f)
            (100f - (cvV * 120f)).coerceIn(85f, 99.8f)
        } else 99f

        return ((voltageStab * 0.65f) + (currentStab * 0.35f)).coerceIn(75f, 99.6f)
    }

    private fun readDirectUsbAndBatterySysfs(): String? {
        val paths = listOf(
            "USB_TYPE" to "/sys/class/power_supply/usb/usb_type",
            "REAL_TYPE" to "/sys/class/power_supply/usb/real_type",
            "USB_RAW_TYPE" to "/sys/class/power_supply/usb/type",
            "PD_ACTIVE" to "/sys/class/power_supply/usb/pd_active",
            "ONLINE" to "/sys/class/power_supply/battery/online",
            "HV_CHARGER_STATUS" to "/sys/class/power_supply/battery/hv_charger_status",
            "CHARGE_TYPE" to "/sys/class/power_supply/battery/charge_type",
            "DIRECT_CHARGING_STATUS" to "/sys/class/power_supply/battery/direct_charging_status",
            "PD_MAX_CHARGE_POWER" to "/sys/class/power_supply/battery/pd_max_charge_power",
            "MAX_CHARGE_POWER" to "/sys/class/power_supply/battery/max_charge_power",
            "SEC_DC_ONLINE" to "/sys/class/power_supply/sec-direct-charger/online",
            "SEC_DC_STATUS" to "/sys/class/power_supply/sec-direct-charger/status",
            "USB_POWER_MAX" to "/sys/class/power_supply/usb/power_max",
            "USB_VOLTAGE_MAX" to "/sys/class/power_supply/usb/voltage_max",
            "USB_CURRENT_MAX" to "/sys/class/power_supply/usb/current_max",
            "USB_INPUT_CURRENT_LIMIT" to "/sys/class/power_supply/usb/input_current_limit",
            "DC_VOLTAGE_MAX" to "/sys/class/power_supply/sec-direct-charger/voltage_max",
            "DC_CURRENT_MAX" to "/sys/class/power_supply/sec-direct-charger/current_max",
            "WIRELESS_VOLTAGE_MAX" to "/sys/class/power_supply/wireless/voltage_max",
            "WIRELESS_CURRENT_MAX" to "/sys/class/power_supply/wireless/current_max",
            "PD_USB_TYPE" to "/sys/class/power_supply/pd/usb_type",
            "TYPEC_POWER_MODE" to "/sys/class/typec/port0/power_operation_mode",
            "TYPEC_PARTNER_PD" to "/sys/class/typec/port0-partner/supports_usb_power_delivery",
            "TYPEC_PD_REV" to "/sys/class/typec/port0-partner/usb_power_delivery_revision",
            "TYPEC_PORT_PD_REV" to "/sys/class/typec/port0/usb_power_delivery_revision",
            "TYPEC_PARTNER_ID_HEADER" to "/sys/class/typec/port0-partner/identity/id_header",
            "TYPEC_PARTNER_PRODUCT" to "/sys/class/typec/port0-partner/identity/product",
            "CCIC_USBPD_IDS" to "/sys/class/sec/ccic/usbpd_ids",
            "CCIC_USBPD_TYPE" to "/sys/class/sec/ccic/usbpd_type",
            "CCIC_PD_LIST" to "/sys/class/sec/ccic/pd_list",
            "VOOCCHG_ING" to "/sys/class/oplus_chg/usb/voocchg_ing",
            "FASTCHG_TYPE" to "/sys/class/oplus_chg/usb/fastchg_type",
            "OPLUS_USB_TYPE" to "/sys/class/oplus_chg/usb/usb_type"
        )
        val sb = StringBuilder()
        for ((key, path) in paths) {
            runCatching {
                val f = File(path)
                if (f.exists() && f.canRead()) {
                    val v = f.readText().trim()
                    if (v.isNotEmpty()) sb.append(key).append('=').appendLine(v)
                }
            }
        }
        // Scan Linux Type-C PD source-capabilities directly for programmable_supply (PPS APDO) without needing Shizuku/Root
        runCatching {
            File("/sys/class/typec/port0-partner/usb_power_delivery/source-capabilities").list()?.forEach { entry ->
                sb.append("PDO_CAP=").appendLine(entry)
            }
        }
        runCatching {
            File("/sys/class/usb_power_delivery").listFiles()?.forEach { pdDir ->
                File(pdDir, "source-capabilities").list()?.forEach { entry ->
                    sb.append("PDO_CAP=").appendLine(entry)
                }
            }
        }
        return sb.toString().takeIf { it.isNotBlank() }
    }
}
