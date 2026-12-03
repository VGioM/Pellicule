package app.pellicule.ai

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.util.Size
import app.pellicule.data.Geocoder
import app.pellicule.data.Media
import app.pellicule.data.MediaOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Une personne reconnue (groupe de visages). */
data class Person(val id: Long, val name: String?, val count: Int, val hidden: Boolean, val coverFace: Long)

/** Base locale de l'analyse (dans l'espace privé de l'appli, jamais sauvegardée ni envoyée). */
class IndexDb(context: Context) : SQLiteOpenHelper(context, "index.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE media (id INTEGER PRIMARY KEY, modified INTEGER, clip BLOB, lat REAL, lon REAL, city TEXT, country TEXT, faces INTEGER DEFAULT 0, sharp REAL, ocr TEXT, ocr_done INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE faces (fid INTEGER PRIMARY KEY AUTOINCREMENT, media_id INTEGER, x REAL, y REAL, w REAL, h REAL, vec BLOB, person INTEGER, thumb BLOB)")
        db.execSQL("CREATE INDEX faces_media ON faces(media_id)")
        db.execSQL("CREATE INDEX faces_person ON faces(person)")
        db.execSQL("CREATE TABLE persons (pid INTEGER PRIMARY KEY, name TEXT, hidden INTEGER DEFAULT 0, center BLOB, count INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 2 : netteté de chaque photo (pour « Nettoyer ») ; calculée ensuite pour les photos déjà analysées
        if (oldVersion < 2) db.execSQL("ALTER TABLE media ADD COLUMN sharp REAL")
        // 3 : texte lu dans les photos (documents, captures, panneaux) ; lu ensuite pour les photos déjà analysées
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE media ADD COLUMN ocr TEXT")
            db.execSQL("ALTER TABLE media ADD COLUMN ocr_done INTEGER DEFAULT 0")
        }
    }

    companion object {
        fun toBlob(v: FloatArray): ByteArray = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putFloat(it) } }.array()
        fun fromBlob(b: ByteArray): FloatArray = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { fb -> FloatArray(fb.remaining()).also { fb.get(it) } }
    }
}

/** Avancement de l'analyse. */
data class IndexState(val done: Int = 0, val total: Int = 0, val running: Boolean = false)

/**
 * Analyse des photos, petit à petit et sans rien envoyer : pour chacune, son vecteur CLIP (recherche
 * par contenu), son lieu (ville la plus proche, hors ligne) et ses visages (regroupés par personne).
 * Reprend où elle s'était arrêtée ; une photo modifiée est réanalysée, une photo supprimée oubliée.
 */
class Indexer(private val context: Context, private val models: Models, private val geocoder: () -> Geocoder) {

    val db = IndexDb(context)
    private val lock = Mutex()
    private val _state = MutableStateFlow(IndexState())
    val state: StateFlow<IndexState> = _state.asStateFlow()

    /** Incrémenté après chaque lot : les écrans (personnes, lieux, recherche) se mettent à jour. */
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    // Vecteurs en mémoire pour une recherche instantanée (id → vecteur)
    @Volatile private var vectors: Map<Long, FloatArray>? = null

    private var clusters: FaceClusters? = null
    private val clusterIds = ArrayList<Long>()

    private fun loadClusters(): FaceClusters {
        clusters?.let { return it }
        val c = FaceClusters()
        clusterIds.clear()
        db.readableDatabase.rawQuery("SELECT pid, center, count FROM persons ORDER BY pid", null).use { cur ->
            while (cur.moveToNext()) { c.restore(IndexDb.fromBlob(cur.getBlob(1)), cur.getInt(2)); clusterIds += cur.getLong(0) }
        }
        clusters = c
        return c
    }

