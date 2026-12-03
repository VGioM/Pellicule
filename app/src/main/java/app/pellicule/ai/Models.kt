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
import kotlin.math.roundToInt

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

    // ---------------------------------------------------------------- Lecture du texte (PaddleOCR)

    /** Modèles de lecture : chargés à la première photo avec du texte, sans réserve de mémoire gardée. */
    private val ocrOpts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setCPUArenaAllocator(false)
        setMemoryPatternOptimization(false)
    }
    private val ocrDet by lazy { session("ocr_det.onnx", ocrOpts) }
    private val ocrRec by lazy { session("ocr_rec.onnx", ocrOpts) }
    private val ocrDict by lazy { context.assets.open("models/ocr_dict.txt").bufferedReader().readLines() }

    /** Texte d'une image (lignes dans l'ordre de lecture), lignes peu sûres écartées. */
    @Synchronized
    fun readText(src: Bitmap): String {
        val limit = 960
        val s = minOf(1f, limit.toFloat() / maxOf(src.width, src.height))
        val nw = maxOf(32, (src.width * s / 32).roundToInt() * 32); val nh = maxOf(32, (src.height * s / 32).roundToInt() * 32)
        val small = Bitmap.createScaledBitmap(src, nw, nh, true)
        val px = IntArray(nw * nh).also { small.getPixels(it, 0, nw, 0, 0, nw, nh) }
        if (small !== src) small.recycle()
        val plane = nw * nh
        val buf = floats(3 * plane)
        // Détecteur : BGR, normalisé (moyennes et écarts d'ImageNet)
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f); val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (i in 0 until plane) {
            val p = px[i]
            buf.put(i, ((p and 0xFF) / 255f - mean[0]) / std[0])
            buf.put(plane + i, (((p shr 8) and 0xFF) / 255f - mean[1]) / std[1])
            buf.put(2 * plane + i, (((p shr 16) and 0xFF) / 255f - mean[2]) / std[2])
        }
        val prob = OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, nh.toLong(), nw.toLong())).use { t ->
            ocrDet.run(mapOf("x" to t)).use { r -> val fb = (r[0] as OnnxTensor).floatBuffer; FloatArray(fb.remaining()).also { fb.get(it) } }
        }
        val boxes = app.pellicule.data.Ocr.boxes(prob, nw, nh, src.width.toFloat() / nw, src.height.toFloat() / nh, src.width, src.height)
        val lines = ArrayList<String>()
        for (b in boxes.take(80)) {
            val bw = (b.right - b.left).roundToInt(); val bh = (b.bottom - b.top).roundToInt()
            if (bw < 4 || bh < 4) continue
            val crop = Bitmap.createBitmap(src, b.left.roundToInt(), b.top.roundToInt(), bw.coerceAtMost(src.width - b.left.roundToInt()), bh.coerceAtMost(src.height - b.top.roundToInt()))
            val (text, conf) = readLine(crop)
            if (crop !== src) crop.recycle()
            if (text.isNotBlank() && conf >= 0.6f) lines += text
        }
        return lines.joinToString("\n")
    }

    private fun readLine(crop: Bitmap): Pair<String, Float> {
        val h = 48; val w = (h * crop.width.toFloat() / crop.height).roundToInt().coerceIn(16, 3200)
        val line = Bitmap.createScaledBitmap(crop, w, h, true)
        val px = IntArray(w * h).also { line.getPixels(it, 0, w, 0, 0, w, h) }
        if (line !== crop) line.recycle()
        val plane = w * h
        val buf = floats(3 * plane)
        // Lecteur : BGR, entre -1 et 1
        for (i in 0 until plane) {
            val p = px[i]
            buf.put(i, (p and 0xFF) / 127.5f - 1f)
            buf.put(plane + i, ((p shr 8) and 0xFF) / 127.5f - 1f)
            buf.put(2 * plane + i, ((p shr 16) and 0xFF) / 127.5f - 1f)
        }
        return OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, h.toLong(), w.toLong())).use { t ->
            ocrRec.run(mapOf("x" to t)).use { r ->
                val out = r[0] as OnnxTensor
                val shape = out.info.shape
                val fb = out.floatBuffer
                val probs = FloatArray(fb.remaining()).also { fb.get(it) }
                app.pellicule.data.Ocr.decode(probs, shape[1].toInt(), shape[2].toInt(), ocrDict)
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
