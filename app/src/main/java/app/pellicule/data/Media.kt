package app.pellicule.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Une photo ou une vidéo de la galerie (index MediaStore d'Android). */
data class Media(
    val id: Long,
    val uri: Uri,
    val name: String,
    val mime: String,
    val isVideo: Boolean,
    /** Date de prise de vue (ms), sinon date de modification. */
    val date: Long,
    val modified: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val duration: Long,
    val bucketId: Long,
    val bucket: String,
    val relativePath: String,
    val path: String,
    val favorite: Boolean,
    /** Corbeille d'Android : date à laquelle l'élément sera supprimé pour de bon (0 sinon). */
    val expires: Long = 0,
) {
    val key: String get() = "$id-$modified"
    val isScreenshot: Boolean get() = relativePath.contains("Screenshots", true) || relativePath.contains("Captures", true)
    val isCamera: Boolean get() = relativePath.startsWith("DCIM/Camera", true) || relativePath.startsWith("DCIM/", true) && bucket.equals("Camera", true)
}

/** Album : un dossier de photos. */
data class Album(val id: Long, val name: String, val relativePath: String, val count: Int, val cover: Media)

/**
 * Toutes les photos et vidéos, tenues à jour : Android signale chaque ajout, suppression ou
 * modification (appareil photo, téléchargement, autre appli), et on relit l'index (rapide).
 */
class MediaRepo(private val context: Context, private val scope: CoroutineScope) {

    private val _all = MutableStateFlow<List<Media>?>(null)
    /** Du plus récent au plus ancien ; null tant que ce n'est pas chargé. */
    val all: StateFlow<List<Media>?> = _all.asStateFlow()

    private val _trash = MutableStateFlow<List<Media>?>(null)
    val trash: StateFlow<List<Media>?> = _trash.asStateFlow()

    private var reloadJob: Job? = null
    private var observing = false

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = scheduleReload()
    }

    fun start() {
        if (!observing) {
            observing = true
            context.contentResolver.registerContentObserver(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, observer)
        }
        scheduleReload(0)
    }

    /** Plusieurs changements d'affilée (rafale, copie de dossier) : une seule relecture. */
    fun scheduleReload(delayMs: Long = 400) {
        reloadJob?.cancel()
        reloadJob = scope.launch {
            delay(delayMs)
            _all.value = query(trashed = false)
            if (_trash.value != null) _trash.value = query(trashed = true)
        }
    }

    suspend fun loadTrash() { _trash.value = query(trashed = true) }

    private val projection = arrayOf(
        MediaStore.Files.FileColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
        MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED,
        MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.ORIENTATION,
        MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.BUCKET_ID, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.IS_FAVORITE,
        MediaStore.MediaColumns.DATE_EXPIRES,
    )

    suspend fun query(trashed: Boolean): List<Media> = withContext(Dispatchers.IO) {
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})")
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
        }
        val out = ArrayList<Media>()
        runCatching {
            context.contentResolver.query(uri, projection, args, null)?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val iTaken = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
                val iMod = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iW = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
                val iH = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
                val iOr = c.getColumnIndexOrThrow(MediaStore.MediaColumns.ORIENTATION)
                val iDur = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)
                val iBucket = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_ID)
                val iBucketName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val iRel = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                val iData = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
                val iFav = c.getColumnIndexOrThrow(MediaStore.MediaColumns.IS_FAVORITE)
                val iExp = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_EXPIRES)
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val video = c.getInt(iType) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val modified = c.getLong(iMod) * 1000
                    val taken = c.getLong(iTaken)
                    // Largeur et hauteur telles qu'affichées (photo prise en portrait : tournée de 90°)
                    val rotated = c.getInt(iOr).let { it == 90 || it == 270 }
                    val w = c.getInt(iW); val h = c.getInt(iH)
                    out += Media(
                        id = id, uri = ContentUris.withAppendedId(base, id), name = c.getString(iName) ?: "",
                        mime = c.getString(iMime) ?: if (video) "video/*" else "image/*", isVideo = video,
                        date = if (taken > 0) taken else modified, modified = modified, size = c.getLong(iSize),
                        width = if (rotated) h else w, height = if (rotated) w else h, duration = c.getLong(iDur),
                        bucketId = c.getLong(iBucket), bucket = c.getString(iBucketName) ?: "", relativePath = c.getString(iRel) ?: "",
                        path = c.getString(iData) ?: "", favorite = c.getInt(iFav) == 1, expires = c.getLong(iExp) * 1000,
                    )
                }
            }
        }
        // Tri par date de prise de vue (l'ordre de l'index est par modification)
        out.sortedByDescending { it.date }
    }

    companion object {
        /** Albums (dossiers), du plus récemment alimenté au moins ; [hidden] : dossiers masqués par l'utilisateur. */
        fun albums(all: List<Media>, hidden: Set<Long> = emptySet()): List<Album> =
            all.groupBy { it.bucketId }.filterKeys { it !in hidden }.map { (id, items) ->
                Album(id, items.first().bucket.ifBlank { "Racine" }, items.first().relativePath, items.size, items.first())
            }.sortedWith(compareByDescending<Album> { it.relativePath.startsWith("DCIM/Camera", true) }.thenByDescending { it.cover.date })
    }
}
