package com.nahinzaman.pulsebattery.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Api
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nahinzaman.pulsebattery.data.BatterySnapshot
import com.nahinzaman.pulsebattery.data.DeviceBrandOption
import com.nahinzaman.pulsebattery.data.DeviceCheckEngine
import com.nahinzaman.pulsebattery.data.DeviceCheckReport
import com.nahinzaman.pulsebattery.data.LiveImeiApiClient
import com.nahinzaman.pulsebattery.data.LiveImeiApiConfig
import com.nahinzaman.pulsebattery.data.LiveImeiApiProvider
import com.nahinzaman.pulsebattery.data.SavedDeviceCheckRecord
import com.nahinzaman.pulsebattery.data.WarrantyState
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class WebPortalTarget(
    val title: String,
    val url: String,
    val imei: String,
    val serial: String
)

@Composable
fun CheckDeviceTabContent(
    snapshot: BatterySnapshot,
    savedRecordsRevision: Int,
    onPostBanner: (String) -> Unit,
    onOpenSaveOfficialSheet: (DeviceCheckReport, (String, String, Int) -> Unit) -> Unit,
    onOpenApiSettingsSheet: (LiveImeiApiConfig, () -> Unit) -> Unit
) {
    val context = LocalContext.current
    val palette = LocalPulsePalette.current
    val scope = rememberCoroutineScope()

    var isThisPhoneMode by remember { mutableStateOf(true) }
    var imeiInput by remember { mutableStateOf("") }
    var serialInput by remember { mutableStateOf("") }
    var selectedBrand by remember { mutableStateOf(DeviceBrandOption.AUTO) }
    var warrantyMonths by remember { mutableIntStateOf(DeviceCheckEngine.getDefaultWarrantyMonths(context)) }
    var savedRecords by remember(savedRecordsRevision) { mutableStateOf(DeviceCheckEngine.loadSavedRecords(context)) }
    var apiConfig by remember(savedRecordsRevision) { mutableStateOf(LiveImeiApiClient.loadConfig(context)) }
    var isQueryingApi by remember { mutableStateOf(false) }
    var lookupReport by remember { mutableStateOf<DeviceCheckReport?>(null) }
    var activePortal by remember { mutableStateOf<WebPortalTarget?>(null) }

    val thisPhoneReport = remember(snapshot, warrantyMonths, savedRecords, savedRecordsRevision) {
        DeviceCheckEngine.buildThisDeviceReport(context, snapshot, warrantyMonths)
    }

    val activeReport: DeviceCheckReport? = if (isThisPhoneMode) thisPhoneReport else lookupReport
    val isApiReady = apiConfig.provider != LiveImeiApiProvider.NONE && apiConfig.apiKey.isNotBlank()

    fun openInAppPortal(title: String, url: String, imei: String, serial: String) {
        val copyVal = imei.ifBlank { serial }
        if (copyVal.isNotBlank()) {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Device ID", copyVal))
            onPostBanner("Copied $copyVal • Paste it inside $title")
        }
        activePortal = WebPortalTarget(title, url, imei, serial)
    }

    // Input & Mode Switcher Card
    MinimalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Surface(
                    shape = CircleShape,
                    color = palette.accentEmerald.copy(alpha = 0.14f),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            tint = palette.accentEmerald,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Check Device & Warranty",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    Text(
                        text = if (isApiReady) {
                            "Live API Ready • ${apiConfig.provider.displayName}"
                        } else {
                            "Offline decoder + free in-app live warranty portals"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isApiReady) palette.accentEmerald else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            Surface(
                shape = CircleShape,
                color = if (isApiReady) palette.accentEmerald.copy(alpha = 0.16f) else palette.surfaceElevated,
                border = BorderStroke(1.dp, if (isApiReady) palette.accentEmerald.copy(alpha = 0.6f) else palette.borderSubtle),
                modifier = Modifier
                    .clip(CircleShape)
                    .liquidPress {
                        onOpenApiSettingsSheet(apiConfig) {
                            apiConfig = LiveImeiApiClient.loadConfig(context)
                        }
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Api,
                        contentDescription = "Live API Settings",
                        tint = if (isApiReady) palette.accentEmerald else palette.accentCyan,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "API",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isApiReady) palette.accentEmerald else palette.accentCyan
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Segmented Pill: This Phone vs Lookup IMEI / SN
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CircleShape)
                .background(palette.surfaceElevated)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(true to "This Phone", false to "Check IMEI / SN").forEach { (isThis, label) ->
                val selected = isThisPhoneMode == isThis
                Surface(
                    shape = CircleShape,
                    color = if (selected) palette.surfaceCard else Color.Transparent,
                    border = if (selected) BorderStroke(1.dp, palette.accentEmerald.copy(alpha = 0.45f)) else null,
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .liquidPress { isThisPhoneMode = isThis }
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (selected) palette.textPrimary else palette.textMuted
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Warranty Period Selector (12 Mo / 24 Mo)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Standard Warranty Period",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textSecondary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(12, 24).forEach { mo ->
                    val selected = warrantyMonths == mo
                    Surface(
                        shape = CircleShape,
                        color = if (selected) palette.accentEmerald.copy(alpha = 0.16f) else palette.surfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (selected) palette.accentEmerald.copy(alpha = 0.65f) else palette.borderSubtle
                        ),
                        modifier = Modifier
                            .clip(CircleShape)
                            .liquidPress {
                                warrantyMonths = mo
                                DeviceCheckEngine.setDefaultWarrantyMonths(context, mo)
                                if (!isThisPhoneMode && (imeiInput.isNotBlank() || serialInput.isNotBlank())) {
                                    lookupReport = DeviceCheckEngine.buildLookupReport(
                                        context, imeiInput, serialInput, selectedBrand, mo
                                    )
                                }
                            }
                    ) {
                        Text(
                            text = "$mo Months",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (selected) palette.accentEmerald else palette.textSecondary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        // Lookup Form (visible only in IMEI / SN mode)
        LiquidAnimatedVisibility(visible = !isThisPhoneMode) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Spacer(modifier = Modifier.height(2.dp))

                OutlinedTextField(
                    value = imeiInput,
                    onValueChange = { imeiInput = it.filter { ch -> ch.isDigit() }.take(15) },
                    label = { Text("IMEI Number (15 digits • dial *#06#)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    trailingIcon = {
                        Row {
                            if (imeiInput.isNotEmpty()) {
                                IconButton(onClick = { imeiInput = "" }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Rounded.Clear, contentDescription = "Clear", modifier = Modifier.size(17.dp))
                                }
                            }
                            IconButton(
                                onClick = {
                                    pasteClipboard(context)?.filter { it.isDigit() }?.take(15)?.let { pasted ->
                                        imeiInput = pasted
                                    }
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste IMEI", modifier = Modifier.size(17.dp))
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = serialInput,
                    onValueChange = { serialInput = it.trim().uppercase(Locale.US).take(20) },
                    label = { Text("Serial Number / SN (Optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    trailingIcon = {
                        Row {
                            if (serialInput.isNotEmpty()) {
                                IconButton(onClick = { serialInput = "" }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Rounded.Clear, contentDescription = "Clear", modifier = Modifier.size(17.dp))
                                }
                            }
                            IconButton(
                                onClick = {
                                    pasteClipboard(context)?.trim()?.uppercase(Locale.US)?.take(20)?.let { pasted ->
                                        serialInput = pasted
                                    }
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste SN", modifier = Modifier.size(17.dp))
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DeviceBrandOption.entries.forEach { brand ->
                        val selected = selectedBrand == brand
                        Surface(
                            shape = CircleShape,
                            color = if (selected) palette.accentCyan.copy(alpha = 0.16f) else palette.surfaceElevated,
                            border = BorderStroke(
                                1.dp,
                                if (selected) palette.accentCyan.copy(alpha = 0.65f) else palette.borderSubtle
                            ),
                            modifier = Modifier
                                .clip(CircleShape)
                                .liquidPress { selectedBrand = brand }
                        ) {
                            Text(
                                text = brand.displayName,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (selected) palette.accentCyan else palette.textSecondary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                Button(
                    enabled = !isQueryingApi,
                    onClick = {
                        if (imeiInput.isBlank() && serialInput.isBlank()) {
                            onPostBanner("Enter an IMEI or Serial Number (SN) first.")
                            return@Button
                        }
                        val baseReport = DeviceCheckEngine.buildLookupReport(
                            context, imeiInput, serialInput, selectedBrand, warrantyMonths
                        )
                        lookupReport = baseReport

                        if (isApiReady) {
                            isQueryingApi = true
                            scope.launch {
                                val res = LiveImeiApiClient.lookup(apiConfig, imeiInput, serialInput)
                                isQueryingApi = false
                                res.onSuccess { live ->
                                    val rec = SavedDeviceCheckRecord(
                                        id = UUID.randomUUID().toString(),
                                        imei = baseReport.imei,
                                        serial = baseReport.serial,
                                        brand = baseReport.brand,
                                        model = live.model.ifBlank { baseReport.modelName.takeUnless { it.contains("Tap Live") }.orEmpty() },
                                        color = live.color,
                                        region = live.region.ifBlank { baseReport.factoryLocation },
                                        activationDateEpochMs = live.activationDateMs,
                                        warrantyExpiryEpochMs = live.warrantyExpiryMs,
                                        manufactureDateText = live.manufactureDateText.ifBlank {
                                            baseReport.manufactureDateText.takeUnless { it.contains("Check") }.orEmpty()
                                        },
                                        warrantyMonths = warrantyMonths,
                                        updatedAtMs = System.currentTimeMillis()
                                    )
                                    savedRecords = DeviceCheckEngine.upsertSavedRecord(context, rec)
                                    lookupReport = DeviceCheckEngine.buildLookupReport(
                                        context, baseReport.imei, baseReport.serial, baseReport.brand, warrantyMonths
                                    ).copy(
                                        extraFields = live.extraFields,
                                        apiStatusNote = listOfNotNull(
                                            live.providerName,
                                            live.warrantyStatusRaw.takeIf { it.isNotBlank() },
                                            live.balanceNote.takeIf { it.isNotBlank() }
                                        ).joinToString(" • "),
                                        dataSourceNote = "Live result fetched directly from ${live.providerName} and saved locally."
                                    )
                                    onPostBanner("Live lookup complete via ${live.providerName}!")
                                }.onFailure { err ->
                                    onPostBanner(err.message ?: "Live API lookup failed — use free in-app portals below.")
                                }
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentEmerald),
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidBounceEffect()
                ) {
                    if (isQueryingApi) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Fetching Live API Data...", color = Color.White)
                    } else {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            if (isApiReady) "Run Live API Check" else "Check Device & Warranty",
                            color = Color.White
                        )
                    }
                }
            }
        }
    }

    // Active Warranty & Device Details Card
    if (activeReport != null) {
        Spacer(modifier = Modifier.height(14.dp))
        DeviceReportCard(
            report = activeReport,
            onOpenInAppPortal = { title, url ->
                openInAppPortal(title, url, activeReport.imei, activeReport.serial)
            },
            onSaveOfficialDetails = {
                onOpenSaveOfficialSheet(activeReport) { savedImei, savedSerial, savedMonths ->
                    warrantyMonths = savedMonths
                    if (!activeReport.isThisDevice) {
                        imeiInput = savedImei
                        serialInput = savedSerial
                        lookupReport = DeviceCheckEngine.buildLookupReport(
                            context, savedImei, savedSerial, activeReport.brand, savedMonths
                        )
                    }
                }
            }
        )
    }

    // Saved Checked Devices History
    if (savedRecords.isNotEmpty()) {
        Spacer(modifier = Modifier.height(14.dp))
        MinimalCard {
            Text(
                text = "Saved Device Checks (${savedRecords.size})",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            savedRecords.forEachIndexed { idx, rec ->
                if (idx > 0) {
                    HorizontalDivider(color = palette.borderSubtle, modifier = Modifier.padding(vertical = 8.dp))
                }
                val idLabel = buildList {
                    if (rec.imei.isNotBlank()) add("IMEI ••${rec.imei.takeLast(4)}")
                    if (rec.serial.isNotBlank()) add("SN ${rec.serial}")
                }.joinToString(" • ")

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .liquidPress {
                            isThisPhoneMode = false
                            imeiInput = rec.imei
                            serialInput = rec.serial
                            selectedBrand = rec.brand
                            warrantyMonths = rec.warrantyMonths
                            lookupReport = DeviceCheckEngine.buildLookupReport(
                                context, rec.imei, rec.serial, rec.brand, rec.warrantyMonths
                            )
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhoneAndroid,
                        contentDescription = null,
                        tint = palette.accentCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = rec.model.ifBlank { rec.brand.displayName },
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val expStr = rec.warrantyExpiryEpochMs?.let {
                            SimpleDateFormat("MMM dd, yyyy", Locale.US).format(Date(it))
                        }
                        Text(
                            text = listOfNotNull(
                                idLabel.takeIf { it.isNotBlank() },
                                rec.color.takeIf { it.isNotBlank() },
                                expStr?.let { "Exp $it" }
                            ).joinToString(" • "),
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = {
                            savedRecords = DeviceCheckEngine.deleteSavedRecord(context, rec.id)
                            if (!isThisPhoneMode) {
                                lookupReport = if (imeiInput.isNotBlank() || serialInput.isNotBlank()) {
                                    DeviceCheckEngine.buildLookupReport(
                                        context, imeiInput, serialInput, selectedBrand, warrantyMonths
                                    )
                                } else null
                            }
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete",
                            tint = palette.textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }

    // In-App Live Warranty Checker Dialog (WebView — user stays in app & completes any site CAPTCHA)
    val portal = activePortal
    if (portal != null) {
        InAppWarrantyPortalDialog(
            target = portal,
            onDismiss = { activePortal = null },
            onCopyValue = { label, value ->
                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText(label, value))
                onPostBanner("Copied $label: $value")
            },
            onOpenExternal = { url ->
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            },
            onSaveDetails = {
                activePortal = null
                val r = activeReport
                if (r != null) {
                    onOpenSaveOfficialSheet(r) { savedImei, savedSerial, savedMonths ->
                        warrantyMonths = savedMonths
                        if (!r.isThisDevice) {
                            imeiInput = savedImei
                            serialInput = savedSerial
                            lookupReport = DeviceCheckEngine.buildLookupReport(
                                context, savedImei, savedSerial, r.brand, savedMonths
                            )
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun DeviceReportCard(
    report: DeviceCheckReport,
    onOpenInAppPortal: (String, String) -> Unit,
    onSaveOfficialDetails: () -> Unit
) {
    val palette = LocalPulsePalette.current

    val (wColor, wIcon) = when (report.warrantyState) {
        WarrantyState.IN_WARRANTY -> palette.accentEmerald to Icons.Rounded.CheckCircle
        WarrantyState.EXPIRED -> palette.accentCoral to Icons.Rounded.ErrorOutline
        WarrantyState.ESTIMATED_IN_WARRANTY -> palette.accentEmerald to Icons.Rounded.WarningAmber
        WarrantyState.ESTIMATED_EXPIRED -> palette.accentAmber to Icons.Rounded.WarningAmber
        WarrantyState.VERIFY_OFFICIAL -> palette.accentCyan to Icons.Rounded.VerifiedUser
    }

    MinimalCard {
        // Warranty Status Hero Banner
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = wColor.copy(alpha = 0.13f),
            border = BorderStroke(1.dp, wColor.copy(alpha = 0.40f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = wIcon,
                    contentDescription = null,
                    tint = wColor,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = report.warrantyBadgeTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = wColor
                    )
                    Text(
                        text = report.warrantyDateLine,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary
                    )
                    Text(
                        text = report.warrantyCountdownText,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary
                    )
                }
            }
        }

        if (report.apiStatusNote.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = report.apiStatusNote,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = palette.accentEmerald
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Key Device Details Grid
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MetricMiniTile(
                label = "MODEL",
                value = report.modelName,
                subValue = report.modelCode.takeIf { it.isNotBlank() },
                modifier = Modifier.weight(1f)
            )
            MetricMiniTile(
                label = "BRAND",
                value = report.brandDisplay,
                subValue = if (report.hasOfficialSavedRecord) "Official / API Saved" else "Device Check",
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MetricMiniTile(
                label = "COLOR",
                value = report.color,
                modifier = Modifier.weight(1f)
            )
            MetricMiniTile(
                label = "REGION / CSC",
                value = report.regionOrCsc,
                subValue = report.factoryLocation.takeIf { it.isNotBlank() },
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MetricMiniTile(
                label = "ACTIVATION DATE",
                value = report.activationDateText,
                accent = if (report.activationDateText.contains("Tap") || report.activationDateText.contains("Not Exposed")) null else palette.accentEmerald,
                modifier = Modifier.weight(1f)
            )
            MetricMiniTile(
                label = "MANUFACTURE DATE",
                value = report.manufactureDateText,
                modifier = Modifier.weight(1f)
            )
        }

        if (report.imei.isNotBlank() || report.serial.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (report.imei.isNotBlank()) {
                    val luhnValid = report.imeiValidLuhn == true
                    MetricMiniTile(
                        label = "IMEI CHECKSUM",
                        value = if (luhnValid) "Valid IMEI" else "Invalid IMEI",
                        subValue = if (report.imeiReportingBody.isNotBlank()) report.imeiReportingBody else report.imei,
                        accent = if (luhnValid) palette.accentEmerald else palette.accentCoral,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (report.serial.isNotBlank()) {
                    MetricMiniTile(
                        label = "SERIAL NUMBER",
                        value = report.serial,
                        subValue = report.serialFormatNote.takeIf { it.isNotBlank() },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        if (report.extraFields.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = palette.surfaceElevated,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "LIVE API DETAILS",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.accentCyan
                    )
                    report.extraFields.forEach { (k, v) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = k,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textMuted,
                                modifier = Modifier.weight(0.42f)
                            )
                            Text(
                                text = v,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = palette.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(0.58f)
                            )
                        }
                    }
                }
            }
        }

        if (report.isThisDevice) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricMiniTile(
                    label = "OS & SECURITY",
                    value = report.androidVersionLine,
                    subValue = "Patch: ${report.securityPatchLine}",
                    modifier = Modifier.weight(1f)
                )
                MetricMiniTile(
                    label = "BATTERY STATUS",
                    value = report.batterySummaryLine,
                    accent = palette.accentCyan,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "CHECK LIVE IN-APP (FREE • AUTO-COPIES ID)",
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold),
            color = palette.textMuted
        )
        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            val portals = listOf(
                report.officialPortalLabel to report.officialPortalUrl,
                "IMEICheck.com" to "https://imeicheck.com/",
                "SICKW.com" to "https://sickw.com/",
                "IMEI.info" to "https://www.imei.info/"
            )
            portals.forEachIndexed { idx, (label, url) ->
                val primary = idx == 0
                Surface(
                    shape = CircleShape,
                    color = if (primary) palette.accentCyan else palette.surfaceElevated,
                    border = BorderStroke(1.dp, if (primary) palette.accentCyan else palette.borderSubtle),
                    modifier = Modifier
                        .clip(CircleShape)
                        .liquidPress { onOpenInAppPortal(label, url) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (primary) Icons.AutoMirrored.Rounded.OpenInNew else Icons.Rounded.Language,
                            contentDescription = null,
                            tint = if (primary) Color.White else palette.accentCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (primary) Color.White else palette.textPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedButton(
            onClick = onSaveOfficialDetails,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
            modifier = Modifier
                .fillMaxWidth()
                .liquidBounceEffect()
        ) {
            Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Save Official Warranty, Color & Activation Date",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = report.dataSourceNote,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
            color = palette.textMuted
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun InAppWarrantyPortalDialog(
    target: WebPortalTarget,
    onDismiss: () -> Unit,
    onCopyValue: (String, String) -> Unit,
    onOpenExternal: (String) -> Unit,
    onSaveDetails: () -> Unit
) {
    val palette = LocalPulsePalette.current
    var loadProgress by remember { mutableIntStateOf(10) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
        ) {
            // Clean In-App Browser Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceCard)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = palette.textPrimary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = target.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Paste your ID & finish any site verification below",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { onOpenExternal(target.url) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open in browser", tint = palette.accentCyan)
                }
            }

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    color = palette.accentEmerald,
                    trackColor = palette.borderSubtle,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Quick Copy / Save Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceElevated)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (target.imei.isNotBlank()) {
                    Surface(
                        shape = CircleShape,
                        color = palette.surfaceCard,
                        border = BorderStroke(1.dp, palette.borderSubtle),
                        modifier = Modifier.liquidPress { onCopyValue("IMEI", target.imei) }
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = palette.accentEmerald, modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy IMEI", style = MaterialTheme.typography.labelSmall, color = palette.textPrimary)
                        }
                    }
                }
                if (target.serial.isNotBlank()) {
                    Surface(
                        shape = CircleShape,
                        color = palette.surfaceCard,
                        border = BorderStroke(1.dp, palette.borderSubtle),
                        modifier = Modifier.liquidPress { onCopyValue("SN", target.serial) }
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = palette.accentCyan, modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy SN", style = MaterialTheme.typography.labelSmall, color = palette.textPrimary)
                        }
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                Surface(
                    shape = CircleShape,
                    color = palette.accentEmerald,
                    modifier = Modifier.liquidPress(onClick = onSaveDetails)
                ) {
                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Save Result", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = Color.White)
                    }
                }
            }

            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadsImagesAutomatically = true
                        webViewClient = WebViewClient()
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }
                        }
                        loadUrl(target.url)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }
}

@Composable
fun LiveImeiApiSettingsSheet(
    currentConfig: LiveImeiApiConfig,
    onSave: (LiveImeiApiConfig) -> Unit
) {
    val palette = LocalPulsePalette.current
    val context = LocalContext.current
    var provider by remember(currentConfig) { mutableStateOf(currentConfig.provider) }
    var apiKey by remember(currentConfig) { mutableStateOf(currentConfig.apiKey) }
    var serviceId by remember(currentConfig) { mutableStateOf(currentConfig.serviceId) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "Live IMEI / Warranty API",
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 21.sp),
            color = palette.textPrimary
        )
        Text(
            text = "Connect an official JSON API key to auto-fill Model, Color, Region, Activation Date & Warranty directly. Without a key, use the free in-app portals.",
            style = MaterialTheme.typography.labelMedium,
            color = palette.textSecondary
        )

        LiveImeiApiProvider.entries.forEach { item ->
            val selected = provider == item
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (selected) palette.accentEmerald.copy(alpha = 0.14f) else palette.surfaceElevated,
                border = BorderStroke(if (selected) 1.3.dp else 1.dp, if (selected) palette.accentEmerald else palette.borderSubtle),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .liquidPress { provider = item }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.textPrimary
                        )
                        Text(
                            text = item.subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary
                        )
                    }
                    if (item.docsUrl.isNotBlank()) {
                        IconButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.docsUrl)).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    })
                                }
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open Docs", tint = palette.accentCyan, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        if (provider != LiveImeiApiProvider.NONE) {
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it.trim() },
                label = { Text("API Key (${provider.displayName})") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            if (provider.needsServiceId) {
                OutlinedTextField(
                    value = serviceId,
                    onValueChange = { serviceId = it.trim() },
                    label = { Text("Service ID (e.g. 203 or blacklist)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Button(
            onClick = { onSave(LiveImeiApiConfig(provider, apiKey, serviceId)) },
            colors = ButtonDefaults.buttonColors(containerColor = palette.accentEmerald),
            modifier = Modifier
                .fillMaxWidth()
                .liquidBounceEffect()
        ) {
            Text("Save API Settings", color = Color.White)
        }
        Spacer(modifier = Modifier.height(10.dp))
    }
}

@Composable
fun SaveOfficialDeviceSheet(
    report: DeviceCheckReport,
    onSave: (
        imei: String,
        serial: String,
        model: String,
        color: String,
        region: String,
        actMs: Long?,
        expMs: Long?,
        months: Int
    ) -> Unit
) {
    val palette = LocalPulsePalette.current
    val sdfIso = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }

    var imei by remember(report) { mutableStateOf(report.imei) }
    var serial by remember(report) { mutableStateOf(report.serial) }
    var model by remember(report) {
        mutableStateOf(if (report.modelName.contains("Tap Live") || report.modelName.contains("Verify")) "" else report.modelName)
    }
    var color by remember(report) {
        mutableStateOf(if (report.color.contains("Tap Live") || report.color.contains("Verify") || report.color.contains("Not Exposed")) "" else report.color)
    }
    var region by remember(report) {
        mutableStateOf(if (report.regionOrCsc.contains("Tap Live") || report.regionOrCsc.contains("Verify")) "" else report.regionOrCsc)
    }
    var actText by remember(report) {
        mutableStateOf(report.savedActivationEpochMs?.let { sdfIso.format(Date(it)) } ?: "")
    }
    var expText by remember(report) {
        mutableStateOf(report.savedExpiryEpochMs?.let { sdfIso.format(Date(it)) } ?: "")
    }
    var months by remember(report) { mutableIntStateOf(report.warrantyMonths) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = if (report.isThisDevice) "Save Official Info (This Phone)" else "Save Official Warranty Details",
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 20.sp),
            color = palette.textPrimary
        )
        Text(
            text = "Enter official details from your box, invoice, or OEM warranty portal (dates as YYYY-MM-DD or DD/MM/YYYY).",
            style = MaterialTheme.typography.labelMedium,
            color = palette.textSecondary
        )

        if (!report.isThisDevice) {
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("Model (e.g. Samsung S25 Ultra)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        OutlinedTextField(
            value = imei,
            onValueChange = { imei = it.filter { c -> c.isDigit() }.take(15) },
            label = { Text("IMEI (optional)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = serial,
            onValueChange = { serial = it.trim().uppercase(Locale.US).take(20) },
            label = { Text("Serial Number / SN (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = color,
                onValueChange = { color = it },
                label = { Text("Color") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = region,
                onValueChange = { region = it },
                label = { Text("Region / CSC") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = actText,
                onValueChange = { actText = it },
                label = { Text("Activation Date") },
                placeholder = { Text("2025-02-10") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = expText,
                onValueChange = { expText = it },
                label = { Text("Warranty Expiry") },
                placeholder = { Text("2026-02-10") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(12, 24).forEach { mo ->
                val sel = months == mo
                Surface(
                    shape = CircleShape,
                    color = if (sel) palette.accentEmerald.copy(alpha = 0.16f) else palette.surfaceElevated,
                    border = BorderStroke(1.dp, if (sel) palette.accentEmerald else palette.borderSubtle),
                    modifier = Modifier
                        .clip(CircleShape)
                        .liquidPress { months = mo }
                ) {
                    Text(
                        text = "$mo Mo Warranty",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (sel) palette.accentEmerald else palette.textSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Button(
            onClick = {
                onSave(
                    imei,
                    serial,
                    model,
                    color,
                    region,
                    DeviceCheckEngine.parseFlexibleUserDateMs(actText),
                    DeviceCheckEngine.parseFlexibleUserDateMs(expText),
                    months
                )
            },
            colors = ButtonDefaults.buttonColors(containerColor = palette.accentEmerald),
            modifier = Modifier
                .fillMaxWidth()
                .liquidBounceEffect()
        ) {
            Text("Save Details", color = Color.White)
        }
        Spacer(modifier = Modifier.height(10.dp))
    }
}

private fun pasteClipboard(context: Context): String? {
    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    return cb.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
}
