package com.nahinzaman.pulsebattery.fps

import android.app.ActivityManager
import android.content.Context
import com.nahinzaman.pulsebattery.data.RootAccessStatus
import com.nahinzaman.pulsebattery.data.ShizukuHardwareBridge
import com.nahinzaman.pulsebattery.data.ShizukuStatus
import java.io.File

data class SystemLoadSnapshot(
    val cpuUsagePercent: Float? = null,
    val gpuUsagePercent: Float? = null,
    val ramUsagePercent: Float? = null,
    val ramUsedGb: Float? = null,
    val ramTotalGb: Float? = null
)

class SystemLoadReader {

    private var prevCpuTotal: Long = 0L
    private var prevCpuIdle: Long = 0L

    fun read(
        context: Context,
        needCpu: Boolean,
        needGpu: Boolean,
        needRam: Boolean = false
    ): SystemLoadSnapshot {
        val cpu = if (needCpu) readCpuUsagePercent(context) else null
        val gpu = if (needGpu) readGpuUsagePercent(context) else null
        val ramInfo = if (needRam) readRamUsage(context) else null
        return SystemLoadSnapshot(
            cpuUsagePercent = cpu,
            gpuUsagePercent = gpu,
            ramUsagePercent = ramInfo?.first,
            ramUsedGb = ramInfo?.second,
            ramTotalGb = ramInfo?.third
        )
    }

    private fun readRamUsage(context: Context): Triple<Float, Float, Float>? {
        return runCatching {
            val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return null
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val total = memInfo.totalMem
            if (total <= 0L) return null
            val used = (total - memInfo.availMem).coerceAtLeast(0L)
            val pct = ((used.toDouble() / total.toDouble()) * 100.0).toFloat().coerceIn(0f, 100f)
            val bytesPerGb = 1024f * 1024f * 1024f
            Triple(pct, used / bytesPerGb, total / bytesPerGb)
        }.getOrNull()
    }

    private fun readCpuUsagePercent(context: Context): Float? {
        // 1. Direct /proc/stat delta (true kernel CPU busy %)
        runCatching {
            val f = File("/proc/stat")
            if (f.exists() && f.canRead()) {
                val firstLine = f.bufferedReader().use { it.readLine() }
                parseProcStatLine(firstLine)?.let { return it }
            }
        }

        // 2. Privileged /proc/stat delta if Shizuku/Root is already active (100% accurate per-jiffy usage)
        if (isPrivilegedReady(context)) {
            val line = ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(context, "head -n 1 /proc/stat")
                ?.lineSequence()?.firstOrNull()
            parseProcStatLine(line)?.let { return it }
        }

        // 3. World-readable per-core online cpufreq utilization fallback (skipping hotplugged-off cores)
        var coreCount = 0
        var utilSum = 0f
        for (core in 0..15) {
            val online = readLongFile("/sys/devices/system/cpu/cpu$core/online")
            if (online == 0L) continue
            val base = "/sys/devices/system/cpu/cpu$core/cpufreq"
            val cur = readLongFile("$base/scaling_cur_freq") ?: continue
            val max = readLongFile("$base/cpuinfo_max_freq") ?: continue
            val min = readLongFile("$base/cpuinfo_min_freq") ?: 0L
            if (max > min && cur >= min) {
                val pct = ((cur - min).toFloat() / (max - min).toFloat()) * 100f
                utilSum += pct.coerceIn(2f, 100f)
                coreCount++
            }
        }
        if (coreCount > 0) {
            return (utilSum / coreCount).coerceIn(1f, 100f)
        }
        return null
    }

    private fun parseProcStatLine(line: String?): Float? {
        if (line.isNullOrBlank() || !line.startsWith("cpu")) return null
        val parts = line.trim().split(Regex("""\s+""")).drop(1).mapNotNull { it.toLongOrNull() }
        if (parts.size < 4) return null
        val idle = parts[3] + (parts.getOrNull(4) ?: 0L)
        val total = parts.sum()
        if (prevCpuTotal <= 0L || total <= prevCpuTotal) {
            prevCpuTotal = total
            prevCpuIdle = idle
            return null
        }
        val totalDelta = total - prevCpuTotal
        val idleDelta = (idle - prevCpuIdle).coerceAtLeast(0L)
        prevCpuTotal = total
        prevCpuIdle = idle
        if (totalDelta <= 0L) return null
        return (((totalDelta - idleDelta).toFloat() / totalDelta.toFloat()) * 100f).coerceIn(0f, 100f)
    }

