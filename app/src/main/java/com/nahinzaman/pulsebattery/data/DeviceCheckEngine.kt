package com.nahinzaman.pulsebattery.data

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs

enum class DeviceBrandOption(
    val displayName: String,
    val portalLabel: String,
    val portalUrl: String
) {
    AUTO("Auto", "Official Support", "https://www.imei.info/"),
    SAMSUNG("Samsung", "Samsung Support", "https://www.samsung.com/support/"),
    ONEPLUS("OnePlus", "OnePlus Warranty", "https://www.oneplus.com/support/authentic"),
    MOTOROLA("Motorola", "Motorola Support", "https://support.motorola.com/"),
    APPLE("Apple", "Apple Coverage", "https://checkcoverage.apple.com/"),
    PIXEL("Pixel", "Google Devices", "https://store.google.com/my-devices"),
    XIAOMI("Xiaomi", "Xiaomi Verify", "https://i.mi.com/support/imei"),
    REALME("Realme", "Realme Check", "https://www.realme.com/support/phonecheck"),
    OPPO("OPPO", "OPPO Support", "https://www.oppo.com/en/support/auth-inquiry/")
}

enum class WarrantyState {
    IN_WARRANTY,
    EXPIRED,
    ESTIMATED_IN_WARRANTY,
    ESTIMATED_EXPIRED,
    VERIFY_OFFICIAL
}

data class SavedDeviceCheckRecord(
    val id: String,
    val imei: String,
    val serial: String,
    val brand: DeviceBrandOption,
    val model: String,
    val color: String,
    val region: String,
    val activationDateEpochMs: Long?,
    val warrantyExpiryEpochMs: Long?,
    val manufactureDateText: String,
    val warrantyMonths: Int,
    val updatedAtMs: Long
)

data class DeviceCheckReport(
    val isThisDevice: Boolean,
    val imei: String,
    val serial: String,
    val brand: DeviceBrandOption,
    val brandDisplay: String,
    val imeiValidLuhn: Boolean?,
    val imeiTac: String,
    val imeiReportingBody: String,
    val serialFormatNote: String,
    val factoryLocation: String,
    val modelName: String,
    val modelCode: String,
    val color: String,
    val regionOrCsc: String,
    val manufactureDateText: String,
    val activationDateText: String,
    val warrantyState: WarrantyState,
    val warrantyBadgeTitle: String,
    val warrantyDateLine: String,
    val warrantyCountdownText: String,
    val warrantyMonths: Int,
    val officialPortalLabel: String,
    val officialPortalUrl: String,
    val androidVersionLine: String = "",
    val securityPatchLine: String = "",
    val batterySummaryLine: String = "",
    val dataSourceNote: String = "",
    val hasOfficialSavedRecord: Boolean = false,
    val savedActivationEpochMs: Long? = null,
    val savedExpiryEpochMs: Long? = null,
    val extraFields: List<Pair<String, String>> = emptyList(),
    val apiStatusNote: String = ""
)

object DeviceCheckEngine {

    private const val PREFS_NAME = "pulse_device_check_prefs"
    private const val KEY_SAVED_RECORDS = "saved_records_json"
    private const val KEY_THIS_PHONE_COLOR = "this_phone_color"
    private const val KEY_THIS_PHONE_REGION = "this_phone_region"
    private const val KEY_THIS_PHONE_IMEI = "this_phone_imei"
    private const val KEY_THIS_PHONE_SERIAL = "this_phone_serial"
    private const val KEY_THIS_PHONE_ACTIVATION_MS = "this_phone_activation_ms"
    private const val KEY_THIS_PHONE_EXPIRY_MS = "this_phone_expiry_ms"
    private const val KEY_WARRANTY_MONTHS = "default_warranty_months"

