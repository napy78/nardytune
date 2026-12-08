package com.napy.musicplayer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import coil.compose.AsyncImage
import com.napy.musicplayer.data.Folder
import com.napy.musicplayer.data.Track

fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    return if (h > 0) "%d:%02d:%02d".format(h, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

// ------------------------------------------------------------------ copertina
fun Track.art() = ArtKey(uri, path, artist, album, title)
fun Folder.art() = ArtKey(artUri, artPath, artArtist, artAlbum, artTitle, dir = path)
fun PlayerUi.art() = ArtKey(uri, path, artist, album, title)

@Composable
fun Cover(
    key: ArtKey?, size: androidx.compose.ui.unit.Dp, radius: androidx.compose.ui.unit.Dp = 12.dp,
    modifier: Modifier = Modifier, placeholder: ImageVector = Icons.Rounded.MusicNote
) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(radius)).background(Brush.linearGradient(listOf(Surface2, Surface1)))
            .border(1.dp, Border, RoundedCornerShape(radius)),
        contentAlignment = Alignment.Center
    ) {
        Icon(placeholder, null, tint = TextDim, modifier = Modifier.size(size * 0.5f))
        if (key != null && key.uri.isNotEmpty()) {
            AsyncImage(key, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** Mini equalizzatore animato accanto al brano in riproduzione. */
@Composable
fun EqBars(animate: Boolean, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "eq")
    Row(modifier.height(18.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        listOf(420, 560, 340).forEach { d ->
            val h by t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(d, easing = LinearEasing), RepeatMode.Reverse), label = "b$d")
            Box(Modifier.width(3.dp).fillMaxHeight(if (animate) h else 0.3f).clip(RoundedCornerShape(2.dp)).background(AccentBrush))
        }
    }
}

// ------------------------------------------------------------------ app
@Composable
fun AppScreen(vm: MainViewModel, granted: Boolean, askPermission: () -> Unit, openFiles: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val libCount by vm.trackCount.collectAsStateWithLifecycle()
    val scanSt by vm.scan.collectAsStateWithLifecycle()
    var showPlayer by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { vm.openPlayer.collect { showPlayer = true } }
    BackHandler(showPlayer) { showPlayer = false }

    BoxWithConstraints(Modifier.fillMaxSize().background(BgBrush)) {
        // Schermo largo (autoradio): navigazione cartelle a tutta altezza a sinistra, player e comandi a destra
        val split = maxWidth >= 600.dp && maxWidth > maxHeight * 1.3f && granted && (libCount > 0 || scanSt.running)
        if (split) {
            Row(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Column(Modifier.weight(0.4f).fillMaxHeight()) {
                    Header(vm, compact = true)
                    TabBar(tab) { tab = it }
                    if (tab == 0) BrowseModeBar(vm, compact = true)
                    Spacer(Modifier.weight(1f))
                    if (ui.hasMedia) MiniPlayer(vm, ui, compact = true) { showPlayer = true }
                }
                Column(Modifier.weight(0.6f).fillMaxHeight()) {
                    Box(Modifier.weight(1f).clipToBounds()) {
                        if (tab == 0) TreeBrowser(vm, ui, showModes = false) else AllTracks(vm, ui)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Header(vm)
                if (!granted || (libCount == 0 && !scanSt.running)) {
                    PermissionCard(granted, askPermission, openFiles) { vm.rescan() }
                } else {
                    TabBar(tab) { tab = it }
                    Box(Modifier.weight(1f)) {
                        if (tab == 0) TreeBrowser(vm, ui) else AllTracks(vm, ui)
                    }
                }
                if (ui.hasMedia) MiniPlayer(vm, ui) { showPlayer = true }
                Spacer(Modifier.navigationBarsPadding())
            }
        }
        AnimatedVisibility(
            showPlayer && ui.hasMedia,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) { NowPlaying(vm, ui) { showPlayer = false } }
    }
}

@Composable
fun Header(vm: MainViewModel, compact: Boolean = false) {
    val count by vm.trackCount.collectAsStateWithLifecycle()
    val scan by vm.scan.collectAsStateWithLifecycle()
    val included by vm.included.collectAsStateWithLifecycle()
    var showPicker by remember { mutableStateOf(false) }
    var showSync by remember { mutableStateOf(false) }
    val sync by com.napy.musicplayer.sync.SyncBus.state.collectAsStateWithLifecycle()
    if (showSync) SyncDialog { showSync = false }
    if (showPicker) ScanFoldersDialog(vm, included.toSet()) { showPicker = false }
    val spin = rememberInfiniteTransition(label = "spin")
    val angle by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "a")
    Row(Modifier.fillMaxWidth().padding(start = if (compact) 12.dp else 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                "NardiTune",
                style = TextStyle(brush = AccentBrush, fontSize = if (compact) 20.sp else 28.sp, fontWeight = FontWeight.ExtraBold),
                maxLines = 1, softWrap = false
            )
            Text(
                if (scan.message.isNotEmpty()) scan.message else "$count brani in libreria",
                color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = { vm.loadPickList(); showPicker = true }, modifier = Modifier.size(if (compact) 40.dp else 52.dp).clip(CircleShape).background(Surface1)) {
            BadgedBox(badge = { if (included.isNotEmpty()) Badge { Text("${included.size}") } }) {
                Icon(Icons.Rounded.CreateNewFolder, "Cartelle da scansionare", tint = Color.White)
            }
        }
        Spacer(Modifier.width(if (compact) 4.dp else 8.dp))
        IconButton(onClick = { showSync = true }, modifier = Modifier.size(if (compact) 40.dp else 52.dp).clip(CircleShape).background(Surface1)) {
            Icon(Icons.Rounded.CloudDownload, "Cartella di rete", tint = if (sync.running) Pink else Color.White)
        }
        Spacer(Modifier.width(if (compact) 4.dp else 8.dp))
        IconButton(onClick = vm::rescan, modifier = Modifier.size(if (compact) 40.dp else 52.dp).clip(CircleShape).background(Surface1)) {
            Icon(Icons.Rounded.Refresh, "Aggiorna libreria", tint = Cyan, modifier = Modifier.rotate(if (scan.running) angle else 0f))
        }
    }
    if (scan.running) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(18.dp))
                .background(Surface1).border(1.dp, Border, RoundedCornerShape(18.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                when (scan.phase) { 0 -> "Ricerca dei file audio"; 1 -> "Lettura dei tag"; else -> "Aggiornamento libreria" },
                color = Cyan, fontWeight = FontWeight.Bold
            )
            if (scan.phase <= 1) Row(verticalAlignment = Alignment.Bottom) {
                Text("${scan.n}", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (scan.phase == 0) "brani trovati" else "di ${scan.total} brani letti",
                    color = TextDim, fontSize = 14.sp, modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            if (scan.phase == 1 && scan.total > 0)
                Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(Surface2)) {
                    Box(Modifier.fillMaxWidth((scan.n.toFloat() / scan.total).coerceIn(0f, 1f)).fillMaxHeight().background(AccentBrush))
                }
            else LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape), color = Pink, trackColor = Surface2)
        }
    }
    if (scan.running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 20.dp).clip(CircleShape), color = Pink, trackColor = Surface1)
}