    private fun readGpuUsagePercent(context: Context): Float? {
        // 1. Direct Qualcomm Adreno gpu_busy_percentage
        readTextFile("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage")?.let { raw ->
            raw.replace("%", "").trim().toFloatOrNull()?.let { return it.coerceIn(0f, 100f) }
        }

        // 2. Direct Qualcomm Adreno gpubusy ("busy total")
        readTextFile("/sys/class/kgsl/kgsl-3d0/gpubusy")?.let { raw ->
            parseFractionPair(raw)?.let { return it }
        }

        // 3. ARM Mali / Exynos / MediaTek GED direct nodes
        val directScalarPaths = listOf(
            "/sys/kernel/gpu/gpu_busy",
            "/sys/class/misc/mali0/device/utilization",
            "/sys/module/ged/parameters/gpu_loading"
        )
        for (p in directScalarPaths) {
            readTextFile(p)?.replace("%", "")?.trim()?.toFloatOrNull()?.let {
                return it.coerceIn(0f, 100f)
            }
        }

        // 4. Direct GPU clock frequency utilization fallback (Adreno / Devfreq)
        val curFreq = readLongFile("/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq")
            ?: readLongFile("/sys/class/kgsl/kgsl-3d0/gpuclk")
        val maxFreq = readLongFile("/sys/class/kgsl/kgsl-3d0/devfreq/max_freq")
            ?: readLongFile("/sys/class/kgsl/kgsl-3d0/max_gpuclk")
        if (curFreq != null && maxFreq != null && maxFreq > 0L && curFreq > 0L) {
            return ((curFreq.toFloat() / maxFreq.toFloat()) * 100f).coerceIn(1f, 100f)
        }

        // 5. Privileged GPU sysfs probe via already-granted Shizuku/Root
        if (isPrivilegedReady(context)) {
            val cmd = "for p in " +
                "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage " +
                "/sys/class/kgsl/kgsl-3d0/gpubusy " +
                "/sys/kernel/gpu/gpu_busy " +
                "/sys/class/misc/mali0/device/utilization " +
                "/sys/module/ged/parameters/gpu_loading; do " +
                "if [ -r \"\$p\" ]; then echo \"\$p=\$(head -n 1 \"\$p\")\"; fi; done"
            val out = ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(context, cmd)
            if (!out.isNullOrBlank()) {
                for (line in out.lineSequence()) {
                    val value = line.substringAfter('=', "").trim()
                    if (line.contains("gpubusy", ignoreCase = true) && !line.contains("percentage")) {
                        parseFractionPair(value)?.let { return it }
                    } else {
                        value.replace("%", "").trim().toFloatOrNull()?.let {
                            return it.coerceIn(0f, 100f)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun parseFractionPair(raw: String): Float? {
        val parts = raw.trim().split(Regex("""\s+"""))
        if (parts.size >= 2) {
            val busy = parts[0].toDoubleOrNull() ?: return null
            val total = parts[1].toDoubleOrNull() ?: return null
            if (total > 0.0) {
                return ((busy / total) * 100.0).toFloat().coerceIn(0f, 100f)
            }
        }
        return null
    }

    private fun isPrivilegedReady(context: Context): Boolean {
        return ShizukuHardwareBridge.getStatus(context) == ShizukuStatus.READY ||
            ShizukuHardwareBridge.getRootStatus() == RootAccessStatus.GRANTED
    }

    private fun readTextFile(path: String): String? = runCatching {
        val f = File(path)
        if (f.exists() && f.canRead()) f.bufferedReader().use { it.readLine()?.trim() } else null
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun readLongFile(path: String): Long? = readTextFile(path)?.toLongOrNull()
}
