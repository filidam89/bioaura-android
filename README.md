# BioAura — Opera Biometrica Sonora (Android Preview)

App Android dedicata che trasforma in tempo reale i segnali fisiologici della fascia/maglietta **AccYouRate ACY3** in un'esperienza sonora binaurale unica e un'aura visiva generativa da galleria.

## Funzionalità Principali
- **Connessione BLE AccYouRate ACY3 (250 Hz)** con auto-riconnessione (`RX_3` ECG + Bioimpedenza respiratoria, `RX_4` Temperatura/Batteria, `RX_6` IMU 3-assi).
- **Audio Binaurale Live in Cuffia** (44.1 kHz, anche a schermo spento) con 4 atmosfere sonore: *Cattedrale*, *Abisso*, *Cristallo*, *Coro*.
- **Biofeedback Reale**: battito cardiaco (picchi R), HRV (RMSSD), onda respiratoria toracica, firma di bioimpedenza, temperatura cutanea e movimento IMU.
- **La Traccia (Memoria Collettiva)**: salva la firma armonica dei visitatori precedenti come eco riverberata persistente.
- **Modalità Demo**: 3 profili biometrici simulati per testare l'audio senza indossare la fascia.
- **Aggiornamenti OTA integrati**: scarica e installa le nuove versioni direttamente da GitHub Releases.

## Changelog / Novità
### v1.2.0 (2026-12-14)
- **Miglioramenti**: ogni battito cardiaco reale ora genera un arpeggio modale armonioso stile arpa/celesta riverberata + pulsazione calda ben udibile.
- **Correzioni bug**: filtro respiro a 2 poli (0,06–0,45 Hz) con isteresi dinamica per eliminare l'interferenza del battito cardiaco dal conteggio atti/min; firma armonica stabilizzata dopo i primi 4 secondi.

### v1.1.0 (2026-12-14)
- **Miglioramenti**: layout Galleria pulito e ordinato con supporto Edge-to-Edge Android 15/16, mini-ECG visibile sopra la card controlli, aura visiva organica multi-strato.
- **Correzioni bug**: DSP BPM/HRV portato alla matematica esatta dell'Holter (raffinamento locale picco R + mediana R-R), isteresi ±40 LSB per respiro stabile e firma armonica da bioimpedenza sbloccata su tutte le 7 tonalità.

### v1.0.0 (2026-12-14)
- **Novità**: prima release completa con motore audio binaurale 44.1 kHz, DSP ECG/HRV/Bioimpedenza 250 Hz, 4 atmosfere sonore, memoria collettiva *La Traccia*, visualizzatore 60 FPS con modalità *Galleria*, modalità Demo e sistema di aggiornamento OTA integrato via GitHub Releases.
