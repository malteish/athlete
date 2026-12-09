package malteish.athlete.recording

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Writes GPX 1.1. Each track segment becomes its own `<trkseg>`, so pauses and gaps are never drawn as a
 * connecting line (spec 4). Heart rate, when given, goes into the Garmin TrackPointExtension v1
 * (`http://www.garmin.com/xmlschemas/TrackPointExtension/v1`, element `gpxtpx:hr`, beats per minute); it is
 * attached to a point only if a valid value lies within [hrMatchMs] of the fix time. Elevation is written only
 * when an altitude above mean sea level is known; ellipsoid heights are left out rather than mislabelled.
 */
object GpxWriter {
    const val TPX_NAMESPACE = "http://www.garmin.com/xmlschemas/TrackPointExtension/v1"

    fun write(
        out: Appendable,
        name: String,
        startUtcMs: Long,
        segments: List<List<Fix>>,
        heartRate: List<HrPoint>? = null,
        hrMatchMs: Long = 2_000,
        creator: String = "Athlete",
    ) {
        val hr = heartRate?.filter { it.valid }?.sortedBy { it.utcMs }
        out.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        out.append("""<gpx version="1.1" creator="""").append(escape(creator)).append('"')
        out.append(""" xmlns="http://www.topografix.com/GPX/1/1"""")
        if (hr != null) out.append(""" xmlns:gpxtpx="$TPX_NAMESPACE"""")
        out.append(">\n")
        out.append("  <metadata><name>").append(escape(name)).append("</name><time>")
            .append(time(startUtcMs)).append("</time></metadata>\n")
        out.append("  <trk>\n    <name>").append(escape(name)).append("</name>\n")
        var hrIndex = 0
        for (segment in segments) {
            if (segment.isEmpty()) continue
            out.append("    <trkseg>\n")
            for (fix in segment) {
                out.append("      <trkpt lat=\"").append(coord(fix.latitude)).append("\" lon=\"")
                    .append(coord(fix.longitude)).append("\">")
                fix.altitudeMslM?.let { out.append("<ele>").append(String.format(Locale.ROOT, "%.1f", it)).append("</ele>") }
                out.append("<time>").append(time(fix.utcMs)).append("</time>")
                if (hr != null) {
                    while (hrIndex + 1 < hr.size && hr[hrIndex + 1].utcMs <= fix.utcMs) hrIndex++
                    val nearest = listOfNotNull(hr.getOrNull(hrIndex), hr.getOrNull(hrIndex + 1))
                        .minByOrNull { kotlin.math.abs(it.utcMs - fix.utcMs) }
                    if (nearest != null && kotlin.math.abs(nearest.utcMs - fix.utcMs) <= hrMatchMs) {
                        out.append("<extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>").append(nearest.bpm.toString())
                            .append("</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>")
                    }
                }
                out.append("</trkpt>\n")
            }
            out.append("    </trkseg>\n")
        }
        out.append("  </trk>\n</gpx>\n")
    }

    private fun coord(value: Double) = String.format(Locale.ROOT, "%.7f", value)

    private fun time(utcMs: Long) = Instant.ofEpochMilli(utcMs).truncatedTo(ChronoUnit.MILLIS).toString()

    private fun escape(text: String) = buildString {
        for (c in text) when (c) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> if (c.code >= 0x20 || c == '\t' || c == '\n') append(c)
        }
    }
}
