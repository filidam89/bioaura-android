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
 * 60 FPS Generative Gallery Visualizer driven by live biometrics:
 * - Concentric breathing aura synced with thoracic bioimpedance wave
 * - Expanding heartbeat ripples synced with every real R-peak
 * - Harmonic copper-gold filament ring sculpted by impedance & HRV calmness
 * - Orbiting glowing nodes representing "La Traccia" (previous visitors)
 * - Optional subtle live ECG trace at the bottom edge
 */
class AuraVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var telemetry = BioTelemetry()
    private var traces: List<VisitorTrace> = emptyList()
    private var atmosphere = SoundAtmosphere.CATHEDRAL
    private var ecgSamples = FloatArray(250)
    var showMiniEcg: Boolean = true
    var isAudioActive: Boolean = false

    private var lastHandledBeatMs = 0L
    private data class Ripple(var radius: Float, var alpha: Float)
    private val ripples = mutableListOf<Ripple>()

    private val bgPaint = Paint().apply { color = Color.parseColor("#07090F") }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val filamentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f
        color = Color.parseColor("#E69F52")
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
    }
    private val traceTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }
    private val ecgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
        color = Color.parseColor("#5538BDF8")
    }
    private val filamentPath = Path()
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
            ripples.add(Ripple(radius = 36f, alpha = 0.85f))
            if (ripples.size > 12) ripples.removeAt(0)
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

        val cx = w * 0.5f
        val cy = h * 0.48f
        val minDim = min(w, h)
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
            val angle = tSec * 0.18f * dir + idx * ((2f * PI.toFloat()) / enabledTraces.size.coerceAtLeast(1))
            val orbitR = minDim * (0.31f + (idx % 3) * 0.055f)
            val tx = cx + cos(angle.toDouble()).toFloat() * orbitR
            val ty = cy + sin(angle.toDouble()).toFloat() * orbitR * 0.72f
            val str = tr.currentStrength(nowMs)
            val nodeR = 32f + str * 28f

            glowPaint.shader = RadialGradient(
                tx, ty, nodeR,
                intArrayOf(
                    Color.argb((125 * str).toInt(), Color.red(outerColor), Color.green(outerColor), Color.blue(outerColor)),
                    Color.TRANSPARENT
                ),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(tx, ty, nodeR, glowPaint)
            traceTextPaint.alpha = (180 * str).toInt().coerceIn(70, 220)
            canvas.drawText(tr.noteName, tx, ty + 9f, traceTextPaint)
        }

        // 2. Breathing Central Aura
        val breath = telemetry.breathWave.coerceIn(0f, 1f)
        val activeScale = if (telemetry.isConnected || telemetry.isDemoMode || isAudioActive) 1.0f else 0.65f
        val baseR = minDim * (0.14f + breath * 0.13f) * activeScale

        glowPaint.shader = RadialGradient(
            cx, cy, baseR * 1.9f,
            intArrayOf(
                Color.argb(if (isAudioActive) 155 else 85, Color.red(coreColor), Color.green(coreColor), Color.blue(coreColor)),
                Color.argb(if (isAudioActive) 75 else 35, Color.red(outerColor), Color.green(outerColor), Color.blue(outerColor)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, baseR * 1.9f, glowPaint)
        glowPaint.shader = null

        // Outer breathing ring
        ringPaint.color = outerColor
        ringPaint.alpha = if (isAudioActive) 160 else 75
        canvas.drawCircle(cx, cy, baseR, ringPaint)

        // 3. Harmonic Copper/Gold Filament Ring (Impedance + HRV)
        val petals = 5 + (telemetry.impedanceNorm * 7f).toInt()
        val tensionAmp = (1.15f - telemetry.calmness) * (minDim * 0.048f) + 6f
        filamentPath.reset()
        val steps = 120
        for (i in 0..steps) {
            val a = (i.toFloat() / steps) * (2f * PI.toFloat())
            val wobble = sin((a * petals + tSec * 1.6f).toDouble()).toFloat() * tensionAmp
            val r = baseR * 0.82f + wobble
            val x = cx + cos(a.toDouble()).toFloat() * r
            val y = cy + sin(a.toDouble()).toFloat() * r
            if (i == 0) filamentPath.moveTo(x, y) else filamentPath.lineTo(x, y)
        }
        filamentPath.close()
        filamentPaint.color = coreColor
        filamentPaint.alpha = if (isAudioActive) 210 else 100
        canvas.drawPath(filamentPath, filamentPaint)

        // 4. Heartbeat Ripples
        val iter = ripples.iterator()
        while (iter.hasNext()) {
            val rp = iter.next()
            rp.radius += minDim * 0.0095f
            rp.alpha -= 0.015f
            if (rp.alpha <= 0.01f) {
                iter.remove()
            } else {
                ripplePaint.color = coreColor
                ripplePaint.alpha = (rp.alpha * 220).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, rp.radius, ripplePaint)
            }
        }

        // 5. Subtle Live ECG Trace at bottom (when connected & enabled)
        if (showMiniEcg && telemetry.isConnected) {
            ecgPath.reset()
            val ecgBaseY = h - 42f
            val ecgScaleY = 26f
            val stepX = w / (ecgSamples.size - 1).coerceAtLeast(1)
            for (i in ecgSamples.indices) {
                val x = i * stepX
                val y = (ecgBaseY - ecgSamples[i] * ecgScaleY).coerceIn(h - 96f, h - 8f)
                if (i == 0) ecgPath.moveTo(x, y) else ecgPath.lineTo(x, y)
            }
            canvas.drawPath(ecgPath, ecgPaint)
        }

        postInvalidateOnAnimation()
    }
}
