# Prompt per ricostruire NardiTune da zero

Copia tutto il testo sotto la linea e incollalo a Claude Code in un repository vuoto.

---

Crea da zero un'app Android chiamata **NardiTune**: un lettore musicale per smartphone e per autoradio Android (unità Atoto, schermo largo). Tutta l'interfaccia è in **italiano**. Non posso compilare in locale: la compilazione avviene su GitHub Actions, quindi il codice deve compilare al primo colpo e va tenuto semplice dove possibile.

## 1. Stack e configurazione

- Kotlin 1.9.24, Android Gradle Plugin 8.5.2, KSP, Gradle wrapper. Progetto in sottocartella `android-music-player/` con `app/`.
- Package `com.napy.musicplayer`, minSdk 26, targetSdk/compileSdk 34, Java 17. Build release firmata con la chiave di debug, così l'APK è installabile.
- Jetpack Compose (BOM 2024.06.00), Material3, `material-icons-extended`, activity-compose, lifecycle-viewmodel-compose, lifecycle-runtime-compose.
- Media3 1.5.0: `exoplayer`, `session`, `common`, più il decoder FFmpeg `org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1` per WMA, APE, WavPack, DTS, TTA.
- Room 2.6.1 (con KSP), Coil compose 2.6.0.
- Rete: `eu.agno3.jcifs:jcifs-ng:2.1.10` (escludi il suo bouncycastle) + `org.bouncycastle:bcprov-jdk18on:1.78.1` + `org.slf4j:slf4j-nop:1.7.36` per SMB; `com.emc.ecs:nfs-client:1.0.3` per NFS.
- Icona adattiva vettoriale (sfondo e primo piano in `drawable/`, `mipmap-anydpi-v26/ic_launcher.xml`), tema scuro.
- Permessi: `READ_MEDIA_AUDIO`, `READ_EXTERNAL_STORAGE` (maxSdk 32), `MANAGE_EXTERNAL_STORAGE` (accesso a tutti i file, per scansione, USB e destinazioni di copia), `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE` e `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `POST_NOTIFICATIONS`, `WAKE_LOCK`.
- Struttura sorgenti:
  - `MusicApp.kt`
  - `data/LibraryDb.kt`, `data/Scanner.kt`
  - `playback/PlaybackService.kt`, `playback/SpectrumProcessor.kt`
  - `sync/Smb.kt`, `sync/Nfs.kt`, `sync/SmbSync.kt`, `sync/SyncModel.kt`, `sync/SyncService.kt`
  - `ui/MainActivity.kt`, `ui/MainViewModel.kt`, `ui/Screens.kt`, `ui/Spectrum.kt`, `ui/SyncDialog.kt`, `ui/ArtFetcher.kt`, `ui/Theme.kt`

## 2. Libreria locale

- **Indicizzatore proprio: NON usare MediaStore.** Scansiona il filesystem con `java.io.File` (memoria interna, USB e SD sotto `/storage`) cercando tutti i formati audio: mp3, flac, ogg, oga, opus, m4a, m4b, aac, wav, wma, ape, aif, aiff, mka, wv, mp2, mpc, tta, dsf, mid, midi, amr e simili.
- I tag si leggono con `MediaMetadataRetriever`: titolo, artista, album, traccia, durata, anno. Se mancano, ripiega sul nome del file e della cartella.
- I dati stanno in un database Room nello storage privato dell'app (tabelle brani e cartelle). L'id di un brano locale è l'hash positivo del percorso.
- **Whitelist "solo queste cartelle"**: l'utente sceglie le cartelle da includere, e solo quelle vengono indicizzate.
- **La scansione è manuale** (pulsante "Scansiona"), tranne al primissimo avvio, quando parte da sola. Una scansione successiva è incrementale: aggiunge i nuovi file, aggiorna quelli cambiati e rimuove i mancanti.
- **Avanzamento della scansione in un banner ben visibile**, in tre fasi:
  1. "Ricerca dei file audio" con contatore grande "N brani trovati" e barra indeterminata (aggiornamento ogni 25 file);
  2. "Lettura dei tag" con "n di N brani letti" e barra determinata;
  3. "Aggiornamento libreria".
- Il flusso dei permessi all'avvio chiede l'accesso a tutti i file e le notifiche.
- L'app ricorda l'ultimo brano e la posizione (salvataggio in `onPause`) e li ripristina all'avvio.

## 3. Navigazione e interfaccia

L'utente vuole **grafica dettagliata e accattivante**: tema scuro, gradienti, accenti ciano/viola, ombre, angoli arrotondati, animazioni fluide. Tutti i grafici (se ne usi) devono avere scale 10 min / 30 min / 1 ora / 12 ore / 1 giorno / tutto e tooltip dei dati al passaggio del mouse. Questo non vale per l'analizzatore di spettro in tempo reale.

Tre modalità di navigazione della libreria:
- **Cartelle**: albero di cartelle navigabile con copertina grande per ogni cartella, breadcrumb e indicazione del numero di brani.
- **Artisti**: elenco con copertina, poi i suoi album, poi i brani.
- **Album**: griglia di copertine, poi i brani.

Altre funzioni:
- **Ricerca** (scheda "Cerca") con selezione dell'ambito (tutto / brani / artisti / album / cartelle).
- **Mini-player** sempre visibile in basso (copertina, titolo, artista, precedente/play/successivo, barra sottile di avanzamento). Toccandolo si apre il **player a schermo intero**, che si chiude con la freccia verso il basso o con il tasto indietro.
- **Player a schermo intero** responsivo: layout verticale per telefono, orizzontale con copertina a sinistra e controlli a destra per schermi larghi.
- Nel player: copertina grande, titolo/artista/album con numero traccia, formato, barra di avanzamento con seek, tempo trascorso e totale, spettro.
- **Layout per schermo largo (autoradio orizzontale)**: se la larghezza e' >= 600 dp e > 1,3 x l'altezza (e i permessi sono concessi e la libreria non e' vuota), lo schermo si divide in due colonne a tutta altezza:
  - **sinistra (40%)**: testata compatta (titolo "NardiTune" a 20 sp su una riga e tre pulsanti tondi da 40 dp: cartelle da scansionare, rete, aggiorna), banner di scansione, schede Cartelle/Cerca, selettore Cartelle/Artisti/Album (versione compatta: testo su una riga, margini ridotti, "Comprimi tutto" come icona `UnfoldLess` invece del testo, che nella colonna stretta andrebbe a capo una lettera per riga) e, in fondo, il mini-player in versione compatta (copertina e titoli sopra, tre pulsanti sotto);
  - **destra (60%)**: solo l'elenco (albero o risultati), con i contenuti ritagliati ai bordi del pannello.
  - Il player a schermo intero NON e' mai incorporato nelle colonne: si apre solo dal mini-player, sopra a tutto, come in verticale.
  - In verticale la schermata e' una colonna unica: testata, schede, elenco, mini-player.
- **Tasti di navigazione, 4 pulsanti con icone precise**:
  - ⏮ `Icons.Rounded.SkipPrevious` (con la tacca) = **cartella precedente**
  - ⏪ `Icons.Rounded.FastRewind` = **brano precedente**
  - ⏩ `Icons.Rounded.FastForward` = **brano successivo**
  - ⏭ `Icons.Rounded.SkipNext` (con la tacca) = **cartella successiva**

### Coda e salti cartella
- Quando si tocca un brano (nell'albero o nei risultati della ricerca) la coda di riproduzione e' **l'intera libreria ordinata per cartella**, con partenza dal brano scelto (oppure solo l'artista o l'album se si arriva da quelle viste). Cosi' i tasti cartella precedente/successiva funzionano sempre, anche per un brano trovato con la ricerca.
- I salti cartella cercano nella coda il primo brano di una cartella diversa (avanti) o l'inizio della cartella precedente (indietro), usando il campo extra `folder` dei metadati.

### Copertine (`ArtFetcher`, fetcher Coil personalizzato)

Chiave `ArtKey(uri, path, artist, album, title, dir)`. Ordine di ricerca:
1. cache su disco;
2. se la chiave ha una cartella: immagine nella cartella, con nomi preferiti `cover`, `folder`, `front`, `albumart`, `album`, `artwork`, `thumb` (jpg/jpeg/png/webp), poi una qualunque immagine, mettendo per ultime quelle con nomi come back/retro/rear/disc/cd/inlay/tray;
3. copertina incorporata nel tag (saltata per uri `smb:` e `nfs:`);
4. immagine nella cartella del file;
5. ricerca online (API iTunes), salvata in cache.

Regole:
- Ogni cartella di album contiene un'immagine di copertina: se non c'è un'immagine incorporata, usa quella.
- La cartella di un artista contiene le cartelle degli album e un'immagine dell'artista da usare per l'artista; se manca, usa la copertina del primo album.

## 4. Riproduzione

- `PlaybackService` come `MediaSessionService` Media3 in primo piano, con notifica media, controlli di blocco schermo e Bluetooth/volante.
- ExoPlayer con tutti i renderer, incluso FFmpeg (`DefaultRenderersFactory` con `EXTENSION_RENDERER_MODE_PREFER`). Il DataSource è uno `SchemeDataSource` che instrada `smb://` → `SmbDataSource`, `nfs://` → `NfsDataSource`, tutto il resto → `DefaultDataSource`.
- Gapless, gestione dell'audio focus, pausa quando si scollegano le cuffie.

