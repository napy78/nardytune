# NardiTune

Lettore musicale Android per telefono e autoradio (Atoto), in Kotlin + Jetpack Compose + Media3/ExoPlayer + Room.
Interfaccia in italiano, tema scuro.

## Funzioni
- **Tutti i formati**: MP3, AAC/M4A, FLAC, OGG/Opus, WAV, MIDI, AMR... nativi; WMA, APE, WavPack, DTS, TTA, ecc. tramite il decoder FFmpeg.
- **Indicizzatore proprio** (senza MediaStore): scansiona il filesystem (memoria interna, USB, SD) e salva tutto in un database Room nello storage privato.
  Scansione manuale (tranne al primo avvio), incrementale, con banner di avanzamento: "N brani trovati", poi "n di N brani letti".
- **Cartelle incluse**: si scelgono le sole cartelle da indicizzare (whitelist).
- **Navigazione**: Cartelle (albero con copertine), Artisti, Album, e ricerca con scelta dell'ambito.
- **Copertine**: immagine incorporata nel tag, altrimenti immagine nella cartella (`cover`, `folder`, `front`...), per gli artisti la prima copertina d'album; in ultimo ricerca online.
- **Player a schermo intero**: copertina, titolo/artista/album, seek, **analizzatore di spettro a 20 bande** sincronizzato con l'audio (ritardo regolabile),
  e 6 tasti di salto: artista, cartella e brano, avanti e indietro (dall'esterno verso il centro: ⏮ artista, ⏮ cartella, ⏪ brano, ⏩ brano, ⏭ cartella, ⏭ artista).
  La libreria sta in RAM e al player va solo la cartella corrente con le due vicine (avvio immediato anche con migliaia di brani); i salti cartella/artista funzionano sempre, anche per un brano scelto dalla ricerca.
- **Schermo largo (autoradio, orizzontale)**: a sinistra testata, schede Cartelle/Cerca, Cartelle/Artisti/Album e mini-player; a destra l'elenco a tutta altezza.
  Il player a schermo pieno si apre toccando il mini-player e si chiude con la freccia in alto (o indietro), come in verticale.
- Riprende dall'ultimo brano e dall'ultima posizione. Riproduzione in background con notifica, lockscreen e cuffie.

## Cartelle di rete (sola lettura)
Dal pulsante nuvola in alto (con pulsante "?" di aiuto):
- **SMB (Samba)**: jcifs-ng; utente/password/dominio oppure ospite; navigazione server → condivisioni → cartelle; percorso diretto.
- **NFS (v3)**: client Java puro; elenco degli export via RPC; serve un server che accetti porte non privilegiate.
- **Cerca server nella rete**: scansione della sottorete /24 sulle porte 445 (SMB) e 2049 (NFS).
- Per ogni cartella: **solo archivio remoto** (streaming, compare come "☁ nome") oppure **copia in locale**.
- **Destinazione della copia** a scelta: Musica (memoria interna, predefinita), volume USB/SD, o qualunque cartella (selettore di cartelle), con sottocartella.
  Sulle memorie esterne serve l'accesso a tutti i file e un volume scrivibile (FAT32/exFAT; NTFS spesso solo lettura).
- Sul server si fa solo lettura: niente viene mai cancellato o modificato.

## Build
- Android Studio: apri la cartella `android-music-player` e premi Run.
- Da riga di comando (serve Android SDK): `./gradlew assembleRelease` -> `app/build/outputs/apk/release/`
- GitHub Actions: il workflow `Build NardiTune APK` compila a ogni push e pubblica la prerelease `narditune-build-<n>` con `NardiTune.apk`.
  Se la build fallisce, gli errori finiscono nel file `errors.txt` del ramo `ci-log`.

## Ricostruire l'app
Il file [`PROMPT_RICOSTRUZIONE.md`](PROMPT_RICOSTRUZIONE.md) contiene un prompt dettagliato per rifarla da zero.
