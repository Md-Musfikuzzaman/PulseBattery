package com.nahinzaman.pulsebattery.fps

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.Display
import com.nahinzaman.pulsebattery.data.ShizukuHardwareBridge

data class LiveFpsReading(
    val gameFps: Float,
    val phoneFps: Float,
    val isTrueSurfaceFlingerLayer: Boolean
)

// Dual-Engine Game FPS & Phone FPS Reader:
// 1. Privileged SurfaceFlinger --timestats -dump -clear (plus --latency fallback) reading true
//    C++ averageFPS of PUBG / Genshin / OpenGL / Vulkan game layers independent of panel Hz.
// 2. Live Choreographer frame-delivery cadence + VRR Display.getRefreshRate() sensor.
class TrueGameFpsReader(private val context: Context) {

    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val ownPackage = context.packageName

    @Volatile
    private var choreographerRunning = false

    @Volatile
    private var choreoFrameCount = 0

    @Volatile
    private var choreoFirstFrameNs = 0L

    @Volatile
    private var choreoLastFrameNs = 0L

    private var lastChoreoResetNanos = SystemClock.elapsedRealtimeNanos()
    private var latestChoreoFps = 60f
    private var lastSampleNanos = SystemClock.elapsedRealtimeNanos()
    private var surfaceFlingerEnabled = false
    private var lastActiveGameLayerName: String? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!choreographerRunning) return
            if (choreoFirstFrameNs == 0L) choreoFirstFrameNs = frameTimeNanos
            choreoLastFrameNs = frameTimeNanos
            choreoFrameCount++
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun start() {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        lastChoreoResetNanos = nowNs
        lastSampleNanos = nowNs
        choreoFrameCount = 0
        choreoFirstFrameNs = 0L
        choreoLastFrameNs = 0L
        choreographerRunning = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    fun enableSurfaceFlingerIfPrivileged() {
        val out = ShizukuHardwareBridge.dumpSystemServiceWithArgs(
            context,
            "SurfaceFlinger",
            arrayOf("--timestats", "-clear", "-enable")
        ) ?: ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(
            context,
            "dumpsys SurfaceFlinger --timestats -clear -enable 2>/dev/null"
        )
        surfaceFlingerEnabled = !out.isNullOrBlank()
    }

    fun stop() {
        choreographerRunning = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        if (surfaceFlingerEnabled) {
            runCatching {
                ShizukuHardwareBridge.dumpSystemServiceWithArgs(
                    context,
                    "SurfaceFlinger",
                    arrayOf("--timestats", "-disable")
                )
            }
            surfaceFlingerEnabled = false
        }
    }

    fun sampleNextSecond(targetGamePackage: String?): LiveFpsReading {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val windowSec = ((nowNs - lastSampleNanos).coerceAtLeast(250_000_000L)) / 1_000_000_000f
        lastSampleNanos = nowNs

        val panelHz = runCatching {
            @Suppress("DEPRECATION")
            val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            display?.refreshRate ?: 60f
        }.getOrDefault(60f).coerceIn(10f, 240f)

        val choreoElapsedSec = ((nowNs - lastChoreoResetNanos).coerceAtLeast(250_000_000L)) / 1_000_000_000f
        val framesSnap = choreoFrameCount
        val firstNs = choreoFirstFrameNs
        val lastNs = choreoLastFrameNs
        choreoFrameCount = 0
        choreoFirstFrameNs = 0L
        choreoLastFrameNs = 0L
        lastChoreoResetNanos = nowNs
        if (framesSnap >= 2 && lastNs > firstNs) {
            val exactSpanSec = (lastNs - firstNs) / 1_000_000_000f
            val exactFps = ((framesSnap - 1) / exactSpanSec).coerceIn(1f, panelHz + 1f)
            // Snap within 0.6 FPS of integer VRR panel Hz to eliminate nanosecond phase jitter
            latestChoreoFps = if (kotlin.math.abs(exactFps - panelHz) <= 0.6f) panelHz else exactFps
        } else if (framesSnap > 0) {
            latestChoreoFps = (framesSnap / choreoElapsedSec).coerceIn(1f, panelHz)
        }

        val phoneFps = latestChoreoFps.coerceIn(1f, panelHz)

        // 1. Primary: SurfaceFlinger --timestats C++ hardware compositor layer averageFPS
        val sfDump = ShizukuHardwareBridge.dumpSystemServiceWithArgs(
            context,
            "SurfaceFlinger",
            arrayOf("--timestats", "-dump", "-clear")
        ) ?: ShizukuHardwareBridge.executePrivilegedCommandIfAvailable(
            context,
            "dumpsys SurfaceFlinger --timestats -dump -clear 2>/dev/null"
        )

        if (!sfDump.isNullOrBlank()) {
            surfaceFlingerEnabled = true
            val parsedLayer = parseSurfaceFlingerTimeStats(sfDump, targetGamePackage, windowSec, panelHz)
            if (parsedLayer != null && parsedLayer.averageFps > 0.5f) {
                lastActiveGameLayerName = parsedLayer.layerName
                return LiveFpsReading(
                    gameFps = parsedLayer.averageFps,
                    phoneFps = panelHz,
                    isTrueSurfaceFlingerLayer = true
                )
            }
        }

        // 2. Secondary: SurfaceFlinger --latency <layerName> exact frame present timestamps
        val candidateLayer = lastActiveGameLayerName
        if (!candidateLayer.isNullOrBlank()) {
            val latencyOut = ShizukuHardwareBridge.dumpSystemServiceWithArgs(
                context,
                "SurfaceFlinger",
                arrayOf("--latency", candidateLayer)
            )
            val latencyFps = parseSurfaceFlingerLatency(latencyOut, panelHz)
            if (latencyFps != null && latencyFps > 1f) {
                return LiveFpsReading(
                    gameFps = latencyFps,
                    phoneFps = panelHz,
                    isTrueSurfaceFlingerLayer = true
                )
            }
        }

        // 3. Fallback: dynamic Choreographer cadence clamped to VRR panel rate
        return LiveFpsReading(
            gameFps = phoneFps,
            phoneFps = panelHz,
            isTrueSurfaceFlingerLayer = false
        )
    }

    private data class LayerStat(
        val layerName: String,
        val totalFrames: Int,
        val averageFps: Float
    )

    private fun parseSurfaceFlingerTimeStats(
        dump: String,
        targetPkg: String?,
        windowSec: Float,
        maxPanelHz: Float
    ): LayerStat? {
        val ignoredTokens = listOf(
            ownPackage,
            "StatusBar",
            "NavigationBar",
            "ImageWallpaper",
            "Wallpaper",
            "ScreenDecorOverlay",
            "EdgeLighting",
            "EdgePanel",
            "CocktailBar",
            "gametools",
            "PopupWindow",
            "Toast",
            "Letterbox",
            "ScreenShot",
            "InputMethod",
            "NotificationShade",
            "PointerLocation"
        )

        val layers = ArrayList<LayerStat>()
        var curName: String? = null
        var curFrames = 0
        var curAvgFps = 0f

        fun commitCurrent() {
            val n = curName
            if (!n.isNullOrBlank() && curFrames > 0) {
                val ignored = ignoredTokens.any { n.contains(it, ignoreCase = true) }
                if (!ignored) {
                    val rateFromFrames = curFrames / windowSec.coerceAtLeast(0.4f)
                    // Cross-check SurfaceFlinger averageFPS against actual presented frame count per second
                    // so brief frame stalls/micro-freezes are accurately reflected instead of masked
                    val effectiveFps = when {
                        curFrames >= 8 && curAvgFps in 1f..(maxPanelHz + 5f) -> {
                            if (kotlin.math.abs(curAvgFps - rateFromFrames) <= 5f) {
                                curAvgFps
                            } else {
                                (curAvgFps * 0.65f) + (rateFromFrames * 0.35f)
                            }
                        }
                        curAvgFps in 1f..(maxPanelHz + 5f) -> minOf(curAvgFps, rateFromFrames * 1.08f)
                        else -> rateFromFrames
                    }.coerceIn(1f, maxPanelHz)
                    layers.add(LayerStat(n, curFrames, effectiveFps))
                }
            }
            curName = null
            curFrames = 0
            curAvgFps = 0f
        }

        dump.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            when {
                line.startsWith("layerName") -> {
                    commitCurrent()
                    curName = line.substringAfter('=', "").trim()
                }
                line.startsWith("totalFrames") && curName != null -> {
                    curFrames = line.substringAfter('=', "").trim().toIntOrNull() ?: 0
                }
                line.startsWith("averageFPS") && curName != null -> {
                    curAvgFps = line.substringAfter('=', "").trim().toFloatOrNull() ?: 0f
                }
            }
        }
        commitCurrent()

        if (layers.isEmpty()) return null

        if (!targetPkg.isNullOrBlank()) {
            val matching = layers.filter { it.layerName.contains(targetPkg, ignoreCase = true) }
            if (matching.isNotEmpty()) {
                return matching.maxWithOrNull(
                    compareBy<LayerStat> { it.layerName.contains("SurfaceView", ignoreCase = true) }
                        .thenBy { it.totalFrames }
                )
            }
        }

        return layers.maxWithOrNull(
            compareBy<LayerStat> {
                it.layerName.contains("SurfaceView", ignoreCase = true) && it.totalFrames >= 8
            }.thenBy { it.totalFrames }
        )
    }

    private fun parseSurfaceFlingerLatency(dump: String?, maxPanelHz: Float): Float? {
        if (dump.isNullOrBlank()) return null
        val presentNsList = ArrayList<Long>(64)
        dump.lineSequence().drop(1).forEach { line ->
            val parts = line.trim().split(Regex("""\s+"""))
            if (parts.size >= 3) {
                val presentNs = parts[2].toLongOrNull()
                if (presentNs != null && presentNs > 0L && presentNs != Long.MAX_VALUE) {
                    presentNsList.add(presentNs)
                }
            }
        }
        if (presentNsList.size < 4) return null
        val latestNs = presentNsList.last()
        val windowStartNs = latestNs - 1_000_000_000L
        val recent = presentNsList.filter { it >= windowStartNs }
        if (recent.size < 2) return null
        val spanSec = ((recent.last() - recent.first()).coerceAtLeast(100_000_000L)) / 1_000_000_000f
        return ((recent.size - 1) / spanSec).coerceIn(1f, maxPanelHz)
    }
}