/** Selettore a schermo intero: spunta le cartelle da includere nella scansione (nessuna spunta = tutta la memoria). */
@Composable
fun ScanFoldersDialog(vm: MainViewModel, initial: Set<String>, close: () -> Unit) {
    val list by vm.pickList.collectAsStateWithLifecycle()
    val selected = remember { mutableStateListOf<String>().apply { addAll(initial) } }
    val open = remember { mutableStateListOf<String>() }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = close,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
            Text("Cartelle da scansionare", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
            Spacer(Modifier.height(4.dp))
            Text(
                if (selected.isEmpty()) "Nessuna spunta: viene scansionata tutta la memoria."
                else "Verranno scansionate solo le ${selected.size} cartelle spuntate (con le loro sottocartelle).",
                color = TextDim, fontSize = 14.sp
            )
            Spacer(Modifier.height(8.dp))

            val all = list
            if (all == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Pink) }
            } else {
                val kids = remember(all) { all.groupBy { it.parent } }
                val root = remember(all) {
                    var r = ""
                    while (true) {
                        val k = kids[r] ?: break
                        if (k.size == 1 && k[0].own == 0) r = k[0].path else break
                    }
                    r
                }
                // righe visibili: (cartella, profondita')
                val rows = ArrayList<Pair<com.napy.musicplayer.data.PickFolder, Int>>()
                fun walk(parent: String, d: Int) {
                    for (f in kids[parent].orEmpty()) {
                        rows += f to d
                        if (f.path in open) walk(f.path, d + 1)
                    }
                }
                walk(root, 0)

                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(rows, key = { it.first.path }) { (f, depth) ->
                        val viaParent = selected.any { f.path.startsWith("$it/") }
                        val checked = f.path in selected || viaParent
                        val hasKids = kids[f.path].orEmpty().isNotEmpty()
                        val isOpen = f.path in open
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp * depth).padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(12.dp)).background(if (checked) Surface2 else Surface1)
                                .border(1.dp, if (checked) Cyan else Border, RoundedCornerShape(12.dp))
                                .padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(44.dp).clickable(enabled = hasKids) { if (isOpen) open.remove(f.path) else open.add(f.path) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (hasKids) Icon(Icons.Rounded.ChevronRight, if (isOpen) "Chiudi" else "Apri", tint = Color.White, modifier = Modifier.size(28.dp).rotate(if (isOpen) 90f else 0f))
                            }
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(f.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (viaParent) "${f.total} brani · inclusa dalla cartella superiore" else "${f.total} brani",
                                    color = TextDim, fontSize = 12.sp
                                )
                            }
                            Checkbox(
                                checked = checked, enabled = !viaParent,
                                onCheckedChange = {
                                    if (f.path in selected) selected.remove(f.path)
                                    else { selected.removeAll { s -> s.startsWith(f.path + "/") }; selected.add(f.path) }
                                },
                                colors = CheckboxDefaults.colors(checkedColor = Cyan, checkmarkColor = Bg, uncheckedColor = TextDim, disabledCheckedColor = Cyan.copy(alpha = 0.5f))
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(close, Modifier.weight(1f)) { Text("Annulla") }
                TextButton({ selected.clear() }, Modifier.weight(1f)) { Text("Tutta la memoria", color = Cyan) }
                Button(
                    onClick = { vm.saveIncluded(selected.toSet()); close() },
                    colors = ButtonDefaults.buttonColors(containerColor = Violet),
                    modifier = Modifier.weight(1.3f)
                ) { Text("Applica", color = Color.White, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
fun PermissionCard(granted: Boolean, ask: () -> Unit, openFiles: () -> Unit, rescan: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Rounded.LibraryMusic, null, tint = Violet, modifier = Modifier.size(80.dp))
        Spacer(Modifier.height(16.dp))
        Text(
            if (granted) "Nessun brano trovato. Se la musica è su un disco USB o una scheda SD, concedi l'accesso a tutti i file."
            else "Serve l'accesso ai file audio per creare la libreria.",
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = TextDim
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!granted) Button(ask, colors = ButtonDefaults.buttonColors(containerColor = Violet)) { Text("Consenti accesso") }
            Button(openFiles, colors = ButtonDefaults.buttonColors(containerColor = Pink)) { Text("Accesso a tutti i file (USB/SD)") }
            if (granted) Button(rescan, colors = ButtonDefaults.buttonColors(containerColor = Surface2)) { Text("Riscansiona") }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Se il dispositivo non mostra nessuna richiesta, da PC: adb shell pm grant com.napy.musicplayer android.permission.READ_EXTERNAL_STORAGE " +
                "e adb shell appops set com.napy.musicplayer MANAGE_EXTERNAL_STORAGE allow",
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = TextDim, fontSize = 11.sp
        )
    }
}

