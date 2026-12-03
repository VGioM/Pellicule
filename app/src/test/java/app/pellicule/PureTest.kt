package app.pellicule

import app.pellicule.ai.ClipTokenizer
import app.pellicule.ai.Face
import app.pellicule.ai.FaceClusters
import app.pellicule.ai.FaceMath
import app.pellicule.ai.FrenchQuery
import app.pellicule.ai.Search
import app.pellicule.data.City
import app.pellicule.data.Cleaner
import app.pellicule.data.Media
import app.pellicule.data.Sharpness
import app.pellicule.data.straightenScale
import app.pellicule.data.Geocoder
import app.pellicule.data.MotionPhoto
import app.pellicule.data.Timeline
import app.pellicule.data.Ocr
import app.pellicule.data.MapClusters
import app.pellicule.data.Mercator
import app.pellicule.data.WorldMap
import app.pellicule.data.UserAlbums
import app.pellicule.vault.VaultCorruptException
import app.pellicule.vault.VaultCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class PureTest {

    // ---------------------------------------------------------------- CLIP

    private val tokenizer by lazy { ClipTokenizer.fromJson(File("src/main/assets/models/clip_tokenizer.json").readText()) }

    @Test fun tokenizerMatchesClip() {
        val ids = tokenizer.encode("a photo of a dog")
        assertEquals(listOf(49406L, 320L, 1125L, 539L, 320L, 1929L, 49407L), ids.take(7))
        assertEquals(77, ids.size)
        assertTrue(ids.drop(7).all { it == 0L })
        // Majuscules et espaces multiples ne changent rien
        assertArrayEquals(ids, tokenizer.encode("  A   Photo of a DOG "))
    }

    @Test fun tokenizerHandlesLongAndUnicodeText() {
        val ids = tokenizer.encode("word ".repeat(200))
        assertEquals(77, ids.size)
        assertEquals(ClipTokenizer.END.toLong(), ids[76])
        val accents = tokenizer.encode("crème brûlée à côté")
        assertEquals(ClipTokenizer.START.toLong(), accents[0])
        assertTrue(accents.count { it != 0L } > 4)
    }

    @Test fun frenchQueries() {
        assertEquals("a photo of dog on beach", FrenchQuery.toEnglish("chien sur la plage"))
        assertEquals("a photo of red car", FrenchQuery.toEnglish("voiture rouge"))
        assertEquals("a photo of sunset", FrenchQuery.toEnglish("coucher de soleil"))
        assertEquals("a photo of castle", FrenchQuery.toEnglish("châteaux"))
        assertEquals("a photo of horses", FrenchQuery.toEnglish("des chevaux"))
        assertEquals("a photo of small dog", FrenchQuery.toEnglish("petit chien"))
        assertEquals("a photo of forest", FrenchQuery.toEnglish("foret"))
        assertEquals("a photo of fireworks", FrenchQuery.toEnglish("feu d'artifice"))
        assertEquals("a photo of eiffel", FrenchQuery.toEnglish("eiffel"))
        assertEquals("a photo of man in suit", FrenchQuery.toEnglish("homme en costume"))
        assertEquals("a photo of forest", FrenchQuery.toEnglish("forêt"))
        assertEquals("a photo of singer on stage", FrenchQuery.toEnglish("chanteuse sur scène"))
    }

    @Test fun searchSelection() {
        // Sujet courant : tout ce qui dépasse le seuil, de la plus sûre à la moins sûre
        assertEquals(listOf(3L, 1L, 2L), Search.select(mapOf(1L to 0.24f, 2L to 0.205f, 3L to 0.27f, 4L to 0.15f), Search.MIN_SCORE))
        // Sujet rare (aucune photo à 0,20) : les plus proches de la meilleure, pas en dessous de 0,175
        assertEquals(listOf(1L, 2L), Search.select(mapOf(1L to 0.195f, 2L to 0.18f, 3L to 0.17f, 4L to 0.10f), Search.MIN_SCORE))
        // Sujet absent : rien
        assertEquals(emptyList<Long>(), Search.select(mapOf(1L to 0.17f, 2L to 0.12f), Search.MIN_SCORE))
        assertEquals(emptyList<Long>(), Search.select(emptyMap(), Search.MIN_SCORE))
    }

    // ---------------------------------------------------------------- Visages

    @Test fun similarityRecoversTransform() {
        val id = FaceMath.similarity(FaceMath.REFERENCE, FaceMath.REFERENCE)
        assertEquals(1f, id[0], 1e-4f); assertEquals(0f, id[1], 1e-4f); assertEquals(0f, id[2], 1e-3f); assertEquals(0f, id[3], 1e-3f)
        // Points de référence tournés de 20°, agrandis ×3 et déplacés : on doit retrouver l'inverse
        val angle = Math.toRadians(20.0); val s = 3.0
        val src = FloatArray(10)
        for (i in 0 until 5) {
            val x = FaceMath.REFERENCE[2 * i].toDouble(); val y = FaceMath.REFERENCE[2 * i + 1].toDouble()
            src[2 * i] = (s * (x * cos(angle) - y * sin(angle)) + 200).toFloat()
            src[2 * i + 1] = (s * (x * sin(angle) + y * cos(angle)) + 50).toFloat()
        }
        val (a, b, tx, ty) = FaceMath.similarity(src).toList()
        for (i in 0 until 5) {
            val x = src[2 * i]; val y = src[2 * i + 1]
            assertEquals(FaceMath.REFERENCE[2 * i], a * x - b * y + tx, 0.05f)
            assertEquals(FaceMath.REFERENCE[2 * i + 1], b * x + a * y + ty, 0.05f)
        }
    }

    @Test fun yunetDecodeAndNms() {
        val sizes = listOf(6400, 1600, 400)
        val cls = sizes.map { FloatArray(it) }; val obj = sizes.map { FloatArray(it) }
        val bbox = sizes.map { FloatArray(it * 4) }; val kps = sizes.map { FloatArray(it * 10) }
        // Un visage dans la cellule (ligne 10, colonne 20) du pas 16, et un doublon juste à côté, moins sûr
        val cols = 640 / 16
        fun put(r: Int, c: Int, score: Float) {
            val i = r * cols + c
            cls[1][i] = score; obj[1][i] = score
            bbox[1][i * 4] = 0.5f; bbox[1][i * 4 + 1] = 0.5f; bbox[1][i * 4 + 2] = kotlin.math.ln(6f); bbox[1][i * 4 + 3] = kotlin.math.ln(8f)
        }
        put(10, 20, 0.95f); put(10, 21, 0.9f)
        val faces = FaceMath.decodeYuNet(cls, obj, bbox, kps)
        assertEquals(1, faces.size)
        val f = faces.single()
        assertEquals(0.95f, f.score, 1e-4f)
        assertEquals((20.5f * 16) - 48f, f.x, 1e-3f) // cx = (20 + 0,5) × 16, largeur 6 × 16
        assertEquals(96f, f.w, 1e-3f)
        assertEquals(20f * 16, f.landmarks[0], 1e-3f)
    }

    @Test fun iouAndClusters() {
        val a = Face(0f, 0f, 10f, 10f, 1f, FloatArray(10)); val b = Face(5f, 0f, 10f, 10f, 1f, FloatArray(10))
        assertEquals(50f / 150f, FaceMath.iou(a, b), 1e-4f)
        val c = FaceClusters(threshold = 0.5f)
        val p1 = FloatArray(128) { if (it == 0) 1f else 0f }
        val p1b = FloatArray(128) { if (it == 0) 0.95f else if (it == 1) 0.2f else 0f }
        val p2 = FloatArray(128) { if (it == 5) 1f else 0f }
        assertEquals(0, c.assign(p1)); assertEquals(0, c.assign(p1b)); assertEquals(1, c.assign(p2))
        assertEquals(2, c.count(0)); assertEquals(2, c.size)
    }

    // ---------------------------------------------------------------- Lieux

    @Test fun geocoder() {
        val g = Geocoder(listOf(
            City("Lyon", "FR", 45.7578, 4.8320, 522_000), City("Villeurbanne", "FR", 45.7667, 4.8803, 150_000),
            City("Paris", "FR", 48.8566, 2.3522, 2_100_000), City("Genève", "CH", 46.2044, 6.1432, 200_000),
        ))
        assertEquals("Lyon", g.nearest(45.76, 4.84)?.name)
        assertEquals("Paris", g.nearest(48.85, 2.36)?.name)
        assertEquals("Genève", g.nearest(46.21, 6.15)?.name)
        assertNull(g.nearest(0.0, 0.0))
        assertEquals("Suisse", Geocoder.countryName("CH"))
    }

    @Test fun realCitiesFile() {
        val g = Geocoder.load(File("src/main/assets/cities.dat").inputStream())
        assertEquals("Lyon", g.nearest(45.7640, 4.8357)?.name)
        assertEquals("FR", g.nearest(48.8584, 2.2945)?.country)
        assertEquals("JP", g.nearest(35.6762, 139.6503)?.country)
    }

    // ---------------------------------------------------------------- Photos animées

    @Test fun motionPhotoOffsets() {
        val legacy = "<x:xmpmeta GCamera:MicroVideo=\"1\" GCamera:MicroVideoOffset=\"3000\"/>".toByteArray()
        assertEquals(7000L, MotionPhoto.videoOffset(legacy, 10_000))
        val modern = ("<Camera:MotionPhoto>1</Camera:MotionPhoto><rdf:li><Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\"/>" +
            "</rdf:li><rdf:li><Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\" Item:Length=\"2500\"/></rdf:li>").toByteArray()
        assertEquals(7500L, MotionPhoto.videoOffset(modern, 10_000))
        assertNull(MotionPhoto.videoOffset("JFIF simple".toByteArray(), 10_000))
        assertNull(MotionPhoto.videoOffset(legacy, 2000)) // vidéo plus grande que le fichier : incohérent
    }

    // ---------------------------------------------------------------- Chronologie

    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = Calendar.getInstance().apply { set(y, m - 1, d, h, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    @Test fun timelineGroups() {
        val now = at(2026, 12, 3, 15)
        val items = listOf(at(2026, 12, 3, 10), at(2026, 12, 3, 9), at(2026, 12, 2), at(2026, 11, 29), at(2026, 6, 14), at(2025, 12, 3))
        val days = Timeline.group(items, { it }, byMonth = false, now = now)
        assertEquals(listOf("Aujourd'hui", "Hier", "Dimanche"), days.take(3).map { it.title })
        assertEquals(2, days[0].items.size)
        assertEquals("Dim. 14 juin", days[3].title)
        assertEquals("3 déc. 2025", days[4].title)
        val months = Timeline.group(items, { it }, byMonth = true, now = now)
        assertEquals(listOf("Décembre", "Novembre", "Juin", "Décembre 2025"), months.map { it.title })
        val mem = Timeline.memories(items + at(2024, 12, 4) + at(2023, 3, 1), { it }, now = now)
        assertEquals(setOf(1, 2), mem.keys)
    }

    // ---------------------------------------------------------------- Dossier verrouillé

    @Test fun vaultCryptoRoundTripAndTamper() {
        val key = VaultCrypto.newKey()
        for (size in listOf(0, 1, VaultCrypto.CHUNK, VaultCrypto.CHUNK + 1, 250_000)) {
            val data = Random.nextBytes(size)
            assertArrayEquals(data, VaultCrypto.decryptBytes(VaultCrypto.encryptBytes(data, key), key))
        }
        val enc = VaultCrypto.encryptBytes(Random.nextBytes(100_000), key)
        try { VaultCrypto.decrypt(enc.copyOf(enc.size - 3).inputStream(), ByteArrayOutputStream(), key); fail() } catch (e: VaultCorruptException) { }
        assertNotNull(enc)
    }

    // ---------------------------------------------------------------- Nettoyer

    /**
     * Une photo pour les tests : créée sans son constructeur, qui exige une vraie Uri d'Android
     * (absente ici) ; l'Uri n'est jamais lue par ce qu'on teste.
     */
    private fun media(id: Long, date: Long, size: Long = 1000, w: Int = 100, h: Int = 100, video: Boolean = false, fav: Boolean = false, path: String = "DCIM/Camera/"): Media {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe
        val m = unsafe.allocateInstance(Media::class.java) as Media
        fun set(name: String, v: Any?) = Media::class.java.getDeclaredField(name).apply { isAccessible = true }.set(m, v)
        set("id", id); set("name", "p$id.jpg"); set("mime", if (video) "video/mp4" else "image/jpeg"); set("isVideo", video)
        set("date", date); set("modified", date); set("size", size); set("width", w); set("height", h); set("duration", 0L)
        set("bucketId", 1L); set("bucket", "Camera"); set("relativePath", path); set("path", "/x"); set("favorite", fav); set("expires", 0L)
        return m
    }

    private fun vec(vararg v: Float) = FaceMath.normalize(v)

    @Test fun similarPhotosAreGroupedAndBestIsKept() {
        val t = 1_700_000_000_000L
        val items = listOf(
            media(1, t, w = 4000, h = 3000), media(2, t + 1000, w = 4000, h = 3000), media(3, t + 2000, w = 2000, h = 1500),
            media(4, t + 5000), // autre sujet, même moment
            media(5, t + 2 * Cleaner.WINDOW_MS, w = 4000, h = 3000), // même image mais bien plus tard : pas une rafale
        )
        val same = vec(1f, 0.1f, 0f); val close = vec(1f, 0.12f, 0.02f); val other = vec(0f, 1f, 0f)
        val vectors = mapOf(1L to same, 2L to close, 3L to same, 4L to other, 5L to same)
        val sharp = mapOf(1L to 200f, 2L to 900f, 3L to 1500f)
        val groups = Cleaner.similar(items, vectors, sharp)
        assertEquals(1, groups.size)
        // La plus nette est gardée (la 3, même si elle est plus petite : la netteté passe avant)
        assertEquals(3L, groups[0].keep.id)
        assertEquals(listOf(1L, 2L), groups[0].others.map { it.id })
        // Une favorite est toujours gardée
        val fav = Cleaner.similar(listOf(media(1, t, w = 4000, h = 3000, fav = true)) + items.drop(1), vectors, sharp)
        assertEquals(1L, fav[0].keep.id)
    }

    @Test fun exactCopiesAndOtherSuggestions() {
        val t = 1_700_000_000_000L
        val items = listOf(media(1, t, size = 5000), media(2, t + 10, size = 5000), media(3, t + 20, size = 5000), media(4, t, size = 7000))
        val sig = mapOf(1L to "a", 2L to "a", 3L to "b", 4L to "a")
        val g = Cleaner.exact(items) { sig[it.id] }
        assertEquals(1, g.size); assertEquals(1L, g[0].keep.id); assertEquals(listOf(2L), g[0].others.map { it.id })

        val sharp = mapOf(1L to 5f, 2L to 25f, 3L to 400f)
        assertEquals(listOf(1L, 2L), Cleaner.blurry(items, sharp).map { it.id })
        assertEquals(emptyList<Long>(), Cleaner.blurry(listOf(media(1, t, fav = true)), sharp).map { it.id })
        // Capture d'écran unie : pas une photo floue
        assertEquals(emptyList<Long>(), Cleaner.blurry(listOf(media(1, t, path = "Pictures/Screenshots/")), sharp).map { it.id })

        val now = t + 40 * 86_400_000L
        val shots = listOf(media(10, t, path = "Pictures/Screenshots/"), media(11, now - 86_400_000L, path = "Pictures/Screenshots/"), media(12, t))
        assertEquals(listOf(10L), Cleaner.oldScreenshots(shots, now).map { it.id })
        val vids = listOf(media(20, t, size = 300L shl 20, video = true), media(21, t, size = 10L shl 20, video = true), media(22, t, size = 150L shl 20, video = true))
        assertEquals(listOf(20L, 22L), Cleaner.bigVideos(vids).map { it.id })
    }

    @Test fun sharpnessSeparatesSharpFromFlat() {
        val w = 64; val h = 64
        val checker = FloatArray(w * h) { i -> if (((i % w) / 4 + (i / w) / 4) % 2 == 0) 0f else 255f }
        val flat = FloatArray(w * h) { 128f }
        val gradient = FloatArray(w * h) { i -> (i % w) * 4f }
        assertTrue(Sharpness.of(checker, w, h) > 1000f)
        assertEquals(0f, Sharpness.of(flat, w, h), 1e-3f)
        assertTrue(Sharpness.of(gradient, w, h) < Sharpness.BLURRY)
        assertEquals(255f * 0.299f, Sharpness.gray(intArrayOf(0xFFFF0000.toInt()))[0], 0.01f)
    }

    @Test fun straightenFillsTheFrame() {
        assertEquals(1f, straightenScale(4000, 3000, 0f), 0f)
        // 4:3 tourné de 10° : agrandi de max((w cos + h sin) / w, (w sin + h cos) / h)
        val r = Math.toRadians(10.0)
        val expected = maxOf((4000 * Math.cos(r) + 3000 * Math.sin(r)) / 4000, (4000 * Math.sin(r) + 3000 * Math.cos(r)) / 3000).toFloat()
        assertEquals(expected, straightenScale(4000, 3000, 10f), 1e-5f)
        assertEquals(straightenScale(4000, 3000, 10f), straightenScale(4000, 3000, -10f), 1e-6f)
        // Les 4 coins du cadre, ramenés dans la photo, restent à l'intérieur
        val w = 4000.0; val h = 3000.0; val a = Math.toRadians(-10.0); val s = straightenScale(4000, 3000, 10f).toDouble()
        for ((x, y) in listOf(-w / 2 to -h / 2, w / 2 to -h / 2, -w / 2 to h / 2, w / 2 to h / 2)) {
            val ix = (x * Math.cos(a) - y * Math.sin(a)) / s; val iy = (x * Math.sin(a) + y * Math.cos(a)) / s
            assertTrue(kotlin.math.abs(ix) <= w / 2 + 0.5 && kotlin.math.abs(iy) <= h / 2 + 0.5)
        }
    }

    @Test fun userAlbumsPersistAndDeduplicate() {
        val f = File.createTempFile("albums", ".json").apply { delete() }
        val a = UserAlbums(f)
        val id = a.create("  Vacances  ", listOf(3L, 1L, 3L))
        assertEquals("Vacances", a.get(id)!!.name)
        assertEquals(listOf(3L, 1L), a.get(id)!!.items)
        assertEquals(1, a.add(id, listOf(1L, 7L)))        // 1 déjà dedans
        assertEquals(listOf(3L, 1L, 7L), a.get(id)!!.items)
        a.remove(id, listOf(3L))
        a.rename(id, "Été 2026")
        a.rename(id, "   ")                                  // nom vide : ignoré
        val other = a.create("Famille")
        // Relu depuis le disque : tout est là
        val again = UserAlbums(f)
        assertEquals(listOf("Été 2026", "Famille"), again.all.value.map { it.name })
        assertEquals(listOf(1L, 7L), again.get(id)!!.items)
        again.delete(other)
        assertEquals(1, UserAlbums(f).all.value.size)
        // Fichier abîmé : aucun album plutôt qu'un plantage
        f.writeText("{pas du json")
        assertEquals(0, UserAlbums(f).all.value.size)
        f.delete()
    }

    @Test fun worldMapAndProjection() {
        val w = WorldMap.load(File("src/main/assets/world.dat").inputStream())
        assertTrue(w.land.size > 1000 && w.lakes.isNotEmpty() && w.borders.isNotEmpty())
        // Toutes les coordonnées sont des longitudes et latitudes valides
        assertTrue(w.land.all { r -> r.size % 2 == 0 && (r.indices step 2).all { r[it] in -180f..180f && r[it + 1] in -90f..90f } })
        assertEquals(0.5, Mercator.x(0.0), 1e-9); assertEquals(0.5, Mercator.y(0.0), 1e-9)
        assertEquals(0.0, Mercator.x(-180.0), 1e-9); assertEquals(1.0, Mercator.x(180.0), 1e-9)
        assertTrue(Mercator.y(48.85) < 0.5 && Mercator.y(-33.9) > 0.5)   // Paris au nord, Le Cap au sud
        assertEquals(0.0, Mercator.y(89.0), 1e-6)                          // plafonné près des pôles
        val c = MapClusters.cluster(listOf(Triple(1L, 10f, 10f), Triple(2L, 20f, 30f), Triple(3L, 200f, 10f)), cell = 64f)
        assertEquals(listOf(listOf(1L, 2L), listOf(3L)), c.map { it.ids })
        assertEquals(15f, c[0].x, 1e-4f)
    }

    @Test fun ocrBoxesAndDecoding() {
        // Carte 40 × 20 : deux mots sur une ligne, un bruit isolé
        val w = 40; val h = 20
        val p = FloatArray(w * h)
        for (y in 8..11) { for (x in 2..12) p[y * w + x] = 0.9f; for (x in 20..35) p[y * w + x] = 0.8f }
        p[2 * w + 38] = 0.95f
        val b = Ocr.boxes(p, w, h, sx = 2f, sy = 2f, imgW = 80, imgH = 40)
        assertEquals(2, b.size)
        assertTrue(b[0].left < b[1].left)                 // ordre de lecture
        assertTrue(b[0].left < 4f && b[0].right > 26f)     // élargie et ramenée à l'image (×2)
        assertTrue(b.all { it.left >= 0f && it.right <= 80f && it.bottom <= 40f })
        // CTC : « c a a _ f é » → « café » ; la dernière classe = espace
        val dict = listOf("a", "c", "f", "é")
        val classes = dict.size + 2
        val seq = intArrayOf(2, 1, 1, 0, 3, 4, 5, 3)
        val probs = FloatArray(seq.size * classes).also { a -> seq.forEachIndexed { t, c -> a[t * classes + c] = 0.9f } }
        val (text, conf) = Ocr.decode(probs, seq.size, classes, dict)
        assertEquals("café f", text)
        assertEquals(0.9f, conf, 1e-5f)
    }

    @org.junit.Test fun changelogSinceInstalled() {
        val json = org.json.JSONArray("""[
            {"tag_name":"v2.0.7","body":"- Moins de place"},
            {"tag_name":"v2.1.0-beta","body":"essai","prerelease":true},
            {"tag_name":"v2.0.6","body":"- Progression"},
            {"tag_name":"v2.0.10","body":""},
            {"tag_name":"v2.0.5","body":"- Texte"},
            {"tag_name":"v2.0.8","body":"brouillon","draft":true}]""")
        org.junit.Assert.assertEquals("Version 2.0.10\n\nVersion 2.0.7\n- Moins de place\n\nVersion 2.0.6\n- Progression",
            app.pellicule.update.Updater.changelog(json, "2.0.5"))
        org.junit.Assert.assertEquals("", app.pellicule.update.Updater.changelog(json, "2.0.10"))
    }

    @org.junit.Test fun lanShareHelpers() {
        val L = app.pellicule.data.LanHttp
        val req = L.readRequest("GET /thumb/12?x=a%20b HTTP/1.1\r\nHost: t\r\nCookie: a=1; pk=abc\r\n\r\n".byteInputStream())!!
        org.junit.Assert.assertEquals("GET", req.method); org.junit.Assert.assertEquals("/thumb/12", req.path)
        org.junit.Assert.assertEquals("a b", req.query["x"]); org.junit.Assert.assertEquals("abc", req.cookie("pk"))
        org.junit.Assert.assertNull(L.readRequest("".byteInputStream()))
        org.junit.Assert.assertEquals("a_b_.jpg", L.safeName("a/b:.jpg"))
        org.junit.Assert.assertEquals("fichier", L.safeName("../"))
        org.junit.Assert.assertEquals(listOf("A/p.jpg", "A/P (2).jpg", "B/p.jpg", "A/p (3).jpg"), L.uniqueNames(listOf("A/p.jpg", "A/P.jpg", "B/p.jpg", "A/p.jpg")))
        org.junit.Assert.assertEquals("image/jpeg", L.mimeOf("IMG.JPG")); org.junit.Assert.assertNull(L.mimeOf("virus.exe"))
        var t = 0L
        val a = app.pellicule.data.LanHttp.Attempts { t }
        repeat(5) { a.failed("ip") }
        org.junit.Assert.assertTrue(a.blocked("ip"))
        t = 61_000; org.junit.Assert.assertFalse(a.blocked("ip"))
    }
}
