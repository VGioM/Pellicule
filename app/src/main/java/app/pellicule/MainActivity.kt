package app.pellicule

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.pellicule.data.Media
import app.pellicule.ui.AlbumPicker
import app.pellicule.ui.AlbumsScreen
import app.pellicule.ui.CleanListScreen
import app.pellicule.ui.CleanScreen
import app.pellicule.ui.CollectionKind
import app.pellicule.ui.EditorScreen
import app.pellicule.ui.LockedScreen
import app.pellicule.ui.MainViewModel
import app.pellicule.ui.MapScreen
import app.pellicule.ui.MyAlbumScreen
import app.pellicule.ui.PelliculeTheme
import app.pellicule.ui.PeopleScreen
import app.pellicule.ui.PersonScreen
import app.pellicule.ui.PhotosScreen
import app.pellicule.ui.Screen
import app.pellicule.ui.SearchScreen
import app.pellicule.ui.SetScreen
import app.pellicule.ui.SettingsScreen
import app.pellicule.ui.Tab
import app.pellicule.ui.TrashScreen
import app.pellicule.ui.TrimScreen
import app.pellicule.ui.ViewerScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Accès aux photos : complet, limité à une sélection (Android 14), ou refusé. */
enum class Access { FULL, PARTIAL, NONE }

class MainActivity : FragmentActivity() {

    private val vm: MainViewModel by viewModels()
    private var access by mutableStateOf(Access.NONE)