@Composable
fun TabBar(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clip(RoundedCornerShape(24.dp)).background(Surface1).padding(4.dp)
    ) {
        listOf("Cartelle" to Icons.Rounded.AccountTree, "Cerca" to Icons.Rounded.Search).forEachIndexed { i, (label, icon) ->
            val on = i == selected
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                    .background(if (on) AccentBrush else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)))
                    .clickable { onSelect(i) }.padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(icon, null, tint = if (on) Color.White else TextDim, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(label, color = if (on) Color.White else TextDim, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

// ------------------------------------------------------------------ albero cartelle
private val INDENT = 22.dp

/** Selettore Cartelle / Artisti / Album (+ "Comprimi tutto"). */
@Composable
fun BrowseModeBar(vm: MainViewModel, compact: Boolean = false) {
    val open by vm.expanded.collectAsStateWithLifecycle()
    val mode by vm.browseMode.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().padding(horizontal = if (compact) 8.dp else 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)) {
        listOf("Cartelle", "Artisti", "Album").forEachIndexed { i, label ->
            val on = i == mode
            Text(
                label, color = if (on) Color.White else TextDim, fontWeight = FontWeight.SemiBold, fontSize = if (compact) 13.sp else 14.sp, maxLines = 1, softWrap = false,
                modifier = Modifier.clip(RoundedCornerShape(20.dp))
                    .background(if (on) AccentBrush else Brush.linearGradient(listOf(Surface1, Surface1)))
                    .border(1.dp, if (on) Cyan else Border, RoundedCornerShape(20.dp))
                    .clickable { vm.browseMode.value = i }.padding(horizontal = if (compact) 10.dp else 16.dp, vertical = 8.dp)
            )
        }
        Spacer(Modifier.weight(1f))
        if (open.isNotEmpty()) {
            if (compact) {
                Box(Modifier.size(38.dp).clip(CircleShape).background(Surface1).border(1.dp, Border, CircleShape).clickable { vm.collapseAll() }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.UnfoldLess, "Comprimi tutto", tint = Cyan, modifier = Modifier.size(24.dp))
                }
            } else Text(
                "Comprimi tutto", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, softWrap = false,
                modifier = Modifier.clip(CircleShape).clickable { vm.collapseAll() }.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
fun TreeBrowser(vm: MainViewModel, ui: PlayerUi, showModes: Boolean = true) {
    val rows by vm.tree.collectAsStateWithLifecycle()
    val open by vm.expanded.collectAsStateWithLifecycle()
    val mode by vm.browseMode.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        if (showModes) BrowseModeBar(vm)
        if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Nessun brano trovato.\nPremi il pulsante di aggiornamento in alto.", color = TextDim, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
            items(rows, key = { it.key }) { node ->
                when (node) {
                    is FolderNode -> FolderRow(node, onToggle = { vm.toggleFolder(node.folder.path) },
                        onPlay = { if (mode == 0) vm.playFolder(node.folder.path, false) else vm.playScope(node.folder.path) })
                    is TrackNode -> TreeTrackRow(node, ui) { vm.playFromTree(node.track, node.group) }
                }
            }
        }
    }
}

/** Disegna le linee verticali guida dell'albero, una per ogni livello di profondita'. */
private fun Modifier.treeGuides(depth: Int) = drawBehind {
    val step = INDENT.toPx()
    for (d in 0 until depth) {
        val x = step * d + step / 2
        drawLine(Border, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), 2.dp.toPx())
    }
}

@Composable
fun FolderRow(n: FolderNode, onToggle: () -> Unit, onPlay: () -> Unit) {
    val rot by animateFloatAsState(if (n.open) 90f else 0f, label = "chev")
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().treeGuides(n.depth).padding(start = INDENT * n.depth, top = 3.dp, bottom = 3.dp)) {
        Row(
            Modifier.weight(1f).clip(shape).background(if (n.open) Surface2 else Surface1)
                .border(1.dp, if (n.open) Cyan else Border, shape)
                .clickable(onClick = onToggle).padding(start = 6.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.ChevronRight, if (n.open) "Chiudi" else "Apri", tint = Color.White, modifier = Modifier.size(30.dp).rotate(rot))
            Cover(n.folder.art(), 54.dp, 12.dp, placeholder = Icons.Rounded.Folder)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(n.folder.name, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text((if (n.sub.isNotBlank()) n.sub + " · " else "") + "${n.folder.trackCount} brani", color = TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(46.dp).clip(CircleShape).background(AccentBrush).clickable(onClick = onPlay), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, "Riproduci cartella", tint = Color.White, modifier = Modifier.size(30.dp))
            }
        }
    }
}

