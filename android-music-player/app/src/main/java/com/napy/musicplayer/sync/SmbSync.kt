package com.napy.musicplayer.sync

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.napy.musicplayer.MusicApp
import com.napy.musicplayer.data.Scanner
import com.napy.musicplayer.data.Track
import jcifs.smb.SmbFile
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Lavoro in due fasi per ogni cartella di rete aggiunta:
 *  - ARCHIVIO (sync = false): indicizza i brani nel database, restano sul server e si ascoltano in streaming;
 *  - SINCRONIZZA (sync = true): copia in locale quelli che mancano.
 * Sul server si usano SOLO operazioni di lettura (elenco, dimensione, lettura): niente scrittura,
 * rinomina o cancellazione, mai.
 */
class SmbSync(private val ctx: Context) {
    private class Remote(val open: () -> java.io.InputStream, val dir: String, val name: String, val size: Long, val mime: String, val mod: Long)

    private val db get() = (ctx.applicationContext as MusicApp).db

    // ------------------------------------------------------------ elenco remoto
    private fun walk(src: RemoteSource, onCount: (Int) -> Unit): List<Remote> =
        if (src.proto == "nfs") walkNfs(src, onCount) else walkSmb(src, onCount)

    private fun walkNfs(src: RemoteSource, onCount: (Int) -> Unit): List<Remote> {
        val out = ArrayList<Remote>()
        val export = "/" + src.share.trim('/')
        val base = src.path.trim('/')
        val stack = ArrayDeque<Pair<String, String>>()   // percorso relativo all'export, percorso relativo alla sorgente
        stack.add(base to "")
        while (stack.isNotEmpty() && !SyncBus.cancel) {
            val (abs, rel) = stack.removeLast()
            for (f in Nfs.file(src.host, export, abs).listFiles().orEmpty()) {
                val name = f.name
                if (Smb.hidden(name)) continue
                val childAbs = if (abs.isEmpty()) name else "$abs/$name"
                if (f.isDirectory) stack.add(childAbs to if (rel.isEmpty()) name else "$rel/$name")
                else {
                    val mime = Smb.audioExt[name.substringAfterLast('.', "").lowercase()] ?: continue
                    out += Remote({ com.emc.ecs.nfsclient.nfs.io.NfsFileInputStream(Nfs.file(src.host, export, childAbs)) },
                        rel, name, f.length(), mime, f.lastModified() / 1000)
                    if (out.size % 20 == 0) onCount(out.size)
                }
            }
            onCount(out.size)
        }
        return out
    }

    private fun walkSmb(src: RemoteSource, onCount: (Int) -> Unit): List<Remote> {
        val out = ArrayList<Remote>()
        val stack = ArrayDeque<Pair<SmbFile, String>>()
        stack.add(Smb.root(src) to "")
        while (stack.isNotEmpty() && !SyncBus.cancel) {
            val (d, rel) = stack.removeLast()
            for (f in d.listFiles() ?: emptyArray()) {
                val name = f.name.trimEnd('/')
                if (Smb.hidden(name)) continue
                if (f.isDirectory) stack.add(f to if (rel.isEmpty()) name else "$rel/$name")
                else {
                    val mime = Smb.audioExt[name.substringAfterLast('.', "").lowercase()] ?: continue
                    out += Remote({ f.inputStream }, rel, name, f.length(), mime, f.lastModified() / 1000)
                    if (out.size % 20 == 0) onCount(out.size)
                }
            }
            onCount(out.size)
        }
        return out
    }

    // ------------------------------------------------------------ archivio remoto
    private fun trackId(uri: String): Long {
        val h = MessageDigest.getInstance("SHA-1").digest(uri.toByteArray())
        var v = 0L
        for (i in 0..7) v = (v shl 8) or (h[i].toLong() and 0xff)
        return -(v ushr 2) - 1          // sempre negativo: non collide con gli _ID di MediaStore
    }

