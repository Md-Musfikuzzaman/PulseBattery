package com.nahinzaman.pulsebattery.ui

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nahinzaman.pulsebattery.data.AppColorPalette
import com.nahinzaman.pulsebattery.data.BatterySnapshot
import com.nahinzaman.pulsebattery.data.CellConfigMode
import com.nahinzaman.pulsebattery.data.CurrentUnitMode
import com.nahinzaman.pulsebattery.data.RootAccessStatus
import com.nahinzaman.pulsebattery.data.ShizukuStatus
import com.nahinzaman.pulsebattery.data.formatBatteryHealthPercent
import com.nahinzaman.pulsebattery.fps.AnalysisDisplayFormat
import com.nahinzaman.pulsebattery.optimizer.ManagedAppItem
import java.util.Locale

@Composable
fun UnlockRestrictedBmsSheet(
    snapshot: BatterySnapshot,
    isScanning: Boolean,
    onConnectShizuku: () -> Unit,
    onRequestRoot: () -> Unit,
    onOpenDialer9900: () -> Unit,
    onPickSysDumpFile: () -> Unit,
    onCopyAdbCommand: () -> Unit
) {
    val palette = LocalPulsePalette.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Want 100% Accurate Results?",
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 22.sp),
            color = palette.textPrimary
        )
        Text(
            text = "Choose any direct hardware verification method below (Wireless Shizuku, Root, Samsung *#9900# SysDump, or ADB) to read exact OEM battery health, cycle counts, and factory dates:",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary
        )

        // Method 1: Wireless Shizuku (No PC, No SysDump, No Root!)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.surfaceElevated,
            border = BorderStroke(1.dp, palette.borderSubtle)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = palette.accentEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Method 1 • Wireless Shizuku (No PC / No SysDump)",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Unlocks Samsung BSOH, decimal cycle counter, deep app standby buckets, and SurfaceFlinger per-layer Game FPS directly via on-device Wireless Debugging.",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onConnectShizuku,
                    enabled = !isScanning,
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentEmerald),
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidBounceEffect()
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Syncing BMS via Shizuku...", color = Color.White)
                    } else {
                        val btnLabel = when (snapshot.shizukuStatus) {
                            ShizukuStatus.READY -> "Sync Direct BMS via Shizuku Now"
                            ShizukuStatus.PERMISSION_REQUIRED -> "Grant Shizuku Permission"
                            ShizukuStatus.NOT_RUNNING -> "Shizuku Not Running (Tap to Recheck)"
                            ShizukuStatus.NOT_INSTALLED -> "Shizuku Not Installed (Tap for Info)"
                        }
                        Text(btnLabel, color = Color.White)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                val isDiagVerified = snapshot.isCycleExactHardware || snapshot.healthSource.isDirectBmsVerified
                val diagAccent = if (isDiagVerified) palette.accentEmerald else palette.accentAmber
                val cycleDisplay = when {
                    snapshot.isCycleExactHardware && snapshot.cycleCount % 1f == 0f ->
                        "${snapshot.cycleCount.toInt()} Cycles (Exact)"
                    snapshot.isCycleExactHardware ->
                        String.format(Locale.US, "%.1f Cycles (Exact)", snapshot.cycleCount)
                    else -> "Locked (${snapshot.cycleSourceLabel})"
                }
                val permBadgeText = if (snapshot.hasBatteryStatsPermission) {
                    "BATTERY_STATS: Granted"
                } else {
                    "BATTERY_STATS: Locked"
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = diagAccent.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, diagAccent.copy(alpha = 0.32f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Live Sync Diagnostics",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = diagAccent
                            )
                            Text(
                                text = permBadgeText,
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                color = if (snapshot.hasBatteryStatsPermission) palette.accentEmerald else palette.accentAmber
                            )
                        }
                        Text(
                            text = "Health: ${formatBatteryHealthPercent(snapshot.healthPercent)} • $cycleDisplay",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                            color = palette.textPrimary
                        )
                        if (snapshot.rawBmsHealthEvidence.isNotBlank()) {
                            Text(
                                text = snapshot.rawBmsHealthEvidence,
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.5.sp),
                                color = palette.textMuted
                            )
                        }
                        if (snapshot.bmsDiagnosticSummary.isNotBlank()) {
                            Text(
                                text = snapshot.bmsDiagnosticSummary,
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
        }

        // Method 2: Root Permission (su / Magisk / KernelSU / APatch)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.surfaceElevated,
            border = BorderStroke(1.dp, palette.borderSubtle)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = palette.accentCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Method 2 • Root Permission (Optional su)",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "If your phone is rooted (Magisk / KernelSU / APatch), grant root permission once to read Health %, Cycle Count, Manufacture/Activation dates, and safe CPU caps directly.",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onRequestRoot,
                    enabled = !isScanning && snapshot.rootStatus != RootAccessStatus.NOT_DETECTED,
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan),
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidBounceEffect()
                ) {
                    val rootLabel = when (snapshot.rootStatus) {
                        RootAccessStatus.GRANTED -> "Sync Direct BMS via Root (UID 0)"
                        RootAccessStatus.AVAILABLE -> "Grant Root Permission & Sync BMS"
                        RootAccessStatus.DENIED -> "Root Declined (Tap to Retry)"
                        RootAccessStatus.NOT_DETECTED -> "No Root (su) Detected on Device"
                    }
                    Text(rootLabel, color = Color.White)
                }
            }
        }

        // Method 3: Optional Samsung *#9900# SysDump Reader
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.surfaceElevated,
            border = BorderStroke(1.dp, palette.borderSubtle)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Method 3 • Optional *#9900# Log Reader",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Optional offline check for Samsung phones: Dial *#9900# → Run dumpstate/logcat → Copy to SD card → pick dumpstate_*.log from Internal Storage/log.",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenDialer9900,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Dialpad, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Dial *#9900#")
                    }
                    Button(
                        onClick = onPickSysDumpFile,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accentCyan),
                        modifier = Modifier.weight(1.2f)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Select Log", color = Color.White)
                    }
                }
            }
        }

        // Method 3: Optional ADB Copy
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.surfaceElevated,
            border = BorderStroke(1.dp, palette.borderSubtle)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Method 4 • Optional ADB Command",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    Text(
                        text = "Copies pm grant command if you prefer unlocking from PC.",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary
                    )
                }
                IconButton(onClick = onCopyAdbCommand) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy ADB Command",
                        tint = palette.accentCyan
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun LiquidOptionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPulsePalette.current
    val fill = if (selected) palette.accentEmerald.copy(alpha = 0.16f) else palette.surfaceElevated
    val border = if (selected) palette.accentEmerald.copy(alpha = 0.65f) else palette.borderSubtle
    val textColor = if (selected) palette.accentEmerald else palette.textSecondary

    Surface(
        shape = CircleShape,
        color = fill,
        border = BorderStroke(1.dp, border),
        modifier = modifier
            .clip(CircleShape)
            .liquidPress(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

@Composable
fun CalibrationSettingsSheet(
    deviceDisplayName: String,
    ratedCapacityMah: Int,
    detectedCurrentUnitLabel: String,
    currentUnitMode: CurrentUnitMode,
    cellConfigMode: CellConfigMode,
    fpsDisplayFormat: AnalysisDisplayFormat,
    selectedColorPalette: AppColorPalette,
    customDesignMah: Int?,
    onSelectColorPalette: (AppColorPalette) -> Unit,
    onSelectCurrentUnit: (CurrentUnitMode) -> Unit,
    onSelectCellConfig: (CellConfigMode) -> Unit,
    onSelectFpsFormat: (AnalysisDisplayFormat) -> Unit,
    onSaveCustomCapacity: (Int?) -> Unit
) {
    val palette = LocalPulsePalette.current
    val context = LocalContext.current
    var capacityInput by remember(customDesignMah) {
        mutableStateOf(customDesignMah?.toString() ?: "")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Appearance & Calibration",
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 22.sp),
            color = palette.textPrimary
        )

        Text(
            text = "Detected Hardware: $deviceDisplayName ($ratedCapacityMah mAh Rated)",
            style = MaterialTheme.typography.labelMedium,
            color = palette.textSecondary
        )

        // System / Wallpaper Color + 10 Minimal & Classic Color Palettes
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "UI Color Palette & Wallpaper Sync",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary
            )

            // Adapt System / Wallpaper Dynamic Color Card
            val isSysSelected = selectedColorPalette == AppColorPalette.SYSTEM_WALLPAPER
            val sysSwatches = remember(context) {
                palettePreviewSwatches(AppColorPalette.SYSTEM_WALLPAPER, context)
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (isSysSelected) palette.accentEmerald.copy(alpha = 0.14f) else palette.surfaceElevated,
                border = BorderStroke(
                    1.2.dp,
                    if (isSysSelected) palette.accentEmerald else palette.borderSubtle
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .liquidPress { onSelectColorPalette(AppColorPalette.SYSTEM_WALLPAPER) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = if (isSysSelected) palette.accentEmerald else palette.accentCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Adapt System / Wallpaper Color",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.textPrimary
                        )
                        Text(
                            text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                "Syncs automatically with your phone wallpaper & Material You"
                            } else {
                                "Adapts on Android 12+ (classic emerald fallback on older OS)"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        sysSwatches.forEach { sw ->
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(sw)
                                    .border(1.dp, palette.borderSubtle, CircleShape)
                            )
                        }
                    }
                }
            }

            // 10 Curated Minimal & Classic Color Palettes (2-column grid)
            val classicPalettes = remember {
                AppColorPalette.entries.filter { it != AppColorPalette.SYSTEM_WALLPAPER }
            }
            classicPalettes.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { item ->
                        val isSelected = selectedColorPalette == item
                        val swatches = remember(item) { palettePreviewSwatches(item) }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) palette.accentEmerald.copy(alpha = 0.14f) else palette.surfaceElevated,
                            border = BorderStroke(
                                if (isSelected) 1.4.dp else 1.dp,
                                if (isSelected) palette.accentEmerald else palette.borderSubtle
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .liquidPress { onSelectColorPalette(item) }
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        swatches.forEach { sw ->
                                            Box(
                                                modifier = Modifier
                                                    .size(13.dp)
                                                    .clip(CircleShape)
                                                    .background(sw)
                                                    .border(0.8.dp, palette.borderSubtle, CircleShape)
                                            )
                                        }
                                    }
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = null,
                                            tint = palette.accentEmerald,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = item.displayName,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = item.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        Column {
            Text(
                text = "Gameplay Analysis Chart Format",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AnalysisDisplayFormat.entries.forEach { fmt ->
                    LiquidOptionPill(
                        label = fmt.label,
                        selected = fpsDisplayFormat == fmt,
                        onClick = { onSelectFpsFormat(fmt) }
                    )
                }
            }
        }

        Column {
            Text(
                text = "Current Sensor Unit",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    CurrentUnitMode.AUTO to "Auto ($detectedCurrentUnitLabel)",
                    CurrentUnitMode.MICROAMPS to "μA",
                    CurrentUnitMode.MILLIAMPS to "mA"
                ).forEach { (mode, title) ->
                    LiquidOptionPill(
                        label = title,
                        selected = currentUnitMode == mode,
                        onClick = { onSelectCurrentUnit(mode) }
                    )
                }
            }
        }

        Column {
            Text(
                text = "Battery Cell Architecture",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary
            )
            Text(
                text = "Samsung S25 Ultra uses Single-Cell (1S). Dual-Cell (2S) doubles series voltage on 100W+ SuperVOOC phones.",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textSecondary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    CellConfigMode.AUTO to "Auto",
                    CellConfigMode.SINGLE_CELL to "Single (1S)",
                    CellConfigMode.DUAL_CELL_SERIES to "Dual (2S)"
                ).forEach { (mode, title) ->
                    LiquidOptionPill(
                        label = title,
                        selected = cellConfigMode == mode,
                        onClick = { onSelectCellConfig(mode) }
                    )
                }
            }
        }

        Column {
            Text(
                text = "Custom Rated Capacity Override (Optional)",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = capacityInput,
                onValueChange = { capacityInput = it.filter { ch -> ch.isDigit() } },
                placeholder = { Text("Default: $ratedCapacityMah mAh") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { onSaveCustomCapacity(null) },
                    modifier = Modifier
                        .weight(1f)
                        .liquidBounceEffect()
                ) {
                    Text("Use Auto Default")
                }
                Button(
                    onClick = { onSaveCustomCapacity(capacityInput.toIntOrNull()) },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentEmerald),
                    modifier = Modifier
                        .weight(1f)
                        .liquidBounceEffect()
                ) {
                    Text("Save Capacity", color = Color.White)
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

private enum class AppFilterTab(val label: String) {
    ALL("All"),
    NOT_AFFECTED("Not Affected"),
    AFFECTED("Affected")
}

@Composable
fun SmartOptimizerGuideSheet(
    onOpenChooseApps: () -> Unit
) {
    val palette = LocalPulsePalette.current

    val pillars = listOf(
        Triple(
            Icons.Rounded.Shield,
            "1. Essential Apps Not Affected",
            "Phone, Messages, WhatsApp, Messenger, Telegram, Contacts, Alarms, Keyboard & FCM instant push stay in the highest active bucket so calls and notifications never delay."
        ),
        Triple(
            Icons.Rounded.BatterySaver,
            "2. Zero-Respawn Kernel Freezer",
            "Uses Android's built-in cached_apps_freezer to pause idle background apps in RAM at 0% CPU — never force-kills apps, preventing battery-wasting cold-boot respawn storms."
        ),
        Triple(
            Icons.Rounded.Layers,
            "3. Non-Essential Standby Tiering",
            "Only non-essential Affected apps are placed into the rare standby bucket to curb background wakeups, alarms, and idle radio polling."
        ),
        Triple(
            Icons.Rounded.BluetoothDisabled,
            "4. Hidden Wi-Fi & BLE Scan Guard",
            "Turns off always-on background Wi-Fi and Bluetooth location scanning while normal Wi-Fi, hotspot, and paired Bluetooth devices keep working normally."
        ),
        Triple(
            Icons.Rounded.BrightnessAuto,
            "5. Smart Display & Bulk Sync Saver",
            "Applies 30s screen timeout, adaptive brightness, and pauses non-push bulk account sync. Switching Optimizer OFF cleanly restores all original values."
        ),
        Triple(
            Icons.Rounded.Speed,
            "6. Safe CPU Power Limiter (Zero Risk)",
            "Optional toggle using official Android/Samsung Light Performance flags (and a conservative 78% peak frequency ceiling on Rooted phones) — never undervolts, never disables thermal guards, and cleanly restores defaults."
        )
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = CircleShape,
                color = palette.accentEmerald.copy(alpha = 0.16f),
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                        contentDescription = null,
                        tint = palette.accentEmerald,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = "Smart Optimizer Guide",
                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 21.sp),
                    color = palette.textPrimary
                )
                Text(
                    text = "Maximum battery savings with zero missed calls or messages",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary
                )
            }
        }

        pillars.forEach { (icon, title, desc) ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = palette.surfaceElevated,
                border = BorderStroke(1.dp, palette.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = palette.accentEmerald,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                            color = palette.textPrimary
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = desc,
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary
                        )
                    }
                }
            }
        }

        Button(
            onClick = onOpenChooseApps,
            colors = ButtonDefaults.buttonColors(containerColor = palette.accentEmerald),
            modifier = Modifier
                .fillMaxWidth()
                .liquidBounceEffect()
        ) {
            Text("Choose Apps Not Affected →", color = Color.White)
        }

        Spacer(modifier = Modifier.height(10.dp))
    }
}

