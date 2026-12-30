package com.nahinzaman.pulsebattery.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

enum class LiveImeiApiProvider(
    val displayName: String,
    val subtitle: String,
    val docsUrl: String,
    val needsServiceId: Boolean
) {
    NONE("Disabled (Free Web Portals)", "Use in-app official & free warranty portals with zero key", "", false),
    HICELLTEK("HiCellTek TAC API", "Free tier (100/mo) • Brand, model, year & chipset", "https://imei.hicelltek.com/", false),
    SICKW("SICKW JSON API", "Paid credits • Full warranty, activation, color & region", "https://sickw.com/", true),
    IMEICHECK_NET("IMEIcheck.net API", "Paid credits • Carrier, blacklist & warranty checks", "https://imeicheck.net/", true)
}

data class LiveImeiApiConfig(
    val provider: LiveImeiApiProvider = LiveImeiApiProvider.NONE,
    val apiKey: String = "",
    val serviceId: String = "203"
)

data class LiveImeiApiResult(
    val providerName: String,
    val model: String = "",
    val brand: String = "",
    val color: String = "",
    val region: String = "",
    val activationDateMs: Long? = null,
    val warrantyExpiryMs: Long? = null,
    val manufactureDateText: String = "",
    val warrantyStatusRaw: String = "",
    val extraFields: List<Pair<String, String>> = emptyList(),
    val balanceNote: String = ""
)

object LiveImeiApiClient {

    private const val PREFS_NAME = "pulse_device_check_prefs"
    private const val KEY_API_PROVIDER = "live_api_provider"
    private const val KEY_API_KEY = "live_api_key"
    private const val KEY_API_SERVICE_ID = "live_api_service_id"

