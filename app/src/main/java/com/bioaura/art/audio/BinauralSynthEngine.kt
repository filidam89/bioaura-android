package com.bioaura.art.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.bioaura.art.model.SoundAtmosphere
import com.bioaura.art.model.VisitorTrace
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Real-Time Native Stereo Binaural Generative Audio Engine (44.1 kHz).
 *
 * Driven directly by live AccYouRate ACY3 biometrics (or Demo mode):
 * - Root harmony from body bioimpedance baseline
 * - HRV (calmness) morphs harmonic consonance & binaural beat frequency
 * - Live breathing wave sweeps stereo filter & airy breath texture
 * - Real R-peak triggers organic sub-harmonic heartbeat + reverberant harmonic shimmers
 * - Skin temperature modulates timbral warmth; IMU stillness modulates stereo orbit
 * - "La Traccia" adds fading stereo ghost harmonics of previous visitors
 */
class BinauralSynthEngine {

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val TWO_PI = (2.0 * PI).toFloat()
        private const val INV_SR = 1.0f / SAMPLE_RATE
    }

    @Volatile var isRunning = false
        private set

    @Volatile var masterVolume: Float = 0.78f
    @Volatile var reverbMix: Float = 0.58f
    @Volatile var breathIntensity: Float = 0.75f
    @Volatile var heartIntensity: Float = 0.80f
    @Volatile var atmosphere: SoundAtmosphere = SoundAtmosphere.CATHEDRAL

    // Target biometric parameters (smoothed per-sample inside audio thread)
    @Volatile private var targetRootHz: Float = 146.83f
    @Volatile private var targetBreath: Float = 0.5f
    @Volatile private var targetCalmness: Float = 0.65f
    @Volatile private var targetWarmth: Float = 0.5f
    @Volatile private var targetStillness: Float = 0.9f
    @Volatile private var targetPresence: Float = 1.0f

    // Smoothed audio-thread parameters
    private var curRootHz = 146.83f
    private var curBreath = 0.5f
    private var curCalmness = 0.65f
    private var curWarmth = 0.5f
    private var curStillness = 0.9f
    private var curPresence = 0.0f

    // 4-voice binaural pad phases (Left & Right independent for true binaural beating)
    private val padPhaseL = FloatArray(4)
    private val padPhaseR = FloatArray(4)
    private var panPhase = 0f

    // Stereo 1-pole + 2-pole warm filter states
    private var lpL1 = 0f; private var lpL2 = 0f
    private var lpR1 = 0f; private var lpR2 = 0f

    // Pink noise state for breath texture
    private var b0 = 0f; private var b1 = 0f; private var b2 = 0f
    private var breathBp1 = 0f; private var breathBp2 = 0f

    // Heartbeat pulse + shimmer voice pool (lock-free trigger queue)
    private class PluckVoice {
        @Volatile var active = false
        var phase = 0f
        var freq = 100f
        var env = 0f
        var attackRate = 0.0005f
        var decayMul = 0.9999f
        var inAttack = true
        var amp = 0f
        var panL = 0.7f
        var panR = 0.7f
        var sendReverb = 0.8f
    }

    private val heartVoices = Array(10) { PluckVoice() }
    private var beatStepIndex = 0
    private var pendingBeatTrigger = false
    private val triggerLock = Any()

    // Collective Memory Traces ("La Traccia")
    private class GhostTone(val freq: Float, val gain: Float, val panL: Float, val panR: Float, var phase: Float = 0f)
    @Volatile private var activeGhosts: List<GhostTone> = emptyList()

    // Stereo Schroeder/Freeverb-style Reverb (4 combs + 2 allpass per channel)
    private class CombFilter(size: Int, var feedback: Float, var damp: Float) {
        val buf = FloatArray(size)
        var idx = 0
        var store = 0f
        fun process(input: Float): Float {
            val out = buf[idx]
            store = out * (1f - damp) + store * damp
            buf[idx] = input + store * feedback
            idx++
            if (idx >= buf.size) idx = 0
            return out
        }
    }

    private class AllpassFilter(size: Int, private val feedback: Float = 0.5f) {
        val buf = FloatArray(size)
        var idx = 0
        fun process(input: Float): Float {
            val bufOut = buf[idx]
            val out = -input + bufOut
            buf[idx] = input + bufOut * feedback
            idx++
            if (idx >= buf.size) idx = 0
            return out
        }
    }

    private val combsL = arrayOf(
        CombFilter(1557, 0.84f, 0.28f),
        CombFilter(1617, 0.85f, 0.26f),
        CombFilter(1491, 0.83f, 0.30f),
        CombFilter(1422, 0.82f, 0.32f)
    )
    private val combsR = arrayOf(
        CombFilter(1580, 0.84f, 0.28f),
        CombFilter(1640, 0.85f, 0.26f),
        CombFilter(1514, 0.83f, 0.30f),
        CombFilter(1445, 0.82f, 0.32f)
    )
    private val allpassL = arrayOf(AllpassFilter(556), AllpassFilter(441))
    private val allpassR = arrayOf(AllpassFilter(579), AllpassFilter(464))

    private var audioThread: Thread? = null
    private var audioTrack: AudioTrack? = null

    fun updateBiometrics(
        rootHz: Float,
        breathWave: Float,
        calmness: Float,
        skinTempC: Float,
        stillness: Float,
        presence: Float = 1.0f
    ) {
        targetRootHz = rootHz.coerceIn(110f, 350f)
        targetBreath = breathWave.coerceIn(0f, 1f)
        targetCalmness = calmness.coerceIn(0.1f, 1f)
        targetWarmth = ((skinTempC - 29f) / 8f).coerceIn(0f, 1f)
        targetStillness = stillness.coerceIn(0.05f, 1f)
        targetPresence = presence.coerceIn(0f, 1f)
    }

    fun updateTraces(traces: List<VisitorTrace>) {
        val now = System.currentTimeMillis()
        activeGhosts = traces.filter { it.enabled }.take(5).map { tr ->
            val p = tr.pan.coerceIn(-0.85f, 0.85f)
            val panL = cos(((p + 1f) * 0.25f * PI).toDouble()).toFloat()
            val panR = sin(((p + 1f) * 0.25f * PI).toDouble()).toFloat()
            GhostTone(
                freq = tr.rootHz * 2.0f,
                gain = 0.042f * tr.currentStrength(now),
                panL = panL,
                panR = panR,
                phase = Random.nextFloat() * TWO_PI
            )
        }
    }

    fun triggerHeartbeat() {
        synchronized(triggerLock) {
            pendingBeatTrigger = true
        }
    }

    private fun spawnHeartVoices() {
        val baseF = curRootHz
        val hi = heartIntensity.coerceIn(0f, 1.3f)
        if (hi < 0.02f) return

        // 1. Clear, warm organic cello/harp body pulse (audible both on headphones & speakers)
        val body = heartVoices[0]
        body.freq = baseF * 1.0f // audible fundamental (~146-277 Hz)
        body.phase = 0f
        body.env = 0f
        body.inAttack = true
        body.attackRate = 1f / (0.018f * SAMPLE_RATE) // crisp yet soft 18 ms felt-hammer attack
        body.decayMul = exp(-1.0 / (0.34 * SAMPLE_RATE)).toFloat()
        body.amp = 0.34f * hi
        val p = sin(panPhase.toDouble()).toFloat() * 0.20f
        body.panL = cos(((p + 1f) * 0.25f * PI).toDouble()).toFloat()
        body.panR = sin(((p + 1f) * 0.25f * PI).toDouble()).toFloat()
        body.sendReverb = 0.72f
        body.active = true

        // 2. Deep chest sub-harmonic (adds physical warmth in headphones)
        val sub = heartVoices[1]
        sub.freq = baseF * 0.5f
        sub.phase = 0f
        sub.env = 0f
        sub.inAttack = true
        sub.attackRate = 1f / (0.032f * SAMPLE_RATE)
        sub.decayMul = exp(-1.0 / (0.28 * SAMPLE_RATE)).toFloat()
        sub.amp = 0.26f * hi
        sub.panL = 0.707f
        sub.panR = 0.707f
        sub.sendReverb = 0.45f
        sub.active = true

        // 3. Living Harmonic Heartbeat Arpeggio (fires on EVERY real beat — cycling consonant modal notes)
        val melodyPool = when {
            atmosphere == SoundAtmosphere.ABYSS -> floatArrayOf(1.0f, 1.5f, 2.0f, 1.5f, 1.25f, 2.0f)
            curCalmness > 0.50f -> floatArrayOf(2.0f, 2.5f, 3.0f, 2.25f, 3.0f, 4.0f, 2.5f, 2.25f) // Maj9/Lydian bloom
            else -> floatArrayOf(2.0f, 2.25f, 3.0f, 2.0f, 2.5f, 3.0f) // warm suspended
        }
        val ratio = melodyPool[beatStepIndex % melodyPool.size]
        val panSide = if (beatStepIndex % 2 == 0) -0.45f else 0.45f
        beatStepIndex++

        val slot = heartVoices.drop(2).firstOrNull { !it.active } ?: heartVoices[2]
        slot.freq = baseF * ratio
        slot.phase = 0f
        slot.env = 0f
        slot.inAttack = true
        slot.attackRate = 1f / (0.022f * SAMPLE_RATE) // gentle harp/celesta pluck
        val tailSec = 0.75 + curCalmness * 0.65 // calmer HRV -> longer luminous decay
        slot.decayMul = exp(-1.0 / (tailSec * SAMPLE_RATE)).toFloat()
        val shimBoost = when (atmosphere) {
            SoundAtmosphere.CRYSTAL -> 1.35f
            SoundAtmosphere.CATHEDRAL -> 1.15f
            SoundAtmosphere.CHOIR -> 1.10f
            SoundAtmosphere.ABYSS -> 0.90f
        }
        slot.amp = 0.22f * hi * shimBoost
        val sp = (panSide + (Random.nextFloat() * 0.24f - 0.12f)).coerceIn(-0.78f, 0.78f)
        slot.panL = cos(((sp + 1f) * 0.25f * PI).toDouble()).toFloat()
        slot.panR = sin(((sp + 1f) * 0.25f * PI).toDouble()).toFloat()
        slot.sendReverb = 0.90f
        slot.active = true
    }

    fun start() {
        if (isRunning) return
        isRunning = true

        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack = track
        track.play()

        audioThread = Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val frames = 512
            val pcm = ShortArray(frames * 2)

            while (isRunning) {
                var doBeat = false
                synchronized(triggerLock) {
                    if (pendingBeatTrigger) {
                        doBeat = true
                        pendingBeatTrigger = false
                    }
                }
                if (doBeat) spawnHeartVoices()

                val atm = atmosphere
                val vol = masterVolume.coerceIn(0f, 1f)
                val wet = (reverbMix * when (atm) {
                    SoundAtmosphere.CATHEDRAL -> 1.1f
                    SoundAtmosphere.CRYSTAL -> 1.05f
                    SoundAtmosphere.CHOIR -> 1.0f
                    SoundAtmosphere.ABYSS -> 0.9f
                }).coerceIn(0.15f, 0.92f)
                val dry = 1f - wet * 0.48f
                val ghosts = activeGhosts

                // Harmonic voicing ratios driven by HRV calmness & atmosphere
                val r1 = 1.0f
                val r2 = 1.333f + curCalmness * 0.167f // 4th -> pure 5th as you relax
                val r3 = if (atm == SoundAtmosphere.ABYSS) 0.5f else if (curCalmness > 0.5f) 2.25f else 2.0f
                val r4 = when (atm) {
                    SoundAtmosphere.CRYSTAL -> 3.0f
                    SoundAtmosphere.CHOIR -> 2.5f
                    SoundAtmosphere.ABYSS -> 1.5f
                    SoundAtmosphere.CATHEDRAL -> if (curCalmness > 0.5f) 2.5f else 2.378f
                }
                val ratios = floatArrayOf(r1, r2, r3, r4)
                val voiceGains = floatArrayOf(0.24f, 0.17f, 0.13f, 0.10f)

                for (i in 0 until frames) {
                    // Smooth biometric targets per sample (zero zipper noise)
                    curRootHz += (targetRootHz - curRootHz) * 0.00018f
                    curBreath += (targetBreath - curBreath) * 0.0006f
                    curCalmness += (targetCalmness - curCalmness) * 0.00025f
                    curWarmth += (targetWarmth - curWarmth) * 0.00015f
                    curStillness += (targetStillness - curStillness) * 0.0002f
                    curPresence += (targetPresence - curPresence) * 0.0004f

                    // Orbit speed increases subtly when moving (lower stillness)
                    panPhase += (0.18f + (1f - curStillness) * 0.85f) * INV_SR * TWO_PI
                    if (panPhase > TWO_PI) panPhase -= TWO_PI

                    // 1. 4-Voice Binaural Pad
                    var padL = 0f
                    var padR = 0f
                    val binauralSpreadHz = 0.8f + (1f - curCalmness) * 1.8f

                    for (v in 0 until 4) {
                        val baseF = curRootHz * ratios[v]
                        val sign = if (v % 2 == 0) 1f else -1f
                        val fL = baseF + sign * binauralSpreadHz * 0.5f
                        val fR = baseF - sign * binauralSpreadHz * 0.5f

                        padPhaseL[v] += fL * INV_SR * TWO_PI
                        if (padPhaseL[v] > TWO_PI) padPhaseL[v] -= TWO_PI
                        padPhaseR[v] += fR * INV_SR * TWO_PI
                        if (padPhaseR[v] > TWO_PI) padPhaseR[v] -= TWO_PI

                        val sL = oscSample(padPhaseL[v], atm, v)
                        val sR = oscSample(padPhaseR[v], atm, v)

                        padL += sL * voiceGains[v]
                        padR += sR * voiceGains[v]
                    }

                    // Breathing stereo filter sweep + warmth
                    val breathMod = curBreath * breathIntensity
                    val cutoffHz = (240f + breathMod * 1150f + curCalmness * 320f - curWarmth * 160f).coerceIn(160f, 3400f)
                    val alpha = (TWO_PI * cutoffHz * INV_SR).coerceIn(0.01f, 0.65f)
                    lpL1 += (padL - lpL1) * alpha
                    lpL2 += (lpL1 - lpL2) * alpha
                    lpR1 += (padR - lpR1) * alpha
                    lpR2 += (lpR1 - lpR2) * alpha

                    val padAmp = (0.35f + breathMod * 0.35f) * curPresence
                    var dryL = lpL2 * padAmp
                    var dryR = lpR2 * padAmp
                    var revInL = dryL * 0.85f
                    var revInR = dryR * 0.85f

                    // 2. Airy Breath Texture (pink noise shaped by live chest wave)
                    val white = Random.nextFloat() * 2f - 1f
                    b0 = 0.997f * b0 + white * 0.029f
                    b1 = 0.985f * b1 + white * 0.032f
                    b2 = 0.950f * b2 + white * 0.048f
                    val pink = (b0 + b1 + b2 + white * 0.018f) * 0.35f
                    val brAlpha = (TWO_PI * (340f + curBreath * 680f) * INV_SR).coerceIn(0.02f, 0.3f)
                    breathBp1 += (pink - breathBp1) * brAlpha
                    breathBp2 += ((pink - breathBp1) - breathBp2) * (brAlpha * 0.7f)
                    val airLevel = (0.012f + curBreath * 0.075f) * breathIntensity * curPresence
                    revInL += breathBp2 * airLevel
                    revInR += breathBp2 * airLevel

                    // 3. Real Heartbeat Sub-Pulse + Harmonic Shimmers
                    for (hv in heartVoices) {
                        if (!hv.active) continue
                        if (hv.inAttack) {
                            hv.env += hv.attackRate
                            if (hv.env >= 1f) {
                                hv.env = 1f
                                hv.inAttack = false
                            }
                        } else {
                            hv.env *= hv.decayMul
                            if (hv.env < 0.0004f) {
                                hv.active = false
                                continue
                            }
                        }
                        hv.phase += hv.freq * INV_SR * TWO_PI
                        if (hv.phase > TWO_PI) hv.phase -= TWO_PI
                        val s = sin(hv.phase.toDouble()).toFloat() * hv.env * hv.amp
                        val sL = s * hv.panL
                        val sR = s * hv.panR
                        dryL += sL * (1f - hv.sendReverb * 0.5f)
                        dryR += sR * (1f - hv.sendReverb * 0.5f)
                        revInL += sL * hv.sendReverb
                        revInR += sR * hv.sendReverb
                    }

                    // 4. "La Traccia" — Ghost Visitor Harmonics
                    for (g in ghosts) {
                        g.phase += g.freq * INV_SR * TWO_PI
                        if (g.phase > TWO_PI) g.phase -= TWO_PI
                        val gs = sin(g.phase.toDouble()).toFloat() * g.gain
                        revInL += gs * g.panL
                        revInR += gs * g.panR
                    }

                    // 5. Lush Stereo Reverb
                    var rL = 0f
                    var rR = 0f
                    for (c in 0 until 4) {
                        rL += combsL[c].process(revInL * 0.25f)
                        rR += combsR[c].process(revInR * 0.25f)
                    }
                    rL = allpassL[1].process(allpassL[0].process(rL))
                    rR = allpassR[1].process(allpassR[0].process(rR))

                    // Soft-clipped Stereo Master Output
                    val outL = tanh(((dryL * dry + rL * wet) * vol * 1.15f).toDouble()).toFloat()
                    val outR = tanh(((dryR * dry + rR * wet) * vol * 1.15f).toDouble()).toFloat()

                    pcm[i * 2] = (outL * 32000f).toInt().coerceIn(-32767, 32767).toShort()
                    pcm[i * 2 + 1] = (outR * 32000f).toInt().coerceIn(-32767, 32767).toShort()
                }

                try {
                    track.write(pcm, 0, pcm.size)
                } catch (_: Exception) {
                    break
                }
            }

            try {
                track.stop()
                track.release()
            } catch (_: Exception) {}
        }.apply {
            name = "BioAuraAudioThread"
            start()
        }
    }

    private fun oscSample(phase: Float, atm: SoundAtmosphere, voiceIdx: Int): Float {
        val s1 = sin(phase.toDouble()).toFloat()
        return when (atm) {
            SoundAtmosphere.CATHEDRAL -> {
                // Warm string-like blend (fundamental + soft 2nd & 3rd)
                val s2 = sin((phase * 2f).toDouble()).toFloat() * 0.28f
                val s3 = sin((phase * 3f).toDouble()).toFloat() * 0.10f
                (s1 + s2 + s3) * 0.78f
            }
            SoundAtmosphere.ABYSS -> {
                // Deep pure sine + subtle warm saturation
                tanh((s1 * 1.45f).toDouble()).toFloat() * 0.85f
            }
            SoundAtmosphere.CRYSTAL -> {
                // Glassy upper partials
                val s2 = sin((phase * 2f).toDouble()).toFloat() * 0.35f
                val s4 = sin((phase * 4f).toDouble()).toFloat() * (if (voiceIdx >= 2) 0.22f else 0.08f)
                (s1 * 0.7f + s2 + s4) * 0.72f
            }
            SoundAtmosphere.CHOIR -> {
                // Vowel-like warm formant cluster ("oo/aa")
                val s2 = sin((phase * 2f).toDouble()).toFloat() * 0.42f
                val s3 = sin((phase * 3f).toDouble()).toFloat() * 0.24f
                val s5 = sin((phase * 5f).toDouble()).toFloat() * 0.08f
                (s1 * 0.65f + s2 + s3 + s5) * 0.72f
            }
        }
    }

    fun stop() {
        isRunning = false
        try {
            audioThread?.join(600)
        } catch (_: Exception) {}
        audioThread = null
        audioTrack = null
    }
}
