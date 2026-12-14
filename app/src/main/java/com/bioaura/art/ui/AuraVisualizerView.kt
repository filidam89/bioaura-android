package com.bioaura.art.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import com.bioaura.art.model.BioTelemetry
import com.bioaura.art.model.SoundAtmosphere
import com.bioaura.art.model.VisitorTrace
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 60 FPS Organic Gallery Visualizer (v1.1.0):
 * - Smooth multi-layered breathing nebula & delicate concentric harmonic rings
 * - Real-time heartbeat ripple expansion synced with verified R-peaks
 * - Orbiting luminous visitor trace nodes ("La Traccia")
 * - Clean live ECG ribbon positioned safely above the bottom controls card
 */
class AuraVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var telemetry = BioTelemetry()
    private var traces: List<VisitorTrace> = emptyList()
    private var atmosphere = SoundAtmosphere.CATHEDRAL
    private var ecgSamples = FloatArray(300)
    var showMiniEcg: Boolean = true
    var isAudioActive: Boolean = false
    var bottomReservedPx: Float = 0f

    private var lastHandledBeatMs = 0L
    private data class Ripple(var radius: Float, var alpha: Float)
    private val ripples = mutableListOf<Ripple>()

    private val bgPaint = Paint().apply { color = Color.parseColor("#07090F") }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
    }
    private val filamentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
    }
    private val traceTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }
    private val ecgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#8838BDF8")
    }
    private val wavePath = Path()
    private val ecgPath = Path()

    fun updateState(
        t: BioTelemetry,
        tr: List<VisitorTrace>,
        atm: SoundAtmosphere,
        audioOn: Boolean,
        ecgBuffer: FloatArray?
    ) {
        telemetry = t
        traces = tr
        atmosphere = atm
        isAudioActive = audioOn
        if (t.lastBeatTimestampMs > lastHandledBeatMs) {
            lastHandledBeatMs = t.lastBeatTimestampMs
            ripples.add(Ripple(radius = 32f, alpha = 0.78f))
            if (ripples.size > 10) ripples.removeAt(0)
        }
        if (ecgBuffer != null && ecgBuffer.size == ecgSamples.size) {
            System.arraycopy(ecgBuffer, 0, ecgSamples, 0, ecgSamples.size)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Center aura cleanly inside the visible area above the bottom panel
        val usableH = (h - bottomReservedPx).coerceAtLeast(h * 0.45f)
        val cx = w * 0.5f
        val cy = usableH * 0.52f
        val minDim = min(w, usableH)
        val nowMs = System.currentTimeMillis()
        val tSec = (nowMs % 1_000_000L) / 1000f

        val (coreColor, outerColor) = when (atmosphere) {
            SoundAtmosphere.CATHEDRAL -> Pair(Color.parseColor("#E69F52"), Color.parseColor("#6366F1"))
            SoundAtmosphere.ABYSS     -> Pair(Color.parseColor("#38BDF8"), Color.parseColor("#1D4ED8"))
            SoundAtmosphere.CRYSTAL   -> Pair(Color.parseColor("#A5F3FC"), Color.parseColor("#818CF8"))
            SoundAtmosphere.CHOIR     -> Pair(Color.parseColor("#F59E0B"), Color.parseColor("#C084FC"))
        }

        // 1. Orbiting Visitor Traces ("La Traccia")
        val enabledTraces = traces.filter { it.enabled }
        enabledTraces.forEachIndexed { idx, tr ->
            val dir = if (idx % 2 == 0) 1f else -1f
            val angle = tSec * 0.14f * dir + idx * ((2f * PI.toFloat()) / enabledTraces.size.coerceAtLeast(1))
            val orbitR = minDim * (0.34f + (idx % 2) * 0.06f)
            val tx = cx + cos(angle.toDouble()).toFloat() * orbitR
            val ty = cy + sin(angle.toDouble()).toFloat() * orbitR * 0.78f
            val str = tr.currentStrength(nowMs)
            val nodeR = 26f + str * 24f

            glowPaint.shader = RadialGradient(
                tx, ty, nodeR,
                intArrayOf(
                    Color.argb((130 * str).toInt(), Color.red(outerColor), Color.green(outerColor), Color.blue(outerColor)),
                    Color.TRANSPARENT
                ),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(tx, ty, nodeR, glowPaint)
            traceTextPaint.alpha = (195 * str).toInt().coerceIn(80, 230)
            canvas.drawText(tr.noteName, tx, ty + 9f, traceTextPaint)
        }

        // 2. Smooth Breathing Central Nebula
        val breath = telemetry.breathWave.coerceIn(0f, 1f)
        val activeScale = if (telemetry.isConnected || telemetry.isDemoMode || isAudioActive) 1.0f else 0.72f
        val baseR = minDim * (0.17f + breath * 0.11f) * activeScale

        glowPaint.shader = RadialGradient(
            cx, cy, baseR * 2.15f,
            intArrayOf(
                Color.argb(if (isAudioActive) 165 else 90, Color.red(coreColor), Color.green(coreColor), Color.blue(coreColor)),
                Color.argb(if (isAudioActive) 80 else 35, Color.red(outerColor), Color.green(outerColor), Color.blue(outerColor)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, baseR * 2.15f, glowPaint)
        glowPaint.shader = null

        // 3. Three Organic Layered Harmonic Rings (subtle, fluid, never jagged)
        val amp = (0.025f + (1f - telemetry.calmness) * 0.045f) * minDim
        for (layer in 0..2) {
            val layerR = baseR * (0.78f + layer * 0.22f)
            val phaseShift = layer * 1.35f
            val speed = (0.65f + layer * 0.22f) * (if (layer % 2 == 0) 1f else -1f)
            wavePath.reset()
            val steps = 128
            for (i in 0..steps) {
                val a = (i.toFloat() / steps) * (2f * PI.toFloat())
                // Smooth low-frequency harmonic blend (2 + 3 lobes -> fluid silk look)
                val w1 = sin((a * 2f + tSec * speed + phaseShift).toDouble()).toFloat() * 0.6f
                val w2 = sin((a * 3f - tSec * speed * 0.7f + phaseShift).toDouble()).toFloat() * 0.4f
                val r = layerR + (w1 + w2) * amp * (1f - layer * 0.2f)
                val x = cx + cos(a.toDouble()).toFloat() * r
                val y = cy + sin(a.toDouble()).toFloat() * r
                if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
            }
            wavePath.close()
            if (layer == 0) {
                filamentPaint.color = coreColor
                filamentPaint.alpha = if (isAudioActive) 205 else 95
                canvas.drawPath(wavePath, filamentPaint)
            } else {
                ringPaint.color = outerColor
                ringPaint.alpha = (if (isAudioActive) 130 else 55) - layer * 28
                canvas.drawPath(wavePath, ringPaint)
            }
        }

        // 4. Heartbeat Ripples
        val iter = ripples.iterator()
        while (iter.hasNext()) {
            val rp = iter.next()
            rp.radius += minDim * 0.009f
            rp.alpha -= 0.014f
            if (rp.alpha <= 0.01f) {
                iter.remove()
            } else {
                ripplePaint.color = coreColor
                ripplePaint.alpha = (rp.alpha * 200).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, rp.radius, ripplePaint)
            }
        }

        // 5. Crisp Live ECG Ribbon safely above bottom controls card
        if (showMiniEcg && telemetry.isConnected) {
            ecgPath.reset()
            val ecgBaseY = usableH - 42f
            val ecgScaleY = 28f
            val padX = w * 0.08f
            val traceW = w - padX * 2f
            val stepX = traceW / (ecgSamples.size - 1).coerceAtLeast(1)
            for (i in ecgSamples.indices) {
                val x = padX + i * stepX
                val y = (ecgBaseY - ecgSamples[i] * ecgScaleY).coerceIn(usableH - 96f, usableH - 8f)
                if (i == 0) ecgPath.moveTo(x, y) else ecgPath.lineTo(x, y)
            }
            canvas.drawPath(ecgPath, ecgPaint)
        }

        postInvalidateOnAnimation()
    }
}
