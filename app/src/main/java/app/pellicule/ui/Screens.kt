package app.pellicule.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.PhotoAlbum
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pellicule.ai.Person
import app.pellicule.data.Media
import app.pellicule.data.MediaRepo
import app.pellicule.data.Timeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------- Éléments communs

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String? = null) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(c.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = c.onSurfaceVariant, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, color = c.onSurface)
        if (text != null) Text(text, fontSize = 14.sp, textAlign = TextAlign.Center, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
fun BigTitle(text: String, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        actions()
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp))
}

/**
 * Barre de sélection : nombre, partager, favori, supprimer, et le reste dans « ⋮ »
 * (déplacer, copier, dossier verrouillé, tout sélectionner).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionBar(vm: MainViewModel, all: List<Media>, onMove: (List<Media>, Boolean) -> Unit, onLock: (List<Media>) -> Unit,
                 onRemoveFromAlbum: ((List<Media>) -> Unit)? = null) {
    val context = LocalContext.current
    val selection by vm.selection.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var addingTo by remember { mutableStateOf<List<Media>?>(null) }
    addingTo?.let { AddToAlbumDialog(vm, it) { addingTo = null } }
    val items = all.filter { it.id in selection }
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        navigationIcon = { IconButton(onClick = vm::clearSelection) { Icon(Icons.Rounded.Close, "Annuler la sélection") } },
        title = { Text("${selection.size}") },
        actions = {
            IconButton(onClick = { share(context, items) }) { Icon(Icons.Rounded.Share, "Partager") }
            IconButton(onClick = { vm.favorite(items, on = !items.all { it.favorite }) }) { Icon(Icons.Rounded.Favorite, "Favori") }
            IconButton(onClick = { vm.trash(items) }) { Icon(Icons.Rounded.Delete, "Supprimer") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Plus") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Tout sélectionner") }, { menu = false; vm.select(all.map { it.id }, true) })
                    DropdownMenuItem({ Text("Ajouter à un album") }, { menu = false; addingTo = items }, leadingIcon = { Icon(Icons.Rounded.PhotoAlbum, null) })
                    if (onRemoveFromAlbum != null) DropdownMenuItem({ Text("Retirer de l'album") }, { menu = false; onRemoveFromAlbum(items) },
                        leadingIcon = { Icon(Icons.Rounded.RemoveCircleOutline, null) })
                    DropdownMenuItem({ Text("Déplacer vers un dossier") }, { menu = false; onMove(items, true) }, leadingIcon = { Icon(Icons.Rounded.DriveFileMove, null) })
                    DropdownMenuItem({ Text("Copier vers un dossier") }, { menu = false; onMove(items, false) }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) })
                    DropdownMenuItem({ Text("Dossier verrouillé") }, { menu = false; onLock(items) }, leadingIcon = { Icon(Icons.Rounded.Lock, null) })
                }
            }
        },
    )
}

/** Choix du dossier d'arrivée (déplacer ou copier), ou nouveau dossier. */
@Composable
fun AlbumPicker(vm: MainViewModel, move: Boolean, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val all by vm.repo.all.collectAsState()
    val albums = remember(all) { MediaRepo.albums(all.orEmpty()) }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (move) "Déplacer vers" else "Copier vers") },
        text = {
            if (creating) OutlinedTextField(name, { name = it }, label = { Text("Nom du nouveau dossier") }, singleLine = true,
                supportingText = { Text("Il sera créé dans « Pictures ».") })
            else androidx.compose.foundation.lazy.LazyColumn(Modifier.height(360.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().clickable { creating = true }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                            Text("+", fontSize = 24.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Spacer(Modifier.width(14.dp))
                        Text("Nouveau dossier", fontSize = 16.sp)
                    }
                }
                items(albums, key = { it.id }) { a ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(a.relativePath) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Thumb(a.cover, false, false, Modifier.size(48.dp), corner = 10)
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(a.name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${a.count} élément${if (a.count > 1) "s" else ""}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (creating) TextButton(onClick = { onPick("Pictures/" + name.trim().replace("/", "-")) },
                enabled = name.isNotBlank()) { Text(if (move) "Déplacer" else "Copier") }
        },
        dismissButton = { TextButton(onClick = { if (creating) creating = false else onDismiss() }) { Text("Annuler") } },
    )
}

// ---------------------------------------------------------------- Photos (chronologie)

@Composable
fun PhotosScreen(vm: MainViewModel, onMove: (List<Media>, Boolean) -> Unit, onLock: (List<Media>) -> Unit) {
    val all0 by vm.repo.all.collectAsState()
    val hidden by vm.store.hiddenAlbums.collectAsState()
    val columns by vm.store.columns.collectAsState()
    val selection by vm.selection.collectAsState()
    val showMemories by vm.store.memories.collectAsState()
    val index by vm.app.indexer.state.collectAsState()
    val all = remember(all0, hidden) { all0.orEmpty().filter { it.bucketId !in hidden } }
    val memories = remember(all, showMemories) { if (showMemories) Timeline.memories(all, { it.date }) else emptyMap() }
    val state = vm.gridState(Screen.Photos)
    Column(Modifier.fillMaxSize()) {
        if (selection.isNotEmpty()) SelectionBar(vm, all, onMove, onLock)
        else BigTitle("Photos") {
            IconButton(onClick = { vm.push(Screen.Settings) }) { Icon(Icons.Rounded.Settings, "Réglages") }
        }
        when {
            all0 == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            all.isEmpty() -> EmptyState(Icons.Rounded.PhotoLibrary, "Aucune photo pour l'instant", "Les photos et vidéos du téléphone apparaîtront ici.")
            else -> MediaGrid(all, selection, columns, onColumns = vm.store::setColumns, onOpen = { vm.open(all, it) },
                onToggle = vm::toggle, onSelect = vm::select, state = state,
                header = if (memories.isEmpty() && !index.running) null else ({
                    Column {
                        if (index.running && index.total > 0) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Analyse des photos : ${index.done} / ${index.total}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        }
                        Memories(memories) { list -> vm.open(list, list.first()) }
                    }
                }))
        }
    }
}

