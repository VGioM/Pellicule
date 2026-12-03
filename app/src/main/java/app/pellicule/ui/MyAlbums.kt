package app.pellicule.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoAlbum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pellicule.data.Media
import app.pellicule.data.UserAlbum

/** Les photos d'un album qui existent encore (supprimées entre-temps : ignorées). */
fun UserAlbum.present(byId: Map<Long, Media>): List<Media> = items.mapNotNull { byId[it] }

/** Nom d'un album : nouveau ou renommé. */
@Composable
fun AlbumNameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    // Nom actuel tout sélectionné : on tape le nouveau directement ; clavier ouvert d'emblée
    var name by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, label = { Text("Nom de l'album") }, singleLine = true,
                modifier = Modifier.focusRequester(focus))
        },
        confirmButton = { TextButton(enabled = name.text.isNotBlank(), onClick = { onDone(name.text.trim()) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

/** « Ajouter à un album » : un album existant, ou un nouveau. */
@Composable
fun AddToAlbumDialog(vm: MainViewModel, items: List<Media>, onDismiss: () -> Unit) {
    val albums by vm.app.albums.all.collectAsState()
    var creating by remember { mutableStateOf(albums.isEmpty()) }
    if (creating) {
        AlbumNameDialog("Nouvel album", "", "Créer", onDismiss) { name -> vm.createAlbum(name, items); onDismiss() }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ajouter à un album") },
        text = {
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().clickable { creating = true }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(16.dp))
                        Text("Nouvel album", fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
                items(albums, key = { it.id }) { a ->
                    Row(Modifier.fillMaxWidth().clickable { vm.addToAlbum(a.id, items); onDismiss() }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.PhotoAlbum, null)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(a.name, fontSize = 16.sp)
                            Text("${a.items.size} élément${if (a.items.size > 1) "s" else ""}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

/** Un album à soi : ses photos ; on peut en retirer, le renommer ou le supprimer (les photos restent). */
@Composable
fun MyAlbumScreen(vm: MainViewModel, albumId: String, onMove: (List<Media>, Boolean) -> Unit, onLock: (List<Media>) -> Unit) {
    val albums by vm.app.albums.all.collectAsState()
    val all by vm.repo.all.collectAsState()
    val album = albums.firstOrNull { it.id == albumId }
    // Album supprimé (ici ou ailleurs) : on revient en arrière
    LaunchedEffect(album == null) { if (album == null && vm.current == Screen.MyAlbum(albumId)) vm.back() }
    if (album == null) return
    val byId = remember(all) { all.orEmpty().associateBy { it.id } }
    val items = remember(album, byId) { album.present(byId) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    SetScreen(vm, album.name, if (all == null) null else items, onMove, onLock,
        empty = "Album vide : dans Photos, sélectionne des photos (appui long), puis ⋮ › Ajouter à un album.",
        onRemoveFromAlbum = { vm.removeFromAlbum(albumId, it) },
        actions = {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Options de l'album") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Renommer") }, { menu = false; renaming = true })
                    DropdownMenuItem({ Text("Supprimer l'album") }, { menu = false; deleting = true })
                }
            }
        })
    if (renaming) AlbumNameDialog("Renommer l'album", album.name, "Renommer", { renaming = false }) { vm.renameAlbum(albumId, it); renaming = false }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("Supprimer « ${album.name} » ?") },
        text = { Text("Seul l'album est supprimé : les photos restent dans la galerie.") },
        confirmButton = { TextButton(onClick = { deleting = false; vm.deleteAlbum(albumId) }) { Text("Supprimer", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Annuler") } },
    )
}

/** Carte d'un album à soi dans l'écran Albums (couverture : sa première photo encore là). */
@Composable
fun MyAlbumCard(vm: MainViewModel, a: UserAlbum, byId: Map<Long, Media>) {
    val c = MaterialTheme.colorScheme
    val present = remember(a, byId) { a.present(byId) }
    Column(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).clickable { vm.push(Screen.MyAlbum(a.id)) }) {
        val cover = present.firstOrNull()
        if (cover != null) Thumb(cover, false, false, Modifier.fillMaxWidth(), corner = 16)
        else Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(c.surfaceContainerHigh),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PhotoAlbum, null, tint = c.onSurfaceVariant, modifier = Modifier.size(40.dp))
        }
        Column(Modifier.padding(start = 4.dp, top = 6.dp, bottom = 4.dp)) {
            Text(a.name, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text("${present.size}", fontSize = 12.sp, color = c.onSurfaceVariant)
        }
    }
}
