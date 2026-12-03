package app.pellicule.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import app.pellicule.BuildConfig
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Les modèles d'IA, exécutés sur le téléphone (ONNX Runtime, processeur) :
 * - MobileCLIP S0 (Apple) : une image ou un texte → un vecteur ; proches = même sujet
 *   (image en précision complète : la version quantifiée int8 donne des vecteurs inutilisables) ;
 * - YuNet (OpenCV) : détection des visages ;
 * - SFace (OpenCV) : signature d'un visage, pour reconnaître la même personne.
 * Rien n'est envoyé : les photos ne quittent jamais le téléphone.
 */
class Models(private val context: Context) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }

    private fun session(asset: String, options: OrtSession.SessionOptions = opts): OrtSession {
        // Copie depuis l'APK une seule fois par version (ONNX Runtime lit un fichier)
        val dir = File(context.noBackupFilesDir, "models").apply { mkdirs() }
        val f = File(dir, asset)
        val marker = File(dir, "$asset.version")
        // Recopié à chaque installation (même numéro de version : modèle peut-être changé)
        val stamp = "${BuildConfig.VERSION_CODE}-" + runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        if (!f.exists() || marker.takeIf { it.exists() }?.readText() != stamp) {
            val tmp = File(dir, "$asset.tmp")
            context.assets.open("models/$asset").use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 20) } }
            tmp.renameTo(f)
            marker.writeText(stamp)
        }
        return env.createSession(f.path, options)
    }

    private val clipImage by lazy { session("clip_image.onnx") }
    private val clipText by lazy { session("clip_text.onnx") }
    private val faceDetect by lazy { session("face_detect.onnx") }
    private val faceEmbed by lazy { session("face_embed.onnx") }
    private val tokenizer by lazy { ClipTokenizer.fromJson(context.assets.open("models/clip_tokenizer.json").bufferedReader().readText()) }

    private fun floats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    // ---------------------------------------------------------------- CLIP

    /** Vecteur d'une image (512 valeurs, normalisé). */
    fun imageEmbedding(src: Bitmap): FloatArray {
        val size = 256
        // Plus petit côté à 256 puis recadrage central (comme à l'entraînement)
        val scale = size.toFloat() / minOf(src.width, src.height)
        val crop = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(crop).drawBitmap(src, Matrix().apply {
            postScale(scale, scale)
            postTranslate((size - src.width * scale) / 2f, (size - src.height * scale) / 2f)
        }, Paint(Paint.FILTER_BITMAP_FLAG))
        val px = IntArray(size * size)
        crop.getPixels(px, 0, size, 0, 0, size, size)
        crop.recycle()
        val buf = floats(3 * size * size)
        val plane = size * size
        for (i in 0 until plane) {
            val p = px[i]
            buf.put(i, ((p shr 16) and 0xFF) / 255f)
            buf.put(plane + i, ((p shr 8) and 0xFF) / 255f)
            buf.put(2 * plane + i, (p and 0xFF) / 255f)
        }
        OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, size.toLong(), size.toLong())).use { t ->
            clipImage.run(mapOf("pixel_values" to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                return FaceMath.normalize((r[0].value as Array<FloatArray>)[0])
            }
        }
    }

    /** Vecteur d'un texte (anglais). */
    fun textEmbedding(text: String): FloatArray {
        val ids = tokenizer.encode(text)
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { t ->
            clipText.run(mapOf("input_ids" to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                return FaceMath.normalize((r[0].value as Array<FloatArray>)[0])
            }
        }
    }

    // ---------------------------------------------------------------- Gomme magique

    /**
     * Le modèle de la gomme (208 Mo) n'est chargé que pendant la retouche, sans réserve de mémoire
     * gardée entre deux effacements, et libéré en quittant l'éditeur ([releaseInpaint]).
     */
    private var inpaintSession: OrtSession? = null
    private val inpaintOpts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setCPUArenaAllocator(false)
        setMemoryPatternOptimization(false)
    }

    @Synchronized
    private fun inpaintModel(): OrtSession = inpaintSession ?: session("inpaint.onnx", inpaintOpts).also { inpaintSession = it }

    @Synchronized
    fun releaseInpaint() { inpaintSession?.close(); inpaintSession = null }

    /**
     * LaMa : [px] l'image 512 × 512 (ARGB), [mask] ce qu'il faut effacer. Renvoie l'image refaite (ARGB).
     * Le modèle attend l'image en 0-1 avec la zone à effacer mise à zéro, et rend des valeurs 0-255.
     */
    @Synchronized
    fun inpaint(px: IntArray, mask: BooleanArray): IntArray {
        val n = app.pellicule.data.Inpaint.SIZE
        val plane = n * n
        val img = floats(3 * plane); val msk = floats(plane)
        for (i in 0 until plane) {
            val keep = if (mask[i]) 0f else 1f
            val p = px[i]
            img.put(i, ((p shr 16) and 0xFF) / 255f * keep)
            img.put(plane + i, ((p shr 8) and 0xFF) / 255f * keep)
            img.put(2 * plane + i, (p and 0xFF) / 255f * keep)
            msk.put(i, 1f - keep)
        }
        val shape = longArrayOf(1, 3, n.toLong(), n.toLong())
        OnnxTensor.createTensor(env, img, shape).use { ti ->
            OnnxTensor.createTensor(env, msk, longArrayOf(1, 1, n.toLong(), n.toLong())).use { tm ->
                inpaintModel().run(mapOf("image" to ti, "mask" to tm)).use { r ->
                    val out = (r[0] as OnnxTensor).floatBuffer
                    return IntArray(plane) { i ->
                        fun c(k: Int) = out.get(k * plane + i).toInt().coerceIn(0, 255)
                        (0xFF shl 24) or (c(0) shl 16) or (c(1) shl 8) or c(2)
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- Visages

    /** Visages d'une image (coordonnées dans l'image donnée). */
    fun detectFaces(src: Bitmap, threshold: Float = 0.82f): List<Face> {
        val n = FaceMath.INPUT
        // Image réduite dans un carré 640 (sans déformation), le reste en noir
        val scale = n.toFloat() / maxOf(src.width, src.height)
        val boxed = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        Canvas(boxed).drawBitmap(src, Matrix().apply { postScale(scale, scale) }, Paint(Paint.FILTER_BITMAP_FLAG))
        val px = IntArray(n * n)
        boxed.getPixels(px, 0, n, 0, 0, n, n)
        boxed.recycle()
        val plane = n * n
        val buf = floats(3 * plane)
        // YuNet attend du BGR, valeurs 0 à 255
        for (i in 0 until plane) {
            val p = px[i]
            buf.put(i, (p and 0xFF).toFloat())
            buf.put(plane + i, ((p shr 8) and 0xFF).toFloat())
            buf.put(2 * plane + i, ((p shr 16) and 0xFF).toFloat())
        }
        OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, n.toLong(), n.toLong())).use { t ->
            faceDetect.run(mapOf("input" to t)).use { r ->
                fun out(name: String): FloatArray {
                    @Suppress("UNCHECKED_CAST")
                    val v = r.get(name).get().value as Array<Array<FloatArray>>
                    return v[0].flatMap { it.asIterable() }.toFloatArray()
                }
                val strides = listOf("8", "16", "32")
                val faces = FaceMath.decodeYuNet(
                    strides.map { out("cls_$it") }, strides.map { out("obj_$it") },
                    strides.map { out("bbox_$it") }, strides.map { out("kps_$it") }, threshold = threshold,
                )
                return faces.map { f ->
                    Face(f.x / scale, f.y / scale, f.w / scale, f.h / scale, f.score, FloatArray(10) { f.landmarks[it] / scale })
                }
            }
        }
    }

    /** Signature d'un visage (128 valeurs, normalisée) après alignement sur le modèle 112×112. */
    fun faceEmbedding(src: Bitmap, face: Face): FloatArray {
        val (a, b, tx, ty) = FaceMath.similarity(face.landmarks).toList()
        val aligned = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
        Canvas(aligned).drawBitmap(src, Matrix().apply { setValues(floatArrayOf(a, -b, tx, b, a, ty, 0f, 0f, 1f)) }, Paint(Paint.FILTER_BITMAP_FLAG))
        val px = IntArray(112 * 112)
        aligned.getPixels(px, 0, 112, 0, 0, 112, 112)
        aligned.recycle()
        val plane = 112 * 112
        val buf = floats(3 * plane)
        // SFace : RGB, valeurs 0 à 255
        for (i in 0 until plane) {
            val p = px[i]
            buf.put(i, ((p shr 16) and 0xFF).toFloat())
            buf.put(plane + i, ((p shr 8) and 0xFF).toFloat())
            buf.put(2 * plane + i, (p and 0xFF).toFloat())
        }
        OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, 112, 112)).use { t ->
            faceEmbed.run(mapOf("data" to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                return FaceMath.normalize((r[0].value as Array<FloatArray>)[0])
            }
        }
    }

    /** Vignette d'un visage (carrée, avec un peu de marge), pour l'album « Personnes ». */
    fun faceThumb(src: Bitmap, face: Face, size: Int = 192): Bitmap {
        val side = maxOf(face.w, face.h) * 1.6f
        val cx = face.x + face.w / 2; val cy = face.y + face.h / 2
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val s = size / side
        Canvas(out).drawBitmap(src, Matrix().apply { postTranslate(-(cx - side / 2), -(cy - side / 2)); postScale(s, s) }, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}
