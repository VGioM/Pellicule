package app.pellicule.data

import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Détails d'une photo (EXIF) : appareil, réglages, position. */
data class Details(
    val camera: String?,
    val lens: String?,
    val aperture: String?,
    val exposure: String?,
    val iso: String?,
    val focal: String?,
    val lat: Double?,
    val lon: Double?,
)

/**
 * Modifications des photos par l'API d'Android (Pellicule n'en est pas propriétaire) : chacune demande
 * une confirmation à l'utilisateur, sauf s'il a donné à Pellicule la « Gestion des médias » (Android 12+).
 */
object MediaOps {

    fun canManageMedia(context: Context): Boolean = Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(context)

    fun trashRequest(context: Context, uris: List<Uri>, trash: Boolean = true): IntentSender =
        MediaStore.createTrashRequest(context.contentResolver, uris, trash).intentSender

    fun deleteRequest(context: Context, uris: List<Uri>): IntentSender =
        MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender

    fun favoriteRequest(context: Context, uris: List<Uri>, favorite: Boolean): IntentSender =
        MediaStore.createFavoriteRequest(context.contentResolver, uris, favorite).intentSender

    fun writeRequest(context: Context, uris: List<Uri>): IntentSender =
        MediaStore.createWriteRequest(context.contentResolver, uris).intentSender