    fun getDefaultWarrantyMonths(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_WARRANTY_MONTHS, 12).let { if (it == 24) 24 else 12 }
    }

    fun setDefaultWarrantyMonths(context: Context, months: Int) {
        val clean = if (months == 24) 24 else 12
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_WARRANTY_MONTHS, clean).apply()
    }

    fun isValidLuhnImei(raw: String): Boolean {
        val digits = raw.filter { it.isDigit() }
        if (digits.length != 15) return false
        var sum = 0
        for (i in 0 until 15) {
            var d = digits[i] - '0'
            if (i % 2 == 1) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
        }
        return sum % 10 == 0
    }

    // Verified GSMA Reporting Body Identifiers (PRD TS.06)
    private fun resolveGsmaReportingBody(tac: String): String {
        if (tac.length < 2) return ""
        return when (tac.substring(0, 2)) {
            "01" -> "CTIA (United States)"
            "35" -> "TÜV SÜD / BABT (UK / Global)"
            "86" -> "TAF (China)"
            "91" -> "MSAI (India, Legacy)"
            "99" -> "GHA (Global Multi-RAT)"
            "44", "45" -> "BABT (UK, Legacy)"
            "50", "51", "52", "53", "54" -> "European Legacy RBI"
            else -> "GSMA RBI ${tac.substring(0, 2)}"
        }
    }

    // Verified TAC prefix matches (from FCC / GSMA-referenced public listings only; never guessed)
    private fun lookupVerifiedTacModel(tac: String): Pair<DeviceBrandOption, String>? {
        if (tac.length < 6) return null
        return when {
            tac.startsWith("358972") || tac.startsWith("350207") ->
                DeviceBrandOption.SAMSUNG to "Samsung Galaxy S25 Ultra (SM-S938)"
            else -> null
        }
    }

    private fun readSystemProperty(key: String): String? {
        return runCatching {
            val spClass = Class.forName("android.os.SystemProperties")
            val getMethod = spClass.getMethod("get", String::class.java)
            (getMethod.invoke(null, key) as? String)?.trim()?.takeIf {
                it.isNotEmpty() && !it.equals("unknown", ignoreCase = true)
            }
        }.getOrNull()
    }

    private fun detectBrandFromCurrentPhone(): DeviceBrandOption {
        val upper = "${Build.MANUFACTURER.orEmpty()} ${Build.BRAND.orEmpty()}".uppercase(Locale.US)
        return when {
            upper.contains("SAMSUNG") -> DeviceBrandOption.SAMSUNG
            upper.contains("ONEPLUS") -> DeviceBrandOption.ONEPLUS
            upper.contains("MOTOROLA") -> DeviceBrandOption.MOTOROLA
            upper.contains("GOOGLE") -> DeviceBrandOption.PIXEL
            upper.contains("XIAOMI") || upper.contains("REDMI") || upper.contains("POCO") -> DeviceBrandOption.XIAOMI
            upper.contains("REALME") -> DeviceBrandOption.REALME
            upper.contains("OPPO") -> DeviceBrandOption.OPPO
            else -> DeviceBrandOption.AUTO
        }
    }

    private fun detectBrandFromSerial(sn: String): DeviceBrandOption? {
        val s = sn.trim().uppercase(Locale.US)
        if (s.length == 11 && s.startsWith("R") && s[3] in "MNRTWXYZ" && s[4] in "123456789ABC") {
            return DeviceBrandOption.SAMSUNG
        }
        if (s.length == 14 && s[0] in '1'..'7' && s[1] in "123456789ABC" &&
            s.substring(2, 4).all { it.isDigit() } &&
            s.substring(2, 4).toIntOrNull() in 1..31
        ) {
            return DeviceBrandOption.PIXEL
        }
        return null
    }

    private data class SerialDecoded(
        val brandHint: DeviceBrandOption?,
        val mfgEpochMs: Long?,
        val mfgDisplay: String,
        val factoryLocation: String,
        val formatNote: String
    )

    private fun decodeSerialNumber(rawSn: String, selectedBrand: DeviceBrandOption): SerialDecoded {
        val sn = rawSn.trim().uppercase(Locale.US)
        if (sn.isEmpty()) return SerialDecoded(null, null, "", "", "")

        // 1. Samsung 11-character mobile Serial Number format:
        //    [0..2] Factory prefix, [3] Year code (M=2019..Z=2026), [4] Month (1-9, A=Oct, B=Nov, C=Dec)
        val trySamsung = selectedBrand == DeviceBrandOption.SAMSUNG ||
            (selectedBrand == DeviceBrandOption.AUTO && sn.length == 11 && sn.startsWith("R"))
        if (trySamsung && sn.length == 11) {
            val yearMap = mapOf(
                'M' to 2019,
                'N' to 2020,
                'R' to 2021,
                'T' to 2022,
                'W' to 2023,
                'X' to 2024,
                'Y' to 2025,
                'Z' to 2026
            )
            val monthMap = mapOf(
                '1' to 0, '2' to 1, '3' to 2, '4' to 3, '5' to 4, '6' to 5,
                '7' to 6, '8' to 7, '9' to 8, 'A' to 9, 'B' to 10, 'C' to 11
            )
            val year = yearMap[sn[3]]
            val monthIdx = monthMap[sn[4]]
            if (year != null && monthIdx != null) {
                val prefix = sn.substring(0, 3)
                val factory = when (prefix) {
                    "R3C" -> "South Korea (Suwon / Gumi)"
                    "R5C" -> "Vietnam (SEV / SEHV)"
                    "RZ8" -> "India (Noida, SEHI)"
                    else -> "Samsung Plant ($prefix)"
                }
                val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                    clear()
                    set(year, monthIdx, 15, 12, 0, 0)
                }
                val monthName = SimpleDateFormat("MMMM yyyy", Locale.US).format(cal.time)
                return SerialDecoded(
                    brandHint = DeviceBrandOption.SAMSUNG,
                    mfgEpochMs = cal.timeInMillis,
                    mfgDisplay = monthName,
                    factoryLocation = factory,
                    formatNote = "Samsung 11-char SN decoded"
                )
            }
        }

        // 2. Google Pixel 14-character Serial Number format:
        //    [0] Year digit (1=2021..7=2027), [1] Month (1-9, A-C), [2..3] Day (01-31)
        val tryPixel = selectedBrand == DeviceBrandOption.PIXEL ||
            (selectedBrand == DeviceBrandOption.AUTO && sn.length == 14)
        if (tryPixel && sn.length == 14) {
            val yearDigit = sn[0].digitToIntOrNull()
            val monthMap = mapOf(
                '1' to 0, '2' to 1, '3' to 2, '4' to 3, '5' to 4, '6' to 5,
                '7' to 6, '8' to 7, '9' to 8, 'A' to 9, 'B' to 10, 'C' to 11
            )
            val monthIdx = monthMap[sn[1]]
            val day = sn.substring(2, 4).toIntOrNull()
            if (yearDigit != null && yearDigit in 1..7 && monthIdx != null && day != null && day in 1..31) {
                val year = 2020 + yearDigit
                val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
                    clear()
                    set(year, monthIdx, day, 12, 0, 0)
                }
                val fullDate = SimpleDateFormat("MMM dd, yyyy", Locale.US).format(cal.time)
                return SerialDecoded(
                    brandHint = DeviceBrandOption.PIXEL,
                    mfgEpochMs = cal.timeInMillis,
                    mfgDisplay = fullDate,
                    factoryLocation = "Google Pixel Factory",
                    formatNote = "Google Pixel 14-char SN decoded"
                )
            }
        }

        val formatDesc = when {
            sn.length in 10..12 && selectedBrand == DeviceBrandOption.APPLE ->
                "Apple SN format — check Apple Coverage for exact data"
            sn.length in 8..16 ->
                "Valid length (${sn.length} chars) — verify details on official portal"
            else ->
                "Custom SN (${sn.length} chars) — verify on official portal"
        }
        return SerialDecoded(null, null, "", "", formatDesc)
    }

    private fun computeWarrantyOutcome(
        exactExpiryMs: Long?,
        exactActivationMs: Long?,
        estimatedMfgMs: Long?,
        warrantyMonths: Int
    ): Triple<WarrantyState, String, Pair<String, String>> {
        val nowMs = System.currentTimeMillis()
        val sdf = SimpleDateFormat("MMM dd, yyyy", Locale.US)

        fun formatDaysDiff(targetMs: Long): String {
            val diffDays = TimeUnit.MILLISECONDS.toDays(targetMs - nowMs)
            return when {
                diffDays > 365 -> {
                    val yrs = diffDays / 365
                    val rem = diffDays % 365
                    "$yrs yr ${rem}d remaining"
                }
                diffDays > 0 -> "$diffDays days remaining"
                diffDays == 0L -> "Expires today"
                abs(diffDays) > 365 -> {
                    val yrs = abs(diffDays) / 365
                    val rem = abs(diffDays) % 365
                    "Expired $yrs yr ${rem}d ago"
                }
                else -> "Expired ${abs(diffDays)} days ago"
            }
        }

        // 1. Official / Verified Expiry Date
        if (exactExpiryMs != null && exactExpiryMs > 0L) {
            val dateStr = sdf.format(Date(exactExpiryMs))
            val inWarranty = exactExpiryMs >= nowMs
            val state = if (inWarranty) WarrantyState.IN_WARRANTY else WarrantyState.EXPIRED
            val badge = if (inWarranty) "HAS WARRANTY" else "WARRANTY EXPIRED"
            val line = if (inWarranty) "Valid till $dateStr" else "Expired on $dateStr"
            return Triple(state, badge, line to formatDaysDiff(exactExpiryMs))
        }

        // 2. Exact Activation Date + Warranty Period (12 or 24 months)
        if (exactActivationMs != null && exactActivationMs > 0L) {
            val cal = Calendar.getInstance(Locale.US).apply {
                timeInMillis = exactActivationMs
                add(Calendar.MONTH, warrantyMonths)
            }
            val expiryMs = cal.timeInMillis
            val dateStr = sdf.format(Date(expiryMs))
            val inWarranty = expiryMs >= nowMs
            val state = if (inWarranty) WarrantyState.IN_WARRANTY else WarrantyState.EXPIRED
            val badge = if (inWarranty) "HAS WARRANTY" else "WARRANTY EXPIRED"
            val line = if (inWarranty) "Valid till $dateStr ($warrantyMonths mo)" else "Expired on $dateStr ($warrantyMonths mo)"
            return Triple(state, badge, line to formatDaysDiff(expiryMs))
        }

        // 3. Estimated Window from SN Manufacture Date (explicitly labeled as estimated!)
        if (estimatedMfgMs != null && estimatedMfgMs > 0L) {
            val cal = Calendar.getInstance(Locale.US).apply {
                timeInMillis = estimatedMfgMs
                add(Calendar.MONTH, warrantyMonths)
            }
            val estExpiryMs = cal.timeInMillis
            val dateStr = SimpleDateFormat("MMMM yyyy", Locale.US).format(Date(estExpiryMs))
            val inWindow = estExpiryMs >= nowMs
            val state = if (inWindow) WarrantyState.ESTIMATED_IN_WARRANTY else WarrantyState.ESTIMATED_EXPIRED
            val badge = if (inWindow) "EST. IN WARRANTY" else "EST. EXPIRED"
            val line = if (inWindow) "Est. till ~$dateStr (from Mfg Date)" else "Est. expired ~$dateStr (from Mfg Date)"
            val note = "Verify exact expiry on official brand portal"
            return Triple(state, badge, line to note)
        }

        return Triple(
            WarrantyState.VERIFY_OFFICIAL,
            "VERIFY ON OFFICIAL PORTAL",
            "Server-side warranty requires OEM lookup" to "Tap Verify Official below or save your official result"
        )
    }

    fun buildLookupReport(
        context: Context,
        rawImei: String,
        rawSerial: String,
        selectedBrand: DeviceBrandOption,
        warrantyMonths: Int
    ): DeviceCheckReport {
        val cleanImei = rawImei.filter { it.isDigit() }
        val cleanSn = rawSerial.trim().uppercase(Locale.US)

        val imeiValid: Boolean? = if (cleanImei.isNotEmpty()) isValidLuhnImei(cleanImei) else null
        val tac = if (cleanImei.length >= 8) cleanImei.substring(0, 8) else ""
        val rbi = if (tac.isNotEmpty()) resolveGsmaReportingBody(tac) else ""
        val tacHint = if (tac.isNotEmpty()) lookupVerifiedTacModel(tac) else null

        val decodedSn = decodeSerialNumber(cleanSn, selectedBrand)
        val effectiveBrand = when {
            selectedBrand != DeviceBrandOption.AUTO -> selectedBrand
            tacHint != null -> tacHint.first
            decodedSn.brandHint != null -> decodedSn.brandHint
            else -> detectBrandFromSerial(cleanSn) ?: DeviceBrandOption.AUTO
        }

        // Check if user has previously saved official portal / Live API data for this IMEI or SN
        val savedRecord = findSavedRecord(context, cleanImei, cleanSn)

        val actMs = savedRecord?.activationDateEpochMs
        val expMs = savedRecord?.warrantyExpiryEpochMs
        val effMonths = savedRecord?.warrantyMonths ?: warrantyMonths

        val (wState, wBadge, wLineAndSub) = computeWarrantyOutcome(
            exactExpiryMs = expMs,
            exactActivationMs = actMs,
            estimatedMfgMs = decodedSn.mfgEpochMs,
            warrantyMonths = effMonths
        )

        val sdfFull = SimpleDateFormat("MMM dd, yyyy", Locale.US)
        val mfgDisplay = savedRecord?.manufactureDateText?.takeIf { it.isNotBlank() }
            ?: decodedSn.mfgDisplay.ifBlank { "Check Official / Live Portal" }
        val actDisplay = actMs?.let { sdfFull.format(Date(it)) } ?: "Tap Live Portal Below"

        val modelDisplay = savedRecord?.model?.takeIf { it.isNotBlank() }
            ?: tacHint?.second
            ?: "Tap Live Portal Below"
        val colorDisplay = savedRecord?.color?.takeIf { it.isNotBlank() } ?: "Tap Live Portal Below"
        val regionDisplay = savedRecord?.region?.takeIf { it.isNotBlank() }
            ?: decodedSn.factoryLocation.ifBlank {
                if (rbi.isNotBlank()) rbi else "Tap Live Portal Below"
            }

        val sourceNote = when {
            savedRecord != null ->
                "Showing saved official / Live API result + local IMEI/SN verification."
            decodedSn.mfgEpochMs != null ->
                "SN manufacture date & Luhn checksum are decoded offline. Tap IMEICheck / SICKW / ${effectiveBrand.portalLabel} below for live warranty, color & activation date — or configure a Live API key for automatic JSON lookup."
            cleanImei.isNotEmpty() ->
                "IMEI Luhn checksum & GSMA TAC are verified offline. Tap IMEICheck / SICKW / ${effectiveBrand.portalLabel} below for live warranty, color & activation date — or configure a Live API key for automatic JSON lookup."
            else ->
                "Enter a 15-digit IMEI or Serial Number to verify and check warranty status."
        }

        return DeviceCheckReport(
            isThisDevice = false,
            imei = cleanImei,
            serial = cleanSn,
            brand = effectiveBrand,
            brandDisplay = if (effectiveBrand == DeviceBrandOption.AUTO) "Auto-Detect" else effectiveBrand.displayName,
            imeiValidLuhn = imeiValid,
            imeiTac = tac,
            imeiReportingBody = rbi,
            serialFormatNote = decodedSn.formatNote,
            factoryLocation = decodedSn.factoryLocation,
            modelName = modelDisplay,
            modelCode = if (tac.isNotEmpty()) "TAC $tac" else "—",
            color = colorDisplay,
            regionOrCsc = regionDisplay,
            manufactureDateText = mfgDisplay,
            activationDateText = actDisplay,
            warrantyState = wState,
            warrantyBadgeTitle = wBadge,
            warrantyDateLine = wLineAndSub.first,
            warrantyCountdownText = wLineAndSub.second,
            warrantyMonths = effMonths,
            officialPortalLabel = effectiveBrand.portalLabel,
            officialPortalUrl = effectiveBrand.portalUrl,
            dataSourceNote = sourceNote,
            hasOfficialSavedRecord = savedRecord != null,
            savedActivationEpochMs = actMs,
            savedExpiryEpochMs = expMs
        )
    }

    fun buildThisDeviceReport(
        context: Context,
        snapshot: BatterySnapshot,
        warrantyMonths: Int
    ): DeviceCheckReport {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val brand = detectBrandFromCurrentPhone()
        val savedImei = prefs.getString(KEY_THIS_PHONE_IMEI, "").orEmpty()
        val savedSn = prefs.getString(KEY_THIS_PHONE_SERIAL, "").orEmpty()
        val savedColor = prefs.getString(KEY_THIS_PHONE_COLOR, "").orEmpty()
        val savedRegion = prefs.getString(KEY_THIS_PHONE_REGION, "").orEmpty()
        val savedActMs = prefs.getLong(KEY_THIS_PHONE_ACTIVATION_MS, -1L).takeIf { it > 0L }
        val savedExpMs = prefs.getLong(KEY_THIS_PHONE_EXPIRY_MS, -1L).takeIf { it > 0L }

        val sysCsc = readSystemProperty("ro.csc.sales_code")
            ?: readSystemProperty("ro.boot.sales_code")
            ?: readSystemProperty("ro.boot.carrierid")
            ?: readSystemProperty("ro.vendor.oplus.regionmark")
            ?: readSystemProperty("ro.miui.region")
        val sysCountry = readSystemProperty("ro.csc.country_code")
            ?: readSystemProperty("ro.product.locale.region")
            ?: Locale.getDefault().country.takeIf { it.isNotBlank() }

        val detectedRegion = buildString {
            if (!sysCsc.isNullOrBlank()) append(sysCsc)
            if (!sysCountry.isNullOrBlank()) {
                if (isNotEmpty()) append(" • ")
                append(sysCountry)
            }
        }.ifBlank { "Global / Unknown" }

        val sysColor = readSystemProperty("ro.boot.color")
            ?: readSystemProperty("ro.product.color")
            ?: readSystemProperty("ro.vendor.oplus.color")
            ?: readSystemProperty("ro.boot.device_color")
            ?: ""

        val effectiveActMs = savedActMs ?: snapshot.firstUsageDateEpochSec?.let { it * 1000L }
        val effectiveMfgMs = snapshot.manufacturingDateEpochSec?.let { it * 1000L }

        val (wState, wBadge, wLineAndSub) = computeWarrantyOutcome(
            exactExpiryMs = savedExpMs,
            exactActivationMs = effectiveActMs,
            estimatedMfgMs = effectiveMfgMs,
            warrantyMonths = warrantyMonths
        )

        val sdfFull = SimpleDateFormat("MMM dd, yyyy", Locale.US)
        val mfgDisplay = effectiveMfgMs?.let { sdfFull.format(Date(it)) } ?: "Not Exposed by OS"
        val actDisplay = effectiveActMs?.let { sdfFull.format(Date(it)) } ?: "Not Exposed by OS"

        val patchStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Build.VERSION.SECURITY_PATCH.orEmpty().ifBlank { "—" }
        } else "—"

        val healthStr = formatBatteryHealthPercent(snapshot.healthPercent)
        val cycleStr = if (snapshot.isCycleExactHardware || snapshot.cycleCount >= 1f) {
            "${snapshot.cycleCount.toInt()} cycles"
        } else "Checking BMS"

        val imeiValid = if (savedImei.isNotEmpty()) isValidLuhnImei(savedImei) else null
        val tac = if (savedImei.length >= 8) savedImei.substring(0, 8) else ""
        val decodedSn = decodeSerialNumber(savedSn, brand)

        val hasOfficialSaved = savedExpMs != null || savedActMs != null || savedColor.isNotBlank()

        return DeviceCheckReport(
            isThisDevice = true,
            imei = savedImei,
            serial = savedSn,
            brand = brand,
            brandDisplay = DeviceBatteryDatabase.resolveDeviceBrandName(),
            imeiValidLuhn = imeiValid,
            imeiTac = tac,
            imeiReportingBody = if (tac.isNotEmpty()) resolveGsmaReportingBody(tac) else "",
            serialFormatNote = decodedSn.formatNote,
            factoryLocation = decodedSn.factoryLocation,
            modelName = snapshot.deviceDisplayName.ifBlank { Build.MODEL.orEmpty() },
            modelCode = snapshot.rawModelCode.ifBlank { Build.MODEL.orEmpty() },
            color = savedColor.ifBlank { sysColor.ifBlank { "Not Exposed (Tap Save)" } },
            regionOrCsc = savedRegion.ifBlank { detectedRegion },
            manufactureDateText = mfgDisplay,
            activationDateText = actDisplay,
            warrantyState = wState,
            warrantyBadgeTitle = wBadge,
            warrantyDateLine = wLineAndSub.first,
            warrantyCountdownText = wLineAndSub.second,
            warrantyMonths = warrantyMonths,
            officialPortalLabel = brand.portalLabel,
            officialPortalUrl = brand.portalUrl,
            androidVersionLine = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
            securityPatchLine = patchStr,
            batterySummaryLine = "$healthStr • $cycleStr",
            dataSourceNote = if (savedExpMs != null) {
                "Showing saved official warranty expiry along with live hardware specs from this phone."
            } else {
                "Hardware model, region/CSC, manufacture date & activation date are read directly from this device. Warranty uses $warrantyMonths mo from activation unless you save an official expiry date."
            },
            hasOfficialSavedRecord = hasOfficialSaved,
            savedActivationEpochMs = effectiveActMs,
            savedExpiryEpochMs = savedExpMs
        )
    }

    fun saveThisDeviceOfficialDetails(
        context: Context,
        imei: String,
        serial: String,
        color: String,
        region: String,
        activationEpochMs: Long?,
        expiryEpochMs: Long?,
        warrantyMonths: Int
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            putString(KEY_THIS_PHONE_IMEI, imei.filter { it.isDigit() })
            putString(KEY_THIS_PHONE_SERIAL, serial.trim().uppercase(Locale.US))
            putString(KEY_THIS_PHONE_COLOR, color.trim())
            putString(KEY_THIS_PHONE_REGION, region.trim())
            putInt(KEY_WARRANTY_MONTHS, if (warrantyMonths == 24) 24 else 12)
            if (activationEpochMs != null && activationEpochMs > 0L) {
                putLong(KEY_THIS_PHONE_ACTIVATION_MS, activationEpochMs)
            } else {
                remove(KEY_THIS_PHONE_ACTIVATION_MS)
            }
            if (expiryEpochMs != null && expiryEpochMs > 0L) {
                putLong(KEY_THIS_PHONE_EXPIRY_MS, expiryEpochMs)
            } else {
                remove(KEY_THIS_PHONE_EXPIRY_MS)
            }
            apply()
        }
    }

    fun loadSavedRecords(context: Context): List<SavedDeviceCheckRecord> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SAVED_RECORDS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val brandName = o.optString("brand", DeviceBrandOption.AUTO.name)
                    val brand = runCatching { DeviceBrandOption.valueOf(brandName) }.getOrDefault(DeviceBrandOption.AUTO)
                    add(
                        SavedDeviceCheckRecord(
                            id = o.optString("id"),
                            imei = o.optString("imei"),
                            serial = o.optString("serial"),
                            brand = brand,
                            model = o.optString("model"),
                            color = o.optString("color"),
                            region = o.optString("region"),
                            activationDateEpochMs = o.optLong("actMs", -1L).takeIf { it > 0L },
                            warrantyExpiryEpochMs = o.optLong("expMs", -1L).takeIf { it > 0L },
                            manufactureDateText = o.optString("mfgText"),
                            warrantyMonths = o.optInt("months", 12).let { if (it == 24) 24 else 12 },
                            updatedAtMs = o.optLong("updatedAt", 0L)
                        )
                    )
                }
            }.sortedByDescending { it.updatedAtMs }
        }.getOrDefault(emptyList())
    }

    private fun findSavedRecord(context: Context, imei: String, serial: String): SavedDeviceCheckRecord? {
        if (imei.isEmpty() && serial.isEmpty()) return null
        return loadSavedRecords(context).firstOrNull { rec ->
            (imei.isNotEmpty() && rec.imei == imei) || (serial.isNotEmpty() && rec.serial.equals(serial, ignoreCase = true))
        }
    }

    fun upsertSavedRecord(context: Context, record: SavedDeviceCheckRecord): List<SavedDeviceCheckRecord> {
        val current = loadSavedRecords(context).toMutableList()
        current.removeAll {
            it.id == record.id ||
                (record.imei.isNotEmpty() && it.imei == record.imei) ||
                (record.serial.isNotEmpty() && it.serial.equals(record.serial, ignoreCase = true))
        }
        current.add(0, record)
        val trimmed = current.take(20)
        persistRecords(context, trimmed)
        return trimmed
    }

    fun deleteSavedRecord(context: Context, id: String): List<SavedDeviceCheckRecord> {
        val updated = loadSavedRecords(context).filterNot { it.id == id }
        persistRecords(context, updated)
        return updated
    }

    private fun persistRecords(context: Context, list: List<SavedDeviceCheckRecord>) {
        val arr = JSONArray()
        list.forEach { r ->
            val o = JSONObject().apply {
                put("id", r.id)
                put("imei", r.imei)
                put("serial", r.serial)
                put("brand", r.brand.name)
                put("model", r.model)
                put("color", r.color)
                put("region", r.region)
                put("actMs", r.activationDateEpochMs ?: -1L)
                put("expMs", r.warrantyExpiryEpochMs ?: -1L)
                put("mfgText", r.manufactureDateText)
                put("months", r.warrantyMonths)
                put("updatedAt", r.updatedAtMs)
            }
            arr.put(o)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SAVED_RECORDS, arr.toString()).apply()
    }

    fun parseFlexibleUserDateMs(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val patterns = listOf("yyyy-MM-dd", "dd/MM/yyyy", "dd-MM-yyyy", "MMM dd, yyyy", "MM/dd/yyyy")
        for (pat in patterns) {
            val sdf = SimpleDateFormat(pat, Locale.US).apply { isLenient = false }
            val parsed = runCatching { sdf.parse(trimmed) }.getOrNull()
            if (parsed != null) return parsed.time
        }
        return null
    }
}
