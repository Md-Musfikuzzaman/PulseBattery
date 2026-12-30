package com.nahinzaman.pulsebattery.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nahinzaman.pulsebattery.data.BatterySnapshot
import com.nahinzaman.pulsebattery.data.ChargerVerdict
import com.nahinzaman.pulsebattery.data.DeviceCheckEngine
import com.nahinzaman.pulsebattery.data.DeviceCheckReport
import com.nahinzaman.pulsebattery.data.LiveImeiApiClient
import com.nahinzaman.pulsebattery.data.LiveImeiApiConfig
import com.nahinzaman.pulsebattery.data.SavedDeviceCheckRecord
import com.nahinzaman.pulsebattery.data.formatBatteryHealthPercent
import java.util.UUID
import com.nahinzaman.pulsebattery.fps.AnalysisDisplayFormat
import com.nahinzaman.pulsebattery.fps.FpsMeterUiState
import com.nahinzaman.pulsebattery.fps.GameAnalysisStore
import com.nahinzaman.pulsebattery.optimizer.SmartBatteryOptimizer
import com.nahinzaman.pulsebattery.optimizer.SmartOptimizerState
import com.nahinzaman.pulsebattery.service.ScreenDrainStats
import com.nahinzaman.pulsebattery.service.ScreenDrainStore
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@Composable
fun DashboardScreen(viewModel: PulseViewModel) {
    val context = LocalContext.current
    val palette = LocalPulsePalette.current

    val snapshot by viewModel.snapshot.collectAsState()
    val themeMode by viewModel.themeMode.collectAsState()
    val currentUnitMode by viewModel.currentUnitMode.collectAsState()
    val cellConfigMode by viewModel.cellConfigMode.collectAsState()
    val drainStats by viewModel.screenDrainStats.collectAsState()
    val optimizerState by viewModel.optimizerState.collectAsState()
    val manageableApps by viewModel.manageableApps.collectAsState()
    val isLoadingApps by viewModel.isLoadingApps.collectAsState()
    val bannerMessage by viewModel.statusBanner.collectAsState()
    val isScanningBms by viewModel.isScanningBms.collectAsState()

    var showUnlockSheet by remember { mutableStateOf(false) }
    var showCalibrationSheet by remember { mutableStateOf(false) }
    var showProtectedAppsSheet by remember { mutableStateOf(false) }
    var showOptimizerGuideSheet by remember { mutableStateOf(false) }
    var showGamePickerSheet by remember { mutableStateOf(false) }
    var showNotifSettingsHint by remember { mutableStateOf(false) }
    var showOverlayPermissionHint by remember { mutableStateOf(false) }
    var saveOfficialReport by remember { mutableStateOf<DeviceCheckReport?>(null) }
    var saveOfficialCallback by remember { mutableStateOf<((String, String, Int) -> Unit)?>(null) }
    var apiSettingsConfig by remember { mutableStateOf<LiveImeiApiConfig?>(null) }
    var apiSettingsCallback by remember { mutableStateOf<(() -> Unit)?>(null) }
    var savedDeviceChecksRevision by remember { mutableIntStateOf(0) }

    val sysDumpPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importSysDumpLog(uri)
            showUnlockSheet = false
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted && ScreenDrainStore.hasNotificationPermission(context)) {
            showNotifSettingsHint = false
            viewModel.setScreenDrainMonitorEnabled(true)
        } else {
            showNotifSettingsHint = true
            viewModel.setScreenDrainMonitorEnabled(false)
        }
    }

    val statusPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { PulseNavTab.entries.size }
    )
    val coroutineScope = rememberCoroutineScope()

    val activeSectionSubtitle = when (PulseNavTab.entries[pagerState.currentPage]) {
        PulseNavTab.HEALTH -> "${snapshot.deviceDisplayName} • Health & Cycles"
        PulseNavTab.CHARGING -> "${snapshot.deviceDisplayName} • Wattage & Charger Safety"
        PulseNavTab.OPTIMIZE -> "${snapshot.deviceDisplayName} • Optimizer & Drain"
        PulseNavTab.FPS -> "${snapshot.deviceDisplayName} • FPS & Performance Studio"
        PulseNavTab.CHECK -> "${snapshot.deviceDisplayName} • Check Device & Warranty"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = statusPadding + 12.dp)
        ) {
            // Fixed Minimal Top Header with Liquid Glass Theme Switcher & Liquid Settings Icon
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PulseBattery",
                        style = MaterialTheme.typography.headlineMedium,
                        color = palette.textPrimary
                    )
                    Text(
                        text = activeSectionSubtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LiquidGlassThemeSwitcher(
                        currentMode = themeMode,
                        onModeSelected = viewModel::setThemeMode
                    )

                    SettingsGearButton(
                        isOpen = showCalibrationSheet,
                        onClick = { showCalibrationSheet = true }
                    )
                }
            }

            // Liquid Flowing Status Banner
            LiquidAnimatedVisibility(visible = bannerMessage != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = palette.accentCyan.copy(alpha = 0.13f),
                    border = BorderStroke(1.dp, palette.accentCyan.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = bannerMessage.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = viewModel::dismissBanner,
                            modifier = Modifier.size(26.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Smooth Categorized Menu Pages (4 Focused Tabs)
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) { pageIndex ->
                val pageContentPadding = PaddingValues(
                    start = 18.dp,
                    end = 18.dp,
                    top = 4.dp,
                    bottom = navPadding + 100.dp
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val pageOffset = abs(
                                (pagerState.currentPage - pageIndex) + pagerState.currentPageOffsetFraction
                            ).coerceIn(0f, 1f)
                            val progress = 1f - pageOffset
                            alpha = 0.45f + (0.55f * progress)
                            val scale = 0.94f + (0.06f * progress)
                            scaleX = scale
                            scaleY = scale
                        },
                    contentPadding = pageContentPadding,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    when (PulseNavTab.entries[pageIndex]) {
                        PulseNavTab.HEALTH -> {
                            item(key = "health_hero") {
                                HeroHealthAndCyclesCard(
                                    snapshot = snapshot,
                                    isScanning = isScanningBms,
                                    onOpenUnlockSheet = { showUnlockSheet = true },
                                    onRefreshScan = { viewModel.triggerDeepBmsScan(showFeedback = true) }
                                )
                            }
                            item(key = "health_footer") {
                                DeveloperSignatureFooter(snapshot = snapshot)
                            }
                        }

                        PulseNavTab.CHARGING -> {
                            item(key = "charging_inspector") {
                                LiveWattageAndChargerSafetyCard(
                                    snapshot = snapshot,
                                    onToggleChargerInspector = viewModel::setChargerInspectorEnabled
                                )
                            }
                            item(key = "charging_footer") {
                                DeveloperSignatureFooter(snapshot = snapshot)
                            }
                        }

                        PulseNavTab.OPTIMIZE -> {
                            item(key = "optimize_smart") {
                                SmartBatteryOptimizerCard(
                                    snapshot = snapshot,
                                    optimizerState = optimizerState,
                                    onToggleOptimizer = viewModel::setSmartOptimizerEnabled,
                                    onToggleCpuPowerSaver = viewModel::setCpuPowerSaverEnabled,
                                    onOpenGuide = { showOptimizerGuideSheet = true },
                                    onOpenProtectedApps = {
                                        viewModel.refreshInstalledAppsList()
                                        showProtectedAppsSheet = true
                                    },
                                    onOpenWriteSettings = {
                                        openManageWriteSettings(context)
                                    }
                                )
                            }
                            item(key = "optimize_drain") {
                                ScreenDrainMonitorCard(
                                    stats = drainStats,
                                    uiClockElapsedMsFlow = viewModel.uiClockElapsedMs,
                                    showNotifSettingsHint = showNotifSettingsHint,
                                    onToggleChanged = { wantEnable ->
                                        if (!wantEnable) {
                                            showNotifSettingsHint = false
                                            viewModel.setScreenDrainMonitorEnabled(false)
                                        } else {
                                            if (ScreenDrainStore.hasNotificationPermission(context)) {
                                                showNotifSettingsHint = false
                                                viewModel.setScreenDrainMonitorEnabled(true)
                                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            } else {
                                                showNotifSettingsHint = true
                                                viewModel.setScreenDrainMonitorEnabled(false)
                                            }
                                        }
                                    },
                                    onResetSession = viewModel::resetScreenDrainSession,
                                    onOpenNotificationSettings = { openAppNotificationSettings(context) },
                                    onRequestIgnoreBatteryOpt = { requestUnrestrictedBatteryMode(context) }
                                )
                            }
                            item(key = "optimize_footer") {
                                DeveloperSignatureFooter(snapshot = snapshot)
                            }
                        }

                        PulseNavTab.FPS -> {
                            item(key = "fps_studio") {
                                val fpsState by viewModel.fpsState.collectAsState()
                                GameFpsAndAnalysisCard(
                                    fpsState = fpsState,
                                    showOverlayPermissionHint = showOverlayPermissionHint,
                                    onToggleOverlay = { enable ->
                                        if (!enable) {
                                            showOverlayPermissionHint = false
                                            viewModel.stopFpsOverlay()
                                        } else {
                                            if (GameAnalysisStore.canDrawOverlays(context)) {
                                                showOverlayPermissionHint = false
                                                viewModel.startFpsOverlay(recordIfOptionEnabled = true)
                                            } else {
                                                showOverlayPermissionHint = true
                                                openOverlayPermissionSettings(context)
                                            }
                                        }
                                    },
                                    onPickSelectedApp = {
                                        viewModel.refreshInstalledAppsList()
                                        showGamePickerSheet = true
                                    },
                                    onToggleRecordAnalysis = viewModel::setFpsRecordAnalysisEnabled,
                                    onToggleShowCpu = viewModel::setFpsShowCpuInHud,
                                    onToggleShowGpu = viewModel::setFpsShowGpuInHud,
                                    onToggleShowRam = viewModel::setFpsShowRamInHud,
                                    onToggleShowTemp = viewModel::setFpsShowTempInHud,
                                    onToggleShowBattery = viewModel::setFpsShowBatteryInHud,
                                    onLaunchSelectedGame = {
                                        val started = viewModel.launchSelectedGameWithFpsMeter(context)
                                        if (!started) {
                                            showOverlayPermissionHint = true
                                            openOverlayPermissionSettings(context)
                                        } else {
                                            showOverlayPermissionHint = false
                                        }
                                    },
                                    onStartAnalyzing = viewModel::startFpsAnalyzing,
                                    onPauseAnalyzing = viewModel::pauseFpsAnalyzing,
                                    onResumeAnalyzing = viewModel::resumeFpsAnalyzing,
                                    onStopAnalyzing = viewModel::stopFpsAnalyzingKeepUnsaved,
                                    onSaveAnalysis = viewModel::saveFpsAnalysis,
                                    onDiscardAnalysis = viewModel::discardUnsavedFpsAnalysis,
                                    onSelectFormat = viewModel::setFpsDisplayFormat,
                                    onClearReport = viewModel::clearSavedFpsReport,
                                    onOpenOverlaySettings = { openOverlayPermissionSettings(context) }
                                )
                            }
                            item(key = "fps_footer") {
                                DeveloperSignatureFooter(snapshot = snapshot)
                            }
                        }

                        PulseNavTab.CHECK -> {
                            item(key = "check_device_main") {
                                CheckDeviceTabContent(
                                    snapshot = snapshot,
                                    savedRecordsRevision = savedDeviceChecksRevision,
                                    onPostBanner = viewModel::postBanner,
                                    onOpenSaveOfficialSheet = { targetReport, onSaved ->
                                        saveOfficialReport = targetReport
                                        saveOfficialCallback = onSaved
                                    },
                                    onOpenApiSettingsSheet = { cfg, onSaved ->
                                        apiSettingsConfig = cfg
                                        apiSettingsCallback = onSaved
                                    }
                                )
                            }
                            item(key = "check_footer") {
                                DeveloperSignatureFooter(snapshot = snapshot)
                            }
                        }
                    }
                }
            }
        }

        // Floating Liquid Glass / Transparent Black Sliding Bottom Navigation Bar (zero recompositions)
        LiquidGlassBottomBar(
            positionProvider = { pagerState.currentPage + pagerState.currentPageOffsetFraction },
            selectedIndex = pagerState.currentPage,
            onTabSelected = { targetTab ->
                coroutineScope.launch {
                    pagerState.animateScrollToPage(
                        page = targetTab,
                        animationSpec = spring(
                            dampingRatio = 0.86f,
                            stiffness = 460f
                        )
                    )
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    bottom = navPadding + 10.dp
                )
        )

        // Liquid Flowing Pop-Up Sheets (120fps native Compose overlays)
        LiquidPopupDialog(
            visible = showUnlockSheet,
            onDismiss = { showUnlockSheet = false }
        ) {
            UnlockRestrictedBmsSheet(
                snapshot = snapshot,
                isScanning = isScanningBms,
                onConnectShizuku = viewModel::requestShizukuOrScan,
                onRequestRoot = viewModel::requestRootAndScan,
                onOpenDialer9900 = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:*%239900%23")))
                    }.onFailure {
                        viewModel.postBanner("Open your Phone dialer and type *#9900#")
                    }
                },
                onPickSysDumpFile = { sysDumpPickerLauncher.launch(arrayOf("*/*")) },
                onCopyAdbCommand = {
                    val cmd = "adb shell pm grant ${context.packageName} android.permission.BATTERY_STATS && " +
                        "adb shell pm grant ${context.packageName} android.permission.DUMP"
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("ADB Unlock Command", cmd))
                    viewModel.postBanner("ADB command copied.")
                }
            )
        }

        val cachedCustomMah = remember(showCalibrationSheet) { viewModel.getCustomDesignCapacityMah() }
        LiquidPopupDialog(
            visible = showCalibrationSheet,
            onDismiss = { showCalibrationSheet = false }
        ) {
            val sheetFpsState by viewModel.fpsState.collectAsState()
            val sheetColorPalette by viewModel.colorPalette.collectAsState()
            CalibrationSettingsSheet(
                deviceDisplayName = snapshot.deviceDisplayName,
                ratedCapacityMah = snapshot.ratedCapacityMah,
                detectedCurrentUnitLabel = snapshot.detectedCurrentUnitLabel,
                currentUnitMode = currentUnitMode,
                cellConfigMode = cellConfigMode,
                fpsDisplayFormat = sheetFpsState.displayFormat,
                selectedColorPalette = sheetColorPalette,
                customDesignMah = cachedCustomMah,
                onSelectColorPalette = viewModel::setColorPalette,
                onSelectCurrentUnit = viewModel::setCurrentUnitMode,
                onSelectCellConfig = viewModel::setCellConfigMode,
                onSelectFpsFormat = viewModel::setFpsDisplayFormat,
                onSaveCustomCapacity = { mah ->
                    viewModel.setCustomDesignCapacityMah(mah)
                    showCalibrationSheet = false
                }
            )
        }

        LiquidPopupDialog(
            visible = showOptimizerGuideSheet,
            onDismiss = { showOptimizerGuideSheet = false }
        ) {
            SmartOptimizerGuideSheet(
                onOpenChooseApps = {
                    showOptimizerGuideSheet = false
                    viewModel.refreshInstalledAppsList()
                    showProtectedAppsSheet = true
                }
            )
        }

        LiquidPopupDialog(
            visible = showProtectedAppsSheet,
            onDismiss = { showProtectedAppsSheet = false },
            scrollable = false
        ) {
            ProtectedAppsPickerSheet(
                apps = manageableApps,
                isLoading = isLoadingApps,
                onToggleProtect = viewModel::toggleAppProtection,
                onResetDefaults = viewModel::resetAppProtectionDefaults
            )
        }

        LiquidPopupDialog(
            visible = showGamePickerSheet,
            onDismiss = { showGamePickerSheet = false },
            scrollable = false
        ) {
            val sheetFpsState by viewModel.fpsState.collectAsState()
            GameAppPickerSheet(
                apps = manageableApps,
                isLoading = isLoadingApps,
                selectedPackage = sheetFpsState.selectedAppPackage,
                onSelectGame = { pkg, label ->
                    viewModel.selectFpsTargetApp(pkg, label)
                    showGamePickerSheet = false
                }
            )
        }

        val pendingSaveReport = saveOfficialReport
        LiquidPopupDialog(
            visible = pendingSaveReport != null,
            onDismiss = { saveOfficialReport = null }
        ) {
            if (pendingSaveReport != null) {
                SaveOfficialDeviceSheet(
                    report = pendingSaveReport,
                    onSave = { imei, serial, model, color, region, actMs, expMs, months ->
                        if (pendingSaveReport.isThisDevice) {
                            DeviceCheckEngine.saveThisDeviceOfficialDetails(
                                context = context,
                                imei = imei,
                                serial = serial,
                                color = color,
                                region = region,
                                activationEpochMs = actMs,
                                expiryEpochMs = expMs,
                                warrantyMonths = months
                            )
                        } else {
                            val rec = SavedDeviceCheckRecord(
                                id = UUID.randomUUID().toString(),
                                imei = imei,
                                serial = serial,
                                brand = pendingSaveReport.brand,
                                model = model,
                                color = color,
                                region = region,
                                activationDateEpochMs = actMs,
                                warrantyExpiryEpochMs = expMs,
                                manufactureDateText = if (pendingSaveReport.manufactureDateText != "Check Official Portal") {
                                    pendingSaveReport.manufactureDateText
                                } else "",
                                warrantyMonths = months,
                                updatedAtMs = System.currentTimeMillis()
                            )
                            DeviceCheckEngine.upsertSavedRecord(context, rec)
                        }
                        savedDeviceChecksRevision++
                        saveOfficialCallback?.invoke(imei, serial, months)
                        saveOfficialReport = null
                        saveOfficialCallback = null
                        viewModel.postBanner("Saved official warranty & device details.")
                    }
                )
            }
        }

        val pendingApiConfig = apiSettingsConfig
        LiquidPopupDialog(
            visible = pendingApiConfig != null,
            onDismiss = { apiSettingsConfig = null }
        ) {
            if (pendingApiConfig != null) {
                LiveImeiApiSettingsSheet(
                    currentConfig = pendingApiConfig,
                    onSave = { newCfg ->
                        LiveImeiApiClient.saveConfig(context, newCfg)
                        savedDeviceChecksRevision++
                        apiSettingsCallback?.invoke()
                        apiSettingsConfig = null
                        apiSettingsCallback = null
                        viewModel.postBanner("Live API settings saved (${newCfg.provider.displayName}).")
                    }
                )
            }
        }
    }
}

