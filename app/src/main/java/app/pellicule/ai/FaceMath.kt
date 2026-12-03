package app.pellicule.ai

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Un visage détecté : boîte, score et 5 points (œil droit, œil gauche, nez, coin droit et gauche de la bouche). */
data class Face(val x: Float, val y: Float, val w: Float, val h: Float, val score: Float, val landmarks: FloatArray) {
    val area: Float get() = w * h
}

/** Calculs pour les visages, sans Android (testables). */
object FaceMath {

    const val INPUT = 640

    /**
     * Décodage des sorties de YuNet (2023) pour une entrée 640×640 : pour chaque pas (8, 16, 32),
     * un score (classe × présence), une boîte et 5 points relatifs à la cellule. Puis suppression des doublons.
     */
    fun decodeYuNet(
        cls: List<FloatArray>, obj: List<FloatArray>, bbox: List<FloatArray>, kps: List<FloatArray>,
        threshold: Float = 0.8f, nms: Float = 0.3f, size: Int = INPUT,
    ): List<Face> {
        val out = ArrayList<Face>()
        listOf(8, 16, 32).forEachIndexed { s, stride ->
            val cols = size / stride
            val rows = size / stride
            val c = cls[s]; val o = obj[s]; val b = bbox[s]; val k = kps[s]
            for (r in 0 until rows) for (col in 0 until cols) {
                val i = r * cols + col
                val score = sqrt(c[i].coerceIn(0f, 1f) * o[i].coerceIn(0f, 1f))
                if (score < threshold) continue
                val cx = (col + b[i * 4]) * stride
                val cy = (r + b[i * 4 + 1]) * stride
                val w = exp(b[i * 4 + 2]) * stride
                val h = exp(b[i * 4 + 3]) * stride
                val lm = FloatArray(10) { j -> ((if (j % 2 == 0) col else r) + k[i * 10 + j]) * stride }
                out += Face(cx - w / 2, cy - h / 2, w, h, score, lm)
            }
        }
        return nms(out, nms)
    }

    fun iou(a: Face, b: Face): Float {
        val x1 = max(a.x, b.x); val y1 = max(a.y, b.y)
        val x2 = min(a.x + a.w, b.x + b.w); val y2 = min(a.y + a.h, b.y + b.h)
        val inter = max(0f, x2 - x1) * max(0f, y2 - y1)
        val union = a.area + b.area - inter
        return if (union <= 0f) 0f else inter / union
    }

    fun nms(faces: List<Face>, threshold: Float): List<Face> {
        val sorted = faces.sortedByDescending { it.score }.toMutableList()
        val keep = ArrayList<Face>()
        while (sorted.isNotEmpty()) {
            val best = sorted.removeAt(0)
            keep += best
            sorted.removeAll { iou(best, it) > threshold }
        }
        return keep
    }

    /** Points de référence d'un visage aligné 112×112 (ceux qu'attend SFace). */
    val REFERENCE = floatArrayOf(38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f)

    /**
     * Similitude (rotation, échelle, translation) qui envoie au mieux [src] sur [dst] (moindres carrés) :
     * renvoie (a, b, tx, ty) pour x' = a·x − b·y + tx, y' = b·x + a·y + ty.
     */
    fun similarity(src: FloatArray, dst: FloatArray = REFERENCE): FloatArray {
        val n = src.size / 2
        var mx = 0.0; var my = 0.0; var nx = 0.0; var ny = 0.0
        for (i in 0 until n) { mx += src[2 * i]; my += src[2 * i + 1]; nx += dst[2 * i]; ny += dst[2 * i + 1] }
        mx /= n; my /= n; nx /= n; ny /= n
        var num1 = 0.0; var num2 = 0.0; var den = 0.0
        for (i in 0 until n) {
            val px = src[2 * i] - mx; val py = src[2 * i + 1] - my
            val qx = dst[2 * i] - nx; val qy = dst[2 * i + 1] - ny
            num1 += px * qx + py * qy
            num2 += px * qy - py * qx
            den += px * px + py * py
        }
        if (den == 0.0) return floatArrayOf(1f, 0f, 0f, 0f)
        val a = num1 / den
        val b = num2 / den
        return floatArrayOf(a.toFloat(), b.toFloat(), (nx - (a * mx - b * my)).toFloat(), (ny - (b * mx + a * my)).toFloat())
    }

    fun normalize(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += x * x
        val n = sqrt(s).toFloat().takeIf { it > 0f } ?: 1f
        return FloatArray(v.size) { v[it] / n }
    }

    /** Produit scalaire (= cosinus pour des vecteurs normalisés). */
    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}

/**
 * Regroupement des visages par personne : un visage rejoint la personne dont il est le plus proche
 * (cosinus de SFace au-delà du seuil), sinon il en crée une nouvelle. Le centre de chaque groupe
 * est la moyenne de ses visages.
 */
class FaceClusters(val threshold: Float = 0.42f) {
    private val centers = ArrayList<FloatArray>()
    private val counts = ArrayList<Int>()
    val size: Int get() = centers.size

    /** Ajoute un centre existant (reprise d'un index déjà calculé). */
    fun restore(center: FloatArray, count: Int) { centers += FaceMath.normalize(center); counts += count }

    fun center(i: Int): FloatArray = centers[i]
    fun count(i: Int): Int = counts[i]

    /** Numéro du groupe du visage (créé au besoin). */
    fun assign(embedding: FloatArray): Int {
        val e = FaceMath.normalize(embedding)
        var best = -1
        var bestScore = threshold
        for (i in centers.indices) {
            val s = FaceMath.dot(centers[i], e)
            if (s > bestScore) { bestScore = s; best = i }
        }
        if (best < 0) { centers += e; counts += 1; return centers.lastIndex }
        val n = counts[best]
        centers[best] = FaceMath.normalize(FloatArray(e.size) { (centers[best][it] * n + e[it]) / (n + 1) })
        counts[best] = n + 1
        return best
    }
}
