package com.zhengshen.citizen.core.geo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class GeoPoint(
    val lng: Double,
    val lat: Double,
)

object CoordinateConverter {
    private const val EARTH_AXIS = 6378245.0
    private const val ECCENTRICITY_SQ = 0.00669342162296594323
    private const val EARTH_RADIUS_METERS = 6371000.0

    fun isOutOfChina(lng: Double, lat: Double): Boolean {
        return lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271
    }

    fun wgs84ToGcj02(wgsLng: Double, wgsLat: Double): GeoPoint {
        if (isOutOfChina(wgsLng, wgsLat)) {
            return GeoPoint(wgsLng, wgsLat)
        }
        val (dLng, dLat) = deltaOffset(wgsLng, wgsLat)
        return GeoPoint(wgsLng + dLng, wgsLat + dLat)
    }

    fun gcj02ToWgs84(gcjLng: Double, gcjLat: Double): GeoPoint {
        if (isOutOfChina(gcjLng, gcjLat)) {
            return GeoPoint(gcjLng, gcjLat)
        }
        var wgsLng = gcjLng
        var wgsLat = gcjLat
        repeat(6) {
            val mapped = wgs84ToGcj02(wgsLng, wgsLat)
            val errLng = mapped.lng - gcjLng
            val errLat = mapped.lat - gcjLat
            wgsLng -= errLng
            wgsLat -= errLat
            if (abs(errLng) < 1e-7 && abs(errLat) < 1e-7) {
                return GeoPoint(wgsLng, wgsLat)
            }
        }
        return GeoPoint(wgsLng, wgsLat)
    }

    fun haversineMeters(lng1: Double, lat1: Double, lng2: Double, lat2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val radLat1 = Math.toRadians(lat1)
        val radLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
            cos(radLat1) * cos(radLat2) * sin(dLng / 2.0) * sin(dLng / 2.0)
        val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
        return EARTH_RADIUS_METERS * c
    }

    fun maxPairwiseDriftMeters(points: List<GeoPoint>): Double? {
        if (points.size < 2) return null
        var maxMeters = 0.0
        for (i in points.indices) {
            for (j in i + 1 until points.size) {
                val dist = haversineMeters(points[i].lng, points[i].lat, points[j].lng, points[j].lat)
                if (dist > maxMeters) maxMeters = dist
            }
        }
        return maxMeters
    }

    fun isValidWgs84(lng: Double?, lat: Double?): Boolean {
        if (lng == null || lat == null) return false
        if (lng.isNaN() || lat.isNaN()) return false
        if (lng < -180.0 || lng > 180.0 || lat < -90.0 || lat > 90.0) return false
        return !(abs(lng) < 1e-6 && abs(lat) < 1e-6)
    }

    private fun deltaOffset(lng: Double, lat: Double): Pair<Double, Double> {
        var dLat = transformLat(lng - 105.0, lat - 35.0)
        var dLng = transformLng(lng - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1.0 - ECCENTRICITY_SQ * magic * magic
        val sqrtMagic = sqrt(magic)
        dLat = (dLat * 180.0) / ((EARTH_AXIS * (1.0 - ECCENTRICITY_SQ)) / (magic * sqrtMagic) * PI)
        dLng = (dLng * 180.0) / (EARTH_AXIS / sqrtMagic * cos(radLat) * PI)
        return dLng to dLat
    }

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLng(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }
}