    /** Analyse ce qui manque parmi [all] (du plus récent au plus ancien). */
    suspend fun run(all: List<Media>, maxItems: Int = Int.MAX_VALUE) = withContext(Dispatchers.Default) {
        if (!lock.tryLock()) return@withContext
        repoItems = all
        try {
            val known = HashMap<Long, Long>()
            db.readableDatabase.rawQuery("SELECT id, modified FROM media", null).use { c -> while (c.moveToNext()) known[c.getLong(0)] = c.getLong(1) }
            // Oublier les photos supprimées
            val present = all.map { it.id }.toHashSet()
            val gone = known.keys.filter { it !in present }
            if (gone.isNotEmpty()) forget(gone)
            fillMissingPlaces()
            val todo = all.filter { known[it.id] != it.modified }.take(maxItems)
            val total = all.size
            var done = total - todo.size
            _state.value = IndexState(done, total, todo.isNotEmpty())
            for ((i, m) in todo.withIndex()) {
                currentCoroutineContext().ensureActive()
                runCatching { analyze(m) }.onFailure { android.util.Log.w("Pellicule", "Analyse impossible pour ${m.name}", it) }
                done++
                if (i % 5 == 0) _state.value = IndexState(done, total, true)
                if (i % 40 == 39) { vectors = null; _version.value++ }
                yield()
            }
            _state.value = IndexState(total, total, false)
            vectors = null
            _version.value++
            fillMissingSharpness(present)
            fillMissingText(present)
        } finally {
            _state.value = _state.value.copy(running = false)
            lock.unlock()
        }
    }

    /** Photos dont on a la position mais pas encore la ville (base des villes indisponible lors de l'analyse). */
    private fun fillMissingPlaces() {
        val rows = ArrayList<Triple<Long, Double, Double>>()
        db.readableDatabase.rawQuery("SELECT id, lat, lon FROM media WHERE lat IS NOT NULL AND city IS NULL", null).use { c ->
            while (c.moveToNext()) rows += Triple(c.getLong(0), c.getDouble(1), c.getDouble(2))
        }
        if (rows.isEmpty()) return
        val g = runCatching { geocoder() }.getOrNull() ?: return
        val w = db.writableDatabase
        for ((id, lat, lon) in rows) {
            val city = g.nearest(lat, lon) ?: continue
            w.update("media", ContentValues().apply { put("city", city.name); put("country", city.country) }, "id = ?", arrayOf(id.toString()))
        }
    }

    // ---------------------------------------------------------------- Texte dans les photos

    /** Descriptions d'images qui contiennent souvent du texte (mesuré : un document ≈ 0,25 ; une photo ordinaire < 0,17). */
    private val textPrompts by lazy {
        listOf("a photo of a document with text", "a photo of a sign with writing", "a screenshot of a phone screen",
            "a photo of a receipt", "a photo of a book page", "a photo of a whiteboard with text").map { models.textEmbedding(it) }
    }

    /** Vaut la peine de lire le texte : capture d'écran, ou photo qui ressemble à un document, un panneau… */
    private fun likelyText(m: Media, clip: FloatArray?): Boolean =
        !m.isVideo && (m.isScreenshot || (clip != null && textPrompts.maxOf { FaceMath.dot(clip, it) } >= TEXT_LIKELY))

