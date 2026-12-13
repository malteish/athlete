package malteish.athlete.morning

import malteish.athlete.data.MorningListRow
import malteish.athlete.data.MorningMeasurementEntity
import malteish.athlete.hrv.MorningValidity
import malteish.athlete.hrv.STRAP_CHECK_PERCENT

/*
 * What blind mode leaves of the morning-measurement data. The view models hand the screens only these stripped
 * forms while values are hidden, so a screen that forgets the gate has no figure to show (also not in a chart
 * description or tooltip). Pure Kotlin, tested on the JVM (BlindLeakTest).
 */

/** The row without any figure; validity, date, protocol and notes stay. */
fun MorningListRow.withoutValues(): MorningListRow =
    copy(restingHrBpm = null, rmssdMs = null, lnRmssd = null, artifactPercent = null)

/**
 * The live state without heart rate, intervals or quality figures. What stays: phase, times, whether the strap has
 * contact and whether a beat arrived lately (via [MorningLive.heartRateUtcMs]), and [MorningLive.checkStrap] in
 * place of the quality figure.
 */
fun MorningLive.withoutValues(): MorningLive {
    val pct = quality?.artifactPercent
    return copy(
        heartRate = null,
        notifications = emptyList(),
        quality = null,
        checkStrap = pct != null && pct > STRAP_CHECK_PERCENT,
    )
}

/**
 * Why a measurement is not usable, in words a person can act on. Corrected intervals are not called "irregular
 * beats": most come from the signal (loose strap, movement), so they are one plain reason, [SIGNAL_DISTURBED].
 */
enum class BlindReason { POOR_CONTACT, SIGNAL_DISTURBED, TOO_SHORT, INTERRUPTED, NO_BEATS, PENDING }

/** Whether a measurement is technically usable, without any figure. */
data class BlindOutcome(val valid: Boolean, val reason: BlindReason?) {
    companion object {
        /**
         * From the stored [validity] ([MorningValidity] name, null while not computed). Lost strap contact is named
         * as the likely cause when the strap reported it ([noContactCount] intervals without contact; null: unknown).
         */
        fun of(validity: String?, noContactCount: Int?): BlindOutcome {
            val contactLost = (noContactCount ?: 0) > 0
            val reason = when (validity) {
                MorningValidity.VALID.name -> return BlindOutcome(true, null)
                MorningValidity.INTERRUPTED.name -> BlindReason.INTERRUPTED
                MorningValidity.NO_RR.name -> BlindReason.NO_BEATS
                MorningValidity.TOO_MANY_ARTIFACTS.name -> if (contactLost) BlindReason.POOR_CONTACT else BlindReason.SIGNAL_DISTURBED
                MorningValidity.TOO_SHORT.name -> if (contactLost) BlindReason.POOR_CONTACT else BlindReason.TOO_SHORT
                else -> BlindReason.PENDING
            }
            return BlindOutcome(false, reason)
        }
    }
}

/** Everything the blind result screen may show; the measurement row has no figures. */
class BlindResultView(val measurement: MorningMeasurementEntity, val protocol: VersionedProtocol?, val outcome: BlindOutcome)
