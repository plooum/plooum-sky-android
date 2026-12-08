package fr.plooum.sky.astro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.abs

/** Known values from published ephemerides (IMCCE, NASA eclipse pages, timeanddate.com). */
class SkyAstroTest {
    companion object {
        private lateinit var data: SkyData
        private const val PARIS_LAT = 48.85
        private const val PARIS_LON = 2.35

        @BeforeClass
        @JvmStatic
        fun load() {
            val text = SkyAstroTest::class.java.classLoader!!.getResource(SkyData.ASSET)!!.readText()
            data = SkyData.parse(text)
        }

        private fun at(iso: String) = Instant.parse(iso)

        private fun assertNear(expected: Instant, actual: Instant, tolerance: Duration) {
            val diff = Duration.between(expected, actual).abs()
            assertTrue("expected $expected, got $actual (off by $diff)", diff <= tolerance)
        }
    }

    @Test
    fun dataIsComplete() {
        assertEquals(921, data.stars.size)
        assertEquals(8, data.meteorShowers.size)
        assertTrue(data.constellationNames.any { it.name == "Grande Ourse" })
        assertTrue(data.constellationNames.any { it.name == "Boussole" })
    }

    @Test
    fun directionsAndPhaseNames() {
        assertEquals("N", direction(0.0))
        assertEquals("N", direction(359.0))
        assertEquals("E", direction(90.0))
        assertEquals("SO", direction(225.0))
        assertEquals("NO", direction(-45.0))
        assertEquals("Nouvelle Lune", moonPhaseName(2.0))
        assertEquals("Premier quartier", moonPhaseName(91.0))
        assertEquals("Pleine Lune", moonPhaseName(180.0))
        assertEquals("Dernier croissant", moonPhaseName(320.0))
    }

    @Test
    fun polarisStandsAtTheLatitude() {
        val sky = skyAt(at("2025-01-01T22:00:00Z"), PARIS_LAT, PARIS_LON, data, withConstellations = true)
        val polaris = data.stars.indexOfFirst { abs(it.ra - 37.95) < 0.01 && abs(it.dec - 89.26) < 0.01 }
        assertTrue(polaris >= 0)
        assertEquals(PARIS_LAT, sky.starAlt[polaris], 1.0)
        assertTrue(sky.sunAlt < -18)
        assertNotNull(sky.constellations)
        assertTrue(sky.constellations!!.lines.isNotEmpty())
        assertEquals(5, sky.planets.size)
    }

    @Test
    fun fullMoonEquinoxSolstice() {
        val events = eventsBetween(at("2025-01-01T00:00:00Z"), at("2025-12-31T00:00:00Z"), PARIS_LAT, PARIS_LON, data)
        // Full Moon of 13 January 2025, 22:27 UTC.
        val fullMoon = events.first { it.type == EventType.FullMoon }
        assertNear(at("2025-01-13T22:27:00Z"), fullMoon.date, Duration.ofMinutes(5))
        // March equinox 2025: 20 March, 09:01 UTC; December solstice: 21 December, 15:03 UTC.
        val spring = events.first { it.type == EventType.Equinox }
        assertEquals("Équinoxe de printemps", spring.name)
        assertNear(at("2025-03-20T09:01:00Z"), spring.date, Duration.ofMinutes(5))
        val winter = events.last { it.type == EventType.Solstice }
        assertEquals("Solstice d'hiver", winter.name)
        assertNear(at("2025-12-21T15:03:00Z"), winter.date, Duration.ofMinutes(5))
        // Sorted by date.
        assertEquals(events.sortedBy { it.date }, events)
    }

    @Test
    fun southernHemisphereSwapsSeasons() {
        val events = eventsBetween(at("2025-03-01T00:00:00Z"), at("2025-04-01T00:00:00Z"), -33.87, 151.21, data)
        assertEquals("Équinoxe d'automne", events.first { it.type == EventType.Equinox }.name)
    }