    private fun toTrack(src: RemoteSource, r: Remote): Track {
        val segs = (src.path.split('/', '\\').filter { it.isNotBlank() } + r.dir.split('/').filter { it.isNotBlank() } + r.name)
        val uri = if (src.proto == "nfs") Nfs.playUri(src.host, src.share, segs) else Smb.playUri(src.host, src.share, segs)
        val vdir = if (r.dir.isEmpty()) src.prefix else src.prefix + "/" + r.dir
        // tag non letti (sarebbe lento via rete): titolo dal nome file, album/artista dalle cartelle
        val title = r.name.substringBeforeLast('.').replace(Regex("^\\d{1,3}\\s*[-._)]\\s*"), "").trim().ifEmpty { r.name }
        val names = listOf(src.label) + r.dir.split('/').filter { it.isNotBlank() }
        return Track(
            id = trackId(uri), uri = uri, path = "$vdir/${r.name}", folder = vdir, fileName = r.name, title = title,
            artist = if (names.size >= 2) names[names.size - 2] else "", album = names.last(), albumId = 0,
            durationMs = 0, mime = r.mime, size = r.size, modified = r.mod
        )
    }

    private suspend fun index(src: RemoteSource) {
        val dao = db.dao()
        upd { it.copy(phase = "Indicizzazione archivio", found = 0) }
        val files = walk(src) { n -> upd { it.copy(found = n, message = "${src.label}: $n brani trovati...") } }
        upd { it.copy(found = files.size) }
        if (SyncBus.cancel) return
        val tracks = files.map { toTrack(src, it) }
        tracks.chunked(500).forEach { dao.upsertTracks(it) }
        val keep = tracks.map { it.id }.toHashSet()
        val stale = dao.remoteIds(src.prefix + "/", src.prefix.length + 1).filter { it !in keep }
        stale.chunked(500).forEach { dao.deleteTracks(it) }
        logLine("☁ ${src.label}: ${tracks.size} brani in archivio")
    }

    companion object {
        /** Toglie dal database i brani remoti di una cartella (non tocca il server ne' le copie locali). */
        suspend fun purge(ctx: Context, src: RemoteSource) {
            val app = ctx.applicationContext as MusicApp
            val dao = app.db.dao()
            dao.remoteIds(src.prefix + "/", src.prefix.length + 1).chunked(500).forEach { dao.deleteTracks(it) }
            Scanner(ctx.applicationContext, app.db).rebuildFolders()
        }
    }

    // ------------------------------------------------------------ destinazione locale
    private fun relPath(localDir: String, label: String, dir: String): String {
        val base = localDir.trim().trim('/')
        return "Music/" + (if (base.isEmpty()) "" else "$base/") + label + (if (dir.isEmpty()) "" else "/$dir") + "/"
    }

    private val root get() = SyncPrefs.localRoot(ctx)

