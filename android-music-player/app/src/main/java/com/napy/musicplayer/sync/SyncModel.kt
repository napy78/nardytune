package com.napy.musicplayer.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Prefisso dei percorsi virtuali degli archivi remoti nell'albero della libreria. */
const val REMOTE_ROOT = "/☁ "

/** Credenziali di un server SMB. */
data class Server(val host: String = "", val user: String = "", val password: String = "", val domain: String = "")

/**
 * Una cartella di rete aggiunta dall'utente.
 * sync = false: ARCHIVIO REMOTO (i brani restano sul server e vengono riprodotti in streaming)
 * sync = true : i brani vengono COPIATI sul telefono in Musica/<cartella locale>/<nome>.
 */
data class RemoteSource(
    val id: String,
    val label: String,
    val host: String,
    val share: String,
    val path: String,
    val user: String,
    val password: String,
    val domain: String,
    val sync: Boolean,
    val proto: String = "smb"            // "smb" oppure "nfs" (per NFS: share = percorso esportato)
) {
    val server get() = Server(host, user, password, domain)
    val prefix get() = "$REMOTE_ROOT$label"
    val display get() = (if (proto == "nfs") "nfs://" else "") + "$host/${share.trim('/')}" + if (path.isBlank()) "" else "/$path"
}

object SyncPrefs {
    private fun p(c: Context) = c.getSharedPreferences("sync", Context.MODE_PRIVATE)

    fun sources(c: Context): List<RemoteSource> = runCatching {
        val a = JSONArray(p(c).getString("sources", "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            RemoteSource(
                o.getString("id"), o.getString("label"), o.getString("host"), o.getString("share"),
                o.optString("path"), o.optString("user"), o.optString("pass"), o.optString("domain"), o.optBoolean("sync"), o.optString("proto", "smb")
            )
        }
    }.getOrDefault(emptyList())

    fun saveSources(c: Context, l: List<RemoteSource>) {
        val a = JSONArray()
        l.forEach {
            a.put(
                JSONObject().put("id", it.id).put("label", it.label).put("host", it.host).put("share", it.share)
                    .put("path", it.path).put("user", it.user).put("pass", it.password)
                    .put("domain", it.domain).put("sync", it.sync).put("proto", it.proto)
            )
        }
        p(c).edit().putString("sources", a.toString()).apply()
    }

    /** Volume di destinazione delle copie: "" = Musica della memoria interna, altrimenti radice di USB/SD (es. /storage/1234-ABCD). */
    fun localRoot(c: Context) = p(c).getString("localRoot", "") ?: ""
    fun saveLocalRoot(c: Context, s: String) { p(c).edit().putString("localRoot", s).apply() }

    fun localDir(c: Context) = p(c).getString("local", "NAS") ?: "NAS"
    fun saveLocalDir(c: Context, s: String) { p(c).edit().putString("local", s.trim()).apply() }
}

data class SyncUi(
    val running: Boolean = false,
    val message: String = "",
    val phase: String = "",
    val total: Int = 0,
    val copied: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val bytes: Long = 0,
    val totalBytes: Long = 0,
    val current: String = "",
    val speedBps: Long = 0,
    val found: Int = 0,
    val log: List<String> = emptyList()
) {
    val done get() = copied + skipped + failed
}

/** Stato condiviso servizio <-> interfaccia (stesso processo). */
object SyncBus {
    val state = MutableStateFlow(SyncUi())
    @Volatile var cancel = false
}
