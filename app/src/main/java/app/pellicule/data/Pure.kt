package app.pellicule.data

import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** Une ville de la base GeoNames (hors ligne). */
data class City(val name: String, val country: String, val lat: Double, val lon: Double, val population: Int)

/**
 * Lieu d'une photo sans Internet : la ville la plus proche (base GeoNames des villes de plus de
 * 5 000 habitants, ~70 000 villes, 1 Mo). Recherche par cases de 1° autour du point.
 */
class Geocoder(cities: List<City>) {
    private val grid = HashMap<Long, MutableList<City>>()

    init { cities.forEach { grid.getOrPut(key(it.lat, it.lon)) { ArrayList() }.add(it) } }

    private fun key(lat: Double, lon: Double): Long = (floor(lat).toLong() + 90) * 1000 + (floor(lon).toLong() + 180)

    /** Ville la plus proche à moins de [maxKm] ; les grandes villes l'emportent un peu à distance égale. */
    fun nearest(lat: Double, lon: Double, maxKm: Double = 40.0): City? {
        var best: City? = null
        var bestScore = Double.MAX_VALUE
        for (dy in -1..1) for (dx in -1..1) {
            val cell = grid[key(lat + dy, lon + dx)] ?: continue
            for (c in cell) {
                val d = distanceKm(lat, lon, c.lat, c.lon)
                if (d > maxKm) continue
                // Une métropole proche est préférée à un petit bourg tout aussi proche
                val score = d / (1.0 + kotlin.math.ln(1.0 + c.population / 50_000.0) * 0.35)
                if (score < bestScore) { bestScore = score; best = c }
            }
        }
        return best
    }

    companion object {
        fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).let { it * it } + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).let { it * it }
            return 2 * r * asin(sqrt(a))
        }

        /** Lit « cities.dat » (texte compressé en gzip ; pas « .gz », que l'outil de compilation renomme) : nom, pays, latitude, longitude, population. */
        fun load(gz: InputStream): Geocoder {
            val list = ArrayList<City>(72_000)
            GZIPInputStream(gz).bufferedReader().useLines { lines ->
                lines.forEach { l ->
                    val p = l.split('\t')
                    if (p.size >= 5) list += City(p[0], p[1], p[2].toDouble(), p[3].toDouble(), p[4].toIntOrNull() ?: 0)
                }
            }
            return Geocoder(list)
        }

        fun countryName(code: String): String = Locale("", code).getDisplayCountry(Locale.FRENCH).ifBlank { code }
    }
}

/**
 * « Photo animée » des Pixel et des téléphones compatibles : une courte vidéo MP4 cachée à la fin du
 * JPEG, annoncée dans ses métadonnées XMP. Renvoie la position de la vidéo (octets depuis le début).
 */
object MotionPhoto {
    private val microOffset = Regex("""MicroVideoOffset\s*=\s*"(\d+)"""")
    private val microOffsetTag = Regex("""<GCamera:MicroVideoOffset>(\d+)<""")
    private val itemVideo = Regex("""Item:Mime\s*=\s*"video/mp4"[^>]*?Item:Length\s*=\s*"(\d+)"|Item:Length\s*=\s*"(\d+)"[^>]*?Item:Mime\s*=\s*"video/mp4"""", RegexOption.DOT_MATCHES_ALL)

    /** [head] : le début du fichier (les métadonnées y sont) ; [fileLength] : sa taille totale. */
    fun videoOffset(head: ByteArray, fileLength: Long): Long? {
        val text = String(head, Charsets.ISO_8859_1)
        if (!text.contains("MotionPhoto") && !text.contains("MicroVideo")) return null
        val len = microOffset.find(text)?.groupValues?.get(1)?.toLongOrNull()
            ?: microOffsetTag.find(text)?.groupValues?.get(1)?.toLongOrNull()
            ?: itemVideo.find(text)?.let { m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).toLongOrNull() }
            ?: return null
        if (len <= 0 || len >= fileLength) return null
        return fileLength - len
    }
}

/** Regroupement de la chronologie : par jour (avec titres « Aujourd'hui », « Hier »…) ou par mois. */
object Timeline {

    data class Section<T>(val key: String, val title: String, val items: List<T>)

