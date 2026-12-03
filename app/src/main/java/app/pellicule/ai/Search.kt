package app.pellicule.ai

import app.pellicule.data.Geocoder
import app.pellicule.data.Media
import java.text.Normalizer
import java.util.Calendar

/** Une catégorie automatique (« Choses ») : son nom et la description donnée à CLIP. */
data class Thing(val label: String, val prompt: String, val emoji: String)

/**
 * Recherche : par le contenu (CLIP, la recherche est traduite en anglais), et par les métadonnées
 * (lieu, album, nom du fichier, année, mois, nom des personnes).
 */
class Search(private val models: Models, private val indexer: Indexer) {

    private val textCache = HashMap<String, FloatArray>()

    @Synchronized
    private fun text(prompt: String): FloatArray = textCache.getOrPut(prompt) { models.textEmbedding(prompt) }

    /** Scores CLIP de toutes les photos analysées pour une description anglaise. */
    fun scores(prompt: String): Map<Long, Float> {
        val t = text(prompt)
        return indexer.vectors().mapValues { (_, v) -> FaceMath.dot(v, t) }
    }

    /**
     * Les photos qui correspondent, de la plus sûre à la moins sûre : au-dessus du seuil [minScore],
     * ou (sujet plus rare, scores un peu plus bas) proches de la meilleure, sans descendre sous [FLOOR].
     */
    fun bestMatches(prompt: String, minScore: Float = MIN_SCORE, limit: Int = 500): List<Long> =
        select(scores(prompt), minScore).take(limit)

    data class Result(
        val media: List<Media>,
        /** Correspondances par le texte (lieu, album, nom, date). */
        val byMeta: Int,
        val byContent: Int,
    )

    fun search(query: String, all: List<Media>, persons: List<Person>): Result {
        val q = norm(query.trim())
        if (q.length < 2) return Result(emptyList(), 0, 0)
        val byId = all.associateBy { it.id }
        val places = indexer.places()
        val texts = indexer.texts()
        // Métadonnées
        val meta = LinkedHashSet<Long>()
        val (year, month) = dateOf(q)
        // La recherche est exactement un lieu, un pays, un album ou une personne : pas de résultats « ressemblants » en plus
        var exact = year != null || month != null
        for (m in all) {
            val place = places[m.id]
            val hit = norm(m.bucket).contains(q) || norm(m.name).contains(q) ||
                (place != null && (norm(place.first).contains(q) || norm(Geocoder.countryName(place.second)).contains(q))) ||
                (year != null || month != null) && Calendar.getInstance().apply { timeInMillis = m.date }.let { c ->
                    (year == null || c.get(Calendar.YEAR) == year) && (month == null || c.get(Calendar.MONTH) == month)
                }
            if (hit) meta += m.id
            // Texte lu dans la photo (document, capture, ticket…)
            else if (q.length >= 3 && texts[m.id]?.let { norm(it).contains(q) } == true) meta += m.id
            if (hit && !exact) exact = norm(m.bucket) == q ||
                (place != null && (norm(place.first) == q || norm(Geocoder.countryName(place.second)) == q))
        }
        persons.filter { it.name != null && norm(it.name).contains(q) }.forEach { p ->
            meta += indexer.mediaOfPerson(p)
            if (norm(p.name!!) == q) exact = true
        }
        // Contenu (seulement si ce n'est pas déjà une date, un lieu ou un nom exact)
        val content = if (indexer.vectors().isEmpty() || (exact && meta.isNotEmpty())) emptyList()
        else bestMatches(FrenchQuery.toEnglish(query)).filter { it !in meta }
        val ids = meta.toList() + content
        return Result(ids.mapNotNull { byId[it] }, meta.size, content.size)
    }

    /** Catégories qui ont assez de photos (avec leur couverture), pour l'écran de recherche. */
    fun things(all: List<Media>): List<Pair<Thing, List<Media>>> {
        if (indexer.vectors().isEmpty()) return emptyList()
        val byId = all.associateBy { it.id }
        return THINGS.mapNotNull { t ->
            val ids = bestMatches(t.prompt, minScore = THING_SCORE)
            val items = ids.mapNotNull { byId[it] }
            if (items.size >= 2) t to items else null
        }
    }