    /** Après accord d'écriture : déplace vers un autre dossier (« Pictures/Vacances/ »). Renvoie le nombre déplacé. */
    suspend fun move(context: Context, uris: List<Uri>, relativePath: String): Int = withContext(Dispatchers.IO) {
        val rel = relativePath.trim('/') + "/"
        uris.count { uri ->
            runCatching {
                context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, rel) }, null, null) > 0
            }.getOrDefault(false)
        }
    }

    /** Copie dans un autre dossier (nouveaux fichiers). */
    suspend fun copy(context: Context, items: List<Media>, relativePath: String): Int = withContext(Dispatchers.IO) {
        val rel = relativePath.trim('/') + "/"
        items.count { m ->
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, m.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, m.mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val collection = if (m.isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val dst = context.contentResolver.insert(collection, values) ?: return@runCatching false
                try {
                    context.contentResolver.openInputStream(m.uri)!!.use { i -> context.contentResolver.openOutputStream(dst)!!.use { o -> i.copyTo(o, 256 * 1024) } }
                    context.contentResolver.update(dst, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    true
                } catch (e: Exception) {
                    context.contentResolver.delete(dst, null, null); false
                }
            }.getOrDefault(false)
        }
    }

    /**
     * Enregistre une photo retouchée comme nouvelle photo, à côté de l'originale (« nom-modifié.jpg »),
     * en gardant sa date de prise de vue et sa position.
     */
    suspend fun saveEdited(context: Context, original: Media, bitmap: Bitmap): Uri = withContext(Dispatchers.IO) {
        // « PXL_…MP.jpg » : la copie n'est plus une photo animée
        val base = original.name.substringBeforeLast('.').removeSuffix(".MP").removeSuffix(".MP~2").ifBlank { "Photo" }
        val rel = original.relativePath.ifBlank { Environment.DIRECTORY_PICTURES + "/" }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$base-modifié.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            put(MediaStore.MediaColumns.DATE_TAKEN, original.date)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val cr = context.contentResolver
        val dst = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Enregistrement impossible")
        try {
            cr.openOutputStream(dst)!!.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            // Date et position d'origine recopiées dans la nouvelle photo
            runCatching {
                val src = cr.openInputStream(requireOriginal(original.uri))!!.use { ExifInterface(it) }
                cr.openFileDescriptor(dst, "rw")!!.use { fd ->
                    val out = ExifInterface(fd.fileDescriptor)
                    listOf(ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
                        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
                        ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
                        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL).forEach { tag -> src.getAttribute(tag)?.let { out.setAttribute(tag, it) } }
                    out.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                    // Pas de date dans l'original : celle affichée dans la galerie, pour que la copie reste à côté
                    if (src.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) == null) {
                        val d = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(original.date))
                        out.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, d)
                        out.setAttribute(ExifInterface.TAG_DATETIME, d)
                        val off = java.util.TimeZone.getDefault().getOffset(original.date) / 60000
                        out.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "%s%02d:%02d".format(if (off < 0) "-" else "+", kotlin.math.abs(off) / 60, kotlin.math.abs(off) % 60))
                    }
                    out.saveAttributes()
                }
            }
            cr.update(dst, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            dst
        } catch (e: Exception) {
            cr.delete(dst, null, null); throw IOException("Enregistrement impossible : ${e.message}")
        }
    }

    /** Lien vers le fichier d'origine, position comprise (sinon Android l'efface des métadonnées). */
    fun requireOriginal(uri: Uri): Uri = runCatching { MediaStore.setRequireOriginal(uri) }.getOrDefault(uri)

    suspend fun details(context: Context, m: Media): Details? = withContext(Dispatchers.IO) {
        if (m.isVideo) return@withContext null
        runCatching {
            context.contentResolver.openInputStream(requireOriginal(m.uri))!!.use { input ->
                val e = ExifInterface(input)
                val ll = e.latLong
                val fnum = e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
                val exp = e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
                val iso = e.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
                val focal = e.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
                val make = e.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
                val model = e.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
                Details(
                    camera = listOf(make, model).filter { it.isNotBlank() }.joinToString(" ").let { s ->
                        // « Google Pixel 8 » plutôt que « Google Google Pixel 8 »
                        if (make.isNotBlank() && model.startsWith(make, true)) model else s
                    }.ifBlank { null },
                    lens = e.getAttribute(ExifInterface.TAG_LENS_MODEL)?.ifBlank { null },
                    aperture = if (fnum > 0) "ƒ/%.1f".format(fnum) else null,
                    exposure = if (exp > 0) (if (exp >= 1) "%.1f s".format(exp) else "1/${(1 / exp).toInt()} s") else null,
                    iso = if (iso > 0) "ISO $iso" else null,
                    focal = if (focal > 0) "%.1f mm".format(focal) else null,
                    lat = ll?.getOrNull(0), lon = ll?.getOrNull(1),
                )
            }
        }.getOrNull()
    }

    /** Empreinte du contenu (début et fin du fichier, et sa taille) : deux copies exactes ont la même. */
    fun signature(context: Context, m: Media): String? = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-1")
        val chunk = 65_536
        context.contentResolver.openFileDescriptor(m.uri, "r")!!.use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                val size = ch.size()
                fun read(from: Long) {
                    val buf = java.nio.ByteBuffer.allocate(minOf(chunk.toLong(), size - from).toInt().coerceAtLeast(0))
                    ch.position(from); while (buf.hasRemaining() && ch.read(buf) > 0) { }
                    md.update(buf.array(), 0, buf.position())
                }
                read(0); if (size > chunk) read(maxOf(chunk.toLong(), size - chunk))
                md.update(size.toString().toByteArray())
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /**
     * Fichier ouvert depuis une autre appli : le même dans la galerie, s'il y est. Lien de la galerie,
     * chemin du fichier (lien d'un explorateur de fichiers), ou à défaut même nom et même taille.
     */
    fun findInGallery(context: Context, uri: Uri, all: List<Media>): Media? {
        all.firstOrNull { it.uri == uri }?.let { return it }
        if (uri.authority == MediaStore.AUTHORITY) {
            val id = runCatching { android.content.ContentUris.parseId(uri) }.getOrNull()
            all.firstOrNull { it.id == id }?.let { return it }
        }
        // Un lien de fichier contient souvent le chemin réel (« …/storage/emulated/0/DCIM/… »)
        val p = Uri.decode(uri.path.orEmpty())
        if (p.isNotBlank()) all.firstOrNull { it.path.isNotBlank() && p.endsWith(it.path) }?.let { return it }
        val (name, size) = nameAndSize(context, uri) ?: return null
        return all.filter { it.name == name && it.size == size }.singleOrNull()
    }

    private fun nameAndSize(context: Context, uri: Uri): Pair<String, Long>? = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null
        }
    }.getOrNull()

    /** Un fichier hors de la galerie, affiché seul (identifiant négatif : pas d'action sur la galerie). */
    fun external(context: Context, uri: Uri, type: String?): Media? {
        val mime = type?.takeIf { it.startsWith("image/") || it.startsWith("video/") } ?: context.contentResolver.getType(uri) ?: return null
        if (!mime.startsWith("image/") && !mime.startsWith("video/")) return null
        val (name, size) = nameAndSize(context, uri) ?: ((uri.lastPathSegment ?: "Fichier") to 0L)
        val now = System.currentTimeMillis()
        return Media(-1L - (uri.hashCode().toLong() and 0xFFFFFFL), uri, name, mime, mime.startsWith("video/"), now, now, size, 0, 0, 0, -1, "", "", "", false)
    }

    /** Position GPS seule (pour l'analyse des lieux). */
    fun latLong(context: Context, m: Media): DoubleArray? = runCatching {
        if (m.isVideo) return null
        context.contentResolver.openInputStream(requireOriginal(m.uri))!!.use { ExifInterface(it).latLong }
    }.getOrNull()?.takeIf { !(it[0] == 0.0 && it[1] == 0.0) }
}