    fun dayKey(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(ms))
    fun monthKey(ms: Long): String = SimpleDateFormat("yyyy-MM", Locale.ROOT).format(Date(ms))

    fun dayTitle(ms: Long, now: Long = System.currentTimeMillis()): String {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        val n = Calendar.getInstance().apply { timeInMillis = now }
        val sameYear = c.get(Calendar.YEAR) == n.get(Calendar.YEAR)
        val days = ((startOfDay(now) - startOfDay(ms)) / 86_400_000L).toInt()
        return when {
            days == 0 -> "Aujourd'hui"
            days == 1 -> "Hier"
            days in 2..6 -> SimpleDateFormat("EEEE", Locale.FRENCH).format(Date(ms)).replaceFirstChar { it.uppercase() }
            sameYear -> SimpleDateFormat("EEE d MMM", Locale.FRENCH).format(Date(ms)).replaceFirstChar { it.uppercase() }
            else -> SimpleDateFormat("d MMM yyyy", Locale.FRENCH).format(Date(ms))
        }
    }

    fun monthTitle(ms: Long, now: Long = System.currentTimeMillis()): String {
        val sameYear = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.YEAR) ==
            Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
        return SimpleDateFormat(if (sameYear) "MMMM" else "MMMM yyyy", Locale.FRENCH).format(Date(ms)).replaceFirstChar { it.uppercase() }
    }

    private fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** [items] déjà triés du plus récent au plus ancien. */
    fun <T> group(items: List<T>, date: (T) -> Long, byMonth: Boolean, now: Long = System.currentTimeMillis()): List<Section<T>> {
        val out = ArrayList<Section<T>>()
        var key: String? = null
        var bucket = ArrayList<T>()
        var first = 0L
        for (it in items) {
            val d = date(it)
            val k = if (byMonth) monthKey(d) else dayKey(d)
            if (k != key) {
                if (key != null) out += Section(key, if (byMonth) monthTitle(first, now) else dayTitle(first, now), bucket)
                key = k; bucket = ArrayList(); first = d
            }
            bucket += it
        }
        if (key != null) out += Section(key, if (byMonth) monthTitle(first, now) else dayTitle(first, now), bucket)
        return out
    }

    /** « Il y a 1 an », « Il y a 3 ans » : photos prises le même jour (±1) les années précédentes. */
    fun <T> memories(items: List<T>, date: (T) -> Long, now: Long = System.currentTimeMillis()): Map<Int, List<T>> {
        val n = Calendar.getInstance().apply { timeInMillis = now }
        val out = sortedMapOf<Int, MutableList<T>>()
        for (it in items) {
            val c = Calendar.getInstance().apply { timeInMillis = date(it) }
            val years = n.get(Calendar.YEAR) - c.get(Calendar.YEAR)
            if (years < 1) continue
            // Même jour de l'année, à un jour près (années bissextiles, photos de minuit)
            val shifted = (c.clone() as Calendar).apply { add(Calendar.YEAR, years) }
            val diff = kotlin.math.abs((startOfDay(shifted.timeInMillis) - startOfDay(now)) / 86_400_000L)
            if (diff <= 1) out.getOrPut(years) { ArrayList() }.add(it)
        }
        return out
    }
}

/** Taille lisible : « 3,4 Mo ». */
fun formatBytes(bytes: Long): String {
    if (bytes < 1000) return "$bytes o"
    val units = listOf("Ko", "Mo", "Go", "To")
    var v = bytes.toDouble(); var i = -1
    while (v >= 1000 && i < units.lastIndex) { v /= 1000; i++ }
    return if (v >= 100) "%.0f %s".format(Locale.FRENCH, v, units[i]) else "%.1f %s".format(Locale.FRENCH, v, units[i])
}


/** Netteté d'une image : variance du laplacien sur l'image en gris (512 px de côté au plus). */
object Sharpness {
    /** Sous ce score, la photo est très probablement floue (mesuré : flou net < 20, photos nettes > 50). */
    const val BLURRY = 30f

