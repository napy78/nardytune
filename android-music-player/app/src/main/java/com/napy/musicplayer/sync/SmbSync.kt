package com.napy.musicplayer.sync

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.Security
import java.util.Properties

/**
 * Sincronizzazione UNIDIREZIONALE rete -> telefono.
 * Sul server vengono usate SOLO operazioni di lettura (elenco, dimensione, lettura): nessuna
 * scrittura, rinomina o cancellazione. I file gia' presenti in locale non vengono riscaricati.
 */
class SmbSync(private val ctx: Context) {
    private val audioExt = mapOf(
        "mp3" to "audio/mpeg", "flac" to "audio/flac", "ogg" to "audio/ogg", "oga" to "audio/ogg",
        "opus" to "audio/ogg", "m4a" to "audio/mp4", "aac" to "audio/aac", "wav" to "audio/x-wav",
        "wma" to "audio/x-ms-wma", "ape" to "audio/x-ape", "aif" to "audio/x-aiff", "aiff" to "audio/x-aiff",
        "mka" to "audio/x-matroska", "wv" to "audio/x-wavpack", "mp2" to "audio/mpeg", "m4b" to "audio/mp4",
        "mpc" to "audio/x-musepack", "tta" to "audio/x-tta", "dsf" to "audio/x-dsf", "alac" to "audio/mp4"
    )

    private class Remote(val file: SmbFile, val dir: String, val name: String, val size: Long, val mime: String)