    /** Texte lu sur la photo elle-même (jusqu'à 2048 px : la vignette d'Android est trop petite pour les petits caractères). */
    private fun readText(m: Media): String? {
        val b = runCatching {
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(context.contentResolver, m.uri)) { d, info, _ ->
                val s = 2048f / maxOf(info.size.width, info.size.height)
                if (s < 1f) d.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull() ?: thumbnail(m, 1600) ?: return null
        return try { step("texte", m) { models.readText(b) } } finally { b.recycle() }
    }

    /** Texte des photos analysées avant la lecture du texte (mise à jour depuis la 2.0) : seulement celles qui en ont l'air. */
    private suspend fun fillMissingText(present: Set<Long>) {
        val rows = ArrayList<Pair<Long, FloatArray?>>()
        db.readableDatabase.rawQuery("SELECT id, clip FROM media WHERE ocr_done = 0", null).use { c ->
            while (c.moveToNext()) rows += c.getLong(0) to c.getBlob(1)?.let { IndexDb.fromBlob(it) }
        }
        if (rows.isEmpty()) return
        val byId = repoItems.filter { it.id in present }.associateBy { it.id }
        val w = db.writableDatabase
        for ((id, clip) in rows) {
            currentCoroutineContext().ensureActive()
            val m = byId[id] ?: continue
            val text = if (likelyText(m, clip)) readText(m) else null
            w.update("media", ContentValues().apply { put("ocr", text?.takeIf { it.isNotBlank() }); put("ocr_done", 1) }, "id = ?", arrayOf(id.toString()))
            yield()
        }
        _version.value++
    }

    /** Texte lu dans chaque photo qui en contient (identifiant → texte). */
    fun texts(): Map<Long, String> {
        val out = HashMap<Long, String>()
        db.readableDatabase.rawQuery("SELECT id, ocr FROM media WHERE ocr IS NOT NULL AND ocr != ''", null).use { c -> while (c.moveToNext()) out[c.getLong(0)] = c.getString(1) }
        return out
    }

    fun textOf(id: Long): String? = db.readableDatabase.rawQuery("SELECT ocr FROM media WHERE id = ?", arrayOf(id.toString())).use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }

    /** Netteté des photos analysées avant qu'on la mesure (mise à jour depuis la 1.0) : une petite vignette suffit. */
    private suspend fun fillMissingSharpness(present: Set<Long>) {
        val ids = ArrayList<Long>()
        db.readableDatabase.rawQuery("SELECT id FROM media WHERE sharp IS NULL", null).use { c -> while (c.moveToNext()) ids += c.getLong(0) }
        val byId = repoItems.filter { it.id in present && !it.isVideo }.associateBy { it.id }
        val w = db.writableDatabase
        for (id in ids) {
            currentCoroutineContext().ensureActive()
            val m = byId[id] ?: continue
            val bmp = thumbnail(m, 512) ?: continue
            val s = try { sharpness(bmp) } finally { bmp.recycle() }
            w.update("media", ContentValues().apply { put("sharp", s) }, "id = ?", arrayOf(id.toString()))
            yield()
        }
    }

    /** Dernière liste reçue, pour retrouver une photo d'après son identifiant. */
    @Volatile private var repoItems: List<Media> = emptyList()

