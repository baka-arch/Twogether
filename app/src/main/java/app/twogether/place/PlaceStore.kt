package app.twogether.place

import android.content.Context
import android.util.Base64
import org.maplibre.android.MapLibre
import org.maplibre.android.offline.OfflineManager

/**
 * YOUR last shared location, kept on this phone so the map can show both dots.
 * (The copy in Firebase is encrypted to your partner's key, so this phone can't
 * read it back.) Wiped when you stop sharing, unpair or sign out.
 */
class PlaceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(pairId: String): Place? = runCatching {
        Place.fromBytes(Base64.decode(prefs.getString(pairId, null) ?: return null, Base64.NO_WRAP))
    }.getOrNull()

    fun save(pairId: String, place: Place) {
        prefs.edit().putString(pairId, Base64.encodeToString(place.toBytes(), Base64.NO_WRAP)).apply()
    }

    fun clear(pairId: String) {
        prefs.edit().remove(pairId).apply()
    }

    /** The map keeps downloaded tiles on this phone: remember that there's something to wipe. */
    fun markMapUsed() {
        prefs.edit().putBoolean(MAP_USED, true).apply()
    }

    companion object {
        private const val PREFS = "twogether_place"
        private const val MAP_USED = "map_used"

        /** Forget my location AND the saved map tiles, which show the area you both looked at. */
        fun clearAll(context: Context) {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // Only if a map was ever opened: otherwise don't load the map library for nothing.
            if (prefs.getBoolean(MAP_USED, false)) {
                MapLibre.getInstance(app)
                OfflineManager.getInstance(app).clearAmbientCache(null)
            }
            prefs.edit().clear().apply()
        }
    }
}
