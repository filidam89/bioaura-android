package com.bioaura.art.engine

import com.bioaura.art.model.HarmonicScale
import com.bioaura.art.model.HarmonicSignature
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Lightweight, real-time 250 Hz Biometric DSP Engine for BioAura.
 * Extracts:
 *  - Filtered ECG (50 Hz Notch + 0.5-40 Hz Bandpass) + live ring buffer for visualizer
 *  - Adaptive Pan-Tompkins R-peak trigger (instant beat callback), BPM & HRV (RMSSD)
 *  - Thoracic Bioimpedance: slow DC baseline (unique body signature) + AC breathing wave (0.08-0.65 Hz) & RPM
 *  - IMU stillness index
 */
class BioDspEngine(private val fs: Float = 250.0f) {

    // 50 Hz IIR Notch
    private val nb0: Float
    private val nb1: Float
    private val nb2: Float
    private val na1: Float
    private val na2: Float
    private var nx1 = 0f; private var nx2 = 0f; private var ny1 = 0f; private var ny2 = 0f

    // 0.5 Hz HP + 38 Hz LP for ECG
    private val hpAlpha: Float
    private val lpAlpha: Float
    private var hpX1 = 0f; private var hpY1 = 0f
    private var lpY1 = 0f

    // Pan-Tompkins MWI
    private var prevEcg = 0f
    private val mwiSize = 28 // ~112 ms at 250 Hz
    private val mwiBuf = FloatArray(mwiSize)
    private var mwiIdx = 0
    private var mwiSum = 0f
    private var spki = 0.04f
    private var npki = 0.005f
    private var lastRPeakSample = -1000L
    private var sampleIndex = 0L

    // RR & HRV (RMSSD)
    private val rrHistory = FloatArray(24)
    private var rrCount = 0
    private var rrPos = 0

    // Bioimpedance Respiration & Baseline
    private var respBaseline = 0f
    private var respInitialized = false
    private var respLp = 0f
    private var respMinEnv = -500f
    private var respMaxEnv = 500f
    private var lastBreathSign = false
    private var lastBreathCrossSample = 0L
    private var breathRpmSmoothed = 12f

    // IMU Stillness
    private var motionEnergy = 0f

    // Public live metrics
    @Volatile var bpm: Float = 0f; private set
    @Volatile var hrvRmssdMs: Float = 48f; private set
    @Volatile var calmness: Float = 0.65f; private set
    @Volatile var breathWave: Float = 0.5f; private set
    @Volatile var breathRpm: Float = 12f; private set
    @Volatile var impedanceNorm: Float = 0.42f; private set
    @Volatile var stillness: Float = 0.92f; private set
    @Volatile var signature: HarmonicSignature = HarmonicScale.SIGNATURES[0]; private set

    // ECG Display Ring Buffer (last 250 samples = 1s visible trace)
    private val ecgDisplaySize = 250
    private val ecgDisplayRing = FloatArray(ecgDisplaySize)
    private var ecgDisplayHead = 0

    init {
        val w0 = (2.0 * PI * 50.0 / fs).toFloat()
        val alpha = (kotlin.math.sin(w0.toDouble()) / (2.0 * 25.0)).toFloat()
        val a0 = 1f + alpha
        nb0 = 1f / a0
        nb1 = (-2f * cos(w0)) / a0
        nb2 = 1f / a0
        na1 = (-2f * cos(w0)) / a0
        na2 = (1f - alpha) / a0

        val dt = 1f / fs
        val rcHp = 1f / (2f * PI.toFloat() * 0.5f)
        hpAlpha = rcHp / (rcHp + dt)
        val rcLp = 1f / (2f * PI.toFloat() * 38.0f)
        lpAlpha = dt / (rcLp + dt)
    }

    fun reset() {
        nx1 = 0f; nx2 = 0f; ny1 = 0f; ny2 = 0f
        hpX1 = 0f; hpY1 = 0f; lpY1 = 0f
        prevEcg = 0f; mwiBuf.fill(0f); mwiIdx = 0; mwiSum = 0f
        spki = 0.04f; npki = 0.005f
        lastRPeakSample = -1000L; sampleIndex = 0L
        rrCount = 0; rrPos = 0
        respInitialized = false; respLp = 0f
        respMinEnv = -500f; respMaxEnv = 500f
        ecgDisplayRing.fill(0f)
    }

