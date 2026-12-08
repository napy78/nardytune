package com.napy.musicplayer.ui

import android.app.Application
import android.content.ComponentName
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.napy.musicplayer.MusicApp
import com.napy.musicplayer.data.Included
import com.napy.musicplayer.data.PickFolder
import com.napy.musicplayer.data.Folder
import com.napy.musicplayer.data.Scanner
import com.napy.musicplayer.data.Track
import com.napy.musicplayer.playback.PlaybackService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class PlayerUi(
    val hasMedia: Boolean = false,
    val playing: Boolean = false,
    val mediaId: String = "",
    val uri: String = "",
    val path: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val format: String = "",
    val durationMs: Long = 0,
    val positionMs: Long = 0,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val trackNo: Int = 0,
    val trackTotal: Int = 0
)

sealed interface TreeNode { val key: String; val depth: Int }
data class FolderNode(val folder: Folder, override val depth: Int, val open: Boolean, val sub: String = "") : TreeNode {
    override val key get() = "f" + folder.path
}
data class TrackNode(val track: Track, override val depth: Int, val group: String = "") : TreeNode {
    override val key get() = "t" + track.id
}

data class ScanUi(val running: Boolean = false, val message: String = "", val phase: Int = 0, val n: Int = 0, val total: Int = 0)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val db = (app as MusicApp).db
    private val dao = db.dao()
    private val scanner = Scanner(app, db)
    private var controller: MediaController? = null
    private val prefs = app.getSharedPreferences("player", android.content.Context.MODE_PRIVATE)
    private var scope: String = prefs.getString("scope", "lib") ?: "lib"   // da dove e' stata creata la coda di riproduzione

    // ---------- libreria ----------
    /** Cartelle aperte nell'albero. */
    val expanded = MutableStateFlow<Set<String>>(prefs.getStringSet("open", emptySet())?.toSet() ?: emptySet())
    private val expandedTracks = expanded.flatMapLatest { dao.tracksInFolders(it.toList()) }

    /** Albero appiattito (solo righe visibili), pronto per una LazyColumn. */
    /** Modo di navigazione: 0 cartelle, 1 artisti, 2 album. */
    val browseMode = MutableStateFlow(prefs.getInt("browse", 0))
    val tree: StateFlow<List<TreeNode>> = browseMode.flatMapLatest { m ->
        if (m == 0) combine(dao.allFolders(), expanded, expandedTracks) { f, e, t -> buildTree(f, e, t) }
        else combine(dao.allTracksFlow(), expanded) { all, e -> buildGroupTree(m, all, e) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val trackCount = dao.trackCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Emesso quando parte una riproduzione: la UI passa al player a tutto schermo. */
    val openPlayer = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private fun buildTree(folders: List<Folder>, open: Set<String>, tracks: List<Track>): List<TreeNode> {
        val kids = folders.groupBy { it.parent }.mapValues { (_, v) -> v.sortedBy { it.name.lowercase() } }
        val byFolder = tracks.groupBy { it.folder }
        val out = ArrayList<TreeNode>()
        fun emit(f: Folder, depth: Int) {
            val isOpen = f.path in open
            out += FolderNode(f, depth, isOpen)
            if (isOpen) {
                for (k in kids[f.path].orEmpty()) emit(k, depth + 1)
                for (t in byFolder[f.path].orEmpty()) out += TrackNode(t, depth + 1)
            }
        }
        val tops = kids[""].orEmpty()
        // memoria del telefono: salta i livelli "di passaggio" (es. /storage/emulated/0) senza brani
        for (t in tops.filter { !it.path.startsWith(com.napy.musicplayer.sync.REMOTE_ROOT) }) {
            var cur = t
            while (cur.ownCount == 0) {
                val k = kids[cur.path]
                if (k != null && k.size == 1) cur = k[0] else break
            }
            val sub = kids[cur.path].orEmpty()
            if (sub.isEmpty()) emit(cur, 0) else sub.forEach { emit(it, 0) }
        }
        // archivi remoti (rete): sempre visibili come cartelle di primo livello
        for (t in tops.filter { it.path.startsWith(com.napy.musicplayer.sync.REMOTE_ROOT) }) emit(t, 0)
        return out
    }

    private fun artistOf(t: Track) = t.artist.trim()
    private fun albumOf(t: Track) = t.album.trim().ifBlank { t.folder.substringAfterLast('/') }

    private fun group(key: String, name: String, ts: List<Track>): Folder {
        val rep = ts.firstOrNull { it.album.isNotBlank() } ?: ts.first()
        return Folder(key, "", name, ts.size, 0, rep.uri, rep.path, rep.artist, rep.album, rep.title)
    }

    private val byFolderName = compareBy<Track>({ it.folder.lowercase() }, { it.fileName.lowercase() })

    /** Albero per artisti (artista > album > brani) o per album (album > brani), pronto per la LazyColumn. */
    private fun buildGroupTree(mode: Int, all: List<Track>, open: Set<String>): List<TreeNode> {
        val out = ArrayList<TreeNode>()
        if (mode == 1) {
            val byArtist = all.groupBy { artistOf(it) }.toSortedMap(compareBy<String> { it.isEmpty() }.thenBy { it.lowercase() })
            for ((a, ts) in byArtist) {
                val ak = "ar:$a"
                val isOpen = ak in open
                out += FolderNode(group(ak, a.ifEmpty { "Artista sconosciuto" }, ts), 0, isOpen)
                if (!isOpen) continue
                val byAlbum = ts.groupBy { albumOf(it) }.toSortedMap(compareBy<String> { it.lowercase() })
                for ((al, ats) in byAlbum) {
                    val bk = "al:$a\u0001$al"
                    val o2 = bk in open
                    out += FolderNode(group(bk, al, ats), 1, o2)
                    if (o2) for (t in ats.sortedWith(byFolderName)) out += TrackNode(t, 2, ak)
                }
            }
        } else {
            val byAlbum = all.groupBy { albumOf(it) }.toSortedMap(compareBy<String> { it.lowercase() })
            for ((al, ts) in byAlbum) {
                val bk = "ab:$al"
                val isOpen = bk in open
                val artists = ts.map { artistOf(it) }.filter { it.isNotEmpty() }.distinct()
                val sub = when { artists.isEmpty() -> ""; artists.size == 1 -> artists[0]; else -> "Artisti vari" }
                out += FolderNode(group(bk, al, ts), 0, isOpen, sub)
                if (isOpen) for (t in ts.sortedWith(byFolderName)) out += TrackNode(t, 1, bk)
            }
        }
        return out
    }

    /** Ricostruisce la coda di riproduzione a partire dall'origine (libreria intera, artista, album). */
    private fun queueFor(all: List<Track>, scope: String): List<Track> = when {
        scope.startsWith("ar:") -> {
            val a = scope.substring(3)
            all.filter { artistOf(it) == a }.sortedWith(compareBy<Track>({ albumOf(it).lowercase() }, { it.folder.lowercase() }, { it.fileName.lowercase() }))
        }
        scope.startsWith("al:") -> {
            val parts = scope.substring(3).split('\u0001', limit = 2)
            all.filter { artistOf(it) == parts.getOrElse(0) { "" } && albumOf(it) == parts.getOrElse(1) { "" } }.sortedWith(byFolderName)
        }
        scope.startsWith("ab:") -> {
            val al = scope.substring(3)
            all.filter { albumOf(it) == al }.sortedWith(byFolderName)
        }
        else -> all
    }

    // ---------- cartelle da scansionare ----------
    /** Cartelle scelte per la scansione; vuoto = tutta la memoria. */
    val included = dao.included().map { l -> l.map { it.path } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Elenco completo delle cartelle del telefono per il selettore (null = in caricamento). */
    val pickList = MutableStateFlow<List<PickFolder>?>(null)

    fun loadPickList() {
        viewModelScope.launch { pickList.value = null; pickList.value = scanner.listAllFolders() }
    }

    fun saveIncluded(paths: Set<String>) {
        viewModelScope.launch {
            dao.clearIncluded()
            dao.insertIncluded(paths.map { Included(it) })
            expanded.value = emptySet()
            rescan()
        }
    }

    fun toggleFolder(path: String) { expanded.update { if (path in it) it - path else it + path } }
    fun collapseAll() { expanded.value = emptySet() }

    val query = MutableStateFlow("")
    val searchMode = MutableStateFlow(0)   // 0 tutto, 1 brano, 2 artista, 3 disco
    val searchResults = kotlinx.coroutines.flow.combine(query.debounce(150), searchMode) { q, m -> q.trim() to m }
        .flatMapLatest { (q, m) -> dao.search(q, m) }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList<Track>())

    init {
        // ricorda cartelle aperte e modo di navigazione
        viewModelScope.launch { expanded.drop(1).collect { prefs.edit().putStringSet("open", it).apply() } }
        viewModelScope.launch { browseMode.drop(1).collect { prefs.edit().putInt("browse", it).apply() } }
        // a fine sincronizzazione di rete aggiorna la libreria
        viewModelScope.launch {
            com.napy.musicplayer.sync.SyncBus.state.map { it.running }.distinctUntilChanged()
                .drop(1).filter { !it }.collect { rescan() }
        }
    }

    private val _scan = MutableStateFlow(ScanUi())
    val scan = _scan.asStateFlow()

    // ---------- player ----------
    private val _ui = MutableStateFlow(PlayerUi())
    val ui = _ui.asStateFlow()

    init {
        // libreria in RAM: si aggiorna da sola a ogni modifica del database
        viewModelScope.launch {
            dao.allTracksFlow().debounce(400).map { all ->
                val sorted = all.sortedWith(byFolderName)
                sorted to all.map { it.artist.trim() }.filter { it.isNotEmpty() }.distinct()
                    .sortedWith(compareBy<String> { it.lowercase() }.thenBy { it })
            }.flowOn(Dispatchers.Default).collect { (l, a) -> lib = l; artists = a }
        }
        connectPlayer()
        viewModelScope.launch {
            var tick = 0
            while (true) {
                delay(400)
                val c = controller ?: continue
                if (c.isPlaying) {
                    _ui.update { it.copy(positionMs = c.currentPosition) }
                    if (++tick % 12 == 0) saveState()   // ogni ~5 s ricorda la posizione
                }
            }
        }
    }

    /** Memorizza brano, posizione e origine della coda, per riprendere da dove eri rimasto. */
    fun saveState() {
        val c = controller ?: return
        val id = c.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        prefs.edit().putLong("id", id).putLong("pos", c.currentPosition).putString("scope", scope).apply()
    }

    /** All'avvio, se non sta gia' suonando nulla, ripristina l'ultimo brano e la posizione (in pausa). */
    private fun restoreLast(c: MediaController) {
        val id = prefs.getLong("id", -1L)
        if (id == -1L || c.mediaItemCount > 0) return
        val pos = prefs.getLong("pos", 0L)
        viewModelScope.launch {
            val sc = scope
            val q = kotlinx.coroutines.withContext(Dispatchers.Default) { queueFor(library(), sc) }
            val i = q.indexOfFirst { it.id == id }
            if (i < 0 || c.mediaItemCount > 0) return@launch
            c.shuffleModeEnabled = false
            startQueue(c, q, i, pos)
            c.prepare()
        }
    }

    /** Scansione automatica solo la prima volta (database vuoto); poi si lancia a mano. */
    fun scanIfEmpty() {
        viewModelScope.launch { if (dao.trackCount().first() == 0) rescan() }
    }

    fun rescan() {
        if (_scan.value.running) return
        viewModelScope.launch {
            _scan.value = ScanUi(true, "Scansione...")
            val r = runCatching { scanner.scan { ph, n, t ->
                _scan.value = ScanUi(true, when (ph) { 0 -> "$n brani trovati..."; 1 -> "Lettura tag: $n / $t"; else -> "Pulizia..." }, ph, n, t)
            } }
            r.onSuccess {
                _scan.value = ScanUi(false, "+${it.added}  -${it.removed}  (${it.total} totali)")
            }.onFailure { _scan.value = ScanUi(false, "Errore: ${it.message}") }
        }
    }

    // ---------- riproduzione ----------
    private fun connectPlayer() {
        val app = getApplication<Application>()
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val f = MediaController.Builder(app, token).buildAsync()
        f.addListener({
            val c = runCatching { f.get() }.getOrNull() ?: return@addListener
            controller = c
            restoreLast(c)
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refresh()
            })
            refresh()
        }, ContextCompat.getMainExecutor(app))
    }

    private fun refresh() {
        val c = controller ?: return
        val item = c.currentMediaItem
        val md = item?.mediaMetadata
        var no = 0; var total = 0
        if (item != null && c.mediaItemCount > 0) {
            val cur = c.currentMediaItemIndex
            val f = folderOf(c, cur)
            var s = cur; while (s > 0 && folderOf(c, s - 1) == f) s--
            var e = cur; while (e < c.mediaItemCount - 1 && folderOf(c, e + 1) == f) e++
            no = cur - s + 1; total = e - s + 1
        }
        _ui.value = PlayerUi(
            trackNo = no, trackTotal = total,
            hasMedia = item != null,
            playing = c.isPlaying,
            mediaId = item?.mediaId ?: "",
            uri = item?.localConfiguration?.uri?.toString() ?: "",
            path = md?.extras?.getString("path") ?: "",
            title = md?.title?.toString() ?: "",
            artist = md?.artist?.toString() ?: "",
            album = md?.albumTitle?.toString() ?: "",
            format = md?.extras?.getString("fmt") ?: "",
            durationMs = if (c.duration == C.TIME_UNSET) 0 else c.duration,
            positionMs = c.currentPosition,
            shuffle = c.shuffleModeEnabled,
            repeat = c.repeatMode
        )
        saveState()
    }

    private fun Track.toItem() = MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist.ifBlank { null })
                .setAlbumTitle(album.ifBlank { null })
                .setArtworkUri(android.net.Uri.parse("content://media/external/audio/albumart/$albumId"))
                .setExtras(Bundle().apply {
                    putString("fmt", fileName.substringAfterLast('.', "").uppercase())
                    putString("path", path)
                    putString("folder", folder)
                })
                .build()
        ).build()

    // ---------- coda: la libreria sta in RAM, il player riceve solo una finestra di cartelle ----------
    /** Tutta la libreria in RAM, ordinata per cartella e nome file. */
    @Volatile private var lib: List<Track> = emptyList()
    /** Artisti in ordine alfabetico (per i tasti artista avanti/indietro). */
    @Volatile private var artists: List<String> = emptyList()
    /** Coda logica corrente (intera libreria, un artista o un album). */
    private var order: List<Track> = emptyList()
    /** Il player contiene order[wLo, wHi): cartella precedente + corrente + successiva. */
    private var wLo = 0
    private var wHi = 0
    private var fillJob: kotlinx.coroutines.Job? = null

    private suspend fun library(): List<Track> {
        if (lib.isEmpty()) {
            val l = dao.allTracksOrdered()
            artists = l.map { it.artist.trim() }.filter { it.isNotEmpty() }.distinct()
                .sortedWith(compareBy<String> { it.lowercase() }.thenBy { it })
            lib = l
        }
        return lib
    }

    private fun runStart(i: Int): Int { var k = i; while (k > 0 && order[k - 1].folder == order[i].folder) k--; return k }
    private fun runEnd(i: Int): Int { var k = i + 1; while (k < order.size && order[k].folder == order[i].folder) k++; return k }

    /** Mette subito nel player la cartella del brano `start` con la precedente e la successiva (poi il resto arriva in background). */
    private fun setWindow(c: MediaController, start: Int, pos: Long) {
        fillJob?.cancel()
        val cs = runStart(start)
        wLo = if (cs > 0) runStart(cs - 1) else 0
        val ce = runEnd(start)
        wHi = if (ce < order.size) runEnd(ce) else ce
        c.setMediaItems(order.subList(wLo, wHi).map { it.toItem() }, start - wLo, pos)
    }

    /** Aggiunge in background tutto il resto della coda (serve per shuffle e per cartelle enormi). */
    private fun completeWindow(c: MediaController) {
        if (wLo == 0 && wHi == order.size) return
        fillJob?.cancel()
        val o = order
        fillJob = viewModelScope.launch {
            val chunk = 400
            while (wHi < o.size) {
                val e = minOf(wHi + chunk, o.size)
                val items = kotlinx.coroutines.withContext(Dispatchers.Default) { o.subList(wHi, e).map { it.toItem() } }
                c.addMediaItems(items); wHi = e
            }
            while (wLo > 0) {
                val st = maxOf(0, wLo - chunk)
                val items = kotlinx.coroutines.withContext(Dispatchers.Default) { o.subList(st, wLo).map { it.toItem() } }
                c.addMediaItems(0, items); wLo = st
            }
        }
    }

    private fun startQueue(c: MediaController, q: List<Track>, start: Int, pos: Long = 0L) {
        order = q
        setWindow(c, start.coerceIn(0, q.size - 1), pos)
        completeWindow(c)
    }

    fun play(tracks: List<Track>, index: Int, shuffle: Boolean = false) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        c.shuffleModeEnabled = shuffle
        startQueue(c, tracks, if (shuffle) tracks.indices.random() else index)
        c.prepare()
        c.play()
        openPlayer.tryEmit(Unit)
    }

    /**
     * Tocco su un brano: la coda logica e' l'intera libreria (o l'artista/album di origine), in RAM;
     * al player va solo la cartella del brano con le due vicine, quindi si parte subito.
     */
    fun playFromTree(t: Track, group: String = "") {
        viewModelScope.launch {
            scope = group.ifEmpty { "lib" }
            val sc = scope
            val q = kotlinx.coroutines.withContext(Dispatchers.Default) { queueFor(library(), sc) }
            play(q, q.indexOfFirst { it.id == t.id }.coerceAtLeast(0))
        }
    }

    /** Riproduce un artista o un album dall'inizio. */
    fun playScope(group: String) {
        viewModelScope.launch {
            scope = group
            val q = kotlinx.coroutines.withContext(Dispatchers.Default) { queueFor(library(), group) }
            play(q, 0)
        }
    }

    fun playFolder(path: String, shuffle: Boolean) {
        viewModelScope.launch {
            scope = "lib"
            if (shuffle) { play(dao.tracksRecursive(path), 0, true); return@launch }
            val all = library()
            val first = all.indexOfFirst { it.folder == path || it.folder.startsWith("$path/") }
            if (first >= 0) play(all, first) else play(dao.tracksRecursive(path), 0)
        }
    }

    /** Verifica che la coda logica corrisponda al player; se l'app e' stata riaperta la ricostruisce. */
    private suspend fun syncOrder(c: MediaController): Boolean {
        val id = c.currentMediaItem?.mediaId?.toLongOrNull() ?: return false
        val wi = wLo + c.currentMediaItemIndex
        if (wi in order.indices && order[wi].id == id) return true
        val sc = scope
        val q = kotlinx.coroutines.withContext(Dispatchers.Default) { queueFor(library(), sc) }
        val i = q.indexOfFirst { it.id == id }
        if (i < 0) return false
        startQueue(c, q, i, c.currentPosition)
        return true
    }

    /** Porta il player al brano `t` della coda logica (se e' fuori finestra la ricarica attorno a lui). */
    private fun goTo(c: MediaController, t: Int) {
        if (t in wLo until wHi) c.seekTo(t - wLo, 0)
        else { startQueue(c, order, t); c.prepare() }
    }

    /** Primo brano della cartella successiva/precedente; a fine coda riparte dal giro opposto (loop). */
    private fun folderTarget(i: Int, forward: Boolean): Int =
        if (forward) runEnd(i).let { if (it < order.size) it else 0 }
        else runStart(i).let { if (it > 0) runStart(it - 1) else runStart(order.size - 1) }

    private fun jumpFolder(forward: Boolean) {
        viewModelScope.launch {
            val c = controller ?: return@launch
            if (!syncOrder(c)) return@launch
            val i = wLo + c.currentMediaItemIndex
            val atEnd = if (forward) runEnd(i) >= order.size else runStart(i) == 0
            if (atEnd && scope != "lib") {
                // finita la cartella dell'artista/album: si continua nella libreria intera, anche con un altro artista
                val id = order[i].id
                val l = library()
                val li = l.indexOfFirst { it.id == id }
                if (li >= 0) {
                    scope = "lib"
                    order = l
                    startQueue(c, l, folderTarget(li, forward))
                    c.prepare()
                    return@launch
                }
            }
            goTo(c, folderTarget(i, forward))
        }
    }

    /** Primo brano della cartella successiva (anche di un altro artista). */
    fun nextFolder() = jumpFolder(true)

    /** Primo brano della cartella precedente. */
    fun prevFolder() = jumpFolder(false)

    /** Primo brano dell'artista successivo/precedente in ordine alfabetico; a fine elenco riparte dal giro opposto. */
    private fun jumpArtist(dir: Int) {
        viewModelScope.launch {
            val c = controller ?: return@launch
            val cur = c.currentMediaItem?.mediaMetadata?.artist?.toString()?.trim()?.lowercase().orEmpty()
            if (artists.isEmpty()) library()
            if (artists.isEmpty()) return@launch
            val target = (if (dir > 0) artists.firstOrNull { it.lowercase() > cur } ?: artists.first()
                else artists.lastOrNull { it.lowercase() < cur } ?: artists.last())
            playScope("ar:$target")
        }
    }
    fun nextArtist() = jumpArtist(1)
    fun prevArtist() = jumpArtist(-1)

    fun toggle() { controller?.let { if (it.isPlaying) it.pause() else it.play() } }
    /** Brano successivo; dall'ultimo si riparte dal primo. */
    fun next() {
        val c = controller ?: return
        if (c.hasNextMediaItem()) { c.seekToNextMediaItem(); return }
        viewModelScope.launch {
            if (!syncOrder(c)) { c.seekTo(0, 0); return@launch }
            val i = wLo + c.currentMediaItemIndex
            goTo(c, if (i + 1 < order.size) i + 1 else 0)
        }
    }

    /** Brano precedente (o inizio del brano); dal primo si va all'ultimo. */
    fun prev() {
        val c = controller ?: return
        if (c.currentPosition > 3000) { c.seekTo(0); return }
        if (c.hasPreviousMediaItem()) { c.seekToPreviousMediaItem(); return }
        viewModelScope.launch {
            if (!syncOrder(c)) { c.seekTo(0); return@launch }
            val i = wLo + c.currentMediaItemIndex
            goTo(c, if (i > 0) i - 1 else order.size - 1)
        }
    }
    fun seekTo(ms: Long) { controller?.seekTo(ms); _ui.update { it.copy(positionMs = ms) } }

    private fun folderOf(c: MediaController, i: Int) =
        c.getMediaItemAt(i).mediaMetadata.extras?.getString("folder") ?: ""

    fun toggleShuffle() {
        controller?.let {
            it.shuffleModeEnabled = !it.shuffleModeEnabled
            if (it.shuffleModeEnabled) completeWindow(it)   // con shuffle serve tutta la coda
        }
    }
    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    override fun onCleared() { controller?.release(); super.onCleared() }
}