    @Test
    fun oppositionsShowersAndConjunctions() {
        val events = eventsBetween(at("2025-01-01T00:00:00Z"), at("2025-12-31T00:00:00Z"), PARIS_LAT, PARIS_LON, data)
        // Mars at opposition on 16 January 2025, Saturn on 21 September 2025.
        assertNear(at("2025-01-16T02:00:00Z"), events.first { it.name == "Opposition de Mars" }.date, Duration.ofHours(12))
        assertNear(at("2025-09-21T05:00:00Z"), events.first { it.name == "Opposition de Saturne" }.date, Duration.ofHours(12))
        // Perseids peak on 12-13 August, with the Moon's illuminated part.
        val perseids = events.first { it.name == "Perséides" }
        assertNear(at("2025-08-12T20:00:00Z"), perseids.date, Duration.ofHours(18))
        assertNotNull(perseids.moonPercent)
        // Venus-Jupiter conjunction of 12 August 2025 (under 1°).
        val conj = events.first { it.type == EventType.Conjunction && it.name.startsWith("Conjonction Vénus–Jupiter") }
        assertNear(at("2025-08-12T12:00:00Z"), conj.date, Duration.ofHours(24))
        assertTrue(conj.separation!! < 2)
        assertTrue(conj.name.contains(","))   // French decimal comma
    }

    @Test
    fun solarEclipseOfAugust2026FromParis() {
        val events = eventsBetween(at("2026-08-01T00:00:00Z"), at("2026-08-31T00:00:00Z"), PARIS_LAT, PARIS_LON, data)
        val eclipse = events.first { it.type == EventType.SolarEclipse }
        assertTrue(eclipse.name, eclipse.name.startsWith("Éclipse solaire partielle ("))
        assertNear(at("2026-08-12T18:15:00Z"), eclipse.date, Duration.ofMinutes(30))
        assertTrue(eclipse.obscuration!! > 0.8)
    }

    @Test
    fun lunarEclipseNeedsTheMoonUp() {
        // Total lunar eclipse of 7 September 2025, peak 18:11 UTC: Moon high in India, still under the horizon in
        // Los Angeles (11:11 local time).
        val delhi = eventsBetween(at("2025-09-01T00:00:00Z"), at("2025-09-30T00:00:00Z"), 28.61, 77.21, data)
        val eclipse = delhi.first { it.type == EventType.LunarEclipse }
        assertEquals("Éclipse lunaire totale", eclipse.name)
        assertNear(at("2025-09-07T18:11:00Z"), eclipse.date, Duration.ofMinutes(10))
        val la = eventsBetween(at("2025-09-01T00:00:00Z"), at("2025-09-30T00:00:00Z"), 34.05, -118.24, data)
        assertFalse(la.any { it.type == EventType.LunarEclipse })
    }

    @Test
    fun tonightInParisInWinter() {
        val t = tonight(at("2025-01-10T12:00:00Z"), PARIS_LAT, PARIS_LON)
        assertFalse(t.polar)
        // Sunset in Paris on 10 January 2025: 17:13 local time (16:13 UTC); sunrise the next day 08:43 (07:43 UTC).
        assertNear(at("2025-01-10T16:13:00Z"), t.sunset!!, Duration.ofMinutes(5))
        assertNear(at("2025-01-11T07:43:00Z"), t.sunrise!!, Duration.ofMinutes(5))
        assertNotNull(t.darkStart)
        assertNotNull(t.darkEnd)
        assertNotNull(t.moon)
        // Venus, Mars, Jupiter and Saturn were all up in the evenings of January 2025.
        val names = t.planets.map { it.name }
        assertTrue(names.toString(), names.containsAll(listOf("Vénus", "Mars", "Jupiter")))
    }

    @Test
    fun nightInProgressStartsAtTheLastSunset() {
        val t = tonight(at("2025-01-10T23:00:00Z"), PARIS_LAT, PARIS_LON)
        assertNear(at("2025-01-10T16:13:00Z"), t.sunset!!, Duration.ofMinutes(5))
    }

    @Test
    fun noDarkNightInJuneInParisAndPolarDayInTromso() {
        val paris = tonight(at("2025-06-21T12:00:00Z"), PARIS_LAT, PARIS_LON)
        assertFalse(paris.polar)
        assertNull(paris.darkStart)
        val tromso = tonight(at("2025-06-21T12:00:00Z"), 69.65, 18.96)
        assertTrue(tromso.polar)
    }

    @Test
    fun bodyInfoOfTheSun() {
        val info = bodyInfo(io.github.cosinekitty.astronomy.Body.Sun, at("2025-01-10T12:00:00Z"), PARIS_LAT, PARIS_LON, ZoneOffset.UTC)
        assertTrue(info.alt > 15)
        assertEquals("S", info.dir)
        assertNotNull(info.rise)
        assertNotNull(info.set)
    }
}
