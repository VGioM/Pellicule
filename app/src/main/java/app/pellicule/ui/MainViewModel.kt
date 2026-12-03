package app.pellicule.ui

import android.app.Application
import android.content.IntentSender
import android.net.Uri
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.pellicule.PelliculeApp
import app.pellicule.ai.Person
import app.pellicule.ai.Thing
import app.pellicule.data.Cleaner
import app.pellicule.data.Media
import app.pellicule.data.MediaOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Écrans de l'appli. */
sealed interface Screen {
    data object Photos : Screen
    data object Search : Screen
    data object Albums : Screen
    data class Album(val bucketId: Long, val name: String) : Screen
    data class Collection(val kind: CollectionKind) : Screen
    data class Place(val city: String) : Screen
    data object People : Screen
    data class PersonPhotos(val person: Person) : Screen
    data class ThingPhotos(val thing: Thing) : Screen
    data class SearchResults(val query: String) : Screen
    data object Trash : Screen
    data object Locked : Screen
    data object Settings : Screen
    /** Visionneuse : [items] la liste parcourue, [start] l'élément ouvert. */
    data class Viewer(val items: List<Media>, val start: Int) : Screen
    data class Editor(val media: Media) : Screen
    data class Trim(val media: Media) : Screen
    data object Clean : Screen
    data class CleanList(val kind: CleanKind) : Screen
    data object Map : Screen
    /** Photos d'un endroit de la carte. */
    data class MapPhotos(val ids: List<Long>) : Screen
    /** Un album à soi (liste de photos). */
    data class MyAlbum(val id: String) : Screen
    /** Partage Wi-Fi avec un ordinateur (sauvegarde, envoi de fichiers). */
    data object WifiShare : Screen
}

/** Les suggestions de « Nettoyer ». */
enum class CleanKind(val title: String, val hint: String) {
    SIMILAR("Photos semblables", "Rafales et doubles prises : on garde la plus nette."),
    EXACT("Copies exactes", "Le même fichier enregistré plusieurs fois."),
    BLURRY("Photos floues", "Ratées, bougées : à revoir avant de supprimer."),
    BIG_VIDEOS("Grosses vidéos", "Plus de 100 Mo chacune."),
    SCREENSHOTS("Anciennes captures d'écran", "Prises il y a plus d'un mois."),
}

enum class Tab { PHOTOS, SEARCH, ALBUMS }

enum class CollectionKind(val title: String) { FAVORITES("Favoris"), VIDEOS("Vidéos"), SCREENSHOTS("Captures d'écran"), CAMERA("Appareil photo") }

/** Une action qu'Android doit confirmer (corbeille, favori…), puis la suite une fois acceptée. */
data class Request(val sender: IntentSender, val onDone: (Boolean) -> Unit)

