package fr.plooum.sky.launches

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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

class LaunchTest {
    // ll2_upcoming.json: a Launch Library 2 response, copied from the website's backend tests.
    private val fixture = LaunchTest::class.java.classLoader!!.getResource("ll2_upcoming.json")!!.readText()
    private val paris = ZoneId.of("Europe/Paris")

    @Test
    fun normalizeARealResponse() {
        val raw = Json.parseToJsonElement(fixture).jsonObject["results"]!!.jsonArray[0].jsonObject
        val l = normalizeLaunch(raw)
        assertEquals(raw["id"]!!.let { (it as JsonPrimitive).content }, l.id)
        assertEquals("Ceres-2 | 4 satellites", l.name)
        assertEquals("2026-11-06T23:37:00Z", l.net)
        assertEquals("minute", l.netPrecision)
        assertEquals("success", l.status)
        assertEquals("Ceres-2", l.rocket)
        assertEquals("Galactic Energy", l.provider)
        assertEquals("Launch Area 95A", l.pad)
        assertEquals("China", l.country)
        assertEquals("Sun-Synchronous Orbit", l.mission.orbit)
        assertTrue(l.image!!.startsWith("https://"))
        assertNull(l.webcast)
        assertTrue(l.url!!.startsWith("https://"))

        val changed = JsonObject(
            raw + mapOf(
                "image" to JsonObject(mapOf("image_url" to JsonPrimitive("http://example.org/a.jpg"))),
                "status" to JsonObject(mapOf("abbrev" to JsonPrimitive("Whatever"))),
            ),
        )
        assertNull(normalizeLaunch(changed).image)
        assertEquals("tbd", normalizeLaunch(changed).status)
        assertNull(normalizeLaunch(JsonObject(emptyMap())).name)   // a missing field never throws
        assertEquals(3, normalizeResults(Json.parseToJsonElement(fixture)).size)
    }

    private fun launch(id: String, net: String, status: String = "go", precision: String = "minute", provider: String? = null, pad: String? = null) =
        Launch(id = id, name = id, net = net, netPrecision = precision, status = status, provider = provider, pad = pad)

    @Test
    fun datesAsPreciseAsTheSource() {
        assertEquals("ven. 6 nov., 14:30", launchDate(launch("a", "2026-11-06T13:30:00Z"), paris))
        assertEquals("ven. 6 nov., vers 14 h", launchDate(launch("a", "2026-11-06T13:30:00Z", precision = "hour"), paris))
        assertEquals("Mars 2027 (date à préciser)", launchDate(launch("a", "2027-03-15T00:00:00Z", precision = "month"), paris))
        assertEquals("2027 (date à préciser)", launchDate(launch("a", "2027-03-15T00:00:00Z", precision = "year"), paris))
        assertEquals("Date inconnue", launchDate(Launch(id = "x"), paris))
    }

    @Test
    fun countdowns() {
        val now = Instant.parse("2026-11-06T12:00:00Z").toEpochMilli()
        assertEquals("T-00:42:17", countdown(launch("a", "2026-11-06T12:42:17Z"), now))
        assertEquals("dans 3 h 12 min", countdown(launch("a", "2026-11-06T15:12:00Z"), now))
        assertEquals("dans 2 j 4 h", countdown(launch("a", "2026-11-08T16:00:00Z"), now))
        assertEquals("Décollage imminent", countdown(launch("a", "2026-11-06T11:30:00Z"), now))
        assertEquals("", countdown(launch("a", "2026-11-08T16:00:00Z", precision = "day"), now))
        assertEquals("il y a 3 h", ago(launch("a", "2026-11-06T09:00:00Z"), now))
    }

    @Test
    fun europeFilterAndSorting() {
        assertTrue(isEurope(launch("a", "2026-11-06T12:00:00Z", pad = "Ariane Launch Area 4, Guiana Space Centre")))
        assertTrue(isEurope(launch("a", "2026-11-06T12:00:00Z", provider = "Arianespace")))
        assertFalse(isEurope(launch("a", "2026-11-06T12:00:00Z", provider = "SpaceX")))

        val now = Instant.parse("2026-11-06T12:00:00Z").toEpochMilli()
        val cache = LaunchCache(
            fetchedAt = "2026-11-06T11:00:00Z",
            upcoming = listOf(launch("late", "2026-11-09T00:00:00Z"), launch("soon", "2026-11-07T00:00:00Z"), launch("hold", "2026-11-06T10:00:00Z", status = "hold")),
            recent = listOf(launch("old", "2026-11-04T00:00:00Z", status = "success"), launch("done", "2026-11-06T08:00:00Z", status = "success"), launch("soon", "2026-11-07T00:00:00Z")),
        )
        val sorted = sortLaunches(cache, now)
        assertEquals(listOf("hold", "soon", "late"), sorted.upcoming.map { it.id })
        assertEquals(listOf("done"), sorted.recent.map { it.id })
    }

    @Test
    fun freshnessTurnsStaleAfterThreeHours() {
        val now = Instant.parse("2026-11-06T18:00:00Z").toEpochMilli()
        assertEquals("18:05", freshness("2026-11-06T17:05:00Z", now, paris)!!.text)
        val old = freshness("2026-11-06T13:05:00Z", now, paris)!!
        assertTrue(old.stale)
        assertEquals("06/11, 14:05", old.text)
    }

    @Test
    fun repositoryFetchesAtMostHourly() = runBlocking {
        val dir = Files.createTempDirectory("launches").toFile()
        var now = Instant.parse("2026-11-06T12:00:00Z").toEpochMilli()
        val urls = mutableListOf<String>()
        var fail = false
        val repo = LaunchRepository(File(dir, "launches.json"), get = { url ->
            urls.add(url)
            if (fail) throw IOException("HTTP 429")
            fixture
        }, clock = { now })

        assertTrue(repo.refresh())
        assertEquals(2, urls.size)
        assertTrue(urls[1].contains("net__gte=2026-11-05T12:00:00Z"))
        assertEquals("2026-11-06T12:00:00Z", repo.cache.value!!.fetchedAt)

        now += 30 * 60_000                       // half an hour later: nothing
        assertFalse(repo.refresh())
        assertEquals(2, urls.size)

        now += 31 * 60_000                       // an hour later, LL2 refuses: the launches stay
        fail = true
        assertFalse(repo.refresh())
        assertEquals(3, urls.size)
        assertEquals(3, repo.cache.value!!.upcoming.size)
        assertTrue(repo.cache.value!!.failed)

        now += 5 * 60_000                        // no retry within 10 minutes
        assertFalse(repo.refresh())
        assertEquals(3, urls.size)

        // A new repository reads the file back.
        val again = LaunchRepository(File(dir, "launches.json"), get = { error("no network") }, clock = { now })
        assertEquals(3, again.load().upcoming.size)
        dir.deleteRecursively()
        Unit
    }
}
