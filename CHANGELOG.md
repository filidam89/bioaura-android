# Changelog — BioAura (Android)

Tutte le novità, i miglioramenti e le correzioni di bug del progetto sono documentati in questo file.

---

## [1.2.0] - 2026-12-14

### Miglioramenti
- **Battito Cardiaco Armonioso & Udibile (`BinauralSynthEngine`)**: ogni battito reale ora genera una pulsazione calda e presente (fondamentale stile arpa bassa/violoncello + sub-armonico) abbinata a un **arpeggio modale vivo** (stile arpa/celesta riverberata con panning stereo alternato), così il cuore suona chiaramente a tempo in cuffia restando profondamente armonioso.

### Correzioni bug
- **Filtro Respiro a 2 Poli (0,06 – 0,45 Hz)**: corretto il taglio passa-basso del canale bioimpedenza (prima a ~1,6 Hz, che lasciava passare l'artefatto del battito cardiaco causando letture sovrastimate); aggiunta isteresi dinamica (20% dell'escursione toracica) per atti/min realmente affidabili.
- **Stabilizzazione Firma Armonica**: la firma da bioimpedenza ora si calibra e si blocca nei primi 4 secondi di connessione così la tonalità resta coerente per tutta la sessione senza saltare da una nota all'altra.

---

## [1.1.0] - 2026-12-14

### Miglioramenti
- **Interfaccia Galleria Ridisegnata & Edge-to-Edge (Android 15/16)**: gestiti correttamente gli inset della status bar e della barra di navigazione (nessuna sovrapposizione in alto/basso su Pixel), pannello inferiore galleggiante arrotondato e molto più ordinato, e tracciato ECG live ora visibile appena sopra la card controlli.
- **Aura Visiva Organica**: sostituito il profilo rigido a stella con 3 anelli armonici fluidi e stratificati che respirano dolcemente al centro dell'area utile.

### Correzioni bug
- **DSP ECG/HRV di grado Holter (`BioDspEngine`)**: portati i coefficienti esatti dell'Holter (derivata centrale a 2 campioni, lookahead 104 ms con raffinamento locale del picco R entro ±44 ms, mediana su 6 intervalli R-R per BPM stabile e filtro anti-artefatto su RMSSD).
- **Respiro & Firma Bioimpedenza**: aggiunta isteresi ±40 LSB sul passaggio per lo zero (come da calibrazione ACY3) per atti/min precisi e ricalibrata la distribuzione della firma armonica sulla baseline di bioimpedenza per evitare il blocco su `D3`.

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