/** Message bref en bas de l'écran (avec, parfois, de quoi annuler). */
data class Message(val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val app = application as PelliculeApp
    val store = app.store
    val repo = app.repo

    // ---------------------------------------------------------------- Navigation

    val stack = mutableStateListOf<Screen>(Screen.Photos)
    val current: Screen get() = stack.last()
    private val _tab = MutableStateFlow(Tab.PHOTOS)
    val tab: StateFlow<Tab> = _tab.asStateFlow()

    /** Plein écran (visionneuse, éditeur) : barres masquées. */
    var immersive by mutableStateOf(false)

    fun push(s: Screen) { clearSelection(); stack.add(s) }

    /** Position de défilement de chaque écran ouvert : on la retrouve en revenant de la visionneuse. */
    private val gridStates = HashMap<Screen, LazyGridState>()
    fun gridState(s: Screen): LazyGridState = gridStates.getOrPut(s) { LazyGridState() }
    private fun forgetClosedScreens() { gridStates.keys.retainAll(stack.toSet() + Screen.Photos + Screen.Search + Screen.Albums + RESULTS) }

    /** Photo ouverte depuis une autre appli : « Retour » ramène à cette appli, pas à la chronologie. */
    private var openedFromOutside = false

    fun back(): Boolean {
        if (_selection.value.isNotEmpty()) { clearSelection(); return true }
        if (openedFromOutside && stack.size == 2 && current is Screen.Viewer) {
            openedFromOutside = false
            stack.removeAt(stack.lastIndex); forgetClosedScreens()
            return false
        }
        if (stack.size > 1) { stack.removeAt(stack.lastIndex); forgetClosedScreens(); return true }
        if (_tab.value != Tab.PHOTOS) { selectTab(Tab.PHOTOS); return true }
        return false
    }

    fun selectTab(t: Tab) {
        clearSelection()
        openedFromOutside = false
        _tab.value = t
        stack.clear()
        stack.add(when (t) { Tab.PHOTOS -> Screen.Photos; Tab.SEARCH -> Screen.Search; Tab.ALBUMS -> Screen.Albums })
        forgetClosedScreens()
    }

    fun open(items: List<Media>, m: Media) {
        val i = items.indexOfFirst { it.id == m.id }
        if (i >= 0) push(Screen.Viewer(items, i))
    }

    // ---------------------------------------------------------------- Sélection

    private val _selection = MutableStateFlow<Set<Long>>(emptySet())
    val selection: StateFlow<Set<Long>> = _selection.asStateFlow()
    fun toggle(id: Long) { _selection.value = _selection.value.let { if (id in it) it - id else it + id } }
    fun select(ids: Collection<Long>, on: Boolean) { _selection.value = if (on) _selection.value + ids else _selection.value - ids.toSet() }
    fun clearSelection() { _selection.value = emptySet() }
    fun selected(): List<Media> = repo.all.value.orEmpty().let { all -> val s = _selection.value; all.filter { it.id in s } } +
        repo.trash.value.orEmpty().filter { it.id in _selection.value }

    // ---------------------------------------------------------------- Demandes à Android et messages

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request.asStateFlow()
    fun ask(sender: IntentSender, onDone: (Boolean) -> Unit = {}) { _request.value = Request(sender, onDone) }
    fun requestHandled() { _request.value = null }

    private val _messages = MutableSharedFlow<Message>(extraBufferCapacity = 8)
    val messages: SharedFlow<Message> = _messages
    fun say(text: String, actionLabel: String? = null, action: (() -> Unit)? = null) { _messages.tryEmit(Message(text, actionLabel, action)) }

    private fun plural(n: Int, w: String) = "$n $w" + if (n > 1) "s" else ""

    /** Mettre à la corbeille d'Android (30 jours), avec « Annuler ». */
    fun trash(items: List<Media>) {
        if (items.isEmpty()) return
        val uris = items.map { it.uri }
        ask(MediaOps.trashRequest(app, uris)) { ok ->
            clearSelection()
            if (ok) say(plural(items.size, "élément") + " mis à la corbeille", "Annuler") { restore(items) }
        }
    }

    fun restore(items: List<Media>) {
        ask(MediaOps.trashRequest(app, items.map { it.uri }, trash = false)) { ok ->
            clearSelection()
            if (ok) { say(plural(items.size, "élément") + " restauré" + if (items.size > 1) "s" else ""); refreshTrash() }
        }
    }

    fun deleteForever(items: List<Media>) {
        ask(MediaOps.deleteRequest(app, items.map { it.uri })) { ok ->
            clearSelection()
            if (ok) { say(plural(items.size, "élément") + " supprimé" + (if (items.size > 1) "s" else "") + " définitivement"); refreshTrash() }
        }
    }

    fun favorite(items: List<Media>, on: Boolean) {
        ask(MediaOps.favoriteRequest(app, items.map { it.uri }, on)) { ok ->
            clearSelection()
            if (ok) say(if (on) "Ajouté aux favoris" else "Retiré des favoris")
        }
    }

    /** Déplacer vers un autre album (dossier). */
    fun move(items: List<Media>, relativePath: String) {
        ask(MediaOps.writeRequest(app, items.map { it.uri })) { ok ->
            if (!ok) return@ask
            viewModelScope.launch {
                val n = MediaOps.move(app, items.map { it.uri }, relativePath)
                clearSelection()
                say(if (n == items.size) plural(n, "élément") + " déplacé" + (if (n > 1) "s" else "") else "Déplacé : $n sur ${items.size}")
                repo.scheduleReload(0)
            }
        }
    }

    fun copy(items: List<Media>, relativePath: String) {
        viewModelScope.launch {
            val n = MediaOps.copy(app, items, relativePath)
            clearSelection()
            say(plural(n, "élément") + " copié" + if (n > 1) "s" else "")
        }
    }

    fun refreshTrash() { viewModelScope.launch { repo.loadTrash() } }

    // ---------------------------------------------------------------- Dossier verrouillé

    /** Chiffre les éléments, puis supprime les originaux de la galerie (Android confirme). */
    fun lock(items: List<Media>, onBusy: (Boolean) -> Unit) {
        viewModelScope.launch {
            onBusy(true)
            val ok = runCatching { app.vault.addMedia(items) }.getOrDefault(emptyList())
            onBusy(false)
            clearSelection()
            if (ok.isEmpty()) { say("Impossible de les mettre dans le dossier verrouillé"); return@launch }
            ask(MediaOps.deleteRequest(app, ok.map { it.uri })) { deleted ->
                say(if (deleted) plural(ok.size, "élément") + " dans le dossier verrouillé"
                else "Copiés dans le dossier verrouillé, mais les originaux sont restés dans la galerie")
            }
        }
    }

    // ---------------------------------------------------------------- Recherche et analyse

    data class SearchState(val query: String = "", val results: List<Media>? = null, val searching: Boolean = false)

    private val _search = MutableStateFlow(SearchState())
    val search: StateFlow<SearchState> = _search.asStateFlow()
    private var searchJob: Job? = null

    fun setQuery(q: String) {
        if (q.trim() != _search.value.query.trim()) gridStates.remove(RESULTS) // nouvelle recherche : on repart du haut
        _search.value = _search.value.copy(query = q)
        searchJob?.cancel()
        if (q.trim().length < 2) { _search.value = SearchState(q); return }
        searchJob = viewModelScope.launch(Dispatchers.Default) {
            delay(350)
            _search.value = _search.value.copy(searching = true)
            val all = repo.all.value.orEmpty()
            val r = runCatching { app.search.search(q, all, app.indexer.persons()) }.getOrNull()
            _search.value = SearchState(q, r?.media.orEmpty(), false)
        }
    }

    private val _people = MutableStateFlow<List<Person>>(emptyList())
    val people: StateFlow<List<Person>> = _people.asStateFlow()

    private val _things = MutableStateFlow<List<Pair<Thing, List<Media>>>>(emptyList())
    val things: StateFlow<List<Pair<Thing, List<Media>>>> = _things.asStateFlow()

    /** Lieux : ville → photos (de la plus récente à la plus ancienne). */
    private val _places = MutableStateFlow<List<Pair<String, List<Media>>>>(emptyList())
    val places: StateFlow<List<Pair<String, List<Media>>>> = _places.asStateFlow()

    fun refreshInsights() {
        viewModelScope.launch(Dispatchers.Default) {
            val all = repo.all.value ?: return@launch
            if (!store.ai.value) { _people.value = emptyList(); _things.value = emptyList(); _places.value = emptyList(); return@launch }
            runCatching { _people.value = app.indexer.persons() }
            runCatching {
                val byId = all.associateBy { it.id }
                _places.value = app.indexer.places().entries.mapNotNull { (id, p) -> byId[id]?.let { p.first to it } }
                    .groupBy({ it.first }, { it.second }).map { (city, list) -> city to list.sortedByDescending { it.date } }
                    .sortedByDescending { it.second.size }
            }
            runCatching { _things.value = app.search.things(all) }
        }
    }

    private var indexJob: Job? = null

    /** Lance l'analyse des nouvelles photos (si elle est activée), appli ouverte. */
    fun startIndexing() {
        if (!store.ai.value || indexJob?.isActive == true) return
        indexJob = viewModelScope.launch {
            // Des photos arrivées pendant l'analyse : on repasse jusqu'à ce que la liste ne bouge plus
            var last: List<Media>? = null
            while (true) {
                val all = repo.all.value ?: break
                if (all === last) break
                last = all
                withContext(Dispatchers.Default) { app.indexer.run(all) }
            }
        }
    }

    fun stopIndexing() { indexJob?.cancel() }

    // ---------------------------------------------------------------- Albums à soi

    private fun added(n: Int) = plural(n, "élément") + " ajouté" + if (n > 1) "s" else ""

    fun addToAlbum(albumId: String, items: List<Media>) {
        val n = app.albums.add(albumId, items.map { it.id })
        val name = app.albums.get(albumId)?.name.orEmpty()
        clearSelection()
        if (n == 0) say("Déjà dans « $name »") else say(added(n) + " à « $name »", "Voir") { push(Screen.MyAlbum(albumId)) }
    }

    fun createAlbum(name: String, items: List<Media>): String {
        val id = app.albums.create(name, items.map { it.id })
        clearSelection()
        if (items.isNotEmpty()) say("Album « ${app.albums.get(id)?.name} » créé : " + added(items.size).replaceFirstChar { it.lowercase() }, "Voir") { push(Screen.MyAlbum(id)) }
        return id
    }

    fun removeFromAlbum(albumId: String, items: List<Media>) {
        val before = app.albums.get(albumId) ?: return
        app.albums.remove(albumId, items.map { it.id })
        clearSelection()
        say(plural(items.size, "élément") + " retiré" + (if (items.size > 1) "s" else "") + " de l'album", "Annuler") {
            // Remis à leur place d'origine
            app.albums.setItems(albumId, before.items)
        }
    }

    fun renameAlbum(albumId: String, name: String) = app.albums.rename(albumId, name)

    fun deleteAlbum(albumId: String) {
        val list = app.albums.all.value
        val i = list.indexOfFirst { it.id == albumId }
        val album = list.getOrNull(i) ?: return
        app.albums.delete(albumId)
        back()
        say("Album « ${album.name} » supprimé (les photos restent dans la galerie)", "Annuler") { app.albums.restore(album, i) }
    }

    // ---------------------------------------------------------------- Nettoyer

    /** Suggestions pour libérer de la place, et où en est l'analyse (les photos semblables en dépendent). */
    data class CleanReport(
        val similar: List<Cleaner.Group>,
        val exact: List<Cleaner.Group>,
        val blurry: List<Media>,
        val bigVideos: List<Media>,
        val oldScreenshots: List<Media>,
        val analyzed: Int,
        val total: Int,
    )

    private val _clean = MutableStateFlow<CleanReport?>(null)
    val clean: StateFlow<CleanReport?> = _clean.asStateFlow()
    private var cleanJob: Job? = null

    fun scanClean() {
        cleanJob?.cancel()
        cleanJob = viewModelScope.launch(Dispatchers.Default) {
            val all = repo.all.value ?: return@launch
            val vectors = runCatching { app.indexer.vectors() }.getOrDefault(emptyMap())
            val sharp = runCatching { app.indexer.sharpnessAll() }.getOrDefault(emptyMap())
            val exact = withContext(Dispatchers.IO) { Cleaner.exact(all) { MediaOps.signature(app, it) } }
            val inExact = exact.flatMap { g -> g.others.map { it.id } }.toSet()
            // Une copie exacte n'est pas proposée deux fois
            val similar = Cleaner.similar(all.filter { it.id !in inExact }, vectors, sharp)
            _clean.value = CleanReport(
                similar, exact,
                Cleaner.blurry(all, sharp),
                Cleaner.bigVideos(all),
                Cleaner.oldScreenshots(all),
                analyzed = all.count { it.id in vectors || it.isVideo }, total = all.size,
            )
        }
    }

    fun checkUpdate() { viewModelScope.launch { app.updater.check() } }
    fun installUpdate(r: app.pellicule.update.Updater.Release) { app.scope.launch { app.updater.downloadAndInstall(r) } }

    /** Photo ouverte depuis une autre appli (« Ouvrir avec Pellicule »). */
    fun openExternal(uri: Uri, type: String? = null) {
        viewModelScope.launch {
            val all = repo.all.value ?: repo.query(trashed = false)
            val m = withContext(Dispatchers.IO) { MediaOps.findInGallery(app, uri, all) }
            if (m != null) { selectTab(Tab.PHOTOS); open(all, m); openedFromOutside = true; return@launch }
            // Pas dans la galerie (pièce jointe, fichier d'une autre appli…) : on l'affiche seul
            val alone = withContext(Dispatchers.IO) { MediaOps.external(app, uri, type) }
            if (alone != null) { selectTab(Tab.PHOTOS); push(Screen.Viewer(listOf(alone), 0)); openedFromOutside = true } else say("Impossible d'ouvrir ce fichier")
        }
    }

    companion object {
        /** Clé de la position de défilement des résultats de recherche. */
        val RESULTS = Screen.SearchResults("")
    }

    init {
        repo.start()
        // Nouvelles photos, ou analyse avancée : on met à jour lieux, personnes et choses
        viewModelScope.launch { repo.all.collect { if (it != null) { refreshInsights(); startIndexing() } } }
        viewModelScope.launch { app.indexer.version.collect { refreshInsights() } }
    }
}
