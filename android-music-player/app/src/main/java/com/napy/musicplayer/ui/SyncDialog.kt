package com.napy.musicplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

@Composable
private fun SourceCard(src: RemoteSource, enabled: Boolean, onSync: (Boolean) -> Unit, onDelete: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface1)
            .border(1.dp, if (src.sync) Violet else Border, RoundedCornerShape(16.dp)).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(if (src.sync) Violet else Surface2),
                contentAlignment = Alignment.Center
            ) { Icon(if (src.sync) Icons.Rounded.CloudDownload else Icons.Rounded.Cloud, null, tint = Color.White) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(src.label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(src.display, color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onDelete, enabled = enabled) { Icon(Icons.Rounded.Delete, "Rimuovi", tint = Pink) }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (src.sync) "Copiata sul telefono" else "Solo archivio remoto (streaming)",
                color = if (src.sync) Violet else Cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
            )
            Text("Copia", color = TextDim, fontSize = 12.sp)
            Spacer(Modifier.width(6.dp))
            Switch(
                checked = src.sync, onCheckedChange = onSync, enabled = enabled,
                colors = SwitchDefaults.colors(checkedTrackColor = Violet, checkedThumbColor = Color.White)
            )
        }
    }
}

/** Volumi rimovibili montati (USB/SD) come (nome, percorso): possibili destinazioni delle copie. */
private fun listVolumes(): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    for (base in listOf("/storage", "/mnt/media_rw")) {
        val kids = runCatching { java.io.File(base).listFiles() }.getOrNull() ?: continue
        for (k in kids) {
            if (k.name == "self" || k.name == "emulated" || !k.isDirectory || !k.canRead()) continue
            if (out.none { it.second.substringAfterLast('/') == k.name }) out += "USB/SD ${k.name}" to k.path
        }
    }
    return out
}