    fun thing(t: Thing, all: List<Media>): List<Media> {
        val byId = all.associateBy { it.id }
        return bestMatches(t.prompt, minScore = THING_SCORE).mapNotNull { byId[it] }
    }

    companion object {
        /**
         * Seuils de MobileCLIP S0 (cosinus), mesurés sur 600 images étiquetées à la main (COCO, 20
         * sujets) : à 0,20, 88 % des réponses sont justes et 70 % des photos concernées sont trouvées
         * (un sujet présent donne en médiane 0,22 ; une photo sans ce sujet, 0,11, et 0,18 pour 1 sur 100).
         * Les « Choses » sont plus strictes (0,21 : 91 % justes), une erreur y saute plus aux yeux.
         */
        const val MIN_SCORE = 0.20f
        const val THING_SCORE = 0.21f
        /** Sujet rare : les photos à moins de [WINDOW] de la meilleure, sans descendre sous [FLOOR]. */
        const val WINDOW = 0.045f
        const val FLOOR = 0.175f

        /** Choix des photos d'après leurs scores (identifiant → score), triées de la plus sûre à la moins sûre. */
        fun select(scores: Map<Long, Float>, minScore: Float): List<Long> {
            val top = scores.values.maxOrNull() ?: return emptyList()
            val near = if (top >= FLOOR) maxOf(FLOOR, top - WINDOW) else Float.MAX_VALUE
            return scores.entries.filter { it.value >= minScore || it.value >= near }.sortedByDescending { it.value }.map { it.key }
        }

        val THINGS = listOf(
            Thing("Animaux", "a photo of an animal", "🐾"), Thing("Chiens", "a photo of a dog", "🐶"), Thing("Chats", "a photo of a cat", "🐱"),
            Thing("Nourriture", "a photo of food on a plate", "🍽️"), Thing("Plages", "a photo of a beach", "🏖️"),
            Thing("Montagnes", "a photo of mountains", "⛰️"), Thing("Couchers de soleil", "a photo of a sunset", "🌅"),
            Thing("Fleurs", "a photo of flowers", "🌸"), Thing("Neige", "a photo of snow", "❄️"), Thing("Villes", "a photo of a city street", "🏙️"),
            Thing("Monuments", "a photo of a famous monument", "🏛️"), Thing("Voitures", "a photo of a car", "🚗"),
            Thing("Documents", "a photo of a document with text", "📄"), Thing("Selfies", "a selfie", "🤳"),
            Thing("Fêtes", "a photo of a party", "🎉"), Thing("Sport", "a photo of people playing sport", "⚽"),
            Thing("Ciel", "a photo of the sky", "☁️"), Thing("Forêts", "a photo of a forest", "🌲"), Thing("Mer", "a photo of the sea", "🌊"),
            Thing("Peintures et dessins", "a photo of a painting", "🎨"), Thing("Bébés", "a photo of a baby", "👶"),
        )

        private val MONTHS = listOf("janvier", "fevrier", "mars", "avril", "mai", "juin", "juillet", "aout", "septembre", "octobre", "novembre", "decembre")

        fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

        /** « 2025 », « juillet », « juillet 2025 » → (année, mois 0-11). */
        fun dateOf(q: String): Pair<Int?, Int?> {
            val words = norm(q).split(Regex("\\s+"))
            val year = words.firstNotNullOfOrNull { w -> w.toIntOrNull()?.takeIf { it in 1990..2100 } }
            val month = words.firstNotNullOfOrNull { w -> MONTHS.indexOf(w).takeIf { it >= 0 } }
            // Une recherche qui n'est qu'une date
            val onlyDate = words.all { w -> w.toIntOrNull()?.let { it in 1990..2100 } == true || w in MONTHS }
            return if (onlyDate) year to month else null to null
        }
    }
}