    /**
     * Processes one 250 Hz ECG + Bioimpedance sample.
     * Returns true if a real R-peak (heartbeat) occurred on this sample.
     */
    fun processSample(ecgMv: Float, respRaw: Int): Boolean {
        sampleIndex++

        // 1. ECG Notch 50 Hz
        val notched = nb0 * ecgMv + nb1 * nx1 + nb2 * nx2 - na1 * ny1 - na2 * ny2
        nx2 = nx1; nx1 = ecgMv
        ny2 = ny1; ny1 = notched

        // 2. ECG Bandpass 0.5 - 38 Hz
        val hp = hpAlpha * (hpY1 + notched - hpX1)
        hpX1 = notched; hpY1 = hp
        val filteredEcg = lpY1 + lpAlpha * (hp - lpY1)
        lpY1 = filteredEcg

        synchronized(ecgDisplayRing) {
            ecgDisplayRing[ecgDisplayHead] = filteredEcg
            ecgDisplayHead = (ecgDisplayHead + 1) % ecgDisplaySize
        }

        // 3. Pan-Tompkins R-Peak Detection
        val diff = filteredEcg - prevEcg
        prevEcg = filteredEcg
        val sq = diff * diff

        mwiSum -= mwiBuf[mwiIdx]
        mwiBuf[mwiIdx] = sq
        mwiSum += sq
        mwiIdx = (mwiIdx + 1) % mwiSize
        val mwi = mwiSum / mwiSize

        val threshold = npki + 0.28f * (spki - npki)
        val samplesSinceLast = sampleIndex - lastRPeakSample
        val refractorySamples = (0.28f * fs).toLong() // 280 ms

        var beatDetected = false
        if (mwi > threshold && mwi > 0.0012f && samplesSinceLast > refractorySamples) {
            spki = 0.15f * mwi + 0.85f * spki
            val rrMs = (samplesSinceLast * 1000f) / fs
            lastRPeakSample = sampleIndex
            if (rrMs in 330f..1750f) {
                beatDetected = true
                recordRrInterval(rrMs)
            }
        } else {
            npki = 0.05f * mwi + 0.95f * npki
            // Prevent stuck high threshold
            if (samplesSinceLast > (2.0f * fs).toLong()) {
                spki *= 0.999f
            }
        }

        // 4. Bioimpedance Respiration & Unique Body Signature
        val rFloat = respRaw.toFloat()
        if (!respInitialized) {
            respBaseline = rFloat
            respLp = 0f
            respInitialized = true
        } else {
            // Very slow baseline tracker (~12s time constant)
            respBaseline += (rFloat - respBaseline) * 0.00035f
            val ac = rFloat - respBaseline
            // Smooth respiration wave (~0.5 Hz LP)
            respLp += (ac - respLp) * 0.015f

            // Adaptive envelope for normalized 0..1 breathWave
            if (respLp > respMaxEnv) respMaxEnv = respLp else respMaxEnv += (respLp - respMaxEnv) * 0.0006f
            if (respLp < respMinEnv) respMinEnv = respLp else respMinEnv += (respLp - respMinEnv) * 0.0006f
            val span = (respMaxEnv - respMinEnv).coerceAtLeast(120f)
            breathWave = ((respLp - respMinEnv) / span).coerceIn(0f, 1f)

            // Zero-crossing breath rate estimator
            val isPositive = respLp > 0f
            if (isPositive && !lastBreathSign) {
                val periodSec = (sampleIndex - lastBreathCrossSample) / fs
                lastBreathCrossSample = sampleIndex
                if (periodSec in 2.0f..12.0f) {
                    val instantRpm = 60f / periodSec
                    breathRpmSmoothed = breathRpmSmoothed * 0.8f + instantRpm * 0.2f
                    breathRpm = breathRpmSmoothed
                }
            }
            lastBreathSign = isPositive

            // Map body bioimpedance baseline deterministically to 0..1 musical signature
            // Using fractional hash of the slow DC magnitude so every body gets a distinct, stable key
            val sigRaw = (abs(respBaseline) / 180000f) % 1.0f
            impedanceNorm = impedanceNorm * 0.998f + sigRaw * 0.002f
            signature = HarmonicScale.fromNormalized(impedanceNorm)
        }

        return beatDetected
    }

    private fun recordRrInterval(rrMs: Float) {
        val instBpm = 60000f / rrMs
        bpm = if (bpm <= 1f) instBpm else (bpm * 0.75f + instBpm * 0.25f)

        rrHistory[rrPos] = rrMs
        rrPos = (rrPos + 1) % rrHistory.size
        if (rrCount < rrHistory.size) rrCount++

        if (rrCount >= 4) {
            var sumSqDiff = 0f
            var diffs = 0
            for (i in 1 until rrCount) {
                val idxPrev = (rrPos - rrCount + i - 1 + rrHistory.size) % rrHistory.size
                val idxCurr = (rrPos - rrCount + i + rrHistory.size) % rrHistory.size
                val d = rrHistory[idxCurr] - rrHistory[idxPrev]
                if (abs(d) < 250f) { // reject artifact jumps
                    sumSqDiff += d * d
                    diffs++
                }
            }
            if (diffs >= 2) {
                val rmssd = sqrt(sumSqDiff / diffs)
                hrvRmssdMs = hrvRmssdMs * 0.8f + rmssd * 0.2f
                // 15 ms -> tense (0.15), 85+ ms -> deep calm (1.0)
                calmness = ((hrvRmssdMs - 12f) / 73f).coerceIn(0.1f, 1.0f)
            }
        }
    }

    fun processImu(ax: Float, ay: Float, az: Float) {
        val mag = sqrt(ax * ax + ay * ay + az * az)
        val dev = abs(mag - 1.0f)
        motionEnergy = motionEnergy * 0.9f + dev * 0.1f
        stillness = (1.0f - (motionEnergy * 3.5f)).coerceIn(0.05f, 1.0f)
    }

    fun copyEcgTrace(out: FloatArray) {
        synchronized(ecgDisplayRing) {
            val n = minOf(out.size, ecgDisplaySize)
            for (i in 0 until n) {
                val idx = (ecgDisplayHead + i) % ecgDisplaySize
                out[i] = ecgDisplayRing[idx]
            }
        }
    }
}