// ---------------------------------------------------------------- Albums

@Composable
fun AlbumsScreen(vm: MainViewModel) {
    val c = MaterialTheme.colorScheme
    val all0 by vm.repo.all.collectAsState()
    val all = all0.orEmpty()
    val hidden by vm.store.hiddenAlbums.collectAsState()
    val people by vm.people.collectAsState()
    val places by vm.places.collectAsState()
    val albums = remember(all) { MediaRepo.albums(all) }
    val myAlbums by vm.app.albums.all.collectAsState()
    val byId = remember(all) { all.associateBy { it.id } }
    var creatingAlbum by remember { mutableStateOf(false) }
    if (creatingAlbum) AlbumNameDialog("Nouvel album", "", "Créer", { creatingAlbum = false }) { name ->
        creatingAlbum = false
        vm.push(Screen.MyAlbum(vm.createAlbum(name, emptyList())))
    }
    LazyVerticalGrid(state = vm.gridState(vm.current), columns = GridCells.Adaptive(160.dp), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 96.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) { BigTitle("Albums") }
        // Raccourcis
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                val favs = all.count { it.favorite }; val vids = all.count { it.isVideo }; val shots = all.count { it.isScreenshot }
                listOf(
                    Triple(Icons.Rounded.Favorite, "Favoris" to favs) { vm.push(Screen.Collection(CollectionKind.FAVORITES)) },
                    Triple(Icons.Rounded.Videocam, "Vidéos" to vids) { vm.push(Screen.Collection(CollectionKind.VIDEOS)) },
                    Triple(Icons.Rounded.Screenshot, "Captures d'écran" to shots) { vm.push(Screen.Collection(CollectionKind.SCREENSHOTS)) },
                    Triple(Icons.Rounded.Lock, "Dossier verrouillé" to -1) { vm.push(Screen.Locked) },
                    Triple(Icons.Rounded.Delete, "Corbeille" to -1) { vm.push(Screen.Trash) },
                    Triple(Icons.Rounded.CleaningServices, "Nettoyer" to -1) { vm.push(Screen.Clean) },
                ).chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { (icon, label, action) ->
                            Row(Modifier.weight(1f).heightIn(min = 72.dp).clip(RoundedCornerShape(16.dp)).background(c.surfaceContainerLow).clickable(onClick = action).padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Icon(icon, null, tint = c.primary)
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(label.first, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 18.sp)
                                    if (label.second >= 0) Text("${label.second}", fontSize = 12.sp, color = c.onSurfaceVariant)
                                }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        if (people.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Personnes", Modifier.weight(1f))
                    TextButton(onClick = { vm.push(Screen.People) }) { Text("Tout voir") }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(people.take(20), key = { it.id }) { p -> PersonBubble(vm, p) { vm.push(Screen.PersonPhotos(p)) } }
                }
            }
        }
        if (places.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Lieux", Modifier.weight(1f))
                    TextButton(onClick = { vm.push(Screen.Map) }) { Icon(Icons.Rounded.Map, null); Spacer(Modifier.width(4.dp)); Text("Carte") }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(places.take(30), key = { it.first }) { (city, list) ->
                        Column(Modifier.width(120.dp).clickable { vm.push(Screen.Place(city)) }) {
                            Thumb(list.first(), false, false, Modifier.size(120.dp), corner = 16)
                            Text(city, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                            Text("${list.size}", fontSize = 12.sp, color = c.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Mes albums", Modifier.weight(1f))
                TextButton(onClick = { creatingAlbum = true }) { Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(4.dp)); Text("Nouvel album") }
            }
        }
        if (myAlbums.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Rassemble des photos sans les déplacer ni les copier : sélectionne-les (appui long), puis ⋮ › Ajouter à un album.",
                fontSize = 13.sp, color = c.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp))
        }
        items(myAlbums, key = { "mine-" + it.id }) { a -> MyAlbumCard(vm, a, byId) }
        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Dossiers") }
        items(albums, key = { it.id }) { a ->
            var menu by remember { mutableStateOf(false) }
            Column(Modifier.clip(RoundedCornerShape(16.dp)).clickable { vm.push(Screen.Album(a.id, a.name)) }) {
                Box {
                    Thumb(a.cover, false, false, Modifier.fillMaxWidth(), corner = 16)
                    if (a.id in hidden) Icon(Icons.Rounded.VisibilityOff, "Masqué de la chronologie", tint = Color.White,
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color(0x66000000), CircleShape).padding(4.dp).size(16.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(start = 4.dp, top = 6.dp)) {
                        Text(a.name, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${a.count}", fontSize = 12.sp, color = c.onSurfaceVariant)
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Options de l'album") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text(if (a.id in hidden) "Montrer dans la chronologie" else "Masquer de la chronologie") },
                                { menu = false; vm.store.toggleHidden(a.id) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PersonBubble(vm: MainViewModel, p: Person, size: Int = 72, onClick: () -> Unit) {
    val face by produceState<ImageBitmap?>(null, p.coverFace) {
        value = withContext(Dispatchers.IO) { vm.app.indexer.faceThumb(p.coverFace)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    }
    Column(Modifier.width((size + 8).dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            val f = face
            if (f != null) Image(f, p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) else Icon(Icons.Rounded.Person, null)
        }
        Text(p.name ?: "${p.count} photos", fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            color = if (p.name == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Grille d'un ensemble de photos (album, favoris, lieu, personne, chose, résultats), avec un titre. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetScreen(vm: MainViewModel, title: String, items: List<Media>?, onMove: (List<Media>, Boolean) -> Unit, onLock: (List<Media>) -> Unit,
              empty: String = "Rien ici", onRemoveFromAlbum: ((List<Media>) -> Unit)? = null, actions: @Composable () -> Unit = {}) {
    val selection by vm.selection.collectAsState()
    val columns by vm.store.columns.collectAsState()
    Column(Modifier.fillMaxSize()) {
        if (selection.isNotEmpty()) SelectionBar(vm, items.orEmpty(), onMove, onLock, onRemoveFromAlbum)
        else TopAppBar(
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Retour") } },
            title = {
                Column {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (items != null) Text("${items.size} élément${if (items.size > 1) "s" else ""}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            actions = { actions() },
        )
        when {
            items == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            items.isEmpty() -> EmptyState(Icons.Rounded.PhotoLibrary, empty)
            else -> MediaGrid(items, selection, columns, onColumns = vm.store::setColumns, onOpen = { vm.open(items, it) }, onToggle = vm::toggle,
                onSelect = vm::select, state = vm.gridState(vm.current), bottomPadding = 32.dp)
        }
    }
}

/** Personnes : toutes, avec la possibilité de les nommer ou de les masquer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleScreen(vm: MainViewModel) {
    val people by vm.people.collectAsState()
    Column(Modifier.fillMaxSize()) {
        TopAppBar(navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Retour") } }, title = { Text("Personnes") })
        if (people.isEmpty()) EmptyState(Icons.Rounded.Person, "Personne pour l'instant", "Les visages apparaissent au fil de l'analyse des photos.")
        else LazyVerticalGrid(state = vm.gridState(vm.current), columns = GridCells.Adaptive(100.dp), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(people, key = { it.id }) { p -> PersonBubble(vm, p, size = 88) { vm.push(Screen.PersonPhotos(p)) } }
        }
    }
}

/** Photos d'une personne : nommer (le même nom réunit deux groupes), masquer. */
@Composable
fun PersonScreen(vm: MainViewModel, p: Person, onMove: (List<Media>, Boolean) -> Unit, onLock: (List<Media>) -> Unit) {
    val all by vm.repo.all.collectAsState()
    val version by vm.app.indexer.version.collectAsState()
    val items by produceState<List<Media>?>(null, all, version) {
        value = withContext(Dispatchers.IO) { val ids = vm.app.indexer.mediaOfPerson(p); all.orEmpty().filter { it.id in ids } }
    }
    var naming by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    SetScreen(vm, p.name ?: "Sans nom", items, onMove, onLock) {
        TextButton(onClick = { naming = true }) { Text(if (p.name == null) "Nommer" else "Renommer") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Plus") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Masquer cette personne") }, { menu = false; vm.app.indexer.setHidden(p, true); vm.back() })
            }
        }
    }
    if (naming) {
        // Nom actuel tout sélectionné : taper le remplace (au lieu de s'ajouter devant)
        var name by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(p.name ?: "", androidx.compose.ui.text.TextRange(0, (p.name ?: "").length))) }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Qui est-ce ?") },
            text = {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Nom") },
                    supportingText = { Text("Donne le même nom à deux groupes pour les réunir.") },
                    modifier = Modifier.focusRequester(focus))
            },
            confirmButton = { TextButton(onClick = { naming = false; vm.app.indexer.rename(p, name.text); vm.back() }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Annuler") } },
        )
    }
}

// ---------------------------------------------------------------- Recherche

@Composable
fun SearchScreen(vm: MainViewModel) {
    val c = MaterialTheme.colorScheme
    val s by vm.search.collectAsState()
    val people by vm.people.collectAsState()
    val places by vm.places.collectAsState()
    val things by vm.things.collectAsState()
    val ai by vm.store.ai.collectAsState()
    val index by vm.app.indexer.state.collectAsState()
    Column(Modifier.fillMaxSize()) {
        BigTitle("Recherche")
        TextField(s.query, { vm.setQuery(it) }, placeholder = { Text("Ex. : plage, chien, Lyon, juillet 2025…") }, singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { if (s.query.isNotEmpty()) IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Rounded.Close, "Effacer") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
            shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
        if (s.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        val results = s.results
        if (results != null) {
            if (results.isEmpty() && !s.searching) EmptyState(Icons.Rounded.Search, "Aucun résultat",
                if (ai) "Essaie un autre mot (un objet, un lieu, une date…)." else "Active l'analyse dans les réglages pour chercher par le contenu des photos.")
            else MediaGrid(results, emptySet(), 4, onColumns = null, onOpen = { vm.open(results, it) }, onToggle = {}, onSelect = { _, _ -> },
                state = vm.gridState(MainViewModel.RESULTS), grouped = false)
            return@Column
        }
        LazyVerticalGrid(state = vm.gridState(vm.current), columns = GridCells.Adaptive(110.dp), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ai && index.running) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(8.dp)) {
                    Text("Analyse en cours : ${index.done} sur ${index.total} photos. La recherche par le contenu s'améliore au fur et à mesure.",
                        fontSize = 13.sp, color = c.onSurfaceVariant)
                    LinearProgressIndicator({ if (index.total > 0) index.done.toFloat() / index.total else 0f }, Modifier.fillMaxWidth().padding(top = 6.dp))
                }
            }
            if (people.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    SectionTitle("Personnes")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(people.take(20), key = { it.id }) { p -> PersonBubble(vm, p) { vm.push(Screen.PersonPhotos(p)) } }
                    }
                }
            }
            if (places.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    SectionTitle("Lieux")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(places.take(30), key = { it.first }) { (city, list) ->
                            Box(Modifier.size(110.dp).clip(RoundedCornerShape(16.dp)).clickable { vm.push(Screen.Place(city)) }) {
                                Thumb(list.first(), false, false, Modifier.fillMaxSize())
                                Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
                                Row(Modifier.align(Alignment.BottomStart).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Place, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                    Text(city, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            if (things.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Choses") }
                items(things, key = { it.first.label }) { (t, list) ->
                    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(16.dp)).clickable { vm.push(Screen.ThingPhotos(t)) }) {
                        Thumb(list.first(), false, false, Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
                        Text("${t.emoji} ${t.label}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp))
                    }
                }
            }
            if (!ai) item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(Icons.Rounded.AutoAwesome, "Recherche par le contenu désactivée", "Tu peux toujours chercher par lieu, album, nom ou date. Pour le reste, active l'analyse dans les réglages.")
            }
        }
    }
}

// ---------------------------------------------------------------- Corbeille

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(vm: MainViewModel) {
    val c = MaterialTheme.colorScheme
    val trash by vm.repo.trash.collectAsState()
    val selection by vm.selection.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshTrash() }
    val items = trash
    Column(Modifier.fillMaxSize()) {
        if (selection.isNotEmpty()) TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = c.secondaryContainer),
            navigationIcon = { IconButton(onClick = vm::clearSelection) { Icon(Icons.Rounded.Close, "Annuler la sélection") } },
            title = { Text("${selection.size}") },
            actions = {
                val chosen = items.orEmpty().filter { it.id in selection }
                IconButton(onClick = { vm.restore(chosen) }) { Icon(Icons.Rounded.Restore, "Restaurer") }
                IconButton(onClick = { vm.deleteForever(chosen) }) { Icon(Icons.Rounded.DeleteForever, "Supprimer définitivement") }
            },
        ) else TopAppBar(
            navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Retour") } },
            title = { Text("Corbeille") },
            actions = { if (!items.isNullOrEmpty()) TextButton(onClick = { confirm = true }) { Text("Vider") } },
        )
        Text("Les éléments sont supprimés pour de bon après 30 jours. Appui long pour en restaurer.", fontSize = 13.sp, color = c.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        when {
            items == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            items.isEmpty() -> EmptyState(Icons.Rounded.Delete, "La corbeille est vide")
            else -> MediaGrid(items, selection, 4, onColumns = null, onOpen = { vm.toggle(it.id) }, onToggle = vm::toggle, onSelect = vm::select,
                state = vm.gridState(vm.current), grouped = false, bottomPadding = 32.dp)
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Vider la corbeille ?") },
        text = { Text(items.orEmpty().size.let { n -> if (n > 1) "Ces $n éléments seront supprimés pour de bon." else "Cet élément sera supprimé pour de bon." }) },
        confirmButton = { TextButton(onClick = { confirm = false; vm.deleteForever(items.orEmpty()) }) { Text("Vider", color = c.error) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Annuler") } },
    )
}