### Analizzatore di spettro a 20 bande

- Un `AudioProcessor` personalizzato (`SpectrumProcessor`) inserito nella catena audio di ExoPlayer. Fa una FFT sui campioni PCM e produce 20 bande logaritmiche (circa 40 Hz–16 kHz).
- Una coda temporizzata ritarda la visualizzazione per **sincronizzarla con l'audio realmente emesso**. Il ritardo si regola in modo fine (secondi o ms), per compensare la latenza di Bluetooth o autoradio.
- Disegno in Compose: 20 barre con gradiente, picchi che ricadono lentamente e smussamento. Si vede nel player, e sul display largo ha più spazio.

## 5. Sorgenti di rete (sola lettura)

Finestra "Cartelle di rete" con **pulsante "?" di aiuto** che apre una guida completa e comprensibile (Samba e NFS, porte, permessi, errori tipici, come risolverli).

### SMB (jcifs-ng)
- Prima del contesto, sostituisci il provider "BC" di Android con `BouncyCastleProvider` completo, perché serve MD4 per NTLM.
- Timeout 15–30 s; `dfs.disabled=true`; `ipcSigningEnforced=false`.
- Senza utente prova prima l'accesso anonimo e poi l'utente GUEST (guest ok di Samba, moOde, Windows).
- Navigatore di server → condivisioni (escludi quelle che finiscono per `$`) → cartelle (escludi nomi nascosti con `.`, `@`, `#`, `$`).
- Campo percorso diretto: accetta `smb://host/share/a/b`, `\\host\share\a`, `host/share/a`.
- Messaggi d'errore completi (tipo + cause).

