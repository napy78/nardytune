package com.napy.musicplayer.sync

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.emc.ecs.nfsclient.nfs.io.Nfs3File
import com.emc.ecs.nfsclient.nfs.io.NfsFileInputStream
import com.emc.ecs.nfsclient.nfs.nfs3.Nfs3
import com.emc.ecs.nfsclient.rpc.CredentialUnix
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Accesso NFS (v3, solo LETTURA): elenco delle esportazioni del server, navigazione, riproduzione. */
object Nfs {
    private val cache = HashMap<String, Nfs3>()

    @Synchronized
    fun client(host: String, export: String): Nfs3 = cache.getOrPut("${host.trim()}|$export") {
        Nfs3(host.trim(), export, CredentialUnix(0, 0, null), 3)
    }

    @Synchronized
    fun forget(host: String, export: String) { cache.remove("${host.trim()}|$export") }

    fun file(host: String, export: String, rel: String): Nfs3File {
        val n = client(host, export)
        val p = "/" + rel.trim('/')
        return Nfs3File(n, p)
    }

    /** Sottocartelle di export/rel. */
    fun listDirs(host: String, export: String, rel: String): List<String> {
        return try {
            file(host, export, rel).listFiles().orEmpty()
                .filter { runCatching { it.isDirectory }.getOrDefault(false) && !Smb.hidden(it.name) }
                .map { it.name }.sortedBy { it.lowercase() }
        } catch (e: IOException) { forget(host, export); throw e }
    }

    // ---- elenco delle esportazioni: portmapper (111) -> mountd -> EXPORT
    private fun rpc(host: String, port: Int, prog: Int, vers: Int, proc: Int, args: ByteArray): DataInputStream {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 4000); s.soTimeout = 6000
            val b = ByteArrayOutputStream(); val o = DataOutputStream(b)
            o.writeInt(0x1234); o.writeInt(0); o.writeInt(2); o.writeInt(prog); o.writeInt(vers); o.writeInt(proc)
            o.writeInt(0); o.writeInt(0); o.writeInt(0); o.writeInt(0)   // credenziali AUTH_NONE + verifier
            o.write(args)
            val out = DataOutputStream(s.getOutputStream())
            out.writeInt(0x80000000.toInt() or b.size()); out.write(b.toByteArray()); out.flush()
            val ins = DataInputStream(s.getInputStream())
            val buf = ByteArrayOutputStream()
            while (true) {
                val h = ins.readInt(); val len = h and 0x7fffffff
                val part = ByteArray(len); ins.readFully(part); buf.write(part)
                if (h < 0) break
            }
            val r = DataInputStream(buf.toByteArray().inputStream())
            r.readInt(); if (r.readInt() != 1) throw IOException("risposta RPC non valida")
            if (r.readInt() != 0) throw IOException("RPC rifiutata")
            r.readInt(); r.readInt()                                   // verifier
            if (r.readInt() != 0) throw IOException("servizio NFS non disponibile")
            return r
        }
    }

    private fun str(r: DataInputStream): String {
        val n = r.readInt(); val b = ByteArray(n); r.readFully(b)
        val pad = (4 - n % 4) % 4; if (pad > 0) r.skipBytes(pad)
        return String(b, Charsets.UTF_8)
    }

    /** Percorsi esportati dal server (come "showmount -e"). */
    fun exports(host: String): List<String> {
        val h = host.trim()
        val a = ByteArrayOutputStream(); DataOutputStream(a).apply { writeInt(100005); writeInt(3); writeInt(6); writeInt(0) }
        val port = rpc(h, 111, 100000, 2, 3, a.toByteArray()).readInt()
        if (port <= 0) throw IOException("mountd non registrato sul server")
        val r = rpc(h, port, 100005, 3, 5, ByteArray(0))
        val out = ArrayList<String>()
        while (r.readInt() != 0) {
            out += str(r)
            while (r.readInt() != 0) str(r)      // gruppi/host ammessi
        }
        return out.sorted()
    }

    /** URI di riproduzione nfs://host/<export>/<percorso> (l'export e' ricavato dalle cartelle configurate). */
    fun playUri(host: String, export: String, segments: List<String>): String {
        val b = Uri.Builder().scheme("nfs").authority(host)
        export.split('/').filter { it.isNotEmpty() }.forEach { b.appendPath(it) }
        segments.forEach { b.appendPath(it) }
        return b.build().toString()
    }
}

/** DataSource ExoPlayer per nfs:// (lettura sequenziale con salto). */
@UnstableApi
class NfsDataSource(private val ctx: Context) : BaseDataSource(true) {
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        val u = dataSpec.uri; uri = u
        transferInitializing(dataSpec)
        try {
            val host = u.host ?: throw IOException("host mancante")
            val full = "/" + (u.pathSegments ?: emptyList()).joinToString("/")
            val src = SyncPrefs.sources(ctx).filter { it.proto == "nfs" && it.host.equals(host, true) }
                .filter { val e = "/" + it.share.trim('/'); full == e || full.startsWith("$e/") || e == "/" }
                .maxByOrNull { it.share.length } ?: throw IOException("cartella NFS non configurata: $host")
            val export = "/" + src.share.trim('/')
            val rel = if (export == "/") full else full.removePrefix(export)
            val f = Nfs.file(host, export, rel)
            val len = f.length()
            val ins = NfsFileInputStream(f)
            if (dataSpec.position > 0) ins.skip(dataSpec.position)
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
        remaining -= n; bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri
    override fun close() {
        try { input?.close() } catch (_: IOException) {}
        input = null; uri = null
        if (opened) { opened = false; transferEnded() }
    }
}