@Composable
fun TreeTrackRow(n: TrackNode, ui: PlayerUi, onClick: () -> Unit) {
    val t = n.track
    val active = ui.mediaId == t.id.toString()
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().treeGuides(n.depth).padding(start = INDENT * n.depth, top = 2.dp, bottom = 2.dp)) {
        Row(
            Modifier.weight(1f).clip(shape).background(if (active) Surface2 else Bg.copy(alpha = 0.6f))
                .border(1.dp, if (active) Cyan else Border.copy(alpha = 0.6f), shape)
                .clickable(onClick = onClick).padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Cover(t.art(), 44.dp, 10.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (active) Cyan else Color.White)
                Text(
                    listOf(t.artist, t.fileName.substringAfterLast('.', "").uppercase(), fmt(t.durationMs)).filter { it.isNotBlank() }.joinToString(" · "),
                    color = TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            if (active) EqBars(ui.playing)
        }
    }
}

// ------------------------------------------------------------------ brani
@Composable
fun AllTracks(vm: MainViewModel, ui: PlayerUi) {
    val q by vm.query.collectAsStateWithLifecycle()
    val list by vm.searchResults.collectAsStateWithLifecycle()
    val mode by vm.searchMode.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        TextField(
            q, { vm.query.value = it }, singleLine = true,
            placeholder = { Text(listOf("Cerca in tutto...", "Cerca per titolo brano...", "Cerca per autore...", "Cerca per titolo disco...")[mode], color = TextDim) },
            textStyle = TextStyle(fontSize = 16.sp, color = Color.White),
            leadingIcon = { Icon(Icons.Rounded.Search, null, tint = TextDim) },
            shape = RoundedCornerShape(28.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Surface1, unfocusedContainerColor = Surface1,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
            ),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Tutto", "Brano", "Autore", "Disco").forEachIndexed { i, label ->
                val on = i == mode
                Text(
                    label, color = if (on) Color.White else TextDim, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(20.dp))
                        .background(if (on) AccentBrush else Brush.linearGradient(listOf(Surface1, Surface1)))
                        .border(1.dp, if (on) Cyan else Border, RoundedCornerShape(20.dp))
                        .clickable { vm.searchMode.value = i }.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            Spacer(Modifier.weight(1f))
            Text("${list.size}", color = TextDim, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterVertically))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
            items(list, key = { it.id }) { t -> TrackRow(t, ui) { vm.playFromTree(t) } }
        }
    }
}

