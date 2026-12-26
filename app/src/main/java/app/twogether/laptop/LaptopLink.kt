package app.twogether.laptop

import android.content.Context
import androidx.core.content.edit
import app.twogether.photo.PhotoCache
import app.twogether.time.Day
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Base64

/**
 * The laptop widget linked to THIS phone (at most one).
 *
 * Only this phone can open the partner's photos, so it keeps one extra copy of
 * today's latest one at laptops/{id}, locked with the laptop's own key (see
 * [LaptopCrypto]). The document exists for as long as the laptop is linked,
 * with an empty copy when there's no photo today. Deleting it tells the
 * laptop that it was unlinked.
 */
object LaptopLink {
    private const val PREFS = "twogether_laptop"
    private const val ID = "id"
    private const val KEY = "key"
    private const val SENT = "sent" // what the laptop's copy holds now
    private const val AT = "at"

    private val mutex = Mutex()
    private var linkedState: MutableStateFlow<Boolean>? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    private fun state(context: Context): MutableStateFlow<Boolean> =
        linkedState ?: MutableStateFlow(prefs(context).contains(ID)).also { linkedState = it }

    /** Is a laptop linked? */
    fun linked(context: Context): StateFlow<Boolean> = state(context).asStateFlow()

    private fun document(id: String) = FirebaseFirestore.getInstance().collection("laptops").document(id)

    /** Links the laptop showing [code] and sends it today's photo. Throws if that fails. */
    suspend fun link(context: Context, code: LaptopCode) = mutex.withLock {
        forget(context) // one laptop at a time
        prefs(context).edit {
            putString(ID, code.id)
            putString(KEY, Base64.getEncoder().encodeToString(code.key))
        }
        try {
            withTimeout(20_000) { send(context) }
            state(context).value = true
        } catch (e: Exception) {
            forget(context)
            throw e
        }
    }

    suspend fun unlink(context: Context) = mutex.withLock { forget(context) }

    /**
     * Gives the laptop today's latest photo, if it doesn't have it yet. Never
     * throws (except when cancelled): the phone's own sync matters more, and
     * the next one tries again.
     */
    suspend fun sync(context: Context) {
        if (!prefs(context).contains(ID)) return
        mutex.withLock {
            try {
                withTimeoutOrNull(60_000) { send(context) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline, or refused: the next sync tries again.
            }
        }
    }

    private suspend fun send(context: Context) {
        val prefs = prefs(context)
        val id = prefs.getString(ID, null) ?: return
        val key = Base64.getDecoder().decode(prefs.getString(KEY, null) ?: return)
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return

        val until = Day.endOfToday()
        val today = withContext(Dispatchers.IO) { PhotoCache(context).list(Day.today(), PhotoCache.Kind.RECEIVED) }
        val latest = today.firstOrNull()
        val holding = latest?.let { "${it.id}/${today.size}" } ?: "empty"
        if (prefs.getString(SENT, null) == holding) return

        val doc = document(id)
        val at = maxOf(System.currentTimeMillis(), prefs.getLong(AT, 0) + 1)
        val sealed = withContext(Dispatchers.IO) {
            val message = LaptopCrypto.message(
                at = at,
                until = until,
                sentAt = latest?.sentAtMillis ?: 0,
                more = (today.size - 1).coerceAtLeast(0),
                jpeg = latest?.file?.readBytes() ?: ByteArray(0),
            )
            LaptopCrypto.seal(message, key, doc.path)
        }
        prefs.edit { putLong(AT, at) }
        doc.set(
            mapOf(
                "owner" to uid,
                "ciphertext" to Blob.fromBytes(sealed),
                "updatedAt" to FieldValue.serverTimestamp(),
            ),
        ).await()
        prefs.edit { putString(SENT, holding) }
    }

    private suspend fun forget(context: Context) {
        val id = prefs(context).getString(ID, null)
        prefs(context).edit { clear() }
        state(context).value = false
        // Offline: Firestore remembers the delete and does it later.
        if (id != null) withTimeoutOrNull(5_000) { runCatching { document(id).delete().await() } }
    }
}
