package com.nahinzaman.pulsebattery.shizuku

import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.annotation.Keep
import com.nahinzaman.pulsebattery.data.BmsDumpAndSysfsParser
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Privileged Shizuku UserService running inside Shizuku's ADB shell (uid=2000) or root (uid=0)
 * process on Android 15 / One UI 7, replacing deprecated private Shizuku.newProcess reflection.
 */
@Keep
class BmsShizukuUserService : IBmsShizukuService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun getUid(): Int = Process.myUid()

    override fun execCommand(command: String?, timeoutMs: Long): String? {
        if (command.isNullOrBlank()) return null
        val boundedMs = timeoutMs.coerceIn(300L, 8000L)
        return runCatching {
            val proc = ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            runCatching { proc.outputStream.close() }

            val out = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    proc.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        if (out.length < 400_000) {
                            out.appendLine(line)
                        }
                    }
                }
            }.apply { start() }

            val finished = proc.waitFor(boundedMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { proc.destroyForcibly() }
            }
            runCatching { readerThread.join(600L) }
            out.toString().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    override fun dumpService(serviceName: String?, args: Array<out String>?): String? {
        if (serviceName.isNullOrBlank()) return null
        val safeArgs = args?.toList()?.toTypedArray() ?: emptyArray()

        // 1. Fast zero-fork binder pipe dump directly from uid=2000 shell
        val binderDump = runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java)
                .invoke(null, serviceName) as? IBinder ?: return@runCatching null
            dumpBinderWithPipe(binder, safeArgs)
        }.getOrNull()

        if (!binderDump.isNullOrBlank() && !binderDump.contains("Permission Denial", ignoreCase = true)) {
            return binderDump
        }

        // 2. Fallback to /system/bin/dumpsys inside uid=2000 shell
        val joinedArgs = safeArgs.joinToString(" ")
        val cmd = if (joinedArgs.isBlank()) {
            "/system/bin/dumpsys $serviceName"
        } else {
            "/system/bin/dumpsys $serviceName $joinedArgs"
        }
        val shellDump = execCommand(cmd, 2000L)
        if (!shellDump.isNullOrBlank() && !shellDump.contains("Permission Denial", ignoreCase = true)) {
            return shellDump
        }
        return null
    }

    override fun queryAllBatterySources(targetPackage: String?): String {
        val sb = StringBuilder()
        sb.appendLine("__UID__=${Process.myUid()}")

        // 1. Grant BATTERY_STATS & DUMP to the host app package cleanly inside uid=2000 shell
        if (!targetPackage.isNullOrBlank()) {
            val grantOut = execCommand(
                "pm grant $targetPackage android.permission.BATTERY_STATS 2>&1; " +
                    "echo __BS_RC__=$?; " +
                    "cmd package grant $targetPackage android.permission.BATTERY_STATS 2>&1; " +
                    "pm grant $targetPackage android.permission.DUMP 2>&1; " +
                    "echo __DUMP_RC__=$?",
                2500L
            ).orEmpty()
            sb.appendLine("__PM_GRANT_BS__=${grantOut.replace('\n', ' ').trim().take(240)}")
        }

        // 2. Direct java.io.File reads across all sysfs & Samsung EFS paths (no shell forks)
        for ((key, path) in BmsDumpAndSysfsParser.SYSFS_QUERIES) {
            runCatching {
                val f = File(path)
                if (f.exists() && f.canRead()) {
                    val value = f.bufferedReader().use { it.readLine()?.trim() }
                    if (!value.isNullOrEmpty()) {
                        sb.appendLine("__KV__$key=$value")
                    }
                }
            }
        }

        sb.appendLine("__UEVENT_DUMP__")
        runCatching {
            val psDir = File("/sys/class/power_supply")
            psDir.listFiles()?.forEach { child ->
                val uevent = File(child, "uevent")
                if (uevent.exists() && uevent.canRead()) {
                    sb.appendLine("[ps:${child.name}]")
                    uevent.bufferedReader().useLines { lines ->
                        lines.take(80).forEach { sb.appendLine(it) }
                    }
                }
            }
        }

        // 3. Authoritative live dumpsys battery, sec_battery, batteryproperties
        sb.appendLine("__PRIMARY_DUMP__")
        dumpService("battery", emptyArray())?.let { sb.appendLine(it) }
        dumpService("sec_battery", emptyArray())?.let { sb.appendLine(it) }
        dumpService("batteryproperties", emptyArray())?.let { sb.appendLine(it) }

        // 4. Sticky ACTION_BATTERY_CHANGED broadcast inspection (captures android.os.extra.CYCLE_COUNT & OEM extras as shell)
        sb.appendLine("__STICKY_BCAST__")
        val stickyOut = execCommand("/system/bin/dumpsys activity broadcasts sticky", 2000L)
        if (!stickyOut.isNullOrBlank()) {
            var captureRemaining = 0
            stickyOut.lineSequence().forEach { line ->
                if (line.contains("ACTION_BATTERY_CHANGED", ignoreCase = true)) {
                    captureRemaining = 36
                    sb.appendLine(line)
                } else if (captureRemaining > 0) {
                    val trimmed = line.trim()
                    if (trimmed.startsWith("Sticky action ") || trimmed.startsWith("HISTORICAL") || trimmed.startsWith("Receiver")) {
                        captureRemaining = 0
                    } else {
                        sb.appendLine(line)
                        captureRemaining--
                    }
                }
            }
        }

        // 5. Fast bounded strict BMS log scan (no hanging dumpsys dropbox --print)
        sb.appendLine("__STRICT_LOGS__")
        val strictTokens = listOf(
            "mSavedBatteryUsage",
            "mSavedBatteryBsoh",
            "mSavedBatteryAsoc",
            "batt_discharge_level",
            "ManufactureDate",
            "FirstUseDate",
            "CYCLE_COUNT",
            "battery_cycle"
        )
        val logcatOut = execCommand("/system/bin/logcat -d -t 3000", 1600L)
        if (!logcatOut.isNullOrBlank()) {
            logcatOut.lineSequence()
                .filter { line -> strictTokens.any { tok -> line.contains(tok, ignoreCase = true) } }
                .take(40)
                .forEach { sb.appendLine(it) }
        }
        val sdhmsOut = execCommand("/system/bin/dumpsys sdhms", 1800L)
        if (!sdhmsOut.isNullOrBlank()) {
            sdhmsOut.lineSequence()
                .filter { line -> strictTokens.any { tok -> line.contains(tok, ignoreCase = true) } }
                .take(40)
                .forEach { sb.appendLine(it) }
        }

        // Also check Samsung *#9900# dumpstate logs if previously generated on sdcard
        listOf("/sdcard/log", "/storage/emulated/0/log").forEach { dirPath ->
            runCatching {
                File(dirPath).listFiles()
                    ?.filter { it.isFile && it.name.contains("dumpstate", ignoreCase = true) && it.canRead() }
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(2)
                    ?.forEach { file ->
                        file.bufferedReader().useLines { lines ->
                            lines.filter { line -> strictTokens.any { tok -> line.contains(tok, ignoreCase = true) } }
                                .take(25)
                                .forEach { sb.appendLine(it) }
                        }
                    }
            }
        }

        // 6. Fast SystemProperties for Manufacture / First Boot Date
        sb.appendLine("__RF_DATE__=${readSysProp("ril.rfcal_date")}")
        sb.appendLine("__RF_DATE2__=${readSysProp("ro.ril.rfcal_date")}")
        sb.appendLine("__RF_DATE3__=${readSysProp("persist.ril.rfcal_date")}")
        sb.appendLine("__FIRST_BOOT__=${readSysProp("persist.sys.first_boot_time")}")

        return sb.toString()
    }

    private fun readSysProp(key: String): String {
        val direct = runCatching {
            val spClass = Class.forName("android.os.SystemProperties")
            val getMethod = spClass.getMethod("get", String::class.java)
            (getMethod.invoke(null, key) as? String)?.trim().orEmpty()
        }.getOrDefault("")
        if (direct.isNotEmpty()) return direct
        return execCommand("getprop $key", 600L)?.trim().orEmpty()
    }

    private fun dumpBinderWithPipe(binder: IBinder, args: Array<String>): String? {
        val pipe = ParcelFileDescriptor.createPipe()
        val readPfd = pipe[0]
        val writePfd = pipe[1]
        val output = StringBuilder()

        val readerThread = Thread {
            runCatching {
                ParcelFileDescriptor.AutoCloseInputStream(readPfd).use { input ->
                    BufferedReader(InputStreamReader(input, Charsets.UTF_8)).forEachLine { line ->
                        if (output.length < 400_000) {
                            output.appendLine(line)
                        }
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

        runCatching { readerThread.join(1800L) }
        return output.toString().takeIf { it.isNotBlank() }
    }
}
