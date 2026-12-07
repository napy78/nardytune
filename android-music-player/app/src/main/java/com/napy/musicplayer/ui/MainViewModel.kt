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
            val q = queueFor(dao.allTracksOrdered(), scope)
            val i = q.indexOfFirst { it.id == id }
            if (i < 0 || c.mediaItemCount > 0) return@launch
            c.shuffleModeEnabled = false
            loadQueue(c, q, i, pos)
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

    private var fillJob: kotlinx.coroutines.Job? = null

    /**
     * Carica subito solo una finestra di brani attorno a quello scelto (la riproduzione parte subito),
     * poi completa la coda in background a blocchi: con migliaia di brani evita di costruire e
     * spedire al servizio tutta la coda prima di partire.
     */
    private fun loadQueue(c: MediaController, tracks: List<Track>, start: Int, pos: Long) {
        fillJob?.cancel()
        val lo = (start - 20).coerceAtLeast(0)
        val hi = (start + 60).coerceAtMost(tracks.size)
        c.setMediaItems(tracks.subList(lo, hi).map { it.toItem() }, start - lo, pos)
        if (lo == 0 && hi == tracks.size) return
        fillJob = viewModelScope.launch {
            val chunk = 400
            var i = hi
            while (i < tracks.size) {
                val e = minOf(i + chunk, tracks.size)
                val items = kotlinx.coroutines.withContext(Dispatchers.Default) { tracks.subList(i, e).map { it.toItem() } }
                c.addMediaItems(items)
                i = e
            }
            var e = lo
            while (e > 0) {
                val s = maxOf(0, e - chunk)
                val items = kotlinx.coroutines.withContext(Dispatchers.Default) { tracks.subList(s, e).map { it.toItem() } }
                c.addMediaItems(0, items)
                e = s
            }
        }
    }

    fun play(tracks: List<Track>, index: Int, shuffle: Boolean = false) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        c.shuffleModeEnabled = shuffle
        loadQueue(c, tracks, if (shuffle) tracks.indices.random() else index, 0L)
        c.prepare()
        c.play()
        openPlayer.tryEmit(Unit)
    }

    /**
     * Tocco su un brano nell'albero: la coda contiene tutta la cartella "genitore" (se esiste nell'albero),
     * cosi' i pulsanti cartella successiva/precedente passano alle cartelle sorelle.
     */
    fun playFromTree(t: Track, group: String = "") {
        viewModelScope.launch {
            // coda = tutta la libreria in ordine di cartella (cosi' i salti cartella funzionano sempre),
            // oppure l'artista / l'album da cui e' stato scelto il brano
            scope = group.ifEmpty { "lib" }
            val sc = scope
            val queue = kotlinx.coroutines.withContext(Dispatchers.Default) { queueFor(dao.allTracksOrdered(), sc) }
            play(queue, queue.indexOfFirst { it.id == t.id }.coerceAtLeast(0))
        }
    }

    /** Riproduce un artista o un album dall'inizio. */
    fun playScope(group: String) {
        viewModelScope.launch {
            scope = group
            play(queueFor(dao.allTracksOrdered(), group), 0)
        }
    }

    fun playFolder(path: String, shuffle: Boolean) {
        viewModelScope.launch {
            scope = "lib"
            if (shuffle) { play(dao.tracksRecursive(path), 0, true); return@launch }
            val all = dao.allTracksOrdered()
            val first = all.indexOfFirst { it.folder == path || it.folder.startsWith("$path/") }
            if (first >= 0) play(all, first) else play(dao.tracksRecursive(path), 0)
        }
    }

    fun toggle() { controller?.let { if (it.isPlaying) it.pause() else it.play() } }
    fun next() { controller?.seekToNextMediaItem() }
    fun prev() {
        controller?.let { if (it.currentPosition > 3000) it.seekTo(0) else it.seekToPreviousMediaItem() }
    }
    fun seekTo(ms: Long) { controller?.seekTo(ms); _ui.update { it.copy(positionMs = ms) } }

    private fun folderOf(c: MediaController, i: Int) =
        c.getMediaItemAt(i).mediaMetadata.extras?.getString("folder") ?: ""

    /** Salta al primo brano della cartella successiva nella coda. */
    fun nextFolder() {
        val c = controller ?: return
        val cur = c.currentMediaItemIndex
        val f = folderOf(c, cur)
        for (i in cur + 1 until c.mediaItemCount) if (folderOf(c, i) != f) { c.seekTo(i, 0); return }
    }

    /** Salta al primo brano della cartella precedente nella coda. */
    fun prevFolder() {
        val c = controller ?: return
        var start = c.currentMediaItemIndex
        val f = folderOf(c, start)
        while (start > 0 && folderOf(c, start - 1) == f) start--
        if (start == 0) { c.seekTo(0, 0); return }
        val pf = folderOf(c, start - 1)
        var ps = start - 1
        while (ps > 0 && folderOf(c, ps - 1) == pf) ps--
        c.seekTo(ps, 0)
    }
    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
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
