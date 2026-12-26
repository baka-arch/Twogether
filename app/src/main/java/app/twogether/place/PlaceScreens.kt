package app.twogether.place

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.twogether.R
import app.twogether.mood.ago
import app.twogether.mood.initialOf
import app.twogether.mood.rememberNow
import app.twogether.ui.components.warmBackground
import app.twogether.ui.theme.isDark

private fun partnerLine(state: PlaceUiState, partnerName: String, now: Long): String {
    val place = state.partnerAt(now)
    return when {
        place != null -> "$partnerName · ${ago(place.sharedAtMillis, now)} · within ${Place.formatDistance(place.accuracyMeters.toDouble().coerceAtLeast(10.0))}"
        state.partner == PartnerPlace.Unreadable -> "$partnerName · couldn't be verified"
        else -> "$partnerName · not sharing"
    }
}

private fun myLine(state: PlaceUiState, now: Long): String =
    state.mineAt(now)?.let { "You · shared ${ago(it.sharedAtMillis, now)}" } ?: "You · not sharing"

/** Home: a line about where you both are. No map here, so nothing is downloaded until you open it. */
@Composable
fun PlaceCard(state: PlaceUiState, partnerName: String, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val now = rememberNow()
    val mine = state.mineAt(now)
    val theirs = state.partnerAt(now)
    Surface(
        onClick = onOpen,
        shape = MaterialTheme.shapes.large,
        color = colors.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(R.drawable.ic_place), null,
                Modifier.size(28.dp), tint = colors.onSecondaryContainer,
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    if (mine != null && theirs != null) Place.describeApart(mine, theirs) else "Where you are",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSecondaryContainer,
                )
                Text(
                    if (mine == null && theirs == null && state.partner != PartnerPlace.Unreadable) {
                        "Share your location with $partnerName"
                    } else {
                        partnerLine(state, partnerName, now)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSecondaryContainer,
                )
            }
        }
    }
}

/** The map with both of you on it, and the button to share where you are now. */
@Composable
fun PlaceScreen(
    state: PlaceUiState,
    myName: String?,
    partnerName: String,
    onShare: () -> Unit,
    onPermissionDenied: () -> Unit,
    onStop: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val now = rememberNow()
    val mine = state.mineAt(now)
    val theirs = state.partnerAt(now)
    BackHandler(onBack = onClose)

    // Android lets you answer "Precise" or "Approximate"; either is fine.
    val askLocation = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { answers -> if (answers.values.any { it }) onShare() else onPermissionDenied() }

    Column(
        Modifier
            .fillMaxSize()
            .warmBackground()
            .safeDrawingPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
            }
            Spacer(Modifier.width(4.dp))
            Column {
                Text(
                    if (mine != null && theirs != null) Place.describeApart(mine, theirs) else "Where you are",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    partnerLine(state, partnerName, now),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    myLine(state, now),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = colors.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().weight(1f).clip(MaterialTheme.shapes.extraLarge),
        ) {
            val pins = remember(mine, theirs, myName, partnerName, colors) {
                listOfNotNull(
                    // Yours last, so it's drawn on top.
                    theirs?.let { MapPin(it, initialOf(partnerName), colors.secondary, colors.onSecondary) },
                    mine?.let { MapPin(it, initialOf(myName), colors.primary, colors.onPrimary) },
                )
            }
            if (pins.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "When one of you shares a location, it'll be on a map here ♥\uFE0E",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                var mapFailed by remember { mutableStateOf(false) }
                Box(Modifier.fillMaxSize()) {
                    PlaceMap(pins, colors.isDark, onLoaded = { mapFailed = !it }, Modifier.fillMaxSize())
                    if (mapFailed) {
                        Surface(
                            color = colors.surface,
                            shape = CircleShape,
                            modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
                        ) {
                            Text(
                                "Couldn't load the map. Check your internet connection.",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
        if (mine != null || theirs != null) {
            Text(
                "Map: OpenFreeMap © OpenMapTiles · Data from OpenStreetMap",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }

        state.error?.let {
            Text(
                it,
                color = colors.error,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (theirs != null || mine != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (theirs != null) {
                    OutlinedButton(
                        onClick = {
                            // Hands their location to the maps app you choose.
                            val at = "${theirs.latitude},${theirs.longitude}"
                            val open = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$at?q=$at"))
                            try {
                                context.startActivity(Intent.createChooser(open, null))
                            } catch (_: ActivityNotFoundException) {
                                // No maps app on this phone: the map above still works.
                            }
                        },
                        shape = CircleShape,
                        modifier = Modifier.weight(1f),
                    ) { Text("Open in Maps") }
                }
                if (mine != null) {
                    TextButton(
                        onClick = onStop,
                        enabled = !state.busy,
                        modifier = Modifier.weight(1f),
                    ) { Text(if (state.stopping) "Stopping…" else "Stop sharing") }
                }
            }
        }

        Button(
            onClick = {
                if (LocationFinder.hasPermission(context)) {
                    onShare()
                } else {
                    askLocation.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                }
            },
            enabled = !state.busy,
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) {
            if (state.sharing) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = colors.onPrimary)
                Spacer(Modifier.width(10.dp))
                Text("Finding you…", style = MaterialTheme.typography.titleMedium)
            } else {
                Icon(painterResource(R.drawable.ic_place), null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (mine == null) "Share where I am now" else "Update where I am",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        Text(
            "🔒 End-to-end encrypted. Sent once, only when you tap, and gone after 24 hours.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
