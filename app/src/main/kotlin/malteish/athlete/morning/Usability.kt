package malteish.athlete.morning

import malteish.athlete.hrv.MorningValidity

/*
 * Whether a morning measurement is usable, in plain words and without any figure, so it can be said also while HRV
 * values are hidden on screen (spec 3.11).
 */

/**
 * Why a measurement is not usable, in words a person can act on. Corrected intervals are not called "irregular
 * beats": most come from the signal (loose strap, movement), so they are one plain reason, [SIGNAL_DISTURBED].
 */
enum class UnusableReason { POOR_CONTACT, SIGNAL_DISTURBED, TOO_SHORT, INTERRUPTED, NO_BEATS, PENDING }

/** Whether a measurement is technically usable, without any figure. */
data class Usability(val valid: Boolean, val reason: UnusableReason?) {
    companion object {
        /**
         * From the stored [validity] ([MorningValidity] name, null while not computed). Lost strap contact is named
         * as the likely cause when the strap reported it ([noContactCount] intervals without contact; null: unknown).
         */
        fun of(validity: String?, noContactCount: Int?): Usability {
            val contactLost = (noContactCount ?: 0) > 0
            val reason = when (validity) {
                MorningValidity.VALID.name -> return Usability(true, null)
                MorningValidity.INTERRUPTED.name -> UnusableReason.INTERRUPTED
                MorningValidity.NO_RR.name -> UnusableReason.NO_BEATS
                MorningValidity.TOO_MANY_ARTIFACTS.name -> if (contactLost) UnusableReason.POOR_CONTACT else UnusableReason.SIGNAL_DISTURBED
                MorningValidity.TOO_SHORT.name -> if (contactLost) UnusableReason.POOR_CONTACT else UnusableReason.TOO_SHORT
                else -> UnusableReason.PENDING
            }
            return Usability(false, reason)
        }
    }
}

/** What the result screen shows in both states: the protocol (null if missing) and whether the measurement is usable. */
class MorningCheck(val protocol: VersionedProtocol?, val usability: Usability)
