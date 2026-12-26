package app.twogether.laptop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class LaptopCryptoTest {
    // The same values are in laptop/test_widget.py, so the phone and laptop can't drift apart.
    private val key = ByteArray(32) { it.toByte() }
    private val id = "00112233445566778899aabbccddeeff"
    private val sealed = "ZGVmZ2hpamtsbW5vSBveSALLN+ocWG7Y6lVG3zescmPnTslAl+GcZNnQwCbgqDTidiurNNHRFVCPJ+j1KSb2iFRqM02bncCvz+CF4HjpvD05oDXwJy4y/w64h6hfPJY="

    private val message =
        LaptopCrypto.message(at = 1000, until = 2000, sentAt = 900, more = 2, jpeg = "not really a jpeg".toByteArray())

    @Test
    fun locksExactlyWhatTheLaptopOpens() {
        val nonce = ByteArray(12) { (100 + it).toByte() }
        assertEquals(sealed, Base64.getEncoder().encodeToString(LaptopCrypto.seal(message, key, "laptops/$id", nonce)))
    }

    @Test
    fun neverLocksTheSameWayTwice() {
        fun seal() = LaptopCrypto.seal(message, key, "laptops/$id")
        assertFalse(seal().contentEquals(seal()))
    }

    @Test
    fun readsTheLaptopsCode() {
        val code = LaptopCode.parse("twogether-laptop:1:$id:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8")
        assertNotNull(code)
        assertEquals(id, code!!.id)
        assertArrayEquals(key, code.key)
    }

    @Test
    fun ignoresOtherCodes() {
        for (text in listOf("", "https://example.com", "twogether-laptop:1:$id:short", "twogether-laptop:2:$id:" + "A".repeat(43))) {
            assertNull(text, LaptopCode.parse(text))
        }
    }
}
