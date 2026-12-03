package app.pellicule.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import app.pellicule.data.Inpaint
import java.nio.ByteBuffer
import kotlin.math.ceil

/**
 * Gomme magique : efface ce qu'on a peint et refait le décor (modèle LaMa, sur le téléphone).
 * Seule la zone autour du tracé passe par le modèle ; le reste de la photo garde sa définition.
 */
class Eraser(private val models: Models) {

    /** Un trait de pinceau, en pixels de l'image. */
    data class Stroke(val points: List<Pair<Float, Float>>, val radius: Float)

    /** Renvoie une nouvelle image (celle d'origine n'est pas modifiée). */
    fun apply(base: Bitmap, strokes: List<Stroke>): Bitmap {
        val w = base.width; val h = base.height
        // 1. Masque du tracé, à la taille de l'image
        val maskBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        val canvas = Canvas(maskBmp)
        for (s in strokes) {
            paint.strokeWidth = s.radius * 2
            if (s.points.size == 1) { paint.style = Paint.Style.FILL; canvas.drawCircle(s.points[0].first, s.points[0].second, s.radius, paint); paint.style = Paint.Style.STROKE }
            else {
                val path = android.graphics.Path().apply { moveTo(s.points[0].first, s.points[0].second); s.points.drop(1).forEach { (x, y) -> lineTo(x, y) } }
                canvas.drawPath(path, paint)
            }
        }
        val alpha = ByteArray(w * h).also { maskBmp.copyPixelsToBuffer(ByteBuffer.wrap(it)) }
        maskBmp.recycle()
        var l = w; var t = h; var r = -1; var b = -1
        for (y in 0 until h) for (x in 0 until w) if (alpha[y * w + x].toInt() != 0) {
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        if (r < 0) return base.copy(Bitmap.Config.ARGB_8888, true)

        // 2. Zone autour du tracé, ramenée à 512 × 512 pour le modèle
        val reg = Inpaint.region(l, t, r + 1, b + 1, w, h)
        val rl = reg[0]; val rt = reg[1]; val rw = reg[2] - reg[0]; val rh = reg[3] - reg[1]
        val n = Inpaint.SIZE
        val crop = Bitmap.createBitmap(base, rl, rt, rw, rh)
        val small = Bitmap.createScaledBitmap(crop, n, n, true)
        val px = IntArray(n * n).also { small.getPixels(it, 0, n, 0, 0, n, n) }
        if (small !== crop) small.recycle()
        val m512 = BooleanArray(n * n) { i ->
            val sx = rl + (i % n) * rw / n; val sy = rt + (i / n) * rh / n
            alpha[sy * w + sx].toInt() != 0
        }
        // Un peu plus large que le tracé : les ombres et les bords de l'objet partent aussi
        val out512 = models.inpaint(px, Inpaint.dilate(m512, n, n, 6))

        // 3. Résultat remis à la taille de la zone, fondu dans la photo d'origine
        val outSmall = Bitmap.createBitmap(out512, n, n, Bitmap.Config.ARGB_8888)
        val outBig = Bitmap.createScaledBitmap(outSmall, rw, rh, true)
        outSmall.recycle()
        val scale = maxOf(rw, rh).toFloat() / n
        val grow = ceil(6 * scale).toInt()
        val regionMask = BooleanArray(rw * rh) { i -> alpha[(rt + i / rw) * w + rl + i % rw].toInt() != 0 }
        val grown = Inpaint.dilate(regionMask, rw, rh, grow)
        val soft = Inpaint.blur(FloatArray(rw * rh) { if (grown[it]) 1f else 0f }, rw, rh, maxOf(1, grow / 2))
        val orig = IntArray(rw * rh).also { crop.getPixels(it, 0, rw, 0, 0, rw, rh) }
        val made = IntArray(rw * rh).also { outBig.getPixels(it, 0, rw, 0, 0, rw, rh) }
        outBig.recycle(); if (crop !== base) crop.recycle()
        for (i in orig.indices) {
            val a = soft[i]
            if (a <= 0f) continue
            val o = orig[i]; val m = made[i]
            fun mix(sh: Int) = (((m shr sh) and 0xFF) * a + ((o shr sh) and 0xFF) * (1 - a)).toInt().coerceIn(0, 255)
            orig[i] = (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
        }
        val result = base.copy(Bitmap.Config.ARGB_8888, true)
        result.setPixels(orig, 0, rw, rl, rt, rw, rh)
        return result
    }
}
