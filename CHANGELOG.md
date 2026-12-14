# Changelog — BioAura (Android)

Tutte le novità, i miglioramenti e le correzioni di bug del progetto sono documentati in questo file.

---

## [1.0.0] - 2026-12-14

### Novità
- **Prima release completa di BioAura (`com.bioaura.art`)**: anteprima mobile dell'opera d'arte biometrica sonora collegata in live alla fascia/maglietta **AccYouRate ACY3** via Bluetooth Low Energy.
- **Motore Audio Binaurale Nativo (`BinauralSynthEngine`)**: sintesi generativa stereo a 44.1 kHz su `AudioTrack` a bassa latenza con 4 atmosfere sonore selezionabili in tempo reale (*Cattedrale*, *Abisso*, *Cristallo*, *Coro*), riverbero stereo Schroeder/Freeverb, panning binaurale 3D e funzionamento continuo anche a schermo spento (`Foreground Service`).
- **Pipeline DSP Biometrica 250 Hz (`BioDspEngine`)**:
  - **ECG 24-bit** (Notch 50 Hz + Passa-Banda 0.5–38 Hz + Pan-Tompkins): ogni battito reale genera una pulsazione sub-armonica e scintillii armonici in sincronia; calcolo **HRV (RMSSD)** per biofeedback consonanza/tensione.
  - **Bioimpedenza Toracica (`RX_3`)**: estrazione della baseline corporea (firma armonica unica su 7 tonalità modali) e dell'onda respiratoria continua per modulare il filtro e il soffio d'aria.
  - **Temperatura cutanea (`RX_4`) e IMU 3-assi (`RX_6`)**: modulazione calore timbrico e velocità dell'orbita spaziale binaurale.
- **Memoria Collettiva "La Traccia"**: salvataggio persistente (fino a 5 tracce) della firma armonica di ogni visitatore, riprodotta come eco fantasma riverberata che si fonde con chi ascolta.
- **Interfaccia da Galleria + Modalità Demo**: visualizzatore generativo a 60 FPS (`AuraVisualizerView`), modalità *Galleria* fullscreen e 3 profili Demo (*Calmo*, *Emozionato*, *Meditativo*) per provare l'audio anche senza fascia indossata.
- **Aggiornamenti OTA integrati (`OtaUpdater`)**: controllo automatico all'avvio e manuale da `⚙ Impostazioni` tramite GitHub Releases (`filidam89/bioaura-android`), download diretto dell'APK con barra di avanzamento e avvio installazione in-place via `FileProvider`.
