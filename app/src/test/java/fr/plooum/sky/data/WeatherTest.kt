package fr.plooum.sky.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
 * Against the Plooum website: frontend/js/sky-weather.js run with Node (TZ=Europe/Paris) for the night band, the
 * verdict and the classes (resources weather/cases.json); backend/tests/test_sky_weather.py for the normalisation
 * of an Open-Meteo answer (weather/open_meteo.json, copied from backend/tests/fixtures).
 */
class WeatherTest {
    private fun resource(name: String) = WeatherTest::class.java.classLoader!!.getResource(name)!!.readText()
    private val paris = ZoneId.of("Europe/Paris")

    // The website's French sentence, to compare with its output.
    private fun text(v: Verdict?): String {
        if (v == null) return ""
        fun h(i: Instant?) = nearestHour(i!!, paris)
        return when (v.kind) {
            Verdict.Kind.AllClear -> "Ciel dégagé toute la nuit"
            Verdict.Kind.Clear -> "Ciel dégagé de ${h(v.from)} h à ${h(v.to)} h"
            Verdict.Kind.AllCloudy -> "Couvert toute la nuit"
            Verdict.Kind.AllHazy -> "Voilé toute la nuit"
            Verdict.Kind.Breaks -> "Éclaircies de ${h(v.from)} h à ${h(v.to)} h"
        }
    }

    private fun cls(s: String) = when (s) {
        "clear" -> SkyClass.Clear
        "hazy" -> SkyClass.Hazy
        else -> SkyClass.Cloudy
    }

    @Test
    fun `the night band and the verdict are the website's`() {
        val cases = Json.parseToJsonElement(resource("weather/cases.json")).jsonArray
        assertEquals(15, cases.size)
        for (c in cases.map { it.jsonObject }) {
            val name = c["name"]!!.jsonPrimitive.content
            val hours = c["hours"]!!.jsonArray.map { it.jsonObject }.map {
                WeatherHour(Instant.parse(it["time"]!!.jsonPrimitive.content).toEpochMilli(), it["total"]!!.jsonPrimitive.int, 0, 0, 0)
            }
            val sunset = Instant.parse(c["sunset"]!!.jsonPrimitive.content)
            val sunrise = Instant.parse(c["sunrise"]!!.jsonPrimitive.content)
            val segments = nightBand(hours, sunset, sunrise)
            val expected = c["segments"]!!.jsonArray.map { it.jsonArray }
            assertEquals(name, expected.size, segments.size)
            for ((s, e) in segments.zip(expected)) {
                assertEquals(name, Instant.parse(e[0].jsonPrimitive.content), s.from)
                assertEquals(name, Instant.parse(e[1].jsonPrimitive.content), s.to)
                assertEquals(name, e[2].jsonPrimitive.int, s.total)
                assertEquals(name, cls(e[3].jsonPrimitive.content), s.cls)
            }
            assertEquals(name, c["verdict"]!!.jsonPrimitive.content, text(verdict(segments)))
            val at = listOf(c["sunset"]!!.jsonPrimitive.content, "2026-12-09T21:59:00Z", "2026-11-08T03:30:00Z")
            for ((d, e) in at.zip(c["at"]!!.jsonArray)) {
                val expectedClass = if (e is JsonNull) null else cls(e.jsonPrimitive.content)
                assertEquals("$name at $d", expectedClass, skyClassAt(hours, Instant.parse(d)))
            }
        }
    }

    @Test
    fun `the tone of the verdict`() {
        assertEquals(SkyClass.Clear, Verdict(Verdict.Kind.Clear).tone)
        assertEquals(SkyClass.Cloudy, Verdict(Verdict.Kind.AllCloudy).tone)
        assertEquals(SkyClass.Hazy, Verdict(Verdict.Kind.Breaks).tone)
        assertEquals(SkyClass.Hazy, Verdict(Verdict.Kind.AllHazy).tone)
    }

    @Test
    fun `an Open-Meteo answer is normalised`() {
        val text = resource("weather/open_meteo.json")
        val raw = Json.parseToJsonElement(text).jsonObject["hourly"]!!.jsonObject
        val hours = normalizeWeather(text)
        assertEquals(72, hours.size)
        assertEquals(Instant.parse(raw["time"]!!.jsonArray[0].jsonPrimitive.content + ":00Z").toEpochMilli(), hours[0].time)
        assertEquals(raw["cloud_cover"]!!.jsonArray[0].jsonPrimitive.int, hours[0].total)
        assertEquals(raw["cloud_cover_low"]!!.jsonArray[0].jsonPrimitive.int, hours[0].low)
        assertTrue(hours.all { h -> listOf(h.total, h.low, h.mid, h.high).all { it in 0..100 } })
        assertEquals(3_600_000L, hours[1].time - hours[0].time)
    }

