package app.pellicule.data

import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.tan

/**
 * Fond de carte du monde, inclus dans l'appli (Natural Earth 1:50 m, domaine public) : terres, lacs et
 * frontières. Chaque tracé : longitudes et latitudes à la suite.
 */
class WorldMap(val land: List<FloatArray>, val lakes: List<FloatArray>, val borders: List<FloatArray>) {
    companion object {
        /** Lit « world.dat » : « PWM1 », puis 3 parties (terres, lacs, frontières) de tracés de points. */
        fun load(input: InputStream): WorldMap = DataInputStream(GZIPInputStream(input).buffered()).use { d ->
            val magic = ByteArray(4).also { d.readFully(it) }
            require(String(magic) == "PWM1") { "Fond de carte inconnu" }
            fun section(): List<FloatArray> = List(d.readInt()) { FloatArray(d.readInt() * 2) { d.readFloat() } }
            WorldMap(section(), section(), section())
        }
    }
}

/** Projection de Mercator (celle des cartes en ligne) : le monde dans un carré de 0 à 1. */
object Mercator {
    private const val MAX_LAT = 85.05112878

    fun x(lon: Double): Double = (lon + 180.0) / 360.0

    fun y(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT))
        return (1.0 - ln(tan(r) + 1.0 / kotlin.math.cos(r)) / PI) / 2.0
    }
}

/** Photos regroupées à l'écran : celles qui tombent dans la même case se rassemblent en une pastille. */
object MapClusters {
    data class Cluster(val x: Float, val y: Float, val ids: List<Long>)

    /** [points] : identifiant et position à l'écran ; [cell] : taille d'une case en pixels. */
    fun cluster(points: List<Triple<Long, Float, Float>>, cell: Float): List<Cluster> =
        points.groupBy { (_, x, y) -> (x / cell).toInt() to (y / cell).toInt() }.values.map { g ->
            Cluster(g.map { it.second }.average().toFloat(), g.map { it.third }.average().toFloat(), g.map { it.first })
        }.sortedByDescending { it.ids.size }
}
