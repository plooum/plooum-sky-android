package fr.plooum.sky.astro

import fr.plooum.sky.data.FOLLOWED_SATELLITES
import fr.plooum.sky.data.OrbitRepository
import fr.plooum.sky.data.parseTle
import fr.plooum.sky.data.tleEpoch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * Against the Plooum website's code run with Node: satellite.js for SGP4, frontend/js/sky-passes.js for the passes
 * (resources sat/, from CelesTrak's elements of 2026-12-09).
 */
class PassesTest {
    private fun resource(name: String) = PassesTest::class.java.classLoader!!.getResource(name)!!.readText()

    private val tles = resource("sat/tles-2026-12-09.txt").lines().map { it.trimEnd() }.filter { it.isNotBlank() }
    private val iss = Satellite("ISS", 25544, tles[1], tles[2], tleEpoch(tles[1]))
    private val tiangong = Satellite("Tiangong", 48274, tles[4], tles[5], tleEpoch(tles[4]))

    private fun assertPosition(expected: DoubleArray, actual: DoubleArray?) {
        assertTrue(actual != null)
        for (k in 0..2) assertEquals(expected[k], actual!![k], 1e-6)
    }

    @Test
    fun `SGP4 gives satellite_js positions, Vallado's test case included`() {
        val vanguard = Sgp4(
            "1 00005U 58002B   00179.78495062  .00000023  00000-0  28098-4 0  4753",
            "2 00005  34.2682 348.7242 1859667 331.7664  19.3264 10.82419157413667",
        )
        assertEquals(2451723.28495062, vanguard.jdEpoch, 1e-8)
        assertPosition(doubleArrayOf(7022.465292664064, -1400.0829675535551, 0.03995155416521326), vanguard.propagate(0.0))
        assertPosition(doubleArrayOf(-7154.031202015704, -3783.1768250365712, -3536.194122942216), vanguard.propagate(360.0))
        assertPosition(doubleArrayOf(-7134.593401193215, 6531.686413336448, 3260.271864825572), vanguard.propagate(720.0))
        assertPosition(doubleArrayOf(-938.559239429339, -6268.187488313942, -4294.029247511629), vanguard.propagate(1440.0))

        val station = Sgp4(
            "1 25544U 98067A   26341.50000000  .00012345  00000+0  22145-3 0  9993",
            "2 25544  51.6390 123.4567 0004321  95.1234 265.0123 15.50012345123456",
        )
        assertEquals(2461382.0, station.jdEpoch, 1e-8)
        assertPosition(doubleArrayOf(-3745.815111030085, 5670.283969123684, -1.163481471108755), station.propagate(0.0))
        assertPosition(doubleArrayOf(3393.8271206470586, -5866.128925333802, 485.15507659616605), station.propagate(45.0))
        assertPosition(doubleArrayOf(2943.9985966599506, -6026.291221918708, -1098.0028941595258), station.propagate(4320.0))

        // Seen from Paris on 2026-12-08 at 18:30 UTC.
        val ms = 1796754600000L
        val jd = julianDate(ms)
        assertEquals(6.19637930193452, gstime(jd), 1e-9)
        val h = lookAngles(station.positionAt(jd)!!, gstime(jd), 48.85, 2.35)
        assertEquals(-47.810033866976276, h.alt, 1e-6)
        assertEquals(174.5705483250388, h.az, 1e-6)
    }

    @Test
    fun `deep-space and broken elements are refused`() {
        val geo = "2 99999   0.0500  90.0000 0002000 180.0000 270.0000  1.00270000    09"
        val line1 = "1 99999U 99999A   26341.50000000  .00000000  00000+0  00000+0 0  9990"
        assertEquals("Deep-space orbit: not supported", runCatching { Sgp4(line1, geo) }.exceptionOrNull()?.message)
        assertTrue(runCatching { Sgp4("1 garbage", "2 garbage") }.isFailure)
    }

    @Test
    fun `the passes over Paris are the website's`() {
        val start = Instant.parse("2026-12-09T12:00:00Z")
        val passes = satPasses(listOf(iss, tiangong), start, 7, 48.85, 2.35)
        val expected = resource("sat/passes-paris-2026-12-09.txt").lines().filter { it.isNotBlank() }.map { it.split(" ") }
        assertEquals(expected.size, passes.size)
        for ((p, e) in passes.zip(expected)) {
            val what = "${e[0]} ${e[1]}"
            assertEquals(what, e[0], p.sat.name)
            for ((field, actual) in listOf(e[1] to p.start.date, e[2] to p.max.date, e[3] to p.end.date)) {
                val diff = Duration.between(Instant.parse(field), actual).abs()
                assertTrue("$what: $field vs $actual", diff <= Duration.ofSeconds(1))
            }
            assertEquals(what, e[4].toDouble(), p.max.alt, 0.05)
            assertEquals(what, e[5].toDouble(), p.max.az, 0.05)
            val why = when (p.why) {
                null -> "visible"
                Unseen.Day -> "day"
                Unseen.Shadow -> "shadow"
            }
            assertEquals(what, e[8], why)
        }
        // Visible passes start in the morning twilight: the ISS on 2026-12-15 reaches 72°.
        assertTrue(passes.any { it.visible && it.sat.name == "ISS" && it.max.alt > 70 })
    }

    @Test
    fun `positions and visibility at a moment, and the layer of the dome`() {
        val at = Instant.parse("2026-12-10T17:00:00Z")
        val p = satPosition(iss, at, 48.85, 2.35)!!
        assertEquals(-14.40539196177185, p.alt, 1e-5)
        assertEquals(215.03846413645647, p.az, 1e-5)
        assertNull(satUnseen(iss, at, 48.85, 2.35))

        val start = Instant.parse("2026-12-09T12:00:00Z")
        val passes = satPasses(listOf(iss, tiangong), start, 7, 48.85, 2.35)
        val pass = passes.first { it.visible && it.max.alt > 70 }
        val layer = satLayer(listOf(iss, tiangong), passes, pass.max.date, 48.85, 2.35)
        val now = layer.sats.first { it.sat.name == "ISS" }
        assertEquals(pass.max.alt, now.alt, 1e-6)
        assertNull(now.unseen)
        assertFalse(layer.trackHidden)
        val track = layer.track!!
        assertTrue(track.size > 20)
        assertEquals(pass.end.date, track.last().date)
        assertTrue(track.all { it.alt > -0.5 })
        // A daytime pass: seen at its highest point, it cannot be seen in daylight.
        val dayPass = passes.first { it.why == Unseen.Day }
        assertEquals(Unseen.Day, satUnseen(dayPass.sat, dayPass.max.date, 48.85, 2.35))
        assertTrue(satLayer(listOf(iss, tiangong), passes, dayPass.max.date, 48.85, 2.35).trackHidden)
    }

    @Test
    fun `stale elements give no pass`() {
        assertTrue(iss.isStale(Instant.parse("2026-12-16T21:00:00Z")))
        assertFalse(iss.isStale(Instant.parse("2026-12-15T20:00:00Z")))
        assertTrue(satPasses(listOf(iss), Instant.parse("2026-12-20T00:00:00Z"), 1, 48.85, 2.35).isEmpty())
    }

    @Test
    fun `elements are read from CelesTrak's text`() {
        assertEquals(Instant.parse("2026-12-08T20:58:27Z"), tleEpoch(tles[1]))
        assertEquals(Instant.parse("2000-06-27T18:50:19Z"), tleEpoch("1 00005U 58002B   00179.78495062  .00000023  00000-0  28098-4 0  4753"))
        val (l1, l2) = parseTle(tles.take(3).joinToString("\n"))
        assertEquals(tles[1], l1)
        assertEquals(tles[2], l2)
        assertTrue(runCatching { parseTle("No GP data found") }.isFailure)
    }

    @Test
    fun `the orbits are fetched at most every 12 hours, and a satellite that fails keeps its elements`() = runBlocking {
        val dir = Files.createTempDirectory("orbits").toFile()
        var now = 1_800_000_000_000L
        val asked = mutableListOf<String>()
        var tiangongDown = false
        val text = mapOf(25544 to tles.take(3).joinToString("\n"), 48274 to tles.drop(3).take(3).joinToString("\n"))
        val repo = OrbitRepository(File(dir, "orbits.json"), get = { url ->
            asked += url
            val norad = url.substringAfter("CATNR=").substringBefore("&").toInt()
            if (norad == 48274 && tiangongDown) throw IOException("HTTP 503")
            text.getValue(norad)
        }, clock = { now })

        assertTrue(repo.refresh())
        assertEquals(FOLLOWED_SATELLITES.size, asked.size)
        assertTrue(asked.all { it.startsWith("https://celestrak.org/NORAD/elements/gp.php?CATNR=") && it.endsWith("&FORMAT=TLE") })
        assertEquals(listOf("ISS", "Tiangong"), repo.cache.value!!.satellites.map { it.name })
        assertEquals("2026-12-08T20:58:27Z", repo.cache.value!!.satellites[0].epoch)

        now += 11 * 3_600_000L
        assertFalse(repo.refresh())
        assertEquals(2, asked.size)

        now += 2 * 3_600_000L
        tiangongDown = true
        assertTrue(repo.refresh())
        assertEquals(listOf("ISS", "Tiangong"), repo.cache.value!!.satellites.map { it.name })

        // Read back from the file by a new repository, without the network.
        val again = OrbitRepository(File(dir, "orbits.json"), get = { error("no network") }, clock = { now })
        assertEquals(2, again.load().satellites.size)
        assertFalse(again.refresh())
    }

    @Test
    fun `a failed fetch is retried after 2 hours`() = runBlocking {
        val dir = Files.createTempDirectory("orbits").toFile()
        var now = 1_800_000_000_000L
        var calls = 0
        val repo = OrbitRepository(File(dir, "orbits.json"), get = { calls++; throw IOException("offline") }, clock = { now })
        assertFalse(repo.refresh())
        assertTrue(repo.cache.value!!.failed)
        assertTrue(repo.cache.value!!.satellites.isEmpty())
        now += 3_600_000L
        assertFalse(repo.refresh())
        assertEquals(2, calls)
        now += 3_600_000L
        repo.refresh()
        assertEquals(4, calls)
        assertTrue(abs(repo.cache.value!!.attemptedAt - now) == 0L)
    }
}
