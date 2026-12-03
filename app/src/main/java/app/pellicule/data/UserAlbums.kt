package app.pellicule.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Un album à soi : une liste de photos, sans rien déplacer ni copier (une photo peut être dans plusieurs). */
data class UserAlbum(val id: String, val name: String, val items: List<Long>, val created: Long)

/**
 * Albums à soi, enregistrés dans l'espace privé de Pellicule ([file]). Les photos supprimées entre-temps
 * sont simplement ignorées à l'affichage (pas retirées : avec l'accès limité d'Android, une photo
 * invisible un moment n'est pas forcément supprimée).
 */
class UserAlbums(private val file: File) {

    private val _all = MutableStateFlow(load())
    val all: StateFlow<List<UserAlbum>> = _all.asStateFlow()

    @Synchronized
    fun create(name: String, ids: List<Long> = emptyList(), now: Long = System.currentTimeMillis()): String {
        val id = UUID.randomUUID().toString()
        update(_all.value + UserAlbum(id, name.trim().ifBlank { "Album" }, ids.distinct(), now))
        return id
    }

    /** Ajoute [ids] à la fin de l'album (celles déjà dedans ne sont pas doublées). Renvoie le nombre ajouté. */
    @Synchronized
    fun add(albumId: String, ids: List<Long>): Int {
        var added = 0
        update(_all.value.map { a ->
            if (a.id != albumId) a else {
                val fresh = ids.distinct().filter { it !in a.items }
                added = fresh.size
                a.copy(items = a.items + fresh)
            }
        })
        return added
    }

    @Synchronized
    fun remove(albumId: String, ids: Collection<Long>) {
        val gone = ids.toSet()
        update(_all.value.map { a -> if (a.id == albumId) a.copy(items = a.items.filter { it !in gone }) else a })
    }

    @Synchronized
    fun rename(albumId: String, name: String) {
        if (name.isBlank()) return
        update(_all.value.map { a -> if (a.id == albumId) a.copy(name = name.trim()) else a })
    }

    /** Supprime l'album seulement : les photos restent dans la galerie. */
    @Synchronized
    fun delete(albumId: String) = update(_all.value.filter { it.id != albumId })

    /** Remet le contenu d'un album tel qu'il était (« Annuler » après avoir retiré des photos). */
    @Synchronized
    fun setItems(albumId: String, ids: List<Long>) = update(_all.value.map { a -> if (a.id == albumId) a.copy(items = ids.distinct()) else a })

    /** Remet un album supprimé (« Annuler »), à sa place d'origine si possible. */
    @Synchronized
    fun restore(album: UserAlbum, at: Int = Int.MAX_VALUE) {
        if (_all.value.any { it.id == album.id }) return
        val list = _all.value.toMutableList()
        list.add(at.coerceIn(0, list.size), album)
        update(list)
    }

    fun get(albumId: String): UserAlbum? = _all.value.firstOrNull { it.id == albumId }

    private fun update(next: List<UserAlbum>) {
        _all.value = next
        // Écrit dans un fichier à part puis remplace : jamais d'albums à moitié enregistrés
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(encode(next))
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun load(): List<UserAlbum> = runCatching { decode(file.readText()) }.getOrDefault(emptyList())

    companion object {
        fun encode(list: List<UserAlbum>): String = JSONArray().apply {
            list.forEach { a ->
                put(JSONObject().put("id", a.id).put("name", a.name).put("created", a.created).put("items", JSONArray().apply { a.items.forEach { put(it) } }))
            }
        }.toString()

        fun decode(s: String): List<UserAlbum> {
            val arr = JSONArray(s)
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val items = o.optJSONArray("items") ?: JSONArray()
                UserAlbum(o.optString("id").ifBlank { return@mapNotNull null }, o.optString("name", "Album"),
                    (0 until items.length()).map { items.getLong(it) }, o.optLong("created"))
            }
        }
    }
}
