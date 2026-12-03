package com.napy.musicplayer.sync

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.IOException
import java.io.InputStream
import java.security.Security
import java.util.Properties

/** Accesso SMB condiviso: contesti in cache, navigazione cartelle, URI di riproduzione. Solo operazioni di LETTURA. */
object Smb {
    val audioExt = mapOf(
        "mp3" to "audio/mpeg", "flac" to "audio/flac", "ogg" to "audio/ogg", "oga" to "audio/ogg",
        "opus" to "audio/ogg", "m4a" to "audio/mp4", "aac" to "audio/aac", "wav" to "audio/x-wav",
        "wma" to "audio/x-ms-wma", "ape" to "audio/x-ape", "aif" to "audio/x-aiff", "aiff" to "audio/x-aiff",
        "mka" to "audio/x-matroska", "wv" to "audio/x-wavpack", "mp2" to "audio/mpeg", "m4b" to "audio/mp4",
        "mpc" to "audio/x-musepack", "tta" to "audio/x-tta", "dsf" to "audio/x-dsf", "alac" to "audio/mp4"
    )

    private val cache = HashMap<String, CIFSContext>()
    private val guestMode = HashMap<String, Boolean>()   // host -> true = utente "GUEST", false = anonimo

    private fun base(): BaseContext {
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
        return BaseContext(PropertyConfiguration(p))
    }

    private fun guestCtx(guest: Boolean): CIFSContext =
        if (guest) base().withCredentials(NtlmPasswordAuthenticator(null, "GUEST", ""))
        else base().withAnonymousCredentials()

    /** Senza utente prova prima l'accesso anonimo (Samba "guest ok" / moOde) e poi l'utente GUEST (Windows). */
    private fun probeGuest(host: String): Boolean {
        for (guest in listOf(false, true)) {
            try { SmbFile("smb://$host/", guestCtx(guest)).listFiles(); return guest } catch (_: Exception) {}
        }
        return false
    }

    @Synchronized
    fun context(s: Server): CIFSContext = cache.getOrPut("${s.host}|${s.user}|${s.password}|${s.domain}") {
        if (s.user.isBlank()) guestCtx(guestMode.getOrPut(s.host.trim().lowercase()) { probeGuest(s.host.trim()) })
        else base().withCredentials(NtlmPasswordAuthenticator(s.domain.trim().ifBlank { null }, s.user.trim(), s.password))
    }

    data class Found(val ip: String, val name: String)

