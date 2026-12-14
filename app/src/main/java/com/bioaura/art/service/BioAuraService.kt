package com.bioaura.art.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.bioaura.art.MainActivity
import com.bioaura.art.R
import com.bioaura.art.audio.BinauralSynthEngine
import com.bioaura.art.ble.AccyourateBleManager
import com.bioaura.art.ble.BleConnectionState
import com.bioaura.art.engine.BioDspEngine
import com.bioaura.art.engine.BioPacketDecoder
import com.bioaura.art.model.BioTelemetry
import com.bioaura.art.model.HarmonicScale
import com.bioaura.art.model.SoundAtmosphere
import com.bioaura.art.model.TraceStore
import com.bioaura.art.model.VisitorTrace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Foreground Service keeping BLE streaming (250 Hz) and Binaural Audio Synth alive
 * even when the phone screen is turned off in headphones.
 */
class BioAuraService : Service(), AccyourateBleManager.BleEventListener {

    companion object {
        private const val CHANNEL_ID = "bioaura_live_channel"
        private const val NOTIF_ID = 4201
    }

    inner class LocalBinder : Binder() {
        fun getService(): BioAuraService = this@BioAuraService
    }

    private val binder = LocalBinder()
    private lateinit var bleManager: AccyourateBleManager
    private lateinit var traceStore: TraceStore
    private val decoder = BioPacketDecoder()
    val dsp = BioDspEngine(250.0f)
    val synth = BinauralSynthEngine()

    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())

    private var latestTempC = 33.5f
    private var latestBatteryPct = -1
    private var lastBeatMs = 0L

    // Demo mode state
    private var isDemoMode = false
    private var demoProfile = 0 // 0=Calmo, 1=Emozionato, 2=Meditativo
    private var demoPhase = 0f
    private var demoBeatAccum = 0f
    private var demoLastTickMs = 0L

    private val _telemetry = MutableStateFlow(BioTelemetry())
    val telemetry: StateFlow<BioTelemetry> = _telemetry.asStateFlow()

    private val _traces = MutableStateFlow<List<VisitorTrace>>(emptyList())
    val traces: StateFlow<List<VisitorTrace>> = _traces.asStateFlow()

    private val _isAudioPlaying = MutableStateFlow(false)
    val isAudioPlaying: StateFlow<Boolean> = _isAudioPlaying.asStateFlow()

    private val demoRunnable = object : Runnable {
        override fun run() {
            if (!isDemoMode) return
            val now = System.currentTimeMillis()
            val dt = ((now - demoLastTickMs).coerceIn(10L, 120L)) / 1000f
            demoLastTickMs = now

            val (targetBpm, targetHrv, breathRpm, impNorm, temp) = when (demoProfile) {
                0 -> DemoCfg(62f, 72f, 9.5f, 0.14f, 34.1f)  // Calmo
                1 -> DemoCfg(92f, 24f, 17.5f, 0.62f, 35.6f) // Emozionato
                else -> DemoCfg(56f, 84f, 7.2f, 0.35f, 33.2f) // Meditativo
            }

            demoPhase += dt * (breathRpm / 60f) * (2f * PI.toFloat())
            val breathWave = 0.5f + 0.5f * sin(demoPhase.toDouble()).toFloat()
            val calmness = ((targetHrv - 12f) / 73f).coerceIn(0.1f, 1f)
            val sig = HarmonicScale.fromNormalized(impNorm)

            demoBeatAccum += dt
            val beatPeriod = 60f / targetBpm
            if (demoBeatAccum >= beatPeriod) {
                demoBeatAccum -= beatPeriod
                lastBeatMs = now
                synth.triggerHeartbeat()
            }

            synth.updateBiometrics(
                rootHz = sig.rootHz,
                breathWave = breathWave,
                calmness = calmness,
                skinTempC = temp,
                stillness = 0.92f,
                presence = 1.0f
            )

            _telemetry.value = BioTelemetry(
                isConnected = false,
                isDemoMode = true,
                connectionLabel = when (demoProfile) {
                    0 -> "Demo · Calmo"
                    1 -> "Demo · Emozionato"
                    else -> "Demo · Meditativo"
                },
                bpm = targetBpm,
                hrvRmssdMs = targetHrv,
                calmness = calmness,
                breathWave = breathWave,
                breathRpm = breathRpm,
                impedanceNorm = impNorm,
                skinTempC = temp,
                batteryPct = -1,
                stillness = 0.92f,
                signature = sig,
                lastBeatTimestampMs = lastBeatMs,
                packetLossPct = 0f
            )

            handler.postDelayed(this, 33L) // ~30 Hz smooth update
        }
    }

    private data class DemoCfg(
        val bpm: Float,
        val hrv: Float,
        val breathRpm: Float,
        val impNorm: Float,
        val temp: Float
    )

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        bleManager = AccyourateBleManager(this).apply { setListener(this@BioAuraService) }
        traceStore = TraceStore(this)
        val loaded = traceStore.loadTraces()
        _traces.value = loaded
        synth.updateTraces(loaded)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    private fun ensureForeground(statusText: String) {
        val notif = buildNotification(statusText)
        try {
            startForeground(NOTIF_ID, notif)
        } catch (_: Exception) {}
        acquireWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BioAura::LiveAudioLock")
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(4 * 60 * 60 * 1000L) // up to 4 hours
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
    }

    fun connectWearable(macAddress: String) {
        stopDemoMode()
        decoder.resetContinuity()
        dsp.reset()
        ensureForeground("Connessione a fascia AccYouRate...")
        bleManager.connect(macAddress, enableAutoReconnect = true)
    }

    fun disconnectWearable() {
        bleManager.disconnect()
        if (!_isAudioPlaying.value && !isDemoMode) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            releaseWakeLock()
        }
    }

    fun startDemoMode(profile: Int = 0) {
        bleManager.disconnect()
        demoProfile = profile
        isDemoMode = true
        demoLastTickMs = System.currentTimeMillis()
        handler.removeCallbacks(demoRunnable)
        handler.post(demoRunnable)
        ensureForeground("BioAura · Modalità Demo Live")
        if (!_isAudioPlaying.value) toggleAudio(true)
    }

    fun setDemoProfile(profile: Int) {
        demoProfile = profile
    }

    fun stopDemoMode() {
        isDemoMode = false
        handler.removeCallbacks(demoRunnable)
        if (!bleManager.isConnected) {
            _telemetry.value = _telemetry.value.copy(isDemoMode = false, connectionLabel = "Non connesso")
        }
    }

    fun toggleAudio(enable: Boolean) {
        if (enable) {
            ensureForeground("BioAura · Audio binaurale attivo")
            synth.start()
            _isAudioPlaying.value = true
        } else {
            synth.stop()
            _isAudioPlaying.value = false
            if (!bleManager.isConnected && !isDemoMode) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                releaseWakeLock()
            }
        }
    }

    fun setAtmosphere(atmosphere: SoundAtmosphere) {
        synth.atmosphere = atmosphere
    }

    fun saveCurrentTrace(visitorName: String) {
        val t = _telemetry.value
        val cleanName = visitorName.trim().ifEmpty { "Visitatore #${(_traces.value.size + 1)}" }
        val newTrace = VisitorTrace(
            id = System.currentTimeMillis(),
            name = cleanName,
            noteName = t.signature.noteName,
            rootHz = t.signature.rootHz,
            impedanceNorm = t.impedanceNorm,
            bpmSnapshot = t.bpm.toInt().coerceAtLeast(55),
            hrvSnapshot = t.hrvRmssdMs.toInt(),
            createdAtMs = System.currentTimeMillis(),
            pan = (Random.nextFloat() * 1.4f - 0.7f),
            enabled = true
        )
        val updated = (listOf(newTrace) + _traces.value).take(5)
        _traces.value = updated
        traceStore.saveTraces(updated)
        synth.updateTraces(updated)
    }

    fun toggleTraceEnabled(traceId: Long) {
        val updated = _traces.value.map {
            if (it.id == traceId) it.copy(enabled = !it.enabled) else it
        }
        _traces.value = updated
        traceStore.saveTraces(updated)
        synth.updateTraces(updated)
    }

    fun clearTraces() {
        _traces.value = emptyList()
        traceStore.saveTraces(emptyList())
        synth.updateTraces(emptyList())
    }

    // =========================================================================
    // BLE CALLBACKS
    // =========================================================================
    override fun onConnectionStateChanged(state: BleConnectionState, status: String) {
        val connected = state == BleConnectionState.CONNECTED_STREAMING
        _telemetry.value = _telemetry.value.copy(
            isConnected = connected,
            isDemoMode = false,
            connectionLabel = status
        )
        if (connected) {
            ensureForeground("BioAura · Fascia live 250 Hz")
            if (!_isAudioPlaying.value) {
                toggleAudio(true)
            }
        }
    }

    override fun onBioDataReceived(data: ByteArray) {
        val parsed = decoder.parseBioPacket(data) ?: return
        var beatOccurred = false
        for (s in parsed.samples) {
            if (dsp.processSample(s.ecgMv, s.respRaw)) {
                beatOccurred = true
            }
        }
        if (beatOccurred) {
            lastBeatMs = System.currentTimeMillis()
            synth.triggerHeartbeat()
        }

        // Update audio engine continuously with real biometrics
        synth.updateBiometrics(
            rootHz = dsp.signature.rootHz,
            breathWave = dsp.breathWave,
            calmness = dsp.calmness,
            skinTempC = latestTempC,
            stillness = dsp.stillness,
            presence = 1.0f
        )

        // Emit UI telemetry (~20-25 Hz throttled by packet counter)
        if (decoder.totalPackets % 4L == 0L || beatOccurred) {
            _telemetry.value = BioTelemetry(
                isConnected = true,
                isDemoMode = false,
                connectionLabel = "Fascia live · 250 Hz",
                bpm = dsp.bpm,
                hrvRmssdMs = dsp.hrvRmssdMs,
                calmness = dsp.calmness,
                breathWave = dsp.breathWave,
                breathRpm = dsp.breathRpm,
                impedanceNorm = dsp.impedanceNorm,
                skinTempC = latestTempC,
                batteryPct = latestBatteryPct,
                stillness = dsp.stillness,
                signature = dsp.signature,
                lastBeatTimestampMs = lastBeatMs,
                packetLossPct = decoder.packetLossPct
            )
        }
    }

    override fun onStatusDataReceived(data: ByteArray) {
        val status = decoder.parseStatusPacket(data) ?: return
        status.tempSkinC?.let { latestTempC = it }
        status.batteryPct?.let { latestBatteryPct = it }
    }

    override fun onImuDataReceived(data: ByteArray) {
        val imu = decoder.parseImuPacket(data) ?: return
        dsp.processImu(imu.accelX, imu.accelY, imu.accelZ)
    }

    override fun onError(message: String) {
        _telemetry.value = _telemetry.value.copy(connectionLabel = message)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "BioAura Audio & Fascia Live",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("BioAura · Opera Biometrica Live")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopDemoMode()
        synth.stop()
        bleManager.disconnect()
        releaseWakeLock()
        super.onDestroy()
    }
}
