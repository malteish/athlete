package malteish.athlete.recording

import java.security.SecureRandom
import java.util.Random

/**
 * UUID version 7 (RFC 9562): 48-bit Unix time in milliseconds followed by random bits.
 * Identity only; sort order of sessions comes from their own time fields (spec section 7).
 */
object Uuid7 {
    private val defaultRandom: Random = SecureRandom()

    fun generate(unixMillis: Long, random: Random = defaultRandom): String {
        require(unixMillis in 0..0xFFFF_FFFF_FFFFL) { "time out of range for UUIDv7" }
        val randA = random.nextInt(1 shl 12).toLong()
        val msb = (unixMillis shl 16) or (0x7L shl 12) or randA
        val lsb = (random.nextLong() and 0x3FFF_FFFF_FFFF_FFFFL) or Long.MIN_VALUE // variant 10
        return java.util.UUID(msb, lsb).toString()
    }

    /** Milliseconds encoded in a UUIDv7 string. */
    fun unixMillis(uuid: String): Long = java.util.UUID.fromString(uuid).mostSignificantBits ushr 16
}
