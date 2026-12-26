package app.twogether.laptop

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.twogether.R
import app.twogether.ui.components.warmBackground
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

/** ⋮ → Laptop widget: scan the laptop's QR code to link it, or unlink it. */
@Composable
fun LaptopScreen(partnerName: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val linked by LaptopLink.linked(context).collectAsStateWithLifecycle()
    var scanning by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    val askCamera = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        scanning = granted
        error = if (granted) null else "Allow the camera for Twogether in your phone's settings to scan the code."
    }

    fun startScan() {
        error = null
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) scanning = true else askCamera.launch(Manifest.permission.CAMERA)
    }

    fun onScanned(text: String) {
        if (busy || !scanning) return
        val code = LaptopCode.parse(text)
        if (code == null) {
            error = "That's a different QR code. Scan the one in the laptop's Twogether window."
            return
        }
        scanning = false
        busy = true
        error = null
        scope.launch {
            try {
                LaptopLink.link(context, code)
            } catch (e: Exception) {
                error = explain(e)
            } finally {
                busy = false
            }
        }
    }

    BackHandler { if (scanning) scanning = false else onClose() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .warmBackground()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (scanning) scanning = false else onClose() }) {
                Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
            }
            Spacer(Modifier.width(4.dp))
            Text("Laptop widget", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }

        Text(
            when {
                linked -> "Your laptop is linked. It shows $partnerName's latest photo from today."
                scanning -> "Point the camera at the QR code on your laptop."
                else ->
                    "Show $partnerName's latest photo from today on your laptop too. Open the Twogether " +
                        "widget there, click it, and scan the code it shows.\n\nPhotos stay encrypted on " +
                        "the way, but anyone who can see your laptop's screen can see them. Check that " +
                        "$partnerName is happy with that."
            },
            style = MaterialTheme.typography.bodyLarge,
        )

        if (scanning) {
            QrScanner(
                onText = ::onScanned,
                modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(MaterialTheme.shapes.extraLarge),
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        when {
            linked -> OutlinedButton(
                onClick = {
                    busy = true
                    scope.launch {
                        LaptopLink.unlink(context)
                        busy = false
                    }
                },
                enabled = !busy,
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth().height(58.dp),
            ) { Text("Unlink laptop") }

            !scanning -> Button(
                onClick = ::startScan,
                enabled = !busy,
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth().height(58.dp),
            ) { Text(if (busy) "Linking…" else "Scan the code") }
        }
    }
}

private fun explain(e: Exception): String = when {
    e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ->
        "Firebase refused this. Publish the newest Firestore rules, then try again."
    e is TimeoutCancellationException ||
        e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.UNAVAILABLE ->
        "Can't reach Firebase. Check your internet connection."
    else -> "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
}
