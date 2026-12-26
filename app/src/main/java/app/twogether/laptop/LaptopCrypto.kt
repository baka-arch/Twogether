package app.twogether.laptop

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What the laptop's QR code says: where to put its copy, and the key to lock it with. */
class LaptopCode(val id: String, val key: ByteArray) {
    companion object {
        private val FORMAT = Regex("twogether-laptop:1:([0-9a-f]{32}):([A-Za-z0-9_-]{43})")

        /** Null if this is some other QR code. */
        fun parse(text: String): LaptopCode? {
            val (id, key) = FORMAT.matchEntire(text.trim())?.destructured ?: return null
            val bytes = runCatching { Base64.getUrlDecoder().decode(key) }.getOrNull() ?: return null
            return LaptopCode(id, bytes)
        }
    }
}

/**
 * Locks a photo for the linked laptop. No Android dependencies, so it is
 * unit-tested on the computer. laptop/twogether_widget.py is the other half:
 * change both together.
 *
 * The laptop makes a random 256-bit key and shows it as a QR code, so the key
 * goes from screen to camera and never through Firebase. AES-256-GCM both
 * hides the photo and proves it came from someone who has that key.
 *
 *   sealed  = nonce (12 bytes) || AES-256-GCM(message), bound to the document's path
 *   message = header length (4 bytes) || header (JSON, numbers only) || JPEG (may be empty)
 */
object LaptopCrypto {
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128

    /**
     * [at] only ever goes up, so an old copy can't be passed off as new.
     * After [until] (midnight) the laptop stops showing the photo by itself.
     */
    fun message(at: Long, until: Long, sentAt: Long, more: Int, jpeg: ByteArray): ByteArray {
        val header = """{"at":$at,"until":$until,"sentAt":$sentAt,"more":$more}""".toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(4 + header.size + jpeg.size).putInt(header.size).put(header).put(jpeg).array()
    }

    fun seal(
        message: ByteArray,
        key: ByteArray,
        path: String,
        nonce: ByteArray = ByteArray(NONCE_BYTES).also { SecureRandom().nextBytes(it) },
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD("twogether/laptop/v1/$path".toByteArray(Charsets.UTF_8))
        return nonce + cipher.doFinal(message)
    }
}
