package app.pellicule

import app.pellicule.ai.ClipTokenizer
import app.pellicule.ai.Face
import app.pellicule.ai.FaceClusters
import app.pellicule.ai.FaceMath
import app.pellicule.ai.FrenchQuery
import app.pellicule.ai.Search
import app.pellicule.data.City
import app.pellicule.data.Geocoder
import app.pellicule.data.MotionPhoto
import app.pellicule.data.Timeline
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
}