@Composable
private fun SettingsGearButton(
    isOpen: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalPulsePalette.current
    val rotationState = animateFloatAsState(
        targetValue = if (isOpen) 90f else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f),
        label = "settingsGearSpin"
    )

    Surface(
        shape = CircleShape,
        color = palette.pillBackground,
        border = BorderStroke(1.dp, palette.borderSubtle),
        modifier = Modifier
            .size(38.dp)
            .liquidPress(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = "Settings & Calibration",
                tint = if (isOpen) palette.accentEmerald else palette.textSecondary,
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { rotationZ = rotationState.value }
            )
        }
    }
}

@Composable
private fun HeroHealthAndCyclesCard(
    snapshot: BatterySnapshot,
    isScanning: Boolean,
    onOpenUnlockSheet: () -> Unit,
    onRefreshScan: () -> Unit
) {
    val palette = LocalPulsePalette.current
    val healthPctText = formatBatteryHealthPercent(snapshot.healthPercent)

    val healthTileColor = when {
        snapshot.healthPercent >= 90f -> palette.accentEmerald
        snapshot.healthPercent >= 80f -> palette.accentAmber
        else -> palette.accentCoral
    }

    val cycleText = when {
        snapshot.cycleCount >= 1f && snapshot.cycleCount % 1f == 0f -> "${snapshot.cycleCount.toInt()}"
        !snapshot.isCycleExactHardware && snapshot.cycleCount >= 2f -> "${snapshot.cycleCount.toInt()}"
        else -> String.format(Locale.US, "%.1f", snapshot.cycleCount)
    }

    val capacitySub = if (snapshot.ratedCapacityMah != snapshot.typicalCapacityMah) {
        "${snapshot.ratedCapacityMah} Rated • ${snapshot.typicalCapacityMah} Typical"
    } else {
        "${snapshot.ratedCapacityMah} mAh Design"
    }

    val estFullText = snapshot.estimatedFullCapacityMah?.let { "$it mAh" } ?: "Calibrating"
    val remainingSub = snapshot.remainingChargeMah?.let { "$it mAh left" }
        ?: if (snapshot.isCharging) "Charging now" else "Discharging"

    val isDirectVerified = snapshot.healthSource.isDirectBmsVerified

    val mfgDateText = snapshot.manufacturingDateEpochSec?.let { formatEpochDate(it) } ?: "Not Exposed"
    val activationDateText = snapshot.firstUsageDateEpochSec?.let { formatEpochDate(it) } ?: "Checking Setup"

    MinimalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Surface(
                shape = CircleShape,
                color = if (isDirectVerified) {
                    palette.accentEmerald.copy(alpha = 0.14f)
                } else {
                    palette.accentCyan.copy(alpha = 0.14f)
                },
                modifier = Modifier.liquidPress(onClick = onOpenUnlockSheet)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (isDirectVerified) Icons.Rounded.Verified else Icons.Rounded.LockOpen,
                        contentDescription = null,
                        tint = if (isDirectVerified) palette.accentEmerald else palette.accentCyan,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isDirectVerified) "Verified Battery Info" else "Live Battery Info",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isDirectVerified) palette.accentEmerald else palette.accentCyan
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .liquidPress(onClick = onRefreshScan),
                contentAlignment = Alignment.Center
            ) {
                if (isScanning) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = palette.accentEmerald,
                        modifier = Modifier.size(16.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Rescan BMS",
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            DualArcHealthGauge(
                healthPercent = snapshot.healthPercent,
                chargeLevelPercent = snapshot.levelPercent,
                isCharging = snapshot.isCharging,
                healthStatusText = snapshot.healthStatusText
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        HealthCalibrationProgressBar(
            progressPercent = snapshot.healthCalibrationProgress,
            label = if (isScanning) "Scanning hardware BMS sensors..." else snapshot.healthCalibrationLabel,
            isScanning = isScanning
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val isFullyCalibrated = snapshot.healthCalibrationProgress >= 100
            val healthTileSub = when {
                isFullyCalibrated -> "${snapshot.healthStatusText} • Accurate"
                isDirectVerified -> "${snapshot.healthStatusText} • Calibrating"
                else -> "${snapshot.healthStatusText} • Live"
            }
            MetricMiniTile(
                label = "BATTERY HEALTH",
                value = healthPctText,
                subValue = healthTileSub,
                accent = healthTileColor,
                modifier = Modifier
                    .weight(1f)
                    .liquidPress(onClick = onOpenUnlockSheet)
            )
            val isCycleLockedUnresolved = !snapshot.isCycleExactHardware &&
                snapshot.cycleCount < 0.05f &&
                !snapshot.isCycleHardwareConfirmedZero
            val cycleDisplayValue = when {
                isCycleLockedUnresolved -> "Locked"
                snapshot.isCycleExactHardware -> "$cycleText Cycles"
                else -> "~$cycleText Cycles"
            }
            val cycleDisplaySub = if (isCycleLockedUnresolved || !snapshot.isCycleExactHardware) {
                "Tap for 100% accurate"
            } else {
                "Verified Hardware Count"
            }

            MetricMiniTile(
                label = "CYCLE COUNT",
                value = cycleDisplayValue,
                subValue = cycleDisplaySub,
                accent = when {
                    isCycleLockedUnresolved -> palette.accentAmber
                    snapshot.isCycleExactHardware -> palette.textPrimary
                    else -> palette.accentCyan
                },
                modifier = Modifier
                    .weight(1f)
                    .liquidPress(onClick = onOpenUnlockSheet)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricMiniTile(
                label = "FULL CAPACITY",
                value = estFullText,
                subValue = capacitySub,
                modifier = Modifier
                    .weight(1f)
                    .liquidPress(onClick = onOpenUnlockSheet)
            )
            MetricMiniTile(
                label = "CURRENT CHARGE",
                value = "${snapshot.levelPercent}%",
                subValue = remainingSub,
                accent = palette.accentCyan,
                modifier = Modifier
                    .weight(1f)
                    .liquidPress(onClick = onOpenUnlockSheet)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Always-visible Real-Time Manufacture Date & Activation Date Tiles
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricMiniTile(
                label = "MANUFACTURE DATE",
                value = mfgDateText,
                subValue = if (snapshot.manufacturingDateEpochSec == null) "Tap for exact date" else "Hardware Factory Date",
                modifier = Modifier
                    .weight(1f)
                    .liquidPress(onClick = onOpenUnlockSheet)
            )
            MetricMiniTile(
                label = "ACTIVATION DATE",
                value = activationDateText,
                subValue = if (snapshot.firstUsageDateEpochSec == null) "Tap for exact date" else "First Use / Setup",
                modifier = Modifier
                    .weight(1f)
                    .liquidPress(onClick = onOpenUnlockSheet)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = palette.surfaceElevated,
            border = BorderStroke(1.dp, palette.accentEmerald.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .liquidPress(onClick = onOpenUnlockSheet)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Verified,
                    contentDescription = null,
                    tint = palette.accentEmerald,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Want 100% accurate results?",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary
                    )
                    Text(
                        text = if (isDirectVerified && snapshot.isCycleExactHardware) {
                            "Verified • Tap to view or resync hardware accuracy tools"
                        } else {
                            "Tap to unlock exact hardware health, cycles & dates"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary
                    )
                }
                Text(
                    text = "Open →",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.accentEmerald
                )
            }
        }
    }
}

@Composable
private fun LiveWattageAndChargerSafetyCard(
    snapshot: BatterySnapshot,
    onToggleChargerInspector: (Boolean) -> Unit
) {
    val palette = LocalPulsePalette.current

    val animatedWatts by animateFloatAsState(
        targetValue = snapshot.wattsLive,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "liveWatts"
    )

    val powerColor = if (snapshot.isCharging) palette.accentEmerald else palette.accentCyan
    val signPrefix = when {
        snapshot.isCharging -> "+"
        snapshot.isFull -> ""
        animatedWatts > 0.05f -> "-"
        else -> ""
    }

    MinimalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = powerColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (snapshot.isCharging) "CHARGING SPEED" else "LIVE POWER FLOW",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textMuted,
                        letterSpacing = 0.9.sp
                    )
                }
                if (snapshot.deviceDisplayName.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = snapshot.deviceDisplayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Surface(
                shape = CircleShape,
                color = powerColor.copy(alpha = 0.14f)
            ) {
                Text(
                    text = snapshot.chargerLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = powerColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = String.format(Locale.US, "%s%.2f", signPrefix, animatedWatts),
                    style = MaterialTheme.typography.displayLarge.copy(fontSize = 40.sp),
                    color = palette.textPrimary
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "W",
                    style = MaterialTheme.typography.headlineMedium,
                    color = powerColor,
                    modifier = Modifier.padding(bottom = 5.dp)
                )
            }

            if (snapshot.isCharging && snapshot.wattsPeakSession > 0f) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "SESSION PEAK",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textMuted
                    )
                    Text(
                        text = String.format(Locale.US, "%.1f W", snapshot.wattsPeakSession),
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.accentEmerald
                    )
                }
            } else if (snapshot.remainingChargeMah != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "FUEL GAUGE",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textMuted
                    )
                    Text(
                        text = "${snapshot.remainingChargeMah} mAh",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textSecondary
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        SmoothPowerWaveSparkline(
            samples = snapshot.wattsHistory,
            accentColor = powerColor,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetricMiniTile(
                label = "CURRENT",
                value = String.format(
                    Locale.US,
                    "%s%.0f mA",
                    if (snapshot.currentMa > 0f) "+" else "",
                    snapshot.currentMa
                ),
                modifier = Modifier.weight(1f)
            )
            MetricMiniTile(
                label = "VOLTAGE",
                value = String.format(Locale.US, "%.3f V", snapshot.voltageVolts),
                modifier = Modifier.weight(1f)
            )
            MetricMiniTile(
                label = "TEMP",
                value = String.format(Locale.US, "%.1f °C", snapshot.temperatureCelsius),
                accent = if (snapshot.temperatureCelsius >= 41f) palette.accentCoral else null,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = palette.borderSubtle)
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Charger Safety & Quality Check",
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                    color = palette.textPrimary
                )
                Text(
                    text = "Detects Original Quality, PD/PPS protocol & unsafe adapters on plug-in",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            LiquidToggleSwitch(
                checked = snapshot.isChargerInspectorEnabled,
                onCheckedChange = onToggleChargerInspector
            )
        }

        LiquidAnimatedVisibility(visible = snapshot.isChargerInspectorEnabled) {
            val report = snapshot.chargerSafety
            val (verdictColor, verdictIcon) = when (report.verdict) {
                ChargerVerdict.ORIGINAL_SAFE -> palette.accentEmerald to Icons.Rounded.GppGood
                ChargerVerdict.STANDARD_SAFE -> palette.accentCyan to Icons.Rounded.CheckCircle
                ChargerVerdict.UNSUPPORTED_OR_WEAK -> palette.accentAmber to Icons.Rounded.GppMaybe
                ChargerVerdict.UNAUTHORIZED_UNSAFE -> palette.accentCoral to Icons.Rounded.ErrorOutline
                ChargerVerdict.UNPLUGGED -> palette.textMuted to Icons.Rounded.GppGood
            }

            Column {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (report.isConnected) verdictColor.copy(alpha = 0.12f) else palette.surfaceElevated,
                    border = BorderStroke(
                        1.dp,
                        if (report.isConnected) verdictColor.copy(alpha = 0.4f) else palette.borderSubtle
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = verdictIcon,
                                contentDescription = null,
                                tint = verdictColor,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = report.badgeTitle,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (report.isConnected) verdictColor else palette.textPrimary
                            )
                        }

                        if (report.isConnected) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Surface(
                                shape = CircleShape,
                                color = palette.surfaceCard
                            ) {
                                Text(
                                    text = "Protocol: ${report.protocolType}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.textPrimary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }

                            if (report.chargerSupportSummary.isNotBlank()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = palette.surfaceCard,
                                    border = BorderStroke(1.dp, verdictColor.copy(alpha = 0.25f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (report.verdict == ChargerVerdict.ORIGINAL_SAFE) {
                                                Icons.Rounded.Verified
                                            } else {
                                                Icons.Rounded.Bolt
                                            },
                                            contentDescription = null,
                                            tint = verdictColor,
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column {
                                            Text(
                                                text = report.chargerSupportSummary,
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                                color = palette.textPrimary
                                            )
                                            if (report.deviceSupportedProtocolLabel.isNotBlank()) {
                                                Text(
                                                    text = "Device supports: ${report.deviceSupportedProtocolLabel}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.textMuted
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (report.deviceSupportedProtocolLabel.isNotBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Surface(
                                shape = CircleShape,
                                color = palette.surfaceCard
                            ) {
                                Text(
                                    text = "Device supports: ${report.deviceSupportedProtocolLabel}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                    color = palette.textSecondary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = report.qualityLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary
                        )
                        if (report.isConnected) {
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = report.safetyDetail,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textMuted
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartBatteryOptimizerCard(
    snapshot: BatterySnapshot,
    optimizerState: SmartOptimizerState,
    onToggleOptimizer: (Boolean) -> Unit,
    onToggleCpuPowerSaver: (Boolean) -> Unit,
    onOpenGuide: () -> Unit,
    onOpenProtectedApps: () -> Unit,
    onOpenWriteSettings: () -> Unit
) {
    val palette = LocalPulsePalette.current
    val currentMahBasis = snapshot.remainingChargeMah
        ?: (((snapshot.estimatedFullCapacityMah ?: snapshot.ratedCapacityMah) * snapshot.levelPercent) / 100)
    val fullMahBasis = snapshot.estimatedFullCapacityMah ?: snapshot.ratedCapacityMah

    val projectedNowHours = SmartBatteryOptimizer.estimateActiveBatteryHours(currentMahBasis, optimizerState.isEnabled)
    val projectedFullHours = SmartBatteryOptimizer.estimateActiveBatteryHours(fullMahBasis, true)

    MinimalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (optimizerState.isEnabled) {
                        palette.accentEmerald.copy(alpha = 0.16f)
                    } else {
                        palette.surfaceElevated
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.BatterySaver,
                            contentDescription = null,
                            tint = if (optimizerState.isEnabled) palette.accentEmerald else palette.textMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Smart Battery Optimizer",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    Text(
                        text = "Zero-respawn mode • WhatsApp, Messenger & Phone untouched",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            Surface(
                shape = CircleShape,
                color = palette.surfaceElevated,
                border = BorderStroke(1.dp, palette.borderSubtle),
                modifier = Modifier
                    .size(34.dp)
                    .liquidPress(onClick = onOpenGuide)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                        contentDescription = "Optimizer Guide",
                        tint = palette.accentCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            LiquidToggleSwitch(
                checked = optimizerState.isEnabled,
                onCheckedChange = onToggleOptimizer
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricMiniTile(
                label = "ACTIVE RUNTIME",
                value = String.format(Locale.US, "~%.1f hrs left", projectedNowHours),
                subValue = String.format(Locale.US, "100%% charge ≈ %.1f hrs SOT", projectedFullHours),
                accent = if (optimizerState.isEnabled) palette.accentEmerald else palette.textPrimary,
                modifier = Modifier.weight(1f)
            )
            MetricMiniTile(
                label = "APP ORGANIZER",
                value = "${optimizerState.optimizedAppsCount} Affected",
                subValue = "${optimizerState.protectedAppsCount} Not Affected",
                accent = palette.accentCyan,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = palette.surfaceElevated,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "Not Affected (Protected): ${optimizerState.protectedPreviewNames}",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.accentEmerald
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = optimizerState.systemTuningSummary,
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Safe CPU Power Limiter Toggle
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = palette.surfaceElevated,
            border = BorderStroke(1.dp, palette.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Safe CPU Power Limiter",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary
                    )
                    Text(
                        text = optimizerState.cpuPowerStatusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (optimizerState.isCpuPowerSaverEnabled) palette.accentEmerald else palette.textSecondary
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                LiquidToggleSwitch(
                    checked = optimizerState.isCpuPowerSaverEnabled,
                    onCheckedChange = onToggleCpuPowerSaver
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onOpenProtectedApps,
                modifier = Modifier
                    .weight(1f)
                    .liquidBounceEffect()
            ) {
                Text("Apps Not Affected", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = onOpenGuide,
                modifier = Modifier.liquidBounceEffect()
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                    contentDescription = null,
                    tint = palette.accentCyan,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("Guide", style = MaterialTheme.typography.labelMedium, color = palette.accentCyan)
            }
            if (!optimizerState.canWriteSystemSettings) {
                OutlinedButton(
                    onClick = onOpenWriteSettings,
                    modifier = Modifier
                        .weight(1f)
                        .liquidBounceEffect()
                ) {
                    Text("Boost Display Saver", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun GameFpsAndAnalysisCard(
    fpsState: FpsMeterUiState,
    showOverlayPermissionHint: Boolean,
    onToggleOverlay: (Boolean) -> Unit,
    onPickSelectedApp: () -> Unit,
    onToggleRecordAnalysis: (Boolean) -> Unit,
    onToggleShowCpu: (Boolean) -> Unit,
    onToggleShowGpu: (Boolean) -> Unit,
    onToggleShowRam: (Boolean) -> Unit,
    onToggleShowTemp: (Boolean) -> Unit,
    onToggleShowBattery: (Boolean) -> Unit,
    onLaunchSelectedGame: () -> Unit,
    onStartAnalyzing: () -> Unit,
    onPauseAnalyzing: () -> Unit,
    onResumeAnalyzing: () -> Unit,
    onStopAnalyzing: () -> Unit,
    onSaveAnalysis: () -> Unit,
    onDiscardAnalysis: () -> Unit,
    onSelectFormat: (AnalysisDisplayFormat) -> Unit,
    onClearReport: () -> Unit,
    onOpenOverlaySettings: () -> Unit
) {
    val palette = LocalPulsePalette.current

    MinimalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (fpsState.isOverlayActive) {
                        palette.accentCyan.copy(alpha = 0.16f)
                    } else {
                        palette.surfaceElevated
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = null,
                            tint = if (fpsState.isOverlayActive) palette.accentCyan else palette.textMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Floating FPS & Performance Meter",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    Text(
                        text = if (fpsState.isOverlayActive) {
                            val parts = buildList {
                                add(String.format(Locale.US, "Live: %.0f FPS", fpsState.liveGameFps))
                                if (fpsState.showCpuInHud) {
                                    add(fpsState.liveCpuPercent?.let { String.format(Locale.US, "CPU %.0f%%", it) } ?: "CPU --")
                                }
                                if (fpsState.showGpuInHud) {
                                    add(fpsState.liveGpuPercent?.let { String.format(Locale.US, "GPU %.0f%%", it) } ?: "GPU --")
                                }
                                if (fpsState.showRamInHud) {
                                    add(fpsState.liveRamPercent?.let { String.format(Locale.US, "RAM %.0f%%", it) } ?: "RAM --")
                                }
                                if (fpsState.showTempInHud) {
                                    add(String.format(Locale.US, "%.1f°C", fpsState.liveTempC))
                                }
                                if (fpsState.showBatteryInHud) {
                                    add(fpsState.liveBatteryPercent?.let { "BAT $it%" } ?: "BAT --")
                                }
                            }
                            parts.joinToString(" • ")
                        } else {
                            "Single accurate FPS HUD with CPU, GPU, RAM, Battery & Temp"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            LiquidToggleSwitch(
                checked = fpsState.isOverlayActive,
                onCheckedChange = onToggleOverlay,
                activeColor = palette.accentCyan
            )
        }

        LiquidAnimatedVisibility(visible = showOverlayPermissionHint) {
            Column {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.accentAmber.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, palette.accentAmber.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Allow \"Display over other apps\" so the movable FPS meter floats over apps.",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onOpenOverlaySettings,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Allow", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Customizable Overlay Telemetry Metric Pills (CPU %, GPU %, RAM %, Temp °C, Battery %)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                listOf(
                    Triple("CPU %", fpsState.showCpuInHud, onToggleShowCpu),
                    Triple("GPU %", fpsState.showGpuInHud, onToggleShowGpu),
                    Triple("RAM %", fpsState.showRamInHud, onToggleShowRam)
                ),
                listOf(
                    Triple("Temp °C", fpsState.showTempInHud, onToggleShowTemp),
                    Triple("Battery %", fpsState.showBatteryInHud, onToggleShowBattery)
                )
            ).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowItems.forEach { (title, enabled, onToggle) ->
                        Surface(
                            shape = CircleShape,
                            color = if (enabled) palette.accentCyan.copy(alpha = 0.16f) else palette.surfaceElevated,
                            border = BorderStroke(
                                1.dp,
                                if (enabled) palette.accentCyan.copy(alpha = 0.65f) else palette.borderSubtle
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .liquidPress { onToggle(!enabled) }
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (enabled) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (enabled) palette.accentCyan else palette.textMuted
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = palette.surfaceElevated,
            border = BorderStroke(1.dp, palette.borderSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .liquidPress(onClick = onPickSelectedApp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SELECTED APP",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textMuted
                    )
                    Text(
                        text = fpsState.selectedAppLabel ?: "Tap to choose any app or game",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "Select →",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.accentCyan
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Monitor & Record FPS Analysis (Optional)",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = palette.textPrimary
                )
                Text(
                    text = "Records Avg/Max/Min FPS, fluctuation, smooth rate & temperature graph",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            LiquidToggleSwitch(
                checked = fpsState.isRecordAnalysisEnabled,
                onCheckedChange = onToggleRecordAnalysis
            )
        }

        LiquidAnimatedVisibility(visible = fpsState.isOverlayActive || fpsState.isCurrentlyRecording || fpsState.hasUnsavedSession) {
            val statusAccent = when {
                fpsState.isCurrentlyRecording && fpsState.isRecordingPaused -> palette.accentAmber
                fpsState.isCurrentlyRecording -> palette.accentCoral
                fpsState.hasUnsavedSession -> palette.accentCyan
                else -> palette.accentEmerald
            }
            val statusHeadline = when {
                fpsState.isCurrentlyRecording && fpsState.isRecordingPaused ->
                    "⏸ Paused • ${formatFullDuration(fpsState.recordingDurationSec * 1000L)}"
                fpsState.isCurrentlyRecording ->
                    "● Recording Analysis • ${formatFullDuration(fpsState.recordingDurationSec * 1000L)}"
                fpsState.hasUnsavedSession ->
                    "◆ Stopped (${formatFullDuration(fpsState.recordingDurationSec * 1000L)}) • Ready to Save"
                else -> "Floating HUD Active • Ready to Analyze"
            }

            Column {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = statusAccent.copy(alpha = 0.11f),
                    border = BorderStroke(1.dp, statusAccent.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = statusHeadline,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = statusAccent
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when {
                                fpsState.isCurrentlyRecording && !fpsState.isRecordingPaused -> {
                                    listOf(
                                        Triple("⏸ Pause", palette.accentAmber, onPauseAnalyzing),
                                        Triple("■ Stop", palette.accentCoral, onStopAnalyzing),
                                        Triple("✓ Save", palette.accentEmerald, onSaveAnalysis)
                                    )
                                }
                                fpsState.isCurrentlyRecording && fpsState.isRecordingPaused -> {
                                    listOf(
                                        Triple("▶ Resume", palette.accentEmerald, onResumeAnalyzing),
                                        Triple("■ Stop", palette.accentCoral, onStopAnalyzing),
                                        Triple("✓ Save", palette.accentCyan, onSaveAnalysis)
                                    )
                                }
                                fpsState.hasUnsavedSession -> {
                                    listOf(
                                        Triple("✓ Save", palette.accentEmerald, onSaveAnalysis),
                                        Triple("▶ New", palette.accentCyan, onStartAnalyzing),
                                        Triple("Discard", palette.textMuted, onDiscardAnalysis)
                                    )
                                }
                                else -> {
                                    listOf(
                                        Triple("▶ Start Analysis", palette.accentEmerald, onStartAnalyzing)
                                    )
                                }
                            }.forEach { (label, accent, onClick) ->
                                Surface(
                                    shape = CircleShape,
                                    color = accent.copy(alpha = 0.16f),
                                    border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(CircleShape)
                                        .liquidPress(onClick = onClick)
                                ) {
                                    Box(
                                        modifier = Modifier.padding(vertical = 7.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = accent,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onLaunchSelectedGame,
                colors = ButtonDefaults.buttonColors(containerColor = palette.accentEmerald),
                modifier = Modifier
                    .weight(1f)
                    .liquidBounceEffect()
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (fpsState.selectedAppLabel != null) {
                        "Launch ${fpsState.selectedAppLabel}"
                    } else {
                        "Start Floating FPS Meter"
                    },
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (fpsState.isOverlayActive) {
                OutlinedButton(
                    onClick = { onToggleOverlay(false) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, tint = palette.accentCoral, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text("Close HUD", color = palette.accentCoral, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        val report = fpsState.latestReport
        LiquidAnimatedVisibility(visible = report != null) {
            if (report != null) {
                Column {
                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider(color = palette.borderSubtle)
                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "FPS Performance Report • ${report.appLabel}",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary
                            )
                            Text(
                                text = "${formatFullDuration(report.durationSec * 1000L)} • ${if (report.isTrueSurfaceFlingerData) "SurfaceFlinger Compositor Layer" else "VRR Frame Cadence"}",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textSecondary
                            )
                        }
                        IconButton(onClick = onClearReport, modifier = Modifier.size(28.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Clear Report",
                                tint = palette.textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AnalysisDisplayFormat.entries.forEach { fmt ->
                            FilterChip(
                                selected = fpsState.displayFormat == fmt,
                                onClick = { onSelectFormat(fmt) },
                                label = { Text(fmt.label, style = MaterialTheme.typography.labelMedium) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    when (fpsState.displayFormat) {
                        AnalysisDisplayFormat.TIMELINE_GRAPH -> GameplayFpsAndTempTimelineChart(report = report)
                        AnalysisDisplayFormat.STABILITY_BREAKDOWN -> GameplayStabilityDistributionBars(report = report)
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricMiniTile(
                            label = "AVERAGE FPS",
                            value = String.format(Locale.US, "%.1f FPS", report.avgFps),
                            subValue = String.format(Locale.US, "1%% Low: %.1f FPS", report.onePercentLowFps),
                            accent = palette.accentEmerald,
                            modifier = Modifier.weight(1f)
                        )
                        MetricMiniTile(
                            label = "MAX / MIN FPS",
                            value = String.format(Locale.US, "%.0f / %.0f FPS", report.maxFps, report.minFps),
                            subValue = "Peak vs Lowest frame rate",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricMiniTile(
                            label = "FLUCTUATION",
                            value = String.format(Locale.US, "±%.1f FPS", report.fluctuationStdDevFps),
                            subValue = report.fluctuationRating,
                            accent = if (report.fluctuationStdDevFps <= 5f) palette.accentCyan else palette.accentAmber,
                            modifier = Modifier.weight(1f)
                        )
                        MetricMiniTile(
                            label = "SMOOTH RATE",
                            value = String.format(Locale.US, "%.1f%%", report.smoothRatePercent),
                            subValue = "Jank-free consistency",
                            accent = if (report.smoothRatePercent >= 88f) palette.accentEmerald else palette.accentAmber,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricMiniTile(
                            label = "PHONE DISPLAY HZ",
                            value = if (report.minPhoneHz.toInt() == report.maxPhoneHz.toInt()) {
                                "${report.maxPhoneHz.toInt()} Hz"
                            } else {
                                "${report.minPhoneHz.toInt()}–${report.maxPhoneHz.toInt()} Hz"
                            },
                            subValue = "Panel refresh range",
                            modifier = Modifier.weight(1f)
                        )
                        MetricMiniTile(
                            label = "TEMPERATURE",
                            value = String.format(Locale.US, "%.1f° → %.1f°C", report.startTempC, report.peakTempC),
                            subValue = String.format(Locale.US, "Avg %.1f°C • %.1f W", report.avgTempC, report.avgWatts),
                            accent = if (report.peakTempC >= 42f) palette.accentCoral else palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScreenDrainMonitorCard(
    stats: ScreenDrainStats,
    uiClockElapsedMsFlow: StateFlow<Long>,
    showNotifSettingsHint: Boolean,
    onToggleChanged: (Boolean) -> Unit,
    onResetSession: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestIgnoreBatteryOpt: () -> Unit
) {
    val palette = LocalPulsePalette.current
    val nowElapsedMs by uiClockElapsedMsFlow.collectAsState()
    val liveOnMs = stats.liveScreenOnDurationMs(nowElapsedMs)
    val liveOffMs = stats.liveScreenOffDurationMs(nowElapsedMs)

    MinimalCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (stats.isEnabled) {
                        palette.accentEmerald.copy(alpha = 0.16f)
                    } else {
                        palette.surfaceElevated
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                            tint = if (stats.isEnabled) palette.accentEmerald else palette.textMuted,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Screen Time & Drain Monitor",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    Text(
                        text = if (stats.isEnabled) {
                            if (stats.isCurrentlyCharging) "Active • Charging (drain paused) • Ultra-low power"
                            else "Active • Zero-polling lock-screen safe (< 0.05% self-drain)"
                        } else {
                            "Off • Requires notification permission when turned on"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            LiquidToggleSwitch(
                checked = stats.isEnabled,
                onCheckedChange = onToggleChanged
            )
        }

        // 1-Tap Samsung Lock-Screen Unrestricted Battery Guard
        LiquidAnimatedVisibility(visible = stats.isEnabled && !stats.isIgnoringBatteryOptimizations) {
            Column {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.accentCyan.copy(alpha = 0.11f),
                    border = BorderStroke(1.dp, palette.accentCyan.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Tap Unrestricted so Samsung One UI never stops this monitor when you lock your phone.",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onRequestIgnoreBatteryOpt,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Unrestricted", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        LiquidAnimatedVisibility(visible = showNotifSettingsHint && !stats.isEnabled) {
            Column {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.accentAmber.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, palette.accentAmber.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Notification permission is required so Android keeps Screen-On & Off tracking alive.",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onOpenNotificationSettings,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Allow", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        LiquidAnimatedVisibility(visible = stats.isEnabled) {
            Column {
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(palette.surfaceElevated)
                            .padding(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (stats.isScreenCurrentlyOn) palette.accentEmerald else palette.textMuted)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "SCREEN ON",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textMuted
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = formatFullDuration(liveOnMs),
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                            color = palette.textPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = palette.borderSubtle)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = String.format(
                                Locale.US,
                                "-%.1f%% (%.0f mAh)",
                                stats.screenOnDrainPercent,
                                stats.screenOnDrainMah
                            ),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.accentCoral
                        )
                        Text(
                            text = String.format(Locale.US, "%.1f%% / hr", stats.screenOnDrainPerHourPct),
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(palette.surfaceElevated)
                            .padding(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (!stats.isScreenCurrentlyOn) palette.accentCyan else palette.textMuted)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "SCREEN OFF",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textMuted
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = formatFullDuration(liveOffMs),
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                            color = palette.textPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = palette.borderSubtle)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = String.format(
                                Locale.US,
                                "Drain Only: -%.1f%% (%.0f mAh)",
                                stats.screenOffDrainPercent,
                                stats.screenOffDrainMah
                            ),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.accentCyan
                        )
                        Text(
                            text = "Standby / Deep Sleep Total",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.textSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Surface(
                        shape = CircleShape,
                        color = palette.surfaceElevated,
                        border = BorderStroke(1.dp, palette.borderSubtle),
                        modifier = Modifier.liquidPress(onClick = onResetSession)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = "Reset Session",
                                tint = palette.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Reset Session",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeveloperSignatureFooter(snapshot: BatterySnapshot) {
    val palette = LocalPulsePalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = palette.surfaceCard,
            border = BorderStroke(1.dp, palette.borderSubtle)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(palette.accentEmerald)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Developed by Nahin-Zaman",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.textPrimary
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "${snapshot.rawModelCode.ifBlank { snapshot.deviceDisplayName }} • ${snapshot.technology} • Ultra-Low Power Engine",
            style = MaterialTheme.typography.labelMedium,
            color = palette.textMuted
        )
    }
}

private fun formatFullDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%dh %02dm %02ds", h, m, s)
    } else {
        String.format(Locale.US, "%dm %02ds", m, s)
    }
}

private fun formatEpochDate(epochSec: Long): String {
    return runCatching {
        val sdf = SimpleDateFormat("MMM dd, yyyy", Locale.US)
        sdf.format(Date(epochSec * 1000L))
    }.getOrDefault("—")
}

private fun openAppNotificationSettings(context: Context) {
    runCatching {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            val fallback = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
        }
    }
}

private fun openOverlayPermissionSettings(context: Context) {
    runCatching {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

private fun openManageWriteSettings(context: Context) {
    runCatching {
        val intent = Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

@SuppressLint("BatteryLife")
private fun requestUnrestrictedBatteryMode(context: Context) {
    runCatching {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }
}
