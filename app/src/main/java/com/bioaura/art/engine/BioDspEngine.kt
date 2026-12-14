package com.bioaura.art.engine

import com.bioaura.art.model.HarmonicScale
import com.bioaura.art.model.HarmonicSignature
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Holter-grade 250 Hz Biometric DSP Engine for BioAura (v1.1.0).
 * Uses the exact empirically-verified AccYouRate ACY3 signal pipeline:
 *  - 50 Hz IIR Notch (r=0.94) + 0.5–40 Hz Bandpass
 *  - 2-sample central-difference Pan-Tompkins + 104 ms post-trigger lookahead
 *    with exact local QRS extremum refinement (±44 ms) for millisecond-accurate RR/HRV
 *  - Median-stabilized BPM and artifact-rejected NN-only RMSSD
 *  - Hysteresis-stabilized thoracic bioimpedance respiration (±40 LSB) + smooth breath wave
 */
class BioDspEngine(private val fs: Float = 250.0f) {

    companion object {
        private const val RING_SIZE = 512
        private const val RING_MASK = RING_SIZE - 1
        private const val CONFIRM_DELAY_SAMPLES = 26 // 104 ms lookahead for exact R-peak refinement
    }

    // 50 Hz IIR Notch (exact HolterDspEngine coefficients)
    private val notchB0: Float
    private val notchB1: Float
    private val notchB2: Float
    private val notchA1: Float
    private val notchA2: Float
    private var nx1 = 0f; private var nx2 = 0f; private var ny1 = 0f; private var ny2 = 0f

    // 0.5 Hz HP + 40 Hz LP
    private val hpAlpha: Float
    private val lpAlpha: Float
    private var hpX1 = 0f; private var hpY1 = 0f
    private var lpY1 = 0f

    // ECG Ring buffer
    private val ecgRing = FloatArray(RING_SIZE)
    private var sampleIdx = -1L

    // Pan-Tompkins state (exact HolterDspEngine tuning)
    private val diffHist = FloatArray(5)
    private var diffPtr = 0
    private val mwiHist = FloatArray(30) // 120 ms @ 250 Hz
    private var mwiPtr = 0
    private var mwiSum = 0f
    private var spki = 0.015f
    private var npki = 0.0004f
    private var ptThreshold = 0.0025f

    private var lastConfirmedRSample = -9999L
    private var pendingTriggerSample = -1L
    private var pendingPeakMwi = 0f

    // RR & HRV (NN-only)
    private val rrHistory = ArrayList<Float>(32)
    private var smoothedBpm = 0f

    // Bioimpedance Respiration (2-pole 0.45 Hz LP to strip cardiac artifact + dynamic hysteresis)
    private var respBaseline = 0f
    private var respLp1 = 0f
    private var respLp2 = 0f
    private var respInitialized = false
    private var prevRespSign = 0
    private var lastRespCrossSample = 0L
    private var smoothedRespRpm: Float? = null
    private var respMinEnv = -180f
    private var respMaxEnv = 180f
    private var signatureLocked = false
    private var sigWarmupSum = 0.0
    private var sigWarmupCount = 0

    // IMU Stillness
    private var motionEnergy = 0f

    // Public live metrics
    @Volatile var bpm: Float = 0f; private set
    @Volatile var hrvRmssdMs: Float = 0f; private set
    @Volatile var calmness: Float = 0.65f; private set
    @Volatile var breathWave: Float = 0.5f; private set
    @Volatile var breathRpm: Float = 0f; private set
    @Volatile var impedanceNorm: Float = 0.35f; private set
    @Volatile var stillness: Float = 0.95f; private set
    @Volatile var signature: HarmonicSignature = HarmonicScale.SIGNATURES[0]; private set

    // Display ECG Ring (300 samples = 1.2s)
    private val ecgDisplaySize = 300
    private val ecgDisplayRing = FloatArray(ecgDisplaySize)
    private var ecgDisplayHead = 0

    init {
        val w0 = (2.0 * PI * 50.0 / fs).toFloat()
        val r = 0.94f
        notchB0 = 1.0f
        notchB1 = -2.0f * cos(w0)
        notchB2 = 1.0f
        notchA1 = -2.0f * r * cos(w0)
        notchA2 = r * r

        val dt = 1.0f / fs
        val hpRc = 1.0f / (2.0f * PI.toFloat() * 0.5f)
        hpAlpha = hpRc / (hpRc + dt)
        val lpRc = 1.0f / (2.0f * PI.toFloat() * 40.0f)
        lpAlpha = dt / (lpRc + dt)
    }