/** Cartelle di rete: archivio remoto in streaming e/o copia sul telefono. */
@Composable
fun SyncDialog(close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var sources by remember { mutableStateOf(SyncPrefs.sources(ctx)) }
    var localDir by remember { mutableStateOf(SyncPrefs.localDir(ctx)) }
    var localRoot by remember { mutableStateOf(SyncPrefs.localRoot(ctx)) }
    val volumes = remember { listVolumes() }
    var pickDir by remember { mutableStateOf(false) }
    var showBrowser by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    val st by SyncBus.state.collectAsStateWithLifecycle()
    val busy = st.running

    fun persist() { SyncPrefs.saveSources(ctx, sources); SyncPrefs.saveLocalDir(ctx, localDir); SyncPrefs.saveLocalRoot(ctx, localRoot) }
    if (pickDir) FolderPickDialog(
        start = localRoot,
        onPick = { localRoot = it; persist(); pickDir = false }, close = { pickDir = false }
    )
    // Android 8-9: serve il permesso di scrittura per salvare in Musica
    val writePerm = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { ok -> if (ok) SyncService.start(ctx) }
    fun startSync() {
        persist()
        val needsWrite = sources.any { it.sync } && android.os.Build.VERSION.SDK_INT <= 28 &&
            androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (needsWrite) writePerm.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) else SyncService.start(ctx)
    }

    if (showHelp) NetworkHelpDialog { showHelp = false }
    if (showBrowser) {
        RemoteBrowserDialog(sources, onAdded = { add ->
            sources = sources + add
            persist()
            showBrowser = false
            startSync()
        }, close = { showBrowser = false })
    }

    Dialog(onDismissRequest = { persist(); close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Cartelle di rete", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                        Text("Samba / SMB  ·  archivio remoto e copia", color = TextDim, fontSize = 12.sp)
                    }
                    IconButton(onClick = { showHelp = true }) { Icon(Icons.Rounded.HelpOutline, "Aiuto", tint = Cyan) }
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
                            "Il server viene solo letto: niente viene mai cancellato, modificato o spostato sulla cartella remota.",
                            color = Color.White, fontSize = 13.sp
                        )
                    }

                    Button(
                        onClick = { showBrowser = true }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Color.White)
                    ) { Icon(Icons.Rounded.CreateNewFolder, null); Spacer(Modifier.width(8.dp)); Text("Sfoglia e aggiungi cartelle", fontWeight = FontWeight.Bold) }

                    if (sources.isEmpty()) {
                        Text(
                            "Nessuna cartella aggiunta. Sfoglia un server e scegli quali cartelle ascoltare in streaming (archivio remoto) o copiare sul telefono.",
                            color = TextDim, fontSize = 13.sp
                        )
                    }
                    sources.forEach { src ->
                        SourceCard(
                            src, !busy,
                            onSync = { on -> sources = sources.map { if (it.id == src.id) it.copy(sync = on) else it }; persist() },
                            onDelete = {
                                sources = sources.filter { it.id != src.id }; persist()
                                scope.launch(Dispatchers.IO) { SmbSync.purge(ctx, src) }
                            }
                        )
                    }

                    if (true) {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface1)
                                .border(1.dp, Border, RoundedCornerShape(16.dp)).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.SaveAlt, null, tint = Violet)
                                Spacer(Modifier.width(8.dp))
                                Text("Dove salvare le copie", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                FilterChip(
                                    selected = localRoot.isEmpty(), enabled = !busy, onClick = { localRoot = ""; persist() },
                                    label = { Text("Musica (memoria interna)") },
                                    leadingIcon = { Icon(Icons.Rounded.PhoneAndroid, null) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Violet, selectedLabelColor = Color.White, selectedLeadingIconColor = Color.White)
                                )
                                volumes.forEach { (name, path) ->
                                    FilterChip(
                                        selected = localRoot == "$path/Music", enabled = !busy, onClick = { localRoot = "$path/Music"; persist() },
                                        label = { Text(name) },
                                        leadingIcon = { Icon(Icons.Rounded.Usb, null) },
                                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Violet, selectedLabelColor = Color.White, selectedLeadingIconColor = Color.White)
                                    )
                                }
                                if (localRoot.isNotEmpty() && volumes.none { localRoot == "${it.second}/Music" }) FilterChip(
                                    selected = true, enabled = !busy, onClick = { },
                                    label = { Text(localRoot.substringAfterLast('/').ifEmpty { localRoot }) },
                                    leadingIcon = { Icon(Icons.Rounded.Folder, null) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Violet, selectedLabelColor = Color.White, selectedLeadingIconColor = Color.White)
                                )
                                AssistChip(
                                    onClick = { pickDir = true }, enabled = !busy, label = { Text("Altra cartella…", color = Color.White) },
                                    leadingIcon = { Icon(Icons.Rounded.FolderOpen, null, tint = Cyan) },
                                    colors = AssistChipDefaults.assistChipColors(containerColor = Surface2)
                                )
                            }
                            Text(
                                "Destinazione: " + (if (localRoot.isEmpty()) "Musica" else localRoot) +
                                    (if (localDir.isBlank()) "" else "/${localDir.trim('/')}") + "/<cartella>/…",
                                color = Cyan, fontSize = 12.sp
                            )
                            Field(localDir, "Sottocartella (vuoto = direttamente in Musica)", { localDir = it; persist() }, "NAS", enabled = !busy)
                            if (localRoot.isNotEmpty()) Text(
                                "Scrittura su disco USB/SD: serve \"Accesso a tutti i file\" e un disco FAT32 o exFAT (NTFS spesso è in sola lettura su Android).",
                                color = TextDim, fontSize = 11.sp
                            )
                        }
                    }

                    if (!busy) {
                        Button(
                            onClick = { startSync() }, enabled = sources.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().height(54.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Color.Black)
                        ) { Icon(Icons.Rounded.Sync, null); Spacer(Modifier.width(8.dp)); Text("Aggiorna archivi e sincronizza", fontWeight = FontWeight.Bold) }
                    } else {
                        Button(
                            onClick = { SyncService.stop(ctx) }, modifier = Modifier.fillMaxWidth().height(54.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Pink, contentColor = Color.Black)
                        ) { Icon(Icons.Rounded.Stop, null); Spacer(Modifier.width(8.dp)); Text("Ferma", fontWeight = FontWeight.Bold) }
                    }

                    if (busy || st.message.isNotEmpty()) {
                        val frac = if (st.total > 0) st.done.toFloat() / st.total else 0f
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Surface1)
                                .border(1.dp, Border, RoundedCornerShape(18.dp)).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(if (busy) st.phase.ifEmpty { "In corso" } else "Ultima operazione", color = Cyan, fontWeight = FontWeight.Bold)
                            if (busy && st.found > 0 && st.total == 0) Row(verticalAlignment = Alignment.Bottom) {
                                Text("${st.found}", color = Cyan, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                                Spacer(Modifier.width(8.dp))
                                Text("brani trovati", color = TextDim, fontSize = 14.sp, modifier = Modifier.padding(bottom = 6.dp))
                            }
                            Text(st.message, color = Color.White, fontSize = 14.sp)
                            if (busy && st.total > 0) {
                                Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(Surface2)) {
                                    Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).fillMaxHeight().background(AccentBrush))
                                }
                                if (st.current.isNotEmpty()) Text(st.current, color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${size(st.bytes)} / ${size(st.totalBytes)}" + if (st.speedBps > 0) "  ·  ${size(st.speedBps)}/s" else "",
                                    color = TextDim, fontSize = 12.sp
                                )
                            } else if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape), color = Pink, trackColor = Surface2)
                            if (st.total > 0 || st.failed > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        "Gli archivi remoti compaiono nell'albero come \"☁ nome\" e si ascoltano in streaming (titolo, artista e album sono dedotti dai nomi di file e cartelle). " +
                            "Con le copie in locale, includi la cartella di destinazione se la scansione è limitata ad alcune cartelle.",
                        color = TextDim, fontSize = 11.sp
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

/** Navigatore del server: condivisioni -> cartelle, con selezione multipla e scelta archivio/copia. */
@Composable
fun RemoteBrowserDialog(existing: List<RemoteSource>, onAdded: (List<RemoteSource>) -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(existing.firstOrNull()?.server ?: Server()) }
    var connected by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf<String?>(null) }
    var path by remember { mutableStateOf(listOf<String>()) }
    var entries by remember { mutableStateOf(listOf<String>()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var copy by remember { mutableStateOf(false) }
    var proto by remember { mutableStateOf("smb") }
    var showHelp by remember { mutableStateOf(false) }
    if (showHelp) NetworkHelpDialog { showHelp = false }
    var direct by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf(listOf<Smb.Found>()) }
    var scanned by remember { mutableStateOf(false) }
    val known = remember(existing) { existing.map { it.server }.distinctBy { it.host to it.user } }

    fun load() {
        loading = true; error = ""; selected = emptySet()
        val s = server; val sh = share; val p = path.joinToString("/")
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { if (proto == "nfs") { if (sh == null) Nfs.exports(s.host.trim()) else Nfs.listDirs(s.host, sh, p) } else Smb.listDirs(s, sh, p) }
            }
            r.onSuccess { entries = it; connected = true }
                .onFailure { error = Smb.describe(it) + if (proto == "nfs") "  (NFS: il server deve esportare la cartella a questo indirizzo; alcuni NAS richiedono di consentire le porte non privilegiate)" else "" }
            loading = false
        }
    }

    fun discover() {
        scanning = true; found = emptyList()
        scope.launch {
            found = withContext(Dispatchers.IO) { runCatching { Smb.discover(if (proto == "nfs") 2049 else 445) }.getOrDefault(emptyList()) }
            scanning = false; scanned = true
        }
    }

    fun connect() {
        val d = if (proto == "nfs") null else Smb.parse(direct)
        if (d != null) { server = server.copy(host = d.first); share = d.second; path = d.third.split('/').filter { it.isNotEmpty() } }
        else { share = null; path = emptyList() }
        load()
    }

    fun up() {
        when {
            path.isNotEmpty() -> path = path.dropLast(1)
            share != null -> share = null
            else -> { connected = false; entries = emptyList(); return }
        }
        load()
    }

    fun uniqueLabel(base: String, taken: List<String>): String {
        val b = base.replace('/', '-').ifBlank { "Rete" }
        var n = 1; var l = b
        while (l in taken) { n++; l = "$b ($n)" }
        return l
    }

    fun add() {
        val taken = existing.map { it.label }.toMutableList()
        val picks: List<Triple<String, String, String>> = // label, share, path
            if (selected.isEmpty()) {
                listOf(Triple(path.lastOrNull() ?: share?.trim('/')?.substringAfterLast('/') ?: server.host, share ?: return, path.joinToString("/")))
            } else selected.sorted().map { name ->
                if (share == null) Triple(if (proto == "nfs") name.trim('/').substringAfterLast('/').ifBlank { name } else name, name, "") else Triple(name, share!!, (path + name).joinToString("/"))
            }
        val out = picks.map { (label, sh, p) ->
            val l = uniqueLabel(label, taken); taken += l
            RemoteSource(java.util.UUID.randomUUID().toString(), l, server.host.trim(), sh, p, server.user.trim(), server.password, server.domain.trim(), copy, proto)
        }
        onAdded(out)
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { if (connected) up() else close() }) { Icon(Icons.Rounded.ArrowBack, "Indietro", tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text("Sfoglia la rete", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                        if (connected) Text(
                            listOfNotNull(server.host, share).plus(path).joinToString(" / "),
                            color = Cyan, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { showHelp = true }) { Icon(Icons.Rounded.HelpOutline, "Aiuto", tint = Cyan) }
                    IconButton(onClick = close) { Icon(Icons.Rounded.Close, "Chiudi", tint = Color.White) }
                }
                if (!connected) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (known.isNotEmpty()) {
                            Text("Server usati", color = TextDim, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                known.forEach { k ->
                                    AssistChip(
                                        onClick = { server = k }, label = { Text(k.host, color = Color.White) },
                                        colors = AssistChipDefaults.assistChipColors(containerColor = Surface2),
                                        leadingIcon = { Icon(Icons.Rounded.Dns, null, tint = Cyan) }
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("smb" to "SMB / Samba", "nfs" to "NFS").forEach { (k, n) ->
                                FilterChip(
                                    selected = proto == k, onClick = { proto = k; found = emptyList(); scanned = false; error = "" },
                                    label = { Text(n, fontWeight = FontWeight.Bold) },
                                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Violet, selectedLabelColor = Color.White)
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = { discover() }, enabled = !scanning,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Cyan)
                        ) {
                            if (scanning) { CircularProgressIndicator(Modifier.size(18.dp), color = Cyan, strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Ricerca in corso…", color = Cyan) }
                            else { Icon(Icons.Rounded.Search, null, tint = Cyan); Spacer(Modifier.width(8.dp)); Text("Cerca server nella rete", color = Cyan, fontWeight = FontWeight.Bold) }
                        }
                        if (scanned && !scanning && found.isEmpty()) Text("Nessun server trovato: inserisci l'indirizzo a mano.", color = TextDim, fontSize = 12.sp)
                        if (found.isNotEmpty()) {
                            Text("Trovati nella rete", color = TextDim, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                found.forEach { f ->
                                    AssistChip(
                                        onClick = { server = server.copy(host = f.ip) },
                                        label = { Text(if (f.name.isEmpty()) f.ip else "${f.name} · ${f.ip}", color = Color.White) },
                                        colors = AssistChipDefaults.assistChipColors(containerColor = Surface2),
                                        leadingIcon = { Icon(Icons.Rounded.Storage, null, tint = Violet) }
                                    )
                                }
                            }
                        }
                        Field(server.host, "Server (IP o nome)", { server = server.copy(host = it) }, "192.168.1.10")
                        if (proto == "smb") {
                            Field(server.user, "Utente (vuoto = ospite)", { server = server.copy(user = it) })
                            Field(server.password, "Password", { server = server.copy(password = it) }, password = true)
                            Field(server.domain, "Dominio / gruppo di lavoro (facoltativo)", { server = server.copy(domain = it) }, "WORKGROUP")
                            Field(direct, "Percorso diretto (facoltativo)", { direct = it }, "smb://nas/Musica/Rock  oppure  \\\\nas\\Musica")
                        } else Text("NFS v3, sola lettura: dopo \"Connetti\" scegli una delle cartelle esportate dal server.", color = TextDim, fontSize = 12.sp)
                        Button(
                            onClick = { connect() },
                            enabled = (server.host.isNotBlank() || direct.isNotBlank()) && !loading,
                            modifier = Modifier.fillMaxWidth().height(54.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Violet, contentColor = Color.White)
                        ) {
                            if (loading) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                            else { Icon(Icons.Rounded.Wifi, null); Spacer(Modifier.width(8.dp)); Text("Connetti", fontWeight = FontWeight.Bold) }
                        }
                        if (error.isNotEmpty()) Text("Errore: $error", color = Pink, fontSize = 13.sp)
                    }
                } else {
                    Box(Modifier.weight(1f)) {
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                            if (error.isNotEmpty()) item { Text("Errore: $error", color = Pink, fontSize = 13.sp, modifier = Modifier.padding(8.dp)) }
                            if (!loading && error.isEmpty() && entries.isEmpty()) item {
                                Text(if (share == null) "Nessuna condivisione visibile." else "Nessuna sottocartella: puoi aggiungere questa cartella.", color = TextDim, modifier = Modifier.padding(8.dp))
                            }
                            items(entries) { name ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(Surface1)
                                        .clickable {
                                            if (share == null) share = name else path = path + name
                                            load()
                                        }.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(if (share == null) Icons.Rounded.Storage else Icons.Rounded.Folder, null, tint = Violet)
                                    Spacer(Modifier.width(12.dp))
                                    Text(name, color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Checkbox(
                                        checked = name in selected,
                                        onCheckedChange = { selected = if (it) selected + name else selected - name },
                                        colors = CheckboxDefaults.colors(checkedColor = Cyan, checkmarkColor = Color.Black, uncheckedColor = TextDim)
                                    )
                                }
                            }
                        }
                        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter), color = Pink, trackColor = Surface1)
                    }
                    Column(Modifier.fillMaxWidth().background(Surface1).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (copy) "Copia sul telefono" else "Solo archivio remoto", color = if (copy) Violet else Cyan, fontWeight = FontWeight.Bold)
                                Text(
                                    if (copy) "I brani vengono scaricati in Musica" else "Streaming dal server, nessuna copia",
                                    color = TextDim, fontSize = 12.sp
                                )
                            }
                            Switch(
                                checked = copy, onCheckedChange = { copy = it },
                                colors = SwitchDefaults.colors(checkedTrackColor = Violet, checkedThumbColor = Color.White)
                            )
                        }
                        val canAdd = selected.isNotEmpty() || share != null
                        Button(
                            onClick = { add() }, enabled = canAdd && !loading,
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Color.Black)
                        ) {
                            Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(8.dp))
                            Text(
                                if (selected.isNotEmpty()) "Aggiungi ${selected.size} selezionate" else if (canAdd) "Aggiungi questa cartella" else "Seleziona una condivisione / esportazione",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class HelpSec(val icon: androidx.compose.ui.graphics.vector.ImageVector, val title: String, val color: Color, val lines: List<String>)

private val helpSections = listOf(
    HelpSec(Icons.Rounded.Info, "Come funziona", Cyan, listOf(
        "Le cartelle di rete si aggiungono da \"Sfoglia e aggiungi cartelle\": scegli il protocollo (SMB/Samba oppure NFS), connettiti al server e spunta le cartelle da usare.",
        "Per ogni cartella scegli: SOLO ARCHIVIO REMOTO (i brani restano sul server e si ascoltano in streaming) oppure COPIA SUL TELEFONO (i brani vengono scaricati in Musica/<cartella locale>).",
        "Il server viene solo LETTO: niente viene mai cancellato, modificato o spostato.",
        "Gli archivi remoti compaiono nell'albero come \"☁ nome\". Titolo, artista e album sono dedotti dai nomi di file e cartelle (leggere i tag via rete sarebbe troppo lento).",
        "\"Aggiorna archivi e sincronizza\" rilegge i server: aggiunge i brani nuovi e toglie quelli spariti."
    )),
    HelpSec(Icons.Rounded.Storage, "SMB / Samba", Violet, listOf(
        "Server: indirizzo IP (es. 192.168.1.10) o nome del NAS/PC.",
        "Utente vuoto = accesso ospite. Prova prima l'accesso anonimo (Samba \"guest ok\", moOde) e poi l'utente GUEST (Windows).",
        "Con utente e password inserisci le credenziali del NAS; il dominio / gruppo di lavoro (es. WORKGROUP) è facoltativo.",
        "Percorso diretto: puoi incollare smb://nas/Musica/Rock oppure \\\\nas\\Musica\\Rock e \"Connetti\" entra subito in quella cartella, senza passare dall'elenco delle condivisioni.",
        "Le condivisioni nascoste (che finiscono con $) e le cartelle che iniziano con . @ # non vengono mostrate.",
        "Supporta SMB 1, 2 e 3. Se la connessione fallisce controlla che l'utente abbia accesso in lettura alla condivisione."
    )),
    HelpSec(Icons.Rounded.Dns, "NFS (v3, sola lettura)", Violet, listOf(
        "Dopo \"Connetti\" l'app chiede al server l'elenco delle cartelle esportate (come \"showmount -e\"): scegline una e naviga nelle sottocartelle.",
        "NFS non usa utente e password: l'app si presenta come utente root (uid 0), come fa \"mount\" senza opzioni.",
        "Funziona solo con NFSv3: un server solo NFSv4 non è supportato.",
        "La cartella deve essere esportata verso l'indirizzo IP del telefono o dell'autoradio. Se il server mappa root su un utente anonimo (squash), quell'utente deve poter leggere i file.",
        "Porte non privilegiate: un'app Android non può usare le porte sotto la 1024 e molti NAS le rifiutano. Su Synology/QNAP abilita nelle regole NFS \"consenti connessioni da porte non privilegiate\"; su Linux aggiungi l'opzione insecure in /etc/exports e ricarica con exportfs -ra."
    )),
    HelpSec(Icons.Rounded.Search, "Cerca server nella rete", Cyan, listOf(
        "Il pulsante controlla gli indirizzi della rete a cui sei collegato (sottorete /24) e mostra come chip i server trovati, con nome e IP. Con SMB cerca sulla porta 445, con NFS sulla 2049.",
        "Un tocco sul chip compila l'indirizzo del server. Se non trova nulla, inserisci l'indirizzo a mano: telefono e server devono essere sulla stessa rete (Wi-Fi o LAN)."
    )),
    HelpSec(Icons.Rounded.Build, "Se qualcosa non va", Pink, listOf(
        "\"Errore\" alla connessione: controlla indirizzo, protocollo scelto (SMB o NFS) e che il servizio sia attivo sul NAS.",
        "Autoradio o telefono senza Wi-Fi sulla stessa rete del server: non può raggiungerlo.",
        "Destinazione delle copie: di base la cartella Musica; con \"Altra cartella…\" scegli qualsiasi cartella del dispositivo. Sotto, la cartella Musica della memoria interna; puoi scegliere un disco USB o una scheda SD e una sottocartella (anche vuota). La scrittura su USB/SD richiede \"Accesso a tutti i file\" e un disco FAT32 o exFAT.",
        "Brani copiati in locale: se la scansione è limitata ad alcune cartelle, includi anche Musica/<cartella locale>.",
        "Rimuovere una cartella di rete toglie solo i brani dalla libreria dell'app: il server non viene toccato."
    ))
)

/** Guida alle cartelle di rete: SMB, NFS, ricerca server, risoluzione problemi. */
@Composable
fun NetworkHelpDialog(close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Aiuto · rete", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                        Text("Samba / SMB, NFS e ricerca dei server", color = TextDim, fontSize = 12.sp)
                    }
                    IconButton(onClick = close) { Icon(Icons.Rounded.Close, "Chiudi", tint = Color.White) }
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    helpSections.forEach { sec ->
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Surface1)
                                .border(1.dp, Border, RoundedCornerShape(18.dp)).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(36.dp).clip(CircleShape).background(sec.color.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
                                    Icon(sec.icon, null, tint = sec.color)
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(sec.title, color = sec.color, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            }
                            sec.lines.forEach { l ->
                                Row {
                                    Text("•", color = sec.color, modifier = Modifier.padding(end = 8.dp))
                                    Text(l, color = Color.White, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

/** Navigatore di cartelle del dispositivo per scegliere la destinazione delle copie. */
@Composable
fun FolderPickDialog(start: String, onPick: (String) -> Unit, close: () -> Unit) {
    // cur == null: elenco dei punti di partenza (memoria interna, USB/SD, ...)
    var cur by remember { mutableStateOf<java.io.File?>(java.io.File(start).takeIf { it.isDirectory && it.canRead() }) }
    val roots = remember {
        val r = LinkedHashMap<String, java.io.File>()
        runCatching { r["Memoria interna"] = android.os.Environment.getExternalStorageDirectory() }
        listVolumes().forEach { (n, p) -> r[n] = java.io.File(p) }
        for (p in listOf("/storage", "/mnt/media_rw", "/mnt")) java.io.File(p).takeIf { it.isDirectory }?.let { r["Radice $p"] = it }
        r.entries.filter { it.value.isDirectory }.map { it.key to it.value }
    }
    val kids: List<java.io.File>? = remember(cur) {
        cur?.let { d ->
            runCatching { d.listFiles() }.getOrNull()?.filter { it.isDirectory && !it.name.startsWith(".") && it.name != "self" }
                ?.sortedBy { it.name.lowercase() }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { val c = cur; if (c == null) close() else cur = c.parentFile?.takeIf { it.canRead() && it.path != "/" } }) {
                        Icon(Icons.Rounded.ArrowBack, "Su", tint = Color.White)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Scegli la destinazione", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                        Text(cur?.path ?: "Punti di partenza", color = Cyan, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = close) { Icon(Icons.Rounded.Close, "Chiudi", tint = Color.White) }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    if (cur == null) {
                        items(roots) { (name, f) -> FolderRow(name, f.path, Icons.Rounded.Storage) { cur = f } }
                    } else {
                        if (kids == null) item {
                            Text(
                                "Cartella non leggibile. Concedi \"Accesso a tutti i file\" all'app (schermata dei permessi) e riprova.",
                                color = Pink, modifier = Modifier.padding(8.dp)
                            )
                        } else if (kids.isEmpty()) item { Text("Nessuna sottocartella: puoi usare questa cartella.", color = TextDim, modifier = Modifier.padding(8.dp)) }
                        items(kids ?: emptyList()) { k -> FolderRow(k.name, null, Icons.Rounded.Folder) { cur = k } }
                    }
                }
                Column(Modifier.fillMaxWidth().background(Surface1).padding(16.dp)) {
                    Button(
                        onClick = { cur?.let { onPick(it.path) } }, enabled = cur != null,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Color.Black)
                    ) {
                        Icon(Icons.Rounded.Check, null); Spacer(Modifier.width(8.dp))
                        Text(if (cur == null) "Scegli prima un volume" else "Usa questa cartella", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderRow(name: String, sub: String?, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(Surface1)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = Violet)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, color = TextDim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = TextDim)
    }
}
