package com.napy.musicplayer.data

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext

/** Cartella trovata in MediaStore, per il selettore delle cartelle da scansionare. */
data class PickFolder(val path: String, val parent: String, val name: String, val total: Int, val own: Int)

data class ScanResult(val added: Int, val removed: Int, val total: Int)

/**
 * Indicizzazione propria (senza MediaStore): esplora i volumi (memoria interna, USB, SD), legge i tag di ogni file
 * e salva tutto nel database Room locale (memoria interna dell'app). E' incrementale: rilegge solo i file nuovi
 * o modificati e rimuove quelli spariti, poi ricostruisce l'albero delle cartelle.
 */
class Scanner(private val ctx: Context, private val db: LibraryDb) {

    /** onProgress(fase, n, totale): fase 0 = ricerca file (n trovati), 1 = lettura tag (n di totale), 2 = pulizia. */
    suspend fun scan(onProgress: (Int, Int, Int) -> Unit = { _, _, _ -> }): ScanResult = withContext(Dispatchers.IO) {
        val dao = db.dao()
        val known = dao.stamps().associate { it.id to it.modified }
        val inc = dao.includedOnce().map { it.path }
        val seen = HashSet<Long>()
        var added = 0

        val todo = ArrayList<java.io.File>()
        onProgress(0, 0, 0)
        for (f in fsAudioFiles { onProgress(0, it, 0) }) {
            val path = f.path
            if (inc.isNotEmpty() && inc.none { path.startsWith("$it/") }) continue
            val id = fsId(path)
            seen += id
            if (known[id] != f.lastModified() / 1000) todo += f
        }
        onProgress(1, 0, todo.size)
        for (chunk in todo.chunked(60)) {
            val rows = chunk.chunked(15).map { part -> async { part.map { readTrack(it) } } }.awaitAll().flatten()
            dao.upsertTracks(rows)
            added += rows.size; onProgress(1, added, todo.size)
        }

        onProgress(2, 0, 0)
        val gone = known.keys.filter { it !in seen }
        gone.chunked(500).forEach { dao.deleteTracks(it) }

        rebuildFolders()
        ScanResult(added, gone.size, seen.size)
    }

    /** Legge i tag del file (titolo, artista, album, durata, numero traccia); se mancano usa il nome del file. */
    private fun readTrack(f: java.io.File): Track {
        val name = f.name
        var title: String? = null; var artist: String? = null; var album: String? = null; var dur = 0L
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(f.path)
            title = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            album = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM)
            dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
        } finally { runCatching { r.release() } }
        return Track(
            id = fsId(f.path), uri = android.net.Uri.fromFile(f).toString(), path = f.path,
            folder = f.path.substringBeforeLast('/', "/"), fileName = name,
            title = title?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.'),
            artist = artist?.takeIf { it.isNotBlank() } ?: "",
            album = album?.takeIf { it.isNotBlank() } ?: "",
            albumId = 0, durationMs = dur, mime = mimeOf(name), size = f.length(), modified = f.lastModified() / 1000
        )
    }

    /** Elenca TUTTE le cartelle con audio presenti sui volumi (ignorando la selezione), con conteggi. */
    suspend fun listAllFolders(): List<PickFolder> = withContext(Dispatchers.IO) {
        val own = HashMap<String, Int>()
        for (f in fsAudioFiles()) {
            val dir = f.path.substringBeforeLast('/', "")
            if (dir.isNotEmpty()) own[dir] = (own[dir] ?: 0) + 1
        }
        val total = HashMap<String, Int>()
        for ((dir, n) in own) {
            var p = dir
            while (p.isNotEmpty() && p != "/") { total[p] = (total[p] ?: 0) + n; p = p.substringBeforeLast('/', "") }
        }
        total.map { (path, t) ->
            PickFolder(path, path.substringBeforeLast('/', ""), path.substringAfterLast('/'), t, own[path] ?: 0)
        }.sortedBy { it.name.lowercase() }
    }

    private val audioExt = setOf(
        "mp3", "flac", "wav", "ogg", "oga", "opus", "m4a", "aac", "wma", "ape", "alac", "aif", "aiff",
        "dsf", "dff", "mka", "wv", "mpc", "m4b", "mp2", "amr", "3gp", "mid", "midi"
    )

    private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"; "flac" -> "audio/flac"; "wav" -> "audio/x-wav"; "ogg", "oga", "opus" -> "audio/ogg"
        "m4a", "m4b", "alac" -> "audio/mp4"; "aac" -> "audio/aac"; "wma" -> "audio/x-ms-wma"
        else -> "audio/*"
    }

    /** Id negativo stabile derivato dal percorso (positivo: i brani remoti SMB hanno id negativi). */
    private fun fsId(path: String): Long =
        (((path.hashCode().toLong() shl 31) xor path.reversed().hashCode().toLong()) and Long.MAX_VALUE ushr 1) + 1

    /** Cerca file audio direttamente sui volumi montati (cartelle /storage e /mnt): USB, SD e partizioni che MediaStore non vede. */
    private fun fsAudioFiles(onFound: (Int) -> Unit = {}): List<java.io.File> {
        val roots = LinkedHashSet<java.io.File>()
        runCatching { roots += android.os.Environment.getExternalStorageDirectory() }
        for (base in listOf("/storage", "/mnt", "/mnt/media_rw")) {
            val kids = runCatching { java.io.File(base).listFiles() }.getOrNull() ?: continue
            for (k in kids) {
                if (k.name == "self" || k.name == "emulated" || k.name == "sdcard0" && base == "/mnt") continue
                if (k.isDirectory && k.canRead()) roots += k
            }
        }
        val seenCanon = HashSet<String>()
        val out = ArrayList<java.io.File>()
        fun walk(d: java.io.File, depth: Int) {
            if (depth > 12) return
            val canon = runCatching { d.canonicalPath }.getOrDefault(d.path)
            if (!seenCanon.add(canon)) return
            val kids = runCatching { d.listFiles() }.getOrNull() ?: return
            for (k in kids) {
                if (k.name.startsWith(".")) continue
                if (k.isDirectory) { if (k.name != "Android" && k.name != "LOST.DIR") walk(k, depth + 1) }
                else if (k.extension.lowercase() in audioExt && k.length() > 0) { out += k; if (out.size % 25 == 0) onFound(out.size) }
            }
        }
        for (r in roots) walk(r, 0)
        return out
    }

    private class Acc { var n = 0; var own = 0; var rep: RepRow? = null }

    /** Costruisce l'albero: ogni cartella con brani + tutti i suoi antenati, con conteggi e brano rappresentativo. */
    suspend fun rebuildFolders() {
        val dao = db.dao()
        val map = HashMap<String, Acc>()
        for (r in dao.repRows()) {
            var p = r.folder
            var first = true
            while (p.isNotEmpty() && p != "/") {
                val a = map.getOrPut(p) { Acc() }
                a.n++
                if (first) a.own++
                val cur = a.rep
                if (cur == null || (cur.album.isBlank() && r.album.isNotBlank())) a.rep = r
                first = false
                p = p.substringBeforeLast('/', "")
            }
        }
        val folders = map.map { (path, a) ->
            val parent = path.substringBeforeLast('/', "")
            val r = a.rep
            Folder(
                path, parent, path.substringAfterLast('/'), a.n, a.own,
                r?.uri ?: "", r?.path ?: "", r?.artist ?: "", r?.album ?: "", r?.title ?: ""
            )
        }
        db.withTransaction {
            dao.clearFolders()
            folders.chunked(500).forEach { dao.insertFolders(it) }
        }
    }
}
