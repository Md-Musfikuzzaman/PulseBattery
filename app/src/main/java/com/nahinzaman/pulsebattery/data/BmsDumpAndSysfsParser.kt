package com.nahinzaman.pulsebattery.data

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream
import kotlin.math.abs

object BmsDumpAndSysfsParser {

    private val bsohRegex = Regex("""(?:mSavedBatteryBsoh|BSOH|bsoh)[\s:=\[\]]+(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val asocRegex = Regex("""(?:mSavedBatteryAsoc|fg_asoc|ASOC)[\s:=\[\]]+(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val usageRegex = Regex("""(?:mSavedBatteryUsage|batt_discharge_level)[\s:=\[\]]+(-?\d+)""", RegexOption.IGNORE_CASE)
    private val genericSohRegex = Regex("""(?:state[_\s]of[_\s]health|battery_soh|StateOfHealth|POWER_SUPPLY_SOH)[\s:=\[\]]+(\d{1,3}(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val genericCycleRegex = Regex(
        """(?:android\.os\.extra\.CYCLE_COUNT|cycle[_\s]?count|mBatteryCycle(?:Count)?|mCycleCount|battery_cc|POWER_SUPPLY_CYCLE_COUNT|battery[_\s]cycle|batt_cycle|charge[_\s]cycle)[\s:=\[\]]+(\d+(?:\.\d+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val stickyExplicitZeroCycleRegex = Regex(
        """(?:android\.os\.extra\.CYCLE_COUNT|cycle_count)[\s:=]+0(?:\.0+)?\b""",
        RegexOption.IGNORE_CASE
    )
    private val chargeFullRegex = Regex("""(?:charge_full|fg_fullcapnom|battery_fcc|FullChargeCapacity|POWER_SUPPLY_CHARGE_FULL)\b[\s:=\[\]]+(\d{4,9})""", RegexOption.IGNORE_CASE)
    private val chargeDesignRegex = Regex("""(?:charge_full_design|design_capacity|DesignCapacity|POWER_SUPPLY_CHARGE_FULL_DESIGN)[\s:=\[\]]+(\d{4,9})""", RegexOption.IGNORE_CASE)

    private val mfgDateRegex = Regex(
        """(?:ManufactureDate|batt_manufacture_date|battery_mfg_date|manufacturing_date|oplus\.manufacture_date|pcb_date|mfg_date|ril\.rfcal_date|ro\.ril\.rfcal_date|persist\.ril\.rfcal_date|mSavedBatteryManufactureDate)[\s:=\[\]]+([0-9./-]{8,19})""",
        RegexOption.IGNORE_CASE
    )
    private val firstUseDateRegex = Regex(
        """(?:FirstUseDate|batt_first_use_date|first_usage_date|persist\.sys\.first_boot_time|mSavedBatteryFirstUseDate)[\s:=\[\]]+([0-9./-]{8,19})""",
        RegexOption.IGNORE_CASE
    )

    val SYSFS_QUERIES: List<Pair<String, String>> = listOf(
        // Samsung S25 Ultra / One UI persistent BMS & Fuel Gauge nodes
        "samsung_efs_bsoh" to "/efs/FactoryApp/bsoh",
        "samsung_efs_asoc" to "/efs/FactoryApp/asoc",
        "samsung_efs_discharge" to "/efs/FactoryApp/batt_discharge_level",
        "samsung_efs_cycle" to "/efs/FactoryApp/batt_cycle",
        "samsung_efs_mfg_date" to "/efs/FactoryApp/batt_manufacture_date",
        "samsung_efs_first_use" to "/efs/FactoryApp/batt_first_use_date",
        "samsung_bsoh" to "/sys/class/power_supply/battery/bsoh",
        "samsung_fg_asoc" to "/sys/class/power_supply/battery/fg_asoc",
        "samsung_cycle" to "/sys/class/power_supply/battery/battery_cycle",
        "samsung_fullcap" to "/sys/class/power_supply/battery/fg_fullcapnom",
        "sec_batt_cycle" to "/sys/class/sec/battery/battery_cycle",
        "sec_batt_asoc" to "/sys/class/sec/battery/fg_asoc",
        "sec_batt_bsoh" to "/sys/class/sec/battery/bsoh",

        // Standard Linux Power Supply / Pixel / Qualcomm / Custom ROMs
        "batt_soh" to "/sys/class/power_supply/battery/state_of_health",
        "batt_soh_short" to "/sys/class/power_supply/battery/soh",
        "batt_cycle" to "/sys/class/power_supply/battery/cycle_count",
        "batt_charge_full" to "/sys/class/power_supply/battery/charge_full",
        "batt_charge_design" to "/sys/class/power_supply/battery/charge_full_design",

        // Qualcomm BMS / Xiaomi HyperOS / Maxim Fuel Gauge chips (max77705 / max77779)
        "bms_soh" to "/sys/class/power_supply/bms/soh",
        "bms_cycle" to "/sys/class/power_supply/bms/cycle_count",
        "bms_charge_full" to "/sys/class/power_supply/bms/charge_full",
        "bms_charge_design" to "/sys/class/power_supply/bms/charge_full_design",
        "maxfg_soh" to "/sys/class/power_supply/maxfg/soh",
        "maxfg_cycle" to "/sys/class/power_supply/maxfg/cycle_count",
        "max77705_full" to "/sys/class/power_supply/max77705-fuelgauge/charge_full",
        "max77705_design" to "/sys/class/power_supply/max77705-fuelgauge/charge_full_design",
        "max77779_cycle" to "/sys/class/power_supply/max77779fg/cycle_count",

        // OnePlus / OPPO / Realme (Oplus BMS)
        "oplus_soh" to "/sys/class/oplus_chg/battery/battery_soh",
        "oplus_cc" to "/sys/class/oplus_chg/battery/battery_cc",
        "oplus_fcc" to "/sys/class/oplus_chg/battery/battery_fcc",
        "oplus_design" to "/sys/class/oplus_chg/battery/design_capacity",
        "oplus_mfg_date" to "/sys/class/oplus_chg/battery/battery_mfg_date",
        "oplus_mfg_date2" to "/sys/class/oplus_chg/battery/batt_manufacture_date",
        "oplus_first_use" to "/sys/class/oplus_chg/battery/first_usage_date",

        // Generic Manufacture / First-Use Dates
        "batt_mfg_date" to "/sys/class/power_supply/battery/manufacture_date",
        "batt_mfg_date2" to "/sys/class/power_supply/battery/manufacturing_date",
        "batt_first_use" to "/sys/class/power_supply/battery/first_usage_date",
        "bms_mfg_date" to "/sys/class/power_supply/bms/manufacture_date",

        // USB PD / Charger Protocol detection nodes
        "usb_type" to "/sys/class/power_supply/usb/usb_type",
        "usb_pd_active" to "/sys/class/power_supply/usb/pd_active"
    )

    private val SENTINEL_USAGE_RAW = setOf(
        0L, 9999L, 99999L, 65534L, 65535L, 32767L, 100000L
    )

    fun isValidSamsungUsageRaw(raw: Long): Boolean {
        if (raw <= 0L || raw > 350_000L) return false
        if (SENTINEL_USAGE_RAW.contains(raw)) return false
        return true
    }

    fun isValidCycleValue(cycles: Float?): Boolean {
        if (cycles == null || cycles.isNaN() || cycles.isInfinite()) return false
        if (cycles <= 0f || cycles > 3500f) return false
        val knownSentinels = floatArrayOf(999f, 999.99f, 9999f, 655.35f, 655.34f, 65535f, 327.67f, 32767f)
        for (s in knownSentinels) {
            if (abs(cycles - s) < 0.02f) return false
        }
        return true
    }

    fun parseFlexibleDateToEpochSec(rawToken: String?): Long? {
        if (rawToken.isNullOrBlank()) return null
        val cleaned = rawToken.trim().trim('[', ']', '"', '\'')
        if (cleaned.isEmpty() || cleaned == "0" || cleaned == "-1" || cleaned.all { it == '9' }) return null

        // Epoch milliseconds or seconds
        cleaned.toLongOrNull()?.let { num ->
            if (num in 1_500_000_000L..2_200_000_000L) return num
            if (num in 1_500_000_000_000L..2_200_000_000_000L) return num / 1000L
        }

        // Compact digits YYYYMMDD (e.g. 20250114) or YYMMDD
        val digits = cleaned.filter { it.isDigit() }
        if (digits.length == 8) {
            val year = digits.substring(0, 4).toIntOrNull() ?: return null
            val month = digits.substring(4, 6).toIntOrNull() ?: return null
            val day = digits.substring(6, 8).toIntOrNull() ?: return null
            if (year in 2018..2035 && month in 1..12 && day in 1..31) {
                val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                    clear()
                    set(year, month - 1, day, 12, 0, 0)
                }
                return cal.timeInMillis / 1000L
            }
        }
        return null
    }

    // Dynamically probes both known SYSFS_QUERIES and all world-readable /sys/class/power_supply/
    // chip directories & uevent files so maximum hardware data is extracted with ZERO ADB or SysDump.
    fun readDirectSysfsMetrics(defaultRatedMah: Int): ParsedBmsMetrics {
        val map = mutableMapOf<String, String>()
        for ((key, path) in SYSFS_QUERIES) {
            runCatching {
                val f = File(path)
                if (f.exists() && f.canRead()) {
                    val text = f.readText().trim()
                    if (text.isNotEmpty()) map[key] = text
                }
            }
        }

        val baseParsed = parseKeyValueSysfsMap(map, defaultRatedMah)

        var ueventMerged = ParsedBmsMetrics()
        runCatching {
            val psDir = File("/sys/class/power_supply")
            val children = psDir.listFiles() ?: emptyArray()
            for (dir in children) {
                val uevent = File(dir, "uevent")
                if (uevent.exists() && uevent.canRead()) {
                    val parsedUevent = uevent.bufferedReader().useLines { lines ->
                        parseDumpLines(lines, defaultRatedMah)
                    }
                    ueventMerged = mergeMetrics(ueventMerged, parsedUevent)
                }
            }
        }

        return mergeMetrics(baseParsed, ueventMerged)
    }

    fun parseKeyValueSysfsMap(map: Map<String, String>, defaultRatedMah: Int): ParsedBmsMetrics {
        if (map.isEmpty()) return ParsedBmsMetrics()

        fun validHealth(raw: String?): Float? {
            val v = raw?.trim()?.toFloatOrNull() ?: return null
            val normalized = when {
                v in 15f..110f -> v
                v in 150f..1100f -> v / 10f
                v in 1500f..11000f -> v / 100f
                else -> return null
            }
            return normalized.coerceIn(1f, 100f)
        }

        fun normalizeCapacityMah(raw: String?): Int? {
            val v = raw?.trim()?.toLongOrNull() ?: return null
            return when {
                v in 1_000_000L..40_000_000L -> (v / 1000L).toInt()
                v in 1000L..35_000L -> v.toInt()
                else -> null
            }
        }

        val fullMah = normalizeCapacityMah(map["batt_charge_full"])
            ?: normalizeCapacityMah(map["bms_charge_full"])
            ?: normalizeCapacityMah(map["oplus_fcc"])
            ?: normalizeCapacityMah(map["max77705_full"])
            ?: normalizeCapacityMah(map["samsung_fullcap"])

        val designMah = normalizeCapacityMah(map["batt_charge_design"])
            ?: normalizeCapacityMah(map["bms_charge_design"])
            ?: normalizeCapacityMah(map["oplus_design"])
            ?: normalizeCapacityMah(map["max77705_design"])
            ?: defaultRatedMah.takeIf { it > 1000 }

        var detail = ""
        val health = validHealth(map["samsung_efs_bsoh"])?.also { detail = "Samsung EFS BSOH" }
            ?: validHealth(map["samsung_bsoh"])?.also { detail = "Samsung BMS BSOH" }
            ?: validHealth(map["sec_batt_bsoh"])?.also { detail = "Samsung SEC BSOH" }
            ?: validHealth(map["samsung_efs_asoc"])?.also { detail = "Samsung EFS ASOC" }
            ?: validHealth(map["oplus_soh"])?.also { detail = "Oplus BMS SOH" }
            ?: validHealth(map["samsung_fg_asoc"])?.also { detail = "Samsung Fuel Gauge ASOC" }
            ?: validHealth(map["sec_batt_asoc"])?.also { detail = "Samsung SEC ASOC" }
            ?: validHealth(map["batt_soh"])?.also { detail = "Kernel Fuel Gauge SOH" }
            ?: validHealth(map["batt_soh_short"])?.also { detail = "Kernel SOH" }
            ?: validHealth(map["bms_soh"])?.also { detail = "Qualcomm BMS SOH" }
            ?: validHealth(map["maxfg_soh"])?.also { detail = "Maxim Fuel Gauge SOH" }
            ?: run {
                if (fullMah != null && designMah != null && designMah > 1000) {
                    val ratio = (fullMah.toFloat() / designMah.toFloat()) * 100f
                    if (ratio in 20f..112f) {
                        detail = "Fuel Gauge FCC ($fullMah / $designMah mAh)"
                        ratio.coerceAtMost(100f)
                    } else null
                } else null
            }

        val efsDischarge = map["samsung_efs_discharge"]?.trim()?.toLongOrNull()
            ?.takeIf { isValidSamsungUsageRaw(it) }
        val cycles: Float? = when {
            efsDischarge != null -> (efsDischarge / 100f).takeIf { isValidCycleValue(it) }
            else -> listOf(
                map["samsung_efs_cycle"],
                map["sec_batt_cycle"],
                map["samsung_cycle"],
                map["oplus_cc"],
                map["bms_cycle"],
                map["maxfg_cycle"],
                map["max77779_cycle"],
                map["batt_cycle"]
            ).firstNotNullOfOrNull { raw ->
                val v = raw?.trim()?.toFloatOrNull()
                if (isValidCycleValue(v)) v else null
            }
        }

        val mfgSec = parseFlexibleDateToEpochSec(map["samsung_efs_mfg_date"])
            ?: parseFlexibleDateToEpochSec(map["oplus_mfg_date"])
            ?: parseFlexibleDateToEpochSec(map["oplus_mfg_date2"])
            ?: parseFlexibleDateToEpochSec(map["batt_mfg_date"])
            ?: parseFlexibleDateToEpochSec(map["batt_mfg_date2"])
            ?: parseFlexibleDateToEpochSec(map["bms_mfg_date"])
        val firstUseSec = parseFlexibleDateToEpochSec(map["samsung_efs_first_use"])
            ?: parseFlexibleDateToEpochSec(map["oplus_first_use"])
            ?: parseFlexibleDateToEpochSec(map["batt_first_use"])

        val usbHint = buildString {
            map["usb_type"]?.let { append(it).append(' ') }
            map["usb_pd_active"]?.let { append("ACTIVE=").append(it) }
        }.trim().takeIf { it.isNotEmpty() }

        val resolvedMfgSource = when {
            map["samsung_efs_mfg_date"] != null && mfgSec != null -> "Samsung Factory EFS"
            (map["oplus_mfg_date"] != null || map["oplus_mfg_date2"] != null) && mfgSec != null -> "OnePlus / Oplus BMS"
            mfgSec != null -> "Hardware Battery Chip"
            else -> ""
        }
        val resolvedFirstUseSource = when {
            map["samsung_efs_first_use"] != null && firstUseSec != null -> "Samsung Factory EFS"
            map["oplus_first_use"] != null && firstUseSec != null -> "OnePlus / Oplus BMS"
            firstUseSec != null -> "Hardware First Use"
            else -> ""
        }

        return ParsedBmsMetrics(
            healthPercent = health,
            cycleCount = cycles,
            fullChargeMah = fullMah,
            designCapacityMah = designMah,
            manufacturingDateEpochSec = mfgSec,
            firstUsageDateEpochSec = firstUseSec,
            manufacturingDateSource = resolvedMfgSource,
            firstUsageDateSource = resolvedFirstUseSource,
            usbProtocolHint = usbHint,
            sourceDetail = detail
        )
    }

    /**
     * Strict Samsung BMS parser for secondary/historical logs (dropbox, logcat, cached dumpstate):
     * ONLY matches explicit Samsung BMS keys (`mSavedBatteryUsage`, `batt_discharge_level`, `mSavedBatteryBsoh`,
     * `mSavedBatteryAsoc`, `ManufactureDate`, `FirstUseDate`) so random numbers in logs never pollute cycles!
     */
    fun parseSamsungStrictBmsLines(lines: Sequence<String>, defaultRatedMah: Int): ParsedBmsMetrics {
        var bsoh: Float? = null
        var asoc: Float? = null
        var bestUsageRaw: Long? = null
        var mfgSec: Long? = null
        var firstUseSec: Long? = null

        for (line in lines) {
            if (
                !line.contains("mSavedBattery", ignoreCase = true) &&
                !line.contains("batt_discharge_level", ignoreCase = true) &&
                !line.contains("rfcal_date", ignoreCase = true) &&
                !line.contains("first_boot_time", ignoreCase = true) &&
                !line.contains("ManufactureDate", ignoreCase = true) &&
                !line.contains("FirstUseDate", ignoreCase = true)
            ) {
                continue
            }

            bsohRegex.find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { raw ->
                val norm = when {
                    raw in 15f..110f -> raw.coerceAtMost(100f)
                    raw in 150f..1100f -> (raw / 10f).coerceAtMost(100f)
                    raw in 1500f..11000f -> (raw / 100f).coerceAtMost(100f)
                    else -> null
                }
                if (norm != null && (bsoh == null || (bsoh == 100f && norm < 100f))) {
                    bsoh = norm
                }
            }

            asocRegex.find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { raw ->
                if (raw in 15f..110f) {
                    val clamped = raw.coerceAtMost(100f)
                    if (asoc == null || (asoc == 100f && clamped < 100f)) {
                        asoc = clamped
                    }
                }
            }

            usageRegex.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { raw ->
                if (isValidSamsungUsageRaw(raw)) {
                    if (bestUsageRaw == null || raw > bestUsageRaw!!) {
                        bestUsageRaw = raw
                    }
                }
            }

            if (mfgSec == null) {
                mfgDateRegex.find(line)?.groupValues?.getOrNull(1)?.let { token ->
                    mfgSec = parseFlexibleDateToEpochSec(token)
                }
            }

            if (firstUseSec == null) {
                firstUseDateRegex.find(line)?.groupValues?.getOrNull(1)?.let { token ->
                    firstUseSec = parseFlexibleDateToEpochSec(token)
                }
            }
        }

        val finalHealth = when {
            bsoh != null && asoc != null -> if (bsoh == 100f && asoc!! in 50f..99.4f) asoc else bsoh
            bsoh != null -> bsoh
            else -> asoc
        }
        val finalCycles = bestUsageRaw?.let { it / 100f }?.takeIf { isValidCycleValue(it) }

        return ParsedBmsMetrics(
            healthPercent = finalHealth,
            cycleCount = finalCycles,
            designCapacityMah = defaultRatedMah.takeIf { it > 1000 },
            manufacturingDateEpochSec = mfgSec,
            firstUsageDateEpochSec = firstUseSec,
            manufacturingDateSource = if (mfgSec != null) "Samsung Hardware Calibration" else "",
            firstUsageDateSource = if (firstUseSec != null) "Samsung BMS First Use" else "",
            sourceDetail = if (finalHealth != null) "Samsung BMS Log" else ""
        )
    }

    fun parseDumpLines(lines: Sequence<String>, defaultRatedMah: Int): ParsedBmsMetrics {
        var bsoh: Float? = null
        var asoc: Float? = null
        var genericSoh: Float? = null
        var bestSamsungUsageRaw: Long? = null
        var bestGenericCycles: Float? = null
        var fullMah: Int? = null
        var designMah: Int? = null
        var usbHint: String? = null
        var mfgSec: Long? = null
        var firstUseSec: Long? = null

        for (line in lines) {
            if (
                !line.contains("Battery", ignoreCase = true) &&
                !line.contains("bsoh", ignoreCase = true) &&
                !line.contains("asoc", ignoreCase = true) &&
                !line.contains("cycle", ignoreCase = true) &&
                !line.contains("usage", ignoreCase = true) &&
                !line.contains("charge_full", ignoreCase = true) &&
                !line.contains("state_of_health", ignoreCase = true) &&
                !line.contains("battery_soh", ignoreCase = true) &&
                !line.contains("POWER_SUPPLY_", ignoreCase = true) &&
                !line.contains("batt_discharge_level", ignoreCase = true) &&
                !line.contains("rfcal_date", ignoreCase = true) &&
                !line.contains("first_boot_time", ignoreCase = true) &&
                !line.contains("ManufactureDate", ignoreCase = true) &&
                !line.contains("FirstUseDate", ignoreCase = true)
            ) {
                continue
            }

            if (usbHint == null && line.contains("POWER_SUPPLY_USB_TYPE", ignoreCase = true)) {
                usbHint = line.substringAfter('=', "").trim().takeIf { it.isNotEmpty() }
            }

            bsohRegex.find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { raw ->
                val norm = when {
                    raw in 15f..110f -> raw.coerceAtMost(100f)
                    raw in 150f..1100f -> (raw / 10f).coerceAtMost(100f)
                    raw in 1500f..11000f -> (raw / 100f).coerceAtMost(100f)
                    else -> null
                }
                if (norm != null && (bsoh == null || (bsoh == 100f && norm < 100f))) {
                    bsoh = norm
                }
            }

            asocRegex.find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { raw ->
                if (raw in 15f..110f) {
                    val clamped = raw.coerceAtMost(100f)
                    if (asoc == null || (asoc == 100f && clamped < 100f)) {
                        asoc = clamped
                    }
                }
            }

            usageRegex.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { raw ->
                if (isValidSamsungUsageRaw(raw)) {
                    if (bestSamsungUsageRaw == null || raw > bestSamsungUsageRaw!!) {
                        bestSamsungUsageRaw = raw
                    }
                }
            }

            if (genericSoh == null) {
                genericSohRegex.find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { raw ->
                    if (raw in 15f..105f) genericSoh = raw.coerceAtMost(100f)
                }
            }

            genericCycleRegex.find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { raw ->
                if (isValidCycleValue(raw)) {
                    if (bestGenericCycles == null || raw > bestGenericCycles!!) {
                        bestGenericCycles = raw
                    }
                }
            }

            if (fullMah == null && !line.contains("design", ignoreCase = true) && !line.contains("DESIGN")) {
                chargeFullRegex.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { raw ->
                    fullMah = if (raw >= 1_000_000L) (raw / 1000L).toInt() else raw.toInt()
                }
            }

            if (designMah == null) {
                chargeDesignRegex.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { raw ->
                    designMah = if (raw >= 1_000_000L) (raw / 1000L).toInt() else raw.toInt()
                }
            }

            if (mfgSec == null) {
                mfgDateRegex.find(line)?.groupValues?.getOrNull(1)?.let { token ->
                    mfgSec = parseFlexibleDateToEpochSec(token)
                }
            }

            if (firstUseSec == null) {
                firstUseDateRegex.find(line)?.groupValues?.getOrNull(1)?.let { token ->
                    firstUseSec = parseFlexibleDateToEpochSec(token)
                }
            }
        }

        val resolvedDesign = designMah ?: defaultRatedMah.takeIf { it > 1000 }
        var detail = ""
        val finalHealth = when {
            bsoh != null && asoc != null -> {
                if (bsoh == 100f && asoc!! in 50f..99.4f) {
                    detail = "Samsung BMS (mSavedBatteryAsoc)"
                    asoc
                } else {
                    detail = "Samsung BMS (mSavedBatteryBsoh)"
                    bsoh
                }
            }
            bsoh != null -> {
                detail = "Samsung BMS (mSavedBatteryBsoh)"
                bsoh
            }
            asoc != null -> {
                detail = "Samsung BMS (mSavedBatteryAsoc)"
                asoc
            }
            genericSoh != null -> {
                detail = "System BMS State of Health"
                genericSoh
            }
            fullMah != null && resolvedDesign != null && resolvedDesign > 1000 -> {
                val pct = (fullMah!!.toFloat() / resolvedDesign.toFloat()) * 100f
                if (pct in 20f..112f) {
                    detail = "BMS Full Charge Capacity ($fullMah mAh)"
                    pct.coerceAtMost(100f)
                } else null
            }
            else -> null
        }

        val finalCycles = when {
            bestSamsungUsageRaw != null -> (bestSamsungUsageRaw!! / 100f).takeIf { isValidCycleValue(it) }
            bestGenericCycles != null -> bestGenericCycles.takeIf { isValidCycleValue(it) }
            else -> null
        }

        return ParsedBmsMetrics(
            healthPercent = finalHealth,
            cycleCount = finalCycles,
            fullChargeMah = fullMah,
            designCapacityMah = resolvedDesign,
            manufacturingDateEpochSec = mfgSec,
            firstUsageDateEpochSec = firstUseSec,
            manufacturingDateSource = if (mfgSec != null) "Hardware BMS / RF Cal" else "",
            firstUsageDateSource = if (firstUseSec != null) "Hardware BMS First Use" else "",
            usbProtocolHint = usbHint,
            sourceDetail = detail
        )
    }

    fun parseSysDumpUri(context: Context, uri: Uri, defaultRatedMah: Int): ParsedBmsMetrics {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: ""
        val pathStr = uri.toString().lowercase()
        val isZip = mime.contains("zip") || pathStr.endsWith(".zip")

        resolver.openInputStream(uri)?.use { inputStream ->
            return if (isZip) {
                parseZipBugreportStream(inputStream, defaultRatedMah)
            } else {
                BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), 64 * 1024).useLines { seq ->
                    parseDumpLines(seq, defaultRatedMah)
                }
            }
        }
        return ParsedBmsMetrics()
    }

    private fun parseZipBugreportStream(inputStream: InputStream, defaultRatedMah: Int): ParsedBmsMetrics {
        var best = ParsedBmsMetrics()
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.lowercase()
                if (!entry.isDirectory && (
                        name.contains("dumpstate") ||
                            name.contains("bugreport") ||
                            name.contains("battery") ||
                            name.endsWith(".txt") ||
                            name.endsWith(".log")
                        )
                ) {
                    val reader = BufferedReader(InputStreamReader(zis, Charsets.UTF_8), 64 * 1024)
                    val parsed = parseDumpLines(reader.lineSequence(), defaultRatedMah)
                    best = mergeMetrics(best, parsed)
                    if (best.healthPercent != null && best.cycleCount != null) break
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return best
    }

    fun parseStickyBatteryBroadcast(lines: Sequence<String>, defaultRatedMah: Int): ParsedBmsMetrics {
        val collected = lines.toList()
        if (collected.isEmpty()) return ParsedBmsMetrics()
        val parsed = parseDumpLines(collected.asSequence(), defaultRatedMah)
        val sawExplicitZero = parsed.cycleCount == null &&
            collected.any { stickyExplicitZeroCycleRegex.containsMatchIn(it) }
        return if (sawExplicitZero) {
            parsed.copy(diagnosticNote = "STICKY_EXPLICIT_ZERO")
        } else {
            parsed
        }
    }

    fun mergeMetrics(primary: ParsedBmsMetrics, secondary: ParsedBmsMetrics): ParsedBmsMetrics {
        val validPrimaryCycles = primary.cycleCount?.takeIf { isValidCycleValue(it) }
        val validSecondaryCycles = secondary.cycleCount?.takeIf { isValidCycleValue(it) }
        return ParsedBmsMetrics(
            healthPercent = primary.healthPercent ?: secondary.healthPercent,
            cycleCount = validPrimaryCycles ?: validSecondaryCycles,
            fullChargeMah = primary.fullChargeMah ?: secondary.fullChargeMah,
            designCapacityMah = primary.designCapacityMah ?: secondary.designCapacityMah,
            manufacturingDateEpochSec = primary.manufacturingDateEpochSec ?: secondary.manufacturingDateEpochSec,
            firstUsageDateEpochSec = primary.firstUsageDateEpochSec ?: secondary.firstUsageDateEpochSec,
            manufacturingDateSource = primary.manufacturingDateSource.ifBlank { secondary.manufacturingDateSource },
            firstUsageDateSource = primary.firstUsageDateSource.ifBlank { secondary.firstUsageDateSource },
            chargingPolicy = primary.chargingPolicy ?: secondary.chargingPolicy,
            usbProtocolHint = primary.usbProtocolHint ?: secondary.usbProtocolHint,
            sourceDetail = primary.sourceDetail.ifBlank { secondary.sourceDetail },
            shizukuUid = primary.shizukuUid ?: secondary.shizukuUid,
            diagnosticNote = primary.diagnosticNote.ifBlank { secondary.diagnosticNote }
        )
    }
}
