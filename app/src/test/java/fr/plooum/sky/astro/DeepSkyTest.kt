package fr.plooum.sky.astro

import fr.plooum.sky.ui.deepShapes
import fr.plooum.sky.ui.domeLabel
import fr.plooum.sky.ui.milkyWayPixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.zip.Inflater
import kotlin.math.abs

class DeepSkyTest {
    companion object {
        private lateinit var data: SkyData
        private lateinit var milkyWay: MilkyWayMap
        private const val PARIS_LAT = 48.85
        private const val PARIS_LON = 2.35

        @BeforeClass
        @JvmStatic
        fun load() {
            val loader = DeepSkyTest::class.java.classLoader!!
            data = SkyData.parse(loader.getResource(SkyData.ASSET)!!.readText())
            milkyWay = loader.getResourceAsStream("sky/milkyway.png")!!.use { readGrayPng(DataInputStream(it)) }
        }

        /** A minimal PNG reader for the map (8-bit gray, not interlaced): the JVM tests have no image decoder. */
        private fun readGrayPng(d: DataInputStream): MilkyWayMap {
            d.skipBytes(8)
            var w = 0
            var h = 0
            val idat = ByteArrayOutputStream()
            while (true) {
                val length = d.readInt()
                val type = String(ByteArray(4).also(d::readFully), Charsets.ISO_8859_1)
                val body = ByteArray(length).also(d::readFully)
                d.readInt()   // CRC
                when (type) {
                    "IHDR" -> {
                        w = java.nio.ByteBuffer.wrap(body, 0, 4).int
                        h = java.nio.ByteBuffer.wrap(body, 4, 4).int
                        check(body[8].toInt() == 8 && body[9].toInt() == 0 && body[12].toInt() == 0) { "Not 8-bit gray" }
                    }
                    "IDAT" -> idat.write(body)
                    "IEND" -> break
                }
            }
            val raw = ByteArray((w + 1) * h)
            Inflater().apply { setInput(idat.toByteArray()) }.inflate(raw)
            val out = ByteArray(w * h)
            fun px(x: Int, y: Int) = if (x < 0 || y < 0) 0 else out[y * w + x].toInt() and 0xFF
            for (y in 0 until h) {
                val filter = raw[y * (w + 1)].toInt()
                for (x in 0 until w) {
                    val v = raw[y * (w + 1) + 1 + x].toInt() and 0xFF
                    val a = px(x - 1, y)
                    val b = px(x, y - 1)
                    val c = px(x - 1, y - 1)
                    val pred = when (filter) {
                        0 -> 0
                        1 -> a
                        2 -> b
                        3 -> (a + b) / 2
                        4 -> {
                            val p = a + b - c
                            val pa = abs(p - a)
                            val pb = abs(p - b)
                            val pc = abs(p - c)
                            if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                        }
                        else -> error("Unknown PNG filter $filter")
                    }
                    out[y * w + x] = (v + pred).toByte()
                }
            }
            return MilkyWayMap(w, h, out)
        }

        private fun obj(id: String) = data.deepSky.first { it.id == id }
    }

    @Test
    fun `the 65 objects read, with their French names and kinds`() {
        assertEquals(65, data.deepSky.size)
        val m31 = obj("M31")
        assertEquals("Galaxie d'Andromède (M31)", m31.title)
        assertEquals(DeepKind.Galaxy, m31.kind)
        assertEquals(DeepKind.Nebula, obj("M42").kind)
        assertEquals(DeepKind.Globular, obj("NGC 5139").kind)
        assertEquals("Amas d'étoiles M47", obj("M47").title)
        assertTrue(data.deepSky.zipWithNext().all { (a, b) -> a.mag <= b.mag })
    }

    @Test
    fun `Andromeda culminates at 82 degrees over Paris`() {
        // 90 - (48.85 - 41.27): at its transit, about 21:00 UTC mid-November.
        val start = Instant.parse("2026-11-15T17:00:00Z")
        val highest = (0..72).maxOf { k ->
            val sky = skyAt(start.plus(Duration.ofMinutes(5L * k)), PARIS_LAT, PARIS_LON, data, withDeep = true)
            sky.deep!!.first { it.obj.id == "M31" }.alt
        }
        assertEquals(82.4, highest, 0.3)
    }

    @Test
    fun `the sky has no deep sky unless asked`() {
        val now = Instant.parse("2026-11-15T21:00:00Z")
        assertNull(skyAt(now, PARIS_LAT, PARIS_LON, data).deep)
        assertEquals(65, skyAt(now, PARIS_LAT, PARIS_LON, data, withDeep = true).deep!!.size)
    }

    @Test
    fun `the Milky Way is bright towards the galactic centre and dark at the galactic pole`() {
        assertEquals(720, milkyWay.w)
        // Levels count the 5 contours of d3-celestial: the centre is inside about half of them, the pole in none.
        assertTrue(milkyWay.at(266.4, -28.94) > 0.4)
        assertTrue(milkyWay.at(86.4, 28.94) > 0.1)
        assertEquals(0.0, milkyWay.at(192.86, 27.13), 1e-9)
        // Looking straight up, one sees the declination of one's latitude at the right ascension of the sidereal time.
        assertEquals(milkyWay.at(266.4, -28.94), milkyWay.towards(0.0, 0.0, 1.0, -28.94, 266.4), 1e-6)
        // Wraps around RA 0/360.
        assertEquals(milkyWay.at(359.9, 60.0), milkyWay.at(-0.1, 60.0), 1e-9)
    }

    @Test
    fun `the Milky Way fades with the twilight`() {
        // Cygnus overhead in an autumn evening at Paris.
        val sky = skyAt(Instant.parse("2026-09-15T20:30:00Z"), PARIS_LAT, PARIS_LON, data, withDeep = true)
        assertTrue(milkyWayPixels(milkyWay, PARIS_LAT, sky.lst, 0.0).all { it ushr 24 == 0 })
        val night = milkyWayPixels(milkyWay, PARIS_LAT, sky.lst, 1.0)
        // Most of the band is in the faintest contour (a fifth of the brightest opacity, about 21 of 255).
        assertTrue(night.count { it ushr 24 > 15 } > 1000)
        assertTrue(night.all { it ushr 24 <= 255 * MILKY_WAY_ALPHA + 1 })
    }

    @Test
    fun `objects are shaped above the horizon only, and the best known are named`() {
        val sky = skyAt(Instant.parse("2026-11-15T21:00:00Z"), PARIS_LAT, PARIS_LON, data, withDeep = true)
        val shapes = deepShapes(sky.deep!!)
        assertEquals(sky.deep!!.count { it.alt > 0 }, shapes.size)
        val m31 = shapes.first { it.pos.obj.id == "M31" }
        assertEquals("Galaxie d'Andromède", m31.text)
        // 190 by 60 arcminutes: about three times longer than wide, a few view units near the zenith.
        assertEquals(190.0 / 60, (m31.rx / m31.ry).toDouble(), 0.05)
        assertTrue(m31.rx in 2f..10f)
        assertEquals("", domeLabel(sky.deep!!.first { it.obj.id == "M47" }))
        assertEquals("Oméga du Centaure", domeLabel(sky.deep!!.first { it.obj.id == "NGC 5139" }))
    }
}