    /** [gray] : niveaux de gris 0-255, ligne par ligne. */
    fun of(gray: FloatArray, w: Int, h: Int): Float {
        if (w < 3 || h < 3) return 0f
        var sum = 0.0; var sum2 = 0.0; var n = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val l = gray[i - w] + gray[i + w] + gray[i - 1] + gray[i + 1] - 4f * gray[i]
            sum += l; sum2 += l * l; n++
        }
        val mean = sum / n
        return (sum2 / n - mean * mean).toFloat()
    }

    /** Pixels ARGB → gris (mêmes poids que la norme : 0,299 R + 0,587 V + 0,114 B). */
    fun gray(px: IntArray): FloatArray = FloatArray(px.size) { i ->
        val p = px[i]
        0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)
    }
}


/** Redresser une photo d'un petit angle : agrandissement nécessaire pour qu'aucun coin vide n'apparaisse. */
fun straightenScale(w: Int, h: Int, degrees: Float): Float {
    if (w <= 0 || h <= 0 || degrees == 0f) return 1f
    val r = Math.toRadians(kotlin.math.abs(degrees).toDouble())
    val c = kotlin.math.cos(r); val s = kotlin.math.sin(r)
    return maxOf((w * c + h * s) / w, (w * s + h * c) / h).toFloat()
}


/** Gomme magique : calculs autour du modèle (zone traitée, masque élargi, fondu des bords). */
object Inpaint {
    /** Taille d'entrée du modèle (LaMa : 512 × 512). */
    const val SIZE = 512

    /**
     * Zone envoyée au modèle autour de ce qu'on a peint ([l], [t], [r], [b] : bords, exclus à droite et en bas) :
     * deux fois plus grande que le tracé (le modèle a besoin du décor autour), carrée si l'image le permet,
     * au moins [SIZE] px si l'image est assez grande. Renvoie gauche, haut, droite, bas.
     */
    fun region(l: Int, t: Int, r: Int, b: Int, w: Int, h: Int): IntArray {
        val side = maxOf((maxOf(r - l, b - t) * 2), minOf(SIZE, maxOf(w, h)))
        val sw = minOf(side, w); val sh = minOf(side, h)
        val cx = (l + r) / 2; val cy = (t + b) / 2
        val left = (cx - sw / 2).coerceIn(0, w - sw); val top = (cy - sh / 2).coerceIn(0, h - sh)
        // Le tracé entier doit être dedans (cas d'un tracé plus large que l'image n'en laisse de place)
        val L = minOf(left, l); val T = minOf(top, t)
        return intArrayOf(L, T, maxOf(L + sw, r).coerceAtMost(w), maxOf(T + sh, b).coerceAtMost(h))
    }

    /** Élargit un masque de [radius] pixels (carré, en deux passes). */
    fun dilate(m: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        if (radius <= 0) return m.copyOf()
        val tmp = BooleanArray(m.size)
        for (y in 0 until h) {
            // passe gauche → droite puis droite → gauche : distance au point marqué le plus proche
            var last = Int.MIN_VALUE / 2
            for (x in 0 until w) { if (m[y * w + x]) last = x; if (x - last <= radius) tmp[y * w + x] = true }
            last = Int.MAX_VALUE / 2
            for (x in w - 1 downTo 0) { if (m[y * w + x]) last = x; if (last - x <= radius) tmp[y * w + x] = true }
        }
        val out = BooleanArray(m.size)
        for (x in 0 until w) {
            var last = Int.MIN_VALUE / 2
            for (y in 0 until h) { if (tmp[y * w + x]) last = y; if (y - last <= radius) out[y * w + x] = true }
            last = Int.MAX_VALUE / 2
            for (y in h - 1 downTo 0) { if (tmp[y * w + x]) last = y; if (last - y <= radius) out[y * w + x] = true }
        }
        return out
    }

    /** Flou en boîte (deux passes) : bords adoucis du masque, pour un raccord invisible. */
    fun blur(a: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        if (radius <= 0) return a.copyOf()
        val tmp = FloatArray(a.size); val out = FloatArray(a.size)
        val n = 2 * radius + 1
        for (y in 0 until h) {
            var sum = 0f
            for (x in -radius..radius) sum += a[y * w + x.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[y * w + x] = sum / n
                sum += a[y * w + (x + radius + 1).coerceAtMost(w - 1)] - a[y * w + (x - radius).coerceAtLeast(0)]
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            for (y in -radius..radius) sum += tmp[y.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum / n
                sum += tmp[(y + radius + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - radius).coerceAtLeast(0) * w + x]
            }
        }
        return out
    }
}