@Composable
fun TrackRow(t: Track, ui: PlayerUi, onClick: () -> Unit) {
    val active = ui.mediaId == t.id.toString()
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(16.dp))
            .background(if (active) Surface2 else Surface1).border(1.dp, if (active) Cyan else Border, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Cover(t.art(), 48.dp, 10.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (active) Cyan else Color.White)
            Text(
                listOf(t.artist, t.fileName.substringAfterLast('.', "").uppercase(), fmt(t.durationMs)).filter { it.isNotBlank() }.joinToString(" · "),
                color = TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (active) EqBars(ui.playing)
    }
}

// ------------------------------------------------------------------ mini player
@Composable
fun MiniPlayer(vm: MainViewModel, ui: PlayerUi, compact: Boolean = false, open: () -> Unit) {
    val progress = if (ui.durationMs > 0) (ui.positionMs.toFloat() / ui.durationMs).coerceIn(0f, 1f) else 0f
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)
            .shadow(16.dp, RoundedCornerShape(24.dp), ambientColor = Violet, spotColor = Pink)
            .clip(RoundedCornerShape(24.dp)).background(Surface2).clickable(onClick = open)
    ) {
        if (compact) {
            Column(Modifier.padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Cover(ui.art(), 52.dp, 12.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(ui.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(ui.artist.ifBlank { ui.album }, color = TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            BigIcon(Icons.Rounded.SkipPrevious, "Precedente", 52.dp, 32.dp) { vm.prev() }
            Box(Modifier.size(56.dp).clip(CircleShape).background(AccentBrush).clickable { vm.toggle() }, contentAlignment = Alignment.Center) {
                Icon(if (ui.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/Pausa", tint = Color.White, modifier = Modifier.size(36.dp))
            }
            BigIcon(Icons.Rounded.SkipNext, "Successivo", 52.dp, 32.dp) { vm.next() }
                }
            }
        } else
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(ui.art(), 52.dp, 12.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(ui.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(ui.artist.ifBlank { ui.album }, color = TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BigIcon(Icons.Rounded.SkipPrevious, "Precedente", 52.dp, 32.dp) { vm.prev() }
            Box(Modifier.size(56.dp).clip(CircleShape).background(AccentBrush).clickable { vm.toggle() }, contentAlignment = Alignment.Center) {
                Icon(if (ui.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/Pausa", tint = Color.White, modifier = Modifier.size(36.dp))
            }
            BigIcon(Icons.Rounded.SkipNext, "Successivo", 52.dp, 32.dp) { vm.next() }
        }
        LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth().height(3.dp), color = Pink, trackColor = Color.Transparent)
    }
}

@Composable
fun FolderSkip(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(20.dp)).background(Surface2).border(1.dp, Border, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, label.replace("\n", " "), tint = Cyan, modifier = Modifier.size(40.dp))
        Text(label, color = Color.White, fontSize = 12.sp, lineHeight = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun BigIcon(icon: ImageVector, desc: String, box: androidx.compose.ui.unit.Dp, iconSize: androidx.compose.ui.unit.Dp, tint: Color = Color.White, onClick: () -> Unit) {
    Box(Modifier.size(box).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = tint, modifier = Modifier.size(iconSize))
    }
}

// ------------------------------------------------------------------ now playing
/** Pulsante di salto (brano o cartella): tutti uguali, solo icona. */
@Composable
private fun NavBtn(icon: ImageVector, desc: String, s: Float, onClick: () -> Unit) {
    Box(
        Modifier.size((50 * s).dp).clip(CircleShape).background(Surface2).border(1.dp, Border, CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, desc, tint = Color.White, modifier = Modifier.size((32 * s).dp)) }
}

@Composable
fun NowPlaying(vm: MainViewModel, ui: PlayerUi, embedded: Boolean = false, close: () -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val pos = drag ?: ui.positionMs.toFloat()
    val dur = ui.durationMs.coerceAtLeast(1).toFloat()

    BoxWithConstraints(if (embedded) Modifier.fillMaxSize() else Modifier.fillMaxSize().background(BgBrush).statusBarsPadding().navigationBarsPadding()) {
        val land = maxWidth > maxHeight * 1.15f
        val s = if (embedded) (maxWidth.value / 420f).coerceIn(0.55f, 1.0f) else ((if (land) maxHeight else maxWidth).value / 400f).coerceIn(0.55f, 1.25f)
        val pad = (16 * s).dp

        // ---- blocchi riutilizzabili
        val header: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!embedded) BigIcon(Icons.Rounded.KeyboardArrowDown, "Chiudi", (44 * s).dp, (32 * s).dp, onClick = close)
                Spacer(Modifier.weight(1f))
                if (ui.format.isNotBlank()) {
                    Text(ui.format, Modifier.clip(CircleShape).background(Surface2).padding(horizontal = 12.dp, vertical = 4.dp), color = Cyan, fontWeight = FontWeight.Bold, fontSize = (12 * s).sp)
                }
            }
        }
        val info: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ui.trackTotal > 0) Text(
                    "${ui.trackNo}/${ui.trackTotal}", color = Cyan, fontSize = (18 * s).sp, fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(end = 10.dp).clip(RoundedCornerShape(10.dp)).background(Surface2).padding(horizontal = 8.dp, vertical = 3.dp)
                )
                Text(ui.title, Modifier.weight(1f), fontSize = (28 * s).sp, lineHeight = (33 * s).sp, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (ui.artist.isNotBlank()) Text(ui.artist, fontSize = (21 * s).sp, lineHeight = (26 * s).sp, fontWeight = FontWeight.Bold, color = Pink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (ui.album.isNotBlank()) Text(ui.album, color = TextDim, fontSize = (15 * s).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val seek: @Composable () -> Unit = {
            Slider(
                value = pos.coerceIn(0f, dur), onValueChange = { drag = it },
                onValueChangeFinished = { drag?.let { vm.seekTo(it.toLong()) }; drag = null },
                valueRange = 0f..dur, modifier = Modifier.height((28 * s).dp),
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Pink, inactiveTrackColor = Border)
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fmt(pos.toLong()), color = Color.White, fontSize = (13 * s).sp); Text(fmt(ui.durationMs), color = Color.White, fontSize = (13 * s).sp)
            }
        }
        val playBtn: @Composable () -> Unit = {
            Box(
                Modifier.size((72 * s).dp).shadow(16.dp, CircleShape, ambientColor = Pink, spotColor = Violet)
                    .clip(CircleShape).background(AccentBrush).clickable { vm.toggle() },
                contentAlignment = Alignment.Center
            ) {
                Icon(if (ui.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/Pausa", tint = Color.White, modifier = Modifier.size((48 * s).dp))
            }
        }
        val prevBtn: @Composable () -> Unit = { NavBtn(Icons.Rounded.FastRewind, "Brano precedente", s) { vm.prev() } }
        val nextBtn: @Composable () -> Unit = { NavBtn(Icons.Rounded.FastForward, "Brano successivo", s) { vm.next() } }
        val prevFolderBtn: @Composable () -> Unit = { NavBtn(Icons.Rounded.SkipPrevious, "Cartella precedente", s) { vm.prevFolder() } }
        val nextFolderBtn: @Composable () -> Unit = { NavBtn(Icons.Rounded.SkipNext, "Cartella successiva", s) { vm.nextFolder() } }
        val prevArtistBtn: @Composable () -> Unit = { NavBtn(Icons.Rounded.FirstPage, "Artista precedente", s) { vm.prevArtist() } }
        val nextArtistBtn: @Composable () -> Unit = { NavBtn(Icons.Rounded.LastPage, "Artista successivo", s) { vm.nextArtist() } }

        if (embedded) {
            // COLONNA STRETTA (schermo diviso): miniatura + titoli, spettro, barra, tasti
            Column(Modifier.fillMaxSize().padding(horizontal = pad, vertical = (6 * s).dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Cover(ui.art(), (84 * s).dp, 14.dp)
                    Spacer(Modifier.width((10 * s).dp))
                    Column(Modifier.weight(1f)) { info() }
                }
                SpectrumView(ui.playing, Modifier.weight(1f).fillMaxWidth().heightIn(min = 20.dp).padding(vertical = (4 * s).dp))
                seek()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    prevArtistBtn(); prevFolderBtn(); prevBtn(); playBtn(); nextBtn(); nextFolderBtn(); nextArtistBtn()
                }
            }
        } else if (land) {
            // ORIZZONTALE: copertina a sinistra, controlli a destra
            val cover = minOf(maxHeight - pad * 2, maxWidth * 0.42f) * 0.8f
            Row(Modifier.fillMaxSize().padding(pad), horizontalArrangement = Arrangement.spacedBy(pad)) {
                Box(Modifier.fillMaxHeight().width(cover), contentAlignment = Alignment.Center) {
                    Cover(ui.art(), cover, 20.dp, Modifier.shadow(16.dp, RoundedCornerShape(20.dp), spotColor = Violet))
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    header()
                    info()
                    SpectrumView(ui.playing, Modifier.weight(1f).fillMaxWidth().padding(vertical = (6 * s).dp))
                    seek()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        prevArtistBtn(); prevFolderBtn(); prevBtn(); playBtn(); nextBtn(); nextFolderBtn(); nextArtistBtn()
                    }
                }
            }
        } else {
            // VERTICALE
            val cover = minOf(maxWidth - pad * 2, maxHeight * 0.38f) * 0.8f
            Column(Modifier.fillMaxSize().padding(horizontal = pad), horizontalAlignment = Alignment.CenterHorizontally) {
                header()
                Spacer(Modifier.height((4 * s).dp))
                Cover(ui.art(), cover, 22.dp, Modifier.shadow(16.dp, RoundedCornerShape(22.dp), spotColor = Violet))
                Spacer(Modifier.height((10 * s).dp))
                Column(Modifier.fillMaxWidth()) { info() }
                SpectrumView(ui.playing, Modifier.weight(1f).fillMaxWidth().padding(vertical = (6 * s).dp))
                seek()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    prevArtistBtn(); prevFolderBtn(); prevBtn(); playBtn(); nextBtn(); nextFolderBtn(); nextArtistBtn()
                }
                Spacer(Modifier.height((8 * s).dp))
            }
        }
    }
}
