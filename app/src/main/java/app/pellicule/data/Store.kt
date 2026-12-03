package app.pellicule.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Réglages, uniquement sur le téléphone. */
class Store(context: Context) {

    private val sp = context.getSharedPreferences("pellicule", Context.MODE_PRIVATE)

    private fun bool(key: String, def: Boolean) = MutableStateFlow(sp.getBoolean(key, def))

    private val _columns = MutableStateFlow(sp.getInt("columns", 4).coerceIn(2, 7))
    /** Nombre de colonnes de la chronologie (pincer pour changer). */
    val columns: StateFlow<Int> = _columns.asStateFlow()
    fun setColumns(n: Int) { val v = n.coerceIn(2, 7); sp.edit { putInt("columns", v) }; _columns.value = v }

    private val _hidden = MutableStateFlow(sp.getStringSet("hidden_albums", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet())
    /** Dossiers masqués de la chronologie (autocollants WhatsApp, captures d'appli…). */
    val hiddenAlbums: StateFlow<Set<Long>> = _hidden.asStateFlow()
    fun toggleHidden(id: Long) {
        val set = _hidden.value.let { if (id in it) it - id else it + id }
        sp.edit { putStringSet("hidden_albums", set.map { it.toString() }.toSet()) }
        _hidden.value = set
    }

    private val _ai = bool("ai", true)
    /** Analyse sur le téléphone : recherche par contenu, personnes, choses. */
    val ai: StateFlow<Boolean> = _ai.asStateFlow()
    fun setAi(on: Boolean) { sp.edit { putBoolean("ai", on) }; _ai.value = on }

    private val _memories = bool("memories", true)
    /** Souvenirs « Il y a 1 an » en haut de la chronologie. */
    val memories: StateFlow<Boolean> = _memories.asStateFlow()
    fun setMemories(on: Boolean) { sp.edit { putBoolean("memories", on) }; _memories.value = on }

    private val _autoUpdate = bool("auto_update", true)
    val autoCheckUpdates: StateFlow<Boolean> = _autoUpdate.asStateFlow()
    fun setAutoCheckUpdates(on: Boolean) { sp.edit { putBoolean("auto_update", on) }; _autoUpdate.value = on }

    var askedNotifications: Boolean
        get() = sp.getBoolean("asked_notifications", false)
        set(v) = sp.edit { putBoolean("asked_notifications", v) }
}
