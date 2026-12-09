package malteish.athlete.recording

import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class GpxTest {
    private val start = 1_765_000_000_000L

    private fun parse(xml: String) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
    }.newDocumentBuilder().parse(xml.byteInputStream()).documentElement

    private fun segments() = listOf(
        listOf(Fix(start, 48.1, 11.5, 4f, altitudeMslM = 520.04), Fix(start + 1000, 48.10001, 11.5, 4f)),
        listOf(Fix(start + 60_000, 48.1002, 11.5001, 4f)),
    )

    @Test
    fun segmentsBecomeSeparateTrksegs() {
        val xml = buildString { GpxWriter.write(this, "Run <morning> & more", start, segments()) }
        val root = parse(xml)
        assertEquals("http://www.topografix.com/GPX/1/1", root.namespaceURI)
        assertEquals("1.1", root.getAttribute("version"))
        val segs = root.getElementsByTagNameNS("*", "trkseg")
        assertEquals(2, segs.length)
        val firstPoint = (segs.item(0) as Element).getElementsByTagNameNS("*", "trkpt").item(0) as Element
        assertEquals("48.1000000", firstPoint.getAttribute("lat"))
        assertEquals("520.0", firstPoint.getElementsByTagNameNS("*", "ele").item(0).textContent)
        assertEquals("2025-12-06T05:46:40Z", firstPoint.getElementsByTagNameNS("*", "time").item(0).textContent)
        assertEquals("Run <morning> & more", root.getElementsByTagNameNS("*", "name").item(0).textContent)
        assertFalse("gpxtpx" in xml, "location-only variant has no extension namespace")
    }

    @Test
    fun heartRateIsAttachedOnlyWhenCloseInTime() {
        val hr = listOf(HrPoint(start + 400, 120), HrPoint(start + 1_100, 125), HrPoint(start + 30_000, 160))
        val xml = buildString { GpxWriter.write(this, "x", start, segments(), heartRate = hr) }
        val root = parse(xml)
        val values = root.getElementsByTagNameNS(GpxWriter.TPX_NAMESPACE, "hr")
        assertEquals(2, values.length, "third fix has no value within 2 s")
        assertEquals("120", values.item(0).textContent)
        assertEquals("125", values.item(1).textContent)
        assertTrue(xml.contains("xmlns:gpxtpx"))
    }
}
