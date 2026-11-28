package com.napy.musicplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.napy.musicplayer.sync.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun size(b: Long): String = when {
    b >= 1L shl 30 -> "%.2f GB".format(b / 1073741824.0)
    b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
    else -> "${b / 1024} KB"
}

@Composable
private fun Field(
    value: String, label: String, onChange: (String) -> Unit, hint: String = "",
    password: Boolean = false, enabled: Boolean = true
) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text(label) }, placeholder = { if (hint.isNotEmpty()) Text(hint, color = Border) },
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Uri),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Cyan, unfocusedBorderColor = Border,
            focusedLabelColor = Cyan, unfocusedLabelColor = TextDim,
            focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Cyan,
            focusedContainerColor = Surface1, unfocusedContainerColor = Surface1,
            disabledContainerColor = Surface1, disabledTextColor = TextDim, disabledBorderColor = Border
        )
    )
}

@Composable
private fun Tile(value: String, label: String, color: Color, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(Surface1).border(1.dp, Border, RoundedCornerShape(16.dp)).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(value, color = color, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
        Text(label, color = TextDim, fontSize = 11.sp)
    }
}

/** Mappa una cartella di rete SMB (Samba/NAS/PC Windows) e la sincronizza in sola copia verso Musica. */
@Composable
fun SyncDialog(close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cfg by remember { mutableStateOf(SyncPrefs.load(ctx)) }
    val st by SyncBus.state.collectAsStateWithLifecycle()
    var testMsg by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val busy = st.running

    fun persist() = SyncPrefs.save(ctx, cfg)
    // Android 8-9: serve il permesso di scrittura per salvare in Musica
    val writePerm = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { ok -> if (ok) SyncService.start(ctx) }
    fun startSync() {
        persist()
        if (android.os.Build.VERSION.SDK_INT <= 28 && androidx.core.content.ContextCompat.checkSelfPermission(
                ctx, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) writePerm.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) else SyncService.start(ctx)
    }

    Dialog(onDismissRequest = { persist(); close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Cartella di rete", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                        Text("Samba / SMB  →  Musica del telefono", color = TextDim, fontSize = 12.sp)
                    }
                    IconButton(onClick = { persist(); close() }) { Icon(Icons.Rounded.Close, "Chiudi", tint = Color.White) }
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Surface2).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Shield, null, tint = Cyan)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Sincronizzazione a senso unico: i file vengono solo letti dal server e copiati qui. " +
                                "Niente viene mai cancellato, modificato o spostato sulla cartella remota.",
                            color = Color.White, fontSize = 13.sp
                        )
                    }
                    Field(cfg.host, "Server (IP o nome)", { cfg = cfg.copy(host = it) }, "192.168.1.10", enabled = !busy)
                    Field(cfg.share, "Condivisione", { cfg = cfg.copy(share = it) }, "musica", enabled = !busy)
                    Field(cfg.remotePath, "Cartella nella condivisione (facoltativa)", { cfg = cfg.copy(remotePath = it) }, "Album/Rock", enabled = !busy)
                    Field(cfg.user, "Utente (vuoto = ospite)", { cfg = cfg.copy(user = it) }, enabled = !busy)
                    Field(cfg.password, "Password", { cfg = cfg.copy(password = it) }, password = true, enabled = !busy)
                    Field(cfg.domain, "Dominio / gruppo di lavoro (facoltativo)", { cfg = cfg.copy(domain = it) }, "WORKGROUP", enabled = !busy)
                    Field(cfg.localDir, "Copia in Musica/", { cfg = cfg.copy(localDir = it) }, "NAS", enabled = !busy)

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                persist(); testing = true; testMsg = "Connessione..."
                                scope.launch {
                                    testMsg = withContext(Dispatchers.IO) {
                                        runCatching { SmbSync(ctx.applicationContext).test(cfg) }
                                            .getOrElse { "Errore: ${it.message ?: it.javaClass.simpleName}" }
                                    }
                                    testing = false
                                }
                            },
                            enabled = cfg.valid && !busy && !testing, modifier = Modifier.weight(1f).height(52.dp)
                        ) { Icon(Icons.Rounded.Wifi, null); Spacer(Modifier.width(6.dp)); Text("Prova") }
                        if (!busy) {
                            Button(
                                onClick = { startSync() },
                                enabled = cfg.valid && !testing, modifier = Modifier.weight(2f).height(52.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Color.White)
                            ) { Icon(Icons.Rounded.CloudDownload, null); Spacer(Modifier.width(8.dp)); Text("Sincronizza ora", fontWeight = FontWeight.Bold) }
                        } else {
                            Button(
                                onClick = { SyncService.stop(ctx) }, modifier = Modifier.weight(2f).height(52.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Pink, contentColor = Color.Black)
                            ) { Icon(Icons.Rounded.Stop, null); Spacer(Modifier.width(8.dp)); Text("Ferma", fontWeight = FontWeight.Bold) }
                        }
                    }
                    if (testMsg.isNotEmpty()) Text(testMsg, color = if (testMsg.startsWith("Errore")) Pink else Cyan, fontSize = 13.sp)

                    if (busy || st.message.isNotEmpty()) {
                        val frac = if (st.total > 0) st.done.toFloat() / st.total else 0f
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Surface1)
                                .border(1.dp, Border, RoundedCornerShape(18.dp)).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(if (busy) st.phase.ifEmpty { "In corso" } else "Ultima sincronizzazione", color = Cyan, fontWeight = FontWeight.Bold)
                            Text(st.message, color = Color.White, fontSize = 14.sp)
                            if (busy) {
                                Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(Surface2)) {
                                    Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).fillMaxHeight().background(AccentBrush))
                                }
                                if (st.current.isNotEmpty()) Text(st.current, color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${size(st.bytes)} / ${size(st.totalBytes)}" + if (st.speedBps > 0) "  ·  ${size(st.speedBps)}/s" else "",
                                    color = TextDim, fontSize = 12.sp
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Tile("${st.copied}", "copiati", Cyan, Modifier.weight(1f))
                                Tile("${st.skipped}", "già presenti", Violet, Modifier.weight(1f))
                                Tile("${st.failed}", "errori", if (st.failed > 0) Pink else TextDim, Modifier.weight(1f))
                            }
                            if (st.log.isNotEmpty()) {
                                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Bg).padding(8.dp)) {
                                    st.log.takeLast(8).forEach {
                                        Text(it, color = if (it.startsWith("✗") || it.startsWith("Errore")) Pink else TextDim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        "Suggerimento: se la libreria ha un elenco di cartelle da includere, aggiungi anche Musica/${cfg.localDir.ifBlank { "NAS" }}.",
                        color = TextDim, fontSize = 11.sp
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}
