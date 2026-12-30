package com.nahinzaman.pulsebattery.data

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.nahinzaman.pulsebattery.BuildConfig
import com.nahinzaman.pulsebattery.shizuku.BmsShizukuUserService
import com.nahinzaman.pulsebattery.shizuku.IBmsShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object ShizukuHardwareBridge {

    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    // Official Android 14+ BatteryManager privileged property IDs
    const val PROP_CHARGE_COUNTER = 1
    const val PROP_MANUFACTURING_DATE = 7
    const val PROP_FIRST_USAGE_DATE = 8
    const val PROP_CHARGING_POLICY = 9
    const val PROP_STATE_OF_HEALTH = 10

    @Volatile
    private var cachedUserService: IBmsShizukuService? = null

    @Volatile
    private var cachedRootStatus: RootAccessStatus? = null

    private val bindLock = Any()

    private fun hasSuBinary(): Boolean {
        return listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su"
        ).any { runCatching { File(it).exists() }.getOrDefault(false) }
    }

    fun getRootStatus(): RootAccessStatus {
        cachedRootStatus?.let { return it }
        return if (hasSuBinary()) RootAccessStatus.AVAILABLE else RootAccessStatus.NOT_DETECTED
    }

    fun requestRootAccess(packageName: String): Boolean {
        if (!hasSuBinary()) {
            cachedRootStatus = RootAccessStatus.NOT_DETECTED
            return false
        }
        val cmd = "id; pm grant $packageName android.permission.BATTERY_STATS 2>/dev/null; pm grant $packageName android.permission.DUMP 2>/dev/null"
        val out = executePrivilegedCommandIfAvailableForRootOnly(cmd)
        val granted = out?.contains("uid=0", ignoreCase = true) == true
        cachedRootStatus = if (granted) RootAccessStatus.GRANTED else RootAccessStatus.DENIED
        return granted
    }

    @Volatile
    private var binderListenerRegistered = false

    private fun ensureBinderListeners() {
        if (binderListenerRegistered) return
        synchronized(bindLock) {
            if (binderListenerRegistered) return
            runCatching {
                Shizuku.addBinderDeadListener {
                    cachedUserService = null
                }
                binderListenerRegistered = true
            }
        }
    }

    fun getStatus(context: Context): ShizukuStatus {
        ensureBinderListeners()
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (binderAlive) {
            if (runCatching { Shizuku.isPreV11() }.getOrDefault(false)) {
                return ShizukuStatus.NOT_RUNNING
            }
            val granted = runCatching {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            return if (granted) ShizukuStatus.READY else ShizukuStatus.PERMISSION_REQUIRED
        }

        val installed = runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) != null
        }.getOrDefault(false)
        return if (installed) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
    }

    private fun getOrBindUserService(timeoutMs: Long = 2600L): IBmsShizukuService? {
        ensureBinderListeners()
        cachedUserService?.let { existing ->
            if (runCatching { existing.asBinder().pingBinder() }.getOrDefault(false)) {
                return existing
            }
            cachedUserService = null
        }

        synchronized(bindLock) {
            cachedUserService?.let { existing ->
                if (runCatching { existing.asBinder().pingBinder() }.getOrDefault(false)) {
                    return existing
                }
                cachedUserService = null
            }

            if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return null
            if (runCatching { Shizuku.isPreV11() }.getOrDefault(false)) return null
            if (runCatching { Shizuku.checkSelfPermission() }.getOrDefault(-1) != PackageManager.PERMISSION_GRANTED) {
                return null
            }

            val latch = CountDownLatch(1)
            var connectedService: IBmsShizukuService? = null

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    val stub = service?.let { IBmsShizukuService.Stub.asInterface(it) }
                    connectedService = stub
                    cachedUserService = stub
                    latch.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    cachedUserService = null
                }
            }

            val args = Shizuku.UserServiceArgs(
                ComponentName(BuildConfig.APPLICATION_ID, BmsShizukuUserService::class.java.name)
            )
                .daemon(false)
                .processNameSuffix("bms_shizuku")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE)

            val initiated = runCatching {
                Shizuku.bindUserService(args, conn)
                true
            }.getOrDefault(false)

            if (!initiated) return null
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
            return connectedService ?: cachedUserService
        }
    }

    private inline fun <T> withUserService(block: (IBmsShizukuService) -> T?): T? {
        val first = getOrBindUserService() ?: return null
        val firstAttempt = runCatching { block(first) }
        if (firstAttempt.isSuccess) return firstAttempt.getOrNull()

        // Retry once cleanly if the remote UserService process restarted
        cachedUserService = null
        val second = getOrBindUserService() ?: return null
        return runCatching { block(second) }.getOrNull()
    }

    /**
     * Queries ALL hardware BMS sources through an official Shizuku 13.1.5 AIDL UserService running
     * under ADB shell (uid=2000) / root (uid=0): grants BATTERY_STATS + DUMP, parses live sysfs/EFS,
     * `dumpsys battery` / `sec_battery`, sticky `ACTION_BATTERY_CHANGED`, bounded strict logs, RF Cal dates,
     * and `IBatteryPropertiesRegistrar`.
     */
    fun queryPrivilegedBms(context: Context, defaultRatedMah: Int): ParsedBmsMetrics {
        if (getStatus(context) != ShizukuStatus.READY) return ParsedBmsMetrics()

        var userServiceRaw: String? = null
        var userServiceUid: Int? = null

        val userServiceMetrics = withUserService { svc ->
            userServiceUid = runCatching { svc.uid }.getOrNull()
            userServiceRaw = svc.queryAllBatterySources(context.packageName)
            userServiceRaw?.let { parseUserServiceBundle(it, defaultRatedMah, userServiceUid) }
        }

        // Legacy fallback if UserService could not bind on an older Shizuku daemon
        val shellMetrics = userServiceMetrics ?: queryLegacyShellFallback(context.packageName, defaultRatedMah)

        val halMetrics = queryBatteryPropertiesRegistrar(defaultRatedMah)
        val bmCycleMetrics = queryBatteryManagerCycleProperties(context)

        val binderDumpMetrics = if (shellMetrics.cycleCount == null || shellMetrics.healthPercent == null) {
            val bDump = dumpServiceViaShizuku("battery")
            if (!bDump.isNullOrBlank()) {
                BmsDumpAndSysfsParser.parseDumpLines(bDump.lineSequence(), defaultRatedMah)
            } else ParsedBmsMetrics()
        } else ParsedBmsMetrics()

        val m1 = BmsDumpAndSysfsParser.mergeMetrics(shellMetrics, halMetrics)
        val m2 = BmsDumpAndSysfsParser.mergeMetrics(m1, bmCycleMetrics)
        val merged = BmsDumpAndSysfsParser.mergeMetrics(m2, binderDumpMetrics)

        val uidNote = userServiceUid?.let { "Shizuku UserService (UID $it)" }
            ?: "Shizuku Binder Bridge"
        val grantNote = if (userServiceRaw?.contains("__BS_RC__=0") == true) {
            "BATTERY_STATS granted"
        } else {
            "PM grant checked"
        }
        val extraNote = merged.diagnosticNote
        val fullNote = buildString {
            append(uidNote)
            append(" • ")
            append(grantNote)
            if (extraNote.isNotBlank() && extraNote != "STICKY_EXPLICIT_ZERO") {
                append(" • ")
                append(extraNote)
            }
        }
        return merged.copy(
            shizukuUid = userServiceUid ?: merged.shizukuUid,
            diagnosticNote = if (extraNote == "STICKY_EXPLICIT_ZERO" && merged.cycleCount == null) {
                "STICKY_EXPLICIT_ZERO"
            } else {
                fullNote
            }
        )
    }

    private fun parseUserServiceBundle(
        rawOut: String,
        defaultRatedMah: Int,
        uid: Int?
    ): ParsedBmsMetrics {
        val ueventIdx = rawOut.indexOf("__UEVENT_DUMP__")
        val primaryIdx = rawOut.indexOf("__PRIMARY_DUMP__")
        val stickyIdx = rawOut.indexOf("__STICKY_BCAST__")
        val strictIdx = rawOut.indexOf("__STRICT_LOGS__")
        val rfIdx = rawOut.indexOf("__RF_DATE__=")

        fun sliceBetween(startMarkerIdx: Int, vararg nextCandidates: Int): String {
            if (startMarkerIdx < 0) return ""
            val end = nextCandidates.filter { it > startMarkerIdx }.minOrNull() ?: rawOut.length
            return rawOut.substring(startMarkerIdx, end)
        }

        val kvPart = if (ueventIdx >= 0) rawOut.substring(0, ueventIdx) else rawOut
        val ueventPart = sliceBetween(ueventIdx, primaryIdx, stickyIdx, strictIdx, rfIdx)
        val primaryPart = sliceBetween(primaryIdx, stickyIdx, strictIdx, rfIdx)
        val stickyPart = sliceBetween(stickyIdx, strictIdx, rfIdx)
        val strictPart = sliceBetween(strictIdx, rfIdx)

        val sysfsParsed = parseBatchScriptOutput(kvPart, defaultRatedMah)
        val ueventParsed = if (ueventPart.isNotBlank()) {
            BmsDumpAndSysfsParser.parseDumpLines(ueventPart.lineSequence(), defaultRatedMah)
        } else ParsedBmsMetrics()
        val primaryParsed = if (primaryPart.isNotBlank()) {
            BmsDumpAndSysfsParser.parseDumpLines(primaryPart.lineSequence(), defaultRatedMah)
        } else ParsedBmsMetrics()
        val stickyParsed = if (stickyPart.isNotBlank()) {
            BmsDumpAndSysfsParser.parseStickyBatteryBroadcast(stickyPart.lineSequence(), defaultRatedMah)
        } else ParsedBmsMetrics()
        val strictParsed = if (strictPart.isNotBlank()) {
            BmsDumpAndSysfsParser.parseSamsungStrictBmsLines(strictPart.lineSequence(), defaultRatedMah)
        } else ParsedBmsMetrics()

        val rfCalSec = extractTaggedPropDate(rawOut, "__RF_DATE__=")
            ?: extractTaggedPropDate(rawOut, "__RF_DATE2__=")
            ?: extractTaggedPropDate(rawOut, "__RF_DATE3__=")
        val firstBootSec = extractTaggedPropDate(rawOut, "__FIRST_BOOT__=")

        val propDates = ParsedBmsMetrics(
            manufacturingDateEpochSec = rfCalSec,
            firstUsageDateEpochSec = firstBootSec,
            manufacturingDateSource = if (rfCalSec != null) "Samsung RF Calibration" else "",
            firstUsageDateSource = if (firstBootSec != null) "System First Boot" else "",
            shizukuUid = uid
        )

        // Priority: Authoritative dumpsys battery -> Sticky Broadcast -> Strict BMS logs -> Direct Sysfs -> Uevent -> Prop dates
        val step1 = BmsDumpAndSysfsParser.mergeMetrics(primaryParsed, stickyParsed)
        val step2 = BmsDumpAndSysfsParser.mergeMetrics(step1, strictParsed)
        val step3 = BmsDumpAndSysfsParser.mergeMetrics(step2, sysfsParsed)
        val step4 = BmsDumpAndSysfsParser.mergeMetrics(step3, ueventParsed)
        return BmsDumpAndSysfsParser.mergeMetrics(step4, propDates)
    }

    private fun queryLegacyShellFallback(packageName: String, defaultRatedMah: Int): ParsedBmsMetrics {
        runShizukuShellCommand(
            "pm grant $packageName android.permission.BATTERY_STATS; pm grant $packageName android.permission.DUMP",
            timeoutMs = 1500L
        )
        val script = buildString {
            append(buildSysfsBatchScript())
            append("; echo '__PRIMARY_DUMP__'; ")
            append("/system/bin/dumpsys battery; ")
            append("/system/bin/dumpsys sec_battery; ")
            append("echo '__STRICT_LOGS__'; ")
            append("/system/bin/logcat -d -t 2500 | grep -iE 'mSavedBatteryUsage|mSavedBatteryBsoh|mSavedBatteryAsoc|batt_discharge_level' | tail -n 25; ")
            append("echo '__RF_DATE__='; getprop ril.rfcal_date; ")
            append("echo '__FIRST_BOOT__='; getprop persist.sys.first_boot_time; ")
            append("cat /sys/class/power_supply/*/uevent")
        }
        val rawOut = runShizukuShellCommand(script, timeoutMs = 3500L) ?: return ParsedBmsMetrics()
        val primaryIdx = rawOut.indexOf("__PRIMARY_DUMP__")
        val strictIdx = rawOut.indexOf("__STRICT_LOGS__")

        val sysfsPart = if (primaryIdx >= 0) rawOut.substring(0, primaryIdx) else rawOut
        val primaryPart = when {
            primaryIdx >= 0 && strictIdx > primaryIdx -> rawOut.substring(primaryIdx, strictIdx)
            primaryIdx >= 0 -> rawOut.substring(primaryIdx)
            else -> ""
        }
        val strictPart = if (strictIdx >= 0) rawOut.substring(strictIdx) else ""

        val sysfsParsed = parseBatchScriptOutput(sysfsPart, defaultRatedMah)
        val primaryParsed = if (primaryPart.isNotBlank()) {
            BmsDumpAndSysfsParser.parseDumpLines(primaryPart.lineSequence(), defaultRatedMah)
        } else ParsedBmsMetrics()
        val strictParsed = if (strictPart.isNotBlank()) {
            BmsDumpAndSysfsParser.parseSamsungStrictBmsLines(strictPart.lineSequence(), defaultRatedMah)
        } else ParsedBmsMetrics()

        val rfCalSec = extractTaggedPropDate(rawOut, "__RF_DATE__=")
        val firstBootSec = extractTaggedPropDate(rawOut, "__FIRST_BOOT__=")
        val propDates = ParsedBmsMetrics(
            manufacturingDateEpochSec = rfCalSec,
            firstUsageDateEpochSec = firstBootSec,
            manufacturingDateSource = if (rfCalSec != null) "Samsung RF Calibration" else "",
            firstUsageDateSource = if (firstBootSec != null) "System First Boot" else ""
        )

        val step1 = BmsDumpAndSysfsParser.mergeMetrics(primaryParsed, strictParsed)
        val step2 = BmsDumpAndSysfsParser.mergeMetrics(step1, sysfsParsed)
        return BmsDumpAndSysfsParser.mergeMetrics(step2, propDates)
    }

    private fun extractTaggedPropDate(output: String, prefix: String): Long? {
        val lines = output.lines()
        for (i in lines.indices) {
            val line = lines[i].trim()
            if (line.startsWith(prefix)) {
                val inlineVal = line.removePrefix(prefix).trim()
                val token = inlineVal.ifEmpty { lines.getOrNull(i + 1)?.trim().orEmpty() }
                BmsDumpAndSysfsParser.parseFlexibleDateToEpochSec(token)?.let { return it }
            }
        }
        return null
    }

    private fun queryBatteryManagerCycleProperties(context: Context): ParsedBmsMetrics {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return ParsedBmsMetrics()
        var foundCycle: Float? = null
        runCatching {
            // ONLY inspect explicit BATTERY_PROPERTY_*CYCLE* constants — never USAGE fields!
            for (field in BatteryManager::class.java.fields) {
                val name = field.name
                if (name.startsWith("BATTERY_PROPERTY_") && name.contains("CYCLE", ignoreCase = true)) {
                    val propId = field.getInt(null)
                    val value = runCatching { bm.getIntProperty(propId) }.getOrNull()?.toFloat()
                    if (BmsDumpAndSysfsParser.isValidCycleValue(value)) {
                        foundCycle = value
                        break
                    }
                }
            }
        }
        return if (foundCycle != null) {
            ParsedBmsMetrics(cycleCount = foundCycle, sourceDetail = "BatteryManager Cycle Property")
        } else ParsedBmsMetrics()
    }

    private fun queryBatteryPropertiesRegistrar(defaultRatedMah: Int): ParsedBmsMetrics {
        return runCatching {
            val rawBinder = SystemServiceHelper.getSystemService("batteryproperties") ?: return ParsedBmsMetrics()
            val wrappedBinder: IBinder = ShizukuBinderWrapper(rawBinder)

            val stubClass = Class.forName("android.os.IBatteryPropertiesRegistrar\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            val registrar = asInterface.invoke(null, wrappedBinder) ?: return ParsedBmsMetrics()

            val propClass = Class.forName("android.os.BatteryProperty")
            val getLongMethod = propClass.getMethod("getLong")
            val getPropertyMethod = registrar.javaClass.getMethod("getProperty", Int::class.javaPrimitiveType, propClass)

            fun readProp(id: Int): Long? {
                return runCatching {
                    val propInstance = propClass.getDeclaredConstructor().newInstance()
                    val status = getPropertyMethod.invoke(registrar, id, propInstance) as? Int ?: -1
                    if (status == 0) {
                        val v = getLongMethod.invoke(propInstance) as? Long
                        if (v != null && v != Long.MIN_VALUE && v != Int.MIN_VALUE.toLong()) v else null
                    } else null
                }.getOrNull()
            }

            // Read ONLY exact AOSP property IDs (7, 8, 9, 10)
            val soh = readProp(PROP_STATE_OF_HEALTH)?.let { raw ->
                when {
                    raw in 1L..110L -> roundHealthPercent(raw.toDouble())
                    raw in 150L..1100L -> roundHealthPercent(raw / 10.0)
                    raw in 1500L..11000L -> roundHealthPercent(raw / 100.0)
                    else -> null
                }
            }
            val mfgDate = readProp(PROP_MANUFACTURING_DATE)?.takeIf { it in 1_500_000_000L..2_200_000_000L }
            val firstUse = readProp(PROP_FIRST_USAGE_DATE)?.takeIf { it in 1_500_000_000L..2_200_000_000L }
            val policy = readProp(PROP_CHARGING_POLICY)?.takeIf { it in 0L..10L }?.toInt()

            ParsedBmsMetrics(
                healthPercent = soh,
                designCapacityMah = defaultRatedMah,
                manufacturingDateEpochSec = mfgDate,
                firstUsageDateEpochSec = firstUse,
                manufacturingDateSource = if (mfgDate != null) "Android HAL Battery Chip" else "",
                firstUsageDateSource = if (firstUse != null) "Android HAL Activation" else "",
                chargingPolicy = policy,
                sourceDetail = if (soh != null) "Android HAL IBatteryPropertiesRegistrar" else ""
            )
        }.getOrDefault(ParsedBmsMetrics())
    }

    private fun dumpServiceViaShizuku(serviceName: String, args: Array<String> = emptyArray()): String? {
        return runCatching {
            val rawBinder = SystemServiceHelper.getSystemService(serviceName) ?: return null
            dumpBinderWithPipe(ShizukuBinderWrapper(rawBinder), args)
        }.getOrNull()
    }

    fun dumpSystemServiceWithArgs(context: Context, serviceName: String, args: Array<String>): String? {
        if (getStatus(context) == ShizukuStatus.READY) {
            withUserService { it.dumpService(serviceName, args) }
                ?.takeIf { it.isNotBlank() && !it.contains("Permission Denial", ignoreCase = true) }
                ?.let { return it }

            dumpServiceViaShizuku(serviceName, args)
                ?.takeIf { it.isNotBlank() && !it.contains("Permission Denial", ignoreCase = true) }
                ?.let { return it }

            val joinedArgs = args.joinToString(" ")
            val shellOut = runShizukuShellCommand("/system/bin/dumpsys $serviceName $joinedArgs", timeoutMs = 2000L)
            if (!shellOut.isNullOrBlank() && !shellOut.contains("Permission Denial", ignoreCase = true)) {
                return shellOut
            }
        }
        if (cachedRootStatus == RootAccessStatus.GRANTED) {
            val joinedArgs = args.joinToString(" ")
            executePrivilegedCommandIfAvailableForRootOnly("/system/bin/dumpsys $serviceName $joinedArgs")
                ?.takeIf { !it.contains("Permission Denial", ignoreCase = true) }
                ?.let { return it }
        }
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java)
                .invoke(null, serviceName) as? IBinder ?: return null
            val out = dumpBinderWithPipe(binder, args)
            if (out != null && !out.contains("Permission Denial", ignoreCase = true)) out else null
        }.getOrNull()
    }

    /**
     * Fast live per-plug USB-PD / PPS / QC / AFC / Oplus VOOC query for the currently connected adapter.
     * Runs via Shizuku UserService (or granted Root) and never reuses stale charger hints across plug events.
     */
    fun queryLiveChargerProtocol(context: Context): String? {
        val cmd = "for p in " +
            "/sys/class/power_supply/usb/usb_type " +
            "/sys/class/power_supply/usb/real_type " +
            "/sys/class/power_supply/usb/type " +
            "/sys/class/power_supply/usb/pd_active " +
            "/sys/class/power_supply/battery/online " +
            "/sys/class/power_supply/battery/hv_charger_status " +
            "/sys/class/power_supply/battery/charge_type " +
            "/sys/class/power_supply/battery/direct_charging_status " +
            "/sys/class/power_supply/battery/batt_misc_event " +
            "/sys/class/power_supply/battery/pd_max_charge_power " +
            "/sys/class/power_supply/battery/max_charge_power " +
            "/sys/class/power_supply/usb/power_max " +
            "/sys/class/power_supply/usb/voltage_max " +
            "/sys/class/power_supply/usb/current_max " +
            "/sys/class/power_supply/usb/input_current_limit " +
            "/sys/class/power_supply/sec-direct-charger/voltage_max " +
            "/sys/class/power_supply/sec-direct-charger/current_max " +
            "/sys/class/power_supply/sec-direct-charger/online " +
            "/sys/class/power_supply/sec-direct-charger/status " +
            "/sys/class/power_supply/wireless/voltage_max " +
            "/sys/class/power_supply/wireless/current_max " +
            "/sys/class/typec/port0/power_operation_mode " +
            "/sys/class/typec/port0/usb_power_delivery_revision " +
            "/sys/class/typec/port0-partner/supports_usb_power_delivery " +
            "/sys/class/typec/port0-partner/usb_power_delivery_revision " +
            "/sys/class/typec/port0-partner/identity/id_header " +
            "/sys/class/typec/port0-partner/identity/product " +
            "/sys/class/sec/ccic/usbpd_ids " +
            "/sys/class/sec/ccic/usbpd_type " +
            "/sys/class/sec/ccic/pd_list " +
            "/sys/class/typec/port0/data_role " +
            "/sys/class/oplus_chg/usb/voocchg_ing " +
            "/sys/class/oplus_chg/usb/fastchg_type " +
            "/sys/class/oplus_chg/usb/usb_type; do " +
            "if [ -r \"\$p\" ]; then echo \"\$p=\$(head -n 1 \"\$p\")\"; fi; " +
            "done; " +
            "for d in /sys/class/typec/port0-partner/usb_power_delivery/source-capabilities/* /sys/class/usb_power_delivery/*/source-capabilities/*; do " +
            "if [ -d \"\$d\" ]; then echo \"PDO_CAP=\$(basename \"\$d\")\"; fi; " +
            "done"
        if (getStatus(context) == ShizukuStatus.READY) {
            withUserService { it.execCommand(cmd, 1200L) }
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        if (cachedRootStatus == RootAccessStatus.GRANTED) {
            return executePrivilegedCommandIfAvailableForRootOnly(cmd)
        }
        return null
    }

    fun executePrivilegedCommandIfAvailable(context: Context, command: String): String? {
        if (getStatus(context) == ShizukuStatus.READY) {
            withUserService { it.execCommand(command, 3500L) }?.let { return it }
            runShizukuShellCommand(command)?.let { return it }
        }
        if (cachedRootStatus != RootAccessStatus.GRANTED || !hasSuBinary()) return null
        return executePrivilegedCommandIfAvailableForRootOnly(command)
    }

    fun dumpBatteryServiceDirectIfPermitted(defaultRatedMah: Int): ParsedBmsMetrics {
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getMethod("getService", String::class.java)
            val binder = getService.invoke(null, "battery") as? IBinder ?: return ParsedBmsMetrics()
            val text = dumpBinderWithPipe(binder, emptyArray()) ?: return ParsedBmsMetrics()
            if (text.contains("Permission Denial", ignoreCase = true)) {
                ParsedBmsMetrics()
            } else {
                BmsDumpAndSysfsParser.parseDumpLines(text.lineSequence(), defaultRatedMah)
            }
        }.getOrDefault(ParsedBmsMetrics())
    }

    private fun dumpBinderWithPipe(binder: IBinder, args: Array<String> = emptyArray()): String? {
        val pipe = ParcelFileDescriptor.createPipe()
        val readPfd = pipe[0]
        val writePfd = pipe[1]
        val output = StringBuilder()

        val readerThread = Thread {
            runCatching {
                ParcelFileDescriptor.AutoCloseInputStream(readPfd).use { input ->
                    BufferedReader(InputStreamReader(input, Charsets.UTF_8)).forEachLine { line ->
                        output.appendLine(line)
                    }
                }
            }
        }.apply { start() }

        runCatching {
            writePfd.use { w ->
                binder.dump(w.fileDescriptor, args)
            }
        }.onFailure {
            runCatching { writePfd.close() }
        }

        runCatching { readerThread.join(2000L) }
        return output.toString().takeIf { it.isNotBlank() }
    }

    fun queryViaRootIfAvailable(defaultRatedMah: Int, packageName: String = ""): ParsedBmsMetrics {
        if (cachedRootStatus != RootAccessStatus.GRANTED || !hasSuBinary()) return ParsedBmsMetrics()

        val grantPrefix = if (packageName.isNotBlank()) {
            "pm grant $packageName android.permission.BATTERY_STATS 2>/dev/null; pm grant $packageName android.permission.DUMP 2>/dev/null; "
        } else ""
        val script = buildString {
            append(grantPrefix)
            append(buildSysfsBatchScript())
            append("; echo '__PRIMARY_DUMP__'; /system/bin/dumpsys battery; /system/bin/dumpsys sec_battery; ")
            append("echo '__RF_DATE__='; getprop ril.rfcal_date; ")
            append("echo '__RF_DATE2__='; getprop ro.vendor.oplus.manufacture_date; ")
            append("echo '__RF_DATE3__='; getprop persist.vendor.oplus.battery.mfg_date; ")
            append("echo '__FIRST_BOOT__='; getprop persist.sys.first_boot_time; ")
            append("cat /sys/class/power_supply/*/uevent")
        }
        val text = executePrivilegedCommandIfAvailableForRootOnly(script) ?: return ParsedBmsMetrics()
        val sysfsParsed = parseBatchScriptOutput(text, defaultRatedMah)
        val dumpParsed = BmsDumpAndSysfsParser.parseDumpLines(text.lineSequence(), defaultRatedMah)

        val rfCalSec = extractTaggedPropDate(text, "__RF_DATE__=")
            ?: extractTaggedPropDate(text, "__RF_DATE2__=")
            ?: extractTaggedPropDate(text, "__RF_DATE3__=")
        val firstBootSec = extractTaggedPropDate(text, "__FIRST_BOOT__=")
        val propDates = ParsedBmsMetrics(
            manufacturingDateEpochSec = rfCalSec,
            firstUsageDateEpochSec = firstBootSec,
            manufacturingDateSource = if (rfCalSec != null) "Hardware Manufacture (Root)" else "",
            firstUsageDateSource = if (firstBootSec != null) "System First Boot (Root)" else ""
        )

        val step1 = BmsDumpAndSysfsParser.mergeMetrics(dumpParsed, sysfsParsed)
        val merged = BmsDumpAndSysfsParser.mergeMetrics(step1, propDates)
        return merged.copy(diagnosticNote = "Root (UID 0) • Direct Hardware BMS")
    }

    private fun executePrivilegedCommandIfAvailableForRootOnly(script: String): String? {
        return runCatching {
            val proc = ProcessBuilder("su", "-c", "exec 2>/dev/null; $script").redirectErrorStream(true).start()
            runCatching { proc.outputStream.close() }
            val out = StringBuilder()
            val t = Thread {
                runCatching { proc.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }
            }.apply { start() }
            proc.waitFor(3500L, TimeUnit.MILLISECONDS)
            runCatching { t.join(1000L) }
            out.toString().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun buildSysfsBatchScript(): String {
        return BmsDumpAndSysfsParser.SYSFS_QUERIES.joinToString("; ") { (key, path) ->
            "if [ -r \"$path\" ]; then echo \"__KV__$key=\$(cat \"$path\" | head -n 1)\"; fi"
        }
    }

    private fun parseBatchScriptOutput(output: String, defaultRatedMah: Int): ParsedBmsMetrics {
        val map = mutableMapOf<String, String>()
        output.lineSequence().forEach { line ->
            if (line.startsWith("__KV__")) {
                val payload = line.removePrefix("__KV__")
                val idx = payload.indexOf('=')
                if (idx > 0) {
                    val k = payload.substring(0, idx).trim()
                    val v = payload.substring(idx + 1).trim()
                    if (v.isNotEmpty()) map[k] = v
                }
            }
        }
        return BmsDumpAndSysfsParser.parseKeyValueSysfsMap(map, defaultRatedMah)
    }

    private fun runShizukuShellCommand(command: String, timeoutMs: Long = 3500L): String? {
        return runCatching {
            val newProcessMethod = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            newProcessMethod.isAccessible = true
            val process = newProcessMethod.invoke(
                null,
                arrayOf("sh", "-c", "exec 2>/dev/null; $command"),
                null,
                null
            ) as Process

            runCatching { process.outputStream.close() }

            val output = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    process.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        output.appendLine(line)
                    }
                }
            }.apply { start() }

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
            }
            runCatching { readerThread.join(1000L) }
            output.toString().takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
