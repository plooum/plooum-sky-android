package fr.plooum.sky.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId

/**
 * Ported from backend/tests/test_sky_aurora.py of the Plooum website, with its NOAA answer (resources aurora/), and
 * against backend/plooum/sky_aurora.py run on it.
 */
class AuroraTest {
    private fun resource(name: String) = AuroraTest::class.java.classLoader!!.getResource(name)!!.readText()
    private val now = Instant.parse("2026-11-08T12:00:00Z")
    private fun ms(s: String) = Instant.parse(s).toEpochMilli()
    private fun kp(time: String, kp: Double, observed: Boolean = false) = KpRecord(ms(time), kp, observed)

    @Test
    fun `a real NOAA answer is normalised`() {
        val kps = normalizeKp(resource("aurora/noaa_kp.json"))
        assertEquals(81, kps.size)
        assertEquals(kp("2026-10-31T00:00:00Z", 3.0, true), kps.first())
        assertEquals(kp("2026-11-10T00:00:00Z", 3.67), kps.last())
        assertEquals(60, kps.count { it.observed })
        assertEquals(kps.sortedBy { it.time }, kps)
        assertEquals(5.0, kps.filter { !it.observed }.maxOf { it.kp }, 0.0)
    }

    @Test
    fun `the old list-of-lists shape and gaps`() {
        val raw = """[["time_tag", "kp", "observed", "noaa_scale"],
            ["2026-11-08 00:00:00", "5.33", "observed", "G1"],
            ["2026-11-08 03:00:00", "4.00", "predicted", null],
            ["2026-11-08 06:00:00", null, "predicted", null],
            ["bad", "3", "predicted", null]]"""
        assertEquals(listOf(kp("2026-11-08T00:00:00Z", 5.33, true), kp("2026-11-08T03:00:00Z", 4.0)), normalizeKp(raw))
        assertEquals(emptyList<KpRecord>(), normalizeKp("{}"))
        assertEquals(emptyList<KpRecord>(), normalizeKp("null"))
        assertEquals(emptyList<KpRecord>(), normalizeKp("[]"))
        assertEquals(emptyList<KpRecord>(), normalizeKp("<html>"))
    }

    @Test
    fun `alert thresholds`() {
        val at = Instant.parse("2026-11-08T21:00:00Z")
        assertEquals(AuroraAlert(7.0, at), auroraAlert(listOf(kp("2026-11-08T21:00:00Z", 7.0)), now, 48.0))
        assertNull(auroraAlert(listOf(kp("2026-11-08T21:00:00Z", 6.67)), now, 48.0))
        assertEquals(AuroraAlert(5.0, at), auroraAlert(listOf(kp("2026-11-08T21:00:00Z", 5.0)), now, 60.0))
        assertEquals(5.0, auroraAlert(listOf(kp("2026-11-08T21:00:00Z", 5.0)), now, -60.0)!!.kp, 0.0)  // southern too
        assertNull(auroraAlert(listOf(kp("2026-11-08T21:00:00Z", 4.67)), now, 60.0))
    }

    @Test
    fun `the alert is the highest predicted Kp of the next 24 hours`() {
        val kps = listOf(
            kp("2026-11-08T09:00:00Z", 8.0, observed = true),   // observed: does not count
            kp("2026-11-08T03:00:00Z", 8.0),                    // block over before now
            kp("2026-11-08T12:00:00Z", 7.0),                    // block holding now counts
            kp("2026-11-08T21:00:00Z", 7.33),
            kp("2026-11-09T12:00:00Z", 9.0),                    // exactly 24 h ahead
            kp("2026-11-09T15:00:00Z", 9.0),                    // beyond
        )
        assertEquals(AuroraAlert(9.0, Instant.parse("2026-11-09T12:00:00Z")), auroraAlert(kps, now, 48.0))
        assertNull(auroraAlert(kps.take(2), now, 48.0))
        assertNull(auroraAlert(emptyList(), now, 48.0))
    }

    @Test
    fun `the website's alerts on its NOAA answer`() {
        val kps = normalizeKp(resource("aurora/noaa_kp.json"))
        val expected = AuroraAlert(5.0, Instant.parse("2026-11-08T21:00:00Z"))
        var t = Instant.parse("2026-10-31T00:00:00Z")
        while (t < Instant.parse("2026-11-12T00:00:00Z")) {
            assertNull("$t", auroraAlert(kps, t, 48.85))
            val high = auroraAlert(kps, t, 60.0)
            val inWindow = t >= Instant.parse("2026-11-08T00:00:00Z") && t <= Instant.parse("2026-11-08T18:00:00Z")
            assertEquals("$t", if (inWindow) expected else null, high)
            t = t.plusSeconds(6 * 3600L)
        }
    }

    @Test
    fun `the line says the Kp to one decimal and the middle of the block`() {
        val a = AuroraAlert(7.33, Instant.parse("2026-11-08T21:00:00Z"))
        assertEquals("7,3", kpText(a.kp))
        assertEquals(23, auroraHour(a, ZoneId.of("Europe/Paris")))   // "Kp 7,3 prévu vers 23 h", as the website
        assertEquals("7", kpText(7.0))
        assertEquals("5", kpText(4.996))
        assertEquals("6,7", kpText(6.67))
    }

    @Test
    fun `the forecast is fetched every 3 hours and kept on a failure`() = runBlocking {
        val dir = Files.createTempDirectory("kp").toFile()
        var t = 1_800_000_000_000L
        var calls = 0
        var down = false
        val answer = resource("aurora/noaa_kp.json")
        val repo = KpRepository(File(dir, "kp.json"), get = { url ->
            calls++
            assertEquals("https://services.swpc.noaa.gov/products/noaa-planetary-k-index-forecast.json", url)
            if (down) throw IOException("HTTP 503")
            answer
        }, clock = { t })
        assertTrue(repo.refresh())
        assertEquals(81, repo.cache.value!!.kps.size)
        t += 2 * 3_600_000L
        assertFalse(repo.refresh())
        assertEquals(1, calls)
        t += 3_600_000L
        down = true
        assertFalse(repo.refresh())
        assertEquals(2, calls)
        assertEquals(81, repo.cache.value!!.kps.size)
        t += 20 * 60_000L
        assertFalse(repo.refresh())
        assertEquals(2, calls)
        t += 10 * 60_000L
        down = false
        assertTrue(repo.refresh())
        assertEquals(3, calls)
        assertEquals(81, KpRepository(File(dir, "kp.json"), get = { error("no network") }, clock = { t }).load().kps.size)
    }
}
