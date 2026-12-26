package app.twogether.place

import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One shared location: where a phone was at one moment. Never a live track.
 * No Android code here: unit-tested.
 */
data class Place(
    val latitude: Double,
    val longitude: Double,
    /** "Within this many metres", as the phone estimated it. */
    val accuracyMeters: Float,
    /** When it was shared, by the SENDER's clock. Encrypted and signed with the rest. */
    val sharedAtMillis: Long,
) {
    /** Always the same length, so the encrypted size says nothing about where you are. */
    fun toBytes(): ByteArray = ByteBuffer.allocate(SIZE)
        .put(VERSION)
        .putDouble(latitude)
        .putDouble(longitude)
        .putFloat(accuracyMeters)
        .putLong(sharedAtMillis)
        .array()

    /** Straight-line distance over the ground, in metres. */
    fun distanceTo(other: Place): Double {
        val lat1 = Math.toRadians(latitude)
        val lat2 = Math.toRadians(other.latitude)
        val dLat = lat2 - lat1
        val dLng = Math.toRadians(other.longitude - longitude)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLng / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    companion object {
        private const val VERSION: Byte = 1
        private const val SIZE = 1 + 8 + 8 + 4 + 8
        private const val EARTH_RADIUS_METERS = 6_371_000.0

        /** A shared location disappears from both phones after this long. */
        const val VISIBLE_FOR_MS = 24 * 60 * 60 * 1000L

        /** Reads a location, refusing anything that isn't a real place (it came from another phone). */
        fun fromBytes(bytes: ByteArray): Place {
            require(bytes.size == SIZE) { "Wrong size" }
            val buffer = ByteBuffer.wrap(bytes)
            require(buffer.get() == VERSION) { "Unknown version" }
            val place = Place(buffer.getDouble(), buffer.getDouble(), buffer.getFloat(), buffer.getLong())
            // NaN fails these too.
            require(place.latitude in -90.0..90.0 && place.longitude in -180.0..180.0) { "Not on Earth" }
            require(place.accuracyMeters >= 0f && place.accuracyMeters.isFinite()) { "Bad accuracy" }
            return place
        }

        /**
         * When a received location was really shared: the EARLIER of the signed time
         * inside it and Firebase's time. Someone with admin access to Firebase could
         * put an old location back with a fresh server time, but they can't change
         * the signed one, so it still shows (and expires) as old.
         */
        fun trustedTime(signedMillis: Long, serverMillis: Long?): Long =
            if (serverMillis == null) signedMillis else minOf(signedMillis, serverMillis)

        fun isVisible(sharedAtMillis: Long, nowMillis: Long): Boolean =
            nowMillis - sharedAtMillis < VISIBLE_FOR_MS

        /** "40 m", "850 m", "3.2 km", "120 km". */
        fun formatDistance(meters: Double): String = when {
            meters < 995 -> "${(meters / 10).roundToInt() * 10} m"
            meters < 9_950 -> String.format(Locale.ENGLISH, "%.1f km", meters / 1000)
            else -> "${(meters / 1000).roundToInt()} km"
        }

        /**
         * How far apart you are, in words. If the two "within … m" circles overlap,
         * the phones can't tell you apart, so don't invent a number.
         */
        fun describeApart(a: Place, b: Place): String {
            val meters = a.distanceTo(b)
            return if (meters <= maxOf(50f, a.accuracyMeters + b.accuracyMeters)) {
                "Right by each other"
            } else {
                "${formatDistance(meters)} apart"
            }
        }
    }
}
