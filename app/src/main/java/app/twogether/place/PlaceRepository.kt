package app.twogether.place

import app.twogether.crypto.PhotoCrypto
import app.twogether.crypto.SealedPhoto
import app.twogether.pair.PairSession
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/** Your partner's last shared location as this phone sees it. */
sealed interface PartnerPlace {
    /** Not sharing. */
    data object None : PartnerPlace

    data class Shared(val place: Place) : PartnerPlace

    /** It failed the signature/decryption check: never shown. */
    data object Unreadable : PartnerPlace
}

/**
 * Locations live at pairs/{pairId}/locations/{uid}: one document per person,
 * overwritten by each share (so there is no history) and deleted by "Stop
 * sharing". Encrypted and signed exactly like moods.
 *
 * Writes are transactions because those fail right away without internet. A
 * normal write would wait and send itself later, when you no longer expect it.
 */
class PlaceRepository(
    private val db: FirebaseFirestore,
    private val crypto: PhotoCrypto,
    private val session: PairSession,
) {
    private val locations = db.collection("pairs").document(session.pairId).collection("locations")

    suspend fun share(place: Place) {
        val doc = locations.document(session.myUid)
        val sealed = withContext(Dispatchers.Default) {
            crypto.seal(place.toBytes(), session.partnerKeys, PhotoCrypto.locationContextFor(doc.path))
        }
        val fields = mapOf(
            "ciphertext" to Blob.fromBytes(sealed.ciphertext),
            "signature" to Blob.fromBytes(sealed.signature),
            "updatedAt" to FieldValue.serverTimestamp(),
        )
        db.runTransaction { it.set(doc, fields) }.await()
    }

    suspend fun stopSharing() {
        val doc = locations.document(session.myUid)
        db.runTransaction { it.delete(doc) }.await()
    }

    /** Live: your partner's location, decrypted, every time they share or stop. */
    fun observePartner(): Flow<PartnerPlace> =
        callbackFlow {
            val registration = locations.document(session.partnerUid).addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                if (snapshot != null) trySend(snapshot)
            }
            awaitClose { registration.remove() }
        }
            .map { open(it) }
            .flowOn(Dispatchers.Default)

    private fun open(doc: DocumentSnapshot): PartnerPlace {
        if (!doc.exists()) return PartnerPlace.None
        return try {
            val ciphertext = doc.getBlob("ciphertext")?.toBytes() ?: error("missing ciphertext")
            val signature = doc.getBlob("signature")?.toBytes() ?: error("missing signature")
            val bytes = crypto.open(
                SealedPhoto(ciphertext, signature),
                sender = session.partnerKeys, // pinned: proves THEY sent it
                context = PhotoCrypto.locationContextFor(doc.reference.path),
            )
            val place = Place.fromBytes(bytes)
            val serverTime = doc.getTimestamp("updatedAt")?.toDate()?.time
            PartnerPlace.Shared(place.copy(sharedAtMillis = Place.trustedTime(place.sharedAtMillis, serverTime)))
        } catch (e: Exception) {
            PartnerPlace.Unreadable
        }
    }
}