    /** Cerca NAS/PC con SMB attivo (porta 445) nella rete locale (sottorete /24 di ogni interfaccia attiva). */
    fun discover(port: Int = 445): List<Found> {
        val ips = LinkedHashSet<String>()
        runCatching {
            for (ni in java.net.NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    val a = ia.address as? java.net.Inet4Address ?: continue
                    val b = a.address
                    for (i in 1..254) ips += "${b[0].toInt() and 255}.${b[1].toInt() and 255}.${b[2].toInt() and 255}.$i"
                    ips -= a.hostAddress ?: ""
                }
            }
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(48)
        try {
            val jobs = ips.map { ip ->
                pool.submit<Found?> {
                    try {
                        java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, port), 700) }
                        val n = runCatching { java.net.InetAddress.getByName(ip).canonicalHostName }.getOrDefault(ip)
                        Found(ip, if (n == ip) "" else n.substringBefore('.'))
                    } catch (_: Exception) { null }
                }
            }
            return jobs.mapNotNull { runCatching { it.get() }.getOrNull() }
        } finally { pool.shutdownNow() }
    }

    /** Interpreta "smb://host/share/a/b", "\\host\\share\\a" o "host/share/a" in (host, share, percorso). */
    fun parse(input: String): Triple<String, String?, String>? {
        val t = input.trim().removePrefix("smb://").replace('\\', '/').trim('/')
        if (t.isEmpty()) return null
        val seg = t.split('/').filter { it.isNotEmpty() }
        return Triple(seg[0], seg.getOrNull(1), seg.drop(2).joinToString("/"))
    }

    /** Messaggio d'errore completo (tipo + cause) per capire perche' la connessione fallisce. */
    fun describe(e: Throwable): String {
        val parts = ArrayList<String>()
        var t: Throwable? = e
        while (t != null && parts.size < 3) {
            parts += (t.message ?: t.javaClass.simpleName).take(160)
            t = t.cause
        }
        return parts.distinct().joinToString(" ← ")
    }

    fun url(host: String, share: String?, path: String): String {
        val p = path.trim().trim('/', '\\').replace('\\', '/')
        return "smb://${host.trim()}/" + if (share.isNullOrBlank()) "" else share.trim().trim('/', '\\') + "/" + if (p.isEmpty()) "" else "$p/"
    }

    fun root(src: RemoteSource) = SmbFile(url(src.host, src.share, src.path), context(src.server))

    fun hidden(name: String) = name.startsWith(".") || name.startsWith("@") || name.startsWith("#") || name.startsWith("$")

    /** Sottocartelle (o condivisioni se share == null) da mostrare nel navigatore. */
    fun listDirs(s: Server, share: String?, path: String): List<String> {
        val r = SmbFile(url(s.host, share, path), context(s))
        return (r.listFiles() ?: emptyArray()).filter {
            val n = it.name.trimEnd('/')
            if (share == null) !n.endsWith("$") else it.isDirectory && !hidden(n)
        }.map { it.name.trimEnd('/') }.sortedBy { it.lowercase() }
    }

    /** URI di riproduzione smb://host/share/percorso con i segmenti codificati. */
    fun playUri(host: String, share: String, segments: List<String>): String {
        val b = Uri.Builder().scheme("smb").authority(host).appendPath(share)
        segments.forEach { b.appendPath(it) }
        return b.build().toString()
    }
}

/** DataSource ExoPlayer per smb://: lettura in streaming con salto (seek) tramite skip del flusso. */
@UnstableApi
class SmbDataSource(private val ctx: Context) : BaseDataSource(true) {
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        val u = dataSpec.uri
        uri = u
        transferInitializing(dataSpec)
        try {
            val host = u.host ?: throw IOException("host mancante")
            val path = u.path ?: throw IOException("percorso mancante")
            val share = path.trim('/').substringBefore('/')
            val src = SyncPrefs.sources(ctx).firstOrNull { it.host.equals(host, true) && it.share.equals(share, true) }
                ?: throw IOException("cartella di rete non configurata: $host/$share")
            val f = SmbFile("smb://$host$path", Smb.context(src.server))
            val len = f.length()
            val ins = f.inputStream
            var left = dataSpec.position
            while (left > 0) {
                val n = ins.skip(left)
                if (n <= 0) break
                left -= n
            }
            input = ins
            remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else len - dataSpec.position
        } catch (e: IOException) {
            throw DataSourceException(e, androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val n = input!!.read(buffer, offset, minOf(remaining, length.toLong()).toInt())
        if (n < 0) return C.RESULT_END_OF_INPUT
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        try { input?.close() } catch (_: IOException) {}
        input = null
        uri = null
        if (opened) { opened = false; transferEnded() }
    }
}

/** Instrada smb:// verso SmbDataSource e tutto il resto verso il DataSource standard. */
@UnstableApi
class SchemeDataSource(ctx: Context) : DataSource {
    private val smb = SmbDataSource(ctx)
    private val nfs = NfsDataSource(ctx)
    private val std = DefaultDataSource.Factory(ctx).createDataSource()
    private var cur: DataSource? = null

    override fun addTransferListener(l: TransferListener) { smb.addTransferListener(l); nfs.addTransferListener(l); std.addTransferListener(l) }
    override fun open(dataSpec: DataSpec): Long {
        cur = when (dataSpec.uri.scheme) { "smb" -> smb; "nfs" -> nfs; else -> std }
        return cur!!.open(dataSpec)
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int) = cur!!.read(buffer, offset, length)
    override fun getUri(): Uri? = cur?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = cur?.responseHeaders ?: emptyMap()
    override fun close() { try { cur?.close() } finally { cur = null } }
}