    @Test
    fun `gaps and broken answers are tolerated`() {
        val gaps = """{"hourly": {"time": ["2026-11-07T00:00", "2026-11-07T01:00", "2026-11-07T02:00"],
            "cloud_cover": [10, null, 30], "cloud_cover_low": [1, 2, 3],
            "cloud_cover_mid": [4.6, 5, 6], "cloud_cover_high": [7, 8]}}"""
        assertEquals(listOf(WeatherHour(Instant.parse("2026-11-07T00:00:00Z").toEpochMilli(), 10, 1, 5, 7)), normalizeWeather(gaps))
        assertEquals(emptyList<WeatherHour>(), normalizeWeather("{}"))
        assertEquals(emptyList<WeatherHour>(), normalizeWeather("null"))
        assertEquals(emptyList<WeatherHour>(), normalizeWeather("<html>"))
        // Python rounds half to even, and so do we; out-of-range values are clamped.
        val odd = """{"hourly": {"time": ["2026-11-07T00:00Z", "x"], "cloud_cover": [2.5, 1], "cloud_cover_low": [101, 1],
            "cloud_cover_mid": [-3, 1], "cloud_cover_high": [true, 1]}}"""
        assertEquals(emptyList<WeatherHour>(), normalizeWeather(odd))
        val half = """{"hourly": {"time": ["2026-11-07T00:00"], "cloud_cover": [2.5], "cloud_cover_low": [101],
            "cloud_cover_mid": [-3], "cloud_cover_high": [3.5]}}"""
        assertEquals(WeatherHour(Instant.parse("2026-11-07T00:00:00Z").toEpochMilli(), 2, 100, 0, 4), normalizeWeather(half).single())
    }

    @Test
    fun `the forecast is fetched hourly, at once for a new position, 15 minutes after a failure`() = runBlocking {
        val dir = Files.createTempDirectory("weather").toFile()
        var now = 1_800_000_000_000L
        val asked = mutableListOf<String>()
        var down = false
        val answer = resource("weather/open_meteo.json")
        val repo = WeatherRepository(File(dir, "weather.json"), get = { url ->
            asked += url
            if (down) throw IOException("HTTP 503")
            answer
        }, clock = { now })
        val paris = Position(48.85, 2.35)
        val lyon = Position(45.76, 4.84)

        assertTrue(repo.refresh(paris))
        assertEquals(
            "https://api.open-meteo.com/v1/forecast?latitude=48.85&longitude=2.35" +
                "&hourly=cloud_cover,cloud_cover_low,cloud_cover_mid,cloud_cover_high&forecast_days=3&timezone=UTC",
            asked.single(),
        )
        assertEquals(72, repo.cache.value!!.hoursFor(paris).size)
        assertTrue(repo.cache.value!!.hoursFor(lyon).isEmpty())

        now += 30 * 60_000L
        assertFalse(repo.refresh(paris))
        assertEquals(1, asked.size)

        // A new position is fetched at once; failing, it keeps nothing for it and waits 15 minutes.
        down = true
        assertFalse(repo.refresh(lyon))
        assertEquals(2, asked.size)
        assertTrue(repo.cache.value!!.hoursFor(lyon).isEmpty())
        assertEquals(72, repo.cache.value!!.hoursFor(paris).size)
        now += 10 * 60_000L
        assertFalse(repo.refresh(lyon))
        assertEquals(2, asked.size)
        // Back to the first position: its hours are over an hour old, fetched again even right after the failure.
        now += 25 * 60_000L
        down = false
        assertTrue(repo.refresh(paris))
        assertEquals(3, asked.size)

        // Read back from the file by a new repository.
        val again = WeatherRepository(File(dir, "weather.json"), get = { error("no network") }, clock = { now })
        assertEquals(72, again.load().hoursFor(paris).size)
        assertFalse(again.refresh(paris))
    }

    @Test
    fun `nearest hour, in local time`() {
        assertEquals(22, nearestHour(Instant.parse("2026-12-09T20:40:00Z"), paris))
        assertEquals(21, nearestHour(Instant.parse("2026-12-09T20:29:00Z"), paris))
        assertEquals(0, nearestHour(Instant.parse("2026-12-09T22:45:00Z"), paris))
        assertNull(skyClassAt(null, Instant.EPOCH))
    }
}
