package com.napy.musicplayer.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Cartella trovata in MediaStore, per il selettore delle cartelle da scansionare. */
data class PickFolder(val path: String, val parent: String, val name: String, val total: Int, val own: Int)

data class ScanResult(val added: Int, val removed: Int, val total: Int)

/**
 * Aggiorna il database locale leggendo MediaStore. E' incrementale: inserisce solo i brani
 * nuovi/modificati e rimuove quelli spariti, poi ricostruisce l'albero delle cartelle.
 */
class Scanner(private val ctx: Context, private val db: LibraryDb) {

    suspend fun scan(onProgress: (Int) -> Unit = {}): ScanResult = withContext(Dispatchers.IO) {
        val dao = db.dao()
        val known = dao.stamps().associate { it.id to it.modified }
        val inc = dao.includedOnce().map { it.path }
        val seen = HashSet<Long>()
        val batch = ArrayList<Track>()
        var added = 0

        val proj = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_MODIFIED
        )
        // niente filtro IS_MUSIC: includiamo anche audiolibri, registrazioni, podcast...
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, null, null, null
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iData = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val iName = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val iAlbumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val iMime = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val iSize = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val iMod = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val path = c.getString(iData) ?: continue
                // solo le cartelle scelte (se ce ne sono): gli altri brani non entrano in 'seen' e vengono rimossi
                if (inc.isNotEmpty() && inc.none { path.startsWith("$it/") }) continue
                seen += id
                val mod = c.getLong(iMod)
                if (known[id] == mod) continue
                val slash = path.lastIndexOf('/')
                val artist = c.getString(iArtist)?.takeUnless { it == "<unknown>" } ?: ""
                batch += Track(
                    id = id,
                    uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString(),
                    path = path,
                    folder = if (slash > 0) path.substring(0, slash) else "/",
                    fileName = c.getString(iName) ?: path.substring(slash + 1),
                    title = c.getString(iTitle) ?: path.substring(slash + 1).substringBeforeLast('.'),
                    artist = artist,
                    album = c.getString(iAlbum) ?: "",
                    albumId = c.getLong(iAlbumId),
                    durationMs = c.getLong(iDur),
                    mime = c.getString(iMime) ?: "",
                    size = c.getLong(iSize),
                    modified = mod
                )
                if (batch.size >= 500) {
                    added += batch.size
                    dao.upsertTracks(batch.toList()); batch.clear(); onProgress(added)
                }
            }
        }
        // dischi USB / schede SD non indicizzati da MediaStore (tipico delle autoradio): esplorazione diretta
        val msPaths = HashSet<String>()
        ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)
            ?.use { c -> while (c.moveToNext()) c.getString(0)?.let { msPaths += it } }
        for (f in fsAudioFiles()) {
            val path = f.path
            if (path in msPaths) continue
            if (inc.isNotEmpty() && inc.none { path.startsWith("$it/") }) continue
            val id = fsId(path)
            seen += id
            val mod = f.lastModified() / 1000
            if (known[id] == mod) continue
            val name = f.name
            batch += Track(
                id = id, uri = android.net.Uri.fromFile(f).toString(), path = path,
                folder = path.substringBeforeLast('/', "/"), fileName = name,
                title = name.substringBeforeLast('.'), artist = "", album = f.parentFile?.name ?: "", albumId = 0,
                durationMs = 0, mime = mimeOf(name), size = f.length(), modified = mod
            )
            if (batch.size >= 500) { added += batch.size; dao.upsertTracks(batch.toList()); batch.clear(); onProgress(added) }
        }
        if (batch.isNotEmpty()) { added += batch.size; dao.upsertTracks(batch.toList()); onProgress(added) }

        val gone = known.keys.filter { it !in seen }
        gone.chunked(500).forEach { dao.deleteTracks(it) }

        rebuildFolders()
        ScanResult(added, gone.size, seen.size)
    }

    /** Elenca TUTTE le cartelle con audio presenti nel telefono (ignorando la selezione), con conteggi. */
    suspend fun listAllFolders(): List<PickFolder> = withContext(Dispatchers.IO) {
        val own = HashMap<String, Int>()
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media.DATA), null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(0) ?: continue
                val dir = path.substringBeforeLast('/', "")
                if (dir.isNotEmpty()) own[dir] = (own[dir] ?: 0) + 1
            }
        }
        val msAll = HashSet<String>()
        ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)
            ?.use { c -> while (c.moveToNext()) c.getString(0)?.let { msAll += it } }
        for (f in fsAudioFiles()) {
            if (f.path in msAll) continue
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

    /** Id negativo stabile derivato dal percorso (non collide con gli _ID di MediaStore, sempre positivi). */
    private fun fsId(path: String): Long =
        -(((path.hashCode().toLong() shl 31) xor path.reversed().hashCode().toLong()) and Long.MAX_VALUE ushr 1) - 1_000_000

    /** Cerca file audio direttamente sui volumi montati (/storage/*, /mnt/*): USB, SD e partizioni che MediaStore non vede. */
    private fun fsAudioFiles(): List<java.io.File> {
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
                else if (k.extension.lowercase() in audioExt && k.length() > 0) out += k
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
