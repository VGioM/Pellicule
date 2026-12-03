package app.pellicule.data

/**
 * Suggestions pour libérer de la place : rien n'est supprimé sans validation, et tout passe par la
 * corbeille d'Android (30 jours pour changer d'avis).
 */
object Cleaner {

    /** Similarité (cosinus des vecteurs d'image) d'une rafale : mesurée ≥ 0,915 ; deux photos différentes du même sujet ≤ 0,87. */
    const val SIMILAR = 0.92f
    /** On ne compare que les photos prises à moins d'une heure d'écart (rafales, doubles prises) : rapide même sur 10 000 photos. */
    const val WINDOW_MS = 3_600_000L
    const val BIG_VIDEO = 100L * 1024 * 1024
    const val OLD_SCREENSHOT_DAYS = 30

    /** Un groupe de photos presque identiques : [keep] est la meilleure, les autres sont proposées à la corbeille. */
    data class Group(val keep: Media, val others: List<Media>) {
        val all get() = listOf(keep) + others
    }

    /**
     * Photos presque identiques. [vectors] : vecteur d'image de chaque photo analysée ; [sharp] : netteté.
     * La photo gardée : favorite d'abord, puis la plus nette, puis la plus grande.
     */
    fun similar(items: List<Media>, vectors: Map<Long, FloatArray>, sharp: Map<Long, Float>, threshold: Float = SIMILAR, window: Long = WINDOW_MS): List<Group> {
        val photos = items.filter { !it.isVideo && vectors.containsKey(it.id) }.sortedBy { it.date }
        val parent = IntArray(photos.size) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        for (i in photos.indices) {
            val a = vectors.getValue(photos[i].id)
            var j = i + 1
            while (j < photos.size && photos[j].date - photos[i].date <= window) {
                if (dot(a, vectors.getValue(photos[j].id)) >= threshold) parent[find(j)] = find(i)
                j++
            }
        }
        return photos.indices.groupBy { find(it) }.values.filter { it.size >= 2 }
            .map { idx -> best(idx.map { photos[it] }, sharp) }
            .sortedByDescending { g -> g.others.sumOf { it.size } }
    }

    /** Copies exactes (même taille et même contenu, d'après [signature]) : on garde la plus ancienne ou la favorite. */
    fun exact(items: List<Media>, signature: (Media) -> String?): List<Group> =
        items.filter { it.size > 0 }.groupBy { Triple(it.size, it.width, it.height) }.values.filter { it.size >= 2 }
            .flatMap { same -> same.groupBy { signature(it) }.filterKeys { it != null }.values.filter { it.size >= 2 } }
            .map { copies ->
                val keep = copies.sortedWith(compareByDescending<Media> { it.favorite }.thenBy { it.date }.thenBy { it.id }).first()
                Group(keep, copies.filter { it.id != keep.id })
            }
            .sortedByDescending { g -> g.others.sumOf { it.size } }

    fun blurry(items: List<Media>, sharp: Map<Long, Float>): List<Media> =
        // Seulement les vraies photos : une capture d'écran ou une image unie (PNG, GIF…) n'est pas « floue »
        items.filter { !it.isVideo && !it.favorite && !it.isScreenshot && it.mime in PHOTO_TYPES && (sharp[it.id] ?: Float.MAX_VALUE) < Sharpness.BLURRY }
            .sortedBy { sharp[it.id] }

    private val PHOTO_TYPES = setOf("image/jpeg", "image/heic", "image/heif", "image/webp", "image/avif")

    fun bigVideos(items: List<Media>): List<Media> = items.filter { it.isVideo && it.size >= BIG_VIDEO }.sortedByDescending { it.size }

    fun oldScreenshots(items: List<Media>, now: Long = System.currentTimeMillis()): List<Media> =
        items.filter { it.isScreenshot && !it.favorite && now - it.date > OLD_SCREENSHOT_DAYS * 86_400_000L }.sortedBy { it.date }

    private fun best(group: List<Media>, sharp: Map<Long, Float>): Group {
        val keep = group.sortedWith(
            compareByDescending<Media> { it.favorite }
                .thenByDescending { sharp[it.id] ?: 0f }
                .thenByDescending { it.width.toLong() * it.height }
                .thenByDescending { it.size },
        ).first()
        return Group(keep, group.filter { it.id != keep.id }.sortedBy { it.date })
    }

    private fun dot(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }
}
