package app.pellicule.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Couper une vidéo : on garde un passage, enregistré en copie à côté de l'original (l'original n'est pas touché). */
object VideoTrim {

    /** Nom de la copie : « VID_xxx.mp4 » → « VID_xxx-coupée.mp4 ». */
    fun copyName(original: String): String = original.substringBeforeLast('.').ifBlank { "Video" } + "-coupée.mp4"

    @OptIn(UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)
    suspend fun trim(context: Context, m: Media, startMs: Long, endMs: Long, onProgress: (Float) -> Unit): Uri {
        require(endMs > startMs) { "Passage vide" }
        val tmp = File(context.cacheDir, "coupe-${m.id}.mp4").apply { delete() }
        try {
            // Transformer s'utilise depuis le fil principal ; le travail lui-même se fait en arrière-plan
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val handler = Handler(Looper.getMainLooper())
                    lateinit var transformer: Transformer
                    val holder = ProgressHolder()
                    val poll = object : Runnable {
                        override fun run() {
                            if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                            handler.postDelayed(this, 300)
                        }
                    }
                    transformer = Transformer.Builder(context)
                        // Coupe sans tout réencoder quand c'est possible : rapide, et sans perte de qualité
                        .experimentalSetTrimOptimizationEnabled(true)
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                handler.removeCallbacks(poll); onProgress(1f); if (cont.isActive) cont.resume(Unit)
                            }
                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                handler.removeCallbacks(poll); if (cont.isActive) cont.resumeWithException(IOException("Découpe impossible : ${exportException.errorCodeName}", exportException))
                            }
                        })
                        .build()
                    val item = MediaItem.Builder().setUri(m.uri)
                        .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build())
                        .build()
                    transformer.start(EditedMediaItem.Builder(item).build(), tmp.path)
                    handler.post(poll)
                    cont.invokeOnCancellation { handler.post { handler.removeCallbacks(poll); transformer.cancel() } }
                }
            }
            return withContext(Dispatchers.IO) { publish(context, m, tmp) }.also { keepDate(context, it, m) }
        } finally {
            tmp.delete()
        }
    }

    /**
     * Android date la copie du moment de l'écriture : on lui redonne la date de l'original, sur le fichier
     * lui-même (Pellicule en est l'auteur, elle en a le droit), puis Android la relit.
     */
    private suspend fun keepDate(context: Context, uri: Uri, original: Media) {
        val path = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
        } ?: return
        withContext(Dispatchers.IO) { runCatching { File(path).setLastModified(original.date) } }
        suspendCancellableCoroutine { cont ->
            android.media.MediaScannerConnection.scanFile(context, arrayOf(path), arrayOf("video/mp4")) { _, _ -> if (cont.isActive) cont.resume(Unit) }
        }
        withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.DATE_TAKEN, original.date) }, null, null) }
        }
    }

    /** La copie rejoint la galerie, dans le même dossier que l'original, avec sa date de prise de vue. */
    private fun publish(context: Context, original: Media, file: File): Uri {
        val cr = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, copyName(original.name))
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, original.relativePath.ifBlank { Environment.DIRECTORY_MOVIES + "/" })
            put(MediaStore.MediaColumns.DATE_TAKEN, original.date)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val dst = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Enregistrement impossible")
        try {
            cr.openOutputStream(dst)!!.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
            cr.update(dst, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            // Android relit le fichier en le publiant et remplace la date par celle de l'écriture :
            // on remet celle de la vidéo d'origine, pour que la copie reste à côté d'elle
            cr.update(dst, ContentValues().apply { put(MediaStore.MediaColumns.DATE_TAKEN, original.date) }, null, null)
            return dst
        } catch (e: Exception) {
            cr.delete(dst, null, null); throw IOException("Enregistrement impossible : ${e.message}")
        }
    }
}
