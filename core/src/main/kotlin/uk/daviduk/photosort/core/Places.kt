package uk.daviduk.photosort.core

import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** Distance between two points on Earth, in kilometres. */
fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).let { it * it } +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).let { it * it }
    return 2 * 6371.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
}

data class Place(val name: String, val country: String, val distanceKm: Double)

/** Names a location from an offline list (GeoNames, CC BY 4.0). */
class Places private constructor(
    private val names: Array<String>,
    private val countries: Array<String>,
    private val lats: FloatArray,
    private val lons: FloatArray,
) {
    private val cells = HashMap<Int, MutableList<Int>>()

    init {
        for (i in names.indices) cells.getOrPut(cell(lats[i].toDouble(), lons[i].toDouble())) { ArrayList(4) } += i
    }

    /** The nearest listed place within [maxKm], or null (for example, at sea). */
    fun nearest(lat: Double, lon: Double, maxKm: Double = 30.0): Place? {
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return null
        var best = -1
        var bestKm = maxKm
        // One degree of longitude shrinks towards the poles, so look at more cells there.
        val reach = (maxKm / (111.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.02))).toInt().coerceAtMost(20) + 1
        for (dy in -1..1) for (dx in -reach..reach) {
            var x = lon + dx
            if (x < -180) x += 360.0
            if (x >= 180) x -= 360.0
            cells[cell(lat + dy, x)]?.forEach { i ->
                val km = distanceKm(lat, lon, lats[i].toDouble(), lons[i].toDouble())
                if (km <= bestKm) { bestKm = km; best = i }
            }
        }
        return if (best < 0) null else Place(names[best], countries[best], bestKm)
    }

    companion object {
        private fun cell(lat: Double, lon: Double) = floor(lat).toInt() * 1000 + floor(lon).toInt()

        /** Reads gzip text lines: name, latitude, longitude, country code, separated by tabs. */
        fun load(input: InputStream): Places {
            val names = ArrayList<String>(); val countries = ArrayList<String>()
            val lats = ArrayList<Float>(); val lons = ArrayList<Float>()
            GZIPInputStream(input).bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.startsWith("#")) continue
                    val f = line.split('\t')
                    if (f.size < 4) continue
                    names += f[0]; lats += f[1].toFloat(); lons += f[2].toFloat(); countries += f[3].intern()
                }
            }
            return Places(names.toTypedArray(), countries.toTypedArray(), lats.toFloatArray(), lons.toFloatArray())
        }
    }
}