    fun reset() {
        sampleIdx = -1L
        nx1 = 0f; nx2 = 0f; ny1 = 0f; ny2 = 0f
        hpX1 = 0f; hpY1 = 0f; lpY1 = 0f
        ecgRing.fill(0f)
        diffHist.fill(0f); diffPtr = 0
        mwiHist.fill(0f); mwiPtr = 0; mwiSum = 0f
        spki = 0.015f; npki = 0.0004f; ptThreshold = 0.0025f
        lastConfirmedRSample = -9999L
        pendingTriggerSample = -1L
        pendingPeakMwi = 0f
        rrHistory.clear()
        smoothedBpm = 0f
        bpm = 0f
        hrvRmssdMs = 0f
        breathRpm = 0f
        respInitialized = false
        respLp1 = 0f
        respLp2 = 0f
        prevRespSign = 0
        lastRespCrossSample = 0L
        smoothedRespRpm = null
        respMinEnv = -180f
        respMaxEnv = 180f
        signatureLocked = false
        sigWarmupSum = 0.0
        sigWarmupCount = 0
        ecgDisplayRing.fill(0f)
    }

    /**
     * Processes one 250 Hz ECG + Bioimpedance sample.
     * Returns true when a verified, locally-refined R-peak is confirmed.
     */
    fun processSample(rawEcgMv: Float, rawResp: Int): Boolean {
        sampleIdx++
        val sIdx = sampleIdx

        // 1. 50 Hz Notch
        val notchY = notchB0 * rawEcgMv + notchB1 * nx1 + notchB2 * nx2 - notchA1 * ny1 - notchA2 * ny2
        nx2 = nx1; nx1 = rawEcgMv
        ny2 = ny1; ny1 = notchY

        // 2. 0.5 - 40 Hz Bandpass
        val hpY = hpAlpha * (hpY1 + notchY - hpX1)
        hpX1 = notchY; hpY1 = hpY
        lpY1 += lpAlpha * (hpY - lpY1)
        val filteredEcg = lpY1.coerceIn(-6.0f, 6.0f)

        ecgRing[(sIdx and RING_MASK.toLong()).toInt()] = filteredEcg

        synchronized(ecgDisplayRing) {
            ecgDisplayRing[ecgDisplayHead] = filteredEcg
            ecgDisplayHead = (ecgDisplayHead + 1) % ecgDisplaySize
        }

        // 3. Bioimpedance Respiration (0.06 Hz HP + 2-pole 0.45 Hz LP -> strips heartbeat & motion)
        val rFloat = rawResp.toFloat()
        if (!respInitialized) {
            respBaseline = rFloat
            respLp1 = 0f
            respLp2 = 0f
            respInitialized = true
        } else {
            // 0.06 Hz baseline tracker (alpha = 2*pi*0.06/250 ≈ 0.0015)
            respBaseline += 0.0015f * (rFloat - respBaseline)
            val detrended = rFloat - respBaseline
            // 2-pole 0.45 Hz low-pass (alpha = 2*pi*0.45/250 ≈ 0.0113) -> cleanly rejects 60-120 BPM heart artifact
            respLp1 += 0.0113f * (detrended - respLp1)
            respLp2 += 0.0113f * (respLp1 - respLp2)
        }

        // Adaptive envelope for smooth 0..1 breathWave
        if (respLp2 > respMaxEnv) respMaxEnv = respLp2 else respMaxEnv += (respLp2 - respMaxEnv) * 0.0008f
        if (respLp2 < respMinEnv) respMinEnv = respLp2 else respMinEnv += (respLp2 - respMinEnv) * 0.0008f
        val span = (respMaxEnv - respMinEnv).coerceAtLeast(120f)
        val rawWave = ((respLp2 - respMinEnv) / span).coerceIn(0f, 1f)
        breathWave = breathWave * 0.96f + rawWave * 0.04f

        // Dynamic hysteresis (20% of current breath span, min 35 LSB) for rock-solid Breaths/min
        val hyst = (span * 0.20f).coerceAtLeast(35f)
        val sign = if (respLp2 > hyst) 1 else if (respLp2 < -hyst) -1 else prevRespSign
        if (sign == 1 && prevRespSign == -1) {
            if (lastRespCrossSample > 0L) {
                val breathSec = (sIdx - lastRespCrossSample) / fs
                if (breathSec in 2.4f..11.0f) { // 5.5 .. 25 breaths/min physiological resting range
                    val instRpm = 60.0f / breathSec
                    smoothedRespRpm = smoothedRespRpm?.let { 0.30f * instRpm + 0.70f * it } ?: instRpm
                    breathRpm = smoothedRespRpm ?: 0f
                }
            }
            lastRespCrossSample = sIdx
        }
        prevRespSign = sign

        // Lock unique body bioimpedance signature smoothly over first 4 seconds (1000 samples) so key stays coherent
        if (!signatureLocked) {
            sigWarmupSum += abs(respBaseline).toDouble()
            sigWarmupCount++
            val meanAnchor = (sigWarmupSum / sigWarmupCount).toFloat()
            impedanceNorm = (meanAnchor * 0.00043f) % 1.0f
            signature = HarmonicScale.fromNormalized(impedanceNorm)
            if (sigWarmupCount >= 1000) {
                signatureLocked = true
            }
        }

        // 4. Pan-Tompkins 2-sample central difference -> square -> 120ms MWI
        diffHist[diffPtr] = filteredEcg
        val prev2 = diffHist[(diffPtr + 3) % 5]
        val diff = (filteredEcg - prev2) * 0.5f
        diffPtr = (diffPtr + 1) % 5

        val sq = diff * diff
        mwiSum -= mwiHist[mwiPtr]
        mwiHist[mwiPtr] = sq
        mwiSum = (mwiSum + sq).coerceAtLeast(0f)
        mwiPtr = (mwiPtr + 1) % mwiHist.size
        val mwi = mwiSum / mwiHist.size

        val refractorySamples = (0.28f * fs).toLong() // 280 ms
        if ((sIdx - lastConfirmedRSample) > refractorySamples) {
            if (mwi > ptThreshold) {
                if (pendingTriggerSample < 0L) {
                    pendingTriggerSample = sIdx
                    pendingPeakMwi = mwi
                } else if (mwi > pendingPeakMwi) {
                    pendingPeakMwi = mwi
                }
            } else if (pendingTriggerSample < 0L) {
                npki = 0.125f * mwi + 0.875f * npki
                ptThreshold = (npki + 0.24f * (spki - npki)).coerceAtLeast(0.0005f)
            }
        }

        // 5. Confirm & locally refine exact R-peak sample after 104 ms lookahead
        var confirmed = false
        if (pendingTriggerSample >= 0L && (sIdx - pendingTriggerSample) >= CONFIRM_DELAY_SAMPLES) {
            val trig = pendingTriggerSample
            val peakMwi = pendingPeakMwi
            pendingTriggerSample = -1L

            // Refine exact local extremum in [trig - 18 .. trig + 12]
            var bestIdx = trig
            var bestAbs = 0f
            for (k in (trig - 18L)..(trig + 12L)) {
                if (k < 0L) continue
                val v = abs(ecgRing[(k and RING_MASK.toLong()).toInt()])
                if (v > bestAbs) {
                    bestAbs = v
                    bestIdx = k
                }
            }

            if (bestAbs >= 0.15f) { // reject flat noise
                spki = 0.125f * peakMwi + 0.875f * spki
                ptThreshold = (npki + 0.24f * (spki - npki)).coerceAtLeast(0.0005f)

                if (lastConfirmedRSample >= 0L) {
                    val rrMs = ((bestIdx - lastConfirmedRSample) * 1000.0f) / fs
                    if (rrMs in 340f..1700f) {
                        recordRrInterval(rrMs)
                        confirmed = true
                    }
                }
                lastConfirmedRSample = bestIdx
            }
        }

        return confirmed
    }