    fun loadConfig(context: Context): LiveImeiApiConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawProv = prefs.getString(KEY_API_PROVIDER, LiveImeiApiProvider.NONE.name) ?: LiveImeiApiProvider.NONE.name
        val prov = runCatching { LiveImeiApiProvider.valueOf(rawProv) }.getOrDefault(LiveImeiApiProvider.NONE)
        return LiveImeiApiConfig(
            provider = prov,
            apiKey = prefs.getString(KEY_API_KEY, "").orEmpty(),
            serviceId = prefs.getString(KEY_API_SERVICE_ID, "203").orEmpty().ifBlank { "203" }
        )
    }

    fun saveConfig(context: Context, config: LiveImeiApiConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_API_PROVIDER, config.provider.name)
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(KEY_API_SERVICE_ID, config.serviceId.trim().ifBlank { "203" })
            .apply()
    }

    suspend fun lookup(
        config: LiveImeiApiConfig,
        imei: String,
        serial: String
    ): Result<LiveImeiApiResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanKey = config.apiKey.trim()
            if (config.provider == LiveImeiApiProvider.NONE || cleanKey.isEmpty()) {
                throw IllegalStateException("Configure an API provider and key first.")
            }
            val queryId = imei.filter { it.isDigit() }.ifBlank { serial.trim().uppercase(Locale.US) }
            if (queryId.isEmpty()) {
                throw IllegalArgumentException("Enter an IMEI or Serial Number first.")
            }

            when (config.provider) {
                LiveImeiApiProvider.HICELLTEK -> callHiCellTek(cleanKey, queryId)
                LiveImeiApiProvider.SICKW -> callSickw(cleanKey, config.serviceId.trim().ifBlank { "203" }, queryId)
                LiveImeiApiProvider.IMEICHECK_NET -> callImeiCheckNet(cleanKey, config.serviceId.trim(), queryId)
                LiveImeiApiProvider.NONE -> throw IllegalStateException("Live API disabled.")
            }
        }
    }

    private fun callHiCellTek(apiKey: String, query: String): LiveImeiApiResult {
        val tacQuery = if (query.length >= 8 && query.all { it.isDigit() }) query.substring(0, 8) else query
        val url = URL("https://imei.hicelltek.com/api/v1/tac/lookup")
        val body = JSONObject().put("query", tacQuery).toString()
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 9000
            readTimeout = 12000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Api-Key", apiKey)
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            val respText = readHttpBody(conn)
            val json = JSONObject(respText)
            if (conn.responseCode !in 200..299 || !json.optBoolean("found", false)) {
                val msg = json.optString("message").ifBlank {
                    json.optString("error").ifBlank { "TAC $tacQuery not found in HiCellTek database (HTTP ${conn.responseCode})." }
                }
                throw IllegalStateException(msg)
            }
            val brandObj = json.optJSONObject("brand")
            val brandName = brandObj?.optString("name").orEmpty()
            val modelName = json.optString("model")
            val year = json.optString("year")
            val chipset = json.optString("chipset")
            val specsObj = json.optJSONObject("specifications")
            val osStr = specsObj?.optString("os").orEmpty()
            val netStr = specsObj?.optString("network_technology").orEmpty()
            val remaining = json.optJSONObject("meta")?.optString("remaining_lookups").orEmpty()

            val extras = buildList {
                if (chipset.isNotBlank()) add("Chipset" to chipset)
                if (year.isNotBlank()) add("Release Year" to year)
                if (osStr.isNotBlank()) add("OS" to osStr)
                if (netStr.isNotBlank()) add("Network" to netStr)
            }
            return LiveImeiApiResult(
                providerName = "HiCellTek TAC API",
                model = listOf(brandName, modelName).filter { it.isNotBlank() }.joinToString(" ").trim(),
                brand = brandName,
                manufactureDateText = year.takeIf { it.isNotBlank() }?.let { "Released $it" }.orEmpty(),
                extraFields = extras,
                balanceNote = if (remaining.isNotBlank()) "$remaining free lookups left" else ""
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun callSickw(apiKey: String, serviceId: String, imeiOrSn: String): LiveImeiApiResult {
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val encodedSvc = URLEncoder.encode(serviceId, "UTF-8")
        val encodedId = URLEncoder.encode(imeiOrSn, "UTF-8")
        val url = URL("https://sickw.com/api.php?key=$encodedKey&service=$encodedSvc&imei=$encodedId&format=beta")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 9000
            readTimeout = 15000
            setRequestProperty("Accept", "application/json")
        }
        try {
            val respText = readHttpBody(conn)
            val json = JSONObject(respText)
            val resultObj = json.optJSONObject("result")
            if (resultObj == null) {
                val errMsg = json.optString("result")
                    .ifBlank { json.optString("error") }
                    .ifBlank { "Unexpected response from SICKW (HTTP ${conn.responseCode})." }
                throw IllegalStateException(errMsg)
            }

            val flat = mutableMapOf<String, String>()
            val extras = mutableListOf<Pair<String, String>>()
            val keys = resultObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = resultObj.optString(k).trim()
                if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                    flat[k.lowercase(Locale.US)] = v
                    extras.add(k to v)
                }
            }

            fun findVal(vararg candidates: String): String {
                for (c in candidates) {
                    val exact = flat[c]
                    if (!exact.isNullOrBlank()) return exact
                }
                for (c in candidates) {
                    val hit = flat.entries.firstOrNull { it.key.contains(c) }?.value
                    if (!hit.isNullOrBlank()) return hit
                }
                return ""
            }

            val brand = findVal("manufacturer", "brand")
            val model = findVal("model name", "model description", "model", "device")
            val color = findVal("color", "colour")
            val region = findVal("country", "region", "sold by", "sold-to", "purchase country", "carrier")
            val warrantyStatus = findVal("warranty status", "warranty", "coverage")
            val actRaw = findVal("activation date", "purchase date", "warranty start")
            val expRaw = findVal("warranty end", "estimated expiration", "expiration date", "coverage end", "expiry")
            val mfgRaw = findVal("production date", "manufacture date", "manufacturing date", "ship date")
            val bal = json.optString("balance").trim()

            return LiveImeiApiResult(
                providerName = "SICKW JSON API",
                model = model,
                brand = brand,
                color = color,
                region = region,
                activationDateMs = DeviceCheckEngine.parseFlexibleUserDateMs(actRaw),
                warrantyExpiryMs = DeviceCheckEngine.parseFlexibleUserDateMs(expRaw),
                manufactureDateText = mfgRaw,
                warrantyStatusRaw = warrantyStatus,
                extraFields = extras.take(10),
                balanceNote = if (bal.isNotBlank()) "API Balance: $bal" else ""
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun callImeiCheckNet(apiKey: String, serviceId: String, imeiOrSn: String): LiveImeiApiResult {
        val url = URL("https://api.imeicheck.net/v1/checks")
        val payload = JSONObject().apply {
            val svcNum = serviceId.toIntOrNull()
            if (svcNum != null) {
                put("serviceId", svcNum)
                put("deviceId", imeiOrSn)
            } else {
                put("service", serviceId.ifBlank { "blacklist" })
                put("imei", imeiOrSn)
            }
        }.toString()

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 9000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload) }
            val respText = readHttpBody(conn)
            val json = JSONObject(respText)
            if (conn.responseCode !in 200..299) {
                val msg = json.optString("message")
                    .ifBlank { json.optString("error") }
                    .ifBlank { "IMEIcheck.net API error (HTTP ${conn.responseCode})." }
                throw IllegalStateException(msg)
            }

            val props = json.optJSONObject("properties") ?: json.optJSONObject("result") ?: json
            val flat = mutableMapOf<String, String>()
            val extras = mutableListOf<Pair<String, String>>()
            val keys = props.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = props.opt(k)?.toString()?.trim().orEmpty()
                if (v.isNotEmpty() && !v.startsWith("{") && !v.startsWith("[") && !v.equals("null", ignoreCase = true)) {
                    flat[k.lowercase(Locale.US)] = v
                    extras.add(k to v)
                }
            }

            fun findVal(vararg candidates: String): String {
                for (c in candidates) {
                    val hit = flat.entries.firstOrNull { it.key.contains(c) }?.value
                    if (!hit.isNullOrBlank()) return hit
                }
                return ""
            }

            val model = findVal("model", "devicename", "device")
            val brand = findVal("brand", "manufacturer")
            val color = findVal("color", "colour")
            val region = findVal("country", "region", "carrier")
            val wStatus = findVal("warranty", "coverage")
            val actRaw = findVal("activation", "purchase")
            val expRaw = findVal("expir", "warrantyend")

            return LiveImeiApiResult(
                providerName = "IMEIcheck.net API",
                model = model,
                brand = brand,
                color = color,
                region = region,
                activationDateMs = DeviceCheckEngine.parseFlexibleUserDateMs(actRaw),
                warrantyExpiryMs = DeviceCheckEngine.parseFlexibleUserDateMs(expRaw),
                warrantyStatusRaw = wStatus,
                extraFields = extras.take(10)
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun readHttpBody(conn: HttpURLConnection): String {
        val stream = if (conn.responseCode in 200..399) conn.inputStream else conn.errorStream
        if (stream == null) return "{}"
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }.ifBlank { "{}" }
    }
}
