package app.twogether.place

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.module.http.HttpRequestUtil
import kotlin.math.roundToInt

/** One person on the map. */
data class MapPin(val place: Place, val initial: String, val color: Color, val textColor: Color)

private val PIN_SIZE = 40.dp
private const val CLOSE_ZOOM = 15.0

/**
 * A map with your two pins, framed so both fit. Drawn by MapLibre with free
 * OpenStreetMap maps from openfreemap.org: no key, no account, no billing.
 *
 * The pins are normal app elements laid over the map, moved along with it. They're
 * never sent to the map server. It does see which area of the map this phone downloads.
 */
@Composable
fun PlaceMap(pins: List<MapPin>, dark: Boolean, onLoaded: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val loaded by rememberUpdatedState(onLoaded)
    val edgePx = with(density) { 56.dp.roundToPx() }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var framed by remember { mutableStateOf(false) }
    var cameraMoves by remember { mutableIntStateOf(0) } // goes up as the map moves, so the pins follow

    val view = remember {
        MapLibre.getInstance(context)
        HttpRequestUtil.setLogEnabled(false) // map addresses show the area: keep them out of the phone's log
        PlaceStore(context).markMapUsed()
        val options = MapLibreMapOptions.createFromAttributes(context)
            // Drawn inside the app's own window, so the screenshot block covers the map too.
            .textureMode(true)
            .rotateGesturesEnabled(false)
            .tiltGesturesEnabled(false)
            .compassEnabled(false)
        MapView(context, options).apply {
            onCreate(null)
            // It keeps retrying by itself, so a failure can turn into a success.
            addOnDidFailLoadingMapListener { loaded(false) }
            addOnDidFinishLoadingStyleListener { loaded(true) }
            addOnCameraIsChangingListener { cameraMoves++ }
            addOnCameraDidChangeListener { cameraMoves++ }
            getMapAsync { map = it }
        }
    }

    // MapLibre needs to be told about each step of the screen's life.
    DisposableEffect(lifecycle, view) {
        var started = false
        var resumed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> { view.onStart(); started = true }
                Lifecycle.Event.ON_RESUME -> { view.onResume(); resumed = true }
                Lifecycle.Event.ON_PAUSE -> { view.onPause(); resumed = false }
                Lifecycle.Event.ON_STOP -> { view.onStop(); started = false }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer) // also replays the events up to now
        onDispose {
            lifecycle.removeObserver(observer)
            if (resumed) view.onPause()
            if (started) view.onStop()
            view.onDestroy()
        }
    }

    Box(modifier.clipToBounds()) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        val ready = map
        if (ready != null && framed) {
            pins.forEach { pin ->
                Pin(
                    pin,
                    Modifier.offset {
                        cameraMoves // read here: only the position is redone, not the whole screen
                        val at = ready.projection.toScreenLocation(LatLng(pin.place.latitude, pin.place.longitude))
                        val half = PIN_SIZE.toPx() / 2
                        IntOffset((at.x - half).roundToInt(), (at.y - half).roundToInt())
                    },
                )
            }
        }
    }

    LaunchedEffect(map, dark) {
        map?.setStyle("https://tiles.openfreemap.org/styles/" + if (dark) "fiord" else "liberty")
    }

    // Move the camera only when a location changes, not when the theme does.
    val places = pins.map { it.place }
    LaunchedEffect(map, places) {
        val ready = map ?: return@LaunchedEffect
        view.post {
            if (!view.isDestroyed) {
                frame(ready, places, edgePx)
                framed = true
            }
        }
    }
}

/** Fit every pin on screen, but never closer than street level. */
private fun frame(map: MapLibreMap, places: List<Place>, edgePx: Int) {
    if (places.isEmpty()) return
    val first = places.first()
    val fitted: CameraPosition? = if (places.size < 2) {
        null
    } else {
        val bounds = LatLngBounds.from(
            places.maxOf { it.latitude },
            places.maxOf { it.longitude },
            places.minOf { it.latitude },
            places.minOf { it.longitude },
        )
        map.getCameraForLatLngBounds(bounds, intArrayOf(edgePx, edgePx, edgePx, edgePx))
    }
    val target = fitted?.target ?: LatLng(first.latitude, first.longitude)
    val zoom = (fitted?.zoom ?: CLOSE_ZOOM).coerceAtMost(CLOSE_ZOOM)
    map.moveCamera(CameraUpdateFactory.newLatLngZoom(target, zoom))
}

/** A round pin with an initial in it, like the dots on the mood pad. */
@Composable
private fun Pin(pin: MapPin, modifier: Modifier) {
    Box(
        modifier
            .size(PIN_SIZE)
            .shadow(4.dp, CircleShape)
            .background(pin.color, CircleShape)
            .border(3.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(pin.initial, color = pin.textColor, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}
