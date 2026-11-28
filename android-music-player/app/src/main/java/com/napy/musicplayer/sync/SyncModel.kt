package com.napy.musicplayer.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow

/** Parametri della cartella di rete (SMB/CIFS) e della destinazione locale. */
data class SyncConfig(
    val host: String = "",
    val share: String = "",
    val remotePath: String = "",
    val user: String = "",
    val password: String = "",
    val domain: String = "",
    /** Sottocartella di Musica in cui copiare (es. "NAS"). */
    val localDir: String = "NAS"
) {
    val valid get() = host.isNotBlank() && share.isNotBlank()
}

object SyncPrefs {
    private fun p(c: Context) = c.getSharedPreferences("sync", Context.MODE_PRIVATE)
    fun load(c: Context) = p(c).let {
        SyncConfig(
            it.getString("host", "") ?: "", it.getString("share", "") ?: "", it.getString("path", "") ?: "",
            it.getString("user", "") ?: "", it.getString("pass", "") ?: "", it.getString("domain", "") ?: "",
            it.getString("local", "NAS") ?: "NAS"
        )
    }

    fun save(c: Context, s: SyncConfig) {
        p(c).edit().putString("host", s.host.trim()).putString("share", s.share.trim())
            .putString("path", s.remotePath.trim()).putString("user", s.user.trim()).putString("pass", s.password)
            .putString("domain", s.domain.trim()).putString("local", s.localDir.trim()).apply()
    }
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
    val log: List<String> = emptyList()
) {
    val done get() = copied + skipped + failed
}

/** Stato condiviso servizio <-> interfaccia (stesso processo). */
object SyncBus {
    val state = MutableStateFlow(SyncUi())
    @Volatile var cancel = false
}