### NFS (solo v3, client Java puro)
- `Nfs3(host, export, CredentialUnix(0, 0, null), 3)` e `Nfs3File`. Lettura con `NfsFileInputStream` + skip per il seek.
- L'elenco degli export lo fai con RPC proprio: portmapper TCP 111 `GETPORT` per mountd (100005 v3), poi MOUNT `EXPORT` (procedura 5).
- Nell'aiuto spiega che il server deve permettere le porte non privilegiate (`insecure`), che la squash può bloccare, e che serve NFSv3.
- Il `NfsDataSource` risolve la sorgente dall'host e dal prefisso di export più lungo contenuto nel percorso dell'uri.

### Scoperta e indicizzazione
- Pulsante "Cerca server nella rete": scansiona la /24 di ogni interfaccia attiva sulla porta 445 (SMB) o 2049 (NFS), con 48 thread e timeout 700 ms, e mostra chip cliccabili con IP e nome.
- Tipo di sorgente scelto con FilterChip SMB/NFS. Le sorgenti si salvano in JSON (host, share/export, percorso, utente, password, dominio, `proto`, opzione "copia in locale").
- I brani di rete vanno nel database con **id negativo** (SHA-1 dell'uri) e uri `smb://` o `nfs://`. Compaiono sotto una cartella virtuale `☁ etichetta`. Mentre indicizzi mostra il contatore "N brani trovati".
- Sia SMB sia NFS: **sola lettura sulla rete, non scrivere mai sul server**.

### Copia in locale
- Una sorgente può essere copiata sul dispositivo, in un `SyncService` in primo piano con notifica e avanzamento (file, byte, brani trovati). Salta quello che già esiste (confronto dimensione/data).
- **Scelta della destinazione**: riquadro "Dove salvare le copie", sempre visibile, con:
  - chip "Musica (memoria interna)" (predefinita, tramite MediaStore in `Music/<sottocartella>/<etichetta>/...`);
  - chip per ogni volume USB/SD trovato (figli di `/storage` e `/mnt/media_rw`, escludendo `emulated` e `self`);
  - "Altra cartella…" con un selettore di cartelle;
  - campo "Sottocartella" (vuoto = direttamente in Musica);
  - riga "Destinazione: …" e una nota sull'USB.
- Per le radici esterne scrivi con `java.io.File` in un file `.part` e poi rinomina. Serve il permesso di tutti i file e un volume scrivibile (FAT32/exFAT sì; NTFS spesso solo in lettura): in caso di errore mostra un messaggio chiaro.
- **Selettore cartella** (`FolderPickDialog`): elenco dei punti di partenza ("Memoria interna", i volumi, radici `/storage`, `/mnt/media_rw`, `/mnt`), navigazione dentro le sottocartelle, messaggio rosso se la cartella non si può leggere (probabile permesso mancante), pulsante "Usa questa cartella" attivo solo con una cartella valida.

## 6. Build e CI (GitHub Actions)

File `.github/workflows/android-music-player.yml`, workflow "Build NardiTune APK":
- trigger: push sui percorsi `android-music-player/**` e sul workflow stesso, più `workflow_dispatch`; `permissions: contents: write`;
- Ubuntu, Temurin 17, accetta le licenze SDK, `gradle/actions/setup-gradle@v4`;
- compila con `set -o pipefail; ./gradlew assembleRelease --no-daemon 2>&1 | tee build.log`;
- **se fallisce**, estrae le righe `e: `, `error:`, `FAILED`, `What went wrong` (con 4 righe di contesto, massimo 150) in `errors.txt` e le pubblica con push forzato su un ramo orfano `ci-log`, così posso leggere gli errori senza accesso alle API;
- carica l'APK come artifact;
- **su push**, crea una prerelease `narditune-build-<run_number>` con `NardiTune.apk` allegato.

## 7. Trappole note del codice (evitale)

- Un `Text` senza `maxLines`/`softWrap = false` in una riga stretta va a capo lettera per lettera e gonfia l'altezza della riga: nelle colonne strette usa icone al posto del testo lungo o impedisci l'a-capo.
- I contenitori scorrevoli (LazyColumn) non ritagliano sull'asse trasversale: se disegni con `drawBehind` o hai figli che sbordano, aggiungi `clipToBounds()` al pannello.

- Un `/*` dentro un commento KDoc apre un commento annidato: non scriverlo.
- In Compose le funzioni locali vanno dichiarate **prima** dell'uso (per esempio `persist()` prima dei dialoghi che la chiamano).
- Non esiste un compilatore locale: tieni gli import espliciti, evita API sperimentali non necessarie e controlla i tipi nulli.

## 8. Come lavorare

1. Crea prima Gradle, manifest, tema e un'activity vuota; fai passare la CI.
2. Aggiungi dati e scanner, poi le schermate della libreria, poi il player e il servizio.
3. Aggiungi spettro, copertine, ricerca.
4. Infine rete (SMB, poi NFS), aiuto, copia in locale.
5. Dopo ogni passo fai commit e push e controlla l'esito della build (tag `narditune-build-N` oppure `ci-log/errors.txt`) prima di andare avanti.
