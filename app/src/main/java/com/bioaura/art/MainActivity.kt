package com.bioaura.art

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.bioaura.art.ble.AccyourateBleManager
import com.bioaura.art.databinding.ActivityMainBinding
import com.bioaura.art.model.SoundAtmosphere
import com.bioaura.art.ota.OtaReleaseInfo
import com.bioaura.art.ota.OtaUpdater
import com.bioaura.art.service.BioAuraService
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var otaUpdater: OtaUpdater

    private var service: BioAuraService? = null
    private var isBound = false
    private var isGalleryMode = false
    private var currentAtmosphere = SoundAtmosphere.CATHEDRAL
    private var demoProfileIndex = 0
    private var pendingOtaRelease: OtaReleaseInfo? = null
    private val ecgDisplayBuf = FloatArray(300)

    private val prefs by lazy { getSharedPreferences("bioaura_prefs", Context.MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val allGranted = results.values.all { it }
        if (allGranted) {
            connectBleNow()
        } else {
            Toast.makeText(this, "Permessi Bluetooth necessari per la fascia AccYouRate", Toast.LENGTH_LONG).show()
        }
    }

    private val serviceConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = (binder as BioAuraService.LocalBinder).getService()
            service = s
            isBound = true
            applySavedSynthSettings(s)
            observeService(s)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        otaUpdater = OtaUpdater(this)

        applyEdgeToEdgeInsets()
        binding.auraView.showMiniEcg = prefs.getBoolean("show_mini_ecg", true)

        setupControls()
        startAndBindService()
        checkOtaSilently()
    }

    private fun applyEdgeToEdgeInsets() {
        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topBar.setPadding(
                (18 * density).toInt(),
                bars.top + (10 * density).toInt(),
                (18 * density).toInt(),
                (8 * density).toInt()
            )
            val lp = binding.bottomPanel.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            lp.bottomMargin = bars.bottom + (12 * density).toInt()
            binding.bottomPanel.layoutParams = lp
            insets
        }
        binding.bottomPanel.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (!isGalleryMode) {
                val lp = v.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
                binding.auraView.bottomReservedPx = (v.height + lp.bottomMargin).toFloat()
            } else {
                binding.auraView.bottomReservedPx = 0f
            }
        }
    }

    private fun startAndBindService() {
        val intent = Intent(this, BioAuraService::class.java)
        startService(intent)
        bindService(intent, serviceConn, Context.BIND_AUTO_CREATE)
    }

    private fun applySavedSynthSettings(s: BioAuraService) {
        s.synth.masterVolume = prefs.getInt("vol", 78) / 100f
        s.synth.reverbMix = prefs.getInt("reverb", 58) / 100f
        s.synth.breathIntensity = prefs.getInt("breath", 75) / 100f
        s.synth.heartIntensity = prefs.getInt("heart", 80) / 100f
        binding.seekVolume.progress = prefs.getInt("vol", 78)
    }

    private fun observeService(s: BioAuraService) {
        lifecycleScope.launch {
            s.telemetry.collect { t ->
                val battStr = if (t.batteryPct >= 0) " · 🔋${t.batteryPct}%" else ""
                binding.tvConnectionStatus.text = "${t.connectionLabel}$battStr"
                binding.tvSignaturePill.text = "Firma: ${t.signature.noteName} · ${t.signature.chordLabel}"
                binding.tvBpm.text = if (t.bpm > 25f) "${t.bpm.toInt()}" else "--"
                binding.tvHrv.text = if (t.hrvRmssdMs > 1f) "${t.hrvRmssdMs.toInt()}" else "--"
                binding.tvBreath.text = if (t.breathRpm > 2f) "${t.breathRpm.toInt()}/m" else "--"
                binding.tvTemp.text = if (t.isConnected || t.isDemoMode) String.format("%.1f", t.skinTempC) else "--"

                binding.btnConnectBle.text = if (t.isConnected) "Disconnetti" else "Connetti Fascia"
                binding.btnDemoMode.text = if (t.isDemoMode) "Demo ↻" else "Demo"
            }
        }

        lifecycleScope.launch {
            s.isAudioPlaying.collect { playing ->
                binding.btnAudioToggle.text = if (playing) "❚❚ Pausa" else "▶ Audio"
            }
        }

        lifecycleScope.launch {
            s.traces.collect { list ->
                val activeCount = list.count { it.enabled }
                binding.btnTracesList.text = "Tracce ($activeCount)"
            }
        }

        // Feed live canvas at ~30 Hz (AuraVisualizerView interpolates at 60 FPS)
        lifecycleScope.launch {
            while (isActive) {
                val t = s.telemetry.value
                if (t.isConnected) {
                    s.dsp.copyEcgTrace(ecgDisplayBuf)
                }
                binding.auraView.updateState(
                    t = t,
                    tr = s.traces.value,
                    atm = currentAtmosphere,
                    audioOn = s.isAudioPlaying.value,
                    ecgBuffer = if (t.isConnected) ecgDisplayBuf else null
                )
                delay(33L)
            }
        }
    }

    private fun setupControls() {
        binding.btnConnectBle.setOnClickListener {
            val s = service ?: return@setOnClickListener
            if (s.telemetry.value.isConnected) {
                s.disconnectWearable()
            } else {
                requestBlePermissionsAndConnect()
            }
        }

        binding.btnDemoMode.setOnClickListener {
            val s = service ?: return@setOnClickListener
            if (!s.telemetry.value.isDemoMode) {
                demoProfileIndex = 0
                s.startDemoMode(demoProfileIndex)
                Toast.makeText(this, "Modalità Demo: Calmo (tocca di nuovo per cambiare profilo)", Toast.LENGTH_SHORT).show()
            } else {
                demoProfileIndex = (demoProfileIndex + 1) % 3
                s.setDemoProfile(demoProfileIndex)
                val label = when (demoProfileIndex) {
                    0 -> "Calmo"
                    1 -> "Emozionato"
                    else -> "Meditativo"
                }
                Toast.makeText(this, "Profilo Demo: $label", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnAudioToggle.setOnClickListener {
            val s = service ?: return@setOnClickListener
            s.toggleAudio(!s.isAudioPlaying.value)
        }

        binding.seekVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                service?.synth?.masterVolume = progress / 100f
                prefs.edit().putInt("vol", progress).apply()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Atmosphere preset buttons
        val atmButtons = mapOf(
            SoundAtmosphere.CATHEDRAL to binding.btnAtmCathedral,
            SoundAtmosphere.ABYSS to binding.btnAtmAbyss,
            SoundAtmosphere.CRYSTAL to binding.btnAtmCrystal,
            SoundAtmosphere.CHOIR to binding.btnAtmChoir
        )
        fun updateAtmHighlight() {
            atmButtons.forEach { (atm, btn) ->
                val selected = atm == currentAtmosphere
                btn.setTextColor(
                    ContextCompat.getColor(this, if (selected) R.color.accent_copper else R.color.text_secondary)
                )
            }
        }
        atmButtons.forEach { (atm, btn) ->
            btn.setOnClickListener {
                currentAtmosphere = atm
                service?.setAtmosphere(atm)
                updateAtmHighlight()
            }
        }
        updateAtmHighlight()

        // Gallery Fullscreen Mode
        binding.btnGalleryMode.setOnClickListener { setGalleryMode(true) }
        binding.auraView.setOnClickListener {
            if (isGalleryMode) setGalleryMode(false)
        }

        // Save Visitor Trace ("La Traccia")
        binding.btnSaveTrace.setOnClickListener { showSaveTraceDialog() }
        binding.btnTracesList.setOnClickListener { showTracesDialog() }

        // Settings & OTA
        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.btnOtaInstallNow.setOnClickListener {
            pendingOtaRelease?.let { startOtaDownloadFlow(it) }
        }
    }

    private fun setGalleryMode(enabled: Boolean) {
        isGalleryMode = enabled
        val vis = if (enabled) View.GONE else View.VISIBLE
        binding.topBar.visibility = vis
        binding.bottomPanel.visibility = vis
        binding.tvSignaturePill.visibility = vis
        if (enabled) {
            binding.otaBanner.visibility = View.GONE
            binding.auraView.bottomReservedPx = 0f
            Toast.makeText(this, "Modalità Galleria · Tocca lo schermo per uscire", Toast.LENGTH_SHORT).show()
        } else {
            val lp = binding.bottomPanel.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            binding.auraView.bottomReservedPx = (binding.bottomPanel.height + lp.bottomMargin).toFloat()
            if (pendingOtaRelease != null) {
                binding.otaBanner.visibility = View.VISIBLE
            }
        }
    }

    private fun showSaveTraceDialog() {
        val s = service ?: return
        val input = EditText(this).apply {
            hint = "Nome visitatore o momento (es. Filippo)"
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            setPadding(40, 28, 40, 28)
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Salva ne \"La Traccia\"")
            .setMessage("Congela la firma armonica attuale (${s.telemetry.value.signature.noteName}) nella memoria collettiva dell'opera.")
            .setView(input)
            .setPositiveButton("Salva") { _, _ ->
                s.saveCurrentTrace(input.text.toString())
                Toast.makeText(this, "Traccia salvata nell'opera", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun showTracesDialog() {
        val s = service ?: return
        val list = s.traces.value
        if (list.isEmpty()) {
            Toast.makeText(this, "Nessuna traccia salvata", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = list.map {
            "${if (it.enabled) "●" else "○"} ${it.name} · ${it.noteName} (${it.bpmSnapshot} bpm · ${it.ageLabel()})"
        }.toTypedArray()

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Memoria Collettiva (Tocca per attivare/mutare)")
            .setItems(labels) { _, which ->
                s.toggleTraceEnabled(list[which].id)
            }
            .setNeutralButton("Svuota tutto") { _, _ ->
                s.clearTraces()
                Toast.makeText(this, "Memoria tracce svuotata", Toast.LENGTH_SHORT).show()
            }
            .setPositiveButton("Chiudi", null)
            .show()
    }

    private fun showSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val tvVersion = view.findViewById<TextView>(R.id.tvAppVersion)
        val etMac = view.findViewById<EditText>(R.id.etMacAddress)
        val tvReverb = view.findViewById<TextView>(R.id.tvReverbLbl)
        val seekReverb = view.findViewById<SeekBar>(R.id.seekReverb)
        val tvBreath = view.findViewById<TextView>(R.id.tvBreathLbl)
        val seekBreath = view.findViewById<SeekBar>(R.id.seekBreath)
        val tvHeart = view.findViewById<TextView>(R.id.tvHeartLbl)
        val seekHeart = view.findViewById<SeekBar>(R.id.seekHeart)
        val cbMiniEcg = view.findViewById<CheckBox>(R.id.cbShowMiniEcg)
        val tvOtaStatus = view.findViewById<TextView>(R.id.tvOtaStatus)
        val otaProgress = view.findViewById<ProgressBar>(R.id.otaProgress)
        val btnCheckOta = view.findViewById<Button>(R.id.btnCheckOta)

        tvVersion.text = "Versione installata: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"
        etMac.setText(prefs.getString("ble_mac", AccyourateBleManager.DEFAULT_MAC))

        val rVal = prefs.getInt("reverb", 58)
        val bVal = prefs.getInt("breath", 75)
        val hVal = prefs.getInt("heart", 80)
        seekReverb.progress = rVal; tvReverb.text = "Spazio / Riverbero Cattedrale: $rVal%"
        seekBreath.progress = bVal; tvBreath.text = "Intensità Respiro: $bVal%"
        seekHeart.progress = hVal; tvHeart.text = "Intensità Battito & Scintillii: $hVal%"
        cbMiniEcg.isChecked = binding.auraView.showMiniEcg

        seekReverb.setOnSeekBarChangeListener(simpleSeek { p ->
            tvReverb.text = "Spazio / Riverbero Cattedrale: $p%"
            service?.synth?.reverbMix = p / 100f
            prefs.edit().putInt("reverb", p).apply()
        })
        seekBreath.setOnSeekBarChangeListener(simpleSeek { p ->
            tvBreath.text = "Intensità Respiro: $p%"
            service?.synth?.breathIntensity = p / 100f
            prefs.edit().putInt("breath", p).apply()
        })
        seekHeart.setOnSeekBarChangeListener(simpleSeek { p ->
            tvHeart.text = "Intensità Battito & Scintillii: $p%"
            service?.synth?.heartIntensity = p / 100f
            prefs.edit().putInt("heart", p).apply()
        })

        btnCheckOta.setOnClickListener {
            btnCheckOta.isEnabled = false
            tvOtaStatus.text = "Controllo GitHub Releases in corso..."
            lifecycleScope.launch {
                val res = otaUpdater.checkForUpdate()
                btnCheckOta.isEnabled = true
                res.onSuccess { rel ->
                    if (rel == null) {
                        tvOtaStatus.text = "BioAura v${BuildConfig.VERSION_NAME} è già aggiornata."
                    } else {
                        pendingOtaRelease = rel
                        tvOtaStatus.text = "Nuova versione ${rel.tagName} trovata! Avvio download..."
                        otaProgress.visibility = View.VISIBLE
                        val dl = otaUpdater.downloadApk(rel) { pct ->
                            runOnUiThread { otaProgress.progress = pct }
                        }
                        dl.onSuccess { file ->
                            tvOtaStatus.text = "Download completato. Avvio installazione..."
                            installDownloadedApk(file)
                        }.onFailure { err ->
                            tvOtaStatus.text = "Errore download: ${err.message}"
                        }
                    }
                }.onFailure { err ->
                    tvOtaStatus.text = "Impossibile verificare OTA: ${err.message}"
                }
            }
        }

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(view)
            .setPositiveButton("Salva") { _, _ ->
                val mac = etMac.text.toString().trim().uppercase()
                if (mac.isNotEmpty()) prefs.edit().putString("ble_mac", mac).apply()
                binding.auraView.showMiniEcg = cbMiniEcg.isChecked
                prefs.edit().putBoolean("show_mini_ecg", cbMiniEcg.isChecked).apply()
            }
            .setNegativeButton("Chiudi", null)
            .show()
    }

    private fun checkOtaSilently() {
        lifecycleScope.launch {
            val res = otaUpdater.checkForUpdate()
            res.onSuccess { rel ->
                if (rel != null) {
                    pendingOtaRelease = rel
                    binding.tvOtaBanner.text = "Nuova versione ${rel.tagName} pronta per l'installazione OTA"
                    if (!isGalleryMode) {
                        binding.otaBanner.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun startOtaDownloadFlow(release: OtaReleaseInfo) {
        val prog = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            setPadding(48, 32, 48, 16)
        }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Download BioAura ${release.tagName}")
            .setMessage(release.releaseNotes.take(280))
            .setView(prog)
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            val dl = otaUpdater.downloadApk(release) { pct ->
                runOnUiThread { prog.progress = pct }
            }
            dlg.dismiss()
            dl.onSuccess { file ->
                installDownloadedApk(file)
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "Errore OTA: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun installDownloadedApk(apkFile: java.io.File) {
        if (!otaUpdater.canRequestPackageInstalls()) {
            Toast.makeText(this, "Abilita 'Installa app sconosciute' per BioAura e riprova", Toast.LENGTH_LONG).show()
            startActivity(otaUpdater.buildInstallPermissionIntent())
            return
        }
        otaUpdater.launchApkInstaller(apkFile)
    }

    private fun requestBlePermissionsAndConnect() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed.add(Manifest.permission.BLUETOOTH_SCAN)
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            connectBleNow()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun connectBleNow() {
        val mac = prefs.getString("ble_mac", AccyourateBleManager.DEFAULT_MAC) ?: AccyourateBleManager.DEFAULT_MAC
        service?.connectWearable(mac)
    }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }
        override fun onStartTrackingTouch(sb: SeekBar?) {}
        override fun onStopTrackingTouch(sb: SeekBar?) {}
    }

    override fun onDestroy() {
        if (isBound) {
            unbindService(serviceConn)
            isBound = false
        }
        super.onDestroy()
    }
}
