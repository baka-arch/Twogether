package app.twogether.place

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.twogether.crypto.DeviceKeys
import app.twogether.pair.PairSession
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlaceUiState(
    /** The location I'm sharing (from this phone), or null. */
    val mine: Place? = null,
    val partner: PartnerPlace = PartnerPlace.None,
    /** Finding this phone, then sending. */
    val sharing: Boolean = false,
    val stopping: Boolean = false,
    /** Goes up by one after each successful share (floats hearts). */
    val sharedCount: Int = 0,
    val error: String? = null,
) {
    val busy: Boolean get() = sharing || stopping

    /** Older than a day = not shown any more, on either phone. */
    fun mineAt(now: Long): Place? = mine?.takeIf { Place.isVisible(it.sharedAtMillis, now) }

    fun partnerAt(now: Long): Place? =
        (partner as? PartnerPlace.Shared)?.place?.takeIf { Place.isVisible(it.sharedAtMillis, now) }
}

/** Separate from photos and moods on purpose: locations can't break either. */
class PlaceViewModel(
    private val app: Application,
    private val session: PairSession,
) : AndroidViewModel(app) {

    private val store = PlaceStore(app)
    private val repository = viewModelScope.async {
        PlaceRepository(FirebaseFirestore.getInstance(), DeviceKeys.load(app).crypto, session)
    }

    private val _state = MutableStateFlow(PlaceUiState(mine = store.get(session.pairId)))
    val state: StateFlow<PlaceUiState> = _state.asStateFlow()

    private var listenJob: Job? = null

    fun startSync() {
        if (listenJob?.isActive == true) return
        listenJob = viewModelScope.launch {
            val repo = runCatching { repository.await() }.getOrNull() ?: return@launch
            launch { removeLeftover(repo) }
            repo.observePartner()
                .retryWhen { cause, attempt ->
                    if (cause is CancellationException) return@retryWhen false
                    delay(minOf(60_000L, 2_000L shl attempt.toInt().coerceAtMost(5)))
                    true
                }
                .collect { partner -> _state.update { it.copy(partner = partner) } }
        }
    }

    fun stopSync() {
        listenJob?.cancel()
        listenJob = null
    }

    /**
     * If this phone isn't showing a location as shared, Firebase shouldn't hold one:
     * it's over a day old, or this phone forgot it (you signed out and back in).
     */
    private suspend fun removeLeftover(repo: PlaceRepository) {
        val old = _state.value.mine
        if (_state.value.busy) return
        if (old != null && Place.isVisible(old.sharedAtMillis, System.currentTimeMillis())) return
        try {
            repo.stopSharing()
        } catch (e: FirebaseFirestoreException) {
            return // tried again next time the app opens
        }
        // Unless I shared a new one meanwhile.
        if (_state.value.mine == old) {
            store.clear(session.pairId)
            _state.update { it.copy(mine = null) }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    fun permissionDenied() = _state.update {
        it.copy(error = "Location permission was declined. You can allow it in Settings → Apps → Twogether.")
    }

    /** Find this phone once and send where it is. Needs the location permission. */
    fun share() {
        if (_state.value.busy) return
        _state.update { it.copy(sharing = true, error = null) }
        viewModelScope.launch {
            try {
                val found = LocationFinder.current(app)
                val place = Place(
                    latitude = found.latitude,
                    longitude = found.longitude,
                    accuracyMeters = found.accuracy,
                    sharedAtMillis = System.currentTimeMillis(),
                )
                repository.await().share(place)
                store.save(session.pairId, place)
                _state.update { it.copy(mine = place, sharing = false, sharedCount = it.sharedCount + 1) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(sharing = false, error = explain(e, "share your location")) }
            }
        }
    }

    /** Delete my location from Firebase, which removes it from my partner's map. */
    fun stopSharing() {
        if (_state.value.busy) return
        _state.update { it.copy(stopping = true, error = null) }
        viewModelScope.launch {
            try {
                repository.await().stopSharing()
                store.clear(session.pairId)
                _state.update { it.copy(mine = null, stopping = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(stopping = false, error = explain(e, "stop sharing")) }
            }
        }
    }

    private fun explain(e: Exception, what: String): String = when {
        e is LocationException -> e.message.orEmpty()
        e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ->
            "Firebase refused this. Make sure the newest Firestore rules are published."
        e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.UNAVAILABLE ->
            "Can't reach Firebase. Check your internet connection."
        else -> "Couldn't $what: ${e.message ?: e.javaClass.simpleName}"
    }
}