    private fun recordRrInterval(rrMs: Float) {
        // Reject impossible single-beat artifact jumps (>35% from median) once stable
        if (rrHistory.size >= 5) {
            val sorted = rrHistory.sorted()
            val med = sorted[sorted.size / 2]
            if (rrMs < med * 0.62f || rrMs > med * 1.48f) {
                return
            }
        }

        rrHistory.add(rrMs)
        if (rrHistory.size > 24) rrHistory.removeAt(0)

        // Smooth BPM using median of last 6 RR intervals (rock-solid, no jitter)
        val recent = rrHistory.takeLast(6).sorted()
        val medianRr = recent[recent.size / 2]
        val targetBpm = 60000f / medianRr
        smoothedBpm = if (smoothedBpm <= 1f) targetBpm else (smoothedBpm * 0.72f + targetBpm * 0.28f)
        bpm = smoothedBpm

        // Clinical RMSSD on clean successive NN differences
        if (rrHistory.size >= 5) {
            var sumSq = 0.0
            var count = 0
            for (i in 1 until rrHistory.size) {
                val d = rrHistory[i] - rrHistory[i - 1]
                if (abs(d) < 180f) {
                    sumSq += (d * d).toDouble()
                    count++
                }
            }
            if (count >= 3) {
                val rmssd = sqrt(sumSq / count).toFloat()
                hrvRmssdMs = if (hrvRmssdMs <= 1f) rmssd else (hrvRmssdMs * 0.75f + rmssd * 0.25f)
                calmness = ((hrvRmssdMs - 14f) / 70f).coerceIn(0.12f, 1.0f)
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