    private fun sharpness(src: Bitmap): Float {
        val s = minOf(1f, 512f / maxOf(src.width, src.height))
        val b = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(3), (src.height * s).toInt().coerceAtLeast(3), true) else src
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val v = app.pellicule.data.Sharpness.of(app.pellicule.data.Sharpness.gray(px), b.width, b.height)
        if (b !== src) b.recycle()
        return v
    }

    /** Position de chaque photo localisée (identifiant → latitude, longitude). */
    fun locations(): Map<Long, Pair<Double, Double>> {
        val out = HashMap<Long, Pair<Double, Double>>()
        db.readableDatabase.rawQuery("SELECT id, lat, lon FROM media WHERE lat IS NOT NULL AND lon IS NOT NULL", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = c.getDouble(1) to c.getDouble(2)
        }
        return out
    }

    /** Netteté de chaque photo mesurée (identifiant → score). */
    fun sharpnessAll(): Map<Long, Float> {
        val out = HashMap<Long, Float>()
        db.readableDatabase.rawQuery("SELECT id, sharp FROM media WHERE sharp IS NOT NULL", null).use { c -> while (c.moveToNext()) out[c.getLong(0)] = c.getFloat(1) }
        return out
    }

    private fun thumbnail(m: Media, px: Int): Bitmap? = runCatching {
        context.contentResolver.loadThumbnail(m.uri, Size(px, px), null)
    }.getOrNull()

    private fun analyze(m: Media) {
        val bmp = thumbnail(m, 640) ?: run { save(m, null, null, null, emptyList(), null, null); return }
        try {
            // Chaque étape à part : une erreur sur l'une n'empêche pas les autres (ni l'enregistrement)
            val clip = step("contenu", m) { models.imageEmbedding(bmp) }
            val ll = step("position", m) { MediaOps.latLong(context, m) }
            val city = ll?.let { p -> step("lieu", m) { geocoder().nearest(p[0], p[1]) } }
            val faces = if (m.isVideo) emptyList() else step("visages", m) {
                models.detectFaces(bmp)
                    .filter { minOf(it.w, it.h) >= 36f && it.score >= 0.90f }
                    .sortedByDescending { it.area }.take(12)
                    .map { f -> Triple(f, models.faceEmbedding(bmp, f), models.faceThumb(bmp, f)) }
            }.orEmpty()
            val sharp = if (m.isVideo) null else step("netteté", m) { sharpness(bmp) }
            val text = if (likelyText(m, clip)) readText(m) else null
            save(m, clip, ll, city, faces, sharp, text)
        } finally {
            bmp.recycle()
        }
    }

    private inline fun <T> step(name: String, m: Media, block: () -> T): T? = try {
        block()
    } catch (e: Throwable) {
        android.util.Log.w("Pellicule", "Analyse ($name) impossible pour ${m.name}", e)
        null
    }

    private fun save(m: Media, clip: FloatArray?, ll: DoubleArray?, city: app.pellicule.data.City?, faces: List<Triple<Face, FloatArray, Bitmap>>, sharp: Float?, text: String?) {
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            w.delete("faces", "media_id = ?", arrayOf(m.id.toString()))
            w.insertWithOnConflict("media", null, ContentValues().apply {
                put("id", m.id); put("modified", m.modified)
                if (clip != null) put("clip", IndexDb.toBlob(clip)) else putNull("clip")
                if (ll != null) { put("lat", ll[0]); put("lon", ll[1]) }
                if (city != null) { put("city", city.name); put("country", city.country) }
                put("faces", 1)
                if (sharp != null) put("sharp", sharp) else putNull("sharp")
                put("ocr", text?.takeIf { it.isNotBlank() }); put("ocr_done", 1)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            if (faces.isNotEmpty()) {
                val c = loadClusters()
                for ((f, vec, thumb) in faces) {
                    val idx = c.assign(vec)
                    if (idx >= clusterIds.size) {
                        val pid = w.insert("persons", null, ContentValues().apply { put("center", IndexDb.toBlob(c.center(idx))); put("count", 1) })
                        clusterIds += pid
                    } else {
                        w.update("persons", ContentValues().apply { put("center", IndexDb.toBlob(c.center(idx))); put("count", c.count(idx)) },
                            "pid = ?", arrayOf(clusterIds[idx].toString()))
                    }
                    val jpeg = ByteArrayOutputStream().also { thumb.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
                    thumb.recycle()
                    w.insert("faces", null, ContentValues().apply {
                        put("media_id", m.id); put("x", f.x); put("y", f.y); put("w", f.w); put("h", f.h)
                        put("vec", IndexDb.toBlob(vec)); put("person", clusterIds[idx]); put("thumb", jpeg)
                    })
                }
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    private fun forget(ids: List<Long>) {
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            ids.chunked(500).forEach { part ->
                val list = part.joinToString(",")
                w.execSQL("DELETE FROM media WHERE id IN ($list)")
                w.execSQL("DELETE FROM faces WHERE media_id IN ($list)")
            }
            // Compte des personnes recalculé ; celles sans visage disparaissent
            w.execSQL("UPDATE persons SET count = (SELECT COUNT(*) FROM faces WHERE faces.person = persons.pid)")
            w.execSQL("DELETE FROM persons WHERE count = 0 AND name IS NULL")
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
        clusters = null
        vectors = null
    }

    // ---------------------------------------------------------------- Lecture

    fun vectors(): Map<Long, FloatArray> {
        vectors?.let { return it }
        val out = HashMap<Long, FloatArray>()
        db.readableDatabase.rawQuery("SELECT id, clip FROM media WHERE clip IS NOT NULL", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = IndexDb.fromBlob(c.getBlob(1))
        }
        return out.also { vectors = it }
    }

    /** Lieu de chaque photo analysée : id → (ville, pays). */
    fun places(): Map<Long, Pair<String, String>> {
        val out = HashMap<Long, Pair<String, String>>()
        db.readableDatabase.rawQuery("SELECT id, city, country FROM media WHERE city IS NOT NULL", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = c.getString(1) to (c.getString(2) ?: "")
        }
        return out
    }

    /** Personnes (au moins [minFaces] visages), les plus présentes d'abord. Celles qui portent le même nom sont fusionnées. */
    fun persons(minFaces: Int = 2, includeHidden: Boolean = false): List<Person> {
        val raw = ArrayList<Person>()
        db.readableDatabase.rawQuery(
            "SELECT p.pid, p.name, p.hidden, (SELECT COUNT(DISTINCT media_id) FROM faces f WHERE f.person = p.pid) AS n, " +
                "(SELECT fid FROM faces f WHERE f.person = p.pid ORDER BY f.w * f.h DESC LIMIT 1) FROM persons p", null).use { c ->
            while (c.moveToNext()) raw += Person(c.getLong(0), c.getString(1), c.getInt(3), c.getInt(2) == 1, c.getLong(4))
        }
        val merged = raw.groupBy { it.name?.lowercase() ?: "#${it.id}" }.values.map { g ->
            val main = g.maxBy { it.count }
            main.copy(count = g.sumOf { it.count }, hidden = g.any { it.hidden })
        }
        return merged.filter { it.count >= minFaces && (includeHidden || !it.hidden) }.sortedWith(compareByDescending<Person> { it.name != null }.thenByDescending { it.count })
    }

    /** Photos où apparaît une personne (et celles qui portent le même nom). */
    fun mediaOfPerson(p: Person): Set<Long> {
        val ids = HashSet<Long>()
        val pids = if (p.name != null) {
            val list = ArrayList<Long>()
            db.readableDatabase.rawQuery("SELECT pid FROM persons WHERE name = ? COLLATE NOCASE", arrayOf(p.name)).use { c -> while (c.moveToNext()) list += c.getLong(0) }
            list
        } else listOf(p.id)
        db.readableDatabase.rawQuery("SELECT DISTINCT media_id FROM faces WHERE person IN (${pids.joinToString(",")})", null).use { c ->
            while (c.moveToNext()) ids += c.getLong(0)
        }
        return ids
    }

    fun faceThumb(fid: Long): ByteArray? = db.readableDatabase.rawQuery("SELECT thumb FROM faces WHERE fid = ?", arrayOf(fid.toString())).use { c ->
        if (c.moveToFirst()) c.getBlob(0) else null
    }

    /** Nommer une personne (le même nom qu'une autre les réunit). */
    fun rename(p: Person, name: String?) {
        db.writableDatabase.update("persons", ContentValues().apply { if (name.isNullOrBlank()) putNull("name") else put("name", name.trim()) },
            "pid = ?", arrayOf(p.id.toString()))
        _version.value++
    }

    fun setHidden(p: Person, hidden: Boolean) {
        db.writableDatabase.update("persons", ContentValues().apply { put("hidden", if (hidden) 1 else 0) }, "pid = ?", arrayOf(p.id.toString()))
        _version.value++
    }

    /** Tout effacer (désactivation de l'analyse) : la base est vidée. */
    suspend fun clear() = lock.withLock {
        val w = db.writableDatabase
        w.execSQL("DELETE FROM media"); w.execSQL("DELETE FROM faces"); w.execSQL("DELETE FROM persons")
        clusters = null; vectors = null
        _state.value = IndexState()
        _version.value++
    }

    fun indexedCount(): Int = db.readableDatabase.rawQuery("SELECT COUNT(*) FROM media", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
}

/** Seuil « contient probablement du texte » (voir Indexer.likelyText). */
private const val TEXT_LIKELY = 0.17f