@Composable
fun ProtectedAppsPickerSheet(
    apps: List<ManagedAppItem>,
    isLoading: Boolean,
    onToggleProtect: (String, Boolean) -> Unit,
    onResetDefaults: () -> Unit
) {
    val palette = LocalPulsePalette.current
    var query by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(AppFilterTab.ALL) }

    val notAffectedCount = remember(apps) { apps.count { it.isProtectedEssential } }
    val affectedCount = remember(apps) { apps.size - notAffectedCount }

    val filtered = remember(apps, query, activeFilter) {
        val tabFiltered = when (activeFilter) {
            AppFilterTab.ALL -> apps
            AppFilterTab.NOT_AFFECTED -> apps.filter { it.isProtectedEssential }
            AppFilterTab.AFFECTED -> apps.filter { !it.isProtectedEssential }
        }
        if (query.isBlank()) tabFiltered
        else tabFiltered.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Apps Not Affected by Optimizer",
                style = MaterialTheme.typography.headlineMedium.copy(fontSize = 20.sp),
                color = palette.textPrimary,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onResetDefaults) {
                Text("Reset Defaults", style = MaterialTheme.typography.labelMedium, color = palette.accentCyan)
            }
        }
        Text(
            text = "Calling & messaging apps are Not Affected by default. Switch ON = Not Affected (zero restrictions). Switch OFF = Affected (battery optimized).",
            style = MaterialTheme.typography.labelMedium,
            color = palette.textSecondary
        )
        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search apps...") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                AppFilterTab.ALL to "All (${apps.size})",
                AppFilterTab.NOT_AFFECTED to "Not Affected ($notAffectedCount)",
                AppFilterTab.AFFECTED to "Affected ($affectedCount)"
            ).forEach { (tab, label) ->
                FilterChip(
                    selected = activeFilter == tab,
                    onClick = { activeFilter = tab },
                    label = { Text(label, style = MaterialTheme.typography.labelMedium) }
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))

        if (isLoading && apps.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = palette.accentEmerald)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 390.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.packageName }) { app ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.surfaceElevated)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (app.isDefaultEssential) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Surface(
                                        shape = CircleShape,
                                        color = palette.accentEmerald.copy(alpha = 0.14f)
                                    ) {
                                        Text(
                                            text = "Default",
                                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                                            color = palette.accentEmerald,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = if (app.isProtectedEssential) "Not Affected • Zero restrictions"
                                else "Affected • Battery optimized",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (app.isProtectedEssential) palette.accentEmerald else palette.textMuted
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        LiquidToggleSwitch(
                            checked = app.isProtectedEssential,
                            onCheckedChange = { onToggleProtect(app.packageName, it) }
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
fun GameAppPickerSheet(
    apps: List<ManagedAppItem>,
    isLoading: Boolean,
    selectedPackage: String?,
    onSelectGame: (String?, String?) -> Unit
) {
    val palette = LocalPulsePalette.current
    var query by remember { mutableStateOf("") }

    val sortedForGames = remember(apps, query) {
        val base = apps.sortedWith(
            compareByDescending<ManagedAppItem> { it.isGameCategory }
                .thenBy { it.label.lowercase(Locale.US) }
        )
        if (query.isBlank()) base
        else base.filter {
            it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
    ) {
        Text(
            text = "Select App for FPS Meter",
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 21.sp),
            color = palette.textPrimary
        )
        Text(
            text = "Pick any app or game to launch with the floating FPS, CPU, GPU & temperature HUD.",
            style = MaterialTheme.typography.labelMedium,
            color = palette.textSecondary
        )
        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search installed apps...") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(10.dp))

        if (isLoading && apps.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = palette.accentCyan)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(sortedForGames, key = { it.packageName }) { app ->
                    val isSelected = app.packageName == selectedPackage
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (isSelected) palette.accentCyan.copy(alpha = 0.16f)
                                else palette.surfaceElevated
                            )
                            .clickable { onSelectGame(app.packageName, app.label) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = app.packageName,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Selected",
                                tint = palette.accentCyan,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}