    private fun cifs(cfg: SyncConfig): CIFSContext {
        // Android ha un provider "BC" ridotto senza MD4 (serve a NTLM): lo sostituiamo con quello completo
        runCatching {
            Security.removeProvider("BC")
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
        val p = Properties().apply {
            setProperty("jcifs.smb.client.connTimeout", "15000")
            setProperty("jcifs.smb.client.responseTimeout", "30000")
            setProperty("jcifs.smb.client.soTimeout", "30000")
            setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
            setProperty("jcifs.smb.client.dfs.disabled", "true")
        }
        val base = BaseContext(PropertyConfiguration(p))
        return if (cfg.user.isBlank()) base.withCredentials(NtlmPasswordAuthenticator(null, "GUEST", ""))
        else base.withCredentials(
            NtlmPasswordAuthenticator(cfg.domain.trim().ifBlank { null }, cfg.user.trim(), cfg.password)
        )
    }

    private fun root(cfg: SyncConfig, c: CIFSContext): SmbFile {
        val path = cfg.remotePath.trim().trim('/', '\\').replace('\\', '/')
        val url = "smb://${cfg.host.trim()}/${cfg.share.trim().trim('/', '\\')}/" + if (path.isEmpty()) "" else "$path/"
        return SmbFile(url, c)
    }

    /** Prova la connessione: restituisce una descrizione, oppure lancia l'errore. */
    fun test(cfg: SyncConfig): String {
        val c = cifs(cfg)
        try {
            val r = root(cfg, c)
            val list = r.listFiles() ?: emptyArray()
            val dirs = list.count { it.isDirectory }
            return "Connesso: ${dirs} cartelle e ${list.size - dirs} file nella cartella indicata"
        } finally {
            runCatching { c.close() }
        }
    }

    // ------------------------------------------------------------ destinazione locale
    private fun relPath(cfg: SyncConfig, dir: String): String {
        val base = cfg.localDir.trim().trim('/').ifEmpty { "NAS" }
        return "Music/" + base + (if (dir.isEmpty()) "" else "/$dir") + "/"
    }

    private fun exists(cfg: SyncConfig, dir: String, name: String): Boolean {
        val rel = relPath(cfg, dir)
        return if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                arrayOf(rel, name), null
            )?.use { it.moveToFirst() } ?: false
        } else File(legacyDir(cfg, dir), name).exists()
    }

    @Suppress("DEPRECATION")
    private fun legacyDir(cfg: SyncConfig, dir: String) =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), relPath(cfg, dir).removePrefix("Music/"))

    /** Copia lo stream nella destinazione; ritorna false se annullato. */
    private fun store(cfg: SyncConfig, r: Remote, input: InputStream, onBytes: (Int) -> Unit): Boolean {
        val buf = ByteArray(256 * 1024)
        fun pump(out: OutputStream): Boolean {
            while (true) {
                if (SyncBus.cancel) return false
                val n = input.read(buf)
                if (n < 0) return true
                out.write(buf, 0, n); onBytes(n)
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val res = ctx.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, r.name)
                put(MediaStore.MediaColumns.MIME_TYPE, r.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath(cfg, r.dir))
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
            val dir = legacyDir(cfg, r.dir).also { it.mkdirs() }
            val part = File(dir, r.name + ".part")
            val dest = File(dir, r.name)
            val ok = part.outputStream().use { pump(it) }
            if (ok && part.renameTo(dest)) {
                MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), null, null)
            } else part.delete()
            return ok
        }
    }

    // ------------------------------------------------------------ sincronizzazione
    private fun upd(f: (SyncUi) -> SyncUi) { SyncBus.state.value = f(SyncBus.state.value) }
    private fun logLine(s: String) = upd { it.copy(log = (it.log + s).takeLast(80)) }

    fun run(cfg: SyncConfig, onTick: () -> Unit) {
        SyncBus.cancel = false
        SyncBus.state.value = SyncUi(running = true, phase = "Ricerca file sul server...", message = "Connessione...")
        val c = cifs(cfg)
        try {
            // 1) elenco ricorsivo dei file audio remoti (sola lettura)
            val files = ArrayList<Remote>()
            val stack = ArrayDeque<Pair<SmbFile, String>>()
            stack.add(root(cfg, c) to "")
            while (stack.isNotEmpty() && !SyncBus.cancel) {
                val (d, rel) = stack.removeLast()
                for (f in d.listFiles() ?: emptyArray()) {
                    val name = f.name.trimEnd('/')
                    if (name.startsWith(".") || name.startsWith("@") || name.startsWith("#") || name.startsWith("$")) continue
                    if (f.isDirectory) stack.add(f to if (rel.isEmpty()) name else "$rel/$name")
                    else {
                        val mime = audioExt[name.substringAfterLast('.', "").lowercase()] ?: continue
                        files += Remote(f, rel, name, f.length(), mime)
                    }
                }
                upd { it.copy(message = "${files.size} brani trovati...", total = files.size) }
                onTick()
            }
            files.sortWith(compareBy({ it.dir.lowercase() }, { it.name.lowercase() }))
            val totalBytes = files.sumOf { it.size }
            upd { it.copy(phase = "Copia in corso", total = files.size, totalBytes = totalBytes, message = "${files.size} brani sul server") }
            onTick()

            // 2) copia solo di quello che manca in locale
            var lastTick = 0L
            var winStart = System.currentTimeMillis(); var winBytes = 0L
            for (r in files) {
                if (SyncBus.cancel) break
                val label = if (r.dir.isEmpty()) r.name else "${r.dir}/${r.name}"
                if (exists(cfg, r.dir, r.name)) {
                    upd { it.copy(skipped = it.skipped + 1, bytes = it.bytes + r.size, current = label) }
                    continue
                }
                upd { it.copy(current = label) }
                try {
                    val done = r.file.inputStream.use { ins ->
                        store(cfg, r, ins) { n ->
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
            val msg = (if (SyncBus.cancel) "Interrotta: " else "Completata: ") +
                "${s.copied} copiati, ${s.skipped} gia' presenti" + if (s.failed > 0) ", ${s.failed} errori" else ""
            upd { it.copy(running = false, message = msg, phase = "", current = "", speedBps = 0) }
        } catch (e: Exception) {
            upd { it.copy(running = false, phase = "", current = "", speedBps = 0, message = "Errore: ${e.message ?: e.javaClass.simpleName}") }
            logLine("Errore: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { c.close() }
        }
    }
}