    private fun readAccess(): Access {
        fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT >= 33 && has(Manifest.permission.READ_MEDIA_IMAGES) -> Access.FULL
            Build.VERSION.SDK_INT >= 34 && has(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Access.PARTIAL
            Build.VERSION.SDK_INT < 33 && has(Manifest.permission.READ_EXTERNAL_STORAGE) -> Access.FULL
            else -> Access.NONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        access = readAccess()
        if (savedInstanceState == null) handle(intent)
        setContent { PelliculeTheme { Root(vm, access) { access = readAccess(); vm.repo.scheduleReload(0) } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) intent.data?.let { vm.openExternal(it, intent.type) }
    }

    override fun onResume() {
        super.onResume()
        val before = access
        access = readAccess()
        if (access != before || access != Access.NONE) vm.repo.scheduleReload(0)
        vm.app.updater.onAppVisible()
    }

    override fun onStop() {
        vm.app.updater.onAppHidden()
        super.onStop()
    }
}

@Composable
private fun Root(vm: MainViewModel, access: Access, onAccessChanged: () -> Unit) {
    val permissions = if (Build.VERSION.SDK_INT >= 34) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED, Manifest.permission.ACCESS_MEDIA_LOCATION)
    else if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.ACCESS_MEDIA_LOCATION)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
    var refused by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        onAccessChanged()
        refused = r.values.none { it }
    }
    if (access == Access.NONE) {
        val context = LocalContext.current
        AccessScreen(refused, onAsk = { launcher.launch(permissions) }, onSettings = {
            // Après deux refus, Android ne repose plus la question : il faut passer par ses réglages
            context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", context.packageName, null)))
        })
        return
    }

    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val snackbar = remember { SnackbarHostState() }
    val tab by vm.tab.collectAsState()
    val selection by vm.selection.collectAsState()
    val request by vm.request.collectAsState()
    var picker by remember { mutableStateOf<Pair<List<Media>, Boolean>?>(null) }
    var locking by remember { mutableStateOf(false) }

    // Confirmations demandées par Android (corbeille, favori, déplacement…)
    val sender = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val req = vm.request.value
        vm.requestHandled()
        req?.onDone?.invoke(r.resultCode == android.app.Activity.RESULT_OK)
    }
    LaunchedEffect(request) { request?.let { runCatching { sender.launch(IntentSenderRequest.Builder(it.sender).build()) }.onFailure { vm.requestHandled() } } }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.messages.collect { m ->
                launch {
                    val r = snackbar.showSnackbar(m.text, m.actionLabel, withDismissAction = m.actionLabel == null,
                        duration = if (m.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short)
                    if (r == SnackbarResult.ActionPerformed) m.action?.invoke()
                }
            }
        }
    }
    BackHandler { if (!vm.back()) (context as? android.app.Activity)?.moveTaskToBack(true) }

    val onMove: (List<Media>, Boolean) -> Unit = { items, move -> picker = items to move }
    val onLock: (List<Media>) -> Unit = { items ->
        if (vm.app.vault.state.value is app.pellicule.vault.Vault.State.Unlocked) vm.lock(items) { locking = it }
        else { vm.say("Ouvre d'abord le dossier verrouillé, puis recommence"); vm.push(Screen.Locked) }
    }
    val all by vm.repo.all.collectAsState()
    val current = vm.current
    val isRoot = current == Screen.Photos || current == Screen.Search || current == Screen.Albums

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    when (current) {
                        Screen.Photos -> PhotosScreen(vm, onMove, onLock)
                        Screen.Search -> SearchScreen(vm)
                        Screen.Albums -> AlbumsScreen(vm)
                        is Screen.Album -> SetScreen(vm, current.name, all?.filter { it.bucketId == current.bucketId }, onMove, onLock)
                        is Screen.Collection -> SetScreen(vm, current.kind.title, all?.filter {
                            when (current.kind) {
                                CollectionKind.FAVORITES -> it.favorite
                                CollectionKind.VIDEOS -> it.isVideo
                                CollectionKind.SCREENSHOTS -> it.isScreenshot
                                CollectionKind.CAMERA -> it.isCamera
                            }
                        }, onMove, onLock, empty = if (current.kind == CollectionKind.FAVORITES) "Pas encore de favoris : touche le cœur sur une photo." else "Rien ici")
                        is Screen.Place -> {
                            val places by vm.places.collectAsState()
                            SetScreen(vm, current.city, places.firstOrNull { it.first == current.city }?.second ?: emptyList(), onMove, onLock)
                        }
                        Screen.People -> PeopleScreen(vm)
                        is Screen.PersonPhotos -> PersonScreen(vm, current.person, onMove, onLock)
                        is Screen.ThingPhotos -> {
                            val items by produceState<List<Media>?>(null, all) { value = withContext(Dispatchers.Default) { vm.app.search.thing(current.thing, all.orEmpty()) } }
                            SetScreen(vm, current.thing.label, items, onMove, onLock)
                        }
                        is Screen.SearchResults -> SearchScreen(vm)
                        Screen.Trash -> TrashScreen(vm)
                        Screen.Locked -> LockedScreen(vm)
                        Screen.Settings -> SettingsScreen(vm)
                        // Un état neuf pour chaque photo ouverte (sinon la page de la visionneuse précédente reste)
                        is Screen.Viewer -> key(current) { ViewerScreen(vm, current.items, current.start, onMove, onLock) }
                        is Screen.Editor -> key(current) { EditorScreen(vm, current.media) }
                        is Screen.Trim -> key(current) { TrimScreen(vm, current.media) }
                        is Screen.MyAlbum -> key(current) { MyAlbumScreen(vm, current.id, onMove, onLock) }
                        Screen.Map -> MapScreen(vm)
                        Screen.WifiShare -> app.pellicule.ui.WifiShareScreen(vm)
                        is Screen.MapPhotos -> {
                            val set = current.ids.toSet()
                            val items = all?.filter { it.id in set }
                            // Titre : les lieux de ces photos (le groupe peut en réunir plusieurs, selon le zoom)
                            val places by vm.places.collectAsState()
                            val cities = places.filter { (_, list) -> list.any { it.id in set } }.map { it.first }
                            val title = when (cities.size) {
                                0 -> "Sur la carte"
                                1 -> cities[0]
                                2 -> "${cities[0]} et ${cities[1]}"
                                else -> "${cities[0]}, ${cities[1]} et ${cities.size - 2} autre${if (cities.size > 3) "s" else ""} lieu${if (cities.size > 3) "x" else ""}"
                            }
                            SetScreen(vm, title, items, onMove, onLock)
                        }
                        Screen.Clean -> CleanScreen(vm)
                        is Screen.CleanList -> CleanListScreen(vm, current.kind)
                    }
                }
                if (access == Access.PARTIAL && isRoot) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Pellicule ne voit que les photos que tu as choisies.", fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { launcher.launch(permissions) }) { Text("Modifier") }
                }
                if (isRoot && selection.isEmpty() && !vm.immersive) NavigationBar {
                    NavigationBarItem(tab == Tab.PHOTOS, { vm.selectTab(Tab.PHOTOS) }, { Icon(Icons.Rounded.Photo, null) }, label = { Text("Photos") })
                    NavigationBarItem(tab == Tab.SEARCH, { vm.selectTab(Tab.SEARCH) }, { Icon(Icons.Rounded.Search, null) }, label = { Text("Recherche") })
                    NavigationBarItem(tab == Tab.ALBUMS, { vm.selectTab(Tab.ALBUMS) }, { Icon(Icons.Rounded.PhotoLibrary, null) }, label = { Text("Albums") })
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (isRoot) 84.dp else 16.dp).navigationBarsPadding())
            if (locking) Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0x66000000)), contentAlignment = Alignment.Center) {
                Column(Modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("Chiffrement…")
                }
            }
        }
    }
    picker?.let { (items, move) ->
        AlbumPicker(vm, move, onDismiss = { picker = null }) { path ->
            picker = null
            if (move) vm.move(items, path) else vm.copy(items, path)
        }
    }
}

@Composable
private fun AccessScreen(refused: Boolean, onAsk: () -> Unit, onSettings: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = c.surface) {
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(88.dp).clip(CircleShape).background(c.primaryContainer), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PhotoLibrary, null, tint = c.onPrimaryContainer, modifier = Modifier.size(44.dp))
            }
            Spacer(Modifier.height(20.dp))
            Text("Bienvenue dans Pellicule", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = c.onSurface)
            Spacer(Modifier.height(12.dp))
            Text("Pour afficher tes photos et vidéos, Android demande ton accord. Autorise aussi la position des photos pour les ranger par lieu.\n\n" +
                "Tes photos ne quittent jamais le téléphone : tout est analysé dessus, sans compte ni cloud.",
                fontSize = 15.sp, color = c.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            Button(onClick = onAsk) { Text("Autoriser") }
            if (refused) {
                Spacer(Modifier.height(16.dp))
                Text("Android ne pose plus la question ? Autorise « Photos et vidéos » dans les réglages de Pellicule.",
                    fontSize = 13.sp, color = c.onSurfaceVariant, textAlign = TextAlign.Center)
                TextButton(onClick = onSettings) { Text("Ouvrir les réglages") }
            }
        }
    }
}