    private fun exists(rel: String, name: String): Boolean =
        if (root.isNotEmpty()) File(File(root, rel.removePrefix("Music/")), name).exists()
        else if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                arrayOf(rel, name), null
            )?.use { it.moveToFirst() } ?: false
        } else File(legacyDir(rel), name).exists()

    @Suppress("DEPRECATION")
    private fun legacyDir(rel: String) =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), rel.removePrefix("Music/"))

    /** Copia lo stream nella destinazione; ritorna false se annullato. */
    private fun store(rel: String, r: Remote, input: InputStream, onBytes: (Int) -> Unit): Boolean {
        val buf = ByteArray(256 * 1024)
        fun pump(out: OutputStream): Boolean {
            while (true) {
                if (SyncBus.cancel) return false
                val n = input.read(buf)
                if (n < 0) return true
                out.write(buf, 0, n); onBytes(n)
            }
        }
        if (root.isNotEmpty()) {
            // disco USB / scheda SD: scrittura diretta (serve "Accesso a tutti i file" e un volume scrivibile)
            val dir = File(root, rel.removePrefix("Music/")).also { it.mkdirs() }
            if (!dir.isDirectory || !dir.canWrite())
                error("il volume ${root} non è scrivibile (concedi \"Accesso a tutti i file\"; i dischi NTFS spesso sono solo lettura: usa FAT32/exFAT)")
            val part = File(dir, r.name + ".part")
            val ok = part.outputStream().use { pump(it) }
            if (ok && part.renameTo(File(dir, r.name))) return true
            part.delete()
            return false
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val res = ctx.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, r.name)
                put(MediaStore.MediaColumns.MIME_TYPE, r.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = res.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)
                ?: error("impossibile creare il file locale")
            var ok = false
            try {
                ok = res.openOutputStream(uri)!!.use { pump(it) }
                return ok
            } finally {
                if (ok) res.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                else runCatching { res.delete(uri, null, null) }   // scarta il file parziale (solo locale)
            }
        } else {
            val dir = legacyDir(rel).also { it.mkdirs() }
            val part = File(dir, r.name + ".part")
            val dest = File(dir, r.name)
            val ok = part.outputStream().use { pump(it) }
            if (ok && part.renameTo(dest)) MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), null, null)
            else part.delete()
            return ok
        }
    }

    // ------------------------------------------------------------ esecuzione
    private fun upd(f: (SyncUi) -> SyncUi) { SyncBus.state.value = f(SyncBus.state.value) }
    private fun logLine(s: String) = upd { it.copy(log = (it.log + s).takeLast(80)) }

    suspend fun run(sources: List<RemoteSource>, localDir: String, onTick: () -> Unit) {
        SyncBus.cancel = false
        SyncBus.state.value = SyncUi(running = true, phase = "Ricerca file sul server...", message = "Connessione...")
        var archived = 0
        try {
            // 1) archivi remoti: aggiorna l'indice. Le cartelle passate a "copia" non devono restare in archivio.
            for (src in sources) {
                if (SyncBus.cancel) break
                try {
                    if (src.sync) purge(ctx, src) else { index(src); archived++ }
                } catch (e: Exception) {
                    upd { it.copy(failed = it.failed + 1) }
                    logLine("✗ ${src.label}: ${e.message ?: e.javaClass.simpleName}")
                }
                onTick()
            }
            Scanner(ctx.applicationContext, db).rebuildFolders()

            // 2) cartelle da copiare in locale
            val files = ArrayList<Pair<RemoteSource, Remote>>()
            for (src in sources.filter { it.sync }) {
                if (SyncBus.cancel) break
                try {
                    walk(src) { n -> upd { it.copy(found = n, message = "${src.label}: $n brani trovati...") } }
                        .forEach { files += src to it }
                } catch (e: Exception) {
                    upd { it.copy(failed = it.failed + 1) }
                    logLine("✗ ${src.label}: ${e.message ?: e.javaClass.simpleName}")
                }
            }
            files.sortWith(compareBy({ it.first.label.lowercase() }, { it.second.dir.lowercase() }, { it.second.name.lowercase() }))
            upd { it.copy(phase = if (files.isEmpty()) "" else "Copia in corso", total = files.size, totalBytes = files.sumOf { p -> p.second.size }) }
            onTick()

            var lastTick = 0L
            var winStart = System.currentTimeMillis(); var winBytes = 0L
            for ((src, r) in files) {
                if (SyncBus.cancel) break
                val rel = relPath(localDir, src.label, r.dir)
                val label = "${src.label}/" + if (r.dir.isEmpty()) r.name else "${r.dir}/${r.name}"
                if (exists(rel, r.name)) {
                    upd { it.copy(skipped = it.skipped + 1, bytes = it.bytes + r.size, current = label) }
                    continue
                }
                upd { it.copy(current = label) }
                try {
                    val done = r.open().use { ins ->
                        store(rel, r, ins) { n ->
                            winBytes += n
                            val now = System.currentTimeMillis()
                            if (now - lastTick > 400) {
                                lastTick = now
                                val dt = (now - winStart).coerceAtLeast(1)
                                val sp = winBytes * 1000 / dt
                                if (dt > 3000) { winStart = now; winBytes = 0 }
                                upd { it.copy(bytes = it.bytes + n, speedBps = sp) }
                                onTick()
                            } else upd { it.copy(bytes = it.bytes + n) }
                        }
                    }
                    if (done) { upd { it.copy(copied = it.copied + 1) }; logLine("✓ $label") }
                } catch (e: Exception) {
                    upd { it.copy(failed = it.failed + 1) }
                    logLine("✗ $label: ${e.message ?: e.javaClass.simpleName}")
                }
                onTick()
            }
            val s = SyncBus.state.value
            val parts = ArrayList<String>()
            if (archived > 0) parts += "$archived archivi remoti aggiornati"
            if (files.isNotEmpty()) parts += "${s.copied} copiati, ${s.skipped} già presenti"
            if (s.failed > 0) parts += "${s.failed} errori"
            val msg = (if (SyncBus.cancel) "Interrotta: " else "Completata: ") + parts.joinToString(", ").ifEmpty { "niente da fare" }
            upd { it.copy(running = false, message = msg, phase = "", current = "", speedBps = 0) }
        } catch (e: Exception) {
            upd { it.copy(running = false, phase = "", current = "", speedBps = 0, message = "Errore: ${e.message ?: e.javaClass.simpleName}") }
            logLine("Errore: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
